"""Offer, reservation, inventory, and concurrency API tests on an isolated SQLite database."""

from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from decimal import Decimal
import os
import tempfile
import unittest
import uuid
from unittest.mock import patch

os.environ.setdefault("DATABASE_URL", "sqlite:///:memory:")
os.environ.setdefault("JWT_SECRET_KEY", "marketplace-tests-only-secret-never-use-123456789")

from fastapi.testclient import TestClient
from sqlalchemy import create_engine, event, inspect, select, text
from sqlalchemy.orm import Session

from app.database import Base, get_db, migrate_marketplace_schema
from app.main import app
from app.models import ChatMarketplaceOffer, Listing, ProductReservation, User
from app.security import create_access_token


PREFIX = "/api/v1/chat/conversations"


class MarketplaceApiTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        database_file = os.path.join(self.temp.name, "marketplace-tests.db")
        self.engine = create_engine(f"sqlite:///{database_file}", connect_args={"check_same_thread": False})

        @event.listens_for(self.engine, "connect")
        def sqlite_setup(connection, _):
            connection.execute("PRAGMA foreign_keys=ON")
            connection.execute("PRAGMA busy_timeout=5000")

        Base.metadata.create_all(self.engine)
        self.db = Session(self.engine)
        self.users = [User(id=str(uuid.uuid4()), username=name, display_name=name.title(), password_hash="test-only")
                      for name in ("buyer-one", "seller", "buyer-two", "outsider")]
        self.db.add_all(self.users)
        self.db.flush()
        self.listing = Listing(
            id=str(uuid.uuid4()), seller_id=self.users[1].id, title="Fresh Apples", category="Produce",
            price=80.0, price_minor_units=8_000, currency_code="INR", currency_exponent=2,
            inventory_quantity=Decimal("5.000"), reserved_quantity=Decimal("0.000"), quantity_unit="kg",
            latitude=12.0, longitude=77.0, status="available",
        )
        self.db.add(self.listing)
        self.db.commit()
        self.headers = [{"Authorization": f"Bearer {create_access_token(user.id)[0]}"} for user in self.users]

        def session():
            with Session(self.engine) as db:
                yield db

        app.dependency_overrides[get_db] = session
        self.client = TestClient(app)
        self.conversations = [self.create_conversation(0), self.create_conversation(2)]

    def tearDown(self):
        self.client.close()
        app.dependency_overrides.clear()
        self.db.close()
        self.engine.dispose()
        self.temp.cleanup()

    def create_conversation(self, buyer_index):
        result = self.client.post("/api/v1/chat/conversations", headers=self.headers[buyer_index], json={
            "recipient_id": self.users[1].id, "listing_id": self.listing.id,
        })
        self.assertEqual(result.status_code, 201, result.text)
        return result.json()["id"]

    def offer(self, conversation_index=0, creator_index=0, quantity="2", total=14_000, key=None):
        conversation_id = self.conversations[conversation_index]
        response = self.client.post(f"{PREFIX}/{conversation_id}/offers", headers=self.headers[creator_index], json={
            "idempotency_key": key or str(uuid.uuid4()), "quantity": quantity, "proposed_total_minor": total,
        })
        return response

    def action(self, conversation_id, path, actor_index, key=None):
        return self.client.post(f"{PREFIX}/{conversation_id}/{path}", headers=self.headers[actor_index], json={
            "idempotency_key": key or str(uuid.uuid4()),
        })

    def test_offer_snapshots_decimal_price_and_retries_idempotently_without_reserving(self):
        key = str(uuid.uuid4())
        first = self.offer(key=key)
        self.assertEqual(first.status_code, 201, first.text)
        data = first.json()
        self.assertEqual((data["listing_title_snapshot"], data["quantity_unit"]), ("Fresh Apples", "kg"))
        self.assertEqual(data["original_unit_price_minor"], 8_000)
        self.assertEqual(data["original_total_minor"], 16_000)
        self.assertEqual(data["proposed_total_minor"], 14_000)
        self.assertEqual(self.offer(key=key).json()["id"], data["id"])
        self.db.expire_all()
        listing = self.db.get(Listing, self.listing.id)
        self.assertEqual(listing.reserved_quantity, Decimal("0.000"))

    def test_one_pending_offer_per_chat_with_independent_product_reservations(self):
        first_offer = self.offer().json()
        second_listing = Listing(id=str(uuid.uuid4()), seller_id=self.users[1].id, title="Pears",
            category="Produce", price=50, price_minor_units=5_000, currency_code="INR", currency_exponent=2,
            inventory_quantity=Decimal("4"), reserved_quantity=Decimal("0"), quantity_unit="kg",
            latitude=12, longitude=77, status="available")
        self.db.add(second_listing)
        self.db.commit()
        thread = self.client.post("/api/v1/chat/conversations", headers=self.headers[0], json={
            "recipient_id": self.users[1].id, "listing_id": second_listing.id}).json()
        self.assertEqual(thread["id"], self.conversations[0])
        def offer_for_second_product():
            return self.client.post(f"{PREFIX}/{thread['id']}/offers", headers=self.headers[0], json={
                "idempotency_key": str(uuid.uuid4()), "listing_id": second_listing.id,
                "quantity": "1", "proposed_total_minor": 4_000})

        blocked = offer_for_second_product()
        self.assertEqual(blocked.status_code, 409, blocked.text)
        self.assertEqual(blocked.json()["detail"], "A pending offer already exists in this conversation")
        accepted = self.action(thread["id"], f"offers/{first_offer['id']}/accept", 1)
        self.assertEqual(accepted.status_code, 200, accepted.text)
        self.assertEqual(accepted.json()["listing_id"], first_offer["listing_id"])
        second = offer_for_second_product()
        self.assertEqual(second.status_code, 201, second.text)
        accepted = self.action(thread["id"], f"offers/{second.json()['id']}/accept", 1)
        self.assertEqual(accepted.status_code, 200, accepted.text)
        self.assertEqual(accepted.json()["listing_id"], second_listing.id)
        self.assertEqual(len(self.client.get(f"{PREFIX}/{thread['id']}/reservations", headers=self.headers[0]).json()), 2)

    def test_four_units_stay_available_until_acceptance_and_cancel_releases_once(self):
        self.listing.inventory_quantity = Decimal("4")
        self.db.commit()
        conversation_id = self.conversations[0]
        listing_url = f"/api/v1/listings/{self.listing.id}"

        def assert_stock(available, reserved):
            listing = self.client.get(listing_url, headers=self.headers[0]).json()
            self.assertEqual((listing["inventory_quantity"], listing["available_quantity"], listing["reserved_quantity"]),
                             ("4", available, reserved))

        first = self.offer(quantity="1")
        self.assertEqual(first.status_code, 201, first.text)
        assert_stock("4", "0")
        duplicate = self.offer(quantity="1")
        self.assertEqual(duplicate.status_code, 409)
        self.assertEqual(duplicate.json()["detail"], "A pending offer already exists in this conversation")
        withdrawn = self.action(conversation_id, f"offers/{first.json()['id']}/withdraw", 0)
        self.assertEqual(withdrawn.json()["status"], "WITHDRAWN")
        second = self.offer(quantity="1")
        self.assertEqual(second.status_code, 201, second.text)
        accepted = self.action(conversation_id, f"offers/{second.json()['id']}/accept", 1)
        self.assertEqual(accepted.status_code, 200, accepted.text)
        assert_stock("3", "1")
        cancel_path = f"reservations/{accepted.json()['id']}/cancel"
        cancel_key = str(uuid.uuid4())
        for _ in range(2):
            cancelled = self.action(conversation_id, cancel_path, 0, cancel_key)
            self.assertEqual(cancelled.json()["status"], "CANCELLED")
            assert_stock("4", "0")

    def test_expired_hold_is_released_before_listing_availability_is_read(self):
        offer = self.offer(quantity="5").json()
        accepted = self.action(self.conversations[0], f"offers/{offer['id']}/accept", 1)
        self.assertEqual(accepted.status_code, 200, accepted.text)
        reservation = self.db.get(ProductReservation, accepted.json()["id"])
        reservation.expires_at = datetime.now(timezone.utc) - timedelta(minutes=1)
        self.db.commit()
        for _ in range(2):
            listing = self.client.get(f"/api/v1/listings/{self.listing.id}", headers=self.headers[2]).json()
            self.assertEqual((listing["inventory_quantity"], listing["available_quantity"], listing["reserved_quantity"]),
                             ("5", "5", "0"))

    def test_pending_offer_still_takes_precedence_when_another_chat_holds_all_stock(self):
        first = self.offer(quantity="1").json()
        other = self.offer(conversation_index=1, creator_index=2, quantity="5").json()
        accepted = self.action(self.conversations[1], f"offers/{other['id']}/accept", 1)
        self.assertEqual(accepted.status_code, 200, accepted.text)
        duplicate = self.offer(quantity="1")
        self.assertEqual(duplicate.json()["detail"], "A pending offer already exists in this conversation")
        self.assertEqual(self.action(self.conversations[0], f"offers/{first['id']}/withdraw", 0).status_code, 200)
        insufficient = self.offer(quantity="1")
        self.assertEqual(insufficient.status_code, 409)
        self.assertEqual(insufficient.json()["detail"], "Requested quantity exceeds available inventory")

    def test_zero_offer_total_is_rejected(self):
        response = self.offer(total=0)
        self.assertEqual(response.status_code, 422, response.text)

    def test_fractional_units_and_whole_item_rules(self):
        valid = self.offer(quantity="1.25", total=10_000)
        self.assertEqual(valid.status_code, 201, valid.text)
        invalid = self.offer(conversation_index=1, creator_index=2, quantity="1.2345", total=10_000)
        self.assertEqual(invalid.status_code, 422)
        listing_response = self.client.post("/api/v1/listings", headers=self.headers[1], json={
            "title": "Chair", "description": "", "category": "Home", "price": 10.25,
            "price_minor_units": 1025, "currency_code": "INR", "currency_exponent": 2,
            "inventory_quantity": "3", "quantity_unit": "piece", "pickup_area": "", "latitude": 12,
            "longitude": 77,
        })
        self.assertEqual(listing_response.status_code, 201, listing_response.text)
        self.assertEqual(listing_response.json()["available_quantity"], "3")
        piece_chat = self.client.post("/api/v1/chat/conversations", headers=self.headers[0], json={
            "recipient_id": self.users[1].id, "listing_id": listing_response.json()["id"],
        }).json()["id"]
        fractional = self.client.post(f"{PREFIX}/{piece_chat}/offers", headers=self.headers[0], json={
            "idempotency_key": str(uuid.uuid4()), "quantity": "1.5", "proposed_total_minor": 1000,
        })
        self.assertEqual(fractional.status_code, 422)

    def test_counter_chain_acceptance_and_exactly_one_reservation(self):
        offer = self.offer().json()
        response = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}/counter",
            headers=self.headers[1], json={
                "idempotency_key": str(uuid.uuid4()), "quantity": "1.5", "proposed_total_minor": 11_000,
            })
        self.assertEqual(response.status_code, 201, response.text)
        counter = response.json()
        self.assertEqual(counter["predecessor_id"], offer["id"])
        listing = self.client.get(f"/api/v1/listings/{self.listing.id}", headers=self.headers[0]).json()
        self.assertEqual((listing["available_quantity"], listing["reserved_quantity"]), ("5", "0"))
        events = self.client.get(f"{PREFIX}/{self.conversations[0]}/marketplace-events", headers=self.headers[0]).json()["events"]
        self.assertEqual(len(events), 2)
        self.assertEqual(events[0]["offer"]["status"], "COUNTERED")
        accept_key = str(uuid.uuid4())
        reservation = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{counter['id']}/accept",
            headers=self.headers[0], json={"idempotency_key": accept_key})
        self.assertEqual(reservation.status_code, 200, reservation.text)
        repeated = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{counter['id']}/accept",
            headers=self.headers[0], json={"idempotency_key": accept_key})
        self.assertEqual(repeated.status_code, 200)
        self.assertEqual(repeated.json()["id"], reservation.json()["id"])
        wrong_retry = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{counter['id']}/accept",
            headers=self.headers[0], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(wrong_retry.status_code, 409)
        self.assertEqual(reservation.json()["status"], "ACTIVE")
        rows = self.db.scalars(select(ProductReservation).where(ProductReservation.offer_id == counter["id"])).all()
        self.assertEqual(len(rows), 1)
        self.db.expire_all()
        self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, Decimal("1.500"))

    def test_stock_state_is_reflected_in_listing_and_conversation_views(self):
        offer = self.offer(quantity="5", total=35_000).json()
        reservation = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}/accept",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(reservation.status_code, 200, reservation.text)
        for path in (f"/api/v1/listings/{self.listing.id}", "/api/v1/listings/mine"):
            body = self.client.get(path, headers=self.headers[1]).json()
            listing = body if isinstance(body, dict) else body[0]
            self.assertEqual((listing["status"], listing["available_quantity"]), ("reserved", "0"))
        viewport = self.client.get("/api/v1/listings/viewport", headers=self.headers[0], params={
            "west": 76, "south": 11, "east": 78, "north": 13, "center_latitude": 12, "center_longitude": 77,
        })
        self.assertEqual(viewport.status_code, 200, viewport.text)
        map_listing = next(item for item in viewport.json() if item["id"] == self.listing.id)
        self.assertEqual((map_listing["status"], map_listing["available_quantity"]), ("reserved", "0"))
        conversation = self.client.get(f"{PREFIX}/{self.conversations[0]}", headers=self.headers[0]).json()
        self.assertEqual((conversation["listing_status"], conversation["listing_available_quantity"]), ("reserved", "0"))
        events_url = f"{PREFIX}/{self.conversations[0]}/marketplace-events"
        first_events = self.client.get(events_url, headers=self.headers[0]).json()["events"]
        self.assertEqual(len(first_events), 2)
        second_events = self.client.get(events_url, headers=self.headers[0]).json()["events"]
        self.assertEqual([item["id"] for item in first_events], [item["id"] for item in second_events])
        cancelled = self.client.post(f"{PREFIX}/{self.conversations[0]}/reservations/{reservation.json()['id']}/cancel",
            headers=self.headers[0], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(cancelled.status_code, 200, cancelled.text)
        listing = self.client.get(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1]).json()
        self.assertEqual((listing["status"], listing["available_quantity"]), ("available", "5"))

    def test_inventory_unit_cannot_change_while_an_offer_is_pending(self):
        offer = self.offer().json()
        edit = self.client.patch(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1], json={
            "inventory_quantity": "5000", "quantity_unit": "g",
        })
        self.assertEqual(edit.status_code, 409, edit.text)
        self.assertEqual(self.action(self.conversations[0], f"offers/{offer['id']}/decline", 1).status_code, 200)
        edit = self.client.patch(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1], json={
            "inventory_quantity": "5000", "quantity_unit": "g",
        })
        self.assertEqual(edit.status_code, 200, edit.text)
        self.assertEqual(edit.json()["quantity_unit"], "g")

    def test_accept_rejects_an_offer_when_listing_unit_is_stale(self):
        offer = self.offer().json()
        listing = self.db.get(Listing, self.listing.id)
        listing.quantity_unit = "g"
        listing.inventory_quantity = Decimal("5000")
        self.db.commit()
        accepted = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}/accept",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(accepted.status_code, 409, accepted.text)
        self.db.expire_all()
        self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, Decimal("0.000"))

    def test_accept_is_idempotent_authorized_and_decline_withdraw_are_terminal(self):
        offer = self.offer().json()
        action_key = str(uuid.uuid4())
        path = f"{self.conversations[0]}/offers/{offer['id']}/accept"
        unauthorized = self.client.post(f"{PREFIX}/{path}", headers=self.headers[0], json={"idempotency_key": action_key})
        self.assertEqual(unauthorized.status_code, 403)
        accepted = self.client.post(f"{PREFIX}/{path}", headers=self.headers[1], json={"idempotency_key": action_key})
        self.assertEqual(accepted.status_code, 200, accepted.text)
        repeated = self.client.post(f"{PREFIX}/{path}", headers=self.headers[1], json={"idempotency_key": action_key})
        self.assertEqual(repeated.status_code, 200)
        self.assertEqual(repeated.json()["id"], accepted.json()["id"])
        self.assertEqual(self.client.patch(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1], json={
            "inventory_quantity": "1",
        }).status_code, 409)
        self.assertEqual(self.client.delete(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1]).status_code, 409)

        second = self.offer(conversation_index=1, creator_index=2).json()
        declined = self.action(self.conversations[1], f"offers/{second['id']}/decline", 1)
        self.assertEqual(declined.status_code, 200, declined.text)
        self.assertEqual(declined.json()["status"], "DECLINED")
        self.assertEqual(self.action(self.conversations[1], f"offers/{second['id']}/withdraw", 2).status_code, 409)

    def test_withdraw_is_creator_only_and_idempotent(self):
        offer = self.offer().json()
        self.assertEqual(self.action(self.conversations[0], f"offers/{offer['id']}/withdraw", 1).status_code, 403)
        key = str(uuid.uuid4())
        first = self.action(self.conversations[0], f"offers/{offer['id']}/withdraw", 0, key)
        self.assertEqual(first.status_code, 200)
        self.assertEqual(first.json()["status"], "WITHDRAWN")
        second = self.action(self.conversations[0], f"offers/{offer['id']}/withdraw", 0, key)
        self.assertEqual(second.status_code, 200)
        self.assertEqual(self.action(self.conversations[0], f"offers/{offer['id']}/decline", 1).status_code, 409)

    def test_cancel_and_expire_reservations_restore_inventory(self):
        offer = self.offer().json()
        reservation = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}/accept",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())}).json()
        self.db.expire_all()
        self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, Decimal("2.000"))
        key = str(uuid.uuid4())
        cancelled = self.client.post(f"{PREFIX}/{self.conversations[0]}/reservations/{reservation['id']}/cancel",
            headers=self.headers[0], json={"idempotency_key": key})
        self.assertEqual(cancelled.status_code, 200, cancelled.text)
        self.assertEqual(cancelled.json()["status"], "CANCELLED")
        self.db.expire_all()
        self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, Decimal("0.000"))

        next_offer = self.offer().json()
        next_reservation = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{next_offer['id']}/accept",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())}).json()
        row = self.db.get(ProductReservation, next_reservation["id"])
        row.expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
        self.db.commit()
        events = self.client.get(f"{PREFIX}/{self.conversations[0]}/marketplace-events", headers=self.headers[0])
        self.assertEqual(events.status_code, 200)
        self.db.expire_all()
        self.assertEqual(self.db.get(ProductReservation, row.id).status, "EXPIRED")
        self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, Decimal("0.000"))
        accepted_offer = self.db.get(ChatMarketplaceOffer, next_offer["id"])
        self.assertEqual(accepted_offer.status, "ACCEPTED")

    def test_offer_expiry_blocks_acceptance_and_is_persisted(self):
        offer = self.offer().json()
        row = self.db.get(ChatMarketplaceOffer, offer["id"])
        row.expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
        self.db.commit()
        events = self.client.get(f"{PREFIX}/{self.conversations[0]}/marketplace-events", headers=self.headers[0])
        self.assertEqual(events.status_code, 200)
        latest = next(item for item in events.json()["events"] if item["offer"]["id"] == offer["id"])
        self.assertEqual(latest["offer"]["status"], "EXPIRED")
        self.assertEqual(self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}/accept",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())}).status_code, 409)
        self.assertEqual(self.offer().status_code, 201)

    def test_startup_sweep_recovers_expired_hold_from_database(self):
        offer = self.offer().json()
        accepted = self.client.post(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}/accept",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(accepted.status_code, 200, accepted.text)
        reservation = self.db.get(ProductReservation, accepted.json()["id"])
        reservation.expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
        self.db.commit()

        from app.marketplace import sweep_due_marketplace_state
        with patch("app.marketplace.SessionLocal", lambda: Session(self.engine)):
            sweep_due_marketplace_state()
        self.db.expire_all()
        self.assertEqual(self.db.get(ProductReservation, reservation.id).status, "EXPIRED")
        self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, Decimal("0.000"))

    def test_price_edits_do_not_change_historical_offer_snapshots(self):
        offer = self.offer().json()
        edited = self.client.patch(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1], json={
            "price": 99.25, "price_minor_units": 9925,
        })
        self.assertEqual(edited.status_code, 200, edited.text)
        self.assertEqual(edited.json()["price_minor_units"], 9925)
        original = self.client.get(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}", headers=self.headers[0]).json()
        self.assertEqual(original["original_unit_price_minor"], 8_000)
        self.assertEqual(original["proposed_total_minor"], 14_000)

    def test_two_buyers_cannot_reserve_more_stock_than_exists(self):
        first = self.offer(conversation_index=0, creator_index=0, quantity="4", total=25_000).json()
        second = self.offer(conversation_index=1, creator_index=2, quantity="4", total=25_000).json()

        def accept(conversation_id, offer_id):
            return self.client.post(f"{PREFIX}/{conversation_id}/offers/{offer_id}/accept",
                headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())})

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda args: accept(*args), [
                (self.conversations[0], first["id"]), (self.conversations[1], second["id"]),
            ]))
        self.assertEqual(sorted(response.status_code for response in results), [200, 409])
        self.db.expire_all()
        listing = self.db.get(Listing, self.listing.id)
        self.assertEqual(listing.reserved_quantity, Decimal("4.000"))
        self.assertLessEqual(listing.reserved_quantity, listing.inventory_quantity)

    def test_outsider_cannot_read_marketplace_events_or_offers(self):
        offer = self.offer().json()
        self.assertEqual(self.client.get(f"{PREFIX}/{self.conversations[0]}/marketplace-events",
            headers=self.headers[3]).status_code, 404)
        self.assertEqual(self.client.get(f"{PREFIX}/{self.conversations[0]}/offers/{offer['id']}",
            headers=self.headers[3]).status_code, 404)


class MarketplaceMigrationTests(unittest.TestCase):
    def test_marketplace_migration_preserves_legacy_rows_and_is_idempotent(self):
        temporary = tempfile.TemporaryDirectory()
        engine = create_engine(f"sqlite:///{os.path.join(temporary.name, 'legacy.db')}")
        try:
            with engine.begin() as connection:
                connection.execute(text("CREATE TABLE listings (id VARCHAR(36) PRIMARY KEY, price FLOAT NOT NULL)"))
                connection.execute(text("INSERT INTO listings (id, price) VALUES ('listing-one', 12.34)"))
                connection.execute(text("CREATE TABLE chat_conversations (id VARCHAR(36) PRIMARY KEY)"))
                connection.execute(text("INSERT INTO chat_conversations (id) VALUES ('conversation-one')"))
            with patch("app.database.engine", engine):
                migrate_marketplace_schema()
                migrate_marketplace_schema()
            listing_columns = {item["name"] for item in inspect(engine).get_columns("listings")}
            conversation_columns = {item["name"] for item in inspect(engine).get_columns("chat_conversations")}
            self.assertTrue({"price_minor_units", "inventory_quantity", "reserved_quantity", "quantity_unit"}.issubset(listing_columns))
            self.assertIn("marketplace_version", conversation_columns)
            with engine.connect() as connection:
                listing = connection.execute(text(
                    "SELECT price_minor_units, inventory_quantity, reserved_quantity, quantity_unit FROM listings WHERE id='listing-one'"
                )).one()
                conversations = connection.execute(text("SELECT count(*) FROM chat_conversations")).scalar_one()
            self.assertEqual((listing[0], Decimal(str(listing[1])), Decimal(str(listing[2])), listing[3]),
                             (1234, Decimal("1.000"), Decimal("0.000"), "piece"))
            self.assertEqual(conversations, 1)
        finally:
            engine.dispose()
            temporary.cleanup()


if __name__ == "__main__":
    unittest.main()

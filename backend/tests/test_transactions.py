"""Authenticated physical handover tests using isolated SQL databases."""
import os
import uuid
import unittest
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from unittest.mock import patch
from sqlalchemy import select, text
from sqlalchemy.orm import Session
import test_marketplace as fixture
from app.models import PurchaseTransaction, ProductReservation, Listing, TransactionIssue
from app.marketplace import expire_due_marketplace_records
from app import database

class TransactionTests(unittest.TestCase):
    setUp = fixture.MarketplaceApiTests.setUp
    tearDown = fixture.MarketplaceApiTests.tearDown
    create_conversation = fixture.MarketplaceApiTests.create_conversation
    offer = fixture.MarketplaceApiTests.offer
    action = fixture.MarketplaceApiTests.action

    def reserve(self, quantity="2"):
        offer = self.offer(quantity=quantity).json()
        response = self.action(self.conversations[0], f"offers/{offer['id']}/accept", 1)
        self.assertEqual(response.status_code, 200, response.text)
        rows = self.client.get(f"{fixture.PREFIX}/{self.conversations[0]}/transactions", headers=self.headers[0])
        self.assertEqual(rows.status_code, 200, rows.text)
        return rows.json()[-1]

    def tx(self, t, action, actor=0, key=None, **extra):
        return self.client.post(f"/api/v1/transactions/{t['id']}/{action}", headers=self.headers[actor],
            json={"idempotency_key": key or str(uuid.uuid4()), **extra})

    def inventory(self):
        self.db.expire_all()
        item = self.db.get(Listing, self.listing.id)
        return (item.inventory_quantity, item.reserved_quantity, item.sold_quantity)

    def test_creation_snapshot_and_history_isolation(self):
        t = self.reserve()
        self.db.expire_all()
        self.listing.title = "Edited"; self.listing.price_minor_units = 99; self.db.commit()
        detail = self.client.get(f"/api/v1/transactions/{t['id']}", headers=self.headers[1]).json()
        self.assertEqual(detail['product_snapshot']['title'], "Fresh Apples")
        self.assertEqual(detail['agreed_total_minor'], 14000)
        self.assertEqual(len(self.db.scalars(select(PurchaseTransaction)).all()), 1)
        for role, actor in (("purchases", 0), ("sales", 1)):
            data = self.client.get(f"/api/v1/transactions?role={role}&limit=1", headers=self.headers[actor]).json()
            self.assertEqual(data['items'][0]['id'], t['id']); self.assertFalse(data['has_more'])
        self.assertEqual(self.client.get(f"/api/v1/transactions/{t['id']}", headers=self.headers[3]).status_code, 404)
        self.assertEqual(self.tx(t, "confirm-received", 3).status_code, 404)
        self.assertEqual(self.tx(t, "confirm-received", 1).status_code, 403)
        self.assertNotIn("latitude", str(detail))

    def test_mutual_completion_exactly_once_without_pickup(self):
        t = self.reserve(); key = str(uuid.uuid4())
        with patch("app.marketplace.notify_marketplace_event") as notify:
            first = self.tx(t, "confirm-received", key=key)
            self.assertEqual(first.json()['status'], "AWAITING_CONFIRMATION", first.text)
            self.assertEqual(self.tx(t, "confirm-received", key=key).json()['buyer_confirmed_at'], first.json()['buyer_confirmed_at'])
            self.assertEqual(self.inventory(), (5, 2, 0))
            final = self.tx(t, "confirm-handover", 1)
            self.assertEqual(final.json()['status'], "COMPLETED", final.text)
            self.assertIsNotNone(final.json()['completed_at'])
            self.assertEqual(self.tx(t, "confirm-handover", 1).json()['status'], "COMPLETED")
            self.assertEqual(notify.call_count, 2)
        self.assertEqual(self.inventory(), (3, 0, 2))
        self.assertEqual(self.db.get(ProductReservation, t['reservation_id']).status, "FULFILLED")
        self.assertEqual(self.tx(t, "cancel").status_code, 409)
        self.assertEqual(self.offer(quantity="1").status_code, 201)

    def test_seller_first_and_legacy_cancel_restriction(self):
        t = self.reserve()
        self.assertEqual(self.tx(t, "confirm-handover", 1).json()['status'], "AWAITING_CONFIRMATION")
        self.assertEqual(self.tx(t, "cancel").status_code, 409)
        self.assertEqual(self.action(self.conversations[0], f"reservations/{t['reservation_id']}/cancel", 0).status_code, 409)
        self.assertEqual(self.tx(t, "confirm-received").json()['status'], "COMPLETED")

    def test_cancellation_retry_and_conflicting_idempotency(self):
        t = self.reserve(); key = str(uuid.uuid4())
        result = self.tx(t, "cancel", 1, key, reason="CHANGED_PLANS")
        self.assertEqual(result.json()['status'], "CANCELLED", result.text)
        self.assertEqual(self.tx(t, "cancel", 1, key, reason="CHANGED_PLANS").status_code, 200)
        self.assertEqual(self.tx(t, "cancel", 1, key, reason="OTHER").status_code, 409)
        self.assertEqual(self.inventory(), (5, 0, 0))
        self.assertEqual(self.tx(t, "confirm-received").status_code, 409)

    def test_confirmed_expiry_dispute_and_restart(self):
        t = self.reserve(); self.tx(t, "confirm-received")
        with Session(self.engine) as db:
            db.get(ProductReservation, t['reservation_id']).expires_at = datetime.now(timezone.utc) - timedelta(days=4)
            db.get(PurchaseTransaction, t['id']).buyer_confirmed_at = datetime.now(timezone.utc) - timedelta(days=3)
            db.commit()
        for _ in range(2):
            with Session(self.engine) as db:
                expire_due_marketplace_records(db); db.commit()
        self.assertEqual(self.inventory(), (5, 2, 0))
        self.assertEqual(self.db.get(PurchaseTransaction, t['id']).status, "DISPUTED")
        self.assertEqual(len(self.db.scalars(select(TransactionIssue)).all()), 1)
        self.assertEqual(self.tx(t, "resolve", resolution="CANCEL").status_code, 403)
        with patch.dict(os.environ, {"TRANSACTION_RESOLVER_USER_IDS": self.users[3].id}):
            result = self.tx(t, "resolve", 3, resolution="CANCEL")
        self.assertEqual(result.json()['status'], "CANCELLED", result.text)
        self.assertEqual(self.inventory(), (5, 0, 0))

    def test_issue_and_authorized_resolution(self):
        t = self.reserve()
        issue = self.tx(t, "issues", category="NOT_AS_DESCRIBED")
        self.assertEqual(issue.json()['status'], "DISPUTED", issue.text)
        self.assertEqual(self.tx(t, "issues", category="OTHER").status_code, 409)
        self.assertEqual(self.tx(t, "confirm-handover", 1).status_code, 409)
        self.assertEqual(self.inventory(), (5, 2, 0))
        with patch.dict(os.environ, {"TRANSACTION_RESOLVER_USER_IDS": self.users[3].id}):
            result = self.tx(t, "resolve", 3, resolution="COMPLETE")
        self.assertEqual(result.json()['status'], "COMPLETED", result.text)
        self.assertEqual(self.inventory(), (3, 0, 2))
        self.assertEqual(result.json()['timeline'][-1]['detail'], "COMPLETE")

    def test_unconfirmed_expiry(self):
        t = self.reserve()
        with Session(self.engine) as db:
            db.get(ProductReservation, t['reservation_id']).expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
            db.commit()
        self.assertEqual(self.tx(t, "confirm-received").status_code, 409)
        self.assertEqual(self.inventory(), (5, 0, 0))
        self.assertEqual(self.client.get(f"/api/v1/transactions/{t['id']}", headers=self.headers[0]).json()['status'], "EXPIRED")

    def test_sold_out_discovery_and_restock(self):
        t = self.reserve("5"); self.tx(t, "confirm-received"); self.tx(t, "confirm-handover", 1)
        item = self.client.get(f"/api/v1/listings/{self.listing.id}", headers=self.headers[0]).json()
        self.assertEqual((item['status'], item['availability'], item['sold_quantity']), ("sold", "sold_out", "5"))
        nearby = self.client.get("/api/v1/listings/nearby?latitude=12&longitude=77", headers=self.headers[0]).json()
        self.assertNotIn(self.listing.id, [r['id'] for r in nearby])
        restock = self.client.patch(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1], json={"inventory_quantity": "3"})
        self.assertEqual(restock.json()['available_quantity'], "3", restock.text)
        self.assertEqual(restock.json()['status'], "available")

    def test_concurrent_completion_deducts_once(self):
        t = self.reserve(); self.tx(t, "confirm-received")
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(lambda _: self.tx(t, "confirm-handover", 1), range(4)))
        self.assertTrue(all(r.status_code == 200 for r in results), [r.text for r in results])
        self.assertEqual(self.inventory(), (3, 0, 2))

    def test_simultaneous_confirmation_cancellation_expiration(self):
        t = self.reserve()
        def sweep():
            with Session(self.engine) as db:
                expire_due_marketplace_records(db, now=datetime.now(timezone.utc) + timedelta(days=5)); db.commit()
        with ThreadPoolExecutor(max_workers=4) as pool:
            futures = [pool.submit(self.tx, t, "confirm-received"), pool.submit(self.tx, t, "confirm-handover", 1), pool.submit(self.tx, t, "cancel"), pool.submit(sweep)]
            for f in futures: f.result()
        self.db.expire_all()
        item = self.db.get(PurchaseTransaction, t['id']); reservation = self.db.get(ProductReservation, t['reservation_id'])
        unsold, reserved, sold = self.inventory()
        self.assertGreaterEqual(unsold, 0); self.assertGreaterEqual(reserved, 0); self.assertGreaterEqual(sold, 0)
        self.assertEqual(unsold + sold, 5)
        if item.status == "COMPLETED": self.assertEqual((reservation.status, unsold, reserved, sold), ("FULFILLED", 3, 0, 2))
        elif item.status in ("CANCELLED", "EXPIRED"): self.assertEqual((unsold, reserved, sold), (5, 0, 0))
        else: self.assertEqual((reservation.status, unsold, reserved, sold), ("ACTIVE", 5, 2, 0))

    def test_idempotent_migration_preserves_references(self):
        t = self.reserve()
        with patch.object(database, "engine", self.engine), patch.object(database, "SessionLocal", lambda: Session(self.engine)):
            database.migrate_transaction_schema(); database.migrate_transaction_schema()
        self.db.expire_all()
        self.assertEqual(len(self.db.scalars(select(PurchaseTransaction)).all()), 1)
        self.assertIsNone(self.db.execute(text("PRAGMA foreign_key_check")).first())
        self.assertEqual(self.db.get(PurchaseTransaction, t['id']).reservation_id, t['reservation_id'])
    def test_restock_retries_and_simultaneous_completion(self):
        t = self.reserve(); self.tx(t, "confirm-received")
        key = str(uuid.uuid4())
        def restock(actor=1, quantity="3"):
            return self.client.post(f"/api/v1/listings/{self.listing.id}/restock", headers=self.headers[actor],
                json={"idempotency_key": key, "quantity": quantity})
        with ThreadPoolExecutor(max_workers=2) as pool:
            a = pool.submit(restock); b = pool.submit(self.tx, t, "confirm-handover", 1)
            self.assertEqual(a.result().status_code, 200); self.assertEqual(b.result().status_code, 200)
        self.assertEqual(restock().status_code, 200)
        self.assertEqual(restock(quantity="4").status_code, 409)
        self.assertEqual(restock(actor=0).status_code, 404)
        self.assertEqual(self.inventory(), (6, 0, 2))
        self.assertEqual(self.client.patch(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1], json={"quantity_unit": "piece", "inventory_quantity": "6"}).status_code, 409)

    def test_other_product_stays_discoverable_after_sold_out(self):
        t = self.reserve("5")
        other = Listing(id=str(uuid.uuid4()), seller_id=self.users[1].id, title="Pears", category="Produce",
            price=5, inventory_quantity=3, reserved_quantity=0, quantity_unit="piece", latitude=12, longitude=77, status="available")
        self.db.add(other); self.db.commit()
        before = self.client.get("/api/v1/chat/conversations", headers=self.headers[2]).headers['x-marketplace-revision']
        self.tx(t, "confirm-handover", 1); self.tx(t, "confirm-received")
        after = self.client.get("/api/v1/chat/conversations", headers=self.headers[2]).headers['x-marketplace-revision']
        self.assertNotEqual(before, after)
        data = self.client.get("/api/v1/listings/viewport?west=76&south=11&east=78&north=13&center_latitude=12&center_longitude=77", headers=self.headers[2]).json()
        self.assertIn(other.id, [r['id'] for r in data]); self.assertNotIn(self.listing.id, [r['id'] for r in data])

    def test_rollback_leaves_both_confirmations_and_inventory_consistent(self):
        t = self.reserve(); self.tx(t, "confirm-received")
        with patch("app.routers.transactions.audit", side_effect=RuntimeError("simulated interruption")):
            with self.assertRaises(RuntimeError): self.tx(t, "confirm-handover", 1)
        self.assertEqual(self.inventory(), (5, 2, 0))
        item = self.client.get(f"/api/v1/transactions/{t['id']}", headers=self.headers[0]).json()
        self.assertEqual(item['status'], "AWAITING_CONFIRMATION"); self.assertIsNone(item['seller_confirmed_at'])
        self.assertEqual(self.tx(t, "confirm-handover", 1).json()['status'], "COMPLETED")

    def test_active_history_filter_and_deleted_listing_history(self):
        t = self.reserve(); self.tx(t, "confirm-received")
        page = self.client.get("/api/v1/transactions?status=ACTIVE", headers=self.headers[0]).json()
        self.assertEqual(page['items'][0]['id'], t['id'])
        self.tx(t, "confirm-handover", 1)
        removed = self.client.delete(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1])
        self.assertEqual(removed.status_code, 204)
        detail = self.client.get(f"/api/v1/transactions/{t['id']}", headers=self.headers[0])
        self.assertEqual(detail.json()['product_snapshot']['title'], "Fresh Apples")

    def test_completed_issue_does_not_reverse_inventory(self):
        t = self.reserve(); self.tx(t, "confirm-received"); self.tx(t, "confirm-handover", 1)
        self.assertEqual(self.tx(t, "issues", category="PAYMENT_DISAGREEMENT").json()['status'], "COMPLETED")
        with patch.dict(os.environ, {"TRANSACTION_RESOLVER_USER_IDS": self.users[3].id}):
            self.assertEqual(self.tx(t, "resolve", 3, resolution="CANCEL").status_code, 409)
            self.assertEqual(self.tx(t, "resolve", 3, resolution="COMPLETE").status_code, 200)
        self.assertEqual(self.inventory(), (3, 0, 2))

    def test_legacy_check_migration_copies_rows_and_keeps_foreign_keys(self):
        t = self.reserve()
        raw = self.engine.raw_connection()
        try:
            raw.execute("PRAGMA foreign_keys=OFF")
            raw.execute("BEGIN IMMEDIATE")
            ddl = raw.execute("SELECT sql FROM sqlite_master WHERE name='product_reservations'").fetchone()[0]
            indexes = raw.execute("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name='product_reservations' AND sql IS NOT NULL").fetchall()
            raw.execute(ddl.replace("CREATE TABLE product_reservations", "CREATE TABLE legacy_reservations").replace("'ACTIVE','FULFILLED','CANCELLED','EXPIRED'", "'ACTIVE','CANCELLED','EXPIRED'"))
            raw.execute("INSERT INTO legacy_reservations SELECT * FROM product_reservations")
            raw.execute("DROP TABLE product_reservations")
            raw.execute("ALTER TABLE legacy_reservations RENAME TO product_reservations")
            for index in indexes: raw.execute(index[0])
            raw.commit()
        finally:
            raw.execute("PRAGMA foreign_keys=ON"); raw.close()
        with patch.object(database, "engine", self.engine), patch.object(database, "SessionLocal", lambda: Session(self.engine)):
            database.migrate_transaction_schema(); database.migrate_transaction_schema()
        self.assertEqual(self.tx(t, "confirm-received").status_code, 200)
        self.assertEqual(self.tx(t, "confirm-handover", 1).json()['status'], "COMPLETED")
        self.assertEqual(self.inventory(), (3, 0, 2))

    def test_timeout_reviews_even_when_reservation_was_extended(self):
        t = self.reserve(); self.tx(t, "confirm-received")
        with Session(self.engine) as db:
            db.get(PurchaseTransaction, t['id']).buyer_confirmed_at = datetime.now(timezone.utc) - timedelta(days=3)
            db.get(ProductReservation, t['reservation_id']).expires_at = datetime.now(timezone.utc) + timedelta(days=3)
            db.commit()
        with Session(self.engine) as db:
            first = expire_due_marketplace_records(db); db.commit()
            second = expire_due_marketplace_records(db); db.commit()
        self.assertEqual(len(first), 1); self.assertEqual(second, [])
        self.assertEqual(self.inventory(), (5, 2, 0))

    def test_private_notification_payload_and_idempotent_dispatch(self):
        from unittest.mock import MagicMock
        from app.models import PushDevice
        for actor in (0, 1): self.db.add(PushDevice(token=f"device-{actor}", user_id=self.users[actor].id))
        self.db.commit()
        t = self.reserve(); fake = MagicMock(); fake.Message.side_effect = lambda **kwargs: kwargs
        key = str(uuid.uuid4())
        with patch("app.push_notifications._messaging_module", return_value=fake):
            self.tx(t, "confirm-received", key=key); self.tx(t, "confirm-received", key=key)
        self.assertEqual(fake.send.call_count, 2)
        payload = fake.send.call_args.args[0]['data']
        self.assertEqual(payload['conversation_id'], t['conversation_id'])
        self.assertEqual(set(payload), {'kind', 'title', 'body', 'conversation_id', 'event_type', 'event_id'})
        self.assertNotIn('latitude', str(payload)); self.assertNotIn('Fresh Apples', str(payload))

    def test_all_lifecycle_execution_orders_preserve_stock(self):
        from itertools import permutations
        for order in permutations(("buyer", "seller", "cancel", "expire")):
            with self.subTest(order=order):
                case = TransactionTests(methodName="runTest"); case.setUp()
                try:
                    t = case.reserve()
                    for operation in order:
                        if operation == "expire":
                            with Session(case.engine) as db:
                                expire_due_marketplace_records(db, now=datetime.now(timezone.utc) + timedelta(days=5)); db.commit()
                        else:
                            response = case.tx(t, {"buyer": "confirm-received", "seller": "confirm-handover", "cancel": "cancel"}[operation], 1 if operation == "seller" else 0)
                            self.assertIn(response.status_code, (200, 409), response.text)
                    unsold, reserved, sold = case.inventory()
                    self.assertEqual(unsold + sold, 5)
                    self.assertIn((unsold, reserved, sold), ((3, 0, 2), (5, 0, 0), (5, 2, 0)))
                    item = case.db.get(PurchaseTransaction, t['id']); reservation = case.db.get(ProductReservation, t['reservation_id'])
                    if item.status == "COMPLETED": self.assertEqual((reservation.status, sold), ("FULFILLED", 2))
                    if item.status == "DISPUTED": self.assertEqual((reservation.status, reserved), ("ACTIVE", 2))
                    if item.status in ("EXPIRED", "CANCELLED"): self.assertEqual((reserved, sold), (0, 0))
                finally: case.tearDown()

import test_pickups as pickup_fixture

class TransactionPickupTests(unittest.TestCase):
    setUp = pickup_fixture.PickupApiTests.setUp
    tearDown = pickup_fixture.PickupApiTests.tearDown
    envelope = pickup_fixture.PickupApiTests.envelope
    propose = pickup_fixture.PickupApiTests.propose
    action = pickup_fixture.PickupApiTests.action

    def transaction(self):
        return self.client.get(f"/api/v1/chat/conversations/{self.conversation_id}/transactions", headers=self.headers[0]).json()[0]

    def test_cancellation_invalidates_pickups_and_reminders(self):
        from app.models import PickupAppointment, PickupReminder
        appointment = self.propose().json()
        self.action(appointment['id'], "confirm", 1)
        t = self.transaction()
        response = self.client.post(f"/api/v1/transactions/{t['id']}/cancel", headers=self.headers[0], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(response.status_code, 200, response.text)
        self.db.expire_all()
        self.assertEqual(self.db.get(PickupAppointment, appointment['id']).status, "CANCELLED")
        self.assertTrue(all(r.sent_at for r in self.db.scalars(select(PickupReminder)).all()))

    def test_issue_description_is_signed_ciphertext_and_private(self):
        t = self.transaction(); encrypted = self.envelope()
        response = self.client.post(f"/api/v1/transactions/{t['id']}/issues", headers=self.headers[0], json={
            "idempotency_key": str(uuid.uuid4()), "category": "OTHER", "encrypted_description": encrypted})
        self.assertEqual(response.status_code, 200, response.text)
        self.assertEqual(response.json()['issues'][0]['encrypted_description'], encrypted)
        self.assertNotIn('description', response.json()['timeline'][-1])
        self.assertEqual(self.client.get(f"/api/v1/transactions/{t['id']}", headers=self.headers[2]).status_code, 404)

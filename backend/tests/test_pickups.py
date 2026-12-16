"""Pickup state, E2EE envelopes, privacy, extension, and reminder tests."""

import base64
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import os
import tempfile
import unittest
import uuid
from unittest.mock import patch

os.environ.setdefault("DATABASE_URL", "sqlite:///:memory:")
os.environ.setdefault("JWT_SECRET_KEY", "pickup-tests-only-secret-never-use-123456789")

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient
from sqlalchemy import create_engine, event, inspect, select
from sqlalchemy.orm import Session

from app.database import Base, get_db, migrate_pickup_schema
from app.main import app
from app.models import (
    ChatPublicKey, Listing, PickupAppointment, PickupReminder, ProductReservation,
    ReservationExtensionRequest, SharedPickupLocation, User,
)
from app.security import create_access_token


ROOT = "/api/v1/chat/conversations"


class PickupApiTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.engine = create_engine(f"sqlite:///{os.path.join(self.temp.name, 'pickups.db')}",
                                    connect_args={"check_same_thread": False})

        @event.listens_for(self.engine, "connect")
        def sqlite_setup(connection, _):
            connection.execute("PRAGMA foreign_keys=ON")
            connection.execute("PRAGMA busy_timeout=5000")

        Base.metadata.create_all(self.engine)
        self.db = Session(self.engine)
        self.users = [User(id=str(uuid.uuid4()), username=name, display_name=name.title(), password_hash="test-only")
                      for name in ("buyer", "seller", "outsider")]
        self.db.add_all(self.users)
        self.db.flush()
        self.listing = Listing(
            id=str(uuid.uuid4()), seller_id=self.users[1].id, title="Apples", category="Produce",
            price=80, price_minor_units=8_000, currency_code="INR", currency_exponent=2,
            inventory_quantity=5, reserved_quantity=0, quantity_unit="kg",
            latitude=12.123456, longitude=77.654321, pickup_area="Private House 27, Example Street", status="available",
        )
        self.db.add(self.listing)
        self.db.flush()
        self.signers = {}
        for user in self.users[:2]:
            private = ec.generate_private_key(ec.SECP256R1())
            public_der = private.public_key().public_bytes(
                serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
            self.signers[user.id] = private
            self.db.add(ChatPublicKey(user_id=user.id, key_version=1,
                encryption_public_key=base64.b64encode(b"test-encryption-key-32-bytes-long").decode(),
                signing_public_key=base64.b64encode(public_der).decode()))
        self.db.commit()
        self.headers = [{"Authorization": f"Bearer {create_access_token(user.id)[0]}"} for user in self.users]

        def session():
            with Session(self.engine) as db:
                yield db

        app.dependency_overrides[get_db] = session
        self.client = TestClient(app)
        response = self.client.post("/api/v1/chat/conversations", headers=self.headers[0], json={
            "recipient_id": self.users[1].id, "listing_id": self.listing.id,
        })
        self.assertEqual(response.status_code, 201, response.text)
        self.conversation_id = response.json()["id"]
        offer = self.client.post(f"{ROOT}/{self.conversation_id}/offers", headers=self.headers[0], json={
            "idempotency_key": str(uuid.uuid4()), "quantity": "2", "proposed_total_minor": 14_000,
        })
        self.assertEqual(offer.status_code, 201, offer.text)
        reserved = self.client.post(f"{ROOT}/{self.conversation_id}/offers/{offer.json()['id']}/accept",
                                   headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(reserved.status_code, 200, reserved.text)
        self.reservation_id = reserved.json()["id"]

    def tearDown(self):
        self.client.close()
        app.dependency_overrides.clear()
        self.db.close()
        self.engine.dispose()
        self.temp.cleanup()

    def envelope(self, sender_index=0, recipient_index=1, payload_id=None):
        sender, recipient = self.users[sender_index], self.users[recipient_index]
        payload_id = payload_id or str(uuid.uuid4())
        sender_cipher = base64.b64encode(b"\x01" + bytes(range(80))).decode()
        recipient_cipher = base64.b64encode(b"\x01" + bytes(reversed(range(80)))).decode()
        fields = "\n".join(("herebuy-chat-message-v1", self.conversation_id, payload_id,
            sender.id, recipient.id, "1", "1", sender_cipher, recipient_cipher)).encode()
        signature = self.signers[sender.id].sign(fields, ec.ECDSA(hashes.SHA256()))
        return {
            "id": payload_id, "recipient_id": recipient.id,
            "sender_key_version": 1, "recipient_key_version": 1,
            "ciphertext_for_sender": sender_cipher, "ciphertext_for_recipient": recipient_cipher,
            "signature": base64.b64encode(signature).decode(),
        }

    def propose(self, *, sender_index=0, when=None, reschedule_of_id=None, idempotency_key=None, envelope=None):
        payload = {
            "idempotency_key": idempotency_key or str(uuid.uuid4()),
            "scheduled_at": (when or datetime.now(timezone.utc) + timedelta(hours=2)).isoformat(),
            "encrypted_payload": envelope or self.envelope(sender_index, 1 if sender_index == 0 else 0),
        }
        if reschedule_of_id:
            payload["reschedule_of_id"] = reschedule_of_id
        return self.client.post(f"{ROOT}/{self.conversation_id}/reservations/{self.reservation_id}/pickups",
                                headers=self.headers[sender_index], json=payload)

    def action(self, item_id, name, actor_index, key=None):
        return self.client.post(f"{ROOT}/{self.conversation_id}/pickups/{item_id}/{name}",
            headers=self.headers[actor_index], json={"idempotency_key": key or str(uuid.uuid4())})

    def test_proposal_is_encrypted_recipient_authorized_and_confirmation_is_idempotent(self):
        proposed = self.propose()
        self.assertEqual(proposed.status_code, 201, proposed.text)
        item = proposed.json()
        self.assertEqual(item["status"], "PENDING")
        self.assertNotIn("instructions", item)
        self.assertEqual(self.action(item["id"], "confirm", 0).status_code, 403)
        key = str(uuid.uuid4())
        confirmed = self.action(item["id"], "confirm", 1, key)
        self.assertEqual(confirmed.status_code, 200, confirmed.text)
        self.assertEqual(confirmed.json()["status"], "CONFIRMED")
        self.assertEqual(self.action(item["id"], "confirm", 1, key).status_code, 200)
        self.db.expire_all()
        stored = self.db.get(PickupAppointment, item["id"])
        self.assertIsNone(getattr(stored, "instructions", None))
        self.assertEqual(self.db.scalar(select(PickupReminder.minutes_before).where(
            PickupReminder.appointment_id == item["id"], PickupReminder.minutes_before == 15)), 15)
        self.assertEqual(self.db.scalar(select(PickupReminder.minutes_before).where(
            PickupReminder.appointment_id == item["id"], PickupReminder.minutes_before == 60)), 60)

    def test_past_time_after_expiry_and_invalid_signature_are_rejected(self):
        past = self.propose(when=datetime.now(timezone.utc) - timedelta(minutes=1))
        self.assertEqual(past.status_code, 422)
        reservation = self.db.get(ProductReservation, self.reservation_id)
        reservation.expires_at = datetime.now(timezone.utc) + timedelta(minutes=20)
        self.db.commit()
        late = self.propose(when=datetime.now(timezone.utc) + timedelta(hours=1))
        self.assertEqual(late.status_code, 409, late.text)
        bad_envelope = self.envelope()
        bad_envelope["signature"] = base64.b64encode(bytes(64)).decode()
        bad = self.propose(when=datetime.now(timezone.utc) + timedelta(minutes=10), envelope=bad_envelope)
        self.assertEqual(bad.status_code, 422, bad.text)

    def test_reschedule_keeps_original_valid_until_replacement_confirmation(self):
        original = self.propose().json()
        accepted = self.action(original["id"], "confirm", 1)
        self.assertEqual(accepted.status_code, 200, accepted.text)
        replacement = self.propose(when=datetime.now(timezone.utc) + timedelta(hours=3),
                                   reschedule_of_id=original["id"])
        self.assertEqual(replacement.status_code, 201, replacement.text)
        self.db.expire_all()
        self.assertEqual(self.db.get(PickupAppointment, original["id"]).status, "CONFIRMED")
        accepted_new = self.action(replacement.json()["id"], "confirm", 1)
        self.assertEqual(accepted_new.status_code, 200, accepted_new.text)
        self.db.expire_all()
        self.assertEqual(self.db.get(PickupAppointment, original["id"]).status, "SUPERSEDED")
        self.assertEqual(self.db.get(PickupAppointment, replacement.json()["id"]).status, "CONFIRMED")

    def test_concurrent_confirmation_has_one_winner(self):
        proposed = self.propose().json()
        def confirm(_):
            return self.action(proposed["id"], "confirm", 1).status_code
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(confirm, range(2)))
        self.assertEqual(sorted(results), [200, 409])

    def test_missed_proposal_expires_and_cannot_be_confirmed(self):
        proposal = self.propose().json()
        row = self.db.get(PickupAppointment, proposal["id"])
        row.scheduled_at = datetime.now(timezone.utc) - timedelta(seconds=1)
        self.db.commit()
        refreshed = self.client.get(f"{ROOT}/{self.conversation_id}/pickups", headers=self.headers[1])
        self.assertEqual(refreshed.status_code, 200)
        self.assertEqual(next(item for item in refreshed.json() if item["id"] == proposal["id"])["status"], "EXPIRED")
        self.assertEqual(self.action(proposal["id"], "confirm", 1).status_code, 409)

    def test_reservation_expiration_invalidates_confirmed_pickup(self):
        proposal = self.propose().json()
        self.assertEqual(self.action(proposal["id"], "confirm", 1).status_code, 200)
        reservation = self.db.get(ProductReservation, self.reservation_id)
        reservation.expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
        self.db.commit()
        refreshed = self.client.get(f"{ROOT}/{self.conversation_id}/pickups", headers=self.headers[0])
        self.assertEqual(refreshed.status_code, 200)
        self.assertEqual(next(item for item in refreshed.json() if item["id"] == proposal["id"])["status"], "CANCELLED")
        self.db.expire_all()
        self.assertEqual(self.db.get(ProductReservation, self.reservation_id).status, "EXPIRED")

    def test_extensions_require_seller_approval_and_have_a_total_cap(self):
        url = f"{ROOT}/{self.conversation_id}/reservations/{self.reservation_id}/extensions"
        request = self.client.post(url, headers=self.headers[0], json={
            "idempotency_key": str(uuid.uuid4()), "extension_hours": 24,
        })
        self.assertEqual(request.status_code, 201, request.text)
        data = request.json()
        old_expiry = self.db.get(ProductReservation, self.reservation_id).expires_at
        forbidden = self.client.post(f"{ROOT}/{self.conversation_id}/extensions/{data['id']}/approve",
            headers=self.headers[0], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(forbidden.status_code, 403)
        approved = self.client.post(f"{ROOT}/{self.conversation_id}/extensions/{data['id']}/approve",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(approved.status_code, 200, approved.text)
        self.assertEqual(approved.json()["status"], "APPROVED")
        self.db.expire_all()
        self.assertGreater(self.db.get(ProductReservation, self.reservation_id).expires_at, old_expiry)
        beyond_total_cap = self.client.post(url, headers=self.headers[0], json={
            "idempotency_key": str(uuid.uuid4()), "extension_hours": 60,
        })
        self.assertEqual(beyond_total_cap.status_code, 422, beyond_total_cap.text)

    def test_location_sharing_versions_revocation_and_public_privacy(self):
        public = self.client.get(f"/api/v1/listings/{self.listing.id}", headers=self.headers[0]).json()
        self.assertNotEqual((public["latitude"], public["longitude"]),
                            (self.listing.latitude, self.listing.longitude))
        self.assertEqual(public["pickup_area"], "")
        saved_seller = self.client.get(f"/api/v1/listings/{self.listing.id}/private-pickup-point", headers=self.headers[1])
        self.assertEqual(saved_seller.status_code, 200)
        self.assertEqual(saved_seller.json()["latitude"], self.listing.latitude)
        self.assertEqual(self.client.get(f"/api/v1/listings/{self.listing.id}/private-pickup-point",
                                         headers=self.headers[0]).status_code, 403)
        buyer_share = self.client.post(
            f"{ROOT}/{self.conversation_id}/reservations/{self.reservation_id}/pickup-locations",
            headers=self.headers[0], json={"idempotency_key": str(uuid.uuid4()), "source": "MAP",
                                         "encrypted_payload": self.envelope(0, 1)})
        self.assertEqual(buyer_share.status_code, 403)
        path = f"{ROOT}/{self.conversation_id}/reservations/{self.reservation_id}/pickup-locations"
        body = {"idempotency_key": str(uuid.uuid4()), "source": "SAVED", "encrypted_payload": self.envelope(1, 0)}
        first = self.client.post(path, headers=self.headers[1], json=body)
        self.assertEqual(first.status_code, 201, first.text)
        self.assertNotIn("latitude", first.json())
        body2 = {"idempotency_key": str(uuid.uuid4()), "source": "ALTERNATIVE", "encrypted_payload": self.envelope(1, 0)}
        second = self.client.post(path, headers=self.headers[1], json=body2)
        self.assertEqual(second.status_code, 201, second.text)
        self.assertEqual(second.json()["version"], 2)
        history = self.client.get(f"{ROOT}/{self.conversation_id}/pickup-locations", headers=self.headers[0]).json()
        old = next(value for value in history if value["id"] == first.json()["id"])
        self.assertEqual(old["status"], "SUPERSEDED")
        self.assertIsNone(old["ciphertext_for_recipient"])
        revoked = self.client.post(f"{ROOT}/{self.conversation_id}/pickup-locations/{second.json()['id']}/revoke",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(revoked.status_code, 200)
        self.assertEqual(revoked.json()["status"], "REVOKED")
        self.assertIsNone(revoked.json()["ciphertext_for_recipient"])

    def test_reservation_cancellation_invalidates_pickup_and_location(self):
        appointment = self.propose().json()
        self.assertEqual(self.action(appointment["id"], "confirm", 1).status_code, 200)
        location_request = self.client.post(
            f"{ROOT}/{self.conversation_id}/reservations/{self.reservation_id}/pickup-locations",
            headers=self.headers[1], json={"idempotency_key": str(uuid.uuid4()), "source": "MAP",
                                         "encrypted_payload": self.envelope(1, 0)})
        self.assertEqual(location_request.status_code, 201, location_request.text)
        cancelled = self.client.post(f"{ROOT}/{self.conversation_id}/reservations/{self.reservation_id}/cancel",
            headers=self.headers[0], json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(cancelled.status_code, 200, cancelled.text)
        self.db.expire_all()
        self.assertEqual(self.db.get(PickupAppointment, appointment["id"]).status, "CANCELLED")
        self.assertEqual(self.db.get(SharedPickupLocation, location_request.json()["id"]).status, "REVOKED")

    def test_reminder_claim_is_durable_and_duplicate_free(self):
        appointment = self.propose(when=datetime.now(timezone.utc) + timedelta(minutes=30)).json()
        self.assertEqual(self.action(appointment["id"], "confirm", 1).status_code, 200)
        due = datetime.now(timezone.utc) - timedelta(seconds=1)
        row = self.db.scalar(select(PickupReminder).where(
            PickupReminder.appointment_id == appointment["id"], PickupReminder.minutes_before == 15))
        row.due_at = due
        self.db.commit()
        from app.routers import pickups as pickup_router
        session_factory = lambda: Session(self.engine)
        with patch.object(pickup_router, "SessionLocal", session_factory), \
             patch.object(pickup_router, "notify_marketplace_event") as notify:
            self.assertEqual(pickup_router.sweep_pickup_reminders(datetime.now(timezone.utc)), 1)
            self.assertEqual(pickup_router.sweep_pickup_reminders(datetime.now(timezone.utc)), 0)
            self.assertEqual(notify.call_count, 1)

    def test_pickup_migration_is_additive_and_idempotent(self):
        with patch("app.database.engine", self.engine):
            migrate_pickup_schema()
            migrate_pickup_schema()
        names = set(inspect(self.engine).get_table_names())
        self.assertTrue({"pickup_appointments", "reservation_extension_requests",
                         "shared_pickup_locations", "pickup_reminders"}.issubset(names))


if __name__ == "__main__":
    unittest.main()

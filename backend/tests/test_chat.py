"""Chat security/integration tests. Uses only an isolated in-memory SQLite database."""

import base64
import hashlib
from datetime import datetime, timedelta, timezone
import json
import os
import unittest
import uuid
from types import SimpleNamespace
from unittest.mock import Mock, patch

os.environ["DATABASE_URL"] = "sqlite:///:memory:"
os.environ["JWT_SECRET_KEY"] = "chat-tests-only-secret-never-use-in-production-123456789"

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, x25519
from fastapi.testclient import TestClient
from sqlalchemy import create_engine, event, func, inspect, select
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from app.database import Base, get_db
from app import database as database_module
from app import chat_live
from app.main import app
from app.models import ChatAttachment, ChatConversation, ChatDeliveryState, ChatMessage, ChatReport, Listing, PushDevice, User
from app.security import create_access_token

PREFIX = "/api/v1/chat"


def b64(value: bytes) -> str:
    return base64.b64encode(value).decode("ascii")


def key_bundle(version=1):
    signing = ec.generate_private_key(ec.SECP256R1())
    encryption = x25519.X25519PrivateKey.generate().public_key().public_bytes_raw()
    public = {
        "primaryKeyId": 12345,
        "key": [{
            "keyData": {
                "typeUrl": "type.googleapis.com/google.crypto.tink.HpkePublicKey",
                "keyMaterialType": "ASYMMETRIC_PUBLIC",
                "value": b64(bytes.fromhex("12060801100118021a20") + encryption),
            },
            "status": "ENABLED", "keyId": 12345, "outputPrefixType": "TINK",
        }],
    }
    return signing, {
        "key_version": version,
        "encryption_public_key": json.dumps(public),
        "signing_public_key": b64(signing.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)),
    }


class ChatApiTests(unittest.TestCase):
    def setUp(self):
        chat_live.reset_for_tests()
        self.engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)

        @event.listens_for(self.engine, "connect")
        def enforce_foreign_keys(connection, _):
            connection.execute("PRAGMA foreign_keys=ON")

        Base.metadata.create_all(self.engine)
        self.db = Session(self.engine)
        self.users = [User(id=str(uuid.uuid4()), username=name, display_name=name, password_hash="test-only")
                      for name in ("buyer", "seller", "outsider")]
        self.db.add_all(self.users)
        self.db.flush()
        self.listing = Listing(id=str(uuid.uuid4()), seller_id=self.users[1].id, title="Garden chair",
                               category="Home", price=100, latitude=12, longitude=77)
        self.db.add(self.listing)
        self.db.commit()
        self.headers = [{"Authorization": f"Bearer {create_access_token(user.id)[0]}"} for user in self.users]
        self.signers = []

        def session():
            with Session(self.engine) as db:
                yield db

        app.dependency_overrides[get_db] = session
        self.client = TestClient(app)
        for index in range(2):
            signer, payload = key_bundle()
            self.signers.append(signer)
            self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[index], json=payload).status_code, 201)
        response = self.client.post(f"{PREFIX}/conversations", headers=self.headers[0], json={
            "recipient_id": self.users[1].id, "listing_id": self.listing.id})
        self.assertEqual(response.status_code, 201, response.text)
        self.conversation = response.json()["id"]
        self.url = f"{PREFIX}/conversations/{self.conversation}"

    def tearDown(self):
        self.client.close()
        app.dependency_overrides.clear()
        self.db.close()
        self.engine.dispose()
        chat_live.reset_for_tests()

    def envelope(self, sender=0, sender_version=1, recipient_version=1, signer=None, attachment_ids=None):
        recipient = 1 - sender
        payload = {
            "id": str(uuid.uuid4()), "recipient_id": self.users[recipient].id,
            "sender_key_version": sender_version, "recipient_key_version": recipient_version,
            "ciphertext_for_sender": b64(os.urandom(80)), "ciphertext_for_recipient": b64(os.urandom(80)),
        }
        if attachment_ids:
            payload["attachment_ids"] = attachment_ids
        canonical = "\n".join(("herebuy-chat-message-v1", self.conversation, payload["id"],
                               self.users[sender].id, self.users[recipient].id, str(sender_version),
                               str(recipient_version), payload["ciphertext_for_sender"], payload["ciphertext_for_recipient"]))
        if attachment_ids:
            canonical += "\n" + ",".join(attachment_ids)
        payload["signature"] = b64((signer or self.signers[sender]).sign(canonical.encode(), ec.ECDSA(hashes.SHA256())))
        return payload

    def image_envelope(self, message_id, sender=0, media_type="image/jpeg", size_bytes=100):
        recipient = 1 - sender
        sender_cipher, recipient_cipher = os.urandom(96), os.urandom(96)
        payload = {
            "id": str(uuid.uuid4()), "message_id": message_id,
            "recipient_id": self.users[recipient].id, "sender_key_version": 1, "recipient_key_version": 1,
            "media_type": media_type, "size_bytes": size_bytes,
            "ciphertext_for_sender": b64(sender_cipher), "ciphertext_for_recipient": b64(recipient_cipher),
        }
        canonical = "\n".join((
            "herebuy-chat-attachment-v1", self.conversation, payload["id"], message_id,
            self.users[sender].id, self.users[recipient].id, "1", "1", media_type, str(size_bytes),
            hashlib.sha256(sender_cipher).hexdigest(), hashlib.sha256(recipient_cipher).hexdigest(),
        ))
        payload["signature"] = b64(self.signers[sender].sign(canonical.encode(), ec.ECDSA(hashes.SHA256())))
        return payload

    def send(self, payload=None, sender=0):
        return self.client.post(f"{self.url}/messages", headers=self.headers[sender], json=payload or self.envelope(sender))

    def test_ciphertext_round_trip_and_schema_has_no_message_text(self):
        payload = self.envelope()
        sent = self.send(payload)
        self.assertEqual(sent.status_code, 201, sent.text)
        for header in self.headers[:2]:
            messages = self.client.get(f"{self.url}/messages", headers=header).json()["messages"]
            self.assertEqual(messages[0]["ciphertext_for_recipient"], payload["ciphertext_for_recipient"])
        columns = {column["name"] for column in inspect(self.engine).get_columns("chat_messages")}
        self.assertFalse(columns & {"text", "body", "plaintext", "private_key"})
        public = self.client.get(f"{PREFIX}/keys/me", headers=self.headers[0]).json()
        self.assertNotIn("private", json.dumps(public).lower())

    def test_authentication_and_membership_are_required(self):
        self.assertEqual(self.client.get(f"{self.url}/messages").status_code, 401)
        for path in (self.url, f"{self.url}/messages"):
            self.assertEqual(self.client.get(path, headers=self.headers[2]).status_code, 404)
        self.assertEqual(self.send(self.envelope(), sender=2).status_code, 404)
        sent = self.send().json()
        for suffix, payload in (("read", {"message_id": sent["id"]}), ("block", {"blocked": True}), ("report", {"reason": "spam"})):
            self.assertEqual(self.client.post(f"{self.url}/{suffix}", headers=self.headers[2], json=payload).status_code, 404)
        self.assertEqual(self.client.get(f"{PREFIX}/conversations", headers=self.headers[2]).json(), [])

    def test_tampering_forgery_and_wrong_recipient_are_rejected(self):
        payload = self.envelope()
        payload["ciphertext_for_recipient"] = b64(os.urandom(80))
        self.assertEqual(self.send(payload).status_code, 422)
        payload = self.envelope(signer=self.signers[1])
        self.assertEqual(self.send(payload).status_code, 422)
        payload = self.envelope()
        payload["recipient_id"] = self.users[2].id
        self.assertEqual(self.send(payload).status_code, 422)
        self.assertEqual(self.db.scalar(select(func.count()).select_from(ChatMessage)), 0)

    def test_plaintext_and_private_fields_are_rejected(self):
        payload = self.envelope()
        payload["text"] = "Do not accept plaintext"
        self.assertEqual(self.send(payload).status_code, 422)
        _, keys = key_bundle(2)
        keys["private_key"] = "do not accept secrets"
        self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[0], json=keys).status_code, 422)

    def test_public_key_validation_rejects_private_malformed_and_weak_keys(self):
        _, valid = key_bundle(2)
        for invalid in ("not json", "[]", '{"key":[]}', '{"privateKey":"secret"}'):
            with self.subTest(invalid=invalid):
                self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[0], json={**valid, "encryption_public_key": invalid}).status_code, 422)
        for change in ("private", "low_order", "wrong_aead"):
            bundle = json.loads(valid["encryption_public_key"])
            data = bundle["key"][0]["keyData"]
            if change == "private":
                data["keyMaterialType"] = "ASYMMETRIC_PRIVATE"
            elif change == "low_order":
                data["value"] = b64(bytes.fromhex("12060801100118021a20") + bytes(32))
            else:
                raw = bytearray(base64.b64decode(data["value"]))
                raw[7] = 1
                data["value"] = b64(raw)
            self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[0], json={**valid, "encryption_public_key": json.dumps(bundle)}).status_code, 422)

    def test_key_versions_are_immutable_sequential_and_idempotent(self):
        existing = self.client.get(f"{PREFIX}/keys/me", headers=self.headers[0]).json()["keys"][0]
        replay = {key: existing[key] for key in ("key_version", "encryption_public_key", "signing_public_key")}
        self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[0], json=replay).status_code, 201)
        _, replacement = key_bundle()
        self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[0], json=replacement).status_code, 409)
        _, skipped = key_bundle(3)
        self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[0], json=skipped).status_code, 409)

    def test_message_retries_are_idempotent_and_collisions_fail(self):
        payload = self.envelope()
        self.assertEqual(self.send(payload).status_code, 201)
        self.assertEqual(self.send(payload).status_code, 201)
        self.assertEqual(self.db.scalar(select(func.count()).select_from(ChatMessage)), 1)
        collision = self.envelope()
        collision["id"] = payload["id"]
        # Re-sign a different payload using the same message ID.
        canonical = "\n".join(("herebuy-chat-message-v1", self.conversation, collision["id"], self.users[0].id,
                               self.users[1].id, "1", "1", collision["ciphertext_for_sender"], collision["ciphertext_for_recipient"]))
        collision["signature"] = b64(self.signers[0].sign(canonical.encode(), ec.ECDSA(hashes.SHA256())))
        self.assertEqual(self.send(collision).status_code, 409)

    def test_recipient_acknowledgement_erases_payload_but_preserves_idempotency_and_receipts(self):
        payload = self.envelope()
        sent = self.send(payload).json()
        path = f"{self.url}/messages/{sent['id']}"
        before = self.client.get(f"{self.url}/messages", headers=self.headers[1]).json()["messages"][0]
        self.assertTrue(before["payload_available"])
        self.assertEqual(before["ciphertext_for_recipient"], payload["ciphertext_for_recipient"])
        self.assertEqual(self.client.post(f"{path}/acknowledge", headers=self.headers[1], json={
            "durable_local_storage": False}).status_code, 422)
        self.assertEqual(self.client.post(f"{path}/acknowledge", headers=self.headers[2], json={
            "durable_local_storage": True}).status_code, 404)
        self.assertEqual(self.client.post(f"{path}/acknowledge", headers=self.headers[1], json={
            "durable_local_storage": True}).status_code, 204)
        after = self.client.get(f"{self.url}/messages", headers=self.headers[0]).json()["messages"][0]
        self.assertFalse(after["payload_available"])
        self.assertEqual(after["ciphertext_for_sender"], "")
        self.assertIsNotNone(after["delivered_at"])
        self.assertEqual(self.send(payload).status_code, 201)
        stored = self.db.get(ChatMessage, sent["id"])
        self.assertEqual(stored.ciphertext_for_sender, "")
        self.assertTrue(stored.envelope_sha256)

    def test_legacy_message_retry_stays_idempotent_after_first_local_ack(self):
        payload = self.envelope()
        sent = self.send(payload).json()
        stored = self.db.get(ChatMessage, sent["id"])
        stored.envelope_sha256 = None  # Simulates a row created before the additive digest migration.
        self.db.commit()
        response = self.client.post(f"{self.url}/messages/{sent['id']}/acknowledge", headers=self.headers[1], json={
            "durable_local_storage": True
        })
        self.assertEqual(response.status_code, 204)
        self.assertEqual(self.send(payload).status_code, 201)
        self.assertTrue(stored.envelope_sha256)
        self.assertEqual(stored.ciphertext_for_sender, "")

    def test_batch_ack_requires_all_messages_and_is_idempotent(self):
        first = self.send().json()
        second = self.send().json()
        path = f"{self.url}/messages/acknowledge-batch"
        ids = [first["id"], second["id"]]
        self.assertEqual(self.client.post(path, headers=self.headers[1], json={
            "durable_local_storage": True, "message_ids": ids + [str(uuid.uuid4())]
        }).status_code, 404)
        self.assertTrue(all(self.db.get(ChatMessage, item["id"]).ciphertext_for_recipient for item in (first, second)))
        response = self.client.post(path, headers=self.headers[1], json={
            "durable_local_storage": True, "message_ids": ids
        })
        self.assertEqual(response.status_code, 204, response.text)
        self.assertEqual(self.client.post(path, headers=self.headers[1], json={
            "durable_local_storage": True, "message_ids": ids
        }).status_code, 204)
        self.assertTrue(all(not self.db.get(ChatMessage, item["id"]).ciphertext_for_recipient for item in (first, second)))

    def test_batch_ack_only_marks_persisted_message_ids_delivered(self):
        first = self.send().json()
        second = self.send().json()
        response = self.client.post(f"{self.url}/messages/acknowledge-batch", headers=self.headers[1], json={
            "durable_local_storage": True, "message_ids": [second["id"]]
        })
        self.assertEqual(response.status_code, 204, response.text)
        self.assertIsNone(self.db.get(ChatMessage, first["id"]).delivered_at)
        self.assertIsNotNone(self.db.get(ChatMessage, second["id"]).delivered_at)
        conversation = self.client.get(self.url, headers=self.headers[0]).json()
        self.assertIsNone(conversation["peer_delivered_message_id"])
        self.assertEqual(self.client.post(f"{self.url}/messages/acknowledge-batch", headers=self.headers[1], json={
            "durable_local_storage": True, "message_ids": [first["id"]]
        }).status_code, 204)
        conversation = self.client.get(self.url, headers=self.headers[0]).json()
        self.assertEqual(conversation["peer_delivered_message_id"], second["id"])

    def test_crash_before_local_commit_leaves_message_available_for_redelivery(self):
        sent = self.send().json()
        # Simulate process death after the GET but before the local Room transaction commits.
        first_delivery = self.client.get(f"{self.url}/messages", headers=self.headers[1]).json()["messages"][0]
        self.assertEqual(first_delivery["id"], sent["id"])
        redelivery = self.client.get(f"{self.url}/messages", headers=self.headers[1]).json()["messages"][0]
        self.assertTrue(redelivery["payload_available"])
        self.assertEqual(redelivery["ciphertext_for_recipient"], sent["ciphertext_for_recipient"])

    def test_expired_undelivered_payload_is_erased_and_not_marked_delivered(self):
        sent = self.send().json()
        message = self.db.get(ChatMessage, sent["id"])
        message.payload_expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
        self.db.commit()
        with patch("app.chat_retention.SessionLocal", lambda: Session(self.engine)):
            sweep = __import__("app.chat_retention", fromlist=["sweep_expired_chat_payloads"]).sweep_expired_chat_payloads
            counts = sweep()
            second_sweep = sweep()
        self.assertEqual(counts[0], 1)
        self.assertEqual(second_sweep, (0, 0))
        self.assertIsNone(message.delivered_at)
        self.assertIsNotNone(message.payload_expired_at)
        public = self.client.get(f"{self.url}/messages", headers=self.headers[1]).json()["messages"][0]
        self.assertFalse(public["payload_available"])
        self.assertIsNotNone(public["payload_expired_at"])

    def test_attachment_acknowledgement_is_separate_from_message_ack(self):
        image = self.image_envelope(str(uuid.uuid4()))
        uploaded = self.client.post(f"{self.url}/attachments", headers=self.headers[0], json=image)
        self.assertEqual(uploaded.status_code, 201, uploaded.text)
        attachment_id = uploaded.json()["id"]
        get_path = f"{self.url}/attachments/{attachment_id}"
        before = self.client.get(get_path, headers=self.headers[1]).json()
        self.assertTrue(before["payload_available"])
        self.assertEqual(self.client.post(f"{get_path}/acknowledge", headers=self.headers[1], json={
            "durable_local_storage": True}).status_code, 204)
        after = self.client.get(get_path, headers=self.headers[0]).json()
        self.assertFalse(after["payload_available"])
        self.assertEqual(after["ciphertext"], "")

    def test_expired_attachment_is_cleaned_without_changing_message_delivery(self):
        image = self.image_envelope(str(uuid.uuid4()))
        uploaded = self.client.post(f"{self.url}/attachments", headers=self.headers[0], json=image)
        self.assertEqual(uploaded.status_code, 201, uploaded.text)
        attachment_id = uploaded.json()["id"]
        attachment = self.db.get(ChatAttachment, attachment_id)
        attachment.payload_expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
        self.db.commit()
        with patch("app.chat_retention.SessionLocal", lambda: Session(self.engine)):
            __import__("app.chat_retention", fromlist=["sweep_expired_chat_payloads"]).sweep_expired_chat_payloads()
        public = self.client.get(f"{self.url}/attachments/{attachment_id}", headers=self.headers[1]).json()
        self.assertFalse(public["payload_available"])
        self.assertIsNotNone(public["payload_expired_at"])

    def test_new_messages_reject_superseded_keys_but_old_retries_work(self):
        old = self.envelope()
        self.assertEqual(self.send(old).status_code, 201)
        _, new_key = key_bundle(2)
        self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[1], json=new_key).status_code, 201)
        self.assertEqual(self.send().status_code, 409)
        self.assertEqual(self.send(old).status_code, 201)
        self.assertEqual(self.send(self.envelope(recipient_version=2)).status_code, 201)
        _, new_sender = key_bundle(2)
        self.assertEqual(self.client.post(f"{PREFIX}/keys/me", headers=self.headers[0], json=new_sender).status_code, 201)
        self.assertEqual(self.send(self.envelope(recipient_version=2)).status_code, 409)

    def test_read_state_unread_count_and_bilateral_blocking(self):
        first, second = self.send().json(), self.send().json()
        self.assertEqual(self.client.get(self.url, headers=self.headers[1]).json()["unread_count"], 2)
        for message in (second, first):
            self.assertEqual(self.client.post(f"{self.url}/read", headers=self.headers[1], json={"message_id": message["id"]}).status_code, 204)
        self.assertEqual(self.client.get(self.url, headers=self.headers[1]).json()["unread_count"], 0)
        self.assertEqual(self.client.get(self.url, headers=self.headers[0]).json()["peer_read_message_id"], second["id"])
        response = self.client.post(f"{self.url}/block", headers=self.headers[1], json={"blocked": True})
        self.assertEqual(response.status_code, 200)
        self.assertEqual(self.send().status_code, 403)
        self.assertEqual(self.send(self.envelope(sender=1), sender=1).status_code, 403)
        self.client.post(f"{self.url}/block", headers=self.headers[0], json={"blocked": False})
        self.assertEqual(self.send().status_code, 403)
        self.client.post(f"{self.url}/block", headers=self.headers[1], json={"blocked": False})
        self.assertEqual(self.send().status_code, 201)

    def test_delivery_and_read_receipts_are_acknowledged_and_monotonic(self):
        first = self.send().json()
        second = self.send().json()
        recipient_headers = self.headers[1]
        self.assertEqual(self.client.post(f"{self.url}/messages/{second['id']}/delivered", headers=recipient_headers).status_code, 204)
        conversation = self.client.get(self.url, headers=self.headers[0]).json()
        self.assertIsNone(conversation["peer_delivered_message_id"])
        self.assertEqual(self.client.post(f"{self.url}/messages/{first['id']}/delivered", headers=recipient_headers).status_code, 204)
        conversation = self.client.get(self.url, headers=self.headers[0]).json()
        self.assertEqual(conversation["peer_delivered_message_id"], second["id"])
        self.assertEqual(self.client.post(f"{self.url}/messages/{second['id']}/delivered", headers=self.headers[0]).status_code, 404)
        self.assertEqual(self.client.post(f"{self.url}/messages/{second['id']}/delivered", headers=self.headers[2]).status_code, 404)
        self.assertEqual(self.client.post(f"{self.url}/read", headers=recipient_headers, json={"message_id": second["id"]}).status_code, 204)
        self.assertEqual(self.client.post(f"{self.url}/read", headers=recipient_headers, json={"message_id": first["id"]}).status_code, 204)
        conversation = self.client.get(self.url, headers=self.headers[0]).json()
        self.assertEqual(conversation["peer_read_message_id"], second["id"])
        statuses = self.db.query(ChatMessage).all()
        self.assertTrue(all(item.delivered_at is not None and item.read_at is not None for item in statuses))

    def test_encrypted_image_upload_access_and_message_binding(self):
        image_id = str(uuid.uuid4())
        message = self.envelope(attachment_ids=[image_id])
        upload = self.image_envelope(message["id"])
        upload["id"] = image_id
        sender_bytes = base64.b64decode(upload["ciphertext_for_sender"])
        recipient_bytes = base64.b64decode(upload["ciphertext_for_recipient"])
        canonical = "\n".join(("herebuy-chat-attachment-v1", self.conversation, image_id, message["id"],
            self.users[0].id, self.users[1].id, "1", "1", "image/jpeg", str(upload["size_bytes"]),
            hashlib.sha256(sender_bytes).hexdigest(), hashlib.sha256(recipient_bytes).hexdigest()))
        upload["signature"] = b64(self.signers[0].sign(canonical.encode(), ec.ECDSA(hashes.SHA256())))
        path = f"{self.url}/attachments"
        created = self.client.post(path, headers=self.headers[0], json=upload)
        self.assertEqual(created.status_code, 201, created.text)
        self.assertEqual(created.json()["ciphertext"], upload["ciphertext_for_sender"])
        self.assertNotIn("ciphertext_for_recipient", created.json())
        sent = self.send(message)
        self.assertEqual(sent.status_code, 201, sent.text)
        fetched = self.client.get(f"{path}/{image_id}", headers=self.headers[1])
        self.assertEqual(fetched.status_code, 200, fetched.text)
        self.assertEqual(fetched.json()["ciphertext"], upload["ciphertext_for_recipient"])
        self.assertNotIn("ciphertext_for_sender", fetched.json())
        listed = self.client.get(f"{self.url}/messages", headers=self.headers[0]).json()["messages"][0]
        self.assertEqual(listed["attachment_ids"], [image_id])
        self.assertEqual(self.client.get(f"{path}/{image_id}", headers=self.headers[2]).status_code, 404)
        self.assertEqual(self.client.post(path, headers=self.headers[2], json=upload).status_code, 404)
        self.assertEqual(self.client.delete(f"{path}/{image_id}", headers=self.headers[0]).status_code, 409)
        invalid_type = self.image_envelope(str(uuid.uuid4()), media_type="text/plain")
        self.assertEqual(self.client.post(path, headers=self.headers[0], json=invalid_type).status_code, 422)

    def test_presence_privacy_multi_device_and_transient_typing(self):
        first_device, second_device = str(uuid.uuid4()), str(uuid.uuid4())
        for session_id in (first_device, second_device):
            response = self.client.put(f"{PREFIX}/presence/session", headers=self.headers[1],
                                       json={"session_id": session_id, "active": True})
            self.assertEqual(response.status_code, 204, response.text)
        self.assertEqual(self.client.put(f"{PREFIX}/presence/session", headers=self.headers[1],
                                         json={"session_id": first_device, "active": False}).status_code, 204)
        self.assertTrue(self.client.get(self.url, headers=self.headers[0]).json()["peer_online"])
        self.assertEqual(self.client.put(f"{self.url}/typing", headers=self.headers[1], json={"typing": True}).status_code, 204)
        self.assertTrue(self.client.get(self.url, headers=self.headers[0]).json()["peer_typing"])
        self.assertEqual(self.client.put(f"{self.url}/typing", headers=self.headers[1], json={"typing": False}).status_code, 204)
        self.assertFalse(self.client.get(self.url, headers=self.headers[0]).json()["peer_typing"])
        self.assertEqual(self.client.put(f"{PREFIX}/presence/privacy", headers=self.headers[1],
                                         json={"hide_presence": True}).status_code, 200)
        live = self.client.get(self.url, headers=self.headers[0]).json()
        self.assertFalse(live["peer_online"])
        self.assertIsNone(live["peer_last_seen_at"])
        self.assertEqual(self.client.put(f"{PREFIX}/presence/session", headers=self.headers[1],
                                         json={"session_id": second_device, "active": False}).status_code, 204)
        self.assertEqual(self.client.put(f"{PREFIX}/presence/privacy", headers=self.headers[1],
                                         json={"hide_presence": False}).status_code, 200)
        self.assertIsNotNone(self.client.get(self.url, headers=self.headers[0]).json()["peer_last_seen_at"])

    def test_image_upload_rate_limit(self):
        for _ in range(12):
            payload = self.image_envelope(str(uuid.uuid4()))
            response = self.client.post(f"{self.url}/attachments", headers=self.headers[0], json=payload)
            self.assertEqual(response.status_code, 201, response.text)
        limited = self.client.post(f"{self.url}/attachments", headers=self.headers[0],
                                   json=self.image_envelope(str(uuid.uuid4())))
        self.assertEqual(limited.status_code, 429)
        self.assertEqual(limited.headers.get("retry-after"), "60")

    def test_ephemeral_typing_expiry_and_presence_ttl(self):
        base = 100.0
        chat_live.set_session(self.users[1].id, "device", True, now=base)
        chat_live.set_typing(self.conversation, self.users[1].id, True, now=base)
        self.assertTrue(chat_live.is_typing(self.conversation, self.users[1].id, now=base + 1))
        self.assertFalse(chat_live.is_typing(self.conversation, self.users[1].id, now=base + 8))
        expired = chat_live.expire(now=base + 80)
        self.assertIn(self.users[1].id, expired)
        self.assertFalse(chat_live.is_online(self.users[1].id))

    def test_listing_delete_preserves_encrypted_history(self):
        self.assertEqual(self.send().status_code, 201)
        response = self.client.delete(f"/api/v1/listings/{self.listing.id}", headers=self.headers[1])
        self.assertEqual(response.status_code, 204, response.text)
        history = self.client.get(f"{self.url}/messages", headers=self.headers[0])
        self.assertEqual(len(history.json()["messages"]), 1)
        conversation = self.client.get(f"{PREFIX}/conversations", headers=self.headers[0]).json()[0]
        self.assertIsNone(conversation["listing_id"])
        self.assertEqual(self.send().status_code, 201)

    def test_conversation_requires_correct_listing_seller(self):
        for peer, listing in ((self.users[0].id, self.listing.id), (self.users[2].id, self.listing.id), (self.users[1].id, str(uuid.uuid4()))):
            response = self.client.post(f"{PREFIX}/conversations", headers=self.headers[0], json={"recipient_id": peer, "listing_id": listing})
            self.assertIn(response.status_code, (404, 422))
        replay = self.client.post(f"{PREFIX}/conversations", headers=self.headers[0], json={"recipient_id": self.users[1].id, "listing_id": self.listing.id})
        self.assertEqual(replay.json()["id"], self.conversation)

    def test_buying_and_selling_roles_persist_and_metadata_has_no_coordinates(self):
        buyer_view = self.client.get(f"{PREFIX}/conversations", headers=self.headers[0]).json()[0]
        seller_view = self.client.get(f"{PREFIX}/conversations", headers=self.headers[1]).json()[0]
        self.assertEqual((buyer_view["buyer_id"], buyer_view["seller_id"]), (self.users[0].id, self.users[1].id))
        self.assertEqual((seller_view["buyer_id"], seller_view["seller_id"]), (self.users[0].id, self.users[1].id))
        self.assertNotIn("latitude", buyer_view)
        self.assertNotIn("longitude", buyer_view)

        second_listing = Listing(id=str(uuid.uuid4()), seller_id=self.users[2].id, title="Desk lamp",
                                 category="Home", price=40, latitude=13, longitude=78)
        self.db.add(second_listing)
        self.db.commit()
        second = self.client.post(f"{PREFIX}/conversations", headers=self.headers[1], json={
            "recipient_id": self.users[2].id, "listing_id": second_listing.id})
        self.assertEqual(second.status_code, 201, second.text)
        self.assertEqual((second.json()["buyer_id"], second.json()["seller_id"]), (self.users[1].id, self.users[2].id))
        seller_inbox = self.client.get(f"{PREFIX}/conversations", headers=self.headers[1]).json()
        self.assertEqual(len(seller_inbox), 2)
        self.assertEqual({item["buyer_id"] == self.users[1].id for item in seller_inbox}, {False, True})

    def test_owner_cannot_enquire_about_own_listing(self):
        response = self.client.post(f"{PREFIX}/conversations", headers=self.headers[1], json={
            "recipient_id": self.users[1].id, "listing_id": self.listing.id})
        self.assertEqual(response.status_code, 422)

    def test_products_from_same_seller_share_one_chat_with_enquiry_history(self):
        second_listing = Listing(id=str(uuid.uuid4()), seller_id=self.users[1].id, title="Desk lamp",
                                 category="Home", price=40, latitude=13, longitude=78)
        self.db.add(second_listing)
        self.db.commit()
        first_message = self.envelope()
        self.assertEqual(self.client.post(f"{self.url}/messages", headers=self.headers[0], json=first_message).status_code, 201)
        response = self.client.post(f"{PREFIX}/conversations", headers=self.headers[0], json={
            "recipient_id": self.users[1].id, "listing_id": second_listing.id})
        self.assertEqual(response.status_code, 201, response.text)
        self.assertEqual(response.json()["id"], self.conversation)
        self.assertEqual(response.json()["listing_id"], second_listing.id)
        self.assertEqual({e["listing_id"] for e in response.json()["listing_enquiries"]}, {self.listing.id, second_listing.id})
        for headers in self.headers[:2]:
            inbox = self.client.get(f"{PREFIX}/conversations", headers=headers).json()
            self.assertEqual(len(inbox), 1)
        self.assertEqual(self.client.get(f"{self.url}/messages", headers=self.headers[1]).json()["messages"][0]["signature"], first_message["signature"])

    def test_legacy_threads_share_history_without_changing_signed_envelopes(self):
        original_id = self.conversation
        canonical_message = self.envelope()
        self.assertEqual(self.client.post(f"{self.url}/messages", headers=self.headers[0], json=canonical_message).status_code, 201)
        legacy = ChatConversation(conversation_key="legacy-product-key", participant_a_id=self.users[0].id,
            participant_b_id=self.users[1].id, buyer_id=self.users[0].id, seller_id=self.users[1].id)
        self.db.add(legacy)
        self.db.commit()
        self.conversation = legacy.id
        legacy_message = self.envelope()
        self.assertEqual(self.client.post(f"{PREFIX}/conversations/{legacy.id}/messages", headers=self.headers[0], json=legacy_message).status_code, 201)
        self.conversation = original_id
        inbox = self.client.get(f"{PREFIX}/conversations", headers=self.headers[1]).json()
        self.assertEqual(len(inbox), 1)
        self.assertEqual(set(inbox[0]["history_conversation_ids"]), {original_id, legacy.id})
        self.assertEqual(inbox[0]["unread_count"], 2)
        messages = self.client.get(f"{self.url}/messages", headers=self.headers[1]).json()["messages"]
        self.assertEqual([m["conversation_id"] for m in messages], [original_id, legacy.id])
        self.assertEqual(messages[1]["signature"], legacy_message["signature"])
        after = self.client.get(f"{self.url}/messages?after={canonical_message['id']}", headers=self.headers[1]).json()["messages"]
        self.assertEqual([m["id"] for m in after], [legacy_message["id"]])
        read = self.client.post(f"{self.url}/read", headers=self.headers[1], json={"message_id": legacy_message["id"]})
        self.assertIn(read.status_code, (200, 204), read.text)
        self.assertEqual(self.client.get(f"{PREFIX}/conversations", headers=self.headers[1]).json()[0]["unread_count"], 0)
        self.assertEqual(self.client.get(f"{self.url}/messages", headers=self.headers[2]).status_code, 404)

    def test_message_rate_limit_is_per_authenticated_sender(self):
        for _ in range(30):
            self.assertEqual(self.send().status_code, 201)
        limited = self.send()
        self.assertEqual(limited.status_code, 429)
        self.assertEqual(limited.headers.get("retry-after"), "60")

    def test_chat_push_is_recipient_only_and_respects_preview_setting(self):
        self.db.add_all([
            PushDevice(token="sender-token-" + "a" * 24, user_id=self.users[0].id, show_chat_previews=True),
            PushDevice(token="private-token-" + "b" * 24, user_id=self.users[1].id, show_chat_previews=False),
            PushDevice(token="preview-token-" + "c" * 24, user_id=self.users[1].id, show_chat_previews=True),
        ])
        self.db.commit()
        fake_messaging = SimpleNamespace(
            Message=lambda **kwargs: kwargs,
            AndroidConfig=lambda **kwargs: kwargs,
            send=Mock(),
        )
        with patch("app.push_notifications._messaging_module", return_value=fake_messaging):
            sent = self.send()
        self.assertEqual(sent.status_code, 201, sent.text)
        self.assertEqual(fake_messaging.send.call_count, 2)
        pushes = [call.args[0] for call in fake_messaging.send.call_args_list]
        self.assertEqual({push["token"] for push in pushes}, {"private-token-" + "b" * 24, "preview-token-" + "c" * 24})
        by_token = {push["token"]: push["data"] for push in pushes}
        self.assertEqual(by_token["private-token-" + "b" * 24]["body"], "You have a new encrypted message.")
        self.assertIn(self.users[0].display_name, by_token["preview-token-" + "c" * 24]["title"])
        self.assertIn(self.listing.title, by_token["preview-token-" + "c" * 24]["body"])
        for data in by_token.values():
            self.assertNotIn("text", data)
            self.assertNotIn("ciphertext", data)

    def test_pagination_uses_both_timestamp_and_id_without_gaps(self):
        timestamp = datetime(2026, 1, 1, tzinfo=timezone.utc)
        for index in range(105):
            self.db.add(ChatMessage(id=str(uuid.UUID(int=index + 1)), conversation_id=self.conversation,
                        sender_id=self.users[0].id, recipient_id=self.users[1].id, sender_key_version=1,
                        recipient_key_version=1, ciphertext_for_sender="opaque", ciphertext_for_recipient="opaque", signature="opaque", created_at=timestamp))
        self.db.commit()
        newest = self.client.get(f"{self.url}/messages", headers=self.headers[0]).json()["messages"]
        self.assertEqual(len(newest), 100)
        older = self.client.get(f"{self.url}/messages?before={newest[0]['id']}", headers=self.headers[0]).json()["messages"]
        self.assertEqual(len(older), 5)
        newer = self.client.get(f"{self.url}/messages?after={older[-1]['id']}", headers=self.headers[0]).json()["messages"]
        self.assertEqual([message["id"] for message in newer], [message["id"] for message in newest])
        self.assertEqual(self.client.get(f"{self.url}/messages?after={older[0]['id']}&before={newest[0]['id']}", headers=self.headers[0]).status_code, 422)

    def seed_paged_history(self, count, conversation_ids=None):
        ids = []
        conversations = conversation_ids or [self.conversation]
        for index in range(count):
            message_id = str(uuid.UUID(int=index + 1))
            ids.append(message_id)
            self.db.add(ChatMessage(id=message_id, conversation_id=conversations[index % len(conversations)],
                sender_id=self.users[0].id, recipient_id=self.users[1].id, sender_key_version=1,
                recipient_key_version=1, ciphertext_for_sender="opaque", ciphertext_for_recipient="opaque",
                signature="opaque", created_at=datetime(2026, 1, 1, tzinfo=timezone.utc) + timedelta(seconds=index // 3)))
        self.db.commit()
        return ids

    def test_latest_page_and_scrolling_back_cover_history_once(self):
        ids = self.seed_paged_history(95)
        page = self.client.get(f"{self.url}/messages?limit=30", headers=self.headers[0]).json()
        self.assertEqual([m["id"] for m in page["messages"]], ids[-30:])
        self.assertTrue(page["has_more"])
        collected = [m["id"] for m in page["messages"]]
        sizes = [len(collected)]
        while page["has_more"]:
            page = self.client.get(f"{self.url}/messages", headers=self.headers[0],
                params={"limit": 30, "before": collected[0]}).json()
            older = [m["id"] for m in page["messages"]]
            self.assertFalse(set(older) & set(collected))
            collected = older + collected
            sizes.append(len(older))
        self.assertEqual(sizes, [30, 30, 30, 5])
        self.assertEqual(collected, ids)
        empty = self.client.get(f"{self.url}/messages?limit=30&before={ids[0]}", headers=self.headers[0]).json()
        self.assertEqual(empty, {"messages": [], "has_more": False})
        reopened = self.client.get(f"{self.url}/messages?limit=30", headers=self.headers[0]).json()
        self.assertEqual([m["id"] for m in reopened["messages"]], ids[-30:])

    def test_paging_new_messages_does_not_skip_a_burst(self):
        ids = self.seed_paged_history(71)
        cursor = ids[0]
        collected = []
        for expected_size, more in [(30, True), (30, True), (10, False)]:
            page = self.client.get(f"{self.url}/messages", headers=self.headers[1],
                params={"limit": 30, "after": cursor}).json()
            self.assertEqual(len(page["messages"]), expected_size)
            self.assertEqual(page["has_more"], more)
            collected.extend(m["id"] for m in page["messages"])
            cursor = collected[-1]
        self.assertEqual(collected, ids[1:])

    def test_exact_page_and_empty_chat_report_no_more_history(self):
        empty = self.client.get(f"{self.url}/messages?limit=30", headers=self.headers[0]).json()
        self.assertEqual(empty, {"messages": [], "has_more": False})
        ids = self.seed_paged_history(60)
        latest = self.client.get(f"{self.url}/messages?limit=30", headers=self.headers[0]).json()
        self.assertTrue(latest["has_more"])
        oldest = self.client.get(f"{self.url}/messages?limit=30&before={ids[30]}", headers=self.headers[0]).json()
        self.assertEqual([m["id"] for m in oldest["messages"]], ids[:30])
        self.assertFalse(oldest["has_more"])

    def test_small_pages_merge_legacy_threads_in_order(self):
        legacy = ChatConversation(conversation_key="pagination-legacy", participant_a_id=self.users[0].id,
            participant_b_id=self.users[1].id, buyer_id=self.users[0].id, seller_id=self.users[1].id)
        self.db.add(legacy)
        self.db.commit()
        ids = self.seed_paged_history(60, [self.conversation, legacy.id])
        latest = self.client.get(f"{self.url}/messages?limit=30", headers=self.headers[0]).json()
        older = self.client.get(f"{PREFIX}/conversations/{legacy.id}/messages?limit=30&before={ids[30]}",
            headers=self.headers[1]).json()
        self.assertEqual([m["id"] for m in older["messages"] + latest["messages"]], ids)
        self.assertFalse(older["has_more"])

    def test_pagination_validates_page_size_and_cursor_membership(self):
        for limit in (0, -1, 101):
            with self.subTest(limit=limit):
                self.assertEqual(self.client.get(f"{self.url}/messages?limit={limit}", headers=self.headers[0]).status_code, 422)
        ids = self.seed_paged_history(2)
        self.assertEqual(len(self.client.get(f"{self.url}/messages?limit=1", headers=self.headers[0]).json()["messages"]), 1)
        self.assertEqual(self.client.get(f"{self.url}/messages?limit=30", headers=self.headers[2]).status_code, 404)
        for direction in ("before", "after"):
            self.assertEqual(self.client.get(f"{self.url}/messages?limit=30&{direction}={uuid.uuid4()}",
                headers=self.headers[0]).status_code, 422)
        other = ChatConversation(conversation_key="pagination-other", participant_a_id=self.users[0].id,
            participant_b_id=self.users[2].id)
        self.db.add(other)
        self.db.commit()
        self.assertEqual(self.client.get(f"{PREFIX}/conversations/{other.id}/messages?before={ids[0]}",
            headers=self.headers[0]).status_code, 422)

    def test_report_stores_only_explicitly_selected_message_evidence(self):
        response = self.client.post(f"{self.url}/report", headers=self.headers[0], json={"reason": "fraud"})
        self.assertEqual(response.status_code, 201)
        self.assertEqual(self.db.get(ChatReport, response.json()["id"]).reason, "fraud")
        self.assertEqual(self.client.post(f"{self.url}/report", headers=self.headers[0], json={"reason": "fraud", "message_text": "private"}).status_code, 422)
        message = self.send().json()
        submitted = self.client.post(f"{self.url}/report", headers=self.headers[1], json={
            "reason": "harassment",
            "evidence": [{"message_id": message["id"], "text": "Only the message I chose"}],
        })
        self.assertEqual(submitted.status_code, 201, submitted.text)
        record = self.db.get(ChatReport, submitted.json()["id"])
        self.assertEqual(record.selected_evidence[0]["message_id"], message["id"])
        self.assertEqual(record.selected_evidence[0]["text"], "Only the message I chose")
        self.assertEqual(self.client.post(f"{self.url}/report", headers=self.headers[2], json={
            "reason": "harassment",
            "evidence": [{"message_id": message["id"], "text": "forged"}],
        }).status_code, 404)


class ChatSchemaMigrationTests(unittest.TestCase):
    def test_existing_chat_tables_gain_role_and_preview_columns(self):
        engine = create_engine("sqlite://")
        buyer, seller, listing, conversation = [str(uuid.uuid4()) for _ in range(4)]
        with engine.begin() as connection:
            connection.exec_driver_sql("CREATE TABLE users (id VARCHAR(36) PRIMARY KEY)")
            connection.exec_driver_sql("CREATE TABLE listings (id VARCHAR(36) PRIMARY KEY, seller_id VARCHAR(36) NOT NULL)")
            connection.exec_driver_sql("""
                CREATE TABLE chat_conversations (
                    id VARCHAR(36) PRIMARY KEY, conversation_key VARCHAR(64) NOT NULL,
                    participant_a_id VARCHAR(36) NOT NULL, participant_b_id VARCHAR(36) NOT NULL,
                    listing_id VARCHAR(36), created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL
                )
            """)
            connection.exec_driver_sql("""
                CREATE TABLE chat_messages (
                    id VARCHAR(36) PRIMARY KEY, sender_id VARCHAR(36) NOT NULL, created_at DATETIME NOT NULL
                )
            """)
            connection.exec_driver_sql("""
                CREATE TABLE push_devices (
                    token VARCHAR(512) PRIMARY KEY, user_id VARCHAR(36) NOT NULL,
                    latitude FLOAT, longitude FLOAT, radius_meters INTEGER NOT NULL,
                    updated_at DATETIME NOT NULL
                )
            """)
            connection.exec_driver_sql("INSERT INTO users (id) VALUES (?), (?)", (buyer, seller))
            connection.exec_driver_sql("INSERT INTO listings (id, seller_id) VALUES (?, ?)", (listing, seller))
            connection.exec_driver_sql(
                "INSERT INTO chat_conversations VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                (conversation, "unique", buyer, seller, listing),
            )
            connection.exec_driver_sql(
                "INSERT INTO push_devices VALUES (?, ?, NULL, NULL, 5000, CURRENT_TIMESTAMP)",
                ("device-token", buyer),
            )

        original_engine = database_module.engine
        database_module.engine = engine
        try:
            database_module.migrate_chat_schema()
            database_module.migrate_chat_schema()
        finally:
            database_module.engine = original_engine

        with engine.connect() as connection:
            migrated = connection.exec_driver_sql(
                "SELECT buyer_id, seller_id FROM chat_conversations WHERE id = ?", (conversation,)
            ).one()
            self.assertEqual(tuple(migrated), (buyer, seller))
            preference = connection.exec_driver_sql("SELECT show_chat_previews FROM push_devices WHERE token = ?", ("device-token",)).scalar_one()
            self.assertEqual(preference, 0)
            indexes = {item["name"] for item in inspect(connection).get_indexes("chat_messages")}
            self.assertIn("ix_chat_messages_sender_created", indexes)
            user_columns = {item["name"] for item in inspect(connection).get_columns("users")}
            self.assertTrue({"hide_presence", "last_seen_at"}.issubset(user_columns))
            message_columns = {item["name"] for item in inspect(connection).get_columns("chat_messages")}
            self.assertTrue({"attachment_ids", "delivered_at", "read_at", "envelope_sha256",
                             "payload_expires_at", "payload_purged_at", "payload_expired_at"}.issubset(message_columns))
        engine.dispose()

if __name__ == "__main__":
    unittest.main()

"""Phase 4A regressions: completed reads and bilateral blocking of direct APIs."""
import os
import uuid
from unittest.mock import patch
import unittest

import test_marketplace as marketplace
import test_pickups as pickups
import test_transactions as transactions
import test_chat as chat
from app.models import Listing, ProductReservation


class MarketplaceBlockingTests(unittest.TestCase):
    setUp = marketplace.MarketplaceApiTests.setUp
    tearDown = marketplace.MarketplaceApiTests.tearDown
    create_conversation = marketplace.MarketplaceApiTests.create_conversation
    offer = marketplace.MarketplaceApiTests.offer
    action = marketplace.MarketplaceApiTests.action

    def test_both_block_directions_prevent_offers_counters_acceptance_and_retries(self):
        offer_key = str(uuid.uuid4())
        offer = self.offer(key=offer_key).json()
        root = f"{marketplace.PREFIX}/{self.conversations[0]}"
        for blocker in (0, 1):
            with self.subTest(blocker=blocker):
                self.assertEqual(self.client.post(f"{root}/block", headers=self.headers[blocker], json={"blocked": True}).status_code, 200)
                for actor in (0, 1):
                    for key in (str(uuid.uuid4()), offer_key):
                        self.assertEqual(self.offer(creator_index=actor, key=key).status_code, 403)
                    for path, payload in (
                        (f"offers/{offer['id']}/counter", {"quantity": "1", "proposed_total_minor": 7000}),
                        (f"offers/{offer['id']}/accept", {}),
                    ):
                        response = self.client.post(f"{root}/{path}", headers=self.headers[actor],
                            json={"idempotency_key": str(uuid.uuid4()), **payload})
                        self.assertEqual(response.status_code, 403, response.text)
                enquiry = self.client.post(marketplace.PREFIX, headers=self.headers[0],
                    json={"recipient_id": self.users[1].id, "listing_id": self.listing.id})
                self.assertEqual(enquiry.status_code, 403)
                self.assertEqual(self.client.get(f"{root}/marketplace-events", headers=self.headers[0]).status_code, 200)
                self.db.expire_all()
                self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, 0)
                self.client.post(f"{root}/block", headers=self.headers[blocker], json={"blocked": False})
        self.client.post(f"{root}/block", headers=self.headers[1], json={"blocked": True})
        self.assertEqual(self.action(self.conversations[0], f"offers/{offer['id']}/withdraw", 0).status_code, 200)


class PickupBlockingTests(unittest.TestCase):
    setUp = pickups.PickupApiTests.setUp
    tearDown = pickups.PickupApiTests.tearDown
    envelope = pickups.PickupApiTests.envelope
    propose = pickups.PickupApiTests.propose
    action = pickups.PickupApiTests.action

    def test_both_directions_block_pickups_locations_extensions_and_allow_safety_actions(self):
        root = f"{pickups.ROOT}/{self.conversation_id}"
        reservation = f"{root}/reservations/{self.reservation_id}"
        proposal = self.propose().json()
        extension = self.client.post(f"{reservation}/extensions", headers=self.headers[0],
            json={"idempotency_key": str(uuid.uuid4()), "extension_hours": 1}).json()
        for blocker in (0, 1):
            with self.subTest(blocker=blocker):
                self.client.post(f"{root}/block", headers=self.headers[blocker], json={"blocked": True})
                for actor in (0, 1):
                    self.assertEqual(self.propose(sender_index=actor).status_code, 403)
                    self.assertEqual(self.propose(sender_index=actor, reschedule_of_id=proposal['id']).status_code, 403)
                    self.assertEqual(self.action(proposal['id'], "confirm", actor).status_code, 403)
                    for path, extra in (
                        (f"{reservation}/extensions", {"extension_hours": 1}),
                        (f"{root}/extensions/{extension['id']}/approve", {}),
                        (f"{reservation}/pickup-locations", {"source": "MAP", "encrypted_payload": self.envelope(actor, 1-actor)}),
                    ):
                        result = self.client.post(path, headers=self.headers[actor],
                            json={"idempotency_key": str(uuid.uuid4()), **extra})
                        self.assertEqual(result.status_code, 403, result.text)
                for path in ('pickups', 'pickup-locations', 'reservations'):
                    self.assertEqual(self.client.get(f"{root}/{path}", headers=self.headers[0]).status_code, 200)
                self.db.expire_all()
                self.assertEqual(self.db.get(ProductReservation, self.reservation_id).status, 'ACTIVE')
                self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, 2)
                self.client.post(f"{root}/block", headers=self.headers[blocker], json={"blocked": False})
        self.client.post(f"{root}/block", headers=self.headers[1], json={"blocked": True})
        self.assertEqual(self.action(proposal['id'], 'decline', 1).status_code, 200)
        result = self.client.post(f"{root}/extensions/{extension['id']}/decline", headers=self.headers[1],
            json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(result.status_code, 200)

    def test_blocked_pickup_cancel_and_location_revoke_preserve_inventory(self):
        root = f"{pickups.ROOT}/{self.conversation_id}"
        pickup = self.propose().json()
        self.assertEqual(self.action(pickup['id'], 'confirm', 1).status_code, 200)
        location = self.client.post(f"{root}/reservations/{self.reservation_id}/pickup-locations", headers=self.headers[1],
            json={"idempotency_key": str(uuid.uuid4()), "source": "MAP", "encrypted_payload": self.envelope(1, 0)}).json()
        self.client.post(f"{root}/block", headers=self.headers[0], json={"blocked": True})
        self.assertEqual(self.action(pickup['id'], 'cancel', 0).status_code, 200)
        result = self.client.post(f"{root}/pickup-locations/{location['id']}/revoke", headers=self.headers[1],
            json={"idempotency_key": str(uuid.uuid4())})
        self.assertEqual(result.status_code, 200, result.text)
        self.assertEqual(result.json()['status'], 'REVOKED')
        self.db.expire_all()
        self.assertEqual(self.db.get(Listing, self.listing.id).reserved_quantity, 2)
        self.assertEqual(self.db.get(ProductReservation, self.reservation_id).status, 'ACTIVE')

    def test_two_account_enquiry_to_pickup_handover_and_conversation_refresh(self):
        root = f"{pickups.ROOT}/{self.conversation_id}"
        message = self.client.post(f"{root}/messages", headers=self.headers[0], json=self.envelope())
        self.assertEqual(message.status_code, 201, message.text)
        pickup = self.propose().json()
        self.assertEqual(self.action(pickup['id'], 'confirm', 1).status_code, 200)
        location = self.client.post(f"{root}/reservations/{self.reservation_id}/pickup-locations", headers=self.headers[1],
            json={"idempotency_key": str(uuid.uuid4()), "source": "MAP", "encrypted_payload": self.envelope(1, 0)})
        self.assertEqual(location.status_code, 201, location.text)
        transaction = self.client.get(f"{root}/transactions", headers=self.headers[0]).json()[0]
        for actor, action in ((0, 'confirm-received'), (1, 'confirm-handover')):
            result = self.client.post(f"/api/v1/transactions/{transaction['id']}/{action}", headers=self.headers[actor],
                json={"idempotency_key": str(uuid.uuid4())})
            self.assertEqual(result.status_code, 200, result.text)
        self.assertEqual(result.json()['status'], 'COMPLETED')
        for actor in (0, 1):
            for path in ('marketplace-events', 'reservations', f'reservations/{self.reservation_id}', 'pickups', 'pickup-locations', 'transactions', 'messages'):
                response = self.client.get(f"{root}/{path}", headers=self.headers[actor])
                self.assertEqual(response.status_code, 200, (path, response.text))
            reservations = self.client.get(f"{root}/reservations", headers=self.headers[actor]).json()
            self.assertEqual(reservations[0]['status'], 'FULFILLED')
            events = self.client.get(f"{root}/marketplace-events", headers=self.headers[actor]).json()['events']
            self.assertTrue(any(e.get('reservation', {}).get('status') == 'FULFILLED' for e in events if e.get('reservation')))
            role = 'purchases' if actor == 0 else 'sales'
            self.assertEqual(self.client.get(f'/api/v1/transactions?role={role}', headers=self.headers[actor]).json()['items'][0]['status'], 'COMPLETED')


class TransactionBlockingTests(unittest.TestCase):
    setUp = transactions.TransactionTests.setUp
    tearDown = transactions.TransactionTests.tearDown
    create_conversation = transactions.TransactionTests.create_conversation
    offer = transactions.TransactionTests.offer
    action = transactions.TransactionTests.action
    reserve = transactions.TransactionTests.reserve
    tx = transactions.TransactionTests.tx
    inventory = transactions.TransactionTests.inventory

    def block(self, actor):
        response = self.client.post(f"{marketplace.PREFIX}/{self.conversations[0]}/block", headers=self.headers[actor], json={"blocked": True})
        self.assertEqual(response.status_code, 200)

    def test_blocked_mutual_closeout_preserves_role_checks_and_fulfilled_reads(self):
        t = self.reserve()
        self.block(1)
        self.assertEqual(self.tx(t, 'confirm-received', 1).status_code, 403)
        self.assertEqual(self.tx(t, 'confirm-handover', 3).status_code, 404)
        self.assertEqual(self.tx(t, 'confirm-received').status_code, 200)
        self.assertEqual(self.tx(t, 'cancel', 1).status_code, 409)
        self.assertEqual(self.tx(t, 'confirm-handover', 1).json()['status'], 'COMPLETED')
        self.assertEqual(self.inventory(), (3, 0, 2))
        root = f"{marketplace.PREFIX}/{self.conversations[0]}"
        for actor in (0, 1):
            for path in ('marketplace-events', 'reservations', 'transactions'):
                self.assertEqual(self.client.get(f"{root}/{path}", headers=self.headers[actor]).status_code, 200)

    def test_block_does_not_cancel_dispute_or_release_inventory(self):
        t = self.reserve()
        self.assertEqual(self.tx(t, 'issues', category='NOT_RECEIVED').status_code, 200)
        self.block(0)
        self.assertEqual(self.inventory(), (5, 2, 0))
        self.assertEqual(self.tx(t, 'cancel', 1).status_code, 409)
        self.assertEqual(self.action(self.conversations[0], f"reservations/{t['reservation_id']}/cancel", 0).status_code, 409)
        self.assertEqual(self.tx(t, 'confirm-handover', 1).status_code, 409)
        self.assertEqual(self.tx(t, 'resolve', resolution='CANCEL').status_code, 403)
        self.assertEqual(self.inventory(), (5, 2, 0))
        with patch.dict(os.environ, {'TRANSACTION_RESOLVER_USER_IDS': self.users[3].id}):
            self.assertEqual(self.tx(t, 'resolve', 3, resolution='COMPLETE').json()['status'], 'COMPLETED')
        self.assertEqual(self.inventory(), (3, 0, 2))

    def test_blocked_safe_cancellation_and_issue_reporting(self):
        t = self.reserve()
        self.block(0)
        self.assertEqual(self.tx(t, 'issues', 1, category='OTHER').json()['status'], 'DISPUTED')
        self.assertEqual(self.inventory(), (5, 2, 0))
        with patch.dict(os.environ, {'TRANSACTION_RESOLVER_USER_IDS': self.users[3].id}):
            self.assertEqual(self.tx(t, 'resolve', 3, resolution='CANCEL').json()['status'], 'CANCELLED')
        self.assertEqual(self.inventory(), (5, 0, 0))

    def test_blocked_unconfirmed_reservation_can_be_cancelled(self):
        t = self.reserve()
        self.block(1)
        self.assertEqual(self.action(self.conversations[0], f"reservations/{t['reservation_id']}/cancel", 0).status_code, 200)
        self.assertEqual(self.inventory(), (5, 0, 0))



class MessageBlockingTests(unittest.TestCase):
    setUp = chat.ChatApiTests.setUp
    tearDown = chat.ChatApiTests.tearDown
    envelope = chat.ChatApiTests.envelope
    image_envelope = chat.ChatApiTests.image_envelope
    send = chat.ChatApiTests.send

    def test_messages_and_attachments_denied_to_both_accounts_in_both_directions(self):
        for blocker in (0, 1):
            self.assertEqual(self.client.post(f'{self.url}/block', headers=self.headers[blocker], json={'blocked': True}).status_code, 200)
            for actor in (0, 1):
                with self.subTest(blocker=blocker, actor=actor):
                    self.assertEqual(self.send(sender=actor).status_code, 403)
                    image = self.image_envelope(str(uuid.uuid4()), sender=actor)
                    self.assertEqual(self.client.post(f'{self.url}/attachments', headers=self.headers[actor], json=image).status_code, 403)
            self.client.post(f'{self.url}/block', headers=self.headers[blocker], json={'blocked': False})

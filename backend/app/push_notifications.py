"""Sends best-effort FCM alerts without allowing push outages to fail listing creation."""

import logging
import os
from pathlib import Path

from app.models import ChatConversation, ChatMessage, Listing, PushDevice, User
from sqlalchemy import select
from sqlalchemy.orm import Session

logger = logging.getLogger("herebuy.push")
_firebase_app = None


def distance_meters(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Computes great-circle distance in meters for device-to-listing matching."""
    import math

    lat1_rad, lat2_rad = math.radians(lat1), math.radians(lat2)
    delta_lat, delta_lon = math.radians(lat2 - lat1), math.radians(lon2 - lon1)
    haversine = math.sin(delta_lat / 2) ** 2 + math.cos(lat1_rad) * math.cos(lat2_rad) * math.sin(delta_lon / 2) ** 2
    return 12_742_000 * math.asin(math.sqrt(haversine))


def _messaging_module():
    """Loads Firebase Admin only when server credentials have been configured."""
    global _firebase_app
    credential_path = os.getenv("FIREBASE_CREDENTIALS_PATH", "").strip()
    if not credential_path or not Path(credential_path).is_file():
        return None
    try:
        import firebase_admin
        from firebase_admin import credentials, messaging

        if _firebase_app is None:
            _firebase_app = firebase_admin.initialize_app(
                credentials.Certificate(credential_path),
                name="herebuy-messaging",
            )
        return messaging
    except Exception:
        logger.exception("Firebase push initialization failed")
        return None


def notify_nearby_users(listing: Listing, seller: User, devices: list[PushDevice]) -> None:
    """Sends one data-only high-priority push for each matching nearby device."""
    messaging = _messaging_module()
    if messaging is None:
        return
    for device in devices:
        if device.user_id == seller.id or device.latitude is None or device.longitude is None:
            continue
        distance = distance_meters(device.latitude, device.longitude, listing.latitude, listing.longitude)
        if distance > device.radius_meters:
            continue
        approximate_distance_km = round(distance / 500) * 0.5
        body = f"{listing.title} was posted approximately {approximate_distance_km:.1f} km away."
        message = messaging.Message(
            token=device.token,
            data={"title": "New nearby product", "body": body, "listing_id": listing.id},
            android=messaging.AndroidConfig(priority="high"),
        )
        try:
            messaging.send(message, app=_firebase_app)
        except Exception:
            logger.exception("Could not send nearby listing push")


def notify_chat_message(
    message_record: ChatMessage,
    conversation: ChatConversation,
    sender: User,
    recipient: User | None,
    listing: Listing | None,
    db: Session,
) -> None:
    """Sends data-only chat alerts after a message is committed; never includes message content."""
    if recipient is None or recipient.id == sender.id:
        return
    messaging = _messaging_module()
    if messaging is None:
        return

    devices = db.scalars(select(PushDevice).where(PushDevice.user_id == recipient.id)).all()
    for device in devices:
        if device.user_id == sender.id:
            continue
        title = "New message"
        body = "You have a new encrypted message."
        if device.show_chat_previews:
            title = sender.display_name
            context = f" about {listing.title}" if listing is not None else ""
            body = f"New message{context}."
        push = messaging.Message(
            token=device.token,
            data={
                "kind": "chat",
                "title": title,
                "body": body,
                "conversation_id": conversation.id,
                "message_id": message_record.id,
            },
            android=messaging.AndroidConfig(priority="high"),
        )
        try:
            messaging.send(push, app=_firebase_app)
        except Exception:
            logger.exception("Could not send chat push")


def notify_chat_delivery_failure(db: Session, message_record: ChatMessage) -> None:
    """Best-effort generic failure notice, with no message content in the push payload."""
    messaging = _messaging_module()
    if messaging is None:
        return
    devices = db.scalars(select(PushDevice).where(PushDevice.user_id == message_record.sender_id)).all()
    for device in devices:
        push = messaging.Message(
            token=device.token,
            data={
                "kind": "chat_delivery_failed",
                "title": "Message not delivered",
                "body": "A message expired before it could be delivered.",
                "conversation_id": message_record.conversation_id,
                "message_id": message_record.id,
            },
            android=messaging.AndroidConfig(priority="normal"),
        )
        try:
            messaging.send(push, app=_firebase_app)
        except Exception:
            logger.exception("Could not send chat delivery failure push")


def notify_marketplace_event(db: Session, conversation_id: str, event_type: str, event_id: str) -> None:
    """Alerts both enquiry participants with opaque identifiers and no offer notes or coordinates."""
    messaging = _messaging_module()
    if messaging is None:
        return
    conversation = db.get(ChatConversation, conversation_id)
    if conversation is None:
        return
    devices = db.scalars(select(PushDevice).where(
        PushDevice.user_id.in_((conversation.participant_a_id, conversation.participant_b_id))
    )).all()
    title = "Marketplace update"
    body = "There is an update to an offer or reservation in your chat."
    if event_type.startswith("TRANSACTION_"):
        title = "Transaction update"
        body = {"TRANSACTION_ISSUE_REPORTED": "A transaction issue was reported in your chat.",
                "TRANSACTION_DISPUTE_RESOLVED": "A transaction review was resolved. Open your chat for details.",
                "TRANSACTION_AWAITING_CONFIRMATION": "A participant confirmed handover. Please review your chat.",
                "TRANSACTION_COMPLETED": "Both participants confirmed product handover.",
                "TRANSACTION_CANCELLED": "A transaction was cancelled.",
                "TRANSACTION_DISPUTED": "A transaction needs review."}.get(event_type, "There is a transaction update in your chat.")
    elif event_type.startswith("PICKUP_REMINDER"):
        title, body = "Pickup reminder", "You have an upcoming pickup in your chat."
    elif event_type.startswith("PICKUP_LOCATION"):
        title, body = "Pickup location update", "A pickup location was shared or changed in your chat."
    elif event_type.startswith("PICKUP_"):
        title, body = "Pickup schedule update", "There is an update to a pickup proposal in your chat."
    elif event_type.startswith("RESERVATION_EXTENSION"):
        title, body = "Reservation update", "There is an update to a reservation extension request."
    push_kind = "marketplace"
    for device in devices:
        push = messaging.Message(
            token=device.token,
            data={
                "kind": push_kind,
                "title": title,
                "body": body,
                "conversation_id": conversation.id,
                "event_type": event_type,
                "event_id": event_id,
            },
            android=messaging.AndroidConfig(priority="high"),
        )
        try:
            messaging.send(push, app=_firebase_app)
        except Exception:
            logger.exception("Could not send marketplace event push")

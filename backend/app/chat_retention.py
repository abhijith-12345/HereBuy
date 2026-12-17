"""Temporary relay payload retention and delivery-failure state transitions."""

from datetime import datetime, timezone

from sqlalchemy import select

from app.database import SessionLocal
from app.models import ChatAttachment, ChatMessage
from app.push_notifications import notify_chat_delivery_failure


def sweep_expired_chat_payloads() -> tuple[int, int]:
    """Erase expired undelivered ciphertext while preserving non-content receipt metadata."""
    now = datetime.now(timezone.utc)
    with SessionLocal() as db:
        expired_messages = db.scalars(select(ChatMessage).where(
            ChatMessage.payload_expires_at.is_not(None),
            ChatMessage.payload_expires_at <= now,
            ChatMessage.payload_expired_at.is_(None),
            ChatMessage.delivered_at.is_(None),
        )).all()
        expired_attachments = db.scalars(select(ChatAttachment).where(
            ChatAttachment.payload_expires_at.is_not(None),
            ChatAttachment.payload_expires_at <= now,
            ChatAttachment.payload_expired_at.is_(None),
            ChatAttachment.payload_purged_at.is_(None),
        )).all()
        for message in expired_messages:
            message.ciphertext_for_sender = ""
            message.ciphertext_for_recipient = ""
            message.payload_expired_at = now
        for attachment in expired_attachments:
            attachment.ciphertext_for_sender = ""
            attachment.ciphertext_for_recipient = ""
            attachment.payload_expired_at = now
        db.commit()
        for message in expired_messages:
            notify_chat_delivery_failure(db, message)
        return len(expired_messages), len(expired_attachments)

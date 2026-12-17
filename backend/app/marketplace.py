"""Transactional helpers for marketplace offers, reservation expiry, and notifications."""

import os
from datetime import datetime, timedelta, timezone
from decimal import Decimal
import logging

from sqlalchemy import select, update, or_
from sqlalchemy.orm import Session

from app.database import SessionLocal
from app.models import ChatMarketplaceOffer, Listing, ProductReservation
from app.pickup_lifecycle import invalidate_reservation_pickup_state
from app.push_notifications import notify_marketplace_event

logger = logging.getLogger("herebuy.marketplace")
OFFER_TTL_HOURS = 24
RESERVATION_DURATION_HOURS = max(1, min(int(os.getenv("RESERVATION_DURATION_HOURS", "24")), 168))


def expire_due_marketplace_records(
    db: Session,
    *,
    now: datetime | None = None,
    conversation_id: str | None = None,
    listing_id: str | None = None,
) -> list[tuple[str, str, str]]:
    """Expires pending offers and holds with compare-and-set writes; caller commits atomically."""
    now = now or datetime.now(timezone.utc)
    changes: list[tuple[str, str, str]] = []
    offers_query = select(ChatMarketplaceOffer).where(
        ChatMarketplaceOffer.status == "PENDING",
        ChatMarketplaceOffer.expires_at <= now,
    )
    if conversation_id:
        offers_query = offers_query.where(ChatMarketplaceOffer.conversation_id == conversation_id)
    elif listing_id:
        offers_query = offers_query.where(ChatMarketplaceOffer.listing_id == listing_id)
    for offer in db.scalars(offers_query).all():
        result = db.execute(update(ChatMarketplaceOffer).where(
            ChatMarketplaceOffer.id == offer.id,
            ChatMarketplaceOffer.status == "PENDING",
            ChatMarketplaceOffer.expires_at <= now,
        ).values(status="EXPIRED", updated_at=now).execution_options(synchronize_session=False))
        if result.rowcount == 1:
            changes.append((offer.conversation_id, "OFFER_EXPIRED", offer.id))

    from app.models import PurchaseTransaction
    from app.transactions import REVIEW_TIMEOUT_HOURS
    cutoff = now - timedelta(hours=REVIEW_TIMEOUT_HOURS)
    overdue_confirmation = select(PurchaseTransaction.reservation_id).where(
        PurchaseTransaction.status == "AWAITING_CONFIRMATION",
        or_(PurchaseTransaction.buyer_confirmed_at <= cutoff, PurchaseTransaction.seller_confirmed_at <= cutoff),
    )
    reservations_query = select(ProductReservation).where(
        ProductReservation.status == "ACTIVE",
        or_(ProductReservation.expires_at <= now, ProductReservation.id.in_(overdue_confirmation)),
    )
    if conversation_id:
        reservations_query = reservations_query.where(ProductReservation.conversation_id == conversation_id)
    if listing_id:
        reservations_query = reservations_query.where(ProductReservation.listing_id == listing_id)
    for reservation in db.scalars(reservations_query).all():
        from app.transactions import expire_transaction
        handled = expire_transaction(db, reservation, now)
        if handled is not None:
            db.flush()
            if handled:
                from app.models import PurchaseTransaction
                transaction = db.scalar(select(PurchaseTransaction).where(PurchaseTransaction.reservation_id == reservation.id))
                changes.append((reservation.conversation_id, "TRANSACTION_" + handled, transaction.id))
            continue
        result = db.execute(update(ProductReservation).where(
            ProductReservation.id == reservation.id,
            ProductReservation.status == "ACTIVE",
            ProductReservation.expires_at <= now,
        ).values(status="EXPIRED", cancelled_at=now, cancelled_by=None)
            .execution_options(synchronize_session=False))
        if result.rowcount != 1:
            continue
        if reservation.listing_id:
            released = db.execute(update(Listing).where(
                Listing.id == reservation.listing_id,
                Listing.reserved_quantity >= reservation.quantity,
            ).values(
                reserved_quantity=Listing.reserved_quantity - reservation.quantity,
                inventory_version=Listing.inventory_version + 1,
            ))
            if released.rowcount != 1:
                raise RuntimeError(f"Reservation inventory counter mismatch: {reservation.id}")
        invalidate_reservation_pickup_state(db, reservation.id, "EXPIRED")
        changes.append((reservation.conversation_id, "RESERVATION_EXPIRED", reservation.id))
    return changes


def notify_marketplace_changes(db: Session, changes: list[tuple[str, str, str]]) -> None:
    """Sends best-effort data-only updates after the authoritative rows are committed."""
    for conversation_id, event_type, event_id in changes:
        notify_marketplace_event(db, conversation_id, event_type, event_id)


def sweep_due_marketplace_state() -> None:
    """Runs one restart-safe expiry sweep using the configured database."""
    with SessionLocal() as db:
        changes = expire_due_marketplace_records(db)
        if changes:
            db.commit()
            notify_marketplace_changes(db, changes)
        else:
            db.rollback()

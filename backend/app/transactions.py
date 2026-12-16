"""Atomic physical handover lifecycle, sharing the reservation's inventory authority."""
import os
from datetime import datetime, timedelta, timezone
from sqlalchemy import select, update
from fastapi import HTTPException
from app.models import (PurchaseTransaction, TransactionAudit, TransactionIssue, ProductReservation,
                        Listing, ChatConversation)
from app.pickup_lifecycle import invalidate_reservation_pickup_state

REVIEW_TIMEOUT_HOURS = max(1, int(os.getenv("TRANSACTION_REVIEW_TIMEOUT_HOURS", "48")))


def ensure_transaction(db, reservation):
    existing = db.scalar(select(PurchaseTransaction).where(PurchaseTransaction.reservation_id == reservation.id))
    if existing:
        return existing
    listing = db.get(Listing, reservation.listing_id) if reservation.listing_id else None
    item = PurchaseTransaction(reservation_id=reservation.id,
        product_snapshot={"title": reservation.listing_title_snapshot,
                          "description": listing.description if listing else "",
                          "photo_urls": list(listing.photo_urls or []) if listing else [],
                          "listing_id": reservation.listing_id},
        status={"FULFILLED": "COMPLETED", "CANCELLED": "CANCELLED", "EXPIRED": "EXPIRED"}.get(reservation.status, "ACTIVE"),
        created_at=reservation.created_at, updated_at=reservation.created_at)
    db.add(item)
    db.flush()
    db.add(TransactionAudit(transaction_id=item.id, action="CREATED", created_at=reservation.created_at))
    return item


def lock_transaction(db, transaction_id):
    # UPDATE obtains SQLite's write lock or PostgreSQL's row lock BEFORE state is read.
    result = db.execute(update(PurchaseTransaction).where(PurchaseTransaction.id == transaction_id)
        .values(updated_at=PurchaseTransaction.updated_at).execution_options(synchronize_session=False))
    if result.rowcount != 1:
        raise HTTPException(404, "Transaction not found")
    db.expire_all()
    item = db.get(PurchaseTransaction, transaction_id)
    reservation = db.get(ProductReservation, item.reservation_id)
    return item, reservation


def audit(db, item, action, actor=None, key=None, detail=None, now=None):
    now = now or datetime.now(timezone.utc)
    item.updated_at = now
    db.add(TransactionAudit(transaction_id=item.id, actor_id=actor, action=action,
                            idempotency_key=key, detail=detail, created_at=now))
    conversation = db.get(ChatConversation, db.get(ProductReservation, item.reservation_id).conversation_id)
    conversation.updated_at = now


def complete(db, item, reservation, now):
    if reservation.status != "ACTIVE" or not reservation.listing_id:
        raise HTTPException(409, "Reservation is no longer active")
    result = db.execute(update(Listing).where(Listing.id == reservation.listing_id,
        Listing.inventory_quantity >= reservation.quantity, Listing.reserved_quantity >= reservation.quantity)
        .values(inventory_quantity=Listing.inventory_quantity - reservation.quantity,
                reserved_quantity=Listing.reserved_quantity - reservation.quantity,
                sold_quantity=Listing.sold_quantity + reservation.quantity,
                inventory_version=Listing.inventory_version + 1))
    if result.rowcount != 1:
        raise HTTPException(409, "Inventory conflict; refresh before continuing")
    reservation.status = "FULFILLED"
    item.status = "COMPLETED"
    item.completed_at = now
    # Availability is derived from unsold stock, so restocking reactivates the listing.
    invalidate_reservation_pickup_state(db, reservation.id, "FULFILLED")


def cancel(db, item, reservation, now, actor=None, expired=False):
    if reservation.status != "ACTIVE":
        raise HTTPException(409, "Reservation is no longer active")
    if reservation.listing_id:
        result = db.execute(update(Listing).where(Listing.id == reservation.listing_id,
            Listing.reserved_quantity >= reservation.quantity).values(
                reserved_quantity=Listing.reserved_quantity - reservation.quantity,
                inventory_version=Listing.inventory_version + 1))
        if result.rowcount != 1:
            raise HTTPException(409, "Inventory conflict; refresh before continuing")
    reservation.status = "EXPIRED" if expired else "CANCELLED"
    reservation.cancelled_at = now
    reservation.cancelled_by = actor
    item.status = reservation.status
    invalidate_reservation_pickup_state(db, reservation.id, reservation.status)


def expire_transaction(db, reservation, now):
    """Returns a new state event, empty string for no change, or None for a legacy hold."""
    candidate = db.scalar(select(PurchaseTransaction.id).where(PurchaseTransaction.reservation_id == reservation.id))
    if not candidate:
        return None
    item, reservation = lock_transaction(db, candidate)
    if reservation.status != "ACTIVE":
        return ""
    if item.status == "DISPUTED":
        return ""
    if item.buyer_confirmed_at or item.seller_confirmed_at:
        confirmed = item.buyer_confirmed_at or item.seller_confirmed_at
        confirmed = confirmed.replace(tzinfo=timezone.utc) if confirmed.tzinfo is None else confirmed
        if now >= confirmed + timedelta(hours=REVIEW_TIMEOUT_HOURS):
            item.status = "DISPUTED"
            db.add(TransactionIssue(transaction_id=item.id, category="CONFIRMATION_TIMEOUT", created_at=now))
            audit(db, item, "DISPUTED", detail="CONFIRMATION_TIMEOUT", now=now)
            return "DISPUTED"
        return ""
    deadline = reservation.expires_at
    deadline = deadline.replace(tzinfo=timezone.utc) if deadline.tzinfo is None else deadline
    if deadline > now:
        return ""  # An extension won the race before the transaction lock was acquired.
    cancel(db, item, reservation, now, expired=True)
    audit(db, item, "EXPIRED", now=now)
    return "EXPIRED"

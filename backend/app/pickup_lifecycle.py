"""Keeps pickup, extension, and shared-location state aligned with reservation lifecycle."""

from datetime import datetime, timezone

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.models import PickupAppointment, ProductReservation, ReservationExtensionRequest, SharedPickupLocation, PickupReminder


def invalidate_reservation_pickup_state(db: Session, reservation_id: str, reservation_status: str) -> None:
    """Invalidate active pickup state in the same transaction that expires/cancels its hold."""
    now = datetime.now(timezone.utc)
    appointments = db.scalars(select(PickupAppointment).where(
        PickupAppointment.reservation_id == reservation_id,
        PickupAppointment.status.in_(("PENDING", "CONFIRMED")),
    )).all()
    for item in appointments:
        if reservation_status != "FULFILLED" or item.status == "PENDING":
            item.status = "EXPIRED" if reservation_status == "EXPIRED" and item.status == "PENDING" else "CANCELLED"
        item.updated_at = now
        for reminder in db.scalars(select(PickupReminder).where(PickupReminder.appointment_id == item.id,
                                                               PickupReminder.sent_at.is_(None))):
            reminder.sent_at = now  # Reuse the durable claim marker to invalidate remaining reminders.
    extensions = db.scalars(select(ReservationExtensionRequest).where(
        ReservationExtensionRequest.reservation_id == reservation_id,
        ReservationExtensionRequest.status == "PENDING",
    )).all()
    for item in extensions:
        item.status = "CANCELLED"
        item.updated_at = now
    locations = db.scalars(select(SharedPickupLocation).where(
        SharedPickupLocation.reservation_id == reservation_id,
        SharedPickupLocation.status == "CURRENT",
    )).all()
    for item in locations:
        item.status = "REVOKED"
        item.revoked_at = now
        item.ciphertext_for_sender = ""
        item.ciphertext_for_recipient = ""
        item.signature = ""

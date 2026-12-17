"""Authenticated pickup scheduling, extension, and private location APIs."""

import base64
import os
import uuid
from datetime import datetime, timedelta, timezone

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi import APIRouter, Depends, HTTPException
from sqlalchemy import func, or_, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from app.chat_authorization import require_conversation
from app.chat_threads import thread_ids
from app.database import SessionLocal, get_db
from app.dependencies import get_current_user
from app.models import (
    ChatConversation, ChatPublicKey, PickupAppointment, PickupReminder, ProductReservation,
    ReservationExtensionRequest, SharedPickupLocation, User,
)
from app.marketplace import RESERVATION_DURATION_HOURS, expire_due_marketplace_records, notify_marketplace_changes
from app.push_notifications import notify_marketplace_event
from app.schemas import (
    EncryptedChatEnvelope, PickupActionRequest, PickupAppointmentPublic, PickupProposalCreate,
    ReservationExtensionCreate, ReservationExtensionPublic, SharedPickupLocationCreate,
    SharedPickupLocationPublic,
)

router = APIRouter(prefix="/chat/conversations/{conversation_id}", tags=["chat-pickups"])
MAX_ACTIONS_PER_MINUTE = 12
MAX_EXTENSION_HOURS = max(1, min(int(os.getenv("MAX_RESERVATION_EXTENSION_HOURS", "72")), 168))


def _utc(value: datetime) -> datetime:
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value.astimezone(timezone.utc)


def _canonical_key(value: str) -> str:
    try:
        return str(uuid.UUID(value))
    except ValueError:
        raise HTTPException(status_code=422, detail="Idempotency key must be a UUID") from None


def _conversation(conversation_id: str, user: User, db: Session) -> ChatConversation:
    conversation = require_conversation(conversation_id, user, db)
    changes = expire_due_marketplace_records(db, conversation_id=conversation_id)
    if changes:
        db.commit()
        notify_marketplace_changes(db, changes)
    return conversation


def _lock_conversation(conversation_id: str, user: User, db: Session) -> ChatConversation:
    result = db.execute(update(ChatConversation).where(
        ChatConversation.id == conversation_id,
        or_(ChatConversation.participant_a_id == user.id, ChatConversation.participant_b_id == user.id),
    ).values(marketplace_version=ChatConversation.marketplace_version + 1))
    if result.rowcount != 1:
        raise HTTPException(status_code=404, detail="Conversation not found")
    db.flush()
    return db.get(ChatConversation, conversation_id)


def _verify_envelope(conversation: ChatConversation, user: User, payload: EncryptedChatEnvelope,
                     db: Session) -> str:
    recipient_id = conversation.participant_b_id if conversation.participant_a_id == user.id else conversation.participant_a_id
    if payload.recipient_id != recipient_id:
        raise HTTPException(status_code=422, detail="Encrypted payload recipient is not in this conversation")
    try:
        payload_id = str(uuid.UUID(payload.id))
        ciphertext_sender = base64.b64decode(payload.ciphertext_for_sender, validate=True)
        ciphertext_recipient = base64.b64decode(payload.ciphertext_for_recipient, validate=True)
        signature = base64.b64decode(payload.signature, validate=True)
    except (ValueError, TypeError):
        raise HTTPException(status_code=422, detail="Invalid encrypted chat payload") from None
    if len(ciphertext_sender) < 53 or len(ciphertext_recipient) < 53 or len(signature) < 32:
        raise HTTPException(status_code=422, detail="Invalid encrypted chat payload")
    sender_key = db.get(ChatPublicKey, (user.id, payload.sender_key_version))
    recipient_key = db.get(ChatPublicKey, (recipient_id, payload.recipient_key_version))
    if sender_key is None or recipient_key is None:
        raise HTTPException(status_code=409, detail="Chat keys are not registered")
    for account_id, version in ((user.id, payload.sender_key_version), (recipient_id, payload.recipient_key_version)):
        latest = db.scalar(select(func.max(ChatPublicKey.key_version)).where(ChatPublicKey.user_id == account_id))
        if latest != version:
            raise HTTPException(status_code=409, detail="Chat keys changed; verify the safety number and retry")
    signed = "\n".join((
        "herebuy-chat-message-v1", conversation.id, payload_id, user.id, recipient_id,
        str(payload.sender_key_version), str(payload.recipient_key_version),
        payload.ciphertext_for_sender, payload.ciphertext_for_recipient,
    )).encode("utf-8")
    try:
        key = serialization.load_der_public_key(base64.b64decode(sender_key.signing_public_key, validate=True))
        if not isinstance(key, ec.EllipticCurvePublicKey) or key.curve.name != "secp256r1":
            raise ValueError("Unsupported signing key")
        key.verify(signature, signed, ec.ECDSA(hashes.SHA256()))
    except Exception:
        raise HTTPException(status_code=422, detail="Invalid encrypted chat payload signature") from None
    return recipient_id


def _envelope_values(payload: EncryptedChatEnvelope) -> dict:
    return {
        "payload_id": str(uuid.UUID(payload.id)),
        "sender_key_version": payload.sender_key_version,
        "recipient_key_version": payload.recipient_key_version,
        "ciphertext_for_sender": payload.ciphertext_for_sender,
        "ciphertext_for_recipient": payload.ciphertext_for_recipient,
        "signature": payload.signature,
    }


def _active_reservation(reservation_id: str, conversation_id: str, db: Session) -> ProductReservation:
    reservation = db.get(ProductReservation, reservation_id)
    if reservation is None or reservation.conversation_id != conversation_id:
        raise HTTPException(status_code=404, detail="Reservation not found")
    if reservation.status != "ACTIVE" or _utc(reservation.expires_at) <= datetime.now(timezone.utc):
        raise HTTPException(status_code=409, detail="This reservation is expired or cancelled")
    return reservation


def _appointment_public(item: PickupAppointment, db: Session) -> PickupAppointmentPublic:
    reservation = db.get(ProductReservation, item.reservation_id)
    creator = db.get(User, item.creator_id)
    return PickupAppointmentPublic(
        id=item.id, reservation_id=item.reservation_id, conversation_id=item.conversation_id,
        listing_id=item.listing_id, listing_title_snapshot=reservation.listing_title_snapshot,
        quantity=format(reservation.quantity, "f").rstrip("0").rstrip(".") if "." in format(reservation.quantity, "f") else format(reservation.quantity, "f"),
        quantity_unit=reservation.quantity_unit, agreed_total_minor=reservation.agreed_total_minor,
        currency_code=reservation.currency_code, currency_exponent=reservation.currency_exponent,
        creator_id=item.creator_id, creator_display_name=creator.display_name if creator else "A participant",
        recipient_id=item.recipient_id, reschedule_of_id=item.supersedes_id, scheduled_at=item.scheduled_at,
        status=item.status, payload_id=item.payload_id, sender_key_version=item.sender_key_version,
        recipient_key_version=item.recipient_key_version, ciphertext_for_sender=item.ciphertext_for_sender,
        ciphertext_for_recipient=item.ciphertext_for_recipient, signature=item.signature,
        created_at=item.created_at, updated_at=item.updated_at,
    )


def _extension_public(item: ReservationExtensionRequest) -> ReservationExtensionPublic:
    return ReservationExtensionPublic.model_validate(item)


def _location_public(item: SharedPickupLocation) -> SharedPickupLocationPublic:
    current = item.status == "CURRENT"
    return SharedPickupLocationPublic(
        id=item.id, reservation_id=item.reservation_id, conversation_id=item.conversation_id,
        listing_id=item.listing_id, seller_id=item.seller_id, version=item.version, status=item.status,
        source=item.source, payload_id=item.payload_id if current else None,
        sender_key_version=item.sender_key_version if current else None,
        recipient_key_version=item.recipient_key_version if current else None,
        ciphertext_for_sender=item.ciphertext_for_sender if current else None,
        ciphertext_for_recipient=item.ciphertext_for_recipient if current else None,
        signature=item.signature if current else None, created_at=item.created_at, revoked_at=item.revoked_at,
    )


def _rate_limit(db: Session, user_id: str, now: datetime) -> None:
    count = db.scalar(select(func.count()).select_from(PickupAppointment).where(
        PickupAppointment.creator_id == user_id,
        PickupAppointment.created_at >= now - timedelta(minutes=1),
    )) or 0
    if count >= MAX_ACTIONS_PER_MINUTE:
        raise HTTPException(status_code=429, detail="Too many pickup changes. Try again shortly.", headers={"Retry-After": "60"})


@router.get("/pickups", response_model=list[PickupAppointmentPublic])
def get_pickups(conversation_id: str, user: User = Depends(get_current_user),
                db: Session = Depends(get_db)) -> list[PickupAppointmentPublic]:
    conversation = _conversation(conversation_id, user, db)
    ids = thread_ids(conversation, db)
    now = datetime.now(timezone.utc)
    expired = db.scalars(select(PickupAppointment).join(ProductReservation).where(
        PickupAppointment.conversation_id.in_(ids),
        PickupAppointment.status == "PENDING",
        ProductReservation.status != "ACTIVE",
    )).all()
    for item in expired:
        item.status = "CANCELLED"
        item.updated_at = now
    due = db.scalars(select(PickupAppointment).join(ProductReservation).where(
        PickupAppointment.conversation_id.in_(ids),
        PickupAppointment.status == "PENDING",
        ProductReservation.status == "ACTIVE",
        ProductReservation.expires_at <= now,
    )).all()
    for item in due:
        item.status = "EXPIRED"
        item.updated_at = now
    missed_proposals = db.scalars(select(PickupAppointment).where(
        PickupAppointment.conversation_id.in_(ids),
        PickupAppointment.status == "PENDING",
        PickupAppointment.scheduled_at <= now,
    )).all()
    for item in missed_proposals:
        item.status = "EXPIRED"
        item.updated_at = now
    if expired or due or missed_proposals:
        db.commit()
    rows = db.scalars(select(PickupAppointment).where(
        PickupAppointment.conversation_id.in_(ids),
    ).order_by(PickupAppointment.created_at, PickupAppointment.id)).all()
    return [_appointment_public(row, db) for row in rows]


@router.post("/reservations/{reservation_id}/pickups", response_model=PickupAppointmentPublic, status_code=201)
def propose_pickup(reservation_id: str, conversation_id: str, payload: PickupProposalCreate,
                   user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> PickupAppointmentPublic:
    require_conversation(conversation_id, user, db, contact=True)
    conversation = _conversation(conversation_id, user, db)
    key = _canonical_key(payload.idempotency_key)
    existing = db.scalar(select(PickupAppointment).where(
        PickupAppointment.creator_id == user.id, PickupAppointment.idempotency_key == key,
    ))
    if existing:
        if (existing.reservation_id != reservation_id or _utc(existing.scheduled_at) != _utc(payload.scheduled_at)
                or existing.payload_id != str(uuid.UUID(payload.encrypted_payload.id))
                or existing.ciphertext_for_sender != payload.encrypted_payload.ciphertext_for_sender
                or existing.ciphertext_for_recipient != payload.encrypted_payload.ciphertext_for_recipient
                or existing.signature != payload.encrypted_payload.signature):
            raise HTTPException(status_code=409, detail="Idempotency key was already used for another pickup")
        return _appointment_public(existing, db)
    now = datetime.now(timezone.utc)
    scheduled_at = _utc(payload.scheduled_at)
    if scheduled_at <= now:
        raise HTTPException(status_code=422, detail="Pickup time must be in the future")
    recipient = _verify_envelope(conversation, user, payload.encrypted_payload, db)
    _rate_limit(db, user.id, now)
    _lock_conversation(conversation_id, user, db)
    reservation = _active_reservation(reservation_id, conversation_id, db)
    if scheduled_at > _utc(reservation.expires_at):
        raise HTTPException(status_code=409, detail="Pickup is after this reservation expires. Request a seller-approved extension first.")
    pending = db.scalar(select(PickupAppointment.id).where(
        PickupAppointment.reservation_id == reservation.id, PickupAppointment.status == "PENDING",
    ))
    if pending:
        raise HTTPException(status_code=409, detail="A pickup proposal is already pending for this reservation")
    confirmed = db.scalar(select(PickupAppointment).where(
        PickupAppointment.reservation_id == reservation.id, PickupAppointment.status == "CONFIRMED",
    ))
    previous = None
    if confirmed:
        if payload.reschedule_of_id != confirmed.id:
            raise HTTPException(status_code=409, detail="Use Request Reschedule for the confirmed pickup")
        previous = confirmed
    elif payload.reschedule_of_id:
        raise HTTPException(status_code=409, detail="There is no confirmed appointment to reschedule")
    appointment = PickupAppointment(
        id=payload.encrypted_payload.id, reservation_id=reservation.id, conversation_id=conversation.id,
        listing_id=reservation.listing_id, creator_id=user.id, recipient_id=recipient,
        supersedes_id=previous.id if previous else None, scheduled_at=scheduled_at, status="PENDING",
        **_envelope_values(payload.encrypted_payload), idempotency_key=key, created_at=now, updated_at=now,
    )
    db.add(appointment)
    conversation.updated_at = now
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(status_code=409, detail="Pickup state changed; refresh and retry") from None
    db.refresh(appointment)
    notify_marketplace_event(db, conversation.id, "PICKUP_PROPOSED", appointment.id)
    return _appointment_public(appointment, db)


def _transition_appointment(appointment_id: str, conversation_id: str, payload: PickupActionRequest,
                            user: User, db: Session, target: str) -> PickupAppointmentPublic:
    require_conversation(conversation_id, user, db, contact=target == "CONFIRMED")
    conversation = _conversation(conversation_id, user, db)
    appointment = db.get(PickupAppointment, appointment_id)
    if appointment is None or appointment.conversation_id != conversation.id:
        raise HTTPException(status_code=404, detail="Pickup proposal not found")
    key = _canonical_key(payload.idempotency_key)
    if appointment.status == target and appointment.action_idempotency_key == key:
        return _appointment_public(appointment, db)
    if target in ("CONFIRMED", "DECLINED") and appointment.recipient_id != user.id:
        raise HTTPException(status_code=403, detail="Only the intended recipient may respond to this proposal")
    if target == "WITHDRAWN" and appointment.creator_id != user.id:
        raise HTTPException(status_code=403, detail="Only the proposal creator may withdraw it")
    if target == "CANCELLED" and user.id not in (appointment.creator_id, appointment.recipient_id):
        raise HTTPException(status_code=403, detail="Only a conversation participant may cancel this appointment")
    now = datetime.now(timezone.utc)
    _lock_conversation(conversation_id, user, db)
    appointment = db.get(PickupAppointment, appointment_id)
    reservation = db.get(ProductReservation, appointment.reservation_id)
    if target in ("CONFIRMED", "DECLINED"):
        if appointment.status != "PENDING":
            raise HTTPException(status_code=409, detail="Only a pending pickup proposal can be answered")
        if reservation.status != "ACTIVE" or _utc(reservation.expires_at) <= now:
            raise HTTPException(status_code=409, detail="The reservation expired before this pickup could be confirmed")
        if target == "CONFIRMED" and _utc(appointment.scheduled_at) <= now:
            appointment.status = "EXPIRED"
            appointment.updated_at = now
            db.commit()
            notify_marketplace_event(db, conversation.id, "PICKUP_EXPIRED", appointment.id)
            raise HTTPException(status_code=409, detail="The proposed pickup time has passed; schedule another time")
        if target == "CONFIRMED" and _utc(appointment.scheduled_at) > _utc(reservation.expires_at):
            raise HTTPException(status_code=409, detail="The reservation must be extended before this pickup can be confirmed")
    elif target == "WITHDRAWN" and appointment.status != "PENDING":
        raise HTTPException(status_code=409, detail="Only a pending pickup proposal can be withdrawn")
    elif target == "CANCELLED" and appointment.status != "CONFIRMED":
        raise HTTPException(status_code=409, detail="Only a confirmed pickup appointment can be cancelled")
    result = db.execute(update(PickupAppointment).where(
        PickupAppointment.id == appointment.id, PickupAppointment.status == appointment.status,
    ).values(status=target, action_idempotency_key=key, updated_at=now).execution_options(synchronize_session=False))
    if result.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Pickup state changed; refresh and retry")
    if target == "CONFIRMED":
        if appointment.supersedes_id:
            old = db.get(PickupAppointment, appointment.supersedes_id)
            if old is None or old.reservation_id != appointment.reservation_id or old.status != "CONFIRMED":
                db.rollback()
                raise HTTPException(status_code=409, detail="The confirmed pickup changed; refresh and retry")
            old.status = "SUPERSEDED"
            old.updated_at = now
        elif db.scalar(select(PickupAppointment.id).where(
            PickupAppointment.reservation_id == appointment.reservation_id,
            PickupAppointment.status == "CONFIRMED", PickupAppointment.id != appointment.id,
        )):
            db.rollback()
            raise HTTPException(status_code=409, detail="Another pickup appointment is already confirmed")
        for minutes_before in (60, 15):
            due_at = _utc(appointment.scheduled_at) - timedelta(minutes=minutes_before)
            if due_at > now:
                db.add(PickupReminder(appointment_id=appointment.id, conversation_id=conversation.id,
                                      minutes_before=minutes_before, due_at=due_at))
    db.commit()
    db.expire_all()
    appointment = db.get(PickupAppointment, appointment_id)
    notify_marketplace_event(db, conversation.id, f"PICKUP_{target}", appointment.id)
    return _appointment_public(appointment, db)


@router.post("/pickups/{appointment_id}/confirm", response_model=PickupAppointmentPublic)
def confirm_pickup(appointment_id: str, conversation_id: str, payload: PickupActionRequest,
                   user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> PickupAppointmentPublic:
    return _transition_appointment(appointment_id, conversation_id, payload, user, db, "CONFIRMED")


@router.post("/pickups/{appointment_id}/decline", response_model=PickupAppointmentPublic)
def decline_pickup(appointment_id: str, conversation_id: str, payload: PickupActionRequest,
                   user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> PickupAppointmentPublic:
    return _transition_appointment(appointment_id, conversation_id, payload, user, db, "DECLINED")


@router.post("/pickups/{appointment_id}/withdraw", response_model=PickupAppointmentPublic)
def withdraw_pickup(appointment_id: str, conversation_id: str, payload: PickupActionRequest,
                    user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> PickupAppointmentPublic:
    return _transition_appointment(appointment_id, conversation_id, payload, user, db, "WITHDRAWN")


@router.post("/pickups/{appointment_id}/cancel", response_model=PickupAppointmentPublic)
def cancel_pickup(appointment_id: str, conversation_id: str, payload: PickupActionRequest,
                  user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> PickupAppointmentPublic:
    return _transition_appointment(appointment_id, conversation_id, payload, user, db, "CANCELLED")


@router.get("/reservations/{reservation_id}/extensions", response_model=list[ReservationExtensionPublic])
def get_extensions(reservation_id: str, conversation_id: str, user: User = Depends(get_current_user),
                   db: Session = Depends(get_db)) -> list[ReservationExtensionPublic]:
    _conversation(conversation_id, user, db)
    rows = db.scalars(select(ReservationExtensionRequest).where(
        ReservationExtensionRequest.reservation_id == reservation_id,
        ReservationExtensionRequest.conversation_id == conversation_id,
    ).order_by(ReservationExtensionRequest.created_at)).all()
    return [_extension_public(row) for row in rows]


@router.post("/reservations/{reservation_id}/extensions", response_model=ReservationExtensionPublic, status_code=201)
def request_extension(reservation_id: str, conversation_id: str, payload: ReservationExtensionCreate,
                      user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> ReservationExtensionPublic:
    require_conversation(conversation_id, user, db, contact=True)
    _conversation(conversation_id, user, db)
    key = _canonical_key(payload.idempotency_key)
    existing = db.scalar(select(ReservationExtensionRequest).where(
        ReservationExtensionRequest.requester_id == user.id,
        ReservationExtensionRequest.idempotency_key == key,
    ))
    if existing:
        return _extension_public(existing)
    now = datetime.now(timezone.utc)
    reservation = _active_reservation(reservation_id, conversation_id, db)
    if user.id != reservation.buyer_id:
        raise HTTPException(status_code=403, detail="Only the buyer may request a reservation extension")
    if payload.extension_hours > MAX_EXTENSION_HOURS:
        raise HTTPException(status_code=422, detail=f"Extensions are limited to {MAX_EXTENSION_HOURS} hours")
    maximum_expiry = _utc(reservation.created_at) + timedelta(hours=RESERVATION_DURATION_HOURS + MAX_EXTENSION_HOURS)
    requested_expiry = _utc(reservation.expires_at) + timedelta(hours=payload.extension_hours)
    if requested_expiry > maximum_expiry:
        raise HTTPException(status_code=422, detail="This request exceeds the reservation's total extension limit")
    _lock_conversation(conversation_id, user, db)
    reservation = _active_reservation(reservation_id, conversation_id, db)
    item = ReservationExtensionRequest(
        id=str(uuid.uuid4()), reservation_id=reservation.id, conversation_id=conversation_id,
        requester_id=user.id, seller_id=reservation.seller_id,
        requested_expires_at=requested_expiry,
        status="PENDING", idempotency_key=key, created_at=now, updated_at=now,
    )
    db.add(item)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(status_code=409, detail="An extension request is already pending") from None
    notify_marketplace_event(db, conversation_id, "RESERVATION_EXTENSION_REQUESTED", item.id)
    return _extension_public(item)


def _respond_extension(extension_id: str, conversation_id: str, payload: PickupActionRequest,
                       user: User, db: Session, approve: bool) -> ReservationExtensionPublic:
    require_conversation(conversation_id, user, db, contact=approve)
    _conversation(conversation_id, user, db)
    item = db.get(ReservationExtensionRequest, extension_id)
    if item is None or item.conversation_id != conversation_id:
        raise HTTPException(status_code=404, detail="Extension request not found")
    if item.seller_id != user.id:
        raise HTTPException(status_code=403, detail="Only the seller may respond to an extension request")
    key = _canonical_key(payload.idempotency_key)
    target = "APPROVED" if approve else "DECLINED"
    if item.status == target and item.action_idempotency_key == key:
        return _extension_public(item)
    now = datetime.now(timezone.utc)
    _lock_conversation(conversation_id, user, db)
    item = db.get(ReservationExtensionRequest, extension_id)
    reservation = db.get(ProductReservation, item.reservation_id)
    if item.status != "PENDING":
        raise HTTPException(status_code=409, detail="Extension request is no longer pending")
    if approve:
        if reservation.status != "ACTIVE" or _utc(reservation.expires_at) <= now:
            raise HTTPException(status_code=409, detail="The reservation expired before the extension was approved")
        maximum = _utc(reservation.created_at) + timedelta(hours=RESERVATION_DURATION_HOURS + MAX_EXTENSION_HOURS)
        if _utc(item.requested_expires_at) > maximum:
            raise HTTPException(status_code=409, detail="Requested extension exceeds the configured limit")
        reservation.expires_at = item.requested_expires_at
    item.status = target
    item.action_idempotency_key = key
    item.updated_at = now
    db.commit()
    notify_marketplace_event(db, conversation_id, f"RESERVATION_EXTENSION_{target}", item.id)
    return _extension_public(item)


@router.post("/extensions/{extension_id}/approve", response_model=ReservationExtensionPublic)
def approve_extension(extension_id: str, conversation_id: str, payload: PickupActionRequest,
                      user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> ReservationExtensionPublic:
    return _respond_extension(extension_id, conversation_id, payload, user, db, True)


@router.post("/extensions/{extension_id}/decline", response_model=ReservationExtensionPublic)
def decline_extension(extension_id: str, conversation_id: str, payload: PickupActionRequest,
                      user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> ReservationExtensionPublic:
    return _respond_extension(extension_id, conversation_id, payload, user, db, False)


@router.get("/pickup-locations", response_model=list[SharedPickupLocationPublic])
def get_pickup_locations(conversation_id: str, user: User = Depends(get_current_user),
                         db: Session = Depends(get_db)) -> list[SharedPickupLocationPublic]:
    conversation = _conversation(conversation_id, user, db)
    ids = thread_ids(conversation, db)
    rows = db.scalars(select(SharedPickupLocation).where(
        SharedPickupLocation.conversation_id.in_(ids),
    ).order_by(SharedPickupLocation.created_at)).all()
    return [_location_public(row) for row in rows]


@router.post("/reservations/{reservation_id}/pickup-locations", response_model=SharedPickupLocationPublic, status_code=201)
def share_pickup_location(reservation_id: str, conversation_id: str, payload: SharedPickupLocationCreate,
                          user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> SharedPickupLocationPublic:
    require_conversation(conversation_id, user, db, contact=True)
    conversation = _conversation(conversation_id, user, db)
    key = _canonical_key(payload.idempotency_key)
    existing = db.scalar(select(SharedPickupLocation).where(
        SharedPickupLocation.seller_id == user.id, SharedPickupLocation.idempotency_key == key,
    ))
    if existing:
        return _location_public(existing)
    now = datetime.now(timezone.utc)
    recipient = _verify_envelope(conversation, user, payload.encrypted_payload, db)
    _lock_conversation(conversation_id, user, db)
    reservation = _active_reservation(reservation_id, conversation_id, db)
    if reservation.seller_id != user.id or recipient != reservation.buyer_id:
        raise HTTPException(status_code=403, detail="Only the seller may share a pickup location with this reservation's buyer")
    history = db.scalars(select(SharedPickupLocation).where(
        SharedPickupLocation.conversation_id == conversation_id,
    )).all()
    previous = [item for item in history if item.status == "CURRENT"]
    version = max((item.version for item in history), default=0) + 1
    for item in previous:
        item.status = "SUPERSEDED"
        item.ciphertext_for_sender = ""
        item.ciphertext_for_recipient = ""
        item.signature = ""
    location = SharedPickupLocation(
        id=payload.encrypted_payload.id, reservation_id=reservation.id, conversation_id=conversation_id,
        listing_id=reservation.listing_id, seller_id=user.id, version=version, status="CURRENT",
        source=payload.source, **_envelope_values(payload.encrypted_payload), idempotency_key=key,
        created_at=now,
    )
    db.add(location)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(status_code=409, detail="Pickup location changed; refresh and retry") from None
    notify_marketplace_event(db, conversation_id, "PICKUP_LOCATION_SHARED", location.id)
    return _location_public(location)


@router.post("/pickup-locations/{location_id}/revoke", response_model=SharedPickupLocationPublic)
def revoke_pickup_location(location_id: str, conversation_id: str, payload: PickupActionRequest,
                           user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> SharedPickupLocationPublic:
    _conversation(conversation_id, user, db)
    location = db.get(SharedPickupLocation, location_id)
    if location is None or location.conversation_id != conversation_id:
        raise HTTPException(status_code=404, detail="Pickup location not found")
    if location.seller_id != user.id:
        raise HTTPException(status_code=403, detail="Only the seller may revoke a shared pickup location")
    _canonical_key(payload.idempotency_key)
    if location.status == "REVOKED":
        return _location_public(location)
    if location.status != "CURRENT":
        raise HTTPException(status_code=409, detail="Only the current pickup location can be revoked")
    now = datetime.now(timezone.utc)
    location.status = "REVOKED"
    location.revoked_at = now
    location.ciphertext_for_sender = ""
    location.ciphertext_for_recipient = ""
    location.signature = ""
    db.commit()
    notify_marketplace_event(db, conversation_id, "PICKUP_LOCATION_REVOKED", location.id)
    return _location_public(location)


def sweep_pickup_reminders(now: datetime | None = None) -> int:
    """Claims due reminders durably before best-effort generic push, so restarts cannot duplicate them."""
    now = now or datetime.now(timezone.utc)
    sent = 0
    with SessionLocal() as db:
        reminders = db.scalars(select(PickupReminder).join(PickupAppointment).where(
            PickupReminder.sent_at.is_(None), PickupReminder.due_at <= now,
            PickupAppointment.status == "CONFIRMED", PickupAppointment.scheduled_at > now,
        ).limit(100)).all()
        for reminder in reminders:
            result = db.execute(update(PickupReminder).where(
                PickupReminder.id == reminder.id, PickupReminder.sent_at.is_(None),
            ).values(sent_at=now).execution_options(synchronize_session=False))
            if result.rowcount != 1:
                continue
            db.commit()
            notify_marketplace_event(db, reminder.conversation_id,
                                     f"PICKUP_REMINDER_{reminder.minutes_before}", reminder.appointment_id)
            sent += 1
    return sent


def sweep_expired_pickup_proposals(now: datetime | None = None) -> int:
    """Marks unaccepted proposals expired when their proposed time passes, including after restart."""
    now = now or datetime.now(timezone.utc)
    changes: list[tuple[str, str]] = []
    with SessionLocal() as db:
        rows = db.scalars(select(PickupAppointment).where(
            PickupAppointment.status == "PENDING", PickupAppointment.scheduled_at <= now,
        ).limit(100)).all()
        for item in rows:
            result = db.execute(update(PickupAppointment).where(
                PickupAppointment.id == item.id,
                PickupAppointment.status == "PENDING",
                PickupAppointment.scheduled_at <= now,
            ).values(status="EXPIRED", updated_at=now).execution_options(synchronize_session=False))
            if result.rowcount == 1:
                changes.append((item.conversation_id, item.id))
        if changes:
            db.commit()
            for conversation_id, appointment_id in changes:
                notify_marketplace_event(db, conversation_id, "PICKUP_EXPIRED", appointment_id)
    return len(changes)

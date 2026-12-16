"""Authenticated offer negotiation and temporary product reservation endpoints."""

from datetime import datetime, timedelta, timezone
from decimal import Decimal
import uuid

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy import func, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from app.database import get_db
from app.chat_threads import thread_ids
from app.dependencies import get_current_user
from app.inventory import available_quantity, calculated_total_minor, decimal_text, parse_quantity
from app.marketplace import (
    OFFER_TTL_HOURS,
    RESERVATION_DURATION_HOURS,
    expire_due_marketplace_records,
    notify_marketplace_changes,
)
from app.models import (
    ChatConversation,
    ChatMarketplaceEvent,
    ChatMarketplaceOffer,
    Listing,
    ProductReservation,
    User,
)
from app.pickup_lifecycle import invalidate_reservation_pickup_state
from app.schemas import (
    MarketplaceActionRequest,
    MarketplaceCounterOfferCreate,
    MarketplaceEventPublic,
    MarketplaceEventsResponse,
    MarketplaceOfferCreate,
    MarketplaceOfferPublic,
    ProductReservationPublic,
)


router = APIRouter(prefix="/chat/conversations/{conversation_id}", tags=["chat-marketplace"])
MAX_OFFERS_PER_MINUTE = 10


def _require_conversation(conversation_id: str, user: User, db: Session) -> ChatConversation:
    conversation = db.get(ChatConversation, conversation_id)
    if conversation is None or user.id not in (conversation.participant_a_id, conversation.participant_b_id):
        raise HTTPException(status_code=404, detail="Conversation not found")
    return conversation


def _canonical_key(value: str) -> str:
    try:
        return str(uuid.UUID(value))
    except ValueError:
        raise HTTPException(status_code=422, detail="Idempotency key must be a UUID") from None


def _utc(value: datetime) -> datetime:
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value.astimezone(timezone.utc)


def _expire_before_request(db: Session, conversation_id: str, listing_id: str | None = None) -> list[tuple[str, str, str]]:
    changes = expire_due_marketplace_records(db, conversation_id=conversation_id, listing_id=listing_id)
    if changes:
        db.commit()
        notify_marketplace_changes(db, changes)
    return changes


def _lock_conversation(db: Session, conversation_id: str, user: User) -> ChatConversation:
    """Serializes state changes within one enquiry using a transactional row update."""
    result = db.execute(update(ChatConversation).where(
        ChatConversation.id == conversation_id,
        or_participant(user.id),
    ).values(marketplace_version=ChatConversation.marketplace_version + 1))
    if result.rowcount != 1:
        raise HTTPException(status_code=404, detail="Conversation not found")
    db.flush()
    conversation = db.get(ChatConversation, conversation_id)
    if conversation is None:
        raise HTTPException(status_code=404, detail="Conversation not found")
    return conversation


def or_participant(user_id: str):
    return (ChatConversation.participant_a_id == user_id) | (ChatConversation.participant_b_id == user_id)


def _offer_public(offer: ChatMarketplaceOffer, db: Session) -> MarketplaceOfferPublic:
    creator = db.get(User, offer.creator_id)
    return MarketplaceOfferPublic(
        id=offer.id,
        conversation_id=offer.conversation_id,
        listing_id=offer.listing_id,
        listing_title_snapshot=offer.listing_title_snapshot,
        creator_id=offer.creator_id,
        creator_display_name=creator.display_name if creator else "Marketplace user",
        recipient_id=offer.recipient_id,
        predecessor_id=offer.predecessor_id,
        quantity=decimal_text(offer.quantity),
        quantity_unit=offer.quantity_unit,
        original_unit_price_minor=offer.original_unit_price_minor,
        original_total_minor=offer.original_total_minor,
        proposed_total_minor=offer.proposed_total_minor,
        currency_code=offer.currency_code,
        currency_exponent=offer.currency_exponent,
        status=offer.status,
        created_at=offer.created_at,
        expires_at=offer.expires_at,
        updated_at=offer.updated_at,
    )


def _reservation_public(reservation: ProductReservation) -> ProductReservationPublic:
    return ProductReservationPublic(
        id=reservation.id,
        offer_id=reservation.offer_id,
        conversation_id=reservation.conversation_id,
        listing_id=reservation.listing_id,
        listing_title_snapshot=reservation.listing_title_snapshot,
        buyer_id=reservation.buyer_id,
        seller_id=reservation.seller_id,
        quantity=decimal_text(reservation.quantity),
        quantity_unit=reservation.quantity_unit,
        agreed_total_minor=reservation.agreed_total_minor,
        currency_code=reservation.currency_code,
        currency_exponent=reservation.currency_exponent,
        status=reservation.status,
        created_at=reservation.created_at,
        expires_at=reservation.expires_at,
        cancelled_at=reservation.cancelled_at,
        cancelled_by=reservation.cancelled_by,
    )


def _event_public(event: ChatMarketplaceEvent, db: Session) -> MarketplaceEventPublic:
    offer = db.get(ChatMarketplaceOffer, event.offer_id) if event.offer_id else None
    reservation = db.get(ProductReservation, event.reservation_id) if event.reservation_id else None
    return MarketplaceEventPublic(
        id=event.id,
        conversation_id=event.conversation_id,
        event_type=event.event_type,
        created_at=event.created_at,
        offer=_offer_public(offer, db) if offer else None,
        reservation=_reservation_public(reservation) if reservation else None,
    )


def _offer_from_request(
    *, conversation: ChatConversation, listing: Listing, creator: User, recipient_id: str,
    quantity_text: str, proposed_total_minor: int, idempotency_key: str,
    predecessor_id: str | None, now: datetime,
) -> ChatMarketplaceOffer:
    if proposed_total_minor <= 0:
        raise HTTPException(status_code=422, detail="Offer total must be greater than zero")
    quantity = parse_quantity(quantity_text, listing.quantity_unit)
    available = available_quantity(listing)
    if quantity > available:
        raise HTTPException(status_code=409, detail="Requested quantity exceeds available inventory")
    unit_price_minor = listing.price_minor_units
    if unit_price_minor is None:
        unit_price_minor = int((Decimal(str(listing.price)) * (Decimal(10) ** listing.currency_exponent)).to_integral_value())
    original_total_minor = calculated_total_minor(unit_price_minor, quantity)
    return ChatMarketplaceOffer(
        id=str(uuid.uuid4()),
        conversation_id=conversation.id,
        listing_id=listing.id,
        creator_id=creator.id,
        recipient_id=recipient_id,
        predecessor_id=predecessor_id,
        listing_title_snapshot=listing.title,
        quantity=quantity,
        quantity_unit=listing.quantity_unit,
        original_unit_price_minor=unit_price_minor,
        original_total_minor=original_total_minor,
        proposed_total_minor=proposed_total_minor,
        currency_code=listing.currency_code,
        currency_exponent=listing.currency_exponent,
        status="PENDING",
        idempotency_key=idempotency_key,
        created_at=now,
        expires_at=now + timedelta(hours=OFFER_TTL_HOURS),
        updated_at=now,
    )


def _find_existing_idempotent_offer(db: Session, creator_id: str, key: str) -> ChatMarketplaceOffer | None:
    return db.scalar(select(ChatMarketplaceOffer).where(
        ChatMarketplaceOffer.creator_id == creator_id,
        ChatMarketplaceOffer.idempotency_key == key,
    ))


def _same_offer_request(offer: ChatMarketplaceOffer, quantity: Decimal, total: int,
                        conversation_id: str, predecessor_id: str | None) -> bool:
    return (
        offer.conversation_id == conversation_id and offer.quantity == quantity
        and offer.proposed_total_minor == total and offer.predecessor_id == predecessor_id
    )


def _rate_limit_offer(db: Session, user_id: str, now: datetime) -> None:
    count = db.scalar(select(func.count()).select_from(ChatMarketplaceOffer).where(
        ChatMarketplaceOffer.creator_id == user_id,
        ChatMarketplaceOffer.created_at >= now - timedelta(seconds=60),
    )) or 0
    if count >= MAX_OFFERS_PER_MINUTE:
        raise HTTPException(status_code=429, detail="Too many offers. Try again shortly.", headers={"Retry-After": "60"})


def _active_reservation(db: Session, conversation_id: str, listing_id: str) -> ProductReservation | None:
    conversation = db.get(ChatConversation, conversation_id)
    return db.scalar(select(ProductReservation).where(
        ProductReservation.conversation_id.in_(thread_ids(conversation, db)),
        ProductReservation.listing_id == listing_id,
        ProductReservation.status == "ACTIVE",
    ))


def _current_listing(conversation: ChatConversation, db: Session) -> Listing:
    listing = db.get(Listing, conversation.listing_id) if conversation.listing_id else None
    if listing is None or listing.status != "available":
        raise HTTPException(status_code=409, detail="This listing is no longer available")
    return listing


@router.get("/marketplace-events", response_model=MarketplaceEventsResponse)
def get_marketplace_events(
    conversation_id: str,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> MarketplaceEventsResponse:
    conversation = _require_conversation(conversation_id, user, db)
    ids = thread_ids(conversation, db)
    for id in ids:
        _expire_before_request(db, id)
    events = db.scalars(select(ChatMarketplaceEvent)
        .where(ChatMarketplaceEvent.conversation_id.in_(ids))
        .order_by(ChatMarketplaceEvent.created_at, ChatMarketplaceEvent.id)).all()
    return MarketplaceEventsResponse(events=[_event_public(event, db) for event in events])


@router.get("/offers/{offer_id}", response_model=MarketplaceOfferPublic)
def get_offer(offer_id: str, conversation_id: str, user: User = Depends(get_current_user),
              db: Session = Depends(get_db)) -> MarketplaceOfferPublic:
    conversation = _require_conversation(conversation_id, user, db)
    offer = db.get(ChatMarketplaceOffer, offer_id)
    if offer is None or offer.conversation_id != conversation_id:
        raise HTTPException(status_code=404, detail="Offer not found")
    changes = _expire_before_request(db, conversation.id, offer.listing_id)
    if changes:
        db.expire_all()
        offer = db.get(ChatMarketplaceOffer, offer_id)
    return _offer_public(offer, db)


@router.get("/reservations", response_model=list[ProductReservationPublic])
def get_reservations(conversation_id: str, user: User = Depends(get_current_user),
                     db: Session = Depends(get_db)) -> list[ProductReservationPublic]:
    _require_conversation(conversation_id, user, db)
    _expire_before_request(db, conversation_id)
    rows = db.scalars(select(ProductReservation).where(
        ProductReservation.conversation_id == conversation_id
    ).order_by(ProductReservation.created_at, ProductReservation.id)).all()
    return [_reservation_public(row) for row in rows]


@router.get("/reservations/{reservation_id}", response_model=ProductReservationPublic)
def get_reservation(reservation_id: str, conversation_id: str, user: User = Depends(get_current_user),
                    db: Session = Depends(get_db)) -> ProductReservationPublic:
    _require_conversation(conversation_id, user, db)
    _expire_before_request(db, conversation_id)
    reservation = db.get(ProductReservation, reservation_id)
    if reservation is None or reservation.conversation_id != conversation_id:
        raise HTTPException(status_code=404, detail="Reservation not found")
    return _reservation_public(reservation)


@router.post("/offers", response_model=MarketplaceOfferPublic, status_code=status.HTTP_201_CREATED)
def create_offer(conversation_id: str, payload: MarketplaceOfferCreate,
                user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> MarketplaceOfferPublic:
    conversation = _require_conversation(conversation_id, user, db)
    key = _canonical_key(payload.idempotency_key)
    existing = _find_existing_idempotent_offer(db, user.id, key)
    if existing:
        try:
            requested_quantity = parse_quantity(payload.quantity, existing.quantity_unit)
        except HTTPException:
            raise HTTPException(status_code=409, detail="Idempotency key was already used for a different offer") from None
        if (not _same_offer_request(existing, requested_quantity, payload.proposed_total_minor, conversation_id, None)
                or (payload.listing_id is not None and payload.listing_id != existing.listing_id)):
            raise HTTPException(status_code=409, detail="Idempotency key was already used for a different offer")
        return _offer_public(existing, db)
    _expire_before_request(db, conversation.id, conversation.listing_id)
    conversation = _lock_conversation(db, conversation.id, user)
    listing = db.get(Listing, payload.listing_id) if payload.listing_id else _current_listing(conversation, db)
    if listing is None or listing.status != "available" or listing.seller_id not in (conversation.participant_a_id, conversation.participant_b_id):
        raise HTTPException(status_code=404, detail="Listing not found in this chat")
    requested_quantity = parse_quantity(payload.quantity, listing.quantity_unit)
    if _active_reservation(db, conversation.id, listing.id):
        raise HTTPException(status_code=409, detail="Cancel the active reservation before starting another offer")
    if db.scalar(select(ChatMarketplaceOffer.id).where(
        ChatMarketplaceOffer.conversation_id.in_(thread_ids(conversation, db)),
        ChatMarketplaceOffer.listing_id == listing.id,
        ChatMarketplaceOffer.status == "PENDING",
    )):
        raise HTTPException(status_code=409, detail="A pending offer already exists in this conversation")
    _rate_limit_offer(db, user.id, datetime.now(timezone.utc))
    recipient_id = conversation.participant_b_id if conversation.participant_a_id == user.id else conversation.participant_a_id
    offer = _offer_from_request(
        conversation=conversation, listing=listing, creator=user, recipient_id=recipient_id,
        quantity_text=payload.quantity, proposed_total_minor=payload.proposed_total_minor,
        idempotency_key=key, predecessor_id=None, now=datetime.now(timezone.utc),
    )
    db.add(offer)
    db.flush()
    db.add(ChatMarketplaceEvent(conversation_id=conversation.id, event_type="OFFER", offer_id=offer.id,
                                created_at=offer.created_at))
    conversation.updated_at = offer.created_at
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        existing = _find_existing_idempotent_offer(db, user.id, key)
        if existing and existing.listing_id == listing.id and _same_offer_request(existing, requested_quantity, payload.proposed_total_minor, conversation_id, None):
            return _offer_public(existing, db)
        raise HTTPException(status_code=409, detail="Offer state changed; refresh and retry") from None
    db.refresh(offer)
    notify_marketplace_changes(db, [(conversation.id, "OFFER_CREATED", offer.id)])
    return _offer_public(offer, db)


@router.post("/offers/{offer_id}/counter", response_model=MarketplaceOfferPublic, status_code=status.HTTP_201_CREATED)
def counter_offer(offer_id: str, conversation_id: str, payload: MarketplaceCounterOfferCreate,
                  user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> MarketplaceOfferPublic:
    conversation = _require_conversation(conversation_id, user, db)
    key = _canonical_key(payload.idempotency_key)
    existing = _find_existing_idempotent_offer(db, user.id, key)
    if existing:
        if existing.predecessor_id != offer_id or existing.conversation_id != conversation_id:
            raise HTTPException(status_code=409, detail="Idempotency key was already used for a different offer")
        try:
            requested_quantity = parse_quantity(payload.quantity, existing.quantity_unit)
        except HTTPException:
            raise HTTPException(status_code=409, detail="Idempotency key was already used for a different offer") from None
        if not _same_offer_request(existing, requested_quantity, payload.proposed_total_minor, conversation_id, offer_id):
            raise HTTPException(status_code=409, detail="Idempotency key was already used for a different offer")
        return _offer_public(existing, db)
    _expire_before_request(db, conversation.id, conversation.listing_id)
    conversation = _lock_conversation(db, conversation.id, user)
    previous = db.get(ChatMarketplaceOffer, offer_id)
    if previous is None or previous.conversation_id != conversation.id:
        raise HTTPException(status_code=404, detail="Offer not found")
    if payload.listing_id is not None and payload.listing_id != previous.listing_id:
        raise HTTPException(status_code=409, detail="Counteroffer must refer to the original product")
    if previous.recipient_id != user.id:
        raise HTTPException(status_code=403, detail="Only the offer recipient may counter it")
    if previous.status == "COUNTERED" and previous.state_action_idempotency_key == key:
        child = db.scalar(select(ChatMarketplaceOffer).where(ChatMarketplaceOffer.predecessor_id == previous.id))
        if child and child.quantity == parse_quantity(payload.quantity, child.quantity_unit) \
                and child.proposed_total_minor == payload.proposed_total_minor:
            return _offer_public(child, db)
        if child:
            raise HTTPException(status_code=409, detail="Idempotency key was already used for a different counteroffer")
    if previous.status != "PENDING":
        raise HTTPException(status_code=409, detail="Only pending offers can be countered")
    if _utc(previous.expires_at) <= datetime.now(timezone.utc):
        raise HTTPException(status_code=409, detail="This offer has expired")
    listing = db.get(Listing, previous.listing_id) if previous.listing_id else None
    if listing is None or listing.status != "available":
        raise HTTPException(status_code=409, detail="This listing is no longer available")
    if previous.quantity_unit != listing.quantity_unit:
        raise HTTPException(status_code=409, detail="Listing unit changed; refresh this offer before countering")
    if _active_reservation(db, conversation.id, listing.id):
        raise HTTPException(status_code=409, detail="An active reservation already exists")
    quantity = parse_quantity(payload.quantity, listing.quantity_unit)
    if quantity > available_quantity(listing):
        raise HTTPException(status_code=409, detail="Requested quantity exceeds available inventory")
    _rate_limit_offer(db, user.id, datetime.now(timezone.utc))
    now = datetime.now(timezone.utc)
    updated = db.execute(update(ChatMarketplaceOffer).where(
        ChatMarketplaceOffer.id == previous.id,
        ChatMarketplaceOffer.status == "PENDING",
        ChatMarketplaceOffer.recipient_id == user.id,
        ChatMarketplaceOffer.expires_at > now,
    ).values(status="COUNTERED", state_action_idempotency_key=key, updated_at=now)
        .execution_options(synchronize_session=False))
    if updated.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Offer state changed; refresh and retry")
    child = _offer_from_request(
        conversation=conversation, listing=listing, creator=user, recipient_id=previous.creator_id,
        quantity_text=payload.quantity, proposed_total_minor=payload.proposed_total_minor,
        idempotency_key=key, predecessor_id=previous.id, now=now,
    )
    db.add(child)
    db.flush()
    db.add(ChatMarketplaceEvent(conversation_id=conversation.id, event_type="OFFER", offer_id=child.id, created_at=now))
    conversation.updated_at = now
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        existing = _find_existing_idempotent_offer(db, user.id, key)
        if existing and existing.predecessor_id == offer_id:
            return _offer_public(existing, db)
        raise HTTPException(status_code=409, detail="Offer state changed; refresh and retry") from None
    db.refresh(child)
    notify_marketplace_changes(db, [(conversation.id, "OFFER_COUNTERED", previous.id),
                                    (conversation.id, "OFFER_CREATED", child.id)])
    return _offer_public(child, db)


def _transition_offer(offer_id: str, conversation_id: str, user: User, payload: MarketplaceActionRequest,
                      target: str, actor_field: str, db: Session) -> MarketplaceOfferPublic:
    conversation = _require_conversation(conversation_id, user, db)
    offer = db.get(ChatMarketplaceOffer, offer_id)
    if offer is None or offer.conversation_id != conversation_id:
        raise HTTPException(status_code=404, detail="Offer not found")
    key = _canonical_key(payload.idempotency_key)
    actor_id = getattr(offer, actor_field)
    if actor_id != user.id:
        raise HTTPException(status_code=403, detail=f"Only the offer {actor_field.replace('_id', '')} may perform this action")
    _expire_before_request(db, conversation.id, offer.listing_id)
    conversation = _lock_conversation(db, conversation.id, user)
    offer = db.get(ChatMarketplaceOffer, offer_id)
    if offer.status == target and offer.state_action_idempotency_key == key:
        return _offer_public(offer, db)
    if offer.status != "PENDING":
        raise HTTPException(status_code=409, detail="Only pending offers can be changed")
    now = datetime.now(timezone.utc)
    if _utc(offer.expires_at) <= now:
        raise HTTPException(status_code=409, detail="This offer has expired")
    result = db.execute(update(ChatMarketplaceOffer).where(
        ChatMarketplaceOffer.id == offer.id,
        ChatMarketplaceOffer.status == "PENDING",
        ChatMarketplaceOffer.expires_at > now,
        getattr(ChatMarketplaceOffer, actor_field) == user.id,
    ).values(status=target, state_action_idempotency_key=key, updated_at=now)
        .execution_options(synchronize_session=False))
    if result.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Offer state changed; refresh and retry")
    conversation.updated_at = now
    db.commit()
    db.refresh(offer)
    notify_marketplace_changes(db, [(conversation.id, f"OFFER_{target}", offer.id)])
    return _offer_public(offer, db)


@router.post("/offers/{offer_id}/accept", response_model=ProductReservationPublic)
def accept_offer(offer_id: str, conversation_id: str, payload: MarketplaceActionRequest,
                 user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> ProductReservationPublic:
    conversation = _require_conversation(conversation_id, user, db)
    key = _canonical_key(payload.idempotency_key)
    offer = db.get(ChatMarketplaceOffer, offer_id)
    if offer is None or offer.conversation_id != conversation_id:
        raise HTTPException(status_code=404, detail="Offer not found")
    if offer.recipient_id != user.id:
        raise HTTPException(status_code=403, detail="Only the offer recipient may accept it")
    _expire_before_request(db, conversation.id, offer.listing_id)
    conversation = _lock_conversation(db, conversation.id, user)
    offer = db.get(ChatMarketplaceOffer, offer_id)
    if offer.status == "ACCEPTED" and offer.state_action_idempotency_key == key:
        reservation = db.scalar(select(ProductReservation).where(ProductReservation.offer_id == offer.id))
        if reservation:
            return _reservation_public(reservation)
    if offer.status != "PENDING":
        raise HTTPException(status_code=409, detail="Only pending offers can be accepted")
    now = datetime.now(timezone.utc)
    if _utc(offer.expires_at) <= now:
        raise HTTPException(status_code=409, detail="This offer has expired")
    listing = db.get(Listing, offer.listing_id) if offer.listing_id else None
    if listing is None or listing.status != "available":
        raise HTTPException(status_code=409, detail="This listing is no longer available")
    if offer.quantity_unit != listing.quantity_unit:
        raise HTTPException(status_code=409, detail="Listing unit changed; this offer can no longer be accepted")
    participants = {conversation.participant_a_id, conversation.participant_b_id}
    seller_id = listing.seller_id
    buyer_id = next((id for id in participants if id != seller_id), None)
    if listing.seller_id != seller_id or buyer_id is None or buyer_id == seller_id or {offer.creator_id, offer.recipient_id} != {buyer_id, seller_id}:
        raise HTTPException(status_code=409, detail="Offer no longer matches this listing conversation")
    if offer.creator_id not in participants or offer.recipient_id not in participants:
        raise HTTPException(status_code=409, detail="Offer participants no longer match this conversation")
    if offer.listing_id != listing.id:
        raise HTTPException(status_code=409, detail="Offer no longer matches this listing")
    if db.scalar(select(ProductReservation.id).where(ProductReservation.offer_id == offer.id)):
        raise HTTPException(status_code=409, detail="This offer already has a reservation")
    if _active_reservation(db, conversation.id, listing.id):
        raise HTTPException(status_code=409, detail="This conversation already has an active reservation")
    if offer.quantity > available_quantity(listing):
        raise HTTPException(status_code=409, detail="Insufficient unreserved inventory")

    # This is the inventory race guard: the condition and counter update are one SQL statement.
    reserved = db.execute(update(Listing).where(
        Listing.id == listing.id,
        Listing.status == "available",
        Listing.inventory_quantity - Listing.reserved_quantity >= offer.quantity,
    ).values(
        reserved_quantity=Listing.reserved_quantity + offer.quantity,
        inventory_version=Listing.inventory_version + 1,
    ))
    if reserved.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Insufficient unreserved inventory")
    transitioned = db.execute(update(ChatMarketplaceOffer).where(
        ChatMarketplaceOffer.id == offer.id,
        ChatMarketplaceOffer.status == "PENDING",
        ChatMarketplaceOffer.recipient_id == user.id,
        ChatMarketplaceOffer.expires_at > now,
    ).values(status="ACCEPTED", state_action_idempotency_key=key, updated_at=now)
        .execution_options(synchronize_session=False))
    if transitioned.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Offer state changed; refresh and retry")

    conversation = db.get(ChatConversation, conversation_id)
    reservation = ProductReservation(
        id=str(uuid.uuid4()),
        offer_id=offer.id,
        conversation_id=conversation_id,
        listing_id=listing.id,
        buyer_id=buyer_id,
        seller_id=seller_id,
        listing_title_snapshot=offer.listing_title_snapshot,
        quantity=offer.quantity,
        quantity_unit=offer.quantity_unit,
        agreed_total_minor=offer.proposed_total_minor,
        currency_code=offer.currency_code,
        currency_exponent=offer.currency_exponent,
        status="ACTIVE",
        created_at=now,
        expires_at=now + timedelta(hours=RESERVATION_DURATION_HOURS),
    )
    db.add(reservation)
    db.flush()
    from app.transactions import ensure_transaction
    ensure_transaction(db, reservation)
    db.add(ChatMarketplaceEvent(conversation_id=conversation_id, event_type="RESERVATION",
                                reservation_id=reservation.id, created_at=now))
    conversation.updated_at = now
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        existing = db.scalar(select(ProductReservation).where(ProductReservation.offer_id == offer_id))
        current_offer = db.scalar(select(ChatMarketplaceOffer).where(
            ChatMarketplaceOffer.id == offer_id,
        ).execution_options(populate_existing=True))
        if existing and current_offer and current_offer.state_action_idempotency_key == key:
            return _reservation_public(existing)
        raise HTTPException(status_code=409, detail="Reservation state changed; refresh and retry") from None
    db.refresh(reservation)
    notify_marketplace_changes(db, [(conversation_id, "OFFER_ACCEPTED", offer.id),
                                    (conversation_id, "RESERVATION_CREATED", reservation.id)])
    return _reservation_public(reservation)


@router.post("/offers/{offer_id}/decline", response_model=MarketplaceOfferPublic)
def decline_offer(offer_id: str, conversation_id: str, payload: MarketplaceActionRequest,
                  user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> MarketplaceOfferPublic:
    return _transition_offer(offer_id, conversation_id, user, payload, "DECLINED", "recipient_id", db)


@router.post("/offers/{offer_id}/withdraw", response_model=MarketplaceOfferPublic)
def withdraw_offer(offer_id: str, conversation_id: str, payload: MarketplaceActionRequest,
                   user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> MarketplaceOfferPublic:
    return _transition_offer(offer_id, conversation_id, user, payload, "WITHDRAWN", "creator_id", db)


@router.post("/reservations/{reservation_id}/cancel", response_model=ProductReservationPublic)
def cancel_reservation(reservation_id: str, conversation_id: str, payload: MarketplaceActionRequest,
                       user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> ProductReservationPublic:
    conversation = _require_conversation(conversation_id, user, db)
    reservation = db.get(ProductReservation, reservation_id)
    if reservation is None or reservation.conversation_id != conversation.id:
        raise HTTPException(status_code=404, detail="Reservation not found")
    from app.models import PurchaseTransaction
    from app.routers.transactions import change, TransactionAction
    transaction = db.scalar(select(PurchaseTransaction).where(PurchaseTransaction.reservation_id == reservation.id))
    if transaction:
        change(transaction.id, "cancel", TransactionAction(idempotency_key=payload.idempotency_key), user, db)
        db.refresh(reservation)
        return _reservation_public(reservation)
    key = _canonical_key(payload.idempotency_key)
    _expire_before_request(db, conversation.id, reservation.listing_id)
    _lock_conversation(db, conversation.id, user)
    reservation = db.get(ProductReservation, reservation_id)
    if reservation.status == "CANCELLED" and reservation.action_idempotency_key == key:
        return _reservation_public(reservation)
    if reservation.status != "ACTIVE":
        raise HTTPException(status_code=409, detail="Only active reservations can be cancelled")
    now = datetime.now(timezone.utc)
    result = db.execute(update(ProductReservation).where(
        ProductReservation.id == reservation.id,
        ProductReservation.status == "ACTIVE",
        ProductReservation.expires_at > now,
    ).values(status="CANCELLED", cancelled_at=now, cancelled_by=user.id, action_idempotency_key=key)
        .execution_options(synchronize_session=False))
    if result.rowcount != 1:
        db.rollback()
        raise HTTPException(status_code=409, detail="Reservation state changed; refresh and retry")
    if reservation.listing_id:
        released = db.execute(update(Listing).where(
            Listing.id == reservation.listing_id,
            Listing.reserved_quantity >= reservation.quantity,
        ).values(
            reserved_quantity=Listing.reserved_quantity - reservation.quantity,
            inventory_version=Listing.inventory_version + 1,
        ))
        if released.rowcount != 1:
            db.rollback()
            raise HTTPException(status_code=409, detail="Inventory changed; refresh and try again")
    invalidate_reservation_pickup_state(db, reservation.id, "CANCELLED")
    conversation.updated_at = now
    db.commit()
    db.refresh(reservation)
    notify_marketplace_changes(db, [(conversation.id, "RESERVATION_CANCELLED", reservation.id)])
    return _reservation_public(reservation)

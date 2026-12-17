"""Defines SQLAlchemy user, signup-challenge, and listing tables."""

import uuid
from datetime import datetime, timezone
from decimal import Decimal

from sqlalchemy import Boolean, JSON, BigInteger, CheckConstraint, DateTime, Float, ForeignKey, Index, Integer, Numeric, String, Text, UniqueConstraint, text
from sqlalchemy.orm import Mapped, mapped_column

from app.database import Base


def utc_now() -> datetime:
    """Returns the current UTC timestamp for model defaults."""
    return datetime.now(timezone.utc)


class User(Base):
    """Stores a HereBuy account and its unique login identifiers."""
    __tablename__ = "users"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    username: Mapped[str | None] = mapped_column(String(32), unique=True, index=True, nullable=True)
    phone_number: Mapped[str | None] = mapped_column(String(16), unique=True, index=True, nullable=True)
    email: Mapped[str | None] = mapped_column(String(320), unique=True, index=True, nullable=True)
    display_name: Mapped[str] = mapped_column(String(80), nullable=False)
    password_hash: Mapped[str] = mapped_column(String(512), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    hide_presence: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    last_seen_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class SignupVerification(Base):
    """Stores a pending email signup challenge and its expiry and attempt state."""
    __tablename__ = "signup_verifications"
    __table_args__ = (
        Index("ix_signup_verifications_email_created", "email", "created_at"),
        Index("uq_signup_verifications_email", "email", unique=True),
        Index("uq_signup_verifications_username", "username", unique=True),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    username: Mapped[str] = mapped_column(String(32), nullable=False)
    email: Mapped[str] = mapped_column(String(320), nullable=False)
    password_hash: Mapped[str] = mapped_column(String(512), nullable=False)
    code_hash: Mapped[str] = mapped_column(String(64), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    attempts: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    resend_count: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    consumed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class Listing(Base):
    """Stores a seller-managed marketplace listing and its pickup coordinate."""
    __tablename__ = "listings"
    __table_args__ = (
        Index("ix_listings_status_created", "status", "created_at"),
        Index("ix_listings_location", "latitude", "longitude"),
        Index("ix_listings_status_location", "status", "latitude", "longitude"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    seller_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    title: Mapped[str] = mapped_column(String(100), nullable=False)
    description: Mapped[str] = mapped_column(Text, default="", nullable=False)
    category: Mapped[str] = mapped_column(String(40), nullable=False)
    price: Mapped[float] = mapped_column(Float, nullable=False)
    price_minor_units: Mapped[int | None] = mapped_column(BigInteger, nullable=True)
    currency_code: Mapped[str] = mapped_column(String(3), default="INR", nullable=False)
    currency_exponent: Mapped[int] = mapped_column(Integer, default=2, nullable=False)
    inventory_quantity: Mapped[Decimal] = mapped_column(Numeric(18, 3), default=Decimal("1.000"), nullable=False)
    sold_quantity: Mapped[Decimal] = mapped_column(Numeric(18, 3), default=Decimal("0.000"), nullable=False)
    reserved_quantity: Mapped[Decimal] = mapped_column(Numeric(18, 3), default=Decimal("0.000"), nullable=False)
    quantity_unit: Mapped[str] = mapped_column(String(16), default="piece", nullable=False)
    inventory_version: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    photo_urls: Mapped[list[str]] = mapped_column(JSON, default=list, nullable=False)
    pickup_area: Mapped[str] = mapped_column(String(120), default="", nullable=False)
    # A seller-selected pickup pin for this listing, never the seller's live location.
    latitude: Mapped[float] = mapped_column(Float, nullable=False)
    longitude: Mapped[float] = mapped_column(Float, nullable=False)
    status: Mapped[str] = mapped_column(String(20), default="available", nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)


class PushDevice(Base):
    """Stores an authenticated user's FCM token and last alert location/radius."""
    __tablename__ = "push_devices"
    __table_args__ = (Index("ix_push_devices_user_id", "user_id"),)

    token: Mapped[str] = mapped_column(String(512), primary_key=True)
    user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    latitude: Mapped[float | None] = mapped_column(Float, nullable=True)
    longitude: Mapped[float | None] = mapped_column(Float, nullable=True)
    radius_meters: Mapped[int] = mapped_column(Integer, default=5_000, nullable=False)
    show_chat_previews: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)


class ChatPublicKey(Base):
    """Stores a client's public chat keys; private keys never reach the API."""
    __tablename__ = "chat_public_keys"

    user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    key_version: Mapped[int] = mapped_column(Integer, primary_key=True)
    encryption_public_key: Mapped[str] = mapped_column(Text, nullable=False)
    signing_public_key: Mapped[str] = mapped_column(String(1024), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class ChatConversation(Base):
    """Stores a direct-chat relationship and its non-sensitive marketplace context."""
    __tablename__ = "chat_conversations"
    __table_args__ = (
        Index("uq_chat_conversations_key", "conversation_key", unique=True),
        Index("ix_chat_conversations_participant_a", "participant_a_id"),
        Index("ix_chat_conversations_participant_b", "participant_b_id"),
        Index("ix_chat_conversations_participants_updated", "participant_a_id", "participant_b_id", "updated_at"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    conversation_key: Mapped[str] = mapped_column(String(64), nullable=False)
    participant_a_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    participant_b_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    buyer_id: Mapped[str | None] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=True)
    seller_id: Mapped[str | None] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=True)
    listing_id: Mapped[str | None] = mapped_column(ForeignKey("listings.id", ondelete="SET NULL"), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)
    marketplace_version: Mapped[int] = mapped_column(Integer, default=0, nullable=False)


class ChatListingEnquiry(Base):
    """Product context in a user-to-user thread; message contents stay client encrypted."""
    __tablename__ = "chat_listing_enquiries"
    __table_args__ = (UniqueConstraint("conversation_id", "listing_id", name="uq_chat_listing_enquiry"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    listing_id: Mapped[str] = mapped_column(String(36), nullable=False)
    listing_title_snapshot: Mapped[str] = mapped_column(String(160), nullable=False)
    enquirer_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class ChatMessage(Base):
    """Stores signed ciphertext envelopes only; the server never receives message text."""
    __tablename__ = "chat_messages"
    __table_args__ = (
        Index("ix_chat_messages_conversation_created", "conversation_id", "created_at", "id"),
        Index("ix_chat_messages_recipient_created", "recipient_id", "created_at"),
        Index("ix_chat_messages_sender_created", "sender_id", "created_at"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    sender_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    recipient_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    sender_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    recipient_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    attachment_ids: Mapped[list[str]] = mapped_column(JSON, default=list, nullable=False)
    ciphertext_for_sender: Mapped[str] = mapped_column(Text, nullable=False)
    ciphertext_for_recipient: Mapped[str] = mapped_column(Text, nullable=False)
    signature: Mapped[str] = mapped_column(String(1024), nullable=False)
    # Digest retains idempotent retry checks after the encrypted envelope is erased.
    envelope_sha256: Mapped[str | None] = mapped_column(String(64), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    delivered_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    read_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    payload_expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True, index=True)
    payload_purged_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    payload_expired_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)

    @property
    def payload_available(self) -> bool:
        return bool(self.ciphertext_for_sender or self.ciphertext_for_recipient)


class ChatAttachment(Base):
    """Stores only participant-encrypted image payloads and public validation metadata."""
    __tablename__ = "chat_attachments"
    __table_args__ = (
        Index("ix_chat_attachments_conversation_created", "conversation_id", "created_at"),
        Index("ix_chat_attachments_recipient", "recipient_id"),
        Index("ix_chat_attachments_sender_created", "sender_id", "created_at"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    message_id: Mapped[str] = mapped_column(String(36), nullable=False)
    sender_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    recipient_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    sender_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    recipient_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    media_type: Mapped[str] = mapped_column(String(32), nullable=False)
    ciphertext_for_sender: Mapped[str] = mapped_column(Text, nullable=False)
    ciphertext_for_recipient: Mapped[str] = mapped_column(Text, nullable=False)
    signature: Mapped[str] = mapped_column(String(1024), nullable=False)
    size_bytes: Mapped[int] = mapped_column(Integer, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    payload_expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True, index=True)
    payload_purged_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    payload_expired_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class ChatReadState(Base):
    """Participant read cursor. Message content stays encrypted."""
    __tablename__ = "chat_read_states"
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), primary_key=True)
    user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    message_id: Mapped[str] = mapped_column(String(36), nullable=False)
    read_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class ChatDeliveryState(Base):
    """Monotonic per-participant acknowledgement cursor used to sync delivered receipts."""
    __tablename__ = "chat_delivery_states"
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), primary_key=True)
    user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    message_id: Mapped[str] = mapped_column(String(36), nullable=False)
    delivered_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class ChatBlock(Base):
    __tablename__ = "chat_blocks"
    user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    blocked_user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class ChatReport(Base):
    """Reports retain only content that a participant explicitly selected as evidence."""
    __tablename__ = "chat_reports"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    reporter_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    reason: Mapped[str] = mapped_column(String(40), nullable=False)
    selected_evidence: Mapped[list[dict] | None] = mapped_column(JSON, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class ChatMarketplaceOffer(Base):
    """Backend-authoritative immutable price/quantity snapshot for one negotiation turn."""
    __tablename__ = "chat_marketplace_offers"
    __table_args__ = (
        Index("ix_chat_marketplace_offers_conversation_created", "conversation_id", "created_at", "id"),
        Index("ix_chat_marketplace_offers_creator_created", "creator_id", "created_at"),
        Index("uq_chat_pending_offer_product", "conversation_id", "listing_id", unique=True,
              sqlite_where=text("status = 'PENDING'"), postgresql_where=text("status = 'PENDING'")),
        UniqueConstraint("creator_id", "idempotency_key", name="uq_chat_marketplace_offer_idempotency"),
        CheckConstraint("quantity > 0", name="ck_chat_marketplace_offer_positive_quantity"),
        CheckConstraint("proposed_total_minor >= 0", name="ck_chat_marketplace_offer_nonnegative_total"),
        CheckConstraint("status IN ('PENDING','ACCEPTED','DECLINED','COUNTERED','WITHDRAWN','EXPIRED')",
                        name="ck_chat_marketplace_offer_status"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    listing_id: Mapped[str | None] = mapped_column(ForeignKey("listings.id", ondelete="SET NULL"), nullable=True)
    creator_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    recipient_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    predecessor_id: Mapped[str | None] = mapped_column(ForeignKey("chat_marketplace_offers.id", ondelete="SET NULL"), nullable=True)
    listing_title_snapshot: Mapped[str] = mapped_column(String(100), nullable=False)
    quantity: Mapped[Decimal] = mapped_column(Numeric(18, 3), nullable=False)
    quantity_unit: Mapped[str] = mapped_column(String(16), nullable=False)
    original_unit_price_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    original_total_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    proposed_total_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    currency_code: Mapped[str] = mapped_column(String(3), nullable=False)
    currency_exponent: Mapped[int] = mapped_column(Integer, nullable=False)
    status: Mapped[str] = mapped_column(String(12), default="PENDING", nullable=False)
    idempotency_key: Mapped[str] = mapped_column(String(36), nullable=False)
    state_action_idempotency_key: Mapped[str | None] = mapped_column(String(36), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)


class ProductReservation(Base):
    """A temporary hold against listing inventory; cancellation/expiry releases it."""
    __tablename__ = "product_reservations"
    __table_args__ = (
        Index("ix_reservations_buyer_created", "buyer_id", "created_at"),
        Index("ix_reservations_seller_created", "seller_id", "created_at"),
        Index("ix_product_reservations_listing_status_expiry", "listing_id", "status", "expires_at"),
        Index("ix_product_reservations_conversation_created", "conversation_id", "created_at"),
        Index("uq_chat_active_reservation_product", "conversation_id", "listing_id", unique=True,
              sqlite_where=text("status = 'ACTIVE'"), postgresql_where=text("status = 'ACTIVE'")),
        UniqueConstraint("offer_id", name="uq_product_reservation_offer"),
        CheckConstraint("quantity > 0", name="ck_product_reservation_positive_quantity"),
        CheckConstraint("status IN ('ACTIVE','FULFILLED','CANCELLED','EXPIRED')", name="ck_product_reservation_status"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    offer_id: Mapped[str] = mapped_column(ForeignKey("chat_marketplace_offers.id", ondelete="CASCADE"), nullable=False)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    listing_id: Mapped[str | None] = mapped_column(ForeignKey("listings.id", ondelete="SET NULL"), nullable=True)
    buyer_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    seller_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    listing_title_snapshot: Mapped[str] = mapped_column(String(100), nullable=False)
    quantity: Mapped[Decimal] = mapped_column(Numeric(18, 3), nullable=False)
    quantity_unit: Mapped[str] = mapped_column(String(16), nullable=False)
    agreed_total_minor: Mapped[int] = mapped_column(BigInteger, nullable=False)
    currency_code: Mapped[str] = mapped_column(String(3), nullable=False)
    currency_exponent: Mapped[int] = mapped_column(Integer, nullable=False)
    status: Mapped[str] = mapped_column(String(10), default="ACTIVE", nullable=False)
    action_idempotency_key: Mapped[str | None] = mapped_column(String(36), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    cancelled_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    cancelled_by: Mapped[str | None] = mapped_column(ForeignKey("users.id", ondelete="SET NULL"), nullable=True)


class ChatMarketplaceEvent(Base):
    """Stable timeline entry pointing at an offer or reservation's current authoritative state."""
    __tablename__ = "chat_marketplace_events"
    __table_args__ = (
        Index("ix_chat_marketplace_events_conversation_created", "conversation_id", "created_at", "id"),
        UniqueConstraint("offer_id", name="uq_chat_marketplace_event_offer"),
        UniqueConstraint("reservation_id", name="uq_chat_marketplace_event_reservation"),
        CheckConstraint("(offer_id IS NOT NULL AND reservation_id IS NULL) OR "
                        "(offer_id IS NULL AND reservation_id IS NOT NULL)", name="ck_chat_marketplace_event_target"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    event_type: Mapped[str] = mapped_column(String(12), nullable=False)
    offer_id: Mapped[str | None] = mapped_column(ForeignKey("chat_marketplace_offers.id", ondelete="CASCADE"), nullable=True)
    reservation_id: Mapped[str | None] = mapped_column(ForeignKey("product_reservations.id", ondelete="CASCADE"), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class PickupAppointment(Base):
    """Backend-authoritative proposed or confirmed pickup time; optional notes stay encrypted."""
    __tablename__ = "pickup_appointments"
    __table_args__ = (
        Index("ix_pickup_appointments_conversation_created", "conversation_id", "created_at"),
        Index("ix_pickup_appointments_reservation_time", "reservation_id", "scheduled_at"),
        Index("uq_pickup_appointments_pending_reservation", "reservation_id", unique=True,
              sqlite_where=text("status = 'PENDING'"), postgresql_where=text("status = 'PENDING'")),
        UniqueConstraint("creator_id", "idempotency_key", name="uq_pickup_appointment_idempotency"),
        CheckConstraint("status IN ('PENDING','CONFIRMED','DECLINED','SUPERSEDED','WITHDRAWN','CANCELLED','EXPIRED')",
                        name="ck_pickup_appointment_status"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    reservation_id: Mapped[str] = mapped_column(ForeignKey("product_reservations.id", ondelete="CASCADE"), nullable=False)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    listing_id: Mapped[str | None] = mapped_column(ForeignKey("listings.id", ondelete="SET NULL"), nullable=True)
    creator_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    recipient_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    supersedes_id: Mapped[str | None] = mapped_column(ForeignKey("pickup_appointments.id", ondelete="SET NULL"), nullable=True)
    scheduled_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    status: Mapped[str] = mapped_column(String(12), default="PENDING", nullable=False)
    # Signed E2EE envelope containing only optional instructions. Server cannot decrypt it.
    payload_id: Mapped[str] = mapped_column(String(36), nullable=False)
    sender_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    recipient_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    ciphertext_for_sender: Mapped[str] = mapped_column(Text, nullable=False)
    ciphertext_for_recipient: Mapped[str] = mapped_column(Text, nullable=False)
    signature: Mapped[str] = mapped_column(String(1024), nullable=False)
    idempotency_key: Mapped[str] = mapped_column(String(36), nullable=False)
    action_idempotency_key: Mapped[str | None] = mapped_column(String(36), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)


class ReservationExtensionRequest(Base):
    """A buyer-requested extension that changes expiry only after seller approval."""
    __tablename__ = "reservation_extension_requests"
    __table_args__ = (
        Index("ix_reservation_extensions_reservation_created", "reservation_id", "created_at"),
        Index("uq_reservation_extensions_pending", "reservation_id", unique=True,
              sqlite_where=text("status = 'PENDING'"), postgresql_where=text("status = 'PENDING'")),
        UniqueConstraint("requester_id", "idempotency_key", name="uq_reservation_extension_idempotency"),
        CheckConstraint("status IN ('PENDING','APPROVED','DECLINED','CANCELLED')", name="ck_reservation_extension_status"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    reservation_id: Mapped[str] = mapped_column(ForeignKey("product_reservations.id", ondelete="CASCADE"), nullable=False)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    requester_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    seller_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    requested_expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    status: Mapped[str] = mapped_column(String(10), default="PENDING", nullable=False)
    idempotency_key: Mapped[str] = mapped_column(String(36), nullable=False)
    action_idempotency_key: Mapped[str | None] = mapped_column(String(36), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, onupdate=utc_now, nullable=False)


class SharedPickupLocation(Base):
    """Versioned seller-shared E2EE pickup payload with plaintext-free server metadata."""
    __tablename__ = "shared_pickup_locations"
    __table_args__ = (
        Index("ix_shared_pickup_locations_conversation_created", "conversation_id", "created_at"),
        Index("uq_shared_pickup_locations_current_conversation", "conversation_id", unique=True,
              sqlite_where=text("status = 'CURRENT'"), postgresql_where=text("status = 'CURRENT'")),
        UniqueConstraint("seller_id", "idempotency_key", name="uq_pickup_location_idempotency"),
        CheckConstraint("status IN ('CURRENT','SUPERSEDED','REVOKED')", name="ck_shared_pickup_location_status"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    reservation_id: Mapped[str] = mapped_column(ForeignKey("product_reservations.id", ondelete="CASCADE"), nullable=False)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    listing_id: Mapped[str | None] = mapped_column(ForeignKey("listings.id", ondelete="SET NULL"), nullable=True)
    seller_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    version: Mapped[int] = mapped_column(Integer, nullable=False)
    status: Mapped[str] = mapped_column(String(12), default="CURRENT", nullable=False)
    source: Mapped[str] = mapped_column(String(16), nullable=False)
    payload_id: Mapped[str] = mapped_column(String(36), nullable=False)
    sender_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    recipient_key_version: Mapped[int] = mapped_column(Integer, nullable=False)
    ciphertext_for_sender: Mapped[str] = mapped_column(Text, nullable=False)
    ciphertext_for_recipient: Mapped[str] = mapped_column(Text, nullable=False)
    signature: Mapped[str] = mapped_column(String(1024), nullable=False)
    idempotency_key: Mapped[str] = mapped_column(String(36), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class PickupReminder(Base):
    """Durable at-most-once reminder marker for confirmed appointments."""
    __tablename__ = "pickup_reminders"
    __table_args__ = (UniqueConstraint("appointment_id", "minutes_before", name="uq_pickup_reminder_appointment_offset"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    appointment_id: Mapped[str] = mapped_column(ForeignKey("pickup_appointments.id", ondelete="CASCADE"), nullable=False)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False)
    minutes_before: Mapped[int] = mapped_column(Integer, nullable=False)
    due_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    sent_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class PurchaseTransaction(Base):
    """Agreed values live on the immutable reservation; only lifecycle lives here."""
    __tablename__ = "purchase_transactions"
    __table_args__ = (
        CheckConstraint("status IN ('ACTIVE','AWAITING_CONFIRMATION','COMPLETED','CANCELLED','EXPIRED','DISPUTED')", name="ck_transaction_status"),
        Index("ix_transactions_created", "created_at", "id"),
    )
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    reservation_id: Mapped[str] = mapped_column(ForeignKey("product_reservations.id", ondelete="RESTRICT"), unique=True, nullable=False)
    product_snapshot: Mapped[dict] = mapped_column(JSON, nullable=False)
    status: Mapped[str] = mapped_column(String(24), default="ACTIVE", nullable=False)
    buyer_confirmed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    seller_confirmed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    cancellation_reason: Mapped[str | None] = mapped_column(String(80))


class TransactionAudit(Base):
    __tablename__ = "transaction_audits"
    __table_args__ = (UniqueConstraint("transaction_id", "actor_id", "idempotency_key", name="uq_transaction_action"),)
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    transaction_id: Mapped[str] = mapped_column(ForeignKey("purchase_transactions.id", ondelete="RESTRICT"), index=True)
    actor_id: Mapped[str | None] = mapped_column(ForeignKey("users.id"))
    idempotency_key: Mapped[str | None] = mapped_column(String(36))
    action: Mapped[str] = mapped_column(String(40), nullable=False)
    detail: Mapped[str | None] = mapped_column(String(80))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)


class TransactionIssue(Base):
    __tablename__ = "transaction_issues"
    __table_args__ = (Index("uq_active_transaction_issue", "transaction_id", unique=True,
        sqlite_where=text("resolved_at IS NULL"), postgresql_where=text("resolved_at IS NULL")),)
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    transaction_id: Mapped[str] = mapped_column(ForeignKey("purchase_transactions.id", ondelete="RESTRICT"), index=True)
    reporter_id: Mapped[str | None] = mapped_column(ForeignKey("users.id"))
    category: Mapped[str] = mapped_column(String(40), nullable=False)
    encrypted_description: Mapped[dict | None] = mapped_column(JSON)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)
    resolved_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class InventoryRestock(Base):
    __tablename__ = "inventory_restocks"
    __table_args__ = (UniqueConstraint("seller_id", "idempotency_key", name="uq_inventory_restock_action"),
                      CheckConstraint("quantity > 0", name="ck_inventory_restock_positive"))
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    listing_id: Mapped[str] = mapped_column(ForeignKey("listings.id", ondelete="RESTRICT"), nullable=False)
    seller_id: Mapped[str] = mapped_column(ForeignKey("users.id"), nullable=False)
    idempotency_key: Mapped[str] = mapped_column(String(36), nullable=False)
    quantity: Mapped[Decimal] = mapped_column(Numeric(18, 3), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utc_now, nullable=False)

"""Defines request and response validation models for the API."""

from __future__ import annotations

from datetime import datetime
from decimal import Decimal
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, EmailStr, Field, StringConstraints


PhoneNumber = Annotated[str, StringConstraints(pattern=r"^\+[1-9]\d{7,14}$")]
Username = Annotated[str, StringConstraints(min_length=3, max_length=32, pattern=r"^[A-Za-z0-9_.-]+$")]
CurrencyCode = Annotated[str, StringConstraints(pattern=r"^[A-Z]{3}$")]
QuantityText = Annotated[str, StringConstraints(pattern=r"^(?:0|[1-9]\d{0,14})(?:\.\d{1,3})?$")]


class SignupStart(BaseModel):
    """Validates account creation details."""
    username: Username
    email: EmailStr
    password: str = Field(min_length=8, max_length=128)


class SignupVerify(BaseModel):
    """Validates an email verification challenge and code."""
    challenge_id: str
    code: str = Field(pattern=r"^\d{6}$")


class SignupResend(BaseModel):
    """Validates a request to resend the signup code."""
    challenge_id: str


class SignupOtpResponse(BaseModel):
    """Shapes the response returned after a signup code is sent."""
    challenge_id: str
    message: str


class UserLogin(BaseModel):
    """Validates credentials for login."""
    identifier: str = Field(min_length=3, max_length=320)
    password: str = Field(min_length=8, max_length=128)


class UserPublic(BaseModel):
    """Shapes user fields safe to return to clients."""
    model_config = ConfigDict(from_attributes=True)

    id: str
    username: str | None
    phone_number: PhoneNumber | None
    email: EmailStr | None
    display_name: str
    created_at: datetime


class AuthResponse(BaseModel):
    """Shapes a successful login or signup response."""
    access_token: str
    token_type: Literal["bearer"] = "bearer"
    expires_in: int
    user: UserPublic


class ListingCreate(BaseModel):
    """Validates fields needed to create a listing."""
    title: str = Field(min_length=1, max_length=100)
    description: str = Field(default="", max_length=2000)
    category: Literal["Produce", "Food", "Home", "Clothing", "Other"]
    price: Decimal = Field(ge=0, le=100000000, max_digits=14, decimal_places=4)
    price_minor_units: int | None = Field(default=None, ge=0, le=100000000000000)
    currency_code: CurrencyCode = "INR"
    currency_exponent: int = Field(default=2, ge=0, le=3)
    inventory_quantity: Decimal = Field(default=Decimal("1"), gt=0, le=100000000000000, max_digits=18, decimal_places=3)
    quantity_unit: Literal["piece", "pack", "kg", "g", "litre", "ml"] = "piece"
    photo_urls: list[str] = Field(default_factory=list, max_length=10)
    pickup_area: str = Field(default="", max_length=120)
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)


class ListingUpdate(BaseModel):
    """Validates optional fields that can be changed on a listing."""
    title: str | None = Field(default=None, min_length=1, max_length=100)
    description: str | None = Field(default=None, max_length=2000)
    category: Literal["Produce", "Food", "Home", "Clothing", "Other"] | None = None
    price: Decimal | None = Field(default=None, ge=0, le=100000000, max_digits=14, decimal_places=4)
    price_minor_units: int | None = Field(default=None, ge=0, le=100000000000000)
    currency_code: CurrencyCode | None = None
    currency_exponent: int | None = Field(default=None, ge=0, le=3)
    inventory_quantity: Decimal | None = Field(default=None, gt=0, le=100000000000000, max_digits=18, decimal_places=3)
    quantity_unit: Literal["piece", "pack", "kg", "g", "litre", "ml"] | None = None
    photo_urls: list[str] | None = Field(default=None, max_length=10)
    pickup_area: str | None = Field(default=None, max_length=120)
    latitude: float | None = Field(default=None, ge=-90, le=90)
    longitude: float | None = Field(default=None, ge=-180, le=180)
    status: Literal["available", "reserved", "sold"] | None = None


class ListingPublic(BaseModel):
    """Shapes listing fields returned to an authenticated client."""
    model_config = ConfigDict(from_attributes=True)

    id: str
    seller_id: str
    title: str
    description: str
    category: str
    price: float
    price_minor_units: int = 0
    currency_code: str = "INR"
    currency_exponent: int = 2
    inventory_quantity: str = "1"
    sold_quantity: str = "0"
    availability: str = "available"
    reserved_quantity: str = "0"
    available_quantity: str = "1"
    quantity_unit: str = "piece"
    photo_urls: list[str]
    pickup_area: str
    latitude: float
    longitude: float
    status: str
    created_at: datetime
    updated_at: datetime


class NearbyListing(ListingPublic):
    """Adds distance in meters to a public listing response."""
    distance_meters: float


class ListingAlertsResponse(BaseModel):
    """New live listings inside the configured alert radius and server query watermark."""
    listings: list[NearbyListing]
    checked_at: datetime


class PushDeviceRegistration(BaseModel):
    """Validates an FCM token and optional current nearby-alert settings."""
    token: str = Field(min_length=20, max_length=512)
    latitude: float | None = Field(default=None, ge=-90, le=90)
    longitude: float | None = Field(default=None, ge=-180, le=180)
    radius_meters: int = Field(default=5_000, ge=1_000, le=100_000)
    show_chat_previews: bool = False


class ChatRequest(BaseModel):
    """Rejects unexpected plaintext/private-key fields instead of silently ignoring them."""
    model_config = ConfigDict(extra="forbid", strict=True)


class ChatKeyRegistration(ChatRequest):
    """Validates client-generated public keys used for encrypted chat."""
    key_version: int = Field(ge=1, le=1_000_000)
    encryption_public_key: str = Field(min_length=32, max_length=8_192)
    signing_public_key: str = Field(min_length=32, max_length=1_024)


class ChatPublicKeyResponse(BaseModel):
    """Public key bundle; this response contains no private key material."""
    model_config = ConfigDict(from_attributes=True)

    key_version: int
    encryption_public_key: str
    signing_public_key: str
    created_at: datetime


class ChatKeyListResponse(BaseModel):
    """Public key history for one account, used to decrypt and verify old messages."""
    user_id: str
    keys: list[ChatPublicKeyResponse]


class ChatConversationCreate(ChatRequest):
    """Starts an enquiry for an existing listing owned by the recipient."""
    recipient_id: str = Field(min_length=36, max_length=36)
    listing_id: str = Field(min_length=36, max_length=36)


class ChatListingEnquiryPublic(BaseModel):
    id: str
    listing_id: str
    listing_title: str
    enquirer_id: str
    created_at: datetime


class ChatConversationPublic(BaseModel):
    """Conversation metadata and the other participant's public display name."""
    id: str
    peer_id: str
    peer_username: str | None
    peer_display_name: str
    history_conversation_ids: list[str] = Field(default_factory=list)
    listing_enquiries: list[ChatListingEnquiryPublic] = Field(default_factory=list)
    listing_id: str | None
    listing_title: str | None
    listing_price: float | None
    listing_price_minor_units: int | None = None
    listing_currency_code: str | None = None
    listing_currency_exponent: int | None = None
    listing_inventory_quantity: str | None = None
    listing_reserved_quantity: str | None = None
    listing_available_quantity: str | None = None
    listing_quantity_unit: str | None = None
    listing_status: str | None
    listing_thumbnail: str | None
    seller_id: str | None
    buyer_id: str | None
    unread_count: int
    blocked_by_me: bool
    messaging_blocked: bool
    peer_read_message_id: str | None
    peer_read_message_created_at: datetime | None = None
    peer_delivered_message_id: str | None = None
    peer_delivered_message_created_at: datetime | None = None
    peer_online: bool = False
    peer_typing: bool = False
    peer_last_seen_at: datetime | None = None
    latest_message: ChatMessagePublic | None
    created_at: datetime
    updated_at: datetime


class ChatMessageCreate(ChatRequest):
    """Validates ciphertext envelopes addressed to sender and recipient."""
    id: str = Field(min_length=36, max_length=36)
    recipient_id: str = Field(min_length=36, max_length=36)
    sender_key_version: int = Field(ge=1, le=1_000_000)
    recipient_key_version: int = Field(ge=1, le=1_000_000)
    attachment_ids: list[str] = Field(default_factory=list, max_length=6)
    ciphertext_for_sender: str = Field(min_length=32, max_length=32_768)
    ciphertext_for_recipient: str = Field(min_length=32, max_length=32_768)
    signature: str = Field(min_length=32, max_length=1_024)


class ChatMessagePublic(BaseModel):
    """A signed ciphertext record; it deliberately has no plaintext field."""
    model_config = ConfigDict(from_attributes=True)

    id: str
    conversation_id: str
    sender_id: str
    recipient_id: str
    sender_key_version: int
    recipient_key_version: int
    attachment_ids: list[str] = Field(default_factory=list)
    ciphertext_for_sender: str
    ciphertext_for_recipient: str
    signature: str
    created_at: datetime
    delivered_at: datetime | None = None
    read_at: datetime | None = None
    payload_available: bool
    payload_expired_at: datetime | None = None


class ChatDeliveryAcknowledgement(ChatRequest):
    durable_local_storage: bool


class ChatDeliveryBatchAcknowledgement(ChatRequest):
    durable_local_storage: bool
    message_ids: list[str] = Field(min_length=1, max_length=100)


class ChatMessagesResponse(BaseModel):
    """One chronological page; has_more refers to the requested paging direction."""
    messages: list[ChatMessagePublic]
    has_more: bool = False


class ChatReadRequest(ChatRequest):
    message_id: str = Field(min_length=36, max_length=36)


class ChatAttachmentCreate(ChatRequest):
    """Validates an encrypted image and a signature over its routing context and bytes."""
    id: str = Field(min_length=36, max_length=36)
    message_id: str = Field(min_length=36, max_length=36)
    recipient_id: str = Field(min_length=36, max_length=36)
    sender_key_version: int = Field(ge=1, le=1_000_000)
    recipient_key_version: int = Field(ge=1, le=1_000_000)
    media_type: Literal["image/jpeg", "image/png", "image/webp"]
    size_bytes: int = Field(ge=1, le=2_000_000)
    ciphertext_for_sender: str = Field(min_length=80, max_length=2_900_000)
    ciphertext_for_recipient: str = Field(min_length=80, max_length=2_900_000)
    signature: str = Field(min_length=32, max_length=1_024)


class ChatAttachmentPublic(BaseModel):
    """Returns the ciphertext envelope addressed only to the authenticated participant."""
    id: str
    conversation_id: str
    message_id: str
    sender_id: str
    recipient_id: str
    sender_key_version: int
    recipient_key_version: int
    media_type: Literal["image/jpeg", "image/png", "image/webp"]
    size_bytes: int
    sender_ciphertext_sha256: str
    recipient_ciphertext_sha256: str
    ciphertext: str
    signature: str
    created_at: datetime
    payload_available: bool
    payload_expired_at: datetime | None = None


class ChatPresenceSessionRequest(ChatRequest):
    session_id: str = Field(min_length=36, max_length=36)
    active: bool


class ChatPresencePrivacyRequest(ChatRequest):
    hide_presence: bool


class ChatTypingRequest(ChatRequest):
    typing: bool


class MarketplaceOfferCreate(ChatRequest):
    idempotency_key: str = Field(min_length=36, max_length=36)
    listing_id: str | None = Field(default=None, min_length=36, max_length=36)
    quantity: QuantityText
    proposed_total_minor: int = Field(ge=1, le=100000000000000)


class MarketplaceCounterOfferCreate(MarketplaceOfferCreate):
    pass


class MarketplaceActionRequest(ChatRequest):
    idempotency_key: str = Field(min_length=36, max_length=36)


class MarketplaceOfferPublic(BaseModel):
    id: str
    conversation_id: str
    listing_id: str | None
    listing_title_snapshot: str
    creator_id: str
    creator_display_name: str
    recipient_id: str
    predecessor_id: str | None
    quantity: str
    quantity_unit: str
    original_unit_price_minor: int
    original_total_minor: int
    proposed_total_minor: int
    currency_code: str
    currency_exponent: int
    status: Literal["PENDING", "ACCEPTED", "DECLINED", "COUNTERED", "WITHDRAWN", "EXPIRED"]
    created_at: datetime
    expires_at: datetime
    updated_at: datetime


class ProductReservationPublic(BaseModel):
    id: str
    offer_id: str
    conversation_id: str
    listing_id: str | None
    listing_title_snapshot: str
    buyer_id: str
    seller_id: str
    quantity: str
    quantity_unit: str
    agreed_total_minor: int
    currency_code: str
    currency_exponent: int
    status: Literal["ACTIVE", "FULFILLED", "CANCELLED", "EXPIRED"]
    created_at: datetime
    expires_at: datetime
    cancelled_at: datetime | None
    cancelled_by: str | None


class MarketplaceEventPublic(BaseModel):
    id: str
    conversation_id: str
    event_type: Literal["OFFER", "RESERVATION"]
    created_at: datetime
    offer: MarketplaceOfferPublic | None = None
    reservation: ProductReservationPublic | None = None


class MarketplaceEventsResponse(BaseModel):
    events: list[MarketplaceEventPublic]


class EncryptedChatEnvelope(ChatRequest):
    """A normal chat-context signed E2EE envelope; payload contents never reach the API in plaintext."""
    id: str = Field(min_length=36, max_length=36)
    recipient_id: str = Field(min_length=36, max_length=36)
    sender_key_version: int = Field(ge=1, le=1_000_000)
    recipient_key_version: int = Field(ge=1, le=1_000_000)
    ciphertext_for_sender: str = Field(min_length=72, max_length=600_000)
    ciphertext_for_recipient: str = Field(min_length=72, max_length=600_000)
    signature: str = Field(min_length=32, max_length=1_024)


class PickupProposalCreate(ChatRequest):
    idempotency_key: str = Field(min_length=36, max_length=36)
    scheduled_at: datetime = Field(strict=False)
    encrypted_payload: EncryptedChatEnvelope
    reschedule_of_id: str | None = Field(default=None, min_length=36, max_length=36)


class PickupActionRequest(ChatRequest):
    idempotency_key: str = Field(min_length=36, max_length=36)


class PickupAppointmentPublic(BaseModel):
    id: str
    reservation_id: str
    conversation_id: str
    listing_id: str | None
    listing_title_snapshot: str
    quantity: str
    quantity_unit: str
    agreed_total_minor: int
    currency_code: str
    currency_exponent: int
    creator_id: str
    creator_display_name: str
    recipient_id: str
    reschedule_of_id: str | None
    scheduled_at: datetime
    status: Literal["PENDING", "CONFIRMED", "DECLINED", "SUPERSEDED", "WITHDRAWN", "CANCELLED", "EXPIRED"]
    payload_id: str
    sender_key_version: int
    recipient_key_version: int
    ciphertext_for_sender: str
    ciphertext_for_recipient: str
    signature: str
    created_at: datetime
    updated_at: datetime


class ReservationExtensionCreate(ChatRequest):
    idempotency_key: str = Field(min_length=36, max_length=36)
    extension_hours: int = Field(ge=1, le=168)


class ReservationExtensionPublic(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    reservation_id: str
    conversation_id: str
    requester_id: str
    seller_id: str
    requested_expires_at: datetime
    status: Literal["PENDING", "APPROVED", "DECLINED", "CANCELLED"]
    created_at: datetime
    updated_at: datetime


class SharedPickupLocationCreate(ChatRequest):
    idempotency_key: str = Field(min_length=36, max_length=36)
    source: Literal["SAVED", "CURRENT", "MAP", "ALTERNATIVE"]
    encrypted_payload: EncryptedChatEnvelope


class SharedPickupLocationPublic(BaseModel):
    id: str
    reservation_id: str
    conversation_id: str
    listing_id: str | None
    seller_id: str
    version: int
    status: Literal["CURRENT", "SUPERSEDED", "REVOKED"]
    source: Literal["SAVED", "CURRENT", "MAP", "ALTERNATIVE"]
    payload_id: str | None
    sender_key_version: int | None
    recipient_key_version: int | None
    ciphertext_for_sender: str | None
    ciphertext_for_recipient: str | None
    signature: str | None
    created_at: datetime
    revoked_at: datetime | None


class ReservationPrivatePickupPoint(BaseModel):
    latitude: float
    longitude: float
    pickup_area: str


class ChatBlockRequest(ChatRequest):
    blocked: bool


class ChatReportEvidence(ChatRequest):
    message_id: str = Field(min_length=36, max_length=36)
    text: str = Field(max_length=4_000)
    attachment_ids: list[str] = Field(default_factory=list, max_length=6)


class ChatReportRequest(ChatRequest):
    reason: Literal["spam", "harassment", "fraud", "unsafe_listing", "other"]
    evidence: list[ChatReportEvidence] = Field(default_factory=list, max_length=3)


ChatConversationPublic.model_rebuild()

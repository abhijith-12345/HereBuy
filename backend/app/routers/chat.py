"""Authenticated direct-chat APIs. Message bodies are client-encrypted ciphertext only."""

import base64
import hashlib
import uuid
from datetime import datetime, timedelta, timezone
from decimal import Decimal

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi import APIRouter, Depends, HTTPException, Query, Response, status
from sqlalchemy import and_, or_, select, func, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from app.database import get_db
from app.config import CHAT_RELAY_RETENTION_DAYS, CHAT_RELAY_PURGE_ENABLED
from app.chat_keys import validate_encryption_public_key
from app.chat_authorization import is_blocked as _is_blocked, require_participant, require_contact
from app.chat_threads import thread_conversations, thread_ids
from app import chat_live
from app.inventory import available_quantity, decimal_text, public_status
from app.dependencies import get_current_user
from app.models import ChatAttachment, ChatConversation, ChatListingEnquiry, ChatMessage, ChatPublicKey, ChatReadState, ChatDeliveryState, ChatBlock, ChatReport, Listing, User
from app.schemas import (
    ChatConversationCreate,
    ChatConversationPublic,
    ChatListingEnquiryPublic,
    ChatKeyListResponse,
    ChatKeyRegistration,
    ChatMessageCreate,
    ChatMessagePublic,
    ChatMessagesResponse,
    ChatPublicKeyResponse,
    ChatReadRequest,
    ChatDeliveryAcknowledgement,
    ChatDeliveryBatchAcknowledgement,
    ChatBlockRequest,
    ChatReportRequest,
    ChatAttachmentCreate,
    ChatAttachmentPublic,
    ChatPresenceSessionRequest,
    ChatPresencePrivacyRequest,
    ChatTypingRequest,
)
from app.push_notifications import notify_chat_message


router = APIRouter(prefix="/chat", tags=["chat"])
MAX_MESSAGES_PER_PAGE = 100
MESSAGE_RATE_WINDOW_SECONDS = 60
MAX_MESSAGES_PER_RATE_WINDOW = 30
MAX_ATTACHMENTS_PER_MINUTE = 12
MAX_ATTACHMENTS_PER_MESSAGE = 6
MAX_ATTACHMENT_STORAGE_PER_ACCOUNT = 100 * 1024 * 1024


def _sync_expired_presence(db: Session) -> None:
    """Persists last-seen only when an ephemeral session expires, never per heartbeat."""
    expired = chat_live.expire()
    if not expired:
        return
    now = datetime.now(timezone.utc)
    changed = False
    for user_id in expired:
        account = db.get(User, user_id)
        if account is not None and not chat_live.is_online(user_id):
            account.last_seen_at = now
            changed = True
    if changed:
        db.commit()


def _conversation_public(conversation: ChatConversation, user: User, db: Session) -> ChatConversationPublic:
    _sync_expired_presence(db)
    history = thread_conversations(conversation, db)
    conversation = history[0]
    ids = [row.id for row in history]
    context = max(history, key=lambda row: (row.updated_at, row.id))
    activity_at = context.updated_at
    if db.scalar(select(ChatListingEnquiry.id).where(ChatListingEnquiry.conversation_id == conversation.id).limit(1)):
        context = conversation
    peer_id = (
        conversation.participant_b_id
        if conversation.participant_a_id == user.id
        else conversation.participant_a_id
    )
    peer = db.get(User, peer_id)
    listing = db.get(Listing, context.listing_id) if context.listing_id else None
    if peer is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Conversation participant no longer exists")
    latest = db.scalar(select(ChatMessage).where(ChatMessage.conversation_id.in_(ids))
                       .order_by(ChatMessage.created_at.desc(), ChatMessage.id.desc()).limit(1))
    peer_read_message = db.scalar(select(ChatMessage).join(ChatReadState, ChatReadState.message_id == ChatMessage.id)
        .where(ChatReadState.conversation_id.in_(ids), ChatReadState.user_id == peer_id)
        .order_by(ChatMessage.created_at.desc(), ChatMessage.id.desc()).limit(1))
    peer_delivered_message = db.scalar(select(ChatMessage).join(ChatDeliveryState, ChatDeliveryState.message_id == ChatMessage.id)
        .where(ChatDeliveryState.conversation_id.in_(ids), ChatDeliveryState.user_id == peer_id)
        .order_by(ChatMessage.created_at.desc(), ChatMessage.id.desc()).limit(1))
    unread_query = select(func.count()).select_from(ChatMessage).where(
        ChatMessage.conversation_id.in_(ids), ChatMessage.recipient_id == user.id, ChatMessage.read_at.is_(None))
    enquiries = [ChatListingEnquiryPublic(
        id=row.id, listing_id=row.listing_id, listing_title=row.listing_title_snapshot,
        enquirer_id=row.enquirer_id, created_at=row.created_at,
    ) for row in db.scalars(select(ChatListingEnquiry).where(ChatListingEnquiry.conversation_id.in_(ids))
        .order_by(ChatListingEnquiry.created_at, ChatListingEnquiry.id))]
    known_listings = {row.listing_id for row in enquiries}
    for row in history:
        if row.listing_id and row.listing_id not in known_listings:
            product = db.get(Listing, row.listing_id)
            enquiries.append(ChatListingEnquiryPublic(id=f"legacy:{row.id}", listing_id=row.listing_id,
                listing_title=product.title if product else "Unavailable product",
                enquirer_id=row.buyer_id or row.participant_a_id, created_at=row.created_at))
            known_listings.add(row.listing_id)
    return ChatConversationPublic(
        id=conversation.id,
        peer_id=peer.id,
        peer_username=peer.username,
        peer_display_name=peer.display_name,
        history_conversation_ids=ids,
        listing_enquiries=enquiries,
        listing_id=context.listing_id,
        listing_title=listing.title if listing else None,
        listing_price=(float(Decimal(listing.price_minor_units).scaleb(-(listing.currency_exponent or 2)))
                       if listing and listing.price_minor_units is not None else listing.price if listing else None),
        listing_price_minor_units=listing.price_minor_units if listing else None,
        listing_currency_code=listing.currency_code if listing else None,
        listing_currency_exponent=listing.currency_exponent if listing else None,
        listing_inventory_quantity=decimal_text(listing.inventory_quantity) if listing else None,
        listing_reserved_quantity=decimal_text(listing.reserved_quantity) if listing else None,
        listing_available_quantity=decimal_text(available_quantity(listing)) if listing else None,
        listing_quantity_unit=listing.quantity_unit if listing else None,
        listing_status=public_status(listing) if listing else None,
        listing_thumbnail=listing.photo_urls[0] if listing and listing.photo_urls else None,
        seller_id=listing.seller_id if listing else context.seller_id,
        buyer_id=((peer_id if listing.seller_id == user.id else user.id) if listing else context.buyer_id),
        unread_count=db.scalar(unread_query) or 0,
        blocked_by_me=db.get(ChatBlock, (user.id, peer_id)) is not None,
        messaging_blocked=_is_blocked(user.id, peer_id, db),
        peer_read_message_id=peer_read_message.id if peer_read_message else None,
        peer_read_message_created_at=peer_read_message.created_at if peer_read_message else None,
        peer_delivered_message_id=peer_delivered_message.id if peer_delivered_message else None,
        peer_delivered_message_created_at=peer_delivered_message.created_at if peer_delivered_message else None,
        latest_message=ChatMessagePublic.model_validate(latest) if latest else None,
        peer_online=not peer.hide_presence and chat_live.is_online(peer.id),
        peer_typing=not peer.hide_presence and any(chat_live.is_typing(id, peer.id) for id in ids),
        peer_last_seen_at=None if peer.hide_presence or chat_live.is_online(peer.id) else peer.last_seen_at,
        created_at=conversation.created_at,
        updated_at=activity_at,
    )


def _require_enquiry(conversation: ChatConversation | None, user: User, db: Session) -> ChatConversation:
    return require_participant(conversation, user, db)


def _decode_base64(value: str, field: str, *, minimum: int = 1) -> bytes:
    try:
        decoded = base64.b64decode(value, validate=True)
    except (ValueError, base64.binascii.Error):
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=f"{field} must be valid base64") from None
    if base64.b64encode(decoded).decode("ascii") != value:
        raise HTTPException(status_code=422, detail=f"{field} must use canonical base64")
    if len(decoded) < minimum:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=f"{field} is too short")
    return decoded


@router.post("/keys/me", response_model=ChatPublicKeyResponse, status_code=status.HTTP_201_CREATED)
def register_chat_key(
    payload: ChatKeyRegistration,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatPublicKeyResponse:
    """Adds an immutable client-generated public-key version for the authenticated account."""
    try:
        validate_encryption_public_key(payload.encryption_public_key)
    except (ValueError, TypeError, KeyError, RecursionError):
        raise HTTPException(status_code=422, detail="Unsupported chat encryption public key") from None
    signing_key_bytes = _decode_base64(payload.signing_public_key, "signing_public_key", minimum=32)
    try:
        signing_key = serialization.load_der_public_key(signing_key_bytes)
        if not isinstance(signing_key, ec.EllipticCurvePublicKey) or signing_key.curve.name != "secp256r1":
            raise ValueError("Unsupported signing key")
        if signing_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo) != signing_key_bytes:
            raise ValueError("Noncanonical signing key")
    except Exception:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Unsupported chat signing key") from None
    latest_version = db.scalar(
        select(ChatPublicKey.key_version)
        .where(ChatPublicKey.user_id == user.id)
        .order_by(ChatPublicKey.key_version.desc())
        .limit(1)
    )
    existing = db.get(ChatPublicKey, (user.id, payload.key_version))
    if existing is not None:
        if (
            existing.encryption_public_key == payload.encryption_public_key
            and existing.signing_public_key == payload.signing_public_key
        ):
            return ChatPublicKeyResponse.model_validate(existing)
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="That chat key version is already registered")

    expected_version = (latest_version or 0) + 1
    if payload.key_version != expected_version:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=f"Next chat key version must be {expected_version}",
        )

    key = ChatPublicKey(
        user_id=user.id,
        key_version=payload.key_version,
        encryption_public_key=payload.encryption_public_key,
        signing_public_key=payload.signing_public_key,
    )
    db.add(key)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Chat key registration changed; retry") from None
    db.refresh(key)
    return ChatPublicKeyResponse.model_validate(key)


def _public_keys_for(user_id: str, db: Session) -> ChatKeyListResponse:
    keys = db.scalars(
        select(ChatPublicKey)
        .where(ChatPublicKey.user_id == user_id)
        .order_by(ChatPublicKey.key_version.asc())
    ).all()
    return ChatKeyListResponse(
        user_id=user_id,
        keys=[ChatPublicKeyResponse.model_validate(key) for key in keys],
    )


@router.get("/keys/me", response_model=ChatKeyListResponse)
def get_my_chat_keys(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatKeyListResponse:
    """Returns this account's public-key history so a device can recover its registration state."""
    return _public_keys_for(user.id, db)


@router.get("/keys/{user_id}", response_model=ChatKeyListResponse)
def get_user_chat_keys(
    user_id: str,
    _: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatKeyListResponse:
    """Returns public key versions only; no private key material is accepted or returned."""
    if db.get(User, user_id) is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="User not found")
    return _public_keys_for(user_id, db)


@router.get("/conversations", response_model=list[ChatConversationPublic])
def get_conversations(
    response: Response,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[ChatConversationPublic]:
    """Lists chats and piggybacks a public inventory revision on existing foreground refreshes."""
    count, version = db.execute(select(func.count(Listing.id), func.coalesce(func.sum(Listing.inventory_version), 0))).one()
    response.headers["X-Marketplace-Revision"] = f"{count}:{version}"
    conversations = db.scalars(
        select(ChatConversation)
        .where(or_(ChatConversation.participant_a_id == user.id, ChatConversation.participant_b_id == user.id))
        .order_by(ChatConversation.updated_at.desc(), ChatConversation.id.desc())
    ).all()
    result = []
    peers = set()
    for conversation in conversations:
        pair = tuple(sorted((conversation.participant_a_id, conversation.participant_b_id)))
        if pair not in peers:
            result.append(_conversation_public(conversation, user, db))
            peers.add(pair)
    return result


@router.post("/conversations", response_model=ChatConversationPublic, status_code=status.HTTP_201_CREATED)
def create_conversation(
    payload: ChatConversationCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatConversationPublic:
    """Returns one direct chat per user pair and records the product being enquired about."""
    try:
        recipient_id = str(uuid.UUID(payload.recipient_id))
        listing_id = str(uuid.UUID(payload.listing_id))
    except ValueError:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Invalid conversation identifier") from None
    if recipient_id == user.id:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="A conversation needs another user")
    peer = db.get(User, recipient_id)
    if peer is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="User not found")
    listing = db.get(Listing, listing_id)
    if listing is None or listing.seller_id != peer.id:
        raise HTTPException(status_code=404, detail="Listing not found for that seller")
    require_contact(user.id, peer.id, db)

    participant_a, participant_b = sorted((user.id, peer.id))
    unique_material = f"{participant_a}\n{participant_b}".encode("utf-8")
    conversation_key = hashlib.sha256(unique_material).hexdigest()
    conversation = db.scalar(
        select(ChatConversation).where(or_(
            and_(ChatConversation.participant_a_id == participant_a, ChatConversation.participant_b_id == participant_b),
            and_(ChatConversation.participant_a_id == participant_b, ChatConversation.participant_b_id == participant_a),
        )).order_by(ChatConversation.created_at, ChatConversation.id).limit(1)
    )
    if conversation is None:
        conversation = ChatConversation(
            conversation_key=conversation_key,
            participant_a_id=participant_a,
            participant_b_id=participant_b,
            buyer_id=user.id,
            seller_id=peer.id,
            listing_id=listing_id,
        )
        db.add(conversation)
        try:
            db.commit()
        except IntegrityError:
            db.rollback()
            conversation = db.scalar(
                select(ChatConversation).where(ChatConversation.conversation_key == conversation_key)
            )
            if conversation is None:
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Could not start conversation") from None
        else:
            db.refresh(conversation)
    # Preserve the old context before switching a legacy conversation to another item.
    if conversation.listing_id and not db.scalar(select(ChatListingEnquiry.id).where(
        ChatListingEnquiry.conversation_id == conversation.id,
        ChatListingEnquiry.listing_id == conversation.listing_id,
    )):
        old_listing = db.get(Listing, conversation.listing_id)
        db.add(ChatListingEnquiry(conversation_id=conversation.id, listing_id=conversation.listing_id,
            listing_title_snapshot=old_listing.title if old_listing else "Unavailable product",
            enquirer_id=conversation.buyer_id or user.id, created_at=conversation.created_at))
        db.flush()
    if not db.scalar(select(ChatListingEnquiry.id).where(
        ChatListingEnquiry.conversation_id == conversation.id, ChatListingEnquiry.listing_id == listing_id,
    )):
        db.add(ChatListingEnquiry(conversation_id=conversation.id, listing_id=listing_id,
            listing_title_snapshot=listing.title, enquirer_id=user.id))
    conversation.buyer_id = user.id
    conversation.seller_id = peer.id
    conversation.listing_id = listing_id
    conversation.updated_at = datetime.now(timezone.utc)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        # A concurrent enquiry can already have inserted this product context.
        if not db.scalar(select(ChatListingEnquiry.id).where(
            ChatListingEnquiry.conversation_id == conversation.id, ChatListingEnquiry.listing_id == listing_id,
        )):
            raise HTTPException(status_code=409, detail="Product enquiry changed; retry") from None
    return _conversation_public(conversation, user, db)


@router.get("/conversations/{conversation_id}/messages", response_model=ChatMessagesResponse)
def get_messages(
    conversation_id: str,
    after: str | None = Query(default=None, min_length=36, max_length=36),
    before: str | None = Query(default=None, min_length=36, max_length=36),
    limit: int = Query(default=MAX_MESSAGES_PER_PAGE, ge=1, le=MAX_MESSAGES_PER_PAGE),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatMessagesResponse:
    """Returns a bounded ciphertext page, starting with the latest messages by default."""
    conversation = db.get(ChatConversation, conversation_id)
    _require_enquiry(conversation, user, db)
    ids = thread_ids(conversation, db)
    query = select(ChatMessage).where(ChatMessage.conversation_id.in_(ids))
    if after and before:
        raise HTTPException(status_code=422, detail="Use one message cursor")
    if before:
        cursor = db.get(ChatMessage, before)
        if cursor is None or cursor.conversation_id not in ids:
            raise HTTPException(status_code=422, detail="Invalid message cursor")
        query = query.where(or_(ChatMessage.created_at < cursor.created_at,
            and_(ChatMessage.created_at == cursor.created_at, ChatMessage.id < cursor.id)))
    elif after:
        cursor = db.get(ChatMessage, after)
        if cursor is None or cursor.conversation_id not in ids:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Invalid message cursor")
        query = query.where(
            or_(
                ChatMessage.created_at > cursor.created_at,
                and_(ChatMessage.created_at == cursor.created_at, ChatMessage.id > cursor.id),
            )
        )
    order = (ChatMessage.created_at.asc(), ChatMessage.id.asc()) if after else (
        ChatMessage.created_at.desc(), ChatMessage.id.desc())
    rows = db.scalars(query.order_by(*order).limit(limit + 1)).all()
    has_more = len(rows) > limit
    messages = rows[:limit]
    if not after:
        messages.reverse()
    return ChatMessagesResponse(
        messages=[ChatMessagePublic.model_validate(message) for message in messages], has_more=has_more)


@router.post(
    "/conversations/{conversation_id}/messages",
    response_model=ChatMessagePublic,
    status_code=status.HTTP_201_CREATED,
)
def send_message(
    conversation_id: str,
    payload: ChatMessageCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatMessagePublic:
    """Persists signed ciphertext only and rejects messages without registered endpoint keys."""
    conversation = db.get(ChatConversation, conversation_id)
    _require_enquiry(conversation, user, db)
    expected_recipient = (
        conversation.participant_b_id
        if conversation.participant_a_id == user.id
        else conversation.participant_a_id
    )
    require_contact(user.id, expected_recipient, db)
    if payload.recipient_id != expected_recipient:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Recipient is not in this conversation")
    try:
        message_id = str(uuid.UUID(payload.id))
    except ValueError:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Invalid message identifier") from None

    # Tink prefix (5), ephemeral X25519 public key (32), AES-GCM tag (16).
    _decode_base64(payload.ciphertext_for_sender, "ciphertext_for_sender", minimum=53)
    _decode_base64(payload.ciphertext_for_recipient, "ciphertext_for_recipient", minimum=53)
    signature_bytes = _decode_base64(payload.signature, "signature", minimum=32)
    sender_key = db.get(ChatPublicKey, (user.id, payload.sender_key_version))
    if sender_key is None:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Sender chat key is not registered")
    recipient_key = db.get(ChatPublicKey, (expected_recipient, payload.recipient_key_version))
    if recipient_key is None:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Recipient chat key is not registered")

    signed_fields = "\n".join((
        "herebuy-chat-message-v1",
        conversation.id,
        message_id,
        user.id,
        expected_recipient,
        str(payload.sender_key_version),
        str(payload.recipient_key_version),
        payload.ciphertext_for_sender,
        payload.ciphertext_for_recipient,
    ))
    signed_content = (signed_fields + (("\n" + ",".join(payload.attachment_ids)) if payload.attachment_ids else "")).encode("utf-8")
    try:
        signing_key_bytes = _decode_base64(sender_key.signing_public_key, "stored signing key", minimum=32)
        signing_key = serialization.load_der_public_key(signing_key_bytes)
        if not isinstance(signing_key, ec.EllipticCurvePublicKey) or signing_key.curve.name != "secp256r1":
            raise ValueError("Unsupported signing key")
        signing_key.verify(signature_bytes, signed_content, ec.ECDSA(hashes.SHA256()))
    except HTTPException:
        raise
    except Exception:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Invalid chat message signature") from None

    envelope_digest = hashlib.sha256(signed_content).hexdigest()

    def existing_response(existing: ChatMessage) -> ChatMessagePublic:
        envelope_matches = (
            existing.envelope_sha256 == envelope_digest if existing.envelope_sha256
            else existing.ciphertext_for_sender == payload.ciphertext_for_sender
            and existing.ciphertext_for_recipient == payload.ciphertext_for_recipient
        )
        same_message = (
            existing.conversation_id == conversation.id
            and existing.sender_id == user.id
            and existing.recipient_id == expected_recipient
            and existing.sender_key_version == payload.sender_key_version
            and existing.recipient_key_version == payload.recipient_key_version
            and (existing.attachment_ids or []) == payload.attachment_ids
            and envelope_matches
            and existing.signature == payload.signature
        )
        if not same_message:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Message ID was already used")
        return ChatMessagePublic.model_validate(existing)

    existing = db.get(ChatMessage, message_id)
    if existing is not None:
        return existing_response(existing)

    rate_window_start = datetime.now(timezone.utc) - timedelta(seconds=MESSAGE_RATE_WINDOW_SECONDS)
    recent_message_count = db.scalar(
        select(func.count()).select_from(ChatMessage).where(
            ChatMessage.sender_id == user.id,
            ChatMessage.created_at >= rate_window_start,
        )
    ) or 0
    if recent_message_count >= MAX_MESSAGES_PER_RATE_WINDOW:
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail="You are sending messages too quickly. Please wait a minute and try again.",
            headers={"Retry-After": str(MESSAGE_RATE_WINDOW_SECONDS)},
        )

    for account_id, version in ((user.id, payload.sender_key_version), (expected_recipient, payload.recipient_key_version)):
        latest = db.scalar(select(func.max(ChatPublicKey.key_version)).where(ChatPublicKey.user_id == account_id))
        if latest != version:
            raise HTTPException(status_code=409, detail="Chat keys changed; verify the safety number and retry")

    if len(set(payload.attachment_ids)) != len(payload.attachment_ids):
        raise HTTPException(status_code=422, detail="Attachment IDs must be unique")
    if payload.attachment_ids:
        if len(payload.attachment_ids) > MAX_ATTACHMENTS_PER_MESSAGE:
            raise HTTPException(status_code=422, detail="A message can include up to six images")
        attachments = db.scalars(select(ChatAttachment).where(ChatAttachment.id.in_(payload.attachment_ids))).all()
        if len(attachments) != len(payload.attachment_ids) or any(
            attachment.message_id != message_id
            or attachment.conversation_id != conversation.id
            or attachment.sender_id != user.id
            or attachment.recipient_id != expected_recipient
            or attachment.sender_key_version != payload.sender_key_version
            or attachment.recipient_key_version != payload.recipient_key_version
            for attachment in attachments
        ):
            raise HTTPException(status_code=422, detail="Message attachments are missing or belong to another conversation")

    message = ChatMessage(
        id=message_id,
        conversation_id=conversation.id,
        sender_id=user.id,
        recipient_id=expected_recipient,
        sender_key_version=payload.sender_key_version,
        recipient_key_version=payload.recipient_key_version,
        attachment_ids=payload.attachment_ids,
        ciphertext_for_sender=payload.ciphertext_for_sender,
        ciphertext_for_recipient=payload.ciphertext_for_recipient,
        signature=payload.signature,
        created_at=datetime.now(timezone.utc),
        envelope_sha256=envelope_digest,
        payload_expires_at=datetime.now(timezone.utc) + timedelta(days=CHAT_RELAY_RETENTION_DAYS),
    )
    conversation.updated_at = message.created_at
    db.add(message)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        existing = db.get(ChatMessage, message_id)
        if existing is None:
            raise HTTPException(status_code=409, detail="Conversation changed; retry") from None
        return existing_response(existing)
    db.refresh(message)
    recipient = db.get(User, expected_recipient)
    listing = db.get(Listing, conversation.listing_id) if conversation.listing_id else None
    notify_chat_message(message, conversation, user, recipient, listing, db)
    return ChatMessagePublic.model_validate(message)


def _attachment_public(attachment: ChatAttachment, user_id: str) -> ChatAttachmentPublic:
    sender_bytes = base64.b64decode(attachment.ciphertext_for_sender) if attachment.ciphertext_for_sender else b""
    recipient_bytes = base64.b64decode(attachment.ciphertext_for_recipient) if attachment.ciphertext_for_recipient else b""
    if user_id == attachment.sender_id:
        ciphertext = attachment.ciphertext_for_sender
    elif user_id == attachment.recipient_id:
        ciphertext = attachment.ciphertext_for_recipient
    else:
        raise HTTPException(status_code=404, detail="Attachment not found")
    return ChatAttachmentPublic(
        id=attachment.id,
        conversation_id=attachment.conversation_id,
        message_id=attachment.message_id,
        sender_id=attachment.sender_id,
        recipient_id=attachment.recipient_id,
        sender_key_version=attachment.sender_key_version,
        recipient_key_version=attachment.recipient_key_version,
        media_type=attachment.media_type,
        size_bytes=attachment.size_bytes,
        sender_ciphertext_sha256=hashlib.sha256(sender_bytes).hexdigest(),
        recipient_ciphertext_sha256=hashlib.sha256(recipient_bytes).hexdigest(),
        ciphertext=ciphertext,
        signature=attachment.signature,
        created_at=attachment.created_at,
        payload_available=bool(ciphertext),
        payload_expired_at=attachment.payload_expired_at,
    )


@router.post("/conversations/{conversation_id}/attachments", response_model=ChatAttachmentPublic, status_code=201)
def upload_attachment(
    conversation_id: str,
    payload: ChatAttachmentCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatAttachmentPublic:
    """Stores signed encrypted image envelopes for one conversation; plaintext is never uploaded."""
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    recipient_id = conversation.participant_b_id if conversation.participant_a_id == user.id else conversation.participant_a_id
    if payload.recipient_id != recipient_id:
        raise HTTPException(status_code=422, detail="Recipient is not in this conversation")
    require_contact(user.id, recipient_id, db)
    try:
        attachment_id = str(uuid.UUID(payload.id))
        message_id = str(uuid.UUID(payload.message_id))
    except ValueError:
        raise HTTPException(status_code=422, detail="Invalid attachment identifier") from None
    sender_bytes = _decode_base64(payload.ciphertext_for_sender, "ciphertext_for_sender", minimum=53)
    recipient_bytes = _decode_base64(payload.ciphertext_for_recipient, "ciphertext_for_recipient", minimum=53)
    max_ciphertext_bytes = 2_000_128
    if len(sender_bytes) > max_ciphertext_bytes or len(recipient_bytes) > max_ciphertext_bytes:
        raise HTTPException(status_code=413, detail="Compressed image must be no larger than 2 MB")
    signature_bytes = _decode_base64(payload.signature, "signature", minimum=32)
    sender_key = db.get(ChatPublicKey, (user.id, payload.sender_key_version))
    recipient_key = db.get(ChatPublicKey, (recipient_id, payload.recipient_key_version))
    if sender_key is None or recipient_key is None:
        raise HTTPException(status_code=409, detail="Chat key version is not registered")
    latest_sender = db.scalar(select(func.max(ChatPublicKey.key_version)).where(ChatPublicKey.user_id == user.id))
    latest_recipient = db.scalar(select(func.max(ChatPublicKey.key_version)).where(ChatPublicKey.user_id == recipient_id))
    if latest_sender != payload.sender_key_version or latest_recipient != payload.recipient_key_version:
        raise HTTPException(status_code=409, detail="Chat keys changed; verify the safety number and retry")
    signed = "\n".join((
        "herebuy-chat-attachment-v1", conversation.id, attachment_id, message_id,
        user.id, recipient_id, str(payload.sender_key_version), str(payload.recipient_key_version),
        payload.media_type, str(payload.size_bytes), hashlib.sha256(sender_bytes).hexdigest(),
        hashlib.sha256(recipient_bytes).hexdigest(),
    )).encode("utf-8")
    try:
        signing_key_bytes = _decode_base64(sender_key.signing_public_key, "stored signing key", minimum=32)
        signing_key = serialization.load_der_public_key(signing_key_bytes)
        if not isinstance(signing_key, ec.EllipticCurvePublicKey) or signing_key.curve.name != "secp256r1":
            raise ValueError("Unsupported signing key")
        signing_key.verify(signature_bytes, signed, ec.ECDSA(hashes.SHA256()))
    except HTTPException:
        raise
    except Exception:
        raise HTTPException(status_code=422, detail="Invalid attachment signature") from None

    existing = db.get(ChatAttachment, attachment_id)
    if existing is not None:
        if (
            existing.conversation_id != conversation.id or existing.message_id != message_id
            or existing.sender_id != user.id or existing.recipient_id != recipient_id
            or existing.signature != payload.signature
            or (existing.payload_purged_at is None and (
                existing.ciphertext_for_sender != payload.ciphertext_for_sender
                or existing.ciphertext_for_recipient != payload.ciphertext_for_recipient
            ))
        ):
            raise HTTPException(status_code=409, detail="Attachment ID was already used")
        return _attachment_public(existing, user.id)

    recent_count = db.scalar(select(func.count()).select_from(ChatAttachment).where(
        ChatAttachment.sender_id == user.id,
        ChatAttachment.created_at >= datetime.now(timezone.utc) - timedelta(seconds=60),
    )) or 0
    if recent_count >= MAX_ATTACHMENTS_PER_MINUTE:
        raise HTTPException(status_code=429, detail="Too many image uploads. Try again shortly.", headers={"Retry-After": "60"})
    stored_bytes = db.scalar(select(func.coalesce(func.sum(ChatAttachment.size_bytes), 0)).where(
        or_(ChatAttachment.sender_id == user.id, ChatAttachment.recipient_id == user.id),
        ChatAttachment.payload_purged_at.is_(None),
        ChatAttachment.payload_expired_at.is_(None),
    )) or 0
    if stored_bytes + payload.size_bytes > MAX_ATTACHMENT_STORAGE_PER_ACCOUNT:
        raise HTTPException(status_code=413, detail="Chat image storage limit reached for this account")
    attachment = ChatAttachment(
        id=attachment_id, conversation_id=conversation.id, message_id=message_id,
        sender_id=user.id, recipient_id=recipient_id,
        sender_key_version=payload.sender_key_version, recipient_key_version=payload.recipient_key_version,
        media_type=payload.media_type, size_bytes=payload.size_bytes,
        ciphertext_for_sender=payload.ciphertext_for_sender,
        ciphertext_for_recipient=payload.ciphertext_for_recipient,
        signature=payload.signature, created_at=datetime.now(timezone.utc),
        payload_expires_at=datetime.now(timezone.utc) + timedelta(days=CHAT_RELAY_RETENTION_DAYS),
    )
    db.add(attachment)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        existing = db.get(ChatAttachment, attachment_id)
        if existing is None:
            raise HTTPException(status_code=409, detail="Conversation changed; retry image upload") from None
        return _attachment_public(existing, user.id)
    db.refresh(attachment)
    return _attachment_public(attachment, user.id)


@router.get("/conversations/{conversation_id}/attachments/{attachment_id}", response_model=ChatAttachmentPublic)
def get_attachment(
    conversation_id: str, attachment_id: str,
    user: User = Depends(get_current_user), db: Session = Depends(get_db),
) -> ChatAttachmentPublic:
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    attachment = db.get(ChatAttachment, attachment_id)
    if attachment is None or attachment.conversation_id not in thread_ids(conversation, db):
        raise HTTPException(status_code=404, detail="Attachment not found")
    return _attachment_public(attachment, user.id)


@router.post("/conversations/{conversation_id}/attachments/{attachment_id}/acknowledge", status_code=204)
def acknowledge_local_attachment(
    conversation_id: str,
    attachment_id: str,
    payload: ChatDeliveryAcknowledgement,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> Response:
    """Retains image ciphertext until a recipient confirms local encrypted-file persistence."""
    if not payload.durable_local_storage:
        raise HTTPException(status_code=422, detail="Durable local storage acknowledgement is required")
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    attachment = db.get(ChatAttachment, attachment_id)
    if attachment is None or attachment.conversation_id not in thread_ids(conversation, db) or attachment.recipient_id != user.id:
        raise HTTPException(status_code=404, detail="Attachment not found")
    if attachment.payload_expired_at is not None:
        raise HTTPException(status_code=410, detail="Image expired before it was stored on this device")
    if CHAT_RELAY_PURGE_ENABLED and attachment.payload_purged_at is None:
        now = datetime.now(timezone.utc)
        attachment.ciphertext_for_sender = ""
        attachment.ciphertext_for_recipient = ""
        attachment.payload_purged_at = now
        db.commit()
    return Response(status_code=204)


@router.delete("/conversations/{conversation_id}/attachments/{attachment_id}", status_code=204)
def cancel_attachment(
    conversation_id: str, attachment_id: str,
    user: User = Depends(get_current_user), db: Session = Depends(get_db),
) -> Response:
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    attachment = db.get(ChatAttachment, attachment_id)
    if attachment is None or attachment.conversation_id != conversation.id or attachment.sender_id != user.id:
        raise HTTPException(status_code=404, detail="Attachment not found")
    if db.scalar(select(ChatMessage.id).where(ChatMessage.id == attachment.message_id)) is not None:
        raise HTTPException(status_code=409, detail="Image is already part of a sent message")
    db.delete(attachment)
    db.commit()
    return Response(status_code=204)


@router.get("/conversations/{conversation_id}", response_model=ChatConversationPublic)
def get_conversation(conversation_id: str, user: User = Depends(get_current_user), db: Session = Depends(get_db)):
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    return _conversation_public(conversation, user, db)


@router.put("/presence/session", status_code=204)
def update_presence_session(
    payload: ChatPresenceSessionRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    """Updates a short-lived per-device heartbeat without persisting every heartbeat."""
    _sync_expired_presence(db)
    try:
        session_id = str(uuid.UUID(payload.session_id))
        went_offline = chat_live.set_session(user.id, session_id, payload.active)
    except ValueError as error:
        if "Too many" in str(error):
            raise HTTPException(status_code=429, detail=str(error)) from None
        raise HTTPException(status_code=422, detail="Invalid session identifier") from None
    if went_offline:
        user.last_seen_at = datetime.now(timezone.utc)
        db.commit()
    return Response(status_code=204)


@router.put("/presence/privacy")
def update_presence_privacy(
    payload: ChatPresencePrivacyRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    """Persists the authenticated account's online/last-seen visibility preference."""
    user.hide_presence = payload.hide_presence
    db.commit()
    return {"hide_presence": user.hide_presence}


@router.put("/conversations/{conversation_id}/typing", status_code=204)
def update_typing(
    conversation_id: str,
    payload: ChatTypingRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    """Publishes an expiring typing event in process memory, without a database row."""
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    peer_id = conversation.participant_b_id if conversation.participant_a_id == user.id else conversation.participant_a_id
    if payload.typing and _is_blocked(user.id, peer_id, db):
        raise HTTPException(status_code=403, detail="Messaging is blocked for this conversation")
    try:
        chat_live.set_typing(conversation_id, user.id, payload.typing)
    except ValueError as error:
        raise HTTPException(status_code=429, detail=str(error), headers={"Retry-After": "60"}) from None
    return Response(status_code=204)


def _message_envelope_digest(message: ChatMessage) -> str:
    signed_fields = "\n".join((
        "herebuy-chat-message-v1", message.conversation_id, message.id,
        message.sender_id, message.recipient_id, str(message.sender_key_version),
        str(message.recipient_key_version), message.ciphertext_for_sender,
        message.ciphertext_for_recipient,
    ))
    signed_content = (signed_fields + (("\n" + ",".join(message.attachment_ids or []))
                                       if message.attachment_ids else "")).encode("utf-8")
    return hashlib.sha256(signed_content).hexdigest()


def _advance_delivery_cursor(conversation_id: str, user_id: str, conversation_ids: list[str], now: datetime, db: Session) -> None:
    """Advance the receipt cursor only across a contiguous locally acknowledged prefix."""
    state = db.get(ChatDeliveryState, (conversation_id, user_id))
    previous = db.get(ChatMessage, state.message_id) if state else None
    delivered = db.scalars(select(ChatMessage).where(
        ChatMessage.conversation_id.in_(conversation_ids),
        ChatMessage.recipient_id == user_id,
    ).order_by(ChatMessage.created_at, ChatMessage.id)).all()
    contiguous = None
    for message in delivered:
        if message.delivered_at is None:
            break
        contiguous = message
    if contiguous is None or (previous and (previous.created_at, previous.id) >= (contiguous.created_at, contiguous.id)):
        return
    if state is None:
        db.add(ChatDeliveryState(
            conversation_id=conversation_id, user_id=user_id,
            message_id=contiguous.id, delivered_at=now,
        ))
    else:
        state.message_id = contiguous.id
        state.delivered_at = now


@router.post("/conversations/{conversation_id}/messages/{message_id}/delivered", status_code=204)
def mark_delivered(
    conversation_id: str, message_id: str,
    user: User = Depends(get_current_user), db: Session = Depends(get_db),
):
    """Records recipient-client acknowledgement once; delivery state never moves backwards."""
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    ids = thread_ids(conversation, db)
    message = db.get(ChatMessage, message_id)
    if message is None or message.conversation_id not in ids or message.recipient_id != user.id:
        raise HTTPException(status_code=404, detail="Message not found")
    now = datetime.now(timezone.utc)
    message.delivered_at = message.delivered_at or now
    _advance_delivery_cursor(conversation_id, user.id, ids, now, db)
    db.commit()
    return Response(status_code=204)


@router.post("/conversations/{conversation_id}/messages/{message_id}/acknowledge", status_code=204)
def acknowledge_local_message(
    conversation_id: str,
    message_id: str,
    payload: ChatDeliveryAcknowledgement,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    """Erase a relay envelope only after the recipient confirms a committed local copy."""
    if not payload.durable_local_storage:
        raise HTTPException(status_code=422, detail="Durable local storage acknowledgement is required")
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    ids = thread_ids(conversation, db)
    message = db.get(ChatMessage, message_id)
    if message is None or message.conversation_id not in ids or message.recipient_id != user.id:
        raise HTTPException(status_code=404, detail="Message not found")
    if message.payload_expired_at is not None:
        raise HTTPException(status_code=410, detail="Message expired before it was stored on this device")
    now = datetime.now(timezone.utc)
    message.delivered_at = message.delivered_at or now
    if CHAT_RELAY_PURGE_ENABLED and message.payload_purged_at is None:
        if not message.envelope_sha256:
            message.envelope_sha256 = _message_envelope_digest(message)
        message.ciphertext_for_sender = ""
        message.ciphertext_for_recipient = ""
        message.payload_purged_at = now
    _advance_delivery_cursor(conversation_id, user.id, ids, now, db)
    db.commit()
    return Response(status_code=204)


@router.post("/conversations/{conversation_id}/messages/acknowledge-batch", status_code=204)
def acknowledge_local_messages(
    conversation_id: str,
    payload: ChatDeliveryBatchAcknowledgement,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    """Atomically acknowledges a locally committed page and erases its relay payloads."""
    if not payload.durable_local_storage or len(set(payload.message_ids)) != len(payload.message_ids):
        raise HTTPException(status_code=422, detail="A durable acknowledgement with unique message IDs is required")
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    ids = thread_ids(conversation, db)
    messages = db.scalars(select(ChatMessage).where(ChatMessage.id.in_(payload.message_ids))).all()
    if len(messages) != len(payload.message_ids) or any(
        item.conversation_id not in ids or item.recipient_id != user.id for item in messages
    ):
        raise HTTPException(status_code=404, detail="Message not found")
    if any(item.payload_expired_at is not None for item in messages):
        raise HTTPException(status_code=410, detail="One or more messages expired before local storage")
    messages.sort(key=lambda item: (item.created_at, item.id))
    newest = messages[-1]
    now = datetime.now(timezone.utc)
    for item in messages:
        item.delivered_at = item.delivered_at or now
        if CHAT_RELAY_PURGE_ENABLED and item.payload_purged_at is None:
            if not item.envelope_sha256:
                item.envelope_sha256 = _message_envelope_digest(item)
            item.ciphertext_for_sender = ""
            item.ciphertext_for_recipient = ""
            item.payload_purged_at = now
    _advance_delivery_cursor(conversation_id, user.id, ids, now, db)
    db.commit()
    return Response(status_code=204)


@router.post("/conversations/{conversation_id}/read", status_code=204)
def mark_read(conversation_id: str, payload: ChatReadRequest, user: User = Depends(get_current_user), db: Session = Depends(get_db)):
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    ids = thread_ids(conversation, db)
    message = db.get(ChatMessage, payload.message_id)
    if message is None or message.conversation_id not in ids:
        raise HTTPException(status_code=422, detail="Invalid read cursor")
    state = db.get(ChatReadState, (conversation_id, user.id))
    previous = db.get(ChatMessage, state.message_id) if state else None
    if previous and (previous.created_at, previous.id) >= (message.created_at, message.id):
        return
    if state is None:
        state = ChatReadState(conversation_id=conversation_id, user_id=user.id, message_id=message.id)
        db.add(state)
    now = datetime.now(timezone.utc)
    if not previous or (message.created_at, message.id) > (previous.created_at, previous.id):
        state.message_id = message.id
        state.read_at = now
    db.execute(update(ChatMessage).where(
        ChatMessage.conversation_id.in_(ids),
        ChatMessage.recipient_id == user.id,
        or_(ChatMessage.created_at < message.created_at,
            and_(ChatMessage.created_at == message.created_at, ChatMessage.id <= message.id)),
    ).values(delivered_at=func.coalesce(ChatMessage.delivered_at, now), read_at=func.coalesce(ChatMessage.read_at, now)))
    delivered_state = db.get(ChatDeliveryState, (conversation_id, user.id))
    previous_delivery = db.get(ChatMessage, delivered_state.message_id) if delivered_state else None
    if delivered_state is None:
        db.add(ChatDeliveryState(conversation_id=conversation_id, user_id=user.id, message_id=message.id, delivered_at=now))
    elif not previous_delivery or (message.created_at, message.id) > (previous_delivery.created_at, previous_delivery.id):
        delivered_state.message_id = message.id
        delivered_state.delivered_at = now
    db.commit()


@router.post("/conversations/{conversation_id}/block", response_model=ChatConversationPublic)
def set_block(conversation_id: str, payload: ChatBlockRequest, user: User = Depends(get_current_user), db: Session = Depends(get_db)):
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    peer_id = conversation.participant_b_id if conversation.participant_a_id == user.id else conversation.participant_a_id
    block = db.get(ChatBlock, (user.id, peer_id))
    if payload.blocked and block is None:
        db.add(ChatBlock(user_id=user.id, blocked_user_id=peer_id))
    elif not payload.blocked and block is not None:
        db.delete(block)
    db.commit()
    return _conversation_public(conversation, user, db)


@router.post("/conversations/{conversation_id}/report", status_code=201)
def report_conversation(conversation_id: str, payload: ChatReportRequest, user: User = Depends(get_current_user), db: Session = Depends(get_db)):
    conversation = _require_enquiry(db.get(ChatConversation, conversation_id), user, db)
    ids = thread_ids(conversation, db)
    evidence = []
    for item in payload.evidence:
        message = db.get(ChatMessage, item.message_id)
        if message is None or message.conversation_id not in ids:
            raise HTTPException(status_code=422, detail="Selected evidence message is not in this conversation")
        if not set(item.attachment_ids).issubset(set(message.attachment_ids or [])):
            raise HTTPException(status_code=422, detail="Selected evidence includes an unrelated attachment")
        evidence.append({
            "message_id": message.id,
            "sender_id": message.sender_id,
            "created_at": message.created_at.isoformat(),
            "text": item.text,
            "attachment_ids": item.attachment_ids,
        })
    report = ChatReport(
        conversation_id=conversation_id,
        reporter_id=user.id,
        reason=payload.reason,
        selected_evidence=evidence or None,
    )
    db.add(report)
    db.commit()
    return {"id": report.id, "status": "submitted"}

"""Authenticated direct-chat APIs. Message bodies are client-encrypted ciphertext only."""

import base64
import hashlib
import uuid
from datetime import datetime, timezone

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi import APIRouter, Depends, HTTPException, Query, status
from sqlalchemy import and_, or_, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from app.database import get_db
from app.dependencies import get_current_user
from app.models import ChatConversation, ChatMessage, ChatPublicKey, Listing, User
from app.schemas import (
    ChatConversationCreate,
    ChatConversationPublic,
    ChatKeyListResponse,
    ChatKeyRegistration,
    ChatMessageCreate,
    ChatMessagePublic,
    ChatMessagesResponse,
    ChatPublicKeyResponse,
    ChatUserLookup,
    ChatUserPublic,
)


router = APIRouter(prefix="/chat", tags=["chat"])
MAX_MESSAGES_PER_PAGE = 100


def _conversation_public(conversation: ChatConversation, user: User, db: Session) -> ChatConversationPublic:
    peer_id = (
        conversation.participant_b_id
        if conversation.participant_a_id == user.id
        else conversation.participant_a_id
    )
    peer = db.get(User, peer_id)
    listing = db.get(Listing, conversation.listing_id) if conversation.listing_id else None
    if peer is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Conversation participant no longer exists")
    return ChatConversationPublic(
        id=conversation.id,
        peer_id=peer.id,
        peer_username=peer.username,
        peer_display_name=peer.display_name,
        listing_id=conversation.listing_id,
        listing_title=listing.title if listing else None,
        created_at=conversation.created_at,
        updated_at=conversation.updated_at,
    )


def _decode_base64(value: str, field: str, *, minimum: int = 1) -> bytes:
    try:
        decoded = base64.b64decode(value, validate=True)
    except (ValueError, base64.binascii.Error):
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=f"{field} must be valid base64") from None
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
    signing_key_bytes = _decode_base64(payload.signing_public_key, "signing_public_key", minimum=32)
    try:
        signing_key = serialization.load_der_public_key(signing_key_bytes)
        if not isinstance(signing_key, ec.EllipticCurvePublicKey) or signing_key.curve.name != "secp256r1":
            raise ValueError("Unsupported signing key")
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


@router.post("/users/lookup", response_model=ChatUserPublic)
def lookup_chat_user(
    payload: ChatUserLookup,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatUserPublic:
    """Finds an account by exact username without revealing contact information."""
    peer = db.scalar(select(User).where(User.username == payload.username.strip()))
    if peer is None or peer.id == user.id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="No other HereBuy account found for that username")
    return ChatUserPublic(id=peer.id, username=peer.username, display_name=peer.display_name)


@router.get("/conversations", response_model=list[ChatConversationPublic])
def get_conversations(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[ChatConversationPublic]:
    """Lists the current user's direct conversations, newest activity first."""
    conversations = db.scalars(
        select(ChatConversation)
        .where(or_(ChatConversation.participant_a_id == user.id, ChatConversation.participant_b_id == user.id))
        .order_by(ChatConversation.updated_at.desc())
        .limit(100)
    ).all()
    return [_conversation_public(conversation, user, db) for conversation in conversations]


@router.post("/conversations", response_model=ChatConversationPublic, status_code=status.HTTP_201_CREATED)
def create_conversation(
    payload: ChatConversationCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatConversationPublic:
    """Creates or returns the unique direct conversation for this pair and listing."""
    try:
        recipient_id = str(uuid.UUID(payload.recipient_id))
        listing_id = str(uuid.UUID(payload.listing_id)) if payload.listing_id else None
    except ValueError:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Invalid conversation identifier") from None
    if recipient_id == user.id:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="A conversation needs another user")
    peer = db.get(User, recipient_id)
    if peer is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="User not found")
    if listing_id is not None:
        listing = db.get(Listing, listing_id)
        if listing is None or listing.seller_id != peer.id:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Listing not found for that seller")

    participant_a, participant_b = sorted((user.id, peer.id))
    unique_material = f"{participant_a}\n{participant_b}\n{listing_id or ''}".encode("utf-8")
    conversation_key = hashlib.sha256(unique_material).hexdigest()
    conversation = db.scalar(
        select(ChatConversation).where(ChatConversation.conversation_key == conversation_key)
    )
    if conversation is None:
        conversation = ChatConversation(
            conversation_key=conversation_key,
            participant_a_id=participant_a,
            participant_b_id=participant_b,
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
    return _conversation_public(conversation, user, db)


@router.get("/conversations/{conversation_id}/messages", response_model=ChatMessagesResponse)
def get_messages(
    conversation_id: str,
    after: str | None = Query(default=None, min_length=36, max_length=36),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ChatMessagesResponse:
    """Returns ciphertext messages for one participant, with an optional message-ID cursor."""
    conversation = db.get(ChatConversation, conversation_id)
    if conversation is None or user.id not in (conversation.participant_a_id, conversation.participant_b_id):
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Conversation not found")
    query = select(ChatMessage).where(ChatMessage.conversation_id == conversation.id)
    if after:
        cursor = db.get(ChatMessage, after)
        if cursor is None or cursor.conversation_id != conversation.id:
            raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Invalid message cursor")
        query = query.where(
            or_(
                ChatMessage.created_at > cursor.created_at,
                and_(ChatMessage.created_at == cursor.created_at, ChatMessage.id > cursor.id),
            )
        )
    else:
        query = query.order_by(ChatMessage.created_at.desc(), ChatMessage.id.desc()).limit(MAX_MESSAGES_PER_PAGE)
        newest_first = db.scalars(query).all()
        return ChatMessagesResponse(messages=[ChatMessagePublic.model_validate(message) for message in reversed(newest_first)])

    messages = db.scalars(
        query.order_by(ChatMessage.created_at.asc(), ChatMessage.id.asc()).limit(MAX_MESSAGES_PER_PAGE)
    ).all()
    return ChatMessagesResponse(messages=[ChatMessagePublic.model_validate(message) for message in messages])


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
    if conversation is None or user.id not in (conversation.participant_a_id, conversation.participant_b_id):
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Conversation not found")
    expected_recipient = (
        conversation.participant_b_id
        if conversation.participant_a_id == user.id
        else conversation.participant_a_id
    )
    if payload.recipient_id != expected_recipient:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Recipient is not in this conversation")
    try:
        message_id = str(uuid.UUID(payload.id))
    except ValueError:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="Invalid message identifier") from None

    _decode_base64(payload.ciphertext_for_sender, "ciphertext_for_sender", minimum=32)
    _decode_base64(payload.ciphertext_for_recipient, "ciphertext_for_recipient", minimum=32)
    signature_bytes = _decode_base64(payload.signature, "signature", minimum=32)
    sender_key = db.get(ChatPublicKey, (user.id, payload.sender_key_version))
    if sender_key is None:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Sender chat key is not registered")
    recipient_key = db.get(ChatPublicKey, (expected_recipient, payload.recipient_key_version))
    if recipient_key is None:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Recipient chat key is not registered")

    signed_content = "\n".join((
        "herebuy-chat-message-v1",
        conversation.id,
        message_id,
        user.id,
        expected_recipient,
        str(payload.sender_key_version),
        str(payload.recipient_key_version),
        payload.ciphertext_for_sender,
        payload.ciphertext_for_recipient,
    )).encode("utf-8")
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

    existing = db.get(ChatMessage, message_id)
    if existing is not None:
        same_message = (
            existing.conversation_id == conversation.id
            and existing.sender_id == user.id
            and existing.recipient_id == expected_recipient
            and existing.sender_key_version == payload.sender_key_version
            and existing.recipient_key_version == payload.recipient_key_version
            and existing.ciphertext_for_sender == payload.ciphertext_for_sender
            and existing.ciphertext_for_recipient == payload.ciphertext_for_recipient
            and existing.signature == payload.signature
        )
        if not same_message:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Message ID was already used")
        return ChatMessagePublic.model_validate(existing)

    message = ChatMessage(
        id=message_id,
        conversation_id=conversation.id,
        sender_id=user.id,
        recipient_id=expected_recipient,
        sender_key_version=payload.sender_key_version,
        recipient_key_version=payload.recipient_key_version,
        ciphertext_for_sender=payload.ciphertext_for_sender,
        ciphertext_for_recipient=payload.ciphertext_for_recipient,
        signature=payload.signature,
        created_at=datetime.now(timezone.utc),
    )
    conversation.updated_at = message.created_at
    db.add(message)
    db.commit()
    db.refresh(message)
    return ChatMessagePublic.model_validate(message)

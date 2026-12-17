"""Shared participant and bilateral block policy for chat and commerce.

Blocking forbids new contact/commitments. History and safe closeout still require
route-specific ownership, role, state, and resolver authorization.
"""
from fastapi import HTTPException
from app.models import ChatBlock, ChatConversation


def is_blocked(first, second, db):
    return db.get(ChatBlock, (first, second)) is not None or db.get(ChatBlock, (second, first)) is not None


def require_contact(first, second, db):
    if is_blocked(first, second, db):
        raise HTTPException(403, "Messaging is blocked for this conversation")


def require_participant(conversation, user, db, *, contact=False):
    if conversation is None or user.id not in (conversation.participant_a_id, conversation.participant_b_id):
        raise HTTPException(404, "Conversation not found")
    if contact:
        require_contact(conversation.participant_a_id, conversation.participant_b_id, db)
    return conversation


def require_conversation(conversation_id, user, db, *, contact=False):
    return require_participant(db.get(ChatConversation, conversation_id), user, db, contact=contact)

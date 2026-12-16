"""Groups legacy product enquiries into a single direct thread without changing ciphertext."""

from sqlalchemy import and_, or_, select
from sqlalchemy.orm import Session

from app.models import ChatConversation


def thread_conversations(conversation: ChatConversation, db: Session) -> list[ChatConversation]:
    a, b = conversation.participant_a_id, conversation.participant_b_id
    return list(db.scalars(select(ChatConversation).where(or_(
        and_(ChatConversation.participant_a_id == a, ChatConversation.participant_b_id == b),
        and_(ChatConversation.participant_a_id == b, ChatConversation.participant_b_id == a),
    )).order_by(ChatConversation.created_at, ChatConversation.id)))


def thread_ids(conversation: ChatConversation, db: Session) -> list[str]:
    return [row.id for row in thread_conversations(conversation, db)]

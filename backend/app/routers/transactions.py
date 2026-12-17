"""Participant-only transactions and explicitly authorized dispute resolution."""
import os
import uuid
from datetime import datetime, timedelta, timezone
from typing import Literal
from fastapi import APIRouter, Depends, HTTPException, Query
from sqlalchemy import select, func
from app.database import get_db
from app.dependencies import get_current_user
from app.models import (PurchaseTransaction, ProductReservation, TransactionAudit, TransactionIssue,
                        User, ChatConversation, PickupAppointment)
from app.schemas import ChatRequest, EncryptedChatEnvelope
from app.chat_authorization import require_conversation
from app.chat_threads import thread_ids
from app.inventory import decimal_text
from app.transactions import lock_transaction, audit, complete, cancel
from app.marketplace import expire_due_marketplace_records, notify_marketplace_changes

router = APIRouter(tags=["transactions"])


class TransactionAction(ChatRequest):
    idempotency_key: str
    reason: Literal["CHANGED_PLANS", "UNAVAILABLE", "AGREED_WITH_PARTICIPANT", "OTHER"] | None = None
    category: Literal["BUYER_NO_SHOW", "SELLER_UNAVAILABLE", "NOT_RECEIVED", "NOT_AS_DESCRIBED", "QUANTITY_MISMATCH", "PAYMENT_DISAGREEMENT", "OTHER"] | None = None
    resolution: Literal["COMPLETE", "CANCEL"] | None = None
    encrypted_description: EncryptedChatEnvelope | None = None


def participant(item, user, db):
    r = db.get(ProductReservation, item.reservation_id)
    if user.id not in (r.buyer_id, r.seller_id):
        raise HTTPException(404, "Transaction not found")
    require_conversation(r.conversation_id, user, db)
    return r


def public(item, db):
    r = db.get(ProductReservation, item.reservation_id)
    buyer, seller = db.get(User, r.buyer_id), db.get(User, r.seller_id)
    timeline = db.scalars(select(TransactionAudit).where(TransactionAudit.transaction_id == item.id)
        .order_by(TransactionAudit.created_at, TransactionAudit.id)).all()
    pickups = db.scalars(select(PickupAppointment).where(PickupAppointment.reservation_id == r.id)
        .order_by(PickupAppointment.created_at)).all()
    return dict(id=item.id, reservation_id=r.id, offer_id=r.offer_id, conversation_id=r.conversation_id,
        listing_id=item.product_snapshot.get("listing_id"), buyer_id=r.buyer_id, seller_id=r.seller_id,
        buyer_name=buyer.display_name, seller_name=seller.display_name, product_snapshot=item.product_snapshot,
        quantity=decimal_text(r.quantity), quantity_unit=r.quantity_unit, agreed_total_minor=r.agreed_total_minor,
        currency_code=r.currency_code, currency_exponent=r.currency_exponent, status=item.status,
        buyer_confirmed_at=item.buyer_confirmed_at, seller_confirmed_at=item.seller_confirmed_at,
        created_at=item.created_at, updated_at=item.updated_at, completed_at=item.completed_at,
        cancellation_reason=item.cancellation_reason,
        timeline=[dict(action=a.action, actor_id=a.actor_id, detail=a.detail, created_at=a.created_at) for a in timeline],
        pickups=[dict(id=p.id, status=p.status, scheduled_at=p.scheduled_at) for p in pickups],
        issues=[dict(id=i.id, reporter_id=i.reporter_id, category=i.category, created_at=i.created_at,
                     resolved_at=i.resolved_at, encrypted_description=i.encrypted_description)
                for i in db.scalars(select(TransactionIssue).where(TransactionIssue.transaction_id == item.id)
                    .order_by(TransactionIssue.created_at, TransactionIssue.id))])


def expire(db):
    changes = expire_due_marketplace_records(db)
    db.commit()
    notify_marketplace_changes(db, changes)


@router.get("/transactions")
def history(role: Literal["purchases", "sales"] = "purchases", status: str | None = None,
            offset: int = Query(0, ge=0), limit: int = Query(30, ge=1, le=100),
            user=Depends(get_current_user), db=Depends(get_db)):
    expire(db)
    query = select(PurchaseTransaction).join(ProductReservation).where(
        (ProductReservation.buyer_id if role == "purchases" else ProductReservation.seller_id) == user.id)
    if status:
        statuses = ("ACTIVE", "AWAITING_CONFIRMATION") if status == "ACTIVE" else (status,)
        if status not in ("ACTIVE", "COMPLETED", "CANCELLED", "EXPIRED", "DISPUTED"):
            raise HTTPException(422, "Unsupported transaction filter")
        query = query.where(PurchaseTransaction.status.in_(statuses))
    rows = db.scalars(query.order_by(PurchaseTransaction.created_at.desc(), PurchaseTransaction.id.desc())
        .offset(offset).limit(limit + 1)).all()
    return dict(items=[public(t, db) for t in rows[:limit]], has_more=len(rows) > limit)


@router.get("/chat/conversations/{conversation_id}/transactions")
def conversation_transactions(conversation_id: str, user=Depends(get_current_user), db=Depends(get_db)):
    c = require_conversation(conversation_id, user, db)
    expire(db)
    rows = db.scalars(select(PurchaseTransaction).join(ProductReservation)
        .where(ProductReservation.conversation_id.in_(thread_ids(c, db)))
        .order_by(PurchaseTransaction.created_at, PurchaseTransaction.id)).all()
    return [public(t, db) for t in rows]


@router.get("/transactions/{transaction_id}")
def details(transaction_id: str, user=Depends(get_current_user), db=Depends(get_db)):
    item = db.get(PurchaseTransaction, transaction_id)
    if not item:
        raise HTTPException(404, "Transaction not found")
    participant(item, user, db)
    expire(db)
    db.refresh(item)
    return public(item, db)


@router.post("/transactions/{transaction_id}/{action}")
def change(transaction_id: str, action: Literal["confirm-received", "confirm-handover", "cancel", "issues", "resolve"],
           payload: TransactionAction, user=Depends(get_current_user), db=Depends(get_db)):
    try:
        key = str(uuid.UUID(payload.idempotency_key))
    except ValueError:
        raise HTTPException(422, "Idempotency key must be a UUID") from None
    item, r = lock_transaction(db, transaction_id)
    is_admin = user.id in {s.strip() for s in os.getenv("TRANSACTION_RESOLVER_USER_IDS", "").split(",") if s.strip()}
    if action == "resolve":
        if not is_admin:
            raise HTTPException(403, "Authorized dispute resolver required")
    else:
        # Blocking preserves this closed action set: safe cancellation, issue
        # reporting, and role-checked handover of an existing commitment.
        # Disputes still require an allowlisted resolver; no block releases stock.
        participant(item, user, db)
    previous = db.scalar(select(TransactionAudit).where(TransactionAudit.transaction_id == item.id,
        TransactionAudit.actor_id == user.id, TransactionAudit.idempotency_key == key))
    detail = payload.category if action == "issues" else payload.resolution if action == "resolve" else payload.reason
    if previous:
        if previous.action != action or previous.detail != detail:
            raise HTTPException(409, "Idempotency key already used for another action")
        return public(item, db)
    now = datetime.now(timezone.utc)
    count = db.scalar(select(func.count()).select_from(TransactionAudit).where(TransactionAudit.actor_id == user.id,
        TransactionAudit.created_at >= now - timedelta(minutes=1))) or 0
    if count >= 20:
        raise HTTPException(429, "Too many transaction actions", headers={"Retry-After": "60"})
    deadline = r.expires_at.replace(tzinfo=timezone.utc) if r.expires_at.tzinfo is None else r.expires_at
    if item.status == "AWAITING_CONFIRMATION":
        from app.transactions import expire_transaction
        transition = expire_transaction(db, r, now)
        if transition:
            db.commit()
            notify_marketplace_changes(db, [(r.conversation_id, "TRANSACTION_" + transition, item.id)])
            raise HTTPException(409, "Handover confirmation is overdue; this transaction needs review")
    if item.status == "ACTIVE" and deadline <= now:
        from app.transactions import expire_transaction
        transition = expire_transaction(db, r, now)
        db.commit()
        if transition:
            notify_marketplace_changes(db, [(r.conversation_id, "TRANSACTION_" + transition, item.id)])
        raise HTTPException(409, "Reservation expired; refresh transaction")
    if payload.encrypted_description and action != "issues":
        raise HTTPException(422, "Private description is only valid for an issue report")
    if action == "resolve":
        if item.status not in ("DISPUTED", "COMPLETED") or payload.resolution is None:
            raise HTTPException(409, "An open dispute and resolution decision are required")
        open_issue = db.scalar(select(TransactionIssue.id).where(TransactionIssue.transaction_id == item.id,
                                                               TransactionIssue.resolved_at.is_(None)))
        if not open_issue:
            raise HTTPException(409, "No unresolved issue exists")
        if item.status == "COMPLETED":
            if payload.resolution != "COMPLETE":
                raise HTTPException(409, "Completed handovers cannot be reversed")
        elif payload.resolution == "COMPLETE":
            complete(db, item, r, now)
        else:
            cancel(db, item, r, now, actor=user.id)
        for issue in db.scalars(select(TransactionIssue).where(TransactionIssue.transaction_id == item.id,
                                                              TransactionIssue.resolved_at.is_(None))):
            issue.resolved_at = now
    elif action == "issues":
        if item.status not in ("ACTIVE", "AWAITING_CONFIRMATION", "COMPLETED", "DISPUTED") or not payload.category:
            raise HTTPException(409, "This transaction cannot be reported")
        existing = db.scalar(select(TransactionIssue).where(TransactionIssue.transaction_id == item.id,
                                                           TransactionIssue.resolved_at.is_(None)))
        if existing:
            raise HTTPException(409, "An issue is already open; refresh transaction")
        if payload.encrypted_description:
            from app.routers.pickups import _verify_envelope
            _verify_envelope(db.get(ChatConversation, r.conversation_id), user, payload.encrypted_description, db)
        db.add(TransactionIssue(transaction_id=item.id, reporter_id=user.id, category=payload.category, created_at=now,
            encrypted_description=payload.encrypted_description.model_dump() if payload.encrypted_description else None))
        # Completed inventory is final; post-completion reports preserve COMPLETED state.
        if item.status != "COMPLETED":
            item.status = "DISPUTED"
    elif action == "cancel":
        if item.status == "CANCELLED":
            return public(item, db)
        if item.status != "ACTIVE" or item.buyer_confirmed_at or item.seller_confirmed_at:
            raise HTTPException(409, "Handover already started; report an issue instead")
        cancel(db, item, r, now, actor=user.id)
        item.cancellation_reason = payload.reason
    else:
        column = "buyer_confirmed_at" if action == "confirm-received" else "seller_confirmed_at"
        expected = r.buyer_id if action == "confirm-received" else r.seller_id
        if user.id != expected:
            raise HTTPException(403, "Confirmation does not match your role")
        if item.status == "COMPLETED":
            return public(item, db)
        if item.status not in ("ACTIVE", "AWAITING_CONFIRMATION") or r.status != "ACTIVE":
            raise HTTPException(409, "Transaction cannot be confirmed; refresh")
        if getattr(item, column):
            return public(item, db)
        setattr(item, column, now)
        item.status = "AWAITING_CONFIRMATION"
        if item.buyer_confirmed_at and item.seller_confirmed_at:
            complete(db, item, r, now)
    audit(db, item, action, user.id, key, detail, now)
    db.commit()
    db.refresh(item)
    event = "ISSUE_REPORTED" if action == "issues" else "DISPUTE_RESOLVED" if action == "resolve" else item.status
    notify_marketplace_changes(db, [(r.conversation_id, "TRANSACTION_" + event, item.id)])
    return public(item, db)

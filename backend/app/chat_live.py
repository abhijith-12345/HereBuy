"""Short-lived chat presence and typing state kept out of the message database."""

from __future__ import annotations

import threading
import time

PRESENCE_TTL_SECONDS = 75
TYPING_TTL_SECONDS = 7
TYPING_RATE_LIMIT = 30
TYPING_RATE_WINDOW_SECONDS = 60
MAX_SESSIONS_PER_USER = 8

_lock = threading.RLock()
_sessions: dict[str, dict[str, float]] = {}
_typing_until: dict[tuple[str, str], float] = {}
_typing_events: dict[str, list[float]] = {}


def expire(now: float | None = None) -> set[str]:
    """Drops stale ephemeral state and returns accounts whose final session expired."""
    now = now or time.monotonic()
    offline: set[str] = set()
    with _lock:
        for user_id, sessions in list(_sessions.items()):
            had_sessions = bool(sessions)
            for session_id, touched_at in list(sessions.items()):
                if now - touched_at > PRESENCE_TTL_SECONDS:
                    del sessions[session_id]
            if not sessions:
                _sessions.pop(user_id, None)
                if had_sessions:
                    offline.add(user_id)
        for key, until in list(_typing_until.items()):
            if until <= now:
                _typing_until.pop(key, None)
        for user_id, events in list(_typing_events.items()):
            recent = [event for event in events if now - event < TYPING_RATE_WINDOW_SECONDS]
            if recent:
                _typing_events[user_id] = recent
            else:
                _typing_events.pop(user_id, None)
    return offline


def set_session(user_id: str, session_id: str, active: bool, now: float | None = None) -> bool:
    """Touches one device session; returns true when the account becomes fully offline."""
    now = now or time.monotonic()
    went_offline = False
    with _lock:
        sessions = _sessions.get(user_id, {})
        if active:
            if session_id not in sessions and len(sessions) >= MAX_SESSIONS_PER_USER:
                raise ValueError("Too many active chat sessions")
            if user_id not in _sessions:
                _sessions[user_id] = sessions
            sessions[session_id] = now
        else:
            removed = sessions.pop(session_id, None) is not None
            if not sessions and user_id in _sessions:
                _sessions.pop(user_id, None)
                went_offline = removed
    return went_offline


def is_online(user_id: str) -> bool:
    with _lock:
        return bool(_sessions.get(user_id))


def set_typing(conversation_id: str, user_id: str, typing: bool, now: float | None = None) -> None:
    """Updates an expiring typing signal and limits event bursts without database writes."""
    now = now or time.monotonic()
    key = (conversation_id, user_id)
    with _lock:
        if not typing:
            _typing_until.pop(key, None)
            return
        events = [event for event in _typing_events.get(user_id, []) if now - event < TYPING_RATE_WINDOW_SECONDS]
        if len(events) >= TYPING_RATE_LIMIT:
            raise ValueError("Typing events are being sent too quickly")
        events.append(now)
        _typing_events[user_id] = events
        _typing_until[key] = now + TYPING_TTL_SECONDS


def is_typing(conversation_id: str, user_id: str, now: float | None = None) -> bool:
    now = now or time.monotonic()
    with _lock:
        return _typing_until.get((conversation_id, user_id), 0) > now


def reset_for_tests() -> None:
    with _lock:
        _sessions.clear()
        _typing_until.clear()
        _typing_events.clear()

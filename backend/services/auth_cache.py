"""
Remember which user a bearer token belongs to for a short while.

Every API call used to ask Supabase Auth who the token belongs to (a network round
trip). The phone app makes two calls on open and polls every few seconds while a save
is processing, so the same token was checked over and over. A verified token is kept
for at most a minute, and never past its own expiry.
"""
from __future__ import annotations

import base64
import hashlib
import json
import threading
import time

TTL_S = 60.0
_MAX_ENTRIES = 2048
_lock = threading.Lock()
_entries: dict[str, tuple[str, float]] = {}  # sha256(token) -> (user_id, valid_until)


def _key(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def _token_expiry(token: str) -> float | None:
    """The JWT's own 'exp' (unverified: only ever used to shorten the cache time)."""
    try:
        payload = token.split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        exp = claims.get("exp")
        return float(exp) if exp is not None else None
    except Exception:
        return None


def lookup(token: str) -> str | None:
    key = _key(token)
    with _lock:
        hit = _entries.get(key)
        if hit is None:
            return None
        user_id, valid_until = hit
        if time.time() >= valid_until:
            _entries.pop(key, None)
            return None
        return user_id


def remember(token: str, user_id: str) -> None:
    now = time.time()
    valid_until = now + TTL_S
    exp = _token_expiry(token)
    if exp is not None:
        valid_until = min(valid_until, exp)
    if valid_until <= now:
        return
    with _lock:
        if len(_entries) >= _MAX_ENTRIES:
            for stale in [k for k, (_, until) in _entries.items() if until <= now]:
                del _entries[stale]
            if len(_entries) >= _MAX_ENTRIES:
                _entries.clear()
        _entries[_key(token)] = (user_id, valid_until)

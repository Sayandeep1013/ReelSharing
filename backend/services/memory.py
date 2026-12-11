"""
Memory layer: what the user meant to do with each save, and what changed
since their last visit. Pure functions here; routes/memory.py does the I/O.

Layers
  1. Content   – summary, transcript, details, embeddings (pipeline)
  2. Intent    – intent + next_actions per note (LLM, normalized here)
  3. State     – user_state, opens, reminders (user actions)
  4. Visit     – "since your last visit", open to-dos, resurfacing, interests
"""
from __future__ import annotations

import uuid
from collections import Counter
from datetime import datetime, timedelta, timezone

INTENTS = ("try", "learn", "buy", "watch", "visit", "inspiration", "reference", "fun")
USER_STATES = ("new", "opened", "done", "archived")
CLOSED_STATES = ("done", "archived")
TERMINAL_STATUSES = ("done", "failed")

SESSION_GAP = timedelta(minutes=30)    # activity closer than this is the same visit
RESURFACE_AFTER = timedelta(days=3)    # unopened saves older than this come back
STALE_JOB_AFTER = timedelta(minutes=20)
MAX_ACTIONS = 5
MAX_ACTION_CHARS = 140


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


def parse_ts(value) -> datetime | None:
    if isinstance(value, datetime):
        return value if value.tzinfo else value.replace(tzinfo=timezone.utc)
    if not isinstance(value, str) or not value:
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed if parsed.tzinfo else parsed.replace(tzinfo=timezone.utc)


def normalize_intent(value) -> str:
    if isinstance(value, str) and value.strip().lower() in INTENTS:
        return value.strip().lower()
    return "reference"


def new_action(text: str, source: str = "ai", action_id: str | None = None) -> dict | None:
    if not isinstance(text, str):
        return None
    clean = " ".join(text.split())[:MAX_ACTION_CHARS]
    if not clean:
        return None
    return {"id": action_id or uuid.uuid4().hex[:10], "text": clean, "done": False, "source": source}


def normalize_actions(raw) -> list[dict]:
    """LLM output (list of strings or {text}) → stored action objects."""
    if not isinstance(raw, list):
        return []
    actions, seen = [], set()
    for item in raw:
        text = item.get("text") if isinstance(item, dict) else item
        action = new_action(text) if isinstance(text, str) else None
        if not action or action["text"].casefold() in seen:
            continue
        seen.add(action["text"].casefold())
        actions.append(action)
        if len(actions) >= MAX_ACTIONS:
            break
    return actions


def summary_chunk_text(note: dict) -> str:
    """Text embedded once per note so whole saves can be compared."""
    points = note.get("key_points") or []
    parts = [
        note.get("title") or "",
        note.get("category") or "",
        note.get("summary") or "",
        " ".join(p for p in points if isinstance(p, str))[:1500],
    ]
    return "\n".join(p.strip() for p in parts if p and p.strip())[:4000]


def advance_visit(memory: dict | None, now: datetime) -> tuple[datetime | None, dict]:
    """
    Decide which moment "since your last visit" refers to, and the new
    memory row. Activity within SESSION_GAP counts as the same visit, so
    refreshing the page doesn't reset the recap.
    Returns (since, updated_row_fields).
    """
    last_seen = parse_ts((memory or {}).get("last_seen_at"))
    previous = parse_ts((memory or {}).get("previous_visit_at"))
    if last_seen is None:
        return None, {"last_seen_at": now.isoformat(), "previous_visit_at": None}
    if now - last_seen > SESSION_GAP:
        previous = last_seen  # a new visit starts; the old one ended at last_seen
    return previous, {
        "last_seen_at": now.isoformat(),
        "previous_visit_at": previous.isoformat() if previous else None,
    }


def _card(note: dict) -> dict:
    return {
        "id": note["id"],
        "title": note.get("title") or "Untitled",
        "category": note.get("category"),
        "intent": note.get("intent"),
        "platform": note.get("platform"),
        "thumbnail_url": note.get("thumbnail_url"),
        "status": note.get("status"),
        "user_state": note.get("user_state") or "new",
        "created_at": note.get("created_at"),
        "remind_at": note.get("remind_at"),
    }


def _is_open(note: dict) -> bool:
    return note.get("status") == "done" and (note.get("user_state") or "new") not in CLOSED_STATES


def build_recap(notes: list[dict], since: datetime | None, now: datetime) -> dict:
    """Everything the 'welcome back' panel needs, from the user's notes."""
    notes = sorted(notes, key=lambda n: parse_ts(n.get("created_at")) or now, reverse=True)

    new_saves = [n for n in notes if since and (parse_ts(n.get("created_at")) or now) > since]
    if since is None:
        new_saves = notes[:6]  # first visit: show the latest saves

    open_actions = []
    for note in notes:
        if not _is_open(note):
            continue
        for action in note.get("next_actions") or []:
            if isinstance(action, dict) and not action.get("done") and action.get("text"):
                open_actions.append({"note": _card(note), "action": action})

    due = [
        _card(n) for n in notes
        if _is_open(n) and (parse_ts(n.get("remind_at")) or now + timedelta(days=1)) <= now
    ]

    resurface = [
        _card(n) for n in reversed(notes)  # oldest first
        if n.get("status") == "done"
        and (n.get("user_state") or "new") == "new"
        and not n.get("open_count")
        and now - (parse_ts(n.get("created_at")) or now) >= RESURFACE_AFTER
    ][:3]

    recent_window = now - timedelta(days=14)
    recent_categories = Counter(
        n.get("category") for n in notes
        if n.get("status") == "done" and n.get("category")
        and (parse_ts(n.get("created_at")) or now) >= recent_window
    )
    tag_counts = Counter(
        t.get("tag") for n in notes if n.get("status") == "done"
        for t in (n.get("note_tags") or []) if isinstance(t, dict) and t.get("tag")
    )
    intent_counts = Counter(n.get("intent") for n in notes if _is_open(n) and n.get("intent"))

    done = [n for n in notes if n.get("status") == "done"]
    totals = {
        "all": len(notes),
        "ready": len(done),
        "unopened": sum(1 for n in done if (n.get("user_state") or "new") == "new"),
        "open_actions": len(open_actions),
        "completed": sum(1 for n in notes if n.get("user_state") == "done"),
        "processing": sum(1 for n in notes if n.get("status") not in TERMINAL_STATUSES),
        "failed": sum(1 for n in notes if n.get("status") == "failed"),
    }

    return {
        "since": since.isoformat() if since else None,
        "first_visit": since is None,
        "new_saves": [_card(n) for n in new_saves[:12]],
        "new_count": len(new_saves) if since else 0,
        "open_actions": open_actions[:12],
        "due_reminders": due[:6],
        "resurface": resurface,
        "interests": {
            "recent_categories": [{"name": c, "count": k} for c, k in recent_categories.most_common(5)],
            "top_tags": [{"name": t, "count": k} for t, k in tag_counts.most_common(8)],
            "intents": [{"name": i, "count": k} for i, k in intent_counts.most_common()],
        },
        "totals": totals,
        "headline": headline(since, new_saves, open_actions, resurface, due, totals),
    }


def _plural(count: int, word: str) -> str:
    return f"{count} {word}{'' if count == 1 else 's'}"


def headline(since, new_saves, open_actions, resurface, due, totals) -> str:
    """One deterministic sentence for the top of the recap (no LLM needed)."""
    if totals["all"] == 0:
        return "Your vault is empty. Share a reel to ReelSharing and it will show up here."
    parts = []
    if since is None:
        parts.append(f"Welcome! You have {_plural(totals['ready'], 'save')} in your vault.")
    elif new_saves:
        cats = Counter(n.get("category") or "Other" for n in new_saves if n.get("status") == "done")
        mix = ", ".join(f"{k} {c}" for c, k in cats.most_common(3))
        parts.append(f"Since your last visit you saved {_plural(len(new_saves), 'reel')}"
                     + (f" ({mix})." if mix else "."))
    else:
        parts.append("Nothing new since your last visit.")
    if due:
        parts.append(f"{_plural(len(due), 'reminder')} due.")
    if open_actions:
        parts.append(f"{_plural(len(open_actions), 'thing')} to try or do.")
    if resurface:
        parts.append(f"{_plural(len(resurface), 'older save')} you never opened.")
    return " ".join(parts)

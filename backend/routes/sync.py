"""
Local-first sync for the phone app (docs/local-first-sync.md).
GET /sync/changes pulls the saves changed since a cursor; POST /sync/ops pushes
the phone's queued changes through the same do_* functions as the REST routes.
"""
import base64
import binascii
import json
import logging
import time
import uuid
from datetime import datetime, timedelta, timezone
from typing import Optional

from fastapi import APIRouter, BackgroundTasks, Header, HTTPException
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from database import supabase
from routes import collections, notes
from routes.memory import _load_memory
from services import collections as collection_store
from services import cover_backfill, facts
from services.memory import advance_visit, parse_ts, utcnow
from services.processor import sweep_stale_jobs

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/sync", tags=["sync"])

SYNC_COLUMNS = (
    "id, title, platform, original_url, thumbnail_url, duration_seconds, status, status_message, "
    "error_message, error_code, category, summary, key_points, important_moments, visible_text, "
    "review_questions, resources, intent, next_actions, user_state, open_count, last_opened_at, remind_at, "
    "evidence, metadata, ai_keys, created_at, updated_at, note_tags(tag, source), "
    "note_frames(frame_index, timestamp_seconds, public_url, description), note_collections(collection_id), "
    "note_topics(topics(name))"
)
# Collection-level ops: note_id is ignored (the phone sends "").
COLLECTION_OPS = ("collection_create", "collection_rename", "collection_delete")
# Ops that can find or make a collection by name, so it may end up under another id than the phone's.
RESOLVING_OPS = ("collection_create", "collection_add")
GONE = (notes.NOTE_NOT_FOUND, collection_store.COLLECTION_NOT_FOUND)
MERGED_DELETE = "It was merged into a same-named collection on the server, which stays."
FAILED_TWICE = "This change couldn't be saved."
DEFAULT_LIMIT, MAX_LIMIT = 200, 500
OVERLAP = timedelta(minutes=2)  # a transaction that committed late is still pulled next time
MAX_OPS = 50
KEEP_OPS = timedelta(days=30)
PRUNE_EVERY_S = 3600.0
_last_prune: dict[str, float] = {}


def _iso(ts: datetime) -> str:
    """UTC with a 'Z' and full microseconds: no '+' to escape, and equal to the stored value."""
    return ts.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def _is_uuid(value) -> bool:
    try:
        return isinstance(value, str) and str(uuid.UUID(value)) == value.lower()
    except ValueError:
        return False


def encode_cursor(ts: datetime, last_id: str | None) -> str:
    raw = json.dumps({"ts": _iso(ts), "id": last_id}, separators=(",", ":")).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip("=")


def decode_cursor(cursor: str) -> tuple[datetime, str | None]:
    try:
        data = json.loads(base64.urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4)))
        ts, last_id = parse_ts(data["ts"]), data.get("id")
    except (ValueError, TypeError, KeyError, AttributeError, binascii.Error):
        ts, last_id = None, None
    if ts is None or (last_id is not None and not _is_uuid(last_id)):
        raise HTTPException(status_code=400, detail="Invalid cursor")
    return ts, last_id


def _visit_memory(user_id: str, now: datetime, visit: bool) -> dict:
    """The same visit rule as GET /memory/recap."""
    memory = _load_memory(user_id)
    if visit:
        _, memory = advance_visit(memory, now)
        supabase.table("user_memory").upsert({"user_id": user_id, **memory}, on_conflict="user_id").execute()
    memory = memory or {}
    return {"previous_visit_at": memory.get("previous_visit_at"), "last_seen_at": memory.get("last_seen_at")}


@router.get("/changes")
def changes(background_tasks: BackgroundTasks, authorization: str = Header(...), cursor: Optional[str] = None,
            limit: int = DEFAULT_LIMIT, visit: bool = False):
    user_id = notes._get_user_id(authorization)
    started = utcnow()
    since, after_id = decode_cursor(cursor) if cursor else (None, None)
    limit = max(1, min(limit, MAX_LIMIT))
    sweep_stale_jobs(user_id)

    query = supabase.table("notes").select(SYNC_COLUMNS).eq("user_id", user_id)
    if since and after_id:
        ts = _iso(since)
        query = query.or_(f'updated_at.gt."{ts}",and(updated_at.eq."{ts}",id.gt."{after_id}")')
    elif since:
        query = query.gte("updated_at", _iso(since))
    rows = query.order("updated_at").order("id").limit(limit + 1).execute().data or []
    more = len(rows) > limit
    rows = rows[:limit]

    if more:
        next_cursor = encode_cursor(parse_ts(rows[-1]["updated_at"]), rows[-1]["id"])
    else:
        floor = started - OVERLAP
        next_cursor = encode_cursor(max(floor, since) if since else floor, None)

    deleted = []
    if after_id is None:  # first page of a sync
        tombstones = supabase.table("deleted_notes").select("note_id").eq("user_id", user_id)
        if since:
            tombstones = tombstones.gte("deleted_at", _iso(since))
        deleted = [row["note_id"] for row in tombstones.execute().data or []]

    if visit:
        collection_store.start_backfill(user_id, background_tasks)  # file saves that have no collection yet
        facts.start_upgrade(user_id, background_tasks)              # read older saves for facts, a few a day
        cover_backfill.start(user_id, background_tasks)             # sharp covers for older saves, a batch a visit
    # The whole list on every page: it is small, and the phone simply replaces its copy.
    return {"notes": rows, "deleted": deleted, "cursor": next_cursor, "more": more,
            "memory": _visit_memory(user_id, started, visit),
            "collections": collection_store.list_collections(user_id)}


class Op(BaseModel):
    id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,64}$")
    type: str = ""
    note_id: str = ""
    args: Optional[dict] = None


class OpsBody(BaseModel):
    ops: list[Op] = Field(max_length=MAX_OPS)


def _bad(detail: str) -> HTTPException:
    return HTTPException(status_code=400, detail=detail)


def _action_id(args: dict) -> str:
    action_id = args.get("action_id")
    if not isinstance(action_id, str) or not action_id:
        raise _bad("action_id is required")
    return action_id


def _collection_id(args: dict) -> str:
    collection_id = args.get("collection_id")
    if not _is_uuid(collection_id):
        raise _bad("collection_id must be a collection's id")
    return collection_id


def _apply(user_id: str, op: Op, background_tasks: BackgroundTasks) -> str | None:
    """Applies one op. For a collection op, returns the collection's id on the server."""
    args, note_id = op.args or {}, op.note_id
    if op.type == "opened":
        notes.do_mark_opened(user_id, note_id)
    elif op.type == "state":
        notes.do_update_memory(user_id, note_id, {"user_state": args.get("user_state")})
    elif op.type == "remind":
        raw = args.get("remind_at")
        remind_at = parse_ts(raw) if isinstance(raw, str) else None
        if remind_at is None and raw is not None:
            raise _bad("remind_at must be a time, or null to clear it")
        notes.do_update_memory(user_id, note_id, {"remind_at": remind_at})
    elif op.type == "action_done":
        if not isinstance(args.get("done"), bool):
            raise _bad("done must be true or false")
        notes.do_update_action(user_id, note_id, _action_id(args), done=args["done"])
    elif op.type == "action_add":
        text = args.get("text")
        if not isinstance(text, str) or not 1 <= len(text) <= 140:
            raise _bad("text must be 1-140 characters")
        notes.do_add_action(user_id, note_id, text, action_id=_action_id(args))
    elif op.type == "action_delete":
        notes.do_delete_action(user_id, note_id, _action_id(args))
    elif op.type == "delete":
        notes.do_delete_note(user_id, note_id)
    elif op.type == "retry":
        notes.do_retry(user_id, note_id, background_tasks)
    elif op.type == "collection_add":
        name = args.get("name")
        if not _is_uuid(args.get("collection_id")) and not (isinstance(name, str) and name.strip()):
            raise _bad("collection_id or name is required")
        return collections.note_add(user_id, note_id, args.get("collection_id"),
                                    name if isinstance(name, str) else None)["id"]
    elif op.type == "collection_remove":
        collections.do_note_remove(user_id, note_id, _collection_id(args))
        return args["collection_id"]
    elif op.type == "collection_create":
        name = args.get("name")
        if not isinstance(name, str) or not collection_store.normalize_name(name):
            raise _bad("name is required")
        # A same-named collection already there counts as applied: nothing more is made, and the
        # result names that collection's id so the phone moves to it.
        collection, _ = collections.do_create(user_id, name, args.get("emoji"), args.get("description"),
                                              collection_id=_collection_id(args))
        return collection["id"]
    elif op.type == "collection_rename":
        if not isinstance(args.get("name"), str):
            raise _bad("name is required")
        return collections.do_update(user_id, _collection_id(args), {"name": args["name"]})["id"]
    elif op.type == "collection_delete":
        collections.do_delete(user_id, _collection_id(args))
    else:
        raise _bad(f"Unknown operation type: {op.type[:40]}")
    return None


def _canonical(user_id: str, args: dict) -> str | None:
    """
    For a create or add sent again after it was applied: the collection it went into. Its own id
    when that exists, else the same-named collection it was merged into.
    """
    collection_id, name = args.get("collection_id"), args.get("name")
    if _is_uuid(collection_id) and collection_store.get(user_id, collection_id):
        return collection_id
    found = collection_store.find(collection_store.rows(user_id), name) if isinstance(name, str) else None
    return found["id"] if found else None


def _database_ok(user_id: str) -> bool:
    try:
        supabase.table("applied_ops").select("op_id").eq("user_id", user_id).limit(1).execute()
        return True
    except Exception:
        return False


def _failed(op_id: str, e: HTTPException) -> dict:
    gone = e.status_code == 404 and e.detail in GONE
    detail = e.detail.get("message", "") if isinstance(e.detail, dict) else str(e.detail)
    return {"id": op_id, "outcome": "gone" if gone else "rejected", "detail": detail}


def _record(user_id: str, op_id: str):
    supabase.table("applied_ops").upsert({"user_id": user_id, "op_id": op_id},
                                         on_conflict="user_id,op_id", ignore_duplicates=True).execute()
    now = time.monotonic()
    if now - _last_prune.get(user_id, -PRUNE_EVERY_S) >= PRUNE_EVERY_S:
        _last_prune[user_id] = now
        cutoff = _iso(utcnow() - KEEP_OPS)
        supabase.table("applied_ops").delete().eq("user_id", user_id).lt("applied_at", cutoff).execute()


def _run(user_id: str, op: Op, applied: set[str], aliases: dict[str, str],
         background_tasks: BackgroundTasks) -> dict:
    """
    aliases: the phone's collection id -> the server's, learnt from earlier ops of this batch
    (a create or add the server merged into a same-named collection). Later ops of the batch
    were written before the phone could know, so they are pointed at the server's collection;
    a delete is not: the phone deleted its own new collection, not the one it was merged into.
    """
    args = dict(op.args or {})
    asked = args.get("collection_id") if op.type.startswith("collection_") else None
    asked = asked if isinstance(asked, str) and asked else None
    if asked in aliases:
        if op.type == "collection_delete":
            return {"id": op.id, "outcome": "gone", "detail": MERGED_DELETE}
        args["collection_id"] = aliases[asked]
        op = op.model_copy(update={"args": args})

    if op.id in applied:
        result = {"id": op.id, "outcome": "duplicate"}
        canonical = _canonical(user_id, args) if op.type in RESOLVING_OPS else None
    else:
        if op.type not in COLLECTION_OPS and not _is_uuid(op.note_id):
            return {"id": op.id, "outcome": "rejected", "detail": "note_id must be a save's id"}
        canonical = None
        for attempt in (1, 2):
            try:
                canonical = _apply(user_id, op, background_tasks)
                break
            except HTTPException as e:
                return _failed(op.id, e)
            except Exception:
                # Database unreachable: 503, the phone sends the batch again. But an op that fails
                # while the database answers would fail on every resend and block the phone's
                # outbox for good, so it gets one more try and is then rejected.
                if not _database_ok(user_id):
                    raise
                logger.exception("Sync op %s (%s) failed (attempt %d) for %s", op.id[:8], op.type[:20],
                                 attempt, user_id[:8])
                if attempt == 2:
                    return {"id": op.id, "outcome": "rejected", "detail": FAILED_TWICE}
        _record(user_id, op.id)
        applied.add(op.id)
        result = {"id": op.id, "outcome": "applied"}

    if canonical:
        result["collection_id"] = canonical
        if asked and asked != canonical:
            aliases[asked] = canonical
    return result


@router.post("/ops")
def push_ops(body: OpsBody, background_tasks: BackgroundTasks, authorization: str = Header(...)):
    """
    Applies the phone's queued changes in order. gone/rejected ops are dropped by the
    phone; a database failure answers 503 before the failing op is recorded, so the
    phone sends the batch again and the ops already applied come back as duplicate.
    A collection op's result carries collection_id, the collection's id on the server:
    when it differs from the id the phone sent, the phone moves to it.
    """
    user_id = notes._get_user_id(authorization)
    results, touched, aliases = [], [], {}
    try:
        ids = [op.id for op in body.ops]
        applied = {row["op_id"] for row in (
            supabase.table("applied_ops").select("op_id").eq("user_id", user_id).in_("op_id", ids).execute().data
            or [])} if ids else set()
        for op in body.ops:
            results.append(_run(user_id, op, applied, aliases, background_tasks))
            if _is_uuid(op.note_id) and op.note_id not in touched:
                touched.append(op.note_id)
        rows = (supabase.table("notes").select(SYNC_COLUMNS).eq("user_id", user_id).in_("id", touched)
                .execute().data or []) if touched else []
    except Exception:
        logger.exception("Sync ops failed for user %s", user_id[:8])
        # Background work already queued (a claimed retry) still has to run.
        return JSONResponse(status_code=503, background=background_tasks,
                            content={"detail": "Couldn't save changes right now. They will be sent again."})
    return {"results": results, "notes": rows}

"""
CRUD routes for notes, tags, and search.
All routes require a valid Supabase JWT in the Authorization header.
Per-note changes are plain do_* functions, shared with POST /sync/ops (routes/sync.py).
"""
import re
from datetime import datetime
from typing import Optional

from fastapi import APIRouter, BackgroundTasks, HTTPException, Header
from pydantic import BaseModel, Field

from database import supabase
from services import ai_keys, auth_cache
from services.embedder import get_query_embedding
from services import summarizer
from services.content_details import CATEGORIES, DETAILS_KEY, media_duration
from services.memory import USER_STATES, new_action, utcnow
from services.processor import claim_retry, remove_note_files, run_pipeline, sweep_stale_jobs

MAX_ACTIONS_PER_NOTE = 12
NOTE_NOT_FOUND = "Note not found"
ACTION_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")

router = APIRouter(prefix="/notes", tags=["notes"])


def _get_user_id(authorization: str) -> str:
    """Validate JWT and return user_id. Raises 401 on failure."""
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Missing or invalid Authorization header")
    token = authorization.split(" ", 1)[1]
    cached = auth_cache.lookup(token)
    if cached:
        return cached
    try:
        user = supabase.auth.get_user(token)
        user_id = user.user.id
    except Exception:
        raise HTTPException(status_code=401, detail="Invalid or expired token")
    auth_cache.remember(token, user_id)
    return user_id


def _details_match(note: dict, query: str) -> bool:
    metadata = note.get("metadata") or {}
    details = metadata.get(DETAILS_KEY) if isinstance(metadata, dict) else None
    if not isinstance(details, dict):
        return False
    fields = details.get("fields")
    if not isinstance(fields, dict):
        return False
    return any(
        query in str(item.get("text") or "").lower()
        for items in fields.values() if isinstance(items, list)
        for item in items if isinstance(item, dict)
    )


_COMPACT_COLUMNS = (
    "id, title, platform, original_url, thumbnail_url, duration_seconds, status, status_message, "
    "error_message, error_code, category, summary, intent, next_actions, user_state, open_count, remind_at, "
    "evidence, created_at, note_tags(tag, source), note_frames(frame_index, public_url), "
    "note_collections(collection_id)"
)


@router.get("/")
def list_notes(
    authorization: str = Header(...),
    search: Optional[str] = None,
    category: Optional[str] = None,
    tag: Optional[str] = None,
    compact: bool = False,
):
    user_id = _get_user_id(authorization)
    sweep_stale_jobs(user_id)

    # compact=true: just what a list row needs (the phone app), no transcripts or details.
    columns = _COMPACT_COLUMNS if compact else (
        "*, note_tags(tag, source), note_frames(frame_index, timestamp_seconds, public_url, description), "
        "note_collections(collection_id)")
    query = (
        supabase.table("notes")
        .select(columns)
        .eq("user_id", user_id)
        .order("created_at", desc=True)
    )

    if category:
        query = query.eq("category", category)

    result = query.execute()
    notes = result.data or []

    # Filter by tag (done in Python since Supabase doesn't easily filter joined tables)
    if tag:
        tag_lower = tag.lower()
        notes = [n for n in notes if any(t["tag"] == tag_lower for t in (n.get("note_tags") or []))]

    # Filter by search text (simple title/summary match; semantic search is separate)
    if search:
        sl = search.lower()
        notes = [
            n for n in notes
            if sl in (n.get("title") or "").lower()
            or sl in (n.get("summary") or "").lower()
            or sl in (n.get("category") or "").lower()
            or any(sl in tag.get("tag", "").lower() for tag in (n.get("note_tags") or []))
            or _details_match(n, sl)
        ]

    return {"notes": notes}


@router.get("/search/semantic")
async def semantic_search(
    q: str,
    authorization: str = Header(...),
):
    user_id = _get_user_id(authorization)
    keys = ai_keys.own_keys(user_id)
    if not keys or not keys.jina:
        # Search by meaning needs the user's own Jina key; match words instead.
        return {"notes": list_notes(authorization=authorization, search=q)["notes"], "chunks": [], "mode": "text"}

    with ai_keys.using(keys):
        query_embedding = await get_query_embedding(q)
    if not query_embedding:
        raise HTTPException(status_code=500, detail="Failed to generate query embedding")

    # Call the pgvector function
    result = supabase.rpc(
        "search_notes_semantic",
        {
            "query_embedding": query_embedding,
            "p_user_id": user_id,
            "match_count": 20,
            "similarity_threshold": 0.3,
        },
    ).execute()

    # Group by note_id and fetch note details
    if not result.data:
        return {"notes": [], "mode": "semantic"}

    note_ids = list({row["note_id"] for row in result.data})
    notes_result = (
        supabase.table("notes")
        .select("id, title, category, summary, status, platform, status_message, thumbnail_url, duration_seconds, metadata, created_at, note_tags(tag), note_frames(frame_index, timestamp_seconds, public_url), note_collections(collection_id)")
        .eq("user_id", user_id)
        .in_("id", note_ids)
        .execute()
    )

    by_id = {row["id"]: row for row in notes_result.data or []}
    ranked = dict.fromkeys(row["note_id"] for row in result.data)
    return {"notes": [by_id[nid] for nid in ranked if nid in by_id], "chunks": result.data, "mode": "semantic"}


@router.get("/{note_id}")
def get_note(note_id: str, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)

    result = (
        supabase.table("notes")
        .select("*, note_tags(tag, source), note_frames(frame_index, timestamp_seconds, public_url, description, ocr_text), "
                "note_collections(collection_id)")
        .eq("id", note_id)
        .eq("user_id", user_id)
        .single()
        .execute()
    )

    if not result.data:
        raise HTTPException(status_code=404, detail="Note not found")

    return result.data


@router.post("/{note_id}/content-details")
async def add_content_details(note_id: str, authorization: str = Header(...)):
    """Enrich one owned note from saved evidence without overwriting its category."""
    user_id = _get_user_id(authorization)
    result = (
        supabase.table("notes")
        .select("title, platform, duration_seconds, metadata, transcript, status, note_frames(timestamp_seconds, description, ocr_text)")
        .eq("id", note_id)
        .eq("user_id", user_id)
        .limit(1)
        .execute()
    )
    if not result.data:
        raise HTTPException(status_code=404, detail="Note not found")
    note = result.data[0]
    if note["status"] != "done":
        raise HTTPException(status_code=409, detail="Wait until this note finishes processing")
    metadata = note["metadata"] if isinstance(note.get("metadata"), dict) else {}
    if metadata.get(DETAILS_KEY):
        return {"metadata": metadata, "duration_seconds": note["duration_seconds"]}

    transcript, frames = note.get("transcript") or [], note.get("note_frames") or []
    # Notes built from a blocked post's caption keep that caption as their evidence.
    page_text = metadata.get("description") if metadata.get("evidence_source") == "page" else None
    if not transcript and not frames and not page_text:
        raise HTTPException(status_code=422, detail="No saved captions or key frames to use for structured details")
    source = {
        **metadata,
        "title": metadata.get("title") or note["title"],
        "platform": note["platform"],
        "duration": note["duration_seconds"] or media_duration(metadata),
    }
    keys = ai_keys.own_keys(user_id)
    if not keys:
        raise HTTPException(status_code=402, detail="Add your own free Groq key in Settings → AI keys to do this.")
    try:
        with ai_keys.using(keys):
            result = await summarizer.generate_structured_note(source, transcript, frames, page_text=page_text)
    except ai_keys.KeyProblem as exc:
        raise HTTPException(status_code=402, detail=str(exc))
    except summarizer.SummaryFailed as exc:
        raise HTTPException(status_code=502, detail=str(exc))
    details = result.get("content_details")
    if not details:
        return {"metadata": metadata, "duration_seconds": source["duration"]}
    updated = {"metadata": {**metadata, DETAILS_KEY: details}, "duration_seconds": source["duration"]}
    supabase.table("notes").update(updated).eq("id", note_id).eq("user_id", user_id).execute()
    return updated


def do_delete_note(user_id: str, note_id: str) -> dict:
    _owned(note_id, user_id, "id")
    # Frames, transcript vectors, tags (and so every memory-layer trace: recap, to-dos,
    # related saves) are removed by ON DELETE CASCADE; the frame images need a manual sweep.
    supabase.table("notes").delete().eq("id", note_id).eq("user_id", user_id).execute()
    remove_note_files(note_id)
    return {"success": True}


@router.delete("/{note_id}")
def delete_note(note_id: str, authorization: str = Header(...)):
    return do_delete_note(_get_user_id(authorization), note_id)


@router.post("/{note_id}/tags")
def add_tag(note_id: str, tag: str, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)

    # Verify ownership
    check = supabase.table("notes").select("id").eq("id", note_id).eq("user_id", user_id).execute()
    if not check.data:
        raise HTTPException(status_code=404, detail="Note not found")

    tag_clean = tag.lower().strip()
    if not tag_clean:
        raise HTTPException(status_code=400, detail="Tag cannot be empty")

    supabase.table("note_tags").upsert(
        {"note_id": note_id, "tag": tag_clean, "source": "user"},
        on_conflict="note_id,tag",
    ).execute()

    return {"success": True, "tag": tag_clean}


@router.delete("/{note_id}/tags/{tag}")
def remove_tag(note_id: str, tag: str, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)

    check = supabase.table("notes").select("id").eq("id", note_id).eq("user_id", user_id).execute()
    if not check.data:
        raise HTTPException(status_code=404, detail="Note not found")

    supabase.table("note_tags").delete().eq("note_id", note_id).eq("tag", tag.lower()).execute()
    return {"success": True}


@router.patch("/{note_id}/category")
def update_category(note_id: str, category: str, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)
    if category and category not in CATEGORIES:
        raise HTTPException(status_code=400, detail="Unknown category")

    check = supabase.table("notes").select("id").eq("id", note_id).eq("user_id", user_id).execute()
    if not check.data:
        raise HTTPException(status_code=404, detail="Note not found")

    supabase.table("notes").update({"category": category}).eq("id", note_id).eq("user_id", user_id).execute()
    return {"success": True}


# ── Processing recovery ────────────────────────────────────────────────────

def do_retry(user_id: str, note_id: str, background_tasks: BackgroundTasks) -> dict:
    note = _owned(note_id, user_id, "status, original_url")
    if not note.get("original_url"):
        raise HTTPException(status_code=422, detail="Uploaded files aren't kept after processing. Upload the file again.")
    if note["status"] != "failed" or not claim_retry(note_id, user_id):
        raise HTTPException(status_code=409, detail="Only failed notes can be retried (this one may already be retrying)")
    background_tasks.add_task(run_pipeline, note_id=note_id, url=note["original_url"], user_id=user_id)
    return {"note_id": note_id, "status": "pending"}


@router.post("/{note_id}/retry")
def retry_note(note_id: str, background_tasks: BackgroundTasks, authorization: str = Header(...)):
    """Re-run a failed link note (blocked fetch, interrupted job, AI outage)."""
    return do_retry(_get_user_id(authorization), note_id, background_tasks)


# ── Memory layer: per-note state ───────────────────────────────────────────

def _owned(note_id: str, user_id: str, columns: str) -> dict:
    result = supabase.table("notes").select(columns).eq("id", note_id).eq("user_id", user_id).limit(1).execute()
    if not result.data:
        raise HTTPException(status_code=404, detail=NOTE_NOT_FOUND)
    return result.data[0]


def _save(note_id: str, user_id: str, fields: dict) -> dict:
    result = supabase.table("notes").update(fields).eq("id", note_id).eq("user_id", user_id).execute()
    return (result.data or [fields])[0]


def do_mark_opened(user_id: str, note_id: str) -> dict:
    note = _owned(note_id, user_id, "user_state, open_count, status")
    fields = {"last_opened_at": utcnow().isoformat(), "open_count": (note.get("open_count") or 0) + 1}
    if note.get("user_state") == "new" and note.get("status") == "done":
        fields["user_state"] = "opened"
    saved = _save(note_id, user_id, fields)
    return {"user_state": saved.get("user_state"), "open_count": saved.get("open_count")}


@router.post("/{note_id}/opened")
def mark_opened(note_id: str, authorization: str = Header(...)):
    """Called when the user opens a note: feeds 'never opened' resurfacing."""
    return do_mark_opened(_get_user_id(authorization), note_id)


def do_update_memory(user_id: str, note_id: str, changes: dict) -> dict:
    """changes holds user_state and/or remind_at (a datetime or None)."""
    _owned(note_id, user_id, "id")
    fields = {}
    if "user_state" in changes:
        if changes["user_state"] not in USER_STATES:
            raise HTTPException(status_code=400, detail=f"user_state must be one of {', '.join(USER_STATES)}")
        fields["user_state"] = changes["user_state"]
    if "remind_at" in changes:
        fields["remind_at"] = changes["remind_at"].isoformat() if changes["remind_at"] else None
    if not fields:
        raise HTTPException(status_code=400, detail="Nothing to update")
    saved = _save(note_id, user_id, fields)
    return {"user_state": saved.get("user_state"), "remind_at": saved.get("remind_at")}


class MemoryUpdate(BaseModel):
    user_state: Optional[str] = None
    remind_at: Optional[datetime] = None


# POST too: Android's HttpURLConnection cannot send PATCH.
@router.api_route("/{note_id}/memory", methods=["PATCH", "POST"])
def update_memory(note_id: str, body: MemoryUpdate, authorization: str = Header(...)):
    """Mark done / archived / back to active, and set or clear a reminder."""
    user_id = _get_user_id(authorization)
    return do_update_memory(user_id, note_id, {name: getattr(body, name) for name in body.model_fields_set})


class ActionCreate(BaseModel):
    text: str = Field(min_length=1, max_length=140)


class ActionUpdate(BaseModel):
    done: Optional[bool] = None
    text: Optional[str] = Field(default=None, min_length=1, max_length=140)


def do_add_action(user_id: str, note_id: str, text: str, action_id: str | None = None) -> dict:
    """action_id: kept when the phone made the to-do offline; adding the same id twice is a no-op."""
    if action_id is not None and not (isinstance(action_id, str) and ACTION_ID.fullmatch(action_id)):
        raise HTTPException(status_code=400, detail="action_id must be 1-64 letters, digits, '-' or '_'")
    note = _owned(note_id, user_id, "next_actions")
    actions = list(note.get("next_actions") or [])
    if action_id and any(isinstance(a, dict) and a.get("id") == action_id for a in actions):
        return {"next_actions": actions}
    action = new_action(text, source="user", action_id=action_id)
    if not action:
        raise HTTPException(status_code=400, detail="Action text cannot be empty")
    if len(actions) >= MAX_ACTIONS_PER_NOTE:
        finished = next((a for a in actions if isinstance(a, dict) and a.get("done")), None)
        if finished is None:
            raise HTTPException(status_code=409, detail=f"A save can have up to {MAX_ACTIONS_PER_NOTE} open to-dos")
        actions.remove(finished)  # make room by dropping a completed one, never an open one
    actions.append(action)
    _save(note_id, user_id, {"next_actions": actions})
    return {"next_actions": actions}


@router.post("/{note_id}/actions")
def add_action(note_id: str, body: ActionCreate, authorization: str = Header(...)):
    return do_add_action(_get_user_id(authorization), note_id, body.text)


def do_update_action(user_id: str, note_id: str, action_id: str,
                     done: bool | None = None, text: str | None = None) -> dict:
    note = _owned(note_id, user_id, "next_actions, user_state")
    actions = list(note.get("next_actions") or [])
    target = next((a for a in actions if isinstance(a, dict) and a.get("id") == action_id), None)
    if target is None:
        raise HTTPException(status_code=404, detail="Action not found")
    was_done = bool(target.get("done"))
    if done is not None:
        target["done"] = done
    if text is not None:
        target["text"] = " ".join(text.split())[:140]
    fields = {"next_actions": actions}
    state = note.get("user_state")
    if done is True and not was_done and state != "archived" \
            and all(a.get("done") for a in actions if isinstance(a, dict)):
        fields["user_state"] = "done"    # ticking the last open to-do finishes the save
    elif done is False and was_done and state == "done":
        fields["user_state"] = "opened"  # unticking reopens it
    saved = _save(note_id, user_id, fields)
    return {"next_actions": actions, "user_state": saved.get("user_state")}


# POST is accepted too: Android's HttpURLConnection cannot send PATCH.
@router.api_route("/{note_id}/actions/{action_id}", methods=["PATCH", "POST"])
def update_action(note_id: str, action_id: str, body: ActionUpdate, authorization: str = Header(...)):
    return do_update_action(_get_user_id(authorization), note_id, action_id, body.done, body.text)


def do_delete_action(user_id: str, note_id: str, action_id: str) -> dict:
    note = _owned(note_id, user_id, "next_actions")
    actions = [a for a in (note.get("next_actions") or []) if not (isinstance(a, dict) and a.get("id") == action_id)]
    _save(note_id, user_id, {"next_actions": actions})
    return {"next_actions": actions}


@router.delete("/{note_id}/actions/{action_id}")
def delete_action(note_id: str, action_id: str, authorization: str = Header(...)):
    return do_delete_action(_get_user_id(authorization), note_id, action_id)


@router.get("/{note_id}/related")
def related(note_id: str, authorization: str = Header(...)):
    """Other saves about the same thing ('you saved something similar on Nov 3')."""
    user_id = _get_user_id(authorization)
    _owned(note_id, user_id, "id")
    matches = supabase.rpc("related_notes", {"p_note_id": note_id, "p_user_id": user_id, "match_count": 4}).execute()
    rows = matches.data or []
    if not rows:
        return {"notes": []}
    found = (
        supabase.table("notes")
        .select("id, title, category, intent, platform, thumbnail_url, created_at, user_state")
        .eq("user_id", user_id).in_("id", [r["note_id"] for r in rows]).execute()
    )
    by_id = {n["id"]: n for n in found.data or []}
    return {"notes": [{**by_id[r["note_id"]], "similarity": round(r["similarity"], 3)}
                      for r in rows if r["note_id"] in by_id]}

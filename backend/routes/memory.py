"""
Memory layer routes: the 'welcome back' recap and backfilling older saves.
"""
import asyncio
import logging

from fastapi import APIRouter, BackgroundTasks, Header

from database import supabase
from routes.notes import _get_user_id
from services import ai_keys, collections, cover_backfill, facts, summarizer
from services.memory import advance_visit, build_recap, parse_ts, utcnow
from services.processor import save_summary_embedding, sweep_stale_jobs

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/memory", tags=["memory"])

_RECAP_COLUMNS = (
    "id, title, category, intent, platform, thumbnail_url, status, user_state, open_count, "
    "next_actions, remind_at, created_at, note_tags(tag)"
)
_backfilling: set[str] = set()  # one backfill per user per process


def _load_memory(user_id: str) -> dict | None:
    rows = supabase.table("user_memory").select("*").eq("user_id", user_id).limit(1).execute().data
    return rows[0] if rows else None


@router.get("/recap")
def recap(background_tasks: BackgroundTasks, authorization: str = Header(...), visit: bool = False):
    """
    visit=true  → the user just opened the app: start/continue a visit and record it.
    visit=false → re-read only (token refresh, a note finished processing). Reads must
                  not move 'since your last visit', or an idle open tab would reset it.
    """
    user_id = _get_user_id(authorization)
    sweep_stale_jobs(user_id)
    now = utcnow()
    memory = _load_memory(user_id)

    if visit:
        since, row = advance_visit(memory, now)
        supabase.table("user_memory").upsert({"user_id": user_id, **row}, on_conflict="user_id").execute()
        collections.start_backfill(user_id, background_tasks)  # file saves that have no collection yet
        facts.start_upgrade(user_id, background_tasks)         # read older saves for facts, a few a day
        cover_backfill.start(user_id, background_tasks)        # sharp covers for older saves, a batch a visit
    else:
        since = parse_ts((memory or {}).get("previous_visit_at"))

    notes = (
        supabase.table("notes").select(_RECAP_COLUMNS)
        .eq("user_id", user_id).order("created_at", desc=True).limit(500).execute().data or []
    )
    result = build_recap(notes, since, now)

    pending = [n["id"] for n in notes if n.get("status") == "done" and not n.get("intent")]
    # Backfilling old saves runs on the user's own keys only, never the free allowance.
    if pending and user_id not in _backfilling and ai_keys.own_keys(user_id):
        _backfilling.add(user_id)
        background_tasks.add_task(backfill_memory, user_id, pending[:25])
    result["backfilling"] = len(pending[:25]) if pending else 0
    return result


async def backfill_memory(user_id: str, note_ids: list[str]):
    """Give notes saved before the memory layer an intent, next actions and a summary vector."""
    keys = ai_keys.own_keys(user_id)
    if not keys:
        _backfilling.discard(user_id)
        return
    with ai_keys.using(keys):
        await _backfill(user_id, note_ids)


async def _backfill(user_id: str, note_ids: list[str]):
    try:
        notes = (
            supabase.table("notes")
            .select("id, title, category, summary, key_points, intent")
            .eq("user_id", user_id).in_("id", note_ids).execute().data or []
        )
        for note in notes:
            if note.get("intent"):
                continue
            try:
                hints = await summarizer.generate_memory_hints(note)
                supabase.table("notes").update(hints).eq("id", note["id"]).eq("user_id", user_id).execute()
                await save_summary_embedding(note["id"], note)
                logger.info("Memory backfill: %s → %s, %d action(s)",
                            note["id"][:8], hints["intent"], len(hints["next_actions"]))
            except Exception as e:
                logger.error("Memory backfill failed for %s: %s", note["id"][:8], e)
            await asyncio.sleep(1.5)  # stay well inside Groq's free-tier rate limit
    finally:
        _backfilling.discard(user_id)

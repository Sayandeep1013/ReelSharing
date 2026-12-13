"""
Saves made before covers were kept (services/cover.py) get the sharp cover too: a batch at
each visit, in the background, without any AI key (it's only pictures).

For each old save, sharpest source first:
  1. YouTube's maxres / sd pictures, and the platform link we already have (may have expired)
  2. what yt-dlp lists for the link now (no video download)
  3. the post page's cover image (Jina Reader)
A cover is only swapped for a clearly sharper one (MIN_WIDTH). A save that gets nothing is
marked ``metadata.cover_tried`` and left alone. Uploads have no source to ask.
"""
import asyncio
import logging
import shutil
import tempfile

from database import supabase
from services import cover, downloader, page_reader, youtube
from services.memory import utcnow

logger = logging.getLogger(__name__)
_upload_jpeg = cover.uploader(lambda: supabase)

BATCH = 15
SCAN = 500          # newest saves looked at per visit
MIN_WIDTH = 540     # the old covers were ~405 px wide frames: only swap for a clearly sharper one
PAUSE_S = 1.0
_running: set[str] = set()


async def _db(operation):
    return await asyncio.to_thread(operation)


def needs_cover(row: dict) -> bool:
    if row.get("status") != "done" or not row.get("original_url"):
        return False
    if cover.is_kept(row.get("thumbnail_url")):
        return False
    return not (row.get("metadata") or {}).get("cover_tried")


def pending(user_id: str) -> list[dict]:
    rows = (supabase.table("notes")
            .select("id, status, platform, original_url, thumbnail_url, metadata")
            .eq("user_id", user_id).eq("status", "done")
            .order("created_at", desc=True).limit(SCAN).execute().data) or []
    return [r for r in rows if needs_cover(r)][:BATCH]


def start(user_id: str, background_tasks) -> int:
    """Queue this visit's batch. Never breaks the request that starts it."""
    if user_id in _running:
        return 0
    try:
        rows = pending(user_id)
    except Exception as e:
        logger.error("Couldn't look for old covers for %s: %s", user_id[:8], e)
        return 0
    if not rows:
        return 0
    _running.add(user_id)
    background_tasks.add_task(run, user_id, rows)
    return len(rows)


async def run(user_id: str, rows: list[dict]):
    try:
        for i, row in enumerate(rows):
            if i:
                await asyncio.sleep(PAUSE_S)
            try:
                await upgrade(row)
            except Exception as e:
                logger.error("[%s] Cover upgrade failed: %s", row.get("id", "")[:8], e)
    finally:
        _running.discard(user_id)


def first_links(row: dict) -> list[str]:
    """Links to try before asking anyone: no extra requests to the platform's pages."""
    url = row["original_url"]
    platform = row.get("platform") or downloader.get_platform_from_url(url)
    meta = row.get("metadata") or {}
    video_id = youtube.extract_video_id(url) if platform == "youtube" else None
    links = cover.candidates(platform, meta.get("thumbnail"), video_id)
    thumb = row.get("thumbnail_url")
    if isinstance(thumb, str) and thumb.startswith("http") and "/storage/v1/object/public/frames/" not in thumb:
        links.append(thumb)
    return list(dict.fromkeys(links))


async def upgrade(row: dict) -> bool:
    note_id, url = row["id"], row["original_url"]
    meta = row.get("metadata") or {}
    work_dir = tempfile.mkdtemp(prefix="reelsharing_cover_")
    try:
        tried = first_links(row)
        square_ok = not cover.is_vertical_video(url, row.get("platform"))
        stored = await cover.store(note_id, tried, work_dir, _upload_jpeg, MIN_WIDTH, reject_square=not square_ok)
        if not stored and row.get("platform") != "youtube":
            fresh = []
            listed = await downloader.fetch_thumbnail(url)
            if listed:
                fresh.append(listed)
            stored = await cover.store(note_id, [u for u in fresh if u not in tried], work_dir, _upload_jpeg,
                                       MIN_WIDTH, reject_square=not square_ok)
            if not stored:
                page = await page_reader.read_page(url, row.get("platform") or downloader.get_platform_from_url(url))
                covers = (page or {}).get("covers") or [c for c in [(page or {}).get("thumbnail")] if c]
                covers = [c for c in covers if c not in tried and c not in fresh]
                if covers:
                    stored = await cover.store(note_id, covers, work_dir, _upload_jpeg, MIN_WIDTH,
                                               reject_square=not square_ok)
        if stored:
            update = {"thumbnail_url": stored, "metadata": {**meta, "source_thumbnail": meta.get("thumbnail") or ""}}
        else:
            update = {"metadata": {**meta, "cover_tried": utcnow().isoformat()}}
        await _db(lambda: supabase.table("notes").update(update).eq("id", note_id).execute())
        logger.info("[%s] Old cover %s", note_id[:8], "upgraded" if stored else "left as it was")
        return bool(stored)
    finally:
        shutil.rmtree(work_dir, ignore_errors=True)

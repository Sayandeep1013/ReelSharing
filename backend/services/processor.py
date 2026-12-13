"""
Main processing pipeline orchestrator.
Called as a FastAPI BackgroundTask after a note is created.
Streams status updates to Supabase so the frontend gets real-time feedback.

Evidence levels (stored in notes.evidence):
  video    – audio transcript + analysed key frames (download or upload)
  captions – YouTube captions (no video download)
  page     – post caption / description + cover image, used when the
             platform blocks the server from fetching the video itself
"""
import asyncio
import os
import time
import logging
import tempfile
import shutil

from PIL import Image

from database import supabase
from config import settings
from services.content_details import DETAILS_KEY, media_duration
from services.note_cover import choose_note_cover
from services.memory import STALE_JOB_AFTER, summary_chunk_text, utcnow
from services import (
    ai_keys, collections, cover, downloader, extractor, facts, transcriber, vision, embedder, summarizer, researcher,
    youtube, page_reader,
)

logger = logging.getLogger(__name__)

IN_PROGRESS = ("pending", "downloading", "extracting", "transcribing", "analyzing",
               "embedding", "researching", "summarizing")


async def _db(operation):
    """
    Run a blocking Supabase call on a worker thread. The client is synchronous; calling
    it straight from the pipeline froze the event loop, so opening the app stalled
    while a reel was being processed.
    """
    return await asyncio.to_thread(operation)


async def _update_note(note_id: str, **fields):
    try:
        await _db(lambda: supabase.table("notes").update(fields).eq("id", note_id).execute())
    except Exception as e:
        logger.error("[%s] DB update failed (fields: %s): %s", note_id[:8], list(fields.keys()), e)


async def _status(note_id: str, status: str, message: str):
    await _update_note(note_id, status=status, status_message=message)
    logger.info("[%s] %-14s %s", note_id[:8], status.upper(), message)


def _step(note_id: str, label: str):
    logger.info("[%s] ── STEP: %s", note_id[:8], label)
    return time.monotonic()


def _step_done(note_id: str, label: str, t0: float):
    logger.info("[%s] ✓  %s  (%.1fs)", note_id[:8], label, time.monotonic() - t0)


# Put a JPEG in the public frames bucket; its public URL, or None.
_upload_jpeg = cover.uploader(lambda: supabase)


async def _upload_frame_to_storage(note_id: str, frame: dict) -> dict:
    storage_path = f"{note_id}/frame_{frame['index']:03d}.jpg"
    public_url = await _upload_jpeg(storage_path, frame["path"])
    return {**frame, "storage_path": storage_path, "public_url": public_url}


async def _keep_cover(note_id: str, metadata: dict, work_dir: str, platform: str,
                      video_id: str | None = None, url: str | None = None, has_video: bool = False) -> dict:
    """
    Keep the sharpest cover in our bucket and point the note at it straight away, so the
    phone shows it while the rest is still being worked on (services/cover.py).
    Returns the metadata with ``thumbnail`` set to the stored copy.
    """
    covers = list(metadata.get("covers") or [])
    metadata = {k: v for k, v in metadata.items() if k != "covers"}   # links that expire: not worth storing
    if metadata.get("source_thumbnail") is not None:
        return metadata  # already kept on this run (YouTube, then its caption fallback)
    links = cover.candidates(platform, metadata.get("thumbnail"), video_id) + covers
    links = list(dict.fromkeys(links))
    # With the video here, our own 720-wide frame is the cover unless the platform has better.
    stored = await cover.store(note_id, links, work_dir, _upload_jpeg,
                               cover.VIDEO_MIN_WIDTH if has_video else 540,
                               reject_square=cover.is_vertical_video(url, platform))
    if not stored:
        return metadata
    metadata = {**metadata, "thumbnail": stored, "source_thumbnail": metadata.get("thumbnail") or ""}
    await _update_note(note_id, thumbnail_url=stored, metadata=metadata)
    return metadata


async def _save_frames_to_db(note_id: str, frames: list[dict]):
    rows = [
        {
            "note_id": note_id,
            "frame_index": f.get("index", 0),
            "timestamp_seconds": f.get("timestamp_seconds", 0),
            "storage_path": f.get("storage_path"),
            "public_url": f.get("public_url"),
            "description": f.get("description", ""),
            "ocr_text": f.get("ocr_text") or "",
        }
        for f in frames
    ]
    if rows:
        try:
            await _db(lambda: supabase.table("note_frames").insert(rows).execute())
            logger.info("[%s] Saved %d frames to DB", note_id[:8], len(rows))
        except Exception as e:
            logger.error("[%s] ✗ note_frames insert FAILED: %s", note_id[:8], e)


async def _save_embeddings_to_db(note_id: str, transcript: list[dict], frames: list[dict]):
    chunks, texts = [], []
    for seg in transcript:
        text = seg.get("text", "").strip()
        if text:
            chunks.append({"note_id": note_id, "chunk_type": "transcript", "chunk_text": text,
                           "timestamp_start": seg.get("start"), "timestamp_end": seg.get("end")})
            texts.append(text)
    for f in frames:
        ocr = (f.get("ocr_text") or "").strip()
        desc = "\n".join(p for p in ((f.get("description") or "").strip(), f"On-screen text: {ocr}" if ocr else "") if p)
        if desc:
            chunks.append({"note_id": note_id, "chunk_type": "frame_description", "chunk_text": desc,
                           "timestamp_start": f.get("timestamp_seconds"), "timestamp_end": None})
            texts.append(desc)
    if not texts:
        logger.warning("[%s] No embeddable transcript/frame text — skipping", note_id[:8])
        return
    try:
        embeddings = await embedder.get_embeddings(texts)
        rows = [{**chunk, "embedding": emb} for chunk, emb in zip(chunks, embeddings)]
        for i in range(0, len(rows), 50):
            batch = rows[i: i + 50]
            await _db(lambda: supabase.table("note_embeddings").insert(batch).execute())
        logger.info("[%s] Saved %d embeddings to pgvector", note_id[:8], len(rows))
    except embedder.NoEmbeddingKey:
        logger.info("[%s] No Jina key: skipping search indexing", note_id[:8])
    except Exception as e:
        logger.error("[%s] ✗ Embedding pipeline FAILED: %s", note_id[:8], e)


async def save_summary_embedding(note_id: str, note: dict):
    """One note-level vector (title + summary + key points) for 'related saves' and search."""
    text = summary_chunk_text(note)
    if not text:
        return
    try:
        [embedding] = await embedder.get_embeddings([text])
        await _db(lambda: supabase.table("note_embeddings").delete()
                  .eq("note_id", note_id).eq("chunk_type", "summary").execute())
        await _db(lambda: supabase.table("note_embeddings").insert({
            "note_id": note_id, "chunk_type": "summary", "chunk_text": text,
            "timestamp_start": None, "timestamp_end": None, "embedding": embedding,
        }).execute())
    except embedder.NoEmbeddingKey:
        pass
    except Exception as e:
        logger.error("[%s] ✗ Summary embedding FAILED: %s", note_id[:8], e)


async def _save_tags_to_db(note_id: str, ai_tags: list[str]):
    rows = [{"note_id": note_id, "tag": tag.lower().strip()[:60], "source": "ai"}
            for tag in ai_tags if isinstance(tag, str) and tag.strip()]
    if rows:
        try:
            await _db(lambda: supabase.table("note_tags").upsert(rows, on_conflict="note_id,tag").execute())
        except Exception as e:
            logger.error("[%s] ✗ Tag insert FAILED: %s", note_id[:8], e)


async def _collections_rule(note_id: str, user_id: str | None) -> str | None:
    """What the summary prompt says about the user's collections (None: couldn't read them)."""
    if not user_id:
        return None
    try:
        return collections.prompt_rule(await _db(lambda: collections.list_collections(user_id)))
    except Exception as e:
        logger.error("[%s] ✗ Couldn't read collections: %s", note_id[:8], e)
        return None


async def _file_in_collections(note_id: str, user_id: str | None, picks):
    """After the note is saved. Never fails the note; a retry doesn't add rows twice."""
    names = collections.clean_names(picks)
    if not user_id or not names:
        return
    try:
        ids = await _db(lambda: collections.assign(user_id, note_id, names, added_by="ai"))
        logger.info("[%s] Collections: %s (%d)", note_id[:8], ", ".join(names), len(ids))
    except Exception as e:
        logger.error("[%s] ✗ Filing in collections FAILED: %s", note_id[:8], e)


async def _analyze_video(note_id: str, video_path: str, work_dir: str) -> tuple[list[dict], list[dict]]:
    """Audio transcript + analysed, stored key frames for a local video file."""
    t = _step(note_id, "Extract audio + frames")
    await _status(note_id, "extracting", "Extracting audio and key frames...")
    audio_path = await extractor.extract_audio(video_path, work_dir)
    frames = await extractor.extract_frames(video_path, work_dir, max_frames=settings.max_key_frames)
    _step_done(note_id, "Extract", t)

    t = _step(note_id, "Whisper transcription")
    await _status(note_id, "transcribing", "Transcribing audio...")
    transcript = await transcriber.transcribe(audio_path) if audio_path else []
    _step_done(note_id, "Transcription", t)

    t = _step(note_id, f"Vision analysis ({len(frames)} frames)")
    await _status(note_id, "analyzing", f"Analyzing {len(frames)} key frames with AI vision...")
    analyzed = await vision.analyze_frames(frames)
    _step_done(note_id, "Vision analysis", t)

    await _status(note_id, "analyzing", "Uploading key frames to storage...")
    uploaded = [await _upload_frame_to_storage(note_id, f) for f in analyzed]
    await _save_frames_to_db(note_id, uploaded)
    return transcript, uploaded


def _to_jpeg(src: str, dst: str) -> bool:
    try:
        with Image.open(src) as img:
            img.convert("RGB").save(dst, "JPEG", quality=88)
        return True
    except Exception as e:
        logger.warning("Cover image could not be converted: %s", e)
        return False


async def _page_fallback(note_id: str, url: str, platform: str, work_dir: str, base: dict | None = None):
    """
    The platform blocked the video. Build the note from the public post caption and
    cover image instead. Returns (metadata, page_text, frames) or None.
    """
    await _status(note_id, "downloading", "Couldn't fetch the video — reading the post caption instead...")
    page = await page_reader.read_page(url, platform)
    if not page:
        return None
    metadata = {**page}
    if base:  # e.g. YouTube oEmbed: trust its title/author/thumbnail over the page's
        metadata.update({k: v for k, v in base.items()
                         if v and k in ("title", "uploader", "thumbnail", "webpage_url", "duration")})
    await _update_note(note_id, title=(metadata.get("title") or "")[:255],
                 thumbnail_url=metadata.get("thumbnail", ""), metadata=metadata)
    metadata = await _keep_cover(note_id, metadata, work_dir, platform, url=url)

    frames = []
    raw, cover_path = os.path.join(work_dir, "cover.raw"), os.path.join(work_dir, "cover.jpg")
    if await page_reader.download_image(metadata.get("thumbnail", ""), raw) and _to_jpeg(raw, cover_path):
        await _status(note_id, "analyzing", "Looking at the cover image...")
        analyzed = await vision.analyze_frame({"index": 0, "timestamp_seconds": 0.0, "path": cover_path})
        uploaded = await _upload_frame_to_storage(note_id, analyzed)
        await _save_frames_to_db(note_id, [uploaded])
        frames = [uploaded]
    return metadata, page["description"], frames


def remove_note_files(note_id: str):
    """Delete a note's frame images from storage (DB rows go by ON DELETE CASCADE)."""
    try:
        bucket = supabase.storage.from_("frames")
        files = bucket.list(note_id) or []
        paths = [f"{note_id}/{f['name']}" for f in files if isinstance(f, dict) and f.get("name")]
        if paths:
            bucket.remove(paths)
    except Exception as e:  # never block the delete on storage cleanup
        logger.warning("[%s] Couldn't remove stored frames: %s", note_id[:8], e)


# Notes whose pipeline is running in this process. The stale-job sweep and retry
# must never touch these, or two pipelines would write to the same note.
_running: set[str] = set()


def claim_retry(note_id: str, user_id: str) -> bool:
    """
    Atomically move a failed note back to pending. Returns False if it wasn't
    failed (already retrying, double tap) or its pipeline is still alive here.
    Derived rows are only cleared after the claim succeeds.
    """
    if note_id in _running:
        return False
    claimed = (
        supabase.table("notes")
        .update({"status": "pending", "status_message": "Queued for retry...",
                 "error_message": None, "error_code": None})
        .eq("id", note_id).eq("user_id", user_id).eq("status", "failed").execute()
    )
    if not claimed.data:
        return False
    supabase.table("note_frames").delete().eq("note_id", note_id).execute()
    supabase.table("note_embeddings").delete().eq("note_id", note_id).execute()
    supabase.table("note_tags").delete().eq("note_id", note_id).eq("source", "ai").execute()
    return True


SWEEP_EVERY_S = 60.0
_last_sweep: dict[str, float] = {}


def sweep_stale_jobs(user_id: str | None = None) -> int:
    """
    Background tasks die with the process (Render restarts, deploys, free-tier
    sleep). Notes left mid-pipeline would show 'processing' forever, so mark
    them failed (retryable) once they've been silent for STALE_JOB_AFTER.
    """
    if user_id:
        # The phone app polls every few seconds; checking once a minute is plenty
        # for jobs that only count as stale after 20 minutes of silence.
        now = time.monotonic()
        if now - _last_sweep.get(user_id, -SWEEP_EVERY_S) < SWEEP_EVERY_S:
            return 0
        _last_sweep[user_id] = now
    cutoff = (utcnow() - STALE_JOB_AFTER).isoformat()
    try:
        query = (supabase.table("notes").select("id")
                 .in_("status", list(IN_PROGRESS)).lt("updated_at", cutoff))
        if user_id:
            query = query.eq("user_id", user_id)
        stale = [row["id"] for row in (query.execute().data or []) if row["id"] not in _running]
        if not stale:
            return 0
        result = (supabase.table("notes").update({
            "status": "failed",
            "status_message": "Interrupted",
            "error_message": "Processing was interrupted (the server restarted). Tap Retry.",
        }).in_("id", stale).in_("status", list(IN_PROGRESS)).execute())
        count = len(result.data or [])
        if count:
            logger.warning("Marked %d interrupted note(s) as failed", count)
        return count
    except Exception as e:
        logger.error("Stale job sweep failed: %s", e)
        return 0


async def _choose_keys(note_id: str, user_id: str | None) -> ai_keys.KeySet:
    if not user_id:
        rows = await _db(lambda: supabase.table("notes").select("user_id").eq("id", note_id).limit(1).execute())
        user_id = (rows.data or [{}])[0].get("user_id")
    return await asyncio.to_thread(ai_keys.for_note, user_id, note_id)


async def run_pipeline(note_id: str, url: str = None, local_video_path: str = None, user_id: str = None):
    """Full processing pipeline. url XOR local_video_path must be provided."""
    logger.info("=" * 60)
    logger.info("[%s] PIPELINE START  url=%s  upload=%s", note_id[:8], url or "-", local_video_path or "-")
    _running.add(note_id)
    try:
        keys = await _choose_keys(note_id, user_id)
    except ai_keys.KeyProblem as problem:
        logger.info("[%s] No AI keys to run on: %s", note_id[:8], problem)
        await _update_note(note_id, status="failed", status_message="Needs your AI key",
                           error_message=str(problem), error_code=problem.code)
        _running.discard(note_id)
        return
    except Exception as e:
        logger.exception("[%s] Couldn't choose AI keys: %s", note_id[:8], e)
        await _update_note(note_id, status="failed", status_message="Processing failed",
                           error_message="Couldn't start processing. Tap Retry.")
        _running.discard(note_id)
        return
    logger.info("[%s] AI keys: %s", note_id[:8], keys.source)
    with ai_keys.using(keys):
        await _run(note_id, url, local_video_path, keys)


async def _run(note_id: str, url: str | None, local_video_path: str | None, keys: ai_keys.KeySet):
    work_dir = tempfile.mkdtemp(prefix="reelsharing_")
    pipeline_start = time.monotonic()

    try:
        transcript_segments: list[dict] = []
        uploaded_frames: list[dict] = []
        page_text = None
        evidence = "video"
        platform = downloader.get_platform_from_url(url) if url else "upload"

        # ── 1. Gather evidence ────────────────────────────────────────────
        t = _step(note_id, "Gather evidence")
        if platform == "youtube":
            await _status(note_id, "downloading", "Fetching YouTube metadata...")
            video_id = youtube.extract_video_id(url)
            metadata = await youtube.get_metadata(url, video_id)
            await _update_note(note_id, title=metadata.get("title", "")[:255],
                         thumbnail_url=metadata.get("thumbnail", ""), metadata=metadata)
            metadata = await _keep_cover(note_id, metadata, work_dir, "youtube", video_id, url=url)
            await _status(note_id, "transcribing", "Fetching YouTube captions...")
            try:
                transcript_segments = await asyncio.to_thread(youtube.get_transcript, video_id)
                evidence = "captions"
            except youtube.YouTubeCaptionsUnavailable:
                fallback = await _page_fallback(note_id, url, platform, work_dir, base=metadata)
                if not fallback:
                    raise
                metadata, page_text, uploaded_frames = fallback
                evidence = "page"

        elif url:
            await _status(note_id, "downloading", "Fetching video from URL...")
            try:
                video_path, metadata = await downloader.download_from_url(url, work_dir)
            except Exception as download_error:
                if isinstance(download_error, downloader.VideoTooLong):
                    raise  # a real limit: don't quietly save a caption-only note instead
                # Blocks are expected; anything else (an extractor change, a missing tool)
                # still deserves the caption fallback before the save is marked failed.
                logger.warning("[%s] Video download failed (%s): %s — trying the post caption", note_id[:8],
                               "platform block" if downloader.is_platform_block(download_error) else "error",
                               download_error)
                fallback = await _page_fallback(note_id, url, platform, work_dir)
                if not fallback:
                    raise
                metadata, page_text, uploaded_frames = fallback
                evidence = "page"
                video_path = None
            if video_path:
                await _update_note(note_id, title=metadata.get("title", "")[:255],
                             thumbnail_url=metadata.get("thumbnail", ""), metadata=metadata)
                metadata = await _keep_cover(note_id, metadata, work_dir, platform, url=url, has_video=True)
                transcript_segments, uploaded_frames = await _analyze_video(note_id, video_path, work_dir)

        else:
            await _status(note_id, "downloading", "Preparing uploaded file...")
            metadata = {
                "title": os.path.basename(local_video_path), "platform": "upload",
                "duration": await extractor.video_duration(local_video_path),
                "description": "", "thumbnail": "", "tags": [], "categories": [],
            }
            await _update_note(note_id, title=metadata["title"][:255], metadata=metadata)
            transcript_segments, uploaded_frames = await _analyze_video(note_id, local_video_path, work_dir)
        _step_done(note_id, f"Evidence ({evidence})", t)

        # ── 2. Index transcript + frames for semantic search ──────────────
        await _status(note_id, "embedding", "Indexing content for semantic search...")
        await _save_embeddings_to_db(note_id, transcript_segments, uploaded_frames)

        # ── 3. Summary, intent and next actions ───────────────────────────
        t = _step(note_id, "Groq LLM summarization")
        await _status(note_id, "summarizing", "Generating AI summary and next steps...")
        structured = await summarizer.generate_structured_note(
            metadata=metadata, transcript=transcript_segments, frames=uploaded_frames, page_text=page_text,
            collections_rule=await _collections_rule(note_id, keys.user_id),
        )
        _step_done(note_id, "Summarization", t)

        # ── 4. Related resources — after the summary, so the search has real context
        await _status(note_id, "researching", "Finding related resources...")
        resources = await researcher.find_resources(
            title=structured.get("title") or metadata.get("title", ""),
            summary=structured.get("summary", ""),
            category=structured.get("category", ""),
        )

        # ── 5. Persist ────────────────────────────────────────────────────
        await _save_tags_to_db(note_id, structured.get("suggested_tags", []))
        content_details = structured.get("content_details")
        if content_details:
            metadata = {**metadata, DETAILS_KEY: content_details}
        final = {
            "title": (structured.get("title") or metadata.get("title", ""))[:255],
            "category": structured.get("category", "Other"),
            "summary": structured.get("summary", ""),
            "key_points": structured.get("key_points", []),
        }
        await _update_note(
            note_id,
            status="done",
            status_message="Ready",
            evidence=evidence,
            metadata=metadata,
            duration_seconds=media_duration(metadata),
            # The kept cover; else our own first frame (stable, 720 wide), before a platform
            # link that expires and may be a square crop.
            thumbnail_url=(metadata.get("thumbnail") if metadata.get("source_thumbnail") is not None
                           else choose_note_cover(None, uploaded_frames) or metadata.get("thumbnail")),
            important_moments=structured.get("important_moments", []),
            visible_text=structured.get("visible_text", []),
            transcript=[{"start": s["start"], "end": s["end"], "text": s["text"]} for s in transcript_segments],
            resources=resources,
            review_questions=structured.get("review_questions", []),
            intent=structured.get("intent"),
            next_actions=structured.get("next_actions", []),
            **final,
        )
        await save_summary_embedding(note_id, final)
        await _file_in_collections(note_id, keys.user_id, structured.get("collections"))

        # ── 6. Facts and topics — the save is already done, so this can't fail it ──
        await facts.extract_quietly(keys.user_id, note_id)

        logger.info("[%s] ✓✓ PIPELINE COMPLETE in %.1fs (evidence=%s)",
                    note_id[:8], time.monotonic() - pipeline_start, evidence)

    except ai_keys.KeyProblem as problem:
        logger.warning("[%s] ✗✗ PIPELINE STOPPED (%s): %s", note_id[:8], problem.code, problem)
        if keys.source == "own":
            await asyncio.to_thread(ai_keys.flag_key, keys.user_id, problem.provider, problem.code, str(problem))
        await _update_note(note_id, status="failed", status_message="AI key problem",
                           error_message=str(problem), error_code=problem.code)

    except Exception as e:
        logger.exception("[%s] ✗✗ PIPELINE FAILED: %s", note_id[:8], e)
        await _update_note(note_id, status="failed", status_message="Processing failed", error_message=str(e)[:2000])

    finally:
        _running.discard(note_id)
        shutil.rmtree(work_dir, ignore_errors=True)
        logger.info("=" * 60)

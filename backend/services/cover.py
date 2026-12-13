"""
The note's cover picture, kept sharp and kept for good.

The app used to show the first key frame as the cover. Frames come from a download capped
for processing, so on a vertical reel that frame was about 405 px wide: soft on a phone that
draws it 1080 px wide. Platforms offer the cover the creator picked at full size, but their
links expire (Instagram's CDN links stop working after a while).

So: pick the largest cover the source offers, save it as JPEG in our own bucket
(``frames/<note_id>/cover.jpg``) and point ``notes.thumbnail_url`` at that copy.
"""
import asyncio
import logging
import os

from PIL import Image

from services import page_reader

logger = logging.getLogger(__name__)

COVER_NAME = "cover.jpg"
MIN_WIDTH = 200          # YouTube answers some missing sizes with a 120x90 grey picture
VIDEO_MIN_WIDTH = 700    # with the video downloaded, our own frame is 720 wide: only beat it
MAX_SIDE = 1920          # more than any phone draws a cover at


def best_thumbnail(info: dict) -> str:
    """The largest thumbnail yt-dlp lists, else the one it picked."""
    best_url, best_area = "", -1
    for item in info.get("thumbnails") or []:
        if not isinstance(item, dict) or not item.get("url"):
            continue
        width, height = item.get("width") or 0, item.get("height") or 0
        area = width * height if width and height else 0
        if area > best_area:
            best_url, best_area = item["url"], area
    if best_area > 0:
        return best_url
    return info.get("thumbnail") or best_url or ""


def candidates(platform: str, thumbnail: str | None, video_id: str | None = None) -> list[str]:
    """Cover links to try, sharpest first."""
    out: list[str] = []
    if platform == "youtube" and video_id:
        # oEmbed gives hqdefault (480x360). maxres (1280x720) exists for most videos and
        # answers 404 when it doesn't; sddefault (640x480) is next.
        out += [f"https://i.ytimg.com/vi/{video_id}/maxresdefault.jpg",
                f"https://i.ytimg.com/vi/{video_id}/sddefault.jpg"]
    if isinstance(thumbnail, str) and thumbnail.strip():
        out.append(thumbnail.strip())
    seen: set[str] = set()
    return [u for u in out if not (u in seen or seen.add(u))]


def is_vertical_video(url: str | None, platform: str | None) -> bool:
    """Reels, shorts and TikToks are tall: a square picture of one is a crop (Instagram's og:image)."""
    u = (url or "").lower()
    return platform == "tiktok" or "/reel" in u or "/shorts/" in u


def to_cover_jpeg(src: str, dst: str, min_width: int = MIN_WIDTH, reject_square: bool = False) -> bool:
    """Re-encode as a sharp JPEG; False for pictures narrower than ``min_width`` (or square crops)."""
    try:
        with Image.open(src) as img:
            if img.width < min_width:
                return False
            if reject_square and img.height < img.width * 1.15:
                logger.info("Cover skipped: %dx%d is a crop of a tall video", img.width, img.height)
                return False
            img = img.convert("RGB")
            if max(img.size) > MAX_SIDE:
                img.thumbnail((MAX_SIDE, MAX_SIDE), Image.LANCZOS)
            img.save(dst, "JPEG", quality=90, optimize=True)
        return True
    except Exception as exc:
        logger.warning("Cover image unreadable: %s", type(exc).__name__)
        return False


async def store(note_id: str, links: list[str], work_dir: str, upload,
                min_width: int = MIN_WIDTH, reject_square: bool = False) -> str | None:
    """
    Download the first link that gives a real picture and keep it in our bucket.
    ``upload(storage_path, local_path) -> public_url | None`` does the storage write.
    Returns the stored copy's public URL, or None (the caller falls back as before).
    """
    raw = os.path.join(work_dir, "cover.src")
    jpeg = os.path.join(work_dir, "cover-kept.jpg")
    for link in links:
        if not await page_reader.download_image(link, raw):
            continue
        if not to_cover_jpeg(raw, jpeg, min_width, reject_square):
            continue
        url = await upload(f"{note_id}/{COVER_NAME}", jpeg)
        if url:
            logger.info("[%s] Cover kept (%s)", note_id[:8], link.split("?")[0][-60:])
            return url
    return None


def uploader(client_of):
    """
    An ``upload(storage_path, local_path) -> public_url | None`` for :func:`store` that writes
    to the public frames bucket. ``client_of()`` gives the Supabase client at call time, so
    tests that swap a module's client are followed.
    """
    async def upload(storage_path: str, path: str) -> str | None:
        try:
            with open(path, "rb") as f:
                data = f.read()
            bucket = client_of().storage.from_("frames")
            await asyncio.to_thread(lambda: bucket.upload(
                storage_path, data, file_options={"content-type": "image/jpeg", "upsert": "true"}))
            return bucket.get_public_url(storage_path)
        except Exception as e:
            logger.error("✗ Upload FAILED (%s, path=%s): %s", storage_path, path, e)
            return None
    return upload


def is_kept(thumbnail_url: str | None) -> bool:
    """True when the note already points at a cover kept in our bucket."""
    return isinstance(thumbnail_url, str) and thumbnail_url.endswith("/" + COVER_NAME)

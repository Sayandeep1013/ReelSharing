"""
Download video from URL using yt-dlp, or accept a local file path.
Returns (video_path, metadata_dict).
"""
import os
import logging
import tempfile
import asyncio
from concurrent.futures import ThreadPoolExecutor

import imageio_ffmpeg
import yt_dlp

from services import cover

logger = logging.getLogger(__name__)


class VideoTooLong(ValueError):
    """Skipped by the duration filter: a real limit, not a platform block."""


class NoVideoReturned(RuntimeError):
    """yt-dlp finished without a file: metadata only, no video (a soft block)."""


_BLOCK_SIGNALS = ("login", "log in", "sign in", "rate-limit", "rate limit", "rate_limit", "blocked",
                  "403", "429", "cookies", "not a bot", "too many requests", "forbidden")


def is_platform_block(exc: Exception) -> bool:
    """True when the platform refused the server (login wall, rate limit, bot check)."""
    if isinstance(exc, NoVideoReturned):
        return True
    if isinstance(exc, (VideoTooLong, FileNotFoundError)):
        return False
    text = str(exc).lower()
    return any(signal in text for signal in _BLOCK_SIGNALS)


_executor = ThreadPoolExecutor(max_workers=2)


def _detect_platform(url: str) -> str:
    u = url.lower()
    if "youtube.com" in u or "youtu.be" in u:
        return "youtube"
    if "instagram.com" in u:
        return "instagram"
    if "tiktok.com" in u:
        return "tiktok"
    if "twitter.com" in u or "x.com" in u:
        return "twitter"
    if "reddit.com" in u:
        return "reddit"
    if "vimeo.com" in u:
        return "vimeo"
    return "other"


def _download_sync(url: str, output_dir: str) -> tuple[str, dict]:
    platform = _detect_platform(url)
    logger.info("Downloading from %s  url=%s", platform.upper(), url)

    output_template = os.path.join(output_dir, "%(id)s.%(ext)s")
    ydl_opts = {
        # Long side up to 1280: 720x1280 on a vertical reel, 1280x720 on a wide video.
        # "height<=720" gave vertical reels 405x720 frames, which looked soft in the app.
        "format": ("bestvideo[ext=mp4][height<=1280][width<=1280]+bestaudio[ext=m4a]"
                   "/best[ext=mp4][height<=1280][width<=1280]/best"),
        "outtmpl": output_template,
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        # "<=?" lets videos with no reported duration through. Plain "<=" silently
        # skipped them (Instagram often omits duration when it limits a server),
        # which looked like a mystery failure. Unknown lengths are measured below.
        "match_filter": yt_dlp.utils.match_filter_func("duration <=? 180"),
        # Instagram and others serve video and audio as separate DASH streams that yt-dlp
        # merges with ffmpeg. Render has no system ffmpeg, so without this every such reel
        # failed with "requested merging of multiple formats but ffmpeg is not installed".
        "ffmpeg_location": imageio_ffmpeg.get_ffmpeg_exe(),
        "extractor_args": {
            "youtube": {
                # tv_embedded and android clients bypass YouTube's bot detection on server IPs
                "player_client": ["tv_embedded", "android"],
            }
        },
    }

    try:
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            info = ydl.extract_info(url, download=True)
    except yt_dlp.utils.DownloadError as e:
        logger.error("yt-dlp DownloadError for %s: %s", url, e)
        raise
    except yt_dlp.utils.ExtractorError as e:
        logger.error("yt-dlp ExtractorError (platform may be unsupported or private) for %s: %s", url, e)
        raise
    except Exception as e:
        logger.error("yt-dlp unexpected error for %s: %s", url, e)
        raise

    video_id = info.get("id", "video")
    video_path = None
    for f in os.listdir(output_dir):
        if f.startswith(video_id):
            video_path = os.path.join(output_dir, f)
            break

    if not video_path:
        for f in os.listdir(output_dir):
            if f.endswith((".mp4", ".mkv", ".webm", ".mov")):
                video_path = os.path.join(output_dir, f)
                break

    if not video_path:
        if (info.get("duration") or 0) > 180:
            raise VideoTooLong("This video is longer than the 3-minute limit. Upload a shorter clip instead.")
        logger.error("yt-dlp completed but no output file found in %s", output_dir)
        # Nothing downloaded and no error: the platform served metadata without the
        # video. Treat it as a block so the caption fallback can still save the post.
        raise NoVideoReturned("The platform returned no video file for this link")

    if not info.get("duration"):
        from services.extractor import _video_duration_sync  # local import: no cycle at load
        measured = _video_duration_sync(video_path)
        if measured:
            info["duration"] = measured
            if measured > 185:  # small slack for container rounding
                os.remove(video_path)
                raise VideoTooLong("This video is longer than the 3-minute limit. Upload a shorter clip instead.")

    file_size_mb = os.path.getsize(video_path) / 1_048_576
    duration = info.get("duration", 0)
    logger.info(
        "Download complete: %s  size=%.1fMB  duration=%ds",
        os.path.basename(video_path), file_size_mb, duration or 0,
    )

    if duration and duration > 180:
        logger.warning("Video duration %ds exceeds 3-minute limit — yt-dlp match_filter may not have blocked it", duration)

    metadata = {
        "title": info.get("title", ""),
        "description": (info.get("description", "") or "")[:2000],
        "duration": duration,
        "uploader": info.get("uploader", ""),
        "upload_date": info.get("upload_date", ""),
        "view_count": info.get("view_count"),
        "like_count": info.get("like_count"),
        "tags": (info.get("tags") or [])[:20],
        "categories": info.get("categories", []),
        "thumbnail": cover.best_thumbnail(info),
        "webpage_url": info.get("webpage_url", url),
        "platform": platform,
    }
    return video_path, metadata


def _thumbnail_sync(url: str) -> str:
    opts = {
        "quiet": True, "no_warnings": True, "noplaylist": True, "skip_download": True,
        "extractor_args": {"youtube": {"player_client": ["tv_embedded", "android"]}},
    }
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(url, download=False) or {}
    return cover.best_thumbnail(info)


async def fetch_thumbnail(url: str) -> str:
    """The largest cover the platform lists for a link, without downloading the video; "" if it won't say."""
    loop = asyncio.get_event_loop()
    try:
        return await loop.run_in_executor(_executor, _thumbnail_sync, url)
    except Exception as e:
        logger.info("No cover from yt-dlp for %s: %s", url, type(e).__name__)
        return ""


async def download_from_url(url: str, output_dir: str) -> tuple[str, dict]:
    loop = asyncio.get_event_loop()
    return await loop.run_in_executor(_executor, _download_sync, url, output_dir)


def get_platform_from_url(url: str) -> str:
    return _detect_platform(url)

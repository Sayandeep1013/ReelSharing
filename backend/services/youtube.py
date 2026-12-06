"""
YouTube-specific metadata and caption retrieval.
If captions are unavailable, stop rather than trying to download the video.
"""
import re
import logging
import httpx
from youtube_transcript_api import (
    YouTubeTranscriptApi,
    IpBlocked,
    RequestBlocked,
    TranscriptsDisabled,
    NoTranscriptFound,
)

logger = logging.getLogger(__name__)


def extract_video_id(url: str) -> str | None:
    patterns = [
        r"(?:youtube\.com/watch\?v=|youtu\.be/|youtube\.com/shorts/)([a-zA-Z0-9_-]{11})",
        r"youtube\.com/embed/([a-zA-Z0-9_-]{11})",
    ]
    for pattern in patterns:
        match = re.search(pattern, url)
        if match:
            return match.group(1)
    return None


async def get_metadata(url: str, video_id: str) -> dict:
    """Basic metadata via YouTube oEmbed (no auth required)."""
    try:
        async with httpx.AsyncClient(timeout=10.0) as client:
            resp = await client.get(
                "https://www.youtube.com/oembed",
                params={"url": url, "format": "json"},
            )
            resp.raise_for_status()
            data = resp.json()
        logger.info("YouTube oEmbed: title=%r  author=%r", data.get("title"), data.get("author_name"))
        return {
            "title": data.get("title", ""),
            "description": "",
            "duration": None,
            "uploader": data.get("author_name", ""),
            "upload_date": "",
            "view_count": None,
            "like_count": None,
            "tags": [],
            "categories": [],
            "thumbnail": data.get("thumbnail_url", f"https://img.youtube.com/vi/{video_id}/hqdefault.jpg"),
            "webpage_url": url,
            "platform": "youtube",
        }
    except Exception as e:
        logger.warning("YouTube oEmbed failed for %s: %s — using fallback", video_id, e)
        return {
            "title": f"YouTube video {video_id}",
            "description": "",
            "duration": None,
            "uploader": "",
            "upload_date": "",
            "view_count": None,
            "like_count": None,
            "tags": [],
            "categories": [],
            "thumbnail": f"https://img.youtube.com/vi/{video_id}/hqdefault.jpg",
            "webpage_url": url,
            "platform": "youtube",
        }


class YouTubeCaptionsUnavailable(RuntimeError):
    """The note cannot be generated without evidence from the video."""


def get_transcript(video_id: str) -> list[dict]:
    """Read available English captions. Do not retry blocked requests."""
    if not video_id:
        raise YouTubeCaptionsUnavailable("The YouTube link could not be recognized.")
    logger.info("YouTube transcript API: fetching video_id=%s", video_id)
    try:
        entries = YouTubeTranscriptApi().fetch(video_id, languages=["en", "en-US", "en-GB"])
    except (IpBlocked, RequestBlocked) as exc:
        logger.warning("YouTube blocked caption retrieval for %s", video_id)
        raise YouTubeCaptionsUnavailable("YouTube blocked automated caption retrieval.") from exc
    except (TranscriptsDisabled, NoTranscriptFound) as exc:
        logger.info("No accessible English captions for %s", video_id)
        raise YouTubeCaptionsUnavailable("No accessible English captions on YouTube.") from exc
    except Exception as exc:
        logger.warning("YouTube caption retrieval failed for %s: %s", video_id, type(exc).__name__)
        raise YouTubeCaptionsUnavailable("YouTube captions could not be retrieved.") from exc

    segments = [
        {"start": entry.start, "end": entry.start + entry.duration, "text": entry.text.strip()}
        for entry in entries
        if entry.text and entry.text.strip()
    ]
    if not segments:
        raise YouTubeCaptionsUnavailable("YouTube returned no usable captions.")

    logger.info("YouTube transcript API: %d segments fetched", len(segments))
    return segments

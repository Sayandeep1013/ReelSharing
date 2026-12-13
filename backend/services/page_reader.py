"""
Fallback evidence when the video itself can't be fetched from the server
(Instagram rate-limits / login walls, YouTube bot checks, blocked captions).

Reads the public post page through Jina Reader (r.jina.ai) and keeps the
caption, author, date and cover image. Notes built this way are marked
evidence='page' so the UI can say exactly what the summary is based on.
"""
from __future__ import annotations

import asyncio
import ipaddress
import logging
import re
import socket
from urllib.parse import urljoin, urlparse

import httpx

from config import settings

logger = logging.getLogger(__name__)

READER_URL = "https://r.jina.ai/"
MIN_TEXT_CHARS = 40  # below this there is nothing honest to summarise
_IMAGE = re.compile(r"!\[([^\]]*)\]\((https?://[^)\s]+)\)")
_IG_TITLE = re.compile(r'^(?P<author>.+?) on Instagram: ?["“](?P<caption>.*)["”]\s*$', re.S)
_STATS_PREFIX = re.compile(r"^[\d.,KMB]+ likes?, [\d.,KMB]+ comments? - (?P<who>[^\s]+) on (?P<date>[^:]+): ?", re.I)


def _cover_from(data: dict) -> str:
    meta = data.get("metadata") if isinstance(data.get("metadata"), dict) else {}
    for key in ("og:image", "twitter:image", "og:image:secure_url"):
        value = meta.get(key)
        if isinstance(value, str) and value.startswith("http"):
            return value
    for alt, url in _IMAGE.findall(data.get("content") or ""):
        label = alt.lower()
        if "profile picture" in label or url.endswith(".gif") or ".gif?" in url:
            continue
        return url
    return ""


def cover_candidates(data: dict) -> list[str]:
    """
    Every picture of the post, best first: pictures in the page before og:image, because
    Instagram's og:image is a 640x640 crop of a tall reel. Profile pictures and tiny ones go.
    """
    out: list[str] = []
    for alt, link in _IMAGE.findall(data.get("content") or ""):
        if "profile picture" in alt.lower() or "s150x150" in link or ".gif" in link:
            continue
        out.append(link)
    meta = data.get("metadata") if isinstance(data.get("metadata"), dict) else {}
    for key in ("og:image", "twitter:image", "og:image:secure_url"):
        value = meta.get(key)
        if isinstance(value, str) and value.startswith("http"):
            out.append(value)
    return list(dict.fromkeys(out))


def parse_reader_payload(data: dict, url: str, platform: str) -> dict | None:
    """Jina Reader JSON 'data' → metadata dict compatible with the pipeline."""
    if not isinstance(data, dict):
        return None
    title = (data.get("title") or "").strip()
    description = (data.get("description") or "").strip()
    uploader, caption = "", ""

    match = _IG_TITLE.match(title)
    if match:
        uploader, caption = match["author"].strip(), match["caption"].strip()
    stats = _STATS_PREFIX.match(description)
    if stats:
        uploader = uploader or stats["who"]
        description = description[stats.end():].strip().strip('"“”')

    text = caption or description
    if platform not in ("instagram", "youtube", "tiktok"):
        # Reddit/other pages: the body text carries the post. Video-site pages are mostly
        # navigation and recommendations, so only their caption/description is used.
        body = re.sub(r"!\[[^\]]*\]\([^)]*\)", "", data.get("content") or "")
        body = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", body)
        body = re.sub(r"\n{3,}", "\n\n", body).strip()
        if len(text) < 200 and body:
            text = (text + "\n\n" + body).strip()
    text = text[:3500]

    if len(text) < MIN_TEXT_CHARS:
        return None  # a title alone is not enough evidence for a note

    clean_title = caption.split("\n")[0][:120] if caption else title[:200]
    return {
        "title": clean_title or title[:200] or "Saved post",
        "description": text,
        "duration": None,
        "uploader": uploader,
        "upload_date": "",
        "view_count": None,
        "like_count": None,
        "tags": [],
        "categories": [],
        "thumbnail": _cover_from(data),
        "covers": cover_candidates(data),
        "webpage_url": data.get("url") or url,
        "platform": platform,
        "evidence_source": "page",
    }


async def read_page(url: str, platform: str) -> dict | None:
    headers = {"Accept": "application/json", "X-Timeout": "30"}
    if settings.jina_api_key:
        headers["Authorization"] = f"Bearer {settings.jina_api_key}"
    try:
        async with httpx.AsyncClient(timeout=45.0) as client:
            resp = await client.get(READER_URL + url, headers=headers)
            resp.raise_for_status()
            payload = resp.json()
    except Exception as exc:  # network, HTTP or JSON problems all mean "no fallback"
        logger.warning("Page reader failed for %s: %s", url, type(exc).__name__)
        return None
    parsed = parse_reader_payload(payload.get("data") or {}, url, platform)
    logger.info("Page reader: %s → %s", url, "usable" if parsed else "too little text")
    return parsed


async def _is_public_http_url(url: str) -> bool:
    """
    The cover URL comes from whatever page the user shared, so never let it point
    the server at itself or its private network (SSRF).
    """
    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname or parsed.username or parsed.password:
        return False
    try:
        infos = await asyncio.to_thread(socket.getaddrinfo, parsed.hostname, parsed.port or 443, 0, socket.SOCK_STREAM)
    except OSError:
        return False
    addresses = {info[4][0] for info in infos}
    return bool(addresses) and all(ipaddress.ip_address(a.split("%")[0]).is_global for a in addresses)


async def download_image(url: str, path: str) -> bool:
    if not url:
        return False
    try:
        async with httpx.AsyncClient(timeout=20.0, follow_redirects=False) as client:
            for _ in range(4):  # follow redirects by hand, re-checking every hop
                if not await _is_public_http_url(url):
                    logger.warning("Cover image URL rejected (not a public http(s) host)")
                    return False
                resp = await client.get(url, headers={"User-Agent": "Mozilla/5.0"})
                if resp.is_redirect and resp.headers.get("location"):
                    url = urljoin(url, resp.headers["location"])
                    continue
                break
            else:
                return False
            resp.raise_for_status()
            if not resp.headers.get("content-type", "").startswith("image/") or len(resp.content) > 8_000_000:
                return False
            with open(path, "wb") as fh:
                fh.write(resp.content)
        return True
    except Exception as exc:
        logger.warning("Cover download failed: %s", type(exc).__name__)
        return False

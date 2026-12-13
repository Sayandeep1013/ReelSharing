"""
Muse Ember on OpenRouter for the text and frame steps while it is free (docs/openrouter-free.md).

Groq still transcribes every reel and stays the fallback: an OpenRouter error, an
unusable reply, a rate limit or the end of the free window sends the step back to
Groq, so a reel never fails because of this. Nothing here raises.
"""
import json
import logging
import re
import time
from datetime import datetime, timezone

import httpx

from config import settings
from services import ai_keys

logger = logging.getLogger(__name__)

URL = "https://openrouter.ai/api/v1/chat/completions"
# Ember always reasons and those tokens count against max_tokens, so each call gets this much on top.
REASONING_ROOM = 4000
TIMEOUT_S = 120.0

_paused_until = 0.0  # time.time() after which OpenRouter may be asked again


def _now() -> float:
    return time.time()


def active() -> bool:
    """On: a key is set, the free window is open, no recent limit, and a job chose its keys."""
    if not settings.openrouter_api_key or not settings.openrouter_model:
        return False
    if datetime.now(timezone.utc) >= settings.openrouter_until:
        return False
    if _now() < _paused_until:
        return False
    # Same rule as ai_keys.current(): never spend the app's quota outside a job.
    return ai_keys._current.get() is not None


def _pause(seconds: float, why: str):
    global _paused_until
    _paused_until = max(_paused_until, _now() + seconds)
    logger.warning("OpenRouter: using Groq for the next %.0f min (%s)", seconds / 60, why)


def _pause_for(response: httpx.Response):
    status = response.status_code
    if status == 429:
        # Free models: 20 a minute and a daily cap. X-RateLimit-Reset (ms) says when it lifts.
        reset = response.headers.get("X-RateLimit-Reset", "")
        wait = (int(reset) / 1000 - _now()) if reset.isdigit() else 60
        _pause(min(max(wait, 30), 24 * 3600), "rate limit")
    elif status in (401, 402, 403, 404):
        _pause(3600, f"HTTP {status}")  # bad key, no credit, or the free model is gone


_FENCE = re.compile(r"^\s*```(?:json)?\s*(.*?)\s*```\s*$", re.S)


def _json_object(text: str) -> dict | None:
    match = _FENCE.match(text)
    try:
        data = json.loads(match.group(1) if match else text)
    except ValueError:
        return None
    return data if isinstance(data, dict) else None


async def chat(messages: list, max_tokens: int, temperature: float | None = None,
               json_mode: bool = False, reasoning_effort: str | None = None) -> str | None:
    """The reply's text (a JSON object's text when json_mode), or None: then use Groq."""
    if not active():
        return None
    body = {"model": settings.openrouter_model, "messages": messages, "max_tokens": max_tokens + REASONING_ROOM}
    if temperature is not None:
        body["temperature"] = temperature
    if json_mode:
        body["response_format"] = {"type": "json_object"}
    if reasoning_effort:
        body["reasoning"] = {"effort": reasoning_effort}
    started = _now()
    try:
        async with httpx.AsyncClient(timeout=TIMEOUT_S) as client:
            response = await client.post(URL, json=body,
                                         headers={"Authorization": f"Bearer {settings.openrouter_api_key}"})
    except httpx.HTTPError as e:
        logger.warning("OpenRouter: no answer (%s); using Groq", e.__class__.__name__)
        return None
    if response.status_code != 200:
        _pause_for(response)
        logger.warning("OpenRouter: HTTP %s %s; using Groq", response.status_code, response.text[:200])
        return None
    try:
        data = response.json()
        choice = data["choices"][0]
        text = choice["message"]["content"] or ""
    except (ValueError, KeyError, IndexError, TypeError):
        logger.warning("OpenRouter: unexpected reply %s; using Groq", response.text[:200])
        return None
    if choice.get("finish_reason") == "length" or not text.strip():
        logger.warning("OpenRouter: empty or cut-off reply; using Groq")
        return None
    if json_mode:
        parsed = _json_object(text)
        if parsed is None:
            logger.warning("OpenRouter: reply wasn't a JSON object; using Groq")
            return None
        text = json.dumps(parsed)
    logger.info("OpenRouter: %s answered in %.1fs (%d chars)", settings.openrouter_model, _now() - started, len(text))
    return text

"""
Saving reels on the user's own keys with the models they picked (docs/model-picking.md).

The picks for a step are tried in order. One at its limit rests (ai_rests) and the next takes
over, so one provider's rate limit doesn't stop saving. Paid picks stay under the monthly
limit the user set for that provider, the same limit the chat uses (reserve/settle_ai_spend).
"""
import asyncio
import json
import logging
import math
import re
import time
from datetime import datetime, timedelta, timezone
from typing import Awaitable, Callable

import httpx

from database import supabase
from services import ai_keys

logger = logging.getLogger(__name__)

OPENAI_STYLE = {
    "groq": "https://api.groq.com/openai/v1/chat/completions",
    "gemini": "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
    "openrouter": "https://openrouter.ai/api/v1/chat/completions",
    "openai": "https://api.openai.com/v1/chat/completions",
    "mistral": "https://api.mistral.ai/v1/chat/completions",
}
ANTHROPIC = "https://api.anthropic.com/v1/messages"
NAMES = {"groq": "Groq", "gemini": "Gemini", "openrouter": "OpenRouter", "anthropic": "Claude",
         "openai": "OpenAI", "mistral": "Mistral"}
ALWAYS_PAID = {"anthropic", "openai", "mistral"}
JSON_MODE = {"groq", "gemini", "openai", "mistral"}  # take response_format; the rest are told in the prompt
REASONING_ROOM = 4000  # most models outside Groq think first, and that counts against the output limit
TIMEOUT_S = 120.0
IMAGE_TOKENS = 1600  # a guess per frame, on the high side, for keeping under spend limits

STEP = {"text": "summaries", "vision": "reading frames"}


class Trouble(Exception):
    """One pick couldn't do it. status 0: it answered, but not usably."""

    def __init__(self, status: int, message: str, retry_after: float | None = None):
        super().__init__(message)
        self.status, self.retry_after = status, retry_after


# ── Calling a model ───────────────────────────────────────────────────────

_FENCE = re.compile(r"^\s*```(?:json)?\s*(.*?)\s*```\s*$", re.S)


def json_text(text: str) -> str:
    """A JSON object's text from a reply that may wrap it in a code fence. Raises Trouble."""
    match = _FENCE.match(text or "")
    try:
        data = json.loads(match.group(1) if match else text)
    except (ValueError, TypeError):
        raise Trouble(0, "The reply wasn't JSON")
    if not isinstance(data, dict):
        raise Trouble(0, "The reply wasn't a JSON object")
    return json.dumps(data)


def _retry_after(response: httpx.Response) -> float | None:
    value = response.headers.get("retry-after", "")
    try:
        return float(value)
    except ValueError:
        reset = response.headers.get("x-ratelimit-reset", "")
        return max(0.0, int(reset) / 1000 - time.time()) if reset.isdigit() else None


def _anthropic_content(content):
    if isinstance(content, str):
        return content
    out = []
    for part in content:
        if part.get("type") == "image_url":
            url = part["image_url"]["url"]
            media, _, data = url.partition(";base64,")
            out.append({"type": "image", "source": {"type": "base64", "media_type": media.removeprefix("data:"), "data": data}})
        else:
            out.append({"type": "text", "text": part.get("text", "")})
    return out


async def call(provider: str, key: str, model: str, messages: list, max_tokens: int,
               temperature: float | None = None, json_mode: bool = False,
               reasoning_effort: str | None = None) -> tuple[str, int, int]:
    """(reply text, tokens in, tokens out). Raises Trouble."""
    room = 0 if provider == "groq" else REASONING_ROOM
    if provider == "anthropic":
        system = "\n\n".join(m["content"] for m in messages if m["role"] == "system")
        body = {"model": model, "max_tokens": max_tokens + room,
                "messages": [{"role": m["role"], "content": _anthropic_content(m["content"])}
                             for m in messages if m["role"] != "system"]}
        if system:
            body["system"] = system
        if temperature is not None:
            body["temperature"] = temperature
        url, headers = ANTHROPIC, {"x-api-key": key, "anthropic-version": "2023-06-01"}
    else:
        body = {"model": model, "messages": messages}
        # OpenAI's newer models take max_completion_tokens and only their default temperature.
        body["max_completion_tokens" if provider == "openai" else "max_tokens"] = max_tokens + room
        if temperature is not None and provider != "openai":
            body["temperature"] = temperature
        if json_mode and provider in JSON_MODE:
            body["response_format"] = {"type": "json_object"}
        if reasoning_effort and provider == "groq":
            body["reasoning_effort"] = reasoning_effort
        url, headers = OPENAI_STYLE[provider], {"Authorization": f"Bearer {key}"}
    try:
        async with httpx.AsyncClient(timeout=TIMEOUT_S) as client:
            response = await client.post(url, json=body, headers=headers)
    except httpx.HTTPError as e:
        raise Trouble(-1, f"No answer ({e.__class__.__name__})")
    if response.status_code != 200:
        raise Trouble(response.status_code, response.text[:300], _retry_after(response))
    try:
        data = response.json()
        if provider == "anthropic":
            text = "".join(b.get("text", "") for b in data.get("content", []) if b.get("type") == "text")
            cut = data.get("stop_reason") == "max_tokens"
            usage = data.get("usage") or {}
            tokens = (usage.get("input_tokens") or 0, usage.get("output_tokens") or 0)
        else:
            choice = data["choices"][0]
            text = choice["message"].get("content") or ""
            cut = choice.get("finish_reason") == "length"
            usage = data.get("usage") or {}
            tokens = (usage.get("prompt_tokens") or 0, usage.get("completion_tokens") or 0)
    except (ValueError, KeyError, IndexError, TypeError, AttributeError):
        raise Trouble(0, f"Unexpected reply: {response.text[:200]}")
    if cut or not text.strip():
        raise Trouble(0, "Empty or cut-off reply")
    return text, tokens[0], tokens[1]


# ── Picks, rests and spend ────────────────────────────────────────────────

def _settings(user_id: str) -> dict:
    rows = supabase.table("ai_settings").select("settings").eq("user_id", user_id).limit(1).execute().data
    return (rows[0].get("settings") if rows else None) or {}


def _rests(user_id: str) -> dict[str, float]:
    now = datetime.now(timezone.utc).isoformat()
    rows = supabase.table("ai_rests").select("route, until").eq("user_id", user_id).gt("until", now).execute().data or []
    return {r["route"]: datetime.fromisoformat(r["until"].replace("Z", "+00:00")).timestamp() for r in rows}


def _rest(user_id: str, route: str, seconds: float, reason: str):
    until = datetime.now(timezone.utc) + timedelta(seconds=min(max(seconds, 30), 24 * 3600))
    supabase.table("ai_rests").upsert({"user_id": user_id, "route": route, "until": until.isoformat(),
                                       "reason": reason}).execute()


def route_of(pick: dict) -> str:
    """Starts with the provider, so replacing that key wakes it (wake_ai_models)."""
    return f"{pick['provider']}:save:{pick['model']}"


def _key_for(keys: ai_keys.KeySet, provider: str, kind: str) -> tuple[str | None, str]:
    """(secret, the key's provider name for flagging)."""
    if provider == "groq":
        if kind == "vision" and keys.groq_vision != keys.groq:
            return keys.groq_vision, "groq_vision"
        return keys.groq, "groq"
    return keys.secrets.get(provider), provider


def estimate(price: dict, tokens_in: int, tokens_out: int) -> float:
    return math.ceil((tokens_in * price["in"] + tokens_out * price["out"])) / 1_000_000


def prompt_tokens(messages: list) -> int:
    """A rough count that errs high, like the chat's."""
    total = 0
    for m in messages:
        parts = [m["content"]] if isinstance(m["content"], str) else m["content"]
        for part in parts:
            if isinstance(part, str):
                total += len(part) // 3 + 1
            elif part.get("type") == "image_url":
                total += IMAGE_TOKENS
            else:
                total += len(part.get("text", "")) // 3 + 1
    return total


Attempt = Callable[[dict, str], Awaitable[tuple[object, int, int]]]


async def rotate(kind: str, attempt: Attempt, size: int, max_tokens: int, required: bool = True):
    """
    Run `attempt(pick, key)` on the user's picks for `kind` ("text" or "vision") until one works.
    Returns its result. Nothing picked, or every pick failed: raises when `required`, else None.
    """
    keys = ai_keys.current()
    user = keys.user_id
    settings = await asyncio.to_thread(_settings, user)
    picks = [p for p in ((settings.get("saving") or {}).get(kind) or [])
             if isinstance(p, dict) and p.get("provider") and p.get("model")]
    if not picks:
        if not required:
            logger.info("Saving: no model picked for %s; skipped", STEP[kind])
            return None
        raise ai_keys.KeyProblem(ai_keys.NEEDS_KEY, f"Pick a model for {STEP[kind]} in Settings → AI keys, then tap Retry.")
    limits = settings.get("limits") or {}
    rests = await asyncio.to_thread(_rests, user)
    limited, reasons = False, []

    for pick in picks:
        provider, model, price = pick["provider"], pick["model"], pick.get("price")
        name = f"{NAMES.get(provider, provider)} {pick.get('name') or model}"
        key, key_name = _key_for(keys, provider, kind)
        if not key:
            reasons.append(f"{name}: no working key")
            continue
        if provider in ALWAYS_PAID and not price:
            reasons.append(f"{name}: no price, so no spend limit")  # the server never stores such a pick
            continue
        if rests.get(route_of(pick), 0) > time.time():
            limited = True
            continue
        month, reserved = None, 0.0
        if price:
            limit = limits.get(provider)
            if not limit:
                reasons.append(f"{name}: no monthly limit set")
                continue
            reserved = estimate(price, size, max_tokens + REASONING_ROOM)
            month = await asyncio.to_thread(lambda: supabase.rpc("reserve_ai_spend", {
                "p_user_id": user, "p_provider": provider, "p_amount": reserved, "p_limit": limit}).execute().data)
            if not month:
                limited = True
                reasons.append(f"{name}: monthly limit reached")
                continue
        actual, used = 0.0, (0, 0)
        try:
            result, tokens_in, tokens_out = await attempt(pick, key)
            used = (tokens_in, tokens_out)
            actual = estimate(price, tokens_in, tokens_out) if price else 0.0
            logger.info("Saving: %s by %s (%d in, %d out)", STEP[kind], name, tokens_in, tokens_out)
            return result
        except Trouble as t:
            if price and t.status == 0:
                actual = reserved  # it answered, so it cost something
            logger.warning("Saving: %s failed for %s (HTTP %s): %s", STEP[kind], name, t.status, str(t)[:200])
            reasons.append(f"{name}: {'limit' if t.status in (402, 429) else 'failed'}")
            if t.status == 429:
                limited = True
                await asyncio.to_thread(_rest, user, route_of(pick), t.retry_after or 60, "limit")
            elif t.status == 402:
                limited = True
                await asyncio.to_thread(_rest, user, route_of(pick), 3600, "limit")
            elif t.status == 404:
                await asyncio.to_thread(_rest, user, route_of(pick), 3600, "model")
            elif t.status in (401, 403):
                ai_keys.flag_key(user, key_name, ai_keys.KEY_REJECTED, f"{NAMES.get(provider, provider)} rejected the key.")
        finally:
            if month:
                await asyncio.to_thread(lambda: supabase.rpc("settle_ai_spend", {
                    "p_user_id": user, "p_provider": provider, "p_month": month, "p_reserved": reserved,
                    "p_actual": actual, "p_tokens_in": used[0], "p_tokens_out": used[1]}).execute())

    logger.warning("Saving: no picked model could do %s: %s", STEP[kind], "; ".join(reasons))
    if not required:
        return None
    if limited:
        raise ai_keys.KeyProblem(ai_keys.KEY_LIMITED, f"Every model you picked for {STEP[kind]} is at its limit "
                                 "right now. Try again later, or add another in Settings → AI keys.")
    raise RuntimeError(f"No picked model could do {STEP[kind]}: " + "; ".join(reasons))


async def complete(messages: list, max_tokens: int, temperature: float | None = None,
                   json_mode: bool = False, reasoning_effort: str | None = None) -> str:
    """A text reply from the user's picks for summaries (a JSON object's text when json_mode)."""
    async def attempt(pick: dict, key: str):
        text, tokens_in, tokens_out = await call(pick["provider"], key, pick["model"], messages, max_tokens,
                                                 temperature, json_mode, reasoning_effort)
        return (json_text(text) if json_mode else text), tokens_in, tokens_out
    return await rotate("text", attempt, prompt_tokens(messages), max_tokens)

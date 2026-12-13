"""
Whose AI keys pay for a job (docs/byok.md).

A job (one note's pipeline, one search, one backfill) resolves a KeySet once and
runs inside `using(keys)`. The AI services read `current()` instead of fixed
environment keys, so the same code serves the user's own keys and the app's
free allowance. Keys never leave the backend: clients only ever see `last4`.
"""
import asyncio
import logging
from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass, field

import httpx
from groq import AsyncGroq, Groq

from config import settings
from database import supabase

logger = logging.getLogger(__name__)

PROVIDERS = {
    "groq": {
        "label": "Groq", "required": True,
        "purpose": "Listens to, looks at and summarises each save",
        "get_key_url": "https://console.groq.com/keys",
    },
    "groq_vision": {
        "label": "Groq (second key for images)", "required": False,
        "purpose": "Optional: a second Groq key so reading frames doesn't share your main key's limit",
        "get_key_url": "https://console.groq.com/keys",
    },
    "jina": {
        "label": "Jina", "required": False,
        "purpose": "Optional: search by meaning and \"related saves\"",
        "get_key_url": "https://jina.ai/api-dashboard/key-manager",
    },
    "tavily": {
        "label": "Tavily", "required": False,
        "purpose": "Optional: finds useful links for each save",
        "get_key_url": "https://app.tavily.com/home",
    },
    # The rest only answer questions in chat (supabase/functions/chat/models.ts has their models).
    "gemini": {
        "label": "Gemini", "required": False, "group": "chat", "paid": False,
        "purpose": "Chat, free. Google may use what you send on its free tier to improve its products",
        "get_key_url": "https://aistudio.google.com/apikey",
    },
    "openrouter": {
        "label": "OpenRouter", "required": False, "group": "chat", "paid": True,
        "purpose": "Chat: free models, and paid ones up to the monthly limit you set",
        "get_key_url": "https://openrouter.ai/settings/keys",
    },
    "anthropic": {
        "label": "Anthropic (Claude)", "required": False, "group": "chat", "paid": True,
        "purpose": "Chat, paid: used up to the monthly limit you set",
        "get_key_url": "https://platform.claude.com/settings/keys",
    },
    "openai": {
        "label": "OpenAI", "required": False, "group": "chat", "paid": True,
        "purpose": "Chat, paid: used up to the monthly limit you set",
        "get_key_url": "https://platform.openai.com/api-keys",
    },
    "mistral": {
        "label": "Mistral", "required": False, "group": "chat", "paid": True,
        "purpose": "Chat, paid: used up to the monthly limit you set",
        "get_key_url": "https://console.mistral.ai/api-keys",
    },
}

# Asking about the chat's model checks the key and that the key may use the model, and costs nothing.
_CHAT_CHECKS = {
    "gemini": ("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite", "x-goog-api-key"),
    "openrouter": ("https://openrouter.ai/api/v1/key", "Authorization"),
    "anthropic": ("https://api.anthropic.com/v1/models/claude-haiku-5-5", "x-api-key"),
    "openai": ("https://api.openai.com/v1/models/gpt-6-luna", "Authorization"),
    "mistral": ("https://api.mistral.ai/v1/models", "Authorization"),
}

NEEDS_KEY = "needs_ai_key"
KEY_REJECTED = "ai_key_rejected"
KEY_LIMITED = "ai_key_limited"


@dataclass(frozen=True)
class KeySet:
    source: str            # "own" | "free"
    groq: str
    groq_vision: str
    jina: str | None
    tavily: str | None
    user_id: str | None = None
    # The user's other working keys (provider -> secret), for the models they picked for saving.
    secrets: dict = field(default_factory=dict, compare=False, hash=False)


class KeyProblem(RuntimeError):
    """The job can't run on the keys it has. `code` goes to notes.error_code."""

    def __init__(self, code: str, message: str, provider: str | None = None):
        super().__init__(message)
        self.code, self.provider = code, provider


_current: ContextVar[KeySet | None] = ContextVar("ai_keys", default=None)


def platform_keys(user_id: str | None = None) -> KeySet:
    return KeySet("free", settings.groq_text_api_key, settings.groq_vision_api_key,
                  settings.jina_api_key, settings.tavily_api_key, user_id)


def current() -> KeySet:
    keys = _current.get()
    if keys is None:
        # Only reachable from code that forgot to resolve keys; never spend the
        # app's quota silently for a user.
        raise KeyProblem(NEEDS_KEY, "No AI keys were chosen for this job.")
    return keys


@contextmanager
def using(keys: KeySet):
    token = _current.set(keys)
    try:
        yield keys
    finally:
        _current.reset(token)


# ── Reading keys ──────────────────────────────────────────────────────────

def stored_keys(user_id: str) -> dict[str, dict]:
    """provider -> {secret, status} for the user's saved keys."""
    rows = supabase.rpc("get_user_ai_keys", {"p_user_id": user_id}).execute().data or []
    return {r["provider"]: r for r in rows if isinstance(r, dict) and r.get("secret")}


def own_keys(user_id: str, stored: dict | None = None) -> KeySet | None:
    """The user's own KeySet, or None without a usable Groq key."""
    stored = stored_keys(user_id) if stored is None else stored
    groq = stored.get("groq")
    if not groq or groq.get("status") == "invalid":
        return None

    def usable(name):
        row = stored.get(name)
        return row["secret"] if row and row.get("status") != "invalid" else None

    others = {p: r["secret"] for p, r in stored.items() if r.get("status") != "invalid"}
    return KeySet("own", groq["secret"], usable("groq_vision") or groq["secret"],
                  usable("jina"), usable("tavily"), user_id, others)


def free_reels_used(user_id: str) -> int:
    rows = supabase.table("user_ai_usage").select("free_reels_used").eq("user_id", user_id).limit(1).execute().data
    return int(rows[0]["free_reels_used"]) if rows else 0


def mode(user_id: str) -> dict:
    """What the next save will run on: {"mode": own|free|none, "free_left": n}."""
    left = max(0, settings.free_reels_per_user - free_reels_used(user_id))
    if own_keys(user_id):
        return {"mode": "own", "free_left": left}
    return {"mode": "free" if left else "none", "free_left": left}


def for_note(user_id: str, note_id: str) -> KeySet:
    """Keys for one note's pipeline: the user's own, else one free reel, else KeyProblem."""
    keys = own_keys(user_id)
    if keys:
        supabase.table("notes").update({"ai_keys": "own"}).eq("id", note_id).execute()
        return keys
    claimed = supabase.rpc("claim_free_reel", {
        "p_user_id": user_id, "p_note_id": note_id, "p_limit": settings.free_reels_per_user,
    }).execute().data
    if claimed is True:
        return platform_keys(user_id)
    raise KeyProblem(
        NEEDS_KEY,
        f"You've used your {settings.free_reels_per_user} free reels. Add your own free Groq key "
        "in Settings → AI keys, then tap Retry.",
    )


# ── Provider errors ───────────────────────────────────────────────────────

def _status_of(exc: Exception) -> int | None:
    for attr in ("status_code", "status"):
        value = getattr(exc, attr, None)
        if isinstance(value, int):
            return value
    response = getattr(exc, "response", None)
    value = getattr(response, "status_code", None)
    return value if isinstance(value, int) else None


def key_problem(exc: Exception, provider: str) -> KeyProblem | None:
    """Turn a provider's 401/403/429 into a KeyProblem (None for other errors)."""
    if isinstance(exc, KeyProblem):
        return exc
    status = _status_of(exc)
    keys = _current.get()
    own = keys is not None and keys.source == "own"
    label = PROVIDERS.get(provider, {}).get("label", provider)
    if status in (401, 403):
        if own:
            return KeyProblem(KEY_REJECTED, f"{label} rejected your key. Update it in Settings → AI keys, "
                                            "then tap Retry.", provider)
        logger.error("The app's %s key was rejected (HTTP %s)", provider, status)
        return KeyProblem(KEY_LIMITED, "The free AI is unavailable right now. Add your own free Groq key "
                                       "in Settings → AI keys, then tap Retry.", provider)
    if status in (402, 429, 432, 433):
        if own:
            return KeyProblem(KEY_LIMITED, f"Your {label} key hit its usage limit. Try again later, "
                                           "or add another key in Settings → AI keys.", provider)
        return KeyProblem(KEY_LIMITED, "The free AI is busy right now. Try again in a few minutes, "
                                       "or add your own free Groq key in Settings → AI keys.", provider)
    return None


def raise_if_key_problem(exc: Exception, provider: str):
    problem = key_problem(exc, provider)
    if problem:
        raise problem from exc


def raise_if_rejected(exc: Exception, provider: str):
    """For steps that can degrade (a frame without a description): stop only when the
    key itself is refused; a passing rate limit just leaves that piece empty."""
    if isinstance(exc, KeyProblem) or _status_of(exc) in (401, 403):
        raise_if_key_problem(exc, provider)


def flag_key(user_id: str | None, provider: str | None, code: str, message: str):
    """Remember that a user's own key stopped working, so Settings can say so."""
    if not user_id or not provider:
        return
    status = "invalid" if code == KEY_REJECTED else "limited"
    try:
        supabase.table("user_ai_keys").update({"status": status, "last_error": message[:300]}) \
            .eq("user_id", user_id).eq("provider", provider).execute()
    except Exception as e:
        logger.warning("Couldn't flag %s key for %s: %s", provider, user_id[:8], e)


# ── Clients (one per key, reused) ─────────────────────────────────────────

_clients: dict[tuple[str, str], object] = {}


def _client(kind: str, key: str):
    cached = _clients.get((kind, key))
    if cached is None:
        if len(_clients) > 256:
            _clients.clear()
        cached = AsyncGroq(api_key=key) if kind == "async" else Groq(api_key=key)
        _clients[(kind, key)] = cached
    return cached


def groq_text() -> AsyncGroq:
    return _client("async", current().groq)


def groq_audio() -> Groq:
    return _client("sync", current().groq)


def groq_vision() -> Groq:
    return _client("sync", current().groq_vision)


def vision_provider() -> str:
    """Which saved key reads frames: the optional second key, or the main one."""
    keys = current()
    return "groq_vision" if keys.groq_vision != keys.groq else "groq"


# ── Checking a key before it is saved ─────────────────────────────────────

class KeyCheckFailed(ValueError):
    def __init__(self, message: str, unreachable: bool = False):
        super().__init__(message)
        self.unreachable = unreachable


def clean_key(raw: str) -> str:
    key = (raw or "").strip().strip('"').strip("'")
    if not 16 <= len(key) <= 300 or any(c.isspace() for c in key):
        raise KeyCheckFailed("That doesn't look like an API key. Copy the whole key and paste it again.")
    return key


async def check_key(provider: str, key: str):
    """Ask the provider whether the key works. Raises KeyCheckFailed."""
    label = PROVIDERS[provider]["label"]
    try:
        async with httpx.AsyncClient(timeout=20.0) as client:
            if provider in ("groq", "groq_vision"):
                r = await client.get("https://api.groq.com/openai/v1/models",
                                     headers={"Authorization": f"Bearer {key}"})
            elif provider in _CHAT_CHECKS:
                url, header = _CHAT_CHECKS[provider]
                headers = {header: f"Bearer {key}" if header == "Authorization" else key}
                if provider == "anthropic":
                    headers["anthropic-version"] = "2023-06-01"
                r = await client.get(url, headers=headers)
            elif provider == "jina":
                r = await client.post("https://api.jina.ai/v1/embeddings",
                                      headers={"Authorization": f"Bearer {key}"},
                                      json={"model": "jina-embeddings-v3", "input": ["ok"], "dimensions": 32})
            else:
                r = await client.post("https://api.tavily.com/search",
                                      headers={"Authorization": f"Bearer {key}"},
                                      json={"api_key": key, "query": "ok", "max_results": 1})
    except httpx.HTTPError as e:
        logger.warning("Key check for %s couldn't reach the provider: %s", provider, e)
        raise KeyCheckFailed(f"Couldn't reach {label} to check the key. Try again in a minute.", unreachable=True)
    if provider in _CHAT_CHECKS and r.status_code == 403 and "scope" in r.text.lower():
        return  # a key limited to chatting can't look models up, but it works
    if r.status_code in (401, 403) or (r.status_code == 400 and "api key not valid" in r.text.lower()):
        raise KeyCheckFailed(f"{label} says this key isn't valid. Check you copied all of it.")
    if r.status_code in (402, 429, 432, 433):
        raise KeyCheckFailed(f"{label} accepted the key, but it has no quota left right now.")
    if r.status_code == 404 and provider in _CHAT_CHECKS:
        raise KeyCheckFailed(f"{label} accepted the key, but it can't use the model the chat needs. "
                             "Check the key's project or workspace.")
    if r.status_code >= 400:
        logger.warning("Key check for %s: HTTP %s %s", provider, r.status_code, r.text[:200])
        raise KeyCheckFailed(f"{label} couldn't check this key right now (HTTP {r.status_code}). Try again later.",
                             unreachable=r.status_code >= 500)


async def save_key(user_id: str, provider: str, raw: str):
    key = clean_key(raw)
    await check_key(provider, key)
    await asyncio.to_thread(lambda: supabase.rpc("set_user_ai_key", {
        "p_user_id": user_id, "p_provider": provider, "p_secret": key, "p_last4": key[-4:],
    }).execute())


def delete_key(user_id: str, provider: str):
    supabase.rpc("delete_user_ai_key", {"p_user_id": user_id, "p_provider": provider}).execute()


def overview(user_id: str) -> dict:
    """What Settings shows: never a key, only its last 4 characters and status."""
    rows = supabase.table("user_ai_keys").select("provider, last4, status, last_error, verified_at") \
        .eq("user_id", user_id).execute().data or []
    by_provider = {r["provider"]: r for r in rows}
    used = free_reels_used(user_id)
    limit = settings.free_reels_per_user
    groq = by_provider.get("groq")
    has_own = bool(groq and groq.get("status") != "invalid")
    left = max(0, limit - used)
    keys = []
    for provider, info in PROVIDERS.items():
        row = by_provider.get(provider) or {}
        keys.append({
            "provider": provider, "group": "saving", "paid": False, **info,
            "set": bool(row), "last4": row.get("last4"), "status": row.get("status"),
            "last_error": row.get("last_error"), "verified_at": row.get("verified_at"),
        })
    return {
        "mode": "own" if has_own else ("free" if left else "none"),
        "free_reels": {"used": min(used, limit), "limit": limit, "left": left},
        "keys": keys,
    }

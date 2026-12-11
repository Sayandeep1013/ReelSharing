# Bring your own AI key (BYOK)

## Why

Every save runs several AI calls: one Whisper transcription, one vision call per
key frame (up to 10), one or two text-model calls, one embedding batch and one
web search. Until now all of them ran on the owner's keys, which were read from
Render environment variables. Free tiers don't send a bill. They hit a daily
limit, and after that **every user's saves fail** until the limit resets. So one
heavy user could break the app for everyone.

## The rule

| Who | Whose keys pay for the AI |
|---|---|
| A user who saved their own Groq key | Their keys: Groq for speech, vision and text, and their Jina / Tavily keys if they added them |
| A new user without keys | The app's keys, for their first **5 reels** (`FREE_REELS_PER_USER`) |
| A user who used the 5 free reels and has no key | Nothing runs. The link is still saved, and the note waits with "Add your AI key" plus a Retry button |

The owner's account has the same keys that were on Render, stored under
their profile, so nothing changes for them.

Only a Groq key is required, and it is free at https://console.groq.com/keys.
Jina (search between saves, related saves) and Tavily (useful links) are
optional. Without them those features are skipped: search falls back to
matching words, and no links are added. The app's Jina and Tavily keys are
used only during the 5 free reels.

## Where keys live

```
public.user_ai_keys      one row per (user, provider): last 4 characters, status, secret_id
        │  secret_id
        ▼
vault.secrets            the key itself, encrypted at rest by Supabase Vault
```

* Keys are never returned to a browser or a phone. The API only reports
  `last4` and a status.
* Only `service_role` can read the key. The SQL functions
  `set_user_ai_key`, `get_user_ai_keys` and `delete_user_ai_key` are
  `SECURITY DEFINER`, and `EXECUTE` is revoked from `anon` and `authenticated`.
  Both tables have RLS turned on with no policies, so a client token reads nothing.
* The free allowance is counted in `public.user_ai_usage`, by
  `claim_free_reel(user, note, limit)` inside one transaction. A note
  remembers that it was free (`notes.ai_keys = 'free'`), so retrying it never
  uses up a second free reel.

## Key checks

A key is tested with the provider before it is stored:

* Groq: `GET /openai/v1/models`
* Jina: a 1-word embedding
* Tavily: a 1-result search, which costs 1 of its 1,000 monthly credits

When a provider rejects a stored key during processing (401/403), the key is
marked `invalid`, and the note fails with `error_code = 'ai_key_rejected'`.
When the provider's limit is reached (429, or Jina 402), the key is marked
`limited`, and the note fails with `ai_key_limited`. Clients show
"Update your key" or "Try again later", with Retry.

## API

All routes require the user's Supabase token: `Authorization: Bearer <jwt>`.

### `GET /account/ai`

```json
{
  "mode": "own | free | none",
  "free_reels": {"used": 2, "limit": 5, "left": 3},
  "keys": [
    {"provider": "groq", "label": "Groq", "required": true,
     "purpose": "Listens to, looks at and summarises each save",
     "get_key_url": "https://console.groq.com/keys",
     "set": true, "last4": "LL8a", "status": "ok | invalid | limited",
     "last_error": null, "verified_at": "2026-12-11T13:00:00Z"},
    {"provider": "groq_vision", "required": false, "...": "..."},
    {"provider": "jina", "required": false, "...": "..."},
    {"provider": "tavily", "required": false, "...": "..."}
  ]
}
```

`mode`:
* `own`: the user has a usable Groq key.
* `free`: no key, but free reels are left.
* `none`: the next save will wait for a key.

### `POST /account/ai/keys/{provider}` (PUT works too)

Body: `{"key": "gsk_..."}`. The key is checked and then stored. Returns the same
shape as `GET /account/ai`. Errors:
* `400`: the key is empty or malformed.
* `422`: the provider rejected the key. `detail` is a sentence to show the user.
* `502`: the provider couldn't be reached. Try again.

### `DELETE /account/ai/keys/{provider}`

Removes the key from the vault. Returns `GET /account/ai`.

### Changes to existing routes

* `POST /process/url` and `/process/upload` also return
  `"ai": {"mode": "own|free|none", "free_left": 3}`. With `none`, the link is
  still saved. The client can then say "Saved. Add your AI key to process it".
* Notes have two new fields: `error_code` (`needs_ai_key`, `ai_key_rejected`,
  `ai_key_limited` or null) and `ai_keys` (`own`, `free` or null).
* `GET /notes/search/semantic` falls back to word matching when the user has
  no Jina key. Its response has `"mode": "semantic" | "text"`.

## Code map

| File | Role |
|---|---|
| `supabase/migrations/20261211_byok.sql` | Tables, vault functions, allowance |
| `backend/services/ai_keys.py` | Resolves the keys for a job, gives each service its key, checks keys, sorts provider errors |
| `backend/routes/account.py` | The API above |
| `backend/services/{transcriber,vision,summarizer,embedder,researcher}.py` | Use `ai_keys.current()` instead of fixed environment keys |
| `frontend/src/app/settings/` | Website: the AI keys page |
| `android-share/.../KeysActivity.java` | Phone: the AI keys screen |

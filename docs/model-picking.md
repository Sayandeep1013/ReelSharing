# Picking models on your own keys

People pick which models their keys are used with: the app no longer chooses for them. The
app lists the models each key can reach, says what each can do and what it costs, and the
user picks. This covers the chat and saving reels.

- **A key does nothing until models are picked for it.** Keys saved before this existed keep
  the models they were using (migration `20261217_model_picks.sql`), shown as picked and changeable.
- **Saving rotates.** Summaries and frame reading try the user's picked models in order. A model
  at its limit rests and the next one takes over, so one provider's rate limit doesn't stop saving.
- Speech to text stays on Groq Whisper: saving on your own keys still needs a Groq key.
- Free reels on the app's keys are unchanged ([openrouter-free.md](openrouter-free.md)).

## Where picks live

`ai_settings.settings` (one JSON per user), next to the chat's order and limits:

```jsonc
{
  "models": {                       // chat: group id -> picks, first tried first (at most 3)
    "openrouter": [{ "model": "x-ai/grok-5", "name": "Grok 5", "price": { "in": 3, "out": 15 } }],
    "groq": [{ "model": "openai/gpt-oss-120b", "name": "GPT-OSS 120B" }]
  },
  "saving": {                       // saving reels, first tried first (at most 5 each)
    "text":   [{ "provider": "groq", "model": "openai/gpt-oss-120b", "name": "GPT-OSS 120B" }],
    "vision": [{ "provider": "openrouter", "model": "google/gemini-3.5-flash", "name": "Gemini 3.5 Flash", "price": { "in": 0.3, "out": 2.5 } }]
  }
}
```

Chat groups (from `supabase/functions/chat/models.ts`): `groq`, `gemini`, `openrouter_free`
(free models only), `anthropic`, `openai`, `openrouter` (paid models only), `mistral`.
Saving providers: `groq`, `gemini`, `openrouter`, `anthropic`, `openai`, `mistral`.
A Groq vision pick runs on the optional second Groq key when there is one.

`price` is dollars per million tokens, input and output. It is only ever written by the server,
from the provider's list: an app can't send one. Prices of paid models count against the same
monthly limit per provider as chat, and a paid model is skipped until its provider has a limit.

## The chat function (Supabase `chat`)

### `{"action": "models", "provider": "openrouter"}`

The models the user's key for that provider can use. Never returns the key.

```jsonc
{ "provider": "openrouter", "models": [
  { "id": "x-ai/grok-5", "name": "Grok 5", "free": false, "price": { "in": 3, "out": 15 },
    "context": 256000,
    "chat": true,     // can be picked for chat (it can call tools)
    "text": true,     // can be picked for saving: summaries (reads 32K+ tokens)
    "vision": false,  // can be picked for saving: reading frames (takes images)
    "why": null }     // set when it can't be picked at all, e.g. a paid model without a listed price
] }
```

Errors: 400 `bad` (unknown provider), 400 `no_key` (no key for that provider), 400 `key` (the
provider refused the key), 502 `failed` (the provider didn't answer). Lists come from each provider's own models endpoint.
Prices for OpenAI, Anthropic and Mistral models come from OpenRouter's public catalog, matched
by name. A paid model that isn't there has `price: null` and can't be picked. Groq and Gemini
count as free.

For a chat group, a model can be picked when `chat` is true, and also:
- `openrouter_free`: `free` is true;
- `openrouter`: `free` is false and `price` is set;
- `anthropic`, `openai`, `mistral`: `price` is set.

For saving: `text` (or `vision`) is true, and a paid provider's model has a `price`.

### `settings` / `settings_save`

`settings.models` and `settings.saving` as above. To change picks, send them in
`settings_save` with `model` (and `provider` for saving); name and price are filled in by the
server. Any part of the settings that isn't sent is kept as it was (an older app sends neither
`models` nor `saving`), and `saving.text` / `saving.vision` can be sent alone. Picks that fail the check are left out and
explained in the answer's `dropped` (a list of sentences).

Each entry in the answer's `models` (one per chat group, plus Sonnet) also has
`needs_pick: true` when nothing is picked, and `model`: the first pick's label or "Pick a model".

## Saving (backend)

`backend/services/save_models.py`. For a job on the user's own keys:

| Step | Uses |
|---|---|
| Speech to text | Groq Whisper on the Groq key |
| Summary, facts, shelves, memory hints | `saving.text`, in order |
| Reading frames | `saving.vision`, in order: all frames in one call, or one call per frame on Groq |

Per pick: skipped while resting (`ai_rests`, route `<provider>:save:<model>`), and a paid one
skipped without a monthly limit, or when the call would pass it (`reserve_ai_spend`).

| What went wrong | Then |
|---|---|
| 429 | rests until `Retry-After` (else a minute), next pick |
| 402 | rests an hour, next pick |
| 401/403 | the key is marked rejected, next pick |
| Model gone (404) | rests an hour, next pick |
| Server error, timeout, unusable reply | next pick |
| Every pick failed | the note fails with the reason, and Retry works |

No `saving.text` pick: the note fails with "Pick a model for summaries in Settings → AI keys".
No `saving.vision` pick: the reel is saved without reading its frames.

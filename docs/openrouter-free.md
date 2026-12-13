# Muse Ember on OpenRouter (free until Dec 15, 2026)

Meta's Muse Ember 1.1 is free on OpenRouter (`meta/muse-ember-1.1:free`) until
11:59 pm PT on Dec 15, 2026. While it is, the backend asks it first for the steps
that use Groq's text and vision models, so those Groq limits stop capping how many
reels can be saved.

| Step | While free | Otherwise |
|---|---|---|
| Speech to text | Groq Whisper | Groq Whisper (OpenRouter has no timestamped transcription) |
| Reading frames | **one** Ember call with all of a reel's frames | Groq vision, one call per frame |
| Summary, facts, shelves, hints | Ember | Groq text models |

So a reel costs about 3 OpenRouter requests (frames, summary, facts) instead of ~12 Groq ones.

## Turning it on and off

- On: set `OPENROUTER_API_KEY` on the Render service. Without it nothing changes.
- Off: remove the key, or it switches itself off at `OPENROUTER_UNTIL`
  (default `2026-12-16T07:59Z`). `OPENROUTER_MODEL` picks another model.
- It only runs for reels saved on the app's keys (free reels). Reels saved on a user's own
  keys use the models that user picked ([model-picking.md](model-picking.md)); Muse Ember is
  one of them on their own OpenRouter key while it's free.

## Limits and fallback

OpenRouter's free models allow 20 requests a minute, and 1,000 a day once the
account has bought at least $10 of credits (50 a day before that).

Any problem goes back to Groq for that step, and the reel carries on:
a timeout, an HTTP error, an empty, cut-off or non-JSON reply, or a frames reply
that doesn't cover every frame. A 429 pauses OpenRouter until its
`X-RateLimit-Reset`; a 401/402/403/404 (bad key, no credit, model gone) pauses it
for an hour. Code: `backend/services/openrouter.py`.

Free endpoints may log prompts: frames, transcripts and captions go to Meta /
Google Vertex through OpenRouter while this is on.

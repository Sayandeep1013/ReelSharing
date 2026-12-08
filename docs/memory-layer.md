# Memory layer

The goal: share a reel and keep scrolling. ReelSharing processes it, and the next
time you open the app it tells you **what you saved since your last visit**,
**what you meant to do with it**, and **what you've forgotten about**.

| Layer | What it stores | Where it comes from |
|---|---|---|
| 1. Content | summary, transcript, key points, structured details, embeddings | processing pipeline |
| 2. Intent | `notes.intent` (try / learn / buy / watch / visit / inspiration / reference / fun) and `notes.next_actions` (`[{id, text, done, source}]`) | LLM at save time; backfilled for older notes; users add their own |
| 3. State | `notes.user_state` (new → opened → done / archived), `open_count`, `last_opened_at`, `remind_at` | user actions (opening a note, ticking to-dos, reminders) |
| 4. Visit | `user_memory.last_seen_at`, `previous_visit_at` | `GET /memory/recap` |

Across notes, a note-level `summary` embedding (`note_embeddings.chunk_type = 'summary'`)
powers **related saves** (`GET /notes/{id}/related`, SQL `related_notes`).

## Recap rules (`backend/services/memory.py`)

- **Since your last visit**: notes created after `previous_visit_at`. Activity within
  30 minutes counts as the same visit, so refreshing doesn't reset the recap.
- **What to do**: open `next_actions` on notes that are done processing and not done/archived.
  Ticking the last open action marks the save `done`.
- **Reminders due**: `remind_at` in the past on active saves.
- **Rediscover**: processed saves older than 3 days that were never opened (oldest first, 3 max).
- **Interests**: categories saved in the last 14 days, top tags, open intents.
- The headline sentence is deterministic, with no LLM call on page load.

Opening `/memory/recap` also backfills up to 25 older notes per visit (intent, actions,
summary embedding) in the background.

## Evidence (`notes.evidence`)

`video` (audio and frames), `captions` (YouTube captions), or `page`. Instagram and
YouTube often block downloads from cloud servers. When that happens, the pipeline reads
the public post page (caption, author, cover image) through Jina Reader and marks the
note `page`. The UI then says the note was made from the caption and cover only. A
title alone is never enough to make a note.

## Database

Apply `supabase/migrations/20261208_security_and_memory_layer.sql` after
`supabase/schema.sql`. It is additive and idempotent. It also revokes public access to
`search_notes_semantic`, which previously let anyone holding the anon key read other
users' transcript chunks.

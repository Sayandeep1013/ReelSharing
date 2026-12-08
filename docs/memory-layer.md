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

## Deleting a save

`DELETE /notes/{id}` (owner only; it returns 404 for anyone else) deletes the `notes` row.
`ON DELETE CASCADE` then removes `note_tags`, `note_frames` and `note_embeddings`, so the
save leaves every layer: no to-dos, reminders, recap entries or related-save matches.
Recaps are computed from `notes` on each request, so there's nothing cached to clear. The
route also removes the frame images under `frames/{note_id}/` in Storage. Without that
step they would stay publicly reachable. A Storage error is logged and doesn't block the
delete. The web note page and the Android app (long-press in the list, or *Delete this
save*) both call this route after asking for confirmation.

## Clients

Android sends `POST` instead of `PATCH` (Java's `HttpURLConnection` can't send `PATCH`),
so `/notes/{id}/memory` accepts both. It loads the list with `GET /notes/?compact=true`,
which skips transcripts and frame analysis. It also calls `GET /memory/recap?visit=true`
only when the app opens, so the ↻ refresh and the 6-second polling don't move "your last visit".

## Evidence (`notes.evidence`)

`video` (audio and frames), `captions` (YouTube captions), or `page`. Instagram and
YouTube often block downloads from cloud servers. When that happens, the pipeline reads
the public post page (caption, author, cover image) through Jina Reader and marks the
note `page`. That fallback runs only on a platform block, such as a login wall, rate
limit, 403/429, or a download that returns no file. A video longer than 3 minutes is
refused outright, without the fallback. A video whose length the platform doesn't report
is downloaded, then measured. The UI then says the note was made from the caption and cover only. A
title alone is never enough to make a note.

## Database

Apply `supabase/migrations/20261208_security_and_memory_layer.sql` after
`supabase/schema.sql`. It is additive and idempotent. It also revokes public access to
`search_notes_semantic`, which previously let anyone holding the anon key read other
users' transcript chunks.

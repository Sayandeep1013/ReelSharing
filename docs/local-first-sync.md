# Local-first vault on the phone, with background sync

## How it worked until 0.5.0

```
open app ──► GET /memory/recap  ┐  both in parallel, then draw
         └─► GET /notes/?compact ┘  (0.4.4 drew a cached copy first)
tick a to-do ──► POST /notes/{id}/actions/{a} ──► wait ──► redraw (revert on error)
```

* **Reads:** 0.4.4 kept a JSON copy of the last answers (`VaultCache`) and
  showed it while refetching. That copy could only be replaced whole. The
  phone couldn't change it, search it, or merge it.
* **Writes** went straight to the server. Offline, or while Render was
  waking up (30–60 s), a tick or delete failed and was undone.
* **Every refresh downloaded the whole vault.** The list was polled every few
  seconds while a reel was processing.
* **The home recap** ("since your last visit…", what to do next) was built on
  the server. A tick only showed up there after a round trip.

## How it works now

```
             ┌──────────────── phone ────────────────┐
  UI ◄─────► │ VaultDb (SQLite)                      │
  reads and  │   notes   one row per save (JSON)     │
  writes     │   outbox  changes not yet uploaded    │
  locally    │   meta    sync cursor, visit memory   │
             └──────────────┬────────────────────────┘
                            │  SyncJob / app open / pull while processing
                ┌───────────┴───────────┐
          push  ▼                       ▼  pull
   POST /sync/ops (batched,      GET /sync/changes?cursor=…
   idempotent op ids)            (only what changed, plus deletions)
```

1. **The phone's database is what the UI reads.** Opening the app, opening
   a save, searching and the home recap are all local queries. They never
   wait for the network.
2. **Every change goes to the local database first.** Ticks, adding a to-do,
   done/archive, opening, delete and retry are applied to the local row at
   once. Each is also written as an *operation* to the `outbox`, in the same
   SQLite transaction, so nothing is lost if the app is killed.
3. **Push:** the outbox is uploaded in order, up to 50 operations per batch.
   Each operation has a UUID made on the phone, and the server records the IDs
   it has applied (`applied_ops`). A batch that is sent again after a timeout
   is never applied twice.
4. **Pull:** `GET /sync/changes` returns only the saves whose `updated_at`
   moved past the cursor, plus the IDs of saves deleted since then
   (`deleted_notes` tombstones). Pages are keyset-ordered on
   `(updated_at, id)`. The saved cursor overlaps 2 minutes into the past, so
   a transaction that committed late can't be skipped. Pulling a row twice
   does no harm.
5. **Conflicts:** operations describe intent ("to-do X is done", "add a to-do
   with this ID"), not whole rows. The server applies each one to its current
   row, so changes from the phone and the website merge. When the pull brings
   a server row for a save that still has operations waiting in the outbox,
   the phone applies those operations again on top (a *rebase*). The
   screen keeps showing what the user did until the server confirms it.
6. **Failures:**
   * The server says an operation can't apply, because the save was deleted
     elsewhere (`gone`) or the request was invalid (`rejected`). The operation
     is dropped. The push answer carries the server's row of every save the
     batch touched, and the phone stores it, so a change that didn't happen
     (a link to a collection the server refused, say) is undone at once. A
     delta pull alone wouldn't do it: the save didn't change on the server.
   * Network or 5xx errors keep the operation queued. `SyncJob` (JobScheduler,
     needs network) tries again when a connection is back.
   * An operation that fails the same way every time must not block the
     outbox. The server answers 503 only while the database is unreachable.
     An operation that throws while the database answers gets one more try
     and is then `rejected` ("This change couldn't be saved.").
   * A batch the server refuses as a whole (a 4xx other than 401, 403, 408,
     429) is dropped, and the phone forgets its cursor, so the next pull
     downloads everything and undoes those changes on screen.
7. **Visit memory** ("since your last visit") follows the server's rule: a
   gap of 30 minutes or more starts a new visit. It's kept on the phone, so
   it works offline. Calling `/sync/changes?visit=true` moves the server's
   copy forward too, which keeps the website in step.
8. **Signing out or changing account wipes the database,** so one person's
   saves never show for another.

## Server contract

### `GET /sync/changes?cursor=<opaque>&limit=200&visit=false`

```json
{
  "notes":   [ { ...a note row, the fields listed below... } ],
  "deleted": ["note-id", "..."],
  "cursor":  "opaque string to send next time",
  "more":    false,
  "memory":  {"previous_visit_at": "…", "last_seen_at": "…"},
  "collections": [ {"id", "name", "emoji", "description", "source", "created_at", "updated_at", "count"} ]
}
```

* With no `cursor`, the response starts from the beginning: the first sync
  returns every save. While `more` is true, the client sends the returned
  `cursor` again. When `more` is false, it saves that `cursor` for next time.
* `deleted` holds the IDs deleted at or after the cursor (all of them, on the
  first page of a sync).
* Note fields: `id, title, platform, original_url, thumbnail_url,
  duration_seconds, status, status_message, error_message, error_code,
  category, summary, key_points, important_moments, visible_text,
  review_questions, resources, intent, next_actions, user_state, open_count,
  last_opened_at, remind_at, evidence, metadata, ai_keys, created_at,
  updated_at, note_tags(tag, source), note_frames(frame_index,
  timestamp_seconds, public_url, description),
  note_collections(collection_id), note_topics(topics(name))`. The transcript isn't
  included because of its size. The website still shows it.
* `collections` is the user's whole list, the same as `GET /collections`, on
  every page; the phone replaces its copy with it (docs/collections.md).
  Adding a save to a collection or taking it out moves the save's
  `updated_at`; a rename doesn't touch saves.
* `visit=true` also starts the one-time background pass that files saves
  without a collection (own keys only).

### `POST /sync/ops`

```json
{"ops": [{"id": "uuid made on the phone", "type": "action_done",
          "note_id": "…", "args": {"action_id": "…", "done": true},
          "at": "2026-12-11T10:00:00Z"}]}
```

| type | args | server effect |
|---|---|---|
| `opened` | – | the same as `POST /notes/{id}/opened` |
| `state` | `{user_state}` | the same as `/memory` with `user_state` |
| `remind` | `{remind_at}`, a time or null | the same as `/memory` with `remind_at` |
| `action_done` | `{action_id, done}` | the same as `PATCH /actions/{a}`, including auto done/reopen |
| `action_add` | `{action_id, text}` | the same as `POST /actions`, keeping the phone's `action_id` |
| `action_delete` | `{action_id}` | the same as `DELETE /actions/{a}` |
| `delete` | – | the same as `DELETE /notes/{id}` |
| `retry` | – | the same as `POST /notes/{id}/retry` |
| `collection_add` | `{collection_id, name?}` | adds the save by id; an unknown id with a name is found or made by name (with that id when free) |
| `collection_remove` | `{collection_id}` | takes the save out of the collection |
| `collection_create` | `{collection_id, name, emoji?, description?}` | makes it with the phone's id; a same-named one already there is `applied` and nothing more is made |
| `collection_rename` | `{collection_id, name}` | a clash with another collection's name is `rejected` |
| `collection_delete` | `{collection_id}` | the saves in it stay |

The last three ignore `note_id` (send `""`). An unknown collection is `gone`.

Response:

```json
{"results": [{"id": "…", "outcome": "applied|duplicate|gone|rejected", "detail": "…",
              "collection_id": "…"}],
 "notes":   [ {...the current server row of every save an operation touched...} ]}
```

Up to 50 operations per request. They are applied in order. One operation
failing doesn't stop the ones after it.

### Collection ids the server replaced

A collection made offline may end up under another id on the server: the
server merged it into a same-named one ("Goa trip" made on the phone, "goa
trips" made on the website meanwhile), or the phone's id was already taken.
So:

* Every collection op that reached a collection answers with
  `collection_id`, that collection's id on the server. A create or add that
  is sent again (`duplicate`) still gets it, worked out from its id or name.
* Within one batch the server remembers phone id → server id and points the
  later ops of the batch (add, remove, rename) at the server's collection. A
  `collection_delete` of the phone's id is `gone` instead ("It was merged
  into a same-named collection on the server, which stays."): the phone
  deleted the collection it had just made, not the existing one.
* The phone, on a `collection_id` that isn't the id it sent, moves to the
  server's id in one transaction: waiting ops are rewritten (a waiting delete
  of the phone's id is dropped, as above), the list entry is renamed to or
  merged with the server's, the saves' links are moved, and the old id is
  kept as an alias, so a screen still holding it finds the collection.
* An op that still holds the phone's id in a later batch (a phone without
  this, or after a lost alias) finds nothing and is `gone`; it is never
  applied to another collection.
* Older phones ignore `collection_id`; older servers don't send it, and the
  phone then changes nothing.

## A share shows before the server answers (0.10.1)

The share popup writes a row with a phone id (`local-<hash of the video key>`, status
`pending`) into `notes` and posts a silent "Got it" notification, then closes. The row never
goes into the outbox: the server doesn't know the id.

- `ShareLinks.key()` turns every way of writing a video's link into one key
  (`instagram:<shortcode>`, `youtube:<id>`, else host + path). The popup looks the key up
  first: a save that is done or on its way is not sent again ("Already in your vault");
  a server save that failed is retried.
- `SaveJob` gets the server's `note_id` and `Vault.adoptShared()` turns the row into that save,
  remembering `alias:<local id>` so a screen opened on the phone id finds it.
- If the answer got lost, the row is marked `failed` ("Not sent yet"); when a pull brings a
  server row with the same key, it replaces the phone's row.
- Delete and Retry on a phone row are done on the phone (cancel or requeue the job). A row
  deleted while its request was already out gets its server save deleted when the answer comes.
- `LinkPreview` runs in `SaveJob` next to the request: YouTube/TikTok oEmbed, else Jina Reader
  (keyless, from the phone). Its caption, author and picture go into the notification and, as
  `meta preview:<video key>`, fill the row's title and cover while the server has none.
- `SaveNotices` keeps one notification per share (id = `SaveJob.idFor(url)`), moved on after
  every sync from the server's `status`/`status_message` to "Ready" with the cover. Steps use the
  silent `saving` channel; "Ready" uses `ready` when that switch is on. `SyncJob` follows every
  30 s for the first 10 minutes, then every minute.

## Code map

| File | Role |
|---|---|
| `supabase/migrations/20261212_sync.sql` | `deleted_notes` tombstones, touching a note when its tags or frames change, `applied_ops`, sync index |
| `backend/routes/sync.py` | The two endpoints |
| `backend/routes/notes.py` | Each per-note change is a plain function, called by both the REST routes and `/sync/ops` |
| `android-share/.../VaultDb.java` | SQLite schema, notes, outbox and meta |
| `android-share/.../Vault.java` | Reads, local changes, rebase, push and pull |
| `android-share/.../CollectionRules.java` | Collection names (the server's rules, ported), list and link changes, following a replaced id; no Android, unit-tested on the JVM (`app/src/test/.../CollectionRulesTest.java`) |
| `android-share/.../Recap.java` | The home recap, built on the phone (a port of `services/memory.build_recap`) |
| `android-share/.../SyncJob.java` | Uploads waiting changes when a network is available |

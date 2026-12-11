# Living Collections (PR 3, Android 0.7.0)

Your vault organizes itself. Each save lands in one or two collections that the AI names
from what you actually save, such as "Goa trip", "Weeknight dinners" or "Blender tricks".
Nothing is premade. Each save shows its details in a layout that fits it: a recipe, a
place to visit, a product, ideas to explore. Related saves sit next to each other. A
command box lets you reorganize in plain words ("make a collection for my Goa trip",
"move the pasta reels to Weeknight dinners"). It all syncs to the phone, so it opens
instantly and works offline.

## Goals (definition of done)

1. **AI-made collections.** While a reel is processed, the summary step also picks 1–2
   collections. It reuses one of the user's existing collections when it fits, otherwise
   it names a new, specific one. There are no near-duplicates: "Recipe", "Recipes" and
   "recipes " are the same collection.
2. **Existing saves get organized too.** Done saves without a collection are grouped in
   one background pass on the user's own key, at most once per user per process.
3. **Command box** (`POST /collections/command`) on the phone and the website:
   create, rename, delete, add and remove in plain words. The AI proposes operations, the
   server checks and applies them, and it replies with what changed.
4. **Manual control:** add or remove a save to or from a collection, rename and delete
   collections. Works offline on the phone through the sync outbox.
5. **Layouts that fit the save.** New detail kinds `travel` (places, tips, best time,
   costs), `product` (products, where to buy, prices, alternatives) and `ideas` (ideas,
   facts, explore next), added to recipe, massage, gaming, tutorial and general. The
   phone draws every kind as blocks (lists, numbered steps, places with an "Open in
   Maps" link). The website renders the new kinds.
6. **Related saves** on the phone, computed on the phone from shared collections, tags
   and category, so they work offline and without a Jina key.
7. **Everything syncs:** collections come down in every `/sync/changes` response, and
   note rows carry their collection ids. A collection change touches its notes, so delta
   sync picks it up.
8. **Reliability:** when the summary step gets a `json_validate_failed`, a cut-off or
   unparseable reply, it retries once before failing (seen in the 0.6.0 phone test).
9. **Tests:** name matching, assignment, command validation and application, sync of
   collections and collection ops, and the summary retry. All of them run in CI.
10. **Ship:** migration dry-run then apply, CI green, merge, Render deploy, Android 0.7.0
    rc tested on the phone, then the release.

## Data (`supabase/migrations/20261213_collections.sql`)

```
collections(
  id uuid PK default gen_random_uuid(),
  user_id uuid NOT NULL → auth.users ON DELETE CASCADE,
  name text NOT NULL CHECK (char_length(btrim(name)) BETWEEN 1 AND 40),
  emoji text NULL CHECK (emoji IS NULL OR char_length(emoji) <= 8),
  description text NULL CHECK (description IS NULL OR char_length(description) <= 200),
  source text NOT NULL DEFAULT 'ai' CHECK (source IN ('ai','user')),
  created_at, updated_at timestamptz NOT NULL DEFAULT now()
)
UNIQUE INDEX (user_id, lower(btrim(name)))
note_collections(
  note_id uuid → notes ON DELETE CASCADE,
  collection_id uuid → collections ON DELETE CASCADE,
  added_by text NOT NULL DEFAULT 'ai' CHECK (added_by IN ('ai','user')),
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (note_id, collection_id)
)
```
- RLS is on with no policies (the service role only), as with the other tables.
- `updated_at` trigger on `collections`.
- `note_collections` INSERT and DELETE run `public.touch_parent_note()` (from
  20261212_sync), so the note's `updated_at` moves and delta sync sends it. A collection
  delete cascades to `note_collections`, which touches every note in it.
- Renaming a collection does not touch notes. Clients read names from the collections
  list.
- Limit: 80 collections per user. Past that, the AI may only reuse existing ones.

## Names

`normalize_name(s)`:
- drops control characters and lone surrogates (Postgres or the JSON encoder would refuse
  them, and a sync op that failed that way would be sent again forever),
- trims and collapses whitespace (any Unicode space),
- strips surrounding quotes and `#`,
- capitalizes the first letter only when the name is all lower case,
- caps the length at 40.

`same_name(a, b)`:
- compares case-folded names with trailing "s"/"es" removed, so "Recipe" and "Recipes"
  match;
- or treats a `difflib` ratio of 0.88 or more as a match.

Every place that creates a collection (pipeline, backfill, command, manual) goes
through `find_or_create(user_id, name, source)`.

The phone applies the same rules (`CollectionRules.cleanName`, `sameName` with a port of
difflib's ratio, `find`), so it reuses a collection exactly when the server would merge into
it, and refuses a rename the server would refuse. The two test suites check the same cases
(`tests/test_collections.py`, `app/src/test/.../CollectionRulesTest.java`); change both
together. On the phone a blank name (once cleaned) makes nothing, and past 80 collections
`createCollection` returns null instead of queueing a create the server would refuse.

## Pipeline

- The summary prompt gains `"collections": ["1-2 short names (1-3 words)"]` with a rule:
  "The user already has these collections: <names, up to 60, comma-separated>. Reuse one
  when it fits. Otherwise make a new, specific name (not just the category)."
- After the note is saved, `assign(user_id, note_id, names, added_by='ai')` runs. It is
  idempotent: a retry doesn't duplicate rows.
- Summary retry: one more attempt on `json_validate_failed`, a JSON decode error or an
  empty content.

## API

Every route needs `Authorization: Bearer <supabase jwt>`, the same as `routes/notes.py`.

- `GET /collections` → `{"collections": [{id, name, emoji, description, source, created_at, updated_at, count}]}`
  (count = notes in it), ordered by count desc, then name.
- `POST /collections` `{name, emoji?, description?}` → the collection. 409 if a
  same-named one exists, with the existing one in `detail.collection`.
- `POST|PATCH /collections/{id}` `{name?, emoji?, description?}` → the collection.
  409 on a name clash.
- `DELETE /collections/{id}` → `{"deleted": true}`. The saves themselves stay.
- `POST /notes/{note_id}/collections` `{collection_id}` or `{name}` (creates the
  collection if needed) → `{"collection_ids": [...]}`.
- `DELETE /notes/{note_id}/collections/{collection_id}` → `{"collection_ids": [...]}`.
- `POST /collections/command` `{text}` (1–300 chars) →
  `{"reply": str, "changes": [...], "skipped": [str], "collections": [...]}`.
  Each change is one of:
  - `{op:"create", collection}`
  - `{op:"rename", collection, to}`
  - `{op:"delete", collection}`
  - `{op:"add"|"remove", collection, count}`

  Errors:
  - 402 `{"detail": {"code": "needs_ai_key"|"ai_key_rejected"|"ai_key_limited", "message"}}`
  - 409 `{"detail": {"message", "collection"?}}`
  - It needs the user's own Groq key (402 `{"code":"needs_ai_key"}` otherwise, as
    content-details does).
  - The LLM sees the user's collections (name, count) and up to 200 recent saves as
    `n<index> | title | category | tags`.
  - It returns `{"reply", "operations": [...]}`. The operations are:
    - `{"op":"create","name","emoji"?,"description"?}`
    - `{"op":"rename","collection","name"}`
    - `{"op":"delete","collection"}`
    - `{"op":"add","collection","notes":["n3",…]}`
    - `{"op":"remove","collection","notes":[…]}`
  - Collections are referenced by name through `same_name`. Unknown references are
    skipped and listed in the reply.
  - At most 40 operations. `add` creates the collection when missing.
- `POST /collections/organize` runs the backfill for the caller now, in the background,
  and returns `{"queued": n}`. The backfill also starts by itself from
  `GET /sync/changes?visit=true` and `GET /memory/recap?visit=true` when done saves lack
  a collection and the user has own keys.

Notes in `GET /notes`, `GET /notes/{id}` and the sync rows include
`note_collections(collection_id)`.

## Sync additions (docs/local-first-sync.md)

- `GET /sync/changes`: the response gains `"collections": [...]`, the user's full list,
  in the same shape as `GET /collections`, on every page. The phone replaces its list
  with it.
- `SYNC_COLUMNS` gains `note_collections(collection_id)`.
- New op types for `POST /sync/ops`. `note_id` is the save for the first two, and
  ignored (send "") for the last three:
  - `collection_add` args `{collection_id, name}`: adds by id. If the id is unknown and a
    name is given, it uses find-or-create by name with that id when free. That lets the
    phone make a collection offline and add to it in one go.
  - `collection_remove` args `{collection_id}`.
  - `collection_create` args `{collection_id, name, emoji?}`: the id comes from the
    phone. Same name as an existing collection → `applied`, and nothing more is created.
  - `collection_rename` args `{collection_id, name}`.
  - `collection_delete` args `{collection_id}`.

  An unknown collection is `gone` and invalid args are `rejected`, the same as for notes.
- Each collection op's result carries `collection_id`, the collection's id on the server.
  When it isn't the phone's id (merged into a same-named collection, or the id was taken),
  the phone moves its waiting ops, list and links to it, and later ops in the same batch
  are pointed at it by the server. A delete of the phone's id is not applied to the
  collection it was merged into. Details: docs/local-first-sync.md, "Collection ids the
  server replaced".

## When the phone and the server disagree

| Case | What happens |
|---|---|
| Phone makes "Goa trip" offline; the website made "goa trips" | The create is `applied` with the website's `collection_id`; adds, removes and renames follow it; the phone moves to that id |
| Phone's new id is taken (another user's collection) | A new id is made and returned; the phone moves to it |
| Add to a collection deleted elsewhere | The add has the name, so the collection comes back (same id, only this save): the add wins |
| Rename or remove on a collection deleted elsewhere; delete of one already deleted | `gone`; the next pull shows the server's list |
| Rename to a name that now clashes | `rejected`; the next pull shows the server's name |
| Create past 80 collections, or a blank name | `rejected`; the add that followed is rejected too and the push answer's row takes the link off the save |
| Two devices make the same name at once | The unique index stops the second insert; it re-reads and joins the first collection (`applied`, that `collection_id`) |
| Rename racing another same-named collection | The unique index is caught and the clash is `rejected`, never a 503 |
| Pipeline or backfill files a save while the phone deletes the collection | The link fails its foreign key; `assign` skips that collection and doesn't make it again in that pass |
| A pull page between a local change and its push | Waiting collection ops are applied on top of every page's list and every pulled row |
| A rename (from anywhere) | The saves in that collection get new search words on the phone, though their rows didn't change |
| Save deleted while a collection op for it waits | The op is `gone`; the tombstone removes the save and its waiting ops |

Known limit: a reel being processed while its collection is deleted or renamed can make a
collection with the old name, because the AI picked from the list it was shown. Both sides
then agree on it.

## Detail kinds

`content_details.SCHEMAS` gains:

```
"travel":  ("places", "tips", "best_time", "costs"),
"product": ("products", "where_to_buy", "prices", "alternatives"),
"ideas":   ("ideas", "facts", "explore_next"),
```

and `CATEGORY_BY_KIND["travel"] = "Travel"`. A `places` item's text is
"Name — area — why it's worth it", and the phone links it to Maps by the name and area.

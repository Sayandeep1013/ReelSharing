# Ask your saves: the AI chat

Step 2 of the memory layer ([step 1: facts and topics](reel-facts.md)). One person asks about
their own saves, in English, Hindi or Hinglish. The chat looks things up, answers with the saves
it used, and can add to-dos, set reminders and file saves.

```
phone ── question + changes not uploaded yet ──► Supabase function `chat`
                                                   │ who you are comes from the login
                                                   │ the model picks tools ─► tools read the database
                                                   │ the model writes the answer
phone ◄── live text, then saves, actions ──────────┘
  └─ carries actions out in its own database, with Undo ─► uploads them when Render is awake
```

It runs on Supabase Edge Functions, so it never waits for the Render server to wake up. Language
models run in the cloud on the user's own keys. Nothing runs on the phone except plain word search,
which is what a question falls back to when no model can answer.

## The function

`supabase/functions/chat/`

| File | What it does |
|---|---|
| `models.ts` | Providers, `@names`, and the built-in models keys saved before picking keep |
| `settings.ts` | The user's order, switches, monthly limits, model per purpose and picked models |
| `catalog.ts`, `picks.ts` | The models on a key, and checking picks ([model-picking.md](model-picking.md)) |
| `router.ts` | Picks a model, switches when one fails, keeps spending under the limit |
| `openai.ts`, `anthropic.ts` | The two ways of talking to a model |
| `specs.ts`, `tools.ts` | What the model can call, and what each call does |
| `search.ts` | Word search and search by meaning, merged |
| `agent.ts` | The instructions, at most 5 model calls, and the numbered sources |
| `handler.ts`, `index.ts` | Requests from the app, login check |
| `store.ts` | Every database query, always for one user |

### Requests

`POST {SUPABASE_URL}/functions/v1/chat` with the user's token and `{"action": …}`:

| action | fields | answer |
|---|---|---|
| `ask` | `id`, `chat_id` (UUIDs made on the phone), `text`, `note_id?`, `choice?`, `pending`, `zone` | an event stream |
| `sync` | `since` (cursor or null), `ops` (rename, pin, delete) | chats and messages after the cursor, a new `cursor`, `more` |
| `chats`, `messages` | `id` for messages | the list |
| `delete_chat`, `clear_chats` | `id` | `{ok}` |
| `memory`, `memory_save`, `memory_delete`, `memory_clear` | `id?`, `text` | the facts about the user |
| `settings`, `settings_save` | `settings` | settings, money spent this month, and each model's state |
| `prepare` | – | `{left}`: makes meaning-search numbers for 4 saves; call until 0 |

`ask` streams `data: {json}` lines: `status`, `text` (a piece of the answer), `reset` (what was
shown wasn't the answer), then `done` with the stored message, or `error` with a `code`:
`no_key`, `resting` (every key is at a limit, see `retry_at`) or `failed`.

**Asking twice is safe.** The question's ID is its identity. If the line drops, the phone sends the
same ID again and gets the stored answer, or 409 `busy` while it is still being written. A
question that got no answer is taken back, so trying again works.

### Chats on every device

The account holds every chat; the phone and the website each keep a full copy and read changes with
`sync`. Each chat row and message records the transaction that last wrote it (`xid`). A device asks
for rows after the last `(xid, id)` it has, and only below the oldest transaction still running, so a
row written by a slower transaction is never skipped (`chat_changes`, migration `20261216_chat_sync.sql`).
Rows may come twice; devices merge by id. Pages hold 200 rows; `more` says there are others.

- `ops` are what the device changed while offline: `{id, type: "rename" | "pin" | "delete", chat_id,
  title?, pinned?}`. Each is safe to send twice. They are applied before the changes are read.
- Deleting empties the chat and keeps an empty row with `deleted: true`, so other devices drop it too.
  Asking in a deleted chat (from a device that was offline) brings it back.
- The website calls the function from the browser: `cors.ts` allows its address, its Vercel
  previews and `localhost`.

### Follow-ups

Every question carries, besides the last 4 messages (10 for large models) in full:
- the older messages as a short list, each question with the start of its answer and the saves it
  was about (`earlierTurns`, at most 900 characters, newest kept). Quoted, not written by a model,
  so nothing is made up and a reel's words can't slip in as a summary;
- the saves the last answer was about, and up to 4 saves talked about before that, with their
  short names, so "it", "the other one" and "those two" can be resolved;
- `find_in_chats`, a tool that searches earlier chats ("what did you tell me last week about…").

Each answer has up to 3 suggested next questions in `data.next`, made by rules from what the
answer was about (one save, several, none, what was done), in Hindi when the question was.

### Finding the answer

- Each question starts with the likely matches from both searches, the user's topics and
  collections, the facts about them, and the saves the last answer was about.
- `read_save` gives one save in full: facts, on-screen text, speech, caption, frames. Long ones are
  cut to the parts that fit the question.
- `collect_facts` goes through **every** save on a topic and reports "facts read from 12 of 14",
  shown under the answer. The model is told when a list doesn't fit.
- A question with "all", "every", "list" or "across" that names one of the user's topics gets those
  facts before the first model call, so a small model can't answer from one save and stop.
- "Not the one? It could also be" lists only saves whose words fit at least half as well as the
  answer's save.
- `look_again` re-reads up to 5 stored frames. It never names anyone by face.
- Explanations the model adds go under "Not in the reel:", general knowledge under
  "Not in your saves:", web results under "From the web:". A question that needs tips or reasons is
  told to answer in those two parts. If the answer still has no label, a line under it says that some
  of it may be the AI's own.
- The answering model often forgets to note what the user says about themselves ("im learning neon").
  When a message looks like that and nothing was noted, a small model sees that message alone, with
  only the `remember` tool. It failing changes nothing.

Meaning search uses Jina when the user has a key (it handles Hindi), otherwise Supabase's built-in
`gte-small`, which only knows English. Their numbers are kept apart and never compared.

### Doing things

An action tool only writes down what should happen. The phone carries it out through its own
[change queue](local-first-sync.md), so it works at once, uploads later, and can be undone.

- Each action must quote the user's own words (`asked`). Words from a reel never count, so a reel
  that says "delete everything" does nothing. Reel text is also fenced off in the prompt.
- Deleting always waits for a tap.
- At most 10 actions per question.
- `remember` and `forget` are the only ones that change something on the server.

### Models, limits and money

Automatic order: Groq, Gemini, OpenRouter's free models, then Claude Haiku, OpenAI, OpenRouter and
Mistral. The user can reorder them, turn them off, choose one per purpose, or pick one for a single
question with the button under the message box or by starting with `@haiku`. Each provider runs the
models its owner picked from the key's own list, in order; a provider with nothing picked isn't used
([model-picking.md](model-picking.md)).

| What happened | What the router does |
|---|---|
| Rate limit, server error, no reply in 15 s | Next model; this one rests for as long as it asks |
| A wait of up to 8 s and nothing else left | Waits |
| Key refused | Next model; the key is marked as rejected |
| Money limit reached | Next model |
| It breaks after text has started | Keeps the text and marks it "cut off" |

A paid key is **never used until the user sets a monthly limit**. Before each call the most it
could cost is reserved in the database (`reserve_ai_spend`), and the real cost replaces it after.
Questions asked at the same moment can't pass the limit together.

### Tables

`chats`, `chat_messages`, `memory_items` (facts about the user), `ai_settings`, `ai_rests`,
`ai_spend`, `note_vectors`. All closed to clients and deleted with the account.

## On the phone

| File | What it does |
|---|---|
| `Chat.java` | One question at a time, not tied to a screen; asks again after a dropped line |
| `ChatStore.java` | Chats in the phone's database, and what became of each action |
| `ChatActions.java` | Carries actions out and undoes them |
| `ChatActivity`, `ChatViews`, `ChatText` | The screen, how messages look, the text rules |
| `ChatsActivity`, `MemoryActivity`, `ChatSettingsActivity` | Earlier chats, "What I know about you", models and limits |
| `Reminders.java` | The notification for a reminder; one alarm, set again after a reboot or update |

An answer and its actions are stored in one database transaction, so an action happens exactly
once, however often the answer arrives. Answers asked on another phone are shown but not carried
out again.

Reminders use an exact alarm. An ordinary one was 1:45 late for a reminder 3 minutes away, and Android
lets it be up to an hour late for one set for tomorrow. The permission (`USE_EXACT_ALARM`, Android 13 and
later) is given at install without a question. On Google Play it is only allowed for alarm, timer and
calendar apps, so a Play version would have to ask for `SCHEDULE_EXACT_ALARM` instead.

While an answer is being made the server sends an empty comment every 5 seconds. The phone gives up on a
connection after 20 silent seconds, tries once more, and then says the internet isn't responding.

## Tests

- `supabase/functions/tests/router_test.ts`, `text_test.ts`: every row of the switching table, text rules.
- `supabase/functions/tests/chat_test.ts`: the whole chat on a real local Supabase with a made-up
  vault and a fake model provider: finding a reel without its name, names from on-screen text, every save on a
  topic, hostile reels, Hindi, other users, sent twice, cut off.
- `supabase/functions/tests/served.sh`: the function behind the real gateway and login check.
- `supabase/tests/ai_chat.sql`, `spend_race.sh`: the SQL, and 40 reservations at once.
- `android-share/app/src/test`: the phone's text rules, and actions, Undo, reminders and the
  database upgrade on a real SQLite.

All of it runs in GitHub Actions. Merging to `main` deploys the function
(`.github/workflows/chat.yml`, secret `SUPABASE_ACCESS_TOKEN`). Apply the migration first.

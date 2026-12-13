# The website

Next.js app in `frontend/`, on Vercel at https://reel-sharing.vercel.app. Same look as the Android app ("Darkroom"):
near-black or near-white, one orange (`--signal`, #FF5A1F), Sofia Sans Extra Condensed headlines, Inter text,
JetBrains Mono only for numbers.

## Theme
Light, Dark or Match device (the default). Colours are CSS variables in `src/app/globals.css` (`--bg`, `--surface`,
`--raised`, `--line`, `--text`, `--muted`, `--link`, `--signal`, `--on-signal`), with Tailwind names `bg-bg`,
`text-ink`, `text-dim` and so on. A small script in `<head>` (`src/lib/theme.ts`) sets `data-theme` on `<html>` before
the first paint, so there's no flash. The choice is kept per browser in `localStorage` (`rs-theme`).

## Pages
| Path | What's there |
| --- | --- |
| `/` | Signed out: the front page with drawn example saves (never anyone's real saves). Signed in: goes to Home. |
| `/dashboard` | Home: the lead line, Ask bar, the pile of saves (drag right = done, left = back of the pile), next to-dos, collections, the Android app. |
| `/saves` | Every save as covers (hover to flip through its frames) or details, with every filter, sort and search. `?collection=<id>` opens a collection. |
| `/ask` | Earlier chats and the thread. `?chat=<id>`, `?q=<question>` (asks it in a new chat), `?note=<id>` (a chat about one save). |
| `/todos`, `/collections` | All open to-dos and reminders; all collections. |
| `/note/<id>` | One save. |
| `/settings`, `/settings/ai-keys` | Theme, AI keys, save a copy, the Android app, sign out. |

Signed-in pages share `src/app/(app)/layout.tsx`: it checks the session and wraps them in `VaultProvider`
(`src/lib/vault.tsx`), which loads the saves and collections once and keeps them up to date (Supabase realtime and on
focus), so moving between pages doesn't reload anything.

## Ask
`src/lib/chat/` talks to the Supabase function `chat` (see [ai-chat.md](ai-chat.md)):
- `sync` keeps a copy of the chats in IndexedDB (`reelsharing-chats`): read, search, rename, pin and delete without
  waiting. Renames, pins and deletes are queued and sent with the next sync. The copy is wiped at sign-out and when a
  different account signs in on the browser.
- `ask` streams the answer (server-sent events). If the line drops, it asks again with the same question id and gets the
  stored answer.
- Actions in an answer are carried out through the backend's change queue (`POST /sync/ops`,
  [local-first-sync.md](local-first-sync.md)) with an op id made from (message id, action id), so doing one twice
  changes nothing. Each has Undo. A delete only happens when the user presses Delete.

If the function doesn't know `sync` yet, or doesn't let the website in (CORS), the page says so in plain words and the
rest of the site works as usual.

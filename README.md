# ReelSharing

A memory vault for the videos you save. Share an Instagram reel, a YouTube video, a TikTok or a post on X, and ReelSharing turns it into a note: a summary, a transcript, key frames, a category and tags. It also works out **what you meant to do with it**. The next time you open the app it tells you what's new since your last visit, which to-dos are still open, and which saves you never came back to.

It's made for the reel you saved because it looked useful, then never opened again.

**Web:** [reel-sharing.vercel.app](https://reel-sharing.vercel.app) · **Android 0.10.0:** [download the APK](https://github.com/Sayandeep1013/ReelSharing/releases/latest/download/ReelSharing-android.apk) ([release notes](https://github.com/Sayandeep1013/ReelSharing/releases/latest))

![The ReelSharing Android app: Home with the card pile, collections, Saves, Ask and You](screenshots/readme/android-overview.png)

## What it does

- **Save from anywhere.** On Android, tap Share in Instagram or YouTube and pick *Save to ReelSharing*. On the web, paste a link or upload an MP4/MOV (3 minutes at most).
- **It does the reading for you.** It transcribes the audio, reads text that only appears on screen from key frames (recipe steps, diagrams, captions), then writes a summary, key points and structured details (ingredients, steps, game settings and so on).
- **It remembers why you saved it.** Each save gets an intent (try, learn, buy, watch, visit…) and a short to-do list. Tick items off or add your own. Ticking the last one marks the save done.
- **A recap on every visit.** You see what's new since you last looked, what to do next, reminders that are due, and older saves you never opened.
- **Ask your saves.** A chat that finds a reel you half remember, answers from what was said or shown in it, lists every theme across a topic, and adds to-dos, reminders and collections for you, with Undo. It runs on your own AI keys, and your chats are kept on the phone and in your account, so they match on the website.
- **Search and related saves.** Search by title, tag, category, or meaning (semantic search). Each note also lists similar saves.
- **Delete for real.** Deleting a save removes its note, frames, transcript vectors and stored images, and drops it from every to-do list and recap.
- **Honest when blocked.** Instagram and YouTube often block cloud servers. When that happens ReelSharing falls back to the post's caption and cover image, and labels the note as made from those, so you know it isn't from the video.

More detail: [AI chat](docs/ai-chat.md) · [facts and topics](docs/reel-facts.md) · [memory layer](docs/memory-layer.md) · [structured details](docs/content-details.md)

## Android app

Version **0.10.0**. [Download the APK](https://github.com/Sayandeep1013/ReelSharing/releases/latest/download/ReelSharing-android.apk) · [release notes](https://github.com/Sayandeep1013/ReelSharing/releases/latest) · [setup and build guide](android-share/)

<table>
  <tr>
    <td width="33%"><img src="screenshots/readme/android-home.png" alt="Home: the saves you never opened, dealt as a pile of cards with Not now, Remind me, Done and Shuffle"></td>
    <td width="33%"><img src="screenshots/readme/android-collections.png" alt="Home lower down: open to-dos and collections shown as fanned covers"></td>
    <td width="33%"><img src="screenshots/readme/android-saves.png" alt="Saves: every save as a cover, with filters, sort, size and select"></td>
  </tr>
  <tr>
    <td><b>Home.</b> Your open saves as a pile. Swipe right for done, left for later, up to be reminded.</td>
    <td><b>Next up and collections.</b> Tick a to-do in place. Each collection is a fan of its covers.</td>
    <td><b>Saves.</b> Two, three or four across, or a list. Hold a cover to peek, tick to pick several.</td>
  </tr>
  <tr>
    <td><img src="screenshots/readme/android-ask.png" alt="Ask: carry on an earlier chat or ask something new"></td>
    <td><img src="screenshots/readme/android-you.png" alt="You: a map of your topics, Reel Wrapped and what the chat remembers"></td>
    <td></td>
  </tr>
  <tr>
    <td><b>Ask.</b> Find a reel you half remember, or have it set to-dos and reminders for you.</td>
    <td><b>You.</b> A map of what you're into, Reel Wrapped, and what the chat remembers.</td>
    <td></td>
  </tr>
</table>

- **Open it from the icon** for the full vault. **Share to it** from another app and you're straight back to scrolling. It saves in the background and a notification tells you when it's in your vault.
- **The menu and Settings** (top right): to-dos, reminders, collections, earlier chats, Reel Wrapped; the accent colour, the screen it opens on, swipe actions, notifications, AI keys and syncing.
- Signs in with Google's own account sheet inside the app. If that isn't available, it signs in through the browser instead.
- Installs its own signed updates: the app checks the APK's package, version, SHA-256 and signing certificate first, and nothing installs until you approve it.
- Runs on Android 6 and later. Plain Java with no third-party libraries.

## Web app

[reel-sharing.vercel.app](https://reel-sharing.vercel.app) has the app's layout on a bigger screen: Home with the pile and what's next, Saves as covers or details, Ask with the same chats as the phone, collections, to-dos and Settings. It comes in a light and a dark theme, or follows your device. See [docs/website.md](docs/website.md).

<table>
  <tr>
    <td width="50%"><img src="screenshots/readme/web-front-dark.png" alt="The front page in the dark theme"></td>
    <td width="50%"><img src="screenshots/readme/web-front-light.png" alt="The front page in the light theme"></td>
  </tr>
</table>

## Stack

| Layer | Technology |
|---|---|
| Android | Java, Android SDK 35 (min 23), Credential Manager (Google sign-in), Custom Tabs, Android Keystore |
| Frontend | Next.js 16, React 19, Tailwind CSS on Vercel |
| Backend | FastAPI (Python) on Render |
| AI | Groq: `whisper-large-v3-turbo` (speech), `openai/gpt-oss-120b` (notes), `qwen/qwen3.8-27b` (frames). Tavily for research links, Jina Reader for page fallbacks |
| Video ingestion | yt-dlp, youtube-transcript-api, OpenCV, ffmpeg |
| Auth, database, storage | Supabase (Postgres + pgvector, Storage, Google OAuth) |
| CI and releases | GitHub Actions: backend tests, Android build, signed APK releases from `android-v*` tags |

## Project structure

```
android-share/  Android app: vault, save details, share popup, signed self-updates
frontend/       Next.js web app: auth, vault, search, note pages
backend/        FastAPI: ingestion, transcription, AI notes, key frames, memory recap
supabase/       Schema and migrations
docs/           Design notes: memory layer, structured details, smoke tests
screenshots/    Images used in this README
```

## Releases

- **Android 0.10.0** is a new look: Home, Saves, Ask and You in a bottom bar, a card pile to swipe, collections as fans, saves as covers with a peek, a menu and a Settings screen, chats kept on every device, and Google sign-in inside the app. The website was redesigned to match, with a dark theme. See the [release notes](android-share/release-notes/0.10.0.md).
- **Android 0.9.0** adds what you're into, with scores and a map of your topics, and Reel Wrapped: your month as a story you can share. All worked out on the phone. See [docs/profile.md](docs/profile.md).
- **Android 0.8.0** adds the chat, a list of what it knows about you, reminders that notify, and more AI providers with monthly limits. See [docs/ai-chat.md](docs/ai-chat.md).
- **Android 0.7.0** adds collections the AI makes from what you save, a command box to organize in plain words, layouts that fit each kind of save (recipes, places, products, ideas) and related saves. See [docs/collections.md](docs/collections.md).
- **Android 0.6.0** keeps the vault in a database on the phone: it opens instantly and offline, changes are queued and uploaded in the background, a sync job keeps it fresh, and there is search on the phone. See [docs/local-first-sync.md](docs/local-first-sync.md).
- **Android 0.5.0** brings your own AI key: the first 5 reels run on the app's keys, then each user adds their own free Groq key (website and app, ⋯ → AI keys). Keys are kept in Supabase Vault and never sent back to a client. See [docs/byok.md](docs/byok.md).
- **Android 0.4.4** fixes sharing on Android 14 and later (0.4.3 refused every share there), opens instantly on your last vault while the server wakes up, and shows a loading skeleton instead of a spinner. Reels that come as separate video and audio streams no longer fail, so Retry works on them.
- **Android 0.4.3** saves in the background: sharing no longer stops on a loading popup.
- **Android 0.4.2** adds delete, from a save or by long-pressing it in the list. Deleting also clears the save from your memory and removes its stored images.
- **Android 0.4.1** gives blocked reels with no reported length the caption fallback (they used to be dropped silently), and polishes titles and colours.
- **Android 0.4.0** turns the app into a full app with the new Darkroom look. Sharing keeps the quick popup.

See [all releases](https://github.com/Sayandeep1013/ReelSharing/releases). For the product rationale, see [`PROJECT_OVERVIEW.md`](./PROJECT_OVERVIEW.md).

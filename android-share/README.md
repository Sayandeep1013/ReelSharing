# ReelSharing for Android

The ReelSharing Android app: your vault in your pocket, plus **Save to ReelSharing** in Android's Share menu. It uses the same Google account, vault and processing server as the [web app](https://reel-sharing.vercel.app). It does not run an Instagram bot or read your DMs.

**Current version: 0.9.0.** [Download the latest signed APK](https://github.com/Sayandeep1013/ReelSharing/releases/latest).

![Vault, a save, the share popup and delete](../screenshots/readme/android-overview.png)

## Using it

**Opening the app from its icon** shows the full vault in the Darkroom look (near-black, warm off-white, one orange accent):

- A headline recap: what's new since your last visit, how many things are left to try or do, and older saves you never opened.
- **What to do next.** Open to-dos across all your saves. Tick one right there.
- **Ask your saves**: a chat that answers from your saves and can add to-dos, set reminders and file saves, with Undo. See [docs/ai-chat.md](../docs/ai-chat.md).
- **Reminders**: set one on any save. It arrives as a notification, and stays on the home screen once its time has passed.
- **Every save** with its cover, platform, category and intent. Filter by Active, New, Done or All. Tap ↻ to refresh. The ⋯ menu has *Open on the web*, *Check for updates* and *Sign out*.
- **Tap a save** for its cover, summary, key points and to-dos. Tick, untick or add to-dos, then *Open original*, *Mark as done* or *Archive*. A failed save explains why in plain words and offers *Retry this link*.
- **Delete a save** by long-pressing it in the list, or with *Delete this save* at the bottom of a save. The app asks first. Deleting removes the note, its frames and stored images, and drops it from your to-dos, reminders and recap. It can't be undone.

**Sharing from another app:**

1. Open ReelSharing once and sign in with the same Google account as your web vault. Sign-in opens in a browser tab and returns to the app when you're done.
2. In Instagram, YouTube or Reddit, tap **Share** and choose the phone's system share sheet. If Instagram shows its own friends list first, use its **Share to…** option.
3. Pick **Save to ReelSharing**. You stay in the app you were browsing: a toast says it's saving, and the save runs in the background (`SaveJob`, a JobScheduler job that waits for a network and survives the API's cold start). A notification says **Saved to your vault**, or asks you to check the vault if the outcome is unknown. A failed save is never resent automatically, so a link can't be saved twice. On Android 13+ the first share asks once for notification permission. If you're signed out, the popup asks you to sign in first, then saves that same link.
4. The save shows up in your vault as *Saving…* and fills in within a minute or two. "Queued" only means the server got the link, not that processing worked.

Nothing gets saved without that tap, so other apps can't add things to your vault on their own. The app asks for no storage permission. It accepts links, not video files. Reddit text posts and pages with no video can still fail. When Instagram or YouTube block the server, the note is made from the post's caption and cover image and labelled that way. If a request times out, check your vault before sharing the link again.

## Configure and build

- Android SDK Platform 35, Gradle 8.11.1 and JDK 17. Runs on Android 6 or later.
- Restore the same Supabase project and FastAPI deployment used by the website. In Supabase **Authentication → URL Configuration → Redirect URLs**, add exactly `dev.reelsharing.share://auth/callback`. Keep the web site URL and existing Google OAuth configuration unchanged. Android uses the existing Supabase Google OAuth provider in the system browser with a PKCE code exchange, not a native Google credential or embedded WebView.
- Build with these three values (or Gradle properties of the same names). The Supabase value is a **publishable or legacy anon key**, never a service role, secret key, or Google client secret. Use HTTPS origins with no trailing route.

```sh
cd android-share
export REELSHARING_SUPABASE_URL=https://YOUR-PROJECT.supabase.co
export REELSHARING_SUPABASE_KEY=YOUR-PUBLISHABLE-OR-ANON-KEY
export REELSHARING_API_URL=https://YOUR-REELSHARING-API
gradle :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The CI build intentionally does not include production settings. Install a configured build to test Google sign-in and real ingestion. Auth credentials are encrypted using Android Keystore and are not backed up; the app has a local sign-out action.

## Smoke test

Open the app, sign in, then use **Share** in Instagram, YouTube, and Reddit with one public video each. Verify the source app resumes at once, each share creates one note in the same logged-in vault, and the Saved notification arrives (also with the API asleep, and with the phone offline until it reconnects). Sharing the same link twice while it is still saving creates one note. Also verify signed-out state, an invalid/non-link payload, cold start or unreachable API, and session renewal. First-share regression: sign out, share a video from another app, sign in once, and verify the original link saves without sharing it a second time and creates a single note; cancelling sign-in should leave no note.

In the vault, check the following. The recap and counts match the web dashboard. Ticking a to-do survives a refresh, and ticking the last one moves the save to Done. Retry on a failed save starts processing again. Delete (long-press, or the link at the bottom of a save) asks first, and the deleted save is gone from the list, the to-dos and the web vault. Use only videos you have permission to process.

A debugger can open the share popup directly with:

```sh
adb shell am start -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT 'https://youtu.be/EXAMPLE' \
  -n dev.reelsharing.share/.ShareActivity
```


## Signed updates

For direct sideload distribution, the release-signed app updates itself without a browser or the Play Store. It looks for a newer stable GitHub release when you open it (at most every 6 hours). When it finds one, the vault shows **"ReelSharing X is ready · Update now"**. One tap downloads it, checks the APK package, increasing version, SHA-256 and signing certificate, and installs it. On Android 12+ the app replaces itself without Android's extra "Update?" dialog, then reopens on the new version, or shows a "ReelSharing updated" notification if Android blocks the reopen. The first time, Android may ask you once to allow installs from ReelSharing. On older Android, or the first update after an install by adb or a browser, Android may still show its own confirmation. You can also check by hand: ⋯ → **Check for updates**.

Opening the main app checks quietly for a newer stable release at most daily. When one is found, an orange **UPDATE** badge appears next to the app's name and the menu item reads **Update available**. It does not interrupt shares, open a prompt, download, or install anything until you choose the button.

The previous debug APK uses a different signing key, so Android will not install the first release build over it. To move over, uninstall the debug app and install the first release APK manually. That clears local app sign-in; the server-side vault is unaffected. Later versions signed with the same release certificate install over the release app.

Maintainers: the [owner setup helper](tools/setup-reelsharing-signing.py) can provision the GitHub environment. Configure the environment **android-release** and keep an offline backup of the application signing key. Use environment secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. Pin the certificate SHA-256 in environment variable `ANDROID_SIGNER_SHA256`. Set environment variables `REELSHARING_SUPABASE_URL`, `REELSHARING_SUPABASE_KEY` (publishable/legacy anon only), and `REELSHARING_API_URL` to the ReelSharing production settings. Restrict that environment and the `android-v*` tag namespace to maintainers; use required approvals where available. Losing or replacing the key prevents in-place updates.

Increment both Android version fields on main, then create the matching tag only when you intend to publish. For example, the tag `android-v0.2.0-3` means versionName 0.2.0 and versionCode 3. The tag workflow verifies it points to trusted main history, builds and checks the APK, verifies the signer, then creates the public non-prerelease GitHub release with `ReelSharing-android.apk`. Drafts, prereleases, non-Android tags and releases lacking GitHub's SHA-256 digest are not installed by the app. Never reuse a version code or replace an already published APK. To test first, push a release-candidate tag such as `android-v0.4.4-10-rc1`: it builds and signs the same APK as a short-lived workflow artifact (installable over the released app) and publishes nothing. Before tagging, add `release-notes/<versionName>.md` (for example `release-notes/0.4.2.md`). The workflow uses it as the GitHub release text, or a one-line default when it's missing.

Smoke test after the first signed release with two real release builds: install the older one, use **Check for updates**, grant OS permission if requested, and approve the newer install. Check that the account survives and that cancelled or mismatched installations leave the older app untouched. The app never silently installs an update.

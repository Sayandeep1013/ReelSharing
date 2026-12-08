# ReelSharing for Android: Save from Share

> **0.4.0:** a real app behind the launcher icon, in the "Darkroom" look (near-black,
> warm off-white, one safety-orange accent). It shows what's new since your last visit,
> reminders that are due, your open to-dos, and every save with filters (Active / New /
> Done / All). Tap a save for its summary, key points and to-dos (tick, untick, add),
> then open the original, mark it done or archive it. Sharing from other apps is still a
> quick popup (`ShareActivity`). The launcher entry keeps the `MainActivity` name so
> existing home-screen icons keep working.

This optional companion app adds **Save to ReelSharing** to Android's system Share menu. It uses the existing ReelSharing account, vault, and FastAPI processing endpoint. It does not run an Instagram bot or receive Instagram DMs.

1. Open ReelSharing once and sign in with the same Google account as your web vault.
2. In Instagram, YouTube, or Reddit, use **Share** and choose the phone's system share sheet. If Instagram first shows its own friends list, use its external **Share to…** action.
3. Select **Save to ReelSharing** and tap **Save** on the small confirmation dialog. If you're signed out, finish Google sign-in in the browser first; ReelSharing returns to the original link's confirmation, even if Android recreated the share window. The dialog goes away after the server accepts the link. You stay in the source app's task and can keep browsing while the video processes.
4. Check your ReelSharing vault for the resulting note. “Queued” confirms a note receipt, not that video processing succeeded.

The prompt ensures Android intents from other apps cannot trigger a job without user confirmation. No storage permissions are needed. This app accepts links, not video files from the share sheet. Reddit text posts and other pages with no supported video can still fail in the existing backend; access to private/blocked videos and platform restrictions are unchanged. If a request takes too long or loses connectivity, check the vault before resubmitting.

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

Open the app, sign in, then use **Share** in Instagram, YouTube, and Reddit with one public video each. Verify the share dialog identifies the correct host, the source app resumes after the queue acknowledgment, each share creates one note in the same logged-in vault, and a cancelled share creates no note. Also verify signed-out state, an invalid/non-link payload, cold start or unreachable API, and session renewal. First-share regression: sign out, share a video from another app, sign in once, and verify the original link's confirmation returns without sharing it a second time. Tap **Save** once and check for a single note; cancelling should leave no note. Also test reopening ReelSharing between the browser callback and tapping **Save**. Use only videos you have permission to process.

A debugger can exercise the activity entry point with:

```sh
adb shell am start -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT 'https://youtu.be/EXAMPLE' \
  -n dev.reelsharing.share/.MainActivity
```


## Signed updates

For direct sideload distribution, the release-signed Android build can check for stable ReelSharing updates without opening a browser. Open the app and tap **Check for updates**. If a newer signed release is available, tap **Download and install**; you may first need to allow installations from ReelSharing in Android settings. Approve the install in Android's system prompt. The app checks the APK package, increasing version, SHA-256 and signing certificate before asking Android to install it.

Opening the main app checks quietly for a newer stable release at most daily. A fresh result changes the account button to **Update available**. It does not interrupt shares, open a prompt, download, or install anything until you choose the button.

The previous debug APK uses a different signing key, so Android will not install the first release build over it. To move over, uninstall the debug app and install the first release APK manually. That clears local app sign-in; the server-side vault is unaffected. Later versions signed with the same release certificate install over the release app.

Maintainers: the [owner setup helper](../tools/setup-reelsharing-signing.py) can provision the GitHub environment. Configure the environment **android-release** and keep an offline backup of the application signing key. Use environment secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. Pin the certificate SHA-256 in environment variable `ANDROID_SIGNER_SHA256`. Set environment variables `REELSHARING_SUPABASE_URL`, `REELSHARING_SUPABASE_KEY` (publishable/legacy anon only), and `REELSHARING_API_URL` to the ReelSharing production settings. Restrict that environment and the `android-v*` tag namespace to maintainers; use required approvals where available. Losing or replacing the key prevents in-place updates.

Increment both Android version fields on main, then create the matching tag only when you intend to publish. For example, the tag `android-v0.2.0-3` means versionName 0.2.0 and versionCode 3. The tag workflow verifies it points to trusted main history, builds and checks the APK, verifies the signer, then creates the public non-prerelease GitHub release with `ReelSharing-android.apk`. Drafts, prereleases, non-Android tags and releases lacking GitHub's SHA-256 digest are not installed by the app. Never reuse a version code or replace an already published APK.

Smoke test after the first signed release with two real release builds: install the older one, use **Check for updates**, grant OS permission if requested, and approve the newer install. Check that the account survives and that cancelled or mismatched installations leave the older app untouched. The app never silently installs an update.

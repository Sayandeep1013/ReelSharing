# ReelSharing for Android: Save from Share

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

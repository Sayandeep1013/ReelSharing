package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The share popup: Instagram/YouTube → Share → ReelSharing. When signed in it hands the link
 * to {@link SaveJob} and closes at once, so you keep scrolling; the outcome comes as a
 * notification. The full app is {@link MainActivity}.
 */
public final class ShareActivity extends Activity {
    static final String AUTH_RETURNED = "dev.reelsharing.share.AUTH_RETURNED";
    private ReelClient client;
    private Dialog dialog;
    private TextView updateButton;
    private String sharedLink;
    private boolean busy;
    private boolean waitingForLogin;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setFinishOnTouchOutside(false);
        client = new ReelClient(getApplicationContext());
        if (state != null) {
            sharedLink = state.getString("sharedLink");
            waitingForLogin = state.getBoolean("waitingForLogin");
        }
        handle(getIntent());
    }

    @Override protected void onResume() {
        super.onResume();
        if (waitingForLogin && !busy && client != null && client.hasSession()) {
            resumeAuthenticatedShare();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("sharedLink", sharedLink);
        state.putBoolean("waitingForLogin", waitingForLogin);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (busy) {
            toast("ReelSharing is busy. Try sharing again in a moment.");
            return;
        }
        setIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent) {
        if (!ReelClient.configured()) {
            showEnd("ReelSharing isn't configured",
                    "This build needs the ReelSharing API and Supabase project settings.");
            return;
        }
        if (AUTH_RETURNED.equals(intent.getAction())) {
            if (client.hasSession()) resumeAuthenticatedShare();
            else showAccount();
            return;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            sharedLink = extract(intent);
            if (sharedLink == null) {
                showEnd("No video link here",
                        "Share a reel, short or video link from Instagram, YouTube, Reddit or TikTok.");
                return;
            }
            if (client.hasSession()) save(sharedLink);
            else showSignIn();
            return;
        }
        if (client.hasSession() && client.returnShare() != null) {
            resumeAuthenticatedShare();
            return;
        }
        sharedLink = null;
        if (waitingForLogin && !client.hasSession()) showWaiting();
        else {
            showAccount();
            if (Intent.ACTION_MAIN.equals(intent.getAction())) checkForQuietUpdate();
        }
    }

    private void resumeAuthenticatedShare() {
        waitingForLogin = false;
        String handoff = client.returnShare();
        if (handoff != null) sharedLink = handoff;
        if (sharedLink != null) save(sharedLink);
        else showAccount();
    }

    private void cancelShare() {
        client.discardReturnShare(sharedLink);
        finish();
    }

    private String extract(Intent intent) {
        try {
            List<CharSequence> parts = new ArrayList<>();
            parts.add(intent.getCharSequenceExtra(Intent.EXTRA_TEXT));
            ClipData clip = intent.getClipData();
            if (clip != null) {
                for (int i = 0; i < Math.min(clip.getItemCount(), 8); i++) {
                    ClipData.Item item = clip.getItemAt(i);
                    parts.add(item.getText());
                    Uri uri = item.getUri();
                    if (uri != null) parts.add(uri.toString());
                }
            }
            parts.add(intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT));
            return ShareLinks.extract(parts.toArray(new CharSequence[0]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ── Share flow ─────────────────────────────────────────────────────────

    private static String kind(String link) {
        String lower = link.toLowerCase(Locale.ROOT);
        if (lower.contains("/reel")) return "reel";
        if (lower.contains("/shorts/")) return "short";
        if (lower.contains("reddit.com") || lower.contains("redd.it")) return "post";
        return "video";
    }

    private static String site(String host) {
        if (host == null) return "this site";
        String h = host.toLowerCase(Locale.ROOT).replaceFirst("^(www|m|old|vm)\\.", "");
        if (h.contains("instagram")) return "Instagram";
        if (h.contains("youtu")) return "YouTube";
        if (h.contains("reddit") || h.equals("redd.it")) return "Reddit";
        if (h.contains("tiktok")) return "TikTok";
        if (h.equals("x.com") || h.contains("twitter")) return "X";
        if (h.contains("vimeo")) return "Vimeo";
        return h;
    }

    /** Not signed in yet: the one screen a share still has to stop on. */
    private void showSignIn() {
        final String link = sharedLink;
        final String from = site(Uri.parse(link).getHost());
        ReelClient.warmUp();
        display(new Sheet(this).sticker("One-time setup", Sheet.SIGNAL)
                .title("Sign in, then keep scrolling")
                .message("Use the same Google account as your ReelSharing vault. You'll come straight back to this "
                        + from + " " + kind(link) + ".")
                .view(Sheet.linkChip(this, link))
                .primary("Continue with Google", this::startLogin)
                .secondary("Cancel", this::cancelShare));
    }

    /** Hand the link to a background job and get out of the way. */
    private void save(String url) {
        Context app = getApplicationContext();
        // Shared it before? The phone knows at once: no second save, and you're told so.
        Vault vault = Vault.get(app);
        JSONObject existing = vault.findByUrl(url);
        if (existing != null && alreadyHave(vault, existing, url)) return;
        SaveJob.Queued queued = SaveJob.enqueue(app, url);
        if (queued == SaveJob.Queued.FAILED) {
            showEnd("Couldn't start the save", "Share the link to ReelSharing again in a moment.");
            return;
        }
        client.discardReturnShare(url); // the job owns the link now
        sharedLink = null;
        if (queued == SaveJob.Queued.STARTED) {
            // In the vault and in the shade right now, before the server has answered.
            vault.addShared(url);
            SaveNotices.gotIt(app, url);
        }
        Toast.makeText(app, queued == SaveJob.Queued.ALREADY_SAVING
                ? "Already saving this one" : "Got it ✓ Keep scrolling.", Toast.LENGTH_SHORT).show();
        // Nothing may stop a share: no sheet, no permission prompt (the full app asks for
        // notifications instead), no close animation. You're back in the feed at once.
        finishQuietly();
    }

    /**
     * This video is already in the vault. Done or on its way: say so and close. Failed on the
     * server: try it again. Returns false when it should be sent as a new save.
     */
    private boolean alreadyHave(Vault vault, JSONObject existing, String url) {
        String id = existing.optString("id");
        String status = existing.optString("status");
        String message;
        if ("done".equals(status)) {
            message = "Already in your vault: " + Labels.title(existing);
        } else if (Labels.inProgress(status)) {
            message = "Already saving this one. Keep scrolling.";
        } else if (!Vault.isLocal(id)) {
            vault.retry(id);
            SyncJob.follow(getApplicationContext());
            SaveNotices.track(getApplicationContext(), url, id, "Trying it again.");
            message = "This one failed before. Trying it again.";
        } else {
            return false;   // never reached the server: send it now
        }
        client.discardReturnShare(url);
        sharedLink = null;
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
        finishQuietly();
        return true;
    }

    /** Close without a window animation, so nothing flickers over the app you shared from. */
    @SuppressWarnings("deprecation")
    private void finishQuietly() {
        finish();
        if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        else overridePendingTransition(0, 0);
    }

    // ── Home: what you saved and what to do with it ────────────────────────

    private void showAccount() {
        updateButton = null;
        if (client.hasSession()) {
            showHome();
            return;
        }
        Sheet sheet = new Sheet(this).sticker("ReelSharing", Sheet.SIGNAL)
                .title("Save reels in one tap")
                .message("Sign in once. Then in Instagram, YouTube or Reddit tap Share → ReelSharing and keep scrolling. "
                        + "We'll summarise, transcribe and remember it for you.")
                .primary("Sign in with Google", this::startLogin)
                .secondary(updateLabel(), this::openUpdates)
                .link("Close", this::finish);
        updateButton = sheet.button(Sheet.SECONDARY);
        display(sheet);
    }

    private void showHome() {
        // The vault on the phone answers at once; a quiet sync updates it if anything changed.
        final Vault vault = Vault.get(this);
        final String shown = vault.ready() ? vault.recap().toString() : null;
        if (shown != null) {
            renderHome(vault.recap());
        } else {
            display(new Sheet(this).sticker("Your vault", Sheet.SIGNAL)
                    .view(Sheet.spinner(this, "Remembering what you saved…"))
                    .link("Close", this::finish));
        }
        ReelClient.FETCH.execute(() -> {
            try {
                vault.sync(client, false);
                JSONObject recap = vault.recap();
                ui(() -> { if (!recap.toString().equals(shown)) renderHome(recap); });
            } catch (ReelClient.SignInRequired e) {
                ui(this::showAccount);
            } catch (Exception e) {
                ui(() -> { if (shown == null) renderHome(null); });
            }
        });
    }

    private void renderHome(JSONObject recap) {
        Sheet sheet = new Sheet(this).sticker("Your vault", Sheet.SIGNAL);
        if (recap == null) {
            sheet.title("Ready when you are")
                    .message("Couldn't reach your vault right now (the server may be waking up). Sharing still works.");
        } else {
            JSONObject totals = recap.optJSONObject("totals");
            int fresh = recap.optInt("new_count", 0);
            int todo = totals == null ? 0 : totals.optInt("open_actions", 0);
            int unopened = totals == null ? 0 : totals.optInt("unopened", 0);
            sheet.title(recap.optString("headline", "Your vault"));
            sheet.view(Sheet.stats(this, new int[]{fresh, todo, unopened},
                    new String[]{"new", "to do", "unopened"}));
            View todos = todoList(recap.optJSONArray("open_actions"));
            if (todos != null) sheet.view(todos);
        }
        sheet.primary("Open my vault", this::openVault)
                .secondary(updateLabel(), this::openUpdates)
                .link("Sign out on this device", this::signOut);
        updateButton = sheet.button(Sheet.SECONDARY);
        display(sheet);
    }

    private View todoList(JSONArray items) {
        if (items == null || items.length() == 0) return null;
        LinearLayout list = Sheet.column(this, 8);
        for (int i = 0; i < Math.min(items.length(), 3); i++) {
            JSONObject item = items.optJSONObject(i);
            JSONObject note = item == null ? null : item.optJSONObject("note");
            JSONObject action = item == null ? null : item.optJSONObject("action");
            if (note == null || action == null) continue;
            final String noteId = note.optString("id");
            final String actionId = action.optString("id");
            list.addView(Sheet.todo(this, action.optString("text"), note.optString("title"),
                    undo -> {
                        Vault.get(this).setActionDone(noteId, actionId, true);
                        toast("Nice. Done ✓");
                    }));
        }
        return list.getChildCount() == 0 ? null : list;
    }

    private void openVault() {
        // The full app gets its own task, not the one of the app you shared from.
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    private void signOut() {
        progress("Signing out…");
        ReelClient.IO.execute(() -> {
            client.signOut();
            ui(() -> { busy = false; showAccount(); });
        });
    }

    private String updateLabel() {
        return UpdateNotice.available(this) ? "Update available ✨" : "Check for updates";
    }

    private void checkForQuietUpdate() {
        UpdateNotice.maybeCheck(getApplicationContext(), () -> ui(() -> {
            if (updateButton != null && dialog != null && dialog.isShowing()) updateButton.setText(updateLabel());
        }));
    }

    private void openUpdates() {
        startActivityForResult(new Intent(this, UpdateActivity.class), 702);
    }

    @Override @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 702 && !isFinishing()) showAccount();
    }

    // ── Sign-in ────────────────────────────────────────────────────────────

    private void startLogin() {
        waitingForLogin = true;
        progress("Opening Google sign-in…");
        ReelClient.IO.execute(() -> {
            try {
                Uri url = client.newLogin(sharedLink);
                ui(() -> {
                    busy = false;
                    try {
                        client.setLoginOrigin(ReelClient.ORIGIN_SHARE);
                        startActivity(Tabs.signIn(url));
                        showWaiting();
                    } catch (RuntimeException e) {
                        waitingForLogin = false;
                        showEnd("Couldn't open sign-in", "Make sure a browser is installed and try again.");
                    }
                });
            } catch (Exception e) {
                ui(() -> {
                    waitingForLogin = false;
                    showEnd("Couldn't start sign-in", "Close ReelSharing and try again.");
                });
            }
        });
    }

    private void showWaiting() {
        display(new Sheet(this).sticker("Almost there", Sheet.SIGNAL)
                .title("Finish signing in")
                .message("Complete Google sign-in in your browser and it will hop back here. "
                        + "If you land on the website instead, the app's sign-in redirect isn't enabled yet.")
                .primary("Restart sign-in", this::startLogin)
                .secondary("Close", this::finish));
    }

    // ── Plumbing ───────────────────────────────────────────────────────────

    private void progress(String message) {
        busy = true;
        display(new Sheet(this).view(Sheet.spinner(this, message)).cancelable(false));
    }

    private void showEnd(String title, String message) {
        busy = false;
        display(new Sheet(this).sticker("ReelSharing", Sheet.SIGNAL).title(title).message(message)
                .primary("Close", this::finish));
    }

    private void display(Sheet sheet) {
        if (dialog != null) dialog.dismiss();
        dialog = sheet.create();
        dialog.setOnCancelListener(d -> {
            if (sharedLink != null && !waitingForLogin) cancelShare();
            else finish();
        });
        dialog.show();
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy() {
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}

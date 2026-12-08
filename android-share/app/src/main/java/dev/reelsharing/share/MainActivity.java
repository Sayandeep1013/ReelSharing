package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity {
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
        if (state != null && state.getBoolean("queueBusy")) {
            // A recreated UI cannot know if the prior POST was accepted.
            showEnd("Check your vault", "That save may already have reached ReelSharing. Check before sharing again.");
            return;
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
        state.putBoolean("queueBusy", busy && sharedLink != null && !waitingForLogin);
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
            showShare();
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
        if (sharedLink != null) showShare();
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

    private void showShare() {
        final String link = sharedLink;
        final String from = site(Uri.parse(link).getHost());
        ReelClient.warmUp();
        if (!client.hasSession()) {
            display(new Sheet(this).sticker("One-time setup", Sheet.SUN)
                    .title("Sign in, then keep scrolling")
                    .message("Use the same Google account as your ReelSharing vault. You'll come straight back to this "
                            + from + " " + kind(link) + ".")
                    .view(Sheet.linkChip(this, link))
                    .primary("Continue with Google", this::startLogin)
                    .secondary("Cancel", this::cancelShare));
            return;
        }
        display(new Sheet(this).sticker("Save to ReelSharing", Sheet.PINK)
                .title("Save this " + kind(link) + "?")
                .message("From " + from + ". We'll summarise it, transcribe it and file it while you keep scrolling.")
                .view(Sheet.linkChip(this, link))
                .primary("Save it", () -> submit(link))
                .secondary("Cancel", this::cancelShare));
    }

    private void submit(String url) {
        progress("Saving to your vault…");
        ReelClient.IO.execute(() -> {
            try {
                client.queue(url);
                client.discardReturnShare(url);
                ui(this::showSaved);
            } catch (ReelClient.SignInRequired e) {
                ui(() -> { busy = false; showShare(); });
            } catch (Exception e) {
                ui(() -> {
                    busy = false;
                    display(new Sheet(this).sticker("Hmm", Sheet.SUN)
                            .title("Couldn't confirm the save")
                            .message("Check your vault first. If the link isn't there, retry the same link.")
                            .primary("Retry this link", () -> submit(url))
                            .secondary("Close", this::finish));
                });
            }
        });
    }

    private void showSaved() {
        busy = false;
        display(new Sheet(this).view(Sheet.check(this))
                .title("Saved!")
                .message("Back to scrolling. It'll be summarised and waiting in your vault.")
                .cancelable(true));
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) finish();
        }, 1300);
    }

    // ── Home: what you saved and what to do with it ────────────────────────

    private void showAccount() {
        updateButton = null;
        if (client.hasSession()) {
            showHome();
            return;
        }
        Sheet sheet = new Sheet(this).sticker("ReelSharing", Sheet.LIME)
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
        display(new Sheet(this).sticker("Your vault", Sheet.LIME)
                .view(Sheet.spinner(this, "Remembering what you saved…"))
                .link("Close", this::finish));
        ReelClient.IO.execute(() -> {
            try {
                JSONObject recap = client.recap();
                ui(() -> renderHome(recap));
            } catch (ReelClient.SignInRequired e) {
                ui(this::showAccount);
            } catch (Exception e) {
                ui(() -> renderHome(null));
            }
        });
    }

    private void renderHome(JSONObject recap) {
        Sheet sheet = new Sheet(this).sticker("Your vault", Sheet.LIME);
        if (recap == null) {
            sheet.title("Ready when you are")
                    .message("Couldn't reach your vault right now (the server may be waking up). Sharing still works.");
        } else {
            JSONObject totals = recap.optJSONObject("totals");
            int fresh = recap.optInt("new_count", 0);
            int todo = totals == null ? 0 : totals.optInt("open_actions", 0);
            int unopened = totals == null ? 0 : totals.optInt("unopened", 0);
            sheet.title(recap.optString("headline", "Your vault"));
            sheet.view(Sheet.stats(this,
                    new String[]{fresh + " new", todo + " to do", unopened + " unopened"},
                    new int[]{Sheet.PINK, Sheet.VIOLET, Sheet.SUN}));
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
                    undo -> ReelClient.IO.execute(() -> {
                        try {
                            client.completeAction(noteId, actionId);
                            ui(() -> toast("Nice. Done ✓"));
                        } catch (Exception e) {
                            ui(() -> {
                                undo.run(); // the server still has it open: show that honestly
                                toast("Couldn't save that tick. Try again.");
                            });
                        }
                    })));
        }
        return list.getChildCount() == 0 ? null : list;
    }

    private void openVault() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ReelClient.WEB + "/dashboard"))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (RuntimeException e) {
            toast("No browser found to open your vault.");
        }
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
                        startActivity(signInTab(url));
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

    /**
     * Google sign-in as a Custom Tab (Chrome's in-app layer) rather than a full browser
     * tab. It lives in ReelSharing's own task, so when sign-in returns the tab is cleared
     * away instead of being left open behind our see-through sheet. Browsers without
     * Custom Tabs ignore the extras and open the page normally.
     */
    private static Intent signInTab(Uri url) {
        Intent tab = new Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE);
        Bundle session = new Bundle();
        session.putBinder("android.support.customtabs.extra.SESSION", null);
        tab.putExtras(session);
        tab.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", Sheet.VIOLET);
        tab.putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1);
        return tab;
    }

    private void showWaiting() {
        display(new Sheet(this).sticker("Almost there", Sheet.SUN)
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
        display(new Sheet(this).sticker("ReelSharing", Sheet.SUN).title(title).message(message)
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

package dev.reelsharing.share;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * The full app behind the launcher icon: your vault on the phone. What's new since
 * your last visit, what to do next, and every save. Sharing from other apps still
 * goes through the quick {@link ShareActivity} popup.
 */
public final class MainActivity extends Activity {
    private static final long POLL_MS = 6000;
    private static final String[] FILTERS = {"active", "new", "done", "all"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = () -> load(false, false);
    private ReelClient client;
    private Screen screen;
    private JSONObject recap;
    private JSONArray notes;
    private String filter = "active";
    private boolean loading;
    private boolean waitingForLogin;
    private boolean visited;
    private int generation;
    private TextView updateBadge;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        screen = new Screen(this);
        if (state != null) {
            filter = state.getString("filter", "active");
            waitingForLogin = state.getBoolean("waitingForLogin");
        }
        if (!ReelClient.configured()) {
            message("Not configured", "This build needs the ReelSharing API and Supabase settings.");
            return;
        }
        start();
        UpdateNotice.maybeCheck(getApplicationContext(), () -> ui(this::showUpdateBadge));
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (ShareActivity.AUTH_RETURNED.equals(intent.getAction())) {
            waitingForLogin = false;
            start();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!ReelClient.configured()) return;
        if (!client.hasSession()) {
            if (notes != null) { notes = null; showSignedOut(); } // signed out elsewhere
            return;
        }
        if (waitingForLogin) {
            waitingForLogin = false;
            start();
        } else if (notes != null) {
            load(false, false); // coming back from a note: pick up ticks and state changes
        }
    }

    @Override protected void onPause() {
        handler.removeCallbacks(poll);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("filter", filter);
        state.putBoolean("waitingForLogin", waitingForLogin);
    }

    private void start() {
        if (!client.hasSession()) {
            showSignedOut();
            return;
        }
        screen.loading("Opening your vault…");
        load(!visited, true);
    }

    /** visit: count this as a new visit. firstLoad: show errors full-screen. */
    private void load(boolean visit, boolean firstLoad) {
        if (loading) return;
        loading = true;
        handler.removeCallbacks(poll);
        final int ticket = ++generation;
        ReelClient.IO.execute(() -> {
            try {
                JSONObject freshRecap = client.recap(visit);
                JSONArray freshNotes = client.notes();
                ui(() -> {
                    loading = false;
                    if (ticket != generation) return;
                    if (visit) visited = true;
                    recap = freshRecap;
                    notes = freshNotes == null ? new JSONArray() : freshNotes;
                    render();
                });
            } catch (ReelClient.SignInRequired e) {
                ui(() -> { loading = false; showSignedOut(); });
            } catch (Exception e) {
                ui(() -> {
                    loading = false;
                    if (firstLoad || notes == null) {
                        message("Couldn't reach your vault",
                                "The server may be waking up (it sleeps when idle). Try again in a few seconds.");
                    } else {
                        toast("Couldn't refresh. Pull up the menu to try again.");
                    }
                });
            }
        });
    }

    // ── Vault ──────────────────────────────────────────────────────────────

    private void render() {
        int scrollY = screen.scroll.getScrollY();
        screen.clear();
        screen.add(header(), 0);

        TextView headline = Sheet.text(this, recap.optString("headline", "Your vault"), 30, Sheet.TEXT, Sheet.HEAD);
        headline.setLineSpacing(0, 1.0f);
        screen.add(headline, 22);

        JSONObject totals = recap.optJSONObject("totals");
        int saves = totals == null ? notes.length() : totals.optInt("all", notes.length());
        int todo = totals == null ? 0 : totals.optInt("open_actions", 0);
        int unopened = totals == null ? 0 : totals.optInt("unopened", 0);
        screen.add(Sheet.stats(this, new int[]{saves, todo, unopened},
                new String[]{"saves", "to do", "unopened"}), 18);

        addDue(recap.optJSONArray("due_reminders"));
        addTodos(recap.optJSONArray("open_actions"));
        screen.add(filterTabs(), 30);
        addSaves();

        TextView web = Sheet.text(this, "Open the full vault on the web  ↗", 13, Sheet.MUTED, Sheet.MONO);
        web.setGravity(Gravity.CENTER);
        web.setPadding(0, Sheet.px(this, 14), 0, Sheet.px(this, 4));
        web.setOnClickListener(v -> Tabs.open(this, ReelClient.WEB + "/dashboard"));
        screen.add(web, 26);
        TextView version = Sheet.text(this, "REELSHARING " + BuildConfig.VERSION_NAME, 10, Sheet.LINE, Sheet.MONO);
        version.setGravity(Gravity.CENTER);
        version.setLetterSpacing(0.14f);
        screen.add(version, 6);

        screen.scroll.post(() -> screen.scroll.scrollTo(0, scrollY));
        if (anyInProgress()) handler.postDelayed(poll, POLL_MS);
    }

    private View header() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(Sheet.label(this, "ReelSharing", Sheet.TEXT),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        updateBadge = Sheet.text(this, "UPDATE", 10, Sheet.BG, Sheet.MONO);
        updateBadge.setLetterSpacing(0.12f);
        updateBadge.setPadding(Sheet.px(this, 8), Sheet.px(this, 4), Sheet.px(this, 8), Sheet.px(this, 4));
        updateBadge.setBackground(Sheet.shape(Sheet.SIGNAL, Sheet.px(this, 6), 0, 0));
        updateBadge.setOnClickListener(v -> openUpdates());
        updateBadge.setVisibility(UpdateNotice.available(this) ? View.VISIBLE : View.GONE);
        bar.addView(updateBadge);

        bar.addView(iconButton("↻", "Refresh", v -> load(false, false)));
        TextView menu = iconButton("⋯", "Menu", null);
        menu.setOnClickListener(v -> showMenu(menu));
        bar.addView(menu);
        return bar;
    }

    private TextView iconButton(String glyph, String description, View.OnClickListener click) {
        TextView button = Sheet.text(this, glyph, 20, Sheet.TEXT, Sheet.BOLD);
        button.setGravity(Gravity.CENTER);
        button.setContentDescription(description);
        button.setMinWidth(Sheet.px(this, 44));
        button.setMinHeight(Sheet.px(this, 44));
        if (click != null) button.setOnClickListener(click);
        return button;
    }

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "Open on the web");
        menu.getMenu().add(0, 2, 1, UpdateNotice.available(this) ? "Update available" : "Check for updates");
        menu.getMenu().add(0, 3, 2, "Sign out");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) Tabs.open(this, ReelClient.WEB + "/dashboard");
            else if (item.getItemId() == 2) openUpdates();
            else signOut();
            return true;
        });
        menu.show();
    }

    private void showUpdateBadge() {
        if (updateBadge != null) {
            updateBadge.setVisibility(UpdateNotice.available(this) ? View.VISIBLE : View.GONE);
        }
    }

    private void addDue(JSONArray due) {
        if (due == null || due.length() == 0) return;
        screen.add(Sheet.label(this, "Reminders due", Sheet.SIGNAL), 30);
        LinearLayout list = Sheet.column(this, 8);
        for (int i = 0; i < due.length(); i++) {
            JSONObject card = due.optJSONObject(i);
            if (card != null) list.addView(miniRow(card.optString("title", "Untitled"), "Reminder", card.optString("id")));
        }
        screen.add(list, 12);
    }

    private void addTodos(JSONArray items) {
        screen.add(Sheet.label(this, "What to do next", Sheet.TEXT), 30);
        if (items == null || items.length() == 0) {
            TextView none = Sheet.text(this, "Nothing open. New saves come with a few to-dos.", 14, Sheet.MUTED, Sheet.BODY);
            screen.add(none, 10);
            return;
        }
        LinearLayout list = Sheet.column(this, 8);
        int shown = 0;
        for (int i = 0; i < items.length() && shown < 4; i++) {
            JSONObject item = items.optJSONObject(i);
            JSONObject note = item == null ? null : item.optJSONObject("note");
            JSONObject action = item == null ? null : item.optJSONObject("action");
            if (note == null || action == null) continue;
            final String noteId = note.optString("id");
            final String actionId = action.optString("id");
            list.addView(Sheet.todo(this, action.optString("text"), note.optString("title"),
                    undo -> ReelClient.IO.execute(() -> {
                        try {
                            client.setActionDone(noteId, actionId, true);
                            ui(() -> toast("Done ✓"));
                        } catch (Exception e) {
                            ui(() -> { undo.run(); toast("Couldn't save that tick. Try again."); });
                        }
                    })));
            shown++;
        }
        screen.add(list, 12);
        if (items.length() > shown) {
            TextView more = Sheet.text(this, "+ " + (items.length() - shown) + " more inside your saves",
                    12, Sheet.MUTED, Sheet.MONO);
            screen.add(more, 10);
        }
    }

    private View filterTabs() {
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        for (String name : FILTERS) {
            int count = 0;
            for (int i = 0; i < notes.length(); i++) {
                JSONObject note = notes.optJSONObject(i);
                if (note != null && Labels.matches(note, name)) count++;
            }
            boolean on = name.equals(filter);
            TextView tab = Sheet.text(this, name.toUpperCase(Locale.ROOT) + " " + count, 11,
                    on ? Sheet.BG : Sheet.MUTED, Sheet.MONO);
            tab.setLetterSpacing(0.1f);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(Sheet.px(this, 10), Sheet.px(this, 8), Sheet.px(this, 10), Sheet.px(this, 8));
            tab.setBackground(Sheet.shape(on ? Sheet.TEXT : 0, Sheet.px(this, 8),
                    on ? 0 : Sheet.px(this, 1), Sheet.LINE));
            tab.setOnClickListener(v -> { filter = name; render(); });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (tabs.getChildCount() > 0) params.leftMargin = Sheet.px(this, 6);
            tabs.addView(tab, params);
        }
        return tabs;
    }

    private void addSaves() {
        LinearLayout list = Sheet.column(this, 10);
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note != null && Labels.matches(note, filter)) list.addView(saveRow(note));
        }
        if (list.getChildCount() == 0) {
            String empty = notes.length() == 0
                    ? "Nothing saved yet. In Instagram, YouTube or Reddit tap Share → ReelSharing."
                    : "Nothing here. Try another tab.";
            screen.add(Sheet.text(this, empty, 14, Sheet.MUTED, Sheet.BODY), 16);
            return;
        }
        screen.add(list, 14);
        TextView hint = Sheet.text(this, "Long-press a save to delete it", 11, Sheet.MUTED, Sheet.MONO);
        hint.setGravity(Gravity.CENTER);
        screen.add(hint, 12);
    }

    /** One save: a framed cover like a film negative, then words. */
    private View saveRow(JSONObject note) {
        final String id = note.optString("id");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Sheet.px(this, 10), Sheet.px(this, 10), Sheet.px(this, 12), Sheet.px(this, 10));
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 14), 0, 0));
        row.setOnClickListener(v -> NoteActivity.open(this, id));
        row.setOnLongClickListener(v -> {
            NoteActivity.confirmDelete(this, client, id, Labels.title(note), () -> load(false, false));
            return true;
        });

        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 6), Sheet.px(this, 1), Sheet.LINE));
        frame.setPadding(Sheet.px(this, 3), Sheet.px(this, 3), Sheet.px(this, 3), Sheet.px(this, 3));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 4), 0, 0));
        cover.setClipToOutline(true);
        frame.addView(cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(frame, new LinearLayout.LayoutParams(Sheet.px(this, 62), Sheet.px(this, 84)));
        Images.load(cover, Labels.cover(note), Sheet.px(this, 120));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Sheet.px(this, 14), Sheet.px(this, 2), 0, 0);

        String category = note.optString("category", "");
        String meta = Labels.platform(note.optString("platform", null))
                + (category.isEmpty() || "null".equals(category) ? "" : "  ·  " + category.toUpperCase(Locale.ROOT));
        TextView metaView = Sheet.text(this, meta, 10, Sheet.MUTED, Sheet.MONO);
        metaView.setLetterSpacing(0.1f);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(metaView);

        TextView titleView = Sheet.text(this, Labels.title(note), 16, Sheet.TEXT, Sheet.BOLD);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(0, Sheet.px(this, 4), 0, 0);
        words.addView(titleView);

        TextView status = Sheet.text(this, statusLine(note), 12, Sheet.MUTED, Sheet.MONO);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(0, Sheet.px(this, 6), 0, 0);
        words.addView(status);

        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if ("done".equals(note.optString("user_state")) || "archived".equals(note.optString("user_state"))) {
            row.setAlpha(0.55f);
        }
        return row;
    }

    /** Grey status line; only the words you should act on (NEW / FAILED / PROCESSING) are orange. */
    private static CharSequence statusLine(JSONObject note) {
        String status = note.optString("status");
        if ("failed".equals(status)) return signal("FAILED", "  ·  open to retry");
        if (Labels.inProgress(status)) {
            String detail = note.optString("status_message", "");
            return signal("PROCESSING", detail.isEmpty() || "null".equals(detail) ? "…" : "  ·  " + detail);
        }
        StringBuilder line = new StringBuilder();
        boolean fresh = "new".equals(note.optString("user_state"));
        if (fresh) line.append("● NEW  ");
        String intent = Labels.intent(note.optString("intent", null));
        if (!intent.isEmpty()) line.append(intent.toUpperCase(Locale.ROOT));
        int open = Labels.openActions(note);
        if (open > 0) line.append(line.length() > 0 ? "  ·  " : "").append(open).append(" TO DO");
        String state = note.optString("user_state");
        if ("done".equals(state) || "archived".equals(state)) {
            line.append(line.length() > 0 ? "  ·  " : "").append(Labels.state(state).toUpperCase(Locale.ROOT));
        }
        if (line.length() == 0) return "SAVED";
        return fresh ? signal("● NEW", line.substring("● NEW".length())) : line.toString();
    }

    private static CharSequence signal(String loud, String quiet) {
        android.text.SpannableString text = new android.text.SpannableString(loud + quiet);
        text.setSpan(new android.text.style.ForegroundColorSpan(Sheet.SIGNAL), 0, loud.length(), 0);
        return text;
    }

    private View miniRow(String title, String tag, String noteId) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Sheet.px(this, 14), Sheet.px(this, 12), Sheet.px(this, 14), Sheet.px(this, 12));
        row.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 12), 0, 0));
        TextView label = Sheet.text(this, title, 15, Sheet.TEXT, Sheet.BOLD);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Sheet.text(this, tag.toUpperCase(Locale.ROOT) + "  →", 10, Sheet.SIGNAL, Sheet.MONO));
        row.setOnClickListener(v -> NoteActivity.open(this, noteId));
        return row;
    }

    private boolean anyInProgress() {
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note != null && Labels.inProgress(note.optString("status"))) return true;
        }
        return false;
    }

    // ── Signed out / sign-in ───────────────────────────────────────────────

    private void showSignedOut() {
        handler.removeCallbacks(poll);
        screen.clear();
        screen.add(Sheet.label(this, "ReelSharing", Sheet.TEXT), 0);
        TextView title = Sheet.text(this, "Your saved reels,\nremembered.", 40, Sheet.TEXT, Sheet.HEAD);
        title.setLineSpacing(0, 0.95f);
        screen.add(title, 64);
        screen.add(Sheet.text(this, "Share a reel, short or post to ReelSharing and keep scrolling. "
                + "We summarise it, pull out what to do with it, and show you what's waiting "
                + "every time you open the app.", 16, Sheet.MUTED, Sheet.BODY), 14);

        String[] steps = {"01  SIGN IN ONCE", "02  SHARE → REELSHARING", "03  COME BACK HERE"};
        LinearLayout list = Sheet.column(this, 0);
        for (String step : steps) {
            TextView line = Sheet.text(this, step, 13, Sheet.TEXT, Sheet.MONO);
            line.setLetterSpacing(0.08f);
            line.setPadding(0, Sheet.px(this, 12), 0, Sheet.px(this, 12));
            list.addView(line);
            View rule = new View(this);
            rule.setBackgroundColor(Sheet.LINE);
            list.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(this, 1)));
        }
        screen.add(list, 28);
        screen.add(Sheet.button(this, "Sign in with Google", true, v -> startLogin()), 36);
        screen.add(Sheet.button(this, UpdateNotice.available(this) ? "Update available" : "Check for updates",
                false, v -> openUpdates()), 10);
    }

    private void startLogin() {
        waitingForLogin = true;
        screen.loading("Opening Google sign-in…");
        ReelClient.IO.execute(() -> {
            try {
                Uri url = client.newLogin(null);
                ui(() -> {
                    try {
                        client.setLoginOrigin(ReelClient.ORIGIN_APP);
                        startActivity(Tabs.signIn(url));
                        showWaiting();
                    } catch (RuntimeException e) {
                        waitingForLogin = false;
                        message("Couldn't open sign-in", "Make sure a browser is installed and try again.");
                    }
                });
            } catch (Exception e) {
                ui(() -> {
                    waitingForLogin = false;
                    message("Couldn't start sign-in", "Check your connection and try again.");
                });
            }
        });
    }

    private void showWaiting() {
        screen.clear();
        screen.add(Sheet.label(this, "Almost there", Sheet.SIGNAL), 0);
        screen.add(Sheet.text(this, "Finish signing in", 34, Sheet.TEXT, Sheet.HEAD), 64);
        screen.add(Sheet.text(this, "Pick your Google account and you'll land back here.",
                16, Sheet.MUTED, Sheet.BODY), 12);
        screen.add(Sheet.button(this, "Restart sign-in", true, v -> startLogin()), 32);
    }

    private void signOut() {
        screen.loading("Signing out…");
        ReelClient.IO.execute(() -> {
            client.signOut();
            ui(() -> { notes = null; recap = null; visited = false; showSignedOut(); });
        });
    }

    // ── Plumbing ───────────────────────────────────────────────────────────

    private void openUpdates() {
        startActivity(new Intent(this, UpdateActivity.class));
    }

    private void message(String title, String body) {
        screen.clear();
        screen.add(Sheet.label(this, "ReelSharing", Sheet.TEXT), 0);
        screen.add(Sheet.text(this, title, 34, Sheet.TEXT, Sheet.HEAD), 64);
        screen.add(Sheet.text(this, body, 16, Sheet.MUTED, Sheet.BODY), 12);
        screen.add(Sheet.button(this, "Try again", true, v -> start()), 32);
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(poll);
        super.onDestroy();
    }
}

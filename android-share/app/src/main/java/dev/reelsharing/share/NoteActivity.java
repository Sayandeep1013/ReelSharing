package dev.reelsharing.share;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/** One save: cover, summary, its to-dos, and what you can do with it. */
public final class NoteActivity extends Activity {
    private static final String EXTRA_ID = "note_id";
    private static final long POLL_MS = 4000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = () -> load(false);
    private ReelClient client;
    private Screen screen;
    private String noteId;
    private JSONObject note;
    private boolean openedSent;
    private boolean loading;
    private boolean paused;
    private String chips = "";   // what the collection chips said when last drawn

    /** Ask, then delete a save; {@code after} runs on the UI thread once it's gone. */
    static void confirmDelete(Activity activity, String noteId, String title, Runnable after) {
        Dialogs.show(activity, new Sheet(activity).sticker("Delete", Sheet.SIGNAL)
                .title("Delete this save?")
                .message("“" + title + "” will be removed from your vault and your memory: its to-dos, "
                        + "reminders and recap. This can't be undone.")
                .primary("Delete", () -> {
                    // Gone from the phone at once; the server catches up in the background.
                    Vault.get(activity).delete(noteId);
                    Toast.makeText(activity, "Deleted", Toast.LENGTH_SHORT).show();
                    after.run();
                })
                .secondary("Keep it", () -> { })
                .create());
    }

    static void open(Context context, String noteId) {
        if (noteId == null || noteId.isEmpty()) return;
        context.startActivity(intent(context, noteId));
    }

    static Intent intent(Context context, String noteId) {
        return new Intent(context, NoteActivity.class).putExtra(EXTRA_ID, noteId);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        screen = new Screen(this);
        noteId = getIntent().getStringExtra(EXTRA_ID);
        if (noteId == null) {
            finish();
            return;
        }
        // Open instantly: the copy from the last visit, or at least its title and cover
        // from the vault list, while the fresh one loads.
        note = Vault.get(this).note(noteId);
        if (note != null) {
            render();
        } else {
            showSkeleton(null);   // not on the phone yet (e.g. opened from a notification)
        }
        load(true);
    }

    /** The note's shape while it loads; real title and cover when the vault list has them. */
    private void showSkeleton(JSONObject row) {
        screen.clear();
        screen.add(backBar(), 0);
        String cover = row == null ? null : Labels.cover(row);
        if (cover != null) {
            FrameLayout frame = new FrameLayout(this);
            frame.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 14), Sheet.px(this, 1), Sheet.LINE));
            frame.setPadding(Sheet.px(this, 4), Sheet.px(this, 4), Sheet.px(this, 4), Sheet.px(this, 4));
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 10), 0, 0));
            image.setClipToOutline(true);
            frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(this, 230)));
            Images.load(image, cover, getResources().getDisplayMetrics().widthPixels);
            screen.add(frame, 14);
        }
        if (row != null) {
            TextView meta = Sheet.text(this, Labels.platform(row.optString("platform", null)), 11, Sheet.MUTED, Sheet.MONO);
            meta.setLetterSpacing(0.1f);
            screen.add(meta, 18);
            screen.add(Sheet.text(this, Labels.title(row), 30, Sheet.TEXT, Sheet.HEAD), 6);
        }

        LinearLayout bones = Sheet.column(this, 0);
        bones.setContentDescription("Loading this save");
        if (cover == null) bones.addView(boneAt(Sheet.bone(this, 0, 230, 14), 14));
        if (row == null) {
            bones.addView(boneAt(Sheet.bone(this, 90, 9, 3), 18));
            bones.addView(boneAt(Sheet.boneLines(this, 2, 26, 10, 180), 10));
        }
        bones.addView(boneAt(Sheet.boneLines(this, 4, 13, 10, 160), 22));
        bones.addView(boneAt(Sheet.bone(this, 70, 11, 3), 32));
        LinearLayout todos = Sheet.column(this, 8);
        todos.addView(Sheet.bone(this, 0, 48, 12));
        todos.addView(Sheet.bone(this, 0, 48, 12));
        bones.addView(boneAt(todos, 12));
        Sheet.pulse(bones);
        screen.add(bones, 0);
    }

    private View boneAt(View view, int topDp) {
        LinearLayout.LayoutParams params = Sheet.wide(this, topDp);
        ViewGroup.LayoutParams own = view.getLayoutParams();
        if (own != null && own.width > 0) params.width = own.width;
        if (own != null && own.height > 0) params.height = own.height;
        view.setLayoutParams(params);
        return view;
    }

    @Override protected void onPause() {
        handler.removeCallbacks(poll);
        paused = true;
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (note == null) return;
        if (paused) {
            // Back from a collection or another save: renames, deletes and removals made there show now.
            paused = false;
            reloadLocal();
        } else if (Labels.inProgress(note.optString("status"))) {
            handler.postDelayed(poll, POLL_MS);
        }
    }

    private void load(boolean first) {
        if (loading) return;
        loading = true;
        handler.removeCallbacks(poll);
        final Vault vault = Vault.get(this);
        ReelClient.FETCH.execute(() -> {
            try {
                vault.sync(client, false);
                JSONObject fresh = vault.note(noteId);
                String freshChips = chipsKey(vault, fresh);
                ui(() -> {
                    loading = false;
                    if (fresh == null) {
                        toast("This save was deleted.");
                        finish();
                        return;
                    }
                    // Opened on a just-shared link: it has its server id now.
                    noteId = fresh.optString("id", noteId);
                    // A rename or delete of one of its collections changes the chips, not the save.
                    if (note == null || !fresh.toString().equals(note.toString()) || !freshChips.equals(chips)) {
                        note = fresh;
                        render();
                    } else if (Labels.inProgress(note.optString("status"))) {
                        handler.postDelayed(poll, POLL_MS);
                    }
                });
            } catch (ReelClient.SignInRequired e) {
                ui(this::finish);
            } catch (Exception e) {
                ui(() -> {
                    loading = false;
                    if (note != null) {
                        // The copy on the phone is complete; keep following a save that's still processing.
                        if (Labels.inProgress(note.optString("status"))) handler.postDelayed(poll, POLL_MS * 3);
                    } else if (first) {
                        screen.clear();
                        screen.add(backBar(), 0);
                        screen.add(Sheet.text(this, "Couldn't open this save", 30, Sheet.TEXT, Sheet.HEAD), 40);
                        screen.add(Sheet.text(this, "It isn't on this phone yet and the server didn't answer. "
                                + "Try again in a few seconds.", 15, Sheet.MUTED, Sheet.BODY), 10);
                        screen.add(Sheet.button(this, "Try again", true, v -> load(true)), 28);
                    }
                });
            }
        });
    }

    /** Count an open once per visit to a finished save: feeds "never opened" resurfacing. */
    private void markOpened() {
        if (openedSent || note == null || !"done".equals(note.optString("status"))) return;
        openedSent = true;
        Vault vault = Vault.get(this);
        vault.opened(noteId);
        JSONObject local = vault.note(noteId);
        if (local != null) note = local;
    }

    private void reloadLocal() {
        JSONObject local = Vault.get(this).note(noteId);
        if (local == null) {
            // Deleted elsewhere (the website, a sync, a related save's screen).
            if (!isFinishing()) {
                toast("This save was deleted.");
                finish();
            }
            return;
        }
        note = local;
        render();
    }

    private void render() {
        markOpened();
        int scrollY = screen.scroll.getScrollY();
        screen.clear();
        screen.add(backBar(), 0);

        String cover = Labels.cover(note);
        if (cover != null) {
            FrameLayout frame = new FrameLayout(this);
            frame.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 14), Sheet.px(this, 1), Sheet.LINE));
            frame.setPadding(Sheet.px(this, 4), Sheet.px(this, 4), Sheet.px(this, 4), Sheet.px(this, 4));
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 10), 0, 0));
            image.setClipToOutline(true);
            frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(this, 230)));
            Images.load(image, cover, getResources().getDisplayMetrics().widthPixels);
            screen.add(frame, 14);
        }

        StringBuilder meta = new StringBuilder(Labels.platform(note.optString("platform", null)));
        String category = note.optString("category", "");
        if (!category.isEmpty() && !"null".equals(category)) meta.append("  ·  ").append(category.toUpperCase(Locale.ROOT));
        String length = Labels.duration(note.optDouble("duration_seconds", 0));
        if (!length.isEmpty()) meta.append("  ·  ").append(length);
        TextView metaView = Sheet.text(this, meta.toString(), 11, Sheet.MUTED, Sheet.MONO);
        metaView.setLetterSpacing(0.1f);
        screen.add(metaView, 18);

        screen.add(Sheet.text(this, Labels.title(note), 30, Sheet.TEXT, Sheet.HEAD), 6);
        View badges = badges();
        if (badges != null) screen.add(badges, 12);
        chips = chipsKey(Vault.get(this), note);
        if ("done".equals(note.optString("status"))) {
            screen.add(CollectionViews.onNote(this, noteId, note, this::reloadLocal), 14);
        }

        String status = note.optString("status");
        if (Labels.inProgress(status)) {
            String detail = note.optString("status_message", "");
            screen.add(Sheet.spinner(this, detail.isEmpty() || "null".equals(detail) ? "Processing…" : detail), 24);
            screen.add(deleteLink(), 24);
            handler.postDelayed(poll, POLL_MS);
        } else if ("failed".equals(status)) {
            addFailure();
        } else {
            addContent();
        }

        Scrolls.keep(screen.scroll, scrollY);
    }

    /** What the collection chips say; a collection renamed or deleted elsewhere changes it. */
    private static String chipsKey(Vault vault, JSONObject note) {
        StringBuilder key = new StringBuilder();
        for (String id : Vault.collectionIds(note)) {
            JSONObject c = vault.collection(id);
            key.append(id).append('=').append(c == null ? "" : CollectionViews.label(c)).append('\n');
        }
        return key.toString();
    }

    private View backBar() {
        TextView back = Sheet.text(this, "←  VAULT", 12, Sheet.TEXT, Sheet.MONO);
        back.setLetterSpacing(0.12f);
        back.setPadding(0, Sheet.px(this, 10), Sheet.px(this, 20), Sheet.px(this, 10));
        back.setContentDescription("Back to your vault");
        back.setOnClickListener(v -> finish());
        LinearLayout bar = new LinearLayout(this);
        bar.addView(back);
        return bar;
    }

    private View badges() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String intent = Labels.intent(note.optString("intent", null));
        if (!intent.isEmpty()) row.addView(badge(intent, true));
        String state = Labels.state(note.optString("user_state"));
        if (!state.isEmpty()) row.addView(badge(state, false));
        return row.getChildCount() == 0 ? null : row;
    }

    private TextView badge(String value, boolean signal) {
        TextView badge = Sheet.text(this, value.toUpperCase(Locale.ROOT), 10, signal ? Sheet.SIGNAL : Sheet.MUTED, Sheet.MONO);
        badge.setLetterSpacing(0.12f);
        badge.setPadding(Sheet.px(this, 9), Sheet.px(this, 5), Sheet.px(this, 9), Sheet.px(this, 5));
        badge.setBackground(Sheet.shape(0, Sheet.px(this, 6), Sheet.px(this, 1), signal ? Sheet.SIGNAL : Sheet.LINE));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.rightMargin = Sheet.px(this, 8);
        badge.setLayoutParams(params);
        return badge;
    }

    private void addFailure() {
        String code = note.isNull("error_code") ? null : note.optString("error_code", null);
        if (KeysActivity.isKeyProblem(code)) {
            addKeyFailure(code);
            return;
        }
        String[] why = Labels.failure(note.optString("platform"), note.optString("error_message", ""));
        screen.add(Sheet.label(this, "Couldn't process this", Sheet.SIGNAL), 26);
        screen.add(Sheet.text(this, why[0], 17, Sheet.TEXT, Sheet.BOLD), 12);
        screen.add(Sheet.text(this, why[1], 15, Sheet.MUTED, Sheet.BODY), 6);
        String original = note.optString("original_url", "");
        if (!original.isEmpty() && !"null".equals(original)) {
            screen.add(Sheet.button(this, "Retry this link", true, v -> retry()), 24);
            screen.add(Sheet.button(this, "Open original", false, v -> Tabs.open(this, original)), 10);
        }
        screen.add(deleteLink(), 18);
    }

    /** The link is saved; it only waits for an AI key that works. */
    private void addKeyFailure(String code) {
        String title;
        String button;
        if ("needs_ai_key".equals(code)) {
            title = "Saved. It needs your AI key to be summarised.";
            button = "Add your AI key";
        } else if ("ai_key_rejected".equals(code)) {
            title = "Your AI key was rejected.";
            button = "Update your key";
        } else {
            title = "The AI key hit its limit.";
            button = "Open AI keys";
        }
        screen.add(Sheet.label(this, "Waiting for an AI key", Sheet.SIGNAL), 26);
        screen.add(Sheet.text(this, title, 17, Sheet.TEXT, Sheet.BOLD), 12);
        screen.add(Sheet.text(this, note.optString("error_message", ""), 15, Sheet.MUTED, Sheet.BODY), 6);
        screen.add(Sheet.button(this, button, true, v -> KeysActivity.open(this)), 24);
        String original = note.optString("original_url", "");
        if (!original.isEmpty() && !"null".equals(original)) {
            screen.add(Sheet.button(this, "Retry this link", false, v -> retry()), 10);
        }
        screen.add(deleteLink(), 18);
    }

    private View deleteLink() {
        TextView delete = Sheet.text(this, "Delete this save", 14, Sheet.SIGNAL, Sheet.BOLD);
        delete.setGravity(Gravity.CENTER);
        delete.setPadding(0, Sheet.px(this, 12), 0, Sheet.px(this, 12));
        delete.setOnClickListener(v -> confirmDelete(this, noteId, Labels.title(note), this::finish));
        return delete;
    }

    private void addContent() {
        if ("page".equals(note.optString("evidence"))) {
            screen.add(Sheet.text(this, "Built from the post's caption and cover. The platform blocked the video itself.",
                    13, Sheet.MUTED, Sheet.MONO), 18);
        }
        String summary = note.optString("summary", "");
        if (!summary.isEmpty() && !"null".equals(summary)) {
            TextView body = Sheet.text(this, summary, 16, Sheet.TEXT, Sheet.BODY);
            body.setLineSpacing(Sheet.px(this, 3), 1f);
            screen.add(body, 20);
        }

        screen.add(Sheet.button(this, "Ask about this", false, v -> ChatActivity.about(this, noteId)), 20);
        addTodos();
        screen.add(ReminderViews.line(this, noteId, note, this::reloadLocal), 12);
        DetailBlocks.add(this, screen, note);

        JSONArray points = note.optJSONArray("key_points");
        if (points != null && points.length() > 0) {
            screen.add(Sheet.label(this, "Key points", Sheet.TEXT), 30);
            LinearLayout list = Sheet.column(this, 10);
            for (int i = 0; i < points.length(); i++) {
                String point = points.optString(i, "");
                if (point.isEmpty()) continue;
                TextView line = Sheet.text(this, "—  " + point, 15, Sheet.TEXT, Sheet.BODY);
                line.setLineSpacing(Sheet.px(this, 2), 1f);
                list.addView(line);
            }
            screen.add(list, 12);
        }

        addRelated();

        screen.add(Sheet.label(this, "Do something with it", Sheet.TEXT), 32);
        String original = note.optString("original_url", "");
        if (!original.isEmpty() && !"null".equals(original)) {
            screen.add(Sheet.button(this, "Open original", true, v -> Tabs.open(this, original)), 12);
        }
        String state = note.optString("user_state");
        boolean finished = "done".equals(state) || "archived".equals(state);
        screen.add(Sheet.button(this, finished ? "Make active again" : "Mark as done", false,
                v -> setState(finished ? "opened" : "done")), 10);
        if (!"archived".equals(state)) {
            screen.add(Sheet.button(this, "Archive", false, v -> setState("archived")), 10);
        }
        TextView web = Sheet.text(this, "Full details on the web  ↗", 13, Sheet.MUTED, Sheet.MONO);
        web.setGravity(Gravity.CENTER);
        web.setPadding(0, Sheet.px(this, 14), 0, 0);
        web.setOnClickListener(v -> Tabs.open(this, ReelClient.WEB + "/note/" + noteId));
        screen.add(web, 14);
        screen.add(deleteLink(), 6);
    }

    /** Saves that share collections or tags with this one, worked out on the phone. */
    private void addRelated() {
        JSONArray related = Vault.get(this).related(noteId, 3);
        if (related.length() == 0) return;
        screen.add(Sheet.label(this, "Related saves", Sheet.TEXT), 30);
        LinearLayout list = Sheet.column(this, 10);
        java.util.Map<String, String> names = SaveRows.names(Vault.get(this));
        for (int i = 0; i < related.length(); i++) {
            JSONObject other = related.optJSONObject(i);
            if (other != null) list.addView(SaveRows.row(this, other, names, this::reloadLocal));
        }
        screen.add(list, 12);
    }

    private void addTodos() {
        screen.add(Sheet.label(this, "To do", Sheet.TEXT), 30);
        JSONArray actions = note.optJSONArray("next_actions");
        LinearLayout list = Sheet.column(this, 8);
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject action = actions.optJSONObject(i);
            if (action == null) continue;
            final String actionId = action.optString("id");
            list.addView(Sheet.todoToggle(this, action.optString("text"), null, action.optBoolean("done"),
                    (done, revert) -> {
                        String before = note.optString("user_state");
                        Vault.get(this).setActionDone(noteId, actionId, done);
                        JSONObject local = Vault.get(this).note(noteId);
                        if (local != null) note = local;
                        if (!before.equals(note.optString("user_state"))) render(); // the last tick finishes the save
                    }, false));
        }
        if (list.getChildCount() > 0) screen.add(list, 12);

        EditText input = new EditText(this);
        input.setHint("Add a to-do…");
        input.setHintTextColor(Sheet.MUTED);
        input.setTextColor(Sheet.TEXT);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setPadding(Sheet.px(this, 14), Sheet.px(this, 12), Sheet.px(this, 14), Sheet.px(this, 12));
        input.setBackground(Sheet.shape(0, Sheet.px(this, 12), Sheet.px(this, 1), Sheet.LINE));
        input.setOnEditorActionListener((view, actionId, event) -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) return false;
            if (!Vault.get(this).addAction(noteId, text)) {
                toast("A save can hold up to 12 open to-dos. Tick one off first.");
                return true;
            }
            reloadLocal();
            return true;
        });
        screen.add(input, 10);
    }

    private void setState(String state) {
        Vault.get(this).setState(noteId, state);
        toast("archived".equals(state) ? "Archived" : "done".equals(state) ? "Marked as done ✓" : "Back in your active saves");
        if ("archived".equals(state)) finish(); else reloadLocal();
    }

    private void retry() {
        // Queued on the phone right away; it starts on the server as soon as it can be sent.
        Vault.get(this).retry(noteId);
        SyncJob.follow(getApplicationContext());
        reloadLocal();
        load(false);
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(poll);
        Dialogs.closeAll(this);
        super.onDestroy();
    }
}

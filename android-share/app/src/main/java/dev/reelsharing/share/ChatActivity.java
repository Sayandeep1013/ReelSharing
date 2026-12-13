package dev.reelsharing.share;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Ask your saves (docs/ai-chat.md): answers from what you saved, and does things with it. */
public final class ChatActivity extends Activity implements Chat.Listener, ChatViews.Host {
    static final String EXTRA_CHAT = "chat_id";
    static final String EXTRA_NOTE = "note_id";
    /** Start a new chat even if one was used a moment ago. */
    static final String EXTRA_NEW = "new_chat";
    /** Ask this at once (a suggestion pressed on the Ask tab). */
    static final String EXTRA_ASK = "ask";
    /** Put this in the message box and wait for the rest. */
    static final String EXTRA_TYPE = "type";
    private static final long SAME_CHAT_MS = 60 * 60_000L;   // coming back within an hour goes on with the last chat
    private static final int MAX_QUESTION = 2000;
    /** What can be typed after "@", and the model it stands for. */
    private static final String[][] NAMES = {{"groq", "groq"}, {"gemini", "gemini"}, {"haiku", "anthropic"},
            {"sonnet", "anthropic_better"}, {"openai", "openai"}, {"openrouter", "openrouter"}, {"mistral", "mistral"}};

    private ReelClient client;
    private ChatStore store;
    private Screen screen;
    private String chatId;
    private String noteId;       // the save the next question is about
    private String choice;       // a model for the next question only
    private EditText input;
    private TextView send;
    private TextView model;
    /** Messages already drawn: a redraw springs in only the new ones. */
    private final Motion.Arrivals arrivals = new Motion.Arrivals();
    private LinearLayout chips;  // the save it's about, or model names while typing "@"
    private TextView liveStatus;
    private LinearLayout about;   // "Talking about" and the covers of the saves the last answer was about
    private TextView heading;     // the chat's name in the header: its first question
    private TextView liveText;

    /** A new chat about one save. */
    static void about(Context context, String noteId) {
        context.startActivity(new Intent(context, ChatActivity.class).putExtra(EXTRA_NOTE, noteId));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        if (!client.hasSession()) {
            finish();
            return;
        }
        store = new ChatStore(this);
        chatId = state != null ? state.getString("chat") : getIntent().getStringExtra(EXTRA_CHAT);
        noteId = state != null ? state.getString("note") : getIntent().getStringExtra(EXTRA_NOTE);
        if (chatId == null && noteId == null && !getIntent().getBooleanExtra(EXTRA_NEW, false)) {
            List<ChatStore.Summary> chats = store.chats();
            if (!chats.isEmpty() && System.currentTimeMillis() - chats.get(0).at < SAME_CHAT_MS) chatId = chats.get(0).id;
        }
        if (chatId == null) chatId = UUID.randomUUID().toString();
        screen = new Screen(this, header(), footer());
        if (state != null) input.setText(state.getString("typed", ""));
        render(true);
        if (state == null) startWith(getIntent().getStringExtra(EXTRA_ASK), getIntent().getStringExtra(EXTRA_TYPE));
        fetchMessages();
        fetchSettings();
        Chat.prepare(getApplicationContext());
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("chat", chatId);
        state.putString("note", noteId);
        if (input != null) state.putString("typed", input.getText().toString());
    }

    @Override protected void onResume() {
        super.onResume();
        if (store == null) return;
        Chat.listen(this);
        // Asked on the website or another phone: bring it here.
        ChatSync.soon(this, () -> { if (!isDestroyed() && Chat.live == null) render(false); });
        // Asked, then the app was closed before the answer came: fetch it now.
        if (Chat.live == null) {
            List<ChatStore.Message> messages = store.messages(chatId);
            ChatStore.Message last = messages.isEmpty() ? null : messages.get(messages.size() - 1);
            if (last != null && ChatStore.ASKING.equals(last.state)) Chat.resume(this, last.id);
        }
        render(false);
        paintModel();
    }

    @Override protected void onPause() {
        Chat.unlisten(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }

    // ── Bars ───────────────────────────────────────────────────────────────

    private View header() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        // As in the mockup: back, then the chat's question as its name. New chat and the rest are under "⋯".
        bar.addView(Icons.button(this, "arrow-left", "Back", v -> finish()),
                new LinearLayout.LayoutParams(Sheet.px(this, 44), Sheet.px(this, 44)));
        heading = Sheet.text(this, "", 25, Sheet.TEXT, Sheet.HEAD);
        heading.setSingleLine(true);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.setPadding(Sheet.px(this, 6), 0, Sheet.px(this, 4), 0);
        bar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        View[] menu = new View[1];
        menu[0] = Icons.button(this, "ellipsis", "Menu", v -> menu(menu[0]));
        bar.addView(menu[0]);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Sheet.BG);
        box.addView(bar);
        about = new LinearLayout(this);
        about.setGravity(Gravity.CENTER_VERTICAL);
        about.setPadding(0, Sheet.px(this, 2), 0, Sheet.px(this, 8));
        about.setVisibility(View.GONE);
        box.addView(about);
        return box;
    }

    /** The saves the last answer was about, as small covers under the header: what "it" means now. */
    private void paintAbout(List<ChatStore.Message> messages) {
        if (about == null) return;
        about.removeAllViews();
        JSONArray saves = null;
        for (int i = messages.size() - 1; i >= 0 && saves == null; i--) {
            ChatStore.Message m = messages.get(i);
            if (!m.mine()) saves = m.data.optJSONArray("saves");
        }
        int shown = 0;
        StringBuilder names = new StringBuilder();
        for (int i = 0; saves != null && i < saves.length() && shown < 4; i++) {
            JSONObject save = saves.optJSONObject(i);
            String id = save == null ? "" : save.optString("id");
            JSONObject note = id.isEmpty() ? null : Vault.get(this).note(id);
            if (note == null) continue;
            if (shown == 0) {
                TextView label = Sheet.text(this, "Talking about", 13, Sheet.MUTED, Sheet.BODY);
                label.setPadding(0, 0, Sheet.px(this, 8), 0);
                about.addView(label);
            }
            android.widget.ImageView cover = new android.widget.ImageView(this);
            cover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 5), 0, 0));
            cover.setClipToOutline(true);
            String url = Labels.cover(note);
            if (url != null) Images.load(cover, url, Sheet.px(this, 40));
            cover.setContentDescription(Labels.title(note));
            cover.setOnClickListener(v -> NoteActivity.open(this, id));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Sheet.px(this, 26), Sheet.px(this, 34));
            p.rightMargin = Sheet.px(this, 6);
            about.addView(cover, p);
            names.append(shown == 0 ? "" : ", ").append(Labels.title(note));
            shown++;
        }
        about.setContentDescription(shown == 0 ? null : "Talking about " + names);
        about.setVisibility(shown == 0 ? View.GONE : View.VISIBLE);
    }

    /** Up to three next questions under the last answer (made by rules on the server, in data.next). */
    private View nextQuestions(ChatStore.Message answer) {
        JSONArray next = answer.data.optJSONArray("next");
        if (next == null || next.length() == 0) return null;
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < next.length() && i < 3; i++) {
            String q = next.optString(i, "").trim();
            if (q.isEmpty()) continue;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Sheet.px(this, 9), 0, Sheet.px(this, 9));
            row.addView(Icons.view(this, "corner-down-right", Sheet.SIGNAL, 18), new LinearLayout.LayoutParams(Sheet.px(this, 18), Sheet.px(this, 18)));
            TextView words = Sheet.text(this, q, 15, Sheet.TEXT, Sheet.BODY);
            words.setPadding(Sheet.px(this, 11), 0, 0, 0);
            row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.setContentDescription("Ask: " + q);
            row.setOnClickListener(v -> ask(q));
            Motion.pressRow(row);
            list.addView(row);
        }
        return list.getChildCount() == 0 ? null : list;
    }

    private void menu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 5, 0, "New chat");
        menu.getMenu().add(0, 6, 1, "Who answers this question");
        menu.getMenu().add(0, 1, 2, "Earlier chats");
        menu.getMenu().add(0, 2, 3, "What I know about you");
        menu.getMenu().add(0, 3, 4, "Chat settings");
        menu.getMenu().add(0, 4, 5, "AI keys");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 5) newChat();
            else if (item.getItemId() == 6) pickModel();
            else if (item.getItemId() == 1) startActivity(new Intent(this, ChatsActivity.class));
            else if (item.getItemId() == 2) startActivity(new Intent(this, MemoryActivity.class));
            else if (item.getItemId() == 3) startActivity(new Intent(this, ChatSettingsActivity.class));
            else KeysActivity.open(this);
            return true;
        });
        menu.show();
    }

    private View footer() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Sheet.BG);

        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        strip.addView(chips);
        box.addView(strip);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.BOTTOM);
        row.setPadding(Sheet.px(this, 17), Sheet.px(this, 6), Sheet.px(this, 6), Sheet.px(this, 6));
        row.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 16), 0, 0));
        LinearLayout typing = new LinearLayout(this);
        typing.setOrientation(LinearLayout.VERTICAL);
        input = new EditText(this);
        input.setHint("Ask your saves");
        input.setHintTextColor(Sheet.MUTED);
        input.setTextColor(Sheet.TEXT);
        input.setTextSize(15);
        input.setBackground(null);
        input.setPadding(0, Sheet.px(this, 10), 0, Sheet.px(this, 10));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMaxLines(5);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_QUESTION)});
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                paintSend();
                paintChips();
            }
        });
        typing.addView(input);
        model = ChatViews.mono(this, "", Sheet.MUTED);
        model.setPadding(0, Sheet.px(this, 8), Sheet.px(this, 12), Sheet.px(this, 8));
        model.setOnClickListener(v -> pickModel());
        typing.addView(model, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(typing, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        send = Sheet.text(this, "", 1, Sheet.BG, Sheet.BOLD);
        send.setGravity(Gravity.CENTER_HORIZONTAL);
        send.setPadding(0, Sheet.px(this, 10), 0, 0);
        send.setContentDescription("Send");
        send.setOnClickListener(v -> ask(input.getText().toString()));
        Motion.press(send, 0.88f);
        row.addView(send, new LinearLayout.LayoutParams(Sheet.px(this, 42), Sheet.px(this, 42)));
        box.addView(row, Sheet.wide(this, 0));
        paintSend();
        paintChips();
        return box;
    }

    private void paintSend() {
        if (send == null) return;
        boolean ready = Chat.live == null && !input.getText().toString().trim().isEmpty();
        // Orange square with an arrow, as in the mockup; it dims while there's nothing to send.
        send.setBackground(Sheet.shape(Sheet.SIGNAL, Sheet.px(this, 12), 0, 0));
        android.graphics.drawable.Drawable arrow = Icons.drawable(this, "arrow-up", Sheet.BG);
        arrow.setBounds(0, 0, Sheet.px(this, 22), Sheet.px(this, 22));
        send.setCompoundDrawables(null, arrow, null, null);
        send.setAlpha(ready ? 1f : 0.45f);
    }

    private void paintModel() {
        if (model == null) return;
        JSONObject one = choice == null ? null : modelById(choice);
        model.setText((one == null ? "AUTOMATIC" : one.optString("name").toUpperCase(Locale.ROOT) + ", THIS QUESTION") + "  ▾");
        model.setTextColor(one == null ? Sheet.MUTED : Sheet.SIGNAL);
        // Only shown once a model is picked for this question (from "⋯" or by typing @); the mockup's box is bare.
        model.setVisibility(one == null ? View.GONE : View.VISIBLE);
        model.setContentDescription("Model: " + (one == null ? "automatic" : one.optString("name")));
    }

    /** Model names while "@…" is being typed; otherwise the save the question is about. */
    private void paintChips() {
        if (chips == null) return;
        chips.removeAllViews();
        String part = ChatText.mention(input.getText().toString());
        if (part != null) {
            for (String[] name : NAMES) {
                JSONObject known = modelById(name[1]);
                if (!name[0].startsWith(part) || (known != null && "missing".equals(known.optString("key")))) continue;
                chips.addView(CollectionViews.chip(this, "@" + name[0], false, v -> {
                    input.setText("@" + name[0] + " ");
                    input.setSelection(input.getText().length());
                }));
            }
        } else if (noteId != null) {
            JSONObject note = Vault.get(this).note(noteId);
            String title = note == null ? "this save" : CollectionViews.shorten(Labels.title(note), 30);
            TextView chip = CollectionViews.chip(this, "About “" + title + "”   ✕", false, v -> {
                noteId = null;
                paintChips();
            });
            chip.setMaxWidth(Sheet.px(this, 320));
            chip.setContentDescription("Asking about " + title + ". Tap to ask about all saves.");
            chips.addView(chip);
        }
        chips.setPadding(0, 0, 0, chips.getChildCount() > 0 ? Sheet.px(this, 8) : 0);
    }

    // ── Asking ─────────────────────────────────────────────────────────────

    private void startWith(String asked, String typed) {
        if (asked != null && !asked.trim().isEmpty()) {
            input.post(() -> ask(asked));   // once Chat is ready to listen
        } else if (typed != null) {
            input.setText(typed);
            input.setSelection(typed.length());
            input.requestFocus();
            getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
    }

    private void ask(String typed) {
        String text = typed.trim();
        if (text.isEmpty() || Chat.live != null) return;
        Chat.ask(this, chatId, text, noteId, choice);
        input.setText("");
        noteId = null;    // later questions know what the last answer was about
        choice = null;
        paintModel();
        paintChips();
        render(true);
    }

    @Override public void retry(ChatStore.Message question) {
        Chat.resume(this, question.id);
        render(true);
    }

    @Override public void askAgain(ChatStore.Message answer) {
        ChatStore.Message question = null;
        for (ChatStore.Message m : store.messages(chatId)) {
            if (m.id.equals(answer.id)) break;
            if (m.mine()) question = m;
        }
        if (question == null || Chat.live != null) return;
        String about = question.data.optString("note_id");
        Chat.ask(this, chatId, question.text, about.isEmpty() ? null : about, null);
        render(true);
    }

    @Override public void redraw() {
        if (!isDestroyed()) render(false);
    }

    @Override public void onChat(String id, boolean finished) {
        if (!id.equals(chatId)) {
            if (finished) paintSend();
            return;
        }
        if (finished || liveText == null || Chat.live == null) {
            render(false);
            return;
        }
        boolean follow = atBottom();
        paintLive();
        if (follow) toBottom();
    }

    private void paintLive() {
        Chat.Live live = Chat.live;
        liveStatus.setText("●  " + live.status.toUpperCase(Locale.getDefault()));
        String words = ChatText.live(live.text.toString());
        liveText.setText(ChatText.style(words).text);
        liveText.setVisibility(words.isEmpty() ? View.GONE : View.VISIBLE);
        liveStatus.setVisibility(words.isEmpty() ? View.VISIBLE : View.GONE);
    }

    // ── Drawing ────────────────────────────────────────────────────────────

    private void render(boolean end) {
        boolean follow = end || atBottom();
        int y = screen.scroll.getScrollY();
        boolean wasLive = liveText != null;   // an answer that was already streaming in shouldn't fade in again
        screen.clear();
        liveStatus = null;
        liveText = null;
        List<ChatStore.Message> messages = store.messages(chatId);
        paintSend();
        paintHeading(messages);
        if (messages.isEmpty()) {
            paintAbout(messages);
            empty();
            arrivals.drawn();
            return;
        }
        for (ChatStore.Message m : messages) {
            if (!m.mine()) {
                View answer = ChatViews.answer(this, m, this);
                screen.add(answer, 14);
                if (arrivals.isNew(m.id) && !wasLive) Motion.arrive(answer, 0);
                continue;
            }
            View question = ChatViews.question(this, m);
            screen.add(question, screen.column.getChildCount() == 0 ? 0 : 18);
            if (arrivals.isNew(m.id)) Motion.arrive(question, 0);
            if (Chat.live != null && Chat.live.questionId.equals(m.id)) {
                liveStatus = ChatViews.mono(this, "", Sheet.MUTED);
                Sheet.pulse(liveStatus);
                screen.add(liveStatus, 18);
                if (arrivals.isNew("live:" + m.id)) Motion.arrive(liveStatus, 1);
                liveText = ChatViews.body(this);
                screen.add(liveText, 0);
                paintLive();
            } else if (!m.state.isEmpty()) {
                View failure = ChatViews.failure(this, m, this);
                screen.add(failure, 18);
                if (arrivals.isNew("failed:" + m.id + ":" + m.state)) Motion.arrive(failure, 0);
            }
        }
        ChatStore.Message last = messages.get(messages.size() - 1);
        if (!last.mine() && Chat.live == null) {
            View next = nextQuestions(last);
            if (next != null) {
                // The follow-ups wait at the bottom, just above the box, as in the mockup.
                screen.column.addView(new View(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
                screen.add(next, 14);
                if (arrivals.isNew("next:" + last.id)) {
                    if (next instanceof ViewGroup) Motion.cascade((ViewGroup) next);
                    else Motion.arrive(next, 1);
                }
            }
        }
        arrivals.drawn();
        paintAbout(messages);
        if (follow) toBottom(); else Scrolls.keep(screen.scroll, y);
    }

    /** The header's name: the chat's own title if it was renamed, else its first question. */
    private void paintHeading(List<ChatStore.Message> messages) {
        if (heading == null) return;
        String name = "";
        for (ChatStore.Summary s : store.chats()) if (s.id.equals(chatId)) name = s.title;
        if (name == null || name.isEmpty()) for (ChatStore.Message m : messages) if (m.mine()) { name = m.text; break; }
        heading.setText(name == null ? "" : name.replace('\n', ' '));
        if (input != null) input.setHint(messages.isEmpty() ? "Ask your saves" : "Ask a follow-up");
    }

    /** Nothing asked yet: what this can do, as questions about the user's own saves. */
    private void empty() {
        screen.add(Sheet.text(this, noteId == null ? "Ask your saves" : "Ask about this save", 34, Sheet.TEXT, Sheet.HEAD), 24);
        screen.add(Sheet.text(this, "Find a reel, ask what was in it, or have something done: a to-do, a reminder, a collection.",
                16, Sheet.MUTED, Sheet.BODY), 10);
        LinearLayout list = Sheet.column(this, 10);
        for (String idea : ideas()) {
            TextView row = Sheet.text(this, idea, 15, Sheet.TEXT, Sheet.BODY);
            row.setPadding(Sheet.px(this, 16), Sheet.px(this, 13), Sheet.px(this, 16), Sheet.px(this, 13));
            row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 14), 0, 0));
            row.setOnClickListener(v -> ask(idea));
            list.addView(row);
        }
        screen.add(list, 26);
    }

    private List<String> ideas() {
        List<String> out = new ArrayList<>();
        if (noteId != null) {
            out.add("What are the main points?");
            out.add("List everything it names, with a short description of each");
            out.add("Add the useful steps from this to my to-dos");
            return out;
        }
        JSONArray notes = Vault.get(this).notes();
        Map<String, Integer> topics = new HashMap<>();
        String latest = null;
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null || !"done".equals(note.optString("status"))) continue;
            if (latest == null) latest = CollectionViews.shorten(Labels.title(note), 50);
            for (String topic : Labels.topics(note)) {
                Integer n = topics.get(topic);
                topics.put(topic, n == null ? 1 : n + 1);
            }
        }
        String top = null;
        for (Map.Entry<String, Integer> t : topics.entrySet()) {
            if (top == null || t.getValue() > topics.get(top)) top = t.getKey();
        }
        if (top != null) out.add("List the main ideas across all my saves on " + top);
        if (latest != null) out.add("What was “" + latest + "” about?");
        out.add("What's still open on my to-dos?");
        if (latest != null) out.add("Remind me about “" + latest + "” tomorrow at 9");
        return out;
    }

    private boolean atBottom() {
        ScrollView scroll = screen.scroll;
        return scroll.getScrollY() + scroll.getHeight() >= screen.column.getHeight() - Sheet.px(this, 80);
    }

    private void toBottom() {
        screen.scroll.post(() -> screen.scroll.scrollTo(0, screen.column.getHeight()));
    }

    private void newChat() {
        chatId = UUID.randomUUID().toString();
        noteId = null;
        paintChips();
        render(false);
    }

    // ── From the server ────────────────────────────────────────────────────

    private void fetchMessages() {
        String id = chatId;
        // A chat that only exists here so far has nothing to fetch.
        if (getIntent().getStringExtra(EXTRA_CHAT) == null && store.messages(id).isEmpty()) return;
        ReelClient.FETCH.execute(() -> {
            try {
                JSONArray messages = client.chat(new JSONObject().put("action", "messages").put("id", id)).optJSONArray("messages");
                if (store.merge(id, messages)) {
                    runOnUiThread(() -> { if (!isDestroyed() && id.equals(chatId)) render(true); });
                }
            } catch (Exception e) {
                android.util.Log.w("ReelSharing", "Chat: showing the phone's copy: " + e.getMessage());
            }
        });
    }

    private void fetchSettings() {
        ReelClient.FETCH.execute(() -> {
            try {
                JSONObject fresh = client.chat(new JSONObject().put("action", "settings"));
                Chat.rememberSettings(this, fresh);
                runOnUiThread(() -> { if (!isDestroyed()) paintModel(); });
            } catch (Exception ignored) {
                // The names from last time do.
            }
        });
    }

    private JSONObject modelById(String id) {
        JSONObject settings = Chat.settings(this);
        JSONArray models = settings == null ? null : settings.optJSONArray("models");
        for (int i = 0; models != null && i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m != null && id.equals(m.optString("id"))) return m;
        }
        return null;
    }

    private void pickModel() {
        JSONObject settings = Chat.settings(this);
        if (settings == null) {
            Toast.makeText(this, "Still loading your models. Try again in a moment.", Toast.LENGTH_SHORT).show();
            fetchSettings();
            return;
        }
        ChatSettingsActivity.pick(this, "For this question", settings, choice, picked -> {
            choice = picked;
            paintModel();
        });
    }
}

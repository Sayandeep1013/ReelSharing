package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Settings → AI keys (docs/byok.md). Every save runs on AI: the first few on the app's
 * keys, after that on the user's own free Groq key. A key is typed here, checked by the
 * server with the provider and kept in Supabase Vault; the phone never stores it and the
 * server only ever sends back its last 4 characters.
 */
public final class KeysActivity extends Activity {
    private static final String PREFS = "ai";
    private static final String OVERVIEW = "overview";

    private ReelClient client;
    private Screen screen;
    private JSONObject overview;
    private String busy;    // provider being saved or removed
    private JSONObject chatView;      // the chat function's settings answer: holds the saving picks
    private boolean settingsFailed;
    private boolean loadedFresh;      // chatView came from the server this visit, not the cache
    private int sending;

    /** An edit to a copy of the chat settings. */
    private interface Change {
        void to(JSONObject settings) throws JSONException;
    }

    /** An edit to one saving list. */
    private interface ListEdit {
        void to(List<JSONObject> picks) throws JSONException;
    }

    static void open(Context context) {
        context.startActivity(new Intent(context, KeysActivity.class));
    }

    /** The last overview seen, so the vault can show "N free reels left" without waiting. */
    static JSONObject cached(Context context) {
        String saved = context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(OVERVIEW, null);
        try {
            return saved == null ? null : new JSONObject(saved);
        } catch (Exception e) {
            return null;
        }
    }

    static void remember(Context context, JSONObject value) {
        SharedPreferences.Editor prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        if (value == null) prefs.remove(OVERVIEW); else prefs.putString(OVERVIEW, value.toString());
        prefs.apply();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        screen = new Screen(this);
        overview = cached(this);
        chatView = Chat.settings(this);
        if (overview != null) render(); else screen.loading("Checking your AI keys…");
        load();
    }

    @Override protected void onResume() {
        super.onResume();
        sendSettings(null);   // picks may have changed in chat settings meanwhile
    }

    private void load() {
        ReelClient.FETCH.execute(() -> {
            try {
                JSONObject fresh = client.aiOverview();
                remember(this, fresh);
                runOnUiThread(() -> {
                    overview = fresh;
                    render();
                });
            } catch (ReelClient.SignInRequired e) {
                runOnUiThread(this::finish);
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (overview == null) showError();
                    else toast("Offline. Showing what was saved last time.");
                });
            }
        });
    }

    private void showError() {
        screen.clear();
        screen.add(backBar(), 0);
        screen.add(Sheet.text(this, "Couldn't load your AI keys.", 20, Sheet.TEXT, Sheet.HEAD), 28);
        screen.add(Sheet.text(this, "Check your connection. The server may also be waking up.",
                15, Sheet.MUTED, Sheet.BODY), 8);
        screen.add(Sheet.button(this, "Try again", true, v -> {
            screen.loading("Checking your AI keys…");
            load();
        }), 22);
    }

    private void render() {
        int y = screen.scroll.getScrollY();
        screen.clear();
        screen.add(backBar(), 0);
        screen.add(Sheet.text(this, "AI keys", 30, Sheet.TEXT, Sheet.HEAD), 18);

        JSONObject free = overview.optJSONObject("free_reels");
        int limit = free == null ? 5 : free.optInt("limit", 5);
        int left = free == null ? 0 : free.optInt("left", 0);
        String mode = overview.optString("mode", "none");
        screen.add(Sheet.text(this, "Each save is read, listened to and summarised by AI. Your first " + limit
                + " reels run on ReelSharing's keys. After that you add your own key. Groq's is free"
                + " and takes a minute to make.", 15, Sheet.MUTED, Sheet.BODY), 10);

        TextView status = Sheet.text(this, statusLine(mode, left, limit), 12,
                "none".equals(mode) ? Sheet.SIGNAL : Sheet.TEXT, Sheet.MONO);
        status.setLetterSpacing(0.08f);
        screen.add(status, 18);

        JSONArray keys = overview.optJSONArray("keys");
        for (int i = 0; keys != null && i < keys.length(); i++) {
            JSONObject key = keys.optJSONObject(i);
            if (key != null && !forChat(key)) screen.add(card(key), i == 0 ? 22 : 14);
        }
        boolean first = true;
        for (int i = 0; keys != null && i < keys.length(); i++) {
            JSONObject key = keys.optJSONObject(i);
            if (key == null || !forChat(key)) continue;
            if (first) {
                screen.add(Sheet.label(this, "Only for the chat", Sheet.TEXT), 36);
                screen.add(Sheet.text(this, "The chat uses the models you pick for each key. With more keys it can go on when"
                        + " one reaches its limit. Paid ones are used only after you set a monthly limit.",
                        15, Sheet.MUTED, Sheet.BODY), 10);
                screen.add(Sheet.button(this, "Chat settings", false,
                        v -> startActivity(new Intent(this, ChatSettingsActivity.class))), 14);
                first = false;
            }
            screen.add(card(key), 14);
        }
        renderSaving();
        screen.add(Sheet.text(this, "Your keys are checked with the provider, then stored encrypted on the"
                + " ReelSharing server. They never come back to this phone or the website, only their last"
                + " 4 characters.", 12, Sheet.MUTED, Sheet.MONO), 22);
        Scrolls.keep(screen.scroll, y);
    }

    private static String statusLine(String mode, int left, int limit) {
        if ("own".equals(mode)) return "● USING YOUR OWN KEYS";
        if ("free".equals(mode)) return "● " + left + " OF " + limit + " FREE REELS LEFT";
        return "● FREE REELS USED UP · ADD A GROQ KEY TO KEEP SAVING";
    }

    private static boolean forChat(JSONObject key) {
        return "chat".equals(key.optString("group"));
    }

    private View card(JSONObject key) {
        final String provider = key.optString("provider");
        boolean set = key.optBoolean("set");
        String keyStatus = key.optString("status", "");

        LinearLayout card = Sheet.column(this, 0);
        int pad = Sheet.px(this, 16);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 14), Sheet.px(this, 1), Sheet.LINE));

        String required = key.optBoolean("required") ? "REQUIRED" : "OPTIONAL";
        TextView tag = Sheet.text(this, required, 10, key.optBoolean("required") ? Sheet.SIGNAL : Sheet.MUTED, Sheet.MONO);
        tag.setLetterSpacing(0.12f);
        card.addView(tag);
        card.addView(Sheet.text(this, key.optString("label", provider), 18, Sheet.TEXT, Sheet.BOLD), Sheet.wide(this, 4));
        card.addView(Sheet.text(this, key.optString("purpose"), 14, Sheet.MUTED, Sheet.BODY), Sheet.wide(this, 4));

        String state;
        int stateColor = Sheet.TEXT;
        if (!set) {
            state = "NOT SET";
            stateColor = Sheet.MUTED;
        } else if ("invalid".equals(keyStatus)) {
            state = "•••• " + key.optString("last4") + " · REJECTED";
            stateColor = Sheet.SIGNAL;
        } else if ("limited".equals(keyStatus)) {
            state = "•••• " + key.optString("last4") + " · LIMIT REACHED";
            stateColor = Sheet.SIGNAL;
        } else {
            state = "•••• " + key.optString("last4") + " · WORKING";
        }
        TextView stateView = Sheet.text(this, state, 12, stateColor, Sheet.MONO);
        stateView.setLetterSpacing(0.08f);
        card.addView(stateView, Sheet.wide(this, 12));
        String lastError = key.optString("last_error", "");
        if (set && !lastError.isEmpty() && !"null".equals(lastError)) {
            card.addView(Sheet.text(this, lastError, 13, Sheet.MUTED, Sheet.BODY), Sheet.wide(this, 4));
        }

        boolean working = provider.equals(busy);
        EditText input = new EditText(this);
        input.setHint(set ? "Paste a new key to replace it" : "Paste your key");
        input.setHintTextColor(Sheet.MUTED);
        input.setTextColor(Sheet.TEXT);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setEnabled(!working);
        int inset = Sheet.px(this, 12);
        input.setPadding(inset, inset, inset, inset);
        input.setBackground(Sheet.shape(Sheet.BG, Sheet.px(this, 10), Sheet.px(this, 1), Sheet.LINE));
        card.addView(input, Sheet.wide(this, 14));

        TextView save = Sheet.button(this, working ? "Checking key…" : (set ? "Replace key" : "Save key"), true,
                v -> save(key, input));
        save.setEnabled(!working);
        card.addView(save, Sheet.wide(this, 10));
        input.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_DONE) save(key, input);
            return false;
        });

        LinearLayout links = new LinearLayout(this);
        links.setOrientation(LinearLayout.HORIZONTAL);
        TextView get = link(key.optBoolean("paid") ? "Get a key ↗" : "Get a free key ↗", Sheet.TEXT);
        get.setOnClickListener(v -> Tabs.open(this, key.optString("get_key_url")));
        links.addView(get);
        if (set) {
            TextView remove = link("Remove", Sheet.SIGNAL);
            remove.setGravity(Gravity.END);
            remove.setOnClickListener(v -> confirmRemove(provider, key.optString("label", provider)));
            links.addView(remove, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        card.addView(links, Sheet.wide(this, 6));
        return card;
    }

    private TextView link(String value, int color) {
        TextView link = Sheet.text(this, value, 14, color, Sheet.BOLD);
        link.setPadding(0, Sheet.px(this, 10), Sheet.px(this, 12), Sheet.px(this, 6));
        return link;
    }

    private void save(JSONObject card, EditText input) {
        String provider = card.optString("provider");
        String saved = card.optBoolean("paid") ? "Key saved. Pick its models and set a monthly limit to use it."
                : forChat(card) ? "Key saved. Pick its models to use it." : "Key saved. New saves use it.";
        String key = input.getText().toString().trim();
        if (key.isEmpty() || busy != null) {
            if (key.isEmpty()) toast("Paste the key first.");
            return;
        }
        input.setText("");   // the key leaves the screen right away; it lives only in this request
        busy = provider;
        render();
        ReelClient.FETCH.execute(() -> {
            String message;
            JSONObject fresh = null;
            try {
                fresh = client.saveAiKey(provider, key);
                message = saved;
            } catch (ReelClient.ApiError e) {
                message = e.detail.isEmpty() ? "Couldn't save the key (HTTP " + e.status + ")." : e.detail;
            } catch (ReelClient.SignInRequired e) {
                message = "Sign in again, then add the key.";
            } catch (Exception e) {
                message = "Couldn't reach ReelSharing. Check your connection and try again.";
            }
            JSONObject result = fresh;
            String said = message;
            ui(() -> {
                busy = null;
                if (result != null) {
                    overview = result;
                    remember(this, result);
                }
                render();
                toast(said);
                if (result != null) {
                    sendSettings(null);   // the new key's state, and any picks it kept
                    offerPicks(provider, card.optString("label", provider));
                }
            });
        });
    }

    private void confirmRemove(String provider, String label) {
        new Sheet(this)
                .title("Remove your " + label + " key?")
                .message("It's deleted from the server. Features that need it stop until you add a key again.")
                .primary("Remove", () -> remove(provider))
                .secondary("Keep it", () -> { })
                .create().show();
    }

    private void remove(String provider) {
        busy = provider;
        render();
        ReelClient.FETCH.execute(() -> {
            JSONObject fresh = null;
            try {
                fresh = client.deleteAiKey(provider);
            } catch (Exception ignored) {
                // Shown below.
            }
            JSONObject result = fresh;
            ui(() -> {
                busy = null;
                if (result != null) {
                    overview = result;
                    remember(this, result);
                    sendSettings(null);
                }
                render();
                toast(result != null ? "Key removed." : "Couldn't remove it. Try again.");
            });
        });
    }

    private View backBar() {
        TextView back = Sheet.text(this, "←  VAULT", 12, Sheet.TEXT, Sheet.MONO);
        back.setLetterSpacing(0.12f);
        back.setPadding(0, Sheet.px(this, 10), Sheet.px(this, 20), Sheet.px(this, 10));
        back.setContentDescription("Back");
        back.setOnClickListener(v -> finish());
        LinearLayout bar = new LinearLayout(this);
        bar.addView(back);
        return bar;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }

    // ── Saving reels: which models write the notes and read the frames (docs/model-picking.md) ──

    private JSONObject chatSettings() {
        return chatView == null ? null : chatView.optJSONObject("settings");
    }

    /** A saved key the server will use (one at its limit still counts: it comes back). */
    private boolean working(String provider) {
        JSONArray keys = overview == null ? null : overview.optJSONArray("keys");
        for (int i = 0; keys != null && i < keys.length(); i++) {
            JSONObject key = keys.optJSONObject(i);
            if (key != null && provider.equals(key.optString("provider"))) {
                return key.optBoolean("set") && !"invalid".equals(key.optString("status", ""));
            }
        }
        return false;
    }

    private void renderSaving() {
        JSONObject settings = chatSettings();
        if (settings != null && !settings.has("saving") && loadedFresh) return;   // an older server: nothing to pick
        screen.add(Sheet.label(this, "Saving reels", Sheet.TEXT), 36);
        screen.add(Sheet.text(this, "On your own keys, these models write each reel's notes and read its frames."
                + " They're tried in order: when one reaches its limit, the next takes over. Listening to the"
                + " sound always runs on your Groq key.", 15, Sheet.MUTED, Sheet.BODY), 10);
        if (settings == null || !settings.has("saving")) {
            if (settingsFailed) {
                screen.add(Sheet.text(this, "Couldn't load these. Check your connection.", 14, Sheet.TEXT, Sheet.BODY), 14);
                screen.add(Sheet.button(this, "Try again", false, v -> {
                    settingsFailed = false;
                    render();
                    sendSettings(null);
                }), 10);
            } else {
                screen.add(Sheet.text(this, "Loading…", 13, Sheet.MUTED, Sheet.MONO), 14);
            }
            return;
        }
        JSONObject saving = settings.optJSONObject("saving");
        JSONObject limits = settings.optJSONObject("limits");
        int max = chatView.optInt("max_save_picks", ModelPicker.MAX_SAVE_PICKS);
        savingList("text", "Writes summaries", saving == null ? null : saving.optJSONArray("text"), limits, max);
        savingList("vision", "Reads frames", saving == null ? null : saving.optJSONArray("vision"), limits, max);
    }

    private void savingList(String kind, String title, JSONArray picks, JSONObject limits, int max) {
        int count = picks == null ? 0 : picks.length();
        boolean summaries = "text".equals(kind);
        screen.add(Sheet.text(this, title, 17, Sheet.TEXT, Sheet.BOLD), 22);
        if (count == 0) {
            if (summaries && working("groq")) {
                screen.add(Sheet.text(this, "Reels can't be saved on your keys until you pick a model that"
                        + " writes summaries.", 15, Sheet.SIGNAL, Sheet.BOLD), 8);
                screen.add(Sheet.button(this, "Pick a model for summaries", true, v -> addSaving(kind)), 12);
                return;
            }
            screen.add(Sheet.text(this, summaries ? "None yet." : "None yet. Reels are saved without reading their frames.",
                    14, Sheet.MUTED, Sheet.BODY), 6);
        } else {
            LinearLayout list = Sheet.column(this, 8);
            for (int i = 0; i < count; i++) {
                JSONObject pick = picks.optJSONObject(i);
                if (pick != null) list.addView(savingRow(kind, pick, i, count, limits));
            }
            screen.add(list, 10);
        }
        if (count < max) {
            LinearLayout row = new LinearLayout(this);
            row.addView(CollectionViews.chip(this, "Add a model", false, v -> addSaving(kind)));
            screen.add(row, 10);
        }
    }

    private View savingRow(String kind, JSONObject pick, int place, int count, JSONObject limits) {
        String provider = pick.optString("provider");
        String model = pick.optString("model");
        String name = pick.optString("name", "").isEmpty() ? model : pick.optString("name");
        boolean paid = pick.optJSONObject("price") != null;   // the server only keeps a price on paid models
        boolean noLimit = paid && (limits == null || limits.optDouble(provider, 0) <= 0);

        LinearLayout card = Sheet.column(this, 0);
        card.setPadding(Sheet.px(this, 14), Sheet.px(this, 10), Sheet.px(this, 4), Sheet.px(this, 12));
        card.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), 0, 0));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = Sheet.column(this, 2);
        words.addView(Sheet.text(this, name, 16, Sheet.TEXT, Sheet.BOLD));
        words.addView(Sheet.text(this, ModelPicker.providerName(provider) + (paid ? " · paid" : " · free"),
                12, Sheet.MUTED, Sheet.BODY));
        top.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (place > 0) top.addView(control("↑", "Move " + name + " up", () -> move(kind, place, -1)));
        if (place < count - 1) top.addView(control("↓", "Move " + name + " down", () -> move(kind, place, 1)));
        top.addView(control("✕", "Remove " + name, () -> editSaving(kind, list -> list.remove(place))));
        card.addView(top);
        if (noLimit) {
            card.addView(ChatViews.mono(this, "SKIPPED UNTIL YOU SET A MONTHLY LIMIT", Sheet.SIGNAL), Sheet.wide(this, 8));
            LinearLayout buttons = new LinearLayout(this);
            buttons.addView(CollectionViews.chip(this, "Set a limit", true, v -> ModelPicker.limit(this,
                    ModelPicker.providerName(provider), 0, amount -> setLimit(provider, amount))));
            card.addView(buttons, Sheet.wide(this, 10));
        }
        return card;
    }

    private TextView control(String glyph, String description, Runnable action) {
        TextView view = Sheet.text(this, glyph, 17, Sheet.MUTED, Sheet.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setMinWidth(Sheet.px(this, 40));
        view.setMinHeight(Sheet.px(this, 44));
        view.setContentDescription(description);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void move(String kind, int place, int by) {
        editSaving(kind, list -> list.add(place + by, list.remove(place)));
    }

    /** Asks which key, then which of its models. */
    private void addSaving(String kind) {
        JSONObject settings = chatSettings();
        if (settings == null || !settings.has("saving")) {
            toast("Still loading. Try again in a moment.");
            return;
        }
        List<String> providers = new ArrayList<>();
        for (String provider : ModelPicker.SAVING_PROVIDERS) if (working(provider)) providers.add(provider);
        if (providers.isEmpty()) {
            toast("Add a key above first.");
            return;
        }
        if (providers.size() == 1) {
            pickSaving(kind, providers.get(0));
            return;
        }
        Dialog[] shown = new Dialog[1];
        LinearLayout list = Sheet.column(this, 8);
        for (String provider : providers) {
            String under = "groq".equals(provider) || "gemini".equals(provider) ? "Free"
                    : "openrouter".equals(provider) ? "Free and paid models" : "Paid";
            list.addView(ChatSettingsActivity.option(this, ModelPicker.providerName(provider), under, false, v -> {
                Dialogs.dismiss(shown[0]);
                pickSaving(kind, provider);
            }));
        }
        shown[0] = new Sheet(this).sticker("Add a model", Sheet.SIGNAL).title("Which key?").view(list)
                .link("Close", () -> { }).create();
        Dialogs.show(this, shown[0]);
    }

    private void pickSaving(String kind, String provider) {
        JSONObject settings = chatSettings();
        if (settings == null || !settings.has("saving")) {
            toast("Still loading. Try again in a moment.");
            return;
        }
        JSONObject saving = settings.optJSONObject("saving");
        JSONArray picks = saving == null ? null : saving.optJSONArray(kind);
        List<String> already = new ArrayList<>();
        for (int i = 0; picks != null && i < picks.length(); i++) {
            JSONObject pick = picks.optJSONObject(i);
            if (pick != null && provider.equals(pick.optString("provider"))) already.add(pick.optString("model"));
        }
        JSONObject limits = settings.optJSONObject("limits");
        boolean noLimit = ModelPicker.paidProvider(provider) && (limits == null || limits.optDouble(provider, 0) <= 0);
        String title = "text".equals(kind) ? "A model that writes summaries" : "A model that reads frames";
        String message = noLimit ? "Paid models are used only after you set a monthly limit for "
                + ModelPicker.providerName(provider) + "." : null;
        int max = chatView.optInt("max_save_picks", ModelPicker.MAX_SAVE_PICKS);
        ModelPicker.pickOne(this, client, provider, title, message, ModelPicker.savingRule(kind, provider, already),
                chosen -> editSaving(kind, list -> {
                    for (JSONObject m : chosen) {
                        if (list.size() >= max) break;
                        list.add(new JSONObject().put("provider", provider).put("model", m.optString("id"))
                                .put("name", m.optString("name")));
                    }
                }));
    }

    /** Right after a key is saved: its models do nothing until they are picked. */
    private void offerPicks(String provider, String label) {
        JSONObject settings = chatSettings();
        String[][] groups = settings != null && settings.has("models") ? ModelPicker.groups(provider) : new String[0][];
        JSONObject saving = settings == null ? null : settings.optJSONObject("saving");
        JSONArray text = saving == null ? null : saving.optJSONArray("text");
        boolean summaries = saving != null && (text == null || text.length() == 0)
                && java.util.Arrays.asList(ModelPicker.SAVING_PROVIDERS).contains(provider);
        if (groups.length == 0 && !summaries) return;
        Sheet sheet = new Sheet(this).sticker("Models", Sheet.SIGNAL).title("Pick models for " + label + "?")
                .message("A key does nothing until you pick which of its models to use. You can change them any time.");
        boolean first = true;
        for (String[] group : groups) {
            String words = group[2] + (summaries ? " for the chat" : "");
            Runnable open = () -> pickGroup(group[0], group[1], provider);
            if (first) sheet.primary(words, open); else sheet.secondary(words, open);
            first = false;
        }
        if (summaries) {
            Runnable open = () -> pickSaving("text", provider);
            if (first) sheet.primary("Pick a model for summaries", open);
            else sheet.secondary("Pick a model for summaries", open);
        }
        sheet.link("Not now", () -> { });
        Dialogs.show(this, sheet.create());
    }

    private void pickGroup(String group, String name, String provider) {
        JSONObject settings = chatSettings();
        if (settings == null || !settings.has("models")) {
            toast("Still loading. Try again in a moment.");
            return;
        }
        ModelPicker.pickForGroup(this, client, chatView, group, name, provider,
                chosen -> change(s -> ModelPicker.putGroup(s, group, chosen)));
    }

    private void editSaving(String kind, ListEdit edit) {
        change(s -> {
            JSONObject saving = s.optJSONObject("saving");
            if (saving == null) {
                saving = new JSONObject();
                s.put("saving", saving);
            }
            JSONArray now = saving.optJSONArray(kind);
            List<JSONObject> list = new ArrayList<>();
            for (int i = 0; now != null && i < now.length(); i++) {
                JSONObject pick = now.optJSONObject(i);
                if (pick != null) list.add(pick);
            }
            edit.to(list);
            JSONArray out = new JSONArray();
            for (JSONObject pick : list) out.put(pick);
            saving.put(kind, out);
        });
    }

    private void setLimit(String provider, double amount) {
        change(s -> {
            JSONObject limits = s.optJSONObject("limits");
            if (limits == null) {
                limits = new JSONObject();
                s.put("limits", limits);
            }
            if (amount <= 0) limits.remove(provider); else limits.put(provider, amount);
        });
    }

    /** Shown at once, then sent. The whole settings go up: the server rebuilds them from what it gets. */
    private void change(Change change) {
        JSONObject settings = chatSettings();
        if (settings == null) return;
        try {
            JSONObject next = new JSONObject(settings.toString());
            change.to(next);
            chatView = new JSONObject(chatView.toString()).put("settings", next);
            if (overview != null) render();
            sendSettings(next);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Save the chat settings (null: only read them), in order: the last change must also arrive last. */
    private void sendSettings(JSONObject settings) {
        int ticket = ++sending;
        ReelClient.IO.execute(() -> {
            try {
                JSONObject body = settings == null ? new JSONObject().put("action", "settings")
                        : new JSONObject().put("action", "settings_save").put("settings", settings);
                JSONObject fresh = client.chat(body);
                ui(() -> {
                    if (settings != null) ModelPicker.showDropped(this, fresh);
                    if (ticket != sending) return;   // a later change is on its way
                    Chat.rememberSettings(this, fresh);
                    chatView = fresh;
                    loadedFresh = true;
                    settingsFailed = false;
                    if (overview != null) render();
                });
            } catch (Exception e) {
                ui(() -> {
                    if (ticket != sending) return;
                    if (settings != null) {
                        toast("Not saved. Check your connection.");
                        chatView = Chat.settings(this);
                    } else if (chatView == null) {
                        settingsFailed = true;
                    }
                    if (overview != null) render();
                });
            }
        });
    }

    /** "3 FREE REELS LEFT" etc. for the vault banner; null when nothing needs saying. */
    static String bannerText(JSONObject overview) {
        if (overview == null) return null;
        String mode = overview.optString("mode", "");
        JSONObject free = overview.optJSONObject("free_reels");
        int left = free == null ? 0 : free.optInt("left", 0);
        if ("none".equals(mode)) return "Add your free AI key to keep saving reels →";
        if ("free".equals(mode)) {
            return left + (left == 1 ? " free reel" : " free reels") + " left · add your free AI key →";
        }
        return null;
    }

    static boolean isKeyProblem(String errorCode) {
        return errorCode != null && errorCode.toLowerCase(Locale.ROOT).startsWith("ai_key")
                || "needs_ai_key".equals(errorCode);
    }
}

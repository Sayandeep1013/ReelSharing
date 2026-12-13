package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Which AI models answer, in what order, for what, and how much the paid ones may spend a month. */
public final class ChatSettingsActivity extends Activity {
    private static final String[][] PURPOSES = {
            {"everyday", "Everyday questions"}, {"big", "Questions across many saves"},
            {"actions", "Doing things for you"}, {"general", "Things not in your saves"}};

    private ReelClient client;
    private Screen screen;
    private JSONObject view;       // the server's answer: settings, spent, models
    private int sending;

    /** Called with a model's id, or null for automatic. */
    interface Picked {
        void on(String id);
    }

    /** An edit to a copy of the settings. */
    private interface Change {
        void to(JSONObject settings) throws JSONException;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        screen = new Screen(this);
        view = Chat.settings(this);
        if (view == null) screen.loading("Loading chat settings…"); else render();
    }

    @Override protected void onResume() {
        super.onResume();
        send(null);   // keys may have been added meanwhile
    }

    /** Save the settings (null: only read them) and show what the server made of them. */
    private void send(JSONObject settings) {
        int ticket = ++sending;
        ReelClient.IO.execute(() -> {   // in order: the last change must also arrive last
            try {
                JSONObject body = settings == null ? new JSONObject().put("action", "settings")
                        : new JSONObject().put("action", "settings_save").put("settings", settings);
                JSONObject fresh = client.chat(body);
                ui(() -> {
                    if (settings != null) ModelPicker.showDropped(this, fresh);
                    if (ticket != sending) return;   // a later change is on its way
                    Chat.rememberSettings(this, fresh);
                    view = fresh;
                    render();
                });
            } catch (Exception e) {
                ui(() -> {
                    if (ticket == sending) failed(settings != null);
                });
            }
        });
    }

    private void failed(boolean saving) {
        JSONObject last = Chat.settings(this);
        if (last != null) {
            if (saving) Toast.makeText(this, "Not saved. Check your connection.", Toast.LENGTH_SHORT).show();
            view = last;
            render();
            return;
        }
        screen.clear();
        screen.add(Headers.back(this, "BACK"), 0);
        screen.add(Sheet.text(this, "Couldn't load chat settings.", 20, Sheet.TEXT, Sheet.HEAD), 28);
        screen.add(Sheet.button(this, "Try again", true, v -> {
            screen.loading("Loading chat settings…");
            send(null);
        }), 22);
    }

    private JSONObject settings() {
        JSONObject s = view.optJSONObject("settings");
        return s == null ? new JSONObject() : s;
    }

    /** Shown at once, then sent. */
    private void change(Change change) {
        try {
            JSONObject next = new JSONObject(settings().toString());
            change.to(next);
            view = new JSONObject(view.toString()).put("settings", next);
            render();
            send(next);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void render() {
        int y = screen.scroll.getScrollY();
        screen.clear();
        screen.add(Headers.back(this, "BACK"), 0);
        screen.add(Sheet.text(this, "Chat settings", 30, Sheet.TEXT, Sheet.HEAD), 18);

        screen.add(Sheet.label(this, "Who answers", Sheet.TEXT), 26);
        screen.add(Sheet.text(this, "The first one that can answer does. When it reaches a limit, the next takes over.",
                14, Sheet.MUTED, Sheet.BODY), 8);
        List<String> order = strings(settings().optJSONArray("order"));
        LinearLayout list = Sheet.column(this, 8);
        for (int i = 0; i < order.size(); i++) {
            JSONObject model = model(view, order.get(i));
            if (model != null) list.addView(provider(model, order, i));
        }
        screen.add(list, 14);
        screen.add(Sheet.button(this, "Add or change keys", false, v -> KeysActivity.open(this)), 14);

        screen.add(Sheet.label(this, "A model for a purpose", Sheet.TEXT), 34);
        screen.add(Sheet.text(this, "For one question, start it with a name: “@haiku who played white?”",
                14, Sheet.MUTED, Sheet.BODY), 8);
        LinearLayout purposes = Sheet.column(this, 8);
        JSONObject chosen = settings().optJSONObject("purposes");
        for (String[] purpose : PURPOSES) {
            String id = chosen == null || !chosen.has(purpose[0]) ? null : chosen.optString(purpose[0]);
            JSONObject model = id == null ? null : model(view, id);
            String value = model == null ? "AUTOMATIC" : model.optString("name").toUpperCase(Locale.ROOT);
            purposes.addView(line(purpose[1], value, model != null,
                    v -> pick(this, purpose[1], view, id, picked -> setPurpose(purpose[0], picked))));
        }
        boolean only = settings().optBoolean("only_chosen");
        purposes.addView(line("Only use the model I chose, even when it's at its limit", only ? "ON" : "OFF", only,
                v -> change(s -> s.put("only_chosen", !only))));
        screen.add(purposes, 14);
        Scrolls.keep(screen.scroll, y);
    }

    private void setPurpose(String purpose, String id) {
        change(s -> {
            JSONObject all = s.optJSONObject("purposes");
            if (all == null) {
                all = new JSONObject();
                s.put("purposes", all);
            }
            all.put(purpose, id);   // null removes it
        });
    }

    private View line(String name, String value, boolean on, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Sheet.px(this, 14);
        row.setPadding(pad, pad, pad, pad);
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), 0, 0));
        row.addView(Sheet.text(this, name, 15, Sheet.TEXT, Sheet.BOLD),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView state = ChatViews.mono(this, value, on ? Sheet.SIGNAL : Sheet.MUTED);
        state.setPadding(Sheet.px(this, 12), 0, 0, 0);
        row.addView(state);
        row.setOnClickListener(click);
        return row;
    }

    private View provider(JSONObject model, List<String> order, int place) {
        String id = model.optString("id");
        String name = model.optString("name");
        String key = model.optString("key");
        boolean paid = model.optBoolean("paid");
        boolean off = strings(settings().optJSONArray("off")).contains(id);
        boolean picking = settings().has("models");   // an older server has no picks
        JSONObject chosen = settings().optJSONObject("models");
        JSONArray picks = chosen == null ? null : chosen.optJSONArray(id);
        boolean needsPick = picking && (picks == null || picks.length() == 0);
        double limit = amount(settings().optJSONObject("limits"), model);
        double used = amount(view.optJSONObject("spent"), model);

        LinearLayout card = Sheet.column(this, 0);
        card.setPadding(Sheet.px(this, 14), Sheet.px(this, 10), Sheet.px(this, 4), Sheet.px(this, 12));
        card.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), 0, 0));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = Sheet.column(this, 2);
        words.addView(Sheet.text(this, name, 16, Sheet.TEXT, Sheet.BOLD));
        String under = !picking ? model.optString("model") : needsPick
                ? ("ok".equals(key) ? "No models picked yet" : "") : ModelPicker.names(picks);
        if (!under.isEmpty()) words.addView(Sheet.text(this, under, 12, Sheet.MUTED, Sheet.BODY));
        top.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (place > 0) top.addView(arrow("↑", "Move " + name + " up", order, place, -1));
        if (place < order.size() - 1) top.addView(arrow("↓", "Move " + name + " down", order, place, 1));
        card.addView(top);

        long resting = Times.parse(model.optString("resting_until"));
        boolean on = "ok".equals(key) && !off && !needsPick && (!paid || limit > 0);
        String state;
        if ("missing".equals(key)) state = "NO KEY";
        else if ("invalid".equals(key)) state = "KEY REJECTED";
        else if (needsPick) state = "PICK A MODEL";
        else if (off) state = "OFF";
        else if (paid && limit <= 0) state = "OFF UNTIL YOU SET A MONTHLY LIMIT";
        else if (resting > System.currentTimeMillis()) {
            state = "AT ITS LIMIT UNTIL " + ChatViews.time(this, resting).toUpperCase(Locale.getDefault());
        } else if (paid) {
            state = ChatText.money(used).toUpperCase(Locale.ROOT) + " OF " + ChatText.money(limit) + " THIS MONTH";
        } else state = "FREE · ON";
        int color = "ok".equals(key) && needsPick ? Sheet.SIGNAL : on ? Sheet.TEXT : Sheet.MUTED;
        card.addView(ChatViews.mono(this, state, color), Sheet.wide(this, 8));

        if ("ok".equals(key)) {
            if (picking) {
                LinearLayout pickRow = new LinearLayout(this);
                pickRow.addView(CollectionViews.chip(this, needsPick ? "Pick models" : "Change models", needsPick,
                        v -> pickModels(model)));
                card.addView(pickRow, Sheet.wide(this, 10));
            }
            LinearLayout buttons = new LinearLayout(this);
            if (paid) {
                buttons.addView(CollectionViews.chip(this, limit > 0 ? "Change limit" : "Set a limit",
                        limit <= 0 && !needsPick, v -> limit(model, limit)));
            }
            if ((!paid || limit > 0) && !needsPick) {
                buttons.addView(CollectionViews.chip(this, off ? "Turn on" : "Turn off", false, v -> change(s -> {
                    List<String> now = strings(s.optJSONArray("off"));
                    if (!now.remove(id)) now.add(id);
                    s.put("off", new JSONArray(now));
                })));
            }
            if (buttons.getChildCount() > 0) card.addView(buttons, Sheet.wide(this, 8));
        }
        return card;
    }

    /** Which of the key's models this group uses, in order. */
    private void pickModels(JSONObject group) {
        String id = group.optString("id");
        ModelPicker.pickForGroup(this, client, view, id, group.optString("name"), group.optString("provider"),
                chosen -> change(s -> ModelPicker.putGroup(s, id, chosen)));
    }

    private static double amount(JSONObject dollars, JSONObject model) {
        return dollars == null ? 0 : dollars.optDouble(model.optString("provider"), 0);
    }

    private TextView arrow(String glyph, String description, List<String> order, int place, int by) {
        TextView arrow = Sheet.text(this, glyph, 18, Sheet.MUTED, Sheet.BOLD);
        arrow.setGravity(Gravity.CENTER);
        arrow.setMinWidth(Sheet.px(this, 40));
        arrow.setMinHeight(Sheet.px(this, 44));
        arrow.setContentDescription(description);
        arrow.setOnClickListener(v -> change(s -> {
            List<String> next = new ArrayList<>(order);
            String moved = next.remove(place);
            next.add(place + by, moved);
            s.put("order", new JSONArray(next));
        }));
        return arrow;
    }

    private void limit(JSONObject model, double now) {
        String provider = model.optString("provider");
        ModelPicker.limit(this, model.optString("name"), now, amount -> setLimit(provider, amount));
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

    // ── Choosing a model (the chat uses it too, for one question) ──

    static void pick(Activity activity, String title, JSONObject view, String current, Picked picked) {
        Dialog[] shown = new Dialog[1];
        LinearLayout list = Sheet.column(activity, 8);
        list.addView(option(activity, "Automatic", "The order in chat settings", current == null, v -> {
            Dialogs.dismiss(shown[0]);
            picked.on(null);
        }));
        JSONArray models = view.optJSONArray("models");
        JSONObject settings = view.optJSONObject("settings");
        JSONObject limits = settings == null ? null : settings.optJSONObject("limits");
        for (int i = 0; models != null && i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m == null || !"ok".equals(m.optString("key"))) continue;
            String id = m.optString("id");
            boolean needsPick = m.optBoolean("needs_pick");
            boolean noLimit = m.optBoolean("paid") && amount(limits, m) <= 0;
            boolean blocked = needsPick || noLimit;
            String under = needsPick ? "Pick a model in chat settings first"
                    : noLimit ? "Set a monthly limit in chat settings first"
                    : m.optString("model") + (m.optBoolean("paid") ? " · paid" : " · free");
            View row = option(activity, m.optString("name"), under, id.equals(current), v -> {
                if (blocked) return;
                Dialogs.dismiss(shown[0]);
                picked.on(id);
            });
            if (blocked) row.setAlpha(0.5f);
            list.addView(row);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        LinearLayout holder = new LinearLayout(activity);
        holder.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.min(Sheet.px(activity, 400), Sheet.px(activity, 70) * list.getChildCount())));
        shown[0] = new Sheet(activity).sticker("Model", Sheet.SIGNAL).title(title).view(holder)
                .link("Close", () -> { }).create();
        Dialogs.show(activity, shown[0]);
    }

    static View option(Activity activity, String name, String under, boolean on, View.OnClickListener click) {
        LinearLayout row = Sheet.column(activity, 2);
        row.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 10), Sheet.px(activity, 14), Sheet.px(activity, 10));
        row.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 12), on ? Sheet.px(activity, 1) : 0, Sheet.SIGNAL));
        row.addView(Sheet.text(activity, name, 15, Sheet.TEXT, Sheet.BOLD));
        row.addView(Sheet.text(activity, under, 12, Sheet.MUTED, Sheet.BODY));
        row.setOnClickListener(click);
        return row;
    }

    private static JSONObject model(JSONObject view, String id) {
        JSONArray models = view.optJSONArray("models");
        for (int i = 0; models != null && i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m != null && id.equals(m.optString("id"))) return m;
        }
        return null;
    }

    private static List<String> strings(JSONArray array) {
        List<String> out = new ArrayList<>();
        for (int i = 0; array != null && i < array.length(); i++) out.add(array.optString(i));
        return out;
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }
}

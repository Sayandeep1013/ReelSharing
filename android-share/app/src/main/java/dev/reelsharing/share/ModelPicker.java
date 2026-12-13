package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Picking which models a key is used with (docs/model-picking.md): the chat's groups in chat
 * settings, and the models that save reels on the AI keys screen. The list comes from the
 * user's own key, through the chat function's "models" action; the server checks every pick
 * again and fills in its name and price.
 */
final class ModelPicker {
    static final int MAX_PICKS = 3;
    static final int MAX_SAVE_PICKS = 5;
    static final double[] LIMITS = {0.5, 1, 2, 5, 10};
    /** The keys that can save reels, in the order they are offered. */
    static final String[] SAVING_PROVIDERS = {"groq", "gemini", "openrouter", "anthropic", "openai", "mistral"};
    /** From a {@link Rule}: leave the model out of the list, it isn't one for this. */
    static final String HIDE = "";

    private ModelPicker() {}

    /** Why a model can't be picked here: null when it can, {@link #HIDE} to leave it out. */
    interface Rule {
        String check(JSONObject model);
    }

    /** The models chosen, first tried first. Each has at least "id" and "name". */
    interface Chosen {
        void on(List<JSONObject> models);
    }

    /** A monthly limit in dollars; 0 turns it off. */
    interface Amount {
        void on(double dollars);
    }

    private interface Loaded {
        void on(JSONArray models, String problem);
    }

    // ── Names and rules ──

    static String providerName(String provider) {
        switch (provider) {
            case "groq": return "Groq";
            case "gemini": return "Gemini";
            case "openrouter": return "OpenRouter";
            case "anthropic": return "Claude";
            case "openai": return "OpenAI";
            case "mistral": return "Mistral";
            default: return provider;
        }
    }

    /** Keys whose models cost money (OpenRouter also has free ones). */
    static boolean paidProvider(String provider) {
        return "openrouter".equals(provider) || "anthropic".equals(provider)
                || "openai".equals(provider) || "mistral".equals(provider);
    }

    static boolean paidGroup(String group) {
        return "openrouter".equals(group) || "anthropic".equals(group)
                || "openai".equals(group) || "mistral".equals(group);
    }

    /** The chat's groups that run on this provider's key: {id, name, button words}. */
    static String[][] groups(String provider) {
        switch (provider) {
            case "groq": return new String[][]{{"groq", "Groq", "Pick models"}};
            case "gemini": return new String[][]{{"gemini", "Gemini", "Pick models"}};
            case "openrouter": return new String[][]{
                    {"openrouter_free", "OpenRouter (free models)", "Pick free models"},
                    {"openrouter", "OpenRouter", "Pick paid models"}};
            case "anthropic": return new String[][]{{"anthropic", "Claude", "Pick models"}};
            case "openai": return new String[][]{{"openai", "OpenAI", "Pick models"}};
            case "mistral": return new String[][]{{"mistral", "Mistral", "Pick models"}};
            default: return new String[0][];
        }
    }

    /** A chat group takes models that can use the chat's tools; paid groups only ones with a price. */
    static Rule groupRule(String group) {
        return m -> {
            boolean free = m.optBoolean("free");
            if (!m.optBoolean("chat")) return HIDE;
            if ("openrouter_free".equals(group) && !free) return HIDE;
            if ("openrouter".equals(group) && free) return HIDE;
            String why = why(m);
            if (why != null) return why;
            if (paidGroup(group) && m.optJSONObject("price") == null) return "Its price isn't listed";
            return null;
        };
    }

    /** {@code kind}: "text" (writes summaries) or "vision" (reads frames). */
    static Rule savingRule(String kind, String provider, List<String> already) {
        return m -> {
            if (!m.optBoolean(kind)) return HIDE;
            String why = why(m);
            if (why != null) return why;
            if (paidProvider(provider) && !m.optBoolean("free") && m.optJSONObject("price") == null) {
                return "Its price isn't listed";
            }
            if (already.contains(m.optString("id"))) return "Already in this list";
            return null;
        };
    }

    private static String why(JSONObject m) {
        if (m.isNull("why")) return null;
        String why = m.optString("why", "").trim();
        return why.isEmpty() ? null : why;
    }

    /** "Free", or "$3 in, $15 out per million tokens", and what else it can do. */
    static String detail(JSONObject m) {
        JSONObject price = m.optJSONObject("price");
        String cost = m.optBoolean("free") ? "Free" : price == null ? "Paid"
                : dollars(price.optDouble("in", 0)) + " in, " + dollars(price.optDouble("out", 0)) + " out per million tokens";
        return cost + (m.optBoolean("vision") ? " · sees images" : "");
    }

    private static String dollars(double amount) {
        if (amount == Math.rint(amount)) return String.format(Locale.ROOT, "$%.0f", amount);
        String text = String.format(Locale.ROOT, "%.3f", amount);
        while (text.endsWith("0")) text = text.substring(0, text.length() - 1);
        return "$" + text;
    }

    // ── Settings edits ──

    /** Puts a chat group's picks into a copy of the settings. Name is only for showing at once: the server fills it. */
    static void putGroup(JSONObject settings, String group, List<JSONObject> chosen) throws JSONException {
        JSONObject models = settings.optJSONObject("models");
        if (models == null) {
            models = new JSONObject();
            settings.put("models", models);
        }
        JSONArray picks = new JSONArray();
        for (JSONObject m : chosen) {
            picks.put(new JSONObject().put("model", m.optString("id")).put("name", m.optString("name")));
        }
        if (picks.length() == 0) models.remove(group); else models.put(group, picks);
    }

    /** The picks names in order: "1. Grok 5  ·  2. GPT-OSS 120B". */
    static String names(JSONArray picks) {
        List<String> out = new ArrayList<>();
        for (int i = 0; picks != null && i < picks.length(); i++) {
            JSONObject pick = picks.optJSONObject(i);
            if (pick == null) continue;
            String name = pick.optString("name", "");
            out.add((out.size() + 1) + ". " + (name.isEmpty() ? pick.optString("model") : name));
        }
        return TextUtils.join("  ·  ", out);
    }

    /** After a save: says which picks the server refused, and why. */
    static void showDropped(Activity activity, JSONObject answer) {
        JSONArray dropped = answer == null ? null : answer.optJSONArray("dropped");
        if (dropped == null || dropped.length() == 0) return;
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < dropped.length(); i++) {
            String line = dropped.optString(i, "").trim();
            if (!line.isEmpty()) lines.add(line);
        }
        if (lines.isEmpty()) return;
        String text = (lines.size() == 1 ? "Not picked: " : "Not picked:\n") + TextUtils.join("\n", lines);
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }

    /** How much a paid key may spend a month. */
    static void limit(Activity activity, String name, double now, Amount amount) {
        Sheet sheet = new Sheet(activity).sticker("Monthly limit", Sheet.SIGNAL)
                .title("How much may " + name + " spend a month?")
                .message("It stops before it would pass this. Set a limit on the provider's own site too, as a second lock.");
        for (double each : LIMITS) {
            String words = ChatText.money(each) + (each == 1 ? "  (suggested)" : "") + (each == now ? "  ✓" : "");
            sheet.secondary(words, () -> amount.on(each));
        }
        if (now > 0) sheet.link("Turn it off", () -> amount.on(0));
        else sheet.link("Not now", () -> { });
        Dialogs.show(activity, sheet.create());
    }

    // ── The pickers ──

    /** Up to max_picks models for one chat group, in order, saved with one button. {@code view}: the settings answer. */
    static void pickForGroup(Activity activity, ReelClient client, JSONObject view, String group, String name,
                             String provider, Chosen chosen) {
        JSONObject settings = view == null ? null : view.optJSONObject("settings");
        JSONObject models = settings == null ? null : settings.optJSONObject("models");
        JSONObject limits = settings == null ? null : settings.optJSONObject("limits");
        JSONArray current = models == null ? null : models.optJSONArray(group);
        int max = view == null ? MAX_PICKS : view.optInt("max_picks", MAX_PICKS);
        boolean noLimit = paidGroup(group) && (limits == null || limits.optDouble(provider, 0) <= 0);
        String message = "Pick up to " + max + ", in the order to try them. When the first reaches its limit,"
                + " the next takes over." + (noLimit ? " Paid models are used only after you set a monthly limit." : "");
        show(activity, client, provider, "Models for " + name, message, groupRule(group), max, current, false, chosen);
    }

    /** One model, added with a tap. */
    static void pickOne(Activity activity, ReelClient client, String provider, String title, String message,
                        Rule rule, Chosen chosen) {
        show(activity, client, provider, title, message, rule, 1, null, true, chosen);
    }

    private static void show(Activity activity, ReelClient client, String provider, String title, String message,
                             Rule rule, int max, JSONArray current, boolean instant, Chosen chosen) {
        List<String> order = new ArrayList<>();             // ids, in tap order
        Map<String, JSONObject> byId = new HashMap<>();
        for (int i = 0; current != null && i < current.length(); i++) {
            JSONObject pick = current.optJSONObject(i);
            String id = pick == null ? "" : pick.optString("model", "");
            if (id.isEmpty() || order.contains(id)) continue;
            order.add(id);
            byId.put(id, entry(id, pick.optString("name", id)));
        }

        LinearLayout body = Sheet.column(activity, 10);
        Sheet sheet = new Sheet(activity).sticker("Models", Sheet.SIGNAL).title(title);
        if (message != null) sheet.message(message);
        sheet.view(body);
        if (!instant) {
            sheet.primary("Save", () -> {
                List<JSONObject> out = new ArrayList<>();
                for (String id : order) {
                    JSONObject m = byId.get(id);
                    if (m != null) out.add(m);
                }
                chosen.on(out);
            });
        }
        sheet.link(instant ? "Close" : "Cancel", () -> { });
        Dialog dialog = sheet.create();
        TextView save = instant ? null : sheet.button(Sheet.PRIMARY);
        if (save != null) {
            save.setEnabled(false);
            save.setAlpha(0.4f);
        }
        CollectionViews.withKeyboard(dialog);
        Runnable[] fetch = new Runnable[1];
        fetch[0] = () -> {
            body.removeAllViews();
            body.addView(Sheet.spinner(activity, "Getting your " + providerName(provider) + " models…"));
            load(activity, client, provider, (models, problem) -> {
                if (!dialog.isShowing()) return;
                body.removeAllViews();
                if (problem != null) {
                    body.addView(Sheet.text(activity, problem, 15, Sheet.TEXT, Sheet.BODY));
                    body.addView(Sheet.button(activity, "Try again", false, v -> fetch[0].run()));
                    return;
                }
                fill(activity, body, models, rule, max, instant, order, byId, dialog, chosen, provider);
                if (save != null) {
                    save.setEnabled(true);
                    save.setAlpha(1f);
                }
            });
        };
        Dialogs.show(activity, dialog);
        fetch[0].run();
    }

    private static void fill(Activity activity, LinearLayout body, JSONArray models, Rule rule, int max,
                             boolean instant, List<String> order, Map<String, JSONObject> byId, Dialog dialog,
                             Chosen chosen, String provider) {
        LinearLayout list = Sheet.column(activity, 8);
        List<View> rows = new ArrayList<>();
        List<String> words = new ArrayList<>();
        List<Runnable> paints = new ArrayList<>();

        // Picked before, but no longer on the key's list: still shown, so it can be kept or taken off.
        List<String> listed = new ArrayList<>();
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m != null) listed.add(m.optString("id"));
        }
        for (String id : new ArrayList<>(order)) {
            if (listed.contains(id)) continue;
            JSONObject m = byId.get(id);
            String name = m == null ? id : m.optString("name", id);
            add(activity, list, rows, words, paints, name, "Picked before. Not on your key's list now.", id,
                    null, max, instant, order, byId, entry(id, name), dialog, chosen);
        }
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m == null) continue;
            String id = m.optString("id", "");
            if (id.isEmpty()) continue;
            String problem = rule.check(m);
            boolean picked = order.contains(id);   // kept as picked, so it can still be taken off
            if (HIDE.equals(problem) && !picked) continue;
            String name = m.optString("name", "");
            if (name.isEmpty()) name = id;
            String under = problem == null || problem.isEmpty() ? detail(m) : problem;
            add(activity, list, rows, words, paints, name, under, id, picked ? null : problem,
                    max, instant, order, byId, entry(id, name), dialog, chosen);
        }

        if (rows.isEmpty()) {
            body.addView(Sheet.text(activity, "None of your " + providerName(provider) + " models can do this.",
                    15, Sheet.TEXT, Sheet.BODY));
            return;
        }
        if (rows.size() > 8) {
            EditText find = CollectionViews.input(activity, "Find a model");
            find.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

                @Override public void afterTextChanged(Editable s) {
                    String query = s.toString().trim().toLowerCase(Locale.ROOT);
                    for (int i = 0; i < rows.size(); i++) {
                        boolean show = query.isEmpty() || words.get(i).contains(query);
                        rows.get(i).setVisibility(show ? View.VISIBLE : View.GONE);
                    }
                }
            });
            body.addView(find);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(list);
        body.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                rows.size() > 5 ? Sheet.px(activity, 340) : ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static void add(Activity activity, LinearLayout list, List<View> rows, List<String> words,
                            List<Runnable> paints, String name, String under, String id, String problem, int max,
                            boolean instant, List<String> order, Map<String, JSONObject> byId, JSONObject model,
                            Dialog dialog, Chosen chosen) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 10), Sheet.px(activity, 12), Sheet.px(activity, 10));
        LinearLayout text = Sheet.column(activity, 2);
        text.addView(Sheet.text(activity, name, 15, Sheet.TEXT, Sheet.BOLD));
        text.addView(Sheet.text(activity, under, 12, Sheet.MUTED, Sheet.BODY));
        if (!id.equals(name)) {
            TextView code = Sheet.text(activity, id, 11, Sheet.MUTED, Sheet.MONO);
            code.setSingleLine(true);
            code.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            text.addView(code);
        }
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView mark = Sheet.text(activity, "", 13, Sheet.BG, Sheet.BOLD);
        mark.setGravity(Gravity.CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (!instant) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(Sheet.px(activity, 26), Sheet.px(activity, 26));
            size.leftMargin = Sheet.px(activity, 12);
            row.addView(mark, size);
        }

        Runnable paint = () -> {
            int place = order.indexOf(id);
            boolean picked = place >= 0;
            row.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 12),
                    picked ? Sheet.px(activity, 1) : 0, Sheet.SIGNAL));
            mark.setText(picked ? String.valueOf(place + 1) : "");
            mark.setBackground(picked ? Sheet.shape(Sheet.SIGNAL, Sheet.px(activity, 13), 0, 0)
                    : Sheet.shape(0, Sheet.px(activity, 13), Sheet.px(activity, 1), Sheet.LINE));
            row.setContentDescription(name + ". " + under + (picked ? ". Picked, number " + (place + 1) : ""));
        };
        paint.run();
        paints.add(paint);

        if (problem != null) {
            row.setAlpha(0.5f);
        } else {
            byId.put(id, model);
            row.setOnClickListener(v -> {
                if (instant) {
                    Dialogs.dismiss(dialog);
                    List<JSONObject> one = new ArrayList<>();
                    one.add(model);
                    chosen.on(one);
                    return;
                }
                if (!order.remove(id)) {
                    if (order.size() >= max) {
                        Toast.makeText(activity, "Up to " + max + ". Tap a picked one to take it off first.",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    order.add(id);
                }
                for (Runnable each : paints) each.run();
            });
        }
        list.addView(row);
        rows.add(row);
        words.add((name + " " + id).toLowerCase(Locale.ROOT));
    }

    private static JSONObject entry(String id, String name) {
        try {
            return new JSONObject().put("id", id).put("name", name);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The models the user's key can reach. A read: it may run beside a save. */
    private static void load(Activity activity, ReelClient client, String provider, Loaded loaded) {
        ReelClient.FETCH.execute(() -> {
            JSONArray models = null;
            String problem = null;
            try {
                JSONObject answer = client.chat(new JSONObject().put("action", "models").put("provider", provider));
                models = answer.optJSONArray("models");
                if (models == null) models = new JSONArray();
            } catch (ReelClient.ApiError e) {
                problem = e.detail.isEmpty() ? "Couldn't get the models. Try again." : e.detail;
            } catch (Exception e) {
                problem = "Couldn't reach ReelSharing. Check your connection and try again.";
            }
            JSONArray list = models;
            String said = problem;
            activity.runOnUiThread(() -> {
                if (!activity.isFinishing() && !activity.isDestroyed()) loaded.on(list, said);
            });
        });
    }
}

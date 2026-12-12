package dev.reelsharing.share;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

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
        if (overview != null) render(); else screen.loading("Checking your AI keys…");
        load();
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
                screen.add(Sheet.text(this, "The chat already works with your Groq key. With more keys it can go on when"
                        + " one reaches its limit. Paid ones are used only after you set a monthly limit.",
                        15, Sheet.MUTED, Sheet.BODY), 10);
                screen.add(Sheet.button(this, "Chat settings", false,
                        v -> startActivity(new Intent(this, ChatSettingsActivity.class))), 14);
                first = false;
            }
            screen.add(card(key), 14);
        }
        screen.add(Sheet.text(this, "Your keys are checked with the provider, then stored encrypted on the"
                + " ReelSharing server. They never come back to this phone or the website, only their last"
                + " 4 characters.", 12, Sheet.MUTED, Sheet.MONO), 22);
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
        String saved = card.optBoolean("paid") ? "Key saved. Set its monthly limit in chat settings to use it."
                : forChat(card) ? "Key saved. The chat can use it now." : "Key saved. New saves use it.";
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
            runOnUiThread(() -> {
                busy = null;
                if (result != null) {
                    overview = result;
                    remember(this, result);
                }
                render();
                toast(said);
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
            runOnUiThread(() -> {
                busy = null;
                if (result != null) {
                    overview = result;
                    remember(this, result);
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

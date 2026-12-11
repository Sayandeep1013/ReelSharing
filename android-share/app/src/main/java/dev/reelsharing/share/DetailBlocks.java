package dev.reelsharing.share;

import android.app.Activity;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A save's structured details drawn as blocks that fit what it is: a recipe's
 * ingredients and numbered steps, a trip's places (each opens in Maps), a product's
 * prices, ideas to explore. Mirrors content_details.SCHEMAS on the server and
 * frontend/src/lib/content-details.ts; the phone has every field offline.
 *
 * Older rows and other clients don't always match the schema, so this reads loosely:
 * an item may be {"text"} or a plain string, a field a list or one value, and a kind
 * this version doesn't know is drawn field by field under its own names.
 */
final class DetailBlocks {
    private static final String KEY = "reelsharing_content_v1";
    private static final String PLACE_SEPARATOR = " — ";
    private static final String ANY_DASH = "\\s+[—–-]\\s+";   // "Name — area", "Name - area", "Name – area"
    private static final int MAX_ITEMS = 30;
    private static final int MAX_SECONDS = 7 * 24 * 3600;   // the server's limit (content_details.as_seconds)

    /** Fields in the order they read best, with their heading. */
    private static final Map<String, String[][]> KINDS = new LinkedHashMap<>();
    static {
        KINDS.put("recipe", new String[][]{{"ingredients", "Ingredients"}, {"steps", "Steps"},
                {"timing", "Method timing"}, {"servings", "Servings"}, {"substitutions", "Substitutions"}});
        KINDS.put("massage", new String[][]{{"target_areas", "Target areas"}, {"techniques", "Techniques shown"},
                {"timing", "Timing"}, {"cautions", "Source cautions"}});
        KINDS.put("gaming", new String[][]{{"game", "Game"}, {"mode_or_map", "Mode or map"}, {"strategy", "Strategy"},
                {"settings", "Settings"}, {"mistakes", "Mistakes to avoid"}});
        KINDS.put("tutorial", new String[][]{{"tools", "Tools"}, {"prerequisites", "Prerequisites"},
                {"steps", "Steps"}, {"pitfalls", "Pitfalls"}});
        KINDS.put("travel", new String[][]{{"places", "Places"}, {"tips", "Tips"},
                {"best_time", "Best time to go"}, {"costs", "Costs"}});
        KINDS.put("product", new String[][]{{"products", "Products"}, {"where_to_buy", "Where to buy"},
                {"prices", "Prices"}, {"alternatives", "Alternatives"}});
        KINDS.put("ideas", new String[][]{{"ideas", "Ideas"}, {"facts", "Facts"}, {"explore_next", "Explore next"}});
        KINDS.put("general", new String[][]{{"practical_details", "Practical details"}});
    }

    private DetailBlocks() {}

    static void add(Activity activity, Screen screen, JSONObject note) {
        JSONObject details = object(object(note, "metadata"), KEY);
        JSONObject values = object(details, "fields");
        if (values == null) return;
        String[][] fields = KINDS.get(CollectionViews.field(details, "type"));
        if (fields == null) fields = asFound(values);   // a kind this version doesn't know yet
        for (String[] field : fields) {
            JSONArray items = items(values.opt(field[0]));
            if (items.length() == 0) continue;
            LinearLayout block = block(activity, field[0], items);
            if (block.getChildCount() == 0) continue;   // nothing readable in it
            screen.add(Sheet.label(activity, field[1], Sheet.TEXT), 30);
            screen.add(block, 12);
        }
    }

    /** Every field of an unknown kind, in its own order, headed by its name ("best_time" → "Best time"). */
    private static String[][] asFound(JSONObject values) {
        List<String[]> out = new ArrayList<>();
        Iterator<String> keys = values.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            String heading = key.replace('_', ' ').trim();
            if (heading.isEmpty()) continue;
            out.add(new String[]{key, heading.substring(0, 1).toUpperCase(Locale.ROOT) + heading.substring(1)});
        }
        return out.toArray(new String[0][]);
    }

    /** An object, or one stored as a JSON string; null otherwise. */
    private static JSONObject object(JSONObject parent, String key) {
        if (parent == null) return null;
        Object value = parent.opt(key);
        if (value instanceof JSONObject) return (JSONObject) value;
        if (value instanceof String && ((String) value).trim().startsWith("{")) {
            try {
                return new JSONObject((String) value);
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /** A field's items: a list as is, one value as a list of one, nothing as empty. */
    private static JSONArray items(Object value) {
        if (value instanceof JSONArray) return (JSONArray) value;
        JSONArray one = new JSONArray();
        if (value instanceof JSONObject || value instanceof String || value instanceof Number) one.put(value);
        return one;
    }

    /** An item's words: {"text": …} or a plain string or number. */
    private static String text(Object item) {
        if (item instanceof JSONObject) return CollectionViews.field((JSONObject) item, "text");
        if (item instanceof String || item instanceof Number) {
            String text = item.toString().trim();
            return "null".equals(text) ? "" : text;
        }
        return "";
    }

    /** Where in the video an item is shown, or -1: a number, or a number sent as text. */
    private static int seconds(Object item) {
        if (!(item instanceof JSONObject)) return -1;
        JSONObject object = (JSONObject) item;
        if (object.isNull("timestamp_seconds")) return -1;
        int at = object.optInt("timestamp_seconds", -1);
        return at > MAX_SECONDS ? -1 : at;
    }

    private static LinearLayout block(Activity activity, String field, JSONArray items) {
        boolean numbered = "steps".equals(field);
        boolean places = "places".equals(field);
        LinearLayout card = Sheet.column(activity, places ? 8 : 10);
        if (!places) {
            int pad = Sheet.px(activity, 16);
            card.setPadding(pad, Sheet.px(activity, 14), pad, Sheet.px(activity, 14));
            card.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(activity, 14), 0, 0));
        }
        int number = 0;
        for (int i = 0; i < items.length() && number < MAX_ITEMS; i++) {
            Object item = items.opt(i);
            String text = text(item);
            if (text.isEmpty()) continue;
            number++;
            if (places) {
                card.addView(place(activity, text));
                continue;
            }
            SpannableStringBuilder line = new SpannableStringBuilder();
            String lead = numbered ? String.format(Locale.ROOT, "%02d  ", number) : "—  ";
            line.append(lead);
            line.setSpan(new ForegroundColorSpan(numbered ? Sheet.SIGNAL : Sheet.MUTED), 0, lead.length(), 0);
            line.append(text);
            String at = Labels.duration(seconds(item));
            if (!at.isEmpty()) {
                int start = line.length();
                line.append("  ").append(at);
                line.setSpan(new ForegroundColorSpan(Sheet.MUTED), start, line.length(), 0);
            }
            TextView view = Sheet.text(activity, line, 15, Sheet.TEXT, Sheet.BODY);
            view.setLineSpacing(Sheet.px(activity, 2), 1f);
            card.addView(view);
        }
        return card;
    }

    /** "Name — area — why": the name big, the rest quiet, and a tap opens Maps. A bare name works too. */
    private static LinearLayout place(Activity activity, String text) {
        List<String> parts = new ArrayList<>();
        for (String part : text.split(ANY_DASH, 3)) {
            if (!part.trim().isEmpty()) parts.add(part.trim());
        }
        if (parts.isEmpty()) parts.add(text.trim());
        LinearLayout row = Sheet.column(activity, 4);
        int pad = Sheet.px(activity, 16);
        row.setPadding(pad, Sheet.px(activity, 14), pad, Sheet.px(activity, 14));
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(activity, 14), 0, 0));
        row.addView(Sheet.text(activity, parts.get(0), 16, Sheet.TEXT, Sheet.BOLD));
        if (parts.size() > 1) row.addView(Sheet.text(activity, parts.get(1).toUpperCase(Locale.ROOT), 11, Sheet.MUTED, Sheet.MONO));
        if (parts.size() > 2) row.addView(Sheet.text(activity, parts.get(2), 14, Sheet.MUTED, Sheet.BODY));
        TextView maps = Sheet.text(activity, "OPEN IN MAPS  ↗", 11, Sheet.SIGNAL, Sheet.MONO);
        maps.setPadding(0, Sheet.px(activity, 6), 0, 0);
        row.addView(maps);
        String query = parts.size() > 1 ? parts.get(0) + PLACE_SEPARATOR + parts.get(1) : parts.get(0);
        row.setOnClickListener(v -> Tabs.open(activity,
                "https://www.google.com/maps/search/?api=1&query=" + Uri.encode(query)));
        return row;
    }
}

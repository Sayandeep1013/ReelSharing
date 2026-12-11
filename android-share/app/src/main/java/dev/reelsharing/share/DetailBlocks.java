package dev.reelsharing.share;

import android.app.Activity;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A save's structured details drawn as blocks that fit what it is: a recipe's
 * ingredients and numbered steps, a trip's places (each opens in Maps), a product's
 * prices, ideas to explore. Mirrors content_details.SCHEMAS on the server and
 * frontend/src/lib/content-details.ts; the phone has every field offline.
 */
final class DetailBlocks {
    private static final String KEY = "reelsharing_content_v1";
    private static final String PLACE_SEPARATOR = " — ";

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
        JSONObject metadata = note.optJSONObject("metadata");
        JSONObject details = metadata == null ? null : metadata.optJSONObject(KEY);
        if (details == null) return;
        String[][] fields = KINDS.get(details.optString("type"));
        JSONObject values = details.optJSONObject("fields");
        if (fields == null || values == null) return;
        for (String[] field : fields) {
            JSONArray items = values.optJSONArray(field[0]);
            if (items == null || items.length() == 0) continue;
            screen.add(Sheet.label(activity, field[1], Sheet.TEXT), 30);
            screen.add(block(activity, field[0], items), 12);
        }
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
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            String text = item == null ? "" : item.optString("text", "").trim();
            if (text.isEmpty()) continue;
            number++;
            int at = item.isNull("timestamp_seconds") ? -1 : item.optInt("timestamp_seconds", -1);
            if (places) {
                card.addView(place(activity, text));
                continue;
            }
            SpannableStringBuilder line = new SpannableStringBuilder();
            String lead = numbered ? String.format(Locale.ROOT, "%02d  ", number) : "—  ";
            line.append(lead);
            line.setSpan(new ForegroundColorSpan(numbered ? Sheet.SIGNAL : Sheet.MUTED), 0, lead.length(), 0);
            line.append(text);
            if (at >= 0) {
                int start = line.length();
                line.append("  ").append(Labels.duration(at));
                line.setSpan(new ForegroundColorSpan(Sheet.MUTED), start, line.length(), 0);
            }
            TextView view = Sheet.text(activity, line, 15, Sheet.TEXT, Sheet.BODY);
            view.setLineSpacing(Sheet.px(activity, 2), 1f);
            card.addView(view);
        }
        return card;
    }

    /** "Name — area — why": the name big, the rest quiet, and a tap opens Maps. */
    private static LinearLayout place(Activity activity, String text) {
        String[] parts = text.split(PLACE_SEPARATOR, 3);
        LinearLayout row = Sheet.column(activity, 4);
        int pad = Sheet.px(activity, 16);
        row.setPadding(pad, Sheet.px(activity, 14), pad, Sheet.px(activity, 14));
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(activity, 14), 0, 0));
        row.addView(Sheet.text(activity, parts[0].trim(), 16, Sheet.TEXT, Sheet.BOLD));
        if (parts.length > 1) row.addView(Sheet.text(activity, parts[1].trim().toUpperCase(Locale.ROOT), 11, Sheet.MUTED, Sheet.MONO));
        if (parts.length > 2) row.addView(Sheet.text(activity, parts[2].trim(), 14, Sheet.MUTED, Sheet.BODY));
        TextView maps = Sheet.text(activity, "OPEN IN MAPS  ↗", 11, Sheet.SIGNAL, Sheet.MONO);
        maps.setPadding(0, Sheet.px(activity, 6), 0, 0);
        row.addView(maps);
        String query = parts.length > 1 ? parts[0].trim() + PLACE_SEPARATOR + parts[1].trim() : parts[0].trim();
        row.setOnClickListener(v -> Tabs.open(activity,
                "https://www.google.com/maps/search/?api=1&query=" + Uri.encode(query)));
        return row;
    }
}

package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The "since your last visit" home summary, built on the phone from the local vault so
 * it is instant, works offline and reflects a tick the moment it happens. A port of
 * backend services/memory.build_recap + headline: keep the two in step.
 */
final class Recap {
    private static final long DAY = 24L * 3600 * 1000;
    private static final long RESURFACE_AFTER = 3 * DAY;

    private Recap() {}

    static JSONObject build(JSONArray notes, long since, long now) {
        try {
            return compute(notes, since, now);
        } catch (JSONException e) {
            return new JSONObject();  // only reachable with non-finite numbers; never in practice
        }
    }

    private static JSONObject compute(JSONArray all, long since, long now) throws JSONException {
        List<JSONObject> notes = new ArrayList<>();
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject note = all.optJSONObject(i);
            if (note != null) notes.add(note);
        }
        // Newest first (the vault already returns them so; keep the contract explicit).
        Collections.sort(notes, (a, b) -> Long.compare(created(b, now), created(a, now)));

        List<JSONObject> newSaves = new ArrayList<>();
        if (since < 0) {
            for (int i = 0; i < Math.min(6, notes.size()); i++) newSaves.add(notes.get(i));
        } else {
            for (JSONObject n : notes) if (created(n, now) > since) newSaves.add(n);
        }

        JSONArray openActions = new JSONArray();
        for (JSONObject note : notes) {
            if (!isOpen(note)) continue;
            JSONArray actions = note.optJSONArray("next_actions");
            for (int i = 0; actions != null && i < actions.length(); i++) {
                JSONObject action = actions.optJSONObject(i);
                if (action != null && !action.optBoolean("done") && !action.optString("text").isEmpty()) {
                    openActions.put(new JSONObject().put("note", card(note)).put("action", action));
                }
            }
        }

        List<JSONObject> due = new ArrayList<>();
        for (JSONObject n : notes) {
            long remind = Times.parse(n.optString("remind_at", null));
            if (isOpen(n) && remind >= 0 && remind <= now) due.add(n);
        }

        List<JSONObject> resurface = new ArrayList<>();
        for (int i = notes.size() - 1; i >= 0 && resurface.size() < 3; i--) {  // oldest first
            JSONObject n = notes.get(i);
            if ("done".equals(n.optString("status")) && "new".equals(state(n)) && n.optInt("open_count") == 0
                    && now - created(n, now) >= RESURFACE_AFTER) {
                resurface.add(n);
            }
        }

        int all1 = notes.size(), ready = 0, unopened = 0, completed = 0, processing = 0, failed = 0;
        for (JSONObject n : notes) {
            String status = n.optString("status");
            if ("done".equals(status)) {
                ready++;
                if ("new".equals(state(n))) unopened++;
            }
            if ("done".equals(n.optString("user_state"))) completed++;
            if (Labels.inProgress(status)) processing++;
            if ("failed".equals(status)) failed++;
        }
        JSONObject totals = new JSONObject().put("all", all1).put("ready", ready).put("unopened", unopened)
                .put("open_actions", openActions.length()).put("completed", completed)
                .put("processing", processing).put("failed", failed);

        JSONArray openShown = new JSONArray();
        for (int i = 0; i < Math.min(12, openActions.length()); i++) openShown.put(openActions.get(i));

        return new JSONObject()
                .put("since", since < 0 ? JSONObject.NULL : Times.iso(since))
                .put("first_visit", since < 0)
                .put("new_saves", cards(newSaves, 12))
                .put("new_count", since < 0 ? 0 : newSaves.size())
                .put("open_actions", openShown)
                .put("due_reminders", cards(due, 6))
                .put("resurface", cards(resurface, 3))
                .put("totals", totals)
                .put("headline", headline(since < 0, newSaves, openActions.length(), resurface.size(), due.size(),
                        all1, ready));
    }

    static String headline(boolean firstVisit, List<JSONObject> newSaves, int openActions, int resurface, int due,
                           int all, int ready) {
        if (all == 0) return "Your vault is empty. Share a reel to ReelSharing and it will show up here.";
        StringBuilder out = new StringBuilder();
        if (firstVisit) {
            out.append("Welcome! You have ").append(plural(ready, "save")).append(" in your vault.");
        } else if (!newSaves.isEmpty()) {
            Map<String, Integer> categories = new LinkedHashMap<>();
            for (JSONObject n : newSaves) {
                if (!"done".equals(n.optString("status"))) continue;
                String c = n.optString("category", "");
                if (c.isEmpty() || "null".equals(c)) c = "Other";
                Integer seen = categories.get(c);
                categories.put(c, seen == null ? 1 : seen + 1);
            }
            List<Map.Entry<String, Integer>> top = new ArrayList<>(categories.entrySet());
            Collections.sort(top, (a, b) -> b.getValue() - a.getValue());  // stable: ties keep first-seen order
            StringBuilder mix = new StringBuilder();
            for (int i = 0; i < Math.min(3, top.size()); i++) {
                if (mix.length() > 0) mix.append(", ");
                mix.append(top.get(i).getValue()).append(' ').append(top.get(i).getKey());
            }
            out.append("Since your last visit you saved ").append(plural(newSaves.size(), "reel"))
                    .append(mix.length() > 0 ? " (" + mix + ")." : ".");
        } else {
            out.append("Nothing new since your last visit.");
        }
        if (due > 0) out.append(' ').append(plural(due, "reminder")).append(" due.");
        if (openActions > 0) out.append(' ').append(plural(openActions, "thing")).append(" to try or do.");
        if (resurface > 0) out.append(' ').append(plural(resurface, "older save")).append(" you never opened.");
        return out.toString();
    }

    private static String plural(int count, String word) {
        return count + " " + word + (count == 1 ? "" : "s");
    }

    private static boolean isOpen(JSONObject note) {
        String state = state(note);
        return "done".equals(note.optString("status")) && !"done".equals(state) && !"archived".equals(state);
    }

    private static String state(JSONObject note) {
        String state = note.optString("user_state", "");
        return state.isEmpty() || "null".equals(state) ? "new" : state;
    }

    private static long created(JSONObject note, long now) {
        long t = Times.parse(note.optString("created_at", null));
        return t < 0 ? now : t;
    }

    private static JSONArray cards(List<JSONObject> notes, int limit) throws JSONException {
        JSONArray out = new JSONArray();
        for (int i = 0; i < Math.min(limit, notes.size()); i++) out.put(card(notes.get(i)));
        return out;
    }

    private static JSONObject card(JSONObject note) throws JSONException {
        String title = note.optString("title", "");
        return new JSONObject()
                .put("id", note.optString("id"))
                .put("title", title.isEmpty() || "null".equals(title) ? "Untitled" : title)
                .put("category", note.opt("category"))
                .put("intent", note.opt("intent"))
                .put("platform", note.opt("platform"))
                .put("thumbnail_url", note.opt("thumbnail_url"))
                .put("status", note.opt("status"))
                .put("user_state", state(note))
                .put("created_at", note.opt("created_at"))
                .put("remind_at", note.opt("remind_at"));
    }
}

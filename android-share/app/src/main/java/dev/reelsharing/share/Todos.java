package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Every open to-do across the saves, newest save first. Worked out on the phone, no network. */
final class Todos {
    static final class Item {
        final JSONObject note;
        final JSONObject action;

        Item(JSONObject note, JSONObject action) {
            this.note = note;
            this.action = action;
        }

        String noteId() { return note.optString("id"); }
        String actionId() { return action.optString("id"); }
        String text() { return action.optString("text"); }
    }

    private Todos() {}

    static List<Item> open(JSONArray notes) {
        List<Item> out = new ArrayList<>();
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null || !Recap.isOpen(note)) continue;
            JSONArray actions = note.optJSONArray("next_actions");
            for (int j = 0; actions != null && j < actions.length(); j++) {
                JSONObject action = actions.optJSONObject(j);
                if (action != null && !action.optBoolean("done") && !action.optString("text").isEmpty()) {
                    out.add(new Item(note, action));
                }
            }
        }
        return out;
    }

    static int done(JSONArray notes) {
        int n = 0;
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            JSONArray actions = note == null ? null : note.optJSONArray("next_actions");
            for (int j = 0; actions != null && j < actions.length(); j++) {
                JSONObject action = actions.optJSONObject(j);
                if (action != null && action.optBoolean("done")) n++;
            }
        }
        return n;
    }

    /** Saves with a reminder still to come or already due, soonest first. */
    static List<JSONObject> reminded(JSONArray notes) {
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note != null && Recap.isOpen(note) && Times.parse(note.optString("remind_at", null)) >= 0) out.add(note);
        }
        java.util.Collections.sort(out, (a, b) -> Long.compare(Times.parse(a.optString("remind_at", null)), Times.parse(b.optString("remind_at", null))));
        return out;
    }
}

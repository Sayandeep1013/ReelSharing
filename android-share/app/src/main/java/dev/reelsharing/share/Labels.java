package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/** Display words for the memory layer (kept in step with the web app's lib/memory.ts). */
final class Labels {
    private Labels() {}

    static String intent(String intent) {
        if (intent == null) return "";
        switch (intent) {
            case "try": return "To try";
            case "learn": return "To learn";
            case "buy": return "To buy";
            case "watch": return "To watch";
            case "visit": return "To visit";
            case "inspiration": return "Inspiration";
            case "reference": return "Reference";
            case "fun": return "Just for fun";
            default: return "";
        }
    }

    static String state(String state) {
        if ("new".equals(state)) return "New";
        if ("done".equals(state)) return "Done";
        if ("archived".equals(state)) return "Archived";
        return "";
    }

    static String platform(String platform) {
        if (platform == null || platform.isEmpty() || "null".equals(platform)) return "LINK";
        return platform.toUpperCase(Locale.ROOT);
    }

    static boolean inProgress(String status) {
        return status != null && !"done".equals(status) && !"failed".equals(status);
    }

    static String duration(double seconds) {
        if (seconds <= 0) return "";
        int s = (int) Math.round(seconds);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /** Best cover: our stored first frame (stable), else the platform thumbnail (may expire). */
    static String cover(JSONObject note) {
        JSONArray frames = note.optJSONArray("note_frames");
        String best = null;
        int bestIndex = Integer.MAX_VALUE;
        if (frames != null) {
            for (int i = 0; i < frames.length(); i++) {
                JSONObject frame = frames.optJSONObject(i);
                if (frame == null) continue;
                String url = frame.optString("public_url", "");
                int index = frame.optInt("frame_index", i);
                if (url.startsWith("https://") && index < bestIndex) {
                    best = url;
                    bestIndex = index;
                }
            }
        }
        if (best != null) return best;
        String thumb = note.optString("thumbnail_url", "");
        return thumb.startsWith("https://") ? thumb : null;
    }

    static int openActions(JSONObject note) {
        JSONArray actions = note.optJSONArray("next_actions");
        int open = 0;
        if (actions != null) {
            for (int i = 0; i < actions.length(); i++) {
                JSONObject action = actions.optJSONObject(i);
                if (action != null && !action.optBoolean("done")) open++;
            }
        }
        return open;
    }

    /** Filter tabs on the vault screen. */
    static boolean matches(JSONObject note, String filter) {
        String state = note.optString("user_state", "new");
        switch (filter) {
            case "new": return "new".equals(state);
            case "done": return "done".equals(state);
            case "all": return true;
            default: return !"done".equals(state) && !"archived".equals(state);
        }
    }
}

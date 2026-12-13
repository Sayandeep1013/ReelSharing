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

    /** Every stored frame of a save, in order: what a long press flips through. */
    static java.util.List<String> frames(JSONObject note) {
        JSONArray frames = note.optJSONArray("note_frames");
        java.util.TreeMap<Integer, String> ordered = new java.util.TreeMap<>();
        for (int i = 0; frames != null && i < frames.length(); i++) {
            JSONObject frame = frames.optJSONObject(i);
            String url = frame == null ? "" : frame.optString("public_url", "");
            if (url.startsWith("https://")) ordered.put(frame.optInt("frame_index", i), url);
        }
        java.util.List<String> out = new java.util.ArrayList<>(ordered.values());
        if (out.isEmpty() && cover(note) != null) out.add(cover(note));
        return out;
    }

    /**
     * Best cover: the sharp copy of the platform's cover kept in our bucket (saves from 0.10.1
     * on), else our stored first frame (stable, but soft on older saves), else the platform
     * thumbnail (may expire).
     */
    static String cover(JSONObject note) {
        String kept = note.optString("thumbnail_url", "");
        if (kept.startsWith("https://") && kept.contains("/storage/v1/object/public/frames/")
                && kept.endsWith("/cover.jpg")) return kept;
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

    /** What a save is about, as the server sorted it ("Web design"). */
    static java.util.List<String> topics(JSONObject note) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONArray links = note.optJSONArray("note_topics");
        for (int i = 0; links != null && i < links.length(); i++) {
            JSONObject link = links.optJSONObject(i);
            JSONObject topic = link == null ? null : link.optJSONObject("topics");
            if (topic != null && !topic.optString("name").isEmpty()) out.add(topic.optString("name"));
        }
        return out;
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

    /** reel / short / video / post, from the link (for placeholder titles). */
    static String kind(JSONObject note) {
        String url = note.optString("original_url", "").toLowerCase(Locale.ROOT);
        if (url.contains("/reel")) return "reel";
        if (url.contains("/shorts/")) return "short";
        if (url.contains("youtube.com") || url.contains("youtu.be") || url.contains("tiktok.com")) return "video";
        if (url.contains("/p/") || url.contains("reddit.com")) return "post";
        return "upload".equals(note.optString("platform")) ? "video" : "link";
    }

    /** The note's title, or an honest placeholder while it's processing or after it failed. */
    static String title(JSONObject note) {
        String title = note.optString("title", "").trim();
        boolean placeholder = title.isEmpty() || "null".equals(title) || title.startsWith("Processing");
        if (!placeholder) return title;
        String status = note.optString("status");
        String what = platformWord(note.optString("platform", "")) + kind(note);
        if ("failed".equals(status)) return "Couldn't save this " + what;
        if (inProgress(status)) return "Saving your " + what + "…";
        return "Untitled save";
    }

    private static String platformWord(String platform) {
        switch (platform) {
            case "instagram": return "Instagram ";
            case "youtube": return "YouTube ";
            case "tiktok": return "TikTok ";
            case "reddit": return "Reddit ";
            default: return "";
        }
    }

    /** {reason, next step}, in step with the web app's lib/processing-failure.ts. */
    static String[] failure(String platform, String diagnostic) {
        String d = diagnostic == null ? "" : diagnostic.toLowerCase(Locale.ROOT);
        String upload = "If you have a copy you're allowed to upload, use Upload in the web vault.";
        if (d.contains("interrupted")) {
            return new String[]{"Processing was interrupted because the server restarted.", "Tap Retry this link. Nothing was lost."};
        }
        if (d.contains("ai summary step failed")) {
            return new String[]{"The AI summary service didn't respond.", "Wait a minute, then tap Retry this link."};
        }
        if (d.contains("longer than the 3-minute")) {
            return new String[]{"This video is longer than the 3-minute limit.", upload};
        }
        if (d.contains("did not produce a video") || d.contains("returned no video")) {
            return new String[]{"The platform didn't hand over the video.", "Tap Retry this link: ReelSharing now reads the post's caption instead."};
        }
        if ("youtube".equals(platform) && d.contains("bot") && (d.contains("confirm") || d.contains("sign in"))) {
            return new String[]{"YouTube blocked the automated fetch.", "Tap Retry this link: ReelSharing now falls back to captions and the description."};
        }
        if ("instagram".equals(platform) && (d.contains("login") || d.contains("log in") || d.contains("cookies")
                || d.contains("rate-limit") || d.contains("private"))) {
            return new String[]{"Instagram blocked the server from downloading the video.",
                    "Tap Retry this link: ReelSharing now reads the post's caption and cover instead."};
        }
        return new String[]{"ReelSharing couldn't finish processing this.", "Check that the link still works, then tap Retry this link."};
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

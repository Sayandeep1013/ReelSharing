package dev.reelsharing.share;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ShareLinks {
    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\\x22]+", Pattern.CASE_INSENSITIVE);
    private static final String[] HOSTS = {
        "instagram.com", "youtube.com", "youtu.be", "reddit.com", "redd.it",
        "tiktok.com", "twitter.com", "x.com", "vimeo.com"
    };

    static String extract(CharSequence... parts) {
        for (CharSequence part : parts) {
            if (part == null || part.length() > 16384) continue;
            Matcher matcher = URL.matcher(part);
            while (matcher.find()) {
                String candidate = matcher.group().replaceAll("[).,;!\\]}'’]+$", "");
                if (candidate.length() > 2048) continue;
                try {
                    URI uri = URI.create(candidate);
                    String host = uri.getHost();
                    if (host == null || uri.getUserInfo() != null
                            || (uri.getPort() != -1 && uri.getPort() != 443)) continue;
                    host = host.toLowerCase(Locale.ROOT);
                    for (String allowed : HOSTS) {
                        if (host.equals(allowed) || host.endsWith("." + allowed)) {
                            return "https://" + host + uri.getRawPath()
                                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
                        }
                    }
                } catch (IllegalArgumentException ignored) {
                    // Continue to any other URL in the Android share text.
                }
            }
        }
        return null;
    }

    /**
     * The same video, whichever way its link was written: Instagram's ?igsh= and YouTube's
     * ?si= trackers, youtu.be vs watch?v= vs /shorts/, www. or m., a trailing slash. Used to
     * tell "you already saved this" without asking the server. Null for something unreadable.
     */
    static String key(String link) {
        if (link == null) return null;
        try {
            URI uri = URI.create(link.trim());
            String host = uri.getHost();
            if (host == null) return null;
            host = host.toLowerCase(Locale.ROOT).replaceFirst("^(www|m|mobile|old|vm|vt)\\.", "");
            String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
            String[] parts = path.split("/");
            if (host.endsWith("instagram.com")) {
                // /reel/ID, /reels/ID, /p/ID, /tv/ID, /<user>/reel/ID
                for (int i = 0; i + 1 < parts.length; i++) {
                    String p = parts[i];
                    if (p.equals("reel") || p.equals("reels") || p.equals("p") || p.equals("tv")) {
                        return "instagram:" + parts[i + 1];
                    }
                }
            }
            if (host.equals("youtu.be") && parts.length > 1) return "youtube:" + parts[1];
            if (host.endsWith("youtube.com")) {
                if (parts.length > 2 && (parts[1].equals("shorts") || parts[1].equals("live") || parts[1].equals("embed"))) {
                    return "youtube:" + parts[2];
                }
                String v = param(uri.getRawQuery(), "v");
                if (v != null) return "youtube:" + v;
            }
            return host + path.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The part of {@link #key} that is the video's own id, to look it up quickly. */
    static String keyToken(String key) {
        if (key == null) return null;
        int at = Math.max(key.lastIndexOf(':'), key.lastIndexOf('/'));
        return key.substring(at + 1);
    }

    /** The server's platform name for a link (backend/services/downloader.py). */
    static String platform(String link) {
        String u = link == null ? "" : link.toLowerCase(Locale.ROOT);
        if (u.contains("youtube.com") || u.contains("youtu.be")) return "youtube";
        if (u.contains("instagram.com")) return "instagram";
        if (u.contains("tiktok.com")) return "tiktok";
        if (u.contains("twitter.com") || u.contains("x.com")) return "twitter";
        if (u.contains("reddit.com") || u.contains("redd.it")) return "reddit";
        if (u.contains("vimeo.com")) return "vimeo";
        return "other";
    }

    /** "Instagram reel", "YouTube short", "TikTok video": what a shared link is, in words. */
    static String describe(String link) {
        String u = link == null ? "" : link.toLowerCase(Locale.ROOT);
        String kind = u.contains("/reel") ? "reel" : u.contains("/shorts/") ? "short"
                : u.contains("reddit.com") || u.contains("redd.it") || u.contains("instagram.com/p/") ? "post" : "video";
        switch (platform(link)) {
            case "instagram": return "Instagram " + kind;
            case "youtube": return "YouTube " + kind;
            case "tiktok": return "TikTok " + kind;
            case "reddit": return "Reddit " + kind;
            case "twitter": return "X " + kind;
            case "vimeo": return "Vimeo " + kind;
            default: return kind;
        }
    }

    private static String param(String query, String name) {
        if (query == null) return null;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name) && eq + 1 < pair.length()) return pair.substring(eq + 1);
        }
        return null;
    }

    private ShareLinks() {}
}

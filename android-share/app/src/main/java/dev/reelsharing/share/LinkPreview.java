package dev.reelsharing.share;

import android.net.Uri;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/**
 * What a shared link is, in a few seconds and straight from the phone: caption, author and a
 * picture. Shown in the notification and the vault row right away, while the server (which may
 * be asleep) does the real work.
 *
 * <p>YouTube and TikTok answer their public oEmbed endpoints. Everything else (Instagram,
 * Reddit…) goes through Jina Reader, the same public page reader the server uses for its caption
 * fallback (backend/services/page_reader.py), without a key: each phone stays far below its
 * free per-IP limit. Nothing here is needed for the save itself: a failure just leaves the
 * notification as it was.
 */
final class LinkPreview {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int TIMEOUT_MS = 12_000;
    // Same rules as page_reader.py.
    private static final Pattern IG_TITLE =
            Pattern.compile("^(.+?) on Instagram: ?[\"“](.*)[\"”]\\s*$", Pattern.DOTALL);
    private static final Pattern STATS_PREFIX =
            Pattern.compile("^[\\d.,KMB]+ likes?, [\\d.,KMB]+ comments? - (\\S+) on ([^:]+): ?", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE = Pattern.compile("!\\[([^\\]]*)\\]\\((https?://[^)\\s]+)\\)");

    /** A preview; any field may be empty. */
    static final class Preview {
        String title = "";     // one line: the caption's first line, or the page title
        String caption = "";   // a few lines of the caption
        String author = "";
        String image = "";     // best picture to show; a platform link that may expire

        boolean isEmpty() {
            return title.isEmpty() && caption.isEmpty() && image.isEmpty();
        }

        JSONObject toJson() {
            JSONObject out = new JSONObject();
            try {
                out.put("title", title).put("caption", caption).put("author", author).put("image", image);
            } catch (JSONException ignored) {
                // Plain strings only.
            }
            return out;
        }

        static Preview fromJson(JSONObject json) {
            Preview p = new Preview();
            if (json == null) return p;
            p.title = json.optString("title", "");
            p.caption = json.optString("caption", "");
            p.author = json.optString("author", "");
            p.image = json.optString("image", "");
            return p;
        }
    }

    private LinkPreview() {}

    /** Blocks for a few seconds at most; null when nothing useful came back. Never on the main thread. */
    static Preview fetch(String url) {
        try {
            String platform = ShareLinks.platform(url);
            Preview p;
            if ("youtube".equals(platform)) {
                p = fromOembed(get("https://www.youtube.com/oembed?format=json&url=" + Uri.encode(url), null));
            } else if ("tiktok".equals(platform)) {
                p = fromOembed(get("https://www.tiktok.com/oembed?url=" + Uri.encode(url), null));
            } else {
                JSONObject answer = get("https://r.jina.ai/" + url, "15");
                p = fromReader(answer == null ? null : answer.optJSONObject("data"));
            }
            return p == null || p.isEmpty() ? null : p;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** YouTube/TikTok oEmbed: title (TikTok's is the caption), author_name, thumbnail_url. */
    static Preview fromOembed(JSONObject o) {
        if (o == null) return null;
        Preview p = new Preview();
        String title = o.optString("title", "").trim();
        p.caption = clip(title, 300);
        p.title = firstLine(title);
        p.author = o.optString("author_name", "").trim();
        String thumb = o.optString("thumbnail_url", "");
        p.image = thumb.startsWith("https://") ? thumb : "";
        return p;
    }

    /** Jina Reader's "data": the page's title, description, meta tags and content as markdown. */
    static Preview fromReader(JSONObject data) {
        if (data == null) return null;
        Preview p = new Preview();
        String title = data.optString("title", "").trim();
        String description = data.optString("description", "").trim();
        String caption = "";
        Matcher ig = IG_TITLE.matcher(title);
        if (ig.matches()) {
            p.author = ig.group(1).trim();
            caption = ig.group(2).trim();
        }
        Matcher stats = STATS_PREFIX.matcher(description);
        if (stats.find()) {
            if (p.author.isEmpty()) p.author = stats.group(1);
            description = stripQuotes(description.substring(stats.end()).trim());
        }
        String text = !caption.isEmpty() ? caption : description;
        if (caption.isEmpty() && "Instagram".equals(title)) title = "";   // a login wall, not the post
        p.caption = clip(text, 300);
        p.title = !text.isEmpty() ? firstLine(text) : firstLine(title);
        List<String> pictures = pictures(data);
        p.image = pictures.isEmpty() ? "" : pictures.get(0);
        return p;
    }

    /**
     * The post's pictures, best first. A picture in the page itself comes before og:image,
     * because Instagram's og:image is a 640x640 square crop of a vertical reel. Profile pictures
     * and tiny ones (s150x150) are skipped.
     */
    static List<String> pictures(JSONObject data) {
        List<String> out = new ArrayList<>();
        Matcher m = IMAGE.matcher(data.optString("content", ""));
        while (m.find()) {
            String label = m.group(1).toLowerCase(Locale.ROOT);
            String link = m.group(2);
            if (label.contains("profile picture") || link.contains("s150x150") || link.contains(".gif")) continue;
            if (link.startsWith("https://") && !out.contains(link)) out.add(link);
        }
        JSONObject meta = data.optJSONObject("metadata");
        if (meta != null) {
            for (String key : new String[]{"og:image", "twitter:image", "og:image:secure_url"}) {
                String link = meta.optString(key, "");
                if (link.startsWith("https://") && !out.contains(link)) out.add(link);
            }
        }
        return out;
    }

    static String firstLine(String text) {
        for (String line : text.split("\n")) {
            String clean = stripQuotes(line.trim());
            if (!clean.isEmpty()) return clip(clean, 120);
        }
        return "";
    }

    private static String stripQuotes(String s) {
        return s.replaceAll("^[\"“”]+|[\"“”]+$", "").trim();
    }

    private static String clip(String s, int max) {
        s = s.trim();
        return s.length() <= max ? s : s.substring(0, max - 1).trim() + "…";
    }

    private static JSONObject get(String address, String readerTimeout) {
        HttpsURLConnection conn = null;
        try {
            conn = (HttpsURLConnection) new URL(address).openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "ReelSharing-Android");
            if (readerTimeout != null) conn.setRequestProperty("X-Timeout", readerTimeout);
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (out.size() + n > MAX_BYTES) return null;
                    out.write(buffer, 0, n);
                }
                return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}

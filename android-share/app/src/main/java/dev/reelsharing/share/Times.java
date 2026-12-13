package dev.reelsharing.share;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ISO-8601 timestamps from Supabase, without java.time (minSdk 23). */
final class Times {
    private static final Pattern ISO = Pattern.compile(
            "(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}(?::?\\d{2})?)?");

    private Times() {}

    /** "just now", "5 minutes ago", "yesterday", "5 days ago", "3 weeks ago". Empty for an unknown time. */
    static String ago(long at) {
        if (at <= 0) return "";
        long minutes = Math.max(0, (System.currentTimeMillis() - at) / 60_000);
        if (minutes < 1) return "just now";
        if (minutes < 60) return minutes + (minutes == 1 ? " minute ago" : " minutes ago");
        long hours = minutes / 60;
        if (hours < 24) return hours + (hours == 1 ? " hour ago" : " hours ago");
        long days = hours / 24;
        if (days == 1) return "yesterday";
        if (days < 14) return days + " days ago";
        if (days < 60) return (days / 7) + " weeks ago";
        return (days / 30) + " months ago";
    }

    /** "Saved 5 days ago", from a save's created_at; empty when it has none. */
    static String saved(org.json.JSONObject note) {
        String ago = ago(parse(note.optString("created_at", "")));
        return ago.isEmpty() ? "" : "Saved " + ago;
    }

    /** Milliseconds since the epoch, or -1 when the value is missing or unreadable. */
    static long parse(String value) {
        if (value == null || value.isEmpty() || "null".equals(value)) return -1;
        Matcher m = ISO.matcher(value.trim());
        if (!m.lookingAt()) return -1;
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        c.clear();
        c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)),
                Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)));
        long ms = c.getTimeInMillis();
        String fraction = m.group(7);
        if (fraction != null) ms += Integer.parseInt((fraction + "00").substring(0, 3));
        String zone = m.group(8);
        if (zone != null && !"Z".equals(zone)) {
            int sign = zone.charAt(0) == '-' ? -1 : 1;
            String digits = zone.substring(1).replace(":", "");
            int hours = Integer.parseInt(digits.substring(0, 2));
            int minutes = digits.length() >= 4 ? Integer.parseInt(digits.substring(2, 4)) : 0;
            ms -= sign * (hours * 3_600_000L + minutes * 60_000L);
        }
        return ms;
    }

    static String iso(long ms) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(ms));
    }
}

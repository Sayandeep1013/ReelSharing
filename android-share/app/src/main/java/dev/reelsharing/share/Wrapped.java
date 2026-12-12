package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * The numbers behind Reel Wrapped, for one month or for everything (docs/profile.md). It only
 * knows what was saved, so it says "you saved", never "you watched".
 */
final class Wrapped {
    static final int MIN_SAVES = 10;
    private static final long DAY = 24 * 3600_000L;
    private static final String[] WEEKDAYS = {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};

    int saves;
    int minutes;
    int acted;                                        // marked done, or a to-do ticked
    int neverOpened;
    List<Map.Entry<String, Integer>> topics = new ArrayList<>();
    String rising;                                    // a topic saved more than in the month before
    int risingNow, risingBefore;
    int[] hours = new int[24];
    String weekday;                                   // null when no day stands out
    JSONObject forgotten;                             // the oldest save never opened
    String type, typeWhy;

    private Wrapped() {}

    /** A month as "2026-12", in the phone's own time zone. */
    static String month(long at, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone, Locale.ROOT);
        c.setTimeInMillis(at);
        return String.format(Locale.ROOT, "%04d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1);
    }

    private static String before(String month) {
        int year = Integer.parseInt(month.substring(0, 4));
        int m = Integer.parseInt(month.substring(5));
        return m == 1 ? String.format(Locale.ROOT, "%04d-12", year - 1) : String.format(Locale.ROOT, "%04d-%02d", year, m - 1);
    }

    /** Months with enough saves for a Wrapped, newest first. */
    static List<String> months(JSONArray notes, TimeZone zone) {
        java.util.TreeMap<String, Integer> all = new java.util.TreeMap<>(java.util.Collections.reverseOrder());
        for (JSONObject note : in(notes, null, zone)) {
            String month = month(Times.parse(note.optString("created_at")), zone);
            Integer n = all.get(month);
            all.put(month, n == null ? 1 : n + 1);
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : all.entrySet()) if (e.getValue() >= MIN_SAVES) out.add(e.getKey());
        return out;
    }

    /** Finished saves of one month (null: all of them). A save that failed was never really saved. */
    private static List<JSONObject> in(JSONArray notes, String month, TimeZone zone) {
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null || !"done".equals(note.optString("status"))) continue;
            long at = Times.parse(note.optString("created_at"));
            if (at >= 0 && (month == null || month.equals(month(at, zone)))) out.add(note);
        }
        return out;
    }

    static int counted(JSONArray notes) {
        return in(notes, null, TimeZone.getDefault()).size();
    }

    /** Null when there's too little to say. */
    static Wrapped of(JSONArray notes, String month, long now, TimeZone zone) {
        List<JSONObject> saves = in(notes, month, zone);
        if (saves.size() < MIN_SAVES) return null;
        Wrapped w = new Wrapped();
        w.saves = saves.size();
        double seconds = 0;
        int[] days = new int[7];
        int late = 0;
        long oldest = Long.MAX_VALUE;
        for (JSONObject note : saves) {
            double length = note.optDouble("duration_seconds", 0);
            if (length > 0) seconds += length;       // also false for NaN
            if (Interests.acted(note)) w.acted++;
            long at = Times.parse(note.optString("created_at"));
            Calendar c = Calendar.getInstance(zone, Locale.ROOT);
            c.setTimeInMillis(at);
            int hour = c.get(Calendar.HOUR_OF_DAY);
            w.hours[hour]++;
            if (hour >= 22 || hour < 4) late++;
            days[c.get(Calendar.DAY_OF_WEEK) - 1]++;
            if (note.optInt("open_count") > 0 || Interests.acted(note)) continue;
            w.neverOpened++;
            if (at < oldest && now - at > DAY) {     // saved a moment ago isn't forgotten
                oldest = at;
                w.forgotten = note;
            }
        }
        w.minutes = (int) Math.round(seconds / 60);
        w.topics = Interests.count(saves);

        int best = 0;
        for (int d = 1; d < 7; d++) if (days[d] > days[best]) best = d;
        if (days[best] * 4 >= w.saves) w.weekday = WEEKDAYS[best];   // a quarter of all saves on one day

        if (month != null) w.findRising(in(notes, before(month), zone));
        w.findType(late);
        return w;
    }

    private void findRising(List<JSONObject> before) {
        if (before.isEmpty()) return;
        Map<String, Integer> then = new java.util.HashMap<>();
        for (Map.Entry<String, Integer> e : Interests.count(before)) then.put(e.getKey(), e.getValue());
        int most = 1;                                // one more save isn't a trend
        for (Map.Entry<String, Integer> e : topics) {
            int was = then.containsKey(e.getKey()) ? then.get(e.getKey()) : 0;
            if (e.getValue() - was > most) {
                most = e.getValue() - was;
                rising = e.getKey();
                risingNow = e.getValue();
                risingBefore = was;
            }
        }
    }

    private void findType(int late) {
        int top = topics.isEmpty() ? 0 : topics.get(0).getValue();
        if (acted * 2 >= saves) {
            type = "The Doer";
            typeWhy = "You did something with " + acted + " of " + saves + " saves.";
        } else if (top * 2 >= saves) {
            type = "The Specialist";
            typeWhy = top + " of " + saves + " saves are about " + topics.get(0).getKey() + ".";
        } else if (late * 5 >= saves * 2) {
            type = "The Night Saver";
            typeWhy = late + " of " + saves + " saves came in after 10 at night.";
        } else if (topics.size() * 10 >= saves * 8) {
            type = "The Explorer";
            typeWhy = saves + " saves, " + topics.size() + " different topics.";
        } else {
            type = "The Collector";
            typeWhy = saves + " saves, and " + (saves - acted) + " still waiting for you.";
        }
    }

    /** "Evening", for the part of the day with the most saves. */
    String dayPart() {
        int[] parts = new int[4];
        for (int h = 0; h < 24; h++) parts[h >= 5 && h < 12 ? 0 : h >= 12 && h < 17 ? 1 : h >= 17 && h < 22 ? 2 : 3] += hours[h];
        int best = 0;
        for (int i = 1; i < 4; i++) if (parts[i] > parts[best]) best = i;
        return new String[]{"Morning", "Afternoon", "Evening", "Night"}[best];
    }
}

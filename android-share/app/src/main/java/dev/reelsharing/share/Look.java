package dev.reelsharing.share;

import android.content.Context;
import android.content.SharedPreferences;

/** What the user set in Settings. Kept on the phone; none of it is needed by the server. */
final class Look {
    private static final String PREFS = "look";

    /** The colours offered in Settings, in order. The first is the default. */
    static final String[] COLOURS = {"Orange", "Red", "Amber", "Green", "Paper"};
    static final int[] COLOUR_VALUES = {0xFFFF5A1F, 0xFFFF4B4B, 0xFFFFB224, 0xFF9CCB5A, 0xFFF2EFE8};

    static final String[] STARTS = {"Home", "Saves", "Ask"};
    /** What a swipe on a to-do does. */
    static final String DONE = "Done", REMIND = "Remind me", OPEN = "Open", NOTHING = "Nothing";
    static final String[] RIGHT = {DONE, OPEN, NOTHING};
    static final String[] LEFT = {REMIND, OPEN, NOTHING};

    private Look() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String colourName(Context context) {
        return pick(prefs(context).getString("colour", COLOURS[0]), COLOURS);
    }

    static int colour(Context context) {
        String name = colourName(context);
        for (int i = 0; i < COLOURS.length; i++) if (COLOURS[i].equals(name)) return COLOUR_VALUES[i];
        return COLOUR_VALUES[0];
    }

    static void setColour(Context context, String name) {
        prefs(context).edit().putString("colour", pick(name, COLOURS)).apply();
        Sheet.SIGNAL = colour(context);
    }

    static String start(Context context) { return pick(prefs(context).getString("start", STARTS[0]), STARTS); }
    static String right(Context context) { return pick(prefs(context).getString("right", DONE), RIGHT); }
    static String left(Context context) { return pick(prefs(context).getString("left", REMIND), LEFT); }

    static void set(Context context, String key, String value) {
        prefs(context).edit().putString(key, value).apply();
    }

    static boolean on(Context context, String key) {
        return prefs(context).getBoolean(key, !"sunday".equals(key));   // the Sunday pick is off until asked for
    }

    static void setOn(Context context, String key, boolean value) {
        prefs(context).edit().putBoolean(key, value).apply();
    }

    static boolean vibrate(Context context) { return on(context, "vibrate"); }
    static boolean notifyReady(Context context) { return on(context, "ready"); }
    static boolean notifyReminders(Context context) { return on(context, "reminders"); }
    static boolean sundayPick(Context context) { return on(context, "sunday"); }

    /** Covers across in the Saves grid: 2, 3 or 4. 0 means the list. */
    static int columns(Context context) {
        int n = prefs(context).getInt("columns", 3);
        return n == 0 || (n >= 2 && n <= 4) ? n : 3;
    }

    static void setColumns(Context context, int n) {
        prefs(context).edit().putInt("columns", n).apply();
    }

    static boolean oldestFirst(Context context) { return prefs(context).getBoolean("oldest", false); }
    static void setOldestFirst(Context context, boolean value) { prefs(context).edit().putBoolean("oldest", value).apply(); }

    static void clear(Context context) {
        prefs(context).edit().clear().apply();
        Sheet.SIGNAL = COLOUR_VALUES[0];
    }

    private static String pick(String value, String[] allowed) {
        for (String a : allowed) if (a.equals(value)) return a;
        return allowed[0];
    }
}

package dev.reelsharing.share;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** "Remind me" on a save: the reminder it has, or a sheet to set one. */
final class ReminderViews {
    private ReminderViews() {}

    static View line(Activity activity, String noteId, JSONObject note, Runnable changed) {
        long at = Times.parse(note.optString("remind_at"));
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        boolean due = at >= 0 && at <= System.currentTimeMillis();
        String words = at < 0 ? "REMIND ME  →" : (due ? "REMINDER WAS " : "REMINDER  ") + when(activity, at).toUpperCase(Locale.getDefault());
        TextView text = Sheet.text(activity, words, 11, at < 0 ? Sheet.MUTED : due ? Sheet.SIGNAL : Sheet.TEXT, Sheet.MONO);
        text.setLetterSpacing(0.1f);
        text.setPadding(0, Sheet.px(activity, 12), Sheet.px(activity, 12), Sheet.px(activity, 12));
        text.setOnClickListener(v -> pick(activity, noteId, changed));
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (at >= 0) {
            TextView clear = Sheet.text(activity, "CLEAR", 11, Sheet.SIGNAL, Sheet.MONO);
            clear.setLetterSpacing(0.1f);
            clear.setPadding(Sheet.px(activity, 12), Sheet.px(activity, 12), 0, Sheet.px(activity, 12));
            clear.setContentDescription("Clear the reminder");
            clear.setOnClickListener(v -> {
                Vault.get(activity).setReminder(noteId, -1);
                changed.run();
            });
            row.addView(clear);
        }
        return row;
    }

    /** "Tue 15 Dec, 9:00 am", on the phone's own 12 or 24 hour clock. */
    static String when(Activity activity, long at) {
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(at);
        boolean thisYear = then.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR);
        String day = DateFormat.format(thisYear ? "EEE d MMM" : "d MMM yyyy", new Date(at)).toString();
        return day + ", " + DateFormat.getTimeFormat(activity).format(new Date(at));
    }

    private static void pick(Activity activity, String noteId, Runnable changed) {
        Calendar evening = at(0, 19);
        Sheet sheet = new Sheet(activity).sticker("Reminder", Sheet.SIGNAL).title("When should I remind you?");
        if (evening.getTimeInMillis() > System.currentTimeMillis() + 30 * 60_000L) {
            sheet.secondary("This evening, " + clock(activity, evening), () -> set(activity, noteId, evening, changed));
        }
        Calendar tomorrow = at(1, 9);
        Calendar saturday = at(1, 9);
        while (saturday.get(Calendar.DAY_OF_WEEK) != Calendar.SATURDAY) saturday.add(Calendar.DATE, 1);
        Calendar week = at(7, 9);
        sheet.secondary("Tomorrow, " + clock(activity, tomorrow), () -> set(activity, noteId, tomorrow, changed))
                .secondary(when(activity, saturday.getTimeInMillis()), () -> set(activity, noteId, saturday, changed))
                .secondary("In a week, " + clock(activity, week), () -> set(activity, noteId, week, changed))
                .secondary("Pick a day and time…", () -> choose(activity, noteId, changed))
                .link("Not now", () -> { });
        Dialogs.show(activity, sheet.create());
    }

    private static String clock(Activity activity, Calendar at) {
        return DateFormat.getTimeFormat(activity).format(at.getTime());
    }

    private static Calendar at(int days, int hour) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DATE, days);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c;
    }

    private static void choose(Activity activity, String noteId, Runnable changed) {
        Calendar start = at(1, 9);
        DatePickerDialog dates = new DatePickerDialog(activity, (view, year, month, day) -> {
            Dialogs.show(activity, new TimePickerDialog(activity, (clock, hour, minute) -> {
                Calendar at = at(0, hour);
                at.set(year, month, day, hour, minute);
                set(activity, noteId, at, changed);
            }, 9, 0, DateFormat.is24HourFormat(activity)));
        }, start.get(Calendar.YEAR), start.get(Calendar.MONTH), start.get(Calendar.DAY_OF_MONTH));
        dates.getDatePicker().setMinDate(System.currentTimeMillis() - 1000);
        Dialogs.show(activity, dates);
    }

    private static void set(Activity activity, String noteId, Calendar at, Runnable changed) {
        if (at.getTimeInMillis() <= System.currentTimeMillis()) {
            Toast.makeText(activity, "That time has passed.", Toast.LENGTH_SHORT).show();
            return;
        }
        Vault.get(activity).setReminder(noteId, at.getTimeInMillis());
        Toast.makeText(activity, "Reminder set for " + when(activity, at.getTimeInMillis()), Toast.LENGTH_SHORT).show();
        changed.run();
    }
}

package dev.reelsharing.share;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The chat's text rules, without Android, so they can be tested (docs/ai-chat.md). */
final class ChatText {
    static final int BOLD = 0;
    static final int CITE = 1;    // [1]: opens that save
    static final int LABEL = 2;   // "Not in the reel:" and the like

    private static final Pattern LABELS = Pattern.compile(
            "^[*_#\\s]*(Not in the reels?|Not in your saves|From the web)\\s*:[*_]*\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*•]\\s+");
    private static final Pattern INLINE = Pattern.compile("\\*\\*(.+?)\\*\\*|\\[(\\d+(?:, \\d+)*)]|`([^`]+)`");
    private static final Pattern LIVE_REF = Pattern.compile(" ?\\[S\\d[^\\]\\n]*(?:]|$)| ?\\[S?$");
    private static final Set<String> COMMON = new HashSet<>(Arrays.asList((
            "a an and are about all any be can did do does for from give had has have how i in is it its list me my of on "
            + "one or please reel reels save saved saves say says show tell that the their them there these they this "
            + "those to video videos was were what when where which who why will with you your").split(" ")));

    private ChatText() {}

    /** One stretch of text that looks different. {@code value}: the save's number for CITE. */
    static final class Span {
        final int kind, start, end, value;

        Span(int kind, int start, int end, int value) {
            this.kind = kind;
            this.start = start;
            this.end = end;
            this.value = value;
        }
    }

    /** An answer ready to draw: plain text, and what is bold, a label or a link to a save. */
    static final class Styled {
        final StringBuilder text = new StringBuilder();
        final List<Span> spans = new ArrayList<>();
    }

    /** *Like this*, but not 2*3*4 or **bold**. There is no italic in the app, so only the stars go. */
    private static final Pattern ITALIC = Pattern.compile("(?<![*\\w])\\*(?![*\\s])([^*]+)(?<!\\s)\\*(?![*\\w])");

    /** The small part of Markdown that models use, turned into text with spans. */
    static Styled style(String answer) {
        Styled out = new Styled();
        for (String raw : answer.trim().replace("\r", "").split("\n", -1)) {
            String line = raw;
            if (line.trim().matches("\\|?[\\s:|-]*-{3,}[\\s:|-]*")) continue;   // a table's ruler, or ---
            Matcher label = LABELS.matcher(line);
            if (label.find()) {
                newLine(out);
                int start = out.text.length();
                out.text.append(label.group(1));
                out.spans.add(new Span(LABEL, start, out.text.length(), 0));
                line = line.substring(label.end());
                if (line.trim().isEmpty()) continue;
            }
            newLine(out);
            int start = out.text.length();
            if (line.trim().startsWith("|") && line.trim().endsWith("|") && line.trim().length() > 2) {
                String row = line.trim();
                line = row.substring(1, row.length() - 1).trim().replaceAll("\\s*\\|\\s*", "  ·  ");
            }
            boolean heading = line.matches("\\s*#{1,4}\\s+.*");
            if (heading) line = line.replaceFirst("\\s*#{1,4}\\s+", "").replace("**", "");
            Matcher bullet = BULLET.matcher(line);
            if (bullet.find()) line = (bullet.group(1).length() >= 2 ? "    " : "") + "•  " + line.substring(bullet.end());
            inline(out, ITALIC.matcher(line).replaceAll("$1"));
            if (heading) out.spans.add(new Span(BOLD, start, out.text.length(), 0));
        }
        return out;
    }

    private static void newLine(Styled out) {
        if (out.text.length() > 0) out.text.append('\n');
    }

    private static void inline(Styled out, String line) {
        Matcher m = INLINE.matcher(line);
        int from = 0;
        while (m.find()) {
            out.text.append(line, from, m.start());
            int start = out.text.length();
            if (m.group(1) != null) {
                inline(out, m.group(1));
                out.spans.add(new Span(BOLD, start, out.text.length(), 0));
            } else if (m.group(2) != null) {
                // "[1, 3]" is two links.
                out.text.append('[');
                String[] numbers = m.group(2).split(", ");
                for (int i = 0; i < numbers.length; i++) {
                    if (i > 0) out.text.append(", ");
                    int at = out.text.length();
                    out.text.append(numbers[i]);
                    if (numbers[i].length() < 4) {
                        out.spans.add(new Span(CITE, at, out.text.length(), Integer.parseInt(numbers[i])));
                    }
                }
                out.text.append(']');
            } else {
                out.text.append(m.group(3));
            }
            from = m.end();
        }
        out.text.append(line, from, line.length());
    }

    /** Text as it arrives: its save references aren't numbered yet, so they are left out. */
    static String live(String soFar) {
        return LIVE_REF.matcher(soFar).replaceAll("");
    }

    /** One line of the server's event stream, or null for blank lines and comments. */
    static JSONObject event(String line) {
        if (line == null || !line.startsWith("data:")) return null;
        try {
            return new JSONObject(line.substring(5).trim());
        } catch (JSONException e) {
            return null;
        }
    }

    /** "@ha" while a model's name is being typed, without the @; null otherwise. */
    static String mention(String typed) {
        String text = typed.trim();
        return text.matches("@[A-Za-z]*") && !typed.endsWith(" ") ? text.substring(1).toLowerCase(Locale.ROOT) : null;
    }

    /** The words of a question worth searching for. */
    static List<String> words(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{M}\\p{N}]+")) {
            if (word.length() < 2 || COMMON.contains(word)) continue;
            // "flaws" also finds "flaw": the search below looks inside words.
            out.add(word.length() > 4 && word.endsWith("s") && !word.endsWith("ss") ? word.substring(0, word.length() - 1) : word);
        }
        return new ArrayList<>(out);
    }

    /** How many of the words a save's search text has. */
    static int score(String search, List<String> words) {
        int score = 0;
        for (String word : words) if (search.contains(word)) score++;
        return score;
    }

    /** "$0.12", and "less than 1¢" for the tiny amounts a cheap model costs. */
    static String money(double dollars) {
        if (dollars > 0 && dollars < 0.01) return "less than 1¢";
        return String.format(Locale.ROOT, dollars == Math.rint(dollars) ? "$%.0f" : "$%.2f", dollars);
    }
}

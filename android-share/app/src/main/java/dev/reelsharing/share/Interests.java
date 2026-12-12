package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What someone seems to be into, worked out from their saves (docs/profile.md). Plain sums on the
 * phone: no AI, no network. A score is a guess from what was saved, never a fact about the person.
 */
final class Interests {
    static final int MIN_SAVES = 3;          // fewer saves than this say too little for a score
    static final int MAX_NODES = 40;
    private static final double HALF_LIFE_DAYS = 60;
    private static final double DAY = 24 * 3600_000.0;

    private Interests() {}

    static final class Topic {
        String name;
        int score;                                   // 0-100, the strongest topic is 100; -1: too few saves
        double points;
        double saved, opened, done, asked;           // where the points came from
        final List<JSONObject> saves = new ArrayList<>();   // newest first, as in the vault
    }

    static final class Link {
        int from, to, shared;
    }

    /**
     * Every topic, the strongest first. {@code asked}: when each save was last used in a chat answer.
     */
    static List<Topic> topics(JSONArray notes, Map<String, Long> asked, long now) {
        Map<String, Topic> all = new LinkedHashMap<>();
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null) continue;
            double[] p = points(note, asked.get(note.optString("id")), now);
            for (String name : new HashSet<>(Labels.topics(note))) {
                Topic t = all.get(name);
                if (t == null) {
                    t = new Topic();
                    t.name = name;
                    all.put(name, t);
                }
                t.saves.add(note);
                t.saved += p[0];
                t.opened += p[1];
                t.done += p[2];
                t.asked += p[3];
                t.points += p[0] + p[1] + p[2] + p[3];
            }
        }
        List<Topic> out = new ArrayList<>(all.values());
        double top = 0;
        for (Topic t : out) if (t.saves.size() >= MIN_SAVES) top = Math.max(top, t.points);
        for (Topic t : out) {
            t.score = t.saves.size() < MIN_SAVES || top <= 0 ? -1 : Math.max(1, (int) Math.round(100 * t.points / top));
        }
        Collections.sort(out, (a, b) -> {
            if (a.score != b.score) return Integer.compare(b.score, a.score);
            if (a.saves.size() != b.saves.size()) return Integer.compare(b.saves.size(), a.saves.size());
            int byPoints = Double.compare(b.points, a.points);
            return byPoints != 0 ? byPoints : a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    /** {saved, opened, done, asked}, each worth half as much every 60 days. */
    private static double[] points(JSONObject note, Long asked, long now) {
        long created = Times.parse(note.optString("created_at"));
        if (created < 0) created = now;
        long opened = Times.parse(note.optString("last_opened_at"));
        if (opened < 0) opened = created;
        int opens = note.optInt("open_count");
        double open = opens <= 0 ? 0 : 1 + Math.min(2, 0.5 * (opens - 1));
        // When something was ticked isn't kept; the last time the save was open is the closest there is.
        double done = acted(note) ? 2 : 0;
        return new double[]{fade(created, now), open * fade(opened, now), done * fade(opened, now),
                asked == null ? 0 : fade(asked, now)};
    }

    static boolean acted(JSONObject note) {
        if ("done".equals(note.optString("user_state"))) return true;
        JSONArray actions = note.optJSONArray("next_actions");
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject action = actions.optJSONObject(i);
            if (action != null && action.optBoolean("done")) return true;
        }
        return false;
    }

    private static double fade(long at, long now) {
        return Math.pow(0.5, Math.max(0, now - at) / DAY / HALF_LIFE_DAYS);
    }

    /** Which of these topics share saves, and how many. */
    static List<Link> links(List<Topic> topics) {
        List<Set<String>> ids = new ArrayList<>();
        for (Topic t : topics) {
            Set<String> own = new HashSet<>();
            for (JSONObject note : t.saves) own.add(note.optString("id"));
            ids.add(own);
        }
        List<Link> out = new ArrayList<>();
        for (int a = 0; a < topics.size(); a++) {
            for (int b = a + 1; b < topics.size(); b++) {
                int shared = 0;
                for (String id : ids.get(a)) if (ids.get(b).contains(id)) shared++;
                if (shared == 0) continue;
                Link link = new Link();
                link.from = a;
                link.to = b;
                link.shared = shared;
                out.add(link);
            }
        }
        return out;
    }

    /** The topics the graph shows: the ones with the most behind them. */
    static List<Topic> strongest(List<Topic> topics) {
        List<Topic> out = new ArrayList<>(topics);
        Collections.sort(out, (a, b) -> Double.compare(b.points, a.points));
        return out.size() <= MAX_NODES ? out : new ArrayList<>(out.subList(0, MAX_NODES));
    }

    /**
     * Where each circle goes: linked ones pull together, all of them push apart, none overlap.
     * The same topics always land in the same place. Returns {x, y} per circle, inside the box.
     */
    static float[][] layout(float[] radius, List<Link> links, float width, float height, float gap) {
        int n = radius.length;
        double[] x = new double[n];
        double[] y = new double[n];
        double cx = width / 2.0;
        double cy = height / 2.0;
        for (int i = 0; i < n; i++) {   // a sunflower spiral, the strongest in the middle
            double angle = i * 2.399963;
            double r = Math.sqrt((i + 0.0) / Math.max(1, n)) * 0.45;
            x[i] = cx + Math.cos(angle) * r * width;
            y[i] = cy + Math.sin(angle) * r * height;
        }
        double ideal = Math.sqrt(width * (double) height / Math.max(1, n)) * 0.8;
        int rounds = 260;
        for (int round = 0; round < rounds; round++) {
            double heat = ideal * 0.25 * (1 - round / (double) rounds);
            double[] dx = new double[n];
            double[] dy = new double[n];
            for (int a = 0; a < n; a++) {
                dx[a] += (cx - x[a]) * 0.02;
                dy[a] += (cy - y[a]) * 0.02;
                for (int b = a + 1; b < n; b++) {
                    double ox = x[a] - x[b];
                    double oy = y[a] - y[b];
                    double d = Math.max(1, Math.sqrt(ox * ox + oy * oy));
                    double push = ideal * ideal / d / d * 0.12;
                    dx[a] += ox * push;
                    dy[a] += oy * push;
                    dx[b] -= ox * push;
                    dy[b] -= oy * push;
                }
            }
            for (Link link : links) {
                double ox = x[link.to] - x[link.from];
                double oy = y[link.to] - y[link.from];
                double pull = 0.25 + 0.05 * Math.min(3, link.shared);   // weaker, and groups end up tangled
                dx[link.from] += ox * pull;
                dy[link.from] += oy * pull;
                dx[link.to] -= ox * pull;
                dy[link.to] -= oy * pull;
            }
            for (int i = 0; i < n; i++) {
                double d = Math.sqrt(dx[i] * dx[i] + dy[i] * dy[i]);
                double step = d > heat && d > 0 ? heat / d : 1;
                x[i] = inside(x[i] + dx[i] * step, radius[i], width);
                y[i] = inside(y[i] + dy[i] * step, radius[i], height);
            }
            separate(x, y, radius, width, height, gap);
        }
        for (int i = 0; i < 80; i++) separate(x, y, radius, width, height, gap);
        float[][] out = new float[n][2];
        for (int i = 0; i < n; i++) {
            out[i][0] = (float) x[i];
            out[i][1] = (float) y[i];
        }
        return out;
    }

    private static void separate(double[] x, double[] y, float[] radius, float width, float height, float gap) {
        for (int a = 0; a < x.length; a++) {
            for (int b = a + 1; b < x.length; b++) {
                double ox = x[a] - x[b];
                double oy = y[a] - y[b];
                double d = Math.sqrt(ox * ox + oy * oy);
                double need = radius[a] + radius[b] + gap;
                if (d >= need) continue;
                if (d < 0.01) {
                    ox = 1;
                    oy = 0;
                    d = 1;
                }
                double move = (need - d) / 2;
                x[a] = inside(x[a] + ox / d * move, radius[a], width);
                y[a] = inside(y[a] + oy / d * move, radius[a], height);
                x[b] = inside(x[b] - ox / d * move, radius[b], width);
                y[b] = inside(y[b] - oy / d * move, radius[b], height);
            }
        }
    }

    private static double inside(double value, float radius, float size) {
        return Math.max(radius, Math.min(size - radius, value));
    }

    /** The topic called this, or null once its last save is gone. */
    static Topic find(List<Topic> topics, String name) {
        for (Topic t : topics) if (t.name.equals(name)) return t;
        return null;
    }

    /** Saves per topic, the most first; equal ones by name. */
    static List<Map.Entry<String, Integer>> count(List<JSONObject> notes) {
        Map<String, Integer> all = new HashMap<>();
        for (JSONObject note : notes) {
            for (String name : new HashSet<>(Labels.topics(note))) {
                Integer n = all.get(name);
                all.put(name, n == null ? 1 : n + 1);
            }
        }
        List<Map.Entry<String, Integer>> out = new ArrayList<>(all.entrySet());
        Collections.sort(out, (a, b) -> {
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : a.getKey().compareToIgnoreCase(b.getKey());
        });
        return out;
    }
}

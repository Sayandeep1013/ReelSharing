package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.Assert.*;

/** Scores, the map and Wrapped: plain sums over the saves on the phone. */
public final class ProfileTest {
    private static final TimeZone INDIA = TimeZone.getTimeZone("Asia/Kolkata");
    private static final long NOW = Times.parse("2026-12-31T12:00:00Z");
    private static final long DAY = 24 * 3600_000L;
    private static final Map<String, Long> NEVER = Collections.emptyMap();
    private int ids;

    private JSONObject note(String at, String... topics) throws Exception {
        JSONArray links = new JSONArray();
        for (String t : topics) links.put(new JSONObject().put("topics", new JSONObject().put("name", t)));
        return new JSONObject().put("id", "n" + ++ids).put("status", "done").put("created_at", at)
                .put("user_state", "new").put("note_topics", links);
    }

    private static JSONArray list(JSONObject... notes) {
        JSONArray out = new JSONArray();
        for (JSONObject n : notes) out.put(n);
        return out;
    }

    private static String ago(int days) {
        return Times.iso(NOW - days * DAY);
    }

    @Test public void pointsAddUpAndTheTopTopicIsAHundred() throws Exception {
        JSONObject used = note(ago(0), "Chess").put("open_count", 3).put("last_opened_at", ago(0)).put("user_state", "done");
        JSONArray notes = list(used, note(ago(0), "Chess"), note(ago(0), "Chess"),
                note(ago(0), "Design"), note(ago(0), "Design"), note(ago(0), "Design"), note(ago(0), "Cooking"));
        Map<String, Long> asked = new HashMap<>();
        asked.put(used.optString("id"), NOW);
        List<Interests.Topic> topics = Interests.topics(notes, asked, NOW);
        Interests.Topic chess = topics.get(0);
        assertEquals("Chess", chess.name);
        assertEquals(3, chess.saved, 0.001);
        assertEquals("1 for opening it, 0.5 for each of two more", 2, chess.opened, 0.001);
        assertEquals(2, chess.done, 0.001);
        assertEquals(1, chess.asked, 0.001);
        assertEquals(100, chess.score);
        assertEquals(Math.round(100 * 3 / 8.0), topics.get(1).score);
        assertEquals("one save says too little", -1, topics.get(2).score);
    }

    @Test public void opensStopCountingAtThreePoints() throws Exception {
        JSONObject n = note(ago(0), "Chess").put("open_count", 500).put("last_opened_at", ago(0));
        assertEquals(3, Interests.topics(list(n), NEVER, NOW).get(0).opened, 0.001);
    }

    @Test public void pointsHalveEverySixtyDays() throws Exception {
        assertEquals(0.5, Interests.topics(list(note(ago(60), "Chess")), NEVER, NOW).get(0).saved, 0.001);
        // A phone whose clock is behind must not make a save worth more than one.
        assertEquals(1, Interests.topics(list(note(ago(-3), "Chess")), NEVER, NOW).get(0).saved, 0.001);
    }

    @Test public void aRareTopicWithManyPointsDoesNotSetTheScale() throws Exception {
        JSONObject loved = note(ago(0), "Goa").put("open_count", 9).put("last_opened_at", ago(0)).put("user_state", "done");
        List<Interests.Topic> topics = Interests.topics(
                list(loved, note(ago(0), "Chess"), note(ago(0), "Chess"), note(ago(0), "Chess")), NEVER, NOW);
        assertEquals("Chess", topics.get(0).name);
        assertEquals(100, topics.get(0).score);
        assertEquals(-1, topics.get(1).score);
    }

    @Test public void topicsAreJoinedBySharedSaves() throws Exception {
        List<Interests.Topic> topics = Interests.topics(
                list(note(ago(0), "A", "B"), note(ago(0), "A", "B"), note(ago(0), "C")), NEVER, NOW);
        List<Interests.Link> links = Interests.links(topics);
        assertEquals(1, links.size());
        assertEquals(2, links.get(0).shared);
    }

    @Test public void circlesNeverOverlapOrLeaveTheMap() {
        for (int n : new int[]{0, 1, 2, 7, 40}) {
            float[] room = new float[n];
            float area = 0;
            for (int i = 0; i < n; i++) {
                room[i] = 50 - i * 0.5f;
                area += 4 * room[i] * room[i];
            }
            float width = 320;
            float height = Math.max(width * 0.8f, area * 1.35f / width);
            java.util.ArrayList<Interests.Link> links = new java.util.ArrayList<>();
            for (int i = 1; i < n; i++) {
                Interests.Link link = new Interests.Link();
                link.to = i;
                link.shared = 3;
                links.add(link);
            }
            float[][] at = Interests.layout(room, links, width, height, 2);
            for (int a = 0; a < n; a++) {
                assertTrue(at[a][0] >= room[a] - 0.1 && at[a][0] <= width - room[a] + 0.1);
                assertTrue(at[a][1] >= room[a] - 0.1 && at[a][1] <= height - room[a] + 0.1);
                for (int b = a + 1; b < n; b++) {
                    double d = Math.hypot(at[a][0] - at[b][0], at[a][1] - at[b][1]);
                    assertTrue(n + " circles: " + a + " and " + b + " are " + d + " apart", d >= (room[a] + room[b]) * 0.8);
                }
            }
            assertArrayEquals("same saves, same map", at, Interests.layout(room, links, width, height, 2));
        }
    }

    @Test public void topicsThatShareSavesSitTogether() {
        // Five reels with three topics each: every topic's nearest neighbour is one of its own.
        int n = 15;
        float[] room = new float[n];
        Arrays.fill(room, 100);
        List<Interests.Link> links = new ArrayList<>();
        for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) if (i % 5 == j % 5) links.add(link(i, j));
        float[][] at = Interests.layout(room, links, 974, 1200, 5);
        for (int i = 0; i < n; i++) {
            int near = -1;
            for (int j = 0; j < n; j++) {
                if (j != i && (near < 0 || apart(at, i, j) < apart(at, i, near))) near = j;
            }
            assertEquals("next to " + i, i % 5, near % 5);
        }
    }

    private static Interests.Link link(int from, int to) {
        Interests.Link link = new Interests.Link();
        link.from = from;
        link.to = to;
        link.shared = 1;
        return link;
    }

    private static double apart(float[][] at, int a, int b) {
        return Math.hypot(at[a][0] - at[b][0], at[a][1] - at[b][1]);
    }

    @Test public void wrappedNeedsTenFinishedSaves() throws Exception {
        JSONArray notes = new JSONArray();
        for (int i = 0; i < 9; i++) notes.put(note("2026-12-05T10:00:00Z", "Chess"));
        notes.put(note("2026-12-05T10:00:00Z", "Chess").put("status", "failed"));
        assertNull(Wrapped.of(notes, null, NOW, INDIA));
        assertTrue(Wrapped.months(notes, INDIA).isEmpty());
        assertEquals(9, Wrapped.counted(notes));
        notes.put(note("2026-12-05T10:00:00Z"));
        assertEquals(10, Wrapped.of(notes, null, NOW, INDIA).saves);
        assertEquals(Collections.singletonList("2026-12"), Wrapped.months(notes, INDIA));
    }

    @Test public void aMonthIsThePhonesMonth() throws Exception {
        long at = Times.parse("2026-11-30T20:00:00Z");   // already December in India
        assertEquals("2026-12", Wrapped.month(at, INDIA));
        assertEquals("2026-11", Wrapped.month(at, TimeZone.getTimeZone("UTC")));
    }

    @Test public void wrappedCountsWhatHappened() throws Exception {
        JSONArray notes = new JSONArray();
        // November: one on chess. December: six on chess, five on design.
        notes.put(note("2026-11-10T10:00:00Z", "Chess").put("duration_seconds", 600));
        for (int i = 0; i < 6; i++) notes.put(note("2026-12-0" + (i + 1) + "T14:00:00Z", "Chess").put("duration_seconds", 90));
        for (int i = 0; i < 5; i++) {
            notes.put(note("2026-12-1" + i + "T14:00:00Z", "Design").put("open_count", 1).put("duration_seconds", JSONObject.NULL));
        }
        notes.getJSONObject(1).put("next_actions", new JSONArray().put(new JSONObject().put("id", "a").put("done", true)));
        Wrapped w = Wrapped.of(notes, "2026-12", NOW, INDIA);
        assertEquals(11, w.saves);
        assertEquals("unknown lengths count as nothing", 9, w.minutes);
        assertEquals(1, w.acted);
        assertEquals("ticked off counts as seen", 5, w.neverOpened);
        assertEquals("2026-12-02T14:00:00Z", w.forgotten.optString("created_at"));
        assertEquals("Chess", w.topics.get(0).getKey());
        assertEquals("Chess", w.rising);
        assertEquals(1, w.risingBefore);
        assertEquals("19:30 in India", 11, w.hours[19]);
        assertEquals("Evening", w.dayPart());
        assertEquals("The Specialist", w.type);
        assertNull("all time has no month before it", Wrapped.of(notes, null, NOW, INDIA).rising);
    }

    @Test public void januaryLooksBackAtDecember() throws Exception {
        JSONArray notes = new JSONArray();
        notes.put(note("2025-12-10T10:00:00Z", "Chess"));
        for (int i = 0; i < 10; i++) notes.put(note("2026-01-1" + i + "T10:00:00Z", "Chess"));
        Wrapped w = Wrapped.of(notes, "2026-01", NOW, INDIA);
        assertEquals("Chess", w.rising);
        assertEquals(1, w.risingBefore);
    }

    @Test public void everyoneGetsATypeEvenWithoutTopics() throws Exception {
        JSONArray notes = new JSONArray();
        for (int i = 0; i < 10; i++) notes.put(note("2026-12-1" + i + "T06:00:00Z"));
        Wrapped w = Wrapped.of(notes, null, NOW, INDIA);
        assertEquals("The Collector", w.type);
        assertTrue(w.topics.isEmpty());
        for (int i = 0; i < 10; i++) notes.getJSONObject(i).put("user_state", "done");
        assertEquals("The Doer", Wrapped.of(notes, null, NOW, INDIA).type);
    }
}

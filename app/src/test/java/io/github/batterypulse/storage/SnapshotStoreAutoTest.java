package io.github.batterypulse.storage;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class SnapshotStoreAutoTest {

    private static final long HOUR = 3_600_000L;
    private static final String CYCLE = "2026-12-27-08-00-00";

    @Rule
    public final TemporaryFolder dir = new TemporaryFolder();
    private File file;
    private SnapshotStore store;

    @Before
    public void setUp() {
        file = new File(dir.getRoot(), "snapshots.json");
        store = new SnapshotStore(file);
    }

    /** Usage hours are {hour number, minutes covered}. */
    private static JSONObject snap(String id, String cycle, int[]... hours) throws Exception {
        JSONArray usage = new JSONArray();
        JSONArray hourly = new JSONArray();
        JSONObject names = new JSONObject();
        for (int[] h : hours) {
            usage.put(new JSONObject().put("t", h[0] * HOUR).put("on_battery_m", h[1]).put("used_mah", h[1]));
            hourly.put(new JSONObject().put("hour", String.format("12-27 %02d", h[0])).put("drain_mah", h[1]));
            names.put("u0a" + h[0], new JSONObject().put("name", "App " + h[0]));
        }
        return new JSONObject().put("id", id).put("device", "Phone").put("start_clock", cycle)
                .put("is_sdhms_only", false).put("hourly", hourly)
                .put("usage", new JSONObject().put("hours", usage).put("apps", names));
    }

    private static String minutes(JSONObject snap) throws Exception {
        StringBuilder out = new StringBuilder();
        JSONArray hours = snap.getJSONObject("usage").getJSONArray("hours");
        for (int i = 0; i < hours.length(); i++) {
            JSONObject h = hours.getJSONObject(i);
            out.append(h.getLong("t") / HOUR).append(':').append(h.getInt("on_battery_m")).append(' ');
        }
        return out.toString().trim();
    }

    @Test
    public void replacesEarlierAutoSnapshotOfTheSameCycleOnly() throws Exception {
        store.upsertAuto(snap("s1", "2026-12-26-08-00-00", new int[]{1, 60}));
        store.upsert(snap("s2", CYCLE, new int[]{8, 30}));
        store.upsertAuto(snap("s3", CYCLE, new int[]{8, 60}));
        store.upsertAuto(snap("s4", CYCLE, new int[]{8, 60}, new int[]{9, 60}));

        JSONArray all = store.loadAll();
        assertEquals(3, all.length());
        assertEquals("s1", all.getJSONObject(0).getString("id"));
        assertEquals("s2", all.getJSONObject(1).getString("id"));
        assertEquals("s4", all.getJSONObject(2).getString("id"));
        assertEquals("8:60 9:60", minutes(all.getJSONObject(2)));
    }

    @Test
    public void keepsHoursThatAndroidDroppedFromItsHistory() throws Exception {
        store.upsertAuto(snap("s1", CYCLE, new int[]{8, 60}, new int[]{9, 60}, new int[]{10, 20}));
        store.upsertAuto(snap("s2", CYCLE, new int[]{9, 15}, new int[]{10, 60}, new int[]{11, 5}));

        JSONObject s = store.loadAll().getJSONObject(0);
        assertEquals("8:60 9:60 10:60 11:5", minutes(s));
        assertNotNull(s.getJSONObject("usage").getJSONObject("apps").opt("u0a8"));
        JSONArray hourly = s.getJSONArray("hourly");
        assertEquals(4, hourly.length());
        assertEquals("12-27 08", hourly.getJSONObject(0).getString("hour"));
        assertEquals(60, hourly.getJSONObject(1).getInt("drain_mah"));
    }

    @Test
    public void keepsTheNightAfterItsHoursDropOut() throws Exception {
        JSONObject night = new JSONObject().put("hours", 6).put("avg_ma", 20);
        store.upsertAuto(snap("s1", CYCLE, new int[]{1, 60}, new int[]{8, 60})
                .put("overnight", night).put("session_type", "overnight").put("silent_reboot", true));
        store.upsertAuto(snap("s2", CYCLE, new int[]{9, 60}, new int[]{18, 60})
                .put("overnight", JSONObject.NULL).put("session_type", "daytime")
                .put("daytime", new JSONObject().put("hours", 9))
                .put("on_battery_h", 18).put("screen_on_m", 120));

        JSONObject s = store.loadAll().getJSONObject(0);
        assertEquals(6, s.getJSONObject("overnight").getInt("hours"));
        assertEquals("mixed", s.getString("session_type"));
        assertTrue(s.isNull("daytime"));
        assertTrue(s.getBoolean("silent_reboot"));
    }

    @Test
    public void keepsTheNewerSummaryWhenNothingDroppedOut() throws Exception {
        store.upsertAuto(snap("s1", CYCLE, new int[]{1, 60})
                .put("overnight", new JSONObject().put("hours", 3)));
        store.upsertAuto(snap("s2", CYCLE, new int[]{1, 60}, new int[]{2, 60})
                .put("overnight", new JSONObject().put("hours", 5)).put("daytime", new JSONObject().put("hours", 2)));
        JSONObject s = store.loadAll().getJSONObject(0);
        assertEquals(5, s.getJSONObject("overnight").getInt("hours"));
        assertEquals(2, s.getJSONObject("daytime").getInt("hours"));
    }

    @Test
    public void manualCaptureInTheSameMinuteKeepsCarriedOverHours() throws Exception {
        store.upsertAuto(snap("s1", CYCLE, new int[]{1, 60}, new int[]{12, 60}));
        store.upsertManual(snap("s1", CYCLE, new int[]{12, 60}, new int[]{13, 60}));
        JSONArray all = store.loadAll();
        assertEquals(1, all.length());
        assertFalse(AutoSnapshots.isAuto(all.getJSONObject(0)));
        assertEquals("1:60 12:60 13:60", minutes(all.getJSONObject(0)));
    }

    @Test
    public void sameClockTimeInAnotherCycleKeepsBoth() throws Exception {
        store.upsertAuto(snap("s1", "a", new int[]{1, 60}));
        store.upsertAuto(snap("s1", "b", new int[]{2, 60}));
        store.upsertAuto(snap("s1", "c", new int[]{3, 60}));
        store.upsertManual(snap("s1", "d", new int[]{4, 60}));
        store.upsertAuto(snap("s1", "e", new int[]{5, 60}));

        Set<String> ids = new HashSet<>();
        JSONArray all = store.loadAll();
        for (int i = 0; i < all.length(); i++) ids.add(all.getJSONObject(i).getString("id"));
        assertEquals(5, all.length());
        assertEquals(5, ids.size());
    }

    @Test
    public void dropsTheDaytimeSummaryWhenItsFirstHourWasCutShort() throws Exception {
        store.upsertAuto(snap("s1", CYCLE, new int[]{8, 60}));
        store.upsertAuto(snap("s2", CYCLE, new int[]{8, 4}, new int[]{9, 60})
                .put("daytime", new JSONObject().put("hours", 1)));
        assertTrue(store.loadAll().getJSONObject(0).isNull("daytime"));
    }

    @Test
    public void hourlyRowsPreferTheFullerHourAndNeverRepeat() throws Exception {
        JSONObject full = new JSONObject().put("hour", "12-27 03").put("covered_m", 60).put("drain_mah", 0);
        JSONObject cut = new JSONObject().put("hour", "12-27 03").put("covered_m", 4).put("drain_mah", 2);
        store.upsertAuto(snap("s1", CYCLE).put("hourly", new JSONArray().put(full)));
        store.upsertAuto(snap("s2", CYCLE).put("hourly", new JSONArray().put(cut)));
        assertEquals(60, store.loadAll().getJSONObject(0).getJSONArray("hourly").getJSONObject(0).getInt("covered_m"));

        // The clock went back, so the newer capture starts earlier.
        store.clearAll();
        store.upsertAuto(snap("s1", CYCLE, new int[]{9, 60}, new int[]{10, 60}));
        store.upsertAuto(snap("s2", CYCLE, new int[]{8, 60}, new int[]{9, 60}, new int[]{10, 60}));
        assertEquals(3, store.loadAll().getJSONObject(0).getJSONArray("hourly").length());
    }

    @Test
    public void keepsSamsungOnlyCaptureOfTheNightBefore() throws Exception {
        store.upsertAuto(snap("s1", CYCLE).put("is_sdhms_only", true));
        store.upsertAuto(snap("s2", CYCLE, new int[]{8, 60}));
        assertEquals(2, store.loadAll().length());
    }

    @Test
    public void leavesManualSnapshotOfTheSameMinuteAlone() throws Exception {
        store.upsert(snap("s1", CYCLE, new int[]{8, 60}));
        store.upsertAuto(snap("s1", CYCLE, new int[]{8, 60}));
        JSONArray all = store.loadAll();
        assertEquals(1, all.length());
        assertFalse(AutoSnapshots.isAuto(all.getJSONObject(0)));
    }

    @Test
    public void keepsSavingAfterACorruptStoreWithNoScreenToShowTheWarning() throws Exception {
        Files.write(file.toPath(), "{broken".getBytes());
        store.upsertAuto(snap("s1", "a", new int[]{8, 60}));
        store.upsertAuto(snap("s2", "b", new int[]{9, 60}));
        assertEquals(2, store.loadAll().length());
        assertTrue(store.consumeLastWarning().contains("quarantined"));
    }
}

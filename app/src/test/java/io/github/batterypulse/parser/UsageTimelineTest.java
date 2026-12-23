package io.github.batterypulse.parser;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import io.github.batterypulse.collector.RawCapture;
import io.github.batterypulse.parser.UsageTimeline.AppPower;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UsageTimelineTest {

    private static final List<AppPower> NO_APPS = Collections.emptyList();

    private final UsageTimeline timeline = new UsageTimeline(40.0);

    private void event(String time, int pct, int charge, String states) throws Exception {
        long ms = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse("2026-12-22 " + time).getTime();
        timeline.onEvent(ms, pct, charge, "  " + states);
    }

    private static String hourOf(JSONObject hour) throws Exception {
        return new SimpleDateFormat("yyyy-MM-dd HH", Locale.US).format(new Date(hour.getLong("t")));
    }

    private static JSONObject app(JSONObject hour, String uid) throws Exception {
        JSONArray apps = hour.getJSONArray("apps");
        for (int i = 0; i < apps.length(); i++) {
            if (uid.equals(apps.getJSONObject(i).getString("uid"))) return apps.getJSONObject(i);
        }
        return new JSONObject().put("mah", 0.0).put("mob_mah", 0.0);
    }

    @Test
    public void drainIsSplitAcrossTheHoursItSpans() throws Exception {
        event("08:30", 90, 3600, "status=discharging");
        event("10:30", 85, 3400, "");

        JSONArray hours = timeline.build(NO_APPS, 0, 200);
        assertEquals(3, hours.length());
        assertEquals("2026-12-22 08", hourOf(hours.getJSONObject(0)));
        assertEquals(50.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
        assertEquals(100.0, hours.getJSONObject(1).getDouble("used_mah"), 0.01);
        assertEquals(50.0, hours.getJSONObject(2).getDouble("used_mah"), 0.01);
        assertEquals(60, hours.getJSONObject(1).getInt("on_battery_m"));
    }

    @Test
    public void appPowerFollowsTheHoursTheAppWasActive() throws Exception {
        event("08:00", 90, 3600, "status=discharging +screen +top=u0a1:\"com.video\"");
        event("09:00", 85, 3400, "-top=u0a1:\"com.video\" +top=u0a2:\"com.maps\" +mobile_radio");
        event("10:00", 80, 3200, "-screen -mobile_radio");

        JSONArray hours = timeline.build(Arrays.asList(
                new AppPower("u0a1", 120, 0),
                new AppPower("u0a2", 100, 60)), 80, 400);
        JSONObject h8 = hours.getJSONObject(0);
        JSONObject h9 = hours.getJSONObject(1);

        assertEquals(120.0, app(h8, "u0a1").getDouble("mah"), 0.01);
        assertEquals(0.0, app(h8, "u0a2").getDouble("mah"), 0.01);
        assertEquals(100.0, app(h9, "u0a2").getDouble("mah"), 0.01);
        assertEquals(60.0, app(h9, "u0a2").getDouble("mob_mah"), 0.01);
        // The 20 mAh of radio power no app owns lands in the hour the modem was on.
        assertEquals(0.0, h8.getDouble("mob_mah"), 0.01);
        assertEquals(80.0, h9.getDouble("mob_mah"), 0.01);
    }

    @Test
    public void appsNeverExceedWhatTheHourUsed() throws Exception {
        event("08:00", 90, 3600, "status=discharging +screen +top=u0a1:\"a\"");
        event("09:00", 89, 3560, "-screen");
        event("10:00", 80, 3200, "");

        JSONArray hours = timeline.build(
                Collections.singletonList(new AppPower("u0a1", 300, 100)), 100, 400);
        JSONObject h8 = hours.getJSONObject(0);
        assertEquals(40.0, h8.getDouble("used_mah"), 0.01);
        assertEquals(40.0, app(h8, "u0a1").getDouble("mah"), 0.01);
        assertTrue(h8.getDouble("mob_mah") <= h8.getDouble("used_mah"));
    }

    @Test
    public void chargingIsNotCountedAsUse() throws Exception {
        event("08:00", 50, 2000, "status=discharging");
        event("09:00", 45, 1800, "status=charging +plugged");
        event("10:00", 80, 3200, "status=discharging -plugged");
        event("11:00", 79, 3160, "");

        JSONArray hours = timeline.build(NO_APPS, 0, 240);
        assertEquals(200.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
        assertEquals(0.0, hours.getJSONObject(1).getDouble("used_mah"), 0.01);
        assertEquals(60, hours.getJSONObject(1).getInt("plugged_m"));
        assertEquals(40.0, hours.getJSONObject(2).getDouble("used_mah"), 0.01);
    }

    @Test
    public void partialHistoryScalesDownCycleTotals() throws Exception {
        event("08:00", 50, 2000, "status=discharging +screen +top=u0a1:\"a\"");
        event("09:00", 45, 1800, "");

        // Only 200 of the cycle's 400 mAh is in the history, so half the app's total belongs here.
        JSONArray hours = timeline.build(
                Collections.singletonList(new AppPower("u0a1", 100, 0)), 0, 400);
        assertEquals(50.0, app(hours.getJSONObject(0), "u0a1").getDouble("mah"), 0.01);
    }

    @Test
    public void percentStepsAreUsedWithoutAChargeCounter() throws Exception {
        event("08:00", 50, -1, "status=discharging");
        event("09:00", 48, -1, "");

        JSONArray hours = timeline.build(NO_APPS, 0, 0);
        assertEquals(80.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
    }

    @Test
    public void breakDoesNotBridgeAReboot() throws Exception {
        event("08:00", 90, 3600, "status=discharging");
        event("08:30", 89, 3560, "");
        timeline.onBreak();
        event("11:00", 70, 2800, "status=discharging");
        event("11:30", 69, 2760, "");

        JSONArray hours = timeline.build(NO_APPS, 0, 0);
        assertEquals(2, hours.length());
        assertEquals(40.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
        assertEquals(40.0, hours.getJSONObject(1).getDouble("used_mah"), 0.01);
    }

    @Test
    public void overlappingJobsOfOneAppStayActiveUntilTheLastEnds() throws Exception {
        event("08:00", 90, 3600, "status=discharging +job=u0a1:\"a/.One\"");
        event("08:10", 90, 3600, "+job=u0a1:\"a/.Two\"");
        event("08:20", 90, 3600, "-job=u0a1:\"a/.One\"");
        event("09:00", 90, 3600, "");
        event("10:00", 80, 3200, "-job=u0a1:\"a/.Two\"");
        event("11:00", 70, 2800, "");

        JSONArray hours = timeline.build(
                Collections.singletonList(new AppPower("u0a1", 90, 0)), 0, 800);
        assertEquals(0.0, app(hours.getJSONObject(2), "u0a1").getDouble("mah"), 0.01);
    }

    @Test
    public void parserPublishesNamedHourlyUsage() throws Exception {
        String stats = "Statistics since last charge:\n"
                + "  Start clock time: 2026-12-22-08-00-00\n"
                + "  Time on battery: 2h 0m 0s 0ms (100.0%) realtime\n"
                + "  Discharge: 200 mAh\n"
                + "  Capacity: 4000, Computed drain: 200\n"
                + "  Estimated power use (mAh):\n"
                + "    mobile_radio: 30.0 apps: 30.0\n"
                + "  UID u0a101: 80.0\n"
                + "      cpu=50.0 mobile_radio=30.0\n\n"
                + "  All partial wake locks:\n\n"
                + "  u0a101:\n"
                + "    Apk com.example.chat:\n";
        String history = "Battery History:\n"
                + "  12-22 08:00:00.000 (2) 090 status=discharging charge=3600 +screen +mobile_radio +top=u0a101:\"com.example.chat\"\n"
                + "  12-22 09:00:00.000 (2) 087 charge=3500 -screen -mobile_radio\n"
                + "  12-22 10:00:00.000 (2) 085 charge=3400\n";
        JSONObject snap = BatteryStatsParser.parse(null, new RawCapture("shizuku", stats, history, "", "", ""));

        JSONObject usage = snap.getJSONObject("usage");
        assertTrue(usage.getBoolean("mobile_known"));
        assertEquals("com.example.chat", usage.getJSONObject("apps").getJSONObject("u0a101").getString("pkg"));
        JSONObject first = usage.getJSONArray("hours").getJSONObject(0);
        assertEquals("2026-12-22 08", hourOf(first));
        assertEquals(100.0, first.getDouble("used_mah"), 0.01);
        assertEquals(30.0, first.getDouble("mob_mah"), 0.01);
        assertEquals(80.0, app(first, "u0a101").getDouble("mah"), 0.01);
    }

    @Test
    public void limitedChargingStillCountsAsPluggedIn() throws Exception {
        event("08:00", 80, 3200, "status=not-charging plug=ac +plugged");
        event("09:00", 80, 3190, "status=discharging");
        event("10:00", 80, 3200, "status=discharging plug=none -plugged");
        event("11:00", 79, 3160, "");

        JSONArray hours = timeline.build(NO_APPS, 0, 0);
        assertEquals(60, hours.getJSONObject(0).getInt("plugged_m"));
        assertEquals(60, hours.getJSONObject(1).getInt("plugged_m"));
        assertEquals(0.0, hours.getJSONObject(1).getDouble("used_mah"), 0.01);
        assertEquals(40.0, hours.getJSONObject(2).getDouble("used_mah"), 0.01);
    }

    @Test
    public void unexplainedChargeRiseStartsANewBaseline() throws Exception {
        event("08:00", 75, 3000, "");
        event("09:00", 100, 4000, "");
        event("10:00", 88, 3500, "");
        event("11:00", 75, 3000, "");

        JSONArray hours = timeline.build(NO_APPS, 0, 0);
        assertEquals(0.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
        assertEquals(500.0, hours.getJSONObject(1).getDouble("used_mah"), 0.01);
        assertEquals(500.0, hours.getJSONObject(2).getDouble("used_mah"), 0.01);
    }

    @Test
    public void smallClockStepBackKeepsWhatWasRunning() throws Exception {
        event("08:01", 90, 3600, "status=discharging +screen +top=u0a1:\"a\"");
        event("08:00", 90, 3600, "");
        event("09:00", 80, 3200, "");

        JSONArray hours = timeline.build(
                Collections.singletonList(new AppPower("u0a1", 100, 0)), 0, 400);
        assertEquals(60, hours.getJSONObject(0).getInt("screen_on_m"));
        assertEquals(100.0, app(hours.getJSONObject(0), "u0a1").getDouble("mah"), 0.01);
    }

    @Test
    public void wakelockHandedToAnotherAppChangesOwner() throws Exception {
        event("08:00", 90, 3600, "status=discharging +wake_lock=u0a1:\"a\"");
        event("09:00", 85, 3400, "wake_lock=u0a2:\"b\"");
        event("10:00", 80, 3200, "-wake_lock");

        JSONArray hours = timeline.build(Arrays.asList(
                new AppPower("u0a1", 50, 0), new AppPower("u0a2", 60, 0)), 0, 400);
        assertEquals(50.0, app(hours.getJSONObject(0), "u0a1").getDouble("mah"), 0.01);
        assertEquals(60.0, app(hours.getJSONObject(1), "u0a2").getDouble("mah"), 0.01);
    }

    private static JSONObject parse(String powerUse, String history) throws Exception {
        String stats = "Statistics since last charge:\n"
                + "  Start clock time: 2026-12-22-08-00-00\n"
                + "  Time on battery: 2h 0m 0s 0ms (100.0%) realtime\n"
                + "  Discharge: 200 mAh\n"
                + "  Estimated power use (mAh):\n"
                + "    Capacity: 4000, Computed drain: 200, actual drain: 200\n"
                + powerUse + "\n"
                + "  All partial wake locks:\n\n"
                + "  u0a101:\n"
                + "    Apk com.example.chat:\n";
        return BatteryStatsParser.parse(null, new RawCapture("shizuku", stats, history, "", "", ""));
    }

    private static final String ONE_APP_HISTORY = "Battery History:\n"
            + "  12-22 08:00:00.000 (2) 090 status=discharging plug=none charge=3600 +screen +mobile_radio +top=u0a101:\"com.example.chat\"\n"
            + "  12-22 09:00:00.000 (2) 085 charge=3400 -screen -mobile_radio\n";

    @Test
    public void readsAndroid14PowerUse() throws Exception {
        JSONObject usage = parse("    Global\n"
                + "      mobile_radio: 45.0 apps: 30.0 duration: 30m 0s 0ms\n"
                + "    UID u0a101: 80.0 fg: 50.0 bg: 30.0 ( cpu=50.0 (1h2m) mobile_radio=30.0 (5m) mobile_radio:bg=10.0 ) \n",
                ONE_APP_HISTORY).getJSONObject("usage");
        JSONObject hour = usage.getJSONArray("hours").getJSONObject(0);
        assertTrue(usage.getBoolean("mobile_known"));
        assertEquals(45.0, hour.getDouble("mob_mah"), 0.01);
        assertEquals(80.0, app(hour, "u0a101").getDouble("mah"), 0.01);
        assertEquals(30.0, app(hour, "u0a101").getDouble("mob_mah"), 0.01);
    }

    @Test
    public void readsAndroid10PowerUse() throws Exception {
        JSONObject usage = parse("    Screen: 60.0 Excluded from smearing\n"
                + "    Uid u0a101: 80.0 ( cpu=50.0 radio=30.0 ) Including smearing: 95.0 ( screen=10.0 proportional=5.0 )\n"
                + "    Cell standby: 15.0 ( radio=15.0 ) Excluded from smearing\n",
                ONE_APP_HISTORY).getJSONObject("usage");
        JSONObject hour = usage.getJSONArray("hours").getJSONObject(0);
        assertTrue(usage.getBoolean("mobile_known"));
        assertEquals(45.0, hour.getDouble("mob_mah"), 0.01);
        assertEquals(80.0, app(hour, "u0a101").getDouble("mah"), 0.01);
        assertEquals(30.0, app(hour, "u0a101").getDouble("mob_mah"), 0.01);
    }

    @Test
    public void timeSwitchedOffWhileChargingIsNotCounted() throws Exception {
        JSONObject usage = parse("    mobile_radio: 1.0 apps: 0\n", "Battery History:\n"
                + "  0 (10) RESET:TIME: 2026-12-22-08-00-00\n"
                + "  +1s (2) 050 status=charging plug=ac charge=2000 +plugged +screen\n"
                + "  +30m0s (2) SHUTDOWN\n"
                + "  +3h0m0s (2) START\n"
                + "  +3h0m1s (2) 090 status=discharging plug=none charge=3600\n"
                + "  +4h0m0s (2) 089 charge=3560\n").getJSONObject("usage");
        JSONArray hours = usage.getJSONArray("hours");
        JSONObject last = hours.getJSONObject(hours.length() - 1);
        assertEquals("2026-12-22 11", hourOf(last));
        assertEquals(0, last.getInt("plugged_m"));
        assertEquals(0, last.getInt("screen_on_m"));
        assertEquals(40.0, last.getDouble("used_mah"), 0.01);
        assertEquals(1, hours.length());
    }

    private static final String ONE_APP_POWER = "    mobile_radio: 10.0 apps: 10.0\n"
            + "  UID u0a101: 200.0\n"
            + "      cpu=190.0 mobile_radio=10.0\n";

    @Test
    public void appTotalsStayInTheCurrentCycleWhenOlderHistoryIsKept() throws Exception {
        JSONArray hours = parse(ONE_APP_POWER, "Battery History:\n"
                + "  12-21 08:00:00.000 090 charge=3600 status=discharging plug=none +screen +top=u0a101:\"com.example.chat\"\n"
                + "  12-21 09:00:00.000 080 charge=3200\n"
                + "  12-21 10:00:00.000 070 charge=2800 status=charging plug=ac +plugged\n"
                + "  12-22 08:00:00.000 RESET:TIME: 2026-12-22-08-00-00\n"
                + "  12-22 08:00:01.000 100 charge=4000 status=discharging plug=none +screen +top=u0a101:\"com.example.chat\"\n"
                + "  12-22 09:00:00.000 095 charge=3800 -screen\n")
                .getJSONObject("usage").getJSONArray("hours");
        assertEquals(3, hours.length());
        JSONObject before = hours.getJSONObject(0);
        assertTrue(before.getBoolean("total_only"));
        assertEquals(400.0, before.getDouble("used_mah"), 0.01);
        assertFalse(before.has("apps"));
        assertFalse(before.has("mob_mah"));
        JSONObject now = hours.getJSONObject(2);
        assertEquals("2026-12-22 08", hourOf(now));
        assertEquals(200.0, app(now, "u0a101").getDouble("mah"), 0.01);
    }

    @Test
    public void zeroChargeCounterFallsBackToPercentSteps() throws Exception {
        JSONArray hours = parse(ONE_APP_POWER, "Battery History:\n"
                + "  0 (1) RESET:TIME: 2026-12-22-08-00-00\n"
                + "  +1s (2) 090 status=discharging plug=none charge=0\n"
                + "  +1h0m0s (2) 088\n").getJSONObject("usage").getJSONArray("hours");
        assertEquals(80.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
    }

    @Test
    public void clockSetForwardAddsNoTime() throws Exception {
        JSONArray hours = parse(ONE_APP_POWER, "Battery History:\n"
                + "  0 (1) RESET:TIME: 2026-12-22-08-00-00\n"
                + "  +1s (2) 090 charge=3600 status=discharging plug=none +screen\n"
                + "  +30m0s (2) 089 charge=3550\n"
                + "  +30m0s (2) TIME: 2026-12-22-13-30-00\n"
                + "  +1h0m0s (2) 088 charge=3500 -screen\n").getJSONObject("usage").getJSONArray("hours");
        assertEquals(2, hours.length());
        assertEquals("2026-12-22 13", hourOf(hours.getJSONObject(1)));
        assertEquals(30, hours.getJSONObject(0).getInt("screen_on_m"));
        assertEquals(30, hours.getJSONObject(1).getInt("screen_on_m"));
    }

    @Test
    public void topMobileAppIsKeptEvenWhenItsTotalIsSmall() throws Exception {
        event("08:00", 90, 3600, "status=discharging");
        event("09:00", 40, 1600, "");
        List<AppPower> apps = new ArrayList<>();
        for (int i = 0; i < 20; i++) apps.add(new AppPower("u0a" + i, 50, 1));
        apps.add(new AppPower("u0a99", 40, 40));

        JSONArray hours = timeline.build(apps, 60, 2000);
        assertEquals(40.0, app(hours.getJSONObject(0), "u0a99").getDouble("mob_mah"), 0.01);
    }

    @Test
    public void noRadioLineMeansNoMobileUse() throws Exception {
        JSONObject usage = parse("    screen: 50.0 apps: 50.0\n  UID u0a101: 80.0\n      cpu=80.0\n",
                ONE_APP_HISTORY).getJSONObject("usage");
        assertTrue(usage.getBoolean("mobile_known"));
        assertEquals(0.0, usage.getJSONArray("hours").getJSONObject(0).getDouble("mob_mah"), 0.01);
    }

    @Test
    public void everyClockChangeKeepsTimeAndDrain() throws Exception {
        TimeZone before = TimeZone.getDefault();
        try {
            // Lord Howe Island moves its clocks by half an hour.
            String[][] changes = {
                    {"Australia/Lord_Howe", "2026-04-04T12:00:00Z"},
                    {"America/New_York", "2026-11-01T03:00:00Z"},
                    {"America/New_York", "2026-03-08T04:00:00Z"},
                    {"Pacific/Chatham", "2026-04-04T11:00:00Z"}};
            for (String[] change : changes) {
                TimeZone.setDefault(TimeZone.getTimeZone(change[0]));
                UsageTimeline t = new UsageTimeline(40.0);
                long start = java.time.Instant.parse(change[1]).toEpochMilli();
                t.onEvent(start, 90, 3600, "  status=discharging");
                t.onEvent(start + 6 * 3_600_000L, 75, 3000, "");
                JSONArray hours = t.build(NO_APPS, 0, 600);
                double used = 0;
                int minutes = 0;
                for (int i = 0; i < hours.length(); i++) {
                    used += hours.getJSONObject(i).getDouble("used_mah");
                    minutes += hours.getJSONObject(i).getInt("on_battery_m");
                }
                assertEquals(change[0], 600.0, used, 0.1);
                assertEquals(change[0], 360, minutes);
            }
        } finally {
            TimeZone.setDefault(before);
        }
    }

    private static final String FRESH = " status=discharging plug=none +screen +top=u0a101:\"com.example.chat\"\n";

    @Test
    public void useBeforeAResetInTheSameHourIsKept() throws Exception {
        JSONArray hours = parse(ONE_APP_POWER, "Battery History:\n"
                + "  12-22 07:00:00.000 095 charge=3800" + FRESH
                + "  12-22 08:00:00.000 093 charge=3720\n"
                + "  12-22 08:40:00.000 083 charge=3320 status=charging plug=ac +plugged\n"
                + "  12-22 08:45:00.000 RESET:TIME: 2026-12-22-08-45-00\n"
                + "  12-22 08:45:00.000 092 charge=3680" + FRESH
                + "  12-22 09:00:00.000 091 charge=3640\n").getJSONObject("usage").getJSONArray("hours");
        double plain = 0, detailed = 0;
        for (int i = 0; i < hours.length(); i++) {
            JSONObject h = hours.getJSONObject(i);
            if (!"2026-12-22 08".equals(hourOf(h))) continue;
            if (h.optBoolean("total_only")) plain += h.getDouble("used_mah"); else detailed += h.getDouble("used_mah");
        }
        assertEquals(400.0, plain, 0.01);
        assertEquals(40.0, detailed, 0.01);
    }

    @Test
    public void startClockSplitsCyclesWhenTheResetLeftNoMarker() throws Exception {
        JSONArray hours = parse(ONE_APP_POWER, "Battery History:\n"
                + "  12-21 08:00:00.000 090 charge=3600" + FRESH
                + "  12-21 09:00:00.000 080 charge=3200\n"
                + "  12-21 09:00:01.000 080 status=charging plug=ac +plugged\n"
                + "  12-22 08:00:01.000 085 charge=3400 status=discharging plug=none -plugged\n"
                + "  12-22 09:00:00.000 080 charge=3200 -screen\n").getJSONObject("usage").getJSONArray("hours");
        assertTrue(hours.getJSONObject(0).getBoolean("total_only"));
        JSONObject now = hours.getJSONObject(hours.length() - 1);
        assertFalse(now.has("total_only"));
        // What was already running when the cycle began still counts.
        assertEquals(200.0, app(now, "u0a101").getDouble("mah"), 0.01);
    }

    @Test
    public void clockChangeWithoutElapsedTimeAddsNoTime() throws Exception {
        JSONArray hours = parse(ONE_APP_POWER, "Battery History:\n"
                + "  12-22 08:00:00.000 090 charge=3600" + FRESH
                + "  12-22 08:30:00.000 089 charge=3550\n"
                + "  12-22 13:30:00.000 TIME: 2026-12-22-13-30-00\n"
                + "  12-22 13:30:01.000 089 +wifi\n"
                + "  12-22 14:00:00.000 088 charge=3500 -screen\n").getJSONObject("usage").getJSONArray("hours");
        assertEquals(2, hours.length());
        assertEquals(50.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
        assertEquals(50.0, hours.getJSONObject(1).getDouble("used_mah"), 0.01);
        assertEquals(30, hours.getJSONObject(0).getInt("screen_on_m"));
        assertEquals(30, hours.getJSONObject(1).getInt("screen_on_m"));
    }

    @Test
    public void routineTimeMarkersLoseNoDrain() throws Exception {
        // Android 16 writes one whenever its history buffer fills up.
        JSONArray hours = parse(ONE_APP_POWER, "Battery History:\n"
                + "  12-22 08:00:00.000 090 charge=3600" + FRESH
                + "  12-22 08:20:00.000 089 charge=3560\n"
                + "  12-22 08:40:00.000 TIME: 2026-12-22-08-40-00\n"
                + "  12-22 08:40:00.000 088 charge=3520\n"
                + "  12-22 09:00:00.000 087 charge=3480\n").getJSONObject("usage").getJSONArray("hours");
        assertEquals(1, hours.length());
        assertEquals(120.0, hours.getJSONObject(0).getDouble("used_mah"), 0.01);
    }
}

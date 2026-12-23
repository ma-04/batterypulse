package io.github.batterypulse.parser;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import io.github.batterypulse.collector.RawCapture;
import io.github.batterypulse.parser.UsageTimeline.AppPower;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class UsageTimelineTest {

    private static final List<AppPower> NO_APPS = Collections.emptyList();

    private final UsageTimeline timeline = new UsageTimeline(40.0);

    private void event(String time, int pct, int charge, String states) throws Exception {
        long ms = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse("2026-12-22 " + time).getTime();
        timeline.onEvent(ms, pct, charge, "  " + states);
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
        assertEquals("2026-12-22 08", hours.getJSONObject(0).getString("hour"));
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
        assertEquals("2026-12-22 08", first.getString("hour"));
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
        assertEquals("2026-12-22 11", last.getString("hour"));
        assertEquals(0, last.getInt("plugged_m"));
        assertEquals(0, last.getInt("screen_on_m"));
        assertEquals(40.0, last.getDouble("used_mah"), 0.01);
        assertEquals(1, hours.length());
    }
}

package io.github.batterypulse.parser;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Locale;

import io.github.batterypulse.collector.RawCapture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BatteryStatsParserTest {

    @Test
    public void parseDurMs_handlesCompoundUnits() {
        assertEquals(3661005L, BatteryStatsParser.parseDurMs("1h 1m 1s 5ms"));
        assertEquals(90000000L, BatteryStatsParser.parseDurMs("1d 1h"));
        assertEquals(0L, BatteryStatsParser.parseDurMs(""));
        assertEquals(0L, BatteryStatsParser.parseDurMs(null));
    }

    @Test
    public void parse_standardBatterystatsAndSecureFolder() throws Exception {
        String bs = ""
                + "Battery History (0% used, 1024 used of 256KB):\n"
                + "  11-28 00:00:00.000 080 00000000 status=discharging charge=2848\n"
                + "  11-28 08:00:00.000 076 00000000 status=discharging charge=2704\n\n"
                + "Statistics since last charge:\n"
                + "  Start clock time: 2026-11-28-00-00-00\n"
                + "  Time on battery: 8h 0m 0s 0ms (100.0%) realtime, 0h 24m 0s 0ms (5.0%) uptime\n"
                + "  Time on battery screen off: 8h 0m 0s 0ms (100.0%) realtime, 24m 0s 0ms (5.0%) uptime\n"
                + "  Screen on: 0s 0ms (0.0%) 0x\n"
                + "  Discharge: 144 mAh\n"
                + "  Screen off discharge: 144 mAh\n"
                + "  Screen on discharge: 0 mAh\n"
                + "  Capacity: 3560, Computed drain: 144, actual drain: 144\n"
                + "    mobile_radio: 22.5\n"
                + "    wifi: 11.2\n"
                + "    bluetooth: 2.0\n"
                + "    ambient_display: 0.0\n"
                + "  Estimated power use (mAh):\n"
                + "  UID u0a101: 42.0\n"
                + "      cpu=30.0 wakelock=12.0\n"
                + "  UID u150a101: 18.0\n"
                + "      cpu=10.0 wakelock=8.0\n\n"
                + "  All partial wake locks:\n"
                + "    Wake lock u0a101 *sync*/chat: 5m 0s (12 times) realtime\n\n"
                + "  All wakeup reasons:\n"
                + "    Wakeup reason 123 qcom,cnss-kiwi: 2m 0s (15 times) realtime\n\n"
                + "  u0a101:\n"
                + "    Total cpu time: u=1m 0s s=10s\n"
                + "    Apk com.example.chat:\n"
                + "    Proc com.example.chat:\n"
                + "      CPU: 50s usr + 10s krn\n"
                + "    Wi-Fi network: 1.5MB received, 500KB sent\n"
                + "  u150a101:\n"
                + "    Total cpu time: u=20s s=5s\n"
                + "    Apk com.example.chat:\n"
                + "    Proc com.example.chat:\n"
                + "      CPU: 20s usr + 5s krn\n";

        String hist = ""
                + "Battery History (0% used, 1024 used of 256KB):\n"
                + "  11-28 00:00:00.000 080 00000000 status=discharging charge=2848\n"
                + "  11-28 08:00:00.000 076 00000000 status=discharging charge=2704\n";

        RawCapture raw = new RawCapture(
                "shizuku",
                bs,
                hist,
                "",
                "package:com.example.chat uid:10101\n",
                "level: 76\n"
        );

        JSONObject snap = BatteryStatsParser.parse(null, raw);
        assertFalse(snap.getBoolean("is_sdhms_only"));
        assertEquals(8.0, snap.getDouble("on_battery_h"), 0.05);
        assertEquals(144.0, snap.getDouble("discharge_mah"), 0.5);
        assertEquals(18.0, snap.getDouble("off_ma"), 0.5);
        assertEquals(5.0, snap.getDouble("screen_off_awk_pct"), 0.1);
        assertEquals(22.5, snap.getDouble("mob_mah"), 0.1);
        assertEquals(11.2, snap.getDouble("wifi_mah"), 0.1);

        JSONObject sf = snap.getJSONObject("sf_summary");
        assertEquals(1, sf.getInt("uids"));
        assertEquals(18.0, sf.getDouble("est_mah"), 0.2);

        JSONArray apps = snap.getJSONArray("top_apps");
        assertEquals(2, apps.length());
        assertEquals("u0a101", apps.getJSONObject(0).getString("uid"));
        assertTrue(apps.getJSONObject(1).getBoolean("sf"));
    }

    @Test
    public void parse_sdhmsFallbackWhenBatterystatsReset() throws Exception {
        String bs = "Statistics since last charge:\n"
                + "  Time on battery: 0s 500ms (100.0%) realtime\n"
                + "  Capacity: 3560\n";
        String sdhms = "Recent Battery Level Changes (from last 24h):\n"
                + "2026-11-28 00:00:00  80%  0\n"
                + "2026-11-28 08:00:00  76%  0\n";

        RawCapture raw = new RawCapture("shizuku", bs, "", sdhms, "", "level: 76\n");
        JSONObject snap = BatteryStatsParser.parse(null, raw);
        assertTrue(snap.getBoolean("is_sdhms_only"));
        // Non-table SDHMS rows yield overnight=null, so session_type must not be forced to "overnight"
        assertEquals("daytime", snap.getString("session_type"));
    }

    @Test
    public void parseHistory_exactScreenTokenDoesNotMatchScreenDoze() throws Exception {
        String bs = "Statistics since last charge:\n"
                + "  Start clock time: 2026-11-28-08-00-00\n"
                + "  Time on battery: 1h 0m 0s 0ms (100.0%) realtime\n"
                + "  Screen on: 30m 0s 0ms (50.0%) 1x\n"
                + "  Discharge: 70 mAh\n"
                + "  Capacity: 4000, Computed drain: 70\n";
        String hist = "Battery History:\n"
                + "  11-28 08:00:00.000 090 00000000 status=discharging charge=3600 +screen +running\n"
                + "  11-28 08:10:00.000 089 00000000 status=discharging charge=3580 -screen_doze +screen_doze\n"
                + "  11-28 08:30:00.000 088 00000000 status=discharging charge=3540 -screen -running\n"
                + "  11-28 08:40:00.000 088 00000000 status=discharging charge=3535 +screen_doze\n"
                + "  11-28 09:00:00.000 088 00000000 status=discharging charge=3530\n";

        RawCapture raw = new RawCapture("shizuku", bs, hist, "", "", "");
        JSONObject snap = BatteryStatsParser.parse(null, raw);
        JSONArray hourly = snap.getJSONArray("hourly");
        assertEquals(1, hourly.length());
        JSONObject h8 = hourly.getJSONObject(0);
        assertEquals("11-28 08", h8.getString("hour"));
        // Screen stayed on 08:00-08:30 (30m) despite -screen_doze at 08:10,
        // and stayed off 08:30-09:00 despite +screen_doze at 08:40.
        assertEquals(30.0, h8.getDouble("scr_on_m"), 0.1);
        assertEquals(0.0, h8.getDouble("off_awk_m"), 0.1);
    }

    @Test
    public void parse_localeCommaAndArabicPersianDigits() throws Exception {
        assertEquals("12.5", BatteryStatsParser.normalizeNumber("12,5"));
        assertEquals("12.5", BatteryStatsParser.normalizeNumber("\u0661\u0662,\u0665"));
        assertEquals("144.5", BatteryStatsParser.normalizeNumber("\u06F1\u06F4\u06F4,\u06F5"));
        assertEquals(5400000L, BatteryStatsParser.parseDurMs("\u0661h \u0663\u0660m"));

        String bs = "Statistics since last charge:\n"
                + "  Start clock time: 2026-11-28-00-00-00\n"
                + "  Time on battery: 8h 0m 0s 0ms (100,0%) realtime, 1h 0m 0s 0ms (12,5%) uptime\n"
                + "  Time on battery screen off: 8h 0m 0s 0ms (100,0%) realtime, 1h 0m 0s 0ms (12,5%) uptime\n"
                + "  Screen on: 15m 0s 0ms (3,2%) 4x\n"
                + "  Discharge: 144,5 mAh\n"
                + "  Screen off discharge: 120,4 mAh\n"
                + "  Screen on discharge: 24,1 mAh\n"
                + "  Capacity: 4000, Computed drain: 144,5, actual drain: 144,5\n"
                + "  Device full idling: 6h 0m 0s 0ms (75,5%)\n"
                + "  Power save mode enabled: 2h 0m 0s 0ms (25,4%)\n"
                + "    cpu: 45,2 apps: 30,1 duration: 2h 0m 0s 0ms\n"
                + "    mobile_radio: 22,5\n"
                + "    wifi: 11,3\n"
                + "  Estimated power use (mAh):\n"
                + "  UID u0a101: 42,5\n"
                + "      cpu=30,5 wakelock=12,0\n\n"
                + "  All partial wake locks:\n"
                + "    Wake lock u0a101 *sync*/chat: 5m 0s (12 times) realtime\n\n"
                + "  u0a101:\n"
                + "    Total cpu time: u=1m 0s s=10s\n"
                + "    Apk com.example.locale:\n"
                + "    Proc com.example.locale:\n"
                + "      CPU: 50s usr + 10s krn\n"
                + "    Wi-Fi network: 1,5MB received, 500,5KB sent\n";

        RawCapture raw = new RawCapture("shizuku", bs, "", "", "", "");
        JSONObject snap = BatteryStatsParser.parse(null, raw);
        assertEquals(4000, snap.getInt("capacity_mah"));
        assertEquals(12.5, snap.getDouble("screen_off_awk_pct"), 0.05);
        assertEquals(15.0, snap.getDouble("screen_on_m"), 0.05);
        assertEquals(4, snap.getInt("screen_on_cnt"));
        assertEquals(145, snap.getInt("discharge_mah"));
        assertEquals(75.5, snap.getDouble("deep_doze_pct"), 0.05);
        assertEquals(25.4, snap.getDouble("psm_pct"), 0.05);
        assertEquals(22.5, snap.getDouble("mob_mah"), 0.05);
        assertEquals(11.3, snap.getDouble("wifi_mah"), 0.05);

        JSONArray apps = snap.getJSONArray("top_apps");
        assertEquals(1, apps.length());
        JSONObject app = apps.getJSONObject(0);
        assertEquals(42.5, app.getDouble("mah"), 0.05);
        assertEquals(30.5, app.getDouble("cpu_mah"), 0.05);
        assertEquals(2.1, app.getDouble("net_mb"), 0.05);
    }

    @Test
    public void parseHistory_android10To14RelativeResetTime() throws Exception {
        String bs = "Statistics since last charge:\n"
                + "  Start clock time: 2026-11-28-01-00-00\n"
                + "  Time on battery: 3h 0m 0s 0ms (100.0%) realtime\n"
                + "  Screen on: 0s 0ms (0.0%) 0x\n"
                + "  Discharge: 60 mAh\n"
                + "  Capacity: 4000, Computed drain: 60\n";
        String hist = "Battery History (1% used, 512 used of 256KB):\n"
                + "                    0 (15) RESET:TIME: 2026-11-28-01-00-00\n"
                + "                    0 (2) 080 status=discharging charge=3200 -running -screen\n"
                + "          +59m0s000ms (2) 079 status=discharging charge=3180\n"
                + "         +1h0m0s000ms (2) 079 status=discharging charge=3180\n"
                + "        +1h59m0s000ms (2) 078 status=discharging charge=3160\n"
                + "         +2h0m0s000ms (2) 078 status=discharging charge=3160\n"
                + "        +2h59m0s000ms (2) 077 status=discharging charge=3140\n"
                + "         +3h0m0s000ms (2) 077 status=discharging charge=3140\n";

        RawCapture raw = new RawCapture("shizuku", bs, hist, "", "", "");
        JSONObject snap = BatteryStatsParser.parse(null, raw);
        assertFalse(snap.getBoolean("silent_reboot"));
        assertEquals("overnight", snap.getString("session_type"));

        JSONArray hourly = snap.getJSONArray("hourly");
        assertEquals(3, hourly.length());
        assertEquals("11-28 01", hourly.getJSONObject(0).getString("hour"));
        assertEquals("11-28 02", hourly.getJSONObject(1).getString("hour"));
        assertEquals("11-28 03", hourly.getJSONObject(2).getString("hour"));
        // Boundary charge carry gives 20 mAh per hour (3200->3180, 3180->3160, 3160->3140)
        assertEquals(20, hourly.getJSONObject(0).getInt("drain_mah"));
        assertEquals(20, hourly.getJSONObject(1).getInt("drain_mah"));
        assertEquals(20, hourly.getJSONObject(2).getInt("drain_mah"));

        JSONObject ov = snap.getJSONObject("overnight");
        assertEquals(3.0, ov.getDouble("hours"), 0.05);
        assertEquals(60, ov.getInt("drain_mah"));
        assertEquals(20.0, ov.getDouble("avg_ma"), 0.1);
        assertEquals(100.0, ov.getDouble("deep_sleep_pct"), 0.1);
        assertEquals("01:00\u201303:59", ov.getString("window"));
        assertTrue(snap.isNull("daytime"));
    }

    @Test
    public void parseHistory_boundaryChargeCarryAndYearRolloverSorting() throws Exception {
        String bs = "Statistics since last charge:\n"
                + "  Start clock time: 2026-12-31-23-00-00\n"
                + "  Time on battery: 2h 0m 0s 0ms (100.0%) realtime\n"
                + "  Screen on: 0s 0ms (0.0%) 0x\n"
                + "  Discharge: 100 mAh\n"
                + "  Capacity: 4000, Computed drain: 100\n";
        String hist = "Battery History:\n"
                + "  12-31 23:00:00.000 080 00000000 status=discharging charge=3000 -running -screen\n"
                + "  12-31 23:50:00.000 079 00000000 status=discharging charge=2960\n"
                + "  01-01 00:10:00.000 078 00000000 status=discharging charge=2940\n"
                + "  01-01 00:55:00.000 077 00000000 status=discharging charge=2900\n"
                + "  01-01 01:05:00.000 077 00000000 status=discharging charge=2895\n";

        RawCapture raw = new RawCapture("shizuku", bs, hist, "", "", "");
        JSONObject snap = BatteryStatsParser.parse(null, raw);
        JSONArray hourly = snap.getJSONArray("hourly");
        assertEquals(2, hourly.length());

        // Dec 31 must sort chronologically BEFORE Jan 1, while emitting "MM-dd HH"
        assertEquals("12-31 23", hourly.getJSONObject(0).getString("hour"));
        assertEquals("01-01 00", hourly.getJSONObject(1).getString("hour"));

        // Hour 23: 3000 -> 2960 = 40 mAh.
        // Hour 00: carries prevCharge=2960 -> 2900 = 60 mAh (no 20 mAh boundary loss).
        assertEquals(40, hourly.getJSONObject(0).getInt("drain_mah"));
        assertEquals(60, hourly.getJSONObject(1).getInt("drain_mah"));
    }

    @Test
    public void parse_silentRebootDoesNotFalsePositiveOnMultiCoreCpu() throws Exception {
        String normalBs = "Statistics since last charge:\n"
                + "  Start clock time: 2026-11-28-08-00-00\n"
                + "  Time on battery: 4h 0m 0s 0ms (100.0%) realtime\n"
                + "  Discharge: 400 mAh\n"
                + "  Capacity: 4000, Computed drain: 400\n"
                + "    cpu: 180.0 apps: 150.0 duration: 12h 0m 0s 0ms\n";
        JSONObject normalSnap = BatteryStatsParser.parse(null, new RawCapture("shizuku", normalBs, "", "", "", ""));
        assertFalse(normalSnap.getBoolean("silent_reboot"));

        String markerBs = normalBs + "  Wakeup reason SilentReboot: 1s (1 times)\n";
        JSONObject markerSnap = BatteryStatsParser.parse(null, new RawCapture("shizuku", markerBs, "", "", "", ""));
        assertTrue(markerSnap.getBoolean("silent_reboot"));

        String overCeilingBs = "Statistics since last charge:\n"
                + "  Time on battery: 4h 0m 0s 0ms (100.0%) realtime\n"
                + "    cpu: 500.0 apps: 400.0 duration: 36h 0m 0s 0ms\n";
        JSONObject overCeilingSnap = BatteryStatsParser.parse(null, new RawCapture("shizuku", overCeilingBs, "", "", "", ""));
        assertTrue(overCeilingSnap.getBoolean("silent_reboot"));

        String shutdownHist = "Battery History:\n"
                + "  11-28 08:00:00.000 080 00000000 status=discharging charge=3200\n"
                + "  11-28 09:00:00.000 078 00000000 status=discharging charge=3120\n"
                + "  11-28 09:30:00.000 (1) SHUTDOWN\n";
        JSONObject shutdownSnap = BatteryStatsParser.parse(null, new RawCapture("shizuku", normalBs, shutdownHist, "", "", ""));
        assertTrue(shutdownSnap.getBoolean("silent_reboot"));
    }

    @Test
    public void redactTag_redactsEmailsAndHostsInWakelocks() throws Exception {
        assertEquals(
                "*sync*/com.google/<email>/inbox",
                BatteryStatsParser.redactTag("*sync*/com.google/alice.smith+1@gmail.com/inbox")
        );
        assertEquals(
                "sync <host>/v2",
                BatteryStatsParser.redactTag("sync @broker.internal.corp/v2")
        );
        assertEquals(
                "fetch https<host>/api/v1",
                BatteryStatsParser.redactTag("fetch https://mail.private.example.org/api/v1")
        );

        String bs = "Statistics since last charge:\n"
                + "  Time on battery: 2h 0m 0s 0ms (100.0%) realtime\n"
                + "  All partial wake locks:\n"
                + "    Wake lock u0a101 *sync*/user.one@company.io/cal: 3m 0s (4 times) realtime\n"
                + "    Wake lock u0a101 sync https://api.secret.net/feed: 2m 0s (2 times) realtime\n\n";
        JSONObject snap = BatteryStatsParser.parse(null, new RawCapture("shizuku", bs, "", "", "", ""));
        JSONArray wls = snap.getJSONArray("top_wls");
        assertEquals(2, wls.length());
        assertEquals("*sync*/<email>/cal", wls.getJSONObject(0).getString("tag"));
        assertFalse(wls.getJSONObject(0).getString("tag").contains("user.one"));
        assertEquals("sync https<host>/feed", wls.getJSONObject(1).getString("tag"));
        assertFalse(wls.getJSONObject(1).getString("tag").contains("secret.net"));
    }

    @Test
    public void parse_sdhmsOvernightTableWithDynamicCapacityFallback() throws Exception {
        String bs = "Statistics since last charge:\n"
                + "  Time on battery: 0s 500ms (100.0%) realtime\n";
        String sdhms = "Recent Battery Level Changes (from last 24h):\n"
                + "Time                | Lv | Plug | Scr | Diff | Dur      | Up     | OnPct | C | D\n"
                + "2026-11-28 01:00:00 | 80 | 0    | 0   | 1.0  | 1h 0m 0s | 3m 0s  | 0.0   | 0 | 0\n"
                + "2026-11-28 02:00:00 | 79 | 0    | 0   | 0.5  | 1h 0m 0s | 3m 0s  | 0.0   | 0 | 0\n"
                + "2026-11-28 03:00:00 | 78 | 0    | 0   | 0.5  | 1h 0m 0s | 0m 0s  | 0.0   | 0 | 0\n"
                + "2026-11-28 08:00:00 | 75 | 0    | 1   | 3.0  | 1h 0m 0s | 30m 0s | 3.0   | 0 | 0\n";

        RawCapture raw = new RawCapture("shizuku", bs, "", sdhms, "", "");
        JSONObject snap = BatteryStatsParser.parse(null, raw);
        assertTrue(snap.getBoolean("is_sdhms_only"));
        assertEquals(0, snap.getInt("capacity_mah"));
        assertEquals("overnight", snap.getString("session_type"));

        JSONArray hourly = snap.getJSONArray("hourly");
        assertEquals(4, hourly.length());
        assertEquals("11-28 01", hourly.getJSONObject(0).getString("hour"));
        assertEquals("11-28 08", hourly.getJSONObject(3).getString("hour"));

        // Fallback capacity = 3900 mAh -> 39.0 mAh/%, 2.0% over 3.0h = 78 mAh, 26.0 mA
        JSONObject ov = snap.getJSONObject("overnight");
        assertEquals("SDHMS", ov.getString("source"));
        assertEquals(3.0, ov.getDouble("hours"), 0.05);
        assertEquals(2.0, ov.getDouble("pct_drop"), 0.05);
        assertEquals(78, ov.getInt("drain_mah"));
        assertEquals(26.0, ov.getDouble("avg_ma"), 0.1);
        // Awake = 6m out of 180m = 3.33% -> deep sleep 96.7%
        assertEquals(96.7, ov.getDouble("deep_sleep_pct"), 0.1);
        assertEquals("01:00\u201303:59", ov.getString("window"));

        // Non-overnight hour 08:00 is captured in daytime
        JSONObject day = snap.getJSONObject("daytime");
        assertEquals(1.0, day.getDouble("hours"), 0.05);
        assertEquals(117, day.getInt("drain_mah"));
        assertEquals(117, day.getInt("active_mah"));
        assertEquals(0, day.getInt("standby_mah"));
        assertEquals("08:00\u201308:59", day.getString("window"));
    }

    @Test
    public void parse_sessionTypesDaytimeSummaryAndTopAppsLimit15() throws Exception {
        // 1. Mixed session: 3h overnight (01-03) + 2h daytime (08 active, 09 standby) + 16 apps
        StringBuilder bs = new StringBuilder();
        bs.append("Statistics since last charge:\n")
                .append("  Start clock time: 2026-11-28-01-00-00\n")
                .append("  Time on battery: 6h 0m 0s 0ms (100.0%) realtime\n")
                .append("  Time on battery screen off: 5h 30m 0s 0ms (91.7%) realtime, 30m 0s 0ms (9.1%) uptime\n")
                .append("  Screen on: 30m 0s 0ms (8.3%) 5x\n")
                .append("  Discharge: 400 mAh\n")
                .append("  Screen off discharge: 150 mAh\n")
                .append("  Screen on discharge: 250 mAh\n")
                .append("  Capacity: 4000, Computed drain: 400\n")
                .append("  Estimated power use (mAh):\n");
        for (int i = 1; i <= 16; i++) {
            double mah = 40.0 - i;
            bs.append(String.format(Locale.US, "  UID u0a%d: %.1f\n      cpu=%.1f\n", 100 + i, mah, mah));
        }
        bs.append("\n  All partial wake locks:\n\n");
        for (int i = 1; i <= 16; i++) {
            bs.append(String.format(Locale.US, "  u0a%d:\n    Total cpu time: u=1m 0s s=0s\n    Apk com.example.app%d:\n", 100 + i, i));
        }

        String mixedHist = "Battery History:\n"
                + "  11-28 01:00:00.000 090 00000000 status=discharging charge=3600 -running -screen\n"
                + "  11-28 01:59:00.000 089 00000000 status=discharging charge=3580\n"
                + "  11-28 02:00:00.000 089 00000000 status=discharging charge=3580 -running -screen\n"
                + "  11-28 02:59:00.000 089 00000000 status=discharging charge=3560\n"
                + "  11-28 03:00:00.000 089 00000000 status=discharging charge=3560 -running -screen\n"
                + "  11-28 03:59:00.000 088 00000000 status=discharging charge=3540\n"
                + "  11-28 04:00:00.000 088 00000000 status=discharging charge=3540 -running -screen\n"
                // Active hour 08: 30m screen on, 30m screen off (6m awake = 20% off_awk), drains 200 mAh
                + "  11-28 08:00:00.000 088 00000000 status=discharging charge=3540 +screen +running\n"
                + "  11-28 08:30:00.000 084 00000000 status=discharging charge=3360 -screen +running\n"
                + "  11-28 08:36:00.000 083 00000000 status=discharging charge=3350 -running\n"
                + "  11-28 08:59:00.000 083 00000000 status=discharging charge=3340\n"
                // Standby hour 09: 0m screen on, 60m screen off (6m awake = 10% off_awk), drains 40 mAh
                + "  11-28 09:00:00.000 083 00000000 status=discharging charge=3340 +running\n"
                + "  11-28 09:06:00.000 083 00000000 status=discharging charge=3330 -running\n"
                + "  11-28 09:59:00.000 082 00000000 status=discharging charge=3300\n"
                + "  11-28 10:00:00.000 082 00000000 status=discharging charge=3300\n";

        JSONObject mixed = BatteryStatsParser.parse(null, new RawCapture("shizuku", bs.toString(), mixedHist, "", "", ""));
        assertEquals("mixed", mixed.getString("session_type"));
        assertEquals(4000, mixed.getInt("capacity_mah"));

        JSONObject ov = mixed.getJSONObject("overnight");
        assertEquals(3.0, ov.getDouble("hours"), 0.05);
        assertEquals(60, ov.getInt("drain_mah"));
        assertEquals("01:00\u201303:59", ov.getString("window"));

        // Non-overnight buckets: 04:00 (1h capped gap to 08:00, 0 mAh, 0m scrOn, 60m off, 0m awk),
        // 08:00 (1h, 200 mAh active, 30m scrOn, 30m off, 6m awk),
        // 09:00 (1h, 40 mAh standby, 0m scrOn, 60m off, 6m awk).
        JSONObject day = mixed.getJSONObject("daytime");
        assertEquals(3.0, day.getDouble("hours"), 0.05);
        assertEquals(240, day.getInt("drain_mah"));
        assertEquals(80.0, day.getDouble("avg_ma"), 0.1);
        assertEquals(30.0, day.getDouble("screen_on_m"), 0.1);
        assertEquals(2.5, day.getDouble("screen_off_h"), 0.05);
        // Screen-off awake: (0 + 6 + 6) / (60 + 30 + 60) = 12 / 150 = 8.0%
        assertEquals(8.0, day.getDouble("screen_off_awk_pct"), 0.1);
        assertEquals(200, day.getInt("active_mah"));
        assertEquals(40, day.getInt("standby_mah"));
        assertEquals("04:00\u201309:59", day.getString("window"));

        // Top apps: 15 entries (not 10), with pkg, pct, mah_per_hr
        JSONArray apps = mixed.getJSONArray("top_apps");
        assertEquals(15, apps.length());
        JSONObject top = apps.getJSONObject(0);
        assertEquals("u0a101", top.getString("uid"));
        assertEquals("com.example.app1", top.getString("pkg"));
        assertEquals(39.0, top.getDouble("mah"), 0.05);
        // 39 / 400 * 100 = 9.75 -> 9.8
        assertEquals(9.8, top.getDouble("pct"), 0.05);
        // 39 / 6.0 = 6.5
        assertEquals(6.5, top.getDouble("mah_per_hr"), 0.05);

        // 2. Pure daytime session (no overnight hours)
        String dayOnlyBs = "Statistics since last charge:\n"
                + "  Start clock time: 2026-11-28-09-00-00\n"
                + "  Time on battery: 2h 0m 0s 0ms (100.0%) realtime\n"
                + "  Screen on: 40m 0s 0ms (33.3%) 4x\n"
                + "  Discharge: 220 mAh\n"
                + "  Capacity: 4000\n";
        String dayOnlyHist = "Battery History:\n"
                + "  11-28 09:00:00.000 090 00000000 status=discharging charge=3600 +screen +running\n"
                + "  11-28 09:40:00.000 086 00000000 status=discharging charge=3420 -screen -running\n"
                + "  11-28 09:59:00.000 085 00000000 status=discharging charge=3410\n"
                + "  11-28 10:00:00.000 085 00000000 status=discharging charge=3410 -running\n"
                + "  11-28 10:59:00.000 084 00000000 status=discharging charge=3380\n"
                + "  11-28 11:00:00.000 084 00000000 status=discharging charge=3380 -running\n";
        JSONObject dayOnly = BatteryStatsParser.parse(null, new RawCapture("shizuku", dayOnlyBs, dayOnlyHist, "", "", ""));
        assertEquals("daytime", dayOnly.getString("session_type"));
        assertTrue(dayOnly.isNull("overnight"));
        JSONObject d = dayOnly.getJSONObject("daytime");
        assertEquals(2.0, d.getDouble("hours"), 0.05);
        assertEquals(220, d.getInt("drain_mah"));
        assertEquals(190, d.getInt("active_mah"));
        assertEquals(30, d.getInt("standby_mah"));
        assertEquals("09:00\u201310:59", d.getString("window"));
    }
}

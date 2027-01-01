package io.github.batterypulse.parser;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.batterypulse.collector.RawCapture;

/**
 * Parses Android dumpsys batterystats (and optional Samsung SDHMS recent table)
 * into a compact JSON snapshot matching the BatteryPulse report schema.
 */
public class BatteryStatsParser {

    private static final String NUM_CHARS = "[\\d.,\\u0660-\\u0669\\u06F0-\\u06F9]+";
    private static final String DIGIT_CHARS = "[\\d\\u0660-\\u0669\\u06F0-\\u06F9]+";

    private static final Pattern DUR_PART = Pattern.compile("(" + DIGIT_CHARS + ")(ms|d|h|m|s)");
    private static final Pattern PKG_UID = Pattern.compile("package:(\\S+)\\s+uid:(\\d+)");
    private static final Pattern HIST_LINE = Pattern.compile("^\\s+(\\d\\d-\\d\\d \\d\\d):(\\d\\d):(\\d\\d\\.\\d+)\\s+(?:\\(\\d+\\)\\s+)?(\\d+)\\b");
    private static final Pattern REL_HIST_LINE = Pattern.compile("^\\s+(0|\\+[0-9dhms]+)\\s+(?:\\(\\d+\\)\\s+)?(\\d+)\\b");
    private static final Pattern HIST_TIME_RESET = Pattern.compile("(?:^|\\s)(?:(0|\\+[0-9dhms]+)\\s+(?:\\(\\d+\\)\\s+)?)?(RESET:)?TIME:\\s*(\\d{4}-\\d{2}-\\d{2}-\\d{2}-\\d{2}-\\d{2})");
    private static final Pattern START_CLOCK_PAT = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})(?:-(\\d{2})-(\\d{2})-(\\d{2}))?");
    private static final Pattern CHARGE_PAT = Pattern.compile("charge=(" + DIGIT_CHARS + ")");
    private static final Pattern UID_EST_LINE = Pattern.compile("^ {2,4}U(?:ID|id) (\\S+): (" + NUM_CHARS + ")([^\\n]*)");
    private static final Pattern OLD_RADIO_PAT = Pattern.compile("^ {4}(?:Cell standby: |Uid .*?\\bradio=)(" + NUM_CHARS + ")", Pattern.MULTILINE);
    private static final Pattern UID_BLOCK_SPLIT = Pattern.compile("\\n(?=  (?:u\\d+[as]\\d+|\\d+):\\n)");
    private static final Pattern UID_BLOCK_HEAD = Pattern.compile("^  (u\\d+[as]\\d+|\\d+):\\n");
    private static final Pattern TOT_CPU_PAT = Pattern.compile("    Total cpu time: u=([^\\n]+?) s=([^\\n]+)");
    private static final Pattern APK_PAT = Pattern.compile("^    Apk (\\S+):", Pattern.MULTILINE);
    private static final Pattern PROC_PAT = Pattern.compile("^    Proc ([^\\n:]+):\\n      CPU: ([^\\n]+)", Pattern.MULTILINE);
    private static final Pattern PROC_CPU_PAT = Pattern.compile("([\\dhms\\s]+?) usr \\+ ([\\dhms\\s]+?) krn");
    private static final Pattern NET_PAT = Pattern.compile("(Wi-Fi|Mobile) network: (" + NUM_CHARS + ")\\s*(B|KB|MB|GB) received, (" + NUM_CHARS + ")\\s*(B|KB|MB|GB) sent");
    private static final Pattern WL_LINE = Pattern.compile("^\\s+Wake lock (\\S+) (.+): ([^(]+)\\((\\d+) times\\)");
    private static final Pattern WAKE_LINE = Pattern.compile("^\\s+Wakeup reason (.+): ([^(]+)\\((\\d+) times\\)");
    private static final Pattern TOP_COMP_PAT = Pattern.compile("(?:^|\\s)([a-z_]+)=(" + NUM_CHARS + ")");
    private static final Pattern WAKEUPAP_PAT = Pattern.compile("\\bwakeupap=(u\\d+[as]\\d+|\\d+):");
    private static final Pattern MCAST_UID_PAT = Pattern.compile("Wi-?Fi Multicast Wakelock\\s+count\\s*=\\s*(" + DIGIT_CHARS + ")\\s+time\\s*=\\s*([^\\n]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BT_SCAN_ACTUAL_PAT = Pattern.compile("Bluetooth Scan \\(total actual realtime\\):\\s*([^(]+)\\((" + DIGIT_CHARS + ") times\\)([^\\n]*)");
    private static final Pattern BT_SCAN_BLAMED_PAT = Pattern.compile("Bluetooth Scan \\(total blamed realtime\\):\\s*([^(]+)\\((" + DIGIT_CHARS + ") times\\)([^\\n]*)");
    private static final Pattern BT_SCAN_BG_PAT = Pattern.compile("Bluetooth Scan \\(background realtime\\):\\s*([^(]+)\\((" + DIGIT_CHARS + ") times\\)([^\\n]*)");
    private static final Pattern BT_SCAN_RES_PAT = Pattern.compile("Bluetooth Scan Results:\\s*(" + DIGIT_CHARS + ")\\s*\\((" + DIGIT_CHARS + ") in background\\)");
    private static final Pattern EMAIL_PAT = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern HOST_PAT = Pattern.compile("@[A-Za-z0-9._-]+:[A-Za-z0-9.-]+\\.[A-Za-z]{2,}|@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}|://[^/\\s]+");

    private static final Map<String, String> SYS_NAMES = new HashMap<>();
    static {
        SYS_NAMES.put("1000", "Android System (OS)");
        SYS_NAMES.put("0", "Linux Kernel");
        SYS_NAMES.put("1041", "Audio HAL");
        SYS_NAMES.put("1001", "Phone / Telephony");
        SYS_NAMES.put("1002", "Bluetooth Stack");
        SYS_NAMES.put("1036", "logd (Logging)");
        SYS_NAMES.put("1046", "Media Codec HAL");
        SYS_NAMES.put("1010", "Wi-Fi Stack");
        SYS_NAMES.put("1047", "Camera HAL");
        SYS_NAMES.put("1013", "MediaServer");
        SYS_NAMES.put("1066", "statsd");
        SYS_NAMES.put("1073", "NetworkStack");
        SYS_NAMES.put("5009", "Samsung Cloud");
        SYS_NAMES.put("5004", "Samsung IP Service");
        SYS_NAMES.put("5250", "Knox ContainerCore");
        SYS_NAMES.put("5025", "Samsung MDX Kit");
    }

    public static JSONObject parse(Context context, RawCapture raw) throws JSONException {
        String t = raw.batterystats;
        Date now = new Date();
        SimpleDateFormat idFmt = new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US);
        SimpleDateFormat lblFmt = new SimpleDateFormat("MMM d HH:mm", Locale.US);
        String id = "snapshot-" + idFmt.format(now);
        String label = lblFmt.format(now);

        Map<Integer, String> uidMap = buildUidMap(context, raw.packagesUid);
        Map<String, String> labelCache = new HashMap<>();

        String tobStr = group1(t, "Time on battery: ([^(\\n]+)");
        long tobMs = parseDurMs(tobStr);
        double tobH = tobMs > 0 ? tobMs / 3600000.0 : 0.0;

        boolean hasSdhms = raw.sdhmsRecent != null && raw.sdhmsRecent.contains("Recent Battery Level Changes");
        boolean isSdhmsOnly = tobH < 0.1 && hasSdhms;

        double rawCapacityMah = groupNum(t, "Capacity: ([^\\n]+)");
        int reportedCapacityMah = rawCapacityMah > 0.0 ? (int) Math.round(rawCapacityMah) : 0;
        double effectiveCapacityMah = reportedCapacityMah > 0 ? reportedCapacityMah : 3900.0;
        double mahPerPct = effectiveCapacityMah / 100.0;

        Matcher sOffM = Pattern.compile("Time on battery screen off: ([^(]+)\\([^)]+\\) realtime, ([^(]+)\\((" + NUM_CHARS + ")%\\)").matcher(t);
        double scrOffH = 0, scrOffAwkM = 0, scrOffAwkPct = 0;
        if (sOffM.find()) {
            scrOffH = parseDurMs(sOffM.group(1)) / 3600000.0;
            scrOffAwkM = parseDurMs(sOffM.group(2)) / 60000.0;
            scrOffAwkPct = safeDouble(sOffM.group(3));
        }

        Matcher sOnM = Pattern.compile("Screen on: ([^(]+)\\((" + NUM_CHARS + ")%\\) (" + DIGIT_CHARS + ")x").matcher(t);
        double scrOnM = 0;
        int scrOnCnt = 0;
        if (sOnM.find()) {
            scrOnM = parseDurMs(sOnM.group(1)) / 60000.0;
            scrOnCnt = safeInt(sOnM.group(3));
        }

        double discharge = groupNum(t, "Discharge: ([^\\n]+)");
        double offDischarge = groupNum(t, "Screen off discharge: ([^\\n]+)");
        double onDischarge = groupNum(t, "Screen on discharge: ([^\\n]+)");
        double aodMah = groupNum(t, "    ambient_display: ([^\\n]+)");
        Matcher sDozeM = Pattern.compile("Time on battery screen doze: ([^(]+)\\((" + NUM_CHARS + ")%\\)").matcher(t);
        boolean hasExplicitAodH = false;
        double aodH = 0.0, aodPct = 0.0;
        if (sDozeM.find()) {
            hasExplicitAodH = true;
            aodH = parseDurMs(sDozeM.group(1)) / 3600000.0;
            aodPct = safeDouble(sDozeM.group(2));
        }
        double aodDischargeMah = groupNum(t, "Screen doze discharge: ([^\\n]+)");
        double mobMah = groupNum(t, "    mobile_radio: ([^\\n]+)");
        String powerUse = powerUseSection(t);
        // Android leaves out components that used nothing, so no radio line means zero.
        boolean mobileKnown = !powerUse.isEmpty();
        if (!powerUse.contains("mobile_radio")) {
            // Android 11 and older list radio power per app, and the remainder as "Cell standby".
            Matcher om = OLD_RADIO_PAT.matcher(powerUse);
            while (om.find()) {
                mobMah += safeDouble(om.group(1));
            }
        }
        double wifiMah = groupNum(t, "WiFi Battery drain: ([^\\n]+)");
        if (wifiMah == 0) {
            wifiMah = groupNum(t, "    wifi: ([^\\n]+)");
        }
        double btMah = groupNum(t, "    bluetooth: ([^\\n]+)");
        double btScanM = parseDurMs(group1(t, "Bluetooth scan time: ([^\\n]+)")) / 60000.0;
        double mcastH = parseDurMs(group1(t, "Total WiFi Multicast wakelock time: ([^\\n]+)")) / 3600000.0;

        Matcher ddM = Pattern.compile("Device full idling: ([^(]+)\\((" + NUM_CHARS + ")%\\)").matcher(t);
        double deepDozePct = ddM.find() ? safeDouble(ddM.group(2)) : 0.0;
        Matcher psmM = Pattern.compile("Power save mode enabled: ([^(]+)\\((" + NUM_CHARS + ")%\\)").matcher(t);
        double psmPct = psmM.find() ? safeDouble(psmM.group(2)) : 0.0;

        Matcher fsdM = Pattern.compile("Kernel Wake lock SuspendControl\\.FailedSuspendDelay: ([^(]+)\\((\\d+) times\\)").matcher(t);
        double fsdMin = 0;
        int fsdCnt = 0;
        if (fsdM.find()) {
            fsdMin = parseDurMs(fsdM.group(1)) / 60000.0;
            fsdCnt = safeInt(fsdM.group(2));
        }

        Matcher cnssM = Pattern.compile("Wakeup reason Abort: Last active Wakeup Source: qcom,cnss-kiwi: ([^(]+)\\((\\d+) times\\)").matcher(t);
        int cnssCnt = cnssM.find() ? safeInt(cnssM.group(2)) : 0;
        Matcher wirqM = Pattern.compile("Wakeup reason 43 s2idle_wakeup:491 wlan_pci_wake_irq: ([^(]+)\\((\\d+) times\\)").matcher(t);
        int wirqCnt = wirqM.find() ? safeInt(wirqM.group(2)) : 0;

        Matcher gcpuM = Pattern.compile("    cpu: (" + NUM_CHARS + ") apps: " + NUM_CHARS + " duration: ([^\\n]+)").matcher(t);
        double gcpuDurH = gcpuM.find() ? parseDurMs(gcpuM.group(2)) / 3600000.0 : 0.0;
        boolean silentReboot = t.contains("SilentReboot") || (tobH > 0.5 && gcpuDurH > tobH * 8.5);

        String startClockRaw = group1(t, "Start clock time: ([^\\n]+)");
        String startClock = (startClockRaw != null && !startClockRaw.isEmpty()) ? startClockRaw : id;

        // History text: prefer explicit --history, fallback to embedded history before Per-PID Stats
        String histText = (raw.history != null && raw.history.contains("\n")) ? raw.history : "";
        if (histText.isEmpty()) {
            int pIdx = t.indexOf("Per-PID Stats:");
            if (pIdx > 0) {
                histText = t.substring(0, pIdx);
            } else {
                int hIdx = t.indexOf("Battery History");
                int sIdx = t.indexOf("Statistics since last charge:");
                if (hIdx >= 0 && sIdx > hIdx) {
                    histText = t.substring(hIdx, sIdx);
                }
            }
        }

        JSONArray hourlyRows = new JSONArray();
        JSONObject overnight = null;
        JSONObject daytime = null;
        UsageTimeline timeline = null;
        long cycleStartMs = -1L;
        double aodOnMa = 0.0, aodOffMa = 0.0;
        double aodOnH = 0.0, aodOffH = 0.0;
        double histScrOffH = 0.0;
        Map<String, Integer> wakeupApTotal = new HashMap<>();
        Map<String, Integer> wakeupApOff = new HashMap<>();

        if (isSdhmsOnly) {
            SdhmsResult res = parseSdhms(raw.sdhmsRecent, mahPerPct);
            hourlyRows = res.hourly;
            overnight = res.overnight;
            daytime = res.daytime;
            if (overnight != null) {
                tobH = overnight.optDouble("hours", 0);
                scrOffH = tobH;
                discharge = Math.round(overnight.optDouble("pct_drop", 0) * mahPerPct);
                offDischarge = discharge;
                scrOffAwkPct = round1(100.0 - overnight.optDouble("deep_sleep_pct", 0));
                deepDozePct = overnight.optDouble("deep_sleep_pct", 0);
            }
        } else if (!histText.isEmpty()) {
            HistoryResult res = parseHistory(histText, startClockRaw, mahPerPct);
            hourlyRows = res.hourly;
            overnight = res.overnight;
            daytime = res.daytime;
            timeline = res.timeline;
            cycleStartMs = res.cycleStartMs;
            if (res.midDischargeReboot) {
                silentReboot = true;
            }
            if (!hasExplicitAodH && res.totalDozeS > 0.0) {
                aodH = res.totalDozeS / 3600.0;
                aodPct = tobH > 0.0 ? round1(Math.min(100.0, 100.0 * aodH / tobH)) : 0.0;
            }
            aodOnH = round2(res.dozeOnRatedS / 3600.0);
            aodOffH = round2(res.dozeOffRatedS / 3600.0);
            if (res.dozeOnRatedS >= 3600.0) {
                aodOnMa = round1(res.dozeOnMah * 3600.0 / res.dozeOnRatedS);
            }
            if (res.dozeOffRatedS >= 3600.0) {
                aodOffMa = round1(res.dozeOffMah * 3600.0 / res.dozeOffRatedS);
            }
            histScrOffH = res.histScrOffS / 3600.0;
            wakeupApTotal = res.wakeupApTotal;
            wakeupApOff = res.wakeupApOff;
        }

        String sessionType = sessionType(overnight, isSdhmsOnly, tobH, scrOnM);

        JSONArray topApps = new JSONArray();
        JSONArray topOffApps = new JSONArray();
        JSONArray mcastHolders = new JSONArray();
        JSONArray bleHolders = new JSONArray();
        Map<String, String> blockPkgMap = new HashMap<>();
        boolean hasOffSplit = false;
        JSONObject sfSummary = new JSONObject();
        sfSummary.put("uids", 0);
        sfSummary.put("est_mah", 0.0);
        sfSummary.put("user_mah", 0.0);
        sfSummary.put("sys_mah", 0.0);

        List<JSONObject> allApps = new ArrayList<>();
        boolean[] hasOffSplitOut = new boolean[]{false};
        if (!isSdhmsOnly) {
            allApps = parseTopApps(
                    context, t, uidMap, labelCache, silentReboot, gcpuDurH, tobH, discharge,
                    scrOffH, offDischarge, topApps, topOffApps, mcastHolders, bleHolders,
                    blockPkgMap, sfSummary, hasOffSplitOut
            );
            hasOffSplit = hasOffSplitOut[0];
        }

        JSONArray topWakeupAp = new JSONArray();
        int wakeupApTotalCnt = 0;
        int wakeupApOffCnt = 0;
        if (!isSdhmsOnly && !wakeupApTotal.isEmpty()) {
            for (int v : wakeupApTotal.values()) wakeupApTotalCnt += v;
            for (int v : wakeupApOff.values()) wakeupApOffCnt += v;
            double wapOffH = histScrOffH > 0.1 ? histScrOffH : scrOffH;
            topWakeupAp = buildTopWakeupAp(context, wakeupApTotal, wakeupApOff, uidMap, blockPkgMap, labelCache, wapOffH);
        }

        JSONArray topWls = isSdhmsOnly ? new JSONArray() : parseTopWakelocks(context, t, uidMap, labelCache);
        JSONArray topWakes = isSdhmsOnly ? new JSONArray() : parseTopWakeups(t);

        double avgMa = tobH > 0.1 ? round1(discharge / tobH) : 0.0;
        double offMa = scrOffH > 0.1 ? round1(offDischarge / scrOffH) : 0.0;
        if (isSdhmsOnly && overnight != null) {
            avgMa = overnight.optDouble("avg_ma", 0.0);
            offMa = avgMa;
        }

        JSONObject snap = new JSONObject();
        snap.put("id", id);
        snap.put("label", label);
        snap.put("source", raw.source);
        snap.put("device", Build.MODEL);
        snap.put("start_clock", startClock);
        snap.put("capacity_mah", reportedCapacityMah);
        snap.put("session_type", sessionType);
        snap.put("is_sdhms_only", isSdhmsOnly);
        snap.put("silent_reboot", silentReboot);
        snap.put("on_battery_h", round2(tobH));
        snap.put("screen_on_m", round1(scrOnM));
        snap.put("screen_on_cnt", scrOnCnt);
        snap.put("screen_off_h", round2(scrOffH));
        snap.put("screen_off_awk_m", round1(scrOffAwkM));
        snap.put("screen_off_awk_pct", round1(scrOffAwkPct));
        snap.put("discharge_mah", Math.round(discharge));
        snap.put("off_discharge_mah", Math.round(offDischarge));
        snap.put("on_discharge_mah", Math.round(onDischarge));
        snap.put("avg_ma", avgMa);
        snap.put("off_ma", offMa);
        snap.put("deep_doze_pct", round1(deepDozePct));
        snap.put("psm_pct", round1(psmPct));
        snap.put("aod_mah", round1(aodMah));
        snap.put("aod_h", round2(aodH));
        snap.put("aod_pct", round1(aodPct));
        snap.put("aod_discharge_mah", Math.round(aodDischargeMah));
        snap.put("aod_on_ma", aodOnMa);
        snap.put("aod_off_ma", aodOffMa);
        snap.put("aod_on_h", aodOnH);
        snap.put("aod_off_h", aodOffH);
        snap.put("mob_mah", round1(mobMah));
        snap.put("wifi_mah", round1(wifiMah));
        snap.put("bt_mah", round1(btMah));
        snap.put("bt_scan_m", round1(btScanM));
        snap.put("mcast_h", round2(mcastH));
        snap.put("fsd_min", round1(fsdMin));
        snap.put("fsd_cnt", fsdCnt);
        snap.put("cnss_cnt", cnssCnt);
        snap.put("cnss_per_hr", tobH > 0.25 ? round1(cnssCnt / tobH) : 0.0);
        snap.put("wirq_cnt", wirqCnt);
        snap.put("has_off_split", hasOffSplit);
        if (!isSdhmsOnly && !histText.isEmpty()) {
            snap.put("wakeupap_total", wakeupApTotalCnt);
            snap.put("wakeupap_off", wakeupApOffCnt);
            snap.put("top_wakeupap", topWakeupAp);
        }
        snap.put("overnight", overnight != null ? overnight : JSONObject.NULL);
        snap.put("daytime", daytime != null ? daytime : JSONObject.NULL);
        snap.put("hourly", hourlyRows);
        if (timeline != null) {
            JSONObject usage = buildUsage(timeline, allApps, mobMah, mobileKnown, discharge);
            if (cycleStartMs > 0) usage.put("cycle_start_ms", cycleStartMs);
            snap.put("usage", usage);
        }
        snap.put("top_apps", topApps);
        if (!isSdhmsOnly) {
            snap.put("top_off_apps", topOffApps);
            snap.put("mcast_holders", mcastHolders);
            snap.put("ble_holders", bleHolders);
        }
        snap.put("sf_summary", sfSummary);
        snap.put("top_wls", topWls);
        snap.put("top_wakes", topWakes);
        return snap;
    }

    public static String sessionType(JSONObject overnight, boolean sdhmsOnly, double onBatteryH, double screenOnM) {
        if (overnight == null) return "daytime";
        boolean mostlyNight = onBatteryH > 0 && overnight.optDouble("hours", 0) / onBatteryH >= 0.70
                && screenOnM < 20.0;
        return sdhmsOnly || mostlyNight ? "overnight" : "mixed";
    }

    /** Per-hour use for the Usage screen, plus the names of the apps that appear in it. */
    private static JSONObject buildUsage(
            UsageTimeline timeline,
            List<JSONObject> allApps,
            double mobMah,
            boolean mobileKnown,
            double discharge
    ) throws JSONException {
        List<UsageTimeline.AppPower> powers = new ArrayList<>();
        Map<String, JSONObject> byUid = new HashMap<>();
        for (JSONObject a : allApps) {
            String uid = a.getString("uid");
            byUid.put(uid, a);
            powers.add(new UsageTimeline.AppPower(uid, a.optDouble("mah", 0), a.optDouble("mob_mah", 0)));
        }
        JSONArray hours = timeline.build(powers, mobMah, discharge);

        JSONObject names = new JSONObject();
        for (int i = 0; i < hours.length(); i++) {
            JSONArray rows = hours.getJSONObject(i).optJSONArray("apps");
            if (rows == null) continue;
            for (int j = 0; j < rows.length(); j++) {
                String uid = rows.getJSONObject(j).getString("uid");
                if (names.has(uid)) continue;
                JSONObject a = byUid.get(uid);
                JSONObject o = new JSONObject();
                o.put("name", a.getString("name"));
                o.put("pkg", a.getString("pkg"));
                o.put("sf", a.getBoolean("sf"));
                names.put(uid, o);
            }
        }
        JSONObject usage = new JSONObject();
        usage.put("mobile_known", mobileKnown);
        usage.put("apps", names);
        usage.put("hours", hours);
        return usage;
    }

    public static String extractDeviceSubtitle(Context context, String batteryInfo) {
        StringBuilder sb = new StringBuilder();
        sb.append(Build.MANUFACTURER).append(" ").append(Build.MODEL);
        sb.append(" · Android ").append(Build.VERSION.RELEASE);
        if (batteryInfo != null && !batteryInfo.isEmpty()) {
            String asoc = group1(batteryInfo, "mSavedBatteryAsoc:\\s*(\\d+)");
            String cycles = group1(batteryInfo, "mSavedBatteryUsage:\\s*(\\d+)");
            if (asoc != null) {
                sb.append(" · ").append(asoc).append("% ASOC");
            }
            if (cycles != null) {
                int c = safeInt(cycles);
                if (c > 100) {
                    c = c / 100;
                }
                if (c > 0) {
                    sb.append(" · ").append(c).append(" cycles");
                }
            }
        }
        return sb.toString();
    }

    private static Map<Integer, String> buildUidMap(Context context, String pmOutput) {
        Map<Integer, String> map = new HashMap<>();
        if (pmOutput != null && !pmOutput.isEmpty()) {
            for (String line : pmOutput.split("\\r?\\n")) {
                Matcher m = PKG_UID.matcher(line);
                if (m.find()) {
                    int uid = safeInt(m.group(2));
                    if (!map.containsKey(uid)) {
                        map.put(uid, m.group(1));
                    }
                }
            }
        }
        try {
            PackageManager pm = context.getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : apps) {
                int appId = ai.uid % 100000;
                if (!map.containsKey(appId)) {
                    map.put(appId, ai.packageName);
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static String resolveLabel(Context context, String uid, String pkg, Map<String, String> cache) {
        if (SYS_NAMES.containsKey(uid)) {
            return SYS_NAMES.get(uid);
        }
        if (pkg == null || pkg.isEmpty()) {
            return uid;
        }
        if (cache.containsKey(pkg)) {
            return cache.get(pkg);
        }
        String label = pkg;
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) {
                label = cs.toString();
            }
        } catch (Throwable ignored) {
        }
        cache.put(pkg, label);
        return label;
    }

    private static int[] parseUidAppIdAndUser(String u) {
        if (u.matches("\\d+")) {
            return new int[]{safeInt(u), 0};
        }
        Matcher m = Pattern.compile("u(\\d+)a(\\d+)").matcher(u);
        if (m.matches()) {
            return new int[]{10000 + safeInt(m.group(2)), safeInt(m.group(1))};
        }
        Matcher ms = Pattern.compile("u(\\d+)s(\\d+)").matcher(u);
        if (ms.matches()) {
            return new int[]{safeInt(ms.group(2)), safeInt(ms.group(1))};
        }
        return new int[]{-1, -1};
    }

    private static class HourSummary {
        final String key;
        final double dtH;
        final double drainMah;
        final double scrOnM;
        final double scrOffS;
        final double offAwkS;

        HourSummary(String key, double dtH, double drainMah, double scrOnM, double scrOffS, double offAwkS) {
            this.key = key;
            this.dtH = dtH;
            this.drainMah = drainMah;
            this.scrOnM = scrOnM;
            this.scrOffS = scrOffS;
            this.offAwkS = offAwkS;
        }
    }

    private static class SdhmsResult {
        JSONArray hourly = new JSONArray();
        JSONObject overnight;
        JSONObject daytime;
        Set<String> overnightKeys = new HashSet<>();
    }

    private static SdhmsResult parseSdhms(String text, double mahPerPct) throws JSONException {
        SdhmsResult out = new SdhmsResult();
        Map<String, double[]> byHour = new TreeMap<>();
        String[] lines = text.split("\\r?\\n");
        Pattern hrPat = Pattern.compile("(?:(\\d{4})-)?(\\d\\d-\\d\\d \\d\\d):");
        Calendar nowCal = Calendar.getInstance();
        int anchorYear = nowCal.get(Calendar.YEAR);
        int anchorMonth = nowCal.get(Calendar.MONTH) + 1;
        int curYear = anchorYear;
        int prevMo = -1;
        for (int i = 1; i < lines.length; i++) {
            String[] parts = lines[i].split("\\|");
            if (parts.length < 10) {
                continue;
            }
            Matcher m = hrPat.matcher(parts[0].trim());
            if (!m.find()) {
                continue;
            }
            String mmDdHr = m.group(2);
            String hrKey;
            if (m.group(1) != null) {
                hrKey = m.group(1) + "-" + mmDdHr;
                curYear = safeInt(m.group(1));
                prevMo = safeInt(mmDdHr.substring(0, 2));
            } else {
                int mo = safeInt(mmDdHr.substring(0, 2));
                if (prevMo < 0) {
                    if (anchorMonth <= 2 && mo >= 11) {
                        curYear = anchorYear - 1;
                    } else if (anchorMonth >= 11 && mo <= 2) {
                        curYear = anchorYear + 1;
                    }
                } else if (prevMo == 12 && mo == 1) {
                    curYear++;
                }
                prevMo = mo;
                hrKey = String.format(Locale.US, "%04d-%s", curYear, mmDdHr);
            }
            long ms = parseDurMs(parts[5].trim());
            if (ms <= 0) {
                continue;
            }
            double[] acc = byHour.get(hrKey);
            if (acc == null) {
                acc = new double[4]; // [ms, up_ms, pct, on_pct]
                byHour.put(hrKey, acc);
            }
            acc[0] += ms;
            acc[1] += parseDurMs(parts[6].trim());
            acc[2] += safeDouble(parts[4].trim());
            acc[3] += safeDouble(parts[7].trim());
        }

        double nightMs = 0, nightUp = 0, nightPct = 0;
        List<String> nightKeys = new ArrayList<>();
        List<HourSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, double[]> e : byHour.entrySet()) {
            String hrKey = e.getKey();
            double[] d = e.getValue();
            double h = d[0] / 3600000.0;
            if (h <= 0.05) {
                continue;
            }
            double mah = round1(d[2] * mahPerPct);
            double ma = round1(mah / h);
            double awkPct = d[0] > 0 ? round1(100.0 * d[1] / d[0]) : 0.0;
            boolean pureOff = d[3] == 0.0;
            boolean isNight = pureOff && isNightHour(hrKey, true);
            if (isNight) {
                nightMs += d[0];
                nightUp += d[1];
                nightPct += d[2];
                nightKeys.add(hrKey);
            }
            double scrOnM = pureOff ? 0.0 : round1(d[1] / 60000.0);
            double scrOffS = pureOff ? (d[0] / 1000.0) : Math.max(0.0, (d[0] - d[1]) / 1000.0);
            double offAwkS = pureOff ? (d[1] / 1000.0) : 0.0;
            summaries.add(new HourSummary(hrKey, h, mah, scrOnM, scrOffS, offAwkS));

            JSONObject row = new JSONObject();
            row.put("hour", displayHour(hrKey));
            if (hrKey.length() == 13 && hrKey.charAt(4) == '-') {
                row.put("hour_key", hrKey);
            }
            row.put("drain_mah", mah);
            row.put("rate_ma", ma);
            row.put("scr_on_m", scrOnM);
            row.put("off_awk_m", pureOff ? round1(d[1] / 60000.0) : 0.0);
            row.put("off_awk_pct", pureOff ? awkPct : 0.0);
            row.put("cnss", 0);
            row.put("u150", 0);
            row.put("bat_pct", String.format(Locale.US, "-%.1f%%", d[2]));
            out.hourly.put(row);
        }

        if (nightMs >= 3600000.0 && !nightKeys.isEmpty()) {
            double nh = nightMs / 3600000.0;
            double nightDrainMah = nightPct * mahPerPct;
            JSONObject ov = new JSONObject();
            ov.put("hours", round2(nh));
            ov.put("pct_drop", round1(nightPct));
            ov.put("pct_per_hr", round2(nightPct / nh));
            ov.put("drain_mah", Math.round(nightDrainMah));
            ov.put("avg_ma", round1(nightDrainMah / nh));
            ov.put("deep_sleep_pct", round1(100.0 * (1.0 - nightUp / nightMs)));
            ov.put("window", formatWindow(nightKeys.get(0), nightKeys.get(nightKeys.size() - 1)));
            ov.put("source", "SDHMS");
            out.overnight = ov;
            out.overnightKeys.addAll(nightKeys);
        }
        out.daytime = computeDaytime(summaries, out.overnightKeys);
        return out;
    }

    private static class HourBucket {
        double totS, scrOnS, scrOffS, offAwkS, dozeS;
        int p0 = -1, p1 = -1;
        int c0 = -1, c1 = -1;
        int cnss, u150;
    }

    private static class HistoryResult {
        JSONArray hourly = new JSONArray();
        JSONObject overnight;
        JSONObject daytime;
        Set<String> overnightKeys = new HashSet<>();
        boolean midDischargeReboot;
        UsageTimeline timeline;
        long cycleStartMs = -1L;
        double totalDozeS;
        double dozeOnMah, dozeOffMah;
        double dozeOnRatedS, dozeOffRatedS;
        double histScrOffS;
        Map<String, Integer> wakeupApTotal = new HashMap<>();
        Map<String, Integer> wakeupApOff = new HashMap<>();
    }

    private static HistoryResult parseHistory(String histText, String startClock, double mahPerPct) throws JSONException {
        HistoryResult out = new HistoryResult();
        out.timeline = new UsageTimeline(mahPerPct);
        Map<String, HourBucket> map = new TreeMap<>();
        boolean screenOn = false;
        boolean screenDoze = false;
        boolean running = true;
        boolean plugged = false;
        boolean sawHistoryEvent = false;
        boolean inCycle = false;
        double prevT = -1;
        String prevHr = null;
        int prevCharge = -1;
        double segOnS = 0.0, segDozeOnS = 0.0, segDozeOffS = 0.0;

        SimpleDateFormat tsFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
        SimpleDateFormat resetFmt = new SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US);
        SimpleDateFormat hrKeyFmt = new SimpleDateFormat("yyyy-MM-dd HH", Locale.US);

        Calendar nowCal = Calendar.getInstance();
        int anchorYear = nowCal.get(Calendar.YEAR);
        int anchorMonth = nowCal.get(Calendar.MONTH) + 1;
        long resetEpochMs = -1L;

        if (startClock != null && !startClock.isEmpty()) {
            Matcher scM = START_CLOCK_PAT.matcher(startClock);
            if (scM.find()) {
                anchorYear = safeInt(scM.group(1));
                anchorMonth = safeInt(scM.group(2));
                if (scM.group(4) != null) {
                    try {
                        Date scDate = resetFmt.parse(scM.group(0));
                        if (scDate != null) {
                            resetEpochMs = scDate.getTime();
                            out.cycleStartMs = resetEpochMs;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        int currentYear = anchorYear;
        int prevMonth = -1;

        for (String line : histText.split("\\r?\\n")) {
            Matcher resetM = HIST_TIME_RESET.matcher(line);
            if (resetM.find()) {
                boolean isReset = resetM.group(2) != null;
                String offsetTok = resetM.group(1);
                String timeStr = resetM.group(3);
                try {
                    Date rd = resetFmt.parse(timeStr);
                    if (rd != null) {
                        long offsetMs = (offsetTok == null || "0".equals(offsetTok)) ? 0L : parseDurMs(offsetTok);
                        long epochMs = rd.getTime() - offsetMs;
                        if (!isReset && offsetTok == null) {
                            // Only clock times here, so the real time since the last line is unknown.
                            out.timeline.onUnknownGap();
                        } else if (!isReset && resetEpochMs >= 0L) {
                            out.timeline.onClockChange(epochMs - resetEpochMs);
                        }
                        resetEpochMs = epochMs;
                        if (prevMonth < 0) {
                            Calendar rc = Calendar.getInstance();
                            rc.setTime(rd);
                            anchorYear = rc.get(Calendar.YEAR);
                            anchorMonth = rc.get(Calendar.MONTH) + 1;
                            currentYear = anchorYear;
                        }
                    }
                } catch (Exception ignored) {
                }
                if (isReset) {
                    out.timeline.onReset();
                    if (sawHistoryEvent && !plugged) {
                        out.midDischargeReboot = true;
                    }
                    map.clear();
                    prevT = -1;
                    prevHr = null;
                    prevCharge = -1;
                    screenOn = false;
                    screenDoze = false;
                    running = true;
                    plugged = false;
                    segOnS = 0.0;
                    segDozeOnS = 0.0;
                    segDozeOffS = 0.0;
                    out.totalDozeS = 0.0;
                    out.dozeOnMah = 0.0;
                    out.dozeOffMah = 0.0;
                    out.dozeOnRatedS = 0.0;
                    out.dozeOffRatedS = 0.0;
                    out.histScrOffS = 0.0;
                    out.wakeupApTotal.clear();
                    out.wakeupApOff.clear();
                }
                continue;
            }

            double tt;
            String hrKey;
            int pct;

            Matcher m = HIST_LINE.matcher(line);
            if (m.find()) {
                String mmDdHr = m.group(1);
                int month = safeInt(mmDdHr.substring(0, 2));
                if (prevMonth < 0) {
                    if (anchorMonth == 1 && month == 12) {
                        currentYear = anchorYear - 1;
                    } else if (anchorMonth == 12 && month == 1) {
                        currentYear = anchorYear + 1;
                    }
                } else if (prevMonth == 12 && month == 1) {
                    currentYear++;
                }
                prevMonth = month;

                hrKey = String.format(Locale.US, "%04d-%s", currentYear, mmDdHr);
                String fullTs = hrKey + ":" + m.group(2) + ":" + m.group(3);
                try {
                    Date d = tsFmt.parse(fullTs);
                    if (d == null) continue;
                    tt = d.getTime() / 1000.0;
                } catch (Exception e) {
                    continue;
                }
                pct = safeInt(m.group(4));
            } else {
                Matcher rm = REL_HIST_LINE.matcher(line);
                if (rm.find() && resetEpochMs >= 0L) {
                    String offsetTok = rm.group(1);
                    long offsetMs = "0".equals(offsetTok) ? 0L : parseDurMs(offsetTok);
                    long eventMs = resetEpochMs + offsetMs;
                    tt = eventMs / 1000.0;
                    hrKey = hrKeyFmt.format(new Date(eventMs));
                    pct = safeInt(rm.group(2));
                } else {
                    if (sawHistoryEvent
                            && (line.contains("START") || line.contains("SHUTDOWN") || line.contains("RESET"))) {
                        for (String tok : line.trim().split("\\s+")) {
                            if ("START".equals(tok) || "SHUTDOWN".equals(tok)
                                    || "RESET".equals(tok) || tok.startsWith("RESET:")) {
                                if (!plugged) out.midDischargeReboot = true;
                                out.timeline.onBreak();
                                break;
                            }
                        }
                    }
                    continue;
                }
            }

            if (prevT >= 0 && prevHr != null) {
                double dt = Math.max(0.0, Math.min(tt - prevT, 3600.0));
                HourBucket pb = map.get(prevHr);
                if (pb == null) {
                    pb = new HourBucket();
                    map.put(prevHr, pb);
                }
                pb.totS += dt;
                if (screenOn) {
                    pb.scrOnS += dt;
                    if (!plugged) segOnS += dt;
                } else {
                    pb.scrOffS += dt;
                    if (running) {
                        pb.offAwkS += dt;
                    }
                    if (!plugged) {
                        out.histScrOffS += dt;
                        if (screenDoze) {
                            pb.dozeS += dt;
                            out.totalDozeS += dt;
                            segDozeOnS += dt;
                        } else {
                            segDozeOffS += dt;
                        }
                    }
                }
            }

            HourBucket b = map.get(hrKey);
            if (b == null) {
                b = new HourBucket();
                if (prevCharge >= 0) {
                    b.c0 = prevCharge;
                    b.c1 = prevCharge;
                }
                map.put(hrKey, b);
            }
            if (b.p0 < 0) b.p0 = pct;
            b.p1 = pct;

            int chargeReading = -1;
            Matcher mc = CHARGE_PAT.matcher(line);
            if (mc.find()) {
                int c = safeInt(mc.group(1));
                // Phones without a charge counter report 0.
                chargeReading = c > 0 ? c : -1;
                if (prevCharge >= 0 && !plugged) {
                    int dc = prevCharge - c;
                    double segTotOff = segDozeOnS + segDozeOffS;
                    // Use strictly unmixed screen-off intervals only so mixed windows never pull rates together
                    if (dc >= 0 && dc <= 60 && segOnS == 0.0 && segTotOff > 0.0 && segTotOff <= 3600.0) {
                        if (segDozeOnS > 0.0 && segDozeOffS == 0.0) {
                            out.dozeOnMah += dc;
                            out.dozeOnRatedS += segDozeOnS;
                        } else if (segDozeOffS > 0.0 && segDozeOnS == 0.0) {
                            out.dozeOffMah += dc;
                            out.dozeOffRatedS += segDozeOffS;
                        }
                    }
                }
                segOnS = 0.0;
                segDozeOnS = 0.0;
                segDozeOffS = 0.0;
                if (b.c0 < 0) b.c0 = c;
                b.c1 = c;
                prevCharge = c;
            }

            for (String tok : line.trim().split("\\s+")) {
                if ("+screen".equals(tok)) {
                    screenOn = true;
                    screenDoze = false;
                } else if ("-screen".equals(tok)) {
                    screenOn = false;
                } else if ("+screen_doze".equals(tok)) {
                    screenDoze = true;
                } else if ("-screen_doze".equals(tok)) {
                    screenDoze = false;
                } else if ("+running".equals(tok)) {
                    running = true;
                } else if ("-running".equals(tok)) {
                    running = false;
                } else if ("+plugged".equals(tok) || "status=charging".equals(tok) || "status=full".equals(tok)) {
                    plugged = true;
                    segOnS = 0.0;
                    segDozeOnS = 0.0;
                    segDozeOffS = 0.0;
                } else if ("-plugged".equals(tok) || "status=discharging".equals(tok)) {
                    plugged = false;
                } else if (sawHistoryEvent && !plugged
                        && ("START".equals(tok) || "SHUTDOWN".equals(tok)
                        || "RESET".equals(tok) || tok.startsWith("RESET:"))) {
                    out.midDischargeReboot = true;
                }
            }
            if (!plugged && line.contains("wakeupap=")) {
                Matcher wapM = WAKEUPAP_PAT.matcher(line);
                while (wapM.find()) {
                    String wUid = wapM.group(1);
                    Integer curTot = out.wakeupApTotal.get(wUid);
                    out.wakeupApTotal.put(wUid, curTot != null ? curTot + 1 : 1);
                    if (!screenOn) {
                        Integer curOff = out.wakeupApOff.get(wUid);
                        out.wakeupApOff.put(wUid, curOff != null ? curOff + 1 : 1);
                    }
                }
            }
            if (line.contains("qcom,cnss-kiwi")) b.cnss++;
            if (line.contains("u150") || line.contains("15010")) b.u150++;

            long eventMs = Math.round(tt * 1000.0);
            if (!inCycle && eventMs >= out.cycleStartMs) {
                // Some resets leave no marker in the history, so go by the start time too.
                inCycle = true;
                out.timeline.onNewCycle();
            }
            out.timeline.onEvent(eventMs, pct, chargeReading, line);

            sawHistoryEvent = true;
            prevT = tt;
            prevHr = hrKey;
        }

        double nightMah = 0, nightH = 0, nightAwkS = 0, nightOffS = 0, nightDozeS = 0;
        int firstNightP0 = -1, lastNightP1 = -1;
        List<String> nightKeys = new ArrayList<>();
        List<HourSummary> summaries = new ArrayList<>();

        for (Map.Entry<String, HourBucket> e : map.entrySet()) {
            String hrKey = e.getKey();
            HourBucket b = e.getValue();
            if (b.totS < 120) {
                continue;
            }
            double drain = (b.c0 >= 0 && b.c1 >= 0) ? (b.c0 - b.c1) : 0.0;
            double awkPct = b.scrOffS > 60 ? round1(100.0 * b.offAwkS / b.scrOffS) : 0.0;
            double hrH = b.totS / 3600.0;
            double rate = hrH > 0.1 ? round1(drain / hrH) : 0.0;
            double scrOnM = b.scrOnS / 60.0;

            summaries.add(new HourSummary(hrKey, hrH, drain, scrOnM, b.scrOffS, b.offAwkS));

            JSONObject row = new JSONObject();
            row.put("hour", displayHour(hrKey));
            row.put("hour_key", hrKey);
            row.put("bat_pct", b.p0 + "→" + b.p1 + "%");
            row.put("drain_mah", Math.round(drain));
            row.put("rate_ma", rate);
            row.put("scr_on_m", round1(scrOnM));
            row.put("off_awk_m", round1(b.offAwkS / 60.0));
            row.put("covered_m", round1(b.totS / 60.0));
            row.put("off_awk_pct", awkPct);
            row.put("doze_m", round1(b.dozeS / 60.0));
            row.put("cnss", b.cnss);
            row.put("u150", b.u150);
            out.hourly.put(row);

            if (isNightHour(hrKey, false) && b.scrOnS < 60 && drain > 0 && b.totS >= 2400) {
                nightMah += drain;
                nightH += hrH;
                nightAwkS += b.offAwkS;
                nightOffS += b.scrOffS;
                nightDozeS += b.dozeS;
                if (firstNightP0 < 0) firstNightP0 = b.p0;
                lastNightP1 = b.p1;
                nightKeys.add(hrKey);
            }
        }

        if (nightH >= 2.0 && !nightKeys.isEmpty()) {
            double pctDrop;
            if (firstNightP0 >= 0 && lastNightP1 >= 0 && firstNightP0 > lastNightP1) {
                pctDrop = round1(firstNightP0 - lastNightP1);
            } else {
                pctDrop = mahPerPct > 0 ? round1(nightMah / mahPerPct) : 0.0;
            }
            JSONObject ov = new JSONObject();
            ov.put("hours", round2(nightH));
            ov.put("avg_ma", round1(nightMah / nightH));
            ov.put("deep_sleep_pct", round1(100.0 * (1.0 - nightAwkS / Math.max(1.0, nightOffS))));
            ov.put("pct_drop", pctDrop);
            ov.put("drain_mah", Math.round(nightMah));
            ov.put("aod_h", round2(nightDozeS / 3600.0));
            ov.put("window", formatWindow(nightKeys.get(0), nightKeys.get(nightKeys.size() - 1)));
            ov.put("source", "batterystats");
            out.overnight = ov;
            out.overnightKeys.addAll(nightKeys);
        }
        out.daytime = computeDaytime(summaries, out.overnightKeys);
        return out;
    }

    private static JSONObject computeDaytime(List<HourSummary> summaries, Set<String> overnightKeys) throws JSONException {
        double hours = 0.0;
        double drainMah = 0.0;
        double scrOnM = 0.0;
        double scrOffS = 0.0;
        double offAwkS = 0.0;
        double activeMah = 0.0;
        double standbyMah = 0.0;
        String firstKey = null;
        String lastKey = null;

        for (HourSummary s : summaries) {
            if (overnightKeys.contains(s.key) || s.drainMah < 0.0) {
                continue;
            }
            if (firstKey == null) firstKey = s.key;
            lastKey = s.key;
            hours += s.dtH;
            double posDrain = Math.max(0.0, s.drainMah);
            drainMah += posDrain;
            scrOnM += s.scrOnM;
            scrOffS += s.scrOffS;
            offAwkS += s.offAwkS;
            if (s.scrOnM >= 5.0) {
                activeMah += posDrain;
            } else {
                standbyMah += posDrain;
            }
        }

        if (hours < 0.25 || firstKey == null) {
            return null;
        }

        JSONObject day = new JSONObject();
        day.put("hours", round2(hours));
        day.put("drain_mah", Math.round(drainMah));
        day.put("avg_ma", hours > 0.1 ? round1(drainMah / hours) : 0.0);
        day.put("screen_on_m", round1(scrOnM));
        day.put("screen_off_h", Math.max(0.0, round2(hours - scrOnM / 60.0)));
        day.put("screen_off_awk_pct", scrOffS > 0.0 ? round1(100.0 * offAwkS / scrOffS) : 0.0);
        day.put("active_mah", Math.round(activeMah));
        day.put("standby_mah", Math.round(standbyMah));
        day.put("window", formatWindow(firstKey, lastKey));
        return day;
    }

    private static String displayHour(String hrKey) {
        if (hrKey != null && hrKey.length() == 13 && hrKey.charAt(4) == '-') {
            return hrKey.substring(5);
        }
        return hrKey;
    }

    private static String extractHH(String hrKey) {
        if (hrKey == null) return "00";
        int sp = hrKey.lastIndexOf(' ');
        if (sp >= 0 && sp + 1 < hrKey.length()) {
            return hrKey.substring(sp + 1);
        }
        return hrKey;
    }

    private static String formatWindow(String firstKey, String lastKey) {
        return extractHH(firstKey) + ":00\u2013" + extractHH(lastKey) + ":59";
    }

    private static boolean isNightHour(String hr, boolean includeMidnight) {
        if (includeMidnight && hr.endsWith(" 00")) return true;
        return hr.endsWith(" 01") || hr.endsWith(" 02") || hr.endsWith(" 03")
                || hr.endsWith(" 04") || hr.endsWith(" 05") || hr.endsWith(" 06");
    }

    /** Fills {@code outApps} with the top 15 and returns every app, both sorted by power. */
    private static List<JSONObject> parseTopApps(
            Context context,
            String t,
            Map<Integer, String> uidMap,
            Map<String, String> labelCache,
            boolean silentReboot,
            double gcpuDurH,
            double tobH,
            double discharge,
            double scrOffH,
            double offDischarge,
            JSONArray outApps,
            JSONArray outOffApps,
            JSONArray outMcastHolders,
            JSONArray outBleHolders,
            Map<String, String> blockPkgMap,
            JSONObject sfSummary,
            boolean[] hasOffSplitOut
    ) throws JSONException {
        Map<String, Double> estMap = new HashMap<>();
        Map<String, String> estComps = new HashMap<>();
        Map<String, String> estOffComps = new HashMap<>();
        boolean hasOffSplit = false;

        int estIdx = t.indexOf("Estimated power use (mAh):");
        String powerUse = powerUseSection(t);
        if (!powerUse.isEmpty()) {
            String curUid = null;
            for (String line : powerUse.split("\\r?\\n")) {
                Matcher m = UID_EST_LINE.matcher(line);
                if (m.find()) {
                    curUid = m.group(1);
                    estMap.put(curUid, safeDouble(m.group(2)));
                    estComps.put(curUid, inlineComponents(m.group(3)));
                } else if (curUid != null && line.startsWith("      ")) {
                    String trimmed = line.trim();
                    if (!trimmed.startsWith("(") && estComps.get(curUid).isEmpty()) {
                        estComps.put(curUid, trimmed);
                    } else if (trimmed.startsWith("(on battery, screen off/doze)")) {
                        estOffComps.put(curUid, trimmed.substring("(on battery, screen off/doze)".length()).trim());
                        hasOffSplit = true;
                    }
                }
            }
        }

        int detailIdx = t.indexOf("All partial wake locks:");
        if (detailIdx == -1) {
            detailIdx = t.indexOf("All wakeup reasons:");
        }
        if (detailIdx == -1 && estIdx != -1) {
            detailIdx = estIdx;
        }
        String detail = detailIdx != -1 ? t.substring(detailIdx) : "";
        String[] blocks = UID_BLOCK_SPLIT.split(detail);

        int sfUids = 0;
        double sfEst = 0, sfUser = 0, sfSys = 0;
        List<JSONObject> apps = new ArrayList<>();
        List<JSONObject> offApps = new ArrayList<>();
        List<JSONObject> mcastList = new ArrayList<>();
        List<JSONObject> bleList = new ArrayList<>();

        for (String blk : blocks) {
            Matcher mh = UID_BLOCK_HEAD.matcher(blk);
            if (!mh.find()) continue;
            String uid = mh.group(1);

            int[] au = parseUidAppIdAndUser(uid);
            int appId = au[0];
            int user = au[1];
            boolean isSf = user >= 150;

            String firstProc = null;
            double procS = 0;
            Matcher mp = PROC_PAT.matcher(blk);
            while (mp.find()) {
                String pname = mp.group(1);
                if (firstProc == null) firstProc = pname;
                if ("*wakelock*".equals(pname)) continue;
                Matcher mu = PROC_CPU_PAT.matcher(mp.group(2));
                if (mu.find()) {
                    procS += (parseDurMs(mu.group(1)) + parseDurMs(mu.group(2))) / 1000.0;
                }
            }

            String firstApk = null;
            Matcher ma = APK_PAT.matcher(blk);
            if (ma.find()) {
                firstApk = ma.group(1);
            }

            String pkg = firstApk != null ? firstApk : (uidMap.containsKey(appId) ? uidMap.get(appId) : (firstProc != null ? firstProc : uid));
            if (pkg != null && !pkg.isEmpty()) {
                blockPkgMap.put(uid, pkg);
            }
            String label = resolveLabel(context, uid, pkg, labelCache);
            String dispName = label + (isSf ? " [SF]" : "");

            // Wi-Fi Multicast lock holder (captured even if EPU is 0)
            Matcher mmc = MCAST_UID_PAT.matcher(blk);
            if (mmc.find()) {
                int mcCount = safeInt(mmc.group(1));
                long mcMs = parseDurMs(mmc.group(2));
                if (mcMs >= 1000L) {
                    JSONObject mo = new JSONObject();
                    mo.put("uid", uid);
                    mo.put("pkg", pkg != null ? pkg : "");
                    mo.put("name", dispName);
                    mo.put("sf", isSf);
                    mo.put("count", mcCount);
                    mo.put("min", round1(mcMs / 60000.0));
                    mo.put("h", round2(mcMs / 3600000.0));
                    mcastList.add(mo);
                }
            }

            // Bluetooth LE scan holder (captured even if EPU is 0)
            Matcher mbtAct = BT_SCAN_ACTUAL_PAT.matcher(blk);
            Matcher mbtBlm = BT_SCAN_BLAMED_PAT.matcher(blk);
            Matcher mbtBg = BT_SCAN_BG_PAT.matcher(blk);
            long btActMs = 0L;
            int btCnt = 0;
            boolean btRunning = false;
            if (mbtAct.find()) {
                btActMs = parseDurMs(mbtAct.group(1));
                btCnt = safeInt(mbtAct.group(2));
                btRunning = mbtAct.group(3).contains("currently running");
            } else if (mbtBlm.find()) {
                btActMs = parseDurMs(mbtBlm.group(1));
                btCnt = safeInt(mbtBlm.group(2));
                btRunning = mbtBlm.group(3).contains("currently running");
            }
            long btBgMs = 0L;
            if (mbtBg.find()) {
                btBgMs = parseDurMs(mbtBg.group(1));
                if (btCnt == 0) btCnt = safeInt(mbtBg.group(2));
                if (mbtBg.group(3).contains("currently running")) btRunning = true;
            }
            if (btActMs >= 60000L || btBgMs >= 60000L) {
                int btRes = 0, btBgRes = 0;
                Matcher mbtRes = BT_SCAN_RES_PAT.matcher(blk);
                if (mbtRes.find()) {
                    btRes = safeInt(mbtRes.group(1));
                    btBgRes = safeInt(mbtRes.group(2));
                }
                JSONObject bo = new JSONObject();
                bo.put("uid", uid);
                bo.put("pkg", pkg != null ? pkg : "");
                bo.put("name", dispName);
                bo.put("sf", isSf);
                bo.put("min", round1(Math.max(btActMs, btBgMs) / 60000.0));
                bo.put("bg_min", round1(btBgMs / 60000.0));
                bo.put("count", btCnt);
                bo.put("results", btRes);
                bo.put("bg_results", btBgRes);
                bo.put("running", btRunning);
                bleList.add(bo);
            }

            if (!estMap.containsKey(uid)) continue;

            double totS = 0;
            Matcher mc = TOT_CPU_PAT.matcher(blk);
            if (mc.find()) {
                totS = (parseDurMs(mc.group(1)) + parseDurMs(mc.group(2))) / 1000.0;
            }

            double netBytes = 0;
            Matcher mn = NET_PAT.matcher(blk);
            while (mn.find()) {
                netBytes += safeDouble(mn.group(2)) * unitMult(mn.group(3))
                        + safeDouble(mn.group(4)) * unitMult(mn.group(5));
            }

            String comp = estComps.get(uid);
            double raw = estMap.get(uid);
            double cCpu = compVal(comp, "cpu");
            double adjCpu;
            if (silentReboot && totS > 0 && procS > 0 && totS > procS * 1.4) {
                adjCpu = cCpu * (procS / totS);
            } else if (silentReboot && totS > 0 && procS == 0 && user == 0) {
                adjCpu = gcpuDurH > tobH * 5 ? cCpu * 0.1 : cCpu * 0.5;
            } else {
                adjCpu = cCpu;
            }
            double adj = Math.max(0.0, (raw - cCpu) + adjCpu);
            double cpuScale = cCpu > 0.0 ? (adjCpu / cCpu) : 1.0;

            if (isSf) {
                sfUids++;
                sfEst += adj;
                if (pkg != null && !pkg.startsWith("com.android.") && !pkg.startsWith("com.samsung.") && !pkg.startsWith("com.sec.") && !pkg.startsWith("com.google.android.gms")) {
                    sfUser += adj;
                } else {
                    sfSys += adj;
                }
            }

            JSONObject obj = new JSONObject();
            obj.put("uid", uid);
            obj.put("pkg", pkg != null ? pkg : "");
            obj.put("name", dispName);
            obj.put("sf", isSf);
            obj.put("mah", round1(adj));
            obj.put("pct", discharge > 0 ? round1((adj / discharge) * 100.0) : 0.0);
            obj.put("mah_per_hr", tobH > 0.1 ? round1(adj / tobH) : 0.0);
            obj.put("cpu_mah", round1(adjCpu));
            obj.put("scr_mah", round1(compVal(comp, "screen")));
            obj.put("mob_mah", round1(compVal(comp, "mobile_radio")));
            obj.put("bt_mah", round1(compVal(comp, "bluetooth")));
            obj.put("wl_mah", round1(compVal(comp, "wakelock")));
            obj.put("av_mah", round1(compVal(comp, "audio") + compVal(comp, "video") + compVal(comp, "camera")));
            obj.put("net_mb", round1(netBytes / 1e6));

            String offComp = estOffComps.get(uid);
            if (offComp != null && !offComp.isEmpty()) {
                Map<String, Double> oc = parseTopLevelComponents(offComp);
                double offRawCpu = getOrZero(oc, "cpu");
                double offAdjCpu = offRawCpu * cpuScale;
                double offMob = getOrZero(oc, "mobile_radio");
                double offWifi = getOrZero(oc, "wifi");
                double offBt = getOrZero(oc, "bluetooth");
                double offWl = getOrZero(oc, "wakelock");
                double offSens = getOrZero(oc, "sensors");
                double offAv = getOrZero(oc, "audio") + getOrZero(oc, "video") + getOrZero(oc, "camera");
                double offSum = 0.0;
                for (Map.Entry<String, Double> ce : oc.entrySet()) {
                    offSum += "cpu".equals(ce.getKey()) ? offAdjCpu : ce.getValue();
                }
                offSum = Math.max(0.0, offSum);

                obj.put("off_mah", round1(offSum));
                obj.put("off_cpu_mah", round1(offAdjCpu));
                obj.put("off_mob_mah", round1(offMob));
                obj.put("off_wifi_mah", round1(offWifi));
                obj.put("off_bt_mah", round1(offBt));
                obj.put("off_wl_mah", round1(offWl));

                if (offSum >= 0.5) {
                    JSONObject oo = new JSONObject();
                    oo.put("uid", uid);
                    oo.put("pkg", pkg != null ? pkg : "");
                    oo.put("name", dispName);
                    oo.put("sf", isSf);
                    oo.put("mah", round1(offSum));
                    oo.put("pct", offDischarge > 0 ? round1((offSum / offDischarge) * 100.0) : 0.0);
                    oo.put("mah_per_hr", scrOffH > 0.1 ? round1(offSum / scrOffH) : 0.0);
                    oo.put("cpu_mah", round1(offAdjCpu));
                    oo.put("mob_mah", round1(offMob));
                    oo.put("wifi_mah", round1(offWifi));
                    oo.put("bt_mah", round1(offBt));
                    oo.put("wl_mah", round1(offWl));
                    oo.put("sens_mah", round1(offSens));
                    oo.put("av_mah", round1(offAv));
                    offApps.add(oo);
                }
            }
            apps.add(obj);
        }

        Collections.sort(apps, (a, b) -> Double.compare(b.optDouble("mah", 0), a.optDouble("mah", 0)));
        for (int i = 0; i < Math.min(15, apps.size()); i++) {
            outApps.put(apps.get(i));
        }

        Collections.sort(offApps, (a, b) -> Double.compare(b.optDouble("mah", 0), a.optDouble("mah", 0)));
        for (int i = 0; i < Math.min(12, offApps.size()); i++) {
            outOffApps.put(offApps.get(i));
        }

        Collections.sort(mcastList, (a, b) -> Double.compare(b.optDouble("min", 0), a.optDouble("min", 0)));
        for (int i = 0; i < Math.min(8, mcastList.size()); i++) {
            outMcastHolders.put(mcastList.get(i));
        }

        Collections.sort(bleList, (a, b) -> {
            int cmp = Double.compare(b.optDouble("bg_min", 0), a.optDouble("bg_min", 0));
            return cmp != 0 ? cmp : Double.compare(b.optDouble("min", 0), a.optDouble("min", 0));
        });
        for (int i = 0; i < Math.min(8, bleList.size()); i++) {
            outBleHolders.put(bleList.get(i));
        }

        sfSummary.put("uids", sfUids);
        sfSummary.put("est_mah", round1(sfEst));
        sfSummary.put("user_mah", round1(sfUser));
        sfSummary.put("sys_mah", round1(sfSys));
        if (hasOffSplitOut != null && hasOffSplitOut.length > 0) {
            hasOffSplitOut[0] = hasOffSplit;
        }
        return apps;
    }

    private static JSONArray buildTopWakeupAp(
            Context context,
            Map<String, Integer> wakeupApTotal,
            Map<String, Integer> wakeupApOff,
            Map<Integer, String> uidMap,
            Map<String, String> blockPkgMap,
            Map<String, String> labelCache,
            double scrOffH
    ) throws JSONException {
        List<JSONObject> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : wakeupApTotal.entrySet()) {
            String uid = e.getKey();
            int tot = e.getValue();
            Integer offObj = wakeupApOff.get(uid);
            int off = offObj != null ? offObj : 0;
            int[] au = parseUidAppIdAndUser(uid);
            boolean isSf = au[1] >= 150;
            String pkg = blockPkgMap.containsKey(uid)
                    ? blockPkgMap.get(uid)
                    : (uidMap.containsKey(au[0]) ? uidMap.get(au[0]) : uid);
            String label = resolveLabel(context, uid, pkg, labelCache);
            JSONObject o = new JSONObject();
            o.put("uid", uid);
            o.put("pkg", pkg != null ? pkg : "");
            o.put("name", label + (isSf ? " [SF]" : ""));
            o.put("sf", isSf);
            o.put("off", off);
            o.put("total", tot);
            o.put("off_per_hr", scrOffH > 0.1 ? round1(off / scrOffH) : 0.0);
            list.add(o);
        }
        Collections.sort(list, (a, b) -> {
            int cmp = Integer.compare(b.optInt("off", 0), a.optInt("off", 0));
            return cmp != 0 ? cmp : Integer.compare(b.optInt("total", 0), a.optInt("total", 0));
        });
        JSONArray out = new JSONArray();
        for (int i = 0; i < Math.min(10, list.size()); i++) {
            out.put(list.get(i));
        }
        return out;
    }

    private static Map<String, Double> parseTopLevelComponents(String compLine) {
        Map<String, Double> map = new HashMap<>();
        if (compLine == null || compLine.isEmpty()) return map;
        Matcher m = TOP_COMP_PAT.matcher(compLine);
        while (m.find()) {
            String key = m.group(1);
            double val = safeDouble(m.group(2));
            if (val > 0.0) {
                map.put(key, val);
            }
        }
        return map;
    }

    private static double getOrZero(Map<String, Double> m, String k) {
        Double v = m.get(k);
        return v != null ? v : 0.0;
    }

    private static JSONArray parseTopWakelocks(Context context, String t, Map<Integer, String> uidMap, Map<String, String> labelCache) throws JSONException {
        JSONArray arr = new JSONArray();
        int idx = t.indexOf("All partial wake locks:");
        if (idx == -1) return arr;
        int end = t.indexOf("\n\n", idx);
        if (end == -1) end = Math.min(t.length(), idx + 4000);
        String[] lines = t.substring(idx, end).split("\\r?\\n");
        for (int i = 1; i < lines.length && arr.length() < 6; i++) {
            Matcher m = WL_LINE.matcher(lines[i]);
            if (m.find()) {
                String u = m.group(1);
                int[] au = parseUidAppIdAndUser(u);
                String pkg = uidMap.containsKey(au[0]) ? uidMap.get(au[0]) : u;
                String app = resolveLabel(context, u, pkg, labelCache) + (au[1] >= 150 ? " [SF]" : "");
                String tag = redactTag(m.group(2).trim());
                if (tag.length() > 52) tag = tag.substring(0, 52);
                JSONObject o = new JSONObject();
                o.put("app", app);
                o.put("tag", tag);
                o.put("min", round1(parseDurMs(m.group(3)) / 60000.0));
                o.put("count", safeInt(m.group(4)));
                arr.put(o);
            }
        }
        return arr;
    }

    private static JSONArray parseTopWakeups(String t) throws JSONException {
        JSONArray arr = new JSONArray();
        int idx = t.indexOf("All wakeup reasons:");
        if (idx == -1) return arr;
        int end = t.indexOf("\n\n", idx);
        if (end == -1) end = Math.min(t.length(), idx + 4000);
        String[] lines = t.substring(idx, end).split("\\r?\\n");
        for (int i = 1; i < lines.length && arr.length() < 6; i++) {
            Matcher m = WAKE_LINE.matcher(lines[i]);
            if (m.find()) {
                String reason = m.group(1).trim().replace("Abort: Last active Wakeup Source: ", "Abort: ");
                if (reason.length() > 58) reason = reason.substring(0, 58);
                JSONObject o = new JSONObject();
                o.put("reason", reason);
                o.put("min", round1(parseDurMs(m.group(2)) / 60000.0));
                o.put("count", safeInt(m.group(3)));
                arr.put(o);
            }
        }
        return arr;
    }

    public static String redactTag(String tag) {
        if (tag == null) return "";
        String out = EMAIL_PAT.matcher(tag).replaceAll("<email>");
        out = HOST_PAT.matcher(out).replaceAll("<host>");
        return out;
    }

    public static String normalizeNumber(String s) {
        if (s == null) return "";
        String trimmed = s.trim();
        if (trimmed.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= '\u0660' && c <= '\u0669') {
                sb.append((char) ('0' + (c - '\u0660')));
            } else if (c >= '\u06F0' && c <= '\u06F9') {
                sb.append((char) ('0' + (c - '\u06F0')));
            } else {
                sb.append(c);
            }
        }
        while (sb.length() > 0) {
            char last = sb.charAt(sb.length() - 1);
            if (last == ',' || last == '.') {
                sb.setLength(sb.length() - 1);
            } else {
                break;
            }
        }
        String res = sb.toString();
        int lastComma = res.lastIndexOf(',');
        int lastDot = res.lastIndexOf('.');
        if (lastComma >= 0 && lastDot >= 0) {
            if (lastComma > lastDot) {
                res = res.replace(".", "").replace(',', '.');
            } else {
                res = res.replace(",", "");
            }
        } else if (lastComma >= 0) {
            int firstComma = res.indexOf(',');
            if (firstComma == lastComma) {
                res = res.replace(',', '.');
            } else {
                res = res.replace(",", "");
            }
        }
        return res;
    }

    public static long parseDurMs(String s) {
        if (s == null || s.isEmpty()) return 0;
        long total = 0;
        Matcher m = DUR_PART.matcher(s);
        while (m.find()) {
            long v = Long.parseLong(normalizeNumber(m.group(1)));
            switch (m.group(2)) {
                case "d": total += v * 86400000L; break;
                case "h": total += v * 3600000L; break;
                case "m": total += v * 60000L; break;
                case "s": total += v * 1000L; break;
                case "ms": total += v; break;
            }
        }
        return total;
    }

    private static String powerUseSection(String t) {
        int start = t.indexOf("Estimated power use (mAh):");
        if (start == -1) return "";
        int end = t.indexOf("\n\n", start);
        return t.substring(start, end == -1 ? t.length() : end);
    }

    /** Android 14 and older put an app's components on its own line, in brackets. */
    private static String inlineComponents(String rest) {
        int smeared = rest.indexOf("Including smearing");
        if (smeared != -1) rest = rest.substring(0, smeared);
        int open = rest.indexOf("( ");
        if (open == -1) return "";
        return rest.substring(open + 2).trim()
                .replaceAll("\\bradio=", "mobile_radio=")
                .replaceAll("\\bwake=", "wakelock=")
                .replaceAll("\\bbt=", "bluetooth=");
    }

    private static double compVal(String comp, String key) {
        if (comp == null || comp.isEmpty()) return 0;
        Matcher m = Pattern.compile("\\b" + key + "=(" + NUM_CHARS + ")").matcher(comp);
        return m.find() ? safeDouble(m.group(1)) : 0;
    }

    private static double unitMult(String u) {
        switch (u) {
            case "KB": return 1024.0;
            case "MB": return 1024.0 * 1024.0;
            case "GB": return 1024.0 * 1024.0 * 1024.0;
            default: return 1.0;
        }
    }

    private static String group1(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1).trim() : null;
    }

    private static double groupNum(String text, String regex) {
        String v = group1(text, regex);
        if (v == null) return 0.0;
        Matcher m = Pattern.compile("(" + NUM_CHARS + ")").matcher(v);
        return m.find() ? safeDouble(m.group(1)) : 0.0;
    }

    private static double safeDouble(String s) {
        try {
            String norm = normalizeNumber(s);
            return norm.isEmpty() ? 0.0 : Double.parseDouble(norm);
        } catch (Exception e) {
            return 0.0;
        }
    }

    private static int safeInt(String s) {
        try {
            String norm = normalizeNumber(s);
            return norm.isEmpty() ? 0 : Integer.parseInt(norm);
        } catch (Exception e) {
            return 0;
        }
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}

package io.github.batterypulse.storage;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

import io.github.batterypulse.parser.BatteryStatsParser;

/**
 * Keeps one automatic snapshot per charge cycle. Battery stats are running totals since the last
 * charge, so a newer capture has everything in the older one, except hours that Android has since
 * dropped from its battery history. Those are carried over.
 */
final class AutoSnapshots {

    private static final long HOUR_MS = 3_600_000L;
    private static final String KEY = "auto";

    private AutoSnapshots() {
    }

    static void mark(JSONObject snapshot) throws JSONException {
        snapshot.put(KEY, true);
    }

    static boolean isAuto(JSONObject snapshot) {
        return snapshot.optBoolean(KEY);
    }

    static boolean sameCycle(JSONObject a, JSONObject b) {
        String start = a.optString("start_clock");
        return !start.isEmpty()
                && start.equals(b.optString("start_clock"))
                && a.optString("device").equals(b.optString("device"))
                // Right after a charge, a Samsung-only capture holds the night before it.
                && a.optBoolean("is_sdhms_only") == b.optBoolean("is_sdhms_only");
    }

    static void carryOver(JSONObject newer, JSONObject older) throws JSONException {
        JSONArray hourly = array(newer, "hourly");
        Object first = hourly.opt(0);
        JSONArray merged = mergeHourly(hourly, array(older, "hourly"));
        // Compares the object itself: a fuller copy may have taken the first hour's place.
        boolean hoursWereDropped = merged.opt(0) != first;
        newer.put("hourly", merged);
        newer.put("silent_reboot", newer.optBoolean("silent_reboot") || older.optBoolean("silent_reboot"));
        carryOverNight(newer, older);
        // The report works this out from the hours when it's missing.
        if (hoursWereDropped) newer.put("daytime", JSONObject.NULL);

        JSONObject oldUsage = older.optJSONObject("usage");
        if (oldUsage == null) return;
        JSONObject usage = newer.optJSONObject("usage");
        if (usage == null) {
            newer.put("usage", oldUsage);
            return;
        }
        usage.put("hours", mergeUsageHours(array(usage, "hours"), array(oldUsage, "hours")));
        JSONObject oldNames = oldUsage.optJSONObject("apps");
        if (oldNames == null) return;
        JSONObject names = usage.optJSONObject("apps");
        if (names == null) {
            usage.put("apps", oldNames);
            return;
        }
        for (Iterator<String> it = oldNames.keys(); it.hasNext(); ) {
            String uid = it.next();
            if (!names.has(uid)) names.put(uid, oldNames.get(uid));
        }
    }

    /** The night comes from the battery history too, so it shrinks or goes missing as hours drop. */
    private static void carryOverNight(JSONObject newer, JSONObject older) throws JSONException {
        JSONObject oldNight = older.optJSONObject("overnight");
        if (oldNight == null) return;
        JSONObject night = newer.optJSONObject("overnight");
        if (night != null && night.optDouble("hours", 0) >= oldNight.optDouble("hours", 0)) return;
        newer.put("overnight", oldNight);
        newer.put("session_type", BatteryStatsParser.sessionType(oldNight, newer.optBoolean("is_sdhms_only"),
                newer.optDouble("on_battery_h", 0), newer.optDouble("screen_on_m", 0)));
        newer.put("daytime", JSONObject.NULL);
    }

    /** Adds the old hours before the first new one. That one may be cut short, so the fuller wins. */
    private static JSONArray mergeUsageHours(JSONArray newer, JSONArray older) throws JSONException {
        long first = Long.MAX_VALUE;
        for (int i = 0; i < newer.length(); i++) {
            first = Math.min(first, newer.getJSONObject(i).optLong("t"));
        }
        JSONArray out = new JSONArray();
        for (int i = 0; i < older.length(); i++) {
            JSONObject o = older.getJSONObject(i);
            long t = o.optLong("t");
            if (t <= first - HOUR_MS) {
                out.put(o);
            } else if (t == first) {
                int at = indexOfHour(newer, t, o.optBoolean("total_only"));
                if (at < 0) {
                    out.put(o);
                } else if (minutes(o) > minutes(newer.getJSONObject(at))) {
                    newer.put(at, o);
                }
            }
        }
        return append(out, newer);
    }

    private static int indexOfHour(JSONArray hours, long t, boolean totalOnly) throws JSONException {
        for (int i = 0; i < hours.length(); i++) {
            JSONObject h = hours.getJSONObject(i);
            if (h.optLong("t") == t && h.optBoolean("total_only") == totalOnly) return i;
        }
        return -1;
    }

    private static int minutes(JSONObject hour) {
        return hour.optInt("on_battery_m") + hour.optInt("plugged_m");
    }

    private static JSONArray mergeHourly(JSONArray newer, JSONArray older) throws JSONException {
        if (newer.length() == 0) return older;
        Set<String> covered = new HashSet<>();
        for (int i = 0; i < newer.length(); i++) covered.add(newer.getJSONObject(i).optString("hour"));
        JSONObject first = newer.getJSONObject(0);
        JSONArray out = new JSONArray();
        for (int i = 0; i < older.length(); i++) {
            JSONObject o = older.getJSONObject(i);
            if (covered.contains(o.optString("hour"))) {
                if (first.optString("hour").equals(o.optString("hour")) && isFuller(o, first)) newer.put(0, o);
                break;
            }
            out.put(o);
        }
        return append(out, newer);
    }

    private static boolean isFuller(JSONObject a, JSONObject b) {
        // Snapshots from 1.3.0 and older don't say how much of the hour they cover.
        String key = a.has("covered_m") && b.has("covered_m") ? "covered_m" : "drain_mah";
        return a.optDouble(key, 0) > b.optDouble(key, 0);
    }

    private static JSONArray append(JSONArray out, JSONArray more) throws JSONException {
        for (int i = 0; i < more.length(); i++) out.put(more.get(i));
        return out;
    }

    private static JSONArray array(JSONObject o, String key) {
        JSONArray arr = o.optJSONArray(key);
        return arr != null ? arr : new JSONArray();
    }
}

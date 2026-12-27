package io.github.batterypulse.storage;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;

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
        newer.put("hourly", mergeHourly(array(newer, "hourly"), array(older, "hourly")));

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
        String first = newer.getJSONObject(0).optString("hour");
        JSONArray out = new JSONArray();
        for (int i = 0; i < older.length(); i++) {
            JSONObject o = older.getJSONObject(i);
            if (first.equals(o.optString("hour"))) {
                if (o.optDouble("drain_mah", 0) > newer.getJSONObject(0).optDouble("drain_mah", 0)) {
                    newer.put(0, o);
                }
                break;
            }
            out.put(o);
        }
        return append(out, newer);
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

package io.github.batterypulse.parser;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns battery history events into per-hour battery use, split into mobile data and everything
 * else, with an estimated share for each app.
 *
 * <p>Hourly totals are measured from the battery's charge counter. Android only reports app power
 * as a total for the whole charge cycle, so each app's total is spread over the hours in
 * proportion to the charge that drained while that app was active. An hour's apps never add up to
 * more than the hour actually used; whatever is left over stays unassigned.
 */
class UsageTimeline {

    /** An app's modeled power for the whole charge cycle. */
    static final class AppPower {
        final String uid;
        final double mah;
        final double mobMah;

        AppPower(String uid, double mah, double mobMah) {
            this.uid = uid;
            this.mah = Math.max(0.0, mah);
            this.mobMah = Math.max(0.0, Math.min(mobMah, this.mah));
        }
    }

    private static final long HOUR_MS = 3_600_000L;
    private static final long MAX_GAP_MS = 24 * HOUR_MS;
    private static final long MIN_HOUR_MS = 60_000L;
    private static final double MIN_APP_MAH = 0.05;
    private static final int MAX_APPS_PER_HOUR = 15;
    private static final int MAX_MOBILE_APPS_PER_HOUR = 8;

    private static final Pattern UID_EVENT = Pattern.compile(
            "(?:^|\\s)([+-]?)(top|job|sync|longwake|wake_lock)=(u\\d+[as]\\d+|\\d+):(\"[^\"]*\")?");

    private static final class Hour {
        double usedMah;
        long onBatteryMs, pluggedMs, screenOnMs, radioMs;
        int levelStart = -1, levelEnd = -1;
        /** Charge drained while each uid was active, and while it was active with the modem on. */
        final Map<String, Double> activeMah = new HashMap<>();
        final Map<String, Double> radioActiveMah = new HashMap<>();

        /** Adds the totals of a later part of the same hour. */
        Hour plus(Hour later) {
            usedMah += later.usedMah;
            onBatteryMs += later.onBatteryMs;
            pluggedMs += later.pluggedMs;
            screenOnMs += later.screenOnMs;
            levelEnd = later.levelEnd;
            return this;
        }
    }

    /** A stretch of time on battery, within one hour, during which nothing changed. */
    private static final class Slice {
        final Hour hour;
        final long ms;
        final boolean radio;
        final Set<String> uids;

        Slice(Hour hour, long ms, boolean radio, Set<String> uids) {
            this.hour = hour;
            this.ms = ms;
            this.radio = radio;
            this.uids = uids;
        }
    }

    private final double mahPerPct;
    private final TreeMap<Long, Hour> hours = new TreeMap<>();
    /** Use from before the current charge cycle. The app totals don't cover it. */
    private final TreeMap<Long, Hour> earlierHours = new TreeMap<>();
    /** Slices waiting for the next charge reading, which says how much they drained. */
    private final List<Slice> pending = new ArrayList<>();
    /** Running jobs, syncs and long wakelocks, mapped to the uid that owns them. */
    private final Map<String, String> background = new HashMap<>();

    private long lastMs = -1L;
    private int lastPct = -1;
    private int refCharge = -1;
    private boolean plugged, plugKnown, screenOn, radio;
    private long cachedHourStart = -HOUR_MS;
    private String topUid, wakelockUid;

    UsageTimeline(double mahPerPct) {
        this.mahPerPct = mahPerPct;
    }

    /** Stats were reset, which starts a new charge cycle. Newer Android keeps the old history. */
    void onReset() {
        onBreak();
        onNewCycle();
    }

    /** The charge cycle that the app totals cover starts here. */
    void onNewCycle() {
        for (Map.Entry<Long, Hour> e : hours.entrySet()) {
            earlierHours.merge(e.getKey(), e.getValue(), Hour::plus);
        }
        hours.clear();
    }

    /** The clock was changed by this much, with no time actually passing. */
    void onClockChange(long deltaMs) {
        if (lastMs >= 0) lastMs += deltaMs;
    }

    /** The phone restarted. The next line restates everything. */
    void onBreak() {
        skipGap();
        background.clear();
        plugged = false;
        plugKnown = false;
        screenOn = false;
        radio = false;
        topUid = null;
        wakelockUid = null;
    }

    /** An unknown amount of time passes before the next line. The drain across it still counts. */
    void onUnknownGap() {
        lastMs = -1L;
    }

    /** Drops the time and drain since the last line, which can't be placed. */
    private void skipGap() {
        pending.clear();
        lastMs = -1L;
        lastPct = -1;
        refCharge = -1;
    }

    /**
     * @param chargeMah charge counter reading on this line, or -1 when the line has none
     */
    void onEvent(long ms, int pct, int chargeMah, String line) {
        if (lastMs >= 0 && ms - lastMs > MAX_GAP_MS) {
            skipGap();
        }
        // The clock can step back slightly. Only time is lost then, not what was running.
        if (lastMs >= 0) {
            addSlices(lastMs, ms);
        }

        if (chargeMah >= 0) {
            // A large rise means the phone charged or the counter was recalibrated.
            if (refCharge < 0 || plugged || chargeMah - refCharge > mahPerPct) {
                settle(0.0);
                refCharge = chargeMah;
            } else if (chargeMah < refCharge && !pending.isEmpty()) {
                // With no time recorded yet, the drop waits for the next reading instead.
                settle(refCharge - chargeMah);
                refCharge = chargeMah;
            }
        } else if (refCharge < 0 && lastPct > pct && !plugged) {
            // Devices without a charge counter still report whole percent steps.
            settle((lastPct - pct) * mahPerPct);
        }

        Hour h = hourAt(ms);
        if (h.levelStart < 0) {
            h.levelStart = pct;
        }
        h.levelEnd = pct;

        applyState(line);
        lastMs = ms;
        lastPct = pct;
    }

    private void addSlices(long from, long to) {
        Set<String> uids = new HashSet<>(background.values());
        if (topUid != null && screenOn) uids.add(topUid);
        if (wakelockUid != null) uids.add(wakelockUid);

        long at = from;
        while (at < to) {
            Hour h = hourAt(at);
            if (h.levelStart < 0) {
                h.levelStart = lastPct;
                h.levelEnd = lastPct;
            }
            long end = Math.min(to, hourStart(at) + HOUR_MS);
            long ms = end - at;
            if (screenOn) h.screenOnMs += ms;
            if (plugged) {
                h.pluggedMs += ms;
            } else {
                h.onBatteryMs += ms;
                if (radio) h.radioMs += ms;
                pending.add(new Slice(h, ms, radio, uids));
            }
            at = end;
        }
    }

    private void settle(double drainMah) {
        long total = 0;
        for (Slice s : pending) total += s.ms;
        if (drainMah > 0 && total > 0) {
            for (Slice s : pending) {
                double mah = drainMah * s.ms / total;
                s.hour.usedMah += mah;
                for (String uid : s.uids) {
                    s.hour.activeMah.merge(uid, mah, Double::sum);
                    if (s.radio) s.hour.radioActiveMah.merge(uid, mah, Double::sum);
                }
            }
        }
        pending.clear();
    }

    private void applyState(String line) {
        Matcher m = UID_EVENT.matcher(line);
        while (m.find()) {
            boolean start = "+".equals(m.group(1));
            String uid = m.group(3);
            switch (m.group(2)) {
                case "top":
                    if (start) {
                        topUid = uid;
                    } else if (uid.equals(topUid)) {
                        topUid = null;
                    }
                    break;
                case "wake_lock":
                    // With no sign, the lock passed to another app without being released.
                    wakelockUid = "-".equals(m.group(1)) ? null : uid;
                    break;
                default:
                    String key = m.group(2) + "=" + uid + ":" + m.group(4);
                    if (start) {
                        background.put(key, uid);
                    } else {
                        background.remove(key);
                    }
            }
        }
        for (String tok : line.trim().split("\\s+")) {
            if (tok.startsWith("plug=")) {
                plugKnown = true;
                setPlugged(!"plug=none".equals(tok));
                continue;
            }
            switch (tok) {
                case "+screen": screenOn = true; break;
                case "-screen": screenOn = false; break;
                case "+mobile_radio": radio = true; break;
                case "-mobile_radio": radio = false; break;
                case "-wake_lock": wakelockUid = null; break;
                case "+plugged":
                case "-plugged":
                    plugKnown = true;
                    setPlugged(tok.charAt(0) == '+');
                    break;
                case "status=charging":
                case "status=full":
                    if (!plugKnown) setPlugged(true);
                    break;
                case "status=discharging":
                    if (!plugKnown) setPlugged(false);
                    break;
                default:
            }
        }
    }

    private void setPlugged(boolean now) {
        if (now != plugged) {
            settle(0.0);
            plugged = now;
        }
    }

    /**
     * @param apps           modeled power per app for the whole cycle
     * @param mobileTotalMah mobile radio power for the whole cycle, including the part Android
     *                       does not assign to any app
     * @param dischargeMah   charge used in the whole cycle
     */
    JSONArray build(List<AppPower> apps, double mobileTotalMah, double dischargeMah) throws JSONException {
        List<Hour> list = new ArrayList<>(hours.values());
        int n = list.size();
        double[] used = new double[n];
        double[] radioMs = new double[n];
        double usedTotal = 0.0;
        for (int i = 0; i < n; i++) {
            used[i] = list.get(i).usedMah;
            radioMs[i] = list.get(i).radioMs;
            usedTotal += used[i];
        }
        // History is a ring buffer, so it may cover only the end of a long cycle.
        double coverage = dischargeMah > 0 ? Math.min(1.0, usedTotal / dischargeMah) : 1.0;

        int k = apps.size();
        double[][] appMob = new double[k][];
        double[][] appOther = new double[k][];
        double assignedMob = 0.0;
        for (int a = 0; a < k; a++) {
            AppPower app = apps.get(a);
            double[] active = new double[n];
            double[] radioActive = new double[n];
            for (int i = 0; i < n; i++) {
                active[i] = list.get(i).activeMah.getOrDefault(app.uid, 0.0);
                radioActive[i] = list.get(i).radioActiveMah.getOrDefault(app.uid, 0.0);
            }
            appMob[a] = spread(app.mobMah * coverage, radioActive, radioMs, active, used);
            appOther[a] = spread((app.mah - app.mobMah) * coverage, active, used);
            assignedMob += app.mobMah;
        }
        double[] networkMob = spread(Math.max(0.0, mobileTotalMah - assignedMob) * coverage, radioMs, used);

        JSONArray out = new JSONArray();
        for (Map.Entry<Long, Hour> e : earlierHours.entrySet()) {
            if (isTooShort(e.getValue())) continue;
            JSONObject o = toJson(e.getKey(), e.getValue());
            o.put("total_only", true);
            out.put(o);
        }
        int i = -1;
        for (Map.Entry<Long, Hour> e : hours.entrySet()) {
            i++;
            Hour h = e.getValue();
            if (isTooShort(h)) continue;

            double modeled = networkMob[i];
            for (int a = 0; a < k; a++) modeled += appMob[a][i] + appOther[a][i];
            double fit = modeled > used[i] ? used[i] / modeled : 1.0;

            double mob = networkMob[i] * fit;
            List<JSONObject> rows = new ArrayList<>();
            for (int a = 0; a < k; a++) {
                double am = appMob[a][i] * fit;
                double total = am + appOther[a][i] * fit;
                mob += am;
                if (total < MIN_APP_MAH) continue;
                JSONObject row = new JSONObject();
                row.put("uid", apps.get(a).uid);
                row.put("mah", round2(total));
                row.put("mob_mah", round2(am));
                rows.add(row);
            }
            Collections.sort(rows, (x, y) -> Double.compare(y.optDouble("mah"), x.optDouble("mah")));

            JSONObject o = toJson(e.getKey(), h);
            o.put("mob_mah", round2(mob));
            o.put("apps", topRows(rows));
            out.put(o);
        }
        return out;
    }

    private static boolean isTooShort(Hour h) {
        return h.onBatteryMs + h.pluggedMs < MIN_HOUR_MS;
    }

    private static JSONObject toJson(long startMs, Hour h) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("t", startMs);
        o.put("used_mah", round2(h.usedMah));
        o.put("level_start", h.levelStart);
        o.put("level_end", h.levelEnd);
        o.put("on_battery_m", Math.round(h.onBatteryMs / 60000.0));
        o.put("plugged_m", Math.round(h.pluggedMs / 60000.0));
        o.put("screen_on_m", Math.round(h.screenOnMs / 60000.0));
        return o;
    }

    /** The biggest users overall, plus the biggest mobile data users that would miss the cut. */
    private static JSONArray topRows(List<JSONObject> sorted) {
        int cut = Math.min(MAX_APPS_PER_HOUR, sorted.size());
        List<JSONObject> rest = new ArrayList<>(sorted.subList(cut, sorted.size()));
        Collections.sort(rest, (x, y) -> Double.compare(y.optDouble("mob_mah"), x.optDouble("mob_mah")));
        JSONArray out = new JSONArray(sorted.subList(0, cut));
        for (JSONObject row : rest.subList(0, Math.min(MAX_MOBILE_APPS_PER_HOUR, rest.size()))) {
            if (row.optDouble("mob_mah") > 0) out.put(row);
        }
        return out;
    }

    /** Splits an amount in proportion to the first set of weights that isn't all zero. */
    private static double[] spread(double amount, double[]... weightOptions) {
        double[] out = new double[weightOptions[0].length];
        for (double[] weights : weightOptions) {
            double sum = 0.0;
            for (double w : weights) sum += w;
            if (sum <= 0) continue;
            for (int i = 0; i < out.length; i++) out[i] = amount * weights[i] / sum;
            break;
        }
        return out;
    }

    private Hour hourAt(long ms) {
        return hours.computeIfAbsent(hourStart(ms), x -> new Hour());
    }

    /** Start of the local clock hour, which isn't a whole UTC hour in every time zone. */
    private long hourStart(long ms) {
        if (ms >= cachedHourStart && ms - cachedHourStart < HOUR_MS) return cachedHourStart;
        long offset = TimeZone.getDefault().getOffset(ms);
        cachedHourStart = Math.floorDiv(ms + offset, HOUR_MS) * HOUR_MS - offset;
        return cachedHourStart;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}

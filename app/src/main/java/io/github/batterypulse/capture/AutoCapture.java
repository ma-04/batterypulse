package io.github.batterypulse.capture;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;

/**
 * Auto capture settings and scheduling; off until the user picks an interval.
 *
 * <p>An alarm decides when a capture is due and a job does the work. By default it is a non-wakeup
 * alarm, which Android holds back while the phone sleeps and delivers once the screen turns on or
 * something else wakes the phone, so BatteryPulse adds no wakeups of its own.
 */
public final class AutoCapture {

    /** Choices in minutes; 0 is off. */
    public static final int[] INTERVALS_MIN = {0, 15, 30, 60, 120, 180, 360, 720, 1440};

    static final int JOB_ID = 1;
    private static final long MINUTE_MS = 60_000L;
    private static final String KEY_INTERVAL = "interval_min";
    private static final String KEY_WAKE = "wake_phone";
    private static final String KEY_LAST_DUE = "last_due_ms";

    private AutoCapture() {
    }

    public static int intervalMin(Context context) {
        return prefs(context).getInt(KEY_INTERVAL, 0);
    }

    public static boolean mayWakePhone(Context context) {
        return prefs(context).getBoolean(KEY_WAKE, false);
    }

    /** Saves the settings and starts a new interval from now. */
    public static void configure(Context context, int intervalMin, boolean wakePhone) {
        prefs(context).edit()
                .putInt(KEY_INTERVAL, intervalMin)
                .putBoolean(KEY_WAKE, wakePhone)
                .putLong(KEY_LAST_DUE, System.currentTimeMillis())
                .apply();
        if (intervalMin <= 0) context.getSystemService(JobScheduler.class).cancel(JOB_ID);
        arm(context);
    }

    /** Sets the next alarm. Reboots, updates and force stops clear it, so this is safe to repeat. */
    public static void arm(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        PendingIntent due = PendingIntent.getBroadcast(context, 0,
                new Intent(context, AutoCaptureReceiver.class).setAction(AutoCaptureReceiver.ACTION_DUE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        int interval = intervalMin(context);
        if (interval <= 0) {
            alarms.cancel(due);
            return;
        }
        long delay = delayMs(System.currentTimeMillis(),
                prefs(context).getLong(KEY_LAST_DUE, 0), interval * MINUTE_MS);
        int type = mayWakePhone(context)
                ? AlarmManager.ELAPSED_REALTIME_WAKEUP : AlarmManager.ELAPSED_REALTIME;
        alarms.set(type, SystemClock.elapsedRealtime() + delay, due);
    }

    /** Time left of the interval, so that reopening the app doesn't keep pushing a capture back. */
    static long delayMs(long nowMs, long lastDueMs, long intervalMs) {
        long since = nowMs - lastDueMs;
        if (since < 0) return intervalMs;   // the clock was set back
        return Math.max(MINUTE_MS, intervalMs - since);
    }

    /** Sets the alarm for the next capture and hands this one to a job, which may take minutes. */
    static void onDue(Context context) {
        if (intervalMin(context) <= 0) return;
        prefs(context).edit().putLong(KEY_LAST_DUE, System.currentTimeMillis()).apply();
        arm(context);
        // Scheduling the job again would stop the one that is running.
        if (CaptureRunner.isRunning()) return;
        // No deadline: one would let the job scheduler wake the phone.
        int result = context.getSystemService(JobScheduler.class).schedule(
                new JobInfo.Builder(JOB_ID, new ComponentName(context, AutoCaptureJob.class))
                        .setMinimumLatency(0)
                        .setPersisted(true)
                        .build());
        if (result != JobScheduler.RESULT_SUCCESS) {
            CaptureRunner.failAuto(context, "Android refused to schedule the capture.");
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("auto_capture", Context.MODE_PRIVATE);
    }
}

package io.github.batterypulse.capture;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.batterypulse.BatteryPulseApp;
import io.github.batterypulse.collector.ActiveRead;
import io.github.batterypulse.collector.BatteryCollector;
import io.github.batterypulse.collector.RawCapture;
import io.github.batterypulse.parser.BatteryStatsParser;
import io.github.batterypulse.storage.SnapshotStore;
import rikka.shizuku.Shizuku;

/** Runs one capture at a time for the Capture button and the auto capture job. Main thread only. */
public final class CaptureRunner {

    public static final class Result {
        public final boolean auto;
        /** Null if the capture failed. */
        public final JSONObject snapshot;
        public final String error;

        private Result(boolean auto, JSONObject snapshot, String error) {
            this.auto = auto;
            this.snapshot = snapshot;
            this.error = error;
        }
    }

    public interface Observer {
        void onCaptureStarted();

        void onCaptureFinished(Result result);
    }

    private static final long SHIZUKU_WAIT_S = 5;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Not the app's shared IO thread, so the report can load while a capture runs.
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BatteryPulse-Capture");
        t.setDaemon(true);
        return t;
    });

    private static final class Run {
        final boolean auto;
        final Runnable done;
        /** Set once, by whichever comes first: the capture having a result, or being cancelled. */
        final AtomicBoolean settled = new AtomicBoolean();
        Future<?> task;

        Run(boolean auto, Runnable done) {
            this.auto = auto;
            this.done = done;
        }
    }

    private static Run current;
    private static volatile int savedCount = 0;
    private static Observer observer;
    private static volatile String deviceSubtitle =
            Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE;

    private CaptureRunner() {
    }

    public static boolean isRunning() {
        return current != null;
    }

    /** Goes up with every saved capture, so a screen can tell whether its report is out of date. */
    public static int savedCount() {
        return savedCount;
    }

    public static String deviceSubtitle() {
        return deviceSubtitle;
    }

    /** The screen showing now. A recreated activity takes over from the one it replaces. */
    public static void setObserver(Observer o) {
        observer = o;
    }

    public static void removeObserver(Observer o) {
        if (observer == o) observer = null;
    }

    /** Returns false, without calling {@code done}, if a capture is already running. */
    public static boolean start(Context context, boolean auto, Runnable done) {
        if (current != null) return false;
        Context appCtx = context.getApplicationContext();
        CaptureLog log = new CaptureLog(appCtx);
        log.recordInterrupted();
        log.recordStart(auto);
        Run run = new Run(auto, done);
        current = run;
        if (observer != null) observer.onCaptureStarted();
        run.task = EXECUTOR.submit(() -> {
            Result result = capture(appCtx, log, run);
            if (result != null) MAIN.post(() -> finish(run, result));
        });
        return true;
    }

    /**
     * Cancels a running auto capture, unless it is already saving its result. The reason is logged
     * as a failure; null means the user turned auto capture off.
     */
    static void stopAuto(Context context, String reason) {
        Run run = current;
        if (run == null || !run.auto || !run.settled.compareAndSet(false, true)) return;
        CaptureLog log = new CaptureLog(context);
        if (reason != null) {
            log.recordFailure(true, reason);
        } else {
            log.recordCancelled();
        }
        run.task.cancel(true);
        ActiveRead.close();
        current = null;
        if (observer != null) observer.onCaptureFinished(new Result(true, null, reason));
    }

    /** Logs an auto capture that never got to run. */
    static void failAuto(Context context, String reason) {
        CaptureLog log = new CaptureLog(context);
        log.recordInterrupted();
        log.recordFailure(true, reason);
        if (observer != null) observer.onCaptureFinished(new Result(true, null, reason));
    }

    private static void finish(Run run, Result result) {
        current = null;
        if (result.snapshot != null) savedCount++;
        if (observer != null) observer.onCaptureFinished(result);
        if (run.done != null) run.done.run();
    }

    /** Returns null if the capture was cancelled, which has then been dealt with. */
    private static Result capture(Context appCtx, CaptureLog log, Run run) {
        boolean saving = false;
        try {
            if (run.auto) awaitCollector(appCtx);
            RawCapture raw = BatteryCollector.capture(appCtx);
            ActiveRead.throwIfCancelled();
            JSONObject snap = BatteryStatsParser.parse(appCtx, raw);
            String subtitle = BatteryStatsParser.extractDeviceSubtitle(appCtx, raw.batteryInfo);
            if (!run.settled.compareAndSet(false, true)) return null;
            saving = true;
            deviceSubtitle = subtitle;
            SnapshotStore store = BatteryPulseApp.getSnapshotStore(appCtx);
            if (run.auto) {
                store.upsertAuto(snap);
            } else {
                store.upsertManual(snap);
            }
            log.recordSuccess();
            return new Result(run.auto, snap, null);
        } catch (Throwable t) {
            // Saving failed if this thread settled the run; otherwise it may have been cancelled.
            if (!saving && !run.settled.compareAndSet(false, true)) return null;
            String message = t.getMessage() != null && !t.getMessage().isEmpty()
                    ? t.getMessage() : t.getClass().getSimpleName();
            log.recordFailure(run.auto, message);
            return new Result(run.auto, null, message);
        }
    }

    /** Shizuku connects a moment after the process starts, which a background start has to wait for. */
    private static void awaitCollector(Context appCtx) throws InterruptedException {
        BatteryCollector.Status status = BatteryCollector.checkStatus(appCtx);
        if (status != BatteryCollector.Status.SETUP_REQUIRED) return;
        CountDownLatch connected = new CountDownLatch(1);
        Shizuku.OnBinderReceivedListener listener = connected::countDown;
        Shizuku.addBinderReceivedListenerSticky(listener);
        try {
            connected.await(SHIZUKU_WAIT_S, TimeUnit.SECONDS);
        } finally {
            Shizuku.removeBinderReceivedListener(listener);
        }
    }
}

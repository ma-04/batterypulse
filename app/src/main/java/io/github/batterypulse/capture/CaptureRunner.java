package io.github.batterypulse.capture;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.batterypulse.BatteryPulseApp;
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

    private static boolean running = false;
    private static volatile int savedCount = 0;
    private static Observer observer;
    private static volatile String deviceSubtitle =
            Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE;

    private CaptureRunner() {
    }

    public static boolean isRunning() {
        return running;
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
        if (running) return false;
        running = true;
        if (observer != null) observer.onCaptureStarted();
        Context appCtx = context.getApplicationContext();
        BatteryPulseApp.getIoExecutor().execute(() -> {
            Result result = capture(appCtx, auto);
            MAIN.post(() -> {
                running = false;
                if (result.snapshot != null) savedCount++;
                if (observer != null) observer.onCaptureFinished(result);
                if (done != null) done.run();
            });
        });
        return true;
    }

    private static Result capture(Context appCtx, boolean auto) {
        CaptureLog log = new CaptureLog(appCtx);
        try {
            if (auto) awaitCollector(appCtx);
            RawCapture raw = BatteryCollector.capture(appCtx);
            deviceSubtitle = BatteryStatsParser.extractDeviceSubtitle(appCtx, raw.batteryInfo);
            JSONObject snap = BatteryStatsParser.parse(appCtx, raw);
            SnapshotStore store = BatteryPulseApp.getSnapshotStore(appCtx);
            if (auto) {
                store.upsertAuto(snap);
            } else {
                store.upsert(snap);
            }
            log.recordSuccess();
            return new Result(auto, snap, null);
        } catch (Throwable t) {
            String message = t.getMessage() != null && !t.getMessage().isEmpty()
                    ? t.getMessage() : t.getClass().getSimpleName();
            log.recordFailure(auto, message);
            return new Result(auto, null, message);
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

package io.github.batterypulse.collector;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.github.batterypulse.BuildConfig;
import io.github.batterypulse.shizuku.BatteryDumpUserService;
import io.github.batterypulse.shizuku.IBatteryDumpService;
import rikka.shizuku.Shizuku;

public class ShizukuCollector {

    private static final long READ_TIMEOUT_MS = 45_000L;
    private static final int MAX_DUMP_BYTES = 32 * 1024 * 1024;

    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Shizuku-Watchdog");
        t.setDaemon(true);
        return t;
    });

    public static boolean isShizukuRunning() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasPermission() {
        try {
            if (!Shizuku.pingBinder()) {
                return false;
            }
            if (Shizuku.isPreV11()) {
                return false;
            }
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static RawCapture capture() throws Exception {
        if (!hasPermission()) {
            throw new IllegalStateException("Shizuku is not running or permission not granted.");
        }

        Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(
                new ComponentName(BuildConfig.APPLICATION_ID, BatteryDumpUserService.class.getName())
        )
                .daemon(false)
                .processNameSuffix("dumper")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<IBatteryDumpService> serviceRef = new AtomicReference<>();

        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                if (binder != null && binder.pingBinder()) {
                    serviceRef.set(IBatteryDumpService.Stub.asInterface(binder));
                }
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                serviceRef.set(null);
            }
        };

        Shizuku.bindUserService(args, conn);
        try {
            if (!latch.await(15, TimeUnit.SECONDS) || serviceRef.get() == null) {
                throw new IOException("Timed out connecting to Shizuku UserService.");
            }
            IBatteryDumpService svc = serviceRef.get();
            String bs = readCommand(svc, new String[]{"dumpsys", "batterystats"});
            if (bs.isEmpty() || (!bs.contains("Statistics since last charge") && !bs.contains("Battery History"))) {
                throw new IOException("Empty or invalid batterystats output from Shizuku.");
            }
            String sdhms = readCommandSafe(svc, new String[]{"dumpsys", "sdhms"});
            String pkgs = readCommandSafe(svc, new String[]{"pm", "list", "packages", "-U", "--user", "0"});
            String bat = readCommandSafe(svc, new String[]{"dumpsys", "battery"});
            return new RawCapture("Shizuku", bs, "", sdhms, pkgs, bat);
        } finally {
            try {
                Shizuku.unbindUserService(args, conn, true);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readCommandSafe(IBatteryDumpService svc, String[] cmd) throws InterruptedException {
        try {
            return readCommand(svc, cmd);
        } catch (Throwable t) {
            ActiveRead.throwIfCancelled();
            return "";
        }
    }

    private static String readCommand(IBatteryDumpService svc, String[] cmd) throws Exception {
        ParcelFileDescriptor pfd = svc.runReadOnlyPipe(cmd);
        if (pfd == null) {
            return "";
        }
        String cmdLabel = String.join(" ", cmd);
        AtomicBoolean timedOut = new AtomicBoolean(false);
        InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
        ScheduledFuture<?> timeoutTask = WATCHDOG.schedule(() -> {
            timedOut.set(true);
            closeQuietly(in);
            closeQuietly(pfd);
        }, READ_TIMEOUT_MS, TimeUnit.MILLISECONDS);

        try {
            ActiveRead.begin(in);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                int remaining = MAX_DUMP_BYTES - total;
                if (remaining <= 0) {
                    break;
                }
                int toWrite = Math.min(n, remaining);
                baos.write(buf, 0, toWrite);
                total += toWrite;
                if (total >= MAX_DUMP_BYTES) {
                    break;
                }
            }
            if (timedOut.get()) {
                throw new IOException("Timed out reading " + cmdLabel);
            }
            return baos.toString(StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            if (timedOut.get()) {
                throw new IOException("Timed out reading " + cmdLabel, e);
            }
            throw e;
        } finally {
            ActiveRead.end();
            timeoutTask.cancel(false);
            closeQuietly(in);
            closeQuietly(pfd);
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }
}

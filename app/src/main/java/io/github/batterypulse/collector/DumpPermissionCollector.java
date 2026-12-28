package io.github.batterypulse.collector;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fallback collector using one-time ADB-granted android.permission.DUMP.
 * Invokes IBinder.dump() directly on system services without requiring Shizuku.
 */
public class DumpPermissionCollector {

    private static final long READ_TIMEOUT_MS = 45_000L;
    private static final int MAX_DUMP_BYTES = 32 * 1024 * 1024;

    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "BinderDump-Watchdog");
        t.setDaemon(true);
        return t;
    });

    public static boolean hasDumpPermission(Context context) {
        boolean hasDump = context.checkSelfPermission("android.permission.DUMP")
                == PackageManager.PERMISSION_GRANTED;
        boolean hasBatStats = context.checkSelfPermission("android.permission.BATTERY_STATS")
                == PackageManager.PERMISSION_GRANTED;
        boolean hasUsage = context.checkSelfPermission("android.permission.PACKAGE_USAGE_STATS")
                == PackageManager.PERMISSION_GRANTED;
        return hasDump && hasBatStats && hasUsage;
    }

    public static RawCapture capture(Context context) throws Exception {
        if (!hasDumpPermission(context)) {
            throw new SecurityException("Requires DUMP, BATTERY_STATS, and PACKAGE_USAGE_STATS permissions.");
        }
        String bs = dumpService("batterystats", new String[0], false);
        if (bs.isEmpty() || bs.startsWith("Permission Denial")) {
            throw new IOException("Unable to read batterystats via DUMP binder ("
                    + bs.trim() + "). Use Shizuku or verify DUMP + BATTERY_STATS + PACKAGE_USAGE_STATS grants.");
        }
        String sdhms = dumpServiceSafe("sdhms", new String[0], true);
        String bat = dumpServiceSafe("battery", new String[0], false);
        if (bat.startsWith("Permission Denial")) {
            bat = "";
        }
        return new RawCapture("DUMP", bs, "", sdhms, "", bat);
    }

    private static String dumpServiceSafe(String serviceName, String[] args, boolean filterSdhms)
            throws InterruptedException {
        try {
            return dumpService(serviceName, args, filterSdhms);
        } catch (Throwable t) {
            ActiveRead.throwIfCancelled();
            return "";
        }
    }

    private static String dumpService(String serviceName, String[] args, boolean filterSdhms) throws Exception {
        Class<?> smClass = Class.forName("android.os.ServiceManager");
        Method getService = smClass.getDeclaredMethod("getService", String.class);
        IBinder binder = (IBinder) getService.invoke(null, serviceName);
        if (binder == null) {
            return "";
        }

        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        final ParcelFileDescriptor readEnd = pipe[0];
        final ParcelFileDescriptor writeEnd = pipe[1];

        Thread dumper = new Thread(() -> {
            try {
                binder.dump(writeEnd.getFileDescriptor(), args);
            } catch (Throwable ignored) {
            } finally {
                closeQuietly(writeEnd);
            }
        }, "BinderDump-" + serviceName);
        dumper.setDaemon(true);
        dumper.start();

        AtomicBoolean timedOut = new AtomicBoolean(false);
        InputStream rawIn = new ParcelFileDescriptor.AutoCloseInputStream(readEnd);
        InputStream in = new BoundedInputStream(rawIn, MAX_DUMP_BYTES);
        ScheduledFuture<?> timeoutTask = WATCHDOG.schedule(() -> {
            timedOut.set(true);
            closeQuietly(in);
            closeQuietly(readEnd);
            closeQuietly(writeEnd);
            dumper.interrupt();
        }, READ_TIMEOUT_MS, TimeUnit.MILLISECONDS);

        try {
            ActiveRead.begin(in);
            String result;
            if (filterSdhms) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    boolean inSection = false;
                    while ((line = reader.readLine()) != null) {
                        if (!inSection) {
                            if (line.contains("Recent Battery Level Changes")) {
                                inSection = true;
                                sb.append(line).append('\n');
                            }
                        } else {
                            if (line.trim().isEmpty()) {
                                break;
                            }
                            sb.append(line).append('\n');
                        }
                    }
                }
                result = sb.toString();
            } else {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
                result = baos.toString(StandardCharsets.UTF_8.name());
            }
            if (timedOut.get()) {
                throw new IOException("Timed out reading " + serviceName);
            }
            return result;
        } catch (IOException e) {
            if (timedOut.get()) {
                throw new IOException("Timed out reading " + serviceName, e);
            }
            throw e;
        } finally {
            ActiveRead.end();
            timeoutTask.cancel(false);
            closeQuietly(in);
            closeQuietly(readEnd);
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

    private static final class BoundedInputStream extends InputStream {
        private final InputStream delegate;
        private int remaining;

        BoundedInputStream(InputStream delegate, int maxBytes) {
            this.delegate = delegate;
            this.remaining = maxBytes;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int b = delegate.read();
            if (b != -1) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int toRead = Math.min(len, remaining);
            int n = delegate.read(b, off, toRead);
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}

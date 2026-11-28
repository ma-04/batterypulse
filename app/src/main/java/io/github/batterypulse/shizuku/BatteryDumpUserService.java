package io.github.batterypulse.shizuku;

import android.content.Context;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import io.github.batterypulse.BuildConfig;

/**
 * Runs inside Shizuku's privileged shell process (UID 2000).
 * Strictly allowlists read-only diagnostic commands; never mutates device state or resets stats.
 */
public class BatteryDumpUserService extends IBatteryDumpService.Stub {

    private static final int PER_USER_RANGE = 100_000;
    private static final File DEV_NULL = new File("/dev/null");

    private final int allowedAppId;

    public BatteryDumpUserService() {
        this.allowedAppId = -1;
    }

    public BatteryDumpUserService(Context context) {
        int appId = -1;
        if (context != null) {
            try {
                int uid = context.getPackageManager()
                        .getApplicationInfo(BuildConfig.APPLICATION_ID, 0).uid;
                appId = uid % PER_USER_RANGE;
            } catch (Throwable ignored) {
            }
        }
        this.allowedAppId = appId;
    }

    @Override
    public void destroy() {
        enforceAllowedCaller();
        System.exit(0);
    }

    @Override
    public ParcelFileDescriptor runReadOnlyPipe(String[] args) throws RemoteException {
        enforceAllowedCaller();
        final String[] execCmd = resolveAllowedCommand(args);
        if (execCmd == null) {
            throw new SecurityException("Only read-only battery diagnostic commands are permitted.");
        }
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            final ParcelFileDescriptor readEnd = pipe[0];
            final ParcelFileDescriptor writeEnd = pipe[1];
            final boolean filterSdhms = execCmd.length == 2
                    && "/system/bin/dumpsys".equals(execCmd[0])
                    && "sdhms".equals(execCmd[1]);

            Thread worker = new Thread(() -> {
                Process process = null;
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)) {
                    ProcessBuilder pb = new ProcessBuilder(execCmd);
                    pb.redirectError(ProcessBuilder.Redirect.to(DEV_NULL));
                    process = pb.start();
                    if (filterSdhms) {
                        copySdhmsRecentSection(process.getInputStream(), out);
                    } else {
                        copyAll(process.getInputStream(), out);
                    }
                    out.flush();
                } catch (Throwable ignored) {
                    // Caller sees EOF or partial stream; handled cleanly by parser.
                } finally {
                    if (process != null && process.isAlive()) {
                        process.destroyForcibly();
                    }
                }
            }, "BatteryDumpPipe");
            worker.setDaemon(true);
            worker.start();
            return readEnd;
        } catch (IOException e) {
            throw new RemoteException("Failed to create pipe: " + e.getMessage());
        }
    }

    private void enforceAllowedCaller() {
        int callingUid = Binder.getCallingUid();
        if (callingUid == 0 || callingUid == 2000) {
            return;
        }
        if (allowedAppId >= 0 && (callingUid % PER_USER_RANGE) != allowedAppId) {
            throw new SecurityException("Unauthorized caller UID: " + callingUid);
        }
    }

    private static String[] resolveAllowedCommand(String[] args) {
        if (args == null) {
            return null;
        }
        if (args.length == 2 && "dumpsys".equals(args[0])) {
            if ("batterystats".equals(args[1])) {
                return new String[]{"/system/bin/dumpsys", "batterystats"};
            }
            if ("sdhms".equals(args[1])) {
                return new String[]{"/system/bin/dumpsys", "sdhms"};
            }
            if ("battery".equals(args[1])) {
                return new String[]{"/system/bin/dumpsys", "battery"};
            }
            return null;
        }
        if (args.length == 6
                && "pm".equals(args[0])
                && "list".equals(args[1])
                && "packages".equals(args[2])
                && "-U".equals(args[3])
                && "--user".equals(args[4])
                && "0".equals(args[5])) {
            return new String[]{"/system/bin/pm", "list", "packages", "-U", "--user", "0"};
        }
        return null;
    }

    private static void copyAll(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
    }

    /**
     * Samsung's full dumpsys sdhms can exceed 15 MB. Stream-filter only the
     * "Recent Battery Level Changes" section to keep memory and latency minimal.
     */
    private static void copySdhmsRecentSection(InputStream in, OutputStream out) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            boolean inSection = false;
            while ((line = reader.readLine()) != null) {
                if (!inSection) {
                    if (line.contains("Recent Battery Level Changes")) {
                        inSection = true;
                        out.write(line.getBytes(StandardCharsets.UTF_8));
                        out.write('\n');
                    }
                } else {
                    if (line.trim().isEmpty()) {
                        break;
                    }
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                    out.write('\n');
                }
            }
        }
    }
}

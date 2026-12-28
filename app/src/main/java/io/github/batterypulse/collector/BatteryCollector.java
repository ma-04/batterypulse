package io.github.batterypulse.collector;

import android.content.Context;

public class BatteryCollector {

    public enum Status {
        SHIZUKU_READY,
        DUMP_READY,
        SHIZUKU_NEEDS_PERMISSION,
        SETUP_REQUIRED
    }

    public static Status checkStatus(Context context) {
        if (ShizukuCollector.hasPermission()) {
            return Status.SHIZUKU_READY;
        }
        if (DumpPermissionCollector.hasDumpPermission(context)) {
            return Status.DUMP_READY;
        }
        if (ShizukuCollector.isShizukuRunning()) {
            return Status.SHIZUKU_NEEDS_PERMISSION;
        }
        return Status.SETUP_REQUIRED;
    }

    public static RawCapture capture(Context context) throws Exception {
        Exception shizukuErr = null;
        if (ShizukuCollector.hasPermission()) {
            try {
                return ShizukuCollector.capture();
            } catch (InterruptedException e) {
                throw e;   // cancelled, so don't fall back to DUMP
            } catch (Exception e) {
                shizukuErr = e;
            }
        }
        ActiveRead.throwIfCancelled();
        if (DumpPermissionCollector.hasDumpPermission(context)) {
            return DumpPermissionCollector.capture(context);
        }
        if (shizukuErr != null) {
            throw shizukuErr;
        }
        throw new IllegalStateException(
                "No collector ready. Grant Shizuku permission or run: "
                        + "adb shell pm grant io.github.batterypulse android.permission.DUMP"
        );
    }
}

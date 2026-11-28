package io.github.batterypulse.shizuku;

import android.os.ParcelFileDescriptor;

interface IBatteryDumpService {
    void destroy() = 16777114;

    /**
     * Executes a strictly read-only allowlisted dumpsys/pm command inside Shizuku's shell process
     * and returns the read end of a pipe streaming stdout (avoids Binder 1MB limit).
     */
    ParcelFileDescriptor runReadOnlyPipe(in String[] args) = 1;
}

package io.github.batterypulse.collector;

import java.io.Closeable;
import java.io.IOException;

/** The dump being read now, so that cancelling a capture can end a blocked read. */
public final class ActiveRead {

    private static volatile Closeable active;

    private ActiveRead() {
    }

    static void begin(Closeable stream) throws InterruptedException {
        active = stream;
        // Checked after setting it, since cancelling interrupts first and closes second.
        throwIfCancelled();
    }

    /** A cancelled read can also end as an I/O error or an early end of stream, so check after one. */
    public static void throwIfCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Capture cancelled");
    }

    static void end() {
        active = null;
    }

    /** Call after interrupting the capture thread, which stops it from starting another read. */
    public static void close() {
        Closeable stream = active;
        if (stream == null) return;
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }
}

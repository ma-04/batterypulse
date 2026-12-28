package io.github.batterypulse.collector;

import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ActiveReadTest {

    /** Blocks until closed and ignores interrupts, like a read from a dump's pipe. */
    private static final class BlockedStream extends InputStream {
        final CountDownLatch reading = new CountDownLatch(1);
        private boolean closed;

        @Override
        public synchronized int read() throws IOException {
            reading.countDown();
            boolean interrupted = false;
            while (!closed) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            throw new IOException("Stream closed");
        }

        @Override
        public synchronized void close() {
            closed = true;
            notifyAll();
        }
    }

    @Test
    public void cancellingBeforeAReadStopsItFromStarting() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> ActiveRead.begin(new BlockedStream()));
        } finally {
            ActiveRead.end();
            assertTrue(Thread.interrupted());   // also clears it for the next test
        }
    }

    @Test
    public void cancellingEndsABlockedReadAndLeavesTheNextOneAlone() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            BlockedStream stream = new BlockedStream();
            AtomicReference<Throwable> outcome = new AtomicReference<>();
            CountDownLatch ended = new CountDownLatch(1);
            Future<?> task = executor.submit(() -> {
                try {
                    try {
                        ActiveRead.begin(stream);
                        stream.read();
                    } catch (IOException e) {
                        ActiveRead.throwIfCancelled();
                    } finally {
                        ActiveRead.end();
                    }
                } catch (Throwable t) {
                    outcome.set(t);
                }
                ended.countDown();
            });
            assertTrue(stream.reading.await(5, TimeUnit.SECONDS));
            task.cancel(true);
            ActiveRead.close();
            assertTrue(ended.await(5, TimeUnit.SECONDS));
            assertEquals(InterruptedException.class, outcome.get().getClass());

            // The same thread must be usable for the next capture.
            executor.submit(() -> {
                ActiveRead.throwIfCancelled();
                return null;
            }).get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }
}

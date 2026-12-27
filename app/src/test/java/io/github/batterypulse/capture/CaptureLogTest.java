package io.github.batterypulse.capture;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CaptureLogTest {

    @Rule
    public final TemporaryFolder dir = new TemporaryFolder();
    private File file;

    @Before
    public void setUp() {
        file = new File(dir.getRoot(), "log.json");
    }

    @Test
    public void successClearsLatestFailureButKeepsHistory() {
        CaptureLog log = new CaptureLog(file);
        assertNull(log.latestFailure());

        log.recordFailure(false, "first");
        log.recordFailure(true, "second");
        CaptureLog.Failure latest = new CaptureLog(file).latestFailure();
        assertEquals("second", latest.message);
        assertTrue(latest.auto);

        log.recordSuccess();
        assertNull(log.latestFailure());
        assertEquals(2, log.failures().size());
        assertFalse(log.failures().get(1).auto);

        log.clear();
        assertTrue(log.failures().isEmpty());
    }

    @Test
    public void capsEntriesAndMessageLength() {
        CaptureLog log = new CaptureLog(file);
        for (int i = 0; i < CaptureLog.MAX_ENTRIES + 5; i++) log.recordFailure(true, "failure " + i);
        assertEquals(CaptureLog.MAX_ENTRIES, log.failures().size());
        assertEquals("failure " + (CaptureLog.MAX_ENTRIES + 4), log.latestFailure().message);

        log.recordFailure(true, new String(new char[5000]).replace('\0', 'x'));
        assertTrue(log.latestFailure().message.length() < 400);
        log.recordFailure(true, null);
        assertEquals("Unknown error", log.latestFailure().message);
    }

    @Test
    public void captureThatNeverEndedIsLoggedOnce() {
        new CaptureLog(file).recordStart(true);
        assertNull(new CaptureLog(file).latestFailure());

        new CaptureLog(file).recordInterrupted();
        new CaptureLog(file).recordInterrupted();
        assertEquals(1, new CaptureLog(file).failures().size());
        assertTrue(new CaptureLog(file).latestFailure().auto);
    }

    @Test
    public void captureThatEndedIsNotLoggedAsInterrupted() {
        CaptureLog log = new CaptureLog(file);
        log.recordStart(true);
        log.recordSuccess();
        log.recordInterrupted();
        log.recordStart(false);
        log.recordFailure(false, "real reason");
        log.recordInterrupted();
        assertEquals(1, log.failures().size());
        assertEquals("real reason", log.latestFailure().message);
    }

    @Test
    public void clearingTheLogKeepsTheNoteOfARunningCapture() {
        CaptureLog log = new CaptureLog(file);
        log.recordStart(true);
        log.clear();
        assertTrue(log.failures().isEmpty());
        log.recordInterrupted();
        assertEquals(1, log.failures().size());
    }

    @Test
    public void unreadableLogStartsOver() throws Exception {
        Files.write(file.toPath(), "{broken".getBytes());
        CaptureLog log = new CaptureLog(file);
        assertNull(log.latestFailure());
        log.recordFailure(true, "works again");
        assertEquals("works again", log.latestFailure().message);
    }
}

package io.github.batterypulse.capture;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AutoCaptureTest {

    private static final long HOUR = 3_600_000L;
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void delay_isWhatIsLeftOfTheInterval() {
        assertEquals(HOUR, AutoCapture.delayMs(NOW, NOW, HOUR));
        assertEquals(HOUR / 4, AutoCapture.delayMs(NOW, NOW - 3 * HOUR / 4, HOUR));
    }

    @Test
    public void delay_isShortWhenOverdue() {
        assertEquals(60_000L, AutoCapture.delayMs(NOW, NOW - 5 * HOUR, HOUR));
        assertEquals(60_000L, AutoCapture.delayMs(NOW, 0, HOUR));
    }

    @Test
    public void delay_isAFullIntervalWhenTheClockWentBack() {
        assertEquals(HOUR, AutoCapture.delayMs(NOW, NOW + 30 * HOUR, HOUR));
    }
}

package me.aap.tunspot.ui

import me.aap.tunspot.core.TunEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class ThroughputTrackerTest {
    @Test
    fun derivesRatesAndResetsOnStopOrCounterReset() {
        val tracker = ThroughputTracker()
        val initial = tracker.update(TunEngine.Stats(rxBytes = 1000, txBytes = 2000), active = true, nowMs = 1_000L)
        assertEquals(ThroughputSample(0, 0), initial)

        val running = tracker.update(TunEngine.Stats(rxBytes = 6_000, txBytes = 12_000), active = true, nowMs = 2_000L)
        assertEquals(ThroughputSample(rxBytesPerSec = 5_000, txBytesPerSec = 10_000), running)

        // Counter reset (new session) must not produce negative rate.
        val rebased = tracker.update(TunEngine.Stats(rxBytes = 500, txBytes = 800), active = true, nowMs = 3_000L)
        assertEquals(ThroughputSample(0, 0), rebased)

        val stopped = tracker.update(TunEngine.Stats(rxBytes = 500, txBytes = 800), active = false, nowMs = 4_000L)
        assertEquals(ThroughputSample(0, 0), stopped)
    }

    @Test
    fun formatsRatesAndTotalsAcrossUnits() {
        assertEquals(FormattedFigure("0", "B/s"), ThroughputTracker.formatRate(0))
        assertEquals(FormattedFigure("512", "B/s"), ThroughputTracker.formatRate(512))
        assertEquals(FormattedFigure("1.5", "KB/s"), ThroughputTracker.formatRate(1536))
        assertEquals(FormattedFigure("2.0", "MB/s"), ThroughputTracker.formatRate(2L * 1024L * 1024L))
        assertEquals("0 B", ThroughputTracker.formatTotal(0))
        assertEquals("48.2 MB", ThroughputTracker.formatTotal((48.2 * 1024 * 1024).toLong()))
    }

    @Test
    fun visibleLogHandlesRingBufferClearBaseline() {
        val state = TunSpotUiState(
            rawLog = "10:00:01 A\n10:00:02 B\n10:00:03 C",
            clearedSnapshot = "10:00:01 A\n10:00:02 B",
        )
        assertEquals("10:00:03 C", state.visibleLog)

        // After ring buffer rotated out line A, line B remains the anchor.
        val rotated = state.copy(rawLog = "10:00:02 B\n10:00:03 C\n10:00:04 D")
        assertEquals("10:00:03 C\n10:00:04 D", rotated.visibleLog)
    }
}

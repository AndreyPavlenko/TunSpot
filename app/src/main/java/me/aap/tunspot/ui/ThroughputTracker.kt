package me.aap.tunspot.ui

import me.aap.tunspot.core.TunEngine
import java.util.Locale

data class ThroughputSample(
    val rxBytesPerSec: Long = 0,
    val txBytesPerSec: Long = 0,
)

data class FormattedFigure(
    val value: String,
    val unit: String,
)

/** Derives instantaneous RX/TX throughput from successive cumulative [TunEngine.Stats] snapshots. */
class ThroughputTracker {
    private var lastRxBytes: Long = -1L
    private var lastTxBytes: Long = -1L
    private var lastTimestampMs: Long = -1L
    private var current = ThroughputSample()

    fun update(stats: TunEngine.Stats, active: Boolean, nowMs: Long): ThroughputSample {
        if (!active) {
            reset()
            return current
        }
        val prevTime = lastTimestampMs
        if (prevTime < 0L || stats.rxBytes < lastRxBytes || stats.txBytes < lastTxBytes) {
            lastRxBytes = stats.rxBytes
            lastTxBytes = stats.txBytes
            lastTimestampMs = nowMs
            current = ThroughputSample()
            return current
        }
        val dtMs = nowMs - prevTime
        if (dtMs <= 0L) return current
        val rxDelta = stats.rxBytes - lastRxBytes
        val txDelta = stats.txBytes - lastTxBytes
        lastRxBytes = stats.rxBytes
        lastTxBytes = stats.txBytes
        lastTimestampMs = nowMs
        current = ThroughputSample(
            rxBytesPerSec = (rxDelta * 1000L) / dtMs,
            txBytesPerSec = (txDelta * 1000L) / dtMs,
        )
        return current
    }

    fun reset() {
        lastRxBytes = -1L
        lastTxBytes = -1L
        lastTimestampMs = -1L
        current = ThroughputSample()
    }

    companion object {
        private const val KIB = 1024.0
        private const val MIB = 1024.0 * 1024.0
        private const val GIB = 1024.0 * 1024.0 * 1024.0

        fun formatRate(bytesPerSec: Long): FormattedFigure {
            val v = bytesPerSec.coerceAtLeast(0L).toDouble()
            return when {
                v < KIB -> FormattedFigure(bytesPerSec.coerceAtLeast(0L).toString(), "B/s")
                v < MIB -> FormattedFigure(formatDecimal(v / KIB), "KB/s")
                v < GIB -> FormattedFigure(formatDecimal(v / MIB), "MB/s")
                else -> FormattedFigure(formatDecimal(v / GIB), "GB/s")
            }
        }

        fun formatTotal(bytes: Long): String {
            val v = bytes.coerceAtLeast(0L).toDouble()
            return when {
                v < KIB -> "${bytes.coerceAtLeast(0L)} B"
                v < MIB -> "${formatDecimal(v / KIB)} KB"
                v < GIB -> "${formatDecimal(v / MIB)} MB"
                else -> "${formatDecimal(v / GIB)} GB"
            }
        }

        private fun formatDecimal(value: Double): String =
            if (value >= 100.0) String.format(Locale.US, "%.0f", value)
            else String.format(Locale.US, "%.1f", value)
    }
}

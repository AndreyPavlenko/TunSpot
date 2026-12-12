package me.aap.tunspot.ui

import androidx.compose.runtime.Immutable
import me.aap.tunspot.adb.AdbStarter
import me.aap.tunspot.adb.AdbStarter.Status
import me.aap.tunspot.core.TunSpotService.State
import me.aap.tunspot.core.TunSpotService.StateSnapshot
import me.aap.tunspot.core.VpnState

@Immutable
data class TunSpotUiState(
    val router: StateSnapshot = StateSnapshot(),
    val vpn: VpnState = VpnState(),
    val adb: AdbStarter.State = AdbStarter.State(),
    val serverConnected: Boolean = false,
    val throughput: ThroughputSample = ThroughputSample(),
    val rawLog: String = "",
    val clearedSnapshot: String = "",
    val diagnosticsRunning: Boolean = false,
) {
    val visibleLog: String
        get() {
            if (clearedSnapshot.isEmpty()) return rawLog
            if (rawLog == clearedSnapshot) return ""
            if (rawLog.startsWith(clearedSnapshot)) {
                return rawLog.substring(clearedSnapshot.length).trimStart('\n')
            }
            val lastClearedLine = clearedSnapshot.substringAfterLast('\n')
            val idx = if (lastClearedLine.isNotEmpty()) rawLog.lastIndexOf(lastClearedLine) else -1
            return if (idx >= 0) {
                rawLog.substring(idx + lastClearedLine.length).trimStart('\n')
            } else {
                rawLog
            }
        }

    val visibleLogLineCount: Int
        get() = visibleLog.takeIf { it.isNotEmpty() }?.count { it == '\n' }?.plus(1) ?: 0

    val adbBusy: Boolean
        get() = adb.status == Status.WAITING_SERVER ||
            adb.status == Status.SEARCHING ||
            adb.status == Status.CONNECTING ||
            adb.status == Status.STARTING ||
            adb.status == Status.PAIRING

    val isFailClosedAlert: Boolean
        get() = router.message.startsWith("Fail-closed:") ||
            router.message.startsWith("ShellServer died!")

    val canToggleRouter: Boolean
        get() = when (router.state) {
            State.IDLE -> serverConnected && vpn.active
            State.STARTING, State.RUNNING -> true
            State.STOPPING -> false
        }
}

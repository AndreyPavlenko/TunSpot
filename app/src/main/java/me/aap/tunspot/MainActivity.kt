package me.aap.tunspot

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.aap.tunspot.adb.AdbPairingService
import me.aap.tunspot.adb.AdbStarter
import me.aap.tunspot.adb.AdbStarter.Status
import me.aap.tunspot.core.TunSpotService
import me.aap.tunspot.core.TunSpotService.State
import me.aap.tunspot.core.TunSpotService.StateSnapshot
import me.aap.tunspot.core.VpnMonitor
import me.aap.tunspot.server.ServerConnection
import me.aap.tunspot.ui.ThroughputTracker
import me.aap.tunspot.ui.TunSpotActions
import me.aap.tunspot.ui.TunSpotScreen
import me.aap.tunspot.ui.TunSpotUiState
import me.aap.tunspot.ui.theme.TunSpotTheme
import kotlin.concurrent.thread

class MainActivity : ComponentActivity(), TunSpotService.Listener {
    private lateinit var vpnMonitor: VpnMonitor
    private val throughputTracker = ThroughputTracker()

    private var uiState by mutableStateOf(TunSpotUiState())
    private var showManualPairDialog by mutableStateOf(false)
    private var pendingPermAction = PermAction.NONE

    private val serverListener: (Boolean) -> Unit = { connected ->
        runOnUiThread {
            uiState = uiState.copy(serverConnected = connected)
        }
    }

    private val adbListener: (AdbStarter.State) -> Unit = { adb ->
        uiState = uiState.copy(
            adb = adb,
            serverConnected = ServerConnection.isConnected(),
        )
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val action = pendingPermAction
            pendingPermAction = PermAction.NONE
            when (action) {
                PermAction.INIT -> {
                    if (hasLocalNetworkPermission() && uiState.adb.status == Status.SEARCHING) {
                        AdbStarter.startNow(this)
                    }
                }
                PermAction.PAIR -> {
                    if (missingPairingPermissions().isEmpty()) {
                        AdbPairingService.start(this)
                        openDeveloperOptions()
                    } else {
                        showManualPairDialog = true
                    }
                }
                PermAction.START_SERVER -> {
                    if (hasLocalNetworkPermission()) AdbStarter.startNow(this)
                }
                PermAction.NONE -> Unit
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )

        vpnMonitor = VpnMonitor(this, onVpnStateChanged = { vpn ->
            uiState = uiState.copy(vpn = vpn)
        })

        val actions = TunSpotActions(
            onToggleRouter = ::toggleRouter,
            onStartServer = ::startServer,
            onStartPairing = ::startPairing,
            onCancelPairing = { AdbPairingService.stop(this) },
            onManualPair = ::pairManually,
            onRunDiagnostics = ::runDiagnostics,
            onCopyLogs = ::copyLogs,
            onShareLogs = ::shareLogs,
            onClearLogs = { uiState = uiState.copy(clearedSnapshot = uiState.rawLog) },
            onOpenDeveloperOptions = ::openDeveloperOptions,
            onOpenVpnSettings = ::openVpnSettings,
            onOpenHotspotSettings = ::openHotspotSettings,
        )

        setContent {
            TunSpotTheme {
                TunSpotScreen(
                    state = uiState,
                    actions = actions,
                    showManualPairDialog = showManualPairDialog,
                    onManualPairDialogChange = { showManualPairDialog = it },
                )
            }
        }

        if (savedInstanceState == null) {
            val missing = missingPairingPermissions()
            if (missing.isNotEmpty()) {
                pendingPermAction = PermAction.INIT
                permissionLauncher.launch(missing)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vpnMonitor.start()
        uiState = uiState.copy(
            vpn = vpnMonitor.currentState(),
            serverConnected = ServerConnection.isConnected(),
        )
        ServerConnection.addListener(serverListener)
        AdbStarter.addListener(this, adbListener)
        AdbStarter.onUiStart(this)
        TunSpotService.addListener(this)
    }

    override fun onStop() {
        TunSpotService.removeListener(this)
        AdbStarter.onUiStop()
        AdbStarter.removeListener(adbListener)
        ServerConnection.removeListener(serverListener)
        vpnMonitor.stop()
        throughputTracker.reset()
        super.onStop()
    }

    override fun onStateChanged(state: StateSnapshot) {
        val throughput = throughputTracker.update(
            stats = state.stats,
            active = state.state == State.RUNNING,
            nowMs = SystemClock.elapsedRealtime(),
        )
        uiState = uiState.copy(
            router = state,
            throughput = throughput,
            vpn = vpnMonitor.currentState(),
            serverConnected = ServerConnection.isConnected(),
        )
    }

    override fun onLogChanged(log: String) {
        uiState = uiState.copy(rawLog = log)
    }

    private fun toggleRouter() {
        if (uiState.router.state == State.IDLE) TunSpotService.start(this)
        else TunSpotService.stop(this)
    }

    private fun startServer() {
        if (hasLocalNetworkPermission()) {
            AdbStarter.startNow(this)
        } else {
            pendingPermAction = PermAction.START_SERVER
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK))
        }
    }

    private fun startPairing() {
        val missing = missingPairingPermissions()
        if (missing.isEmpty()) {
            AdbPairingService.start(this)
            openDeveloperOptions()
        } else {
            pendingPermAction = PermAction.PAIR
            permissionLauncher.launch(missing)
        }
    }

    private fun pairManually(port: Int, code: String) {
        val app = applicationContext
        AdbStarter.pairManual(app, port, code) { result ->
            if (result.isSuccess) AdbPairingService.stop(app)
        }
    }

    private fun runDiagnostics() {
        if (uiState.diagnosticsRunning) return
        uiState = uiState.copy(diagnosticsRunning = true)
        val app = applicationContext
        thread(name = "TunSpotDiagnostics") {
            val result = TunSpotService.runDiagnostics(app)
            runOnUiThread {
                TunSpotService.log(result)
                uiState = uiState.copy(diagnosticsRunning = false)
            }
        }
    }

    private fun copyLogs(text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.logs_share_subject), text))
    }

    private fun shareLogs(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.logs_share_subject))
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.logs_share))) }
    }

    private fun openDeveloperOptions() {
        launchSettingsFallback(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
    }

    private fun openVpnSettings() {
        launchSettingsFallback(
            Intent(Settings.ACTION_VPN_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
    }

    private fun openHotspotSettings() {
        launchSettingsFallback(
            Intent(Intent.ACTION_MAIN).setComponent(
                ComponentName("com.android.settings", "com.android.settings.TetherSettings"),
            ),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
    }

    private fun launchSettingsFallback(vararg intents: Intent) {
        for (intent in intents) {
            if (runCatching { startActivity(intent) }.isSuccess) return
        }
    }

    private fun hasLocalNetworkPermission() =
        Build.VERSION.SDK_INT < 37 ||
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    private fun missingPairingPermissions(): Array<String> = buildList {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (!hasLocalNetworkPermission()) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }.toTypedArray()

    private enum class PermAction { NONE, INIT, PAIR, START_SERVER }
}

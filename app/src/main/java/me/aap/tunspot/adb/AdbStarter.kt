package me.aap.tunspot.adb

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.MainThread
import me.aap.tunspot.core.TunSpotService
import me.aap.tunspot.server.ServerConnection
import java.util.concurrent.Executors

/** Starts ShellServer through Wireless debugging of this device, when the app is paired with it. */
object AdbStarter {
    enum class Status { IDLE, WAITING_SERVER, SEARCHING, CONNECTING, STARTING, PAIRING_WAIT, PAIRING, ERROR }

    data class State(
        val status: Status = Status.IDLE,
        val paired: Boolean = false,
        val pairingServiceActive: Boolean = false,
        val pairingPort: Int? = null,
        val wirelessDebugEnabled: Boolean? = null,
        val message: String = "",
    )

    private const val ADB_WIFI = "adb_wifi_enabled"

    // A running ShellServer retries attach() every 2000ms.
    private const val GRACE_MS = 2500L
    private const val ATTACH_TIMEOUT_MS = 6000L
    private const val COOLDOWN_MS = 10_000L
    private const val DISCOVERY_TIMEOUT_MS = 15_000L
    private val BUSY = setOf(
        Status.WAITING_SERVER, Status.SEARCHING, Status.CONNECTING, Status.STARTING, Status.PAIRING_WAIT, Status.PAIRING,
    )

    // Lazy: keeps buildStartServerCommand() testable on the JVM.
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val bg = Executors.newSingleThreadExecutor()
    private val listeners = LinkedHashSet<(State) -> Unit>()

    @Volatile
    private var state = State()

    @SuppressLint("StaticFieldLeak") // Application context.
    private lateinit var app: Context
    private var activeClients = 0
    private var mdns: AdbMdns? = null
    private var connectPort: Int? = null
    private var launching = false
    private val cooldown = HashMap<Int, Long>()
    private var observer: ContentObserver? = null
    private val serverListener: (Boolean) -> Unit = { connected -> if (connected) main.post(::onServerAttached) }

    // Cancelled by onUiStop().
    private val grace = Runnable {
        if (state.status != Status.WAITING_SERVER) return@Runnable
        if (ServerConnection.isConnected()) setStatus(Status.IDLE) else startDiscovery()
    }

    private val discoveryTimeout = Runnable {
        if (activeClients > 0 || launching || state.status != Status.SEARCHING) return@Runnable
        stopDiscovery()
        setStatus(Status.ERROR, "Wireless debugging service not found")
    }

    private val attachTimeout = Runnable {
        if (ServerConnection.isConnected()) onServerAttached()
        else if (state.status == Status.STARTING) setStatus(Status.ERROR, "ShellServer did not attach")
    }

    private val cooldownRetry = Runnable { launch() }

    @MainThread
    fun addListener(context: Context, listener: (State) -> Unit) {
        refresh(context)
        listeners.add(listener)
        listener(state)
    }

    @MainThread
    fun removeListener(listener: (State) -> Unit) {
        listeners.remove(listener)
    }

    @MainThread
    fun onUiStart(context: Context) {
        refresh(context)
        if (activeClients++ == 0) {
            val o = object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) = onWirelessDebugChanged()
            }
            runCatching { app.contentResolver.registerContentObserver(Settings.Global.getUriFor(ADB_WIFI), false, o) }
                .onSuccess { observer = o }
        }
        if (ServerConnection.isConnected() || !state.paired || launching || state.status in BUSY) return
        setStatus(Status.WAITING_SERVER, "Waiting for ShellServer…")
        main.postDelayed(grace, GRACE_MS)
    }

    @MainThread
    fun onUiStop() {
        if (activeClients == 0 || --activeClients > 0) return
        main.removeCallbacks(grace)
        stopDiscovery()
        observer?.let { app.contentResolver.unregisterContentObserver(it) }
        observer = null
        if (state.status == Status.WAITING_SERVER || state.status == Status.SEARCHING) setStatus(Status.IDLE)
    }

    @MainThread
    fun startNow(context: Context) {
        refresh(context)
        if (ServerConnection.isConnected()) return setStatus(Status.IDLE)
        if (!state.paired) {
            setStatus(Status.ERROR, "Not paired with Wireless debugging")
            TunSpotService.log(state.message)
            return
        }
        main.removeCallbacks(grace)
        cooldown.clear()
        if (launching) return
        startDiscovery()
        if (activeClients > 0) return
        main.removeCallbacks(discoveryTimeout)
        main.postDelayed(discoveryTimeout, DISCOVERY_TIMEOUT_MS)
    }

    @MainThread
    fun pairManual(context: Context, port: Int, code: String, onResult: (Result<Unit>) -> Unit = {}) {
        refresh(context)
        val pin = code.trim()
        val fail = { e: Throwable ->
            val reason = e.message ?: e.javaClass.simpleName
            setStatus(Status.ERROR, reason)
            TunSpotService.log("Wireless ADB pairing failed: $reason")
            onResult(Result.failure(e))
        }
        if (state.status == Status.PAIRING) return fail(IllegalStateException("Pairing already in progress"))
        if (port !in 1..65535 || pin.isEmpty()) return fail(IllegalArgumentException("Invalid pairing port or code"))
        setStatus(Status.PAIRING, "Pairing…")
        bg.execute {
            val result = runCatching { AdbPairingClient("127.0.0.1", port, pin, AdbKey.loadOrCreate(app)).pair() }
            main.post {
                result.onFailure(fail).onSuccess {
                    AdbKey.setPaired(app, true)
                    TunSpotService.log("Wireless ADB paired")
                    publish(state.copy(status = Status.IDLE, paired = true, pairingServiceActive = false, pairingPort = null, message = ""))
                    onResult(result)
                    startNow(app)
                }
            }
        }
    }

    /** Called by [AdbPairingService]. */
    @MainThread
    internal fun onPairingState(active: Boolean, port: Int? = null, message: String = "") = publish(
        when {
            active && state.status in setOf(Status.PAIRING, Status.SEARCHING, Status.CONNECTING, Status.STARTING) ->
                state.copy(pairingServiceActive = true, pairingPort = port)
            active -> state.copy(status = Status.PAIRING_WAIT, pairingServiceActive = true, pairingPort = port, message = message)
            state.status == Status.PAIRING_WAIT ->
                state.copy(status = Status.IDLE, pairingServiceActive = false, pairingPort = null, message = message)
            else -> state.copy(pairingServiceActive = false, pairingPort = null)
        },
    )

    fun diagnostics(context: Context): String {
        val wifi = when (wirelessDebugEnabled(context.contentResolver)) {
            true -> "on"
            false -> "off"
            null -> "unknown"
        }
        val s = state
        return "Paired: ${AdbKey.isPaired(context)}\nWireless debugging: $wifi\nStatus: ${s.status} (${s.message})"
    }

    /** Mirrors `scripts/start-shell-server.sh`. Prints `OK:<pid>` or `FAIL` with the tail of the server log. */
    internal fun buildStartServerCommand(apkPath: String): String {
        require(apkPath.isNotBlank()) { "APK path is blank" }
        val apk = apkPath.replace("'", "'\\''")
        return $$"""
            dir=/data/local/tmp/tunspot
            alive() { kill -0 "$1" 2>/dev/null && tr '\0' ' ' < "/proc/$1/cmdline" | grep -q ShellServer; }
            pid="$(cat "$dir/server.pid" 2>/dev/null)"
            rm -f "$dir/server.pid"
            if [ -n "$pid" ] && alive "$pid"; then
              i=0
              while alive "$pid" && [ $i -lt 20 ]; do sleep 1; i=$((i + 1)); done
              if alive "$pid"; then kill -9 "$pid"; fi
            fi
            mkdir -p "$dir"
            (trap '' HUP; CLASSPATH='$$apk' app_process / me.aap.tunspot.server.ShellServer --daemon > "$dir/server.log" 2>&1 < /dev/null &)
            i=0
            while [ ! -s "$dir/server.pid" ] && [ $i -lt 25 ]; do sleep 0.2; i=$((i + 1)); done
            pid="$(cat "$dir/server.pid" 2>/dev/null)"
            if [ -n "$pid" ] && alive "$pid"; then
              echo "OK:$pid"
            else
              echo FAIL
              tail -n 10 "$dir/server.log" 2>/dev/null
            fi
        """.trimIndent()
    }

    private fun refresh(context: Context) {
        if (!::app.isInitialized) {
            app = context.applicationContext
            ServerConnection.addListener(serverListener)
        }
        publish(state.copy(paired = AdbKey.isPaired(app), wirelessDebugEnabled = wirelessDebugEnabled(app.contentResolver)))
    }

    private fun wirelessDebugEnabled(resolver: ContentResolver) =
        runCatching { Settings.Global.getInt(resolver, ADB_WIFI, 0) == 1 }.getOrNull()

    private fun onWirelessDebugChanged() {
        val wasEnabled = state.wirelessDebugEnabled
        refresh(app)
        cooldown.clear()
        if (wasEnabled == true || state.wirelessDebugEnabled != true || activeClients == 0 || !state.paired) return
        if (ServerConnection.isConnected() || launching || state.status == Status.PAIRING_WAIT ||
            state.status == Status.PAIRING
        ) return
        main.removeCallbacks(grace)
        stopDiscovery()
        startDiscovery()
    }

    private fun onServerAttached() {
        main.removeCallbacks(grace)
        main.removeCallbacks(attachTimeout)
        stopDiscovery()
        if (state.status != Status.PAIRING_WAIT && state.status != Status.PAIRING) setStatus(Status.IDLE)
    }

    private fun startDiscovery() {
        setStatus(Status.SEARCHING, "Searching for Wireless debugging…")
        (mdns ?: AdbMdns(app, ADB_CONNECT_SERVICE, ::onConnectPort).also { mdns = it }).start()
        launch()
    }

    private fun stopDiscovery() {
        main.removeCallbacks(discoveryTimeout)
        main.removeCallbacks(cooldownRetry)
        mdns?.stop()
        mdns = null
        connectPort = null
    }

    private fun onConnectPort(port: Int?) {
        connectPort = port
        launch()
    }

    private fun launch() {
        val port = connectPort ?: return
        if (launching || ServerConnection.isConnected()) return
        val remaining = cooldown[port]?.let { it - SystemClock.elapsedRealtime() } ?: 0L
        if (remaining > 0) {
            main.removeCallbacks(cooldownRetry)
            main.postDelayed(cooldownRetry, remaining)
            return
        }
        launching = true
        setStatus(Status.CONNECTING, "Connecting to Wireless debugging (port $port)…")
        val cmd = buildStartServerCommand(app.applicationInfo.sourceDir)
        bg.execute {
            val result = runCatching {
                if (ServerConnection.isConnected()) null
                else AdbClient("127.0.0.1", port, AdbKey.loadOrCreate(app)).use {
                    it.connect(timeoutMs = 10_000)
                    it.shell(cmd, timeoutMs = 35_000)
                }
            }
            main.post { onLaunched(port, result) }
        }
    }

    private fun onLaunched(port: Int, result: Result<String?>) {
        launching = false
        val fail = { msg: String ->
            cooldown[port] = SystemClock.elapsedRealtime() + COOLDOWN_MS
            setStatus(Status.ERROR, msg)
            TunSpotService.log(msg)
        }
        result.onSuccess { out ->
            val pid = out?.let { Regex("""^OK:(\d+)\r?$""", RegexOption.MULTILINE).find(it)?.groupValues?.get(1) }
            when {
                out == null -> onServerAttached()
                pid == null -> fail("ShellServer failed to start: ${out.lines().lastOrNull { it.isNotBlank() } ?: "no output"}")
                else -> {
                    TunSpotService.log("ShellServer started via Wireless ADB (PID $pid)")
                    if (ServerConnection.isConnected()) return onServerAttached()
                    setStatus(Status.STARTING, "Waiting for ShellServer to attach…")
                    main.removeCallbacks(attachTimeout)
                    main.postDelayed(attachTimeout, ATTACH_TIMEOUT_MS)
                }
            }
        }.onFailure { e ->
            if (e is AdbAuthException) {
                AdbKey.setPaired(app, false)
                stopDiscovery()
                val msg = "Wireless ADB authorization revoked — pair again"
                publish(state.copy(status = Status.ERROR, paired = false, message = msg))
                TunSpotService.log(msg)
            } else fail("Wireless ADB failed: ${e.message ?: e.javaClass.simpleName}")
        }
        // Temporary discovery of a background start.
        if (activeClients == 0) stopDiscovery()
    }

    private fun setStatus(status: Status, message: String = "") = publish(state.copy(status = status, message = message))

    private fun publish(new: State) {
        if (new == state) return
        state = new
        listeners.forEach { it(new) }
    }
}

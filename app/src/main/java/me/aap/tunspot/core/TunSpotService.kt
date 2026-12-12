package me.aap.tunspot.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.core.app.ServiceCompat
import me.aap.tunspot.ITunSpotCallback
import me.aap.tunspot.ITunSpotServer
import me.aap.tunspot.MainActivity
import me.aap.tunspot.R
import me.aap.tunspot.adb.AdbStarter
import me.aap.tunspot.server.ServerConnection
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Owns the router session: the hotspot of the shell server and the native engine on top of its TUN.
 *
 * The state is confined to the main thread. Blocking calls are serialized on [bg], their results and all the events are
 * posted to the main thread. The service stays in the foreground until the cleanup is completed, otherwise the process
 * could be frozen before the hotspot is stopped.
 */
class TunSpotService : Service() {
    enum class State { IDLE, STARTING, RUNNING, STOPPING }

    data class StateSnapshot(
        val state: State = State.IDLE,
        val hotspotActive: Boolean = false,
        val clients: Int = 0,
        val stats: TunEngine.Stats = TunEngine.Stats(),
        val message: String = "",
    )

    /** Called on the main thread. */
    interface Listener {
        fun onStateChanged(state: StateSnapshot)
        fun onLogChanged(log: String)
    }

    private inner class Session(val server: ITunSpotServer, val vpn: VpnState) {
        val token = Binder() // The server ends the session when this process dies.
        var searchDomain = vpn.searchDomain
        var poller: Future<*>? = null

        @Volatile
        var stopping = false

        val callback = object : ITunSpotCallback.Stub() {
            override fun onStateChanged(hotspotActive: Boolean, clients: Int, message: String?) = post {
                log("Hotspot: ${if (hotspotActive) "on" else "off"}, clients: $clients, $message")
                publish(snapshot.copy(hotspotActive = hotspotActive, clients = clients))
            }

            override fun onFailClosed(reason: String?) = post { stopRouter("Fail-closed: $reason") }
        }

        /** Runs [action] on the main thread unless the session is over. */
        fun post(action: () -> Unit) {
            main.post { if (session === this) action() }
        }
    }

    private var session: Session? = null
    private var lastStartId = 0
    private lateinit var vpnMonitor: VpnMonitor

    private val serverListener: (Boolean) -> Unit = {
        main.post {
            // The server may be already replaced by a new one, which knows nothing about the session.
            val server = session?.server
            if (server != null && ServerConnection.getServer()?.asBinder() != server.asBinder())
                stopRouter("ShellServer died! Check Wi-Fi Hotspot settings manually to prevent traffic leak.")
        }
    }

    override fun onCreate() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        vpnMonitor = VpnMonitor(this, ::onVpnStateChanged) { stopRouter("VPN disconnected") }
        vpnMonitor.start()
        ServerConnection.addListener(serverListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            stopRouter("Stopped by user")
        } else {
            // Mandatory after startForegroundService(), even if the router can't be started.
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(snapshot), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
            startRouter()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopRouter("Service destroyed")
        ServerConnection.removeListener(serverListener)
        vpnMonitor.stop()
    }

    override fun onBind(intent: Intent?) = null

    private fun startRouter() {
        if (session != null) return
        val vpn = vpnMonitor.currentState()
        val server = ServerConnection.getServer() ?: return finish("ShellServer is not connected")
        if (!vpn.active) return finish("VPN is not connected")
        if (!TunEngine.isLoaded) return finish("Native library is not loaded")

        val s = Session(server, vpn)
        session = s
        log("Starting: MTU ${vpn.mtu}, search domain '${vpn.searchDomain}'")
        publish(StateSnapshot(State.STARTING, message = "Starting"))
        bg.execute {
            val error = runCatching { open(s) }.getOrElse { it.message ?: it.toString() }
            s.post { if (error != null) stopRouter(error) else if (!s.stopping) onStarted(s) }
        }
    }

    /** @return the error message or null. */
    @WorkerThread
    private fun open(s: Session): String? {
        if (s.stopping) return null
        val pfd = s.server.startSession(s.token, s.vpn.mtu, s.callback) ?: return "ShellServer returned no TUN"
        if (s.stopping) { // The VPN may be already lost.
            pfd.close()
            return null
        }
        val started = TunEngine.nativeStart(pfd.detachFd(), s.vpn.mtu, s.vpn.searchDomain) { code, message ->
            s.post { stopRouter("Engine error ($code): $message") }
        }
        return if (started) null else "Native engine failed to start"
    }

    private fun onStarted(s: Session) {
        log("Router is running")
        publish(snapshot.copy(state = State.RUNNING, message = "Running"))
        s.poller = bg.scheduleWithFixedDelay({
            val stats = TunEngine.getStats()
            s.post { if (!s.stopping) publish(snapshot.copy(stats = stats)) }
        }, 0, 1, TimeUnit.SECONDS)
    }

    private fun stopRouter(reason: String) {
        val s = session ?: return stopSelf(lastStartId)
        if (s.stopping) return
        s.stopping = true
        s.poller?.cancel(false)
        log("Stopping: $reason")
        publish(snapshot.copy(state = State.STOPPING, message = reason))
        bg.execute {
            TunEngine.nativeStop()
            val error = runCatching { s.server.stopSession() }.exceptionOrNull()
            s.post {
                if (error != null) log(
                    "WARNING: ShellServer failed to stop the session ($error). The Wi-Fi hotspot may still be active " +
                        "on the default network, bypassing the VPN. Turn off Hotspot manually if needed!",
                )
                // IllegalStateException is the server reporting an active hotspot, other errors tell nothing about it.
                finish(reason, error is IllegalStateException || error != null && snapshot.hotspotActive)
            }
        }
    }

    private fun finish(reason: String, hotspotActive: Boolean = false) {
        session = null
        log("Stopped: $reason")
        publish(StateSnapshot(hotspotActive = hotspotActive, message = reason))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId) // Does nothing if a new start request is pending.
    }

    private fun onVpnStateChanged(vpn: VpnState) {
        val s = session ?: return
        if (!vpn.active || s.stopping || vpn.searchDomain == s.searchDomain) return
        s.searchDomain = vpn.searchDomain
        log("Search domain: '${vpn.searchDomain}'")
        bg.execute { TunEngine.nativeUpdateConfig(vpn.searchDomain) }
    }

    private fun publish(new: StateSnapshot) {
        val old = snapshot
        if (new == old) return
        snapshot = new
        listeners.forEach { it.onStateChanged(new) }
        if (session != null && (new.state != old.state || new.clients != old.clients))
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(new))
    }

    private fun notification(state: StateSnapshot): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, TunSpotService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when (state.state) {
            State.IDLE, State.STARTING -> getString(R.string.notification_starting)
            State.RUNNING -> getString(R.string.notification_running, state.clients)
            State.STOPPING -> getString(R.string.notification_stopping)
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_router)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    companion object {
        private const val TAG = "TunSpot"
        private const val ACTION_START = "me.aap.tunspot.START"
        private const val ACTION_STOP = "me.aap.tunspot.STOP"
        private const val CHANNEL_ID = "tunspot_router"
        private const val NOTIFICATION_ID = 1
        private const val MAX_LOG_ENTRIES = 200
        private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")

        private val main = Handler(Looper.getMainLooper())

        // Outlives the service, so a new session never overlaps with the cleanup of the previous one.
        private val bg = Executors.newSingleThreadScheduledExecutor()

        private val listeners = LinkedHashSet<Listener>()
        private val logs = ArrayDeque<String>()
        private var snapshot = StateSnapshot()

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TunSpotService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TunSpotService::class.java).setAction(ACTION_STOP))
        }

        /** Reports the current state and log immediately. */
        @MainThread
        fun addListener(listener: Listener) {
            listeners.add(listener)
            listener.onStateChanged(snapshot)
            listener.onLogChanged(logs.joinToString("\n"))
        }

        @MainThread
        fun removeListener(listener: Listener) {
            listeners.remove(listener)
        }

        @MainThread
        fun log(message: String) {
            Log.i(TAG, message)
            if (logs.size == MAX_LOG_ENTRIES) logs.removeFirst()
            logs.addLast("${LocalTime.now().format(TIME_FORMAT)} $message")
            if (listeners.isEmpty()) return
            val text = logs.joinToString("\n")
            listeners.forEach { it.onLogChanged(text) }
        }

        /** Does not use [bg]: a slow server must not delay the stop of the engine. */
        @WorkerThread
        fun runDiagnostics(context: Context): String {
            val server = ServerConnection.getServer()
                ?.let { s -> runCatching { s.diagnostics }.getOrElse { "failed ($it)" } } ?: "not connected"
            val vpn = VpnMonitor.query(context)
            return """
                |Diagnostics
                |[ShellServer]
                |$server
                |[Wireless ADB]
                |${AdbStarter.diagnostics(context)}
                |[VPN]
                |Active: ${vpn.active}, MTU: ${vpn.mtu}, domain: '${vpn.searchDomain}', DNS: ${vpn.dnsServers}
                |A VPN is not visible to excluded apps. If Tailscale is connected, but not shown here, make sure that
                |TunSpot is not excluded in Tailscale settings (App split tunneling).
                |[Engine]
                |Native library loaded: ${TunEngine.isLoaded}
            """.trimMargin()
        }
    }
}

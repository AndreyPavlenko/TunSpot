package me.aap.tunspot.server

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import me.aap.tunspot.ITunSpotCallback
import me.aap.tunspot.ITunSpotServer
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.net.InetAddress
import java.time.LocalDateTime
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

private const val APP_PKG = "me.aap.tunspot"
private const val PID_FILE = "/data/local/tmp/tunspot/server.pid"
private const val TEST_NETWORK_SERVICE = "test_network"
private const val SAMSUNG_WIFI_SHARING = "wifi_ap_wifi_sharing"

private const val TUN_ADDRESS = "10.111.0.1/24"
private const val DNS_ADDRESS = "10.111.0.2"
private const val MIN_MTU = 1280
private const val MAX_MTU = 1500

private const val ATTACH_RETRY_MS = 2000L
private const val NETWORK_TIMEOUT_MS = 5000L

/** Goes to server.log, stdout is redirected there by start-shell-server.sh. */
internal fun log(message: String, e: Throwable? = null) {
    println("${LocalDateTime.now()} $message")
    e?.printStackTrace(System.out)
}

private fun exec(vararg cmd: String): String {
    val process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
    val out = process.inputStream.bufferedReader().use { it.readText() }.trim()
    check(process.waitFor() == 0) { "'${cmd.joinToString(" ")}' failed: $out" }
    return out
}

// The settings provider is not reachable through ContentResolver: this process is not registered in ActivityManager.
private fun getWifiSharing() = exec("cmd", "settings", "get", "secure", SAMSUNG_WIFI_SHARING)

private fun setWifiSharing(value: String) = exec("cmd", "settings", "put", "secure", SAMSUNG_WIFI_SHARING, value)

/**
 * System services check that the calling package belongs to the calling UID, so managers must see the shell package.
 * [base] must be a fresh ContextImpl with an empty service cache.
 */
private class ShellContext(base: Context) : ContextWrapper(base) {
    init {
        base.javaClass.getDeclaredMethod("setOuterContext", Context::class.java)
            .apply { isAccessible = true }.invoke(base, this)
    }

    override fun getOpPackageName() = SHELL_PKG

    override fun getAttributionSource() =
        AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PKG).build()

    override fun getApplicationContext(): Context = this
}

/**
 * Privileged part of TunSpot, runs as the shell user in an app_process.
 *
 * Owns a session: TUN interface, test network on top of it and Wi-Fi hotspot with this network as the upstream.
 * The session ends when the client dies, and is torn down hotspot first, so clients never outlive the tunnel.
 */
class ShellServer private constructor(
    private val context: Context,
    private val bypassed: Boolean,
) : ITunSpotServer.Stub() {
    /** Cleanup actions run in the reverse order, after the hotspot is stopped. */
    private class Session(val callback: ITunSpotCallback?) {
        private val cleanup = ArrayDeque<Pair<String, () -> Unit>>()

        /** Returns false if the hotspot is still active. */
        var stopHotspot: () -> Boolean = { true }

        fun onClose(what: String, action: () -> Unit) = cleanup.push(what to action)

        /**
         * Returns false if the hotspot is still active. Nothing else is cleaned up then: without the test network the
         * hotspot would fall back to the default one. May be called again.
         */
        fun close(): Boolean {
            if (!stopHotspot()) return false
            while (true) {
                val (what, action) = cleanup.poll() ?: return true
                runCatching(action).onFailure { log("Cleanup failed: $what", it) }
            }
        }
    }

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val guard = runCatching { TetherGuard(Tethering(context), connectivity, ::onState) }
    private val notifier = Executors.newSingleThreadExecutor()
    private val lock = Any() // Serializes session start and stop.

    @Volatile
    private var session: Session? = null

    private val handler = Handler(Looper.getMainLooper())
    private var appBinder: IBinder? = null // Death is not reported for a garbage collected proxy.
    private var attachError: String? = null

    override fun startSession(clientToken: IBinder, mtu: Int, callback: ITunSpotCallback?): ParcelFileDescriptor =
        synchronized(lock) {
            stopSession()
            val s = Session(callback)
            session = s
            try {
                open(s, clientToken, mtu.coerceIn(MIN_MTU, MAX_MTU)).also { log("Session started") }
            } catch (e: Throwable) {
                log("Failed to start session", e)
                stop(s)
                throw IllegalStateException("Failed to start session: ${e.message ?: e}", e)
            }
        }

    override fun stopSession() {
        synchronized(lock) { check(session?.let(::stop) != false) { "Wi-Fi hotspot is still active" } }
    }

    override fun getDiagnostics(): String {
        fun available(block: () -> Any?) =
            runCatching(block).fold({ if (it == null) "unavailable" else "available" }, { "unavailable ($it)" })
        return """
            UID: ${Process.myUid()}
            Android API: ${Build.VERSION.SDK_INT}
            Hidden API bypass: $bypassed
            TestNetworkManager: ${available { context.getSystemService(TEST_NETWORK_SERVICE) }}
            TetheringManager/ITetheringConnector: ${available { guard.getOrThrow() }}
            TetheringRequestParcel.connectivityScope: ${guard.map { it.tethering.hasConnectivityScope }.getOrNull()}
            Samsung $SAMSUNG_WIFI_SHARING: ${runCatching(::getWifiSharing).getOrElse { it.message }}
            Session: ${if (session == null) "inactive" else "active"}
            Clients: ${getClientCount()}
        """.trimIndent()
    }

    override fun getClientCount(): Int = guard.getOrNull()?.getClientCount() ?: 0

    override fun ping() = Unit

    @SuppressLint("WrongConstant") // TRANSPORT_TEST is hidden.
    private fun open(s: Session, clientToken: IBinder, mtu: Int): ParcelFileDescriptor {
        val guard = guard.getOrThrow()
        val testNetworks = context.getSystemService(TEST_NETWORK_SERVICE) ?: error("TestNetworkManager is unavailable")

        val death = IBinder.DeathRecipient {
            log("Client died")
            stop(s)
        }
        clientToken.linkToDeath(death, 0)
        s.onClose("client token") { clientToken.unlinkToDeath(death, 0) }

        // A running hotspot keeps its upstream and would be started with the old one.
        check(guard.stopWifi()) { "Can't stop the active Wi-Fi hotspot" }

        val sharing = runCatching(::getWifiSharing).getOrNull()
        if (sharing == "0") {
            s.onClose(SAMSUNG_WIFI_SHARING) { setWifiSharing(sharing) }
            setWifiSharing("1")
        }

        val address = LinkAddress::class.java.create(TUN_ADDRESS)
        val tun = try {
            testNetworks.call("createTunInterface", listOf(address))!!
        } catch (e: NoSuchMethodException) {
            testNetworks.call("createTunInterface", arrayOf(address))!!
        }
        val fd = tun.call("getFileDescriptor") as ParcelFileDescriptor
        s.onClose("TUN") { fd.close() }
        val iface = tun.call("getInterfaceName") as String

        // IPv4 only: without an IPv6 route clients can't bypass the tunnel over IPv6.
        val link = LinkProperties().apply {
            interfaceName = iface
            setLinkAddresses(listOf(address))
            val default = IpPrefix(InetAddress.getByName("0.0.0.0"), 0)
            addRoute(RouteInfo::class.java.create(default, null, iface, RouteInfo.RTN_UNICAST))
            setDnsServers(listOf(InetAddress.getByName(DNS_ADDRESS)))
            setMtu(mtu)
        }
        val network = CompletableFuture<Network>()
        s.onClose("test network") {
            network.getNow(null)?.let { testNetworks.call("teardownTestNetwork", it) }
        }
        val networkToken = Binder()
        try {
            testNetworks.call("setupTestNetwork", link, false, networkToken)
        } catch (e: NoSuchMethodException) {
            testNetworks.call("setupTestNetwork", iface, networkToken)
        }

        // The system tears down a network that satisfies no request.
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(available: Network) {
                network.complete(available)
            }

            override fun onLost(lost: Network) = guard.failClosed("Test network is lost")
        }
        @Suppress("DEPRECATION") // The only public way to create TestNetworkSpecifier.
        val request = NetworkRequest.Builder()
            .addTransportType(TRANSPORT_TEST)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
            .setNetworkSpecifier(iface)
            .build()
        connectivity.requestNetwork(request, networkCallback)
        s.onClose("network request") { connectivity.unregisterNetworkCallback(networkCallback) }
        runCatching { network.get(NETWORK_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            .onFailure { error("Test network is not available: $it") }

        s.onClose("test network preference") { preferTestNetworks(guard, false) }
        preferTestNetworks(guard, true)

        s.stopHotspot = {
            guard.disarm()
            guard.stopWifi()
        }
        guard.arm { onFailClosed(s, it) }
        guard.startWifi()
        return ParcelFileDescriptor.dup(fd.fileDescriptor)
    }

    private fun preferTestNetworks(guard: TetherGuard, prefer: Boolean) {
        val code = guard.tethering.request("setPreferTestNetworks", prefer)
        check(code == 0) { "setPreferTestNetworks failed with error $code" }
    }

    /**
     * Does nothing if [s] is already replaced: its client may be reported dead after a new session is started.
     *
     * Returns false if the hotspot is still active. The session is retained then, so the next stop tries again.
     */
    private fun stop(s: Session): Boolean {
        synchronized(lock) {
            if (session !== s) return true
            if (!s.close()) {
                log("Wi-Fi hotspot is still active, keeping its upstream")
                return false
            }
            session = null
            log("Session stopped")
            return true
        }
    }

    private fun onState(hotspotActive: Boolean, clients: Int, message: String) =
        notifyClient(session) { it.onStateChanged(hotspotActive, clients, message) }

    private fun onFailClosed(s: Session, reason: String) {
        log("Fail closed: $reason")
        notifyClient(s) { it.onFailClosed(reason) }
        // Cleanup waits for the events of the calling thread.
        thread { stop(s) }
    }

    private fun notifyClient(s: Session?, block: (ITunSpotCallback) -> Unit) {
        val callback = s?.callback ?: return
        notifier.execute { runCatching { block(callback) }.onFailure { log("Client callback failed: $it") } }
    }

    /** Publishes the binder to the app, now and after each restart of the app. */
    private fun attach() {
        val attached = try {
            publish()
        } catch (e: Exception) {
            if (e.toString() != attachError) log("Failed to attach to the app", e)
            attachError = e.toString()
            false
        }
        if (attached) {
            attachError = null
            log("Attached to the app")
        } else {
            handler.postDelayed(::attach, ATTACH_RETRY_MS)
        }
    }

    private fun publish(): Boolean {
        // Getting the provider would start the app, even a force-stopped one.
        val processes = context.getSystemService(ActivityManager::class.java).runningAppProcesses
        if (processes?.any { it.processName == APP_PKG } != true) return false

        val activityManager = ActivityManager::class.java.callStatic("getService")!!
        val token = Binder()
        val holder = activityManager.call("getContentProviderExternal", SERVER_AUTHORITY, 0, token, null)
            ?: return false
        try {
            val owner = (holder.javaClass.getField("info").get(holder) as ProviderInfo).packageName
            check(owner == APP_PKG) { "$SERVER_AUTHORITY belongs to $owner" }
            val provider = holder.javaClass.getField("provider").get(holder) ?: return false
            val extras = Bundle().apply { putBinder(KEY_SERVER, this@ShellServer) }
            val reply = provider.call(
                "call", context.attributionSource, SERVER_AUTHORITY, METHOD_ATTACH, null, extras,
            ) as Bundle?
            check(reply?.getBoolean(KEY_OK) == true) { "The app rejected the server" }
            appBinder = (provider.call("asBinder") as IBinder).apply {
                linkToDeath({ handler.post(::attach) }, 0)
            }
            return true
        } finally {
            // The reference would keep the app at the foreground priority.
            activityManager.call("removeContentProviderExternal", SERVER_AUTHORITY, token)
        }
    }

    private fun shutdown(status: Int): Nothing {
        runCatching { stopSession() }
        runCatching { guard.getOrNull()?.release() }
        exitProcess(status)
    }

    companion object {
        private lateinit var pidWatcher: FileObserver // Stops watching when garbage collected.

        @JvmStatic
        fun main(args: Array<String>) {
            val bypassed = HiddenApiBypass.addHiddenApiExemptions("L")
            @Suppress("DEPRECATION")
            Looper.prepareMainLooper()

            val activityThread = Class.forName("android.app.ActivityThread").callStatic("systemMain")!!
            val context = ShellContext(
                (activityThread.call("getSystemContext") as Context).createPackageContext(SHELL_PKG, 0),
            )
            val tetherPermission = context.checkSelfPermission("android.permission.TETHER_PRIVILEGED")
            if (tetherPermission != PackageManager.PERMISSION_GRANTED) {
                runCatching { exec("cmd", "appops", "set", SHELL_PKG, "WRITE_SETTINGS", "allow") }
                    .onFailure { log("Failed to allow WRITE_SETTINGS", it) }
            }

            val server = ShellServer(context, bypassed)
            // If the process dies with an active session, the hotspot falls back to the default network.
            Thread.setDefaultUncaughtExceptionHandler { thread, e ->
                log("Uncaught exception in ${thread.name}", e)
                server.shutdown(1)
            }

            val pidFile = File(PID_FILE)
            pidFile.parentFile!!.mkdirs()
            pidFile.writeText("${Process.myPid()}\n")
            pidWatcher = object : FileObserver(pidFile, FileObserver.DELETE_SELF) {
                override fun onEvent(event: Int, path: String?) {
                    log("PID file is removed, exiting")
                    server.shutdown(0)
                }
            }.apply { startWatching() }

            // All service proxies become stale after a system_server restart.
            (ActivityManager::class.java.callStatic("getService")!!.call("asBinder") as IBinder)
                .linkToDeath({ exitProcess(1) }, 0)

            log("Server started, PID ${Process.myPid()}")
            server.attach()
            Looper.loop()
        }
    }
}

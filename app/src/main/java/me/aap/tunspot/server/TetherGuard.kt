package me.aap.tunspot.server

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import java.lang.reflect.Executable
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Supplier
import kotlin.concurrent.withLock

internal const val SHELL_PKG = "com.android.shell"
internal const val TRANSPORT_TEST = 7 // NetworkCapabilities.TRANSPORT_TEST, hidden

private const val TETHERING_WIFI = 0
private const val CONNECTIVITY_SCOPE_GLOBAL = 1
private val WIFI_AP_PREFIXES = listOf("wlan", "swlan", "softap", "ap")

// TetheringManager.TETHER_ERROR_*
private const val NO_ERROR = 0
private const val INTERNAL_ERROR = 5
private const val NO_CHANGE_TETHERING_PERMISSION = 14
private const val DUPLICATE_REQUEST = 18

private const val GRACE_MS = 3000L
private const val REQUEST_TIMEOUT_MS = 5000L
private const val START_TIMEOUT_MS = 15000L
private const val STOP_TIMEOUT_MS = 5000L
private const val START_ATTEMPTS = 10
private const val START_RETRY_MS = 500L

/** Calls the public method that accepts [args]. Overloads are resolved by argument types, not by position. */
internal fun Any.call(name: String, vararg args: Any?): Any? = javaClass.invoke(this, name, args)

internal fun Class<*>.callStatic(name: String, vararg args: Any?): Any? = invoke(null, name, args)

@Suppress("UNCHECKED_CAST")
internal fun <T : Any> Class<T>.create(vararg args: Any?): T =
    unwrap { constructors.asList().accepting("<init>", this, args).newInstance(*args) as T }

private fun Class<*>.invoke(target: Any?, name: String, args: Array<out Any?>): Any? {
    val method = methods.filter { it.name == name }.accepting(name, this, args)
    method.isAccessible = true // Binder proxy classes are not public.
    return unwrap { method.invoke(target, *args) }
}

private fun <T : Executable> List<T>.accepting(name: String, owner: Class<*>, args: Array<out Any?>): T = firstOrNull {
    it.parameterCount == args.size && it.parameterTypes.zip(args).all { (type, arg) ->
        if (arg == null) !type.isPrimitive else type.kotlin.javaObjectType.isInstance(arg)
    }
} ?: throw NoSuchMethodException("${owner.name}.$name(${args.joinToString { it?.javaClass?.name ?: "null" }})")

private inline fun <T> unwrap(block: () -> T): T = try {
    block()
} catch (e: InvocationTargetException) {
    throw e.targetException
}

/** Hidden tethering API. [context] must report the package that belongs to the calling UID. */
internal class Tethering(context: Context) {
    // Not from getSystemService(): that instance would use the system package and be rejected by the service.
    val manager: Any = Class.forName("android.net.TetheringManager").create(
        context,
        Supplier { Class.forName("android.os.ServiceManager").callStatic("getService", "tethering") as IBinder? },
    )
    private val connector: Any = manager.javaClass.getDeclaredField("mConnector").run {
        isAccessible = true
        get(manager) ?: error("Tethering service is not connected")
    }
    private val requestType = connectorMethod("startTethering").parameterTypes.first()
    private val listenerType = connectorMethod("startTethering").parameterTypes.last()
    private val scopeField = requestType.fields.firstOrNull { it.name == "connectivityScope" }

    val hasConnectivityScope get() = scopeField != null

    /** Calls an ITetheringConnector method that reports to a trailing IIntResultListener and returns its result. */
    fun request(name: String, vararg args: Any?, timeoutMs: Long = REQUEST_TIMEOUT_MS): Int {
        val listener = ResultListener()
        connector.call(name, *args, Proxy.newProxyInstance(javaClass.classLoader, arrayOf(listenerType), listener))
        return try {
            listener.result.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            error("$name timed out")
        }
    }

    /** TetheringRequestParcel for the Wi-Fi hotspot. */
    fun wifiRequest(exemptFromEntitlement: Boolean): Any = requestType.create().also {
        requestType.getField("tetheringType").setInt(it, TETHERING_WIFI)
        requestType.getField("exemptFromEntitlementCheck").setBoolean(it, exemptFromEntitlement)
        requestType.getField("showProvisioningUi").setBoolean(it, false)
        scopeField?.setInt(it, CONNECTIVITY_SCOPE_GLOBAL)
    }

    private fun connectorMethod(name: String): Method = connector.javaClass.methods.first { it.name == name }

    /** IIntResultListener.Stub can't be extended without the hidden SDK, so the single transaction is handled here. */
    private class ResultListener : Binder(), InvocationHandler {
        val result = CompletableFuture<Int>()

        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? =
            if (method.name == "asBinder") this else null

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface("android.net.IIntResultListener")
            result.complete(data.readInt())
            return true
        }
    }
}

/**
 * Controls the Wi-Fi hotspot and, while armed, stops all tethering once clients could reach an upstream other than the
 * test network.
 *
 * Events arrive on a private thread. [onState] is called under the lock and must not block.
 */
internal class TetherGuard(
    val tethering: Tethering,
    private val connectivity: ConnectivityManager,
    private val onState: (hotspotActive: Boolean, clients: Int, message: String) -> Unit,
) {
    private val thread = HandlerThread("TetherGuard").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = ReentrantLock()
    private val ifacesChanged = lock.newCondition()
    private val graceExpired: Runnable = Runnable { failClosed("Upstream is not the tunnel") }

    private var upstream: Network? = null
    private var upstreamIsTestNetwork = false
    private var tetheredIfaces: Set<String>? = null // Wi-Fi only, null until the first event.
    private var clientCount = 0
    private var onFail: ((reason: String) -> Unit)? = null // Null when disarmed.
    private var seenTestUpstream = false // Since armed.

    private val events = Class.forName("android.net.TetheringManager\$TetheringEventCallback").let { type ->
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { proxy, method, args ->
            val arg = args?.firstOrNull()
            when (method.name) {
                "onUpstreamChanged" -> onUpstreamChanged(arg as Network?)
                "onTetheredInterfacesChanged" -> onTetheredChanged(arg as Collection<*>)
                "onClientsChanged" -> onClientsChanged((arg as Collection<*>).size)
                "equals" -> proxy === arg
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "TetherGuard"
                else -> null
            }
        }
    }

    init {
        tethering.manager.call("registerTetheringEventCallback", Executor { handler.post(it) }, events)
    }

    /**
     * The current upstream may be a stale one, so it is not checked until the hotspot is started.
     *
     * [onFail] is called at most once, without the lock. A failure in progress may be reported after [disarm].
     */
    fun arm(onFail: (reason: String) -> Unit): Unit = lock.withLock {
        seenTestUpstream = false
        this.onFail = onFail
    }

    fun disarm(): Unit = lock.withLock {
        onFail = null
        handler.removeCallbacks(graceExpired)
    }

    fun getClientCount(): Int = lock.withLock { clientCount }

    /** Starts the hotspot. The guard must be armed. */
    fun startWifi() {
        // Before Android 16 the exemption requires NETWORK_STACK, which the shell doesn't have.
        var exempt = true
        var code = NO_ERROR
        repeat(START_ATTEMPTS) {
            checkArmed()
            code = tethering.request(
                "startTethering", tethering.wifiRequest(exempt), SHELL_PKG, null, timeoutMs = START_TIMEOUT_MS,
            )
            when {
                code == NO_ERROR -> {
                    failIf(::checkUpstream)
                    return checkArmed()
                }
                code == NO_CHANGE_TETHERING_PERMISSION && exempt -> exempt = false
                // The previous SoftAp may be still shutting down.
                code == INTERNAL_ERROR || code == DUPLICATE_REQUEST -> Thread.sleep(START_RETRY_MS)
                else -> error("startTethering failed with error $code")
            }
        }
        error("startTethering failed with error $code")
    }

    /** Returns false if the hotspot is still active. */
    fun stopWifi(): Boolean {
        val code = runCatching { tethering.request("stopTethering", TETHERING_WIFI, SHELL_PKG, null) }
        if (code.getOrNull() == NO_ERROR && awaitWifiOff()) return true
        stopAllTethering()
        return awaitWifiOff()
    }

    fun failClosed(reason: String) = failIf { reason }

    fun release() {
        disarm()
        tethering.manager.call("unregisterTetheringEventCallback", events)
        thread.quitSafely()
    }

    /** Does not wait for the hotspot to stop. */
    private fun stopAllTethering() {
        runCatching { tethering.manager.call("stopAllTethering") }.onFailure { log("stopAllTethering failed", it) }
    }

    /** Calls [update] under the lock and fails closed if it returns a reason. Must be called without the lock. */
    private inline fun failIf(update: () -> String?) {
        val (reason, report) = lock.withLock {
            val reason = update() ?: return
            val report = onFail ?: return
            disarm()
            reason to report
        }
        stopAllTethering()
        report(reason)
    }

    private fun checkArmed() = check(lock.withLock { onFail != null }) { "Stopped by the tether guard" }

    private fun awaitWifiOff(): Boolean = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(STOP_TIMEOUT_MS)
        while (tetheredIfaces?.isEmpty() != true) {
            if (left <= 0) return@withLock false
            left = ifacesChanged.awaitNanos(left)
        }
        true
    }

    /** Returns the reason to fail closed or null. */
    private fun checkUpstream(): String? {
        if (upstreamIsTestNetwork) seenTestUpstream = true
        when {
            onFail == null || upstream == null || upstreamIsTestNetwork -> handler.removeCallbacks(graceExpired)
            seenTestUpstream || clientCount > 0 -> return "Upstream is not the tunnel, $clientCount client(s) connected"
            // At startup tethering may pick the default network before it sees the test one.
            !handler.hasCallbacks(graceExpired) -> handler.postDelayed(graceExpired, GRACE_MS)
        }
        return null
    }

    @SuppressLint("WrongConstant") // TRANSPORT_TEST is hidden.
    private fun onUpstreamChanged(network: Network?) {
        // A vanished network has no capabilities and is treated as a foreign one.
        val test = network != null && connectivity.getNetworkCapabilities(network)?.hasTransport(TRANSPORT_TEST) == true
        failIf {
            upstream = network
            upstreamIsTestNetwork = test
            checkUpstream()
        }
    }

    /** Depending on the overload, [ifaces] are TetheringInterface objects or, in the deprecated one, names. */
    private fun onTetheredChanged(ifaces: Collection<*>) {
        val wifi = ifaces.filterNotNull().mapNotNullTo(HashSet<String>()) { iface ->
            when {
                iface is String -> iface.takeIf { WIFI_AP_PREFIXES.any { prefix -> iface.startsWith(prefix) } }
                iface.call("getType") == TETHERING_WIFI -> iface.call("getInterface") as String
                else -> null
            }
        }
        lock.withLock {
            if (wifi == tetheredIfaces) return
            tetheredIfaces = wifi
            ifacesChanged.signalAll()
            notifyState(if (wifi.isEmpty()) "Hotspot is off" else "Hotspot is on: ${wifi.joinToString()}")
        }
    }

    private fun onClientsChanged(count: Int) {
        failIf {
            if (count == clientCount) return
            clientCount = count
            notifyState("Clients: $count")
            checkUpstream()
        }
    }

    private fun notifyState(message: String) = onState(!tetheredIfaces.isNullOrEmpty(), clientCount, message)
}

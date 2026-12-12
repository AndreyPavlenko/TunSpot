package me.aap.tunspot.server

import android.os.IBinder
import me.aap.tunspot.ITunSpotServer
import java.util.concurrent.CopyOnWriteArraySet

/**
 * App-side holder of the shell server binder.
 *
 * Listeners run under the object's monitor, so they see states in order. They are called on arbitrary threads and
 * must not block.
 */
object ServerConnection {
    private class Link(val server: ITunSpotServer) : IBinder.DeathRecipient {
        override fun binderDied() = onServerDied(this)
    }

    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    private var link: Link? = null

    @Synchronized
    fun isConnected(): Boolean = link != null

    @Synchronized
    fun getServer(): ITunSpotServer? = link?.server

    @Synchronized
    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
        listener(link != null)
    }

    @Synchronized
    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    /** @throws android.os.RemoteException if [server] is already dead, the previous server is kept then. */
    @Synchronized
    fun onServerAttached(server: ITunSpotServer) {
        val new = Link(server)
        server.asBinder().linkToDeath(new, 0)
        link?.let { it.server.asBinder().unlinkToDeath(it, 0) }
        link = new
        listeners.forEach { it(true) }
    }

    @Synchronized
    private fun onServerDied(dead: Link) {
        if (link !== dead) return
        link = null
        listeners.forEach { it(false) }
    }
}

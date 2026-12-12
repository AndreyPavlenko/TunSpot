package me.aap.tunspot.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import androidx.core.app.ServiceCompat
import me.aap.tunspot.R

/** Discovers the pairing port of Wireless debugging and asks for the pairing code in the notification. */
class AdbPairingService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stopSelf() }
    private var mdns: AdbMdns? = null
    private var port: Int? = null
    private var pairingInProgress = false
    private var stopping = false

    override fun onCreate() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.adb_channel_name), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent?.action == ACTION_CANCEL -> stopSelf()
            intent?.action == ACTION_REPLY && mdns != null -> reply(intent)
            else -> start()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mdns?.stop()
        mdns = null
        main.removeCallbacks(timeout)
        AdbStarter.onPairingState(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    override fun onBind(intent: Intent?) = null

    private fun start() {
        val initialText = text()
        // Mandatory after startForegroundService().
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(initialText, port != null), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, TIMEOUT_MS)
        if (mdns == null) mdns = AdbMdns(this, ADB_PAIRING_SERVICE) {
            port = it
            if (stopping) return@AdbMdns
            if (pairingInProgress) AdbStarter.onPairingState(true, port) else update()
        }.also { it.start() }
        AdbStarter.onPairingState(true, port, initialText)
    }

    private fun reply(intent: Intent) {
        if (pairingInProgress || stopping) return
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()?.trim().orEmpty()
        val p = port
        when {
            p == null -> update(getString(R.string.adb_pairing_port_lost))
            code.isEmpty() -> update(getString(R.string.adb_pairing_code_empty))
            else -> {
                pairingInProgress = true
                notify(notification(getString(R.string.adb_pairing_in_progress), false))
                AdbStarter.pairManual(this, p, code) { result ->
                    pairingInProgress = false
                    result.onSuccess {
                        stopping = true
                        mdns?.stop()
                        mdns = null
                        stopSelf()
                    }.onFailure { e ->
                        // Destroyed meanwhile.
                        if (mdns != null && !stopping) {
                            update(getString(R.string.adb_pairing_failed, e.message ?: e.javaClass.simpleName))
                        }
                    }
                }
            }
        }
    }

    private fun text() = port?.let { getString(R.string.adb_pairing_found, it) } ?: getString(R.string.adb_pairing_searching)

    private fun update(text: String = text()) {
        notify(notification(text, port != null))
        AdbStarter.onPairingState(true, port, text)
    }

    private fun notify(n: Notification) = getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)

    private fun notification(text: String, input: Boolean): Notification {
        val cancel = PendingIntent.getService(
            this, 0, Intent(this, AdbPairingService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_pairing)
            .setContentTitle(getString(R.string.adb_pairing_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(!input)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (input) {
            // Explicit and mutable: the system fills in the RemoteInput results.
            val reply = PendingIntent.getService(
                this, 0, Intent(this, AdbPairingService::class.java).setAction(ACTION_REPLY),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            val remoteInput = RemoteInput.Builder(KEY_CODE).setLabel(getString(R.string.adb_code_hint)).build()
            builder.addAction(
                Notification.Action.Builder(null, getString(R.string.adb_enter_code), reply).addRemoteInput(remoteInput)
                    .build(),
            )
        }
        return builder.addAction(Notification.Action.Builder(null, getString(R.string.adb_cancel), cancel).build())
            .build()
    }

    companion object {
        private const val ACTION_START = "me.aap.tunspot.adb.PAIR_START"
        private const val ACTION_REPLY = "me.aap.tunspot.adb.PAIR_REPLY"
        private const val ACTION_CANCEL = "me.aap.tunspot.adb.PAIR_CANCEL"
        private const val CHANNEL_ID = "tunspot_pairing"
        private const val NOTIFICATION_ID = 2
        private const val KEY_CODE = "code"
        private const val TIMEOUT_MS = 5 * 60_000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, AdbPairingService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AdbPairingService::class.java))
        }
    }
}

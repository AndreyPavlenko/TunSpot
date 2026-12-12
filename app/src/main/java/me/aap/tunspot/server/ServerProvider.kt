package me.aap.tunspot.server

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import me.aap.tunspot.ITunSpotServer

internal const val SERVER_AUTHORITY = "me.aap.tunspot.server"
internal const val METHOD_ATTACH = "attach"
internal const val KEY_SERVER = "server"
internal const val KEY_OK = "ok"

/** Receives the [ShellServer] binder. Must be exported, the shell UID can't reach it otherwise. */
class ServerProvider : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != Process.SHELL_UID && uid != Process.ROOT_UID) throw SecurityException("UID $uid is not allowed")
        if (method != METHOD_ATTACH) return super.call(method, arg, extras)

        val binder = requireNotNull(extras?.getBinder(KEY_SERVER)) { "No server binder" }
        ServerConnection.onServerAttached(ITunSpotServer.Stub.asInterface(binder))
        return Bundle().apply { putBoolean(KEY_OK, true) }
    }

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?):
        Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

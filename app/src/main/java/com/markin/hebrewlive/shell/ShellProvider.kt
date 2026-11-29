package com.markin.hebrewlive.shell

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Log

/**
 * Where the call-audio process ([ShellMain]) hands its binder to the app. Only a caller with the shell's uid and
 * the token [ShellLink] gave that process is taken; anyone else gets null.
 */
class ShellProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD || extras == null) return null
        val uid = Binder.getCallingUid()
        if (uid != Process.SHELL_UID) {
            Log.w(TAG, "binder from uid $uid refused")
            return null
        }
        val ctx = context ?: return null
        val binder = extras.getBinder(KEY_BINDER) ?: return null
        val token = extras.getString(KEY_TOKEN) ?: return null
        if (!ShellLink.accept(ctx, binder, token, extras.getInt(KEY_VERSION))) return null
        return Bundle().apply { putBinder(KEY_BINDER, ShellLink.appToken) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "HebrewLiveShell"
        const val METHOD = "binder"
        const val KEY_BINDER = "binder"
        const val KEY_TOKEN = "token"
        const val KEY_VERSION = "version"
    }
}

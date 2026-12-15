package com.overdrive.launcher.bundle

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * Core's shell-UID hook for the opt-in HOME entry (BundleContract.LAUNCHER_HOME_AUTHORITY):
 * call "setHomeEntry" with "on"/"off" or "homeEntry" to read; reply has boolean "on".
 */
class HomeEntryProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.SHELL_UID) {
            throw SecurityException("shell UID only")
        }
        val ctx = context ?: return null
        val alias = ComponentName(ctx.packageName, "com.overdrive.launcher.HomeAlias")
        val pm = ctx.packageManager
        var enabled = pm.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        when (method) {
            "homeEntry" -> Unit
            "setHomeEntry" -> when (arg) {
                "on" -> {
                    pm.setComponentEnabledSetting(
                        alias,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    enabled = true
                }
                "off" -> {
                    pm.setComponentEnabledSetting(
                        alias,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    enabled = false
                }
                else -> throw IllegalArgumentException("expected on or off")
            }
            else -> return null
        }
        return Bundle().apply { putBoolean("on", enabled) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}

package com.overdrive.launcher

import android.Manifest
import android.app.ActivityOptions
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.overdrive.glasskit.card.CardApp
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import com.overdrive.glasskit.card.CardApps
import com.overdrive.glasskit.card.CardCall
import com.overdrive.glasskit.card.CardContact
import com.overdrive.glasskit.card.NONE
import com.overdrive.glasskit.card.NO
import com.overdrive.glasskit.card.YES

data class AppEntry(
    val label: String,
    val icon: Drawable,
    val component: ComponentName,
    val pkg: String
)

/** Launches apps on the head unit, pulling tasks that were left on another display (e.g. the cluster) back to display 0. */
object LauncherLaunch {
    fun startIntent(context: Context, intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            val opts = ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle()
            context.startActivity(intent, opts)
            true
        } catch (_: Throwable) {
            try {
                context.startActivity(intent)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun startPackage(context: Context, pkg: String): Boolean {
        val launch = try { context.packageManager.getLaunchIntentForPackage(pkg) } catch (_: Throwable) { null } ?: return false
        return startIntent(context, launch)
    }

    fun startComponent(context: Context, target: ComponentName): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(target)
        return startIntent(context, intent)
    }

    /**
     * Asks core to launch [pkg] (same path the system bar uses): foreground user, display 0, shell fallback.
     * Used only when the launcher's own startActivity/launch intent could not open the app.
     */
    fun coreLaunch(context: Context, pkg: String): Boolean {
        val conn = try {
            (URL("http://127.0.0.1:8080/api/apps/launch").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 4000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        } catch (_: Throwable) {
            return false
        }
        return try {
            val bytes = JSONObject().put("package", pkg).toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val text = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            } catch (_: Throwable) { "" }
            code in 200..299 && try { JSONObject(text).optBoolean("success", false) } catch (_: Throwable) { false }
        } catch (_: Throwable) {
            false
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }
}

object InstalledApps {
    fun query(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = try { pm.queryIntentActivities(intent, 0) } catch (_: Throwable) { emptyList() }
        val seen = HashSet<String>()
        val out = ArrayList<AppEntry>(resolved.size)
        for (ri in resolved) {
            val ai = ri.activityInfo ?: continue
            if (ai.packageName == context.packageName) continue
            val key = ai.packageName + "/" + ai.name
            if (!seen.add(key)) continue
            val label = try { ri.loadLabel(pm).toString() } catch (_: Throwable) { ai.packageName }
            val icon = try { ri.loadIcon(pm) } catch (_: Throwable) { null }
            if (icon != null) out.add(AppEntry(label, icon, ComponentName(ai.packageName, ai.name), ai.packageName))
        }
        out.sortBy { it.label.lowercase() }
        return out
    }

    fun find(context: Context, pkg: String): AppEntry? = query(context).firstOrNull { it.pkg == pkg }

    fun iconBitmap(context: Context, drawable: Drawable, sizePx: Int = 96): Bitmap? {
        return try {
            drawable.toBitmap(sizePx, sizePx)
        } catch (_: Throwable) {
            try {
                val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(c)
                bmp
            } catch (_: Throwable) { null }
        }
    }

    fun cardApps(context: Context, apps: List<AppEntry>): CardApps {
        val map = HashMap<String, CardApp>()
        for (a in apps) {
            val bmp = try { iconBitmap(context, a.icon, 96) } catch (_: Throwable) { null }
            map[a.pkg] = CardApp(a.label, bmp, running = false, installed = true)
        }
        return CardApps(map)
    }

    fun defaultPackageFor(context: Context, role: String): String? {
        val pm = context.packageManager
        fun installed(pkg: String) = try { pm.getPackageInfo(pkg, 0); true } catch (_: Throwable) { false }
        fun resolve(intent: Intent): String? = try {
            pm.resolveActivity(intent, 0)?.activityInfo?.packageName
        } catch (_: Throwable) { null }
        return when (role) {
            "maps", "waze" -> listOf("com.waze", "com.google.android.apps.maps", "com.byd.naviapp", "com.autonavi.amapauto", "com.baidu.naviauto")
                .firstOrNull { installed(it) }
                ?: resolve(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=test")))
            "music" -> listOf("com.spotify.music", "com.google.android.apps.youtube.music", "com.netease.cloudmusic", "com.tencent.qqmusic", "com.kugou.android", "com.byd.music")
                .firstOrNull { installed(it) }
                ?: resolve(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio"))
            "phone" -> listOf("com.android.dialer", "com.google.android.dialer", "com.byd.dialer", "com.android.contacts")
                .firstOrNull { installed(it) }
                ?: resolve(Intent(Intent.ACTION_DIAL))
            "camera" -> listOf("com.byd.avc", "com.byd.camera", "com.byd.avm", "com.android.camera2")
                .firstOrNull { installed(it) }
                ?: resolve(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
            "overdrive" -> if (installed("com.overdrive.app")) "com.overdrive.app" else null
            else -> null
        }
    }
}

object PhoneFeed {
    fun read(context: Context): LauncherFeed.PhoneData {
        val hasContacts = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val hasCalls = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        val permitted = hasContacts || hasCalls
        val favs = ArrayList<CardContact>()
        if (hasContacts) {
            try {
                val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.STARRED
                )
                context.contentResolver.query(uri, projection, null, null, "${ContactsContract.CommonDataKinds.Phone.STARRED} DESC, ${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC")?.use { c ->
                    val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val seen = HashSet<String>()
                    while (c.moveToNext() && favs.size < 5) {
                        val name = c.getString(nameIdx)?.trim().orEmpty()
                        val number = c.getString(numIdx)?.trim().orEmpty()
                        if (name.isEmpty() || number.isEmpty()) continue
                        if (!seen.add(number)) continue
                        favs.add(CardContact(name, number, null))
                    }
                }
            } catch (_: Throwable) {}
        }
        val recents = ArrayList<CardCall>()
        if (hasCalls) {
            try {
                val projection = arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE)
                context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
                    val nameIdx = c.getColumnIndex(CallLog.Calls.CACHED_NAME)
                    val numIdx = c.getColumnIndex(CallLog.Calls.NUMBER)
                    val typeIdx = c.getColumnIndex(CallLog.Calls.TYPE)
                    val dateIdx = c.getColumnIndex(CallLog.Calls.DATE)
                    while (c.moveToNext() && recents.size < 6) {
                        val number = c.getString(numIdx)?.trim().orEmpty()
                        if (number.isEmpty()) continue
                        val name = c.getString(nameIdx)?.trim()?.takeIf { it.isNotEmpty() }
                        val type = when (c.getInt(typeIdx)) {
                            CallLog.Calls.INCOMING_TYPE -> 1
                            CallLog.Calls.OUTGOING_TYPE -> 2
                            CallLog.Calls.MISSED_TYPE -> 3
                            else -> 2
                        }
                        recents.add(CardCall(name, number, type, c.getLong(dateIdx)))
                    }
                }
            } catch (_: Throwable) {}
        }
        var connected = NO
        var deviceName: String? = null
        try {
            val adapter = BluetoothAdapter.getDefaultAdapter()
            if (adapter != null && adapter.isEnabled) {
                var state = BluetoothProfile.STATE_DISCONNECTED
                try { state = adapter.getProfileConnectionState(BluetoothProfile.A2DP) } catch (_: Throwable) {}
                if (state != BluetoothProfile.STATE_CONNECTED) {
                    try {
                        val headset = adapter.getProfileConnectionState(BluetoothProfile.HEADSET)
                        if (headset == BluetoothProfile.STATE_CONNECTED) state = headset
                    } catch (_: Throwable) {}
                }
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    connected = YES
                    deviceName = try {
                        adapter.bondedDevices?.firstOrNull { it.name != null }?.name
                    } catch (_: Throwable) { null }
                } else if (adapter.bondedDevices?.isNotEmpty() == true) {
                    connected = NO
                }
            }
        } catch (_: Throwable) {}
        return LauncherFeed.PhoneData(permitted, connected, deviceName, favs, recents)
    }
}

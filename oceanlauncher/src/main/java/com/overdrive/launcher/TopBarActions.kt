package com.overdrive.launcher

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager
import com.overdrive.rails.bar.BarContract
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Radio switches shown in the top bar: Wi-Fi and mobile data (4G). */
data class TopRadios(val wifiOn: Boolean, val mobileOn: Boolean) {
    fun signature(): String = (if (wifiOn) "1" else "0") + (if (mobileOn) "1" else "0")
}

/** Top-bar quick controls shared by the home strip and the global top band. */
object TopBarActions {
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "OceanLauncherTop").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    fun readRadios(context: Context): TopRadios {
        val app = context.applicationContext
        var wifiOn = false
        try {
            val wm = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) wifiOn = wm.isWifiEnabled
        } catch (_: Throwable) {}
        var cellular = false
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val active = cm.activeNetwork
                val caps = if (active != null) cm.getNetworkCapabilities(active) else null
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) wifiOn = true
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) cellular = true
                if (!cellular) {
                    val networks = try { cm.allNetworks } catch (_: Throwable) { null }
                    if (networks != null) {
                        for (n in networks) {
                            val c = cm.getNetworkCapabilities(n) ?: continue
                            if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                                cellular = true
                                break
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {}
        var mobileOn = cellular
        try {
            val data = Settings.Global.getInt(app.contentResolver, "mobile_data", -1)
            if (data >= 0) mobileOn = data != 0
        } catch (_: Throwable) {}
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val tm = app.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                if (tm != null) mobileOn = tm.isDataEnabled
            }
        } catch (_: Throwable) {}
        return TopRadios(wifiOn = wifiOn, mobileOn = mobileOn)
    }

    /** Opens the system Wi-Fi panel so a network can be chosen; falls back to Wi-Fi settings. */
    fun openWifiPicker(context: Context) {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                app.startActivity(Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Throwable) {}
        }
        try {
            app.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {}
    }

    /** Flips one radio through core's keymap fire route, which drives {@code svc} and keep-alives. */
    fun toggleRadio(context: Context, radio: String, onDone: ((Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        val state = readRadios(app)
        val enable = if (radio == "wifi") !state.wifiOn else !state.mobileOn
        io.execute {
            val ok = postJson("/api/keymap/fire",
                JSONObject().put("kind", "radio").put("radio", radio).put("enable", enable))
            if (onDone != null) main.post { onDone(ok) }
        }
    }

    /**
     * Starts a push-to-talk turn in OverDrive's running voice assistant. When the assistant is
     * turned off in settings, opens its settings card instead so the button always responds.
     */
    fun requestAssistant(context: Context, onOpenSettings: () -> Unit) {
        val app = context.applicationContext
        io.execute {
            val enabled = voiceAssistantEnabled()
            if (enabled == 0) {
                main.post(onOpenSettings)
                return@execute
            }
            try {
                val intent = Intent(BarContract.ACTION_VOICE_PTT)
                    .setPackage("com.overdrive.app")
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                app.sendBroadcast(intent)
            } catch (_: Throwable) {}
        }
    }

    /** 1 enabled, 0 disabled, -1 core unreachable. */
    private fun voiceAssistantEnabled(): Int {
        val res = request("GET", "/api/voice/status", "")
        if (res.first !in 200..299) return -1
        return try {
            val config = JSONObject(res.second).optJSONObject("config")
            if (config != null && config.optBoolean("enabled", false)) 1 else 0
        } catch (_: Throwable) {
            -1
        }
    }

    private fun postJson(path: String, body: JSONObject): Boolean {
        val res = request("POST", path, body.toString())
        if (res.first !in 200..299) return false
        return try {
            JSONObject(res.second).optBoolean("success", false)
        } catch (_: Throwable) {
            false
        }
    }

    private fun request(method: String, path: String, body: String): Pair<Int, String> {
        val conn = try {
            (URL("http://127.0.0.1:8080$path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 2200
                requestMethod = method
            }
        } catch (_: Throwable) {
            return Pair(-1, "")
        }
        return try {
            if (method == "POST") {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                val bytes = body.toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = try { stream?.bufferedReader()?.use { it.readText() }.orEmpty() } catch (_: Throwable) { "" }
            Pair(code, text)
        } catch (_: Throwable) {
            Pair(-1, "")
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }
}

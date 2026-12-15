package com.overdrive.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.overdrive.rails.RailsClient
import com.overdrive.rails.VehicleSnapshot
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class OceanLauncherActivity : Activity() {

    private lateinit var rails: RailsClient
    private lateinit var clockView: TextView
    private lateinit var dateView: TextView
    private lateinit var railsStateView: TextView
    private lateinit var blindSpotToggle: TextView
    private lateinit var speedView: TextView
    private lateinit var gearView: TextView
    private lateinit var batteryView: TextView
    private lateinit var lampsView: TextView
    private lateinit var blindSpotPanel: LinearLayout
    private lateinit var blindSpotTitle: TextView
    private lateinit var blindSpotDetail: TextView
    private lateinit var appsGrid: GridLayout

    @Volatile private var daemonBlindSpotEnabled = false
    private var lastLeft = false
    private var lastRight = false
    private var lastBsdLeft = false
    private var lastBsdRight = false

    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 15_000L)
        }
    }

    private val snapshotListener = RailsClient.SnapshotListener { snapshot, _ -> renderSnapshot(snapshot) }
    private val stateListener = RailsClient.StateListener { state, reason -> renderRailsState(state, reason) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rails = (application as OceanLauncherApp).rails
        setContentView(buildUi())
        rails.addStateListener(stateListener)
        rails.addSnapshotListener(snapshotListener)
    }

    override fun onStart() {
        super.onStart()
        rails.connect()
        refreshApps()
        refreshBlindSpotStatus()
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(clockTick)
        rails.disconnect()
    }

    override fun onDestroy() {
        rails.removeSnapshotListener(snapshotListener)
        rails.removeStateListener(stateListener)
        io.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    private fun updateClock() {
        val now = Date()
        clockView.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        dateView.text = SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(now)
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(22), dp(28), dp(22))
            setBackgroundColor(ContextCompat.getColor(context, R.color.ocean_bg))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val clockBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clockView = TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.ocean_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
            setTypeface(typeface, Typeface.BOLD)
        }
        dateView = TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.ocean_muted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        clockBox.addView(clockView)
        clockBox.addView(dateView)
        header.addView(clockBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val rightBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        railsStateView = TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.ocean_muted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.END
            text = "OverDrive: conectando..."
        }
        blindSpotToggle = TextView(this).apply {
            background = ContextCompat.getDrawable(context, R.drawable.bg_card)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener { setBlindSpotEnabled(!daemonBlindSpotEnabled) }
        }
        updateBlindSpotToggle()
        rightBox.addView(railsStateView)
        rightBox.addView(blindSpotToggle)
        header.addView(rightBox)
        root.addView(header)

        val metrics = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18) }
        }
        speedView = addMetric(metrics, "VELOCIDADE", "-- km/h")
        gearView = addMetric(metrics, "MARCHA", "--")
        batteryView = addMetric(metrics, "BATERIA", "--")
        lampsView = addMetric(metrics, "SETAS", "Setas desligadas")
        root.addView(metrics)

        blindSpotPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_card_warn)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        }
        blindSpotTitle = TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.ocean_warn_stroke))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
        }
        blindSpotDetail = TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.ocean_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(4), 0, 0)
        }
        blindSpotPanel.addView(blindSpotTitle)
        blindSpotPanel.addView(blindSpotDetail)
        root.addView(blindSpotPanel)

        val appsLabel = TextView(this).apply {
            text = "APLICATIVOS"
            setTextColor(ContextCompat.getColor(context, R.color.ocean_muted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            letterSpacing = 0.12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20); bottomMargin = dp(6) }
        }
        root.addView(appsLabel)
        appsGrid = GridLayout(this).apply {
            columnCount = 6
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        root.addView(
            appsGrid,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        return ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(ContextCompat.getColor(context, R.color.ocean_bg))
            addView(root)
        }
    }

    private fun addMetric(parent: LinearLayout, label: String, initial: String): TextView {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_card)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        val labelView = TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(context, R.color.ocean_muted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        val valueView = TextView(this).apply {
            text = initial
            setTextColor(ContextCompat.getColor(context, R.color.ocean_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(labelView)
        card.addView(valueView)
        parent.addView(card)
        return valueView
    }

    private fun refreshApps() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase(Locale.getDefault()) }
        appsGrid.removeAllViews()
        val screenWidth = resources.displayMetrics.widthPixels - dp(56)
        val cellWidth = screenWidth / appsGrid.columnCount
        for (ri in resolved.take(60)) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                layoutParams = GridLayout.LayoutParams().apply {
                    width = cellWidth
                    height = LinearLayout.LayoutParams.WRAP_CONTENT
                }
            }
            val icon = ImageView(this).apply {
                setImageDrawable(ri.loadIcon(pm))
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
            }
            val name = TextView(this).apply {
                text = ri.loadLabel(pm)
                setTextColor(ContextCompat.getColor(context, R.color.ocean_text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, 0)
            }
            val target = ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)
            cell.setOnClickListener { launchComponent(target) }
            cell.addView(icon)
            cell.addView(name)
            appsGrid.addView(cell)
        }
    }

    private fun launchComponent(target: ComponentName) {
        try {
            val intent = Intent().apply {
                component = target
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            startActivity(intent)
        } catch (t: Throwable) {
            Toast.makeText(this, "Nao foi possivel abrir: ${target.packageName}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderRailsState(state: RailsClient.State, reason: Int) {
        val text = when (state) {
            RailsClient.State.CONNECTED -> "OverDrive conectado"
            RailsClient.State.CONNECTING -> when (reason) {
                RailsClient.REASON_BROKER_UNAVAILABLE -> "OverDrive indisponivel"
                RailsClient.REASON_CORE_ABSENT -> "Aguardando daemon"
                RailsClient.REASON_CORE_DIED -> "Reconectando ao daemon"
                RailsClient.REASON_REFUSED -> "Assinatura nao aceita"
                RailsClient.REASON_INCOMPATIBLE -> "Versao incompativel"
                else -> "Conectando ao OverDrive..."
            }
            else -> "OverDrive desconectado"
        }
        railsStateView.text = text
    }

    private fun updateBlindSpotToggle() {
        if (!::blindSpotToggle.isInitialized) return
        val on = daemonBlindSpotEnabled
        blindSpotToggle.text = if (on) "Ponto cego: ATIVO" else "Ponto cego: DESATIVADO"
        blindSpotToggle.setTextColor(
            ContextCompat.getColor(this, if (on) R.color.ocean_accent else R.color.ocean_muted)
        )
    }

    private fun refreshBlindSpotStatus() {
        io.execute {
            val enabled = queryBlindSpotEnabled()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                daemonBlindSpotEnabled = enabled
                updateBlindSpotToggle()
                updateBlindSpotCard()
            }
        }
    }

    private fun setBlindSpotEnabled(enable: Boolean) {
        blindSpotToggle.isEnabled = false
        blindSpotToggle.text = "Ponto cego: ..."
        io.execute {
            val ok = try {
                val saved = httpPost("/api/bs/tweak?enabled=$enable")
                val armed = httpPost(if (enable) "/api/bs/enable" else "/api/bs/disable")
                saved || armed
            } catch (t: Throwable) {
                false
            }
            val nowEnabled = if (ok) queryBlindSpotEnabled() else daemonBlindSpotEnabled
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                blindSpotToggle.isEnabled = true
                daemonBlindSpotEnabled = nowEnabled
                updateBlindSpotToggle()
                updateBlindSpotCard()
                if (!ok) {
                    Toast.makeText(
                        this,
                        "Nao foi possivel falar com o OverDrive (daemon rodando?)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun queryBlindSpotEnabled(): Boolean {
        return try {
            val conn = (URL("http://127.0.0.1:8080/api/bs/status").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 2000
                requestMethod = "GET"
            }
            try {
                val code = conn.responseCode
                val body = if (code in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    ""
                }
                if (code in 200..299) JSONObject(body).optBoolean("enabled", false) else false
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            false
        }
    }

    private fun httpPost(path: String): Boolean {
        val conn = (URL("http://127.0.0.1:8080$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 1500
            readTimeout = 2500
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Length", "0")
        }
        return try {
            conn.outputStream.use { }
            val code = conn.responseCode
            if (code in 200..299) conn.inputStream?.close()
            code in 200..299
        } finally {
            conn.disconnect()
        }
    }

    private fun renderSnapshot(s: VehicleSnapshot) {
        speedView.text = if (s.speedKmh.isNaN()) "-- km/h" else "${s.speedKmh.toInt()} km/h"
        gearView.text = when (s.gear) {
            VehicleSnapshot.GEAR_P -> "P"
            VehicleSnapshot.GEAR_R -> "R"
            VehicleSnapshot.GEAR_N -> "N"
            VehicleSnapshot.GEAR_D -> "D"
            VehicleSnapshot.GEAR_M -> "M"
            VehicleSnapshot.GEAR_S -> "S"
            else -> "--"
        }
        batteryView.text = if (s.socPct.isNaN()) "--" else {
            val range = if (s.rangeKm == VehicleSnapshot.UNKNOWN) "--" else s.rangeKm.toString()
            "${s.socPct.toInt()}% · $range km"
        }
        lastLeft = isLampOn(s, VehicleSnapshot.LAMP_TURN_LEFT)
        lastRight = isLampOn(s, VehicleSnapshot.LAMP_TURN_RIGHT)
        lampsView.text = when {
            lastLeft && lastRight -> "Pisca-alerta"
            lastLeft -> "Seta esquerda"
            lastRight -> "Seta direita"
            else -> "Setas desligadas"
        }
        lastBsdLeft = s.bsdLeft != VehicleSnapshot.UNKNOWN && s.bsdLeft > 0
        lastBsdRight = s.bsdRight != VehicleSnapshot.UNKNOWN && s.bsdRight > 0
        updateBlindSpotCard()
    }

    private fun updateBlindSpotCard() {
        if (!::blindSpotPanel.isInitialized) return
        if (lastLeft || lastRight || lastBsdLeft || lastBsdRight) {
            blindSpotPanel.visibility = View.VISIBLE
            val onlyLeft = (lastLeft || lastBsdLeft) && !(lastRight || lastBsdRight)
            val onlyRight = (lastRight || lastBsdRight) && !(lastLeft || lastBsdLeft)
            val side = when {
                onlyLeft -> "ESQUERDO"
                onlyRight -> "DIREITO"
                else -> "AMBOS OS LADOS"
            }
            blindSpotTitle.text = "PONTO CEGO · $side"
            val alert = (onlyLeft && lastBsdLeft) || (onlyRight && lastBsdRight) ||
                (!onlyLeft && !onlyRight && (lastBsdLeft || lastBsdRight))
            blindSpotDetail.text = when {
                daemonBlindSpotEnabled && alert -> "Veiculo no ponto cego · camera do retrovisor ativa na tela"
                daemonBlindSpotEnabled -> "Seta ativa · camera do retrovisor ativa na tela"
                alert -> "Veiculo no ponto cego · toque em 'Ponto cego' para ativar a camera"
                else -> "Seta ativa · toque em 'Ponto cego' para ativar a camera"
            }
        } else {
            blindSpotPanel.visibility = View.GONE
        }
    }

    private fun isLampOn(s: VehicleSnapshot, bit: Int): Boolean =
        (s.lampsKnown and bit) != 0 && (s.lamps and bit) != 0
}

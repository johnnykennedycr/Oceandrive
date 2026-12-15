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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class OceanLauncherActivity : Activity() {

    private lateinit var rails: RailsClient
    private lateinit var clockView: TextView
    private lateinit var dateView: TextView
    private lateinit var railsStateView: TextView
    private lateinit var speedView: TextView
    private lateinit var gearView: TextView
    private lateinit var batteryView: TextView
    private lateinit var lampsView: TextView
    private lateinit var blindSpotPanel: LinearLayout
    private lateinit var blindSpotTitle: TextView
    private lateinit var blindSpotDetail: TextView
    private lateinit var appsGrid: GridLayout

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
        railsStateView = TextView(this).apply {
            setTextColor(ContextCompat.getColor(context, R.color.ocean_muted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.END
            text = "OverDrive: conectando..."
        }
        header.addView(railsStateView)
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
        val left = isLampOn(s, VehicleSnapshot.LAMP_TURN_LEFT)
        val right = isLampOn(s, VehicleSnapshot.LAMP_TURN_RIGHT)
        lampsView.text = when {
            left && right -> "Pisca-alerta"
            left -> "Seta esquerda"
            right -> "Seta direita"
            else -> "Setas desligadas"
        }
        val bsdLeft = s.bsdLeft != VehicleSnapshot.UNKNOWN && s.bsdLeft > 0
        val bsdRight = s.bsdRight != VehicleSnapshot.UNKNOWN && s.bsdRight > 0
        val onlyLeft = (left || bsdLeft) && !(right || bsdRight)
        val onlyRight = (right || bsdRight) && !(left || bsdLeft)
        if (left || right || bsdLeft || bsdRight) {
            blindSpotPanel.visibility = View.VISIBLE
            val side = when {
                onlyLeft -> "ESQUERDO"
                onlyRight -> "DIREITO"
                else -> "AMBOS OS LADOS"
            }
            blindSpotTitle.text = "PONTO CEGO · $side"
            val alert = (onlyLeft && bsdLeft) || (onlyRight && bsdRight) ||
                (!onlyLeft && !onlyRight && (bsdLeft || bsdRight))
            blindSpotDetail.text = if (alert) {
                "Veiculo detectado no ponto cego · camera do retrovisor sera exibida aqui"
            } else {
                "Seta ativa · camera do retrovisor sera exibida aqui"
            }
        } else {
            blindSpotPanel.visibility = View.GONE
        }
    }

    private fun isLampOn(s: VehicleSnapshot, bit: Int): Boolean =
        (s.lampsKnown and bit) != 0 && (s.lamps and bit) != 0
}

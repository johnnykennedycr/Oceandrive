package com.overdrive.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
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

/**
 * OceanLauncher home: a minimalist dashboard inspired by modern car UIs (left car stage,
 * right map/media/climate cards, bottom dock, slide-up app drawer). Original implementation.
 */
class OceanLauncherActivity : Activity() {

    private data class AppEntry(val label: String, val icon: Drawable, val component: ComponentName)

    private lateinit var rails: RailsClient
    private lateinit var root: FrameLayout

    private lateinit var clockView: TextView
    private lateinit var dateView: TextView
    private lateinit var railsStateView: TextView
    private lateinit var blindSpotToggle: TextView

    private lateinit var carStage: CarStageView
    private lateinit var mapBackdrop: MapBackdropView
    private lateinit var gearChips: List<TextView>
    private lateinit var batteryView: TextView
    private lateinit var speedView: TextView
    private lateinit var speedUnit: TextView
    private lateinit var leftArrow: TextView
    private lateinit var rightArrow: TextView
    private lateinit var bsBanner: TextView
    private lateinit var mapBadge: TextView
    private lateinit var mapHint: TextView

    private lateinit var mediaCard: LinearLayout
    private lateinit var mediaLabel: TextView
    private lateinit var mediaTitle: TextView
    private lateinit var mediaSub: TextView
    private lateinit var climateCard: LinearLayout
    private lateinit var climateLabel: TextView
    private lateinit var climateValue: TextView
    private lateinit var climateSub: TextView

    private lateinit var dock: LinearLayout
    private lateinit var dockApps: LinearLayout
    private val dockIcons = mutableListOf<ImageView>()
    private lateinit var appsButton: ImageView
    private lateinit var homeButton: ImageView
    private lateinit var dockTemp: TextView
    private lateinit var dockFan: TextView

    private lateinit var drawerOverlay: FrameLayout
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerTitle: TextView
    private lateinit var drawerClose: TextView
    private lateinit var appsGrid: GridLayout
    private val appNameViews = mutableListOf<TextView>()
    private var installedApps: List<AppEntry> = emptyList()

    private var palette = DashPalettes.night
    private var isNight = true

    @Volatile private var daemonBlindSpotEnabled = false
    private var lastLeft = false
    private var lastRight = false
    private var lastBsdLeft = false
    private var lastBsdRight = false
    private var lastGear = VehicleSnapshot.UNKNOWN
    private var lastCharging = false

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
        applyPalette()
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

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::drawerOverlay.isInitialized && drawerOverlay.visibility == View.VISIBLE) {
            toggleDrawer()
        } else {
            super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    private fun roundRect(fill: Int, radiusDp: Int, stroke: Int? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(strokeDp).coerceAtLeast(1), stroke)
        }

    private fun updateClock() {
        val now = Date()
        clockView.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        dateView.text = SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(now)
    }

    // â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ UI construction â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

    private fun buildUi(): View {
        root = FrameLayout(this)

        val dashboard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(14))
        }
        root.addView(dashboard, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // â”€â”€ Top bar â”€â”€
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        clockView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(typeface, Typeface.BOLD)
        }
        dateView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(2), 0, 0)
        }
        topBar.addView(clockView)
        topBar.addView(dateView)
        topBar.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
        railsStateView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, dp(10), 0)
            text = "OverDrive: conectando..."
        }
        topBar.addView(railsStateView)
        blindSpotToggle = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { setBlindSpotEnabled(!daemonBlindSpotEnabled) }
        }
        topBar.addView(blindSpotToggle)
        dashboard.addView(topBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // â”€â”€ Main area: car stage (left) + right column â”€â”€
        val mainArea = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dashboard.addView(mainArea, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(12); bottomMargin = dp(12) })

        // Left: car stage.
        val carZone = FrameLayout(this)
        mainArea.addView(carZone, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.38f).apply {
            marginEnd = dp(12)
        })
        carStage = CarStageView(this)
        carZone.addView(carStage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val carTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), 0)
        }
        gearChips = listOf("P", "R", "N", "D").map { label ->
            TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
        }
        gearChips.forEach { chip ->
            carTop.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(4) })
        }
        carTop.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
        batteryView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            text = "--%"
        }
        carTop.addView(batteryView)
        carZone.addView(carTop, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ))

        val carBottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(16), 0, dp(16), dp(12))
        }
        val speedBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        speedView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
            setTypeface(typeface, Typeface.BOLD)
            text = "--"
        }
        speedUnit = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            text = "km/h"
            setPadding(dp(4), 0, 0, dp(8))
        }
        speedBox.addView(speedView)
        speedBox.addView(speedUnit)
        carBottom.addView(speedBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val arrowsBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        leftArrow = TextView(this).apply {
            text = "â—€"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        rightArrow = TextView(this).apply {
            text = "â–¶"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        arrowsBox.addView(leftArrow)
        arrowsBox.addView(rightArrow)
        carBottom.addView(arrowsBox)
        carZone.addView(carBottom, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ))

        bsBanner = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            visibility = View.GONE
            gravity = Gravity.CENTER
        }
        carZone.addView(bsBanner, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(86) })

        // Right column: map card + media/climate cards.
        val rightZone = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mainArea.addView(rightZone, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.62f))

        val mapCard = FrameLayout(this).apply {
            isClickable = true
            setOnClickListener { openMapOrDrawer() }
        }
        rightZone.addView(mapCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { bottomMargin = dp(12) })
        mapBackdrop = MapBackdropView(this)
        mapCard.addView(mapBackdrop, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        mapBadge = TextView(this).apply {
            text = "MAPA"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        mapCard.addView(mapBadge, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        ).apply { leftMargin = dp(14); topMargin = dp(14) })
        mapHint = TextView(this).apply {
            text = "Toque para abrir o mapa"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        mapCard.addView(mapHint, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply { rightMargin = dp(14); bottomMargin = dp(14) })

        val cardsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rightZone.addView(cardsRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(108)
        ))

        // Media card.
        mediaCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            setOnClickListener { toggleDrawer() }
        }
        cardsRow.addView(mediaCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(12)
        })
        mediaLabel = TextView(this).apply {
            text = "MÃDIA"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            letterSpacing = 0.12f
        }
        mediaCard.addView(mediaLabel)
        mediaTitle = TextView(this).apply {
            text = "Sem mÃ­dia tocando"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        }
        mediaCard.addView(mediaTitle)
        mediaSub = TextView(this).apply {
            text = "Toque para abrir os aplicativos"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, 0)
        }
        mediaCard.addView(mediaSub)

        // Climate card.
        climateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            setOnClickListener { openOverDriveApp() }
        }
        cardsRow.addView(climateCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        climateLabel = TextView(this).apply {
            text = "CLIMA"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            letterSpacing = 0.12f
        }
        climateCard.addView(climateLabel)
        climateValue = TextView(this).apply {
            text = "--"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        }
        climateCard.addView(climateValue)
        climateSub = TextView(this).apply {
            text = "Toque para abrir o OverDrive"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, 0)
        }
        climateCard.addView(climateSub)

        // â”€â”€ Bottom dock â”€â”€
        dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        dashboard.addView(dock, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(76)
        ))

        appsButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_apps)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            setOnClickListener { toggleDrawer() }
        }
        dock.addView(appsButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) })

        dockApps = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dock.addView(dockApps, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val dockClimate = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        dockTemp = TextView(this).apply {
            text = "--Â°"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, Typeface.BOLD)
        }
        dockFan = TextView(this).apply {
            text = "Clima"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), 0, 0, 0)
        }
        dockClimate.addView(dockTemp)
        dockClimate.addView(dockFan)
        dock.addView(dockClimate, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) })

        homeButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_home)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                if (drawerOverlay.visibility == View.VISIBLE) toggleDrawer()
            }
        }
        dock.addView(homeButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })

        // â”€â”€ App drawer overlay â”€â”€
        drawerOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener { toggleDrawer() }
        }
        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(18))
            isClickable = true
        }
        drawerOverlay.addView(drawerPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { setMargins(dp(28), dp(24), dp(28), dp(24)) })

        val drawerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        drawerTitle = TextView(this).apply {
            text = "APLICATIVOS"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        drawerHeader.addView(drawerTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        drawerClose = TextView(this).apply {
            text = "Fechar"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { toggleDrawer() }
        }
        drawerHeader.addView(drawerClose)
        drawerPanel.addView(drawerHeader, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        val drawerScroll = ScrollView(this)
        appsGrid = GridLayout(this).apply {
            columnCount = 6
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        drawerScroll.addView(appsGrid, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        drawerPanel.addView(drawerScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        root.addView(drawerOverlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        return root
    }

    // â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ Theme â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

    private fun applyPalette() {
        val p = palette
        root.setBackgroundColor(p.bg)
        clockView.setTextColor(p.text)
        dateView.setTextColor(p.textMuted)
        railsStateView.setTextColor(p.textMuted)
        updateBlindSpotToggle()
        updateGearChips()

        batteryView.setTextColor(p.text)
        speedView.setTextColor(p.text)
        speedUnit.setTextColor(p.textMuted)
        leftArrow.setTextColor(if (lastLeft) p.warn else p.textMuted)
        rightArrow.setTextColor(if (lastRight) p.warn else p.textMuted)

        carStage.setPalette(p)
        mapBackdrop.setPalette(p)
        mapBadge.background = roundRect(p.chipBg, 12)
        mapBadge.setTextColor(p.text)
        mapHint.background = roundRect(p.chipBg, 12)
        mapHint.setTextColor(p.text)

        mediaCard.background = roundRect(p.panel, 18, p.panelStroke, 1)
        mediaLabel.setTextColor(p.textMuted)
        mediaTitle.setTextColor(p.text)
        mediaSub.setTextColor(p.textMuted)

        climateCard.background = roundRect(p.panel, 18, p.panelStroke, 1)
        climateLabel.setTextColor(p.textMuted)
        climateValue.setTextColor(p.text)
        climateSub.setTextColor(p.textMuted)

        dock.background = roundRect(p.dock, 24, p.panelStroke, 1)
        appsButton.background = roundRect(p.dockButton, 24)
        appsButton.setColorFilter(p.text)
        homeButton.background = roundRect(p.dockButton, 24)
        homeButton.setColorFilter(p.text)
        dockTemp.setTextColor(p.text)
        dockFan.setTextColor(p.textMuted)
        for (icon in dockIcons) {
            icon.background = roundRect(p.dockButton, 21)
        }

        for (nameView in appNameViews) nameView.setTextColor(p.text)

        drawerOverlay.setBackgroundColor(if (p.night) 0xCC04060A.toInt() else 0xCC1E293B.toInt())
        drawerPanel.background = roundRect(p.panel, 24, p.panelStroke, 1)
        drawerTitle.setTextColor(p.text)
        drawerClose.background = roundRect(p.chipBg, 12)
        drawerClose.setTextColor(p.textMuted)

        updateCarIndicators()
    }

    private fun updateGearChips() {
        if (!::gearChips.isInitialized) return
        val p = palette
        val order = intArrayOf(
            VehicleSnapshot.GEAR_P, VehicleSnapshot.GEAR_R, VehicleSnapshot.GEAR_N, VehicleSnapshot.GEAR_D
        )
        for (i in gearChips.indices) {
            val active = lastGear == order[i]
            gearChips[i].background = roundRect(if (active) p.accent else p.chipBg, 10)
            gearChips[i].setTextColor(if (active) p.accentOn else p.textMuted)
        }
    }

    // â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ Apps & drawer â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

    private fun refreshApps() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase(Locale.getDefault()) }
        installedApps = resolved.take(90).map { ri ->
            val component = ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)
            AppEntry(ri.loadLabel(pm).toString(), ri.loadIcon(pm), component)
        }

        // Dock shortcuts (first four apps).
        dockApps.removeAllViews()
        dockIcons.clear()
        for (app in installedApps.take(4)) {
            val icon = ImageView(this).apply {
                setImageDrawable(app.icon)
                background = roundRect(palette.dockButton, 21)
                setPadding(dp(9), dp(9), dp(9), dp(9))
                setOnClickListener { launchComponent(app.component) }
            }
            dockIcons.add(icon)
            dockApps.addView(icon, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(8) })
        }

        // App drawer grid.
        appsGrid.removeAllViews()
        appNameViews.clear()
        val avail = (resources.displayMetrics.widthPixels - dp(140)).coerceAtLeast(dp(360))
        val cellWidth = avail / appsGrid.columnCount
        for (app in installedApps) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    toggleDrawer()
                    launchComponent(app.component)
                }
            }
            val icon = ImageView(this).apply {
                setImageDrawable(app.icon)
            }
            cell.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))
            val name = TextView(this).apply {
                text = app.label
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, 0)
            }
            appNameViews.add(name)
            cell.addView(name, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            appsGrid.addView(cell, GridLayout.LayoutParams().apply {
                width = cellWidth
                height = LinearLayout.LayoutParams.WRAP_CONTENT
            })
        }
    }

    private fun toggleDrawer() {
        if (drawerOverlay.visibility == View.VISIBLE) {
            drawerOverlay.visibility = View.GONE
        } else {
            drawerOverlay.visibility = View.VISIBLE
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

    private fun launchPackage(pkg: String): Boolean {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(launch)
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun openMapOrDrawer() {
        val candidates = listOf(
            "com.waze",
            "com.google.android.apps.maps",
            "com.byd.naviapp",
            "com.autonavi.amapauto",
            "com.baidu.naviauto"
        )
        for (pkg in candidates) {
            if (launchPackage(pkg)) return
        }
        try {
            val maps = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MAPS)
            if (packageManager.resolveActivity(maps, 0) != null) {
                startActivity(maps.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
        } catch (_: Throwable) {
        }
        toggleDrawer()
    }

    private fun openOverDriveApp() {
        if (!launchPackage("com.overdrive.app")) {
            Toast.makeText(this, "OverDrive nao encontrado", Toast.LENGTH_SHORT).show()
        }
    }

    // â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ Rails & vehicle state â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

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
        val p = palette
        val on = daemonBlindSpotEnabled
        blindSpotToggle.text = if (on) "Ponto cego: ATIVO" else "Ponto cego: DESATIVADO"
        blindSpotToggle.background = roundRect(if (on) p.accent else p.chipBg, 16)
        blindSpotToggle.setTextColor(if (on) p.accentOn else p.textMuted)
    }

    private fun renderSnapshot(s: VehicleSnapshot) {
        val nightNow = when (s.night) {
            VehicleSnapshot.YES -> true
            VehicleSnapshot.NO -> false
            else -> isNight
        }
        if (nightNow != isNight) {
            isNight = nightNow
            palette = if (isNight) DashPalettes.night else DashPalettes.day
            applyPalette()
        }

        lastGear = s.gear
        updateGearChips()
        speedView.text = if (s.speedKmh.isNaN()) "--" else s.speedKmh.toInt().toString()
        batteryView.text = if (s.socPct.isNaN()) "--%" else {
            val range = if (s.rangeKm == VehicleSnapshot.UNKNOWN) "" else " Â· ${s.rangeKm} km"
            "${s.socPct.toInt()}%$range"
        }

        lastLeft = isLampOn(s, VehicleSnapshot.LAMP_TURN_LEFT)
        lastRight = isLampOn(s, VehicleSnapshot.LAMP_TURN_RIGHT)
        lastBsdLeft = s.bsdLeft != VehicleSnapshot.UNKNOWN && s.bsdLeft > 0
        lastBsdRight = s.bsdRight != VehicleSnapshot.UNKNOWN && s.bsdRight > 0
        lastCharging = s.chargeState == VehicleSnapshot.CHARGE_CHARGING

        // Climate card + dock readout.
        val tempStr = if (s.driverTempC.isNaN()) "--Â°C" else String.format(Locale.US, "%.0fÂ°C", s.driverTempC)
        val fanStr = if (s.fanLevel == VehicleSnapshot.UNKNOWN) "Vent --" else "Vent ${s.fanLevel}"
        climateValue.text = when (s.climateOn) {
            VehicleSnapshot.YES -> "$tempStr Â· $fanStr"
            VehicleSnapshot.NO -> "Desligado"
            else -> "--"
        }
        val cabinStr = if (s.cabinTempC.isNaN()) "Clima do carro" else String.format(Locale.US, "Cabine %.0fÂ°C", s.cabinTempC)
        climateSub.text = "$cabinStr Â· toque para ajustar"
        dockTemp.text = if (s.climateOn == VehicleSnapshot.NO) "OFF" else tempStr
        dockFan.text = if (s.climateOn == VehicleSnapshot.YES) fanStr else "Clima"

        updateCarIndicators()
    }

    private fun updateCarIndicators() {
        if (!::bsBanner.isInitialized) return
        val p = palette
        leftArrow.setTextColor(if (lastLeft) p.warn else p.textMuted)
        rightArrow.setTextColor(if (lastRight) p.warn else p.textMuted)
        if (lastLeft || lastRight || lastBsdLeft || lastBsdRight) {
            bsBanner.visibility = View.VISIBLE
            val onlyLeft = (lastLeft || lastBsdLeft) && !(lastRight || lastBsdRight)
            val onlyRight = (lastRight || lastBsdRight) && !(lastLeft || lastBsdLeft)
            val side = when {
                onlyLeft -> "ESQUERDO"
                onlyRight -> "DIREITO"
                else -> "AMBOS"
            }
            val alert = (onlyLeft && lastBsdLeft) || (onlyRight && lastBsdRight) ||
                (!onlyLeft && !onlyRight && (lastBsdLeft || lastBsdRight))
            bsBanner.text = "PONTO CEGO Â· $side"
            bsBanner.background = roundRect(if (alert) p.danger else p.warn, 14)
            bsBanner.setTextColor(if (alert) Color.WHITE else Color.parseColor("#1B1300"))
        } else {
            bsBanner.visibility = View.GONE
        }
        carStage.setState(lastGear, lastLeft, lastRight, lastBsdLeft, lastBsdRight, lastCharging)
    }

    private fun isLampOn(s: VehicleSnapshot, bit: Int): Boolean =
        (s.lampsKnown and bit) != 0 && (s.lamps and bit) != 0

    // â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€ Blind-spot daemon toggle â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€

    private fun refreshBlindSpotStatus() {
        io.execute {
            val enabled = queryBlindSpotEnabled()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                daemonBlindSpotEnabled = enabled
                updateBlindSpotToggle()
                updateCarIndicators()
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
                updateCarIndicators()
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
}

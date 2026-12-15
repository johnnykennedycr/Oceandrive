package com.overdrive.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import com.overdrive.rails.RailsClient
import com.overdrive.rails.VehicleCommand
import com.overdrive.rails.VehicleSnapshot
import com.overdrive.rails.panes.PaneApp
import com.overdrive.rails.panes.PaneState
import com.overdrive.rails.panes.PanesContract
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * OceanLauncher home (v0.3): left sidebar with clock, climate, screen keys and favorite apps;
 * 3D vehicle model from OverDrive's car models; right zone hosts Waze (embedded pane) or the
 * connected phone projection (Android Auto / CarPlay, full right zone), with selectable media app.
 */
class OceanLauncherActivity : Activity() {

    private data class AppEntry(val label: String, val icon: Drawable, val component: ComponentName)

    private lateinit var rails: RailsClient
    private lateinit var root: FrameLayout

    // Sidebar
    private lateinit var sidebar: LinearLayout
    private lateinit var clockView: TextView
    private lateinit var dateView: TextView
    private lateinit var tempValue: TextView
    private lateinit var fanValue: TextView
    private lateinit var recircBtn: TextView
    private lateinit var tempMinus: TextView
    private lateinit var tempPlus: TextView
    private lateinit var fanMinus: TextView
    private lateinit var fanPlus: TextView
    private lateinit var backBtn: ImageView
    private lateinit var homeBtn: ImageView
    private lateinit var settingsBtn: ImageView
    private lateinit var appsButton: ImageView
    private val favViews = mutableListOf<ImageView>()
    private val sidebarStepButtons = mutableListOf<TextView>()
    private val sidebarLabelViews = mutableListOf<TextView>()
    private val sidebarIconButtons = mutableListOf<ImageView>()

    // Car stage
    private lateinit var carStage: CarStageView
    private lateinit var carWebContainer: FrameLayout
    private lateinit var carWeb: WebView
    private lateinit var gearChips: List<TextView>
    private lateinit var batteryView: TextView
    private lateinit var blindSpotToggle: TextView
    private lateinit var speedView: TextView
    private lateinit var speedUnit: TextView
    private lateinit var leftArrow: TextView
    private lateinit var rightArrow: TextView
    private lateinit var bsBanner: TextView

    // Right zone
    private lateinit var rightZone: FrameLayout
    private lateinit var rightContent: LinearLayout
    private lateinit var mapCard: FrameLayout
    private lateinit var mapBackdrop: MapBackdropView
    private lateinit var mapBadge: TextView
    private lateinit var mapHint: TextView
    private lateinit var wazePaneView: PaneSurfaceView
    private lateinit var projPaneView: PaneSurfaceView
    private lateinit var mediaCard: LinearLayout
    private lateinit var mediaLabel: TextView
    private lateinit var mediaChange: TextView
    private lateinit var mediaIcon: ImageView
    private lateinit var mediaTitle: TextView
    private lateinit var mediaSub: TextView
    private lateinit var climateCard: LinearLayout
    private lateinit var climateLabel: TextView
    private lateinit var climateValue: TextView
    private lateinit var climateSub: TextView

    // Drawer
    private lateinit var drawerOverlay: FrameLayout
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerTitle: TextView
    private lateinit var drawerClose: TextView
    private lateinit var appsGrid: GridLayout
    private val appNameViews = mutableListOf<TextView>()
    private var installedApps: List<AppEntry> = emptyList()
    private var selectedMedia: AppEntry? = null

    private var palette = DashPalettes.night
    private var isNight = true

    // 3D car
    private var webViewReady = false
    private var car3dReady = false
    private var car3dFailed = false
    private var car3dAttempts = 0
    private var carModelId = "dolphin"
    private var carColorHex = "#E8E8EC"

    // Vehicle state
    @Volatile private var daemonBlindSpotEnabled = false
    private var lastLeft = false
    private var lastRight = false
    private var lastBsdLeft = false
    private var lastBsdRight = false
    private var lastGear = VehicleSnapshot.UNKNOWN
    private var lastCharging = false
    private var lastClimateZones = VehicleSnapshot.UNKNOWN
    private var lastRecircOn = false
    private var lastTempShort = "--\u00B0"
    private var lastFanShort = "--"
    private var lastClimateValue = "--"
    private var lastClimateSub = "Toque para abrir o OverDrive"

    // Panes / projection
    private var paneController: EmbeddedPaneController? = null
    private var wazeSlot: EmbeddedPaneController.Slot? = null
    private var projSlot: EmbeddedPaneController.Slot? = null
    private var wazeAvailable = false
    private var wazePaneFailed = false
    private var projPaneFailed = false
    @Volatile private var projectionMode = "none"

    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 15_000L)
        }
    }

    private val car3dTimeout = Runnable { if (!car3dReady) onCar3dFailed("timeout") }

    private val car3dRetry = Runnable {
        if (!car3dReady && !webViewReady && car3dAttempts < 4) loadCar3dPage()
    }

    private val projectionTick = object : Runnable {
        override fun run() {
            io.execute {
                val mode = queryProjectionMode()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (mode != projectionMode) {
                        projectionMode = mode
                        projPaneFailed = false
                        updateRightZoneMode()
                    }
                }
            }
            handler.postDelayed(this, 4000L)
        }
    }

    private val snapshotListener = RailsClient.SnapshotListener { snapshot, _ -> renderSnapshot(snapshot) }
    private val stateListener = RailsClient.StateListener { state, reason -> renderRailsState(state, reason) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyImmersive()
        rails = (application as OceanLauncherApp).rails
        setContentView(buildUi())
        applyPalette()
        setupCar3d()
        setupPanes()
        rails.addStateListener(stateListener)
        rails.addSnapshotListener(snapshotListener)
    }

    override fun onStart() {
        super.onStart()
        applyImmersive()
        rails.connect()
        refreshApps()
        refreshBlindSpotStatus()
        wazePaneFailed = false
        projPaneFailed = false
        updateRightZoneMode()
        if (car3dFailed) handler.postDelayed(car3dRetry, 2500L)
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)
        handler.removeCallbacks(projectionTick)
        handler.post(projectionTick)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(clockTick)
        handler.removeCallbacks(projectionTick)
        handler.removeCallbacks(car3dRetry)
        rails.disconnect()
        paneController?.releaseAll(PanesContract.RELEASE_KEEP_APP)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        rails.removeSnapshotListener(snapshotListener)
        rails.removeStateListener(stateListener)
        paneController?.destroy()
        paneController = null
        try {
            carWeb.removeJavascriptInterface("OceanCar")
            carWebContainer.removeView(carWeb)
            carWeb.destroy()
        } catch (_: Throwable) {
        }
        io.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::drawerOverlay.isInitialized && drawerOverlay.visibility == View.VISIBLE) {
            toggleDrawer()
        } else {
            moveTaskToBack(true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    private fun applyImmersive() {
        try {
            window.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        } catch (_: Throwable) {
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
        dateView.text = SimpleDateFormat("EEE, dd", Locale.getDefault()).format(now).uppercase(Locale.getDefault())
    }

    // ---------------------------------------------------------------- UI build

    private fun makeIconButton(resId: Int, sizeDp: Int, padDp: Int, onClick: () -> Unit): ImageView =
        ImageView(this).apply {
            setImageResource(resId)
            setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
            setOnClickListener { onClick() }
        }

    private fun makeStepButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setOnClickListener { onClick() }
        }

    private fun buildUi(): View {
        root = FrameLayout(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(body, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // ----- Left sidebar -----
        sidebar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(7), dp(12), dp(7), dp(10))
        }
        body.addView(sidebar, LinearLayout.LayoutParams(dp(118), LinearLayout.LayoutParams.MATCH_PARENT))

        clockView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        sidebar.addView(clockView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        dateView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
            setPadding(0, dp(1), 0, 0)
        }
        sidebar.addView(dateView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val climateCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        sidebar.addView(climateCol, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        val tempLabel = TextView(this).apply {
            text = "TEMP"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            letterSpacing = 0.1f
            gravity = Gravity.CENTER
        }
        sidebarLabelViews.add(tempLabel)
        climateCol.addView(tempLabel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val tempRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        climateCol.addView(tempRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        tempMinus = makeStepButton("-") { stepTemperature(-1f) }
        tempValue = TextView(this).apply {
            text = "--\u00B0"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        tempPlus = makeStepButton("+") { stepTemperature(1f) }
        tempRow.addView(tempMinus, LinearLayout.LayoutParams(dp(31), dp(32)))
        tempRow.addView(tempValue, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        tempRow.addView(tempPlus, LinearLayout.LayoutParams(dp(31), dp(32)))

        val fanLabel = TextView(this).apply {
            text = "VENT"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            letterSpacing = 0.1f
            gravity = Gravity.CENTER
        }
        sidebarLabelViews.add(fanLabel)
        climateCol.addView(fanLabel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        val fanRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        climateCol.addView(fanRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        fanMinus = makeStepButton("-") { stepFan(-1) }
        fanValue = TextView(this).apply {
            text = "--"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        fanPlus = makeStepButton("+") { stepFan(1) }
        fanRow.addView(fanMinus, LinearLayout.LayoutParams(dp(31), dp(32)))
        fanRow.addView(fanValue, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fanRow.addView(fanPlus, LinearLayout.LayoutParams(dp(31), dp(32)))

        recircBtn = TextView(this).apply {
            text = "RECIRC"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, dp(7))
            setOnClickListener { toggleRecirc() }
        }
        climateCol.addView(recircBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        sidebarStepButtons.addAll(listOf(tempMinus, tempPlus, fanMinus, fanPlus))

        sidebar.addView(Space(this), LinearLayout.LayoutParams(1, 0, 1f))

        val screenRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        sidebar.addView(screenRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        backBtn = makeIconButton(R.drawable.ic_back, 32, 7) {
            if (::drawerOverlay.isInitialized && drawerOverlay.visibility == View.VISIBLE) toggleDrawer() else moveTaskToBack(true)
        }
        homeBtn = makeIconButton(R.drawable.ic_home, 32, 7) { goHome() }
        settingsBtn = makeIconButton(R.drawable.ic_settings, 32, 7) { openCarSettings() }
        screenRow.addView(backBtn, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(4) })
        screenRow.addView(homeBtn, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(4) })
        screenRow.addView(settingsBtn, LinearLayout.LayoutParams(dp(32), dp(32)))
        sidebarIconButtons.addAll(listOf(backBtn, homeBtn, settingsBtn))

        val favGrid = GridLayout(this).apply {
            columnCount = 2
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        sidebar.addView(favGrid, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        for (i in 0 until 4) {
            val iv = ImageView(this).apply {
                setPadding(dp(7), dp(7), dp(7), dp(7))
                visibility = View.INVISIBLE
            }
            favViews.add(iv)
            favGrid.addView(iv, GridLayout.LayoutParams().apply {
                width = dp(46)
                height = dp(40)
                setMargins(dp(2), dp(2), dp(2), dp(2))
            })
        }
        appsButton = makeIconButton(R.drawable.ic_apps, 46, 12) { toggleDrawer() }
        sidebar.addView(appsButton, LinearLayout.LayoutParams(dp(46), dp(46)).apply { topMargin = dp(8) })
        sidebarIconButtons.add(appsButton)

        // ----- Content area -----
        val content = FrameLayout(this)
        body.addView(content, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        val contentPad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        content.addView(contentPad, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val mainArea = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        contentPad.addView(mainArea, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT
        ))

        // Car zone
        val carZone = FrameLayout(this)
        mainArea.addView(carZone, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.40f).apply {
            marginEnd = dp(12)
        })
        carStage = CarStageView(this)
        carZone.addView(carStage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        carStage.visibility = View.GONE

        carWebContainer = FrameLayout(this).apply { clipToOutline = true }
        carZone.addView(carWebContainer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        carWeb = WebView(this)
        carWebContainer.addView(carWeb, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val carTop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), 0)
        }
        val carTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        gearChips = listOf("P", "R", "N", "D").map { label ->
            TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(7), dp(3), dp(7), dp(3))
            }
        }
        gearChips.forEach { chip ->
            carTopRow.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(4) })
        }
        carTopRow.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
        batteryView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            text = "--%"
        }
        carTopRow.addView(batteryView)
        carTop.addView(carTopRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val carTopRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        blindSpotToggle = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            setOnClickListener { setBlindSpotEnabled(!daemonBlindSpotEnabled) }
        }
        carTopRow2.addView(blindSpotToggle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        carTop.addView(carTopRow2, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        carZone.addView(carTop, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ))

        val carBottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(14), 0, dp(14), dp(12))
        }
        val speedBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        speedView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
            setTypeface(typeface, Typeface.BOLD)
            text = "--"
        }
        speedUnit = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            text = "km/h"
            setPadding(dp(4), 0, 0, dp(7))
        }
        speedBox.addView(speedView)
        speedBox.addView(speedUnit)
        carBottom.addView(speedBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val arrowsBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        leftArrow = TextView(this).apply {
            text = "\u25C0"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        rightArrow = TextView(this).apply {
            text = "\u25B6"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        arrowsBox.addView(leftArrow)
        arrowsBox.addView(rightArrow)
        carBottom.addView(arrowsBox)
        carZone.addView(carBottom, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ))

        bsBanner = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            visibility = View.GONE
            gravity = Gravity.CENTER
        }
        carZone.addView(bsBanner, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(78) })

        // Right zone: rightContent (map + media/climate) or projection pane.
        rightZone = FrameLayout(this)
        mainArea.addView(rightZone, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.60f))
        rightContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightZone.addView(rightContent, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        mapCard = FrameLayout(this).apply {
            isClickable = true
            setOnClickListener { openMapOrDrawer() }
        }
        rightContent.addView(mapCard, LinearLayout.LayoutParams(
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
        wazePaneView = PaneSurfaceView(this).apply { visibility = View.GONE }
        mapCard.addView(wazePaneView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val cardsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rightContent.addView(cardsRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(104)
        ))

        // Media card (selectable media app)
        mediaCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isClickable = true
            setOnClickListener {
                val app = selectedMedia
                if (app != null) launchComponent(app.component) else showMediaPicker()
            }
        }
        cardsRow.addView(mediaCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(12)
        })
        val mediaTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        mediaLabel = TextView(this).apply {
            text = "M\u00CDDIA"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            letterSpacing = 0.12f
        }
        mediaTop.addView(mediaLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        mediaChange = TextView(this).apply {
            text = "ALTERAR"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            setOnClickListener { showMediaPicker() }
        }
        mediaTop.addView(mediaChange)
        mediaCard.addView(mediaTop, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val mediaBody = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        mediaIcon = ImageView(this).apply { setImageResource(R.drawable.ic_apps) }
        mediaBody.addView(mediaIcon, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })
        val mediaTexts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mediaTitle = TextView(this).apply {
            text = "Escolher app de m\u00EDdia"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        mediaSub = TextView(this).apply {
            text = "Nenhum app selecionado"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        mediaTexts.addView(mediaTitle)
        mediaTexts.addView(mediaSub)
        mediaBody.addView(mediaTexts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        mediaCard.addView(mediaBody, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // Climate card
        climateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        }
        climateCard.addView(climateValue)
        climateSub = TextView(this).apply {
            text = "Toque para abrir o OverDrive"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(0, dp(2), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        climateCard.addView(climateSub)

        projPaneView = PaneSurfaceView(this).apply { visibility = View.GONE }
        rightZone.addView(projPaneView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // ----- App drawer overlay -----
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
        val drawerHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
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

    // ---------------------------------------------------------------- Theme

    private fun applyPalette() {
        val p = palette
        root.setBackgroundColor(p.bg)
        sidebar.setBackgroundColor(p.panel)
        clockView.setTextColor(p.text)
        dateView.setTextColor(p.textMuted)
        for (l in sidebarLabelViews) l.setTextColor(p.textMuted)
        tempValue.setTextColor(p.text)
        fanValue.setTextColor(p.text)
        for (b in sidebarStepButtons) {
            b.background = roundRect(p.chipBg, 10)
            b.setTextColor(p.text)
        }
        updateClimateViews()
        for (b in sidebarIconButtons) {
            b.background = roundRect(p.dockButton, 22)
            b.setColorFilter(p.text)
        }
        for (f in favViews) f.background = roundRect(p.dockButton, 18)

        carWebContainer.background = roundRect(p.panel, 24)
        try {
            carWeb.setBackgroundColor(p.panel)
        } catch (_: Throwable) {
        }
        carStage.setPalette(p)
        updateBlindSpotToggle()
        updateGearChips()
        batteryView.setTextColor(p.text)
        speedView.setTextColor(p.text)
        speedUnit.setTextColor(p.textMuted)

        mapBackdrop.setPalette(p)
        mapBadge.background = roundRect(p.chipBg, 12)
        mapBadge.setTextColor(p.text)
        mapHint.background = roundRect(p.chipBg, 12)
        mapHint.setTextColor(p.text)
        mediaCard.background = roundRect(p.panel, 18, p.panelStroke, 1)
        mediaLabel.setTextColor(p.textMuted)
        mediaChange.background = roundRect(p.chipBg, 10)
        mediaChange.setTextColor(p.textMuted)
        mediaTitle.setTextColor(p.text)
        mediaSub.setTextColor(p.textMuted)
        updateMediaCard()
        climateCard.background = roundRect(p.panel, 18, p.panelStroke, 1)
        climateLabel.setTextColor(p.textMuted)
        climateValue.setTextColor(p.text)
        climateSub.setTextColor(p.textMuted)

        val overlayBg = if (p.night) 0xCC04060A.toInt() else 0xCC1E293B.toInt()
        drawerOverlay.setBackgroundColor(overlayBg)
        drawerPanel.background = roundRect(p.panel, 24, p.panelStroke, 1)
        drawerTitle.setTextColor(p.text)
        drawerClose.background = roundRect(p.chipBg, 12)
        drawerClose.setTextColor(p.textMuted)
        for (nameView in appNameViews) nameView.setTextColor(p.text)

        paneController?.let { ctrl ->
            wazeSlot?.let { ctrl.setBackdrop(it, p.panel) }
            projSlot?.let { ctrl.setBackdrop(it, p.panel) }
        }
        updateCarIndicators()
        pushCar3dState(forceModel = false)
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

    private fun updateClimateViews() {
        if (!::tempValue.isInitialized) return
        val p = palette
        tempValue.text = lastTempShort
        fanValue.text = lastFanShort
        recircBtn.background = roundRect(if (lastRecircOn) p.accent else p.chipBg, 10)
        recircBtn.setTextColor(if (lastRecircOn) p.accentOn else p.textMuted)
        climateValue.text = lastClimateValue
        climateSub.text = lastClimateSub
    }

    // ---------------------------------------------------------------- 3D car

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupCar3d() {
        carWeb.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
        }
        carWeb.isVerticalScrollBarEnabled = false
        carWeb.isHorizontalScrollBarEnabled = false
        carWeb.setBackgroundColor(palette.panel)
        carWeb.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                webViewReady = true
                pushCar3dState(forceModel = true)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request != null && request.isForMainFrame) onCar3dFailed("page error")
            }
        }
        carWeb.addJavascriptInterface(CarBridge(), "OceanCar")
        loadCar3dPage()
    }

    private fun loadCar3dPage() {
        if (car3dAttempts >= 4) {
            onCar3dFailed("retries exhausted")
            return
        }
        car3dAttempts++
        webViewReady = false
        car3dFailed = false
        handler.removeCallbacks(car3dTimeout)
        handler.postDelayed(car3dTimeout, 25000L)
        try {
            val html = assets.open("car3d.html").bufferedReader().use { it.readText() }
            carWeb.loadDataWithBaseURL("http://127.0.0.1:8080/", html, "text/html", "utf-8", null)
        } catch (t: Throwable) {
            onCar3dFailed("asset: ${t.message}")
        }
    }

    private fun onCar3dReady() {
        if (car3dReady || isFinishing) return
        car3dReady = true
        car3dFailed = false
        handler.removeCallbacks(car3dTimeout)
        carWebContainer.visibility = View.VISIBLE
        carStage.visibility = View.GONE
    }

    private fun onCar3dFailed(message: String?) {
        Log.w("OceanCar3D", "3D fallback: $message")
        handler.removeCallbacks(car3dTimeout)
        if (car3dReady) return
        car3dFailed = true
        webViewReady = false
        carWebContainer.visibility = View.GONE
        carStage.visibility = View.VISIBLE
    }

    inner class CarBridge {
        @JavascriptInterface
        fun onReady() {
            runOnUiThread { onCar3dReady() }
        }

        @JavascriptInterface
        fun onFailed(message: String?) {
            runOnUiThread { onCar3dFailed(message) }
        }
    }

    private fun evalJs(script: String) {
        if (!webViewReady) return
        try {
            carWeb.evaluateJavascript(script, null)
        } catch (_: Throwable) {
        }
    }

    private fun colorHex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

    private fun themeJson(): String {
        val p = palette
        val o = JSONObject()
        o.put("panel", colorHex(p.panel))
        o.put("panelAlt", colorHex(p.panelAlt))
        o.put("road", colorHex(p.road))
        o.put("lane", colorHex(p.lane))
        o.put("accent", colorHex(p.accent))
        o.put("night", p.night)
        return o.toString()
    }

    private fun pushCar3dState(forceModel: Boolean) {
        if (!webViewReady) return
        val model = carModelId.ifBlank { "dolphin" }
        val js = "window.setTheme(${themeJson()});" +
            if (forceModel) {
                "window.setCar(${JSONObject.quote(model)}, ${JSONObject.quote(carColorHex)});"
            } else {
                "window.setColor(${JSONObject.quote(carColorHex)});"
            }
        evalJs(js)
    }

    // ---------------------------------------------------------------- Panes / projection

    private fun setupPanes() {
        val ctrl = EmbeddedPaneController(this, rails) { key, state -> onPaneState(key, state) }
        paneController = ctrl
        val ws = ctrl.Slot("ocean-map", wazePaneView)
        ctrl.register(ws)
        wazeSlot = ws
        val ps = ctrl.Slot("ocean-proj", projPaneView)
        ctrl.register(ps)
        projSlot = ps
        ctrl.setBackdrop(ws, palette.panel)
        ctrl.setBackdrop(ps, palette.panel)
    }

    private fun onPaneState(key: String, state: PaneState?) {
        if (key.isEmpty()) return
        val bad = state == null ||
            state.phase == PanesContract.PHASE_FAILED ||
            state.phase == PanesContract.PHASE_REFUSED ||
            state.phase == PanesContract.PHASE_ENDED
        if (!bad) return
        if (key == "ocean-map") {
            wazePaneFailed = true
            wazePaneView.visibility = View.GONE
            mapHint.visibility = View.VISIBLE
            mapBadge.visibility = View.VISIBLE
        } else if (key == "ocean-proj") {
            projPaneFailed = true
            projPaneView.visibility = View.GONE
        }
        updateRightZoneMode()
    }

    private fun projectionPackage(kind: String): String? {
        val list = when (kind) {
            "carplay" -> listOf("com.byd.carplay.ui", "com.ts.carplay.app")
            "androidauto" -> listOf("com.byd.androidauto", "com.google.android.projection.sink", "com.ts.androidauto.app")
            else -> emptyList()
        }
        return list.firstOrNull { isPackageInstalled(it) }
    }

    private fun isPackageInstalled(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0)
        true
    } catch (t: Throwable) {
        false
    }

    private fun updateRightZoneMode() {
        if (!::rightContent.isInitialized) return
        val ctrl = paneController ?: return
        val p = palette
        if (projectionMode != "none" && !projPaneFailed) {
            val pkg = projectionPackage(projectionMode)
            if (pkg != null) {
                rightContent.visibility = View.GONE
                projPaneView.visibility = View.VISIBLE
                wazeSlot?.let { ctrl.setSlot(it, null, p.panel) }
                val app = PaneApp(pkg, null).apply { flags = PanesContract.APP_PROJECTION_OK }
                projSlot?.let { ctrl.setSlot(it, app, p.panel) }
                return
            }
        }
        rightContent.visibility = View.VISIBLE
        projPaneView.visibility = View.GONE
        projSlot?.let { ctrl.setSlot(it, null, p.panel) }
        if (projectionMode == "none") projPaneFailed = false
        if (wazeAvailable && !wazePaneFailed) {
            wazeSlot?.let { ctrl.setSlot(it, PaneApp("com.waze", null), p.panel) }
            mapHint.visibility = View.GONE
            mapBadge.visibility = View.GONE
        } else {
            wazeSlot?.let { ctrl.setSlot(it, null, p.panel) }
            wazePaneView.visibility = View.GONE
            mapHint.visibility = View.VISIBLE
            mapBadge.visibility = View.VISIBLE
        }
    }

    private fun queryProjectionMode(): String {
        return try {
            val conn = (URL("http://127.0.0.1:8080/api/launcher/projection").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1200
                readTimeout = 1800
                requestMethod = "GET"
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) return "none"
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val v = JSONObject(body).optString("projection", "none")
                if (v == "carplay" || v == "androidauto") v else "none"
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            "none"
        }
    }

    // ---------------------------------------------------------------- Navigation / actions

    private fun goHome() {
        try {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (_: Throwable) {
        }
    }

    private fun openCarSettings() {
        val candidates = listOf(
            "com.byd.carsettings",
            "com.byd.car.settings",
            "com.byd.settings",
            "com.byd.systemsettings",
            "com.byd.autosettings",
            "com.byd.vehiclesettings",
            "com.byd.vehicle.settings"
        )
        for (pkg in candidates) {
            if (launchPackage(pkg)) return
        }
        try {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val hit = pm.queryIntentActivities(intent, 0).firstOrNull { ri ->
                val pkg = ri.activityInfo.packageName.lowercase(Locale.ROOT)
                val label = ri.loadLabel(pm).toString().lowercase(Locale.getDefault())
                pkg.startsWith("com.by") && (pkg.contains("setting") || label.contains("config") ||
                    label.contains("setting") || label.contains("veiculo") || label.contains("ve\u00edculo") ||
                    label.contains("vehicle"))
            }
            if (hit != null) {
                launchComponent(ComponentName(hit.activityInfo.packageName, hit.activityInfo.name))
                return
            }
        } catch (_: Throwable) {
        }
        if (!launchPackage("com.overdrive.app")) {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) {
            }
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

    private fun openOverDriveApp() {
        if (!launchPackage("com.overdrive.app")) {
            Toast.makeText(this, "OverDrive nao encontrado", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openMapOrDrawer() {
        if (projectionMode != "none" && !projPaneFailed) return
        if (wazeAvailable && !wazePaneFailed) return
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

    // ---------------------------------------------------------------- Climate commands

    private fun stepTemperature(delta: Float) {
        val zone = if (lastClimateZones == 2) 1 else 0
        val c = VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP)
        c.intArg = zone
        c.floatArg = delta
        try {
            rails.command(c, null)
        } catch (_: Throwable) {
        }
    }

    private fun stepFan(delta: Int) {
        val c = VehicleCommand(VehicleCommand.CLIMATE_STEP_FAN)
        c.intArg = delta
        try {
            rails.command(c, null)
        } catch (_: Throwable) {
        }
    }

    private fun toggleRecirc() {
        try {
            rails.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_RECIRC, !lastRecircOn), null)
        } catch (_: Throwable) {
        }
    }

    // ---------------------------------------------------------------- Apps / drawer / media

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
        wazeAvailable = isPackageInstalled("com.waze")

        // Sidebar favorites: first four apps.
        for (i in 0 until 4) {
            val view = favViews[i]
            val app = installedApps.getOrNull(i)
            if (app == null) {
                view.visibility = View.INVISIBLE
                view.setOnClickListener(null)
            } else {
                view.visibility = View.VISIBLE
                view.setImageDrawable(app.icon)
                view.setColorFilter(null)
                view.setOnClickListener { launchComponent(app.component) }
            }
        }

        // Media selection restore.
        val saved = getSharedPreferences("ocean_launcher", MODE_PRIVATE).getString("media_app", null)
        selectedMedia = if (saved.isNullOrEmpty()) null else {
            val comp = ComponentName.unflattenFromString(saved)
            installedApps.firstOrNull { it.component == comp }
        }
        updateMediaCard()

        // Drawer grid.
        appsGrid.removeAllViews()
        appNameViews.clear()
        val avail = (resources.displayMetrics.widthPixels - dp(102)).coerceAtLeast(dp(360))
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
            val icon = ImageView(this).apply { setImageDrawable(app.icon) }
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

    private fun updateMediaCard() {
        if (!::mediaTitle.isInitialized) return
        val p = palette
        val app = selectedMedia
        if (app == null) {
            mediaTitle.text = "Escolher app de m\u00EDdia"
            mediaSub.text = "Nenhum app selecionado"
            mediaIcon.setImageResource(R.drawable.ic_apps)
            mediaIcon.setColorFilter(p.textMuted)
        } else {
            mediaTitle.text = app.label
            mediaSub.text = "Toque para abrir"
            mediaIcon.setImageDrawable(app.icon)
            mediaIcon.clearColorFilter()
        }
    }

    private fun showMediaPicker() {
        val apps = installedApps
        if (apps.isEmpty()) return
        val labels = apps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("App de m\u00EDdia")
            .setItems(labels) { _, which ->
                val app = apps.getOrNull(which) ?: return@setItems
                selectedMedia = app
                getSharedPreferences("ocean_launcher", MODE_PRIVATE).edit()
                    .putString("media_app", app.component.flattenToString()).apply()
                updateMediaCard()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun toggleDrawer() {
        drawerOverlay.visibility = if (drawerOverlay.visibility == View.VISIBLE) View.GONE else View.VISIBLE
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

    // ---------------------------------------------------------------- Rails / vehicle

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
        if (state == RailsClient.State.CONNECTED && car3dFailed && !car3dReady) {
            handler.removeCallbacks(car3dRetry)
            handler.postDelayed(car3dRetry, 3000L)
        }
        lastRailsText = text
    }

    private var lastRailsText = ""

    private fun updateBlindSpotToggle() {
        if (!::blindSpotToggle.isInitialized) return
        val p = palette
        val on = daemonBlindSpotEnabled
        blindSpotToggle.text = if (on) "Ponto cego: ATIVO" else "Ponto cego: DESATIVADO"
        blindSpotToggle.background = roundRect(if (on) p.accent else p.chipBg, 14)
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
            val range = if (s.rangeKm == VehicleSnapshot.UNKNOWN) "" else " \u00B7 ${s.rangeKm} km"
            "${s.socPct.toInt()}%$range"
        }

        lastLeft = isLampOn(s, VehicleSnapshot.LAMP_TURN_LEFT)
        lastRight = isLampOn(s, VehicleSnapshot.LAMP_TURN_RIGHT)
        lastBsdLeft = s.bsdLeft != VehicleSnapshot.UNKNOWN && s.bsdLeft > 0
        lastBsdRight = s.bsdRight != VehicleSnapshot.UNKNOWN && s.bsdRight > 0
        lastCharging = s.chargeState == VehicleSnapshot.CHARGE_CHARGING

        // 3D car model id and paint colour from the core snapshot.
        val mid = s.modelId?.takeIf { it.isNotBlank() } ?: "dolphin"
        val hex = if (s.paintArgb != 0) colorHex(s.paintArgb) else "#E8E8EC"
        if (mid != carModelId || hex != carColorHex) {
            val modelChanged = mid != carModelId
            carModelId = mid
            carColorHex = hex
            if (webViewReady) {
                if (modelChanged) {
                    evalJs("window.setCar(${JSONObject.quote(carModelId)}, ${JSONObject.quote(carColorHex)});")
                } else {
                    evalJs("window.setColor(${JSONObject.quote(carColorHex)});")
                }
            }
        }

        // Climate values (sidebar + right card).
        lastClimateZones = s.climateZones
        lastRecircOn = s.recirc == VehicleSnapshot.YES
        val tempStr = if (s.driverTempC.isNaN()) "--\u00B0C" else String.format(Locale.US, "%.0f\u00B0C", s.driverTempC)
        lastTempShort = if (s.driverTempC.isNaN()) "--\u00B0" else String.format(Locale.US, "%.0f\u00B0", s.driverTempC)
        lastFanShort = if (s.fanLevel == VehicleSnapshot.UNKNOWN) "--" else s.fanLevel.toString()
        val fanLabel = if (s.fanLevel == VehicleSnapshot.UNKNOWN) "Vent --" else "Vent ${s.fanLevel}"
        lastClimateValue = when (s.climateOn) {
            VehicleSnapshot.YES -> "$tempStr \u00B7 $fanLabel"
            VehicleSnapshot.NO -> "Desligado"
            else -> "--"
        }
        val cabinStr = if (s.cabinTempC.isNaN()) "Clima do carro" else String.format(Locale.US, "Cabine %.0f\u00B0C", s.cabinTempC)
        lastClimateSub = "$cabinStr \u00B7 toque para ajustar"
        updateClimateViews()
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
            bsBanner.text = "PONTO CEGO \u00B7 $side"
            bsBanner.background = roundRect(if (alert) p.danger else p.warn, 14)
            bsBanner.setTextColor(if (alert) Color.WHITE else Color.parseColor("#1B1300"))
        } else {
            bsBanner.visibility = View.GONE
        }
        carStage.setState(lastGear, lastLeft, lastRight, lastBsdLeft, lastBsdRight, lastCharging)
    }

    private fun isLampOn(s: VehicleSnapshot, bit: Int): Boolean =
        (s.lampsKnown and bit) != 0 && (s.lamps and bit) != 0

    // ---------------------------------------------------------------- Blind-spot daemon toggle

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

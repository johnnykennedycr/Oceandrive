package com.overdrive.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.overdrive.app.overlay.glass.GlassTheme
import com.overdrive.glasskit.GlassDataBoard
import com.overdrive.glasskit.GlassDocRegistry
import com.overdrive.glasskit.GlassHost
import com.overdrive.glasskit.card.CardAction
import com.overdrive.glasskit.card.CardCatalog
import com.overdrive.glasskit.card.CardKeys
import com.overdrive.glasskit.card.CardOutcome
import com.overdrive.glasskit.card.CardStyle
import com.overdrive.glasskit.card.GlassCardActions
import com.overdrive.glasskit.card.GlassCardTokens
import com.overdrive.app.overlay.glass.GlassSeatsView
import com.overdrive.app.overlay.glass.GlassShortcutsView
import com.overdrive.rails.CommandResult
import com.overdrive.rails.RailsClient
import com.overdrive.rails.VehicleCommand
import com.overdrive.rails.VehicleSnapshot
import com.overdrive.rails.bar.BarContract
import com.overdrive.rails.bar.HomeStatus
import com.overdrive.rails.panes.PaneApp
import com.overdrive.rails.panes.PaneState
import com.overdrive.rails.panes.PanesContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * OceanLauncher home: the full glass-card grid with Park/Drive/Charging layouts, themes,
 * per-mode wallpapers, editable Home, dock/climate bar, app drawer, climate panel and Customise.
 */
class OceanLauncherActivity : Activity(), BarHost {

    private lateinit var prefs: LauncherPrefs
    private lateinit var layoutStore: LayoutStore
    private lateinit var rails: RailsClient
    private var cfg: LookConfig = LookConfig()
    private var barCfg: BarConfig = BarConfig()
    private var look: ResolvedLook? = null

    private lateinit var root: FrameLayout
    private lateinit var background: LauncherBackgroundView
    private lateinit var column: LinearLayout
    private lateinit var topStrip: LinearLayout
    private lateinit var homeArea: FrameLayout
    private lateinit var grid: LauncherGridView
    private var carBackdrop: CarHeroView? = null
    private lateinit var bar: LauncherBar
    private lateinit var editBar: EditBar

    private lateinit var board: GlassDataBoard
    private lateinit var feed: LauncherFeed
    private lateinit var host: GlassHost
    private val customDocsRegistry = GlassDocRegistry()
    private var customDocLabels: Map<String, String> = emptyMap()

    private var apps: List<AppEntry> = emptyList()
    private var appsLoaded = false
    private var mode: DriveMode = DriveMode.PARK
    private var editMode = false
    private var editLayoutMode: DriveMode = DriveMode.PARK
    private var selectedId: String? = null
    private val undoStack = ArrayDeque<LayoutDoc>()
    private var topStripSig = ""
    private var paneAppPkg: String? = null
    private var projectionMode = "none"
    private var lastCoreArtB64 = ""
    private var lastCoreArt: Bitmap? = null
    private var steerNorm = 0f
    private var locationLabel = "--"
    private var gpsLat = Double.NaN
    private var gpsLng = Double.NaN
    private var gpsPlaceLabel: String? = null
    private var gpsPlaceLat = Double.NaN
    private var gpsPlaceLng = Double.NaN
    private var wallpaperColorCache: Pair<String, Int?>? = null
    private var awaitingPhoto = false
    private var pendingPhotoMode: DriveMode? = null
    private var phoneRefreshFuture: ScheduledFuture<*>? = null
    private var summaryFailures = 0
    private var summaryV = ""
    private var resolvedLookKey = ""
    private var lookInputKey = ""
    private var backgroundKey = ""
    private var pendingSnapshot: VehicleSnapshot? = null
    private var lastRawSnapshot: VehicleSnapshot? = null
    private var snapshotFlushScheduled = false
    private val snapshotFlushRunnable = Runnable {
        snapshotFlushScheduled = false
        val s = pendingSnapshot ?: return@Runnable
        pendingSnapshot = null
        if (!isFinishing && !isDestroyed && homeInFront) {
            lastRawSnapshot = s
            ClimateOptimism.observe(s)
            feed.applySnapshot(ClimateOptimism.effective(s) ?: s)
        }
    }
    private val climateListener = object : ClimateOptimism.Listener {
        override fun onClimateChanged() {
            if (isFinishing || isDestroyed || !homeInFront) return
            val raw = lastRawSnapshot ?: return
            val eff = ClimateOptimism.effective(raw) ?: raw
            feed.applySnapshot(eff)
        }
    }
    private var lastModeUiAt = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var scheduler: ScheduledExecutorService? = null
    private var liveFuture: ScheduledFuture<*>? = null
    private val io = Executors.newSingleThreadExecutor()
    private var paneController: EmbeddedPaneController? = null
    private val paneSlots = HashMap<String, EmbeddedPaneController.Slot>()
    private val paneViewKeys = HashMap<HomePaneView, String>()

    private var drawerOverlay: AppDrawerOverlay? = null
    private var climateOverlay: ClimatePanelOverlay? = null
    private var customiseOverlay: CustomiseOverlay? = null
    private var addSheet: AddWidgetSheet? = null
    private var barEditorOverlay: BarEditorOverlay? = null
    private var mapOverlay: FrameLayout? = null
    private var mapOverlayView: HomePaneView? = null
    private var mapOverlaySlot: EmbeddedPaneController.Slot? = null
    private var mapOverlayKey: String? = null

    private data class AutomationRow(val id: String, val name: String, val glyph: String, val mode: String)
    private var automations: Map<String, AutomationRow> = emptyMap()
    private var automationsLoaded = false
    private var shortcutSlotsRaw: List<JSONObject?> = listOf(null, null, null)
    private var sharedPollCount = 0
    private var idleLayer: View? = null
    private var idleRunnable: Runnable? = null
    private var homeInFront = false
    private var pendingOpenExtra: String? = null
    private var lastHomeFrontSig = ""
    private var homeStatus: HomeStatus = HomeStatus.NONE
    private val homeAliveMessenger = Messenger(Handler(Looper.getMainLooper()))

    private val homeFrontQueryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BarContract.ACTION_HOME_FRONT_QUERY) sendHomeFront(homeInFront, force = true)
        }
    }

    private val homeStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BarContract.ACTION_HOME_STATUS) {
                homeStatus = HomeStatus.from(intent)
                renderTopStrip(force = true)
            }
        }
    }

    private val clockTick = object : Runnable {
        override fun run() {
            renderTopStrip(force = true)
            handler.postDelayed(this, 15_000L)
        }
    }

    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            feed.applyMedia(MediaNowService.latest)
            renderTopStrip(force = true)
        }
    }

    private val snapshotListener = RailsClient.SnapshotListener { snapshot, changed -> onSnapshot(snapshot, changed) }
    private val stateListener = RailsClient.StateListener { state, reason -> onRailsState(state, reason) }

    // ── lifecycle ────────────────────────────────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyImmersive()
        rails = (application as OceanLauncherApp).rails
        prefs = LauncherPrefs(this)
        layoutStore = LayoutStore(this)
        cfg = prefs.loadLook()
        barCfg = prefs.loadBar()
        extractOpenExtra(intent)
        buildUi()
        setContentView(root)
        setupGlass()
        setupRails()
        (application as OceanLauncherApp).systemBar.setOverlayStateListener { up ->
            if (::bar.isInitialized) updateBar()
            if (::root.isInitialized && look != null) {
                if (homeInFront) sendHomeFront(true)
                renderTopStrip()
            }
        }
        (application as OceanLauncherApp).systemBar.onTopBandChanged = {
            if (::root.isInitialized && look != null) {
                renderTopStrip()
                if (::prefs.isInitialized) sendHomeFront(homeInFront, force = true)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        applyImmersive()
        homeInFront = true
        if (::host.isInitialized) host.resume()
        ClimateOptimism.addListener(climateListener)
        rails.addStateListener(stateListener)
        rails.addSnapshotListener(snapshotListener)
        (application as OceanLauncherApp).acquireRails("activity")
        refreshAll()
        consumePendingOpenExtra()
        try {
            val filter = IntentFilter(BarContract.ACTION_HOME_FRONT_QUERY)
            val statusFilter = IntentFilter(BarContract.ACTION_HOME_STATUS)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(homeFrontQueryReceiver, filter, "com.overdrive.permission.LAUNCHER_RAILS", null, Context.RECEIVER_EXPORTED)
                registerReceiver(homeStatusReceiver, statusFilter, "com.overdrive.permission.LAUNCHER_RAILS", null, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(homeFrontQueryReceiver, filter, "com.overdrive.permission.LAUNCHER_RAILS", null)
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(homeStatusReceiver, statusFilter, "com.overdrive.permission.LAUNCHER_RAILS", null)
            }
        } catch (_: Throwable) {}
        sendHomeFront(true, force = true)
        startPolling()
        refreshApps()
        refreshPhone()
        try {
            registerReceiver(mediaReceiver, IntentFilter(MediaNowService.ACTION_REFRESH))
        } catch (_: Throwable) {}
        MediaNowService.requestRefresh(this)
        feed.applyMedia(MediaNowService.latest)
        maybePauseMediaOnWake()
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)
    }

    /**
     * The head unit's own player resumes its last file by itself when the car wakes (the engine
     * sound saved in the car, in the owner's case); nothing in Ocean sends that play. With the
     * setting on, a session already playing as the home comes up is paused once, a few seconds
     * in, so the wake-up autoplay does not keep looping. A play the driver asks for afterwards
     * is untouched: this only runs on start, never on a tap.
     */
    private fun maybePauseMediaOnWake() {
        if (!cfg.pauseMediaOnWake) return
        handler.postDelayed({
            if (isFinishing || isDestroyed || !homeInFront) return@postDelayed
            val m = MediaNowService.latest
            if (m?.playing == true) MediaNowService.press(this, "toggle")
        }, 4_000L)
    }

    override fun onStop() {
        super.onStop()
        homeInFront = false
        sendHomeFront(false, force = true)
        try { unregisterReceiver(homeFrontQueryReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(homeStatusReceiver) } catch (_: Throwable) {}
        homeStatus = HomeStatus.NONE
        handler.removeCallbacks(clockTick)
        handler.removeCallbacks(snapshotFlushRunnable)
        snapshotFlushScheduled = false
        pendingSnapshot = null
        stopPolling()
        try { unregisterReceiver(mediaReceiver) } catch (_: Throwable) {}
        ClimateOptimism.removeListener(climateListener)
        rails.removeSnapshotListener(snapshotListener)
        rails.removeStateListener(stateListener)
        (application as OceanLauncherApp).releaseRails("activity")
        closeMapOverlay()
        clearIdleFade()
        paneController?.releaseAll(PanesContract.RELEASE_KEEP_APP)
        if (::background.isInitialized) background.setAnimated(false)
        if (::host.isInitialized) host.pause()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractOpenExtra(intent)
        if (look != null) consumePendingOpenExtra()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopPolling()
        scheduler?.shutdownNow()
        io.shutdownNow()
        if (::grid.isInitialized) {
            for (v in grid.childViews().values) {
                if (v is CarHeroView) v.destroy()
            }
        }
        carBackdrop?.destroy()
        carBackdrop = null
        if (::host.isInitialized) host.release()
        paneController?.destroy()
        (application as OceanLauncherApp).systemBar.setOverlayStateListener(null)
        (application as OceanLauncherApp).systemBar.onTopBandChanged = null
        ClimateOptimism.removeListener(climateListener)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            mapOverlay != null -> closeMapOverlay()
            drawerOverlay != null -> closeDrawer()
            climateOverlay != null -> closeClimatePanel()
            addSheet != null -> closeAddSheet()
            barEditorOverlay != null -> closeBarEditor()
            customiseOverlay != null -> closeCustomise()
            editMode -> exitEditMode()
            else -> moveTaskToBack(true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PHOTO_REQUEST) {
            awaitingPhoto = false
            if (resultCode != RESULT_OK) return
            val uri = data?.data
            if (uri == null) {
                Toast.makeText(this, "Nenhuma foto escolhida", Toast.LENGTH_SHORT).show()
                return
            }
            val slot = pendingPhotoMode
            io.execute {
                val dest = File(filesDir, "wallpaper_${slot?.wire ?: "all"}.jpg")
                val ok = try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    } != null
                } catch (_: Throwable) { false }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!ok) {
                        Toast.makeText(this, "Não foi possível usar essa foto", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    prefs.setPhoto(slot, dest.absolutePath)
                    cfg = prefs.loadLook()
                    if (slot == null) {
                        cfg = cfg.copy(wallpaperAll = WallpaperChoice.PHOTO, photoAll = dest.absolutePath)
                        prefs.saveLook(cfg)
                    } else {
                        cfg = cfg.copy(
                            wallpapers = cfg.wallpapers + (slot to WallpaperChoice.PHOTO),
                            photos = cfg.photos + (slot to dest.absolutePath)
                        )
                        prefs.saveLook(cfg)
                    }
                    wallpaperColorCache = null
                    refreshAll()
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PHONE_PERMISSION_REQUEST) refreshPhone()
    }

    private fun applyImmersive() {
        try {
            window.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        } catch (_: Throwable) {}
    }

    // ── UI construction ──────────────────────────────────────────────────────────────────────────────────────

    private fun buildUi() {
        root = FrameLayout(this)
        background = LauncherBackgroundView(this)
        root.addView(background, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        topStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(9), dp(20), dp(4))
        }
        column.addView(topStrip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        homeArea = FrameLayout(this).apply {
            setPadding(dp(14), dp(2), dp(14), dp(4))
        }
        column.addView(homeArea, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        editBar = EditBar(this, look ?: fallbackLook(), object : EditBar.Callbacks {
            override fun editDone() = exitEditMode()
            override fun editUndo() = undoLayout()
            override fun editMode(mode: DriveMode) { editLayoutMode = mode; selectedId = null; refreshHome() }
            override fun editOpenAdd() = showAddSheet()
            override fun editPreset() { exitEditMode(); showCustomise("layouts") }
            override fun editSelectedResize(dw: Int, dh: Int) = resizeSelected(dw, dh)
            override fun editSelectedOptions() { selectedPlacement()?.let { showCardOptions(it) } }
            override fun editSelectedRemove() = removeSelected()
            override fun editSelectedChangeApp() = changeSelectedApp()
            override fun editDeselect() { selectedId = null; grid.selectPlacement(null); updateEditBar() }
        })
        editBar.visibility = View.GONE
        column.addView(editBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(14), dp(2), dp(14), dp(4))
        })

        bar = LauncherBar(this, this)
        column.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(14), dp(0), dp(14), dp(8))
        })
        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (homeInFront && look != null) sendHomeFront(true)
        }
        topStrip.addOnLayoutChangeListener(layoutListener)
        bar.addOnLayoutChangeListener(layoutListener)
    }

    private fun fallbackLook(): ResolvedLook = LookResolver.resolve(this, cfg, LookResolver.ConfigCarState(
        cfg.dayNight, Calendar.getInstance().get(Calendar.HOUR_OF_DAY) !in 7..18, 0, 0, null, 0f, 0, false
    ))

    private fun setupGlass() {
        board = GlassDataBoard()
        feed = LauncherFeed(board)
        feed.onModeChanged = { m -> onModeChanged(m) }
        feed.onSummaryChanged = { onDataChanged() }
        feed.onSnapshotChanged = { onDataChanged() }
        feed.onWeatherChanged = { onDataChanged() }
        feed.onValuesChanged = { onDataChanged() }
        feed.seatKeyMode = barCfg.seatKeys

        host = GlassHost(this, board, customDocsRegistry)
        host.cardActions = GlassCardActions { action, done -> handleCardAction(action, done) }
        grid = LauncherGridView(this, host).apply {
            heroFactory = { CarHeroView(this@OceanLauncherActivity) }
            paneFactory = { p -> createPaneView(p) }
            onReleaseSpecial = { v ->
                when (v) {
                    is CarHeroView -> v.destroy()
                    is HomePaneView -> {
                        val key = paneViewKeys.remove(v)
                        if (key != null) {
                            paneSlots.remove(key)?.let { slot -> paneController?.unregister(slot) }
                        }
                    }
                }
            }
            onEditEnter = { enterEditMode() }
            onEditSelect = { p ->
                this@OceanLauncherActivity.selectedId = p?.id
                updateEditBar()
            }
            onEditLongPress = { p ->
                this@OceanLauncherActivity.selectedId = p.id
                grid.selectPlacement(p.id)
                showCardOptions(p)
            }
            onEditMove = { p, cells -> movePlacement(p, cells) }
        }
        homeArea.addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        paneController = EmbeddedPaneController(this, rails) { key, state -> onPaneState(key, state) }
    }

    private fun setupRails() {
        feed.setInstalledChecker { pkg -> apps.any { it.pkg == pkg } }
    }

    // ── data & rendering ─────────────────────────────────────────────────────────────────────────────────────

    private fun currentFamily(): Family = cfg.family()

    /**
     * The separate driving screen is gone by the owner's choice: in gear the home keeps the
     * parked layout and other apps stay full-screen between the two bars. The internal DRIVE
     * mode still drives live polling, dimming and idle-fade rules; only the layout (and its
     * wallpaper/photo/hero variants) no longer switches. The driving layout remains editable
     * in edit mode.
     */
    private fun activeLayoutMode(): DriveMode = when {
        editMode -> editLayoutMode
        mode == DriveMode.DRIVE -> DriveMode.PARK
        else -> mode
    }
    private fun activeLayout(): Layout = layoutStore.doc.family(currentFamily()).active.get(activeLayoutMode())
    private fun selectedPlacement(): Placement? = activeLayout().find(selectedId ?: "")

    private fun carIsNight(): Boolean {
        val s = feed.lastSnapshot
        // The snapshot's solar verdict first (it is the same GPS sun the core logs), then the
        // car's light sensor, then the summary's env flag, then the clock. The env flag alone
        // could hold a stale night over a bright morning.
        return when (s?.night) {
            VehicleSnapshot.YES -> true
            VehicleSnapshot.NO -> false
            else -> when (s?.lightLevel) {
                1, 2 -> false
                5 -> true
                else -> feed.envIsNight ?: run {
                    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                    h < 7 || h >= 19
                }
            }
        }
    }

    private fun clusterNight(): Boolean = when (cfg.dayNight) {
        DayNightChoice.DAY -> false
        DayNightChoice.NIGHT -> true
        DayNightChoice.AUTO -> carIsNight()
    }

    private fun resolveLook(): ResolvedLook {
        val s = feed.lastSnapshot
        val isNight = carIsNight()
        val speed = s?.speedKmh?.takeIf { !it.isNaN() } ?: 0f
        val limit = s?.speedLimitKmh?.takeIf { it != VehicleSnapshot.UNKNOWN } ?: 0
        val wallpaperPath = cfg.photoFor(activeLayoutMode())
        val wallpaperColor = if (cfg.matchWallpaper && wallpaperPath != null) {
            val cached = wallpaperColorCache
            if (cached != null && cached.first == wallpaperPath) cached.second
            else WallpaperPhotos.dominantColor(wallpaperPath).also { wallpaperColorCache = wallpaperPath to it }
        } else null
        val paint = s?.paintArgb?.takeIf { it != 0 } ?: feed.summaryVehicleColor ?: 0
        val ambient = s?.ambientArgb ?: 0
        return LookResolver.resolve(this, cfg, LookResolver.ConfigCarState(
            nightSensor = cfg.dayNight,
            carNight = isNight,
            paintArgb = paint,
            ambientArgb = ambient,
            wallpaperColor = wallpaperColor,
            speedKmh = speed,
            speedLimitKmh = limit,
            charging = mode == DriveMode.CHARGING
        ))
    }

    private fun is24h(): Boolean = when (cfg.clock24) {
        1 -> true
        0 -> false
        else -> android.text.format.DateFormat.is24HourFormat(this)
    }

    private fun ambientPaused(): Boolean = cfg.reduceMotion || feed.lastSnapshot?.let {
        it.recording == VehicleSnapshot.YES || it.thermalLevel >= VehicleSnapshot.THERMAL_WARM ||
            (mode == DriveMode.PARK && it.sentryArmed == VehicleSnapshot.YES)
    } ?: false

    private fun effectiveWallpaperKind(): WallpaperChoice {
        val k = cfg.wallpaperFor(activeLayoutMode())
        return if (cfg.family() == Family.CLEAR && k == WallpaperChoice.ANIMATED) WallpaperChoice.STUDIO else k
    }

    private fun applyBackground(l: ResolvedLook) {
        val kind = effectiveWallpaperKind()
        background.update(
            l, kind, cfg.photoFor(activeLayoutMode()),
            dim = if (mode == DriveMode.DRIVE) cfg.driveDim else 0f,
            nightDarken = cfg.nightDarken,
            animated = kind == WallpaperChoice.ANIMATED && !ambientPaused()
        )
    }

    private fun lookKeyOf(l: ResolvedLook): String = listOf(
        l.look, l.night, l.glassLook, l.accent, l.onAccent,
        l.spec.look, l.spec.accent, l.spec.style, l.spec.transparency, l.spec.blur,
        l.bgTop, l.bgBottom, l.panel, l.panelAlt, l.panelStroke,
        l.text, l.textMuted, l.textFaint, l.chipBg, l.accentSoft, l.danger, l.warn, l.good
    ).joinToString("|")

    /** Cheap key of everything [resolveLook] reads, so snapshots that don't change the look skip the resolver. */
    private fun lookInputKeyFor(): String {
        val s = feed.lastSnapshot
        val speedPart = if (cfg.accentPace) ((s?.speedKmh?.takeIf { !it.isNaN() } ?: 0f).toInt()) else 0
        return buildString {
            append(cfg.hashCode()).append('|').append(mode).append('|').append(carIsNight()).append('|')
            append(s?.paintArgb).append('|').append(s?.ambientArgb).append('|')
            append(s?.speedLimitKmh).append('|').append(speedPart).append('|')
            append(feed.summaryVehicleColor).append('|').append(cfg.photoFor(activeLayoutMode()))
        }.toString()
    }

    private fun backgroundKeyFor(l: ResolvedLook): String {
        val kind = effectiveWallpaperKind()
        val animated = kind == WallpaperChoice.ANIMATED && !ambientPaused()
        return buildString {
            append(l.bgTop).append('|').append(l.bgBottom).append('|').append(l.accent).append('|')
            append(l.isLight).append('|').append(l.glassLook).append('|').append(kind.wire).append('|')
            append(cfg.photoFor(activeLayoutMode())).append('|').append(mode).append('|').append(cfg.driveDim).append('|')
            append(cfg.nightDarken).append('|').append(animated)
        }.toString()
    }

    private fun refreshAll() {
        cfg = prefs.loadLook()
        barCfg = prefs.loadBar()
        look = resolveLook()
        resolvedLookKey = lookKeyOf(look!!)
        lookInputKey = lookInputKeyFor()
        (application as OceanLauncherApp).systemBar.onConfigChanged()
        val l = look!!
        applyBackground(l)
        backgroundKey = backgroundKeyFor(l)
        // host env
        host.env.reduceMotion = cfg.reduceMotion
        host.env.driving = mode == DriveMode.DRIVE
        host.env.clock24 = when (cfg.clock24) { 1 -> true; 0 -> false; else -> null }
        host.env.lowFidelity = feed.lastSnapshot?.let { it.recording == VehicleSnapshot.YES || it.thermalLevel >= VehicleSnapshot.THERMAL_WARM } ?: false
        host.ambientWhileDriving = cfg.weatherSkyDriving
        host.setUnits(cfg.tyreUnit, cfg.distanceUnit == "mi")
        feed.seatKeyMode = barCfg.seatKeys
        feed.setWeatherClock24(is24h())
        feed.setUnits(cfg.distanceUnit == "mi", cfg.tyreUnit)
        grid.liveAnimations = cfg.liveCar
        grid.maxQuality = cfg.car3dMax
        grid.longPressEdit = barCfg.longPressEdit
        grid.refreshHostTheme(l)
        refreshHome()
        renderTopStrip(force = true)
        updateBar()
        customiseOverlay?.refreshLook(l)
        climateOverlay?.update(l, feed.lastSnapshot)
        if (::root.isInitialized) root.post { if (homeInFront) sendHomeFront(true) }
    }

    private fun refreshHome() {
        clearIdleFade()
        val l = look ?: fallbackLook()
        val layout = activeLayout()
        grid.update(layout, l, editMode)
        grid.selectPlacement(selectedId)
        updateSpecialViews()
        updateBar()
        updateEditBar()
        syncPanes()
        scheduleIdleFade()
        if (::root.isInitialized) root.post { if (homeInFront) sendHomeFront(true) }
    }

    private fun shouldAllowIdleFade(): Boolean {
        if (!homeInFront || editMode || cfg.idleFade == "off") return false
        if (mode == DriveMode.DRIVE) return false
        if (mapOverlay != null || drawerOverlay != null || climateOverlay != null || customiseOverlay != null ||
            addSheet != null || barEditorOverlay != null) return false
        val layout = activeLayout()
        var cells = 0
        for (p in layout.items) cells += p.cells.w * p.cells.h
        return cells <= 40
    }

    private fun clearIdleFade() {
        idleRunnable?.let { handler.removeCallbacks(it) }
        idleRunnable = null
        idleLayer?.let { homeArea.removeView(it) }
        idleLayer = null
        if (::grid.isInitialized) {
            grid.animate().cancel()
            grid.alpha = 1f
        }
    }

    private fun scheduleIdleFade() {
        idleRunnable?.let { handler.removeCallbacks(it) }
        idleRunnable = null
        if (!shouldAllowIdleFade()) {
            if (idleLayer != null) {
                homeArea.removeView(idleLayer)
                idleLayer = null
                grid.animate().cancel()
                grid.alpha = 1f
            }
            return
        }
        if (idleLayer != null || !::grid.isInitialized) return
        val delay = if (cfg.idleFade == "30s") 30_000L else 10_000L
        val r = Runnable {
            idleRunnable = null
            if (!shouldAllowIdleFade() || idleLayer != null) return@Runnable
            val layer = View(this).apply {
                isClickable = true
                setOnClickListener { restoreIdleCards() }
            }
            idleLayer = layer
            homeArea.addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            grid.animate().alpha(0f).setDuration(450L).start()
        }
        idleRunnable = r
        handler.postDelayed(r, delay)
    }

    private fun restoreIdleCards() {
        idleLayer?.let { homeArea.removeView(it) }
        idleLayer = null
        grid.animate().cancel()
        grid.animate().alpha(1f).setDuration(200L).start()
        scheduleIdleFade()
    }

    private fun updateSpecialViews() {
        val l = look ?: return
        val s = feed.lastSnapshot
        val summary = feed.summaryObject()
        val model = feed.carModelId ?: s?.modelId
        val paint = s?.paintArgb?.takeIf { it != 0 } ?: feed.summaryVehicleColor ?: 0
        // No driving screen: the hero follows the shown layout, not the gear.
        val heroMode = when (activeLayoutMode()) {
            DriveMode.CHARGING -> "charging"
            else -> "park"
        }
        updateCarBackdrop(l, heroMode, model, paint, s, summary)
        for ((_, v) in grid.childViews()) {
            if (v is CarHeroView) {
                v.prefsTyreUnit = cfg.tyreUnit
                v.setLook(l, cfg.liveCar, cfg.car3dMax)
                v.setMode(heroMode)
                v.setVehicle(model, paint, s, summary)
                v.setSteering(steerNorm)
            } else if (v is HomePaneView) {
                v.setPalette(l)
            }
        }
    }

    /**
     * The optional blurred 3D car behind the home cards: the hero rendered at a third of the
     * home's size and scaled back up, which is the blur — no per-frame blur cost on this
     * head unit, and the WebView itself renders fewer pixels. It never takes touches.
     */
    private fun updateCarBackdrop(l: ResolvedLook, heroMode: String, model: String?, paint: Int,
                                  s: VehicleSnapshot?, summary: org.json.JSONObject?) {
        if (!cfg.car3dBackdrop) {
            carBackdrop?.let { homeArea.removeView(it); it.destroy() }
            carBackdrop = null
            return
        }
        val hero = carBackdrop ?: CarHeroView(this).also { v ->
            v.setChipsVisible(false)
            v.isClickable = false
            v.isFocusable = false
            v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            v.alpha = 0.5f
            homeArea.addView(v, 0, FrameLayout.LayoutParams(1, 1, android.view.Gravity.CENTER))
            carBackdrop = v
        }
        val w = homeArea.width
        val h = homeArea.height
        if (w > 0 && h > 0) {
            val lp = hero.layoutParams as FrameLayout.LayoutParams
            val tw = (w / 3).coerceAtLeast(1)
            val th = (h / 3).coerceAtLeast(1)
            if (lp.width != tw || lp.height != th) {
                lp.width = tw; lp.height = th
                hero.layoutParams = lp
            }
            hero.scaleX = 3f
            hero.scaleY = 3f
        }
        hero.setLook(l, cfg.liveCar, cfg.car3dMax)
        hero.setMode(heroMode)
        hero.setVehicle(model, paint, s, summary)
        hero.setSteering(steerNorm)
    }

    private fun updateBar() {
        val l = look ?: return
        grid.longPressEdit = barCfg.longPressEdit
        val overlayUp = (application as OceanLauncherApp).systemBar.overlayBarUp
        bar.visibility = if (barCfg.enabled && !overlayUp) View.VISIBLE else View.GONE
        if (!barCfg.enabled || overlayUp) return
        bar.update(l, barCfg, feed.lastSnapshot, feed.summaryObject(), feed.carDriveSide == "rhd") { entry ->
            dockResolver(entry)
        }
    }

    private fun normalizeDockEntry(entry: String): String = when (entry) {
        "maps" -> "role:maps"
        "music" -> "role:media"
        "camera" -> "role:cameras"
        "phone" -> "role:phone"
        "overdrive" -> "od"
        else -> entry
    }

    private fun dockRole(entry: String): String? = when (normalizeDockEntry(entry)) {
        "role:maps" -> "maps"
        "role:media" -> "music"
        "role:phone" -> "phone"
        "role:cameras" -> "camera"
        "waze" -> "waze"
        else -> null
    }

    private fun dockResolver(entry: String): Pair<Drawable?, String?> {
        val canonical = normalizeDockEntry(entry)
        val roleLabel = when (canonical) {
            "role:maps" -> "Mapas"
            "role:media" -> "Mídia"
            "role:phone" -> "Telefone"
            "role:cameras" -> "Câmeras"
            "od" -> "OverDrive"
            "drawer" -> "Apps"
            "waze" -> "Waze"
            else -> when {
                canonical.startsWith("mode:") -> "Modo"
                canonical.startsWith("sc:") -> "Câmera"
                canonical.startsWith("app:") -> canonical.removePrefix("app:").substringAfterLast('.')
                else -> canonical
            }
        }
        if (canonical == "drawer") return getDrawable(R.drawable.ic_apps) to roleLabel
        val pkg = when {
            canonical.startsWith("app:") -> canonical.removePrefix("app:")
            canonical == "od" -> "com.overdrive.app"
            canonical.startsWith("mode:") || canonical.startsWith("sc:") -> null
            else -> dockRole(canonical)?.let { InstalledApps.defaultPackageFor(this, it) }
        }
        val app = pkg?.let { p -> apps.firstOrNull { it.pkg == p } }
        if (app != null) return app.icon to app.label
        if (pkg != null) {
            try {
                val ai = packageManager.getApplicationInfo(pkg, 0)
                val icon = packageManager.getApplicationIcon(ai)
                val label = packageManager.getApplicationLabel(ai).toString().ifBlank { roleLabel ?: pkg }
                return icon to label
            } catch (_: Throwable) {}
        }
        if (canonical == "od") return getDrawable(R.drawable.ic_overdrive) to roleLabel
        return null to roleLabel
    }

    private fun onDataChanged() {
        val inKey = lookInputKeyFor()
        val cached = look
        val l: ResolvedLook
        if (cached == null || inKey != lookInputKey) {
            lookInputKey = inKey
            val next = resolveLook()
            val key = lookKeyOf(next)
            l = next
            if (key != resolvedLookKey) {
                resolvedLookKey = key
                look = next
                grid.refreshHostTheme(next)
            }
        } else {
            l = cached
        }
        val bgKey = backgroundKeyFor(l)
        if (bgKey != backgroundKey) {
            backgroundKey = bgKey
            applyBackground(l)
        }
        updateSpecialViews()
        updateBar()
        renderTopStrip()
        climateOverlay?.update(l, feed.lastSnapshot)
        if (::root.isInitialized) root.post { if (homeInFront) sendHomeFront(true) }
    }

    private fun onSnapshot(snapshot: VehicleSnapshot, changed: Int) {
        // Rails can push snapshots at up to 20 Hz while driving; coalesce them so the home UI and WebView
        // are not re-laid-out and re-rendered for every delta.
        pendingSnapshot = snapshot.copy()
        if (!snapshotFlushScheduled) {
            snapshotFlushScheduled = true
            handler.postDelayed(snapshotFlushRunnable, 100L)
        }
    }

    private fun onModeChanged(m: DriveMode) {
        val prev = mode
        mode = m
        prefs.setLastMode(m)
        if (prev != m) {
            if (look != null) refreshAll()
            startLivePolling()
            updateBar()
            renderTopStrip(force = true)
        }
    }

    private fun onRailsState(state: RailsClient.State, reason: Int) {
        if (state == RailsClient.State.CONNECTED) {
            val s = rails.lastSnapshot()
            if (s != null && s.live) {
                val raw = s.copy()
                lastRawSnapshot = raw
                ClimateOptimism.observe(raw)
                feed.applySnapshot(ClimateOptimism.effective(raw) ?: raw)
            }
        }
    }

    private fun extractOpenExtra(intent: Intent?) {
        if (intent?.action != BarContract.ACTION_OPEN) return
        intent.getStringExtra(BarContract.EXTRA_OPEN)?.takeIf { it.isNotEmpty() }?.let { pendingOpenExtra = it }
    }

    private fun consumePendingOpenExtra() {
        val extra = pendingOpenExtra ?: return
        pendingOpenExtra = null
        when (extra) {
            BarContract.OPEN_HOME -> {
                closeAllOverlays()
                if (editMode) exitEditMode()
            }
            BarContract.OPEN_DRAWER -> openDrawer()
            BarContract.OPEN_BAR_EDITOR -> showBarEditor()
            BarContract.OPEN_CLIMATE -> showClimatePanel()
            BarContract.OPEN_MODES -> showCustomise("layouts")
            else -> {}
        }
    }

    /** Tells OverDrive's main app the home's front state, theme, insets and cluster day/night. */
    private fun sendHomeFront(front: Boolean, force: Boolean = false) {
        val l = look ?: return
        val overlayUp = (application as OceanLauncherApp).systemBar.overlayBarUp
        val topBandUp = (application as OceanLauncherApp).systemBar.topBandShows
        val top = if (::topStrip.isInitialized && topStrip.visibility == View.VISIBLE) topStrip.height else 0
        val bottom = if (!overlayUp && ::bar.isInitialized && bar.visibility == View.VISIBLE) {
            bar.height + ((bar.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin ?: 0)
        } else 0
        val cluster = if (cfg.clusterFollowsDayNight) clusterNight() else null
        val sig = listOf(front, l.night, l.spec, cluster, top, bottom, cfg.clusterFollowsDayNight, topBandUp).joinToString("|")
        if (!force && sig == lastHomeFrontSig) return
        lastHomeFrontSig = sig
        try {
            val i = Intent(BarContract.ACTION_HOME_FRONT).setPackage("com.overdrive.app")
            i.putExtra(BarContract.EXTRA_HOME_FRONT, front)
            i.putExtra(BarContract.EXTRA_HOME_ALIVE, homeAliveMessenger)
            i.putExtra(BarContract.EXTRA_HOME_NIGHT, l.night)
            i.putExtra(BarContract.EXTRA_HOME_TOP, top)
            i.putExtra(BarContract.EXTRA_HOME_BOTTOM, bottom)
            i.putExtra(BarContract.EXTRA_HOME_SHOWS_STATUS, true)
            i.putExtra(BarContract.EXTRA_TOP_SHOWS_STATUS, topBandUp)
            if (cluster != null) i.putExtra(BarContract.EXTRA_CLUSTER_NIGHT, cluster)
            i.putExtra(BarContract.EXTRA_THEME_LOOK, l.spec.look.wire)
            i.putExtra(BarContract.EXTRA_THEME_ACCENT, l.accent)
            i.putExtra(BarContract.EXTRA_THEME_STYLE, l.spec.style.wire)
            i.putExtra(BarContract.EXTRA_THEME_TRANSPARENCY, l.spec.transparency)
            i.putExtra(BarContract.EXTRA_THEME_BLUR, l.spec.blur)
            sendBroadcast(i, "com.overdrive.permission.LAUNCHER_RAILS")
        } catch (_: Throwable) {}
    }

    // ── top strip ─────────────────────────────────────────────────────────────────────────────────────────────

    private fun renderTopStrip(force: Boolean = false) {
        if (!barCfg.topBar) {
            topStrip.visibility = View.GONE
            topStripSig = ""
            return
        }
        topStrip.visibility = View.VISIBLE
        val l = look ?: return
        val s = feed.lastSnapshot
        val soc = s?.socPct?.takeIf { !it.isNaN() }?.roundToInt() ?: feed.summarySocPct?.roundToInt()
        val range = feed.summaryCalibratedRangeKm
            ?: s?.rangeKm?.takeIf { it != VehicleSnapshot.UNKNOWN }
            ?: feed.summaryRangeKm?.roundToInt()
        val outside = feed.envTempC ?: s?.outsideTempC?.takeIf { !it.isNaN() } ?: feed.weatherTemperature()
        val localPlace = locationLabel.takeIf { it != "--" }
        val envPlace = feed.envPlace
        val place = when {
            localPlace != null && localPlace.contains(',') -> localPlace
            envPlace != null && envPlace.contains(',') -> envPlace
            localPlace != null -> localPlace
            else -> envPlace
        }
        val clear = cfg.theme == ThemeChoice.CLEAR
        val radios = TopBarActions.readRadios(applicationContext)
        val miles = cfg.distanceUnit == "mi"
        val distUnit = if (miles) "mi" else "km"
        fun dist(km: Int): Int = if (miles) (km * 0.621371f).roundToInt() else km
        // Owner layout, same as the global top band: left = AI robot, larger clock/date and
        // place; centre = open-app tabs; right = Wi-Fi, 4G, outside temp, battery/range.
        val tabs = (application as OceanLauncherApp).systemBar.openAppTabs()
        val now = Calendar.getInstance()
        val sig = listOf(
            now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE),
            soc, range, outside, place, editMode,
            cfg.clock24, barCfg.stripHidden, isLightText(l), barCfg.topBar,
            s?.chargeState, clear, cfg.distanceUnit, homeStatus.toString(),
            radios.signature(), tabs.joinToString(",") { it.pkg + if (it.foreground) "*" else "" }
        ).joinToString("|")
        if (!force && sig == topStripSig) return
        topStripSig = sig
        topStrip.removeAllViews()

        fun chip(text: String, onClick: (() -> Unit)? = null): TextView {
            val c = contextTextView(text, 12.5f, l.text, bold = true)
            c.pillButton(LookResolver.chipFill(l, .82f), l.text, 14f, 10, 5, 12.5f, true,
                LookResolver.withAlpha(l.text, .08f))
            if (onClick != null) c.setOnClickListener { onClick() }
            return c
        }
        fun addChip(c: TextView, endMargin: Int = 6) {
            topStrip.addView(c, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(endMargin) })
        }

        // Left: AI assistant with the robot icon.
        val ai = contextTextView("", 11f, l.onAccent, bold = true)
        ai.pillButton(LookResolver.withAlpha(l.accent, .90f), l.onAccent, 14f, 10, 6, 11f, true,
            LookResolver.withAlpha(l.accent, .60f))
        try {
            val robot = getDrawable(R.drawable.ic_robot)?.mutate()
            robot?.setTint(l.onAccent)
            robot?.setBounds(0, 0, dp(22), dp(22))
            ai.setCompoundDrawables(robot, null, null, null)
        } catch (_: Throwable) { ai.text = "IA" }
        ai.contentDescription = "Assistente IA"
        ai.setOnClickListener {
            TopBarActions.requestAssistant(this) { launchOverDrivePage("assistant_voice") }
        }
        addChip(ai, 10)

        // Left: larger clock, date and place below.
        val clockCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnClickListener { showCustomise("units") }
        }
        val is24 = is24h()
        val hour12 = if (is24) now.get(Calendar.HOUR_OF_DAY) else ((now.get(Calendar.HOUR_OF_DAY) + 11) % 12 + 1)
        val minute = String.format(Locale.US, "%02d", now.get(Calendar.MINUTE))
        val timeText = if (is24) String.format(Locale.US, "%02d:%s", hour12, minute)
        else String.format(Locale.US, "%d:%s %s", hour12, minute, if (now.get(Calendar.AM_PM) == Calendar.PM) "PM" else "AM")
        clockCol.addView(contextTextView(timeText, 30f, l.text, bold = true))
        val datePlace = String.format(Locale.getDefault(), "%ta, %td %tb", now, now, now) +
            (place?.let { " · $it" } ?: "")
        clockCol.addView(contextTextView(datePlace, 13f, l.textMuted).apply { setPadding(0, dp(2), 0, 0) })
        topStrip.addView(clockCol, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(10) })

        // Centre: open-app tabs, most recent first, foreground highlighted. Status chips
        // (trip) ride along after the tabs when present; recording/mic stay off the band.
        val centre = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (tab in tabs.take(6)) {
            val label = if (tab.label.length > 14) tab.label.take(13) + "…" else tab.label
            val fg = if (tab.foreground) l.text else l.textMuted
            val bg = if (tab.foreground) LookResolver.withAlpha(l.accent, .22f) else LookResolver.chipFill(l, .82f)
            val stroke = if (tab.foreground) LookResolver.withAlpha(l.accent, .65f)
                else LookResolver.withAlpha(l.text, .08f)
            val c = contextTextView(label, 12.5f, fg, bold = true)
            c.pillButton(bg, fg, 14f, 10, 5, 12.5f, true, stroke)
            try {
                val icon = tab.icon?.mutate()
                icon?.setBounds(0, 0, dp(18), dp(18))
                c.setCompoundDrawables(icon, null, null, null)
                c.compoundDrawablePadding = dp(5)
            } catch (_: Throwable) {}
            c.contentDescription = tab.label
            val pkg = tab.pkg
            c.setOnClickListener { (application as OceanLauncherApp).systemBar.launchOpenApp(pkg) }
            centre.addView(c, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) })
        }
        for (hi in 0 until homeStatus.size()) {
            val kind = homeStatus.kind(hi)
            if (kind == HomeStatus.KIND_REC || kind == HomeStatus.KIND_CLIP ||
                kind == HomeStatus.KIND_MIC) continue
            val tone = homeStatus.tone(hi)
            val color: Int = when (tone) {
                HomeStatus.TONE_LIVE -> 0xFF45D483.toInt()
                HomeStatus.TONE_ARMED -> 0xFFF5B84A.toInt()
                HomeStatus.TONE_FAULT -> l.danger
                HomeStatus.TONE_SAVED -> 0xFF58B9FF.toInt()
                else -> l.textMuted
            }
            val target = homeStatus.target(hi) ?: when (kind) {
                HomeStatus.KIND_REC, HomeStatus.KIND_CLIP -> "recordings"
                HomeStatus.KIND_MIC -> "remote_communication"
                HomeStatus.KIND_TRIP -> "trips"
                else -> "dashboard"
            }
            val c = chip("● ${homeStatus.label(hi)}") { launchOverDrivePage(target) }
            c.setTextColor(color)
            centre.addView(c, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) })
        }
        topStrip.addView(centre, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // Right: Wi-Fi, 4G, outside temperature, battery with personalised range.
        fun radioChip(text: String, on: Boolean, radio: String) {
            val live = 0xFF45D483.toInt()
            val fg = if (on) live else l.textMuted
            val bg = if (on) LookResolver.withAlpha(live, .20f) else LookResolver.chipFill(l, .82f)
            val stroke = if (on) LookResolver.withAlpha(live, .45f) else LookResolver.withAlpha(l.text, .08f)
            val c = contextTextView(text, 12.5f, fg, bold = true)
            c.pillButton(bg, fg, 14f, 10, 5, 12.5f, true, stroke)
            c.contentDescription = when (radio) {
                "wifi" -> "Escolher rede Wi-Fi"
                else -> if (on) "Desligar dados móveis" else "Ligar dados móveis"
            }
            c.setOnClickListener { if (radio == "wifi") TopBarActions.openWifiPicker(this) else toggleTopRadio(radio) }
            addChip(c)
        }
        if ((barCfg.stripHidden and (1 shl 1)) == 0) {
            radioChip("Wi-Fi", radios.wifiOn, "wifi")
            radioChip("4G", radios.mobileOn, "data")
        }
        if ((barCfg.stripHidden and (1 shl 5)) == 0 && outside != null) {
            addChip(chip(String.format(Locale.US, "%.0f°", outside)))
        }
        if ((barCfg.stripHidden and (1 shl 0)) == 0) {
            val batText = buildString {
                if (s != null && s.chargeState == VehicleSnapshot.CHARGE_CHARGING) append("⚡ ")
                if (soc != null) append("$soc%") else append("--%")
                if (range != null && range > 0) append(" · ${dist(range)} $distUnit")
            }
            addChip(chip(batText) { launchOverDrivePage("dashboard") }, 0)
        }
        if (!editMode) {
            val edit = chip("✎") { enterEditMode() }
            edit.contentDescription = "Editar"
            topStrip.addView(edit, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) })
        }
    }

    private fun toggleTopRadio(radio: String) {
        TopBarActions.toggleRadio(this, radio) {
            renderTopStrip(force = true)
            handler.postDelayed({ renderTopStrip(force = true) }, 700L)
        }
    }

    private fun isLightText(l: ResolvedLook) = l.isLight

    private fun contextTextView(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
            includeFontPadding = false
        }

    private fun connectionSummary(): String {
        val parts = ArrayList<String>()
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) parts.add("4G")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) parts.add("Wi-Fi")
            }
        } catch (_: Throwable) {}
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wm.isWifiEnabled && parts.none { it == "Wi-Fi" }) parts.add("Wi-Fi")
        } catch (_: Throwable) {}
        try {
            val bt = BluetoothAdapter.getDefaultAdapter()
            if (bt != null && bt.isEnabled) parts.add("BT")
        } catch (_: Throwable) {}
        return if (parts.isEmpty()) "Sem conexão" else parts.joinToString(" ")
    }

    private fun showConnectionsDialog() {
        val l = look ?: return
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(4)) }
        var wifiOn = false
        try { wifiOn = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled } catch (_: Throwable) {}
        var btOn = false
        var btName = "Bluetooth"
        try {
            BluetoothAdapter.getDefaultAdapter()?.let { btOn = it.isEnabled; btName = it.name ?: "Bluetooth" }
        } catch (_: Throwable) {}
        var dataOn = false
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            dataOn = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        } catch (_: Throwable) {}
        fun line(title: String, sub: String, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(contextTextView(title, 13f, l.text, bold = true))
            col.addView(contextTextView(sub, 11f, l.textMuted))
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val b = contextTextView("Abrir", 11f, l.accent, bold = true)
            b.pillButton(l.accentSoft, l.accent, 10f, 12, 6, 11f, true)
            b.setOnClickListener { action() }
            row.addView(b)
            panel.addView(row)
        }
        line("Wi-Fi", if (wifiOn) "Ligado" else "Desligado") {
            try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
        }
        line("Bluetooth", if (btOn) "Ligado · $btName" else "Desligado") {
            try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
        }
        line("Dados móveis", if (dataOn) "Conectado" else "Sem serviço ou desligado") {
            try { startActivity(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
        }
        AlertDialog.Builder(this).setTitle("Conexões").setView(panel).setPositiveButton("Fechar", null).show()
    }

    // ── panes & 3D ───────────────────────────────────────────────────────────────────────────────────────────

    private fun createPaneView(p: Placement): HomePaneView {
        val v = HomePaneView(this)
        val key = "home-pane-${p.id}"
        paneViewKeys[v] = key
        v.fallback.setOnClickListener {
            val pkg = InstalledApps.defaultPackageFor(this, "maps")
            if (pkg != null) launchPackage(pkg)
        }
        val ctrl = paneController
        if (ctrl != null) {
            paneSlots.remove(key)?.let { ctrl.unregister(it) }
            val slot = ctrl.Slot(key, v.surface)
            ctrl.register(slot)
            paneSlots[key] = slot
        }
        return v
    }

    private fun onPaneState(key: String, state: PaneState?) {
        val bad = state == null || state.phase == PanesContract.PHASE_FAILED ||
            state.phase == PanesContract.PHASE_REFUSED || state.phase == PanesContract.PHASE_ENDED ||
            state.phase == PanesContract.PHASE_MOVED || state.phase == PanesContract.PHASE_PROMOTED
        val message = when {
            state == null -> "Não foi possível abrir o painel"
            state.phase == PanesContract.PHASE_MOVED -> "O app está em outro painel"
            state.phase == PanesContract.PHASE_PROMOTED -> "O app está em tela cheia"
            else -> when (state.reason) {
                PanesContract.REASON_PROJECTION_UPRIGHT -> "Gire a tela para paisagem para usar projeção"
                PanesContract.REASON_PROJECTION_SMALL -> "Painel estreito demais para projeção"
                PanesContract.REASON_PROJECTION_CLUSTER -> "Projeção em uso no painel de instrumentos"
                PanesContract.REASON_DISPLAY_DENIED -> "Este app não pode rodar neste painel"
                PanesContract.REASON_NOT_FOUND -> "App não encontrado neste carro"
                PanesContract.REASON_TIMEOUT -> "O app demorou para abrir neste painel"
                PanesContract.REASON_FINISHED, PanesContract.REASON_CRASHED -> "O app fechou no painel"
                PanesContract.REASON_START_FAILED -> "Não foi possível iniciar este painel"
                else -> "Não foi possível abrir o painel"
            }
        }
        if (key == mapOverlayKey) {
            runOnUiThread {
                mapOverlayView?.let { view ->
                    view.setPaneActive(!bad)
                    if (bad) {
                        view.hint.text = message
                        view.hint.visibility = View.VISIBLE
                    }
                }
            }
            return
        }
        val view = paneViewKeys.entries.firstOrNull { it.value == key }?.key
        if (view != null) {
            runOnUiThread {
                view.setPaneActive(!bad)
                if (bad) {
                    view.hint.text = message
                    view.hint.visibility = View.VISIBLE
                } else {
                    view.hint.visibility = View.GONE
                }
            }
        }
    }

    private fun resolvePanePackage(requested: String?): String? {
        val req = requested?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            req == null -> {
                val proj = if (barCfg.projectionPanes && projectionMode != "none") {
                    projectionPackage(projectionMode)
                } else null
                proj ?: InstalledApps.defaultPackageFor(this, "waze")
                    ?: InstalledApps.defaultPackageFor(this, "maps")
                    ?: PanesContract.APP_OVERDRIVE_MAP
            }
            req == PanesContract.APP_OVERDRIVE_MAP || req == "overdrive-map" || req == "overdrive" ->
                PanesContract.APP_OVERDRIVE_MAP
            req == "androidauto" -> projectionPackage("androidauto")
            req == "carplay" -> projectionPackage("carplay")
            req == "waze" -> InstalledApps.defaultPackageFor(this, "waze")
            req == "maps" -> InstalledApps.defaultPackageFor(this, "maps") ?: PanesContract.APP_OVERDRIVE_MAP
            req.startsWith("app:") -> req.removePrefix("app:").takeIf { isPackageInstalled(it) }
            req.contains('.') -> req.takeIf { isPackageInstalled(it) }
            else -> InstalledApps.defaultPackageFor(this, req)
        }
    }

    private fun syncPanes() {
        val ctrl = paneController ?: return
        val l = look ?: return
        val layout = activeLayout()
        for ((id, v) in grid.childViews()) {
            if (v !is HomePaneView) continue
            val p = layout.find(id) ?: continue
            val key = paneViewKeys[v] ?: continue
            val slot = paneSlots[key] ?: continue
            val requested = p.config["app"]?.takeIf { it.isNotBlank() }
            val pkg = resolvePanePackage(requested)
            if (pkg == null) {
                ctrl.setSlot(slot, null, l.panel)
                v.setPaneActive(false)
                v.hint.text = when (requested) {
                    "androidauto" -> "Android Auto não encontrado neste carro"
                    "carplay" -> "CarPlay não encontrado neste carro"
                    "waze" -> "Waze não está instalado neste carro"
                    else -> "Mapa / app em painel"
                }
                v.hint.visibility = View.VISIBLE
            } else {
                val app = PaneApp(pkg, null).apply {
                    if (barCfg.projectionPanes && com.overdrive.rails.ProjectionApps.isProjection(pkg)) {
                        flags = PanesContract.APP_PROJECTION_OK
                    }
                }
                ctrl.setSlot(slot, app, l.panel)
                v.surface.visibility = View.VISIBLE
                v.fallback.visibility = View.VISIBLE
                v.hint.visibility = View.GONE
            }
        }
    }

    private fun showMapOverlay() {
        if (mapOverlay != null) return
        clearIdleFade()
        val l = look ?: return
        val ctrl = paneController ?: return
        val pkg = resolvePanePackage(null) ?: run {
            Toast.makeText(this, "Nenhum app de mapas encontrado", Toast.LENGTH_SHORT).show()
            return
        }
        val v = HomePaneView(this)
        val key = "home-map-overlay"
        val slot = ctrl.Slot(key, v.surface)
        ctrl.register(slot)
        mapOverlayKey = key
        mapOverlaySlot = slot
        mapOverlayView = v
        v.setPalette(l)
        v.hint.text = "Mapa"
        v.hint.visibility = View.GONE
        val app = PaneApp(pkg, null).apply {
            if (barCfg.projectionPanes && com.overdrive.rails.ProjectionApps.isProjection(pkg)) {
                flags = PanesContract.APP_PROJECTION_OK
            }
        }
        ctrl.setSlot(slot, app, l.panel)
        v.surface.visibility = View.VISIBLE
        val overlay = FrameLayout(this)
        overlay.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val close = contextTextView("Fechar mapa", 11.5f, l.text, bold = true)
        close.pillButton(LookResolver.chipFill(l, 0.92f), l.text, 14f, 12, 6, 11.5f, true, LookResolver.withAlpha(l.text, 0.12f))
        close.setOnClickListener { closeMapOverlay() }
        overlay.addView(close, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(14); topMargin = dp(12)
        })
        mapOverlay = overlay
        homeArea.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closeMapOverlay() {
        mapOverlay?.let { homeArea.removeView(it) }
        mapOverlay = null
        mapOverlayView = null
        mapOverlayKey = null
        val slot = mapOverlaySlot
        mapOverlaySlot = null
        if (slot != null) paneController?.unregister(slot)
        if (look != null) scheduleIdleFade()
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
        packageManager.getPackageInfo(pkg, 0); true
    } catch (_: Throwable) { false }

    private fun queryProjectionMode(): String {
        val res = httpRequest("GET", "/api/launcher/projection")
        if (res.code !in 200..299) return "none"
        return try {
            val v = JSONObject(res.body).optString("projection", "none")
            if (v == "carplay" || v == "androidauto") v else "none"
        } catch (_: Throwable) { "none" }
    }

    // ── bar host ──────────────────────────────────────────────────────────────────────────────────────────────

    override fun barOpenDrawer() = openDrawer()
    override fun barOpenClimatePanel() = showClimatePanel()
    override fun barOpenEditor() = showBarEditor()
    override fun barModeShortcut() = showCustomise("layouts")

    override fun barNav(action: String) {
        val app = application as OceanLauncherApp
        when (action) {
            "back" -> onBackPressed()
            "home" -> {
                closeAllOverlays()
                if (editMode) exitEditMode()
            }
            "apps", "drawer" -> openDrawer()
            "recents" -> { if (!app.systemBar.sendKey(BarContract.KEY_RECENTS)) runShellKey(187) }
            "split" -> app.systemBar.requestSplit()
            "screenoff", "screen_off" -> { if (!app.systemBar.sendKey(BarContract.KEY_SCREEN_OFF)) runShellKey(26) }
            "rotate" -> rails.command(VehicleCommand.of(VehicleCommand.ROTATE_SCREEN), null)
            "settings" -> openCarSettings()
            else -> {}
        }
    }

    private fun runShellKey(keyCode: Int) {
        try { Runtime.getRuntime().exec(arrayOf("sh", "-c", "input keyevent $keyCode")).waitFor() } catch (_: Throwable) {}
    }

    override fun barLaunchDock(entry: String) {
        val canonical = normalizeDockEntry(entry)
        when {
            canonical == "drawer" -> openDrawer()
            canonical == "od" -> openOverDriveApp()
            canonical.startsWith("mode:") -> showCustomise("layouts")
            canonical.startsWith("sc:") -> openCameraShortcut(canonical.removePrefix("sc:"))
            canonical == "role:maps" && barCfg.mapsOverHome && mode == DriveMode.PARK -> showMapOverlay()
            else -> {
                val pkg = when {
                    canonical.startsWith("app:") -> canonical.removePrefix("app:")
                    else -> dockRole(canonical)?.let { InstalledApps.defaultPackageFor(this, it) }
                }
                if (pkg != null) launchPackage(pkg) else Toast.makeText(this, "App não encontrado", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openCameraShortcut(kind: String) {
        val pkg = listOf("com.byd.avc", "com.byd.camera", "com.byd.avm", "com.android.camera2").firstOrNull { isPackageInstalled(it) }
        if (pkg != null) launchPackage(pkg)
        else Toast.makeText(this, "Câmera não encontrada", Toast.LENGTH_SHORT).show()
    }

    override fun barClimate(action: String) {
        ClimateActions.send(action, feed.lastSnapshot, barCfg, rails)
    }

    // ── app drawer / overlays ────────────────────────────────────────────────────────────────────────────────

    private fun openDrawer() {
        if (drawerOverlay != null) return
        val l = look ?: return
        val overlay = AppDrawerOverlay(this, l, apps, prefs, onLaunch = { app ->
            closeDrawer()
            launchComponent(app.component)
        }, onClose = { closeDrawer() }, onOpenInPane = { pkg ->
            paneAppPkg = pkg
            val layout = activeLayout()
            val pane = layout.items.firstOrNull { it.isPane }
            if (pane == null) {
                Toast.makeText(this, "Adicione um painel de app à Home primeiro", Toast.LENGTH_SHORT).show()
            } else {
                val updated = pane.copy(config = pane.config + ("app" to pkg))
                commitActiveLayout(layout.replace(updated))
                Toast.makeText(this, "Painel: ${apps.firstOrNull { it.pkg == pkg }?.label ?: pkg}", Toast.LENGTH_SHORT).show()
            }
        })
        drawerOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closeDrawer() {
        drawerOverlay?.let { root.removeView(it) }
        drawerOverlay = null
        if (look != null) scheduleIdleFade()
    }

    private fun showClimatePanel() {
        if (climateOverlay != null) return
        val l = look ?: return
        val initial = ClimateOptimism.effective(lastRawSnapshot) ?: feed.lastSnapshot
        val overlay = ClimatePanelOverlay(this, l, initial, { cmd ->
            try { ClimateOptimism.send(cmd, rails) } catch (_: Throwable) {}
        }, { closeClimatePanel() })
        climateOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closeClimatePanel() {
        climateOverlay?.let { root.removeView(it) }
        climateOverlay = null
        if (look != null) scheduleIdleFade()
    }

    private fun showCustomise(initial: String = "theme") {
        if (customiseOverlay != null) return
        val l = look ?: return
        val overlay = CustomiseOverlay(
            this, l, prefs, layoutStore,
            resolveLook = { resolveLook() },
            currentModeProvider = { mode },
            carInfo = { (feed.carModelName ?: feed.carModelId ?: "Meu carro") to (feed.lastSnapshot?.paintArgb?.takeIf { it != 0 } ?: feed.summaryVehicleColor ?: 0) },
            summaryProvider = { feed.summaryObject() },
            onChanged = {
                cfg = prefs.loadLook(); barCfg = prefs.loadBar(); look = resolveLook(); refreshAll()
            },
            onClose = { closeCustomise() },
            onOpenEdit = { enterEditMode() },
            onPickPhoto = { slot -> launchPhotoPicker(slot) },
            onOpenBarEditor = { closeCustomise(); showBarEditor() },
            onOpenOverDrive = { openOverDriveApp() },
            initialSection = initial
        )
        customiseOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closeCustomise() {
        customiseOverlay?.let { root.removeView(it) }
        customiseOverlay = null
        if (look != null) scheduleIdleFade()
    }

    private fun showBarEditor() {
        if (barEditorOverlay != null) return
        val l = look ?: return
        val overlay = BarEditorOverlay(this, l, apps, prefs, { entry ->
            val (d, label) = dockResolver(entry)
            d to (label ?: entry)
        }, onChanged = {
            barCfg = prefs.loadBar(); look = resolveLook(); refreshAll()
        }, onClose = { closeBarEditor() })
        barEditorOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closeBarEditor() {
        barEditorOverlay?.let { root.removeView(it) }
        barEditorOverlay = null
        if (look != null) scheduleIdleFade()
    }

    private fun closeAllOverlays() {
        closeDrawer(); closeClimatePanel(); closeAddSheet(); closeBarEditor(); closeCustomise(); closeMapOverlay()
    }

    private fun launchPhotoPicker(slot: DriveMode?) {
        pendingPhotoMode = slot
        awaitingPhoto = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(intent, PHOTO_REQUEST)
        } catch (_: Throwable) {
            try { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), PHOTO_REQUEST) }
            catch (_: Throwable) {
                awaitingPhoto = false
                Toast.makeText(this, "Não foi possível abrir o seletor de fotos", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ── edit home ─────────────────────────────────────────────────────────────────────────────────────────────

    private fun enterEditMode() {
        closeAllOverlays()
        editMode = true
        editLayoutMode = mode
        selectedId = null
        undoStack.clear()
        editBar.visibility = View.VISIBLE
        refreshHome()
        renderTopStrip(force = true)
    }

    private fun exitEditMode() {
        editMode = false
        selectedId = null
        editBar.visibility = View.GONE
        refreshAll()
    }

    private fun updateEditBar() {
        val l = look ?: return
        if (editMode) {
            editBar.visibility = View.VISIBLE
            editBar.update(l, editLayoutMode, selectedPlacement(), undoStack.isNotEmpty())
        } else editBar.visibility = View.GONE
    }

    private fun pushUndo() {
        undoStack.addLast(layoutStore.doc)
        while (undoStack.size > 20) undoStack.removeFirst()
    }

    private fun undoLayout() {
        val prev = undoStack.removeLastOrNull() ?: return
        layoutStore.save(prev)
        selectedId = null
        refreshHome()
    }

    private fun commitActiveLayout(newLayout: Layout, pushUndo: Boolean = true) {
        if (pushUndo) pushUndo()
        val fam = currentFamily()
        val doc = layoutStore.doc
        val fd = doc.family(fam)
        val target = if (editMode) editLayoutMode else mode
        val active = fd.active.with(target, newLayout)
        layoutStore.save(doc.withFamily(fam, fd.copy(active = active, presetId = null)))
        refreshHome()
    }

    private fun movePlacement(p: Placement, target: Cells) {
        val layout = activeLayout()
        if (!layout.canPlace(target, p.id)) {
            Toast.makeText(this, "Não há espaço ali. Encolha ou mova outro cartão primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        val updated = p.copy(cells = target)
        commitActiveLayout(layout.replace(updated))
        selectedId = updated.id
        grid.selectPlacement(updated.id)
    }

    private fun resizeSelected(dw: Int, dh: Int) {
        val p = selectedPlacement() ?: return
        val layout = activeLayout()
        val maxGrowW = 12 - p.cells.col
        val maxGrowH = 6 - p.cells.row
        val nw = (p.cells.w + dw).coerceIn(1, maxGrowW)
        val nh = (p.cells.h + dh).coerceIn(1, maxGrowH)
        if (nw == p.cells.w && nh == p.cells.h) return
        val target = Cells(p.cells.col, p.cells.row, nw, nh)
        if (!layout.canPlace(target, p.id)) {
            Toast.makeText(this, "Sem espaço para esse tamanho. Diminua ou mova um vizinho primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        val kind = CardCatalog.kind(p.ref)
        val span = target.span()
        if (kind != null && !kind.allows(span)) {
            Toast.makeText(this, "Este cartão não usa esse formato (${span.cols}×${span.rows}).", Toast.LENGTH_SHORT).show()
            return
        }
        commitActiveLayout(layout.replace(p.copy(cells = target)))
        grid.selectPlacement(p.id)
    }

    private fun removeSelected() {
        val p = selectedPlacement() ?: return
        if (p.isHero || p.isPane) {
            Toast.makeText(this, "O carro e o painel principal podem ser trocados por outro layout, mas não removidos aqui.", Toast.LENGTH_SHORT).show()
            return
        }
        commitActiveLayout(activeLayout().remove(p.id))
        selectedId = null
        grid.selectPlacement(null)
        updateEditBar()
    }

    private fun changeSelectedApp() {
        val p = selectedPlacement() ?: return
        if (p.isPane) {
            choosePaneApp(p)
            return
        }
        if (!p.ref.startsWith("app:")) return
        if (apps.isEmpty()) return
        val labels = apps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Escolher app para o cartão")
            .setItems(labels) { _, which ->
                val app = apps.getOrNull(which) ?: return@setItems
                val newP = p.copy(ref = "app:${app.pkg}")
                commitActiveLayout(activeLayout().replace(newP))
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun choosePaneApp(p: Placement) {
        val labels = ArrayList<String>()
        val values = ArrayList<String?>()
        labels.add("Automático (mapa / projeção)"); values.add(null)
        labels.add("Mapa do OverDrive"); values.add(PanesContract.APP_OVERDRIVE_MAP)
        labels.add("Waze"); values.add("waze")
        labels.add("Google Maps"); values.add("com.google.android.apps.maps")
        labels.add("Android Auto"); values.add("androidauto")
        labels.add("CarPlay"); values.add("carplay")
        val seen = HashSet<String>()
        for (a in apps) {
            if (a.pkg == packageName || !seen.add(a.pkg)) continue
            labels.add("App: ${a.label}"); values.add("app:${a.pkg}")
        }
        AlertDialog.Builder(this).setTitle("Escolher app para o painel")
            .setItems(labels.toTypedArray()) { _, which ->
                val value = values.getOrNull(which)
                val newConfig = if (value == null) p.config - "app" else p.config + ("app" to value)
                commitActiveLayout(activeLayout().replace(p.copy(config = newConfig)))
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun showAddSheet() {
        if (addSheet != null) return
        val l = look ?: return
        val sheet = AddWidgetSheet(this, l, apps, customDocLabels, onAdd = { ref, span ->
            addPlacement(ref, span)
        }, onClose = { closeAddSheet() })
        addSheet = sheet
        root.addView(sheet, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closeAddSheet() {
        addSheet?.let { root.removeView(it) }
        addSheet = null
        if (look != null) scheduleIdleFade()
    }

    private fun addPlacement(ref: String, preferred: com.overdrive.glasskit.GlassSpan) {
        val layout = activeLayout()
        if ((ref == "@hero" || ref == "@scene") && layout.items.any { it.isHero }) {
            Toast.makeText(this, "Este layout já tem o carro. Remova-o ou use outro layout.", Toast.LENGTH_SHORT).show()
            return
        }
        if (ref.startsWith("@pane:") && layout.items.any { it.isPane }) {
            Toast.makeText(this, "Este layout já tem um painel de app.", Toast.LENGTH_SHORT).show()
            return
        }
        val free = layout.bestFree(preferred.cols, preferred.rows)
        if (free == null) {
            Toast.makeText(this, "Não há espaço livre. Mova ou remova um cartão primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        var max = 0
        for (p in layout.items) {
            val n = p.id.removePrefix("p").toIntOrNull() ?: 0
            if (n > max) max = n
        }
        val id = "p" + (max + 1)
        val placement = Placement(id, ref, free)
        commitActiveLayout(layout.with(placement))
        selectedId = id
        grid.selectPlacement(id)
        updateEditBar()
    }

    private fun showCardOptions(initial: Placement) {
        val l = look ?: return
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        var current = activeLayout().find(initial.id) ?: initial
        fun mutate(style: CardStyle) {
            val newP = current.withStyle(style)
            val layout = activeLayout()
            if (layout.find(newP.id) != null) {
                commitActiveLayout(layout.replace(newP), pushUndo = true)
                current = activeLayout().find(newP.id) ?: newP
                selectedId = current.id
                grid.selectPlacement(current.id)
            }
            fillOptions(panel, current) { mutate(it) }
        }
        fillOptions(panel, current) { mutate(it) }
        AlertDialog.Builder(this).setTitle("Opções do cartão · ${EditBar.widgetName(current.ref)}")
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("Fechar", null).show()
    }

    private fun fillOptions(panel: LinearLayout, p: Placement, onChange: (CardStyle) -> Unit) {
        val l = look ?: return
        panel.removeAllViews()
        val kind = CardCatalog.kind(p.ref)
        val styles = kind?.styles ?: emptySet()
        val style = p.style()
        if (styles.isEmpty()) {
            panel.addView(contextTextView("Este cartão não tem opções de estilo, mas pode ser movido e redimensionado pela barra de edição.", 12f, l.textMuted))
        }
        if (CardStyle.Option.GLASS in styles) {
            panel.addView(SwitchRow(this, "Vidro atrás", "Desligado deixa o cartão direto no papel de parede, com um halo suave", style.glass, l) { on ->
                onChange(style.copy(glass = on))
            })
        }
        if (CardStyle.Option.WEIGHT in styles) {
            panel.addView(contextTextView("Peso do relógio", 12.5f, l.text).apply { setPadding(0, dp(8), 0, dp(4)) })
            val weights = listOf(CardStyle.Weight.LIGHT to "Leve", CardStyle.Weight.REGULAR to "Normal", CardStyle.Weight.BOLD to "Negrito")
            panel.addView(SegmentedControl(this, weights.map { it.second }, weights.indexOfFirst { it.first == style.weight }.coerceAtLeast(0), l) { i ->
                onChange(style.copy(weight = weights[i].first))
            })
        }
        if (CardStyle.Option.ALIGN in styles) {
            panel.addView(contextTextView("Alinhamento", 12.5f, l.text).apply { setPadding(0, dp(8), 0, dp(4)) })
            val aligns = listOf(CardStyle.Align.LEFT to "Esquerda", CardStyle.Align.CENTRE to "Centro", CardStyle.Align.RIGHT to "Direita")
            panel.addView(SegmentedControl(this, aligns.map { it.second }, aligns.indexOfFirst { it.first == style.align }.coerceAtLeast(0), l) { i ->
                onChange(style.copy(align = aligns[i].first))
            })
        }
        if (CardStyle.Option.DATE in styles) {
            panel.addView(SwitchRow(this, "Data", "Mostrar a data abaixo das horas", style.date, l) { on ->
                onChange(style.copy(date = on))
            })
        }
        if (CardStyle.Option.AM_PM in styles) {
            panel.addView(SwitchRow(this, "AM/PM", "Com o relógio de 12 horas", style.amPm, l) { on ->
                onChange(style.copy(amPm = on))
            })
        }
        if (CardStyle.Option.COLOUR in styles) {
            panel.addView(contextTextView("Cor das horas", 12.5f, l.text).apply { setPadding(0, dp(8), 0, dp(4)) })
            val colours = listOf(false to "Tinta", true to "Destaque")
            panel.addView(SegmentedControl(this, colours.map { it.second }, if (style.accent) 1 else 0, l) { i ->
                onChange(style.copy(accent = colours[i].first))
            })
        }
        panel.addView(contextTextView("Dica: use os botões − / + e Alt − / Alt + na barra de edição para redimensionar; arraste o cartão para mover.", 11f, l.textMuted).apply {
            setPadding(0, dp(10), 0, 0)
        })
    }

    // ── card actions ──────────────────────────────────────────────────────────────────────────────────────────

    private fun handleCardAction(action: CardAction, done: (CardOutcome) -> Unit) {
        val type = action.type
        when (type) {
            CardAction.OPEN_CORE -> {
                val ok = launchOverDrivePage(action.text)
                done(if (ok) CardOutcome.CONFIRMED else CardOutcome.UNSUPPORTED)
            }
            CardAction.MEDIA_OPEN -> {
                val pkg = action.text
                val ok = if (!pkg.isNullOrBlank()) launchPackage(pkg)
                else {
                    val p = InstalledApps.defaultPackageFor(this, "music")
                    p != null && launchPackage(p)
                }
                done(if (ok) CardOutcome.CONFIRMED else CardOutcome.UNSUPPORTED)
            }
            CardAction.MEDIA_PLAY_PAUSE -> done(if (MediaNowService.press(this, "toggle")) CardOutcome.CONFIRMED else CardOutcome.REVERTED)
            CardAction.MEDIA_NEXT -> done(if (MediaNowService.press(this, "next")) CardOutcome.CONFIRMED else CardOutcome.REVERTED)
            CardAction.MEDIA_PREV -> done(if (MediaNowService.press(this, "prev")) CardOutcome.CONFIRMED else CardOutcome.REVERTED)
            CardAction.DIAL -> {
                val num = action.text ?: return done(CardOutcome.UNSUPPORTED)
                val ok = try {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(num)}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: Throwable) { false }
                done(if (ok) CardOutcome.CONFIRMED else CardOutcome.UNSUPPORTED)
            }
            CardAction.OPEN_PHONE -> {
                val pkg = InstalledApps.defaultPackageFor(this, "phone")
                done(if (pkg != null && launchPackage(pkg)) CardOutcome.CONFIRMED else CardOutcome.UNSUPPORTED)
            }
            CardAction.NAVIGATE -> {
                val q = action.text
                val ok = if (q.isNullOrBlank()) false else try {
                    val uri = Uri.parse("geo:0,0?q=${Uri.encode(q)}")
                    val pkg = InstalledApps.defaultPackageFor(this, "maps")
                    val intent = if (pkg != null) Intent(Intent.ACTION_VIEW, uri).setPackage(pkg) else Intent(Intent.ACTION_VIEW, uri)
                    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: Throwable) { false }
                done(if (ok) CardOutcome.CONFIRMED else CardOutcome.UNSUPPORTED)
            }
            CardAction.OPEN_NAV -> {
                val pkg = InstalledApps.defaultPackageFor(this, "maps")
                done(if (pkg != null && launchPackage(pkg)) CardOutcome.CONFIRMED else CardOutcome.UNSUPPORTED)
            }
            CardAction.LAUNCH -> {
                val pkg = action.text
                done(if (!pkg.isNullOrBlank() && launchPackage(pkg)) CardOutcome.CONFIRMED else CardOutcome.UNSUPPORTED)
            }
            CardAction.GRANT -> {
                requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.CALL_PHONE), PHONE_PERMISSION_REQUEST)
                done(CardOutcome.CONFIRMED)
            }
            CardAction.TYRE_UNIT -> {
                val next = when (cfg.tyreUnit) { "bar" -> "psi"; "psi" -> "kpa"; else -> "bar" }
                cfg = cfg.copy(tyreUnit = next)
                prefs.saveLook(cfg)
                look = resolveLook()
                refreshAll()
                done(CardOutcome.CONFIRMED)
            }
            CardAction.EDIT_SHORTCUT -> {
                editShortcutSlot(action.arg)
                done(CardOutcome.CONFIRMED)
            }
            CardAction.RUN_SHORTCUT -> {
                val id = action.text
                if (id.isNullOrBlank()) return done(CardOutcome.UNSUPPORTED)
                httpAction("POST", "/api/automations/test/${urlEnc(id)}", "{}") { code -> done(code) }
            }
            CardAction.APPLY_SEAT -> {
                val id = action.text
                if (id.isNullOrBlank()) return done(CardOutcome.UNSUPPORTED)
                httpAction("POST", "/api/positions/apply?id=${urlEnc(id)}", "{}") { code -> done(code) }
            }
            CardAction.CHARGE_TARGET -> {
                val pct = action.arg
                if (pct !in 50..100) return done(CardOutcome.UNSUPPORTED)
                httpAction("POST", "/api/vehicle/charge-cap", "{\"percent\":$pct}") { code -> done(code) }
            }
            CardAction.BATTERY_WARM -> done(CardOutcome.UNSUPPORTED)
            CardAction.SENTRY -> {
                val enable = action.arg == 1
                httpAction("POST", if (enable) "/api/surveillance/enable" else "/api/surveillance/disable", "{}") { code -> done(code) }
            }
            CardAction.LOCK -> sendCommand(VehicleCommand(VehicleCommand.LOCK), done)
            CardAction.UNLOCK -> sendCommand(VehicleCommand(VehicleCommand.UNLOCK), done)
            CardAction.TRUNK_OPEN -> sendCommand(VehicleCommand(VehicleCommand.TRUNK_OPEN), done)
            CardAction.TRUNK_CLOSE -> sendCommand(VehicleCommand(VehicleCommand.TRUNK_CLOSE), done)
            CardAction.WINDOWS_CLOSE -> sendCommand(VehicleCommand(VehicleCommand.WINDOWS_CLOSE), done)
            CardAction.WINDOWS_VENT -> sendCommand(VehicleCommand(VehicleCommand.WINDOWS_VENT), done)
            CardAction.FIND_CAR -> sendCommand(VehicleCommand(VehicleCommand.FIND_CAR), done)
            CardAction.FLASH_LIGHTS -> sendCommand(VehicleCommand(VehicleCommand.FLASH_LIGHTS), done)
            CardAction.CLIMATE_POWER -> sendCommand(if (action.arg == 1) VehicleCommand.climateOn(Float.NaN) else VehicleCommand(VehicleCommand.CLIMATE_OFF), done)
            CardAction.FAN_STEP -> sendCommand(VehicleCommand(VehicleCommand.CLIMATE_STEP_FAN).also { it.intArg = action.arg }, done)
            CardAction.FAN_SET -> sendCommand(VehicleCommand(VehicleCommand.CLIMATE_SET_FAN).also { it.intArg = action.arg }, done)
            CardAction.TEMP_STEP -> sendCommand(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = action.arg; it.floatArg = action.value }, done)
            CardAction.SEAT_HEAT -> sendCommand(VehicleCommand.seat(VehicleCommand.SEAT_SET_HEAT, action.arg, action.arg2), done)
            CardAction.SEAT_VENT -> sendCommand(VehicleCommand.seat(VehicleCommand.SEAT_SET_VENT, action.arg, action.arg2), done)
            CardAction.STEERING_HEAT -> sendCommand(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_STEERING_HEAT, action.arg == 1), done)
            CardAction.DEFROST -> sendCommand(VehicleCommand(VehicleCommand.CLIMATE_SET_DEFROST).also { it.intArg = action.arg; it.intArg2 = action.arg2 }, done)
            CardAction.RECIRC -> sendCommand(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_RECIRC, action.arg == 1), done)
            CardAction.AUTO -> sendCommand(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_AUTO, action.arg == 1), done)
            else -> done(CardOutcome.UNSUPPORTED)
        }
    }

    private fun sendCommand(cmd: VehicleCommand, done: (CardOutcome) -> Unit) {
        try {
            ClimateOptimism.send(cmd, rails, object : RailsClient.CommandCallback {
                override fun onCommandResult(result: CommandResult) {
                    val outcome = when (result.phase) {
                        CommandResult.PHASE_REQUESTED -> CardOutcome.REQUESTED
                        CommandResult.PHASE_CONFIRMED -> CardOutcome.CONFIRMED
                        else -> when (result.reasonCode) {
                            CommandResult.REASON_UNSUPPORTED -> CardOutcome.UNSUPPORTED
                            CommandResult.REASON_NOT_CONNECTED, CommandResult.REASON_LOST -> CardOutcome.UNAVAILABLE
                            else -> CardOutcome.REVERTED
                        }
                    }
                    done(outcome)
                }
            })
        } catch (_: Throwable) {
            done(CardOutcome.UNAVAILABLE)
        }
    }

    private fun httpAction(method: String, path: String, body: String, done: (CardOutcome) -> Unit) {
        io.execute {
            val res = httpRequest(method, path, body)
            val rejected = try {
                val o = JSONObject(res.body)
                (o.has("success") && !o.optBoolean("success", true)) || o.optBoolean("needsModelAck", false) ||
                    o.has("error") || o.has("skipped")
            } catch (_: Throwable) { false }
            runOnUiThread {
                done(when {
                    res.code == 404 && !rejected -> CardOutcome.UNSUPPORTED
                    res.code in 200..299 && !rejected -> CardOutcome.CONFIRMED
                    else -> CardOutcome.REVERTED
                })
            }
        }
    }

    private fun urlEnc(s: String): String = try { URLEncoder.encode(s, "UTF-8") } catch (_: Throwable) { s }

    // ── polling ───────────────────────────────────────────────────────────────────────────────────────────────

    private fun startPolling() {
        stopPolling()
        summaryFailures = 0
        val pool = Executors.newScheduledThreadPool(4) { r -> Thread(r, "OceanLauncherNet").apply { isDaemon = true } }
        scheduler = pool
        pool.scheduleWithFixedDelay({ pollSummary() }, 0, 2, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ pollWeather() }, 1, 45, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ pollCustomDocs() }, 1, 30, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ pollCustomValues() }, 2, 5, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ pollProjection() }, 0, 5, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ pollMedia() }, 1, 3, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ MediaNowService.requestRefresh(this) }, 5, 15, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ pollVehicleExtras() }, 0, 1, TimeUnit.SECONDS)
        pool.scheduleWithFixedDelay({ pollSharedContent() }, 2, 12, TimeUnit.SECONDS)
        phoneRefreshFuture = pool.scheduleWithFixedDelay({ refreshPhone() }, 20, 20, TimeUnit.SECONDS)
        startLivePolling()
    }

    private fun stopPolling() {
        stopLivePolling()
        phoneRefreshFuture?.cancel(false); phoneRefreshFuture = null
        scheduler?.shutdownNow()
        scheduler = null
    }

    private fun startLivePolling() {
        val pool = scheduler ?: return
        if (mode != DriveMode.DRIVE) {
            stopLivePolling()
            return
        }
        if (liveFuture != null && !liveFuture!!.isCancelled) return
        liveFuture = pool.scheduleWithFixedDelay({
            val res = httpRequest("GET", "/api/widgets/live?dyn=1&drive=1")
            if (res.code !in 200..299) return@scheduleWithFixedDelay
            try {
                val o = JSONObject(res.body)
                val bs = o.optJSONObject("blindSpot")
                val sample = LauncherFeed.LiveSample(
                    kmh = o.optDouble("speedKmh", Double.NaN).toFloat(),
                    kw = o.optDouble("packKw", Double.NaN).toFloat(),
                    accel = o.optDouble("accelPct", Double.NaN).toFloat(),
                    brake = o.optDouble("brakePct", Double.NaN).toFloat(),
                    frontRpm = o.optDouble("frontRpm", Double.NaN).toFloat(),
                    rearRpm = o.optDouble("rearRpm", Double.NaN).toFloat(),
                    bsLeft = bs?.optInt("left", 0) ?: 0,
                    bsRight = bs?.optInt("right", 0) ?: 0,
                    bsAny = bs?.optInt("any", 0) ?: 0,
                    driveKw = o.optDouble("driveKw", Double.NaN).toFloat()
                )
                val at = SystemClock.uptimeMillis()
                runOnUiThread { if (!isFinishing && !isDestroyed) feed.applyLive(at, sample) }
            } catch (_: Throwable) {}
        }, 0, 250, TimeUnit.MILLISECONDS)
    }

    private fun stopLivePolling() {
        liveFuture?.cancel(false)
        liveFuture = null
    }

    private data class HttpResult(val code: Int, val body: String)

    private fun httpRequest(method: String, path: String, body: String = ""): HttpResult {
        val conn = try {
            (URL("http://127.0.0.1:8080$path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 2200
                requestMethod = method
            }
        } catch (_: Throwable) {
            return HttpResult(-1, "")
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
            HttpResult(code, text)
        } catch (_: Throwable) {
            HttpResult(-1, "")
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun pollSummary() {
        val known = summaryV
        val path = "/api/launcher/v1/summary?v=$known"
        val res = httpRequest("GET", path)
        if (res.code !in 200..299) {
            summaryFailures++
            if (summaryFailures >= 3) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        feed.markOffline()
                        updateBar()
                        renderTopStrip()
                    }
                }
            }
            return
        }
        summaryFailures = 0
        val o = try { JSONObject(res.body) } catch (_: Throwable) { return }
        val unchanged = o.optBoolean("unchanged", false)
        if (o.has("v")) summaryV = o.optString("v", summaryV)
        if (unchanged) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) feed.applySummaryUnchanged()
            }
            return
        }
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                feed.applySummary(o)
                updateBar()
                renderTopStrip()
            }
        }
    }

    private fun pollWeather() {
        val res = httpRequest("GET", "/api/launcher/weather")
        if (res.code !in 200..299) return
        val o = try { JSONObject(res.body) } catch (_: Throwable) { return }
        runOnUiThread { if (!isFinishing && !isDestroyed) feed.applyWeather(o) }
    }

    private fun pollCustomDocs() {
        val res = httpRequest("GET", "/api/widgets/custom")
        if (res.code !in 200..299) return
        val text = res.body
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val docs = try { GlassDocRegistry.parseCustomRoute(text) } catch (_: Throwable) { emptyMap() }
            if (docs.isEmpty() && customDocLabels.isEmpty()) return@runOnUiThread
            val labels = HashMap<String, String>()
            for ((id, d) in docs) labels[id] = d.name.takeIf { it.isNotBlank() } ?: id
            val changed = labels != customDocLabels || docs.keys != customDocsRegistry.ids()
            customDocLabels = labels
            customDocsRegistry.set(docs)
            if (changed) {
                grid.forceRebuild()
                refreshHome()
            }
        }
    }

    private fun pollCustomValues() {
        val res = httpRequest("GET", "/api/widgets/values")
        if (res.code !in 200..299) return
        val o = try { JSONObject(res.body) } catch (_: Throwable) { return }
        val values = o.optJSONObject("values") ?: return
        val map = HashMap<String, Any?>()
        val keys = values.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = if (values.isNull(k)) null else values.opt(k)
            map[k] = if (v is Number) v.toDouble() else v
        }
        runOnUiThread { if (!isFinishing && !isDestroyed) feed.applyValues(map) }
    }

    private fun pollProjection() {
        val next = queryProjectionMode()
        if (next == projectionMode) return
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (next != projectionMode) {
                projectionMode = next
                syncPanes()
            }
        }
    }

    private fun pollMedia() {
        val res = httpRequest("GET", "/api/launcher/media")
        if (res.code !in 200..299) {
            MediaNowService.applyCore(null)
            return
        }
        val snap = try {
            val o = JSONObject(res.body)
            val m = o.optJSONObject("media")
            if (m == null || !o.optBoolean("active", false)) null
            else {
                fun str(k: String): String? =
                    if (m.isNull(k)) null else m.optString(k, "").trim().takeIf { it.isNotEmpty() }
                val artB64 = str("artBase64") ?: ""
                val art: Bitmap? = if (artB64.isEmpty()) {
                    lastCoreArtB64 = ""
                    lastCoreArt = null
                    null
                } else if (artB64 == lastCoreArtB64) {
                    lastCoreArt
                } else {
                    val bmp = try {
                        val bytes = Base64.decode(artB64, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    } catch (_: Throwable) { null }
                    lastCoreArtB64 = artB64
                    lastCoreArt = bmp
                    bmp
                }
                MediaNowService.MediaSnapshot(
                    title = str("title"),
                    artist = str("artist"),
                    art = art,
                    playing = m.optBoolean("playing", false),
                    canNext = m.optBoolean("canNext", true),
                    canPrev = m.optBoolean("canPrev", true),
                    album = str("album"),
                    durationMs = m.optLong("durationMs", -1L),
                    positionMs = m.optLong("positionMs", -1L),
                    positionAtMs = m.optLong("positionAtMs", SystemClock.uptimeMillis()),
                    speed = m.optDouble("speed", 1.0).toFloat().takeIf { it > 0f } ?: 1f,
                    pkg = str("package"),
                    mediaId = str("mediaId"),
                    appName = str("appName"),
                    isBluetooth = m.optBoolean("isBluetooth", false),
                    viaCore = true,
                    fromSession = true
                )
            }
        } catch (_: Throwable) { null }
        MediaNowService.applyCore(snap)
    }

    private fun pollSharedContent() {
        sharedPollCount++
        val positionsRes = httpRequest("GET", "/api/positions")
        var seatsState: GlassSeatsView.State? = null
        if (positionsRes.code in 200..299) {
            try {
                val o = JSONObject(positionsRes.body)
                if (!(o.has("success") && !o.optBoolean("success", true))) {
                    val arr = o.optJSONArray("positions")
                    if (arr != null) {
                        val entries = ArrayList<GlassSeatsView.Entry>()
                        for (i in 0 until arr.length()) {
                            val p = arr.optJSONObject(i) ?: continue
                            val id = p.optString("id").takeIf { it.isNotEmpty() && !p.isNull("id") } ?: continue
                            val name = p.optString("name").trim().ifEmpty { "Posição ${entries.size + 1}" }
                            entries.add(GlassSeatsView.Entry(id, name))
                        }
                        val off = o.has("acc") && !o.optBoolean("acc", true)
                        val guarded = o.optBoolean("positioningBlocked", false)
                        val reason = when {
                            off -> "O carro está desligado"
                            guarded -> o.optString("movementBlockReason").takeIf { it.isNotBlank() } ?: "Movimento bloqueado"
                            else -> null
                        }
                        seatsState = GlassSeatsView.State(entries, off || guarded, reason, null, null, null)
                    }
                }
            } catch (_: Throwable) {}
        }
        val autoRes = httpRequest("GET", "/api/widgets/automations")
        var autos: Map<String, AutomationRow>? = null
        if (autoRes.code in 200..299) {
            try {
                val o = JSONObject(autoRes.body)
                if (!(o.has("success") && !o.optBoolean("success", true))) {
                    val arr = o.optJSONArray("automations")
                    if (arr != null) {
                        val map = LinkedHashMap<String, AutomationRow>()
                        for (i in 0 until arr.length()) {
                            val a = arr.optJSONObject(i) ?: continue
                            val id = a.optString("id").takeIf { it.isNotEmpty() } ?: continue
                            map[id] = AutomationRow(id, a.optString("name", id), a.optString("glyph", "bolt"), a.optString("mode", "automatic"))
                        }
                        autos = map
                    }
                }
            } catch (_: Throwable) {}
        }
        var slotsRaw: List<JSONObject?>? = null
        if (sharedPollCount == 1 || sharedPollCount % 3 == 0) {
            val cfgRes = httpRequest("GET", "/api/settings/unified")
            if (cfgRes.code in 200..299) {
                try {
                    val o = JSONObject(cfgRes.body)
                    val gw = o.optJSONObject("config")?.optJSONObject("glassWidgets")
                    if (gw != null && gw.has("shortcuts")) {
                        val arr = gw.optJSONArray("shortcuts")
                        slotsRaw = List(3) { i ->
                            val s = if (arr != null && i < arr.length() && !arr.isNull(i)) arr.optJSONObject(i) else null
                            if (s == null) null
                            else JSONObject().put("id", s.optString("id"))
                                .put("name", s.optString("name"))
                                .put("glyph", s.optString("glyph", "bolt"))
                        }
                    }
                } catch (_: Throwable) {}
            }
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            var slotsChanged = false
            autos?.let { automations = it; automationsLoaded = true; slotsChanged = true }
            slotsRaw?.let { shortcutSlotsRaw = it; slotsChanged = true }
            if (slotsChanged) publishShortcutSlots()
            seatsState?.let { feed.applySeats(it) }
        }
    }

    private fun publishShortcutSlots() {
        val slots = List(3) { i ->
            val sc = shortcutSlotsRaw.getOrNull(i)
            val id = sc?.optString("id")?.takeIf { it.isNotEmpty() }
            if (sc == null || id == null) {
                GlassShortcutsView.Slot(null, "", "plus")
            } else {
                val a = automations[id]
                when {
                    a != null -> GlassShortcutsView.Slot(id, a.name, a.glyph, off = a.mode == "disabled")
                    automationsLoaded -> GlassShortcutsView.Slot(id, sc.optString("name"), sc.optString("glyph", "bolt"), missing = true)
                    else -> GlassShortcutsView.Slot(id, sc.optString("name"), sc.optString("glyph", "bolt"))
                }
            }
        }
        feed.applyShortcuts(slots)
    }

    private fun editShortcutSlot(slot: Int) {
        val rows = automations.values.sortedBy { it.name.lowercase(Locale.getDefault()) }
        if (rows.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Escolher automação")
                .setMessage("Nenhuma automação ainda. Crie uma no OverDrive.")
                .setPositiveButton("Abrir OverDrive") { _, _ -> launchOverDrivePage("automations") }
                .setNegativeButton("Cancelar", null).show()
            return
        }
        val labels = rows.map { it.name }.plus(listOf("Remover atalho", "Gerenciar automações no OverDrive")).toTypedArray()
        AlertDialog.Builder(this).setTitle("Atalho ${slot + 1}")
            .setItems(labels) { _, which ->
                when {
                    which < rows.size -> writeShortcutSlot(slot, rows[which])
                    which == rows.size -> writeShortcutSlot(slot, null)
                    else -> launchOverDrivePage("automations")
                }
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun writeShortcutSlot(slot: Int, auto: AutomationRow?) {
        if (slot !in 0..2) return
        val next = shortcutSlotsRaw.toMutableList()
        while (next.size < 3) next.add(null)
        next[slot] = auto?.let { JSONObject().put("id", it.id).put("name", it.name).put("glyph", it.glyph) }
        val arr = JSONArray()
        for (x in next) arr.put(x ?: JSONObject.NULL)
        val body = JSONObject().put("section", "glassWidgets")
            .put("data", JSONObject().put("shortcuts", arr)).toString()
        io.execute {
            val res = httpRequest("POST", "/api/settings/unified", body)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (res.code in 200..299) {
                    shortcutSlotsRaw = next
                    publishShortcutSlots()
                } else {
                    Toast.makeText(this, "Não foi possível salvar o atalho", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun pollVehicleExtras() {
        val res = httpRequest("GET", "/api/launcher/vehicle")
        if (res.code !in 200..299) return
        val o = try { JSONObject(res.body) } catch (_: Throwable) { return }
        var steer = steerNorm
        if (o.has("steeringDeg")) steer = (o.optDouble("steeringDeg", 0.0) / 540.0).toFloat().coerceIn(-1f, 1f)
        if (o.has("lat")) gpsLat = o.optDouble("lat", Double.NaN)
        if (o.has("lng")) gpsLng = o.optDouble("lng", Double.NaN)
        val label = if (!gpsLat.isNaN() && !gpsLng.isNaN()) resolveLocationLabel(gpsLat, gpsLng) else null
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            steerNorm = steer
            for ((_, v) in grid.childViews()) if (v is CarHeroView) v.setSteering(steer)
            if (label != null && label != locationLabel) {
                locationLabel = label
                renderTopStrip()
            }
        }
    }

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() }?.trim()

    /** Current neighbourhood and city, e.g. "Ipanema, Rio de Janeiro" or "Ceilândia, Brasília". */
    private fun resolveLocationLabel(lat: Double, lng: Double): String {
        if (lat.isNaN() || lng.isNaN()) return "--"
        val movedFar = gpsPlaceLat.isNaN() || gpsPlaceLng.isNaN() ||
            abs(lat - gpsPlaceLat) > 0.01 || abs(lng - gpsPlaceLng) > 0.01
        if (!movedFar) return gpsPlaceLabel ?: "--"
        var label: String? = null
        try {
            val geocoder = android.location.Geocoder(this, Locale.getDefault())
            @Suppress("DEPRECATION")
            val addrs: MutableList<android.location.Address>? = geocoder.getFromLocation(lat, lng, 1)
            val a = addrs?.firstOrNull()
            val city = firstNonBlank(a?.locality, a?.subAdminArea, a?.adminArea)
            val hood = firstNonBlank(
                a?.subLocality,
                a?.subAdminArea?.takeIf { !it.equals(city, ignoreCase = true) && !it.equals(a?.adminArea, ignoreCase = true) }
            )
            label = when {
                hood != null && city != null && !hood.equals(city, ignoreCase = true) -> "$hood, $city"
                hood != null -> hood
                city != null -> city
                else -> null
            }
        } catch (_: Throwable) { }
        gpsPlaceLabel = label
        gpsPlaceLat = lat; gpsPlaceLng = lng
        return label ?: "--"
    }

    // ── background feeds ─────────────────────────────────────────────────────────────────────────────────────

    private fun refreshApps() {
        io.execute {
            val list = InstalledApps.query(applicationContext)
            val cardApps = InstalledApps.cardApps(applicationContext, list)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                apps = list
                appsLoaded = true
                feed.applyApps(cardApps)
                bar.invalidateContent()
                updateBar()
                syncPanes()
                if (drawerOverlay != null) { closeDrawer(); openDrawer() }
            }
        }
    }

    private fun refreshPhone() {
        io.execute {
            val data = PhoneFeed.read(applicationContext)
            runOnUiThread { if (!isFinishing && !isDestroyed) { feed.applyPhone(data); updateBar() } }
        }
    }

    // ── navigation / actions ──────────────────────────────────────────────────────────────────────────────────

    private fun goHome() {
        try {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (_: Throwable) {}
    }

    private fun openOverDriveApp() {
        if (!launchOverDrivePage(null)) Toast.makeText(this, "OverDrive não encontrado", Toast.LENGTH_SHORT).show()
    }

    /** Opens OverDrive's main activity on [page] via its stable navigate_to extra; null opens the home page. */
    private fun launchOverDrivePage(page: String?): Boolean {
        if (!isPackageInstalled("com.overdrive.app")) return false
        val target = when (page) {
            "climate" -> "vehicle"
            "battery" -> "dashboard"
            else -> page
        }
        val direct = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName("com.overdrive.app", "com.overdrive.app.ui.MainActivity")
            if (!target.isNullOrBlank()) putExtra("navigate_to", target)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        return try {
            LauncherLaunch.startIntent(this, direct)
        } catch (_: Throwable) {
            if (target.isNullOrBlank()) launchPackage("com.overdrive.app") else false
        }
    }

    private fun openCarSettings() {
        val candidates = listOf(
            "com.byd.carsettings", "com.byd.car.settings", "com.byd.settings", "com.byd.systemsettings",
            "com.byd.autosettings", "com.byd.vehiclesettings", "com.byd.vehicle.settings"
        )
        for (pkg in candidates) if (launchPackage(pkg)) return
        try {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val hit = pm.queryIntentActivities(intent, 0).firstOrNull { ri ->
                val pkg = ri.activityInfo.packageName.lowercase(Locale.ROOT)
                val label = ri.loadLabel(pm).toString().lowercase(Locale.getDefault())
                pkg.startsWith("com.by") && (pkg.contains("setting") || label.contains("config") ||
                    label.contains("setting") || label.contains("veículo") || label.contains("veiculo") || label.contains("vehicle"))
            }
            if (hit != null) { launchComponent(ComponentName(hit.activityInfo.packageName, hit.activityInfo.name)); return }
        } catch (_: Throwable) {}
        if (!launchPackage("com.overdrive.app")) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
        }
    }

    private fun launchPackage(pkg: String): Boolean {
        if (pkg.isBlank() || !isPackageInstalled(pkg)) return false
        // Prefer core's bar start path (same one the system bar dock uses): shell start on display 0,
        // foreground user, projection tasks pulled back from the cluster and shell am fallback.
        if ((application as OceanLauncherApp).systemBar.launchPackageViaBar(pkg)) return true
        if (LauncherLaunch.startPackage(this, pkg)) return true
        return LauncherLaunch.coreLaunch(applicationContext, pkg)
    }

    private fun launchComponent(target: ComponentName) {
        if (!isPackageInstalled(target.packageName)) return
        if ((application as OceanLauncherApp).systemBar.launchPackageViaBar(target.packageName)) return
        if (LauncherLaunch.startComponent(this, target)) return
        if (LauncherLaunch.coreLaunch(applicationContext, target.packageName)) return
        Toast.makeText(this, "Não foi possível abrir: ${target.packageName}", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val PHOTO_REQUEST = 5001
        private const val PHONE_PERMISSION_REQUEST = 5002
    }
}

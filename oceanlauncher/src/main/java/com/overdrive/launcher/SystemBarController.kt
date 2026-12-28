package com.overdrive.launcher

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.ViewConfiguration
import android.widget.Toast
import com.overdrive.rails.ProjectionApps
import com.overdrive.rails.RailsClient
import com.overdrive.rails.VehicleCommand
import com.overdrive.rails.VehicleSnapshot
import com.overdrive.rails.bar.BarApps
import com.overdrive.rails.bar.BarContract
import com.overdrive.rails.bar.BarSpec
import com.overdrive.rails.bar.BarState
import com.overdrive.rails.bar.HomeStatus
import com.overdrive.rails.bar.IBarCallback
import com.overdrive.rails.bar.IRailsBar
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Renders and drives the OverDrive system bar (rails extension "bar"): draws the bar into the
 * surfaces core hands us at the bottom of display 0, handles touches and keys, applies climate
 * and navigation keys, and keeps the home's own bar hidden while the system bar is up.
 */
class SystemBarController(
    private val app: OceanLauncherApp,
    private val rails: RailsClient
) {
    private val context: Context = app.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val prefs = LauncherPrefs(context)

    private var lookCfg: LookConfig = prefs.loadLook()
    private var barCfg: BarConfig = prefs.loadBar()

    // Faixa superior global efetiva: so vai ao daemon (spec.topBar) se a faixa da Home
    // (topBar) e a preferencia propria da faixa global (topGlobal, default ligada)
    // estiverem ligadas. A protecao do daemon impede o attach de derrubar a barra inferior.
    private val topGlobalOn: Boolean get() = barCfg.topBar && barCfg.topGlobal
    private var rawSnapshot: VehicleSnapshot? = null
    private var snapshot: VehicleSnapshot? = null
    private var summary: JSONObject? = null
    private var calibratedRangeKm: Int? = null
    private var topRadios: TopRadios = TopBarActions.readRadios(context)
    private var rightHandDrive = true
    private var apps: List<AppEntry> = emptyList()
    private var appsVersion = 0
    private var appsLoading = false
    private val iconCache = HashMap<String, Pair<Drawable, String>>()
    private var barApps: BarApps? = null
    private var look: ResolvedLook = resolveLook()
    private var lookKey = ""
    private var lookVersion = 0
    private var lastBarSig = ""
    private var lastSheetSig = ""
    private var lastTopSig = ""
    private var homeStatus: HomeStatus = HomeStatus.NONE

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "OceanBarIo").apply { isDaemon = true } }
    private val poll = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "OceanBarPoll").apply { isDaemon = true } }

    private val barSlot = SurfaceSlot(BarContract.SURFACE_BAR)
    private val sheetSlot = SurfaceSlot(BarContract.SURFACE_SHEET)
    private val topSlot = SurfaceSlot(BarContract.SURFACE_TOP)

    private var bar: IRailsBar? = null
    private var boundBinder: IBinder? = null
    private var activeCallback: IBarCallback.Stub? = null
    private var attached = false
    private var activeSpec: BarSpec? = null
    private var attachSeq = 0
    private var barState: BarState? = null
    private var sheetOpen = false
    private var hideAckSent = false
    private var leaseHeld = false
    private var listener: ((Boolean) -> Unit)? = null

    var overlayBarUp: Boolean = false
        private set
    var topBandShows: Boolean = false
        private set
    var onTopBandChanged: ((Boolean) -> Unit)? = null

    private val barHits = ArrayList<BarHit>()
    private val sheetHits = ArrayList<BarHit>()
    private val topHits = ArrayList<BarHit>()
    private var pressedBarKey: String? = null
    private var pressedSheetKey: String? = null
    private var pressedTopKey: String? = null
    private var pressedBarHit: BarHit? = null
    private var pressedSheetHit: BarHit? = null
    private var pressedTopHit: BarHit? = null
    private var downX = 0f
    private var downY = 0f
    private var topDownX = 0f
    private var topDownY = 0f
    private var topPullSent = false
    private var longFired = false
    private var longTarget: (() -> Unit)? = null
    private var edgeDown = false
    private var edgeStartY = 0f
    // Two-stage reveal: a gesture that started on the revealed bottom bar and swiped up far enough
    // asks for the original bar on its way up; one that started on the top band already sent its
    // stage (reveal or original), so the same finger never fires both stages.
    private var barGestureDown = false
    private var barStage2Pending = false
    private var topStageSent = false

    private val longPressRunnable = Runnable {
        val target = longTarget
        if (target != null) {
            longFired = true
            longTarget = null
            target.invoke()
            pressedBarKey = null
            pressedSheetKey = null
            renderBar()
        }
    }

    private val revealHideRunnable = Runnable {
        if (sheetOpen) return@Runnable
        if (barState?.autoHidden != true) return@Runnable
        val b = bar ?: return@Runnable
        val cb = activeCallback ?: return@Runnable
        hideAckSent = true
        try { b.setRevealed(cb, false) } catch (_: Throwable) {}
    }

    private val reloadAppsRunnable = Runnable { loadApps(force = true) }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            main.removeCallbacks(reloadAppsRunnable)
            main.postDelayed(reloadAppsRunnable, 700L)
        }
    }

    private val snapshotListener = RailsClient.SnapshotListener { snap, _ ->
        val copy = snap.copy()
        runOnMain { queueSnapshot(copy) }
    }

    private var pendingSnapshot: VehicleSnapshot? = null
    private var snapshotFlushScheduled = false
    private val snapshotFlush = Runnable {
        snapshotFlushScheduled = false
        val pending = pendingSnapshot ?: return@Runnable
        pendingSnapshot = null
        handleSnapshot(pending)
    }

    private fun queueSnapshot(s: VehicleSnapshot) {
        // Coalesce rails deltas at the rate the bar actually changes; the raw feed can tick at 20 Hz.
        pendingSnapshot = s
        if (snapshotFlushScheduled) return
        snapshotFlushScheduled = true
        main.postDelayed(snapshotFlush, 90L)
    }

    private val extensionListener = RailsClient.ExtensionListener { _, binder ->
        runOnMain { handleExtension(binder) }
    }

    private val homeStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == BarContract.ACTION_HOME_STATUS) {
                homeStatus = HomeStatus.from(intent)
                lastTopSig = ""
                maybeRenderTop()
            }
        }
    }

    private val climateListener = object : ClimateOptimism.Listener {
        override fun onClimateChanged() {
            applyOptimisticSnapshot()
        }
    }

    private val topTick = object : Runnable {
        override fun run() {
            refreshTopRadios()
            if (topBandShows) maybeRenderTop()
            main.postDelayed(this, 15_000L)
        }
    }

    private fun refreshTopRadios() {
        val next = TopBarActions.readRadios(context)
        if (next != topRadios) {
            topRadios = next
            lastTopSig = ""
        }
    }

    init {
        refreshLook(force = true)
        ClimateOptimism.addListener(climateListener)
        rails.addSnapshotListener(snapshotListener)
        rails.addExtensionListener(BarContract.EXTENSION, extensionListener)
        registerPackageReceiver()
        registerHomeStatusReceiver()
        loadApps(force = false)
        poll.scheduleWithFixedDelay({ pollSummary() }, 0L, 4L, java.util.concurrent.TimeUnit.SECONDS)
        poll.scheduleWithFixedDelay({ pollCalibratedRange() }, 1L, 15L, java.util.concurrent.TimeUnit.SECONDS)
        if (barCfg.enabled || topGlobalOn) acquireLease()
        main.postDelayed(topTick, 15_000L)
    }

    private fun registerHomeStatusReceiver() {
        try {
            val f = IntentFilter(BarContract.ACTION_HOME_STATUS)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(homeStatusReceiver, f, "com.overdrive.permission.LAUNCHER_RAILS", null, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(homeStatusReceiver, f, "com.overdrive.permission.LAUNCHER_RAILS", null)
            }
        } catch (_: Throwable) {}
    }

    fun setOverlayStateListener(l: ((Boolean) -> Unit)?) {
        listener = l
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun acquireLease() {
        if (leaseHeld) return
        leaseHeld = true
        app.acquireRails("bar")
    }

    private fun releaseLease() {
        if (!leaseHeld) return
        leaseHeld = false
        app.releaseRails("bar")
    }

    private fun registerPackageReceiver() {
        try {
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(packageReceiver, f, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(packageReceiver, f)
            }
        } catch (_: Throwable) {}
    }

    private fun loadApps(force: Boolean) {
        if (appsLoading) return
        if (!force && apps.isNotEmpty()) return
        appsLoading = true
        io.execute {
            val list = try { InstalledApps.query(context) } catch (_: Throwable) { emptyList() }
            main.post {
                appsLoading = false
                apps = list
                iconCache.clear()
                appsVersion++
                maybeRenderBar()
            }
        }
    }

    // ── Config / look / data ────────────────────────────────────────────────────────────────────────────────────

    fun onConfigChanged() {
        runOnMain {
            val wasEnabled = barCfg.enabled
            val wasTop = topGlobalOn
            lookCfg = prefs.loadLook()
            barCfg = prefs.loadBar()
            refreshLook(force = false)
            val wantAttach = barCfg.enabled || topGlobalOn
            val wasAttach = wasEnabled || wasTop
            if (wantAttach != wasAttach) {
                if (wantAttach) {
                    acquireLease()
                    attachIfPossible()
                } else {
                    detachAndRelease()
                }
            } else if (wantAttach) {
                acquireLease()
                pushSpecIfNeeded()
                attachIfPossible()
            }
            appsVersion++
            lastTopSig = ""
            maybeRenderBar()
            maybeRenderTop()
            maybeRenderSheet()
        }
    }

    private fun resolveLook(): ResolvedLook {
        val s = snapshot
        val cfg = lookCfg
        val night = when (cfg.dayNight) {
            DayNightChoice.DAY -> false
            DayNightChoice.NIGHT -> true
            DayNightChoice.AUTO -> when (s?.night) {
                VehicleSnapshot.YES -> true
                VehicleSnapshot.NO -> false
                else -> {
                    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                    h < 7 || h >= 19
                }
            }
        }
        val summaryColor = summary?.optJSONObject("vehicle")?.optString("color")?.let { parseColor(it) }
        val paint = s?.paintArgb?.takeIf { it != 0 } ?: summaryColor ?: 0
        val ambient = s?.ambientArgb ?: 0
        val speed = s?.speedKmh?.takeIf { !it.isNaN() } ?: 0f
        val limit = s?.speedLimitKmh?.takeIf { it != VehicleSnapshot.UNKNOWN } ?: 0
        val mode = prefs.lastMode()
        val wall = if (cfg.matchWallpaper) WallpaperPhotos.dominantColor(cfg.photoFor(mode)) else null
        val charging = mode == DriveMode.CHARGING || s?.chargeState == VehicleSnapshot.CHARGE_CHARGING
        return LookResolver.resolve(context, cfg, LookResolver.ConfigCarState(
            nightSensor = cfg.dayNight, carNight = night, paintArgb = paint, ambientArgb = ambient,
            wallpaperColor = wall, speedKmh = speed, speedLimitKmh = limit, charging = charging
        ))
    }

    private fun parseColor(hex: String?): Int? {
        if (hex.isNullOrBlank()) return null
        return try { Color.parseColor(hex) } catch (_: Throwable) { null }
    }

    private fun refreshLook(force: Boolean) {
        val s = snapshot
        val cfg = lookCfg
        val speedPart = if (cfg.accentPace) ((s?.speedKmh?.takeIf { !it.isNaN() } ?: 0f).toInt()) else 0
        val key = buildString {
            append(cfg.hashCode()).append('|').append(s?.night).append('|').append(s?.paintArgb).append('|')
            append(s?.ambientArgb).append('|').append(s?.speedLimitKmh).append('|').append(speedPart).append('|')
            append(s?.chargeState).append('|').append(prefs.lastMode()).append('|')
            append(summary?.optJSONObject("vehicle")?.optString("color"))
        }
        if (!force && key == lookKey) return
        lookKey = key
        look = resolveLook()
        lookVersion++
    }

    private fun handleSnapshot(s: VehicleSnapshot) {
        rawSnapshot = s
        ClimateOptimism.observe(s)
        snapshot = ClimateOptimism.effective(s)
        if (!barCfg.enabled && !topGlobalOn && !overlayBarUp) return
        refreshLook(force = false)
        maybeRenderBar()
        maybeRenderTop()
        maybeRenderSheet()
    }

    private fun applyOptimisticSnapshot() {
        val raw = rawSnapshot ?: return
        snapshot = ClimateOptimism.effective(raw)
        maybeRenderBar()
        maybeRenderSheet()
    }

    private fun handleSummary(o: JSONObject) {
        summary = o
        // The summary carries the learned range too: it arrives on the poll that already
        // works, instead of depending only on the heavier widgets-values endpoint.
        val cal = o.optJSONObject("range")?.optDouble("calibratedKm", Double.NaN)
        if (cal != null && cal.isFinite() && cal > 0.0) calibratedRangeKm = cal.roundToInt()
        refreshTopRadios()
        val side = o.optJSONObject("vehicle")?.optString("driveSide", "rhd") ?: "rhd"
        val rhd = side == "rhd"
        var changed = false
        if (rhd != rightHandDrive) {
            rightHandDrive = rhd
            changed = true
        }
        refreshLook(force = false)
        maybeRenderBar()
        maybeRenderTop()
        if (changed) {
            // side changed: bar docks and top band both follow rightHandDrive
        } else {
            maybeRenderSheet()
        }
    }

    private fun pollSummary() {
        val code: Int
        val body: String
        val conn = try {
            (URL("http://127.0.0.1:8080/api/launcher/v1/summary").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 2200
                requestMethod = "GET"
            }
        } catch (_: Throwable) {
            return
        }
        try {
            code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            body = try { stream?.bufferedReader()?.use { it.readText() }.orEmpty() } catch (_: Throwable) { "" }
        } catch (_: Throwable) {
            return
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
        if (code !in 200..299) return
        val o = try { JSONObject(body) } catch (_: Throwable) { return }
        if (o.optBoolean("unchanged", false)) return
        main.post { handleSummary(o) }
    }

    /** Learned range (`calibrated_range_km`) for the top band's battery chip. */
    private fun pollCalibratedRange() {
        val code: Int
        val body: String
        val conn = try {
            (URL("http://127.0.0.1:8080/api/widgets/values").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                // This endpoint can load trip history on a cache miss; 2.2 s was too tight.
                readTimeout = 6000
                requestMethod = "GET"
            }
        } catch (_: Throwable) {
            return
        }
        try {
            code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            body = try { stream?.bufferedReader()?.use { it.readText() }.orEmpty() } catch (_: Throwable) { "" }
        } catch (_: Throwable) {
            return
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
        if (code !in 200..299) return
        val o = try { JSONObject(body) } catch (_: Throwable) { return }
        val values = o.optJSONObject("values") ?: return
        val raw = values.optDouble("calibrated_range_km", Double.NaN)
        // A single null (estimator busy, SOC lagging) must not blank a value we already
        // have: keep the last good learned range until a fresh positive one replaces it.
        val cal = if (raw.isFinite() && raw > 0.0) raw.roundToInt() else return
        main.post {
            if (cal != calibratedRangeKm) {
                calibratedRangeKm = cal
                maybeRenderTop()
            }
        }
    }

    // ── Rails extension / attachment ───────────────────────────────────────────────────────────────────────────

    private fun handleExtension(binder: IBinder?) {
        if (binder == null) {
            clearBinding()
            return
        }
        if (boundBinder !== binder) {
            // Core restarted or registered a new binder: the old renderer attachment is gone.
            boundBinder = binder
            attachSeq++
            attached = false
            activeCallback = null
            activeSpec = null
            barState = null
            sheetOpen = false
            hideAckSent = false
            barHits.clear()
            sheetHits.clear()
            topHits.clear()
            pressedBarKey = null
            pressedSheetKey = null
            pressedTopKey = null
            pressedBarHit = null
            pressedSheetHit = null
            pressedTopHit = null
            releaseSlot(barSlot)
            releaseSlot(sheetSlot)
            releaseSlot(topSlot)
            updateOverlay(false)
            updateTopBandShows(false)
        }
        val ir = try { IRailsBar.Stub.asInterface(binder) } catch (_: Throwable) { null }
        bar = ir
        if (barCfg.enabled || topGlobalOn) attachIfPossible()
    }

    private fun clearBinding() {
        attachSeq++
        attached = false
        bar = null
        boundBinder = null
        activeCallback = null
        activeSpec = null
        barState = null
        sheetOpen = false
        hideAckSent = false
        barHits.clear()
        sheetHits.clear()
        topHits.clear()
        pressedBarKey = null
        pressedSheetKey = null
        pressedTopKey = null
        pressedBarHit = null
        pressedSheetHit = null
        pressedTopHit = null
        releaseSlot(barSlot)
        releaseSlot(sheetSlot)
        releaseSlot(topSlot)
        updateOverlay(false)
        updateTopBandShows(false)
    }

    private fun attachIfPossible() {
        val b = bar ?: return
        if ((!barCfg.enabled && !topGlobalOn) || attached || activeCallback != null) return
        val spec = buildSpec()
        val cb = BarCallback()
        attachSeq++
        val seq = attachSeq
        activeCallback = cb
        activeSpec = null
        io.execute {
            val status = try { b.attach(cb, spec) } catch (_: Throwable) { -1 }
            main.post {
                if (seq != attachSeq || bar !== b || activeCallback !== cb) return@post
                if (status == BarContract.STATUS_OK || status == BarContract.STATUS_UNSUPPORTED) {
                    attached = true
                    activeSpec = spec
                    pushSpecIfNeeded()
                } else {
                    activeCallback = null
                }
            }
        }
    }

    private fun pushSpecIfNeeded() {
        val b = bar ?: return
        val cb = activeCallback ?: return
        if (!attached) return
        val spec = buildSpec()
        val old = activeSpec
        if (old != null && old.sameAs(spec) && old.version == spec.version) return
        activeSpec = spec
        io.execute {
            try { b.setSpec(cb, spec) } catch (_: Throwable) {}
        }
    }

    private fun detachAndRelease() {
        val b = bar
        val cb = activeCallback
        attachSeq++
        activeCallback = null
        attached = false
        activeSpec = null
        barState = null
        sheetOpen = false
        hideAckSent = false
        releaseSlot(barSlot)
        releaseSlot(sheetSlot)
        releaseSlot(topSlot)
        barHits.clear()
        sheetHits.clear()
        topHits.clear()
        updateOverlay(false)
        updateTopBandShows(false)
        val disabled = buildSpec().apply { enabled = false; topBar = false }
        io.execute {
            if (b != null && cb != null) {
                try { b.setSpec(cb, disabled) } catch (_: Throwable) {}
                try { b.detach(cb) } catch (_: Throwable) {}
            }
            main.post { releaseLease() }
        }
    }

    private fun buildSpec(): BarSpec {
        // Core's density wins: it reads the display itself, and an app in front can change it under
        // us without this process's resources following at once. The band is sized in its px.
        val coreDpi = barState?.densityDpi ?: 0
        val density = if (coreDpi > 0) coreDpi / 160f else context.resources.displayMetrics.density
        val scale = when (barCfg.size) {
            "s" -> 0.88f
            "l" -> 1.14f
            else -> 1f
        }
        val keyPx = ((42f * scale).toInt().coerceAtLeast(32) * density).toInt()
        val bandPx = keyPx + ((12 + 8) * density).toInt()
        return BarSpec().apply {
            version = BarContract.VERSION
            enabled = barCfg.enabled
            hideByd = barCfg.hideByd
            this.bandPx = bandPx
            autoHide = if (barCfg.autoHide) BarContract.AUTOHIDE_FULLSCREEN else BarContract.AUTOHIDE_OFF
            edgePx = (28f * density).toInt().coerceAtLeast(16)
            homeShowsNavigation = false
            compactBand = false
            topBar = topGlobalOn
        }
    }

    private inner class BarCallback : IBarCallback.Stub() {
        override fun onSurface(surface: Int, generation: Int, target: Surface?, width: Int, height: Int, densityDpi: Int) {
            if (target == null) return
            main.post { if (activeCallback === this) handleSurface(surface, generation, target, width, height, densityDpi) }
        }

        override fun onSurfaceGone(surface: Int, generation: Int) {
            main.post { if (activeCallback === this) handleSurfaceGone(surface, generation) }
        }

        override fun onTouch(surface: Int, event: MotionEvent?) {
            if (event == null) return
            val copy = try { MotionEvent.obtain(event) } catch (_: Throwable) { null } ?: return
            main.post {
                try {
                    if (activeCallback === this) handleTouch(surface, copy)
                } finally {
                    try { copy.recycle() } catch (_: Throwable) {}
                }
            }
        }

        override fun onKey(surface: Int, event: KeyEvent?) {
            if (event == null) return
            if (surface == BarContract.SURFACE_SHEET && event.action == KeyEvent.ACTION_UP && event.keyCode == KeyEvent.KEYCODE_BACK) {
                main.post { if (activeCallback === this) closeSheet() }
            }
        }

        override fun onApps(apps: BarApps?) {
            if (apps == null) return
            val copy = BarApps().apply {
                foreground = apps.foreground
                foregroundHome = apps.foregroundHome
                fullscreen = apps.fullscreen
                running = apps.running.copyOf()
            }
            main.post {
                if (activeCallback !== this) return@post
                val frontChanged = barApps?.foreground != copy.foreground ||
                    barApps?.fullscreen != copy.fullscreen
                barApps = copy
                if (frontChanged) {
                    // A new app in front (or fullscreen starting/ending) can change the display's
                    // density and the bars' frames under us: re-send the spec at the current
                    // density and redraw both bands, so neither stays at the old scale.
                    pushSpecIfNeeded()
                    renderBar()
                    renderTop(force = true)
                } else {
                    maybeRenderBar()
                    maybeRenderTop()
                }
            }
        }

        override fun onState(state: BarState?) {
            if (state == null) return
            val copy = state.copy()
            main.post { if (activeCallback === this) handleState(copy) }
        }

        override fun onPing(token: Long) {
            main.post {
                val b = bar
                val cb = activeCallback
                if (b != null && cb != null) {
                    try { b.pong(cb, token) } catch (_: Throwable) {}
                }
            }
        }

        override fun onLaunchResult(requestId: Int, status: Int) {}

        override fun onDetached(reason: Int) {
            main.post {
                if (activeCallback !== this) return@post
                attached = false
                activeCallback = null
                activeSpec = null
                barState = null
                sheetOpen = false
                hideAckSent = false
                releaseSlot(barSlot)
                releaseSlot(sheetSlot)
                releaseSlot(topSlot)
                barHits.clear()
                sheetHits.clear()
                topHits.clear()
                updateOverlay(false)
                updateTopBandShows(false)
            }
        }
    }

    private val noopCallback = object : IBarCallback.Stub() {
        override fun onSurface(surface: Int, generation: Int, target: Surface?, width: Int, height: Int, densityDpi: Int) {}
        override fun onSurfaceGone(surface: Int, generation: Int) {}
        override fun onTouch(surface: Int, event: MotionEvent?) {}
        override fun onKey(surface: Int, event: KeyEvent?) {}
        override fun onApps(apps: BarApps?) {}
        override fun onState(state: BarState?) {}
        override fun onPing(token: Long) {}
        override fun onLaunchResult(requestId: Int, status: Int) {}
        override fun onDetached(reason: Int) {}
    }

    private fun updateOverlay(up: Boolean) {
        if (overlayBarUp == up) return
        overlayBarUp = up
        listener?.invoke(up)
    }

    private fun updateTopBandShows(shows: Boolean) {
        if (topBandShows == shows) return
        topBandShows = shows
        onTopBandChanged?.invoke(shows)
    }

    // ── Surfacing / drawing ─────────────────────────────────────────────────────────────────────────────────────

    private class SurfaceSlot(val id: Int) {
        var surface: Surface? = null
        var generation = 0
        var width = 0
        var height = 0
        var dpi = 160
        var drawnGeneration = -1
    }

    private fun releaseSlot(slot: SurfaceSlot) {
        try { slot.surface?.release() } catch (_: Throwable) {}
        slot.surface = null
        slot.generation = 0
        slot.width = 0
        slot.height = 0
        slot.drawnGeneration = -1
    }

    private fun handleSurface(surface: Int, generation: Int, target: Surface, width: Int, height: Int, densityDpi: Int) {
        val slot = when (surface) {
            BarContract.SURFACE_BAR -> barSlot
            BarContract.SURFACE_SHEET -> sheetSlot
            BarContract.SURFACE_TOP -> topSlot
            else -> {
                try { target.release() } catch (_: Throwable) {}
                return
            }
        }
        if (slot.surface != null && slot.generation != generation) {
            try { slot.surface?.release() } catch (_: Throwable) {}
        }
        slot.surface = target
        slot.generation = generation
        slot.width = width
        slot.height = height
        slot.dpi = if (densityDpi > 0) densityDpi else context.resources.displayMetrics.densityDpi
        if (slot === barSlot) {
            pressedBarHit = null
            pressedBarKey = null
            renderBar()
        } else if (slot === topSlot) {
            pressedTopHit = null
            pressedTopKey = null
            lastTopSig = ""
            renderTop(force = true)
        } else {
            if (barState?.expanded == true) sheetOpen = true
            renderSheet()
        }
    }

    private fun handleSurfaceGone(surface: Int, generation: Int) {
        val slot = when (surface) {
            BarContract.SURFACE_BAR -> barSlot
            BarContract.SURFACE_SHEET -> sheetSlot
            BarContract.SURFACE_TOP -> topSlot
            else -> return
        }
        if (slot.surface != null && (slot.generation == generation || generation == 0)) {
            try { slot.surface?.release() } catch (_: Throwable) {}
            slot.surface = null
            slot.generation = 0
            slot.width = 0
            slot.height = 0
            slot.drawnGeneration = -1
        }
        if (slot === sheetSlot) {
            sheetOpen = false
            sheetHits.clear()
            pressedSheetHit = null
            pressedSheetKey = null
        } else if (slot === topSlot) {
            topHits.clear()
            pressedTopHit = null
            pressedTopKey = null
            lastTopSig = ""
            updateTopBandShows(false)
        } else {
            barHits.clear()
            pressedBarHit = null
            pressedBarKey = null
        }
    }

    private fun lockDraw(slot: SurfaceSlot, block: (Canvas) -> Unit): Boolean {
        val surf = slot.surface ?: return false
        val w = slot.width
        val h = slot.height
        if (w <= 0 || h <= 0) return false
        var canvas: Canvas? = null
        return try {
            canvas = surf.lockCanvas(Rect(0, 0, w, h))
            if (canvas == null) return false
            block(canvas)
            true
        } catch (_: Throwable) {
            false
        } finally {
            if (canvas != null) {
                try { surf.unlockCanvasAndPost(canvas) } catch (_: Throwable) {}
            }
        }
    }

    private fun maybeRenderBar() {
        val sig = barSignature()
        if (sig == lastBarSig) return
        renderBar()
    }

    private fun barSignature(): String {
        val s = snapshot
        return buildString {
            append(barSlot.width).append('x').append(barSlot.height).append('@').append(barSlot.dpi).append('|')
            append(lookVersion).append('|').append(barCfg.hashCode()).append('|').append(rightHandDrive)
            append('|').append(appsVersion).append('|').append(barApps?.foreground)
            append('|').append(barState?.autoHidden).append(',').append(barState?.revealed)
            append(',').append(barState?.fitPx)
            append('|').append(s?.climateOn).append(',').append(s?.climateAuto).append(',')
                .append(s?.driverTempC).append(',').append(s?.passengerTempC).append(',')
                .append(s?.fanLevel).append(',').append(s?.climateZones).append(',')
                .append(s?.seatHeat?.getOrNull(0)).append(',').append(s?.seatVent?.getOrNull(0)).append(',')
                .append(s?.defrostFront).append(',').append(s?.defrostRear).append(',').append(s?.recirc).append(',')
                .append(s?.sync).append(',').append(s?.airDirection).append(',').append(s?.ventOnly).append(',')
                .append(s?.acCompressor).append(',').append(s?.steeringHeat)
        }
    }

    private fun renderBar() {
        val slot = barSlot
        if (slot.surface == null) return
        lastBarSig = barSignature()
        val st = barState
        val hidden = st?.let { it.autoHidden && !it.revealed } ?: false
        val lk = look
        val cfg = barCfg
        val ok = lockDraw(slot) { c ->
            barHits.clear()
            if (!cfg.enabled || hidden) {
                c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                if (hidden && slot.height <= (36f * slot.dpi / 160f).toInt()) {
                    val d = slot.dpi / 160f
                    val hw = Math.min(slot.width * 0.14f, 64f * d)
                    val hh = Math.max(3f * d, 4f)
                    val cy = slot.height * 0.45f
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = LookResolver.withAlpha(lk.text, 0.34f)
                    }
                    c.drawRoundRect(slot.width / 2f - hw / 2f, cy - hh / 2f, slot.width / 2f + hw / 2f, cy + hh / 2f, hh / 2f, hh / 2f, p)
                }
            } else {
                // A window taller than the bar (fitPx): the bar drawn at its height along the
                // bottom, our ground opaque above it, covering the original bar under there.
                val fit = st?.fitPx ?: 0
                if (fit in 1 until slot.height) {
                    val offset = (slot.height - fit).toFloat()
                    c.drawRect(0f, 0f, slot.width.toFloat(), slot.height.toFloat(),
                        Paint().apply { style = Paint.Style.FILL; color = lk.bgTop })
                    c.save()
                    c.translate(0f, offset)
                    SystemBarPainter.drawBar(
                        c, slot.width, fit, slot.dpi,
                        context.resources.configuration.fontScale,
                        context, lk, cfg, snapshot, rightHandDrive,
                        { entry -> resolveDock(entry) },
                        pressedBarKey, barHits, barActions
                    )
                    c.restore()
                    for (hit in barHits) hit.rect.offset(0f, offset)
                } else {
                    SystemBarPainter.drawBar(
                        c, slot.width, slot.height, slot.dpi,
                        context.resources.configuration.fontScale,
                        context, lk, cfg, snapshot, rightHandDrive,
                        { entry -> resolveDock(entry) },
                        pressedBarKey, barHits, barActions
                    )
                }
            }
        }
        if (ok && !hidden && cfg.enabled && slot.drawnGeneration != slot.generation) {
            slot.drawnGeneration = slot.generation
            val b = bar
            val cb = activeCallback
            if (b != null && cb != null) {
                try { b.drawn(cb, BarContract.SURFACE_BAR, slot.generation) } catch (_: Throwable) {}
            }
        }
    }

    private fun maybeRenderTop() {
        if (topSlot.surface == null) return
        val sig = topSignature()
        if (sig == lastTopSig) return
        renderTop(force = false)
    }

    private fun topSignature(): String {
        val st = barState
        val s = snapshot
        val env = summary?.optJSONObject("env")
        val range = summary?.optJSONObject("range")
        return buildString {
            append(topSlot.width).append('x').append(topSlot.height).append('@').append(topSlot.dpi).append('|')
            append(lookVersion).append('|').append(topGlobalOn).append('|').append(rightHandDrive)
            append('|').append(st?.topSupport).append(',').append(st?.topPhase).append(',')
                .append(st?.topAside).append(',')
                .append(st?.topLeft).append(',').append(st?.topTop).append(',')
                .append(st?.topRight).append(',').append(st?.topBottom)
            append('|').append(homeStatus.toString())
            append('|').append(s?.socPct).append(',').append(s?.rangeKm).append(',').append(s?.gear).append(',')
                .append(s?.chargeState).append(',').append(s?.outsideTempC).append(',')
                .append(s?.climateOn).append(',').append(s?.driverTempC).append(',').append(s?.passengerTempC)
                .append(',').append(s?.cabinTempC)
            append('|').append(env?.optString("place")).append(',').append(env?.optDouble("tempC"))
            append('|').append(range?.optDouble("socPct")).append(',').append(range?.optDouble("totalKm"))
            append('|').append(summary?.optJSONObject("charging")?.optBoolean("active"))
            append('|').append(calibratedRangeKm).append('|').append(topRadios.signature())
            append('|').append(barApps?.foreground).append(',').append(barApps?.running?.joinToString(","))
            append('|').append(lookCfg.clock24).append(',').append(lookCfg.distanceUnit)
            val cal = Calendar.getInstance()
            append('|').append(cal.get(Calendar.DAY_OF_YEAR)).append(',')
                .append(cal.get(Calendar.HOUR_OF_DAY)).append(',').append(cal.get(Calendar.MINUTE))
        }
    }

    private fun renderTop(force: Boolean) {
        val slot = topSlot
        if (slot.surface == null) {
            updateTopBandShows(false)
            return
        }
        if (!force) {
            val sig = topSignature()
            if (sig == lastTopSig) return
        }
        lastTopSig = topSignature()
        val st = barState
        val show = topGlobalOn && st != null &&
            st.topSupport == BarContract.TOP_OK &&
            st.topPhase == BarContract.PHASE_UP &&
            st.topAside == BarContract.TOP_ASIDE_NONE
        val lk = look
        val cfg = barCfg
        val is24 = when (lookCfg.clock24) {
            1 -> true
            0 -> false
            else -> android.text.format.DateFormat.is24HourFormat(context)
        }
        val miles = lookCfg.distanceUnit == "mi"
        val ok = lockDraw(slot) { c ->
            topHits.clear()
            if (!show) {
                c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            } else {
                SystemBarPainter.drawTop(
                    c, slot.width, slot.height, slot.dpi,
                    context.resources.configuration.fontScale,
                    context, lk, cfg, snapshot, summary, rightHandDrive,
                    homeStatus, is24, miles, calibratedRangeKm,
                    topRadios.wifiOn, topRadios.mobileOn, openAppTabs(),
                    pressedTopKey, topHits, topActions
                )
            }
        }
        if (ok) {
            if (slot.drawnGeneration != slot.generation) {
                slot.drawnGeneration = slot.generation
                val b = bar
                val cb = activeCallback
                if (b != null && cb != null) {
                    try { b.drawn(cb, BarContract.SURFACE_TOP, slot.generation) } catch (_: Throwable) {}
                }
            }
            updateTopBandShows(show)
        } else {
            updateTopBandShows(false)
        }
    }

    private fun openPullDown(x: Int) {
        val b = bar ?: return
        val cb = activeCallback ?: return
        io.execute {
            try { b.openPullDown(cb, x) } catch (_: Throwable) {}
        }
    }

    /** Core runs the two-stage reveal (its version rides in every state it sends). */
    private fun twoStageCore(): Boolean =
        (barState?.version ?: 0) >= BarContract.VERSION_SHOW_ORIGINAL

    /**
     * The second swipe on our revealed bars: core hides ours and brings the original instead.
     * False with an older core, which never hears it (the caller keeps today's behaviour then).
     */
    private fun showOriginal(edge: Int, x: Int): Boolean {
        if (!twoStageCore()) return false
        val b = bar ?: return false
        val cb = activeCallback ?: return false
        io.execute {
            try { b.showOriginal(cb, edge, x) } catch (_: Throwable) {}
        }
        return true
    }

    private fun maybeRenderSheet() {
        if (!sheetOpen) return
        val sig = sheetSignature()
        if (sig == lastSheetSig) return
        renderSheet()
    }

    private fun sheetSignature(): String {
        val s = snapshot
        return buildString {
            append(lookVersion).append('|').append(barCfg.zones).append('|')
            append(s?.climateOn).append(',').append(s?.climateAuto).append(',').append(s?.sync).append(',')
                .append(s?.climateZones).append(',').append(s?.driverTempC).append(',').append(s?.passengerTempC).append(',')
                .append(s?.cabinTempC).append(',').append(s?.fanLevel).append(',').append(s?.airDirection).append(',')
                .append(s?.ventOnly).append(',').append(s?.acCompressor).append(',').append(s?.recirc).append(',')
                .append(s?.steeringHeat).append(',').append(s?.seatHeat?.contentToString()).append(',')
                .append(s?.seatVent?.contentToString()).append(',').append(s?.defrostFront).append(',').append(s?.defrostRear)
        }
    }

    private fun renderSheet() {
        val slot = sheetSlot
        val surf = slot.surface
        if (surf == null) return
        lastSheetSig = sheetSignature()
        if (!sheetOpen) {
            lockDraw(slot) { c -> c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR) }
            return
        }
        val lk = look
        val cfg = barCfg
        val snap = snapshot
        lockDraw(slot) { c ->
            sheetHits.clear()
            ClimateSheetPainter.drawSheet(
                c, slot.width, slot.height, slot.dpi,
                context.resources.configuration.fontScale,
                context, lk, snap, cfg, pressedSheetKey, sheetHits, sheetActions
            )
        }
    }

    // ── State / auto-hide / expanded sheet ──────────────────────────────────────────────────────────────────────

    private fun handleState(st: BarState) {
        // The display's density changed under the bars (an app in front can do that): adopt core's
        // density for every slot, re-send the spec so the band is sized in the new px, and redraw
        // both bands at the right scale instead of waiting for a fresh surface.
        val densityChanged = st.densityDpi > 0 &&
            (barSlot.dpi != st.densityDpi || topSlot.dpi != st.densityDpi || sheetSlot.dpi != st.densityDpi)
        barState = st
        if (densityChanged) {
            barSlot.dpi = st.densityDpi
            topSlot.dpi = st.densityDpi
            sheetSlot.dpi = st.densityDpi
            lastBarSig = ""
            lastTopSig = ""
            lastSheetSig = ""
            pushSpecIfNeeded()
        }
        val up = (st.phase == BarContract.PHASE_UP || st.phase == BarContract.PHASE_STARTING) && st.platform == BarContract.PLATFORM_OK
        updateOverlay(up)
        if (!st.expanded && sheetOpen) {
            sheetOpen = false
            sheetHits.clear()
            pressedSheetHit = null
            pressedSheetKey = null
        }
        if (st.autoHidden && !st.revealed && !st.expanded) {
            main.removeCallbacks(revealHideRunnable)
            if (!hideAckSent) {
                hideAckSent = true
                val b = bar
                val cb = activeCallback
                if (b != null && cb != null) {
                    try { b.setRevealed(cb, false) } catch (_: Throwable) {}
                }
            }
        } else {
            hideAckSent = false
            if (st.autoHidden && st.revealed) scheduleRevealHide()
            else main.removeCallbacks(revealHideRunnable)
        }
        renderBar()
        if (densityChanged) renderTop(force = true) else maybeRenderTop()
        if (sheetOpen && sheetSlot.surface != null) maybeRenderSheet()
    }

    private fun scheduleRevealHide() {
        main.removeCallbacks(revealHideRunnable)
        if (sheetOpen) return
        val st = barState ?: return
        if (st.autoHidden && st.revealed) main.postDelayed(revealHideRunnable, 5_000L)
    }

    private fun openSheet() {
        val b = bar ?: return
        val cb = activeCallback ?: return
        if (sheetOpen) return
        sheetOpen = true
        try { b.setExpanded(cb, true) } catch (_: Throwable) {
            sheetOpen = false
        }
    }

    private fun closeSheet() {
        if (!sheetOpen && sheetSlot.surface == null) return
        sheetOpen = false
        sheetHits.clear()
        pressedSheetHit = null
        pressedSheetKey = null
        val b = bar
        val cb = activeCallback
        if (b != null && cb != null) {
            try { b.setExpanded(cb, false) } catch (_: Throwable) {}
        }
        renderSheet()
        renderBar()
        if (barState?.autoHidden == true && barState?.revealed == true) scheduleRevealHide()
    }

    // ── Touch input ─────────────────────────────────────────────────────────────────────────────────────────────

    private fun findHit(hits: List<BarHit>, x: Float, y: Float): BarHit? {
        for (i in hits.indices.reversed()) {
            if (hits[i].rect.contains(x, y)) return hits[i]
        }
        return null
    }

    private fun handleTouch(surfaceId: Int, ev: MotionEvent) {
        if (surfaceId != BarContract.SURFACE_BAR && surfaceId != BarContract.SURFACE_SHEET &&
            surfaceId != BarContract.SURFACE_TOP) return
        if (surfaceId == BarContract.SURFACE_TOP) {
            handleTopTouch(ev)
            return
        }
        val st = barState
        val edge = surfaceId == BarContract.SURFACE_BAR && st?.autoHidden == true && !st.revealed && !sheetOpen
        if (edge) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    edgeDown = true
                    edgeStartY = ev.y
                }
                MotionEvent.ACTION_MOVE -> {
                    if (edgeDown && edgeStartY - ev.y > 8f * context.resources.displayMetrics.density) {
                        edgeDown = false
                        val b = bar
                        val cb = activeCallback
                        if (b != null && cb != null) {
                            try { b.setRevealed(cb, true) } catch (_: Throwable) {}
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> edgeDown = false
            }
            return
        }
        if (surfaceId == BarContract.SURFACE_BAR) {
            if (st?.autoHidden == true && st.revealed) scheduleRevealHide()
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val hit = findHit(barHits, ev.x, ev.y)
                    pressedBarHit = hit
                    pressedBarKey = hit?.key
                    downX = ev.x
                    downY = ev.y
                    barGestureDown = true
                    barStage2Pending = false
                    longFired = false
                    longTarget = hit?.longAction
                    main.removeCallbacks(longPressRunnable)
                    if (longTarget != null) main.postDelayed(longPressRunnable, 550L)
                    if (hit != null) renderBar()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(ev.x - downX) > touchSlop || Math.abs(ev.y - downY) > touchSlop) {
                        main.removeCallbacks(longPressRunnable)
                        longTarget = null
                    }
                    // Second swipe of the two-stage reveal: up from the revealed bar, well past a
                    // tap or a long-press drift. The original is asked for as the finger lifts.
                    val up = downY - ev.y
                    val threshold = maxOf(touchSlop * 2f, 24f * barSlot.dpi / 160f)
                    if (barGestureDown && !barStage2Pending && !sheetOpen &&
                        st?.autoHidden == true && st.revealed && twoStageCore() &&
                        !ProjectionApps.isProjection(barApps?.foreground) &&
                        up > threshold && up > abs(ev.x - downX)
                    ) {
                        barStage2Pending = true
                        main.removeCallbacks(longPressRunnable)
                        longTarget = null
                        pressedBarHit = null
                        pressedBarKey = null
                        renderBar()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPressRunnable)
                    val hit = pressedBarHit
                    val firedLong = longFired
                    val stage2 = barStage2Pending
                    barGestureDown = false
                    barStage2Pending = false
                    pressedBarHit = null
                    pressedBarKey = null
                    longTarget = null
                    if (stage2) {
                        showOriginal(BarContract.ORIGINAL_BOTTOM, ev.x.toInt())
                    } else if (hit != null && !firedLong) {
                        try { hit.action() } catch (_: Throwable) {}
                    }
                    renderBar()
                    if (!stage2 && st?.autoHidden == true && st.revealed) scheduleRevealHide()
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPressRunnable)
                    barGestureDown = false
                    barStage2Pending = false
                    pressedBarHit = null
                    pressedBarKey = null
                    longTarget = null
                    longFired = false
                    renderBar()
                }
            }
        } else {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val hit = findHit(sheetHits, ev.x, ev.y)
                    pressedSheetHit = hit
                    pressedSheetKey = hit?.key
                    downX = ev.x
                    downY = ev.y
                    if (hit != null) renderSheet()
                }
                MotionEvent.ACTION_UP -> {
                    val hit = pressedSheetHit
                    pressedSheetHit = null
                    pressedSheetKey = null
                    if (hit != null) {
                        try { hit.action() } catch (_: Throwable) {}
                    }
                    renderSheet()
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressedSheetHit = null
                    pressedSheetKey = null
                    renderSheet()
                }
            }
        }
    }

    // ── Actions ─────────────────────────────────────────────────────────────────────────────────────────────────

    private fun handleTopTouch(ev: MotionEvent) {
        val st = barState ?: return
        if (!topGlobalOn || st.topSupport != BarContract.TOP_OK) return
        // Aside for fullscreen the band's window still takes the revealing swipe (core only makes
        // it touchable then while the two-stage reveal may start from it); every other aside is
        // not ours to touch.
        if (st.topAside != BarContract.TOP_ASIDE_NONE &&
            st.topAside != BarContract.TOP_ASIDE_FULLSCREEN) return
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (st.autoHidden && st.revealed) scheduleRevealHide()
                topDownX = ev.x
                topDownY = ev.y
                downX = ev.x
                downY = ev.y
                topPullSent = false
                topStageSent = false
                val hit = if (st.topAside == BarContract.TOP_ASIDE_NONE) findHit(topHits, ev.x, ev.y) else null
                pressedTopHit = hit
                pressedTopKey = hit?.key
                if (hit != null) renderTop(force = true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.y - topDownY
                val dx = ev.x - topDownX
                if (!topPullSent && !topStageSent && dy > touchSlop && abs(dy) > abs(dx)) {
                    pressedTopHit = null
                    pressedTopKey = null
                    when {
                        // First swipe: reveal our bars over the full-screen app, ours only.
                        st.topAside == BarContract.TOP_ASIDE_FULLSCREEN -> {
                            topStageSent = true
                            val b = bar
                            val cb = activeCallback
                            if (b != null && cb != null) {
                                try { b.setRevealed(cb, true) } catch (_: Throwable) {}
                            }
                        }
                        // Second swipe, ours revealed over the full-screen app: the original
                        // pull-down replaces ours. An older core keeps today's pull-down.
                        st.autoHidden && st.revealed && barApps?.fullscreen == true &&
                            !ProjectionApps.isProjection(barApps?.foreground) &&
                            showOriginal(BarContract.ORIGINAL_TOP, st.topLeft + topDownX.toInt()) -> {
                            topStageSent = true
                        }
                        else -> {
                            topPullSent = true
                            openPullDown(st.topLeft + topDownX.toInt())
                        }
                    }
                    renderTop(force = true)
                }
            }
            MotionEvent.ACTION_UP -> {
                val hit = pressedTopHit
                val pulled = topPullSent || topStageSent
                pressedTopHit = null
                pressedTopKey = null
                if (!pulled && hit != null &&
                    abs(ev.x - downX) <= touchSlop && abs(ev.y - downY) <= touchSlop
                ) {
                    try { hit.action() } catch (_: Throwable) {}
                }
                topPullSent = false
                topStageSent = false
                renderTop(force = true)
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedTopHit = null
                pressedTopKey = null
                topPullSent = false
                topStageSent = false
                renderTop(force = true)
            }
        }
    }

    private val barActions = object : BarActions {
        override fun nav(action: String) = handleNav(action)
        override fun navLong(action: String) { openLauncherScreen(BarContract.OPEN_BAR_EDITOR) }
        override fun dock(entry: String) = launchDock(entry)
        override fun dockLong(entry: String) { openLauncherScreen(BarContract.OPEN_BAR_EDITOR) }
        override fun mode() { openLauncherScreen(BarContract.OPEN_MODES) }
        override fun climate(action: String) { ClimateActions.send(action, snapshot, barCfg, rails) }
        override fun openClimate() { openSheet() }
    }

    private val sheetActions = object : SheetActions {
        override fun close() { closeSheet() }
        override fun command(cmd: VehicleCommand) {
            try { ClimateOptimism.send(cmd, rails) } catch (_: Throwable) {}
        }
    }

    private val topActions = object : TopActions {
        override fun openPage(page: String) = launchCorePage(page)
        override fun openEditor() = openLauncherScreen(BarContract.OPEN_BAR_EDITOR)

        override fun toggleRadio(radio: String) {
            topRadios = if (radio == "wifi") topRadios.copy(wifiOn = !topRadios.wifiOn)
            else topRadios.copy(mobileOn = !topRadios.mobileOn)
            lastTopSig = ""
            renderTop(force = true)
            TopBarActions.toggleRadio(context, radio) {
                main.postDelayed({
                    refreshTopRadios()
                    renderTop(force = true)
                }, 450L)
            }
        }

        override fun openWifiPicker() { TopBarActions.openWifiPicker(context) }

        override fun openAssistant() {
            TopBarActions.requestAssistant(context) { launchCorePage("assistant_voice") }
        }

        override fun openApp(pkg: String) = launchPackageViaCore(pkg)
    }

    /**
     * Open-app tabs for the centre of the top band (global strip and Home strip): core's task
     * watcher already reports the running packages most-recent-first and the foreground one.
     * The launcher itself and the core app stay out; at most eight tabs.
     */
    fun openAppTabs(): List<TopAppTab> {
        val ba = barApps ?: return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<TopAppTab>()
        for (pkg in ba.running) {
            if (pkg.isBlank() || pkg == context.packageName || pkg == "com.overdrive.app") continue
            if (!seen.add(pkg)) continue
            val (icon, label) = resolveDock("app:$pkg")
            out.add(TopAppTab(pkg, label ?: pkg.substringAfterLast('.'), icon, pkg == ba.foreground))
            if (out.size >= 8) break
        }
        return out
    }

    /** Brings an open app back to the front (Home strip tabs). */
    fun launchOpenApp(pkg: String) = launchPackageViaCore(pkg)

    private fun handleNav(action: String) {
        when (action) {
            "back" -> { if (!sendKey(BarContract.KEY_BACK)) shellKey(4) }
            "home" -> openLauncherScreen(BarContract.OPEN_HOME)
            "recents" -> { if (!sendKey(BarContract.KEY_RECENTS)) shellKey(187) }
            "split" -> requestSplit()
            "screen_off", "screenoff" -> { if (!sendKey(BarContract.KEY_SCREEN_OFF)) shellKey(26) }
            "rotate" -> {
                try { rails.command(VehicleCommand.of(VehicleCommand.ROTATE_SCREEN), null) } catch (_: Throwable) {}
            }
            "settings" -> openCarSettings()
            "apps", "drawer" -> openLauncherScreen(BarContract.OPEN_DRAWER)
        }
    }

    /** Public for the home's own bar: inject Back/Home/Recents/Screen-off through core when available. */
    fun sendKey(key: Int): Boolean {
        val b = bar ?: return false
        val cb = activeCallback ?: noopCallback
        return try {
            b.key(cb, key)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun shellKey(code: Int) {
        io.execute {
            try { Runtime.getRuntime().exec(arrayOf("sh", "-c", "input keyevent $code")).waitFor() } catch (_: Throwable) {}
        }
    }

    private fun openLauncherScreen(what: String) {
        val b = bar
        val cb = activeCallback
        if (b != null && cb != null) {
            val req = nextRequestId()
            io.execute { try { b.launchSelf(cb, what, req) } catch (_: Throwable) {} }
            return
        }
        try {
            val i = Intent(BarContract.ACTION_OPEN)
                .setComponent(ComponentName(BarContract.LAUNCHER_PACKAGE, BarContract.LAUNCHER_ENTRY))
                .putExtra(BarContract.EXTRA_OPEN, what)
            LauncherLaunch.startIntent(context, i)
        } catch (_: Throwable) {}
    }

    private fun launchDock(entry: String) {
        val canonical = normalizeDock(entry)
        when {
            canonical == "drawer" || canonical == "apps" -> openLauncherScreen(BarContract.OPEN_DRAWER)
            canonical == "od" -> launchCorePage("dashboard")
            canonical.startsWith("mode:") -> openLauncherScreen(BarContract.OPEN_MODES)
            canonical.startsWith("sc:") -> {
                val pkg = listOf("com.byd.avc", "com.byd.camera", "com.byd.avm", "com.android.camera2")
                    .firstOrNull { isInstalled(it) }
                if (pkg != null) launchPackageViaCore(pkg)
            }
            else -> {
                val pkg = when {
                    canonical.startsWith("app:") -> canonical.removePrefix("app:")
                    else -> dockRole(canonical)?.let { InstalledApps.defaultPackageFor(context, it) }
                }
                if (pkg != null) launchPackageViaCore(pkg)
                else toast("App não encontrado")
            }
        }
    }

    private fun launchPackageViaCore(pkg: String) {
        val b = bar
        val cb = activeCallback
        if (b != null && cb != null) {
            val req = nextRequestId()
            io.execute { try { b.launch(cb, pkg, req) } catch (_: Throwable) {} }
            return
        }
        try {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
            LauncherLaunch.startIntent(context, launch)
        } catch (_: Throwable) {}
    }

    /** Launches pkg through the attached core bar extension (the system bar's own path); false when not attached. */
    fun launchPackageViaBar(pkg: String): Boolean {
        val b = bar ?: return false
        val cb = activeCallback ?: return false
        return try {
            b.launch(cb, pkg, nextRequestId())
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun launchCorePage(page: String) {
        val b = bar
        val cb = activeCallback
        if (b != null && cb != null) {
            val req = nextRequestId()
            io.execute { try { b.launchCore(cb, page, req) } catch (_: Throwable) {} }
            return
        }
        try {
            val i = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName("com.overdrive.app", BarContract.CORE_MAIN_ACTIVITY)
                .putExtra(BarContract.EXTRA_CORE_PAGE, page)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            LauncherLaunch.startIntent(context, i)
        } catch (_: Throwable) {}
    }

    private fun openCarSettings() {
        val candidates = listOf(
            "com.byd.carsettings", "com.byd.car.settings", "com.byd.settings", "com.byd.systemsettings",
            "com.byd.autosettings", "com.byd.vehiclesettings", "com.byd.vehicle.settings"
        )
        val pkg = candidates.firstOrNull { isInstalled(it) }
        if (pkg != null) { launchPackageViaCore(pkg); return }
        if (isInstalled("com.overdrive.app")) { launchCorePage("settings"); return }
        try { context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
    }

    private var requestSeq = 0
    private fun nextRequestId(): Int {
        requestSeq++
        return requestSeq
    }

    /** Split-screen key: docks the app in front, or a maps + media pair when on the launcher. */
    fun requestSplit() {
        val ba = barApps
        val fg = ba?.foreground
        val onLauncher = ba?.foregroundHome == true || fg == null || fg == context.packageName
        if (!onLauncher) {
            postAppsLaunch(JSONObject().put("package", fg).put("split", true))
            return
        }
        val primary = InstalledApps.defaultPackageFor(context, "maps")
            ?: InstalledApps.defaultPackageFor(context, "music")
        val secondary = InstalledApps.defaultPackageFor(context, "music")?.takeIf { it != primary }
            ?: InstalledApps.defaultPackageFor(context, "phone")?.takeIf { it != primary }
        when {
            primary != null && secondary != null ->
                postAppsLaunch(JSONObject().put("package", primary).put("secondaryPackage", secondary).put("split", true))
            primary != null -> postAppsLaunch(JSONObject().put("package", primary).put("split", true))
            else -> toast("Nenhum app para dividir a tela")
        }
    }

    private fun postAppsLaunch(body: JSONObject) {
        io.execute {
            val conn = try {
                (URL("http://127.0.0.1:8080/api/apps/launch").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1500
                    readTimeout = 2500
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            } catch (_: Throwable) {
                return@execute
            }
            try {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
                val code = conn.responseCode
                val text = try {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Throwable) { "" }
                if (code !in 200..299 || text.contains("\"success\":false")) toast("Não foi possível abrir em tela dividida")
            } catch (_: Throwable) {
                toast("Não foi possível abrir em tela dividida")
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        }
    }

    private fun toast(msg: String) {
        main.post { try { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() } catch (_: Throwable) {} }
    }

    private fun isInstalled(pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0); true
    } catch (_: Throwable) { false }

    private fun normalizeDock(entry: String): String = when (entry) {
        "maps" -> "role:maps"
        "music" -> "role:media"
        "camera" -> "role:cameras"
        "phone" -> "role:phone"
        "overdrive" -> "od"
        else -> entry
    }

    private fun dockRole(canonical: String): String? = when (canonical) {
        "role:maps" -> "maps"
        "role:media" -> "music"
        "role:phone" -> "phone"
        "role:cameras" -> "camera"
        "waze" -> "waze"
        else -> null
    }

    private fun resolveDock(entry: String): Pair<Drawable?, String?> {
        val canonical = normalizeDock(entry)
        val roleLabel = when (canonical) {
            "role:maps" -> "Mapas"
            "role:media" -> "Mídia"
            "role:phone" -> "Telefone"
            "role:cameras" -> "Câmeras"
            "od" -> "OverDrive"
            "drawer", "apps" -> "Apps"
            "waze" -> "Waze"
            else -> when {
                canonical.startsWith("mode:") -> "Modo"
                canonical.startsWith("sc:") -> "Câmera"
                canonical.startsWith("app:") -> canonical.removePrefix("app:").substringAfterLast('.')
                else -> canonical
            }
        }
        if (canonical == "drawer" || canonical == "apps") return context.getDrawable(R.drawable.ic_apps) to roleLabel
        val pkg = when {
            canonical.startsWith("app:") -> canonical.removePrefix("app:")
            canonical == "od" -> "com.overdrive.app"
            canonical.startsWith("mode:") || canonical.startsWith("sc:") -> null
            else -> dockRole(canonical)?.let { InstalledApps.defaultPackageFor(context, it) }
        }
        if (pkg != null) {
            val app = apps.firstOrNull { it.pkg == pkg }
            if (app != null) return app.icon to app.label
            iconCache[pkg]?.let { return it.first to it.second }
            try {
                val pm = context.packageManager
                val ai = pm.getApplicationInfo(pkg, 0)
                val icon = pm.getApplicationIcon(ai)
                val label = pm.getApplicationLabel(ai).toString().ifBlank { roleLabel ?: pkg }
                iconCache[pkg] = icon to label
                return icon to label
            } catch (_: Throwable) {}
        }
        if (canonical == "od") return context.getDrawable(R.drawable.ic_overdrive) to roleLabel
        return null to roleLabel
    }
}

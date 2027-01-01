package com.overdrive.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import com.overdrive.app.overlay.glass.GlassTheme
import com.overdrive.glasskit.GlassHost
import com.overdrive.glasskit.card.GlassCardView
import com.overdrive.rails.VehicleSnapshot
import org.json.JSONObject
import java.util.Locale

/** 3D car stage with status chips (lock/windows, mirrors, tyre pressures), matching the home hero look. */
@SuppressLint("SetJavaScriptEnabled")
class CarHeroView(context: Context) : FrameLayout(context) {
    private val web: WebView
    private val fallback: CarStageView
    private var palette = DashPalettes.night
    private var look: ResolvedLook? = null
    private var webReady = false
    private var webFailed = false
    private var readySent = false
    private var attempts = 0
    private var modelId = "seal"
    private var colorHex = "#E8E8EC"
    private var liveAnimations = true
    private var maxQuality = true
    private var transparent = true
    private val lockChip: TextView
    private val mirrorChip: TextView
    private val tyresLeft: TextView
    private val tyresRight: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { if (!webReady) failWeb("timeout") }
    private var lastMode = "park"
    private var lastSpeed = 0f
    private var lastGear = VehicleSnapshot.UNKNOWN
    private var lastSteer = 0f
    private var lastBrake = false
    private var lastLeft = false
    private var lastRight = false
    private var lastCharging = false
    private var lastLow = false
    private var lastHigh = false
    private var lastDrl = false
    private var lastHazard = false
    private var lastFogFront = false
    private var lastFogRear = false
    private var lastLookKey = ""
    private var lastThemeSig = ""
    private var lastDriveSig = ""

    init {
        clipChildren = true
        fallback = CarStageView(context)
        addView(fallback, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        web = WebView(context)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
        }
        web.setBackgroundColor(Color.TRANSPARENT)
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                // The page reports readiness through OceanCar.onReady once its 3D scene has drawn.
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request != null && request.isForMainFrame) failWeb("page error")
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                val marker = "/launcher-assets/"
                val idx = url.indexOf(marker)
                if (idx < 0) return null
                val path = url.substring(idx + marker.length).substringBefore("?").substringBefore("#")
                val mime = when (path) {
                    "dolphin_gs.glb" -> "model/gltf-binary"
                    "vendor/three.min.js", "vendor/GLTFLoader.js" -> "application/javascript"
                    else -> return null
                }
                return try {
                    val headers = HashMap<String, String>()
                    headers["Access-Control-Allow-Origin"] = "*"
                    headers["Cache-Control"] = "no-cache"
                    WebResourceResponse(mime, null, 200, "OK", headers, context.assets.open(path))
                } catch (_: Throwable) {
                    null
                }
            }
        }
        web.addJavascriptInterface(object {
            @JavascriptInterface fun onReady() { post { maybeReady() } }
            @JavascriptInterface fun onFailed(msg: String?) { post { failWeb(msg) } }
        }, "OceanCar")
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        web.visibility = View.GONE
        fallback.visibility = View.VISIBLE

        lockChip = chip().apply { text = "Fechadura --" }
        mirrorChip = chip().apply { text = "Espelhos --" }
        tyresLeft = chip().apply { visibility = View.GONE }
        tyresRight = chip().apply { visibility = View.GONE }
        addView(lockChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(14); topMargin = dp(16)
        })
        addView(mirrorChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(14); topMargin = dp(16)
        })
        addView(tyresLeft, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = dp(14); bottomMargin = dp(12)
        })
        addView(tyresRight, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(14); bottomMargin = dp(12)
        })
        loadPage()
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun chip() = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    }

    private fun loadPage() {
        if (attempts >= 3) { failWeb("retries exhausted"); return }
        attempts++
        webReady = false; readySent = false; webFailed = false
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, 20000L)
        try {
            val html = context.assets.open("car3d.html").bufferedReader().use { it.readText() }
            web.loadDataWithBaseURL("http://127.0.0.1:8080/", html, "text/html", "utf-8", null)
        } catch (t: Throwable) { failWeb("asset: ${t.message}") }
    }

    private fun maybeReady() {
        if (readySent) return
        readySent = true
        webReady = true
        handler.removeCallbacks(timeout)
        web.visibility = View.VISIBLE
        fallback.visibility = View.GONE
        pushQuality()
        pushTheme(forceModel = true)
        pushMode()
        pushDrive()
    }

    private fun failWeb(msg: String?) {
        if (webFailed) return
        webFailed = true
        handler.removeCallbacks(timeout)
        web.visibility = View.GONE
        fallback.visibility = View.VISIBLE
    }

    private fun eval(js: String) {
        if (!webReady) return
        try { web.evaluateJavascript(js, null) } catch (_: Throwable) {}
    }

    private fun colorHex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

    private fun pushQuality() {
        if (!webReady) return
        eval("window.setQuality(${if (maxQuality) "true" else "false"});")
    }

    private fun pushTheme(forceModel: Boolean) {
        if (!webReady) return
        val p = look?.let { toDashPalette(it) } ?: palette
        val o = JSONObject()
        o.put("panel", colorHex(p.panel))
        o.put("panelAlt", colorHex(p.panelAlt))
        o.put("road", colorHex(p.road))
        o.put("lane", colorHex(p.lane))
        o.put("accent", colorHex(p.accent))
        o.put("night", p.night)
        o.put("transparent", transparent)
        val js = "window.setTheme(${o});" + if (forceModel) {
            "window.setCar(${JSONObject.quote(modelId)}, ${JSONObject.quote(colorHex)});"
        } else ""
        if (js == lastThemeSig) return
        lastThemeSig = js
        eval(js)
    }

    private fun pushMode() {
        if (!webReady) return
        eval("window.setMode(${JSONObject.quote(lastMode)});")
    }

    fun setMode(mode: String) {
        val m = when (mode) {
            "drive" -> "drive"
            "charging" -> "charging"
            else -> "park"
        }
        if (m == lastMode) return
        lastMode = m
        pushMode()
    }

    private fun pushDrive() {
        val o = JSONObject()
        o.put("speed", if (liveAnimations) lastSpeed.toDouble() else 0.0)
        o.put("gear", lastGear)
        o.put("brake", lastBrake)
        o.put("left", lastLeft)
        o.put("right", lastRight)
        o.put("low", lastLow)
        o.put("high", lastHigh)
        o.put("drl", lastDrl)
        o.put("hazard", lastHazard)
        o.put("fogFront", lastFogFront)
        o.put("fogRear", lastFogRear)
        o.put("reverse", lastGear == VehicleSnapshot.GEAR_R)
        o.put("charging", lastCharging)
        o.put("steer", if (liveAnimations) lastSteer.toDouble() else 0.0)
        val js = "window.setDrive(${o});"
        if (js == lastDriveSig) return
        lastDriveSig = js
        eval(js)
    }

    fun setLook(look: ResolvedLook, animations: Boolean, maxQuality: Boolean = true) {
        val nowTransparent = look.glassLook != com.overdrive.app.overlay.glass.GlassThemeSpec.Look.CLEAR
        val p = toDashPalette(look)
        val key = "${if (animations) 1 else 0}|${if (maxQuality) 1 else 0}|$nowTransparent|$p"
        if (key == lastLookKey) {
            this.look = look
            return
        }
        lastLookKey = key
        val qualityChanged = this.maxQuality != maxQuality
        this.look = look
        this.liveAnimations = animations
        this.maxQuality = maxQuality
        this.transparent = nowTransparent
        palette = p
        fallback.setPalette(p)
        applyChipColors(look)
        if (webReady) {
            if (qualityChanged) pushQuality()
            pushTheme(forceModel = false)
            val bg = if (transparent) Color.TRANSPARENT else look.bgTop
            web.setBackgroundColor(bg)
        }
        invalidate()
    }

    private fun applyChipColors(look: ResolvedLook) {
        val bg = LookResolver.chipFill(look, if (look.isLight) 0.86f else 0.8f)
        val stroke = LookResolver.withAlpha(look.text, 0.14f)
        for (c in listOf(lockChip, mirrorChip, tyresLeft, tyresRight)) {
            c.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(bg)
                setStroke(dp(1), stroke)
            }
            c.setTextColor(look.textMuted)
        }
    }

    fun setVehicle(model: String?, paintArgb: Int, snap: VehicleSnapshot?, summary: JSONObject?) {
        if (!model.isNullOrBlank() && model != modelId) {
            modelId = model
            if (webReady) pushTheme(forceModel = true)
        }
        if (paintArgb != 0) {
            val hex = colorHex(paintArgb)
            if (hex != colorHex) colorHex = hex
        }
        if (snap != null) {
            lastSpeed = if (snap.speedKmh.isNaN()) 0f else snap.speedKmh
            lastGear = snap.gear
            lastBrake = snap.brake == VehicleSnapshot.YES
            lastCharging = snap.chargeState == VehicleSnapshot.CHARGE_CHARGING
            lastLeft = isLamp(snap, VehicleSnapshot.LAMP_TURN_LEFT)
            lastRight = isLamp(snap, VehicleSnapshot.LAMP_TURN_RIGHT)
            lastLow = isLamp(snap, VehicleSnapshot.LAMP_LOW_BEAM)
            lastHigh = isLamp(snap, VehicleSnapshot.LAMP_HIGH_BEAM)
            lastDrl = isLamp(snap, VehicleSnapshot.LAMP_DRL)
            lastHazard = isLamp(snap, VehicleSnapshot.LAMP_HAZARD)
            lastFogFront = isLamp(snap, VehicleSnapshot.LAMP_FRONT_FOG)
            lastFogRear = isLamp(snap, VehicleSnapshot.LAMP_REAR_FOG)
            pushDrive()
            val look = look
            if (look != null) {
                // lock/window chip
                val lockWord = when (snap.locked) {
                    VehicleSnapshot.YES -> "Trancado"
                    VehicleSnapshot.NO -> "Destrancado"
                    else -> if (summaryLocked(summary) == true) "Trancado" else if (summaryLocked(summary) == false) "Destrancado" else "Fechadura --"
                }
                val winWord = when {
                    snap.windowPct.all { it == VehicleSnapshot.UNKNOWN } -> ""
                    snap.windowPct.any { it > 0 } -> " · vidros abertos"
                    else -> " · vidros fechados"
                }
                val lockText = "$lockWord$winWord"
                if (lockChip.text.toString() != lockText) lockChip.text = lockText
                val mirrorText = when (snap.mirrorsFolded) {
                    VehicleSnapshot.YES -> "Espelhos recolhidos"
                    VehicleSnapshot.NO -> "Espelhos abertos"
                    else -> "Espelhos --"
                }
                if (mirrorChip.text.toString() != mirrorText) mirrorChip.text = mirrorText
                val kpa = snap.tyreKpa
                val unit = prefsTyreUnit ?: "bar"
                fun fmt(v: Int): String {
                    if (v == VehicleSnapshot.UNKNOWN || v <= 0) return "--"
                    return when (unit) {
                        "psi" -> String.format(Locale.US, "%.0f", v * 0.145038f)
                        "kpa" -> v.toString()
                        else -> String.format(Locale.US, "%.1f", v / 100f)
                    }
                }
                val suffix = when (unit) { "psi" -> " psi"; "kpa" -> " kPa"; else -> " bar" }
                val tyresVisible = if (chipsVisible && kpa.any { it > 0 && it != VehicleSnapshot.UNKNOWN }) View.VISIBLE else View.GONE
                if (tyresLeft.visibility != tyresVisible) tyresLeft.visibility = tyresVisible
                if (tyresRight.visibility != tyresVisible) tyresRight.visibility = tyresVisible
                val leftText = "FL ${fmt(kpa.getOrElse(0) { -1 })} · FR ${fmt(kpa.getOrElse(1) { -1 })}$suffix"
                val rightText = "RL ${fmt(kpa.getOrElse(2) { -1 })} · RR ${fmt(kpa.getOrElse(3) { -1 })}$suffix"
                if (tyresLeft.text.toString() != leftText) tyresLeft.text = leftText
                if (tyresRight.text.toString() != rightText) tyresRight.text = rightText
            }
            if (!webReady) fallback.setState(lastGear, lastLeft, lastRight, false, false, lastCharging)
        }
    }

    var prefsTyreUnit: String? = null

    private var chipsVisible = true

    /** The backdrop use: no status chips over the blurred car. */
    fun setChipsVisible(visible: Boolean) {
        chipsVisible = visible
        val v = if (visible) View.VISIBLE else View.GONE
        lockChip.visibility = v
        mirrorChip.visibility = v
        if (!visible) { tyresLeft.visibility = View.GONE; tyresRight.visibility = View.GONE }
    }

    private fun summaryLocked(summary: JSONObject?): Boolean? {
        val st = summary?.optJSONObject("state") ?: return null
        if (!st.has("locked") || st.isNull("locked")) return null
        return st.optBoolean("locked")
    }

    private fun isLamp(s: VehicleSnapshot, bit: Int) = (s.lampsKnown and bit) != 0 && (s.lamps and bit) != 0

    fun setSteering(steer: Float) {
        if (steer == lastSteer) return
        lastSteer = steer
        pushDrive()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    fun destroy() {
        try {
            web.removeJavascriptInterface("OceanCar")
            web.destroy()
        } catch (_: Throwable) {}
    }

    companion object {
        fun toDashPalette(look: ResolvedLook): DashboardPalette {
            val night = look.night
            return DashboardPalette(
                night = night,
                bg = look.bgBottom, panel = look.panel, panelAlt = look.panelAlt,
                panelStroke = look.panelStroke, dock = look.panel, dockButton = look.chipBg, chipBg = look.chipBg,
                text = look.text, textMuted = look.textMuted, accent = look.accent, accentOn = look.onAccent,
                warn = look.warn, danger = look.danger,
                road = when {
                    look.liquid && night -> 0xFF14171C.toInt()
                    look.liquid -> 0xFFDCE9F0.toInt()
                    night -> 0xFF101B18.toInt()
                    else -> 0xFFDDE4E1.toInt()
                },
                lane = when {
                    look.liquid && night -> 0xFF2C333E.toInt()
                    look.liquid -> 0xFFA9C6D4.toInt()
                    night -> 0xFF2E453E.toInt()
                    else -> 0xFFB8C6C0.toInt()
                },
                mapBg = when {
                    look.liquid && night -> 0xFF101318.toInt()
                    look.liquid -> 0xFFE4EEF4.toInt()
                    night -> 0xFF0C1513.toInt()
                    else -> 0xFFE9EEEB.toInt()
                },
                mapRoad = when {
                    look.liquid && night -> 0xFF232933.toInt()
                    night -> 0xFF22322D.toInt()
                    else -> 0xFFFFFFFF.toInt()
                },
                mapRoadEdge = when {
                    look.liquid && night -> 0xFF333C48.toInt()
                    look.liquid -> 0xFFC3D5DF.toInt()
                    night -> 0xFF334A42.toInt()
                    else -> 0xFFC9D4CF.toInt()
                },
                mapPark = if (night) 0xFF12261F.toInt() else 0xFFD5E8DC.toInt(),
                mapWater = if (night) 0xFF102535.toInt() else 0xFFC5DEF3.toInt(),
                carBody = if (night) 0xFFE6EAF1.toInt() else 0xFF44546E.toInt(),
                carBodyShade = if (night) 0xFFAEB7C6.toInt() else 0xFF2C3850.toInt(),
                carGlass = if (night) 0xFF1A222E.toInt() else 0xFFC9D6E8.toInt(),
                carLight = 0xFFFFF3C4.toInt(), carTail = 0xFFE5484D.toInt(), wheel = 0xFF0C0E12.toInt()
            )
        }
    }
}

/** Pane slot widget: embeds Waze / projection via core's panes rails, with a stylised map fallback. */
class HomePaneView(context: Context) : FrameLayout(context) {
    val fallback = MapBackdropView(context)
    val surface = PaneSurfaceView(context)
    val hint: TextView = TextView(context).apply {
        text = "Mapa / app em painel"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(6), dp(10), dp(6))
    }
    var hasPane = false
        private set
    private var paletteLook: ResolvedLook? = null

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    init {
        clipToOutline = true
        addView(fallback, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(12); bottomMargin = dp(12)
        })
        surface.visibility = View.GONE
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setPalette(look: ResolvedLook) {
        if (paletteLook === look) return
        paletteLook = look
        fallback.setPalette(CarHeroView.toDashPalette(look))
        hint.setTextColor(look.text)
        hint.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE; cornerRadius = dp(10).toFloat()
            setColor(LookResolver.chipFill(look, .85f))
        }
    }

    fun setPaneActive(active: Boolean) {
        hasPane = active
        surface.visibility = if (active) View.VISIBLE else View.GONE
        fallback.visibility = if (active) View.GONE else View.VISIBLE
        hint.visibility = if (active) View.GONE else View.VISIBLE
        if (active) bringChildToFront(surface) else bringChildToFront(fallback)
    }
}

/**
 * 12×6 home grid: hosts glasskit cards, the 3D hero, embedded panes and Widget Builder widgets.
 * In edit mode touches are routed to move/select placements; normal mode lets cards handle their own keys.
 */
class LauncherGridView(
    context: Context,
    val host: GlassHost
) : ViewGroup(context) {

    var heroFactory: (() -> CarHeroView)? = null
    var paneFactory: ((Placement) -> HomePaneView)? = null
    var onReleaseSpecial: ((View) -> Unit)? = null
    var onEditSelect: ((Placement?) -> Unit)? = null
    var onEditLongPress: ((Placement) -> Unit)? = null
    var onEditEnter: (() -> Unit)? = null
    var onEditMove: ((Placement, Cells) -> Unit)? = null
    var onEditTouch: (() -> Unit)? = null
    var liveAnimations: Boolean = true
    var maxQuality: Boolean = true
    var longPressEdit: Boolean = true

    fun childViews(): Map<String, View> = views

    var layoutModel: Layout = Layout.EMPTY
        private set
    var editMode: Boolean = false
        private set
    private var selectedId: String? = null
    private var look: ResolvedLook? = null
    private val views = LinkedHashMap<String, View>()
    private val placed = LinkedHashMap<String, RectF>()
    private val rectById = HashMap<String, RectF>()
    private var signature: String = ""
    private var forceNext = false
    private var gap = 10f
    private val density = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val selectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var downX = 0f; private var downY = 0f
    private var downTime = 0L
    private var pressedId: String? = null
    private var dragging = false
    private var dragTarget: Cells? = null
    private var dragStartCells: Cells? = null
    private var dragStartCol = 0
    private var dragStartRow = 0
    private val longPressRunnable = Runnable {
        val id = pressedId ?: return@Runnable
        if (editMode && !dragging) {
            val p = layoutModel.find(id) ?: return@Runnable
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onEditLongPress?.invoke(p)
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        gap = 10f * density
    }

    fun update(layout: Layout, look: ResolvedLook, edit: Boolean) {
        this.look = look
        val nextSig = signatureOf(layout) + "|e=$edit"
        if (nextSig != signature || forceNext) {
            signature = nextSig
            layoutModel = layout
            editMode = edit
            if (!edit) selectedId = null
            rebuild()
            applyLookToChildren()
        } else {
            layoutModel = layout
            editMode = edit
            applyLookToChildren()
        }
        applyHostLook(look)
        invalidate()
    }

    private fun signatureOf(l: Layout): String {
        val sb = StringBuilder()
        sb.append(l.cols?.joinToString(",") ?: "u").append(';').append(l.rows?.joinToString(",") ?: "u")
        for (p in l.items) {
            sb.append('|').append(p.id).append(':').append(p.ref).append(':').append(p.cells).append(':')
            sb.append(p.config.entries.joinToString(",") { "${it.key}=${it.value}" })
        }
        return sb.toString()
    }

    private fun applyHostLook(look: ResolvedLook) {
        host.cardTokens = look.tokens
        host.env.theme = GlassTheme.of(look.night, look.spec)
        host.env.tint = 0.82f
        if (width > 0 && height > 0) applyHostUnit(width, height)
    }

    private fun applyHostUnit(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val scaleX = w / (1226.667f * density)
        val scaleY = h / (563.333f * density)
        val unit = density * minOf(scaleX, scaleY).coerceIn(0.55f, 1.6f)
        if (kotlin.math.abs(unit - host.cardUnit) < 0.01f) return
        host.cardUnit = unit
        for (v in views.values) {
            if (v is GlassCardView) v.unit = unit
        }
    }

    fun refreshHostTheme(look: ResolvedLook) {
        this.look = look
        applyHostLook(look)
        for (v in host.widgets()) {
            try { v.themeChanged() } catch (_: Throwable) {}
        }
        applyLookToChildren()
        invalidate()
    }

    /** Makes every card again, e.g. once Widget Builder docs or apps have arrived. */
    fun forceRebuild() {
        if (look == null) return
        forceNext = true
        signature = ""
        rebuild()
        applyLookToChildren()
        requestLayout()
    }

    private fun applyLookToChildren() {
        val p = look ?: return
        for ((id, v) in views) {
            when (v) {
                is CarHeroView -> v.setLook(p, liveAnimations, maxQuality)
                is HomePaneView -> v.setPalette(p)
                is GlassCardView -> {
                    val placement = layoutModel.find(id)
                    if (placement != null) host.setStyle(v, placement.style())
                }
            }
        }
    }

    private fun releaseView(v: View) {
        when (v) {
            is CarHeroView, is HomePaneView -> onReleaseSpecial?.invoke(v)
            else -> if (v is com.overdrive.app.overlay.glass.GlassWidgetView) host.release(v)
        }
    }

    private fun existingMatches(v: View, p: Placement): Boolean = when {
        p.isHero -> v is CarHeroView
        p.isPane -> v is HomePaneView
        else -> v is com.overdrive.app.overlay.glass.GlassWidgetView && host.idOf(v) == p.ref
    }

    private fun createView(p: Placement): View {
        val look = look
        val v: View = when {
            p.isHero -> (heroFactory?.invoke() ?: TextView(context).apply { text = "Carro" }).also {
                if (it is CarHeroView && look != null) it.setLook(look, liveAnimations, maxQuality)
            }
            p.isPane -> (paneFactory?.invoke(p) ?: HomePaneView(context)).also {
                if (it is HomePaneView && look != null) it.setPalette(look)
            }
            else -> {
                val card = host.create(p.ref, p.cells.span())
                if (card != null) {
                    try { host.setStyle(card, p.style()) } catch (_: Throwable) {}
                    card
                } else {
                    TextView(context).apply {
                        text = "Widget indisponível: ${p.ref}"
                        gravity = Gravity.CENTER
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTextColor(look?.textMuted ?: Color.GRAY)
                    }
                }
            }
        }
        v.tag = p.id
        return v
    }

    private fun rebuild() {
        val reuse = !forceNext
        forceNext = false
        val old = HashMap(views)
        val next = LinkedHashMap<String, View>()
        for (p in layoutModel.items) {
            val oldView = old.remove(p.id)
            val existing = if (reuse && oldView != null && existingMatches(oldView, p)) {
                oldView
            } else {
                if (oldView != null) releaseView(oldView)
                null
            }
            val v: View = if (existing != null) {
                if (existing is GlassCardView) {
                    try {
                        host.setSpan(existing, p.cells.span())
                        host.setStyle(existing, p.style())
                    } catch (_: Throwable) {}
                }
                existing.tag = p.id
                existing
            } else createView(p)
            next[p.id] = v
        }
        for ((_, v) in old) releaseView(v)
        // Drop children no longer in the layout.
        for (i in childCount - 1 downTo 0) {
            if (getChildAt(i) !in next.values) removeViewAt(i)
        }
        // Add new children; keep attached ones in place when the order still matches.
        var orderOk = childCount == next.size
        if (orderOk) {
            var i = 0
            for (v in next.values) {
                if (getChildAt(i++) !== v) { orderOk = false; break }
            }
        }
        if (!orderOk) {
            removeAllViews()
            for (v in next.values) addView(v)
        } else {
            for (v in next.values) if (v.parent == null) addView(v)
        }
        views.clear()
        views.putAll(next)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        applyHostUnit(w, h)
        computeGeometry(w.toFloat(), h.toFloat())
        for ((id, v) in views) {
            val r = rectById[id] ?: continue
            val bw = r.width().toInt().coerceAtLeast(1)
            val bh = r.height().toInt().coerceAtLeast(1)
            if (v is com.overdrive.app.overlay.glass.GlassWidgetView && v !is GlassCardView) {
                GlassHost.fit(v, bw, bh)
                v.measure(MeasureSpec.makeMeasureSpec(bw, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(bh, MeasureSpec.AT_MOST))
            } else {
                v.measure(MeasureSpec.makeMeasureSpec(bw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(bh, MeasureSpec.EXACTLY))
            }
        }
    }

    private fun computeGeometry(w: Float, h: Float) {
        placed.clear(); rectById.clear()
        val cols = layoutModel.cols ?: FloatArray(12) { 1f }
        val rows = layoutModel.rows ?: FloatArray(6) { 1f }
        val totalC = cols.sum().takeIf { it > 0f } ?: 1f
        val totalR = rows.sum().takeIf { it > 0f } ?: 1f
        val colX = FloatArray(13)
        var acc = 0f
        for (i in cols.indices) { colX[i] = acc / totalC * w; acc += cols[i] }
        colX[cols.size] = w
        val rowY = FloatArray(7)
        acc = 0f
        for (i in rows.indices) { rowY[i] = acc / totalR * h; acc += rows[i] }
        rowY[rows.size] = h
        val g = gap
        for (p in layoutModel.items) {
            val c = p.cells
            val c0 = c.col.coerceIn(0, 12); val c1 = c.endCol.coerceIn(c0, 12)
            val r0 = c.row.coerceIn(0, 6); val r1 = c.endRow.coerceIn(r0, 6)
            val left = colX[c0] + g / 2f
            val top = rowY[r0] + g / 2f
            val right = colX[c1] - g / 2f
            val bottom = rowY[r1] - g / 2f
            rectById[p.id] = RectF(left, top, right.coerceAtLeast(left + 1f), bottom.coerceAtLeast(top + 1f))
        }
    }

    private fun cellRect(c: Cells): RectF {
        val w = width.toFloat(); val h = height.toFloat()
        val cols = layoutModel.cols ?: FloatArray(12) { 1f }
        val rows = layoutModel.rows ?: FloatArray(6) { 1f }
        val totalC = cols.sum().takeIf { it > 0f } ?: 1f
        val totalR = rows.sum().takeIf { it > 0f } ?: 1f
        fun x(at: Int): Float {
            var sum = 0f
            for (i in 0 until at.coerceIn(0, cols.size)) sum += cols[i]
            return sum / totalC * w
        }
        fun y(at: Int): Float {
            var sum = 0f
            for (i in 0 until at.coerceIn(0, rows.size)) sum += rows[i]
            return sum / totalR * h
        }
        return RectF(x(c.col), y(c.row), x(c.endCol), y(c.endRow))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        computeGeometry((r - l).toFloat(), (b - t).toFloat())
        val pt = Point()
        for ((id, v) in views) {
            val box = rectById[id] ?: continue
            if (v is com.overdrive.app.overlay.glass.GlassWidgetView && v !is GlassCardView) {
                val bw = box.width().toInt().coerceAtLeast(1)
                val bh = box.height().toInt().coerceAtLeast(1)
                GlassHost.place(v, bw, bh, pt)
                val mw = v.measuredWidth; val mh = v.measuredHeight
                val x = box.left.toInt() + pt.x
                val y = box.top.toInt() + pt.y
                v.layout(x, y, x + mw, y + mh)
            } else {
                v.layout(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
            }
        }
    }

    // ── edit gestures & drawing ─────────────────────────────────────────────────────────────────────────────

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (editMode) return true
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val p = placementAt(ev.x, ev.y)
            if (p == null) {
                downX = ev.x; downY = ev.y; downTime = android.os.SystemClock.uptimeMillis()
                pressedId = null
                if (longPressEdit) postDelayed(emptyLongPress, 650L)
            }
        } else if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
            if (Math.abs(ev.x - downX) > touchSlop || Math.abs(ev.y - downY) > touchSlop) removeCallbacks(emptyLongPress)
        } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(emptyLongPress)
        }
        return false
    }

    private val emptyLongPress = Runnable {
        if (!editMode && longPressEdit) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onEditEnter?.invoke()
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!editMode) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) removeCallbacks(emptyLongPress)
            return true
        }
        onEditTouch?.invoke()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; downTime = android.os.SystemClock.uptimeMillis()
                val p = placementAt(ev.x, ev.y)
                pressedId = p?.id
                selectedId = p?.id
                dragging = false; dragTarget = null; dragStartCells = null
                onEditSelect?.invoke(p)
                if (p != null) {
                    postDelayed(longPressRunnable, 550L)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val id = pressedId
                if (id == null) return true
                val dx = ev.x - downX; val dy = ev.y - downY
                if (!dragging && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                    dragging = true
                    removeCallbacks(longPressRunnable)
                    val p = layoutModel.find(id)
                    dragStartCells = p?.cells
                    val start = cellAt(downX, downY)
                    dragStartCol = start.first; dragStartRow = start.second
                    onEditSelect?.invoke(p)
                }
                if (dragging) {
                    val cur = cellAt(ev.x, ev.y)
                    val p = layoutModel.find(id) ?: return true
                    val dc = cur.first - dragStartCol
                    val dr = cur.second - dragStartRow
                    val nc = (p.cells.col + dc).coerceIn(0, 12 - p.cells.w)
                    val nr = (p.cells.row + dr).coerceIn(0, 6 - p.cells.h)
                    val target = Cells(nc, nr, p.cells.w, p.cells.h)
                    dragTarget = if (layoutModel.canPlace(target, id)) target else null
                    val v = views[id]
                    if (v != null) {
                        v.translationX = dx
                        v.translationY = dy
                        v.alpha = 0.85f
                        v.bringToFront()
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                val id = pressedId
                val wasDragging = dragging
                val target = dragTarget
                if (id != null) {
                    val v = views[id]
                    if (v != null) {
                        v.translationX = 0f; v.translationY = 0f; v.alpha = 1f
                    }
                }
                if (wasDragging && id != null && target != null && ev.actionMasked == MotionEvent.ACTION_UP) {
                    val p = layoutModel.find(id)
                    if (p != null) onEditMove?.invoke(p, target)
                }
                dragging = false; dragTarget = null; dragStartCells = null
                invalidate()
                return true
            }
        }
        return true
    }

    fun selectPlacement(id: String?) {
        selectedId = id
        invalidate()
    }

    fun placementAt(x: Float, y: Float): Placement? {
        for (p in layoutModel.items) {
            val r = rectById[p.id] ?: continue
            if (r.contains(x, y)) return p
        }
        return null
    }

    private fun cellAt(x: Float, y: Float): Pair<Int, Int> {
        val w = width.coerceAtLeast(1).toFloat(); val h = height.coerceAtLeast(1).toFloat()
        val cols = layoutModel.cols ?: FloatArray(12) { 1f }
        val rows = layoutModel.rows ?: FloatArray(6) { 1f }
        val totalC = cols.sum().takeIf { it > 0f } ?: 1f
        val totalR = rows.sum().takeIf { it > 0f } ?: 1f
        var acc = 0f; var col = cols.size - 1
        for (i in cols.indices) { acc += cols[i] / totalC * w; if (x < acc) { col = i; break } }
        acc = 0f; var row = rows.size - 1
        for (i in rows.indices) { acc += rows[i] / totalR * h; if (y < acc) { row = i; break } }
        return col.coerceIn(0, 11) to row.coerceIn(0, 5)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (editMode && look != null) {
            val p = look!!
            // grid lines
            val w = width.toFloat(); val h = height.toFloat()
            val cols = layoutModel.cols ?: FloatArray(12) { 1f }
            val rows = layoutModel.rows ?: FloatArray(6) { 1f }
            val totalC = cols.sum().takeIf { it > 0f } ?: 1f
            val totalR = rows.sum().takeIf { it > 0f } ?: 1f
            gridPaint.color = LookResolver.withAlpha(p.text, 0.10f)
            gridPaint.strokeWidth = 1f * density
            var acc = 0f
            for (c in cols) { acc += c; val x = acc / totalC * w; canvas.drawLine(x, 0f, x, h, gridPaint) }
            acc = 0f
            for (r in rows) { acc += r; val y = acc / totalR * h; canvas.drawLine(0f, y, w, y, gridPaint) }
            val selected = selectedId?.let { layoutModel.find(it) }
            if (selected != null) {
                val rect = rectById[selected.id]
                if (rect != null) {
                    selectPaint.color = p.accent
                    selectPaint.strokeWidth = 2.2f * density
                    canvas.drawRoundRect(rect, 14f * density, 14f * density, selectPaint)
                }
            }
            val target = dragTarget
            if (target != null) {
                val r = cellRect(target)
                fillPaint.color = LookResolver.withAlpha(p.accent, 0.16f)
                canvas.drawRoundRect(r, 14f * density, 14f * density, fillPaint)
                selectPaint.color = p.accent
                selectPaint.strokeWidth = 2.4f * density
                canvas.drawRoundRect(r, 14f * density, 14f * density, selectPaint)
            }
        }
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressRunnable)
        removeCallbacks(emptyLongPress)
        super.onDetachedFromWindow()
    }
}

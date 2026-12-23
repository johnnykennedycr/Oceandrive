package com.overdrive.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import com.overdrive.rails.VehicleSnapshot
import com.overdrive.rails.bar.HomeStatus
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class BarHit(
    val rect: RectF,
    val key: String,
    val action: () -> Unit,
    val longAction: (() -> Unit)? = null
)

interface BarActions {
    fun nav(action: String)
    fun navLong(action: String)
    fun dock(entry: String)
    fun dockLong(entry: String)
    fun mode()
    fun climate(action: String)
    fun openClimate()
}

interface SheetActions {
    fun close()
    fun command(cmd: com.overdrive.rails.VehicleCommand)
}

interface TopActions {
    fun openPage(page: String)
    fun openEditor()
    fun toggleRadio(radio: String)
    fun openWifiPicker()
    fun openAssistant()
    fun openApp(pkg: String)
}

/** One open-app tab for the centre of the top band, most recent first. */
class TopAppTab(
    val pkg: String,
    val label: String,
    val icon: Drawable?,
    val foreground: Boolean
)

/** Canvas renderer for the bottom bar drawn into core's system surface. */
object SystemBarPainter {

    private class Dim(val dpi: Int, val fontScale: Float) {
        val d: Float get() = dpi / 160f
        val sp: Float get() = dpi / 160f * fontScale
        fun dp(v: Float): Float = v * d
    }

    private fun paint(sizeSp: Float, color: Int, bold: Boolean, dim: Dim, align: Paint.Align = Paint.Align.LEFT): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = sizeSp * dim.sp
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            textAlign = align
        }

    private fun fill(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    private fun stroke(color: Int, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        this.color = color
        strokeWidth = width
    }

    private fun drawKeyBg(c: Canvas, rect: RectF, fillColor: Int, strokeColor: Int, radius: Float, pressed: Boolean, look: ResolvedLook) {
        val f = fill(if (pressed) LookResolver.withAlpha(look.accent, 0.24f) else fillColor)
        c.drawRoundRect(rect, radius, radius, f)
        val s = stroke(if (pressed) LookResolver.withAlpha(look.accent, 0.65f) else strokeColor, 1f)
        c.drawRoundRect(rect, radius, radius, s)
    }

    private fun drawDrawable(c: Canvas, d: Drawable, rect: RectF, tint: Int?) {
        try {
            val dr = d.mutate()
            if (tint != null) dr.colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN) else dr.clearColorFilter()
            dr.setBounds(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
            dr.draw(c)
        } catch (_: Throwable) {}
    }

    private fun centeredBaseline(p: Paint, cy: Float): Float {
        val fm = p.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2f
    }

    private fun drawTwoLine(c: Canvas, line1: String, line2: String, cx: Float, cy: Float, p: Paint) {
        val fm = p.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 0.95f
        val top = cy - lineH
        p.textAlign = Paint.Align.CENTER
        c.drawText(line1, cx, top - fm.ascent, p)
        c.drawText(line2, cx, top + lineH - fm.ascent, p)
        p.textAlign = Paint.Align.LEFT
    }

    private fun iconRes(action: String): Int? = when (action) {
        "back" -> R.drawable.ic_back
        "home" -> R.drawable.ic_home
        "drawer", "apps" -> R.drawable.ic_apps
        "settings" -> R.drawable.ic_settings
        else -> null
    }

    private fun navGlyph(action: String): String? = when (action) {
        "recents" -> "\u25A3"
        "split" -> "\u25AB"
        "screen_off", "screenoff" -> "\u23FB"
        "rotate" -> "\u21BB"
        else -> null
    }

    private fun normalizeDock(e: String): String = when (e) {
        "maps" -> "role:maps"
        "music" -> "role:media"
        "camera" -> "role:cameras"
        "phone" -> "role:phone"
        "overdrive" -> "od"
        else -> e
    }

    private fun dockTint(entry: String, look: ResolvedLook): Int = when (entry) {
        "role:maps" -> LookResolver.withAlpha(0xFF2FB39A.toInt(), if (look.night) 0.95f else 0.90f)
        "role:media" -> LookResolver.withAlpha(0xFFFF6B6B.toInt(), if (look.night) 0.92f else 0.90f)
        "role:phone" -> LookResolver.withAlpha(0xFF2F8FFF.toInt(), if (look.night) 0.92f else 0.90f)
        "role:cameras" -> LookResolver.withAlpha(0xFF3F7CFF.toInt(), if (look.night) 0.92f else 0.90f)
        "od" -> LookResolver.withAlpha(0xFFF2F5F7.toInt(), 0.95f)
        else -> LookResolver.chipFill(look, 0.65f)
    }

    fun drawBar(
        c: Canvas,
        w: Int,
        h: Int,
        dpi: Int,
        fontScale: Float,
        context: Context,
        look: ResolvedLook,
        cfg: BarConfig,
        snap: VehicleSnapshot?,
        rightHandDrive: Boolean,
        dockResolver: (String) -> Pair<Drawable?, String?>,
        pressedKey: String?,
        hits: MutableList<BarHit>,
        actions: BarActions
    ) {
        if (w <= 0 || h <= 0) return
        val dim = Dim(dpi, fontScale)
        val d = dim.d
        val wf = w.toFloat()
        val hf = h.toFloat()

        // Opaque themed backing across the whole band: BYD's parked bar underneath stays hidden.
        val bg = LinearGradient(0f, 0f, 0f, hf, look.bgTop, look.bgBottom, Shader.TileMode.CLAMP)
        val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; shader = bg }
        c.drawRect(0f, 0f, wf, hf, bgP)
        // Hairline divider along the top of the band.
        c.drawRect(0f, 0f, wf, 1f, fill(LookResolver.withAlpha(look.text, 0.07f)))

        val scale = when (cfg.size) {
            "s" -> 0.88f
            "l" -> 1.14f
            else -> 1f
        }
        val largeKey = cfg.size == "l"
        // The band this bar is designed for (key + margins, as the spec sizes it) and how much of
        // it the surface actually has: over a phone projection app the band is BYD's own bar's
        // height (compactBand), shorter than the design, so margins, fonts and icon insets shrink
        // with it instead of overflowing the pill. At the design height fit is 1 and nothing moves.
        val designKeyDp = (42f * scale).toInt().coerceAtLeast(32).toFloat()
        val fit = (hf / d / (designKeyDp + 20f)).coerceIn(0.6f, 1f)

        val side = d * 14f
        val bottomMargin = d * 8f * fit
        val pill = RectF(side, 0f, wf - side, hf - bottomMargin)
        if (pill.width() <= 4f || pill.height() <= 4f) return
        val pillRadius = d * 22f * fit
        val pillFill = fill(look.panel)
        // soft shadow under the pill
        val shadow = fill(0x33000000)
        c.drawRoundRect(RectF(pill.left, pill.top + d * 1.5f * fit, pill.right, pill.bottom + d * 2f * fit), pillRadius, pillRadius, shadow)
        c.drawRoundRect(pill, pillRadius, pillRadius, pillFill)
        c.drawRoundRect(pill, pillRadius, pillRadius, stroke(LookResolver.withAlpha(look.text, 0.10f), max(1f, d)))

        val padH = d * 8f
        val padV = d * 6f * fit
        val content = RectF(pill.left + padH, pill.top + padV, pill.right - padH, pill.bottom - padV)
        val key = min(d * designKeyDp, content.height()).coerceAtLeast(8f)
        // Icon insets follow the key they sit in, so a compact key keeps a proportional icon.
        val keyFit = (key / (d * designKeyDp)).coerceIn(0.5f, 1f)
        val cy = content.centerY()

        val navOnLeft = when (cfg.navSide) {
            "right" -> false
            "left" -> true
            else -> !rightHandDrive
        }

        // ── climate items measured first so the dock can sit in the gap ─────────────────────────────────────────
        data class CItem(
            val width: Float,
            val key: String,
            val draw: (Canvas, RectF, Boolean) -> Unit
        )
        val climateItems = ArrayList<CItem>()
        val tempValPaint = paint((if (largeKey) 22f else 20f) * fit, look.text, true, dim, Paint.Align.CENTER)
        val chevPaint = paint((if (largeKey) 29f else 27f) * fit, look.textMuted, true, dim, Paint.Align.CENTER)
        val chevW = max(d * 30f, chevPaint.measureText("\u2039") + d * 12f)
        val valPad = d * 5f

        fun tempDeci(v: Float): String = if (v.isNaN()) "--\u00B0" else String.format(Locale.US, "%.1f\u00B0", v)

        val powerOn = snap?.climateOn == VehicleSnapshot.YES
        climateItems.add(CItem(key, "climate:power") { cv, rect, pressed ->
            drawKeyBg(cv, rect,
                if (powerOn) LookResolver.withAlpha(look.accent, 0.18f) else LookResolver.chipFill(look, 0.55f),
                if (powerOn) LookResolver.withAlpha(look.accent, 0.55f) else LookResolver.withAlpha(look.text, 0.07f),
                if (key >= d * 47f) d * 15f * fit else d * 13f * fit, pressed, look)
            val icon = context.getDrawable(R.drawable.ic_power)
            if (icon != null) {
                val in1 = d * 10f * keyFit
                drawDrawable(cv, icon, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1),
                    if (powerOn) look.accent else look.textMuted)
            } else {
                val p = paint(15f * fit, if (powerOn) look.accent else look.textMuted, true, dim, Paint.Align.CENTER)
                cv.drawText("\u23FB", rect.centerX(), centeredBaseline(p, cy), p)
            }
            hits.add(BarHit(RectF(rect), "climate:power", { actions.climate("power") }, { actions.openClimate() }))
        })

        fun addTempItem(isDriver: Boolean) {
            val value = tempDeci(if (isDriver) snap?.driverTempC ?: Float.NaN else snap?.passengerTempC ?: Float.NaN)
            val valueW = max(d * 50f, tempValPaint.measureText(value) + valPad)
            val width = chevW * 2f + valueW
            val down = if (isDriver) "temp_driver_down" else "temp_pass_down"
            val up = if (isDriver) "temp_driver_up" else "temp_pass_up"
            climateItems.add(CItem(width, "temp:$down") { cv, rect, pressed ->
                drawKeyBg(cv, rect, LookResolver.chipFill(look, 0.40f), LookResolver.withAlpha(look.text, 0.06f), d * 13f * fit, pressed, look)
                val lc = RectF(rect.left, rect.top, rect.left + chevW, rect.bottom)
                val rc = RectF(rect.right - chevW, rect.top, rect.right, rect.bottom)
                cv.drawText("\u2039", lc.centerX(), centeredBaseline(chevPaint, lc.centerY()), chevPaint)
                cv.drawText("\u203A", rc.centerX(), centeredBaseline(chevPaint, rc.centerY()), chevPaint)
                cv.drawText(value, rect.centerX(), centeredBaseline(tempValPaint, cy), tempValPaint)
                hits.add(BarHit(RectF(lc), "climate:$down", { actions.climate(down) }))
                hits.add(BarHit(RectF(rc), "climate:$up", { actions.climate(up) }))
                hits.add(BarHit(RectF(rect.left + chevW, rect.top, rect.right - chevW, rect.bottom), "climate:open_temp", { actions.openClimate() }))
            })
        }
        addTempItem(true)

        fun addFanItem() {
            val fanOn = snap?.climateOn == VehicleSnapshot.YES
            val fanText = when {
                snap == null || snap.fanLevel == VehicleSnapshot.UNKNOWN -> "--"
                else -> snap.fanLevel.toString()
            }
            val iconSize = (if (largeKey) d * 24f else d * 22f) * fit
            val iconGap = d * 4f
            val numW = tempValPaint.measureText(fanText)
            val valueW = max(d * 50f, iconSize + iconGap + numW + valPad)
            val width = chevW * 2f + valueW
            val color = if (fanOn) look.accent else look.text
            climateItems.add(CItem(width, "climate:fan_up") { cv, rect, pressed ->
                drawKeyBg(cv, rect, LookResolver.chipFill(look, 0.40f), LookResolver.withAlpha(look.text, 0.06f), d * 13f * fit, pressed, look)
                val lc = RectF(rect.left, rect.top, rect.left + chevW, rect.bottom)
                val rc = RectF(rect.right - chevW, rect.top, rect.right, rect.bottom)
                cv.drawText("\u2039", lc.centerX(), centeredBaseline(chevPaint, lc.centerY()), chevPaint)
                cv.drawText("\u203A", rc.centerX(), centeredBaseline(chevPaint, rc.centerY()), chevPaint)
                val contentW = iconSize + iconGap + numW
                val startX = rect.centerX() - contentW / 2f
                val top = cy - iconSize / 2f
                val icon = context.getDrawable(R.drawable.ic_fan)
                if (icon != null) drawDrawable(cv, icon, RectF(startX, top, startX + iconSize, top + iconSize), color)
                val p = paint((if (largeKey) 22f else 20f) * fit, color, true, dim, Paint.Align.LEFT)
                cv.drawText(fanText, startX + iconSize + iconGap, centeredBaseline(p, cy), p)
                hits.add(BarHit(RectF(lc), "climate:fan_down", { actions.climate("fan_down") }))
                hits.add(BarHit(RectF(rc), "climate:fan_up", { actions.climate("fan_up") }))
                hits.add(BarHit(RectF(rect.left + chevW, rect.top, rect.right - chevW, rect.bottom), "climate:open_fan", { actions.openClimate() }))
            })
        }

        addFanItem()

        val profile = cfg.climate
        // Recirculation takes the old front-defrost ("Def") slot; defrost stays in the climate sheet.
        if (profile != "minimal") {
            val recOn = snap?.recirc == VehicleSnapshot.YES
            climateItems.add(CItem(key, "climate:recirc") { cv, rect, pressed ->
                drawKeyBg(cv, rect,
                    if (recOn) LookResolver.withAlpha(look.accent, 0.18f) else LookResolver.chipFill(look, 0.55f),
                    if (recOn) LookResolver.withAlpha(look.accent, 0.55f) else LookResolver.withAlpha(look.text, 0.07f),
                    if (key >= d * 47f) d * 15f * fit else d * 13f * fit, pressed, look)
                val icon = context.getDrawable(R.drawable.ic_recirc)
                if (icon != null) {
                    val in1 = d * 9f * keyFit
                    drawDrawable(cv, icon, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1),
                        if (recOn) look.accent else look.text)
                } else {
                    val p = paint(10f * fit, if (recOn) look.accent else look.textMuted, true, dim, Paint.Align.CENTER)
                    cv.drawText("Rec", rect.centerX(), centeredBaseline(p, cy), p)
                }
                hits.add(BarHit(RectF(rect), "climate:recirc", { actions.climate("recirc") }, { actions.openClimate() }))
            })
        }
        if (profile == "full") {
            val rearDef = snap?.defrostRear == VehicleSnapshot.YES
            climateItems.add(CItem(key, "climate:defrost_rear") { cv, rect, pressed ->
                drawKeyBg(cv, rect,
                    if (rearDef) LookResolver.withAlpha(look.accent, 0.18f) else LookResolver.chipFill(look, 0.55f),
                    if (rearDef) LookResolver.withAlpha(look.accent, 0.55f) else LookResolver.withAlpha(look.text, 0.07f),
                    if (key >= d * 47f) d * 15f * fit else d * 13f * fit, pressed, look)
                val p = paint(11f * fit, if (rearDef) look.accent else look.textMuted, true, dim, Paint.Align.CENTER)
                cv.drawText("Rear", rect.centerX(), centeredBaseline(p, cy), p)
                hits.add(BarHit(RectF(rect), "climate:defrost_rear", { actions.climate("defrost_rear") }, { actions.openClimate() }))
            })
        }
        val zones = when (cfg.zones) {
            "dual" -> 2
            "single" -> 1
            else -> if (snap != null && snap.climateZones == 2) 2 else 1
        }
        val dual = zones == 2 && profile != "minimal"
        if (dual) addTempItem(false)

        val climGap = d * 5f
        val climateW = climateItems.sumOf { it.width.toDouble() }.toFloat() + max(0, climateItems.size - 1) * climGap

        // ── nav row ─────────────────────────────────────────────────────────────────────────────────────────────
        val nav = cfg.nav.take(6)
        val navGap = d * 4f
        val navW = if (nav.isEmpty()) 0f else nav.size * key + (nav.size - 1) * navGap

        // ── dock row ────────────────────────────────────────────────────────────────────────────────────────────
        val dock = cfg.dock.take(10).map { normalizeDock(it) }
        val dockGap = d * 5f
        val modeW = if (cfg.enabled) key else 0f
        val dockW = if (dock.isEmpty()) modeW else dock.size * key + (dock.size - 1) * dockGap + d * 4f + modeW

        val navX = if (navOnLeft) content.left else content.right - navW
        val climX = if (navOnLeft) content.right - climateW else content.left
        val dockAreaL = if (navOnLeft) navX + navW else climX + climateW
        val dockAreaR = if (navOnLeft) climX else navX
        val dockX = dockAreaL + max(0f, (dockAreaR - dockAreaL - dockW) / 2f)

        // draw decks
        var nx = navX
        for (action in nav) {
            val rect = RectF(nx, cy - key / 2f, nx + key, cy + key / 2f)
            val hitKey = "nav:$action"
            drawKeyBg(c, rect, LookResolver.chipFill(look, 0.55f), LookResolver.withAlpha(look.text, 0.07f),
                if (key >= d * 47f) d * 15f * fit else d * 13f * fit, pressedKey == hitKey, look)
            val glyph = navGlyph(action)
            if (glyph != null) {
                val p = paint(20f * fit, look.text, true, dim, Paint.Align.CENTER)
                c.drawText(glyph, rect.centerX(), centeredBaseline(p, rect.centerY()), p)
            } else {
                val res = iconRes(action)
                if (res != null) {
                    val dr = context.getDrawable(res)
                    if (dr != null) {
                        val in1 = d * 11f * keyFit
                        val target = RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1)
                        drawDrawable(c, dr, target, look.text)
                    }
                }
            }
            val long: (() -> Unit)? = if (action == "drawer" || action == "apps" || action == "recents") {
                { actions.navLong(action) }
            } else null
            hits.add(BarHit(RectF(rect), hitKey, { actions.nav(action) }, long))
            nx += key + navGap
        }

        var dx = dockX
        val tileRadius = (if (largeKey) d * 15f else d * 13f) * fit
        for (rawEntry in dock) {
            val rect = RectF(dx, cy - key / 2f, dx + key, cy + key / 2f)
            val hitKey = "dock:$rawEntry"
            drawKeyBg(c, rect, dockTint(rawEntry, look), LookResolver.withAlpha(0xFFFFFFFF.toInt(), 0.12f), tileRadius, pressedKey == hitKey, look)
            val (dr, _) = dockResolver(rawEntry)
            val drawer = rawEntry == "drawer" || rawEntry == "apps"
            if (drawer) {
                val icon = dr ?: context.getDrawable(R.drawable.ic_apps)
                if (icon != null) {
                    val in1 = d * 11f * keyFit
                    drawDrawable(c, icon, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1), look.text)
                }
            } else if (dr != null) {
                val in1 = d * 9f * keyFit
                drawDrawable(c, dr, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1), null)
            } else {
                val isOd = rawEntry == "od" || rawEntry == "overdrive"
                val icon = context.getDrawable(if (isOd) R.drawable.ic_overdrive else R.drawable.ic_apps)
                if (icon != null) {
                    val in1 = (if (isOd) d * 9f else d * 11f) * keyFit
                    drawDrawable(c, icon, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1),
                        if (isOd) null else look.text)
                }
            }
            hits.add(BarHit(RectF(rect), hitKey, { actions.dock(rawEntry) }, { actions.dockLong(rawEntry) }))
            dx += key + dockGap
        }
        if (cfg.enabled) {
            val mx = if (dock.isEmpty()) dockX else dockX + dock.size * (key + dockGap) + d * 4f - dockGap
            val rect = RectF(mx, cy - key / 2f, mx + key, cy + key / 2f)
            drawKeyBg(c, rect, LookResolver.withAlpha(look.accent, 0.18f), LookResolver.withAlpha(look.accent, 0.55f), tileRadius, pressedKey == "mode", look)
            val p = paint(18f * fit, look.accent, true, dim, Paint.Align.CENTER)
            c.drawText("\u2726", rect.centerX(), centeredBaseline(p, rect.centerY()), p)
            hits.add(BarHit(RectF(rect), "mode", { actions.mode() }))
        }

        var cx = climX
        for (item in climateItems) {
            val rect = RectF(cx, cy - key / 2f, cx + item.width, cy + key / 2f)
            item.draw(c, rect, pressedKey == item.key)
            cx += item.width + climGap
        }
    }

    /**
     * Top band over BYD's status bar on every app, in the owner's layout: on the left the AI
     * assistant (robot), a larger clock with the date below and the current place
     * (neighbourhood, city); in the centre tabs for the open apps, most recent first, the
     * foreground one highlighted; on the right Wi-Fi (tap opens the network picker) and 4G toggle, the outside
     * temperature (value only), and battery with the personalised range. Home status chips (trip)
     * ride after the place and are dropped first when space runs out, then the
     * place and the app tabs shrink; the left and right clusters always stay. A downward
     * swipe is handled by the controller (pull-down).
     */
    fun drawTop(
        c: Canvas,
        w: Int,
        h: Int,
        dpi: Int,
        fontScale: Float,
        context: Context,
        look: ResolvedLook,
        cfg: BarConfig,
        snap: VehicleSnapshot?,
        summary: JSONObject?,
        rightHandDrive: Boolean,
        homeStatus: HomeStatus,
        clock24: Boolean,
        miles: Boolean,
        calibratedRangeKm: Int?,
        wifiOn: Boolean,
        mobileOn: Boolean,
        openApps: List<TopAppTab>,
        pressedKey: String?,
        hits: MutableList<BarHit>,
        actions: TopActions
    ) {
        if (w <= 0 || h <= 0) return
        val dim = Dim(dpi, fontScale)
        val d = dim.d
        val wf = w.toFloat()
        val hf = h.toFloat()
        val bg = LinearGradient(0f, 0f, 0f, hf, look.bgTop, look.bgBottom, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, wf, hf, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; shader = bg })
        val hair = max(1f, d * 0.7f)
        c.drawRect(0f, hf - hair, wf, hf, fill(LookResolver.withAlpha(look.text, 0.10f)))

        val hdp = hf / d
        val s = (hdp / 27f).coerceIn(0.76f, 1.10f)
        val padX = d * 10f
        val gap = d * 5f
        val cy = hf / 2f
        val chipH = (hf * 0.72f).coerceAtLeast(d * 16f).coerceAtMost(hf - d * 4f)
        val chipR = chipH / 2f
        val chipPad = d * 7f
        val innerW = (wf - padX * 2f).coerceAtLeast(0f)

        data class Item(
            val text: String,
            val color: Int,
            val bold: Boolean,
            val size: Float,
            val bg: Int?,
            val key: String,
            val priority: Int,
            val subText: String? = null,
            val subColor: Int = color,
            val subSize: Float = size * 0.68f,
            val icon: Drawable? = null,
            val iconTint: Int? = null,
            val action: (() -> Unit)?
        )

        val itemsLeft = ArrayList<Item>()
        val itemsRight = ArrayList<Item>()

        // Left cluster, left to right: AI assistant (robot), clock+date, place, status chips.
        itemsLeft.add(Item("", look.onAccent, true, 12.5f * s,
            LookResolver.withAlpha(look.accent, 0.90f), "top:assistant", 5,
            icon = context.getDrawable(R.drawable.ic_robot), iconTint = look.onAccent
        ) { actions.openAssistant() })

        val cal = Calendar.getInstance()
        val is24 = clock24
        val h12 = if (is24) cal.get(Calendar.HOUR_OF_DAY) else ((cal.get(Calendar.HOUR_OF_DAY) + 11) % 12 + 1)
        val minute = String.format(Locale.US, "%02d", cal.get(Calendar.MINUTE))
        val timeText = if (is24) String.format(Locale.US, "%02d:%s", h12, minute)
        else String.format(Locale.US, "%d:%s", h12, minute)
        val dateText = String.format(Locale.getDefault(), "%ta, %td %tb", cal, cal, cal)
        itemsLeft.add(Item(timeText, look.text, true, 18f * s, null,
            "top:clock", 5, dateText, look.textMuted, 10.5f * s) { actions.openEditor() })

        // Place is the daemon's reverse-geocode cache label: "district, city" when both resolve.
        // The daemon writes JSON null while unresolved, and optString renders that as the
        // literal text "null", so guard on isNull (and the literal, for older payloads).
        val env = summary?.optJSONObject("env")
        val place = if (env == null || env.isNull("place")) null
            else env.optString("place").takeIf { it.isNotBlank() && it != "null" }
        if (place != null) {
            val shortPlace = if (place.length > 30) place.take(29) + "\u2026" else place
            itemsLeft.add(Item(shortPlace, look.textMuted, false, 13.5f * s, null,
                "top:place", 2) { actions.openPage("vehicle") })
        }

        if (homeStatus.size() > 0) {
            for (i in 0 until homeStatus.size()) {
                val kind = homeStatus.kind(i)
                // Recording/mic chips stay off the top band by the owner's choice.
                if (kind == HomeStatus.KIND_REC || kind == HomeStatus.KIND_CLIP ||
                    kind == HomeStatus.KIND_MIC) continue
                val tone = homeStatus.tone(i)
                val color = when (tone) {
                    HomeStatus.TONE_LIVE -> 0xFF45D483.toInt()
                    HomeStatus.TONE_ARMED -> 0xFFF5B84A.toInt()
                    HomeStatus.TONE_FAULT -> look.danger
                    HomeStatus.TONE_SAVED -> 0xFF58B9FF.toInt()
                    else -> look.textMuted
                }
                val target = homeStatus.target(i) ?: when (kind) {
                    HomeStatus.KIND_REC, HomeStatus.KIND_CLIP -> "recordings"
                    HomeStatus.KIND_MIC -> "remote_communication"
                    HomeStatus.KIND_TRIP -> "trips"
                    else -> "dashboard"
                }
                itemsLeft.add(Item("\u25CF ${homeStatus.label(i)}", color, true, 13f * s,
                    LookResolver.chipFill(look, 0.35f), "top:chip$i", 1) { actions.openPage(target) })
            }
        }

        // Right cluster, left to right: Wi-Fi, 4G, outside temp, battery/range.
        val liveTone = 0xFF45D483.toInt()
        val wifiColor = if (wifiOn) liveTone else look.textMuted
        val wifiBg = if (wifiOn) LookResolver.withAlpha(liveTone, 0.22f) else LookResolver.chipFill(look, 0.35f)
        itemsRight.add(Item("Wi-Fi", wifiColor, true, 13.5f * s, wifiBg,
            "top:wifi", 5) { actions.openWifiPicker() })

        val mobileColor = if (mobileOn) liveTone else look.textMuted
        val mobileBg = if (mobileOn) LookResolver.withAlpha(liveTone, 0.22f) else LookResolver.chipFill(look, 0.35f)
        itemsRight.add(Item("4G", mobileColor, true, 13.5f * s, mobileBg,
            "top:cell", 5) { actions.toggleRadio("data") })

        val outside = snap?.outsideTempC?.takeIf { !it.isNaN() }
            ?: summary?.optJSONObject("env")?.optDouble("tempC", Double.NaN)?.takeIf { it.isFinite() }?.toFloat()
        if (outside != null) {
            itemsRight.add(Item(String.format(Locale.US, "%.0f\u00B0", outside), look.textMuted, false,
                13.5f * s, null, "top:temp_out", 4) { actions.openPage("weather") })
        }
        val soc = snap?.socPct?.takeIf { !it.isNaN() }?.roundToInt()
            ?: summary?.optJSONObject("range")?.optDouble("socPct", Double.NaN)?.takeIf { it.isFinite() }?.roundToInt()
        val rangeKm = calibratedRangeKm?.takeIf { it > 0 }
            ?: snap?.rangeKm?.takeIf { it != VehicleSnapshot.UNKNOWN && it > 0 }
            ?: summary?.optJSONObject("range")?.optDouble("totalKm", Double.NaN)?.takeIf { it.isFinite() && it > 0 }?.roundToInt()
        val charging = snap?.chargeState == VehicleSnapshot.CHARGE_CHARGING ||
            summary?.optJSONObject("charging")?.optBoolean("active") == true
        if (soc != null || rangeKm != null) {
            val sb = StringBuilder()
            if (charging) sb.append("\u26A1 ")
            if (soc != null) sb.append(soc).append('%') else sb.append("--%")
            if (rangeKm != null) {
                val dist = if (miles) (rangeKm * 0.621371f).roundToInt() else rangeKm
                sb.append(" \u00B7 ").append(dist).append(if (miles) " mi" else " km")
            }
            itemsRight.add(Item(sb.toString(), look.text, true, 14f * s,
                LookResolver.chipFill(look, 0.40f), "top:battery", 5) { actions.openPage("dashboard") })
        }

        val iconSize = chipH * 0.62f
        fun measure(it: Item): Float {
            val p = paint(it.size, it.color, it.bold, dim)
            var w = p.measureText(it.text)
            if (it.subText != null) {
                val sp = paint(it.subSize, it.subColor, false, dim)
                w = max(w, sp.measureText(it.subText))
            }
            if (it.icon != null) w += iconSize + if (it.text.isEmpty()) 0f else d * 4f
            val pad = if (it.bg != null) chipPad * 2f else d * 2f
            return w + pad
        }

        fun total(items: List<Item>): Float {
            var tw = 0f
            for (i in items.indices) {
                if (i > 0) tw += gap
                tw += measure(items[i])
            }
            return tw
        }

        // Centre tabs: icon + short label; as many as fit between the clusters.
        val tabPaint = paint(13.5f * s, look.text, true, dim)
        val tabIcon = chipH * 0.58f
        fun tabLabel(tab: TopAppTab, maxChars: Int): String =
            if (tab.label.length > maxChars) tab.label.take(maxChars - 1) + "\u2026" else tab.label
        fun tabWidth(tab: TopAppTab, maxChars: Int): Float =
            chipPad * 2f + tabIcon + d * 4f + tabPaint.measureText(tabLabel(tab, maxChars))

        fun tabsThatFit(avail: Float): Pair<List<TopAppTab>, Int> {
            for (maxChars in intArrayOf(14, 10, 7)) {
                val shown = ArrayList<TopAppTab>()
                var tw = 0f
                for (tab in openApps) {
                    val w = tabWidth(tab, maxChars) + if (shown.isEmpty()) 0f else gap
                    if (tw + w > avail) break
                    shown.add(tab)
                    tw += w
                }
                if (shown.size == openApps.size || maxChars == 7) return shown to maxChars
            }
            return emptyList<TopAppTab>() to 7
        }

        // Drop low-priority left items until the clusters plus at least a few tabs fit.
        while (total(itemsLeft) + total(itemsRight) > innerW) {
            var cand: Item? = null
            var idx = -1
            for (i in itemsLeft.indices) {
                val it = itemsLeft[i]
                if (it.priority < 4 && (cand == null || it.priority < cand.priority)) {
                    cand = it; idx = i
                }
            }
            if (cand == null) break
            itemsLeft.removeAt(idx)
        }

        fun drawItem(it: Item, left: Float, width: Float) {
            val rect = RectF(left, cy - chipH / 2f, left + width, cy + chipH / 2f)
            if (it.bg != null) {
                val bgPaint = fill(if (pressedKey == it.key) LookResolver.withAlpha(look.accent, 0.25f) else it.bg)
                c.drawRoundRect(rect, chipR, chipR, bgPaint)
            }
            var tx = left + if (it.bg != null) chipPad else d * 2f
            if (it.icon != null) {
                drawDrawable(c, it.icon,
                    RectF(tx, cy - iconSize / 2f, tx + iconSize, cy + iconSize / 2f), it.iconTint)
                tx += iconSize + if (it.text.isEmpty()) 0f else d * 4f
            }
            val p1 = paint(it.size, it.color, it.bold, dim)
            if (it.subText == null) {
                if (it.text.isNotEmpty()) c.drawText(it.text, tx, centeredBaseline(p1, cy), p1)
            } else {
                val p2 = paint(it.subSize, it.subColor, false, dim)
                val fm1 = p1.fontMetrics
                val fm2 = p2.fontMetrics
                val h1 = fm1.descent - fm1.ascent
                val h2 = fm2.descent - fm2.ascent
                val lineGap = d * 0.6f
                val top = cy - (h1 + lineGap + h2) / 2f
                c.drawText(it.text, tx, top - fm1.ascent, p1)
                c.drawText(it.subText, tx, top + h1 + lineGap - fm2.ascent, p2)
            }
            if (it.action != null) {
                hits.add(BarHit(RectF(left, 0f, left + width, hf), it.key, it.action, null))
            }
        }

        var x = padX
        for (it in itemsLeft) {
            val iw = measure(it)
            drawItem(it, x, iw)
            x += iw + gap
        }
        val leftEnd = x - gap

        var rx = wf - padX
        for (i in itemsRight.indices.reversed()) {
            val it = itemsRight[i]
            val iw = measure(it)
            val left = rx - iw
            if (left < padX) break
            drawItem(it, left, iw)
            rx -= iw + gap
        }
        val rightStart = rx + gap

        // Open-app tabs centred in the free space between the clusters.
        val avail = rightStart - leftEnd - gap * 2f
        if (avail > d * 60f && openApps.isNotEmpty()) {
            val (shown, maxChars) = tabsThatFit(avail)
            var tabsW = 0f
            for (i in shown.indices) {
                if (i > 0) tabsW += gap
                tabsW += tabWidth(shown[i], maxChars)
            }
            var tx = leftEnd + gap + max(0f, (avail - tabsW) / 2f)
            for (tab in shown) {
                val tw = tabWidth(tab, maxChars)
                val rect = RectF(tx, cy - chipH / 2f, tx + tw, cy + chipH / 2f)
                val key = "top:app:${tab.pkg}"
                val bgColor = when {
                    pressedKey == key -> LookResolver.withAlpha(look.accent, 0.30f)
                    tab.foreground -> LookResolver.withAlpha(look.accent, 0.22f)
                    else -> LookResolver.chipFill(look, 0.35f)
                }
                c.drawRoundRect(rect, chipR, chipR, fill(bgColor))
                if (tab.foreground) {
                    c.drawRoundRect(rect, chipR, chipR,
                        stroke(LookResolver.withAlpha(look.accent, 0.65f), max(1f, d)))
                }
                var ix = tx + chipPad
                if (tab.icon != null) {
                    drawDrawable(c, tab.icon,
                        RectF(ix, cy - tabIcon / 2f, ix + tabIcon, cy + tabIcon / 2f), null)
                }
                ix += tabIcon + d * 4f
                val lp = paint(13.5f * s, if (tab.foreground) look.text else look.textMuted, true, dim)
                c.drawText(tabLabel(tab, maxChars), ix, centeredBaseline(lp, cy), lp)
                val pkg = tab.pkg
                hits.add(BarHit(RectF(tx, 0f, tx + tw, hf), key, { actions.openApp(pkg) }, null))
                tx += tw + gap
            }
        }
    }
}

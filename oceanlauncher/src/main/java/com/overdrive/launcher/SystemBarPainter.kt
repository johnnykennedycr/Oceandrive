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
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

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

        val side = d * 14f
        val bottomMargin = d * 8f
        val pill = RectF(side, 0f, wf - side, hf - bottomMargin)
        if (pill.width() <= 4f || pill.height() <= 4f) return
        val pillRadius = d * 22f
        val pillFill = fill(look.panel)
        // soft shadow under the pill
        val shadow = fill(0x33000000)
        c.drawRoundRect(RectF(pill.left, pill.top + d * 1.5f, pill.right, pill.bottom + d * 2f), pillRadius, pillRadius, shadow)
        c.drawRoundRect(pill, pillRadius, pillRadius, pillFill)
        c.drawRoundRect(pill, pillRadius, pillRadius, stroke(LookResolver.withAlpha(look.text, 0.10f), max(1f, d)))

        val padH = d * 8f
        val padV = d * 6f
        val content = RectF(pill.left + padH, pill.top + padV, pill.right - padH, pill.bottom - padV)
        val scale = when (cfg.size) {
            "s" -> 0.88f
            "l" -> 1.14f
            else -> 1f
        }
        val largeKey = cfg.size == "l"
        val key = min(d * (42f * scale).toInt().coerceAtLeast(32).toFloat(), content.height()).coerceAtLeast(8f)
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
        val tempValPaint = paint(if (largeKey) 17f else 15f, look.text, true, dim, Paint.Align.CENTER)
        val chevPaint = paint(18f, look.textMuted, false, dim, Paint.Align.CENTER)
        val chevW = max(d * 20f, chevPaint.measureText("\u2039") + d * 10f)
        val valPad = d * 4f

        fun tempDeci(v: Float): String = if (v.isNaN()) "--\u00B0" else String.format(Locale.US, "%.1f\u00B0", v)

        fun addTempItem(isDriver: Boolean) {
            val value = tempDeci(if (isDriver) snap?.driverTempC ?: Float.NaN else snap?.passengerTempC ?: Float.NaN)
            val valueW = max(d * 44f, tempValPaint.measureText(value) + valPad)
            val width = chevW * 2f + valueW
            val down = if (isDriver) "temp_driver_down" else "temp_pass_down"
            val up = if (isDriver) "temp_driver_up" else "temp_pass_up"
            climateItems.add(CItem(width, "temp:$down") { cv, rect, pressed ->
                drawKeyBg(cv, rect, LookResolver.chipFill(look, 0.40f), LookResolver.withAlpha(look.text, 0.06f), d * 13f, false, look)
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
            val iconSize = if (largeKey) d * 20f else d * 18f
            val iconGap = d * 4f
            val numW = tempValPaint.measureText(fanText)
            val valueW = max(d * 44f, iconSize + iconGap + numW + valPad)
            val width = chevW * 2f + valueW
            val color = if (fanOn) look.accent else look.text
            climateItems.add(CItem(width, "climate:fan_up") { cv, rect, pressed ->
                drawKeyBg(cv, rect, LookResolver.chipFill(look, 0.40f), LookResolver.withAlpha(look.text, 0.06f), d * 13f, false, look)
                val lc = RectF(rect.left, rect.top, rect.left + chevW, rect.bottom)
                val rc = RectF(rect.right - chevW, rect.top, rect.right, rect.bottom)
                cv.drawText("\u2039", lc.centerX(), centeredBaseline(chevPaint, lc.centerY()), chevPaint)
                cv.drawText("\u203A", rc.centerX(), centeredBaseline(chevPaint, rc.centerY()), chevPaint)
                val contentW = iconSize + iconGap + numW
                val startX = rect.centerX() - contentW / 2f
                val top = cy - iconSize / 2f
                val icon = context.getDrawable(R.drawable.ic_fan)
                if (icon != null) drawDrawable(cv, icon, RectF(startX, top, startX + iconSize, top + iconSize), color)
                val p = paint(if (largeKey) 17f else 15f, color, true, dim, Paint.Align.LEFT)
                cv.drawText(fanText, startX + iconSize + iconGap, centeredBaseline(p, cy), p)
                hits.add(BarHit(RectF(lc), "climate:fan_down", { actions.climate("fan_down") }))
                hits.add(BarHit(RectF(rc), "climate:fan_up", { actions.climate("fan_up") }))
                hits.add(BarHit(RectF(rect.left + chevW, rect.top, rect.right - chevW, rect.bottom), "climate:open_fan", { actions.openClimate() }))
            })
        }

        addFanItem()

        val profile = cfg.climate
        if (profile != "minimal") {
            val defOn = snap?.defrostFront == VehicleSnapshot.YES
            climateItems.add(CItem(key, "climate:defrost_front") { cv, rect, pressed ->
                drawKeyBg(cv, rect,
                    if (defOn) LookResolver.withAlpha(look.accent, 0.18f) else LookResolver.chipFill(look, 0.55f),
                    if (defOn) LookResolver.withAlpha(look.accent, 0.55f) else LookResolver.withAlpha(look.text, 0.07f),
                    if (key >= d * 47f) d * 15f else d * 13f, pressed, look)
                val p = paint(9.5f, if (defOn) look.accent else look.textMuted, true, dim)
                drawTwoLine(cv, "Def", "\u25E2", rect.centerX(), cy, p)
                hits.add(BarHit(RectF(rect), "climate:defrost_front", { actions.climate("defrost_front") }, { actions.openClimate() }))
            })
        }
        if (profile == "full") {
            val recOn = snap?.recirc == VehicleSnapshot.YES
            climateItems.add(CItem(key, "climate:recirc") { cv, rect, pressed ->
                drawKeyBg(cv, rect,
                    if (recOn) LookResolver.withAlpha(look.accent, 0.18f) else LookResolver.chipFill(look, 0.55f),
                    if (recOn) LookResolver.withAlpha(look.accent, 0.55f) else LookResolver.withAlpha(look.text, 0.07f),
                    if (key >= d * 47f) d * 15f else d * 13f, pressed, look)
                val icon = context.getDrawable(R.drawable.ic_recirc)
                if (icon != null) {
                    val in1 = d * 9f
                    drawDrawable(cv, icon, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1),
                        if (recOn) look.accent else look.text)
                } else {
                    val p = paint(10f, if (recOn) look.accent else look.textMuted, true, dim, Paint.Align.CENTER)
                    cv.drawText("Rec", rect.centerX(), centeredBaseline(p, cy), p)
                }
                hits.add(BarHit(RectF(rect), "climate:recirc", { actions.climate("recirc") }, { actions.openClimate() }))
            })
            val rearDef = snap?.defrostRear == VehicleSnapshot.YES
            climateItems.add(CItem(key, "climate:defrost_rear") { cv, rect, pressed ->
                drawKeyBg(cv, rect,
                    if (rearDef) LookResolver.withAlpha(look.accent, 0.18f) else LookResolver.chipFill(look, 0.55f),
                    if (rearDef) LookResolver.withAlpha(look.accent, 0.55f) else LookResolver.withAlpha(look.text, 0.07f),
                    if (key >= d * 47f) d * 15f else d * 13f, pressed, look)
                val p = paint(9.5f, if (rearDef) look.accent else look.textMuted, true, dim, Paint.Align.CENTER)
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
                if (key >= d * 47f) d * 15f else d * 13f, pressedKey == hitKey, look)
            val glyph = navGlyph(action)
            if (glyph != null) {
                val p = paint(18f, look.text, true, dim, Paint.Align.CENTER)
                c.drawText(glyph, rect.centerX(), centeredBaseline(p, rect.centerY()), p)
            } else {
                val res = iconRes(action)
                if (res != null) {
                    val dr = context.getDrawable(res)
                    if (dr != null) {
                        val in1 = d * 11f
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
        val tileRadius = if (largeKey) d * 15f else d * 13f
        for (rawEntry in dock) {
            val rect = RectF(dx, cy - key / 2f, dx + key, cy + key / 2f)
            val hitKey = "dock:$rawEntry"
            drawKeyBg(c, rect, dockTint(rawEntry, look), LookResolver.withAlpha(0xFFFFFFFF.toInt(), 0.12f), tileRadius, pressedKey == hitKey, look)
            val (dr, _) = dockResolver(rawEntry)
            val drawer = rawEntry == "drawer" || rawEntry == "apps"
            if (drawer) {
                val icon = dr ?: context.getDrawable(R.drawable.ic_apps)
                if (icon != null) {
                    val in1 = d * 11f
                    drawDrawable(c, icon, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1), look.text)
                }
            } else if (dr != null) {
                val in1 = d * 9f
                drawDrawable(c, dr, RectF(rect.left + in1, rect.top + in1, rect.right - in1, rect.bottom - in1), null)
            } else {
                val isOd = rawEntry == "od" || rawEntry == "overdrive"
                val icon = context.getDrawable(if (isOd) R.drawable.ic_overdrive else R.drawable.ic_apps)
                if (icon != null) {
                    val in1 = if (isOd) d * 9f else d * 11f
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
            val p = paint(16f, look.accent, true, dim, Paint.Align.CENTER)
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
}

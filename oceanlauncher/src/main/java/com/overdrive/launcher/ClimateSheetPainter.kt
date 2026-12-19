package com.overdrive.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import com.overdrive.rails.VehicleCommand
import com.overdrive.rails.VehicleSnapshot
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Canvas renderer for the expanded climate sheet (BarContract.SURFACE_SHEET) shown above any app. */
object ClimateSheetPainter {

    private class Dim(val u: Float, val fontScale: Float) {
        fun sp(v: Float): Float = v * u * fontScale
    }

    private fun paint(sizeSp: Float, color: Int, bold: Boolean, dim: Dim, align: Paint.Align = Paint.Align.LEFT): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = dim.sp(sizeSp)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            textAlign = align
        }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }
    private fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; this.color = color; strokeWidth = width
    }

    private fun baseY(p: Paint, cy: Float): Float {
        val fm = p.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2f
    }

    private fun flag(v: Int, default: Boolean = false) = when (v) {
        VehicleSnapshot.YES -> true
        VehicleSnapshot.NO -> false
        else -> default
    }
    private fun on(v: Int) = v == VehicleSnapshot.YES

    private fun drawIcon(c: Canvas, context: Context?, res: Int, rect: RectF, color: Int) {
        if (context == null) return
        try {
            val d = context.getDrawable(res) ?: return
            val dr: Drawable = d.mutate()
            dr.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            dr.setBounds(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
            dr.draw(c)
        } catch (_: Throwable) {}
    }

    fun drawSheet(
        c: Canvas,
        w: Int,
        h: Int,
        dpi: Int,
        fontScale: Float,
        context: Context?,
        look: ResolvedLook,
        snap: VehicleSnapshot?,
        cfg: BarConfig,
        pressedKey: String?,
        hits: MutableList<BarHit>,
        actions: SheetActions
    ) {
        if (w <= 0 || h <= 0) return
        val d = dpi / 160f
        val u = max(d, h / 900f)
        val dim = Dim(u, fontScale)
        val wf = w.toFloat()
        val hf = h.toFloat()
        val scrim = if (look.isLight) 0xCCEEF2F0.toInt() else 0xCC030807.toInt()
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        c.drawColor(scrim)
        hits.add(BarHit(RectF(0f, 0f, wf, hf), "sheet:scrim", { actions.close() }))

        val side = max(u * 26f, wf * 0.025f)
        val top = max(u * 20f, hf * 0.025f)
        val panel = RectF(side, top, wf - side, hf - top)
        val panelR = u * 26f
        c.drawRoundRect(panel, panelR, panelR, fill(look.panel))
        c.drawRoundRect(panel, panelR, panelR, stroke(look.panelStroke, max(1f, u)))
        hits.add(BarHit(RectF(panel), "sheet:panel", {}))

        val pad = u * 22f
        val innerL = panel.left + pad
        val innerR = panel.right - pad
        val innerT = panel.top + pad
        val innerB = panel.bottom - pad
        val innerW = innerR - innerL

        // header
        val headerH = u * 38f
        val titleP = paint(12f, look.textMuted, true, dim).apply { letterSpacing = 0.14f }
        val headerCy = innerT + headerH / 2f
        c.drawText("CLIMA", innerL, baseY(titleP, headerCy), titleP)
        var hx = innerL + titleP.measureText("CLIMA") + u * 12f

        val s = snap
        val climateOn = s != null && on(s.climateOn)
        val statusText = when {
            s == null -> "SEM DADOS"
            climateOn -> "LIGADO" + (if (on(s.climateAuto)) " \u00B7 AUTO" else "") + (if (on(s.sync)) " \u00B7 SYNC" else "")
            else -> "DESLIGADO"
        }
        val chipP = paint(10.5f, if (climateOn) look.accent else look.textMuted, true, dim, Paint.Align.CENTER)
        val chipW = chipP.measureText(statusText) + u * 20f
        val chipRect = RectF(hx, headerCy - u * 14f, hx + chipW, headerCy + u * 14f)
        val chipKey = "sheet:climate_toggle"
        c.drawRoundRect(chipRect, u * 14f, u * 14f,
            fill(if (pressedKey == chipKey) LookResolver.withAlpha(look.accent, 0.30f) else if (climateOn) look.accentSoft else look.chipBg))
        c.drawRoundRect(chipRect, u * 14f, u * 14f, stroke(LookResolver.withAlpha(if (climateOn) look.accent else look.text, 0.16f), max(1f, u)))
        c.drawText(statusText, chipRect.centerX(), baseY(chipP, chipRect.centerY()), chipP)
        hits.add(BarHit(RectF(chipRect), chipKey, {
            actions.command(if (climateOn) VehicleCommand(VehicleCommand.CLIMATE_OFF) else VehicleCommand.climateOn(Float.NaN))
        }))

        // Explicit power key beside the status chip: "Ligar" is highlighted while the climate is off.
        val powerLabel = if (climateOn) "Desligar" else "Ligar"
        val powP = paint(10.5f, if (climateOn) look.text else look.onAccent, true, dim, Paint.Align.CENTER)
        val powW = powP.measureText(powerLabel) + u * 24f
        val powRect = RectF(chipRect.right + u * 8f, chipRect.top, chipRect.right + u * 8f + powW, chipRect.bottom)
        val powKey = "sheet:power"
        val powPressed = pressedKey == powKey
        val powFill = when {
            powPressed -> LookResolver.withAlpha(if (climateOn) look.accent else look.text, 0.30f)
            climateOn -> look.chipBg
            else -> look.accent
        }
        c.drawRoundRect(powRect, u * 14f, u * 14f, fill(powFill))
        c.drawRoundRect(powRect, u * 14f, u * 14f, stroke(
            if (climateOn) LookResolver.withAlpha(look.text, 0.10f) else look.accent, max(1f, u)))
        c.drawText(powerLabel, powRect.centerX(), baseY(powP, powRect.centerY()), powP)
        hits.add(BarHit(RectF(powRect), powKey, {
            actions.command(if (climateOn) VehicleCommand(VehicleCommand.CLIMATE_OFF) else VehicleCommand.climateOn(Float.NaN))
        }))

        val closeP = paint(12f, look.text, true, dim, Paint.Align.CENTER)
        val closeW = closeP.measureText("Fechar") + u * 24f
        val closeRect = RectF(innerR - closeW, headerCy - u * 15f, innerR, headerCy + u * 15f)
        val closeKey = "sheet:close"
        c.drawRoundRect(closeRect, u * 12f, u * 12f,
            fill(if (pressedKey == closeKey) LookResolver.withAlpha(look.accent, 0.22f) else look.chipBg))
        c.drawRoundRect(closeRect, u * 12f, u * 12f, stroke(LookResolver.withAlpha(look.text, 0.08f), max(1f, u)))
        c.drawText("Fechar", closeRect.centerX(), baseY(closeP, closeRect.centerY()), closeP)
        hits.add(BarHit(RectF(closeRect), closeKey, { actions.close() }))

        val contentT = innerT + headerH + u * 8f
        val contentH = innerB - contentT
        if (contentH <= 20f) return
        val gap = u * 10f
        val usable = contentH - gap * 3f
        val h1 = usable * 0.30f
        val h2 = usable * 0.24f
        val h3 = usable * 0.14f
        val h4 = usable * 0.32f
        val y1 = contentT
        val y2 = y1 + h1 + gap
        val y3 = y2 + h2 + gap
        val y4 = y3 + h3 + gap

        val cardFill = LookResolver.chipFill(look, 0.58f)
        val cardStroke = LookResolver.withAlpha(look.text, 0.08f)
        val smallP = paint(9.5f, look.textMuted, true, dim).apply { letterSpacing = 0.10f }
        val labelP = paint(11f, look.text, true, dim)
        val pillP = paint(11f, look.textMuted, true, dim, Paint.Align.CENTER)

        fun card(rect: RectF) {
            c.drawRoundRect(rect, u * 18f, u * 18f, fill(cardFill))
            c.drawRoundRect(rect, u * 18f, u * 18f, stroke(cardStroke, max(1f, u)))
        }

        fun button(rect: RectF, label: String, active: Boolean, key: String, onClick: () -> Unit, activeColor: Int = look.accent, textSize: Float = 11f, iconRes: Int? = null) {
            val pressed = pressedKey == key
            val fillColor = when {
                pressed && active -> LookResolver.withAlpha(activeColor, 0.34f)
                pressed -> LookResolver.withAlpha(activeColor, 0.18f)
                active -> LookResolver.withAlpha(activeColor, 0.20f)
                else -> look.chipBg
            }
            val strokeColor = if (active) LookResolver.withAlpha(activeColor, 0.55f) else LookResolver.withAlpha(look.text, 0.07f)
            val radius = u * 12f
            c.drawRoundRect(rect, radius, radius, fill(fillColor))
            c.drawRoundRect(rect, radius, radius, stroke(strokeColor, max(1f, u)))
            if (iconRes != null) {
                val color = if (active) activeColor else look.text
                val size = min(rect.height() * 0.56f, rect.width() * 0.42f)
                drawIcon(c, context, iconRes,
                    RectF(rect.centerX() - size / 2f, rect.centerY() - size / 2f, rect.centerX() + size / 2f, rect.centerY() + size / 2f), color)
            } else {
                val p = paint(textSize, if (active) activeColor else look.text, active, dim, Paint.Align.CENTER)
                c.drawText(label, rect.centerX(), baseY(p, rect.centerY()), p)
            }
            hits.add(BarHit(RectF(rect), key, onClick))
        }

        fun tempText(v: Float): String = if (v.isNaN()) "--\u00B0" else String.format(Locale.US, "%.1f\u00B0", v)

        val zones = when (cfg.zones) {
            "dual" -> 2
            "single" -> 1
            else -> if (s != null && s.climateZones == 2) 2 else 1
        }
        val dual = zones == 2

        // ── row 1: temperature cards ─────────────────────────────────────────────────────────────────────────────
        val halfW = (innerW - gap) / 2f
        val tempCardL = RectF(innerL, y1, innerL + halfW, y1 + h1)
        val tempCardR = RectF(innerL + halfW + gap, y1, innerR, y1 + h1)
        card(tempCardL)
        card(tempCardR)

        fun tempCard(rect: RectF, title: String, temp: Float, zone: Int, isDriver: Boolean, enabled: Boolean) {
            val pTitle = paint(10f, look.textMuted, true, dim).apply { letterSpacing = 0.12f }
            c.drawText(title, rect.left + u * 18f, rect.top + u * 26f, pTitle)
            val pTemp = paint(34f, look.text, true, dim, Paint.Align.CENTER)
            val centreX = rect.centerX()
            val tempY = rect.top + rect.height() * 0.54f
            c.drawText(tempText(temp), centreX, baseY(pTemp, tempY), pTemp)
            if (enabled) {
                val btnW = u * 48f
                val btnH = u * 34f
                val btnY = rect.bottom - u * 16f - btnH
                val minus = RectF(centreX - btnW - u * 8f, btnY, centreX - u * 8f, btnY + btnH)
                val plus = RectF(centreX + u * 8f, btnY, centreX + u * 8f + btnW, btnY + btnH)
                val kMinus = if (isDriver) "sheet:temp_driver_down" else "sheet:temp_pass_down"
                val kPlus = if (isDriver) "sheet:temp_driver_up" else "sheet:temp_pass_up"
                button(minus, "\u2212", false, kMinus, {
                    actions.command(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = zone; it.floatArg = -1.0f })
                }, textSize = 17f)
                button(plus, "+", false, kPlus, {
                    actions.command(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = zone; it.floatArg = 1.0f })
                }, textSize = 17f)
            } else {
                val pInfo = paint(11f, look.textMuted, false, dim, Paint.Align.CENTER)
                c.drawText("Zona \u00FAnica", centreX, rect.bottom - u * 26f, pInfo)
            }
        }
        if (dual) {
            tempCard(tempCardL, "MOTORISTA", s?.driverTempC ?: Float.NaN, 1, true, true)
            tempCard(tempCardR, "PASSAGEIRO", s?.passengerTempC ?: Float.NaN, 2, false, true)
        } else {
            tempCard(tempCardL, "MOTORISTA", s?.driverTempC ?: Float.NaN, 0, true, true)
            // single-zone: right card shows cabin and main climate status
            val pTitle = paint(10f, look.textMuted, true, dim).apply { letterSpacing = 0.12f }
            c.drawText("CABINE", tempCardR.left + u * 18f, tempCardR.top + u * 26f, pTitle)
            val pTemp = paint(26f, look.text, true, dim, Paint.Align.CENTER)
            c.drawText(tempText(s?.cabinTempC ?: Float.NaN), tempCardR.centerX(), baseY(pTemp, tempCardR.top + tempCardR.height() * 0.48f), pTemp)
            val noteP = paint(11f, look.textMuted, false, dim, Paint.Align.CENTER)
            c.drawText(if (climateOn) "Clima ligado" else "Clima desligado", tempCardR.centerX(), tempCardR.bottom - u * 26f, noteP)
        }

        // ── row 2: fan + airflow ─────────────────────────────────────────────────────────────────────────────────
        val fanCard = RectF(innerL, y2, innerL + innerW * 0.38f, y2 + h2)
        val airCard = RectF(fanCard.right + gap, y2, innerR, y2 + h2)
        card(fanCard)
        card(airCard)

        c.drawText("VENTILA\u00C7\u00C3O", fanCard.left + u * 14f, fanCard.top + u * 23f, smallP)
        val fanLevel = s?.fanLevel ?: VehicleSnapshot.UNKNOWN
        val levelText = when { fanLevel == VehicleSnapshot.UNKNOWN -> "--"; fanLevel == 0 -> "Off"; else -> fanLevel.toString() }
        val lvlP = paint(11f, look.text, true, dim, Paint.Align.RIGHT)
        c.drawText(levelText, fanCard.right - u * 14f, fanCard.top + u * 23f, lvlP)
        val fanPad = u * 12f
        val fanCellGap = u * 5f
        val fanCellW = (fanCard.width() - fanPad * 2f - fanCellGap * 6f) / 7f
        val fanY = fanCard.top + u * 34f
        val fanH = max(u * 28f, fanCard.bottom - fanPad - fanY)
        for (i in 1..7) {
            val l = fanCard.left + fanPad + (i - 1) * (fanCellW + fanCellGap)
            val rect = RectF(l, fanY, l + fanCellW, fanY + fanH)
            val active = fanLevel == i
            val key = "sheet:fan_$i"
            button(rect, i.toString(), active, key, {
                actions.command(VehicleCommand(VehicleCommand.CLIMATE_SET_FAN).also { it.intArg = i })
            }, textSize = 11f)
        }

        c.drawText("FLUXO DE AR", airCard.left + u * 14f, airCard.top + u * 23f, smallP)
        val mode = s?.airDirection ?: VehicleSnapshot.UNKNOWN
        fun hasFace(m: Int) = m == 1 || m == 2 || m == 6 || m == 7
        fun hasFeet(m: Int) = m == 2 || m == 3 || m == 4 || m == 6
        fun hasScreen(m: Int) = m == 4 || m == 5 || m == 6 || m == 7
        fun toggleAirflow(face: Boolean, feet: Boolean, screen: Boolean) {
            val cur = if (mode in 1..7) mode else 1
            val nf = face xor hasFace(cur)
            val nft = feet xor hasFeet(cur)
            val nsc = screen xor hasScreen(cur)
            val next = when {
                nf && nft && nsc -> 6
                nf && nft -> 2
                nf && nsc -> 7
                nft && nsc -> 4
                nf -> 1
                nft -> 3
                nsc -> 5
                else -> 1
            }
            actions.command(VehicleCommand(VehicleCommand.CLIMATE_SET_AIRFLOW).also { it.intArg = next })
        }
        val airPad = u * 12f
        val airGap = u * 8f
        val airBtnW = (airCard.width() - airPad * 2f - airGap * 2f) / 3f
        val airY = airCard.top + u * 36f
        val airH = max(u * 30f, airCard.bottom - airPad - airY)
        val modeKnown = mode in 1..7
        val airBtn = listOf(
            Triple("Rosto", modeKnown && hasFace(mode)) { toggleAirflow(true, false, false) },
            Triple("P\u00E9s", modeKnown && hasFeet(mode)) { toggleAirflow(false, true, false) },
            Triple("Para-brisa", modeKnown && hasScreen(mode)) { toggleAirflow(false, false, true) }
        )
        for ((i, item) in airBtn.withIndex()) {
            val l = airCard.left + airPad + i * (airBtnW + airGap)
            val rect = RectF(l, airY, l + airBtnW, airY + airH)
            val (label, active, fn) = item
            button(rect, label, active, "sheet:air_$i", { fn() })
        }

        // ── row 3: climate toggles ────────────────────────────────────────────────────────────────────────────────
        val autoOn = s != null && on(s.climateAuto)
        val syncOn = s != null && on(s.sync)
        val fanOnly = s != null && on(s.ventOnly)
        val acOn = s != null && on(s.acCompressor) && !fanOnly
        val recircOn = s != null && on(s.recirc)
        val steeringOn = s != null && on(s.steeringHeat)
        data class Toggle(val label: String, val active: Boolean, val key: String, val iconRes: Int? = null, val fn: () -> Unit)
        val toggles = listOf(
            Toggle("AUTO", autoOn, "sheet:auto") {
                actions.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_AUTO, s?.climateAuto != VehicleSnapshot.YES))
            },
            Toggle("SYNC", syncOn, "sheet:sync") {
                actions.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_SYNC, s?.sync != VehicleSnapshot.YES))
            },
            Toggle("A/C", acOn, "sheet:ac") {
                actions.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_FAN_ONLY,
                    s?.acCompressor == VehicleSnapshot.YES && s?.ventOnly != VehicleSnapshot.YES))
            },
            Toggle("", recircOn, "sheet:recirc", R.drawable.ic_recirc) {
                actions.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_RECIRC, s?.recirc != VehicleSnapshot.YES))
            },
            Toggle("VENT ONLY", fanOnly, "sheet:vent") {
                actions.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_FAN_ONLY, s?.ventOnly != VehicleSnapshot.YES))
            },
            Toggle("VOLANTE", steeringOn, "sheet:steering") {
                actions.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_STEERING_HEAT, s?.steeringHeat != VehicleSnapshot.YES))
            }
        )
        val togGap = u * 6f
        val togW = (innerW - togGap * (toggles.size - 1)) / toggles.size
        for ((i, t) in toggles.withIndex()) {
            val l = innerL + i * (togW + togGap)
            val rect = RectF(l, y3, l + togW, y3 + h3)
            button(rect, t.label, t.active, t.key, t.fn, textSize = 10.5f, iconRes = t.iconRes)
        }

        // ── row 4: seats and defrosts ─────────────────────────────────────────────────────────────────────────────
        val bottomGap = u * 8f
        val n = 5
        val cardW = (innerW - bottomGap * (n - 1)) / n
        val bottomY = y4
        val bottomH = y4 + h4 - y4

        fun seatCard(index: Int, title: String, heat: Int, vent: Int) {
            val rect = RectF(innerL + index * (cardW + bottomGap), bottomY, innerL + index * (cardW + bottomGap) + cardW, bottomY + bottomH)
            card(rect)
            val titleP = paint(11f, look.text, true, dim)
            c.drawText(title, rect.left + u * 12f, rect.top + u * 24f, titleP)
            val rowLabelP = paint(8.5f, look.textMuted, true, dim)
            val rows = listOf("CALOR" to heat, "VENTO" to vent)
            val innerRowL = rect.left + u * 12f
            val innerRowR = rect.right - u * 12f
            val segGap = u * 5f
            val segW = (innerRowR - innerRowL - segGap) / 2f
            val firstY = rect.top + u * 36f
            val rowH = max(u * 25f, (rect.bottom - u * 10f - firstY - u * 8f) / 2f)
            for ((ri, row) in rows.withIndex()) {
                val ry = firstY + ri * (rowH + u * 8f)
                c.drawText(row.first, innerRowL, ry - u * 4f, rowLabelP)
                val level = row.second
                val isHeat = ri == 0
                val activeColor = if (isHeat) look.warn else 0xFF4FA8FF.toInt()
                for (seg in 0..1) {
                    val sl = innerRowL + seg * (segW + segGap)
                    val segRect = RectF(sl, ry, sl + segW, ry + rowH)
                    val lvl = seg + 1
                    val active = level >= lvl
                    val key = "sheet:seat_${index}_${if (isHeat) "heat" else "vent"}_$lvl"
                    val cmdType = if (isHeat) VehicleCommand.SEAT_SET_HEAT else VehicleCommand.SEAT_SET_VENT
                    button(segRect, "", active, key, {
                        actions.command(VehicleCommand.seat(cmdType, index, if (level == lvl) 0 else lvl))
                    }, activeColor = activeColor)
                }
            }
        }
        val heat = s?.seatHeat ?: IntArray(2) { VehicleSnapshot.UNKNOWN }
        val vent = s?.seatVent ?: IntArray(2) { VehicleSnapshot.UNKNOWN }
        seatCard(0, "Motorista", heat.getOrElse(0) { 0 }, vent.getOrElse(0) { 0 })
        seatCard(1, "Passageiro", heat.getOrElse(1) { 0 }, vent.getOrElse(1) { 0 })

        fun simpleCard(index: Int, title: String, sub: String, active: Boolean, key: String, activeColor: Int, onClick: () -> Unit) {
            val rect = RectF(innerL + index * (cardW + bottomGap), bottomY, innerL + index * (cardW + bottomGap) + cardW, bottomY + bottomH)
            card(rect)
            val titleP = paint(11f, look.text, true, dim, Paint.Align.CENTER)
            c.drawText(title, rect.centerX(), rect.top + u * 28f, titleP)
            val subP = paint(9.5f, look.textMuted, true, dim, Paint.Align.CENTER)
            c.drawText(sub.uppercase(Locale.getDefault()), rect.centerX(), rect.top + u * 46f, subP)
            val btnW = rect.width() - u * 24f
            val btnH = max(u * 30f, rect.height() * 0.26f)
            val btnRect = RectF(rect.centerX() - btnW / 2f, rect.bottom - u * 14f - btnH, rect.centerX() + btnW / 2f, rect.bottom - u * 14f)
            button(btnRect, if (active) "Ligado" else "Desligado", active, key, onClick, activeColor = activeColor, textSize = 10.5f)
        }
        simpleCard(2, "Volante", "Aquecimento", steeringOn, "sheet:steering_card", look.warn) {
            actions.command(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_STEERING_HEAT, s?.steeringHeat != VehicleSnapshot.YES))
        }
        val defFrontOn = s != null && on(s.defrostFront)
        simpleCard(3, "Para-brisa", "Desemba\u00E7ar", defFrontOn, "sheet:def_front", look.warn) {
            actions.command(VehicleCommand(VehicleCommand.CLIMATE_SET_DEFROST).also {
                it.intArg = 0; it.intArg2 = if (defFrontOn) 0 else 1
            })
        }
        val defRearOn = s != null && on(s.defrostRear)
        simpleCard(4, "Traseiro", "Desemba\u00E7ar", defRearOn, "sheet:def_rear", look.warn) {
            actions.command(VehicleCommand(VehicleCommand.CLIMATE_SET_DEFROST).also {
                it.intArg = 1; it.intArg2 = if (defRearOn) 0 else 1
            })
        }
    }
}

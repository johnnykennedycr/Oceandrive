package com.overdrive.launcher

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.overdrive.rails.VehicleCommand
import com.overdrive.rails.VehicleSnapshot
import java.util.Locale

class ClimatePanelOverlay(
    context: Context,
    private var look: ResolvedLook,
    private var snap: VehicleSnapshot?,
    private val onCommand: (VehicleCommand) -> Unit,
    private val onClose: () -> Unit
) : FrameLayout(context) {

    private lateinit var content: LinearLayout
    private var lastSig = ""

    init {
        setBackgroundColor(if (look.isLight) 0xCCEEF2F0.toInt() else 0xCC030807.toInt())
        isClickable = true
        setOnClickListener { onClose() }
        val scroll = ScrollView(context).apply { isFillViewport = true; isClickable = true; setOnClickListener { } }
        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(22), context.dp(16), context.dp(22), context.dp(16))
            background = gradientBg(look.panel, 26f, look.panelStroke, 1f, context)
            isClickable = true
        }
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(context.dp(28), context.dp(24), context.dp(28), context.dp(24))
        })
        rebuild()
    }

    fun update(look: ResolvedLook, snap: VehicleSnapshot?) {
        this.look = look
        this.snap = snap
        if (signature(snap, look) == lastSig) return
        rebuild()
    }

    private fun signature(s: VehicleSnapshot?, l: ResolvedLook): String = listOf(
        l.isLight, l.accent, l.text, s?.climateOn, s?.climateAuto, s?.sync, s?.climateZones,
        s?.driverTempC, s?.passengerTempC, s?.cabinTempC, s?.fanLevel, s?.airDirection, s?.ventOnly,
        s?.acCompressor, s?.recirc, s?.steeringHeat, s?.seatHeat?.contentToString(), s?.seatVent?.contentToString(),
        s?.defrostFront, s?.defrostRear
    ).joinToString("|")

    private fun on(v: Int) = v == VehicleSnapshot.YES
    private fun flag(v: Int, default: Boolean = false) = when (v) { VehicleSnapshot.YES -> true; VehicleSnapshot.NO -> false; else -> default }

    private fun send(cmd: VehicleCommand) = onCommand(cmd)

    private fun tempText(c: Float): String = if (c.isNaN()) "--°" else String.format(Locale.US, "%.1f°", c)

    private fun rebuild() {
        content.removeAllViews()
        lastSig = signature(snap, look)
        val s = snap
        val dual = s == null || s.climateZones != 1
        val climateOn = s != null && on(s.climateOn)
        // header
        val header = context.horizontalRow()
        header.addView(context.textView("CLIMA", 12f, look.textMuted, bold = true).apply { letterSpacing = 0.14f })
        val chipText = when {
            s == null -> "SEM DADOS"
            climateOn -> "LIGADO" + (if (on(s.climateAuto)) " · AUTO" else "") + (if (on(s.sync)) " · SYNC" else "")
            else -> "DESLIGADO"
        }
        val chip = context.textView(chipText, 10.5f, if (climateOn) look.accent else look.textMuted, bold = true)
        chip.pillButton(if (climateOn) look.accentSoft else look.chipBg, if (climateOn) look.accent else look.textMuted, 14f, 10, 5, 10.5f, true)
        chip.setOnClickListener {
            if (climateOn) send(VehicleCommand(VehicleCommand.CLIMATE_OFF))
            else send(VehicleCommand.climateOn(Float.NaN))
        }
        header.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(10)
        })
        val power = context.textView(if (climateOn) "Desligar ar" else "Ligar ar", 10.5f,
            if (climateOn) look.text else look.onAccent, bold = true)
        power.pillButton(if (climateOn) look.chipBg else look.accent, if (climateOn) look.text else look.onAccent, 14f, 12, 5, 10.5f, true,
            if (climateOn) LookResolver.withAlpha(look.text, 0.08f) else null)
        power.setOnClickListener {
            if (climateOn) send(VehicleCommand(VehicleCommand.CLIMATE_OFF))
            else send(VehicleCommand.climateOn(Float.NaN))
        }
        header.addView(power, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
        })
        header.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        val close = context.textView("Fechar", 12f, look.text, bold = true)
        close.pillButton(look.chipBg, look.text, 12f, 12, 6, 12f, true)
        close.setOnClickListener { onClose() }
        header.addView(close)
        content.addView(header)

        // temperature dials row
        val row = context.horizontalRow()
        row.setPadding(0, context.dp(14), 0, context.dp(8))
        fun dial(title: String, temp: Float, zone: Int): View {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                background = gradientBg(look.chipBg, 22f, LookResolver.withAlpha(look.text, 0.08f), 1f, context)
            }
            box.addView(context.textView(title, 10f, look.textMuted, bold = true).apply { letterSpacing = 0.12f })
            val value = context.textView(tempText(temp), 34f, look.text, bold = true).apply {
                setPadding(0, context.dp(2), 0, context.dp(2))
            }
            box.addView(value)
            val rowBtns = context.horizontalRow()
            val minus = context.textView("\u2212", 20f, look.text, bold = true)
            minus.pillButton(look.chipBg, look.text, 16f, 16, 4, 18f, true)
            minus.setOnClickListener { send(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = zone; it.floatArg = -1.0f }) }
            val plus = context.textView("+", 20f, look.text, bold = true)
            plus.pillButton(look.chipBg, look.text, 16f, 16, 4, 18f, true)
            plus.setOnClickListener { send(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = zone; it.floatArg = 1.0f }) }
            rowBtns.addView(minus, LinearLayout.LayoutParams(context.dp(46), context.dp(38)).apply { marginEnd = context.dp(8) })
            rowBtns.addView(plus, LinearLayout.LayoutParams(context.dp(46), context.dp(38)))
            box.addView(rowBtns)
            return box
        }
        row.addView(dial("MOTORISTA", s?.driverTempC ?: Float.NaN, if (dual) 1 else 0),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(10) })
        if (!dual) {
            val info = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                background = gradientBg(look.chipBg, 22f, LookResolver.withAlpha(look.text, 0.08f), 1f, context)
            }
            info.addView(context.textView("ZONA ÚNICA", 10f, look.textMuted, bold = true))
            info.addView(context.textView(tempText(s?.cabinTempC ?: Float.NaN), 24f, look.text, bold = true))
            info.addView(context.textView("Cabine", 11f, look.textMuted))
            row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        if (dual) {
            row.addView(dial("PASSAGEIRO", s?.passengerTempC ?: Float.NaN, 2),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        } else {
            row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        }
        content.addView(row)

        // fan + airflow
        val mid = context.horizontalRow()
        mid.setPadding(0, context.dp(8), 0, context.dp(8))
        val fanCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = gradientBg(look.chipBg, 18f, LookResolver.withAlpha(look.text, 0.07f), 1f, context)
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
        }
        val fanTitle = context.horizontalRow()
        fanTitle.addView(context.textView("VENTILAÇÃO", 10f, look.textMuted, bold = true).apply { letterSpacing = 0.1f },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val fanLevel = s?.fanLevel ?: VehicleSnapshot.UNKNOWN
        fanTitle.addView(context.textView(if (fanLevel == VehicleSnapshot.UNKNOWN) "--" else if (fanLevel == 0) "Off" else fanLevel.toString(), 11f, look.text, bold = true))
        fanCol.addView(fanTitle)
        val steps = context.horizontalRow()
        steps.setPadding(0, context.dp(8), 0, 0)
        for (lvl in 1..7) {
            val active = fanLevel == lvl
            val cell = context.textView(lvl.toString(), 12f, if (active) look.onAccent else look.textMuted, bold = active)
            cell.pillButton(if (active) look.accent else look.chipBg, if (active) look.onAccent else look.textMuted, 9f, 0, 10, 12f, active)
            cell.setOnClickListener { send(VehicleCommand(VehicleCommand.CLIMATE_SET_FAN).also { it.intArg = lvl }) }
            steps.addView(cell, LinearLayout.LayoutParams(0, context.dp(34), 1f).apply { marginEnd = context.dp(5) })
        }
        fanCol.addView(steps)
        mid.addView(fanCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.25f).apply { marginEnd = context.dp(10) })

        val airCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = gradientBg(look.chipBg, 18f, LookResolver.withAlpha(look.text, 0.07f), 1f, context)
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
        }
        airCol.addView(context.textView("FLUXO DE AR", 10f, look.textMuted, bold = true).apply { letterSpacing = 0.1f })
        val airRow = context.horizontalRow()
        airRow.setPadding(0, context.dp(8), 0, 0)
        val mode = s?.airDirection ?: VehicleSnapshot.UNKNOWN
        fun hasFace(m: Int) = m == 1 || m == 2 || m == 6 || m == 7
        fun hasFeet(m: Int) = m == 2 || m == 3 || m == 4 || m == 6
        fun hasScreen(m: Int) = m == 4 || m == 5 || m == 6 || m == 7
        fun toggleBit(face: Boolean, feet: Boolean, screen: Boolean) {
            var f = face; var ft = feet; var sc = screen
            val cur = if (mode in 1..7) mode else 1
            val nf = f xor hasFace(cur); val nft = ft xor hasFeet(cur); val nsc = sc xor hasScreen(cur)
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
            send(VehicleCommand(VehicleCommand.CLIMATE_SET_AIRFLOW).also { it.intArg = next })
        }
        val faceOn = mode in 1..7 && hasFace(mode)
        val feetOn = mode in 1..7 && hasFeet(mode)
        val screenOn = mode in 1..7 && hasScreen(mode)
        for ((label, active, action) in listOf(
            Triple("Rosto", faceOn) { toggleBit(true, false, false) },
            Triple("Pés", feetOn) { toggleBit(false, true, false) },
            Triple("Para-brisa", screenOn) { toggleBit(false, false, true) }
        )) {
            val b = context.textView(label, 11f, if (active) look.onAccent else look.textMuted, bold = active)
            b.pillButton(if (active) look.accent else look.chipBg, if (active) look.onAccent else look.textMuted, 10f, 0, 8, 11f, active)
            b.setOnClickListener { action() }
            airRow.addView(b, LinearLayout.LayoutParams(0, context.dp(34), 1f).apply { marginEnd = context.dp(6) })
        }
        airCol.addView(airRow)
        mid.addView(airCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.75f))
        content.addView(mid)

        // switch row: auto, sync, ac, recirc, vent only, steering
        val toggles = context.horizontalRow()
        toggles.setPadding(0, context.dp(8), 0, context.dp(8))
        val autoOn = s != null && on(s.climateAuto)
        val syncOn = s != null && on(s.sync)
        val fanOnly = s != null && on(s.ventOnly)
        val acOn = s != null && on(s.acCompressor) && !fanOnly
        val recircOn = s != null && on(s.recirc)
        val steeringOn = s != null && on(s.steeringHeat)
        data class T(val label: String, val on: Boolean, val iconRes: Int? = null, val onClick: () -> Unit)
        val list = listOf(
            T("AUTO", autoOn) { send(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_AUTO, s?.climateAuto != VehicleSnapshot.YES)) },
            T("SYNC", syncOn) { send(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_SYNC, s?.sync != VehicleSnapshot.YES)) },
            T("A/C", acOn) { send(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_FAN_ONLY, s?.acCompressor == VehicleSnapshot.YES && s?.ventOnly != VehicleSnapshot.YES)) },
            T("", recircOn, R.drawable.ic_recirc) { send(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_RECIRC, s?.recirc != VehicleSnapshot.YES)) },
            T("VENT ONLY", fanOnly) { send(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_FAN_ONLY, s?.ventOnly != VehicleSnapshot.YES)) },
            T("VOLANTE", steeringOn) { send(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_STEERING_HEAT, s?.steeringHeat != VehicleSnapshot.YES)) }
        )
        for (t in list) {
            if (t.iconRes != null) {
                val iv = ImageView(context).apply {
                    setImageResource(t.iconRes)
                    setColorFilter(if (t.on) look.accent else look.textMuted)
                    setPadding(context.dp(14), context.dp(11), context.dp(14), context.dp(11))
                    background = gradientBg(if (t.on) look.accentSoft else look.chipBg, 13f,
                        if (t.on) LookResolver.withAlpha(look.accent, 0.35f) else LookResolver.withAlpha(look.text, 0.07f), 1f, context)
                    setOnClickListener { t.onClick() }
                }
                toggles.addView(iv, LinearLayout.LayoutParams(0, context.dp(46), 1f).apply { marginEnd = context.dp(6) })
                continue
            }
            val b = context.textView(t.label, 10.5f, if (t.on) look.accent else look.textMuted, bold = t.on)
            b.pillButton(if (t.on) look.accentSoft else look.chipBg, if (t.on) look.accent else look.textMuted, 13f, 10, 10, 10.5f, t.on,
                if (t.on) LookResolver.withAlpha(look.accent, 0.35f) else LookResolver.withAlpha(look.text, 0.07f))
            b.setOnClickListener { t.onClick() }
            toggles.addView(b, LinearLayout.LayoutParams(0, context.dp(46), 1f).apply { marginEnd = context.dp(6) })
        }
        content.addView(toggles)

        // seats + defrost row
        val bottom = context.horizontalRow()
        bottom.setPadding(0, context.dp(4), 0, 0)
        fun seatBox(title: String, seat: Int): View {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = gradientBg(look.chipBg, 18f, LookResolver.withAlpha(look.text, 0.07f), 1f, context)
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            }
            box.addView(context.textView(title, 11f, look.text, bold = true))
            val heatLvl = s?.seatHeat?.getOrNull(seat) ?: 0
            val ventLvl = s?.seatVent?.getOrNull(seat) ?: 0
            fun row(label: String, lvl: Int, isVent: Boolean) {
                val r = context.horizontalRow()
                r.setPadding(0, context.dp(6), 0, 0)
                r.addView(context.textView(label, 9.5f, look.textMuted, bold = true), LinearLayout.LayoutParams(context.dp(38), LinearLayout.LayoutParams.WRAP_CONTENT))
                for (l in 1..2) {
                    val active = lvl >= l
                    val b = context.textView(if (l == 1) "1" else "2", 9.5f, if (active) look.onAccent else look.textMuted, bold = active)
                    b.pillButton(if (active) (if (isVent) look.warn else look.accent) else look.chipBg, if (active) look.onAccent else look.textMuted, 8f, 12, 4, 9.5f, active)
                    val next = if (lvl == l) 0 else l
                    b.setOnClickListener {
                        send(VehicleCommand.seat(if (isVent) VehicleCommand.SEAT_SET_VENT else VehicleCommand.SEAT_SET_HEAT, seat, next))
                    }
                    r.addView(b, LinearLayout.LayoutParams(0, context.dp(26), 1f).apply { marginEnd = context.dp(4) })
                }
                box.addView(r)
            }
            row("CALOR", heatLvl, false)
            row("VENT", ventLvl, true)
            return box
        }
        bottom.addView(seatBox("Motorista", 0), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8) })
        bottom.addView(seatBox("Passageiro", 1), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8) })
        fun bigToggle(label: String, active: Boolean, action: () -> Unit): View {
            val b = context.textView(label, 11f, if (active) look.accent else look.text, bold = true)
            b.pillButton(if (active) look.accentSoft else look.chipBg, if (active) look.accent else look.text, 16f, 14, 12, 11f, true,
                if (active) LookResolver.withAlpha(look.accent, 0.35f) else LookResolver.withAlpha(look.text, 0.08f))
            b.setOnClickListener { action() }
            return b
        }
        val frontOn = s != null && on(s.defrostFront)
        val rearOn = s != null && on(s.defrostRear)
        bottom.addView(bigToggle("DESEMB.\nFRONTAL", frontOn) {
            send(VehicleCommand(VehicleCommand.CLIMATE_SET_DEFROST).also { it.intArg = 0; it.intArg2 = if (frontOn) 0 else 1 })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.9f).apply { marginEnd = context.dp(8) })
        bottom.addView(bigToggle("DESEMB.\nTRASEIRO", rearOn) {
            send(VehicleCommand(VehicleCommand.CLIMATE_SET_DEFROST).also { it.intArg = 1; it.intArg2 = if (rearOn) 0 else 1 })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.9f))
        content.addView(bottom, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(96)).apply { topMargin = context.dp(4) })

        val note = context.textView(
            "Ligue o carro para mudar os ajustes do clima. Desligar sempre funciona. Itens não reportados aparecem indisponíveis.",
            10.5f, look.textMuted
        )
        note.setPadding(0, context.dp(8), 0, 0)
        content.addView(note)
        content.applyPressAnimationsRecursively(includeSelf = false)
    }
}

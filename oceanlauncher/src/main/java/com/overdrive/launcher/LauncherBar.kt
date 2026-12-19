package com.overdrive.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.overdrive.rails.VehicleSnapshot
import org.json.JSONObject
import java.util.Locale

interface BarHost {
    fun barOpenDrawer()
    fun barLaunchDock(entry: String)
    fun barNav(action: String)
    fun barClimate(action: String)
    fun barOpenClimatePanel()
    fun barOpenEditor()
    fun barModeShortcut()
}

class LauncherBar(context: Context, private val host: BarHost) : LinearLayout(context) {
    private var look: ResolvedLook? = null
    private var cfg = BarConfig()
    private var snap: VehicleSnapshot? = null
    private var summary: JSONObject? = null
    private var dockResolver: (String) -> Pair<Drawable?, String?> = { null to null }
    private var rightHandDrive = false
    private var lastSig = ""

    fun invalidateContent() { lastSig = "" }

    fun update(
        look: ResolvedLook,
        cfg: BarConfig,
        snap: VehicleSnapshot?,
        summary: JSONObject?,
        rightHandDrive: Boolean,
        dockResolver: (String) -> Pair<Drawable?, String?>
    ) {
        val sig = listOf(
            look.night, look.isLight, look.accent, look.onAccent, look.text, look.textMuted, look.panel,
            look.panelStroke, look.chipBg, look.accentSoft, cfg, rightHandDrive,
            snap?.climateOn, snap?.climateAuto, snap?.driverTempC, snap?.passengerTempC, snap?.fanLevel,
            snap?.climateZones, snap?.seatHeat?.contentToString(), snap?.seatVent?.contentToString(),
            snap?.defrostFront, snap?.defrostRear, snap?.recirc
        ).joinToString("|")
        if (sig == lastSig) return
        lastSig = sig
        this.look = look; this.cfg = cfg; this.snap = snap; this.summary = summary
        this.rightHandDrive = rightHandDrive; this.dockResolver = dockResolver
        rebuild()
    }

    private fun rebuild() {
        val look = look ?: return
        removeAllViews()
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(8), context.dp(6), context.dp(8), context.dp(6))
        background = gradientBg(look.panel, 22f, LookResolver.withAlpha(look.text, 0.10f), 1f, context)
        val scale = when (cfg.size) {
            "s" -> 0.88f
            "l" -> 1.14f
            else -> 1f
        }
        val key = context.dp((42f * scale).toInt().coerceAtLeast(32))
        val largeKey = cfg.size == "l"
        val navSide = when (cfg.navSide) {
            "right" -> "right"
            "left" -> "left"
            "driver" -> if (rightHandDrive) "right" else "left"
            else -> if (rightHandDrive) "right" else "left"
        }
        val nav = context.horizontalRow()
        val dock = context.horizontalRow()
        val climate = context.horizontalRow()
        dock.gravity = Gravity.CENTER_VERTICAL
        climate.gravity = Gravity.CENTER_VERTICAL

        buildNav(nav, key)
        buildDock(dock, key, largeKey)
        buildClimate(climate, key, largeKey)

        if (navSide == "left") {
            addView(nav, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(View(context), LayoutParams(0, 1, 0.02f))
            addView(dock, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(View(context), LayoutParams(0, 1, 0.02f))
            addView(climate, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        } else {
            addView(climate, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(View(context), LayoutParams(0, 1, 0.02f))
            addView(dock, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(View(context), LayoutParams(0, 1, 0.02f))
            addView(nav, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        applyPressAnimationsRecursively()
    }

    private fun iconFor(action: String): Int? = when (action) {
        "back" -> R.drawable.ic_back
        "home" -> R.drawable.ic_home
        "drawer", "apps" -> R.drawable.ic_apps
        "settings" -> R.drawable.ic_settings
        else -> null
    }

    private fun buildNav(parent: LinearLayout, key: Int) {
        val look = look ?: return
        for (action in cfg.nav.take(6)) {
            val v: View = when (action) {
                "recents" -> context.textView("\u25A3", 18f, look.text, bold = true)
                "split" -> context.textView("\u25AB", 18f, look.text, bold = true)
                "screen_off", "screenoff" -> context.textView("\u23FB", 18f, look.text, bold = true)
                "rotate" -> context.textView("\u21BB", 18f, look.text, bold = true)
                else -> ImageView(context).apply {
                    iconFor(action)?.let { setImageResource(it) }
                    setColorFilter(look.text)
                    setPadding(context.dp(11), context.dp(11), context.dp(11), context.dp(11))
                }
            }
            styleKey(v, look, key, highlight = false)
            v.setOnClickListener { host.barNav(action) }
            v.setOnLongClickListener {
                if (action == "drawer" || action == "apps" || action == "recents") {
                    host.barOpenEditor(); true
                } else false
            }
            parent.addView(v, LayoutParams(key, key).apply { marginEnd = context.dp(4) })
        }
    }

    private fun styleKey(v: View, look: ResolvedLook, size: Int, highlight: Boolean, activeBg: Int? = null) {
        v.background = gradientBg(
            activeBg ?: if (highlight) LookResolver.withAlpha(look.accent, 0.18f) else LookResolver.chipFill(look, 0.55f),
            if (size >= context.dp(47)) 15f else 13f,
            if (highlight) LookResolver.withAlpha(look.accent, 0.55f) else LookResolver.withAlpha(look.text, 0.07f),
            1f, context
        )
        if (v is TextView) {
            v.gravity = Gravity.CENTER
            v.includeFontPadding = false
            v.setTextColor(if (highlight) look.accent else look.text)
        }
    }

    private fun buildDock(parent: LinearLayout, key: Int, largeKey: Boolean) {
        val look = look ?: return
        for (entry in cfg.dock.take(10)) {
            val (drawable, label) = dockResolver(entry)
            val tile = android.widget.FrameLayout(context)
            val iv = ImageView(context).apply {
                if (drawable != null) {
                    setImageDrawable(drawable)
                    setPadding(context.dp(9), context.dp(9), context.dp(9), context.dp(9))
                } else if (entry == "od" || entry == "overdrive") {
                    setImageResource(R.drawable.ic_overdrive)
                    setPadding(context.dp(9), context.dp(9), context.dp(9), context.dp(9))
                } else {
                    setImageResource(R.drawable.ic_apps)
                    setColorFilter(look.text)
                    setPadding(context.dp(11), context.dp(11), context.dp(11), context.dp(11))
                }
            }
            tile.addView(iv, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))
            val tint = when (entry) {
                "role:maps", "maps" -> LookResolver.withAlpha(0xFF2FB39A.toInt(), if (look.night) 0.95f else 0.9f)
                "role:media", "music" -> LookResolver.withAlpha(0xFFFF6B6B.toInt(), if (look.night) 0.92f else 0.9f)
                "role:phone", "phone" -> LookResolver.withAlpha(0xFF2F8FFF.toInt(), if (look.night) 0.92f else 0.9f)
                "role:cameras", "camera" -> LookResolver.withAlpha(0xFF3F7CFF.toInt(), if (look.night) 0.92f else 0.9f)
                "od", "overdrive" -> LookResolver.withAlpha(0xFFF2F5F7.toInt(), 0.95f)
                else -> LookResolver.chipFill(look, 0.65f)
            }
            tile.background = gradientBg(tint, if (largeKey) 15f else 13f, LookResolver.withAlpha(0xFFFFFFFF.toInt(), 0.12f), 1f, context)
            tile.setOnClickListener { host.barLaunchDock(entry) }
            tile.setOnLongClickListener { host.barOpenEditor(); true }
            parent.addView(tile, LayoutParams(key, key).apply { marginEnd = context.dp(5) })
        }
        // mode shortcut tile
        if (cfg.enabled) {
            val modeTile = TextView(context).apply {
                text = "\u2726"
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(look.accent)
            }
            styleKey(modeTile, look, key, highlight = true)
            modeTile.setOnClickListener { host.barModeShortcut() }
            parent.addView(modeTile, LayoutParams(key, key).apply { marginStart = context.dp(4) })
        }
    }

    private fun buildClimate(parent: LinearLayout, key: Int, largeKey: Boolean) {
        val look = look ?: return
        val s = snap
        val profile = cfg.climate
        val zones = when (cfg.zones) {
            "dual" -> 2
            "single" -> 1
            else -> if (s != null && s.climateZones == 2) 2 else 1
        }
        val dual = zones == 2 && profile != "minimal"
        fun tempDeci(c: Float): String = if (c.isNaN()) "--°" else String.format(Locale.US, "%.1f°", c)

        fun tempKey(isDriver: Boolean) {
            val box = context.horizontalRow()
            val chevronL = context.textView("\u2039", 20f, look.textMuted).apply {
                setPadding(context.dp(4), context.dp(3), context.dp(4), context.dp(3))
                setOnClickListener { host.barClimate(if (isDriver) "temp_driver_down" else "temp_pass_down") }
            }
            val value = context.textView(
                tempDeci(if (isDriver) s?.driverTempC ?: Float.NaN else s?.passengerTempC ?: Float.NaN),
                if (largeKey) 20f else 18f, look.text, bold = true
            ).apply {
                setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(2))
                setOnClickListener { host.barOpenClimatePanel() }
            }
            val chevronR = context.textView("\u203A", 20f, look.textMuted).apply {
                setPadding(context.dp(4), context.dp(3), context.dp(4), context.dp(3))
                setOnClickListener { host.barClimate(if (isDriver) "temp_driver_up" else "temp_pass_up") }
            }
            box.addView(chevronL, LayoutParams(LayoutParams.WRAP_CONTENT, key))
            box.addView(value, LayoutParams(LayoutParams.WRAP_CONTENT, key))
            box.addView(chevronR, LayoutParams(LayoutParams.WRAP_CONTENT, key))
            box.background = gradientBg(LookResolver.chipFill(look, 0.4f), 13f, LookResolver.withAlpha(look.text, 0.06f), 1f, context)
            parent.addView(box, LayoutParams(LayoutParams.WRAP_CONTENT, key).apply { marginEnd = context.dp(5) })
        }

        val powerOn = s?.climateOn == VehicleSnapshot.YES
        val powerKey = ImageView(context).apply {
            setImageResource(R.drawable.ic_power)
            setColorFilter(if (powerOn) look.accent else look.textMuted)
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            contentDescription = if (powerOn) "Desligar ar-condicionado" else "Ligar ar-condicionado"
            setOnClickListener { host.barClimate("power") }
            setOnLongClickListener { host.barOpenClimatePanel(); true }
        }
        styleKey(powerKey, look, key, highlight = powerOn)
        parent.addView(powerKey, LayoutParams(key, key).apply { marginEnd = context.dp(5) })

        tempKey(true)

        // fan key: same pill as temperature, with arrows to step fan speed and a fan icon + level
        val fanOn = s?.climateOn == VehicleSnapshot.YES
        val fanText = when {
            s == null || s.fanLevel == VehicleSnapshot.UNKNOWN -> "--"
            else -> s.fanLevel.toString()
        }
        val fanColor = if (fanOn) look.accent else look.text
        val fanBox = context.horizontalRow()
        val fanL = context.textView("\u2039", 20f, look.textMuted).apply {
            setPadding(context.dp(4), context.dp(3), context.dp(4), context.dp(3))
            setOnClickListener { host.barClimate("fan_down") }
        }
        val fanMid = context.horizontalRow().apply {
            setOnClickListener { host.barOpenClimatePanel() }
            setOnLongClickListener { host.barOpenClimatePanel(); true }
        }
        val fanIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_fan)
            setColorFilter(fanColor)
            setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(2))
        }
        val fanVal = context.textView(fanText, if (largeKey) 20f else 18f, fanColor, bold = true).apply {
            setPadding(context.dp(1), context.dp(2), context.dp(2), context.dp(2))
            setOnClickListener { host.barOpenClimatePanel() }
        }
        fanMid.addView(fanIcon, LayoutParams(context.dp(26), context.dp(26)))
        fanMid.addView(fanVal, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val fanR = context.textView("\u203A", 20f, look.textMuted).apply {
            setPadding(context.dp(4), context.dp(3), context.dp(4), context.dp(3))
            setOnClickListener { host.barClimate("fan_up") }
        }
        fanBox.addView(fanL, LayoutParams(LayoutParams.WRAP_CONTENT, key))
        fanBox.addView(fanMid, LayoutParams(LayoutParams.WRAP_CONTENT, key))
        fanBox.addView(fanR, LayoutParams(LayoutParams.WRAP_CONTENT, key))
        fanBox.background = gradientBg(LookResolver.chipFill(look, 0.4f), 13f, LookResolver.withAlpha(look.text, 0.06f), 1f, context)
        parent.addView(fanBox, LayoutParams(LayoutParams.WRAP_CONTENT, key).apply { marginEnd = context.dp(5) })

        if (profile != "minimal") {
            val defrostOn = s?.defrostFront == VehicleSnapshot.YES
            val defKey = context.textView("Def\n\u25E2", 9.5f, if (defrostOn) look.accent else look.textMuted, bold = true).apply {
                gravity = Gravity.CENTER; setLineSpacing(0f, 0.95f); includeFontPadding = false
            }
            styleKey(defKey, look, key, highlight = defrostOn)
            defKey.setOnClickListener { host.barClimate("defrost_front") }
            defKey.setOnLongClickListener { host.barOpenClimatePanel(); true }
            parent.addView(defKey, LayoutParams(key, key).apply { marginEnd = context.dp(5) })
        }
        if (profile == "full") {
            val recircOn = s?.recirc == VehicleSnapshot.YES
            val recKey = ImageView(context).apply {
                setImageResource(R.drawable.ic_recirc)
                setColorFilter(if (recircOn) look.accent else look.textMuted)
                setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            }
            styleKey(recKey, look, key, highlight = recircOn)
            recKey.setOnClickListener { host.barClimate("recirc") }
            recKey.setOnLongClickListener { host.barOpenClimatePanel(); true }
            parent.addView(recKey, LayoutParams(key, key).apply { marginEnd = context.dp(5) })
            val rearDef = s?.defrostRear == VehicleSnapshot.YES
            val rearKey = context.textView("Rear", 9.5f, if (rearDef) look.accent else look.textMuted, bold = true).apply {
                gravity = Gravity.CENTER; includeFontPadding = false
            }
            styleKey(rearKey, look, key, highlight = rearDef)
            rearKey.setOnClickListener { host.barClimate("defrost_rear") }
            parent.addView(rearKey, LayoutParams(key, key).apply { marginEnd = context.dp(5) })
        }
        if (dual) tempKey(false)
    }
}

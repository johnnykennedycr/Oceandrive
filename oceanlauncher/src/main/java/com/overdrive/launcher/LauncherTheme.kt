package com.overdrive.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.overdrive.app.overlay.glass.GlassTheme
import com.overdrive.app.overlay.glass.GlassThemeSpec
import com.overdrive.glasskit.card.CardStyle
import com.overdrive.glasskit.card.GlassCardTokens
import kotlin.math.max
import kotlin.math.min

/** Colours and token tables resolved from the user's look settings and the car state. */
data class ResolvedLook(
    val look: ThemeChoice,
    val night: Boolean,
    val glassLook: GlassThemeSpec.Look,
    val accent: Int,
    val onAccent: Int,
    val spec: GlassThemeSpec,
    val tokens: GlassCardTokens,
    val bgTop: Int,
    val bgBottom: Int,
    val panel: Int,
    val panelAlt: Int,
    val panelStroke: Int,
    val text: Int,
    val textMuted: Int,
    val textFaint: Int,
    val chipBg: Int,
    val accentSoft: Int,
    val danger: Int,
    val warn: Int,
    val good: Int
) {
    val isLight: Boolean get() = glassLook == GlassThemeSpec.Look.GLASS_DAY || (glassLook == GlassThemeSpec.Look.CLEAR && !night)
}

object LookResolver {

    fun faces(ctx: Context, choice: FontChoice): Array<Typeface> {
        val weights = intArrayOf(500, 600, 700)
        if (choice == FontChoice.BARLOW) {
            return Array(weights.size) { i ->
                try { Typeface.createFromAsset(ctx.assets, "glass/barlow-${weights[i]}.ttf") }
                catch (_: Throwable) { Typeface.create("sans-serif", styleFor(weights[i])) }
            }
        }
        val family = if (choice == FontChoice.CONDENSED) "sans-serif-condensed" else "sans-serif-rounded"
        val fallbackFamily = if (choice == FontChoice.CONDENSED) "sans-serif-condensed" else "sans-serif"
        return Array(weights.size) { i ->
            val st = styleFor(weights[i])
            val f = try { Typeface.create(family, st) } catch (_: Throwable) { null }
            if (f != null && f != Typeface.DEFAULT) f else {
                try { Typeface.create(fallbackFamily, st) } catch (_: Throwable) { Typeface.DEFAULT_BOLD }
            }
        }
    }

    private fun styleFor(weight: Int): Int = when {
        weight >= 700 -> Typeface.BOLD
        weight >= 600 -> Typeface.BOLD
        else -> Typeface.NORMAL
    }

    fun isCarNight(look: ConfigCarState): Boolean =
        when (look.nightSensor) {
            DayNightChoice.DAY -> false
            DayNightChoice.NIGHT -> true
            else -> look.carNight
        }

    data class ConfigCarState(
        val nightSensor: DayNightChoice,
        val carNight: Boolean,
        val paintArgb: Int,
        val ambientArgb: Int,
        val wallpaperColor: Int?,
        val speedKmh: Float,
        val speedLimitKmh: Int,
        val charging: Boolean
    )

    fun resolve(context: Context, cfg: LookConfig, state: ConfigCarState): ResolvedLook {
        val night = isCarNight(state)
        val effectiveLook: GlassThemeSpec.Look = when (cfg.theme) {
            ThemeChoice.GLASS, ThemeChoice.AUTO -> if (night) GlassThemeSpec.Look.GLASS else GlassThemeSpec.Look.GLASS_DAY
            ThemeChoice.GLASS_DAY -> GlassThemeSpec.Look.GLASS_DAY
            ThemeChoice.CLEAR -> if (night) GlassThemeSpec.Look.CLEAR else GlassThemeSpec.Look.CLEAR
        }
        val clearNight = cfg.theme == ThemeChoice.CLEAR && night
        val dayLook = effectiveLook == GlassThemeSpec.Look.GLASS_DAY || (effectiveLook == GlassThemeSpec.Look.CLEAR && !night)

        // Accent resolution: fixed colour, car paint, wallpaper, ambient light, or Pace.
        var accent = when (cfg.accent) {
            AccentChoice.PAINT -> if (cfg.accentPaint != 0) cfg.accentPaint else state.paintArgb
            AccentChoice.COLOUR -> cfg.accentColour
            else -> cfg.accent.color
        }
        if (accent == 0) accent = cfg.accent.color
        if (cfg.matchWallpaper) state.wallpaperColor?.let { accent = it }
        if (cfg.accentMatchAmbient && state.ambientArgb != 0) accent = state.ambientArgb
        if (cfg.accentPace && (state.speedKmh > 1f || state.speedLimitKmh > 0)) {
            val limit = if (state.speedLimitKmh > 0) state.speedLimitKmh.toFloat() else cfg.paceNoLimit.toFloat()
            val ratio = if (limit > 0f) state.speedKmh / limit else 0f
            accent = when {
                ratio > 1f + cfg.paceRedOver / 100f -> 0xFFFF5A4F.toInt()
                ratio > 1.01f -> 0xFFFFB347.toInt()
                else -> 0xFF4FD786.toInt()
            }
        }
        accent = accent or 0xFF000000.toInt()
        val onAccent = if (luminance(accent) > 0.55f) 0xFF06120E.toInt() else Color.WHITE
        val look = when {
            clearNight -> GlassThemeSpec.Look.CLEAR
            else -> effectiveLook
        }
        val spec = GlassThemeSpec(
            look = effectiveLook,
            accent = accent,
            style = if (cfg.glassStyle == GlassStyle.LENS) GlassThemeSpec.Style.LENS else GlassThemeSpec.Style.FROSTED,
            transparency = (cfg.transparency * 100f).toInt().coerceIn(0, 100),
            blur = cfg.blur.toInt().coerceIn(0, GlassThemeSpec.BLUR_MAX)
        )
        val widgetTheme = GlassTheme.of(night, spec)
        val glow = if (widgetTheme.glowAccent != 0) widgetTheme.glowAccent else accent
        val baseTokens = when {
            clearNight -> clearNightTokens()
            effectiveLook == GlassThemeSpec.Look.GLASS -> GlassCardTokens.NIGHT
            effectiveLook == GlassThemeSpec.Look.GLASS_DAY -> GlassCardTokens.DAY
            else -> if (night) clearNightTokens() else GlassCardTokens.CLEAR
        }
        val radius = 26f * cfg.corners.scale
        val depth = (0.45f + cfg.glassDepth * 0.9f).coerceIn(0.4f, 1.4f)
        val tokens = baseTokens
            .withAccent(accent, glow)
            .withGlass(radius, depth)
            .withFaces(faces(context, cfg.font))
        val day = effectiveLook == GlassThemeSpec.Look.GLASS_DAY || (effectiveLook == GlassThemeSpec.Look.CLEAR && !night)
        val bgTop: Int; val bgBottom: Int; val panel: Int; val panelAlt: Int; val stroke: Int
        val text: Int; val muted: Int; val faint: Int; val chip: Int
        if (day) {
            bgTop = if (effectiveLook == GlassThemeSpec.Look.CLEAR) 0xFFF7F8FA.toInt() else 0xFFF4F7F5.toInt()
            bgBottom = if (effectiveLook == GlassThemeSpec.Look.CLEAR) 0xFFEEF1F4.toInt() else 0xFFE8EEEB.toInt()
            panel = 0xFFFDFEFE.toInt(); panelAlt = 0xFFF3F6F4.toInt(); stroke = 0xFFD4DED9.toInt()
            text = 0xFF0B1A15.toInt(); muted = 0xFF526761.toInt(); faint = 0xFF81938D.toInt(); chip = 0xFFE7EEEA.toInt()
        } else {
            val clear = effectiveLook == GlassThemeSpec.Look.CLEAR
            bgTop = if (clear) 0xFF10161A.toInt() else 0xFF06120F.toInt()
            bgBottom = if (clear) 0xFF05090C.toInt() else 0xFF030806.toInt()
            panel = if (clear) 0xCC10171C.toInt() else 0xFF0C1B17.toInt()
            panelAlt = if (clear) 0xFF172024.toInt() else 0xFF10251F.toInt()
            stroke = 0x33FFFFFF
            text = 0xFFE7F2ED.toInt(); muted = 0xA8E7F2ED.toInt(); faint = 0x66E7F2ED.toInt(); chip = 0x14FFFFFF
        }
        return ResolvedLook(
            look = cfg.theme,
            night = if (day) false else true,
            glassLook = effectiveLook,
            accent = accent,
            onAccent = onAccent,
            spec = spec,
            tokens = tokens,
            bgTop = bgTop, bgBottom = bgBottom,
            panel = panel, panelAlt = panelAlt, panelStroke = stroke,
            text = text, textMuted = muted, textFaint = faint, chipBg = chip,
            accentSoft = withAlpha(accent, if (day) 0.14f else 0.18f),
            danger = tokens.danger, warn = tokens.warn, good = tokens.good
        )
    }

    private fun clearNightTokens(): GlassCardTokens {
        val n = GlassCardTokens.NIGHT
        return GlassCardTokens(
            ink = n.ink, ink2 = n.ink2, ink3 = n.ink3, ink4 = n.ink4,
            accent = n.accent, glow = n.glow, good = n.good, warn = n.warn, warnGlow = n.warnGlow,
            danger = n.danger, dangerGlow = n.dangerGlow, regen = n.regen, fuel = n.fuel,
            glassTop = 0xD9141C21.toInt(), glassBot = 0xE6080C10.toInt(),
            edgeHi = 0x1FFFFFFF, edgeLo = 0x99000000.toInt(), etch = 0x14FFFFFF,
            shadowColor = Color.BLACK,
            shadowFar = GlassCardTokens.Shadow(18f, 40f, -24f, .5f),
            shadowNear = GlassCardTokens.Shadow(6f, 14f, -10f, .38f),
            sheen = 0, sheenStop = 0f, onAccent = n.onAccent,
            fillOn = n.fillOn, fillCtl = n.fillCtl, fillTog = n.fillTog,
            chipFill = n.chipFill, chipRing = n.chipRing, playTop = n.playTop, playInk = n.playInk,
            light = false, flat = true, radius = 22f, depth = 1f, faces = null, partner = n.partner, cast = n.cast
        )
    }

    fun withAlpha(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or (((alpha.coerceIn(0f, 1f) * 255f + .5f).toInt()) shl 24)

    /** A chip/key fill that stays readable in both looks (dark uses the panel tone, not translucent white). */
    fun chipFill(look: ResolvedLook, alpha: Float): Int =
        withAlpha(if (look.isLight) look.chipBg else look.panelAlt, alpha)

    fun luminance(color: Int): Float {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

}

/** Loads and caches center-cropped wallpaper photo bitmaps at screen scale. */
object WallpaperPhotos {
    private class Entry(val path: String, val stamp: Long, val w: Int, val h: Int, val bmp: Bitmap)
    @Volatile private var cached: Entry? = null
    fun load(path: String?, targetW: Int, targetH: Int): Bitmap? {
        if (path.isNullOrEmpty()) return null
        val f = java.io.File(path)
        if (!f.isFile) return null
        val st = f.lastModified()
        cached?.let { if (it.path == path && it.stamp == st && it.w == targetW && it.h == targetH) return it.bmp }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(path, opts) ?: return null
            val sw = targetW.coerceAtLeast(1); val sh = targetH.coerceAtLeast(1)
            val scale = max(sw.toFloat() / bmp.width, sh.toFloat() / bmp.height)
            val w = (sw / scale).toInt().coerceIn(1, bmp.width)
            val h = (sh / scale).toInt().coerceIn(1, bmp.height)
            val x = ((bmp.width - w) / 2f).toInt().coerceAtLeast(0)
            val y = ((bmp.height - h) / 2f).toInt().coerceAtLeast(0)
            val crop = Bitmap.createBitmap(bmp, x, y, w, h)
            if (crop !== bmp) bmp.recycle()
            cached = Entry(path, st, targetW, targetH, crop)
            crop
        } catch (_: Throwable) { null }
    }

    /** Dominant colour from a small downscaled sample, for Match wallpaper. */
    fun dominantColor(path: String?): Int? {
        val bmp = load(path, 48, 48) ?: return null
        return try {
            val scaled = Bitmap.createScaledBitmap(bmp, 8, 8, true)
            var r = 0.0; var g = 0.0; var b = 0.0; var n = 0
            for (y in 0 until 8) for (x in 0 until 8) {
                val c = scaled.getPixel(x, y)
                r += ((c shr 16) and 0xFF); g += ((c shr 8) and 0xFF); b += (c and 0xFF); n++
            }
            val ir = (r / n).toInt().coerceIn(0, 255); val ig = (g / n).toInt().coerceIn(0, 255); val ib = (b / n).toInt().coerceIn(0, 255)
            // boost saturation a little so the accent stays readable
            val hsv = FloatArray(3)
            android.graphics.Color.RGBToHSV(ir, ig, ib, hsv)
            hsv[1] = min(1f, hsv[1] * 1.25f + 0.08f)
            hsv[2] = max(0.55f, min(0.85f, hsv[2]))
            Color.HSVToColor(hsv)
        } catch (_: Throwable) { null }
    }
}

/** Paints the wallpaper behind the home grid: gradient, studio glow, photo or slow animated scene. */
class LauncherBackgroundView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var look: ResolvedLook? = null
    private var bg: Bitmap? = null
    private var bgKey: String = ""
    private var kind: WallpaperChoice = WallpaperChoice.STUDIO
    private var animated = false
    private var dim: Float = 0f
    private var nightDarken = true
    private var start = SystemClock.uptimeMillis()
    private val tmp = RectF()
    private var baseKey = ""
    private var baseShaders: Array<Shader>? = null
    private var animScheduled = false
    private val animTick = Runnable { animScheduled = false; invalidate() }

    fun update(look: ResolvedLook, kind: WallpaperChoice, photoPath: String?, dim: Float, nightDarken: Boolean, animated: Boolean) {
        this.look = look
        this.kind = kind
        this.dim = dim.coerceIn(0f, 0.8f)
        this.nightDarken = nightDarken
        this.animated = animated
        if (!animated) {
            removeCallbacks(animTick)
            animScheduled = false
        }
        val w = width.coerceAtLeast(resources.displayMetrics.widthPixels)
        val h = height.coerceAtLeast(resources.displayMetrics.heightPixels)
        val key = "${photoPath ?: ""}:${w}x$h"
        if (kind == WallpaperChoice.PHOTO && key != bgKey) {
            bgKey = key
            bg = WallpaperPhotos.load(photoPath, w, h)
        } else if (kind != WallpaperChoice.PHOTO) {
            bg = null; bgKey = ""
        }
        invalidate()
    }

    fun setAnimated(animated: Boolean) {
        if (this.animated == animated) return
        this.animated = animated
        if (!animated) {
            removeCallbacks(animTick)
            animScheduled = false
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(animTick)
        animScheduled = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val p = look
        if (p == null) {
            canvas.drawColor(0xFF05100D.toInt()); return
        }
        // Base gradients are cached: onDraw can run for the animated wallpaper.
        val key = "${p.bgTop}:${p.bgBottom}:${p.accent}:${p.night}:${p.isLight}:${w.toInt()}x${h.toInt()}"
        if (key != baseKey || baseShaders == null) {
            baseKey = key
            baseShaders = arrayOf(
                LinearGradient(0f, 0f, 0f, h, intArrayOf(p.bgTop, p.bgBottom), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP),
                RadialGradient(
                    if (p.night) w * 0.30f else w * 0.34f, if (p.night) h * 0.52f else h * 0.48f,
                    max(w, h) * if (p.night) 0.65f else 0.60f,
                    intArrayOf(
                        withAlpha(p.accent, if (p.night) (if (p.isLight) 0.10f else 0.15f) else 0.12f),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                )
            )
        }
        val shaders = baseShaders!!
        paint.shader = shaders[0]
        canvas.drawRect(0f, 0f, w, h, paint)

        if (kind == WallpaperChoice.PHOTO && bg != null) {
            paint.shader = null
            val b = bg!!
            tmp.set(0f, 0f, w, h)
            canvas.drawBitmap(b, null, tmp, null)
            // darken a touch at night and while driving so cards stay readable
            if (p.night && nightDarken) {
                canvas.drawColor(if (p.glassLook == GlassThemeSpec.Look.CLEAR) 0x552A1D12 else 0x55000000)
            }
            if (dim > 0f) canvas.drawColor(withAlphaInt(0x000000, dim))
            return
        }

        // Studio / animated ambient scene.
        val t = if (animated) ((SystemClock.uptimeMillis() - start) / 1000f) else 0f
        paint.shader = shaders[1]
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        if (p.night) {
            // faint floor ellipse under the car
            stroke.color = withAlpha(p.accent, if (p.isLight) 0.20f else 0.28f)
            stroke.strokeWidth = 1.5f * resources.displayMetrics.density
            tmp.set(w * 0.04f, h * 0.71f, w * 0.62f, h * 0.84f)
            canvas.drawOval(tmp, stroke)
            stroke.color = withAlpha(p.accent, 0.12f)
            tmp.inset(w * 0.04f, h * 0.02f)
            canvas.drawOval(tmp, stroke)
        } else {
            stroke.color = withAlpha(0xFF000000.toInt(), 0.10f)
            stroke.strokeWidth = 1.5f * resources.displayMetrics.density
            tmp.set(w * 0.04f, h * 0.71f, w * 0.62f, h * 0.84f)
            canvas.drawOval(tmp, stroke)
        }
        if (animated) {
            // slow drifting light across the floor
            val cx = w * (0.15f + 0.25f * (0.5f + 0.5f * kotlin.math.sin(t * 0.35f)))
            val cy = h * 0.78f
            val r = w * 0.20f
            paint.shader = RadialGradient(cx, cy, r,
                intArrayOf(withAlpha(p.accent, 0.16f), Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(cx - r, cy - r, cx + r, cy + r, paint)
            paint.shader = null
            // The drift is very slow; ~15 fps is plenty and keeps the full-screen paint cheap.
            if (!animScheduled) {
                animScheduled = true
                postDelayed(animTick, 66L)
            }
        }
        if (dim > 0f) canvas.drawColor(withAlphaInt(0x000000, dim))
    }

    private fun withAlpha(color: Int, a: Float): Int = LookResolver.withAlpha(color, a)
    private fun withAlphaInt(color: Int, a: Float): Int =
        (color and 0x00FFFFFF) or (((a.coerceIn(0f, 1f) * 255f).toInt()) shl 24)
}

package com.overdrive.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Stylized map card: original abstract streets, a route line and a car marker. */
class MapBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var palette = DashPalettes.night
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val clip = Path()
    private val path = Path()
    private val rect = RectF()

    fun setPalette(p: DashboardPalette) {
        if (palette != p) {
            palette = p
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val p = palette
        val radius = 24f * d

        clip.reset()
        clip.addRoundRect(RectF(0f, 0f, w, h), radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)

        fill.color = p.mapBg
        canvas.drawRect(0f, 0f, w, h, fill)

        // Park and water accents.
        fill.color = p.mapPark
        path.reset()
        path.moveTo(w * 0.02f, h * 0.60f)
        path.quadTo(w * 0.16f, h * 0.50f, w * 0.28f, h * 0.60f)
        path.quadTo(w * 0.34f, h * 0.74f, w * 0.20f, h * 0.84f)
        path.quadTo(w * 0.06f, h * 0.80f, w * 0.02f, h * 0.60f)
        path.close()
        canvas.drawPath(path, fill)

        fill.color = p.mapWater
        path.reset()
        path.moveTo(w * 0.78f, h * 1.02f)
        path.quadTo(w * 0.82f, h * 0.78f, w * 0.95f, h * 0.72f)
        path.lineTo(w * 1.04f, h * 0.74f)
        path.lineTo(w * 1.04f, h * 1.04f)
        path.close()
        canvas.drawPath(path, fill)

        // Road network: casing then fill.
        drawRoad(canvas, p, d, 15f) {
            path.reset()
            path.moveTo(-w * 0.05f, h * 0.30f)
            path.lineTo(w * 0.30f, h * 0.33f)
            path.quadTo(w * 0.52f, h * 0.35f, w * 0.70f, h * 0.24f)
            path.lineTo(w * 1.05f, h * 0.19f)
        }
        drawRoad(canvas, p, d, 18f) {
            path.reset()
            path.moveTo(w * 0.14f, h * 1.05f)
            path.quadTo(w * 0.28f, h * 0.66f, w * 0.50f, h * 0.51f)
            path.quadTo(w * 0.68f, h * 0.38f, w * 0.98f, h * 0.36f)
        }
        drawRoad(canvas, p, d, 14f) {
            path.reset()
            path.moveTo(w * 0.80f, -h * 0.05f)
            path.quadTo(w * 0.74f, h * 0.28f, w * 0.63f, h * 0.55f)
            path.quadTo(w * 0.55f, h * 0.76f, w * 0.59f, h * 1.05f)
        }
        drawRoad(canvas, p, d, 10f) {
            path.reset()
            path.moveTo(w * 0.42f, h * 1.02f)
            path.lineTo(w * 0.49f, h * 0.66f)
            path.quadTo(w * 0.53f, h * 0.46f, w * 0.44f, h * 0.30f)
            path.lineTo(w * 0.39f, -h * 0.04f)
        }
        drawRoad(canvas, p, d, 9f) {
            path.reset()
            path.moveTo(w * 0.06f, h * 0.13f)
            path.quadTo(w * 0.28f, h * 0.10f, w * 0.58f, h * 0.12f)
            path.lineTo(w * 1.02f, h * 0.08f)
        }
        drawRoad(canvas, p, d, 8f) {
            path.reset()
            path.moveTo(w * 0.04f, h * 0.90f)
            path.quadTo(w * 0.24f, h * 0.93f, w * 0.44f, h * 0.88f)
            path.quadTo(w * 0.70f, h * 0.82f, w * 0.98f, h * 0.86f)
        }
        drawRoad(canvas, p, d, 8f) {
            path.reset()
            path.moveTo(w * 0.86f, h * 0.48f)
            path.lineTo(w * 1.03f, h * 0.52f)
        }
        // Navigation route.
        path.reset()
        path.moveTo(w * 0.18f, h * 0.82f)
        path.quadTo(w * 0.34f, h * 0.66f, w * 0.44f, h * 0.56f)
        path.quadTo(w * 0.55f, h * 0.45f, w * 0.74f, h * 0.30f)
        stroke.color = p.accent
        stroke.strokeWidth = 5f * d
        stroke.alpha = 60
        canvas.drawPath(path, stroke)
        stroke.alpha = 255
        canvas.drawPath(path, stroke)

        // Destination pin.
        val endX = w * 0.74f
        val endY = h * 0.30f
        fill.color = p.accent
        canvas.drawCircle(endX, endY, 8f * d, fill)
        fill.color = Color.WHITE
        canvas.drawCircle(endX, endY, 3.5f * d, fill)

        // Car marker with halo.
        val carX = w * 0.18f
        val carY = h * 0.82f
        fill.color = p.accent
        fill.alpha = 55
        canvas.drawCircle(carX, carY, 22f * d, fill)
        fill.alpha = 255
        canvas.drawCircle(carX, carY, 9f * d, fill)
        fill.color = Color.WHITE
        canvas.drawCircle(carX, carY, 4.5f * d, fill)
        fill.color = p.accent
        canvas.drawCircle(carX, carY, 2f * d, fill)

        canvas.restore()
    }

    private inline fun drawRoad(
        canvas: Canvas,
        p: DashboardPalette,
        d: Float,
        widthDp: Float,
        build: () -> Unit
    ) {
        build()
        stroke.pathEffect = null
        stroke.color = p.mapRoadEdge
        stroke.strokeWidth = widthDp * d + 4f * d
        canvas.drawPath(path, stroke)
        stroke.color = p.mapRoad
        stroke.strokeWidth = widthDp * d
        canvas.drawPath(path, stroke)
    }
}

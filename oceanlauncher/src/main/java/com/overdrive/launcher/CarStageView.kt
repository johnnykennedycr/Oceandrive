package com.overdrive.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import com.overdrive.rails.VehicleSnapshot

/**
 * Left-stage "car on the road" visual: original drawing inspired by modern car dashboards.
 * Shows a stylized car over perspective lanes, with turn-signal, blind-spot and charging cues.
 */
class CarStageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var palette = DashPalettes.night
    private var gear = VehicleSnapshot.UNKNOWN
    private var left = false
    private var right = false
    private var bsdLeft = false
    private var bsdRight = false
    private var charging = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val clipPath = Path()
    private val rect = RectF()
    private val path = Path()

    fun setPalette(p: DashboardPalette) {
        if (palette != p) {
            palette = p
            invalidate()
        }
    }

    fun setState(
        gear: Int,
        left: Boolean,
        right: Boolean,
        bsdLeft: Boolean,
        bsdRight: Boolean,
        charging: Boolean
    ) {
        if (this.gear == gear && this.left == left && this.right == right &&
            this.bsdLeft == bsdLeft && this.bsdRight == bsdRight && this.charging == charging
        ) return
        this.gear = gear
        this.left = left
        this.right = right
        this.bsdLeft = bsdLeft
        this.bsdRight = bsdRight
        this.charging = charging
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val p = palette
        val radius = 24f * d

        clipPath.reset()
        clipPath.addRoundRect(RectF(0f, 0f, w, h), radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        // Panel background gradient.
        fill.shader = LinearGradient(0f, 0f, 0f, h, p.panel, p.panelAlt, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = null

        // Horizon glow.
        fill.color = p.accent
        fill.alpha = if (p.night) 26 else 20
        canvas.drawOval(RectF(w * 0.10f, h * 0.04f, w * 0.90f, h * 0.34f), fill)
        fill.alpha = 255

        // Perspective road.
        val horizon = h * 0.22f
        val vpX = w * 0.5f
        path.reset()
        path.moveTo(vpX - w * 0.09f, horizon)
        path.lineTo(vpX + w * 0.09f, horizon)
        path.lineTo(w * 1.02f, h)
        path.lineTo(-w * 0.02f, h)
        path.close()
        fill.color = p.road
        canvas.drawPath(path, fill)

        // Lane boundaries.
        stroke.color = p.lane
        stroke.strokeWidth = 2.5f * d
        stroke.pathEffect = null
        canvas.drawLine(vpX - w * 0.085f, horizon, -w * 0.01f, h, stroke)
        canvas.drawLine(vpX + w * 0.085f, horizon, w * 1.01f, h, stroke)

        // Dashed lane dividers.
        stroke.pathEffect = DashPathEffect(floatArrayOf(16f * d, 14f * d), 0f)
        stroke.strokeWidth = 2f * d
        canvas.drawLine(vpX - w * 0.035f, horizon, w * 0.24f, h, stroke)
        canvas.drawLine(vpX + w * 0.035f, horizon, w * 0.76f, h, stroke)
        stroke.pathEffect = null

        // Car geometry.
        val carW = minOf(w * 0.44f, h * 0.26f)
        val carH = carW * 2.02f
        val cx = w * 0.5f
        val cy = h * 0.61f
        val leftEdge = cx - carW / 2f
        val rightEdge = cx + carW / 2f
        val top = cy - carH / 2f
        val bottom = cy + carH / 2f

        // Ground shadow.
        fill.color = 0x66000000
        canvas.drawOval(RectF(leftEdge - carW * 0.10f, bottom - carH * 0.06f, rightEdge + carW * 0.10f, bottom + carH * 0.07f), fill)

        // Blind-spot arcs behind the car.
        if (bsdLeft) drawBlindSpotArc(canvas, cx, cy, carW, carH, true, d)
        if (bsdRight) drawBlindSpotArc(canvas, cx, cy, carW, carH, false, d)

        // Wheels.
        fill.color = p.wheel
        val wheelW = carW * 0.14f
        val wheelH = carH * 0.16f
        val wheelOut = carW * 0.03f
        val frontY = top + carH * 0.14f
        val rearY = top + carH * 0.64f
        drawRound(canvas, leftEdge - wheelOut, frontY, wheelW, wheelH, 4f * d, fill)
        drawRound(canvas, rightEdge - wheelW + wheelOut, frontY, wheelW, wheelH, 4f * d, fill)
        drawRound(canvas, leftEdge - wheelOut, rearY, wheelW, wheelH, 4f * d, fill)
        drawRound(canvas, rightEdge - wheelW + wheelOut, rearY, wheelW, wheelH, 4f * d, fill)

        // Side mirrors.
        fill.color = p.carBodyShade
        drawRound(canvas, leftEdge - carW * 0.07f, top + carH * 0.20f, carW * 0.08f, carH * 0.045f, 3f * d, fill)
        drawRound(canvas, rightEdge - carW * 0.01f, top + carH * 0.20f, carW * 0.08f, carH * 0.045f, 3f * d, fill)

        // Body with metallic horizontal gradient.
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                leftEdge, 0f, rightEdge, 0f,
                intArrayOf(p.carBodyShade, p.carBody, p.carBody, p.carBodyShade),
                floatArrayOf(0f, 0.22f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        rect.set(leftEdge, top, rightEdge, bottom)
        canvas.drawRoundRect(rect, carW * 0.28f, carW * 0.28f, bodyPaint)

        // Cabin glass: windshield, roof, rear window.
        fill.color = p.carGlass
        rect.set(leftEdge + carW * 0.12f, top + carH * 0.22f, rightEdge - carW * 0.12f, top + carH * 0.36f)
        canvas.drawRoundRect(rect, carW * 0.10f, carW * 0.10f, fill)
        fill.color = p.carBodyShade
        rect.set(leftEdge + carW * 0.15f, top + carH * 0.38f, rightEdge - carW * 0.15f, top + carH * 0.56f)
        canvas.drawRoundRect(rect, carW * 0.08f, carW * 0.08f, fill)
        fill.color = p.carGlass
        rect.set(leftEdge + carW * 0.14f, top + carH * 0.58f, rightEdge - carW * 0.14f, top + carH * 0.72f)
        canvas.drawRoundRect(rect, carW * 0.09f, carW * 0.09f, fill)

        // Headlights and tail light strip.
        fill.color = p.carLight
        drawRound(canvas, leftEdge + carW * 0.10f, top + carH * 0.035f, carW * 0.20f, carH * 0.030f, 3f * d, fill)
        drawRound(canvas, rightEdge - carW * 0.30f, top + carH * 0.035f, carW * 0.20f, carH * 0.030f, 3f * d, fill)
        fill.color = p.carTail
        drawRound(canvas, leftEdge + carW * 0.10f, bottom - carH * 0.050f, carW * 0.80f, carH * 0.022f, 3f * d, fill)

        // Charging bolt cue near the rear.
        if (charging) {
            fill.color = p.accent
            fill.alpha = 210
            drawRound(canvas, cx - carW * 0.06f, bottom - carH * 0.14f, carW * 0.12f, carH * 0.045f, 5f * d, fill)
            fill.alpha = 255
        }

        // Turn signal glows on the matching front corners.
        if (left || right) {
            if (left) drawSignalGlow(canvas, leftEdge + carW * 0.10f, top + carH * 0.05f, carW * 0.26f, d, p)
            if (right) drawSignalGlow(canvas, rightEdge - carW * 0.36f, top + carH * 0.05f, carW * 0.26f, d, p)
        }

        canvas.restore()
    }

    private fun drawBlindSpotArc(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        carW: Float,
        carH: Float,
        leftSide: Boolean,
        d: Float
    ) {
        val p = palette
        val strokeW = 6f * d
        val rect = RectF(cx - carW * 0.95f, cy - carH * 0.55f, cx + carW * 0.95f, cy + carH * 0.55f)
        stroke.color = p.danger
        stroke.alpha = 190
        stroke.strokeWidth = strokeW
        stroke.pathEffect = null
        if (leftSide) {
            canvas.drawArc(rect, 150f, 60f, false, stroke)
        } else {
            canvas.drawArc(rect, -30f, 60f, false, stroke)
        }
        stroke.alpha = 255
        // Soft warning zone beside the car.
        fill.color = p.danger
        fill.alpha = 38
        val zone = if (leftSide) {
            RectF(cx - carW * 1.05f, cy - carH * 0.20f, cx - carW * 0.48f, cy + carH * 0.28f)
        } else {
            RectF(cx + carW * 0.48f, cy - carH * 0.20f, cx + carW * 1.05f, cy + carH * 0.28f)
        }
        canvas.drawOval(zone, fill)
        fill.alpha = 255
    }

    private fun drawSignalGlow(canvas: Canvas, x: Float, y: Float, r: Float, d: Float, p: DashboardPalette) {
        fill.color = p.warn
        fill.alpha = 70
        canvas.drawCircle(x, y, r, fill)
        fill.alpha = 150
        canvas.drawCircle(x, y, r * 0.55f, fill)
        fill.alpha = 255
        fill.color = p.warn
        canvas.drawCircle(x, y, 4f * d, fill)
    }

    private fun drawRound(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float, paint: Paint) {
        rect.set(x, y, x + w, y + h)
        canvas.drawRoundRect(rect, r, r, paint)
    }
}

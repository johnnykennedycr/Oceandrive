package com.overdrive.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView

fun Context.dp(v: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

fun Context.dpF(v: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

fun gradientBg(fill: Int, radiusDp: Float, stroke: Int? = null, strokeDp: Float = 1f, ctx: Context): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = ctx.dpF(radiusDp)
        if (stroke != null) setStroke(ctx.dpF(strokeDp).toInt().coerceAtLeast(1), stroke)
    }

fun LinearLayout.LayoutParams.weighted(weight: Float, w: Int = 0, h: Int = LinearLayout.LayoutParams.WRAP_CONTENT) =
    LinearLayout.LayoutParams(w, h, weight)

fun TextView.pillButton(
    fill: Int,
    textColor: Int,
    radiusDp: Float = 12f,
    padH: Int = 12,
    padV: Int = 7,
    sizeSp: Float = 12f,
    bold: Boolean = false,
    stroke: Int? = null
) {
    background = gradientBg(fill, radiusDp, stroke, 1f, context)
    setTextColor(textColor)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
    setPadding(context.dp(padH), context.dp(padV), context.dp(padH), context.dp(padV))
    gravity = Gravity.CENTER
    isClickable = true
    isFocusable = true
    minimumHeight = 0
    minimumWidth = 0
    includeFontPadding = false
}

fun Context.sectionLabel(text: String, color: Int): TextView = TextView(this).apply {
    this.text = text.uppercase()
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
    typeface = Typeface.create("sans-serif", Typeface.BOLD)
    letterSpacing = 0.12f
    setPadding(0, dp(12), 0, dp(6))
}

fun Context.textView(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        includeFontPadding = false
    }

fun Context.horizontalRow(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun Context.verticalColumn(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
}

fun Context.cardPanel(fill: Int, stroke: Int, radiusDp: Float = 18f): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = gradientBg(fill, radiusDp, stroke, 1f, this@cardPanel)
    setPadding(dp(14), dp(12), dp(14), dp(12))
}

fun View.setMargins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) {
    val lp = layoutParams
    if (lp is LinearLayout.LayoutParams) {
        lp.setMargins(l, t, r, b)
        layoutParams = lp
    } else if (lp is android.widget.FrameLayout.LayoutParams) {
        lp.setMargins(l, t, r, b)
        layoutParams = lp
    }
}

/** Short press-down scale/alpha animation for custom pill keys; returns false so clicks still fire. */
fun View.pressAnimation() {
    if (!isClickable) return
    setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate().cancel()
                v.animate().scaleX(0.90f).scaleY(0.90f).alpha(0.82f).setDuration(60L).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().cancel()
                v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(170L)
                    .setInterpolator(OvershootInterpolator(1.8f)).start()
            }
        }
        false
    }
}

/** Adds [pressAnimation] to the view and every clickable child (for view-based climate controls). */
fun View.applyPressAnimationsRecursively(includeSelf: Boolean = true) {
    if (includeSelf) pressAnimation()
    if (this is ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).applyPressAnimationsRecursively()
    }
}

/** Small chip selector: labels + selected index. */
class SegmentedControl(
    context: Context,
    private val labels: List<String>,
    private var selected: Int,
    private val look: ResolvedLook,
    private val onSelect: (Int) -> Unit
) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        rebuild()
    }
    fun setSelected(index: Int) {
        if (index == selected) return
        selected = index
        rebuild()
    }
    private fun rebuild() {
        removeAllViews()
        for (i in labels.indices) {
            val selected = i == selected
            val tv = TextView(context).apply {
                text = labels[i]
                pillButton(
                    fill = if (selected) look.accent else look.chipBg,
                    textColor = if (selected) look.onAccent else look.text,
                    radiusDp = 10f, padH = 12, padV = 7, sizeSp = 11.5f, bold = selected,
                    stroke = if (selected) null else LookResolver.withAlpha(look.text, 0.08f)
                )
                setOnClickListener { this@SegmentedControl.selected = i; rebuild(); onSelect(i) }
            }
            addView(tv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.dp(6)
            })
        }
    }
}

/** A labelled switch row. */
class SwitchRow(
    context: Context,
    title: String,
    subtitle: String?,
    private var checked: Boolean,
    private val look: ResolvedLook,
    private val onChange: (Boolean) -> Unit
) : LinearLayout(context) {
    private val titleView: TextView
    private val stateView: TextView
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(7), 0, context.dp(7))
        isClickable = true
        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        titleView = context.textView(title, 13f, look.text)
        texts.addView(titleView)
        if (!subtitle.isNullOrBlank()) {
            val sub = context.textView(subtitle, 11f, look.textMuted)
            sub.setPadding(0, context.dp(2), 0, 0)
            texts.addView(sub)
        }
        addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(10) })
        stateView = context.textView("", 11.5f, look.textMuted, bold = true)
        renderState()
        addView(stateView)
        setOnClickListener {
            checked = !checked
            renderState()
            onChange(checked)
        }
    }

    private fun renderState() {
        stateView.text = if (checked) "Ligado" else "Desligado"
        stateView.pillButton(if (checked) look.accentSoft else look.chipBg, if (checked) look.accent else look.textMuted, 16f, 10, 5, 11f, true)
        // pillButton makes the pill clickable; left clickable it swallows taps on the
        // "Ligado/Desligado" button instead of letting the row toggle.
        stateView.isClickable = false
        stateView.isFocusable = false
    }
}

/** Simple labelled action row / button. */
fun Context.actionButton(text: String, look: ResolvedLook, primary: Boolean = false, onClick: () -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        pillButton(
            fill = if (primary) look.accent else look.chipBg,
            textColor = if (primary) look.onAccent else look.text,
            radiusDp = 12f, padH = 14, padV = 9, sizeSp = 12f, bold = primary,
            stroke = if (primary) null else LookResolver.withAlpha(look.text, 0.10f)
        )
        setOnClickListener { onClick() }
    }

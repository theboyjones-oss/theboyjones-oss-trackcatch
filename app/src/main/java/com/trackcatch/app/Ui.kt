package com.trackcatch.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

object Ui {
    val BLACK = Color.rgb(5, 8, 6)
    val SURFACE = Color.rgb(14, 26, 18)
    val DEEP = Color.rgb(15, 61, 34)
    val GREEN = Color.rgb(29, 185, 84)
    val BRIGHT = Color.rgb(60, 255, 122)
    val TEXT = Color.rgb(242, 255, 245)
    val MUTED = Color.rgb(143, 184, 154)
    val BORDER = Color.rgb(31, 90, 52)
    val RED = Color.rgb(255, 107, 107)

    fun dp(c: Context, v: Number) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()

    fun text(c: Context, s: CharSequence = "", size: Float = 15f, color: Int = TEXT, bold: Boolean = false) = TextView(c).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun rounded(color: Int, radius: Float, stroke: Int? = null, strokeWidth: Int = 2) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (stroke != null) setStroke(strokeWidth, stroke)
    }

    /** Pill-shaped button. primary = bright green on black text; otherwise outlined. */
    fun button(c: Context, label: String, primary: Boolean = false, onClick: () -> Unit) = TextView(c).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(if (primary) BLACK else BRIGHT)
        val pad = dp(c, 14)
        setPadding(pad + dp(c, 4), dp(c, 10), pad + dp(c, 4), dp(c, 10))
        val bg = rounded(if (primary) BRIGHT else Color.TRANSPARENT, dp(c, 24).toFloat(), if (primary) null else BORDER, dp(c, 1.5f))
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 60, 255, 122)), bg, null)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    fun card(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(SURFACE, dp(c, 18).toFloat(), BORDER, dp(c, 1))
        val p = dp(c, 16)
        setPadding(p, p, p, p)
    }

    fun vlp(c: Context, top: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { topMargin = dp(c, top) }

    fun row(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    fun singleLine(t: TextView) = t.apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }

    fun statusLabel(status: String) = when (status) {
        "ADDED" -> "Saved to playlist"
        "ALREADY_IN_PLAYLIST" -> "Already in playlist"
        "IDENTIFIED" -> "Identified (not saved)"
        "NOT_ON_YOUTUBE" -> "Not found on YouTube Music"
        "NO_MATCH" -> "No match"
        else -> "Failed"
    }

    fun statusColor(status: String) = when (status) {
        "ADDED", "ALREADY_IN_PLAYLIST" -> BRIGHT
        "IDENTIFIED", "NOT_ON_YOUTUBE" -> GREEN
        else -> RED
    }
}

/** The big circular Catch Song button with a 30-second countdown ring. */
class CatchButtonView(c: Context) : View(c) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-black", Typeface.BOLD) }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val arc = RectF()
    private var pulse = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
    }

    var busy = false
        set(v) { field = v; if (v && !animator.isStarted) animator.start() else if (!v) { animator.cancel(); pulse = 0f }; invalidate() }
    var secondsLeft = 30
        set(v) { field = v; invalidate() }
    var caption = "SONG"
        set(v) { field = v; invalidate() }

    init { isClickable = true; isFocusable = true; contentDescription = "Catch Song" }

    override fun onMeasure(w: Int, h: Int) {
        val size = min(MeasureSpec.getSize(w), Ui.dp(context, 250))
        setMeasuredDimension(MeasureSpec.getSize(w), size)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(width, height) / 2f - Ui.dp(context, 14)
        // Pulse halo while listening
        if (busy) {
            fill.color = Color.argb((90 * (1 - pulse)).toInt(), 60, 255, 122)
            canvas.drawCircle(cx, cy, r + Ui.dp(context, 12) * pulse, fill)
        }
        fill.color = if (isPressed) Ui.GREEN else Ui.DEEP
        canvas.drawCircle(cx, cy, r, fill)
        // Track ring
        ring.strokeWidth = Ui.dp(context, 7).toFloat()
        ring.color = Ui.BORDER
        canvas.drawCircle(cx, cy, r - Ui.dp(context, 10), ring)
        arc.set(cx - r + Ui.dp(context, 10), cy - r + Ui.dp(context, 10), cx + r - Ui.dp(context, 10), cy + r - Ui.dp(context, 10))
        ring.color = Ui.BRIGHT
        val sweep = if (busy) 360f * secondsLeft / 30f else 360f
        canvas.drawArc(arc, -90f, sweep, false, ring)

        label.color = Ui.TEXT
        small.color = Ui.BRIGHT
        if (busy) {
            label.textSize = r * 0.55f
            canvas.drawText("$secondsLeft", cx, cy + label.textSize * 0.25f, label)
            small.textSize = r * 0.13f
            canvas.drawText(caption, cx, cy + r * 0.5f, small)
        } else {
            label.textSize = r * 0.24f
            canvas.drawText("CATCH", cx, cy - label.textSize * 0.1f, label)
            canvas.drawText("SONG", cx, cy + label.textSize * 0.95f, label)
        }
    }

    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }
}

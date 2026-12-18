package com.richard.btguard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * meters = null means "distance unknown". linked = connected right now (drawn green).
 * angle is only for spreading dots around the radar.
 */
class RadarDot(val label: String, val meters: Float?, val angle: Float, val linked: Boolean = false)

class RadarView(ctx: Context) : View(ctx) {

    var dots: List<RadarDot> = emptyList()
        set(v) {
            field = v
            invalidate()
        }

    private val dn = ctx.resources.displayMetrics.density
    var accent = Color.parseColor("#22D3EE")
    private val green = Color.parseColor("#4ADE80")
    var muted = Color.parseColor("#4B6A93")
    var lineC = Color.parseColor("#1B2A44")
    var faint = Color.parseColor("#10203A")
    private var sweep = 0f

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dn; color = lineC
    }
    private val ringDash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dn; color = accent
        pathEffect = DashPathEffect(floatArrayOf(4 * dn, 5 * dn), 0f)
    }
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dn; color = faint
    }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dn; color = accent
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE; textSize = 11 * dn
    }

    private val anim = object : Runnable {
        override fun run() {
            sweep = (sweep + 2.5f) % 360f
            invalidate()
            postOnAnimation(this)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postOnAnimation(anim)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(anim)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, (width * 0.8f).toInt())
    }

    private fun frac(m: Float): Float = when {
        m <= 2f -> m / 2f * 0.33f
        m <= 5f -> 0.33f + (m - 2f) / 3f * 0.33f
        m <= 12f -> 0.66f + (m - 5f) / 7f * 0.34f
        else -> 1f
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 16 * dn
        ring.color = lineC
        ringDash.color = accent
        cross.color = faint
        trail.color = accent

        c.drawLine(cx, cy - r, cx, cy + r, cross)
        c.drawLine(cx - r, cy, cx + r, cy, cross)
        c.drawCircle(cx, cy, r * 0.33f, ringDash)
        c.drawCircle(cx, cy, r * 0.66f, ring)
        c.drawCircle(cx, cy, r, ring)

        // ring labels sit on the vertical axis so they never collide
        text.color = muted
        text.textAlign = Paint.Align.LEFT
        c.drawText("2M", cx + 4 * dn, cy - r * 0.33f - 3 * dn, text)
        c.drawText("5M", cx + 4 * dn, cy - r * 0.66f - 3 * dn, text)
        c.drawText("12M", cx + 4 * dn, cy - r - 3 * dn, text)

        for (i in 0..24) {
            trail.alpha = (80 * (1f - i / 25f)).toInt()
            val a = Math.toRadians((sweep - i * 1.6f).toDouble())
            c.drawLine(cx, cy, cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat(), trail)
        }

        fill.color = Color.parseColor("#E6F4FF")
        c.drawCircle(cx, cy, 4 * dn, fill)

        for (d in dots) {
            val m = d.meters
            // linked devices without a measurable distance sit on the inner ring
            val rr = when {
                m != null -> r * frac(m)
                d.linked -> r * 0.33f
                else -> r
            }
            val a = Math.toRadians(d.angle.toDouble())
            val x = cx + rr * cos(a).toFloat()
            val y = cy + rr * sin(a).toFloat()
            val col = if (d.linked) green else if (m != null) accent else muted

            if (m != null) {
                fill.color = col
                c.drawCircle(x, y, 6 * dn, fill)
                ring.color = col
                c.drawCircle(x, y, 12 * dn, ring)
            } else {
                ring.color = col
                c.drawCircle(x, y, 6 * dn, ring)
                if (d.linked) c.drawCircle(x, y, 12 * dn, ring)
            }
            ring.color = lineC

            val label = when {
                m != null -> d.label + " " + "%.1f".format(m) + "m"
                d.linked -> d.label + " LINKED"
                else -> d.label
            }
            text.color = col
            val w = text.measureText(label)
            var left = x + 14 * dn
            if (left + w > width - 4 * dn) left = x - 14 * dn - w
            if (left < 4 * dn) left = 4 * dn
            val ty = if (y - 10 * dn < 14 * dn) y + 22 * dn else y - 10 * dn
            c.drawText(label, left, ty, text)
        }
    }
}

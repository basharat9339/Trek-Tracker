package com.basharat.trektracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.roundToInt

class ElevationProfileView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var xs = DoubleArray(0)   // cumulative distance (m)
    private var ys = DoubleArray(0)   // elevation (m)
    private val dp = resources.displayMetrics.density

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(46, 125, 50); style = Paint.Style.STROKE; strokeWidth = 2.5f * dp
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 46, 125, 50); style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(60, 128, 128, 128); strokeWidth = 1f * dp
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY; textSize = 11f * dp
    }

    fun setTrek(t: Trek) {
        val p = t.points
        // Downsample very long tracks for drawing.
        val step = max(1, p.size / 1500)
        val dx = ArrayList<Double>()
        val dy = ArrayList<Double>()
        var d = 0.0
        for (i in p.indices) {
            if (i > 0) d += TrekMath.dist(p[i - 1].lat, p[i - 1].lon, p[i].lat, p[i].lon)
            if (i % step == 0 || i == p.size - 1) { dx.add(d); dy.add(p[i].ele) }
        }
        xs = dx.toDoubleArray(); ys = dy.toDoubleArray()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (xs.size < 2 || xs.last() <= 0.0) {
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("Not enough data for a profile", w / 2, h / 2, textPaint)
            return
        }
        val padL = 46 * dp; val padR = 10 * dp; val padT = 10 * dp; val padB = 20 * dp
        var minE = ys.min(); var maxE = ys.max()
        if (maxE - minE < 20) { val mid = (maxE + minE) / 2; minE = mid - 10; maxE = mid + 10 }
        val maxX = xs.last()
        val cw = w - padL - padR
        val ch = h - padT - padB
        fun px(x: Double) = padL + (x / maxX * cw).toFloat()
        fun py(y: Double) = padT + ((maxE - y) / (maxE - minE) * ch).toFloat()

        // grid
        for (i in 0..3) {
            val y = padT + ch * i / 3f
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
            val e = maxE - (maxE - minE) * i / 3.0
            textPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("${e.roundToInt()} m", padL - 4 * dp, y + 4 * dp, textPaint)
        }

        val line = Path()
        val fill = Path()
        fill.moveTo(px(xs[0]), padT + ch)
        for (i in xs.indices) {
            val x = px(xs[i]); val y = py(ys[i])
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            fill.lineTo(x, y)
        }
        fill.lineTo(px(xs.last()), padT + ch)
        fill.close()
        canvas.drawPath(fill, fillPaint)
        canvas.drawPath(line, linePaint)

        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("0", padL, h - 4 * dp, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(TrekMath.fmtDist(maxX), w - padR, h - 4 * dp, textPaint)
    }
}

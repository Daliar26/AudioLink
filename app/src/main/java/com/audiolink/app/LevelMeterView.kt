package com.audiolink.app
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.log10
import kotlin.math.min
class LevelMeterView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null, defStyle: Int = 0) : View(context, attrs, defStyle) {
    private var level = 0f
    private val density = resources.displayMetrics.density
    private val stroke = 13f*density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE; strokeWidth=stroke; strokeCap=Paint.Cap.ROUND; color=Color.argb(46,140,140,150) }
    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE; strokeWidth=stroke; strokeCap=Paint.Cap.ROUND }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE; strokeWidth=2f*density; color=Color.argb(70,140,140,150) }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER; typeface=Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER; color=Color.argb(150,140,140,150) }
    private val arc = RectF()
    private var text = "−∞"
    var caption: String = "дБ"
    private val hsv = floatArrayOf(120f, 0.85f, 0.95f)
    fun setLevel(v: Float) {
        val target = v.coerceIn(0f, 1f)
        level += (target - level)*0.35f
        if (level < 0.0015f) level = 0f
        val db = if (level > 0.002f) 20f*log10(level) else -99f
        text = if (db <= -98f) "−∞" else String.format(Locale.US, "%.0f", db)
        invalidate()
    }
    fun reset() { level = 0f; text = "−∞"; invalidate() }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w/2f; val cy = h/2f
        val r = min(cx, cy) - stroke/2f - 2f*density
        if (r <= 0f) return
        arc.set(cx-r, cy-r, cx+r, cy+r)
        val startAngle = 135f; val sweepAngle = 270f
        c.drawArc(arc, startAngle, sweepAngle, false, bgPaint)
        for (i in 0..10) {
            val a = Math.toRadians((startAngle + sweepAngle*i/10f).toDouble())
            val inner = r - stroke*0.75f; val outer = r - stroke*0.25f
            c.drawLine(cx+(inner*kotlin.math.cos(a)).toFloat(), cy+(inner*kotlin.math.sin(a)).toFloat(), cx+(outer*kotlin.math.cos(a)).toFloat(), cy+(outer*kotlin.math.sin(a)).toFloat(), tickPaint)
        }
        hsv[0] = (120f - 120f*level).coerceIn(0f, 120f)
        val color = Color.HSVToColor(hsv)
        if (level > 0.001f) c.drawArc(arc, startAngle, sweepAngle*level, false, fgPaint.apply { this.color = color })
        valuePaint.color = if (level > 0.001f) color else Color.argb(170,150,150,160)
        valuePaint.textSize = r*0.62f
        c.drawText(text, cx, cy + valuePaint.textSize*0.22f, valuePaint)
        subPaint.textSize = r*0.24f
        c.drawText(caption, cx, cy - r*0.52f, subPaint)
        c.drawText(if (level > 0.001f) "УРОВЕНЬ" else "НЕТ СИГНАЛА", cx, cy + r*0.78f, subPaint)
    }
}

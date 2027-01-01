package app.sahab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

fun Context.dp(v: Float) = v * resources.displayMetrics.density
fun View.dp(v: Float) = context.dp(v)

object Palette {
    const val BG_TOP = 0xFF16233A.toInt()
    const val BG_BOTTOM = 0xFF0B1220.toInt()
    const val CARD = 0xFFFFFFFF.toInt()
    const val PAGE = 0xFFEEF1F8.toInt()
    const val TEXT = 0xFF1B2A5E.toInt()
    const val DIM = 0xFF4A5680.toInt()
    const val RAIN = 0xFF3D6BFF.toInt()
    const val LINE = 0x261B2A5E
    /** Light text for dark surfaces: the map's controls and the home-screen widget. */
    const val ON_DARK = 0xFFF2F5FA.toInt()
    const val ON_DARK_DIM = 0xFFA6B1C2.toInt()

    /** Soft tile colours and their ink, for the coloured cards. */
    val TILES = listOf(
        0xFFD9F1E4.toInt() to 0xFF12452C.toInt(), 0xFFFFE9C7.toInt() to 0xFF5A3600.toInt(),
        0xFFE7E0FF.toInt() to 0xFF2E1F6B.toInt(), 0xFFFFDEDE.toInt() to 0xFF6B1D1D.toInt(),
        0xFFD6E4FF.toInt() to 0xFF1B2A5E.toInt(), 0xFFD3F1F4.toInt() to 0xFF0E4A52.toInt(),
    )

    private val tStops = floatArrayOf(-20f, -5f, 5f, 12f, 20f, 28f, 36f, 45f)
    private val tCols = intArrayOf(
        0xFF6A3D9A.toInt(), 0xFF3A5FCD.toInt(), 0xFF2FA4D8.toInt(), 0xFF3CC29A.toInt(),
        0xFFE6D84A.toInt(), 0xFFF59B33.toInt(), 0xFFE2463A.toInt(), 0xFF8E1B3A.toInt(),
    )

    fun temp(t: Double): Int = ramp(t.toFloat(), tStops, tCols)

    // Rain rate in mm per hour.
    private val rStops = floatArrayOf(0.1f, 0.5f, 2f, 6f, 15f, 40f)
    private val rCols = intArrayOf(
        0x505AA0FF, 0x963D7BFF.toInt(), 0xB42EC4B6.toInt(), 0xC8FFD23F.toInt(), 0xDCFF5A5F.toInt(), 0xE6C04BFF.toInt(),
    )

    fun rain(mmPerHour: Float): Int = if (mmPerHour < 0.1f) 0 else ramp(mmPerHour, rStops, rCols)

    fun ramp(v: Float, stops: FloatArray, cols: IntArray): Int {
        if (v <= stops[0]) return cols[0]
        for (i in 1 until stops.size) {
            if (v <= stops[i]) {
                val f = (v - stops[i - 1]) / (stops[i] - stops[i - 1])
                return mix(cols[i - 1], cols[i], f)
            }
        }
        return cols.last()
    }

    fun mix(a: Int, b: Int, f: Float): Int {
        fun ch(s: Int) = (((a shr s) and 255) + (((b shr s) and 255) - ((a shr s) and 255)) * f).toInt() and 255
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Rain over the next two hours, as a filled curve; now is on the right in Arabic and on the left in English. */
class NextHourView(ctx: Context) : View(ctx) {
    var quarters: List<Quarter> = emptyList()
    var now = 0L
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        minimumHeight = dp(130f).toInt()
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), dp(130f).toInt())
    }

    private fun level(mmQuarter: Double): Float = min(1.0, sqrt(mmQuarter * 4 / 12.0)).toFloat()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val left = dp(48f)
        val top = dp(8f)
        val bottom = height - dp(26f)
        val h = bottom - top
        val plotW = w - left - dp(4f)
        val right = w - dp(4f)
        // Guide lines: light, moderate, heavy.
        p.textSize = dp(11f)
        p.typeface = Typeface.DEFAULT
        fun fx(x: Float) = if (L.en) w - x else x
        fun fa(a: Paint.Align) = if (!L.en) a else when (a) { Paint.Align.LEFT -> Paint.Align.RIGHT; Paint.Align.RIGHT -> Paint.Align.LEFT; else -> a }
        for ((rate, name) in listOf(1.0 to L.t("خفيف", "light"), 4.0 to L.t("معتدل", "moderate"), 10.0 to L.t("غزير", "heavy"))) {
            val y = bottom - h * level(rate / 4)
            p.color = Palette.LINE
            p.strokeWidth = dp(1f)
            c.drawLine(fx(left), y, fx(right), y, p)
            p.color = Palette.DIM
            p.textAlign = fa(Paint.Align.LEFT)
            c.drawText(name, fx(dp(2f)), y + dp(4f), p)
        }
        p.color = Palette.LINE
        c.drawLine(fx(left), bottom, fx(right), bottom, p)
        val span = 7200f
        fun x(t: Long) = right - plotW * ((t - now).coerceIn(0, 7200).toFloat() / span)
        val pts = quarters.filter { it.t + 900 > now && it.t < now + 7200 + 900 }
        if (pts.isNotEmpty()) {
            val path = Path()
            path.moveTo(right, bottom)
            // Each 15-minute amount is placed at the middle of its quarter.
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()
            xs.add(right); ys.add(bottom - h * level(pts.first().precip))
            for (q in pts) {
                xs.add(x(q.t + 450)); ys.add(bottom - h * level(q.precip))
            }
            xs.add(right - plotW); ys.add(ys.last())
            path.lineTo(xs[0], ys[0])
            for (i in 1 until xs.size) {
                val mx = (xs[i - 1] + xs[i]) / 2
                path.cubicTo(mx, ys[i - 1], mx, ys[i], xs[i], ys[i])
            }
            path.lineTo(right - plotW, bottom)
            path.close()
            p.shader = LinearGradient(0f, top, 0f, bottom, 0xFF7DBBFF.toInt(), 0x663D7BFF, Shader.TileMode.CLAMP)
            p.style = Paint.Style.FILL
            // In English time runs left to right, so the curve is mirrored.
            c.save()
            if (L.en) c.scale(-1f, 1f, w / 2f, 0f)
            c.drawPath(path, p)
            c.restore()
            p.shader = null
        }
        // Time ticks.
        p.color = Palette.DIM
        p.textAlign = Paint.Align.CENTER
        val labels = if (L.en) listOf("Now", "30 min", "60 min", "90 min", "120 min") else listOf("الآن", "30 د", "60 د", "90 د", "120 د")
        for (i in 0..4) {
            val xx = right - plotW * i / 4f
            p.textAlign = fa(when (i) { 0 -> Paint.Align.RIGHT; 4 -> Paint.Align.LEFT; else -> Paint.Align.CENTER })
            c.drawText(labels[i], fx(xx), height - dp(8f), p)
        }
    }
}

/** The next 48 hours: a coloured sky band, temperature line and rain chance. Now comes first in reading order. */
class HourlyView(ctx: Context) : View(ctx) {
    var hours: List<Hour> = emptyList()
        set(v) { field = v; requestLayout(); invalidate() }
    var fc: Forecast? = null
    private val col get() = dp(58f)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(max(1, (hours.size * col).toInt()), dp(196f).toInt())
    }

    override fun onDraw(c: Canvas) {
        val f = fc ?: return
        if (hours.isEmpty()) return
        val w = width.toFloat()
        fun cx(i: Int) = if (L.en) (i + 0.5f) * col else w - (i + 0.5f) * col
        val yLabel = dp(18f)
        val yIcon = dp(42f)
        val bandTop = dp(64f)
        val bandH = dp(10f)
        val tTop = dp(104f)
        val tBot = dp(150f)
        val yProb = dp(178f)
        // Day separators.
        val cal = Calendar.getInstance(f.tz)
        for ((i, h) in hours.withIndex()) {
            cal.timeInMillis = h.t * 1000
            if (i > 0 && cal.get(Calendar.HOUR_OF_DAY) == 0) {
                val x = if (L.en) i * col else w - i * col
                p.color = Palette.LINE; p.strokeWidth = dp(1f)
                c.drawLine(x, dp(4f), x, height.toFloat(), p)
                p.color = Palette.DIM; p.textSize = dp(10f); p.textAlign = if (L.en) Paint.Align.LEFT else Paint.Align.RIGHT
                c.drawText(Fmt.time(h.t, f.tz, "EEEE"), if (L.en) x + dp(4f) else x - dp(4f), dp(8f) + dp(4f), p)
            }
        }
        // Band.
        for ((i, h) in hours.withIndex()) {
            p.color = Wmo.band(h)
            val l = if (L.en) i * col else w - (i + 1) * col
            c.drawRect(l, bandTop, l + col + 1, bandTop + bandH, p)
        }
        // Labels and icons.
        p.textAlign = Paint.Align.CENTER
        for ((i, h) in hours.withIndex()) {
            p.color = if (i == 0) Palette.TEXT else Palette.DIM
            p.textSize = dp(12f)
            p.typeface = if (i == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            c.drawText(if (i == 0) L.t("الآن", "Now") else Fmt.hour(h.t, f.tz), cx(i), yLabel, p)
            Icons.draw(c, Wmo.kind(h.code), h.isDay, cx(i), yIcon, dp(26f))
        }
        p.typeface = Typeface.DEFAULT
        // Temperature line.
        val temps = hours.map { it.temp }.filter { !it.isNaN() }
        if (temps.isNotEmpty()) {
            val lo = temps.min(); val hi = max(temps.max(), lo + 1)
            fun ty(t: Double) = (tBot - (tBot - tTop) * ((t - lo) / (hi - lo))).toFloat()
            val path = Path()
            hours.forEachIndexed { i, h ->
                if (i == 0) path.moveTo(cx(i), ty(h.temp)) else {
                    val mx = (cx(i - 1) + cx(i)) / 2
                    path.cubicTo(mx, ty(hours[i - 1].temp), mx, ty(h.temp), cx(i), ty(h.temp))
                }
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(2.5f); p.color = 0xCC1B2A5E.toInt()
            c.drawPath(path, p)
            p.style = Paint.Style.FILL
            p.textSize = dp(13f)
            hours.forEachIndexed { i, h ->
                p.color = Palette.temp(h.temp)
                c.drawCircle(cx(i), ty(h.temp), dp(3.5f), p)
                p.color = Palette.TEXT
                c.drawText(Fmt.temp(h.temp), cx(i), ty(h.temp) - dp(8f), p)
            }
        }
        // Rain chance.
        p.textSize = dp(11f)
        hours.forEachIndexed { i, h ->
            if (h.prob >= 10) {
                p.color = Palette.RAIN
                c.drawText("${h.prob}%", cx(i), yProb, p)
                if (h.precip >= 0.1) {
                    p.color = Palette.DIM; p.textSize = dp(9f)
                    c.drawText(String.format(AR, L.t("%.1f مم", "%.1f mm"), h.precip), cx(i), yProb + dp(13f), p)
                    p.textSize = dp(11f)
                }
            }
        }
    }
}

/** Ten days with a temperature range bar on a common scale. Tap a day for details. */
class WeekView(ctx: Context) : View(ctx) {
    var fc: Forecast? = null
        set(v) { field = v; open = -1; requestLayout(); invalidate() }
    /** Small form beside today's box: seven short rows, and a tap goes to the box around it. */
    var compact = false
        set(v) { field = v; open = -1; requestLayout(); invalidate() }
    /** Called on each tap in the full form, so the full view stays open while it is used. */
    var onTap: (() -> Unit)? = null
    private var open = -1
    private val rowH get() = dp(54f)
    private val smallH get() = dp(29f)
    private val extraH get() = dp(46f)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(w: Int, h: Int) {
        val n = fc?.days?.size ?: 0
        if (compact) { setMeasuredDimension(MeasureSpec.getSize(w), (minOf(n, 7) * smallH).toInt() + 1); return }
        setMeasuredDimension(MeasureSpec.getSize(w), (n * rowH + if (open >= 0) extraH else 0f).toInt() + 1)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (compact) return false
        if (e.action == MotionEvent.ACTION_DOWN) return true
        if (e.action == MotionEvent.ACTION_UP) {
            onTap?.invoke()
            var y = 0f
            val days = fc?.days ?: return true
            for (i in days.indices) {
                val h = rowH + if (i == open) extraH else 0f
                if (e.y < y + h) {
                    open = if (open == i) -1 else i
                    requestLayout(); invalidate(); performClick()
                    break
                }
                y += h
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun drawSmall(c: Canvas, f: Forecast) {
        val w = width.toFloat()
        fun xs(d: Float) = if (L.en) d else w - d
        var y = 0f
        for ((i, d) in f.days.take(7).withIndex()) {
            val cy = y + smallH / 2
            p.textSize = dp(13f); p.color = Palette.TEXT
            p.textAlign = if (L.en) Paint.Align.LEFT else Paint.Align.RIGHT
            p.typeface = if (i == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            c.drawText(if (i == 0) L.t("اليوم", "Today") else Fmt.time(d.t, f.tz, if (L.en) "EEE" else "EEEE"), xs(dp(2f)), cy + dp(4.5f), p)
            p.typeface = Typeface.DEFAULT
            Icons.draw(c, Wmo.kind(d.code), true, xs(w * 0.52f), cy, dp(20f))
            p.textAlign = Paint.Align.CENTER
            p.color = Palette.TEXT
            c.drawText(Fmt.temp(d.max), xs(w - dp(44f)), cy + dp(4.5f), p)
            p.color = Palette.DIM
            c.drawText(Fmt.temp(d.min), xs(w - dp(15f)), cy + dp(4.5f), p)
            y += smallH
        }
    }

    override fun onDraw(c: Canvas) {
        val f = fc ?: return
        if (f.days.isEmpty()) return
        if (compact) { drawSmall(c, f); return }
        val w = width.toFloat()
        val lo = f.days.minOf { it.min }
        val hi = max(f.days.maxOf { it.max }, lo + 1)
        // In reading order: day | icon | chance | bar. The bar runs cold to hot from left to right in both languages.
        val xDay = if (L.en) dp(4f) else w - dp(4f)
        val xIcon = if (L.en) dp(96f) else w - dp(96f)
        val xProb = if (L.en) dp(134f) else w - dp(134f)
        val barR = if (L.en) w - dp(44f) else w - dp(196f)
        val barL = if (L.en) dp(196f) else dp(44f)
        val start = if (L.en) Paint.Align.LEFT else Paint.Align.RIGHT
        var y = 0f
        for ((i, d) in f.days.withIndex()) {
            val cy = y + rowH / 2
            p.textSize = dp(15f)
            p.color = Palette.TEXT
            p.textAlign = start
            p.typeface = if (i == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            c.drawText(if (i == 0) L.t("اليوم", "Today") else Fmt.time(d.t, f.tz, "EEEE"), xDay, cy + dp(5f), p)
            p.typeface = Typeface.DEFAULT
            Icons.draw(c, Wmo.kind(d.code), true, xIcon, cy, dp(28f))
            if (d.prob >= 10) {
                p.textSize = dp(12f); p.color = Palette.RAIN; p.textAlign = Paint.Align.CENTER
                c.drawText("${d.prob}%", xProb, cy + dp(4f), p)
            }
            fun bx(t: Double) = (barL + (barR - barL) * ((t - lo) / (hi - lo))).toFloat()
            val l = bx(d.min); val r = bx(d.max)
            p.color = Palette.LINE
            c.drawRoundRect(RectF(barL, cy - dp(3f), barR, cy + dp(3f)), dp(3f), dp(3f), p)
            p.shader = LinearGradient(l, 0f, r, 0f, Palette.temp(d.min), Palette.temp(d.max), Shader.TileMode.CLAMP)
            c.drawRoundRect(RectF(l, cy - dp(4f), max(r, l + dp(8f)), cy + dp(4f)), dp(4f), dp(4f), p)
            p.shader = null
            p.textSize = dp(14f); p.color = Palette.DIM; p.textAlign = Paint.Align.LEFT
            c.drawText(Fmt.temp(d.min), l - dp(36f), cy + dp(5f), p)
            p.color = Palette.TEXT; p.textAlign = Paint.Align.LEFT
            c.drawText(Fmt.temp(d.max), max(r, l + dp(8f)) + dp(6f), cy + dp(5f), p)
            y += rowH
            if (i == open) {
                p.textSize = dp(12f); p.color = Palette.DIM; p.textAlign = start
                val l1 = Wmo.text(d.code) + L.t("  •  المطر ", "  •  rain ") + String.format(AR, L.t("%.1f مم", "%.1f mm"), d.precip) +
                    L.t("  •  الريح حتى ", "  •  wind up to ") + Fmt.num(d.wind) + L.t(" كم/س", " km/h")
                val l2 = L.t("الشروق ", "Sunrise ") + Fmt.hour(d.sunrise, f.tz) + L.t("  •  الغروب ", "  •  sunset ") + Fmt.hour(d.sunset, f.tz) +
                    L.t("  •  الأشعة فوق البنفسجية ", "  •  UV ") + Fmt.num(d.uv)
                c.drawText(l1, xDay, y + dp(16f), p)
                c.drawText(l2, xDay, y + dp(36f), p)
                y += extraH
            }
            p.color = Palette.LINE; p.strokeWidth = dp(1f)
            c.drawLine(0f, y, w, y, p)
        }
    }
}

/** Large symbol for the current weather. */
class SymbolView(ctx: Context) : View(ctx) {
    var kind = Kind.CLEAR
    var day = true
    override fun onDraw(c: Canvas) {
        Icons.draw(c, kind, day, width / 2f, height / 2f, min(width, height) * 0.9f)
    }
}

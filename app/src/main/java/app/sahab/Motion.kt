package app.sahab

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Small motion helpers. All of them stay still when the phone's animations are turned off. */
object Motion {
    fun on(): Boolean = ValueAnimator.areAnimatorsEnabled()

    /** Seconds since boot, for views that draw themselves frame by frame. */
    fun now(): Float = (SystemClock.uptimeMillis() % 3_600_000L) / 1000f

    /** Cards rise and fade in one after another when the screen first opens. */
    fun enter(views: List<View>, rise: Float) {
        if (!on()) return
        views.forEachIndexed { i, v ->
            v.alpha = 0f
            v.translationY = rise
            v.animate().alpha(1f).translationY(0f).setStartDelay(60L * i).setDuration(520)
                .setInterpolator(DecelerateInterpolator(1.6f)).start()
        }
    }

    private val counting = HashMap<TextView, ValueAnimator>()

    /** The temperature counts up (or down) to its new value. */
    fun countTo(t: TextView, from: Double, to: Double) {
        counting.remove(t)?.cancel()
        if (!on() || from.isNaN() || to.isNaN() || abs(from - to) < 0.5) { t.text = Fmt.temp(to); return }
        val a = ValueAnimator.ofFloat(from.toFloat(), to.toFloat())
        a.duration = 900
        a.interpolator = DecelerateInterpolator(2f)
        a.addUpdateListener { t.text = Fmt.temp((it.animatedValue as Float).toDouble()) }
        counting[t] = a
        a.start()
    }
}

/** A view that redraws itself every frame while it is on screen and animations are on. */
abstract class LiveView(ctx: Context) : View(ctx) {
    protected val t: Float get() = if (Motion.on()) Motion.now() else -1f

    protected fun again() {
        if (Motion.on() && isShown) postInvalidateOnAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) invalidate()
    }

    // Drawing stops while the app is in the background; start again when it comes back.
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) invalidate()
    }
}

/** The weather picture by the temperature, now moving: turning rays, falling drops, flashing lightning. */
class LiveSymbol(ctx: Context) : LiveView(ctx) {
    var kind = Kind.CLEAR
    var day = true
    override fun onDraw(c: Canvas) {
        Icons.t = t
        Icons.draw(c, kind, day, width / 2f, height / 2f, min(width, height) * 0.9f)
        Icons.t = -1f
        again()
    }
}

/** Behind the whole screen: drifting clouds, rain, snow, or stars at night. */
class SkyLayer(ctx: Context) : LiveView(ctx) {
    var kind = Kind.CLEAR
    var day = true
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = ctx.resources.displayMetrics.density

    // Fixed scatter, so each drop and star keeps its own lane.
    private fun r(i: Int, k: Int): Float {
        val x = sin(i * 12.9898 + k * 78.233) * 43758.5453
        return (x - Math.floor(x)).toFloat()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val time = max(0f, t)
        val wet = kind == Kind.DRIZZLE || kind == Kind.RAIN || kind == Kind.HEAVY || kind == Kind.THUNDER
        val cloudy = kind != Kind.CLEAR

        // Stars on a clear or nearly clear night.
        if (!day && (kind == Kind.CLEAR || kind == Kind.FEW || kind == Kind.PARTLY)) {
            p.style = Paint.Style.FILL
            for (i in 0 until 70) {
                val tw = 0.45f + 0.55f * (0.5f + 0.5f * sin(time * (0.6f + r(i, 3) * 1.4f) + i))
                p.color = 0xFFFFFFFF.toInt()
                p.alpha = (tw * (90 + 120 * r(i, 4))).roundToInt().coerceIn(0, 255)
                c.drawCircle(r(i, 1) * w, r(i, 2) * h * 0.6f, dp * (0.6f + r(i, 5) * 1.2f), p)
            }
        }

        // Soft clouds drifting slowly across.
        if (cloudy) {
            val n = when (kind) { Kind.FEW -> 2; Kind.PARTLY -> 3; else -> 5 }
            val col = if (kind == Kind.THUNDER || kind == Kind.HEAVY) 0x1E000000 else if (day) 0x8CFFFFFF.toInt() else 0x18FFFFFF
            p.style = Paint.Style.FILL
            for (i in 0 until n) {
                val size = w * (0.35f + 0.25f * r(i, 7))
                val speed = dp * (4f + 6f * r(i, 8))
                val span = w + size * 2
                val x = ((r(i, 6) * span + time * speed) % span) - size
                val y = h * (0.04f + 0.42f * r(i, 9))
                p.color = col
                c.drawOval(RectF(x - size * 0.5f, y - size * 0.16f, x + size * 0.5f, y + size * 0.16f), p)
                c.drawOval(RectF(x - size * 0.25f, y - size * 0.28f, x + size * 0.2f, y + size * 0.06f), p)
            }
        }

        // Rain streaks falling at a slight slant.
        if (wet) {
            val n = when (kind) { Kind.DRIZZLE -> 40; Kind.RAIN -> 80; else -> 130 }
            val len = dp * (if (kind == Kind.DRIZZLE) 8f else 16f)
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = dp * 1.2f
            p.color = if (day) 0x663D6BFF else 0x55BFDBFF
            for (i in 0 until n) {
                val speed = h * (0.7f + 0.5f * r(i, 11))
                val y = ((r(i, 12) * (h + len) + time * speed) % (h + len)) - len
                val x = r(i, 10) * (w + h * 0.15f) - y * 0.15f
                c.drawLine(x, y, x - len * 0.15f, y + len, p)
            }
        }

        // Snow drifting down and swaying.
        if (kind == Kind.SNOW || kind == Kind.SLEET) {
            p.style = Paint.Style.FILL
            p.color = if (day) 0x997F93C9.toInt() else 0xB3FFFFFF.toInt()
            val n = if (kind == Kind.SNOW) 90 else 45
            for (i in 0 until n) {
                val speed = dp * (18f + 26f * r(i, 14))
                val y = ((r(i, 15) * (h + 20) + time * speed) % (h + 20)) - 10
                val x = r(i, 13) * w + sin(time * 0.9f + i) * dp * 10f
                c.drawCircle(x, y, dp * (1.2f + 1.8f * r(i, 16)), p)
            }
        }

        // A faint flash now and then in a storm.
        if (kind == Kind.THUNDER) {
            val ph = time % 7f
            if (ph < 0.08f || ph in 0.2f..0.26f) { p.style = Paint.Style.FILL; p.color = 0x30FFFFFF; c.drawRect(0f, 0f, w, h, p) }
        }

        if (kind != Kind.CLEAR || !day) again()
    }
}

/** The next 24 hours as a temperature line coloured from cold blue to hot red, with rain bars under it. */
class TempCurveView(ctx: Context) : View(ctx) {
    var hours: List<Hour> = emptyList()
    var tz: TimeZone = TimeZone.getDefault()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = ctx.resources.displayMetrics.density
    private var grow = 1f

    /** Draws the line from the start, as if it were being traced. */
    fun reveal() {
        if (!Motion.on()) { grow = 1f; invalidate(); return }
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 1100
        a.interpolator = DecelerateInterpolator(1.5f)
        a.addUpdateListener { grow = it.animatedValue as Float; invalidate() }
        a.start()
    }

    override fun onMeasure(wm: Int, hm: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wm), (dp * 170).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val hs = hours.take(25)
        if (hs.size < 2) return
        val w = width.toFloat(); val h = height.toFloat()
        val padX = dp * 14; val top = dp * 26; val curveBot = h - dp * 62; val barTop = h - dp * 46; val barBot = h - dp * 20
        val en = L.en
        fun x(i: Int): Float { val f = padX + (w - 2 * padX) * i / (hs.size - 1); return if (en) f else w - f }
        val temps = hs.map { it.temp }
        val lo = temps.min(); val hi = temps.max(); val span = max(1.0, hi - lo)
        fun y(v: Double) = (curveBot - (v - lo) / span * (curveBot - top)).toFloat()

        // Rain bars.
        val maxP = max(2.0, hs.maxOf { it.precip })
        p.style = Paint.Style.FILL
        val bw = (w - 2 * padX) / hs.size * 0.6f
        hs.forEachIndexed { i, hr ->
            if (hr.precip >= 0.1) {
                val bh = ((hr.precip / maxP) * (barBot - barTop)).toFloat().coerceAtLeast(dp * 2)
                p.color = Palette.RAIN
                p.alpha = (90 + 165 * min(1.0, hr.precip / maxP)).roundToInt()
                c.drawRoundRect(RectF(x(i) - bw / 2, barBot - bh, x(i) + bw / 2, barBot), dp * 2, dp * 2, p)
            }
        }
        p.alpha = 255

        // The line, coloured by temperature from bottom (cold) to top (warm).
        val path = Path()
        val last = ((hs.size - 1) * grow).coerceAtLeast(0.0001f)
        path.moveTo(x(0), y(temps[0]))
        for (i in 1 until hs.size) {
            if (i > last + 1) break
            val px = x(i - 1); val py = y(temps[i - 1]); var nx = x(i); var ny = y(temps[i])
            if (i > last) { val f = last - (i - 1); nx = px + (nx - px) * f; ny = py + (ny - py) * f }
            val mx = (px + nx) / 2
            path.cubicTo(mx, py, mx, ny, nx, ny)
        }
        p.shader = LinearGradient(0f, curveBot, 0f, top, Palette.temp(lo), Palette.temp(hi), Shader.TileMode.CLAMP)
        p.style = Paint.Style.STROKE
        p.strokeWidth = dp * 3.5f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        c.drawPath(path, p)
        p.shader = null

        // The highest and lowest points, and every third hour.
        p.style = Paint.Style.FILL
        p.textAlign = Paint.Align.CENTER
        val iHi = temps.indexOf(hi); val iLo = temps.indexOf(lo)
        for (i in listOf(iHi, iLo).distinct()) {
            if (i > last) continue
            p.color = Palette.temp(temps[i]); c.drawCircle(x(i), y(temps[i]), dp * 4.5f, p)
            p.color = Palette.TEXT; p.textSize = dp * 13
            val ty = if (i == iHi) y(temps[i]) - dp * 9 else y(temps[i]) + dp * 19
            c.drawText(Fmt.temp(temps[i]), x(i), ty, p)
        }
        p.color = Palette.DIM; p.textSize = dp * 11
        for (i in hs.indices step 3) c.drawText(if (i == 0) L.t("الآن", "Now") else Fmt.hour(hs[i].t, tz), x(i), h - dp * 4, p)
    }
}

/** Where the sun is now between sunrise and sunset. */
class SunArcView(ctx: Context) : View(ctx) {
    var rise = 0L
    var set = 0L
    var tz: TimeZone = TimeZone.getDefault()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = ctx.resources.displayMetrics.density
    private var shown = 0f
    private var animFrom = -1L

    /** The sun travels to its place along the arc. */
    fun reveal() { animFrom = SystemClock.uptimeMillis(); invalidate() }

    override fun onMeasure(wm: Int, hm: Int) {
        val w = MeasureSpec.getSize(wm)
        setMeasuredDimension(w, (w / 1.618f / 1.5f).roundToInt() + (dp * 34).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        if (rise <= 0 || set <= rise) return
        val w = width.toFloat(); val h = height.toFloat()
        val base = h - dp * 30
        val r = min(w * 0.42f, base - dp * 10)
        val cx = w / 2
        val now = System.currentTimeMillis() / 1000
        val frac = ((now - rise).toFloat() / (set - rise)).coerceIn(0f, 1f)
        var f = frac
        if (animFrom > 0 && Motion.on()) {
            val k = ((SystemClock.uptimeMillis() - animFrom) / 1400f).coerceIn(0f, 1f)
            f = frac * (1 - (1 - k) * (1 - k) * (1 - k))
            if (k < 1f) postInvalidateOnAnimation() else animFrom = -1L
        }
        // Sunrise sits at the start of reading: left in English, right in Arabic.
        fun ang(v: Float) = if (L.en) PI * (1 - v) else PI * v
        val oval = RectF(cx - r, base - r, cx + r, base + r)

        p.style = Paint.Style.STROKE
        p.strokeWidth = dp * 2
        p.color = 0x401B2A5E
        p.pathEffect = DashPathEffect(floatArrayOf(dp * 4, dp * 5), 0f)
        c.drawArc(oval, 180f, 180f, false, p)
        p.pathEffect = null
        p.strokeWidth = dp * 3
        p.color = 0xFFFFC23D.toInt()
        val sweep = 180f * f
        if (L.en) c.drawArc(oval, 180f, sweep, false, p) else c.drawArc(oval, 360f - sweep, sweep, false, p)

        p.color = 0x401B2A5E; p.strokeWidth = dp * 1
        c.drawLine(dp * 8, base, w - dp * 8, base, p)

        val a = ang(f)
        val sx = cx + (cos(a) * r).toFloat(); val sy = base - (sin(a) * r).toFloat()
        p.style = Paint.Style.FILL
        p.color = 0x55FFC23D; c.drawCircle(sx, sy, dp * 13, p)
        p.color = if (now in rise..set) 0xFFFFC23D.toInt() else 0xFF9AA6B6.toInt()
        c.drawCircle(sx, sy, dp * 7.5f, p)

        p.textSize = dp * 12; p.color = Palette.DIM
        val (lx, rx) = dp * 10 to w - dp * 10
        val riseX = if (L.en) lx else rx; val setX = if (L.en) rx else lx
        p.textAlign = if (L.en) Paint.Align.LEFT else Paint.Align.RIGHT
        c.drawText(L.t("الشروق ", "Sunrise ") + Fmt.hour(rise, tz), riseX, h - dp * 8, p)
        p.textAlign = if (L.en) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(L.t("الغروب ", "Sunset ") + Fmt.hour(set, tz), setX, h - dp * 8, p)
    }
}

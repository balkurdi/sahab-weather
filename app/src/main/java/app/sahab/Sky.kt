package app.sahab

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class Kind { CLEAR, FEW, PARTLY, CLOUDY, FOG, DRIZZLE, RAIN, HEAVY, SNOW, SLEET, THUNDER }

/** World Meteorological Organization weather codes, as Open-Meteo gives them. */
object Wmo {
    fun kind(code: Int): Kind = when (code) {
        0 -> Kind.CLEAR
        1 -> Kind.FEW
        2 -> Kind.PARTLY
        3 -> Kind.CLOUDY
        45, 48 -> Kind.FOG
        51, 53, 55 -> Kind.DRIZZLE
        56, 57, 66, 67 -> Kind.SLEET
        61, 63, 80, 81 -> Kind.RAIN
        65, 82 -> Kind.HEAVY
        71, 73, 75, 77, 85, 86 -> Kind.SNOW
        95, 96, 99 -> Kind.THUNDER
        else -> Kind.CLOUDY
    }

    fun text(code: Int): String = when (code) {
        0 -> "صافٍ"
        1 -> "صافٍ غالباً"
        2 -> "غائم جزئياً"
        3 -> "غائم"
        45 -> "ضباب"
        48 -> "ضباب متجمد"
        51 -> "رذاذ خفيف"
        53 -> "رذاذ"
        55 -> "رذاذ كثيف"
        56, 57 -> "رذاذ متجمد"
        61 -> "مطر خفيف"
        63 -> "مطر معتدل"
        65 -> "مطر غزير"
        66, 67 -> "مطر متجمد"
        71 -> "ثلج خفيف"
        73 -> "ثلج"
        75 -> "ثلج كثيف"
        77 -> "حبيبات ثلج"
        80 -> "زخات مطر خفيفة"
        81 -> "زخات مطر"
        82 -> "زخات مطر غزيرة"
        85, 86 -> "زخات ثلج"
        95 -> "عاصفة رعدية"
        96, 99 -> "عاصفة رعدية مع برد"
        else -> "—"
    }

    fun isSnow(code: Int) = kind(code) == Kind.SNOW

    /** Colour of the hourly band: light for clear sky, greys for cloud, blues for rain. */
    fun band(h: Hour): Int = when (kind(h.code)) {
        Kind.CLEAR, Kind.FEW -> if (h.isDay) 0xFFF3E7C4.toInt() else 0xFF3A4766.toInt()
        Kind.PARTLY -> if (h.isDay) 0xFFC9D2DE.toInt() else 0xFF4B5670.toInt()
        Kind.CLOUDY -> 0xFF8C97A8.toInt()
        Kind.FOG -> 0xFFA9AFB8.toInt()
        Kind.DRIZZLE -> 0xFF7FB2F0.toInt()
        Kind.RAIN -> 0xFF4C8DEB.toInt()
        Kind.HEAVY -> 0xFF2556C4.toInt()
        Kind.SNOW, Kind.SLEET -> 0xFFE4F1FF.toInt()
        Kind.THUNDER -> 0xFF6B4FC8.toInt()
    }
}

object Fmt {
    fun temp(v: Double) = if (v.isNaN()) "—" else "${v.roundToInt()}°"
    fun num(v: Double) = if (v.isNaN()) "—" else v.roundToInt().toString()

    fun time(t: Long, tz: TimeZone, pattern: String): String {
        val f = SimpleDateFormat(pattern, AR)
        f.timeZone = tz
        return f.format(Date(t * 1000))
    }

    fun hour(t: Long, tz: TimeZone) = time(t, tz, "HH:mm")

    fun windDir(deg: Double): String {
        if (deg.isNaN()) return ""
        val names = arrayOf("شمالية", "شمالية شرقية", "شرقية", "جنوبية شرقية", "جنوبية", "جنوبية غربية", "غربية", "شمالية غربية")
        return names[((deg + 22.5) / 45).toInt() % 8]
    }

    fun ago(sec: Long): String {
        val m = (sec / 60).toInt()
        return when {
            m < 1 -> "الآن"
            m < 60 -> "قبل $m د"
            else -> "قبل ${m / 60} س"
        }
    }

    /** 15-minute rain amount (mm) as an hourly rate. */
    fun rateWord(mmPerQuarter: Double, snow: Boolean): String {
        val r = mmPerQuarter * 4
        if (snow) return when {
            r < 0.5 -> "ثلج خفيف"
            r < 2.5 -> "ثلج"
            else -> "ثلج كثيف"
        }
        return when {
            r < 0.5 -> "رذاذ"
            r < 2.5 -> "مطر خفيف"
            r < 7.6 -> "مطر معتدل"
            else -> "مطر غزير"
        }
    }
}

/** Sentences like the one at the top of the screen: what the sky does next. */
object Summary {
    const val WET = 0.05 // mm in 15 minutes

    fun minutes(sec: Long): String {
        val m = ((sec / 60.0) / 5).roundToInt() * 5
        return when {
            m <= 5 -> "خلال دقائق"
            m < 60 -> "بعد نحو $m دقيقة"
            m < 75 -> "بعد نحو ساعة"
            else -> "بعد نحو ساعة و${m - 60} دقيقة"
        }
    }

    /** The next two hours. Returns the sentence and whether rain is involved. */
    fun nextHours(cur: Current, q: List<Quarter>, now: Long = System.currentTimeMillis() / 1000): Pair<String, Boolean> {
        val ahead = q.filter { it.t + 900 > now }.take(8)
        if (ahead.isEmpty()) return "لا تتوفر بيانات الساعتين القادمتين" to false
        val wetNow = cur.precip > 0.05 || ahead.first().precip >= WET
        val snow = ahead.any { Wmo.isSnow(it.code) } || Wmo.isSnow(cur.code)
        val peak = ahead.maxOf { it.precip }
        if (!wetNow) {
            val first = ahead.indexOfFirst { it.precip >= WET }
            if (first < 0) return "لا مطر متوقع خلال الساعتين القادمتين" to false
            val start = ahead[first]
            val word = Fmt.rateWord(ahead.drop(first).maxOf { it.precip }, snow)
            val stop = ahead.drop(first).indexOfFirst { it.precip < WET }
            val tail = if (stop > 0) "، ويستمر نحو ${stop * 15} دقيقة" else ""
            return "$word يبدأ ${minutes(start.t - now)}$tail" to true
        }
        val stop = ahead.indexOfFirst { it.precip < WET }
        val word = Fmt.rateWord(peak, snow)
        if (stop < 0) return "$word مستمر خلال الساعتين القادمتين" to true
        return "$word يتوقف ${minutes(ahead[stop].t - now)}" to true
    }

    fun today(f: Forecast): String {
        val d = f.days.firstOrNull() ?: return ""
        val sb = StringBuilder()
        sb.append("اليوم ").append(Wmo.text(d.code))
        sb.append("، العظمى ").append(Fmt.temp(d.max)).append(" والصغرى ").append(Fmt.temp(d.min))
        if (d.prob >= 20) sb.append("، واحتمال المطر ").append(d.prob).append("%")
        return sb.toString()
    }

    fun week(f: Forecast): String {
        if (f.days.isEmpty()) return ""
        val wet = f.days.drop(1).take(7).filter { it.prob >= 50 && it.precip >= 1 }
        val lo = f.days.take(7).minOf { it.min }
        val hi = f.days.take(7).maxOf { it.max }
        val days = wet.map { Fmt.time(it.t, f.tz, "EEEE") }
        val rain = when {
            days.isEmpty() -> "لا أمطار تُذكر هذا الأسبوع"
            days.size == 1 -> "مطر متوقع يوم ${days[0]}"
            days.size <= 3 -> "مطر متوقع أيام " + days.dropLast(1).joinToString("، ") + " و" + days.last()
            else -> "أسبوع ممطر في معظم أيامه"
        }
        return "$rain، والحرارة بين ${Fmt.temp(lo)} و${Fmt.temp(hi)}"
    }

    /** Open-Meteo has true 15-minute data only in Central Europe and North America. */
    fun quarterIsEstimate(lat: Double, lon: Double): Boolean {
        val na = lat in 20.0..62.0 && lon in -135.0..-52.0
        val ce = lat in 42.0..56.0 && lon in -6.0..20.0
        return !(na || ce)
    }
}

/** Weather symbols drawn with plain shapes. */
object Icons {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(c: Canvas, kind: Kind, day: Boolean, cx: Float, cy: Float, size: Float) {
        val s = size / 2
        when (kind) {
            Kind.CLEAR -> if (day) sun(c, cx, cy, s * 0.55f) else moon(c, cx, cy, s * 0.6f)
            Kind.FEW -> {
                if (day) sun(c, cx - s * 0.15f, cy - s * 0.15f, s * 0.45f) else moon(c, cx - s * 0.15f, cy - s * 0.15f, s * 0.5f)
                cloud(c, cx + s * 0.25f, cy + s * 0.35f, s * 0.45f, 0xFFE8EDF3.toInt())
            }
            Kind.PARTLY -> {
                if (day) sun(c, cx - s * 0.25f, cy - s * 0.3f, s * 0.42f) else moon(c, cx - s * 0.25f, cy - s * 0.3f, s * 0.45f)
                cloud(c, cx + s * 0.1f, cy + s * 0.2f, s * 0.7f, 0xFFE8EDF3.toInt())
            }
            Kind.CLOUDY -> {
                cloud(c, cx + s * 0.25f, cy - s * 0.2f, s * 0.55f, 0xFF9AA6B6.toInt())
                cloud(c, cx - s * 0.05f, cy + s * 0.15f, s * 0.75f, 0xFFDDE3EA.toInt())
            }
            Kind.FOG -> {
                cloud(c, cx, cy - s * 0.2f, s * 0.7f, 0xFFC5CCD6.toInt())
                p.color = 0xFFC5CCD6.toInt(); p.strokeWidth = s * 0.1f; p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
                for (i in 0..2) c.drawLine(cx - s * 0.75f + i * s * 0.1f, cy + s * (0.45f + i * 0.2f), cx + s * 0.75f - i * s * 0.15f, cy + s * (0.45f + i * 0.2f), p)
                p.style = Paint.Style.FILL
            }
            Kind.DRIZZLE, Kind.RAIN, Kind.HEAVY -> {
                cloud(c, cx, cy - s * 0.25f, s * 0.75f, 0xFFDDE3EA.toInt())
                val n = when (kind) { Kind.DRIZZLE -> 2; Kind.RAIN -> 3; else -> 4 }
                drops(c, cx, cy + s * 0.45f, s, n)
            }
            Kind.SNOW -> {
                cloud(c, cx, cy - s * 0.25f, s * 0.75f, 0xFFDDE3EA.toInt())
                flakes(c, cx, cy + s * 0.5f, s)
            }
            Kind.SLEET -> {
                cloud(c, cx, cy - s * 0.25f, s * 0.75f, 0xFFDDE3EA.toInt())
                drops(c, cx - s * 0.2f, cy + s * 0.45f, s, 2)
                flakes(c, cx + s * 0.25f, cy + s * 0.5f, s * 0.7f)
            }
            Kind.THUNDER -> {
                cloud(c, cx, cy - s * 0.25f, s * 0.75f, 0xFF8E99AA.toInt())
                val b = Path()
                b.moveTo(cx + s * 0.05f, cy + s * 0.05f)
                b.lineTo(cx - s * 0.25f, cy + s * 0.55f)
                b.lineTo(cx - s * 0.02f, cy + s * 0.55f)
                b.lineTo(cx - s * 0.15f, cy + s * 0.95f)
                b.lineTo(cx + s * 0.3f, cy + s * 0.38f)
                b.lineTo(cx + s * 0.06f, cy + s * 0.38f)
                b.close()
                p.color = 0xFFFFD34D.toInt(); p.style = Paint.Style.FILL
                c.drawPath(b, p)
            }
        }
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, r: Float) {
        p.style = Paint.Style.FILL
        p.color = 0xFFFFC23D.toInt()
        c.drawCircle(cx, cy, r * 0.62f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = r * 0.14f
        p.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 8) {
            val a = Math.PI * i / 4
            c.drawLine(
                cx + (cos(a) * r * 0.85f).toFloat(), cy + (sin(a) * r * 0.85f).toFloat(),
                cx + (cos(a) * r * 1.15f).toFloat(), cy + (sin(a) * r * 1.15f).toFloat(), p,
            )
        }
        p.style = Paint.Style.FILL
    }

    private fun moon(c: Canvas, cx: Float, cy: Float, r: Float) {
        val a = Path(); a.addCircle(cx, cy, r * 0.8f, Path.Direction.CW)
        val b = Path(); b.addCircle(cx + r * 0.45f, cy - r * 0.3f, r * 0.7f, Path.Direction.CW)
        a.op(b, Path.Op.DIFFERENCE)
        p.style = Paint.Style.FILL
        p.color = 0xFFF1E6B8.toInt()
        c.drawPath(a, p)
    }

    fun cloud(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val path = Path()
        path.addCircle(cx - r * 0.45f, cy + r * 0.1f, r * 0.42f, Path.Direction.CW)
        path.addCircle(cx + r * 0.05f, cy - r * 0.15f, r * 0.55f, Path.Direction.CW)
        path.addCircle(cx + r * 0.55f, cy + r * 0.12f, r * 0.38f, Path.Direction.CW)
        path.addRoundRect(RectF(cx - r * 0.85f, cy + r * 0.05f, cx + r * 0.92f, cy + r * 0.5f), r * 0.22f, r * 0.22f, Path.Direction.CW)
        p.style = Paint.Style.FILL
        p.color = color
        c.drawPath(path, p)
    }

    private fun drops(c: Canvas, cx: Float, cy: Float, s: Float, n: Int) {
        p.color = 0xFF5AA7FF.toInt()
        p.style = Paint.Style.STROKE
        p.strokeWidth = s * 0.11f
        p.strokeCap = Paint.Cap.ROUND
        val gap = s * 0.32f
        val x0 = cx - gap * (n - 1) / 2
        for (i in 0 until n) {
            val x = x0 + i * gap
            c.drawLine(x + s * 0.08f, cy - s * 0.12f, x - s * 0.08f, cy + s * 0.22f, p)
        }
        p.style = Paint.Style.FILL
    }

    private fun flakes(c: Canvas, cx: Float, cy: Float, s: Float) {
        p.color = Color.WHITE
        p.style = Paint.Style.FILL
        for (i in -1..1) c.drawCircle(cx + i * s * 0.32f, cy + if (abs(i) == 1) -s * 0.05f else s * 0.12f, s * 0.08f, p)
    }
}

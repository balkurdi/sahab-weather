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
        0 -> L.t("صافٍ", "Clear")
        1 -> L.t("صافٍ غالباً", "Mostly clear")
        2 -> L.t("غائم جزئياً", "Partly cloudy")
        3 -> L.t("غائم", "Cloudy")
        45 -> L.t("ضباب", "Fog")
        48 -> L.t("ضباب متجمد", "Freezing fog")
        51 -> L.t("رذاذ خفيف", "Light drizzle")
        53 -> L.t("رذاذ", "Drizzle")
        55 -> L.t("رذاذ كثيف", "Heavy drizzle")
        56, 57 -> L.t("رذاذ متجمد", "Freezing drizzle")
        61 -> L.t("مطر خفيف", "Light rain")
        63 -> L.t("مطر معتدل", "Moderate rain")
        65 -> L.t("مطر غزير", "Heavy rain")
        66, 67 -> L.t("مطر متجمد", "Freezing rain")
        71 -> L.t("ثلج خفيف", "Light snow")
        73 -> L.t("ثلج", "Snow")
        75 -> L.t("ثلج كثيف", "Heavy snow")
        77 -> L.t("حبيبات ثلج", "Snow grains")
        80 -> L.t("زخات مطر خفيفة", "Light showers")
        81 -> L.t("زخات مطر", "Showers")
        82 -> L.t("زخات مطر غزيرة", "Heavy showers")
        85, 86 -> L.t("زخات ثلج", "Snow showers")
        95 -> L.t("عاصفة رعدية", "Thunderstorm")
        96, 99 -> L.t("عاصفة رعدية مع برد", "Thunderstorm with hail")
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
    /** Fahrenheit when chosen in Settings; the forecast itself is always in Celsius. */
    @Volatile var fahr = false
    fun shown(c: Double) = if (fahr) c * 9 / 5 + 32 else c
    fun fromShown(v: Double) = if (fahr) (v - 32) * 5 / 9 else v
    fun temp(v: Double) = if (v.isNaN()) "—" else "${shown(v).roundToInt()}°"
    fun num(v: Double) = if (v.isNaN()) "—" else v.roundToInt().toString()

    fun time(t: Long, tz: TimeZone, pattern: String): String {
        val f = SimpleDateFormat(pattern, AR)
        f.timeZone = tz
        return f.format(Date(t * 1000))
    }

    fun hour(t: Long, tz: TimeZone) = time(t, tz, "HH:mm")

    /** "today", "tomorrow" or the weekday name, in the phone's own time. */
    fun dayWord(t: Long): String {
        val tz = TimeZone.getDefault()
        val c = java.util.Calendar.getInstance(tz)
        fun key(cal: java.util.Calendar) = cal.get(java.util.Calendar.YEAR) * 1000 + cal.get(java.util.Calendar.DAY_OF_YEAR)
        val today = key(c)
        c.timeInMillis = t * 1000
        val d = key(c)
        c.timeInMillis = System.currentTimeMillis(); c.add(java.util.Calendar.DAY_OF_YEAR, 1)
        return when (d) {
            today -> L.t("اليوم", "today")
            key(c) -> L.t("غداً", "tomorrow")
            else -> L.t("يوم ", "on ") + time(t, tz, "EEEE")
        }
    }

    /** An hour on the 12-hour clock, in the phone's own time, such as "3 م" or "3 PM". */
    fun hourText(t: Long) = time(t, TimeZone.getDefault(), "h a")

    fun windDir(deg: Double): String {
        if (deg.isNaN()) return ""
        val names = if (L.en) arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        else arrayOf("شمالية", "شمالية شرقية", "شرقية", "جنوبية شرقية", "جنوبية", "جنوبية غربية", "غربية", "شمالية غربية")
        return names[((deg + 22.5) / 45).toInt() % 8]
    }

    fun ago(sec: Long): String {
        val m = (sec / 60).toInt()
        return when {
            m < 1 -> L.t("الآن", "just now")
            m < 60 -> L.t("قبل $m د", "$m min ago")
            else -> L.t("قبل ${m / 60} س", "${m / 60} h ago")
        }
    }

    /** 15-minute rain amount (mm) as an hourly rate. */
    fun rateWord(mmPerQuarter: Double, snow: Boolean): String {
        val r = mmPerQuarter * 4
        if (snow) return when {
            r < 0.5 -> L.t("ثلج خفيف", "Light snow")
            r < 2.5 -> L.t("ثلج", "Snow")
            else -> L.t("ثلج كثيف", "Heavy snow")
        }
        return when {
            r < 0.5 -> L.t("رذاذ", "Drizzle")
            r < 2.5 -> L.t("مطر خفيف", "Light rain")
            r < 7.6 -> L.t("مطر معتدل", "Moderate rain")
            else -> L.t("مطر غزير", "Heavy rain")
        }
    }
}

/** Sentences like the one at the top of the screen: what the sky does next. */
object Summary {
    const val WET = 0.05 // mm in 15 minutes

    fun minutes(sec: Long): String {
        val m = ((sec / 60.0) / 5).roundToInt() * 5
        return when {
            m <= 5 -> L.t("خلال دقائق", "in a few minutes")
            m < 60 -> L.t("بعد نحو $m دقيقة", "in about $m min")
            m < 75 -> L.t("بعد نحو ساعة", "in about an hour")
            else -> L.t("بعد نحو ساعة و${m - 60} دقيقة", "in about 1 h ${m - 60} min")
        }
    }

    /** The next two hours. Returns the sentence and whether rain is involved. */
    fun nextHours(cur: Current, q: List<Quarter>, now: Long = System.currentTimeMillis() / 1000): Pair<String, Boolean> {
        val ahead = q.filter { it.t + 900 > now }.take(8)
        if (ahead.isEmpty()) return L.t("لا تتوفر بيانات الساعتين القادمتين", "No data for the next two hours") to false
        val wetNow = cur.precip > 0.05 || ahead.first().precip >= WET
        val snow = ahead.any { Wmo.isSnow(it.code) } || Wmo.isSnow(cur.code)
        val peak = ahead.maxOf { it.precip }
        if (!wetNow) {
            val first = ahead.indexOfFirst { it.precip >= WET }
            if (first < 0) return L.t("لا مطر متوقع خلال الساعتين القادمتين", "No rain expected in the next two hours") to false
            val start = ahead[first]
            val word = Fmt.rateWord(ahead.drop(first).maxOf { it.precip }, snow)
            val stop = ahead.drop(first).indexOfFirst { it.precip < WET }
            val tail = if (stop > 0) L.t("، ويستمر نحو ${stop * 15} دقيقة", ", lasting about ${stop * 15} min") else ""
            return L.t("$word يبدأ ${minutes(start.t - now)}$tail", "$word starting ${minutes(start.t - now)}$tail") to true
        }
        val stop = ahead.indexOfFirst { it.precip < WET }
        val word = Fmt.rateWord(peak, snow)
        if (stop < 0) return L.t("$word مستمر خلال الساعتين القادمتين", "$word for the next two hours") to true
        return L.t("$word يتوقف ${minutes(ahead[stop].t - now)}", "$word stopping ${minutes(ahead[stop].t - now)}") to true
    }

    fun today(f: Forecast): String {
        val d = f.days.firstOrNull() ?: return ""
        val sb = StringBuilder()
        sb.append(L.t("اليوم ", "Today: ")).append(Wmo.text(d.code))
        sb.append(L.t("، العظمى ", ", high ")).append(Fmt.temp(d.max)).append(L.t(" والصغرى ", ", low ")).append(Fmt.temp(d.min))
        if (d.prob >= 20) sb.append(L.t("، واحتمال المطر ", ", rain chance ")).append(d.prob).append("%")
        return sb.toString()
    }

    fun week(f: Forecast): String {
        if (f.days.isEmpty()) return ""
        val wet = f.days.drop(1).take(7).filter { it.prob >= 50 && it.precip >= 1 }
        val lo = f.days.take(7).minOf { it.min }
        val hi = f.days.take(7).maxOf { it.max }
        val days = wet.map { Fmt.time(it.t, f.tz, "EEEE") }
        val rain = when {
            days.isEmpty() -> L.t("لا أمطار تُذكر هذا الأسبوع", "Little or no rain this week")
            days.size == 1 -> L.t("مطر متوقع يوم ${days[0]}", "Rain expected on ${days[0]}")
            days.size <= 3 -> L.t("مطر متوقع أيام " + days.dropLast(1).joinToString("، ") + " و" + days.last(),
                "Rain expected on " + days.dropLast(1).joinToString(", ") + " and " + days.last())
            else -> L.t("أسبوع ممطر في معظم أيامه", "Rain on most days this week")
        }
        return L.t("$rain، والحرارة بين ${Fmt.temp(lo)} و${Fmt.temp(hi)}", "$rain, with temperatures from ${Fmt.temp(lo)} to ${Fmt.temp(hi)}")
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

    /** Seconds for the moving picture on the main screen; below 0 the picture stands still. */
    var t = -1f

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
                for (i in 0..2) {
                    val dx = if (t >= 0) sin(t * 0.8f + i * 1.7f) * s * 0.1f else 0f
                    c.drawLine(cx - s * 0.75f + i * s * 0.1f + dx, cy + s * (0.45f + i * 0.2f), cx + s * 0.75f - i * s * 0.15f + dx, cy + s * (0.45f + i * 0.2f), p)
                }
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
                if (t >= 0) {
                    // Two quick flashes every three seconds.
                    val ph = t % 3f
                    p.alpha = if (ph < 0.1f || ph in 0.22f..0.3f) 255 else 110
                }
                c.drawPath(b, p)
                p.alpha = 255
            }
        }
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, r: Float) {
        p.style = Paint.Style.FILL
        p.color = 0xFFFFC23D.toInt()
        c.drawCircle(cx, cy, r * 0.62f * (if (t >= 0) 1f + 0.03f * sin(t * 2f) else 1f), p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = r * 0.14f
        p.strokeCap = Paint.Cap.ROUND
        val turn = if (t >= 0) t * 0.35 else 0.0
        for (i in 0 until 8) {
            val a = Math.PI * i / 4 + turn
            c.drawLine(
                cx + (cos(a) * r * 0.85f).toFloat(), cy + (sin(a) * r * 0.85f).toFloat(),
                cx + (cos(a) * r * 1.15f).toFloat(), cy + (sin(a) * r * 1.15f).toFloat(), p,
            )
        }
        p.style = Paint.Style.FILL
    }

    private fun moon(c: Canvas, cx: Float, cy0: Float, r: Float) {
        val cy = if (t >= 0) cy0 + sin(t * 1.1f) * r * 0.06f else cy0
        val a = Path(); a.addCircle(cx, cy, r * 0.8f, Path.Direction.CW)
        val b = Path(); b.addCircle(cx + r * 0.45f, cy - r * 0.3f, r * 0.7f, Path.Direction.CW)
        a.op(b, Path.Op.DIFFERENCE)
        p.style = Paint.Style.FILL
        p.color = 0xFFF1E6B8.toInt()
        c.drawPath(a, p)
    }

    fun cloud(c: Canvas, cx0: Float, cy: Float, r: Float, color: Int) {
        val cx = if (t >= 0) cx0 + sin(t * 0.7f + cy * 0.01f) * r * 0.07f else cx0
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
            if (t >= 0) {
                // Each drop falls a short way and fades, then starts again.
                val ph = (t * 1.3f + i * 0.37f) % 1f
                val dy = ph * s * 0.3f
                p.alpha = (255 * (1f - ph * ph)).toInt()
                c.drawLine(x + s * 0.08f - ph * s * 0.06f, cy - s * 0.12f + dy, x - s * 0.08f - ph * s * 0.06f, cy + s * 0.22f + dy, p)
                p.alpha = 255
            } else {
                c.drawLine(x + s * 0.08f, cy - s * 0.12f, x - s * 0.08f, cy + s * 0.22f, p)
            }
        }
        p.style = Paint.Style.FILL
    }

    private fun flakes(c: Canvas, cx: Float, cy: Float, s: Float) {
        p.color = Color.WHITE
        p.style = Paint.Style.FILL
        for (i in -1..1) {
            var x = cx + i * s * 0.32f
            var y = cy + if (abs(i) == 1) -s * 0.05f else s * 0.12f
            if (t >= 0) {
                val ph = (t * 0.55f + (i + 1) * 0.33f) % 1f
                y += ph * s * 0.3f
                x += sin(t * 2f + i) * s * 0.05f
                p.alpha = (255 * (1f - ph * ph)).toInt()
            }
            c.drawCircle(x, y, s * 0.08f, p)
            p.alpha = 255
        }
    }
}

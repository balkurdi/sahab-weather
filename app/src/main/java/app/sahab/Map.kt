package app.sahab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.random.Random
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** Web Mercator, in units of the whole world = 1. */
object Merc {
    fun x(lon: Double) = (lon + 180.0) / 360.0
    fun y(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2
    }
    fun lon(x: Double) = x * 360.0 - 180.0
    fun lat(y: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))
}

/** Map pictures kept in memory and on disk, fetched a few at a time. */
class TileCache(ctx: Context, memMb: Int = 48) {
    private val mem = object : LruCache<String, Bitmap>(memMb * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val dir = File(ctx.cacheDir, "tiles").apply { mkdirs() }
    private val pool = Executors.newFixedThreadPool(6)
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap<String, Long>()
    private val main = Handler(Looper.getMainLooper())
    var onLoaded: () -> Unit = {}

    fun peek(key: String): Bitmap? = mem.get(key)

    fun get(key: String, url: String, maxAgeMs: Long): Bitmap? {
        mem.get(key)?.let { return it }
        val f = failed[key]
        if (f != null && System.currentTimeMillis() - f < 60_000) return null
        if (pending.add(key)) {
            pool.execute {
                try {
                    val file = File(dir, Integer.toHexString(key.hashCode()) + "_" + key.length + ".img")
                    val bytes = if (file.exists() && System.currentTimeMillis() - file.lastModified() < maxAgeMs) {
                        file.readBytes()
                    } else {
                        Net.get(url, 15000).also { file.writeBytes(it) }
                    }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) mem.put(key, bmp) else failed[key] = System.currentTimeMillis()
                } catch (e: Exception) {
                    failed[key] = System.currentTimeMillis()
                } finally {
                    pending.remove(key)
                    main.post { onLoaded() }
                }
            }
        }
        return null
    }

    fun trimDisk() {
        pool.execute {
            val now = System.currentTimeMillis()
            dir.listFiles()?.forEach { if (now - it.lastModified() > 30L * 86400_000) it.delete() }
        }
    }
}

class TileLayer(
    val id: String, val maxZ: Int, val maxAgeMs: Long,
    val filter: ColorFilter? = null,
    val url: (z: Int, x: Int, y: Int) -> String,
)

/** Turns the light OpenStreetMap picture into a dark blue-grey one, so the weather colours stand out. */
fun darkMapFilter(): ColorFilter {
    val m = ColorMatrix()
    m.setSaturation(0.2f)
    m.postConcat(ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )))
    m.postConcat(ColorMatrix(floatArrayOf(
        0.72f, 0f, 0f, 0f, 6f,
        0f, 0.78f, 0f, 0f, 12f,
        0f, 0f, 0.86f, 0f, 28f,
        0f, 0f, 0f, 1f, 0f,
    )))
    return ColorMatrixColorFilter(m)
}

/** How one forecast value is drawn on the map. */
class GridStyle(
    val key: String,
    val color: (Float) -> Int,
    val label: ((Float) -> String)? = null,
    val particles: Boolean = false,
    /** A second field drawn under the first, such as clouds under rain. */
    val under: GridStyle? = null,
)

object MapColors {
    /** True when the map under the weather is light; some colours change to stay visible. */
    var light = true

    private fun a(c: Int, alpha: Int) = (c and 0x00FFFFFF) or (alpha shl 24)

    fun temp(t: Float) = if (t.isNaN()) 0 else a(Palette.temp(t.toDouble()), 0x99)

    private val wStops = floatArrayOf(0f, 10f, 20f, 35f, 50f, 70f, 100f)
    private val wCols = intArrayOf(
        0x30365CA8, 0x7032A0C8, 0x8C3CC29A.toInt(), 0x9CE6D84A.toInt(),
        0xAAF59B33.toInt(), 0xB4E2463A.toInt(), 0xBEB43CC8.toInt(),
    )
    fun wind(kmh: Float) = if (kmh.isNaN()) 0 else Palette.ramp(kmh, wStops, wCols)

    fun cloud(pct: Float): Int {
        if (pct.isNaN() || pct < 5f) return 0
        return if (light) ((pct.coerceAtMost(100f) * 1.5f).toInt() shl 24) or 0x5A6678
        else ((pct.coerceAtMost(100f) * 1.9f).toInt() shl 24) or 0xDCE3EC
    }

    /** Fainter clouds, drawn under the rain. */
    fun cloudUnder(pct: Float): Int {
        val c = cloud(pct)
        return (((c ushr 24) * 45 / 100) shl 24) or (c and 0x00FFFFFF)
    }

    // Rain in mm per hour: a blue haze for light rain, pink for moderate, orange and yellow for heavy, white for extreme.
    private val rStops = floatArrayOf(0.1f, 0.6f, 2f, 4f, 8f, 16f, 32f)
    private val rCols = intArrayOf(
        0x647FA6DC, 0xA53F73C8.toInt(), 0xB98A5CC0.toInt(), 0xCDE8607E.toInt(),
        0xDCF39A4A.toInt(), 0xEBFFE04A.toInt(), 0xF5FFFFFF.toInt(),
    )
    fun rain(v: Float) = if (v.isNaN() || v < 0.1f) 0 else Palette.ramp(v, rStops, rCols)

    private val uStops = floatArrayOf(0.5f, 3f, 6f, 8f, 11f)
    private val uCols = intArrayOf(
        0x803EA72D.toInt(), 0x99FFF300.toInt(), 0xA6F18B00.toInt(), 0xB0E53210.toInt(), 0xB8B567A4.toInt(),
    )
    fun uv(i: Float) = if (i.isNaN() || i < 0.5f) 0 else Palette.ramp(i, uStops, uCols)

    private val pStops = floatArrayOf(985f, 1000f, 1013f, 1025f, 1040f)
    private val pCols = intArrayOf(
        0xA03A3FB0.toInt(), 0x8C3A8FD8.toInt(), 0x50E6EEF5, 0x8CF0A040.toInt(), 0xA0D04030.toInt(),
    )
    private val sStops = floatArrayOf(0.1f, 0.5f, 2f, 5f, 12f)
    private val sCols = intArrayOf(
        0x60D8E6FF, 0x9CC8D8FF.toInt(), 0xB4E6B4FF.toInt(), 0xC8F08CE6.toInt(), 0xDCFFFFFF.toInt(),
    )
    /** Rain in mm per hour, with snow given as a negative value. */
    fun precip(v: Float): Int = when {
        v.isNaN() -> 0
        v < 0f -> if (-v < 0.1f) 0 else Palette.ramp(-v, sStops, sCols)
        else -> rain(v)
    }

    // US air quality index, in the usual bands.
    private val aStops = floatArrayOf(0f, 50f, 100f, 150f, 200f, 300f)
    private val aCols = intArrayOf(
        0x5000E400, 0x80FFFF00.toInt(), 0x99FF7E00.toInt(), 0xA6FF0000.toInt(), 0xB08F3F97.toInt(), 0xBE7E0023.toInt(),
    )
    fun aqi(v: Float) = if (v.isNaN()) 0 else Palette.ramp(v, aStops, aCols)

    // Dust near the ground, in micrograms per cubic metre.
    private val dStops = floatArrayOf(20f, 50f, 100f, 250f, 600f, 1500f)
    private val dCols = intArrayOf(
        0x30E8C890, 0x70E0B070, 0x99D89A50.toInt(), 0xB0C87D3C.toInt(), 0xC4A85A28.toInt(), 0xD27A3A1A.toInt(),
    )
    fun dust(v: Float) = if (v.isNaN() || v < 20f) 0 else Palette.ramp(v, dStops, dCols)

    fun pressure(h: Float) = if (h.isNaN()) 0 else Palette.ramp(h, pStops, pCols)
}

/** A pale grey version of the OpenStreetMap picture, so the weather colours stand out on it. */
fun lightMapFilter(): ColorFilter {
    val m = ColorMatrix()
    m.setSaturation(0.12f)
    m.postConcat(ColorMatrix(floatArrayOf(
        0.80f, 0f, 0f, 0f, 38f,
        0f, 0.80f, 0f, 0f, 38f,
        0f, 0f, 0.80f, 0f, 42f,
        0f, 0f, 0f, 1f, 0f,
    )))
    return ColorMatrixColorFilter(m)
}

/**
 * Turns a grey infrared satellite picture (cold cloud tops bright, warm ground dark) into
 * clouds only: one colour whose strength follows the brightness, with clear ground see-through.
 */
fun cloudFilter(light: Boolean): ColorFilter {
    val r = if (light) 70f else 240f
    val g = if (light) 84f else 244f
    val b = if (light) 106f else 250f
    return ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        0f, 0f, 0f, 0f, r,
        0f, 0f, 0f, 0f, g,
        0f, 0f, 0f, 0f, b,
        0.75f, 0.75f, 0.75f, 0f, -230f,
    )))
}

/** Forecast values on a grid over part of the map, hour by hour. */
class Grid(
    val nx: Int, val ny: Int, val lons: DoubleArray, val lats: DoubleArray,
    val ys: DoubleArray, val times: LongArray, val fields: MutableMap<String, Array<FloatArray>>,
    var fetched: Long, val la: List<String>, val lo: List<String>, val model: String,
) {
    @Volatile var airBusy = false
    val hasAir get() = fields.containsKey("aqi")
    /** The wide map from ECMWF open data, built every three hours: "0p1" (9 km) or "0p25" (25 km). */
    var region = ""
    var km = 0
    var built = ""
    /** Fields of the wide map, one byte a point, with the value of each byte. */
    val bytes = java.util.concurrent.ConcurrentHashMap<String, Pair<Array<ByteArray>, FloatArray>>()
    fun has(key: String) = fields.containsKey(key) || bytes.containsKey(key)
    var meta: JSONObject? = null
    /** Seconds between frames: one hour, or three for the wide map. */
    val step get() = if (times.size > 1) times[1] - times[0] else 3600L

    /** Air quality is a separate download, made only when an air layer or a tapped point needs it. */
    fun addAir(): Boolean {
        if (region.isNotEmpty() || hasAir || airBusy) return false
        airBusy = true
        try {
            val arr = fetchPoints("https://air-quality-api.open-meteo.com/v1/air-quality?hourly=us_aqi,dust" +
                "&past_hours=72&forecast_hours=120&timezone=GMT&timeformat=unixtime", la, lo)
            val n = nx * ny
            val aqi = Array(times.size) { FloatArray(n) { Float.NaN } }
            val dust = Array(times.size) { FloatArray(n) { Float.NaN } }
            val idx = HashMap<Long, Int>(); times.forEachIndexed { i, t -> idx[t] = i }
            for (k in 0 until min(arr.size, n)) {
                val h = arr[k].getJSONObject("hourly")
                val t = h.getJSONArray("time")
                val a = h.optJSONArray("us_aqi"); val d = h.optJSONArray("dust")
                for (s in 0 until t.length()) {
                    // Line the hours up by time, since the two services may start at different hours.
                    val i = idx[t.getLong(s)] ?: continue
                    if (a != null && !a.isNull(s)) aqi[i][k] = a.getDouble(s).toFloat()
                    if (d != null && !d.isNull(s)) dust[i][k] = d.getDouble(s).toFloat()
                }
            }
            fields["aqi"] = aqi; fields["dust"] = dust
            return true
        } catch (e: Exception) {
            return false
        } finally {
            airBusy = false
        }
    }

    fun covers(lon0: Double, lat0: Double, lon1: Double, lat1: Double) =
        lon0 >= lons.first() && lon1 <= lons.last() && lat0 >= lats.last() && lat1 <= lats.first()

    fun value(key: String, pos: Float, i: Int, j: Int): Float {
        val a = floor(pos).toInt().coerceIn(0, times.size - 1)
        val b = min(a + 1, times.size - 1)
        val f = (pos - a).coerceIn(0f, 1f)
        val k = j * nx + i
        bytes[key]?.let { (fr, lut) ->
            val va = lut[fr[a][k].toInt() and 255]
            return va + (lut[fr[b][k].toInt() and 255] - va) * f
        }
        val field = fields[key] ?: return Float.NaN
        return field[a][k] + (field[b][k] - field[a][k]) * f
    }

    /** All values of one field at one moment. */
    fun frame(key: String, pos: Float): FloatArray {
        val a = floor(pos).toInt().coerceIn(0, times.size - 1)
        val b = min(a + 1, times.size - 1)
        val f = (pos - a).coerceIn(0f, 1f)
        val n = nx * ny
        val out = FloatArray(n)
        val bt = bytes[key]
        if (bt != null) {
            val (fr, lut) = bt; val fa = fr[a]; val fb = fr[b]
            for (k in 0 until n) { val va = lut[fa[k].toInt() and 255]; out[k] = va + (lut[fb[k].toInt() and 255] - va) * f }
            return out
        }
        val field = fields[key] ?: return FloatArray(n) { Float.NaN }
        val fa = field[a]; val fb = field[b]
        for (k in 0 until n) out[k] = fa[k] + (fb[k] - fa[k]) * f
        return out
    }

    /** Grid position (fractional column and row) of a point given in map units, or null outside. */
    fun cell(mx: Double, my: Double): FloatArray? {
        val fx = (mx - Merc.x(lons.first())) / (Merc.x(lons.last()) - Merc.x(lons.first())) * (nx - 1)
        val fy = (my - ys.first()) / (ys.last() - ys.first()) * (ny - 1)
        if (fx < 0 || fy < 0 || fx > nx - 1 || fy > ny - 1) return null
        return floatArrayOf(fx.toFloat(), fy.toFloat())
    }

    fun sample(v: FloatArray, fx: Float, fy: Float): Float {
        val i = min(fx.toInt(), nx - 2); val j = min(fy.toInt(), ny - 2)
        val tx = fx - i; val ty = fy - j
        val a = v[j * nx + i]; val b = v[j * nx + i + 1]
        val c = v[(j + 1) * nx + i]; val d = v[(j + 1) * nx + i + 1]
        return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty
    }

    /** One value at a place and moment, or NaN outside the grid. */
    fun at(key: String, pos: Float, lon: Double, lat: Double): Float {
        val c = cell(Merc.x(lon), Merc.y(lat)) ?: return Float.NaN
        return sample(frame(key, pos), c[0], c[1])
    }

    companion object {
        /** Open-Meteo hourly variable for each field. Wind direction is turned into u and v. */
        private val VARS = linkedMapOf(
            "temp" to "temperature_2m",
            "feel" to "apparent_temperature",
            "rain" to "precipitation",
            "wind" to "wind_speed_10m",
            "dir" to "wind_direction_10m",
            "cloud" to "cloud_cover",
            "dew" to "dew_point_2m",
            "uv" to "uv_index",
            "pres" to "pressure_msl",
            "snow" to "snowfall",
        )

        private const val CHUNK = 200
        // Three days back and six days ahead.
        private const val HOURS = "&past_hours=72&forecast_hours=144"

        /** Downloads many places in pieces, so no address gets too long. */
        fun fetchPoints(base: String, la: List<String>, lo: List<String>): List<JSONObject> {
            val out = ArrayList<JSONObject>()
            var i = 0
            while (i < la.size) {
                val e = min(i + CHUNK, la.size)
                val raw = Net.text(base + "&latitude=" + la.subList(i, e).joinToString(",") +
                    "&longitude=" + lo.subList(i, e).joinToString(","), 60000)
                if (raw.trimStart().startsWith("[")) {
                    val a = JSONArray(raw); for (k in 0 until a.length()) out.add(a.getJSONObject(k))
                } else out.add(JSONObject(raw))
                i = e
            }
            return out
        }

        // ---------- The wide map: Egypt to Iraq, Turkey to Saudi Arabia ----------
        private const val DATA = "https://balkurdi.github.io/sahab-weather/data/"
        val REGION_KEYS = setOf("precip", "cloud", "temp", "feel", "wind", "dew", "pres")
        fun inRegion(lon: Double, lat: Double) = lon in 24.0..50.0 && lat in 14.0..42.0

        /** The wide map's grid and times, with no fields yet. Its pictures are kept on the phone until the next build. */
        fun region(ctx: Context, res: String): Grid {
            val dir = File(ctx.cacheDir, "region/$res").apply { mkdirs() }
            val text = try {
                Net.text(DATA + "$res/meta.json?" + System.currentTimeMillis() / 600_000, 30000).also { File(dir, "meta.json").writeText(it) }
            } catch (e: Exception) {
                File(dir, "meta.json").takeIf { it.exists() }?.readText() ?: throw e
            }
            val m = JSONObject(text)
            val nx = m.getInt("nx"); val ny = m.getInt("ny")
            val lon0 = m.getDouble("lon0"); val lon1 = m.getDouble("lon1")
            val y0 = Merc.y(m.getDouble("lat0")); val y1 = Merc.y(m.getDouble("lat1"))
            val lons = DoubleArray(nx) { lon0 + (lon1 - lon0) * it / (nx - 1) }
            val ys = DoubleArray(ny) { y0 + (y1 - y0) * it / (ny - 1) }
            val lats = DoubleArray(ny) { Merc.lat(ys[it]) }
            val ta = m.getJSONArray("times")
            val times = LongArray(ta.length()) { ta.getLong(it) }
            val g = Grid(nx, ny, lons, lats, ys, times, HashMap(), System.currentTimeMillis(), emptyList(), emptyList(), "ECMWF")
            g.region = res; g.km = m.optInt("km"); g.built = m.optString("built")
            g.meta = m
            return g
        }

        /** Downloads one field's picture (or takes the saved one) and keeps each frame as bytes. */
        fun regionField(ctx: Context, g: Grid, key: String) {
            if (g.bytes.containsKey(key)) return
            if (key == "wind") {
                regionField(ctx, g, "u"); regionField(ctx, g, "v")
                val (u, lu) = g.bytes["u"]!!; val (v, lv) = g.bytes["v"]!!
                val lw = FloatArray(256) { it * 0.6f }
                val fr = Array(g.times.size) { s ->
                    ByteArray(g.nx * g.ny) { k ->
                        val sp = kotlin.math.hypot(lu[u[s][k].toInt() and 255], lv[v[s][k].toInt() and 255])
                        (sp / 0.6f).roundToInt().coerceIn(0, 255).toByte()
                    }
                }
                g.bytes["wind"] = fr to lw
                return
            }
            val m = g.meta ?: return
            val name = m.getJSONObject("files").getString(key)
            val file = File(ctx.cacheDir, "region/${g.region}/" + g.built.replace(":", "") + "-" + name)
            val data = if (file.exists()) file.readBytes() else Net.get(DATA + "${g.region}/$name?" + g.built, 60000).also {
                file.parentFile?.listFiles()?.filter { f -> f.name.endsWith("-$name") }?.forEach { f -> f.delete() }
                file.writeBytes(it)
            }
            val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inPremultiplied = false; inScaled = false }
            val bmp = BitmapFactory.decodeByteArray(data, 0, data.size, o) ?: throw java.io.IOException("bad picture")
            val c = m.getJSONObject("codes").getJSONObject(key)
            val lut = FloatArray(256)
            if (c.optString("kind") == "precip") {
                val top = c.getDouble("top").toFloat()
                for (b in 0 until 256) lut[b] = when { b == 0 -> 0f; b < 128 -> ((b - 1) / 126f).let { it * it } * top; else -> -((b - 128) / 127f).let { it * it } * top }
            } else {
                val add = c.getDouble("add").toFloat(); val mul = c.getDouble("mul").toFloat()
                for (b in 0 until 256) lut[b] = (b - add) * mul
            }
            val cols = m.getInt("cols")
            val row = IntArray(g.nx)
            val fr = Array(g.times.size) { s ->
                val r = s / cols; val col = s % cols
                val out = ByteArray(g.nx * g.ny)
                for (j in 0 until g.ny) {
                    bmp.getPixels(row, 0, g.nx, col * g.nx, r * g.ny + j, g.nx, 1)
                    for (i in 0 until g.nx) out[j * g.nx + i] = ((row[i] shr 16) and 255).toByte()
                }
                out
            }
            bmp.recycle()
            g.bytes[key] = fr to lut
        }

        /** Rows evenly spaced on the map (not in latitude), so the picture lines up with it. */
        fun fetch(lon0: Double, lat0: Double, lon1: Double, lat1: Double, nx: Int, ny: Int): Grid {
            val lons = DoubleArray(nx) { lon0 + (lon1 - lon0) * it / (nx - 1) }
            val y0 = Merc.y(lat1); val y1 = Merc.y(lat0)
            val ys = DoubleArray(ny) { y0 + (y1 - y0) * it / (ny - 1) }
            val lats = DoubleArray(ny) { Merc.lat(ys[it]) }
            val la = ArrayList<String>(); val lo = ArrayList<String>()
            for (j in 0 until ny) for (i in 0 until nx) {
                la.add(String.format(java.util.Locale.US, "%.2f", lats[j]))
                lo.add(String.format(java.util.Locale.US, "%.2f", lons[i]))
            }
            val base = "https://api.open-meteo.com/v1/forecast?hourly=" + VARS.values.joinToString(",") +
                HOURS + "&timezone=GMT&timeformat=unixtime&wind_speed_unit=kmh"
            // ECMWF's 9 km model first; if it is unavailable, Open-Meteo's own choice for the area.
            var model = "ECMWF IFS 9 km"
            val arr = try { fetchPoints("$base&models=ecmwf_ifs", la, lo) } catch (e: Exception) { model = ""; fetchPoints(base, la, lo) }
            val first = arr[0].getJSONObject("hourly").getJSONArray("time")
            val nt = first.length()
            val times = LongArray(nt) { first.getLong(it) }
            val n = nx * ny
            val fields = HashMap<String, Array<FloatArray>>()
            for (key in VARS.keys) fields[key] = Array(nt) { FloatArray(n) { Float.NaN } }
            for (k in 0 until min(arr.size, n)) {
                val h = arr[k].getJSONObject("hourly")
                for ((key, name) in VARS) {
                    val a = h.optJSONArray(name) ?: h.optJSONArray(name + "_ecmwf_ifs") ?: continue
                    val f = fields[key]!!
                    for (s in 0 until min(nt, a.length())) f[s][k] = if (a.isNull(s)) Float.NaN else a.getDouble(s).toFloat()
                }
            }
            for (s in 0 until nt) for (k in 0 until n) {
                val r = fields["rain"]!![s]; if (r[k].isNaN()) r[k] = 0f
            }
            // Wind blowing towards: east (u) and north (v), in km/h.
            val u = Array(nt) { FloatArray(n) }
            val v = Array(nt) { FloatArray(n) }
            for (s in 0 until nt) for (k in 0 until n) {
                val sp = fields["wind"]!![s][k]; val d = fields["dir"]!![s][k]
                if (sp.isNaN() || d.isNaN()) continue
                val r = Math.toRadians(d.toDouble())
                u[s][k] = (-sp * sin(r)).toFloat()
                v[s][k] = (-sp * cos(r)).toFloat()
            }
            fields["u"] = u; fields["v"] = v
            // Precipitation with snow as negative values, so one picture can colour them apart.
            // Open-Meteo: 7 cm of snow is about 10 mm of water.
            val precip = Array(nt) { s ->
                FloatArray(n) { k ->
                    val p = fields["rain"]!![s][k]
                    val sn = fields["snow"]!![s][k].let { if (it.isNaN()) 0f else it * 10f / 7f }
                    if (sn > 0.05f && sn >= p * 0.5f) -p.coerceAtLeast(sn) else p
                }
            }
            fields["precip"] = precip
            return Grid(nx, ny, lons, lats, ys, times, fields, System.currentTimeMillis(), la, lo, model)
        }

    }
}

/** A map you can drag and pinch, with a radar or forecast layer drawn over it. */
class MapView(ctx: Context, memMb: Int = 48) : View(ctx) {
    val cache = TileCache(ctx, memMb)
    var lat = Place.AMMAN.lat
    var lon = Place.AMMAN.lon
    var zoom = 7.0
    var marker: Place? = null
    private val tile = dp(220f)

    var base: TileLayer? = null
    var labels: TileLayer? = null
    var overlay: TileLayer? = null
    /** The next picture, faded in over [overlay] by [blend], so the loop plays smoothly. */
    var overlayB: TileLayer? = null
    var blend = 0f
    var overlayAlpha = 200

    /** The forecast field drawn over the map, or null for none. */
    var style: GridStyle? = null
        set(v) { field = v; resetParticles() }
    var grid: Grid? = null
        set(v) { field = v; resetParticles() }
    var gridPos = 0f
    var onMoved: () -> Unit = {}
    var onTap: (lon: Double, lat: Double) -> Unit = { _, _ -> }
    /** A point the user tapped, shown with a ring. */
    var pin: DoubleArray? = null
    /** A past weather check (lon, lat), shown in orange. */
    var check: DoubleArray? = null
    /** False in the small map on the home screen: it does not pan, and a tap calls [onPlainTap]. */
    var interactive = true
    var onPlainTap: () -> Unit = {}
    private var downX = 0f
    private var downY = 0f

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridBmp = arrayOfNulls<Bitmap>(2)
    private val gridPx = arrayOfNulls<IntArray>(2)

    init {
        cache.onLoaded = { invalidate() }
        cache.trimDisk()
    }

    private fun world() = tile * 2.0.pow(zoom)

    fun toScreenX(lonV: Double) = ((Merc.x(lonV) - Merc.x(lon)) * world() + width / 2.0).toFloat()
    fun toScreenY(latV: Double) = ((Merc.y(latV) - Merc.y(lat)) * world() + height / 2.0).toFloat()
    fun lonAt(sx: Float) = Merc.lon(Merc.x(lon) + (sx - width / 2.0) / world())
    fun latAt(sy: Float) = Merc.lat(Merc.y(lat) + (sy - height / 2.0) / world())

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomAt(zoom + ln(d.scaleFactor.toDouble()) / ln(2.0), d.focusX, d.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val w = world()
            lon = Merc.lon(((Merc.x(lon) + dx / w) % 1.0 + 1.0) % 1.0)
            lat = Merc.lat((Merc.y(lat) + dy / w).coerceIn(0.02, 0.98))
            invalidate()
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val lo = lonAt(e.x); val la = latAt(e.y)
            pin = doubleArrayOf(lo, la)
            onTap(lo, la)
            invalidate()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomAt(zoom + 1, e.x, e.y)
            return true
        }
    })

    fun zoomAt(z: Double, fx: Float, fy: Float) {
        val nz = z.coerceIn(2.0, 12.0)
        val flon = lonAt(fx); val flat = latAt(fy)
        zoom = nz
        // Keep the point under the fingers in place.
        val w = world()
        lon = Merc.lon(Merc.x(flon) - (fx - width / 2.0) / w)
        lat = Merc.lat((Merc.y(flat) - (fy - height / 2.0) / w).coerceIn(0.02, 0.98))
        resetParticles()
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!interactive) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y }
                MotionEvent.ACTION_UP -> if (abs(e.x - downX) < dp(12f) && abs(e.y - downY) < dp(12f)) onPlainTap()
            }
            return true
        }
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress) gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) onMoved()
        return true
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(if (MapColors.light) 0xFFD8DBDF.toInt() else 0xFF0E1422.toInt())
        base?.let { drawLayer(c, it, 255) }
        overlay?.let { drawLayer(c, it, if (overlayB == null) overlayAlpha else (overlayAlpha * (1 - blend)).roundToInt()) }
        overlayB?.let { if (blend > 0.01f) drawLayer(c, it, (overlayAlpha * blend).roundToInt()) }
        style?.under?.let { drawGrid(c, it, 0) }
        style?.let { drawGrid(c, it, 1) }
        labels?.let { drawLayer(c, it, 255) }
        if (style?.particles == true) drawParticles(c)
        marker?.let { dot(c, toScreenX(it.lon), toScreenY(it.lat), 0xFFFF3B30.toInt()) }
        check?.let { dot(c, toScreenX(it[0]), toScreenY(it[1]), 0xFFFF9500.toInt()) }
        pin?.let {
            val x = toScreenX(it[0]); val y = toScreenY(it[1])
            text.style = Paint.Style.STROKE; text.strokeWidth = dp(2.5f); text.color = 0xFFFFFFFF.toInt()
            c.drawCircle(x, y, dp(9f), text)
            text.style = Paint.Style.FILL
        }
    }

    private fun dot(c: Canvas, x: Float, y: Float, color: Int) {
        text.style = Paint.Style.FILL; text.color = 0xFFFFFFFF.toInt()
        c.drawCircle(x, y, dp(9f), text)
        text.color = color
        c.drawCircle(x, y, dp(6.5f), text)
    }

    private val src = Rect()
    private val dst = RectF()

    /** Asks for the pictures of a layer that the view needs, without drawing them. */
    fun prefetch(layer: TileLayer) = drawLayer(null, layer, 0)

    private fun drawLayer(c: Canvas?, layer: TileLayer, alpha: Int) {
        val tz = min(layer.maxZ, max(0, floor(zoom + 0.35).toInt()))
        val n = 1 shl tz
        val ts = tile * 2.0.pow(zoom - tz) // screen size of one tile
        val w = world()
        val ox = Merc.x(lon) * w - width / 2.0
        val oy = Merc.y(lat) * w - height / 2.0
        val i0 = floor(ox / ts).toInt(); val i1 = floor((ox + width) / ts).toInt()
        val j0 = max(0, floor(oy / ts).toInt()); val j1 = min(n - 1, floor((oy + height) / ts).toInt())
        paint.alpha = alpha
        paint.colorFilter = layer.filter
        for (j in j0..j1) for (i in i0..i1) {
            val x = ((i % n) + n) % n
            dst.set((i * ts - ox).toFloat(), (j * ts - oy).toFloat(), ((i + 1) * ts - ox).toFloat() + 0.5f, ((j + 1) * ts - oy).toFloat() + 0.5f)
            val key = layer.id + "/" + tz + "/" + x + "/" + j
            val bmp = cache.get(key, layer.url(tz, x, j), layer.maxAgeMs)
            if (c == null) continue
            if (bmp != null) {
                c.drawBitmap(bmp, null, dst, paint)
                continue
            }
            // While it loads, stretch a coarser picture that is already in memory.
            for (k in 1..4) {
                if (tz - k < 0) break
                val pk = layer.id + "/" + (tz - k) + "/" + (x shr k) + "/" + (j shr k)
                val pb = cache.peek(pk) ?: continue
                val part = pb.width / (1 shl k)
                val sx = (x and ((1 shl k) - 1)) * part
                val sy = (j and ((1 shl k) - 1)) * part
                src.set(sx, sy, sx + part, sy + part)
                c.drawBitmap(pb, src, dst, paint)
                break
            }
        }
        paint.alpha = 255
        paint.colorFilter = null
    }

    private fun drawGrid(c: Canvas, st: GridStyle, slot: Int) {
        val g = grid ?: return
        val scale = max(1, (170f / (g.nx - 1)).roundToInt())
        val bw = (g.nx - 1) * scale + 1
        val bh = (g.ny - 1) * scale + 1
        val old = gridBmp[slot]
        val bmp = if (old == null || old.width != bw || old.height != bh) {
            gridPx[slot] = IntArray(bw * bh)
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { gridBmp[slot] = it }
        } else old
        val px = gridPx[slot]!!
        val v = g.frame(st.key, gridPos)
        for (y in 0 until bh) {
            val fy = y.toFloat() / scale
            for (x in 0 until bw) {
                px[y * bw + x] = st.color(g.sample(v, x.toFloat() / scale, fy))
            }
        }
        bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
        dst.set(toScreenX(g.lons.first()), toScreenY(g.lats.first()), toScreenX(g.lons.last()), toScreenY(g.lats.last()))
        c.drawBitmap(bmp, null, dst, paint)
        val label = st.label ?: return
        // Values at every other point, where there is room.
        text.textSize = dp(13f); text.typeface = Typeface.DEFAULT_BOLD; text.textAlign = Paint.Align.CENTER
        val stepX = max(1, kotlin.math.ceil(dp(48f) / abs(dst.width() / (g.nx - 1))).toInt())
        val stepY = max(1, kotlin.math.ceil(dp(36f) / abs(dst.height() / (g.ny - 1))).toInt())
        for (j in 1 until g.ny - 1 step stepY) for (i in 1 until g.nx - 1 step stepX) {
            val t = v[j * g.nx + i]
            if (t.isNaN()) continue
            val sx = toScreenX(g.lons[i]); val sy = toScreenY(g.lats[j])
            if (sx < 0 || sy < 0 || sx > width || sy > height) continue
            val s = label(t)
            text.color = 0xCC000000.toInt()
            c.drawText(s, sx + dp(1f), sy + dp(5f), text)
            text.color = 0xFFFFFFFF.toInt()
            c.drawText(s, sx, sy + dp(4f), text)
        }
    }

    // Wind: short white lines that drift with the wind, in map units so they move with the map.
    private val trail = 7
    private var px = DoubleArray(0)
    private var py = DoubleArray(0)
    private var hist = FloatArray(0)
    private var age = IntArray(0)
    private var lines = FloatArray(0)
    private val windPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD8FFFFFF.toInt(); strokeCap = Paint.Cap.ROUND
    }

    private fun resetParticles() { px = DoubleArray(0) }

    private fun spawn(k: Int) {
        val w = world()
        px[k] = Merc.x(lon) + (Random.nextDouble() * width - width / 2.0) / w
        py[k] = Merc.y(lat) + (Random.nextDouble() * height - height / 2.0) / w
        age[k] = Random.nextInt(0, 80)
        val sx = (width / 2.0 + (px[k] - Merc.x(lon)) * w).toFloat()
        val sy = (height / 2.0 + (py[k] - Merc.y(lat)) * w).toFloat()
        for (h in 0 until trail) { hist[(k * trail + h) * 2] = sx; hist[(k * trail + h) * 2 + 1] = sy }
    }

    private fun drawParticles(c: Canvas) {
        val g = grid ?: return
        if (width == 0) return
        val count = (width.toLong() * height / (dp(22f) * dp(22f))).toInt().coerceIn(200, 1600)
        if (px.size != count) {
            px = DoubleArray(count); py = DoubleArray(count); age = IntArray(count)
            hist = FloatArray(count * trail * 2); lines = FloatArray(count * (trail - 1) * 4)
            for (k in 0 until count) spawn(k)
        }
        val u = g.frame("u", gridPos); val v = g.frame("v", gridPos)
        val w = world()
        val cx = Merc.x(lon); val cy = Merc.y(lat)
        // Screen pixels per frame for each km/h of wind.
        val speed = dp(0.035f)
        var n = 0
        for (k in 0 until count) {
            val cell = g.cell(px[k], py[k])
            age[k]++
            if (cell == null || age[k] > 110) { spawn(k); continue }
            val du = g.sample(u, cell[0], cell[1]); val dv = g.sample(v, cell[0], cell[1])
            if (du.isNaN() || dv.isNaN()) { spawn(k); continue }
            px[k] += du * speed / w
            py[k] -= dv * speed / w
            val sx = (width / 2.0 + (px[k] - cx) * w).toFloat()
            val sy = (height / 2.0 + (py[k] - cy) * w).toFloat()
            if (sx < -20 || sy < -20 || sx > width + 20 || sy > height + 20) { spawn(k); continue }
            val b = k * trail * 2
            System.arraycopy(hist, b + 2, hist, b, (trail - 1) * 2)
            hist[b + (trail - 1) * 2] = sx; hist[b + (trail - 1) * 2 + 1] = sy
            for (h in 0 until trail - 1) {
                lines[n++] = hist[b + h * 2]; lines[n++] = hist[b + h * 2 + 1]
                lines[n++] = hist[b + h * 2 + 2]; lines[n++] = hist[b + h * 2 + 3]
            }
        }
        windPaint.strokeWidth = dp(1.4f)
        windPaint.color = if (MapColors.light) 0xCC1C2A44.toInt() else 0xD8FFFFFF.toInt()
        c.drawLines(lines, 0, n, windPaint)
        postInvalidateOnAnimation()
    }
}

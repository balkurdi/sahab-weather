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
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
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
class TileCache(ctx: Context) {
    private val mem = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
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

/** Forecast values on a grid over part of the map, hour by hour. */
class Grid(
    val nx: Int, val ny: Int, val lons: DoubleArray, val lats: DoubleArray,
    val ys: DoubleArray, val times: LongArray, val temp: Array<FloatArray>, val rain: Array<FloatArray>,
    val fetched: Long,
) {
    fun covers(lon0: Double, lat0: Double, lon1: Double, lat1: Double) =
        lon0 >= lons.first() && lon1 <= lons.last() && lat0 >= lats.last() && lat1 <= lats.first()

    fun value(field: Array<FloatArray>, pos: Float, i: Int, j: Int): Float {
        val a = floor(pos).toInt().coerceIn(0, times.size - 1)
        val b = min(a + 1, times.size - 1)
        val f = pos - a
        val k = j * nx + i
        return field[a][k] + (field[b][k] - field[a][k]) * f
    }

    companion object {
        /** Rows evenly spaced on the map (not in latitude), so the picture lines up with it. */
        fun fetch(lon0: Double, lat0: Double, lon1: Double, lat1: Double, nx: Int, ny: Int): Grid {
            val lons = DoubleArray(nx) { lon0 + (lon1 - lon0) * it / (nx - 1) }
            val y0 = Merc.y(lat1); val y1 = Merc.y(lat0)
            val ys = DoubleArray(ny) { y0 + (y1 - y0) * it / (ny - 1) }
            val lats = DoubleArray(ny) { Merc.lat(ys[it]) }
            val la = StringBuilder(); val lo = StringBuilder()
            for (j in 0 until ny) for (i in 0 until nx) {
                if (la.isNotEmpty()) { la.append(','); lo.append(',') }
                la.append(String.format(java.util.Locale.US, "%.3f", lats[j]))
                lo.append(String.format(java.util.Locale.US, "%.3f", lons[i]))
            }
            val raw = Net.text(
                "https://api.open-meteo.com/v1/forecast?latitude=$la&longitude=$lo" +
                    "&hourly=temperature_2m,precipitation&forecast_hours=48&timezone=GMT&timeformat=unixtime",
                40000,
            )
            val arr: JSONArray = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONArray().put(JSONObject(raw))
            val first = arr.getJSONObject(0).getJSONObject("hourly").getJSONArray("time")
            val nt = first.length()
            val times = LongArray(nt) { first.getLong(it) }
            val temp = Array(nt) { FloatArray(nx * ny) }
            val rain = Array(nt) { FloatArray(nx * ny) }
            for (k in 0 until min(arr.length(), nx * ny)) {
                val h = arr.getJSONObject(k).getJSONObject("hourly")
                val t = h.getJSONArray("temperature_2m")
                val p = h.getJSONArray("precipitation")
                for (s in 0 until nt) {
                    temp[s][k] = if (t.isNull(s)) Float.NaN else t.getDouble(s).toFloat()
                    rain[s][k] = if (p.isNull(s)) 0f else p.getDouble(s).toFloat()
                }
            }
            return Grid(nx, ny, lons, lats, ys, times, temp, rain, System.currentTimeMillis())
        }
    }
}

/** A map you can drag and pinch, with a radar or forecast layer drawn over it. */
class MapView(ctx: Context) : View(ctx) {
    val cache = TileCache(ctx)
    var lat = Place.AMMAN.lat
    var lon = Place.AMMAN.lon
    var zoom = 7.0
    var marker: Place? = null
    private val tile = dp(220f)

    var base: TileLayer? = null
    var labels: TileLayer? = null
    var overlay: TileLayer? = null
    var overlayAlpha = 200

    /** 1 = forecast rain, 2 = forecast temperature, else none. */
    var gridMode = 0
    var grid: Grid? = null
    var gridPos = 0f
    var onMoved: () -> Unit = {}

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private var gridBmp: Bitmap? = null
    private var gridPx: IntArray? = null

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
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress) gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) onMoved()
        return true
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF0E1422.toInt())
        base?.let { drawLayer(c, it, 255) }
        overlay?.let { drawLayer(c, it, overlayAlpha) }
        if (gridMode == 1 || gridMode == 2) drawGrid(c)
        labels?.let { drawLayer(c, it, 255) }
        marker?.let {
            val x = toScreenX(it.lon); val y = toScreenY(it.lat)
            text.style = Paint.Style.FILL; text.color = 0xFFFFFFFF.toInt()
            c.drawCircle(x, y, dp(8f), text)
            text.color = 0xFF2F7CF6.toInt()
            c.drawCircle(x, y, dp(5.5f), text)
        }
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

    private fun drawGrid(c: Canvas) {
        val g = grid ?: return
        val scale = 10
        val bw = (g.nx - 1) * scale + 1
        val bh = (g.ny - 1) * scale + 1
        val old = gridBmp
        val bmp = if (old == null || old.width != bw || old.height != bh) {
            gridPx = IntArray(bw * bh)
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { gridBmp = it }
        } else old
        val px = gridPx!!
        val field = if (gridMode == 1) g.rain else g.temp
        // Values for this moment at each grid point.
        val v = FloatArray(g.nx * g.ny) { k -> g.value(field, gridPos, k % g.nx, k / g.nx) }
        for (y in 0 until bh) {
            val fy = y.toFloat() / scale
            val j = min(fy.toInt(), g.ny - 2); val ty = fy - j
            for (x in 0 until bw) {
                val fx = x.toFloat() / scale
                val i = min(fx.toInt(), g.nx - 2); val tx = fx - i
                val a = v[j * g.nx + i]; val b = v[j * g.nx + i + 1]
                val cc = v[(j + 1) * g.nx + i]; val d = v[(j + 1) * g.nx + i + 1]
                val value = (a * (1 - tx) + b * tx) * (1 - ty) + (cc * (1 - tx) + d * tx) * ty
                px[y * bw + x] = if (gridMode == 1) Palette.rain(value) else if (value.isNaN()) 0 else (Palette.temp(value.toDouble()) and 0x00FFFFFF) or (0x99 shl 24)
            }
        }
        bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
        dst.set(toScreenX(g.lons.first()), toScreenY(g.lats.first()), toScreenX(g.lons.last()), toScreenY(g.lats.last()))
        c.drawBitmap(bmp, null, dst, paint)
        if (gridMode == 2) {
            // Temperatures at every other point, where there is room.
            text.textSize = dp(13f); text.typeface = Typeface.DEFAULT_BOLD; text.textAlign = Paint.Align.CENTER
            val stepX = (dst.width() / (g.nx - 1)).let { if (it < dp(44f)) 2 else 1 }
            val stepY = (dst.height() / (g.ny - 1)).let { if (it < dp(36f)) 2 else 1 }
            for (j in 1 until g.ny - 1 step stepY) for (i in 1 until g.nx - 1 step stepX) {
                val t = v[j * g.nx + i]
                if (t.isNaN()) continue
                val sx = toScreenX(g.lons[i]); val sy = toScreenY(g.lats[j])
                if (sx < 0 || sy < 0 || sx > width || sy > height) continue
                text.color = 0xCC000000.toInt()
                c.drawText("${t.roundToInt()}°", sx + dp(1f), sy + dp(5f), text)
                text.color = 0xFFFFFFFF.toInt()
                c.drawText("${t.roundToInt()}°", sx, sy + dp(4f), text)
            }
        }
    }
}

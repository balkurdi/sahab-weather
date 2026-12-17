package app.sahab

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONObject
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The animated map: radar for the last two hours, or the forecast for the next 48 hours. */
class MapActivity : Activity() {
    private lateinit var map: MapView
    private lateinit var prefs: Prefs
    private lateinit var timeText: TextView
    private lateinit var seek: SeekBar
    private lateinit var play: Button
    private lateinit var legend: LegendView
    private lateinit var note: TextView
    private val tabs = ArrayList<TextView>()
    private val ui = Handler(Looper.getMainLooper())
    private var mode = 0 // 0 radar, 1 rain forecast, 2 temperature
    private var playing = true

    private class Frame(val time: Long, val layer: TileLayer)
    private var frames: List<Frame> = emptyList()
    private var framesAt = 0L
    private var frame = 0
    private var gridBusy = false
    private var lastGridTry = 0L

    private fun cartoLayer(id: String, style: String, key: String) = TileLayer(id, 18, 30L * 86400_000) { z, x, y ->
        "https://${"abcd"[(x + y) % 4]}.basemaps.cartocdn.com/$style/$z/$x/$y@2x.png?key=$key"
    }

    /** OpenStreetMap's own tiles, darkened in the app. Used when there is no CARTO key. */
    private val osmLayer = TileLayer("osm", 19, 14L * 86400_000, darkMapFilter()) { z, x, y ->
        "https://tile.openstreetmap.org/$z/$x/$y.png"
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        window.statusBarColor = 0xFF0E1422.toInt()
        window.navigationBarColor = 0xFF0E1422.toInt()
        val root = FrameLayout(this)
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        map = MapView(this)
        val key = prefs.cartoKey.trim()
        if (key.isNotEmpty()) {
            map.base = cartoLayer("cb", "dark_nolabels", key)
            map.labels = cartoLayer("cl", "dark_only_labels", key)
        } else {
            map.base = osmLayer
        }
        val place = prefs.place()
        map.lat = place.lat; map.lon = place.lon; map.zoom = 7.0
        map.marker = place
        map.onMoved = { ui.removeCallbacks(settle); ui.postDelayed(settle, 700) }
        root.addView(map, FrameLayout.LayoutParams(-1, -1))

        // Top: back and the three layers.
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt())
        val back = pill("رجوع")
        back.setOnClickListener { finish() }
        top.addView(back)
        val seg = LinearLayout(this)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.background = round(0xCC1B2538.toInt(), dp(20f))
        listOf("رادار المطر", "المطر المتوقع", "الحرارة").forEachIndexed { i, s ->
            val t = TextView(this)
            t.text = s; t.textSize = 14f; t.setTextColor(Palette.TEXT)
            t.setPadding(dp(12f).toInt(), dp(8f).toInt(), dp(12f).toInt(), dp(8f).toInt())
            t.setOnClickListener { setMode(i) }
            tabs.add(t); seg.addView(t)
        }
        val segLp = LinearLayout.LayoutParams(-2, -2)
        segLp.marginStart = dp(8f).toInt()
        top.addView(seg, segLp)
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Side: zoom and my place.
        val side = LinearLayout(this)
        side.orientation = LinearLayout.VERTICAL
        for ((label, act) in listOf<Pair<String, () -> Unit>>(
            "+" to { map.zoomAt(map.zoom + 1, map.width / 2f, map.height / 2f); settle.run() },
            "−" to { map.zoomAt(map.zoom - 1, map.width / 2f, map.height / 2f); settle.run() },
            "◎" to { map.lat = place.lat; map.lon = place.lon; map.zoom = 7.0; map.invalidate(); settle.run() },
        )) {
            val bt = pill(label)
            bt.textSize = 20f
            bt.setOnClickListener { act() }
            val lp = LinearLayout.LayoutParams(dp(48f).toInt(), dp(48f).toInt())
            lp.topMargin = dp(8f).toInt()
            side.addView(bt, lp)
        }
        val sideLp = FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL)
        sideLp.marginStart = dp(10f).toInt()
        root.addView(side, sideLp)

        // Bottom: time, slider, legend.
        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.background = round(0xE6111A2B.toInt(), dp(18f))
        bottom.setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(14f).toInt(), dp(10f).toInt())
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        play = pill("إيقاف")
        play.setOnClickListener { playing = !playing; play.text = if (playing) "إيقاف" else "تشغيل"; if (playing) tick() }
        row.addView(play)
        timeText = TextView(this)
        timeText.setTextColor(Palette.TEXT); timeText.textSize = 15f
        timeText.setPadding(dp(12f).toInt(), 0, dp(4f).toInt(), 0)
        row.addView(timeText, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(row)
        seek = SeekBar(this)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) {
                if (user) show(v)
            }
            override fun onStartTrackingTouch(s: SeekBar) {
                playing = false; play.text = "تشغيل"
            }
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        bottom.addView(seek, LinearLayout.LayoutParams(-1, dp(36f).toInt()))
        legend = LegendView(this)
        bottom.addView(legend, LinearLayout.LayoutParams(-1, dp(34f).toInt()))
        note = TextView(this)
        note.setTextColor(Palette.DIM); note.textSize = 11f
        bottom.addView(note)
        val botLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        botLp.setMargins(dp(10f).toInt(), 0, dp(10f).toInt(), dp(12f).toInt())
        root.addView(bottom, botLp)

        setContentView(root)
        setMode(prefs.mapLayer)
    }

    private fun pill(s: String): Button {
        val bt = Button(this)
        bt.text = s; bt.isAllCaps = false; bt.setTextColor(Palette.TEXT); bt.textSize = 14f
        bt.background = round(0xCC1B2538.toInt(), dp(20f))
        bt.minWidth = 0; bt.minHeight = 0; bt.minimumWidth = 0; bt.minimumHeight = 0
        bt.setPadding(dp(14f).toInt(), dp(8f).toInt(), dp(14f).toInt(), dp(8f).toInt())
        return bt
    }

    private fun round(color: Int, r: Float) = GradientDrawable().apply { setColor(color); cornerRadius = r }

    private fun setMode(m: Int) {
        mode = m
        prefs.mapLayer = m
        tabs.forEachIndexed { i, t -> t.background = if (i == m) round(0xFF2F7CF6.toInt(), dp(20f)) else null }
        legend.mode = m
        legend.invalidate()
        map.gridMode = if (m == 0) 0 else m
        map.overlay = null
        when (m) {
            0 -> {
                note.text = "الرادار: آخر ساعتين، كل 10 دقائق، من RainViewer. التغطية في الأردن والمنطقة محدودة."
                loadRadar()
            }
            else -> {
                note.text = "توقعات Open-Meteo لـ 48 ساعة، كل ساعة، محسوبة على شبكة نقاط فوق المنطقة الظاهرة."
                ensureGrid(force = false)
            }
        }
        note.append(if (prefs.cartoKey.isBlank()) "\n© OpenStreetMap contributors" else "\n© OpenStreetMap contributors, © CARTO")
        seek.progress = 0
        playing = true; play.text = "إيقاف"
        ui.removeCallbacks(ticker)
        tick()
        map.invalidate()
    }

    private fun loadRadar() {
        if (frames.isNotEmpty() && System.currentTimeMillis() - framesAt < 5 * 60_000) {
            afterFrames(); return
        }
        timeText.text = "جارٍ تحميل الرادار…"
        Thread {
            try {
                val o = JSONObject(Net.text("https://api.rainviewer.com/public/weather-maps.json"))
                val host = o.getString("host")
                val past = o.getJSONObject("radar").getJSONArray("past")
                val list = ArrayList<Frame>()
                for (i in 0 until past.length()) {
                    val f = past.getJSONObject(i)
                    val path = f.getString("path")
                    list.add(Frame(f.getLong("time"), TileLayer("rv$path", 7, 7L * 86400_000) { z, x, y ->
                        "$host$path/512/$z/$x/$y/2/1_1.png"
                    }))
                }
                ui.post {
                    frames = list; framesAt = System.currentTimeMillis()
                    if (mode == 0) afterFrames()
                }
            } catch (e: Exception) {
                ui.post { if (mode == 0) timeText.text = "تعذّر تحميل الرادار. تحقق من الإنترنت." }
            }
        }.start()
    }

    private fun afterFrames() {
        if (frames.isEmpty()) return
        seek.max = frames.size - 1
        frame = frames.size - 1
        frames.forEach { map.prefetch(it.layer) }
        show(frame)
    }

    private val settle = Runnable {
        if (mode == 0) frames.forEach { map.prefetch(it.layer) } else ensureGrid(force = false)
    }

    private fun visible(): DoubleArray {
        val lon0 = map.lonAt(0f); val lon1 = map.lonAt(map.width.toFloat())
        val lat1 = map.latAt(0f); val lat0 = map.latAt(map.height.toFloat())
        return doubleArrayOf(lon0, lat0, lon1, lat1)
    }

    private fun ensureGrid(force: Boolean) {
        if (map.width == 0) { ui.postDelayed({ ensureGrid(force) }, 200); return }
        val v = visible()
        val g = map.grid
        val span = v[2] - v[0]
        val fresh = g != null && System.currentTimeMillis() - g.fetched < 45 * 60_000
        val gSpan = g?.let { it.lons.last() - it.lons.first() } ?: 0.0
        val fits = g != null && g.covers(v[0], v[1], v[2], v[3]) && gSpan < span * 3.5
        if (!force && fresh && fits) { afterGrid(); return }
        if (gridBusy || System.currentTimeMillis() - lastGridTry < 4000) return
        if (span > 300) { timeText.text = "قرّب الخريطة قليلاً لعرض التوقعات"; return }
        gridBusy = true
        lastGridTry = System.currentTimeMillis()
        timeText.text = "جارٍ تحميل التوقعات…"
        // A margin around the view, so a little dragging needs no new download.
        val mx = span * 0.25; val my = (v[3] - v[1]) * 0.25
        val lon0 = v[0] - mx; val lon1 = v[2] + mx
        val lat0 = max(-80.0, v[1] - my); val lat1 = min(80.0, v[3] + my)
        val aspect = abs(Merc.y(lat0) - Merc.y(lat1)) / abs(Merc.x(lon1) - Merc.x(lon0))
        val nx = 11
        val ny = (nx * aspect).toInt().coerceIn(6, 16)
        Thread {
            val result = try { Grid.fetch(lon0, lat0, lon1, lat1, nx, ny) } catch (e: Exception) { null }
            ui.post {
                gridBusy = false
                if (result != null) map.grid = result
                if (mode != 0) {
                    if (result == null) timeText.text = "تعذّر تحميل التوقعات. تحقق من الإنترنت." else afterGrid()
                }
            }
        }.start()
    }

    private fun afterGrid() {
        val g = map.grid ?: return
        seek.max = (g.times.size - 1) * 4
        val now = System.currentTimeMillis() / 1000
        val startIdx = g.times.indexOfLast { it <= now }.coerceAtLeast(0)
        if (seek.progress < startIdx * 4) seek.progress = startIdx * 4
        show(seek.progress)
        map.invalidate()
    }

    private fun show(v: Int) {
        seek.progress = v
        if (mode == 0) {
            if (frames.isEmpty()) return
            frame = v.coerceIn(0, frames.size - 1)
            map.overlay = frames[frame].layer
            val t = frames[frame].time
            val ago = System.currentTimeMillis() / 1000 - t
            timeText.text = Fmt.hour(t, TimeZone.getDefault()) + "  (" + Fmt.ago(ago) + ")"
        } else {
            val g = map.grid ?: return
            map.gridPos = v / 4f
            val i = (v / 4).coerceIn(0, g.times.size - 1)
            val t = g.times[i] + (v % 4) * 900
            timeText.text = Fmt.time(t, TimeZone.getDefault(), "EEEE HH:mm")
        }
        map.invalidate()
    }

    private val ticker = Runnable { tick() }

    private fun tick() {
        ui.removeCallbacks(ticker)
        if (!playing) return
        if (mode == 0) {
            if (frames.isNotEmpty()) {
                val next = if (frame >= frames.size - 1) 0 else frame + 1
                show(next)
                ui.postDelayed(ticker, if (next == frames.size - 1) 1600 else 550)
                return
            }
        } else if (map.grid != null) {
            val next = if (seek.progress >= seek.max) 0 else seek.progress + 1
            show(next)
            ui.postDelayed(ticker, if (next == seek.max) 1500 else 110)
            return
        }
        ui.postDelayed(ticker, 500)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(ticker)
    }

    override fun onResume() {
        super.onResume()
        if (playing) tick()
    }

    /** Colour key under the slider. */
    class LegendView(ctx: Context) : View(ctx) {
        var mode = 0
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val barTop = dp(4f); val barBot = dp(14f)
            p.textSize = dp(11f); p.color = Palette.DIM
            if (mode == 2) {
                val stops = listOf(-10.0, 0.0, 10.0, 20.0, 30.0, 40.0)
                val cols = stops.map { Palette.temp(it) }.toIntArray()
                p.shader = LinearGradient(w, 0f, 0f, 0f, cols, null, Shader.TileMode.CLAMP)
                c.drawRoundRect(RectF(0f, barTop, w, barBot), dp(5f), dp(5f), p)
                p.shader = null
                stops.forEachIndexed { i, t ->
                    val x = w - w * i / (stops.size - 1)
                    p.textAlign = when (i) { 0 -> Paint.Align.RIGHT; stops.size - 1 -> Paint.Align.LEFT; else -> Paint.Align.CENTER }
                    c.drawText("${t.toInt()}°", x, height - dp(2f), p)
                }
            } else {
                val rates = listOf(0.2f, 1f, 3f, 8f, 20f, 45f)
                val names = listOf("خفيف", "", "معتدل", "", "غزير", "شديد")
                val cw = w / rates.size
                rates.forEachIndexed { i, r ->
                    p.color = Palette.rain(r) or (0xFF shl 24)
                    val l = w - (i + 1) * cw
                    c.drawRect(l + 1, barTop, l + cw - 1, barBot, p)
                    p.color = Palette.DIM; p.textAlign = Paint.Align.CENTER
                    if (names[i].isNotEmpty()) c.drawText(names[i], l + cw / 2, height - dp(2f), p)
                }
            }
        }
    }
}

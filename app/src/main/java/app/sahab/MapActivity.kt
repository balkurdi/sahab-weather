package app.sahab

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The animated map. Radar and satellite pictures play as a smooth loop, each picture fading
 * into the next; forecast layers play hour by hour with every moment in between worked out.
 */
class MapActivity : Activity() {
    private lateinit var map: MapView
    private lateinit var prefs: Prefs
    private lateinit var timeText: TextView
    private lateinit var seek: SeekBar
    private lateinit var ticks: TicksView
    private lateinit var play: Button
    private lateinit var legend: LegendView
    private lateinit var note: TextView
    private lateinit var info: TextView
    private val tabs = ArrayList<TextView>()
    private val ui = Handler(Looper.getMainLooper())
    private var mode = 0
    private var playing = true

    /** A picture loop, such as radar or satellite: one tile layer per moment. */
    private class Frame(val time: Long, val layer: TileLayer)
    private var radar: List<Frame> = emptyList()
    private var radarAt = 0L
    private var sat: List<Frame> = emptyList()
    private var satAt = 0L
    private var satLight: Boolean? = null
    private var pos = 0f
    private var hold = 0
    private var gridBusy = false
    private var lastGridTry = 0L

    private class Mode(
        val name: String,
        val kind: Int, // 0 radar, 1 satellite, 2 forecast
        val style: GridStyle? = null,
        val legend: Legend,
        val note: String,
    )

    class Legend(val color: (Float) -> Int, val from: Float, val to: Float, val ticks: List<Pair<Float, String>>)

    private val deg: (Float) -> String = { "${it.roundToInt()}°" }
    private val tempLegend = Legend(MapColors::temp, -10f, 45f, listOf(-10f to "-10°", 0f to "0°", 10f to "10°", 20f to "20°", 30f to "30°", 40f to "40°"))
    private val cloudStyle get() = GridStyle("cloud", MapColors::cloud)

    private val modes: List<Mode> by lazy {
        listOf(
            Mode("الرادار", 0, legend = Legend({ MapColors.rain(it) }, 0.1f, 35f, listOf(0.3f to "خفيف", 8f to "غزير")),
                note = "رادار المطر لآخر ساعتين من RainViewer. التغطية فوق الأردن والمنطقة محدودة."),
            Mode("صور الغيوم", 1, legend = Legend({ if (MapColors.light) 0xFF465469.toInt() else 0xFFF0F4FA.toInt() }, 0f, 1f, listOf(0.5f to "غيوم حقيقية من القمر الصناعي")),
                note = "صور Meteosat بالأشعة تحت الحمراء لآخر 3 ساعات. يحتوي على بيانات EUMETSAT Meteosat ${java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)}."),
            Mode("المطر", 2, GridStyle("precip", MapColors::precip, under = GridStyle("cloud", MapColors::cloudUnder)),
                Legend(MapColors::rain, 0.1f, 34f, listOf(0.6f to "خفيف", 4f to "معتدل", 16f to "غزير", 31f to "شديد")),
                note = "المطر والثلج المتوقعان مع الغيوم، من أمس حتى 6 أيام قادمة. الثلج بلون فاتح."),
            Mode("الحرارة", 2, GridStyle("temp", MapColors::temp, deg), tempLegend, note = "درجة الحرارة المتوقعة على ارتفاع مترين."),
            Mode("المحسوسة", 2, GridStyle("feel", MapColors::temp, deg), tempLegend, note = "الحرارة كما يشعر بها الجسم مع الرياح والرطوبة."),
            Mode("الرياح", 2, GridStyle("wind", MapColors::wind, particles = true),
                Legend(MapColors::wind, 0f, 90f, listOf(0f to "0", 20f to "20", 40f to "40", 60f to "60", 85f to "كم/س")),
                note = "اتجاه الرياح وسرعتها على ارتفاع 10 أمتار. الخطوط تتحرك مع الرياح."),
            Mode("الغيوم", 2, cloudStyle, Legend(MapColors::cloud, 0f, 100f, listOf(10f to "صافٍ", 50f to "50%", 95f to "غائم")),
                note = "نسبة الغيوم المتوقعة."),
            Mode("جودة الهواء", 2, GridStyle("aqi", MapColors::aqi, { it.roundToInt().toString() }),
                Legend(MapColors::aqi, 0f, 300f, listOf(25f to "جيدة", 100f to "متوسطة", 175f to "غير صحية", 280f to "خطرة")),
                note = "مؤشر جودة الهواء الأمريكي من Open-Meteo."),
            Mode("الغبار", 2, GridStyle("dust", MapColors::dust),
                Legend(MapColors::dust, 20f, 1500f, listOf(50f to "خفيف", 250f to "متوسط", 1200f to "كثيف")),
                note = "الغبار قرب الأرض، ميكروغرام لكل متر مكعب."),
            Mode("نقطة الندى", 2, GridStyle("dew", MapColors::temp, deg), tempLegend, note = "نقطة الندى: كلما ارتفعت زادت الرطوبة."),
            Mode("الأشعة فوق البنفسجية", 2, GridStyle("uv", MapColors::uv, { if (it < 0.5f) "" else it.roundToInt().toString() }),
                Legend(MapColors::uv, 0f, 12f, listOf(1.5f to "منخفض", 4.5f to "متوسط", 7f to "عالٍ", 10f to "عالٍ جداً")),
                note = "مؤشر الأشعة فوق البنفسجية."),
            Mode("الضغط", 2, GridStyle("pres", MapColors::pressure, { it.roundToInt().toString() }),
                Legend(MapColors::pressure, 985f, 1040f, listOf(990f to "منخفض", 1013f to "1013", 1035f to "مرتفع")),
                note = "الضغط الجوي عند سطح البحر، هيكتوباسكال."),
        )
    }

    private fun cartoLayer(id: String, style: String, key: String) = TileLayer(id, 18, 30L * 86400_000) { z, x, y ->
        "https://${"abcd"[(x + y) % 4]}.basemaps.cartocdn.com/$style/$z/$x/$y@2x.png?key=$key"
    }

    /** OpenStreetMap's own tiles, recoloured in the app. */
    private fun osmLayer(light: Boolean) = TileLayer("osm", 19, 14L * 86400_000, if (light) lightMapFilter() else darkMapFilter()) { z, x, y ->
        "https://tile.openstreetmap.org/$z/$x/$y.png"
    }

    private fun applyTheme() {
        val light = prefs.mapLight
        MapColors.light = light
        val key = prefs.cartoKey.trim()
        if (key.isNotEmpty()) {
            map.base = cartoLayer(if (light) "cpb" else "cb", if (light) "light_nolabels" else "dark_nolabels", key)
            map.labels = cartoLayer(if (light) "cpl" else "cl", if (light) "light_only_labels" else "dark_only_labels", key)
        } else {
            map.base = osmLayer(light)
            map.labels = null
        }
        if (satLight != null && satLight != light) { sat = emptyList(); satAt = 0 }
        map.invalidate()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        window.statusBarColor = 0xFF0E1422.toInt()
        window.navigationBarColor = 0xFF0E1422.toInt()
        val root = FrameLayout(this)
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        map = MapView(this)
        applyTheme()
        val place = prefs.place()
        map.lat = place.lat; map.lon = place.lon; map.zoom = 7.0
        map.marker = place
        map.onMoved = { ui.removeCallbacks(settle); ui.postDelayed(settle, 700) }
        map.onTap = { lo, la -> showPoint(lo, la) }
        root.addView(map, FrameLayout.LayoutParams(-1, -1))

        // Top: back, then the layers in a row that scrolls sideways.
        val topBox = LinearLayout(this)
        topBox.orientation = LinearLayout.VERTICAL
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt(), dp(4f).toInt())
        val back = pill("رجوع")
        back.setOnClickListener { finish() }
        top.addView(back)
        val scroll = HorizontalScrollView(this)
        scroll.isHorizontalScrollBarEnabled = false
        val seg = LinearLayout(this)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.background = round(0xDD1B2538.toInt(), dp(20f))
        modes.forEachIndexed { i, m ->
            val t = TextView(this)
            t.text = m.name; t.textSize = 14f; t.setTextColor(Palette.TEXT)
            t.setPadding(dp(12f).toInt(), dp(8f).toInt(), dp(12f).toInt(), dp(8f).toInt())
            t.setOnClickListener { setMode(i) }
            tabs.add(t); seg.addView(t)
        }
        scroll.addView(seg)
        val scLp = LinearLayout.LayoutParams(0, -2, 1f)
        scLp.marginStart = dp(8f).toInt()
        top.addView(scroll, scLp)
        topBox.addView(top)
        info = TextView(this)
        info.setTextColor(Palette.TEXT); info.textSize = 14f
        info.background = round(0xEE111A2B.toInt(), dp(14f))
        info.setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(14f).toInt(), dp(10f).toInt())
        info.visibility = View.GONE
        info.setOnClickListener { info.visibility = View.GONE; map.pin = null; map.invalidate() }
        val infoLp = LinearLayout.LayoutParams(-1, -2)
        infoLp.setMargins(dp(10f).toInt(), dp(4f).toInt(), dp(10f).toInt(), 0)
        topBox.addView(info, infoLp)
        root.addView(topBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Side: zoom, my place, light or dark map.
        val side = LinearLayout(this)
        side.orientation = LinearLayout.VERTICAL
        for ((label, act) in listOf<Pair<String, () -> Unit>>(
            "+" to { map.zoomAt(map.zoom + 1, map.width / 2f, map.height / 2f); settle.run() },
            "−" to { map.zoomAt(map.zoom - 1, map.width / 2f, map.height / 2f); settle.run() },
            "◎" to { map.lat = place.lat; map.lon = place.lon; map.zoom = 7.0; map.invalidate(); settle.run() },
            "◐" to { prefs.mapLight = !prefs.mapLight; applyTheme(); if (modes[mode].kind == 1) loadSat() },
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

        // Bottom: play, time, now, slider, colour key.
        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.background = round(0xEE111A2B.toInt(), dp(18f))
        bottom.setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(14f).toInt(), dp(10f).toInt())
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        play = pill("❚❚")
        play.setOnClickListener { setPlaying(!playing) }
        row.addView(play)
        timeText = TextView(this)
        timeText.setTextColor(Palette.TEXT); timeText.textSize = 16f
        timeText.gravity = Gravity.CENTER
        row.addView(timeText, LinearLayout.LayoutParams(0, -2, 1f))
        val nowBt = pill("الآن")
        nowBt.setTextColor(0xFF7FB2FF.toInt())
        nowBt.setOnClickListener { setPlaying(false); goNow() }
        row.addView(nowBt)
        bottom.addView(row)
        seek = SeekBar(this)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) {
                if (user) { pos = v / STEPS.toFloat(); show() }
            }
            override fun onStartTrackingTouch(s: SeekBar) = setPlaying(false)
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        bottom.addView(seek, LinearLayout.LayoutParams(-1, dp(36f).toInt()))
        ticks = TicksView(this, seek)
        bottom.addView(ticks, LinearLayout.LayoutParams(-1, dp(20f).toInt()))
        legend = LegendView(this)
        bottom.addView(legend, LinearLayout.LayoutParams(-1, dp(34f).toInt()))
        note = TextView(this)
        note.setTextColor(Palette.DIM); note.textSize = 11f
        bottom.addView(note)
        val botLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        botLp.setMargins(dp(10f).toInt(), 0, dp(10f).toInt(), dp(12f).toInt())
        root.addView(bottom, botLp)

        setContentView(root)
        setMode(prefs.mapLayer.coerceIn(0, modes.size - 1))
    }

    private fun pill(s: String): Button {
        val bt = Button(this)
        bt.text = s; bt.isAllCaps = false; bt.setTextColor(Palette.TEXT); bt.textSize = 14f
        bt.background = round(0xDD1B2538.toInt(), dp(20f))
        bt.minWidth = 0; bt.minHeight = 0; bt.minimumWidth = 0; bt.minimumHeight = 0
        bt.setPadding(dp(14f).toInt(), dp(8f).toInt(), dp(14f).toInt(), dp(8f).toInt())
        return bt
    }

    private fun round(color: Int, r: Float) = GradientDrawable().apply { setColor(color); cornerRadius = r }

    private fun setPlaying(p: Boolean) {
        playing = p
        play.text = if (p) "❚❚" else "▶"
        ui.removeCallbacks(ticker)
        if (p) ui.post(ticker)
    }

    private fun setMode(m: Int) {
        mode = m
        prefs.mapLayer = m
        tabs.forEachIndexed { i, t -> t.background = if (i == m) round(0xFF2F7CF6.toInt(), dp(20f)) else null }
        val md = modes[m]
        legend.legend = md.legend
        legend.invalidate()
        map.style = md.style
        map.overlay = null; map.overlayB = null
        note.text = md.note
        if (md.kind == 2) note.append(" توقعات Open-Meteo.")
        note.append(if (prefs.cartoKey.isBlank()) "\n© OpenStreetMap contributors" else "\n© OpenStreetMap contributors, © CARTO")
        pos = 0f
        when (md.kind) {
            0 -> loadRadar()
            1 -> loadSat()
            else -> ensureGrid(force = false)
        }
        setPlaying(true)
        map.invalidate()
    }

    private fun frames(): List<Frame> = when (modes[mode].kind) { 0 -> radar; 1 -> sat; else -> emptyList() }

    private fun loadRadar() {
        if (radar.isNotEmpty() && System.currentTimeMillis() - radarAt < 5 * 60_000) { afterFrames(); return }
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
                    radar = list; radarAt = System.currentTimeMillis()
                    if (modes[mode].kind == 0) afterFrames()
                }
            } catch (e: Exception) {
                ui.post { if (modes[mode].kind == 0) timeText.text = "تعذّر تحميل الرادار. تحقق من الإنترنت." }
            }
        }.start()
    }

    /** Meteosat infrared pictures from EUMETSAT's public map service, the last three hours. */
    private fun loadSat() {
        val light = prefs.mapLight
        if (sat.isNotEmpty() && satLight == light && System.currentTimeMillis() - satAt < 10 * 60_000) { afterFrames(); return }
        timeText.text = "جارٍ تحميل صور القمر الصناعي…"
        Thread {
            var list: List<Frame>? = null
            // The Indian Ocean satellite sits closer to Jordan; the 0° one is the fallback.
            for (ws in listOf("msg_iodc", "msg_fes")) {
                try {
                    val caps = Net.text("https://view.eumetsat.int/geoserver/$ws/ir108/ows?service=WMS&version=1.3.0&request=GetCapabilities", 30000)
                    val times = Sat.times(caps).takeLast(13)
                    if (times.isEmpty()) continue
                    val filter = cloudFilter(light)
                    list = times.map { (t, iso) ->
                        Frame(t, TileLayer("sat$ws$iso", 8, 3L * 86400_000, filter) { z, x, y ->
                            "https://view.eumetsat.int/geoserver/$ws/ir108/ows?service=WMS&version=1.3.0&request=GetMap" +
                                "&layers=$ws:ir108&styles=&format=image/jpeg&crs=EPSG:3857&width=256&height=256" +
                                "&bbox=" + Sat.bbox(z, x, y) + "&time=" + iso
                        })
                    }
                    break
                } catch (e: Exception) {
                    // Try the other satellite.
                }
            }
            ui.post {
                if (list != null) { sat = list; satAt = System.currentTimeMillis(); satLight = light }
                if (modes[mode].kind == 1) {
                    if (list == null) timeText.text = "تعذّر تحميل صور القمر الصناعي." else afterFrames()
                }
            }
        }.start()
    }

    private fun afterFrames() {
        val f = frames()
        if (f.isEmpty()) return
        seek.max = (f.size - 1) * STEPS
        ticks.set(f.map { it.time }.toLongArray(), false)
        f.forEach { map.prefetch(it.layer) }
        pos = 0f
        show()
    }

    private val settle = Runnable {
        if (modes[mode].kind == 2) ensureGrid(force = false) else frames().forEach { map.prefetch(it.layer) }
    }

    private fun visible(): DoubleArray {
        val lon0 = map.lonAt(0f); val lon1 = map.lonAt(map.width.toFloat())
        val lat1 = map.latAt(0f); val lat0 = map.latAt(map.height.toFloat())
        return doubleArrayOf(lon0, lat0, lon1, lat1)
    }

    private fun ensureGrid(force: Boolean, then: (() -> Unit)? = null) {
        if (map.width == 0) { ui.postDelayed({ ensureGrid(force, then) }, 200); return }
        val v = visible()
        val g = map.grid
        val span = v[2] - v[0]
        val fresh = g != null && System.currentTimeMillis() - g.fetched < 90 * 60_000
        val gSpan = g?.let { it.lons.last() - it.lons.first() } ?: 0.0
        val fits = g != null && g.covers(v[0], v[1], v[2], v[3]) && gSpan < span * 3.5
        if (!force && fresh && fits) { if (needsAir()) loadAir(g!!); afterGrid(); then?.invoke(); return }
        if (gridBusy || System.currentTimeMillis() - lastGridTry < 4000) return
        if (span > 300) { if (modes[mode].kind == 2) timeText.text = "قرّب الخريطة قليلاً لعرض التوقعات"; return }
        gridBusy = true
        lastGridTry = System.currentTimeMillis()
        if (modes[mode].kind == 2) timeText.text = "جارٍ تحميل التوقعات…"
        // A margin around the view, so a little dragging needs no new download.
        val mx = span * 0.25; val my = (v[3] - v[1]) * 0.25
        val lon0 = v[0] - mx; val lon1 = v[2] + mx
        val lat0 = max(-80.0, v[1] - my); val lat1 = min(80.0, v[3] + my)
        val aspect = abs(Merc.y(lat0) - Merc.y(lat1)) / abs(Merc.x(lon1) - Merc.x(lon0))
        val nx = 18
        val ny = (nx * aspect).toInt().coerceIn(8, 28)
        Thread {
            val result = try { Grid.fetch(lon0, lat0, lon1, lat1, nx, ny) } catch (e: Exception) { null }
            ui.post {
                gridBusy = false
                if (result != null) { map.grid = result; pos = 0f; if (needsAir()) loadAir(result) }
                if (modes[mode].kind == 2) {
                    if (result == null) timeText.text = "تعذّر تحميل التوقعات. تحقق من الإنترنت." else afterGrid()
                }
                if (result != null) then?.invoke()
            }
        }.start()
    }

    private fun needsAir() = modes[mode].style?.key.let { it == "aqi" || it == "dust" }

    private fun loadAir(g: Grid) {
        if (g.hasAir || g.airBusy) return
        Thread {
            if (g.addAir()) ui.post {
                if (map.grid === g) { map.invalidate(); map.pin?.let { if (info.visibility == View.VISIBLE) updatePoint(it[0], it[1]) } }
            }
        }.start()
    }

    private fun afterGrid() {
        val g = map.grid ?: return
        seek.max = (g.times.size - 1) * STEPS
        ticks.set(g.times, true)
        if (pos == 0f) pos = nowPos(g)
        note.text = modes[mode].note + (if (g.model.isNotEmpty()) " النموذج: ECMWF بدقة 9 كم." else "") + " البيانات عبر Open-Meteo."
        note.append(if (prefs.cartoKey.isBlank()) "\n© OpenStreetMap contributors" else "\n© OpenStreetMap contributors, © CARTO")
        show()
        map.invalidate()
    }

    private fun nowPos(g: Grid): Float {
        val now = System.currentTimeMillis() / 1000
        val i = g.times.indexOfLast { it <= now }.coerceAtLeast(0)
        val frac = if (i + 1 < g.times.size) (now - g.times[i]).toFloat() / (g.times[i + 1] - g.times[i]) else 0f
        return i + frac.coerceIn(0f, 1f)
    }

    private fun goNow() {
        if (modes[mode].kind == 2) map.grid?.let { pos = nowPos(it) } else pos = max(0, frames().size - 1).toFloat()
        show()
    }

    private val clock = SimpleDateFormat("EEEE h:mm a", Locale.forLanguageTag("ar-u-nu-latn"))

    private fun show() {
        val md = modes[mode]
        if (md.kind == 2) {
            val g = map.grid ?: return
            pos = pos.coerceIn(0f, (g.times.size - 1).toFloat())
            map.gridPos = pos
            val i = floor(pos).toInt().coerceIn(0, g.times.size - 1)
            val t = g.times[i] + ((pos - i) * 3600).toLong()
            // Shown to the nearest 10 minutes while it plays.
            clock.timeZone = TimeZone.getDefault()
            timeText.text = clock.format(java.util.Date((t / 600) * 600 * 1000))
        } else {
            val f = frames()
            if (f.isEmpty()) return
            pos = pos.coerceIn(0f, (f.size - 1).toFloat())
            val i = floor(pos).toInt().coerceIn(0, f.size - 1)
            val j = min(i + 1, f.size - 1)
            map.overlay = f[i].layer
            map.overlayB = if (j != i) f[j].layer else null
            map.blend = pos - i
            map.overlayAlpha = if (md.kind == 1) 255 else 215
            val t = f[i].time + ((f[j].time - f[i].time) * (pos - i)).toLong()
            clock.timeZone = TimeZone.getDefault()
            timeText.text = clock.format(java.util.Date(t * 1000)) + "  ·  " + Fmt.ago(System.currentTimeMillis() / 1000 - t)
        }
        seek.progress = (pos * STEPS).roundToInt()
        if (info.visibility == View.VISIBLE) map.pin?.let { updatePoint(it[0], it[1]) }
        map.invalidate()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!playing) return
            val md = modes[mode]
            val last = if (md.kind == 2) (map.grid?.times?.size ?: 0) - 1 else frames().size - 1
            if (last > 0) {
                if (hold > 0) {
                    hold--
                    if (hold == 0) { pos = if (md.kind == 2) map.grid?.let { nowPos(it) } ?: 0f else 0f; show() }
                } else {
                    // Pictures: one every 0.7 s. Forecast: one hour every 0.26 s, so the 6 days play in under a minute.
                    pos += if (md.kind == 2) 1f / 8f else 1f / 21f
                    if (pos >= last) { pos = last.toFloat(); hold = 45 }
                    show()
                }
            }
            ui.postDelayed(this, 33)
        }
    }

    /** What the forecast says at a point the user tapped, at the moment shown. */
    private fun showPoint(lon: Double, lat: Double) {
        info.visibility = View.VISIBLE
        val g = map.grid
        if (g != null) loadAir(g)
        if (g == null || g.at("temp", 0f, lon, lat).isNaN()) {
            info.text = "جارٍ تحميل التوقعات لهذه النقطة…"
            ensureGrid(force = false) { map.pin?.let { updatePoint(it[0], it[1]) } }
            return
        }
        updatePoint(lon, lat)
    }

    private fun updatePoint(lon: Double, lat: Double) {
        val g = map.grid ?: return
        val p = if (modes[mode].kind == 2) pos else nowPos(g)
        fun v(k: String) = g.at(k, p, lon, lat)
        val t = v("temp")
        if (t.isNaN()) { info.text = "هذه النقطة خارج منطقة التوقعات المحمّلة."; return }
        val i = floor(p).toInt().coerceIn(0, g.times.size - 1)
        clock.timeZone = TimeZone.getDefault()
        val sb = StringBuilder()
        sb.append("هذه النقطة، ").append(clock.format(java.util.Date((g.times[i] + ((p - i) * 3600).toLong()) * 1000))).append('\n')
        sb.append("الحرارة ${deg(t)}، والمحسوسة ${deg(v("feel"))}\n")
        val pr = v("precip")
        sb.append(when {
            pr <= -0.1f -> "ثلج ${Fmt.num((-pr).toDouble())} مم/س"
            pr >= 0.1f -> "مطر ${String.format(Locale.US, "%.1f", pr)} مم/س"
            else -> "بلا مطر"
        })
        val u = v("u"); val vv = v("v")
        val dir = (Math.toDegrees(atan2(-u.toDouble(), -vv.toDouble())) + 360) % 360
        sb.append("، رياح ${Fmt.windDir(dir)} ${sqrt(u * u + vv * vv).roundToInt()} كم/س\n")
        sb.append("الغيوم ${v("cloud").roundToInt()}%، الندى ${deg(v("dew"))}، الضغط ${v("pres").roundToInt()}")
        val aqi = v("aqi")
        if (!aqi.isNaN()) sb.append("، جودة الهواء ${aqi.roundToInt()}")
        sb.append("\nاضغط هنا للإغلاق")
        info.text = sb
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(ticker)
    }

    override fun onResume() {
        super.onResume()
        if (playing) { ui.removeCallbacks(ticker); ui.post(ticker) }
    }

    /** Colour key under the slider; low values on the right, as the page reads right to left. */
    class LegendView(ctx: Context) : View(ctx) {
        var legend: Legend? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            val lg = legend ?: return
            val w = width.toFloat()
            val barTop = dp(4f); val barBot = dp(14f)
            val n = 60
            val cw = w / n
            for (i in 0 until n) {
                val v = lg.from + (lg.to - lg.from) * (i + 0.5f) / n
                val col = lg.color(v)
                p.color = if (col == 0) 0x22FFFFFF else (col or (0xFF shl 24))
                c.drawRect(w - (i + 1) * cw, barTop, w - i * cw + 0.5f, barBot, p)
            }
            p.textSize = dp(11f); p.color = Palette.DIM; p.textAlign = Paint.Align.CENTER
            for ((v, s) in lg.ticks) {
                val x = (w - w * (v - lg.from) / (lg.to - lg.from)).coerceIn(dp(24f), w - dp(24f))
                c.drawText(s, x, height - dp(2f), p)
            }
        }
    }

    /** Day marks under the time slider, with the present moment in orange. */
    class TicksView(ctx: Context, private val bar: SeekBar) : View(ctx) {
        private var times = LongArray(0)
        private var days = true
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val zone = java.util.TimeZone.getDefault()

        fun set(t: LongArray, byDay: Boolean) { times = t; days = byDay; invalidate() }

        override fun onDraw(c: Canvas) {
            if (times.size < 2) return
            val t0 = times.first(); val t1 = times.last()
            val l = bar.paddingLeft.toFloat(); val r = width - bar.paddingRight.toFloat()
            val rtl = bar.layoutDirection == View.LAYOUT_DIRECTION_RTL
            fun px(t: Long): Float { val f = (t - t0).toFloat() / (t1 - t0); return if (rtl) r - (r - l) * f else l + (r - l) * f }
            p.color = Palette.DIM; p.strokeWidth = dp(1f); p.textSize = dp(11f); p.textAlign = Paint.Align.CENTER
            if (days) {
                val cal = java.util.Calendar.getInstance(zone)
                val fmt = java.text.SimpleDateFormat("EEE", java.util.Locale("ar"))
                var t = t0
                while (t <= t1) {
                    cal.timeInMillis = t * 1000
                    if (cal.get(java.util.Calendar.HOUR_OF_DAY) == 0) {
                        c.drawLine(px(t), 0f, px(t), dp(5f), p)
                        if (t + 43200 <= t1) c.drawText(fmt.format(java.util.Date((t + 43200) * 1000)), px(t + 43200), dp(16f), p)
                    }
                    t += 3600
                }
            } else {
                for (t in times) if (t % 1800 == 0L) c.drawLine(px(t), 0f, px(t), dp(5f), p)
            }
            val now = System.currentTimeMillis() / 1000
            if (now in t0..(t1 + 600)) {
                p.color = 0xFFFF9F43.toInt(); p.strokeWidth = dp(2f)
                val x = px(min(now, t1)); c.drawLine(x, 0f, x, dp(9f), p)
            }
        }
    }

    companion object {
        /** Slider steps per hour or per picture. */
        const val STEPS = 20
    }
}

/** Reading EUMETSAT's map service: which times it has, and the box of a map tile. */
object Sat {
    private const val HALF = 20037508.342789244

    fun bbox(z: Int, x: Int, y: Int): String {
        val size = 2 * HALF / (1 shl z)
        val minX = -HALF + x * size; val maxY = HALF - y * size
        return String.format(Locale.US, "%.2f,%.2f,%.2f,%.2f", minX, maxY - size, minX + size, maxY)
    }

    /** The times listed for the layer: either a comma list or a start/end/step range. */
    fun times(caps: String): List<Pair<Long, String>> {
        val m = Regex("<Dimension[^>]*name=\"time\"[^>]*>([^<]*)</Dimension>").find(caps) ?: return emptyList()
        val body = m.groupValues[1].trim()
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun parse(s: String): Long? {
            val t = s.trim()
            for (pat in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm'Z'")) {
                try {
                    val f = SimpleDateFormat(pat, Locale.US); f.timeZone = TimeZone.getTimeZone("UTC")
                    return f.parse(t)!!.time / 1000
                } catch (e: Exception) { }
            }
            return null
        }
        val out = ArrayList<Pair<Long, String>>()
        for (part in body.split(',')) {
            val bits = part.trim().split('/')
            if (bits.size == 3) {
                val a = parse(bits[0]) ?: continue
                val b = parse(bits[1]) ?: continue
                val step = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?").find(bits[2])?.let {
                    (it.groupValues[1].toLongOrNull() ?: 0) * 3600 + (it.groupValues[2].toLongOrNull() ?: 0) * 60
                } ?: 900
                if (step <= 0) continue
                // Only the end of a long range is needed.
                var t = max(a, b - 4 * 3600)
                t = a + ((t - a + step - 1) / step) * step
                while (t <= b) { out.add(t to iso.format(java.util.Date(t * 1000))); t += step }
            } else {
                val t = parse(bits[0]) ?: continue
                out.add(t to iso.format(java.util.Date(t * 1000)))
            }
        }
        return out.sortedBy { it.first }.distinctBy { it.first }
    }
}

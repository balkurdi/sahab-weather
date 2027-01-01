package app.sahab

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.content.Intent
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
class MapPanel(private val act: Activity, val inline: Boolean) : FrameLayout(act) {
    /** In the small map on the home screen, a tap opens the full map. */
    var onOpen: () -> Unit = {}
    private lateinit var map: MapView
    private val prefs = Prefs(act)
    private lateinit var timeText: TextView
    private lateinit var seek: SeekBar
    private lateinit var speedBt: Button
    private fun speedText() = prefs.speed.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() } + "×"
    private lateinit var ticks: TicksView
    private lateinit var play: Button
    private lateinit var legend: LegendView
    private lateinit var note: TextView
    private lateinit var info: TextView
    private lateinit var back: Button
    private lateinit var side: LinearLayout
    private lateinit var topBox: LinearLayout
    private lateinit var bottom: LinearLayout
    private val tabs = ArrayList<TextView>()
    private val ui = Handler(Looper.getMainLooper())
    private var mode = 0
    private var playing = true

    /** A picture loop, such as radar or satellite: one tile layer per moment. */
    class Frame(val time: Long, val layer: TileLayer)
    private var pos = 0f
    private var hold = 0
    private var gridBusy = false
    private var lastGridTry = 0L
    private lateinit var resBt: Button
    private fun resText() = if (prefs.res == "0p1") L.t("9 كم", "9 km") else L.t("25 كم", "25 km")
    private var regionBusy = false

    private class Mode(
        val name: String,
        val kind: Int, // 0 radar, 1 satellite, 2 forecast
        val style: GridStyle? = null,
        val legend: Legend,
        val note: String,
    )

    class Legend(val color: (Float) -> Int, val from: Float, val to: Float, val ticks: List<Pair<Float, String>>)

    private val deg: (Float) -> String = { Fmt.temp(it.toDouble()) }
    private val tempLegend = Legend(MapColors::temp, -10f, 45f, listOf(-10f, 0f, 10f, 20f, 30f, 40f).map { it to Fmt.temp(it.toDouble()) })
    private val cloudStyle get() = GridStyle("cloud", MapColors::cloud)

    private val modes: List<Mode> by lazy {
        listOf(
            Mode(L.t("الرادار", "Radar"), 0, legend = Legend({ MapColors.rain(it) }, 0.1f, 35f, listOf(0.3f to L.t("خفيف", "light"), 8f to L.t("غزير", "heavy"))),
                note = L.t("رادار المطر لآخر ساعتين من RainViewer. التغطية فوق الأردن والمنطقة محدودة.", "Rain radar for the last two hours, from RainViewer. Coverage over Jordan and the region is limited.")),
            Mode(L.t("صور الغيوم", "Satellite"), 1, legend = Legend({ if (MapColors.light) 0xFF465469.toInt() else 0xFFF0F4FA.toInt() }, 0f, 1f, listOf(0.5f to L.t("غيوم حقيقية من القمر الصناعي", "real clouds from the satellite"))),
                note = L.t("صور Meteosat بالأشعة تحت الحمراء لآخر 3 ساعات.", "Meteosat infrared pictures for the last 3 hours.") + " Contains EUMETSAT Meteosat data ${java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)}."),
            Mode(L.t("المطر", "Rain"), 2, GridStyle("precip", MapColors::precip, under = GridStyle("cloud", MapColors::cloudUnder)),
                Legend(MapColors::rain, 0.1f, 34f, listOf(0.6f to L.t("خفيف", "light"), 4f to L.t("معتدل", "moderate"), 16f to L.t("غزير", "heavy"), 31f to L.t("شديد", "extreme"))),
                note = L.t("المطر والثلج المتوقعان مع الغيوم، من أمس حتى 6 أيام قادمة. الثلج بلون فاتح.", "Forecast rain and snow with clouds, from yesterday to 6 days ahead. Snow is pale.")),
            Mode(L.t("الحرارة", "Temperature"), 2, GridStyle("temp", MapColors::temp, deg), tempLegend, note = L.t("درجة الحرارة المتوقعة على ارتفاع مترين.", "Forecast temperature 2 m above the ground.")),
            Mode(L.t("المحسوسة", "Feels like"), 2, GridStyle("feel", MapColors::temp, deg), tempLegend, note = L.t("الحرارة كما يشعر بها الجسم مع الرياح والرطوبة.", "The temperature as the body feels it, with wind and humidity.")),
            Mode(L.t("الرياح", "Wind"), 2, GridStyle("wind", MapColors::wind, particles = true),
                Legend(MapColors::wind, 0f, 90f, listOf(0f to "0", 20f to "20", 40f to "40", 60f to "60", 85f to L.t("كم/س", "km/h"))),
                note = L.t("اتجاه الرياح وسرعتها على ارتفاع 10 أمتار. الخطوط تتحرك مع الرياح.", "Wind direction and speed 10 m above the ground. The lines move with the wind.")),
            Mode(L.t("الغيوم", "Clouds"), 2, cloudStyle, Legend(MapColors::cloud, 0f, 100f, listOf(10f to L.t("صافٍ", "clear"), 50f to "50%", 95f to L.t("غائم", "cloudy"))),
                note = L.t("نسبة الغيوم المتوقعة.", "Forecast cloud cover.")),
            Mode(L.t("جودة الهواء", "Air quality"), 2, GridStyle("aqi", MapColors::aqi, { it.roundToInt().toString() }),
                Legend(MapColors::aqi, 0f, 300f, listOf(25f to L.t("جيدة", "good"), 100f to L.t("متوسطة", "fair"), 175f to L.t("غير صحية", "unhealthy"), 280f to L.t("خطرة", "hazardous"))),
                note = L.t("مؤشر جودة الهواء الأمريكي من Open-Meteo.", "US air quality index, from Open-Meteo.")),
            Mode(L.t("الغبار", "Dust"), 2, GridStyle("dust", MapColors::dust),
                Legend(MapColors::dust, 20f, 1500f, listOf(50f to L.t("خفيف", "light"), 250f to L.t("متوسط", "medium"), 1200f to L.t("كثيف", "dense"))),
                note = L.t("الغبار قرب الأرض، ميكروغرام لكل متر مكعب.", "Dust near the ground, micrograms per cubic metre.")),
            Mode(L.t("نقطة الندى", "Dew point"), 2, GridStyle("dew", MapColors::temp, deg), tempLegend, note = L.t("نقطة الندى: كلما ارتفعت زادت الرطوبة.", "Dew point: the higher it is, the more humid the air.")),
            Mode(L.t("الأشعة فوق البنفسجية", "UV"), 2, GridStyle("uv", MapColors::uv, { if (it < 0.5f) "" else it.roundToInt().toString() }),
                Legend(MapColors::uv, 0f, 12f, listOf(1.5f to L.t("منخفض", "low"), 4.5f to L.t("متوسط", "medium"), 7f to L.t("عالٍ", "high"), 10f to L.t("عالٍ جداً", "very high"))),
                note = L.t("مؤشر الأشعة فوق البنفسجية.", "Ultraviolet (UV) index.")),
            Mode(L.t("الضغط", "Pressure"), 2, GridStyle("pres", MapColors::pressure, { it.roundToInt().toString() }),
                Legend(MapColors::pressure, 985f, 1040f, listOf(990f to L.t("منخفض", "low"), 1013f to "1013", 1035f to L.t("مرتفع", "high"))),
                note = L.t("الضغط الجوي عند سطح البحر، هيكتوباسكال.", "Air pressure at sea level, in hectopascals (hPa).")),
        )
    }

    private fun cartoLayer(id: String, style: String, key: String) = TileLayer(id, 18, 30L * 86400_000) { z, x, y ->
        "https://${"abcd"[(x + y) % 4]}.basemaps.cartocdn.com/$style/$z/$x/$y@2x.png?key=$key"
    }

    /** OpenStreetMap's own tiles, recoloured in the app. */
    private fun osmLayer(light: Boolean) = TileLayer("osm", 19, 14L * 86400_000, if (light) lightMapFilter() else darkMapFilter()) { z, x, y ->
        "https://tile.openstreetmap.org/$z/$x/$y.png"
    }

    /** Called from Settings after the light or dark map is chosen. */
    fun themeChanged() { applyTheme(); if (modes[mode].kind == 1) loadSat() }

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

    /**
     * The small map on the home screen: the layers on top, the map, then play and the time slider.
     * The map itself does not pan there, so the page still scrolls; a tap opens the full map.
     */
    private fun arrangeInline() {
        removeAllViews()
        back.visibility = View.GONE
        info.visibility = View.GONE
        note.visibility = View.GONE
        val col = LinearLayout(context)
        col.orientation = LinearLayout.VERTICAL
        topBox.background = null
        col.addView(topBox, LinearLayout.LayoutParams(-1, -2))
        val frame = FrameLayout(context)
        frame.addView(map, LayoutParams(-1, -1))
        val open = pill("⤢")
        open.textSize = 18f
        open.setOnClickListener { onOpen() }
        val oLp = LayoutParams(dp(44f).toInt(), dp(44f).toInt(), Gravity.TOP or Gravity.END)
        oLp.setMargins(dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt())
        frame.addView(open, oLp)
        mapFrame = frame
        col.addView(frame, LinearLayout.LayoutParams(-1, dp(220f).toInt()))
        bottom.background = null
        bottom.setPadding(dp(4f).toInt(), dp(8f).toInt(), dp(4f).toInt(), 0)
        col.addView(bottom, LinearLayout.LayoutParams(-1, -2))
        addView(col, LayoutParams(-1, -2))
    }

    private var mapFrame: FrameLayout? = null

    /** Sets the small map's height; the home screen keeps it at the golden ratio of its width. */
    fun setMapHeight(px: Int) {
        val f = mapFrame ?: return
        val lp = f.layoutParams
        if (lp.height != px) { lp.height = px; f.layoutParams = lp }
    }

    /** Centres the map on a place and marks it. */
    fun showPlace(p: Place) {
        map.marker = p
        map.lat = p.lat; map.lon = p.lon
        map.invalidate()
        ui.removeCallbacks(settle); ui.postDelayed(settle, 300)
    }

    /** Marks a past weather check in orange and centres on it. */
    fun showCheck(lat: Double, lon: Double) {
        map.check = doubleArrayOf(lon, lat)
        map.lat = lat; map.lon = lon; map.zoom = max(map.zoom, 9.0)
        map.invalidate()
        ui.removeCallbacks(settle); ui.postDelayed(settle, 300)
    }

    private fun pill(s: String): Button {
        val bt = Button(context)
        bt.text = s; bt.isAllCaps = false; bt.setTextColor(Palette.ON_DARK); bt.textSize = 14f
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
        if (md.kind == 2) note.append(L.t(" توقعات Open-Meteo.", " Forecast by Open-Meteo."))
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
        timeText.text = L.t("جارٍ تحميل الرادار…", "Loading radar…")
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
                ui.post { if (modes[mode].kind == 0) timeText.text = L.t("تعذّر تحميل الرادار. تحقق من الإنترنت.", "Couldn't load the radar. Check the internet.") }
            }
        }.start()
    }

    /** Meteosat infrared pictures from EUMETSAT's public map service: the last 12 hours, one every half hour. */
    private fun loadSat() {
        val light = prefs.mapLight
        if (sat.isNotEmpty() && satLight == light && System.currentTimeMillis() - satAt < 10 * 60_000) { afterFrames(); return }
        timeText.text = L.t("جارٍ تحميل صور القمر الصناعي…", "Loading satellite pictures…")
        Thread {
            var list: List<Frame>? = null
            // The Indian Ocean satellite sits closer to Jordan; the 0° one is the fallback.
            for (ws in listOf("msg_iodc", "msg_fes")) {
                try {
                    val caps = Net.text("https://view.eumetsat.int/geoserver/$ws/ir108/ows?service=WMS&version=1.3.0&request=GetCapabilities", 30000)
                    val times = Sat.times(caps).takeLast(49).let { l -> l.filterIndexed { i, _ -> (l.size - 1 - i) % 2 == 0 } }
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
                    if (list == null) timeText.text = L.t("تعذّر تحميل صور القمر الصناعي.", "Couldn't load the satellite pictures.") else afterFrames()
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

    /** The wide map serves these layers wherever the middle of the view is between Egypt, Iraq, Turkey and Saudi Arabia. */
    private fun regionView(): Boolean {
        val st = modes[mode].style ?: return false
        if (modes[mode].kind != 2 || st.key !in Grid.REGION_KEYS) return false
        val v = visible()
        return Grid.inRegion(map.lon, map.lat) && v[2] - v[0] < 70
    }

    fun setRes(r: String) {
        if (r == prefs.res) return
        prefs.res = r
        resBt.text = resText()
        if (map.grid?.region?.isNotEmpty() == true) map.grid = null
        regionShared = null
        ensureGrid(force = true)
    }

    private fun ensureRegion(then: (() -> Unit)?) {
        val st = modes[mode].style ?: return
        val keys = listOfNotNull(st.key, st.under?.key) + (if (st.particles) listOf("u", "v") else emptyList())
        val have = regionShared?.takeIf { it.region == prefs.res && System.currentTimeMillis() - it.fetched < 20 * 60_000 }
        if (have != null && keys.all { have.has(it) }) { useRegion(have); then?.invoke(); return }
        if (regionBusy) return
        regionBusy = true
        if (modes[mode].kind == 2 && map.grid?.region != prefs.res) timeText.text = L.t("جارٍ تحميل الخريطة الواسعة…", "Loading the wide map…")
        val res = prefs.res
        Thread {
            val g = try {
                val old = regionShared
                val fresh = Grid.region(act, res)
                val use = if (old != null && old.region == res && old.built == fresh.built) old.also { it.fetched = System.currentTimeMillis() } else fresh
                keys.forEach { Grid.regionField(act, use, it) }
                use
            } catch (e: Throwable) { null }
            ui.post {
                regionBusy = false
                if (g == null || res != prefs.res) { if (g == null) fallbackGrid(then); return@post }
                regionShared = g
                useRegion(g); then?.invoke()
            }
        }.start()
    }

    private fun useRegion(g: Grid) {
        if (map.grid !== g) { map.grid = g; pos = 0f }
        resBt.visibility = View.VISIBLE
        if (modes[mode].kind == 2) afterGrid()
    }

    /** When the wide map can't be had, the forecast for the view itself, from Open-Meteo. */
    private fun fallbackGrid(then: (() -> Unit)?) { noRegion = true; ensureGrid(false, then); noRegion = false }
    private var noRegion = false

    private fun ensureGrid(force: Boolean, then: (() -> Unit)? = null) {
        if (map.width == 0) { ui.postDelayed({ ensureGrid(force, then) }, 200); return }
        if (!noRegion && regionView()) { ensureRegion(then); return }
        resBt.visibility = View.GONE
        if (map.grid?.region?.isNotEmpty() == true) { map.grid = shared; pos = 0f }
        val v = visible()
        if (map.grid == null) shared?.let { map.grid = it }
        val g = map.grid
        val span = v[2] - v[0]
        val fresh = g != null && System.currentTimeMillis() - g.fetched < 90 * 60_000
        val gSpan = g?.let { it.lons.last() - it.lons.first() } ?: 0.0
        val fits = g != null && g.covers(v[0], v[1], v[2], v[3]) && gSpan < span * 3.5
        if (!force && fresh && fits) { if (needsAir()) loadAir(g!!); afterGrid(); then?.invoke(); return }
        if (gridBusy || System.currentTimeMillis() - lastGridTry < 4000) return
        if (span > 300) { if (modes[mode].kind == 2) timeText.text = L.t("قرّب الخريطة قليلاً لعرض التوقعات", "Zoom in a little to see the forecast"); return }
        gridBusy = true
        lastGridTry = System.currentTimeMillis()
        if (modes[mode].kind == 2) timeText.text = L.t("جارٍ تحميل التوقعات…", "Loading the forecast…")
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
                if (result != null) { map.grid = result; shared = result; pos = 0f; if (needsAir()) loadAir(result) }
                if (modes[mode].kind == 2) {
                    if (result == null) timeText.text = L.t("تعذّر تحميل التوقعات. تحقق من الإنترنت.", "Couldn't load the forecast. Check the internet.") else afterGrid()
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
        note.text = modes[mode].note + if (g.region.isNotEmpty())
            L.t(" الخريطة الواسعة: بيانات ECMWF المفتوحة بدقة ${g.km} كم (CC BY 4.0)، تُحدَّث كل 3 ساعات.", " Wide map: ECMWF open data at ${g.km} km (CC BY 4.0), updated every 3 hours.")
        else (if (g.model.isNotEmpty()) L.t(" النموذج: ECMWF بدقة 9 كم.", " Model: ECMWF, 9 km.") else "") + L.t(" البيانات عبر Open-Meteo.", " Data by Open-Meteo.")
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

    private val clock = SimpleDateFormat("EEEE h:mm a", AR)

    private fun show() {
        val md = modes[mode]
        if (md.kind == 2) {
            val g = map.grid ?: return
            pos = pos.coerceIn(0f, (g.times.size - 1).toFloat())
            map.gridPos = pos
            val i = floor(pos).toInt().coerceIn(0, g.times.size - 1)
            val t = g.times[i] + ((pos - i) * g.step).toLong()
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
                    // At 1×, pictures: one every 0.7 s; forecast: one hour every 0.26 s. The speed button multiplies this.
                    // A three-hour frame of the wide map plays three times as long, so time moves at the same pace.
                    pos += (if (md.kind == 2) 1f / 8f * 3600f / (map.grid?.step ?: 3600L) else 1f / 21f) * prefs.speed
                    if (pos >= last) { pos = last.toFloat(); hold = 45 }
                    show()
                }
            }
            ui.postDelayed(this, 33)
        }
    }

    private lateinit var shareBt: FrameLayout
    private var recording = false

    /** Records the whole timeline (or the whole picture loop) and opens the share sheet. */
    private fun shareVideo() {
        if (recording || map.width == 0) return
        val md = modes[mode]
        val g = map.grid
        val f = frames()
        if (if (md.kind == 2) g == null else f.size < 2) {
            android.widget.Toast.makeText(act, L.t("انتظر حتى تظهر الخريطة.", "Wait for the map to load."), android.widget.Toast.LENGTH_SHORT).show(); return
        }
        val w = VideoRecorder.WIDTH
        val sc = w / map.width.toFloat()
        val h = (((map.height * sc) / 16f).roundToInt() * 16).coerceIn(480, 1600)
        val dir = java.io.File(act.cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(java.util.Date())
        val file = java.io.File(dir, "sahab-$stamp.mp4")
        val rec = try { VideoRecorder(file, w, h) } catch (e: Throwable) { videoFailed(); return }
        recording = true; shareBt.isEnabled = false; shareBt.alpha = 0.5f
        val wasPlaying = playing; val oldPos = pos
        setPlaying(false)
        // The whole timeline, past days and coming days, at the pace the map plays at its chosen speed.
        val a = 0f; val b: Float; var secs: Float
        if (md.kind == 2) {
            b = (g!!.times.size - 1).toFloat()
            secs = (g.times.last() - g.times.first()) / 3600f * 0.264f / prefs.speed
        } else { b = (f.size - 1).toFloat(); secs = b * 0.7f / prefs.speed }
        secs = secs.coerceIn(8f, 60f)
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val bc = Canvas(bmp)
        val n = (secs * VideoRecorder.FPS).roundToInt()
        val t0 = android.os.SystemClock.uptimeMillis()
        var k = 0
        fun done(ok: Boolean) {
            Thread {
                val ready = try { rec.finish(ok) } catch (e: Throwable) { false }
                ui.post {
                    recording = false; shareBt.isEnabled = true; shareBt.alpha = 1f
                    pos = oldPos; show(); if (wasPlaying) setPlaying(true)
                    if (ready) sendVideo(file, md.name) else videoFailed()
                }
            }.start()
        }
        val step = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow) { done(false); return }
                try {
                    pos = a + (b - a) * k / n; show()
                    bc.drawColor(if (prefs.mapLight) 0xFFD8DBDF.toInt() else 0xFF0E1422.toInt())
                    bc.save(); bc.scale(sc, sc); map.draw(bc); bc.restore()
                    videoBands(bc, w, h, md.name)
                    rec.frame(bmp)
                } catch (e: Throwable) { done(false); return }
                k++
                if (k > n) done(true) else ui.postAtTime(this, t0 + k * 1000L / VideoRecorder.FPS)
            }
        }
        ui.post(step)
    }

    /** The name, layer and time at the top of the video; the colour key and sources at the bottom. */
    private fun videoBands(c: Canvas, w: Int, h: Int, layer: String) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val fs = 26f; val pad = 22f
        p.color = 0xD1111A2B.toInt()
        c.drawRect(0f, 0f, w.toFloat(), fs * 2.6f, p)
        p.color = Palette.ON_DARK; p.textSize = fs
        p.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        val title = L.t("سُحُب", "Sohob") + " · " + layer
        val time = timeText.text.toString()
        val base = fs * 1.3f - (p.descent() + p.ascent()) / 2
        p.textAlign = if (L.en) Paint.Align.LEFT else Paint.Align.RIGHT
        c.drawText(title, if (L.en) pad else w - pad, base, p)
        p.typeface = android.graphics.Typeface.DEFAULT
        p.textAlign = if (L.en) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(time, if (L.en) w - pad else pad, base, p)
        val lgH = if (legend.legend != null && legend.width > 0) legend.height * ((w - 2 * pad) / legend.width) else 0f
        val bh = lgH + fs * 1.8f
        p.color = 0xD1111A2B.toInt()
        c.drawRect(0f, h - bh, w.toFloat(), h.toFloat(), p)
        if (lgH > 0) {
            c.save(); c.translate(pad, h - bh + fs * 0.3f); c.scale((w - 2 * pad) / legend.width, (w - 2 * pad) / legend.width); legend.draw(c); c.restore()
        }
        p.color = Palette.ON_DARK_DIM; p.textSize = fs * 0.62f; p.textAlign = Paint.Align.CENTER
        val src = note.text.toString().lineSequence().firstOrNull()?.take(90) ?: ""
        c.drawText(src.ifBlank { "© OpenStreetMap" }, w / 2f, h - fs * 0.55f, p)
    }

    private fun sendVideo(file: java.io.File, layer: String) {
        val uri = android.net.Uri.parse("content://${act.packageName}.share/${file.name}")
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, L.t("سُحُب", "Sohob") + " · " + layer)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri("", uri)
        val chooser = Intent.createChooser(send, L.t("مشاركة فيديو الخريطة", "Share map video")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { act.startActivity(chooser) } catch (e: Throwable) { videoFailed() }
    }

    private fun videoFailed() =
        android.widget.Toast.makeText(act, L.t("لم أستطع صنع الفيديو هذه المرة. جرّب مرة أخرى.", "Couldn't make the video this time. Try again."), android.widget.Toast.LENGTH_LONG).show()

    /** What the forecast says at a point the user tapped, at the moment shown. */
    private fun showPoint(lon: Double, lat: Double) {
        info.visibility = View.VISIBLE
        val g = map.grid
        if (g != null) loadAir(g)
        val pointKeys = listOf("temp", "feel", "precip", "u", "v", "cloud", "dew", "pres")
        if (g != null && g.region.isNotEmpty() && pointKeys.any { !g.has(it) }) {
            info.text = L.t("جارٍ تحميل التوقعات لهذه النقطة…", "Loading the forecast for this point…")
            Thread {
                val ok = try { pointKeys.forEach { Grid.regionField(act, g, it) }; true } catch (e: Throwable) { false }
                ui.post { if (ok && map.grid === g) map.pin?.let { updatePoint(it[0], it[1]) } }
            }.start()
            return
        }
        if (g == null || g.at("temp", 0f, lon, lat).isNaN()) {
            info.text = L.t("جارٍ تحميل التوقعات لهذه النقطة…", "Loading the forecast for this point…")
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
        if (t.isNaN()) { info.text = L.t("هذه النقطة خارج منطقة التوقعات المحمّلة.", "This point is outside the forecast area loaded."); return }
        val i = floor(p).toInt().coerceIn(0, g.times.size - 1)
        clock.timeZone = TimeZone.getDefault()
        val sb = StringBuilder()
        sb.append(L.t("هذه النقطة، ", "This point, ")).append(clock.format(java.util.Date((g.times[i] + ((p - i) * g.step).toLong()) * 1000))).append('\n')
        sb.append(L.t("الحرارة ${deg(t)}، والمحسوسة ${deg(v("feel"))}\n", "Temperature ${deg(t)}, feels like ${deg(v("feel"))}\n"))
        val pr = v("precip")
        sb.append(when {
            pr <= -0.1f -> L.t("ثلج ${Fmt.num((-pr).toDouble())} مم/س", "Snow ${Fmt.num((-pr).toDouble())} mm/h")
            pr >= 0.1f -> L.t("مطر ${String.format(Locale.US, "%.1f", pr)} مم/س", "Rain ${String.format(Locale.US, "%.1f", pr)} mm/h")
            else -> L.t("بلا مطر", "No rain")
        })
        val u = v("u"); val vv = v("v")
        val dir = (Math.toDegrees(atan2(-u.toDouble(), -vv.toDouble())) + 360) % 360
        val spd = sqrt(u * u + vv * vv).roundToInt()
        sb.append(L.t("، رياح ${Fmt.windDir(dir)} $spd كم/س\n", ", wind ${Fmt.windDir(dir)} $spd km/h\n"))
        sb.append(L.t("الغيوم ${v("cloud").roundToInt()}%، الندى ${deg(v("dew"))}، الضغط ${v("pres").roundToInt()}",
            "Clouds ${v("cloud").roundToInt()}%, dew point ${deg(v("dew"))}, pressure ${v("pres").roundToInt()}"))
        val aqi = v("aqi")
        if (!aqi.isNaN()) sb.append(L.t("، جودة الهواء ${aqi.roundToInt()}", ", air quality ${aqi.roundToInt()}"))
        sb.append(L.t("\nاضغط هنا للإغلاق", "\nTap here to close"))
        info.text = sb
    }

    fun pause() {
        ui.removeCallbacks(ticker)
    }

    fun resume() {
        if (playing) { ui.removeCallbacks(ticker); ui.post(ticker) }
    }

    /** Colour key under the slider; low values come first in reading order. */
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
                if (L.en) c.drawRect(i * cw, barTop, (i + 1) * cw + 0.5f, barBot, p)
                else c.drawRect(w - (i + 1) * cw, barTop, w - i * cw + 0.5f, barBot, p)
            }
            p.textSize = dp(11f); p.color = Palette.ON_DARK_DIM; p.textAlign = Paint.Align.CENTER
            for ((v, s) in lg.ticks) {
                val f = w * (v - lg.from) / (lg.to - lg.from)
                val x = (if (L.en) f else w - f).coerceIn(dp(24f), w - dp(24f))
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
            p.color = Palette.ON_DARK_DIM; p.strokeWidth = dp(1f); p.textSize = dp(11f); p.textAlign = Paint.Align.CENTER
            if (days) {
                val cal = java.util.Calendar.getInstance(zone)
                val fmt = java.text.SimpleDateFormat("EEE", AR)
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

    // Built last, so every field above is ready when the first layer starts playing.
    init {
        val root = this
        root.layoutDirection = L.dir
        map = MapView(context, if (inline) 16 else 48)
        applyTheme()
        val place = prefs.place()
        map.lat = place.lat; map.lon = place.lon; map.zoom = 7.0
        map.marker = place
        map.interactive = !inline
        map.onPlainTap = { onOpen() }
        map.onMoved = { ui.removeCallbacks(settle); ui.postDelayed(settle, 700) }
        map.onTap = { lo, la -> showPoint(lo, la) }
        root.addView(map, FrameLayout.LayoutParams(-1, -1))

        // Top: back, then the layers in a row that scrolls sideways.
        topBox = LinearLayout(context)
        topBox.orientation = LinearLayout.VERTICAL
        val top = LinearLayout(context)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(8f).toInt(), dp(8f).toInt(), dp(8f).toInt(), dp(4f).toInt())
        back = pill(L.t("رجوع", "Back"))
        back.setOnClickListener { act.finish() }
        top.addView(back)
        val scroll = HorizontalScrollView(context)
        scroll.isHorizontalScrollBarEnabled = false
        val seg = LinearLayout(context)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.background = round(0xDD1B2538.toInt(), dp(20f))
        modes.forEachIndexed { i, m ->
            val t = TextView(context)
            t.text = m.name; t.textSize = 14f; t.setTextColor(Palette.ON_DARK)
            t.setPadding(dp(12f).toInt(), dp(8f).toInt(), dp(12f).toInt(), dp(8f).toInt())
            t.setOnClickListener { setMode(i) }
            tabs.add(t); seg.addView(t)
        }
        scroll.addView(seg)
        val scLp = LinearLayout.LayoutParams(0, -2, 1f)
        scLp.marginStart = dp(8f).toInt()
        top.addView(scroll, scLp)
        topBox.addView(top)
        info = TextView(context)
        info.setTextColor(Palette.ON_DARK); info.textSize = 14f
        info.background = round(0xEE111A2B.toInt(), dp(14f))
        info.setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(14f).toInt(), dp(10f).toInt())
        info.visibility = View.GONE
        info.setOnClickListener { info.visibility = View.GONE; map.pin = null; map.invalidate() }
        val infoLp = LinearLayout.LayoutParams(-1, -2)
        infoLp.setMargins(dp(10f).toInt(), dp(4f).toInt(), dp(10f).toInt(), 0)
        topBox.addView(info, infoLp)
        root.addView(topBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Side: zoom, my place, light or dark map.
        side = LinearLayout(context)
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
        // Share a short video of the map as it plays.
        shareBt = FrameLayout(context)
        shareBt.background = round(0xDD1B2538.toInt(), dp(20f))
        shareBt.contentDescription = L.t("مشاركة فيديو الخريطة", "Share map video")
        shareBt.addView(Glyph(context, "share", Palette.ON_DARK), FrameLayout.LayoutParams(dp(22f).toInt(), dp(22f).toInt(), Gravity.CENTER))
        shareBt.setOnClickListener { shareVideo() }
        side.addView(shareBt, LinearLayout.LayoutParams(dp(48f).toInt(), dp(48f).toInt()).apply { topMargin = dp(8f).toInt() })
        val sideLp = FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL)
        sideLp.marginStart = dp(10f).toInt()
        root.addView(side, sideLp)

        // Bottom: play, time, now, slider, colour key.
        bottom = LinearLayout(context)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.background = round(0xEE111A2B.toInt(), dp(18f))
        bottom.setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(14f).toInt(), dp(10f).toInt())
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        play = pill("❚❚")
        play.setOnClickListener { setPlaying(!playing) }
        row.addView(play)
        speedBt = pill(speedText())
        speedBt.layoutDirection = View.LAYOUT_DIRECTION_LTR
        speedBt.setOnClickListener {
            prefs.speed = SPEEDS[(SPEEDS.indexOf(prefs.speed) + 1) % SPEEDS.size]
            speedBt.text = speedText()
            if (!playing) setPlaying(true)
        }
        val spLp = LinearLayout.LayoutParams(-2, -2)
        spLp.marginStart = dp(8f).toInt()
        row.addView(speedBt, spLp)
        // 9 km or 25 km for the wide map, shown while it is in use.
        resBt = pill(resText())
        resBt.visibility = View.GONE
        resBt.setOnClickListener { setRes(if (prefs.res == "0p1") "0p25" else "0p1") }
        row.addView(resBt, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8f).toInt() })
        timeText = TextView(context)
        timeText.setTextColor(Palette.ON_DARK); timeText.textSize = 16f
        timeText.gravity = Gravity.CENTER
        row.addView(timeText, LinearLayout.LayoutParams(0, -2, 1f))
        val nowBt = pill(L.t("الآن", "Now"))
        nowBt.setTextColor(0xFF7FB2FF.toInt())
        nowBt.setOnClickListener { setPlaying(false); goNow() }
        row.addView(nowBt)
        bottom.addView(row)
        seek = SeekBar(context)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) {
                if (user) {
                    val before = pos.toInt()
                    pos = v / STEPS.toFloat(); show()
                    // A light tick each time the slider passes a whole hour or picture.
                    if (pos.toInt() != before) s.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            override fun onStartTrackingTouch(s: SeekBar) = setPlaying(false)
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        bottom.addView(seek, LinearLayout.LayoutParams(-1, dp(36f).toInt()))
        ticks = TicksView(context, seek)
        bottom.addView(ticks, LinearLayout.LayoutParams(-1, dp(20f).toInt()))
        legend = LegendView(context)
        bottom.addView(legend, LinearLayout.LayoutParams(-1, dp(34f).toInt()))
        note = TextView(context)
        note.setTextColor(Palette.ON_DARK_DIM); note.textSize = 11f
        bottom.addView(note)
        val botLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        botLp.setMargins(dp(10f).toInt(), 0, dp(10f).toInt(), dp(12f).toInt())
        root.addView(bottom, botLp)

        if (inline) arrangeInline()
        setMode(prefs.mapLayer.coerceIn(0, modes.size - 1))
    }

    companion object {
        /** Slider steps per hour or per picture. */
        const val STEPS = 20
        /** Play speeds: 1×, 1.25×, 2× and 3×. */
        val SPEEDS = listOf(1f, 1.25f, 2f, 3f)


        // Shared by the small and the full map, so each picture loop and forecast is downloaded once.
        private var radar: List<Frame> = emptyList()
        private var radarAt = 0L
        private var sat: List<Frame> = emptyList()
        private var satAt = 0L
        private var satLight: Boolean? = null
        private var shared: Grid? = null
        private var regionShared: Grid? = null
    }
}

/** The full-screen map. */
class MapActivity : Activity() {
    private lateinit var panel: MapPanel

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = 0xFF0E1422.toInt()
        window.navigationBarColor = 0xFF0E1422.toInt()
        panel = MapPanel(this, false)
        setContentView(panel)
        val i = intent
        if (i.hasExtra("lat")) panel.showCheck(i.getDoubleExtra("lat", 0.0), i.getDoubleExtra("lon", 0.0))
    }

    override fun onPause() { super.onPause(); panel.pause() }
    override fun onResume() { super.onResume(); panel.resume() }

    companion object {
        fun open(a: Activity, lat: Double? = null, lon: Double? = null) {
            val i = Intent(a, MapActivity::class.java)
            if (lat != null && lon != null) { i.putExtra("lat", lat); i.putExtra("lon", lon) }
            a.startActivity(i)
        }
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
                var t = max(a, b - 13 * 3600)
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

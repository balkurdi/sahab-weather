package app.sahab

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.FrameLayout
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private val ui = Handler(Looper.getMainLooper())
    private var fc: Forecast? = null
    private var busy = false

    private lateinit var scroll: ScrollView
    private lateinit var placeName: TextView
    private lateinit var updated: TextView
    private lateinit var symbol: LiveSymbol
    private lateinit var root: android.widget.FrameLayout
    private lateinit var skyLayer: SkyLayer
    private lateinit var curve: TempCurveView
    private lateinit var sunArc: SunArcView
    private lateinit var sunText: TextView
    private val cards = ArrayList<View>()
    private var firstBind = true
    private lateinit var tempText: TextView
    private lateinit var condText: TextView
    private lateinit var feelsText: TextView
    private lateinit var alertsBox: LinearLayout
    private lateinit var checkedBox: LinearLayout
    private lateinit var checkedText: TextView
    private lateinit var mapCard: LinearLayout
    private lateinit var mapPanel: MapPanel
    private lateinit var adviceBox: LinearLayout
    private lateinit var soonText: TextView
    private lateinit var soonNote: TextView
    private lateinit var nextHour: NextHourView
    private lateinit var todayText: TextView
    private lateinit var details: LinearLayout
    private lateinit var hourly: HourlyView
    private lateinit var hourlyScroll: HorizontalScrollView
    private lateinit var weekText: TextView
    private lateinit var week: WeekView

    // Spacing on the golden ratio: 5, 8, 13, 21, 34.
    private val s1 get() = dp(5f).toInt()
    private val s2 get() = dp(8f).toInt()
    private val s3 get() = dp(13f).toInt()
    private val s4 get() = dp(21f).toInt()
    private val s5 get() = dp(34f).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        buildUi()
        sky(Kind.CLEAR, true, 20.0)
        fc = Weather.cached(this, prefs.place())
        fc?.let { bind(it) }
        if (!prefs.askedPerms) askPermissions() else refresh(false)
        Alerts.schedule(this)
        if (b == null) Counter.hit(this)
    }

    override fun onResume() {
        super.onResume()
        mapPanel.resume()
        val f = fc
        if (f != null && System.currentTimeMillis() - f.fetched > 10 * 60_000) refresh(false)
        else f?.let { bind(it) }
    }

    override fun onPause() {
        super.onPause()
        mapPanel.pause()
    }

    // ---------- Screen ----------

    private fun text(size: Float, color: Int = Palette.TEXT, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        return t
    }

    /** A frosted card over the coloured sky. */
    private fun glass() = GradientDrawable().apply {
        setColor(0x24FFFFFF); cornerRadius = dp(21f); setStroke(dp(1f).toInt(), 0x2EFFFFFF)
    }

    private fun card(title: String?): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = glass()
        c.setPadding(s3, s3, s3, s3)
        if (title != null) {
            val t = text(13f, Palette.DIM, true)
            t.text = title
            t.setPadding(0, 0, 0, s1)
            c.addView(t)
        }
        return c
    }

    private fun LinearLayout.addCard(v: View) {
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(s3, s2, s3, s2)
        addView(v, lp)
        cards.add(v)
    }

    private fun buildUi() {
        scroll = ScrollView(this)
        scroll.isFillViewport = true
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.layoutDirection = L.dir
        col.setPadding(0, s2, 0, s5)
        scroll.addView(col)

        // Header: place, menu.
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(s4, s2, s3, 0)
        placeName = text(21f, bold = true)
        placeName.setOnClickListener { placesDialog() }
        head.addView(placeName, LinearLayout.LayoutParams(0, -2, 1f))
        val more = button("⋯")
        more.textSize = 21f
        more.setOnClickListener { menu(it) }
        head.addView(more)
        col.addView(head)
        updated = text(13f, Palette.DIM)
        updated.setPadding(s4, 0, s4, s1)
        updated.setOnClickListener { refresh(true) }
        col.addView(updated)

        // Now: temperature and sky, then the alerts and where the weather was checked.
        val hero = card(null)
        val heroRow = LinearLayout(this)
        heroRow.orientation = LinearLayout.HORIZONTAL
        heroRow.gravity = Gravity.CENTER_VERTICAL
        val heroText = LinearLayout(this)
        heroText.orientation = LinearLayout.VERTICAL
        tempText = text(89f)
        tempText.typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        tempText.includeFontPadding = false
        condText = text(21f, bold = true)
        feelsText = text(15f, Palette.DIM)
        heroText.addView(tempText); heroText.addView(condText); heroText.addView(feelsText)
        // Text and picture share the width at the golden ratio.
        heroRow.addView(heroText, LinearLayout.LayoutParams(0, -2, 1.618f))
        symbol = LiveSymbol(this)
        heroRow.addView(symbol, LinearLayout.LayoutParams(0, dp(130f).toInt(), 1f))
        hero.addView(heroRow)
        alertsBox = LinearLayout(this)
        alertsBox.orientation = LinearLayout.VERTICAL
        alertsBox.setPadding(0, s3, 0, 0)
        hero.addView(alertsBox)
        checkedBox = LinearLayout(this)
        checkedBox.orientation = LinearLayout.HORIZONTAL
        checkedBox.gravity = Gravity.CENTER_VERTICAL
        checkedBox.setPadding(0, s3, 0, 0)
        checkedBox.addView(Glyph(this, "pin", 0xFFFF3B30.toInt()), LinearLayout.LayoutParams(dp(21f).toInt(), dp(21f).toInt()))
        checkedText = text(12f, Palette.DIM)
        checkedText.setPadding(s2, 0, 0, 0)
        checkedBox.addView(checkedText, LinearLayout.LayoutParams(0, -2, 1f))
        checkedBox.setOnClickListener { historyDialog() }
        hero.addView(checkedBox)
        col.addCard(hero)

        // The map, right under the weather now. A tap opens it full screen.
        mapCard = card(null)
        mapCard.setPadding(s2, s2, s2, s2)
        mapPanel = MapPanel(this, true)
        mapPanel.onOpen = { MapActivity.open(this) }
        mapCard.addView(mapPanel, LinearLayout.LayoutParams(-1, -2))
        mapCard.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) {
                val w = v.width - v.paddingLeft - v.paddingRight
                v.post { mapPanel.setMapHeight((w / 1.618f).roundToInt()) }
            }
        }
        col.addCard(mapCard)

        // What to wear, umbrella and sunscreen.
        val ac = card(L.t("نصائح اليوم", "Today's advice"))
        adviceBox = LinearLayout(this)
        adviceBox.orientation = LinearLayout.VERTICAL
        ac.addView(adviceBox)
        col.addCard(ac)

        // Next two hours.
        val soon = card(L.t("الساعتان القادمتان", "Next two hours"))
        soonText = text(17f, bold = true)
        soonText.setPadding(0, s1, 0, s2)
        soon.addView(soonText)
        nextHour = NextHourView(this)
        soon.addView(nextHour)
        soonNote = text(11f, Palette.DIM)
        soon.addView(soonNote)
        col.addCard(soon)

        todayText = text(15f)
        todayText.setPadding(s4, s2, s4, s1)
        col.addView(todayText)

        // Temperature line and rain bars for the next 24 hours.
        val cc = card(L.t("الحرارة والمطر خلال 24 ساعة", "Temperature and rain, next 24 hours"))
        curve = TempCurveView(this)
        cc.addView(curve)
        col.addCard(cc)

        // Hours.
        val hc = card(L.t("الساعات القادمة", "Next hours"))
        hourlyScroll = HorizontalScrollView(this)
        hourlyScroll.isHorizontalScrollBarEnabled = false
        hourly = HourlyView(this)
        hourlyScroll.addView(hourly)
        hc.addView(hourlyScroll)
        col.addCard(hc)

        // Days.
        val wc = card(L.t("الأيام العشرة القادمة", "Next ten days"))
        weekText = text(14f)
        weekText.setPadding(0, s1, 0, s2)
        wc.addView(weekText)
        week = WeekView(this)
        wc.addView(week)
        col.addCard(wc)

        // The sun today.
        val sc = card(L.t("الشمس اليوم", "The sun today"))
        sunText = text(15f, bold = true)
        sunText.setPadding(0, s1, 0, s2)
        sc.addView(sunText)
        sunArc = SunArcView(this)
        sc.addView(sunArc)
        col.addCard(sc)

        // Details.
        val dc = card(L.t("التفاصيل الآن", "Details now"))
        details = LinearLayout(this)
        details.orientation = LinearLayout.VERTICAL
        dc.addView(details)
        col.addCard(dc)

        val credit = text(11f, Palette.DIM)
        credit.text = L.t("بيانات الطقس: Open-Meteo.com (CC BY 4.0) • الرادار: RainViewer • الخريطة: © OpenStreetMap contributors",
            "Weather data: Open-Meteo.com (CC BY 4.0) • Radar: RainViewer • Map: © OpenStreetMap contributors")
        credit.setPadding(s4, s3, s4, 0)
        col.addView(credit)

        // The moving sky sits behind everything.
        root = android.widget.FrameLayout(this)
        skyLayer = SkyLayer(this)
        root.addView(skyLayer, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(scroll, android.widget.FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        Motion.enter(listOf(head, updated) + cards, dp(34f))
    }

    private fun button(s: String): Button {
        val bt = Button(this)
        bt.text = s; bt.isAllCaps = false; bt.setTextColor(Palette.TEXT); bt.textSize = 15f
        bt.background = glass()
        bt.minWidth = 0; bt.minHeight = 0; bt.minimumWidth = 0; bt.minimumHeight = 0
        bt.setPadding(s3, s1, s3, s1)
        val lp = LinearLayout.LayoutParams(-2, -2)
        lp.marginStart = s2
        bt.layoutParams = lp
        return bt
    }

    /** Colours of the page follow the sky: blue and turquoise on a fair day, orange in the heat, deep violet at night. */
    private fun sky(k: Kind, day: Boolean, temp: Double) {
        val (a, b) = when {
            !day && (k == Kind.CLEAR || k == Kind.FEW) -> 0xFF0C1744 to 0xFF3A1F6B
            !day -> 0xFF141D36 to 0xFF33405F
            k == Kind.THUNDER -> 0xFF2B2152 to 0xFF5A2F7C
            k == Kind.SNOW || k == Kind.SLEET -> 0xFF3E5F99 to 0xFF8A9FD0
            k == Kind.RAIN || k == Kind.HEAVY || k == Kind.DRIZZLE -> 0xFF1D3A6B to 0xFF3A63A8
            k == Kind.FOG -> 0xFF56667C to 0xFF2F3B4E
            k == Kind.CLOUDY -> 0xFF3F6290 to 0xFF22365A
            temp >= 33 -> 0xFFF27A3A to 0xFFC8325C
            temp >= 24 -> 0xFF1F86EC to 0xFFF08A3C
            else -> 0xFF1872E0 to 0xFF22B8CF
        }
        skyLayer.kind = k; skyLayer.day = day; skyLayer.invalidate()
        root.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(a.toInt(), b.toInt()))
        window.statusBarColor = a.toInt()
        window.navigationBarColor = b.toInt()
    }

    /** Sunrise, sunset and how much daylight is left. */
    private fun renderSun(f: Forecast) {
        val now = System.currentTimeMillis() / 1000
        val d = f.days.firstOrNull { now < it.t + 86400 } ?: f.days.firstOrNull()
        if (d == null || d.sunrise <= 0 || d.sunset <= d.sunrise) { sunText.text = "—"; return }
        sunArc.tz = f.tz; sunArc.rise = d.sunrise; sunArc.set = d.sunset; sunArc.invalidate()
        fun dur(sec: Long): String {
            val h = sec / 3600; val m = (sec % 3600) / 60
            return if (L.en) "${h} h ${m} min" else "$h س $m د"
        }
        sunText.text = L.t("طول النهار ", "Daylight ") + dur(d.sunset - d.sunrise) + when {
            now < d.sunrise -> L.t("  •  الشروق بعد ", "  •  sunrise in ") + dur(d.sunrise - now)
            now < d.sunset -> L.t("  •  الغروب بعد ", "  •  sunset in ") + dur(d.sunset - now)
            else -> L.t("  •  غربت الشمس", "  •  the sun has set")
        }
    }

    private fun bind(f: Forecast) {
        fc = f
        val place = prefs.place()
        placeName.text = place.name + "  ▾"
        val c = f.current
        val age = (System.currentTimeMillis() - f.fetched) / 1000
        updated.text = L.t("حُدّث ", "Updated ") + Fmt.ago(age) + L.t(" • اضغط للتحديث", " • tap to refresh")
        val shownTemp = tempText.text.toString().replace("°", "").trim().toDoubleOrNull() ?: if (firstBind) 0.0 else c.temp
        Motion.countTo(tempText, shownTemp, c.temp)
        condText.text = Wmo.text(c.code)
        val d0 = f.days.firstOrNull()
        feelsText.text = L.t("يُشعَر بها ", "Feels like ") + Fmt.temp(c.feels) +
            (if (d0 != null) "  •  ↑ " + Fmt.temp(d0.max) + "  ↓ " + Fmt.temp(d0.min) else "")
        symbol.kind = Wmo.kind(c.code); symbol.day = c.isDay; symbol.invalidate()
        curve.tz = f.tz; curve.hours = f.hoursAhead(); curve.invalidate()
        renderSun(f)
        if (firstBind) { curve.reveal(); sunArc.reveal(); firstBind = false }
        sky(Wmo.kind(c.code), c.isDay, c.temp)

        val now = System.currentTimeMillis() / 1000
        renderAlerts(f)
        renderChecked()
        mapPanel.showPlace(place)
        renderAdvice(f, now)

        soonText.text = Summary.nextHours(c, f.quarters, now).first
        nextHour.quarters = f.quarters; nextHour.now = now; nextHour.invalidate()
        soonNote.text = if (Summary.quarterIsEstimate(f.lat, f.lon))
            L.t("في منطقتك يُحسب كل ربع ساعة من التوقع الساعي، فخذه تقديراً.",
                "Here each quarter hour is worked out from the hourly forecast, so take it as an estimate.") else ""
        soonNote.visibility = if (soonNote.text.isEmpty()) View.GONE else View.VISIBLE

        todayText.text = Summary.today(f)
        hourly.fc = f
        hourly.hours = f.hoursAhead(now).take(48)
        hourlyScroll.post { hourlyScroll.scrollTo(if (L.rtl) hourly.width else 0, 0) }
        weekText.text = Summary.week(f)
        week.fc = f

        details.removeAllViews()
        val kmh = L.t(" كم/س", " km/h")
        val rows = listOf(
            L.t("الريح", "Wind") to (Fmt.num(c.wind) + kmh + " " + Fmt.windDir(c.windDir)),
            L.t("الهبّات", "Gusts") to (Fmt.num(c.gust) + kmh),
            L.t("الرطوبة", "Humidity") to "${c.humidity}%",
            L.t("الضغط", "Pressure") to (Fmt.num(c.pressure) + L.t(" هيكتوباسكال", " hPa")),
            L.t("الغيوم", "Clouds") to "${c.cloud}%",
            L.t("الأشعة فوق البنفسجية (اليوم)", "UV index (today)") to (d0?.let { Fmt.num(it.uv) } ?: "—"),
            L.t("الشروق والغروب", "Sunrise and sunset") to (d0?.let { Fmt.hour(it.sunrise, f.tz) + "  /  " + Fmt.hour(it.sunset, f.tz) } ?: "—"),
        )
        for ((k, v) in rows) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            r.setPadding(0, s1, 0, s1)
            val a = text(14f, Palette.DIM); a.text = k
            val bv = text(15f); bv.text = v; bv.gravity = Gravity.END
            r.addView(a, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(bv)
            details.addView(r)
        }
    }

    // ---------- Alerts: snow, heavy rain, storms, heat, frost and wind in the next three days ----------

    private class Alert(val red: Boolean, val icon: String, val text: String)

    private fun dayWord(f: Forecast, i: Int) = when (i) {
        0 -> L.t("اليوم", "today")
        1 -> L.t("غداً", "tomorrow")
        else -> L.t("يوم ", "on ") + Fmt.time(f.days[i].t, f.tz, "EEEE")
    }

    private fun r0(v: Double) = if (v.isNaN()) 0 else v.roundToInt()

    private fun alertsFor(f: Forecast): List<Alert> {
        val out = ArrayList<Alert>()
        f.days.take(3).forEachIndexed { i, d ->
            val w = dayWord(f, i)
            val peak = f.hours.filter { it.t >= d.t && it.t < d.t + 86400 }.maxOfOrNull { it.precip } ?: 0.0
            val k = Wmo.kind(d.code)
            val prob = if (d.prob >= 10) d.prob else 0
            val chance = if (prob > 0) L.t("، احتمال $prob%", ", $prob% chance") else ""
            if (d.snow >= 0.5 || (k == Kind.SNOW && d.prob >= 30)) {
                val cm = if (d.snow >= 0.5) Fmt.num(d.snow) else ""
                out.add(Alert(d.snow >= 5 || d.prob >= 60, "snow",
                    L.t("ثلج متوقع $w", "Snow expected $w") + chance + (if (cm.isNotEmpty()) L.t("، نحو $cm سم", ", about $cm cm") else "")))
            } else if (d.precip >= 15 || peak >= 6) {
                out.add(Alert(d.precip >= 25 || peak >= 10, "rain",
                    L.t("مطر غزير $w", "Heavy rain $w") + chance + L.t("، نحو ${r0(d.precip)} مم", ", about ${r0(d.precip)} mm")))
            }
            if (k == Kind.THUNDER) out.add(Alert(d.prob >= 60, "storm", L.t("عواصف رعدية $w", "Thunderstorms $w") + chance))
            if (d.max >= 40) out.add(Alert(true, "heat", L.t("حر شديد $w، حتى ${Fmt.temp(d.max)}", "Extreme heat $w, up to ${Fmt.temp(d.max)}")))
            else if (d.max >= 35) out.add(Alert(false, "heat", L.t("حر $w، حتى ${Fmt.temp(d.max)}", "Hot $w, up to ${Fmt.temp(d.max)}")))
            if (d.min <= 0) out.add(Alert(d.min <= -3, "frost", L.t("صقيع $w، حتى ${Fmt.temp(d.min)}", "Frost $w, down to ${Fmt.temp(d.min)}")))
            if (d.gust >= 60) out.add(Alert(d.gust >= 80, "wind",
                L.t("رياح قوية $w، هبّات حتى ${r0(d.gust)} كم/س", "Strong wind $w, gusts up to ${r0(d.gust)} km/h")))
        }
        return out
    }

    /** One line in a coloured band: an icon in a circle, then the words. */
    private fun band(icon: String, words: String, bg: Int, iconColor: Int, iconFill: Int, textColor: Int): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(13f) }
        row.setPadding(s2, s2, s3, s2)
        row.addView(Glyph(this, icon, iconColor, iconFill), LinearLayout.LayoutParams(dp(34f).toInt(), dp(34f).toInt()))
        val t = text(15f, textColor, true)
        t.text = words
        t.setPadding(s3, 0, 0, 0)
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = s1
        row.layoutParams = lp
        return row
    }

    private fun renderAlerts(f: Forecast) {
        alertsBox.removeAllViews()
        val list = alertsFor(f)
        if (list.isEmpty()) {
            alertsBox.addView(band("ok", L.t("لا تنبيهات للأيام الثلاثة القادمة", "No alerts for the next three days"),
                0x2E34C759, 0xFF7DEB9A.toInt(), 0, Palette.TEXT))
            return
        }
        for (a in list) {
            val bg = if (a.red) 0xFFFF3B30.toInt() else 0xFFFF9500.toInt()
            alertsBox.addView(band(a.icon, a.text, bg, bg, 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()))
        }
    }

    // ---------- Advice for the next 12 hours ----------

    private fun renderAdvice(f: Forecast, now: Long) {
        adviceBox.removeAllViews()
        val next = f.hoursAhead(now).take(12)
        val feels = next.map { it.feels }.filter { !it.isNaN() }
        val lo = feels.minOrNull() ?: f.current.feels
        val hi = feels.maxOrNull() ?: f.current.feels
        val clothes = if (L.en) listOf("Heavy coat, gloves and a hat", "Winter coat and a scarf", "A jacket", "A light sweater", "Light clothes", "Light cotton clothes in pale colours")
        else listOf("معطف ثقيل وقفازات وقبعة", "معطف شتوي ووشاح", "جاكيت", "كنزة خفيفة", "ملابس خفيفة", "ملابس قطنية خفيفة بألوان فاتحة")
        val ci = when { lo <= 0 -> 0; lo <= 7 -> 1; lo <= 13 -> 2; hi >= 27 -> 5; lo <= 19 -> 3; else -> 4 }
        val snowSoon = next.any { Wmo.kind(it.code) == Kind.SNOW }
        val wear = clothes[ci] + if (snowSoon) L.sep + L.t("حذاء مناسب للثلج", "boots for snow") else ""
        val prob = next.maxOfOrNull { it.prob } ?: 0
        val sum = next.sumOf { it.precip }
        val wet = prob >= 40 || sum >= 1
        val uv = next.filter { it.isDay && !it.uv.isNaN() }.maxOfOrNull { it.uv }
            ?: f.days.firstOrNull()?.uv?.takeIf { !it.isNaN() } ?: 0.0
        tip("coat", lo <= 7 || hi >= 33, wear,
            L.t("المحسوسة بين ${Fmt.temp(lo)} و${Fmt.temp(hi)} في الساعات القادمة", "Feels like ${Fmt.temp(lo)} to ${Fmt.temp(hi)} in the coming hours"))
        tip("umbrella", wet,
            if (wet) L.t("خذ المظلة: احتمال المطر $prob%", "Take an umbrella: $prob% chance of rain") else L.t("لا حاجة للمظلة", "No umbrella needed"),
            if (sum >= 0.1) String.format(AR, L.t("%.1f مم", "%.1f mm"), sum) else "")
        tip("sun", uv >= 3,
            if (uv >= 3) L.t("ضع واقي الشمس: الأشعة ${r0(uv)}", "Wear sunscreen: UV ${r0(uv)}") else L.t("لا حاجة لواقي الشمس", "No sunscreen needed"), "")
    }

    /** One advice line; red when it matters today: a red icon on a white tile. */
    private fun tip(icon: String, red: Boolean, title: String, sub: String) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, s1, 0, s1)
        val tile = FrameLayout(this)
        tile.background = GradientDrawable().apply {
            setColor(if (red) 0xFFFFFFFF.toInt() else 0x24FFFFFF); cornerRadius = dp(13f)
        }
        tile.addView(Glyph(this, icon, if (red) 0xFFFF3B30.toInt() else Palette.TEXT),
            FrameLayout.LayoutParams(dp(26f).toInt(), dp(26f).toInt(), Gravity.CENTER))
        row.addView(tile, LinearLayout.LayoutParams(dp(42f).toInt(), dp(42f).toInt()))
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        words.setPadding(s3, 0, 0, 0)
        val t = text(15f, if (red) 0xFFFFD0CC.toInt() else Palette.TEXT, true)
        t.text = title
        words.addView(t)
        if (sub.isNotEmpty()) { val st = text(12f, Palette.DIM); st.text = sub; words.addView(st) }
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        adviceBox.addView(row)
    }

    // ---------- Where and when the weather was checked ----------

    private fun coords(lat: Double, lon: Double) = String.format(Locale.US, "%.4f, %.4f", lat, lon)

    private fun whenLocal(t: Long): String {
        val pattern = DateFormat.getBestDateTimePattern(L.loc, "EEE d MMM yyyy " + if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a")
        return java.text.SimpleDateFormat(pattern, L.loc).format(Date(t))
    }

    private fun how(e: Check) = if (e.gps) "GPS" + (if (e.acc > 0) " ±" + e.acc.roundToInt() + L.t(" م", " m") else "")
        else L.t("مكان محفوظ", "Saved place")

    private fun renderChecked() {
        val e = prefs.checks.firstOrNull()
        if (e == null) { checkedBox.visibility = View.GONE; return }
        checkedBox.visibility = View.VISIBLE
        checkedText.text = L.t("مكان الفحص: ", "Checked at: ") + e.name + "\n" + coords(e.lat, e.lon) + " · " + how(e) +
            "\n" + whenLocal(e.t) + " · " + e.device
    }

    private fun logCheck(p: Place, acc: Float, f: Forecast) {
        val e = Check(System.currentTimeMillis(), p.name, p.lat, p.lon, p.gps, if (p.gps) acc else 0f, device, f.current.temp, f.current.code)
        val list = prefs.checks
        val last = list.firstOrNull()
        // A refresh within a minute at the same spot replaces the last line rather than adding one.
        if (last != null && e.t - last.t < 60_000 && Math.abs(last.lat - e.lat) < 0.001 && Math.abs(last.lon - e.lon) < 0.001) list[0] = e
        else list.add(0, e)
        prefs.checks = list
    }

    private fun checkLine(e: Check) = whenLocal(e.t) + " · " + e.name + " · " + coords(e.lat, e.lon) + " (" + how(e) + ") · " +
        e.device + " · " + Fmt.temp(e.temp) + " " + Wmo.text(e.code)

    private fun historyDialog() {
        val list = prefs.checks
        val b = AlertDialog.Builder(this).setTitle(L.t("سجلّ الفحوص", "Check history"))
        if (list.isEmpty()) {
            b.setMessage(L.t("لم يُسجَّل أي فحص بعد.", "No checks recorded yet."))
        } else {
            val rows = list.map {
                it.name + " · " + Fmt.temp(it.temp) + " " + Wmo.text(it.code) + "\n" + whenLocal(it.t) + " · " + it.device + "\n" + coords(it.lat, it.lon) + " · " + how(it)
            }
            // A tap shows the place on the map.
            b.setItems(rows.toTypedArray()) { _, i -> MapActivity.open(this, list[i].lat, list[i].lon) }
            b.setPositiveButton(L.t("مشاركة", "Share")) { _, _ ->
                // Only on a press of Share: the phone's own share sheet, where the person picks where it goes.
                val text = L.t("سجلّ فحوص الطقس من سحاب", "Weather check history from Sahab") + "\n\n" + list.joinToString("\n") { checkLine(it) }
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                startActivity(Intent.createChooser(send, L.t("مشاركة", "Share")))
            }
            b.setNeutralButton(L.t("مسح السجلّ", "Clear history")) { _, _ ->
                AlertDialog.Builder(this)
                    .setMessage(L.t("هل تريد مسح كل السجلّ؟ لا يمكن التراجع.", "Clear the whole history? This cannot be undone."))
                    .setPositiveButton(L.t("مسح", "Clear")) { _, _ -> prefs.checks = ArrayList(); renderChecked() }
                    .setNegativeButton(L.t("إلغاء", "Cancel"), null)
                    .show()
            }
        }
        b.setNegativeButton(L.t("إغلاق", "Close"), null)
        b.show()
    }

    // ---------- Data ----------

    private fun refresh(manual: Boolean) {
        if (busy) return
        busy = true
        updated.text = L.t("جارٍ التحديث…", "Updating…")
        val selected = prefs.place()
        Thread {
            var err: String? = null
            var place = selected
            var acc = 0f
            if (place.gps) {
                val loc = locate(this)
                if (loc != null) {
                    acc = if (loc.hasAccuracy()) loc.accuracy else 0f
                    val old = prefs.gpsPlace
                    // The name is looked up again only when the phone has moved.
                    val same = prefs.gpsKnown && Math.abs(old.lat - loc.latitude) < 0.003 && Math.abs(old.lon - loc.longitude) < 0.003
                    val name = (if (same) old.name else null) ?: placeName(this, loc.latitude, loc.longitude) ?: L.t("موقعي الحالي", "My location")
                    place = Place(name, loc.latitude, loc.longitude, true)
                    prefs.gpsPlace = place
                } else if (!prefs.gpsKnown) {
                    err = L.t("لم أعرف موقعك، فأعرض عمّان. يمكنك اختيار مكان من القائمة.",
                        "I couldn't find your location, so this is Amman. You can pick a place from the menu.")
                }
            }
            if (place.gps && prefs.gpsKnown) Counter.country(this, place.lat, place.lon) else Counter.country(this, null, null)
            val result = try { Weather.fetch(this, place) } catch (e: Exception) {
                err = L.t("تعذّر التحديث. تحقق من الإنترنت.", "Couldn't update. Check the internet.")
                null
            }
            ui.post {
                busy = false
                if (result != null) {
                    logCheck(place, acc, result)
                    bind(result)
                    Widgets.update(this, result)
                } else {
                    fc?.let { bind(it) }
                    updated.text = err
                }
                if (err != null && (manual || result == null || place.gps)) Toast.makeText(this, err, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun askPermissions() {
        prefs.askedPerms = true
        val list = arrayListOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(list.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        refresh(false)
    }

    // ---------- Places ----------

    private fun placesDialog() {
        val list = prefs.places
        val names = list.mapIndexed { i, p ->
            (if (i == prefs.selected) "✓ " else "    ") +
                (if (p.gps) L.t("موقعي الحالي", "My location") + " (${prefs.gpsPlace.name})" else p.name)
        }.toMutableList()
        names.add(L.t("+ إضافة مكان", "+ Add a place"))
        if (list.size > 1) names.add(L.t("− حذف مكان", "− Remove a place"))
        AlertDialog.Builder(this)
            .setTitle(L.t("الأماكن", "Places"))
            .setItems(names.toTypedArray()) { _, i ->
                when {
                    i < list.size -> select(i)
                    i == list.size -> addPlace()
                    else -> deletePlace()
                }
            }
            .show()
    }

    private fun select(i: Int) {
        prefs.selected = i
        fc = Weather.cached(this, prefs.place())
        fc?.let { bind(it) }
        placeName.text = prefs.place().name + "  ▾"
        refresh(true)
    }

    private fun addPlace() {
        val input = EditText(this)
        input.hint = L.t("اسم المدينة أو البلدة", "City or town")
        input.inputType = InputType.TYPE_CLASS_TEXT
        AlertDialog.Builder(this)
            .setTitle(L.t("إضافة مكان", "Add a place"))
            .setView(input)
            .setPositiveButton(L.t("بحث", "Search")) { _, _ ->
                val q = input.text.toString()
                if (q.isBlank()) return@setPositiveButton
                Thread {
                    val hits = try { Geo.search(q) } catch (e: Exception) { null }
                    ui.post {
                        when {
                            hits == null -> Toast.makeText(this, L.t("تعذّر البحث. تحقق من الإنترنت.", "Couldn't search. Check the internet."), Toast.LENGTH_LONG).show()
                            hits.isEmpty() -> Toast.makeText(this, L.t("لم أجد مكاناً بهذا الاسم.", "No place found with that name."), Toast.LENGTH_LONG).show()
                            else -> AlertDialog.Builder(this)
                                .setTitle(L.t("اختر المكان", "Pick the place"))
                                .setItems(hits.map { it.name + " — " + it.detail }.toTypedArray()) { _, i ->
                                    val h = hits[i]
                                    val l = prefs.places
                                    l.add(Place(h.name, h.lat, h.lon))
                                    prefs.places = l
                                    select(l.size - 1)
                                }
                                .show()
                        }
                    }
                }.start()
            }
            .setNegativeButton(L.t("إلغاء", "Cancel"), null)
            .show()
    }

    private fun deletePlace() {
        val list = prefs.places
        val idx = list.indices.filter { !list[it].gps }
        AlertDialog.Builder(this)
            .setTitle(L.t("حذف مكان", "Remove a place"))
            .setItems(idx.map { list[it].name }.toTypedArray()) { _, k ->
                val i = idx[k]
                list.removeAt(i)
                prefs.places = list
                if (prefs.selected >= list.size || prefs.selected == i) prefs.selected = 0
                else if (prefs.selected > i) prefs.selected = prefs.selected - 1
                select(prefs.selected)
            }
            .show()
    }

    // ---------- Menu ----------

    private fun menu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, L.t("الأماكن", "Places"))
        m.menu.add(0, 6, 1, L.t("سجلّ الفحوص", "Check history"))
        m.menu.add(0, 7, 2, L.t("الخريطة بملء الشاشة", "Full-screen map"))
        m.menu.add(0, 2, 3, if (prefs.alerts) L.t("تنبيه المطر قبل وصوله: يعمل", "Rain alert before it arrives: on")
            else L.t("تنبيه المطر قبل وصوله: متوقف", "Rain alert before it arrives: off"))
        m.menu.add(0, 3, 4, L.t("تحديث الآن", "Refresh now"))
        m.menu.add(0, 8, 5, L.t("English", "العربية"))
        m.menu.add(0, 5, 6, L.t("مفتاح خريطة CARTO (اختياري)", "CARTO map key (optional)"))
        m.menu.add(0, 4, 7, L.t("حول البرنامج والمصادر", "About and sources"))
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> placesDialog()
                6 -> historyDialog()
                7 -> MapActivity.open(this)
                2 -> {
                    prefs.alerts = !prefs.alerts
                    Toast.makeText(this, if (prefs.alerts) L.t("سأنبّهك حين يقترب المطر من المكان المختار.", "I'll alert you when rain is near the chosen place.")
                        else L.t("أوقفت تنبيه المطر.", "Rain alerts are off."), Toast.LENGTH_LONG).show()
                }
                3 -> refresh(true)
                8 -> {
                    prefs.lang = if (L.en) "ar" else "en"
                    Widgets.update(this, null)
                    recreate()
                }
                5 -> cartoDialog()
                4 -> AlertDialog.Builder(this)
                    .setTitle(L.t("سحاب", "Sahab"))
                    .setMessage(
                        L.t(
                            "برنامج طقس شخصي.\n\n" +
                                "• التوقعات: Open-Meteo.com، رخصة CC BY 4.0، للاستخدام غير التجاري.\n" +
                                "• توقع كل ربع ساعة: حقيقي في أوروبا الوسطى وأمريكا الشمالية، ومحسوب من التوقع الساعي في غيرها.\n" +
                                "• الرادار: RainViewer، آخر ساعتين فقط.\n" +
                                "• الخريطة: © OpenStreetMap contributors، وCARTO إن أضفت مفتاحها.\n" +
                                "• أسماء الأماكن من خدمة الخرائط في الهاتف.\n" +
                                "• سجلّ الفحوص محفوظ على هذا الهاتف فقط، ولا يُرسل إلا حين تضغط مشاركة.\n" +
                                (if (Counter.CODE.isEmpty()) "" else "• عند كل فتح يُرسل سحاب عدّاً بلا هوية إلى GoatCounter، يُعرف منه البلد ونوع الجهاز فقط. البلد يؤخذ من موقع الهاتف إن سمحت به، ولا تُرسل المدينة ولا الإحداثيات ولا سجلّ الفحوص.\n") +
                                "• تنبيه المطر يفحص كل نصف ساعة تقريباً.\n\n" +
                                "الإصدار ",
                            "A personal weather app.\n\n" +
                                "• Forecasts: Open-Meteo.com, CC BY 4.0 licence, for non-commercial use.\n" +
                                "• Quarter-hour forecast: true in Central Europe and North America, worked out from the hourly forecast elsewhere.\n" +
                                "• Radar: RainViewer, last two hours only.\n" +
                                "• Map: © OpenStreetMap contributors, and CARTO if you add its key.\n" +
                                "• Place names come from the phone's map service.\n" +
                                "• The check history stays on this phone and is sent only when you press Share.\n" +
                                (if (Counter.CODE.isEmpty()) "" else "• Each time it opens, Sahab sends an anonymous count to GoatCounter that shows only the country and the device type. The country comes from the phone's location if you allow it; the town, the coordinates and your check history are never sent.\n") +
                                "• The rain alert checks about every half hour.\n\n" +
                                "Version ",
                        ) + packageManager.getPackageInfo(packageName, 0).versionName,
                    )
                    .setPositiveButton(L.t("حسناً", "OK"), null)
                    .show()
            }
            true
        }
        m.show()
    }

    private fun cartoDialog() {
        val input = EditText(this)
        input.hint = L.t("الصق المفتاح هنا", "Paste the key here")
        input.setText(prefs.cartoKey)
        AlertDialog.Builder(this)
            .setTitle(L.t("مفتاح خريطة CARTO", "CARTO map key"))
            .setMessage(
                L.t(
                    "الخريطة تعمل من دون مفتاح، بخرائط OpenStreetMap معتّمة داخل البرنامج.\n\n" +
                        "إن أردت خريطة داكنة أوضح، يمنح موقع CARTO مفتاحاً مجانياً للاستخدام الشخصي من صفحة carto.com/basemaps. الصقه هنا، أو امسحه للرجوع.",
                    "The map works without a key, using OpenStreetMap recoloured in the app.\n\n" +
                        "For a sharper dark map, CARTO gives a free key for personal use at carto.com/basemaps. Paste it here, or clear it to go back.",
                ),
            )
            .setView(input)
            .setPositiveButton(L.t("حفظ", "Save")) { _, _ -> prefs.cartoKey = input.text.toString() }
            .setNegativeButton(L.t("إلغاء", "Cancel"), null)
            .show()
    }

    companion object {
        fun hasLocation(ctx: Context) =
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** Asks the phone where it is; waits up to 12 seconds. Call off the main thread. */
        fun locate(ctx: Context): Location? {
            if (!hasLocation(ctx)) return null
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
                .filter { try { lm.isProviderEnabled(it) } catch (e: Exception) { false } }
            try {
                if (Build.VERSION.SDK_INT >= 30 && providers.isNotEmpty()) {
                    var got: Location? = null
                    val latch = CountDownLatch(1)
                    lm.getCurrentLocation(providers.first(), null, ctx.mainExecutor) { got = it; latch.countDown() }
                    latch.await(12, TimeUnit.SECONDS)
                    if (got != null) return got
                }
                var best: Location? = null
                for (p in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                    val l = try { lm.getLastKnownLocation(p) } catch (e: Exception) { null } ?: continue
                    if (best == null || l.time > best.time) best = l
                }
                return best
            } catch (e: SecurityException) {
                return null
            }
        }

        /** The neighbourhood and town of a point, in the chosen language. */
        @Suppress("DEPRECATION")
        fun placeName(ctx: Context, lat: Double, lon: Double): String? = try {
            val a = Geocoder(ctx, L.loc).getFromLocation(lat, lon, 1)?.firstOrNull()
            val town = a?.locality ?: a?.subAdminArea ?: a?.adminArea
            val part = a?.subLocality ?: a?.thoroughfare
            listOfNotNull(part, town).distinct().joinToString(L.sep).ifEmpty { null }
        } catch (e: Exception) {
            null
        }

        private val MODELS = mapOf(
            "SM-S938" to "Samsung Galaxy S25 Ultra", "SM-S936" to "Samsung Galaxy S25+", "SM-S931" to "Samsung Galaxy S25",
            "SM-S928" to "Samsung Galaxy S24 Ultra", "SM-S918" to "Samsung Galaxy S23 Ultra",
        )

        /** The phone's name, such as "Samsung Galaxy S25 Ultra (SM-S938B)". */
        val device: String get() {
            val model = Build.MODEL ?: ""
            MODELS.entries.firstOrNull { model.startsWith(it.key) }?.let { return it.value + " (" + model + ")" }
            val maker = (Build.MANUFACTURER ?: "").replaceFirstChar { it.uppercase() }
            return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
        }
    }
}

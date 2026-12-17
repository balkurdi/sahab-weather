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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private val ui = Handler(Looper.getMainLooper())
    private var fc: Forecast? = null
    private var busy = false

    private lateinit var placeName: TextView
    private lateinit var updated: TextView
    private lateinit var symbol: SymbolView
    private lateinit var tempText: TextView
    private lateinit var condText: TextView
    private lateinit var feelsText: TextView
    private lateinit var soonText: TextView
    private lateinit var soonNote: TextView
    private lateinit var nextHour: NextHourView
    private lateinit var todayText: TextView
    private lateinit var details: LinearLayout
    private lateinit var hourly: HourlyView
    private lateinit var hourlyScroll: HorizontalScrollView
    private lateinit var weekText: TextView
    private lateinit var week: WeekView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        window.statusBarColor = Palette.BG_TOP
        window.navigationBarColor = Palette.BG_BOTTOM
        buildUi()
        fc = Weather.cached(this, prefs.place())
        fc?.let { bind(it) }
        if (!prefs.askedPerms) askPermissions() else refresh(false)
        Alerts.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        val f = fc
        if (f != null && System.currentTimeMillis() - f.fetched > 10 * 60_000) refresh(false)
        else f?.let { bind(it) }
    }

    // ---------- Screen ----------

    private fun text(size: Float, color: Int = Palette.TEXT, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.typeface = Typeface.DEFAULT_BOLD
        return t
    }

    private fun card(title: String?): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = GradientDrawable().apply { setColor(Palette.CARD); cornerRadius = dp(18f) }
        c.setPadding(dp(16f).toInt(), dp(14f).toInt(), dp(16f).toInt(), dp(14f).toInt())
        if (title != null) {
            val t = text(13f, Palette.DIM, true)
            t.text = title
            c.addView(t)
        }
        return c
    }

    private fun LinearLayout.addCard(v: View) {
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(dp(12f).toInt(), dp(6f).toInt(), dp(12f).toInt(), dp(6f).toInt())
        addView(v, lp)
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Palette.BG_TOP, Palette.BG_BOTTOM),
        )
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.layoutDirection = View.LAYOUT_DIRECTION_RTL
        col.setPadding(0, dp(8f).toInt(), 0, dp(24f).toInt())
        scroll.addView(col)

        // Header: place, map, menu.
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(dp(16f).toInt(), dp(8f).toInt(), dp(8f).toInt(), 0)
        placeName = text(22f, bold = true)
        placeName.setOnClickListener { placesDialog() }
        head.addView(placeName, LinearLayout.LayoutParams(0, -2, 1f))
        val mapBtn = button("الخريطة")
        mapBtn.setOnClickListener { startActivity(Intent(this, MapActivity::class.java)) }
        head.addView(mapBtn)
        val more = button("⋮")
        more.setOnClickListener { menu(it) }
        head.addView(more)
        col.addView(head)
        updated = text(12f, Palette.DIM)
        updated.setPadding(dp(16f).toInt(), 0, dp(16f).toInt(), dp(4f).toInt())
        updated.setOnClickListener { refresh(true) }
        col.addView(updated)

        // Now.
        val hero = LinearLayout(this)
        hero.orientation = LinearLayout.HORIZONTAL
        hero.gravity = Gravity.CENTER_VERTICAL
        hero.setPadding(dp(16f).toInt(), dp(4f).toInt(), dp(16f).toInt(), dp(8f).toInt())
        val heroText = LinearLayout(this)
        heroText.orientation = LinearLayout.VERTICAL
        tempText = text(72f)
        tempText.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        condText = text(20f)
        feelsText = text(14f, Palette.DIM)
        heroText.addView(tempText); heroText.addView(condText); heroText.addView(feelsText)
        hero.addView(heroText, LinearLayout.LayoutParams(0, -2, 1f))
        symbol = SymbolView(this)
        hero.addView(symbol, LinearLayout.LayoutParams(dp(120f).toInt(), dp(120f).toInt()))
        col.addView(hero)

        // Next two hours.
        val soon = card("الساعتان القادمتان")
        soonText = text(18f, bold = true)
        soonText.setPadding(0, dp(6f).toInt(), 0, dp(6f).toInt())
        soon.addView(soonText)
        nextHour = NextHourView(this)
        soon.addView(nextHour)
        soonNote = text(11f, Palette.DIM)
        soon.addView(soonNote)
        col.addCard(soon)

        todayText = text(15f)
        todayText.setPadding(dp(20f).toInt(), dp(8f).toInt(), dp(20f).toInt(), dp(4f).toInt())
        col.addView(todayText)

        // Hours.
        val hc = card("الساعات القادمة")
        hourlyScroll = HorizontalScrollView(this)
        hourlyScroll.isHorizontalScrollBarEnabled = false
        hourly = HourlyView(this)
        hourlyScroll.addView(hourly)
        hc.addView(hourlyScroll)
        col.addCard(hc)

        // Days.
        val wc = card("الأيام العشرة القادمة")
        weekText = text(14f)
        weekText.setPadding(0, dp(4f).toInt(), 0, dp(6f).toInt())
        wc.addView(weekText)
        week = WeekView(this)
        wc.addView(week)
        col.addCard(wc)

        // Details.
        val dc = card("التفاصيل الآن")
        details = LinearLayout(this)
        details.orientation = LinearLayout.VERTICAL
        dc.addView(details)
        col.addCard(dc)

        // Map.
        val mc = card(null)
        val mt = text(17f, bold = true)
        mt.text = "الخريطة المتحركة: رادار المطر، المطر المتوقع، الحرارة  ←"
        mc.addView(mt)
        mc.setOnClickListener { startActivity(Intent(this, MapActivity::class.java)) }
        col.addCard(mc)

        val credit = text(11f, Palette.DIM)
        credit.text = "بيانات الطقس: Open-Meteo.com (CC BY 4.0) • الرادار: RainViewer • الخريطة: © OpenStreetMap contributors"
        credit.setPadding(dp(20f).toInt(), dp(12f).toInt(), dp(20f).toInt(), 0)
        col.addView(credit)

        setContentView(scroll)
    }

    private fun button(s: String): Button {
        val bt = Button(this)
        bt.text = s; bt.isAllCaps = false; bt.setTextColor(Palette.TEXT); bt.textSize = 15f
        bt.background = GradientDrawable().apply { setColor(Palette.CARD); cornerRadius = dp(18f) }
        bt.minWidth = 0; bt.minHeight = 0; bt.minimumWidth = 0; bt.minimumHeight = 0
        bt.setPadding(dp(14f).toInt(), dp(8f).toInt(), dp(14f).toInt(), dp(8f).toInt())
        val lp = LinearLayout.LayoutParams(-2, -2)
        lp.marginStart = dp(6f).toInt()
        bt.layoutParams = lp
        return bt
    }

    private fun bind(f: Forecast) {
        fc = f
        val place = prefs.place()
        placeName.text = place.name + "  ▾"
        val c = f.current
        val age = (System.currentTimeMillis() - f.fetched) / 1000
        updated.text = "حُدّث " + Fmt.ago(age) + " • اضغط للتحديث"
        tempText.text = Fmt.temp(c.temp)
        condText.text = Wmo.text(c.code)
        val d0 = f.days.firstOrNull()
        feelsText.text = "يُشعَر بها " + Fmt.temp(c.feels) +
            (if (d0 != null) "  •  ↑ " + Fmt.temp(d0.max) + "  ↓ " + Fmt.temp(d0.min) else "")
        symbol.kind = Wmo.kind(c.code); symbol.day = c.isDay; symbol.invalidate()

        val now = System.currentTimeMillis() / 1000
        soonText.text = Summary.nextHours(c, f.quarters, now).first
        nextHour.quarters = f.quarters; nextHour.now = now; nextHour.invalidate()
        soonNote.text = if (Summary.quarterIsEstimate(f.lat, f.lon))
            "في منطقتك يُحسب كل ربع ساعة من التوقع الساعي، فخذه تقديراً." else ""
        soonNote.visibility = if (soonNote.text.isEmpty()) View.GONE else View.VISIBLE

        todayText.text = Summary.today(f)
        hourly.fc = f
        hourly.hours = f.hoursAhead(now).take(48)
        hourlyScroll.post { hourlyScroll.scrollTo(hourly.width, 0) }
        weekText.text = Summary.week(f)
        week.fc = f

        details.removeAllViews()
        val rows = listOf(
            "الريح" to (Fmt.num(c.wind) + " كم/س " + Fmt.windDir(c.windDir)),
            "الهبّات" to (Fmt.num(c.gust) + " كم/س"),
            "الرطوبة" to "${c.humidity}%",
            "الضغط" to (Fmt.num(c.pressure) + " هيكتوباسكال"),
            "الغيوم" to "${c.cloud}%",
            "الأشعة فوق البنفسجية (اليوم)" to (d0?.let { Fmt.num(it.uv) } ?: "—"),
            "الشروق والغروب" to (d0?.let { Fmt.hour(it.sunrise, f.tz) + "  /  " + Fmt.hour(it.sunset, f.tz) } ?: "—"),
        )
        for ((k, v) in rows) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            r.setPadding(0, dp(6f).toInt(), 0, dp(6f).toInt())
            val a = text(14f, Palette.DIM); a.text = k
            val bv = text(15f); bv.text = v; bv.gravity = Gravity.END
            r.addView(a, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(bv)
            details.addView(r)
        }
    }

    // ---------- Data ----------

    private fun refresh(manual: Boolean) {
        if (busy) return
        busy = true
        updated.text = "جارٍ التحديث…"
        val selected = prefs.place()
        Thread {
            var err: String? = null
            var place = selected
            if (place.gps) {
                val loc = locate(this)
                if (loc != null) {
                    val name = placeName(this, loc.latitude, loc.longitude) ?: "موقعي الحالي"
                    place = Place(name, loc.latitude, loc.longitude, true)
                    prefs.gpsPlace = place
                } else if (!prefs.gpsKnown) {
                    err = "لم أعرف موقعك، فأعرض عمّان. يمكنك اختيار مكان من القائمة."
                }
            }
            val result = try { Weather.fetch(this, place) } catch (e: Exception) {
                err = "تعذّر التحديث. تحقق من الإنترنت."
                null
            }
            ui.post {
                busy = false
                if (result != null) {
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
            (if (i == prefs.selected) "✓ " else "    ") + (if (p.gps) "موقعي الحالي (${prefs.gpsPlace.name})" else p.name)
        }.toMutableList()
        names.add("+ إضافة مكان")
        if (list.size > 1) names.add("− حذف مكان")
        AlertDialog.Builder(this)
            .setTitle("الأماكن")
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
        input.hint = "اسم المدينة أو البلدة"
        input.inputType = InputType.TYPE_CLASS_TEXT
        AlertDialog.Builder(this)
            .setTitle("إضافة مكان")
            .setView(input)
            .setPositiveButton("بحث") { _, _ ->
                val q = input.text.toString()
                if (q.isBlank()) return@setPositiveButton
                Thread {
                    val hits = try { Geo.search(q) } catch (e: Exception) { null }
                    ui.post {
                        when {
                            hits == null -> Toast.makeText(this, "تعذّر البحث. تحقق من الإنترنت.", Toast.LENGTH_LONG).show()
                            hits.isEmpty() -> Toast.makeText(this, "لم أجد مكاناً بهذا الاسم.", Toast.LENGTH_LONG).show()
                            else -> AlertDialog.Builder(this)
                                .setTitle("اختر المكان")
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
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun deletePlace() {
        val list = prefs.places
        val idx = list.indices.filter { !list[it].gps }
        AlertDialog.Builder(this)
            .setTitle("حذف مكان")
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
        m.menu.add(0, 1, 0, "الأماكن")
        m.menu.add(0, 2, 1, if (prefs.alerts) "تنبيه المطر قبل وصوله: يعمل" else "تنبيه المطر قبل وصوله: متوقف")
        m.menu.add(0, 3, 2, "تحديث الآن")
        m.menu.add(0, 5, 3, "مفتاح خريطة CARTO (اختياري)")
        m.menu.add(0, 4, 4, "حول البرنامج والمصادر")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> placesDialog()
                2 -> {
                    prefs.alerts = !prefs.alerts
                    Toast.makeText(this, if (prefs.alerts) "سأنبّهك حين يقترب المطر من المكان المختار." else "أوقفت تنبيه المطر.", Toast.LENGTH_LONG).show()
                }
                3 -> refresh(true)
                5 -> cartoDialog()
                4 -> AlertDialog.Builder(this)
                    .setTitle("سحاب")
                    .setMessage(
                        "برنامج طقس شخصي.\n\n" +
                            "• التوقعات: Open-Meteo.com، رخصة CC BY 4.0، للاستخدام غير التجاري.\n" +
                            "• توقع كل ربع ساعة: حقيقي في أوروبا الوسطى وأمريكا الشمالية، ومحسوب من التوقع الساعي في غيرها.\n" +
                            "• الرادار: RainViewer، آخر ساعتين فقط.\n" +
                            "• الخريطة: © OpenStreetMap contributors، وCARTO إن أضفت مفتاحها.\n" +
                            "• تنبيه المطر يفحص كل نصف ساعة تقريباً.\n\n" +
                            "الإصدار " + packageManager.getPackageInfo(packageName, 0).versionName,
                    )
                    .setPositiveButton("حسناً", null)
                    .show()
            }
            true
        }
        m.show()
    }

    private fun cartoDialog() {
        val input = EditText(this)
        input.hint = "الصق المفتاح هنا"
        input.setText(prefs.cartoKey)
        AlertDialog.Builder(this)
            .setTitle("مفتاح خريطة CARTO")
            .setMessage(
                "الخريطة تعمل من دون مفتاح، بخرائط OpenStreetMap معتّمة داخل البرنامج.\n\n" +
                    "إن أردت خريطة داكنة أوضح، يمنح موقع CARTO مفتاحاً مجانياً للاستخدام الشخصي من صفحة carto.com/basemaps. الصقه هنا، أو امسحه للرجوع.",
            )
            .setView(input)
            .setPositiveButton("حفظ") { _, _ -> prefs.cartoKey = input.text.toString() }
            .setNegativeButton("إلغاء", null)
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

        @Suppress("DEPRECATION")
        fun placeName(ctx: Context, lat: Double, lon: Double): String? = try {
            val a = Geocoder(ctx, AR).getFromLocation(lat, lon, 1)?.firstOrNull()
            a?.locality ?: a?.subAdminArea ?: a?.adminArea
        } catch (e: Exception) {
            null
        }
    }
}

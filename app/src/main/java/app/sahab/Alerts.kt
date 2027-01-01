package app.sahab

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import kotlin.math.min
import kotlin.math.roundToInt

/** Runs about every half hour: refreshes the forecast and the widget, and warns of rain on its way. */
class RainJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            try {
                Alerts.check(this)
            } catch (_: Exception) {
            } finally {
                jobFinished(params, false)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}

object Alerts {
    private const val JOB = 1
    private const val NOW = 2
    private const val CHANNEL = "rain"

    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java) ?: return
        if (js.getPendingJob(JOB) != null) return
        js.schedule(
            JobInfo.Builder(JOB, ComponentName(ctx, RainJob::class.java))
                .setPeriodic(30 * 60_000L, 10 * 60_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
        )
    }

    fun runSoon(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java) ?: return
        js.schedule(
            JobInfo.Builder(NOW, ComponentName(ctx, RainJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setOverrideDeadline(60_000)
                .build()
        )
    }

    fun check(ctx: Context) {
        val prefs = Prefs(ctx)
        val place = prefs.place()
        val f = Weather.fetch(ctx, place)
        Widgets.update(ctx, f)
        morning(ctx, prefs, place, f)
        try { pink(ctx, prefs, place) } catch (_: Exception) {}
        drop(ctx, prefs, place, f)
        try { dayAlerts(ctx, prefs, place, f) } catch (_: Exception) {}
        newVersion(ctx, prefs)
        if (!prefs.alerts) return
        val now = System.currentTimeMillis() / 1000
        val ahead = f.quartersAhead(now).take(5)
        if (ahead.isEmpty()) return
        val wetNow = f.current.precip > 0.05 || ahead.first().precip >= Summary.WET
        val first = ahead.indexOfFirst { it.precip >= Summary.WET }
        if (wetNow || first < 0) return
        if (ahead[first].t - now > 3600) return
        if (System.currentTimeMillis() - prefs.lastAlert < 3 * 3600_000L) return
        val sentence = Summary.nextHours(f.current, f.quarters, now).first
        notify(ctx, L.t("مطر قريب في ${place.name}", "Rain soon in ${place.name}"), sentence)
        prefs.lastAlert = System.currentTimeMillis()
    }

    /** Once an evening, between 5 and 11 pm: warns when tomorrow's high is well below today's. */
    private fun drop(ctx: Context, prefs: Prefs, place: Place, f: Forecast) {
        val limit = prefs.dropAlert
        if (limit <= 0 || f.days.size < 2) return
        val cal = java.util.Calendar.getInstance(f.tz)
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val day = cal.get(java.util.Calendar.YEAR) * 10000 + (cal.get(java.util.Calendar.MONTH) + 1) * 100 + cal.get(java.util.Calendar.DAY_OF_MONTH)
        if (h < 17 || h >= 23 || prefs.lastDrop == day) return
        val today = f.days[0]; val tomorrow = f.days[1]
        if (today.max.isNaN() || tomorrow.max.isNaN()) return
        val fall = today.max - tomorrow.max
        if (fall < limit) return
        val by = (Fmt.shown(today.max) - Fmt.shown(tomorrow.max)).roundToInt()
        notify(ctx, L.t("هبوط كبير في الحرارة غداً في ${place.name}", "Big temperature drop tomorrow in ${place.name}"),
            L.t("العظمى غداً ${Fmt.temp(tomorrow.max)} بعد ${Fmt.temp(today.max)} اليوم، أي أبرد بـ$by درجات. والصغرى ${Fmt.temp(tomorrow.min)}.",
                "Tomorrow's high is ${Fmt.temp(tomorrow.max)} after ${Fmt.temp(today.max)} today, $by degrees colder. Low ${Fmt.temp(tomorrow.min)}."),
            10, "drop", L.t("هبوط الحرارة", "Temperature drop"))
        prefs.lastDrop = day
    }

    /** Twice a day at most: a notification when a newer build of Sahab is on GitHub, once for each build. */
    private fun newVersion(ctx: Context, prefs: Prefs) {
        if (System.currentTimeMillis() - prefs.updateJobAt < 12 * 3600_000L) return
        val n = Update.latest()
        if (n == 0) return
        prefs.updateJobAt = System.currentTimeMillis()
        if (n <= Update.current(ctx) || n <= prefs.updateNotified) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("update", L.t("تحديثات سُحُب", "Sohob updates"), NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java).putExtra("update", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val body = L.t("النسخة رقم $n متوفرة. اضغط للتحديث.", "Build $n is ready. Tap to update.")
        nm.notify(16, Notification.Builder(ctx, "update").setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(L.t("نسخة جديدة من سُحُب", "A new version of Sohob")).setContentText(body)
            .setContentIntent(pi).setAutoCancel(true).build())
        prefs.updateNotified = n
    }

    private fun dayKey(t: Long, tz: java.util.TimeZone): Int {
        val c = java.util.Calendar.getInstance(tz); c.timeInMillis = t * 1000
        return c.get(java.util.Calendar.YEAR) * 10000 + (c.get(java.util.Calendar.MONTH) + 1) * 100 + c.get(java.util.Calendar.DAY_OF_MONTH)
    }

    /** Frost, snow, strong wind, dust and morning fog: each sent once for the day it is about. */
    private fun dayAlerts(ctx: Context, prefs: Prefs, place: Place, f: Forecast) {
        val tz = f.tz
        val now = System.currentTimeMillis() / 1000
        val h = java.util.Calendar.getInstance(tz).get(java.util.Calendar.HOUR_OF_DAY)
        val today = dayKey(now, tz)
        val sent = prefs.dayAlerts.filter { it.substringAfter(':').toIntOrNull()?.let { d -> d >= today } == true }.toMutableSet()
        val where = place.name
        fun once(kind: String, day: Int, title: String, body: String, id: Int) {
            val k = "$kind:$day"
            if (k in sent) return
            notify(ctx, title, body, id, "weather", L.t("تنبيهات الطقس", "Weather alerts"))
            sent.add(k)
        }
        val days = f.days
        val evening = h in 17..22
        // Frost: tomorrow's low at 2° or below, told the evening before.
        if (prefs.frostAlert && evening && days.size > 1 && !days[1].min.isNaN() && days[1].min <= 2.0) {
            once("frost", dayKey(days[1].t, tz), L.t("صقيع محتمل الليلة في $where", "Frost likely tonight in $where"),
                L.t("الصغرى ${Fmt.temp(days[1].min)} قرب الفجر. غطِّ زجاج السيارة واحمِ أنابيب الماء المكشوفة.",
                    "Low of ${Fmt.temp(days[1].min)} near dawn. Cover the car's windscreen and protect exposed water pipes."), 11)
        }
        // Snow: any of the next four days.
        if (prefs.snowAlert) days.take(4).firstOrNull { it.snow >= 0.2 && dayKey(it.t, tz) >= today }?.let { d ->
            once("snow", dayKey(d.t, tz), L.t("ثلج متوقع ${Fmt.dayWord(d.t)} في $where", "Snow expected ${Fmt.dayWord(d.t)} in $where"),
                L.t("يتوقع تراكم نحو ${String.format(java.util.Locale.US, "%.1f", d.snow)} سم، والصغرى ${Fmt.temp(d.min)}.", "About ${String.format(java.util.Locale.US, "%.1f", d.snow)} cm may settle; low ${Fmt.temp(d.min)}."), 12)
        }
        if (prefs.windAlert) {
            // Strong gusts: today from 6 am, tomorrow from the evening before.
            val idx = listOfNotNull(if (h in 6..19) 0 else null, if (evening) 1 else null)
            idx.firstOrNull { it < days.size && !days[it].gust.isNaN() && days[it].gust >= 50 }?.let { i ->
                val d = days[i]
                once("wind", dayKey(d.t, tz), L.t("رياح قوية ${Fmt.dayWord(d.t)} في $where", "Strong wind ${Fmt.dayWord(d.t)} in $where"),
                    L.t("هبات تصل إلى ${d.gust.roundToInt()} كم في الساعة. ثبّت ما قد يطير على الشرفة والسطح.",
                        "Gusts up to ${d.gust.roundToInt()} km/h. Secure anything loose on the balcony or roof."), 13)
            }
            // Heavy dust over the next day and a half.
            try {
                val o = org.json.JSONObject(Net.text("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${Weather.fmt(place.lat)}&longitude=${Weather.fmt(place.lon)}" +
                    "&hourly=dust&forecast_hours=36&timezone=auto&timeformat=unixtime", 20000)).getJSONObject("hourly")
                val ts = o.getJSONArray("time"); val ds = o.getJSONArray("dust")
                for (i in 0 until ts.length()) {
                    val t = ts.getLong(i); val v = ds.optDouble(i)
                    if (t >= now && !v.isNaN() && v >= 500) {
                        once("dust", dayKey(t, tz), L.t("غبار كثيف متوقع ${Fmt.dayWord(t)} في $where", "Heavy dust expected ${Fmt.dayWord(t)} in $where"),
                            L.t("من نحو الساعة ${Fmt.hourText(t)}. أغلق النوافذ، وخفّف الخروج إن كان الغبار يزعجك.",
                                "From about ${Fmt.hourText(t)}. Keep windows shut, and limit time outside if dust bothers you."), 14)
                        break
                    }
                }
            } catch (_: Exception) {}
        }
        // Fog between 5 and 10 in the morning: told the evening before, or early that morning.
        if (prefs.fogAlert && (evening || h in 4..8)) {
            val target = if (evening) dayKey(now + 86400, tz) else today
            f.hours.firstOrNull { hr ->
                val c = java.util.Calendar.getInstance(tz); c.timeInMillis = hr.t * 1000
                hr.t >= now && dayKey(hr.t, tz) == target && c.get(java.util.Calendar.HOUR_OF_DAY) in 5..9 && (hr.code == 45 || hr.code == 48)
            }?.let { hr ->
                once("fog", target, L.t(if (evening) "ضباب متوقع صباح الغد في $where" else "ضباب هذا الصباح في $where", if (evening) "Fog expected tomorrow morning in $where" else "Fog this morning in $where"),
                    L.t("من نحو الساعة ${Fmt.hourText(hr.t)}. انتبه عند القيادة وخفّف السرعة.", "From about ${Fmt.hourText(hr.t)}. Take care and slow down when driving."), 15)
            }
        }
        prefs.dayAlerts = sent
    }

    /** Rain of 4 mm an hour or more: where the map's colour turns pink. */
    const val PINK = 4f

    /**
     * Warns when the wide map's forecast first shows the pink band over the chosen place, again whenever a new
     * forecast moves it by three hours or more or drops it, and once more about three hours before it arrives.
     * Uses the same ECMWF data the map shows, so the alert and the map agree.
     */
    private fun pink(ctx: Context, prefs: Prefs, place: Place) {
        if (!prefs.pinkAlert || !Grid.inRegion(place.lon, place.lat)) return
        val g = Grid.region(ctx, prefs.res)
        Grid.regionField(ctx, g, "precip")
        val now = System.currentTimeMillis() / 1000
        val step = g.step
        val d = 0.08
        val spots = listOf(0.0 to 0.0, d to 0.0, -d to 0.0, 0.0 to d, 0.0 to -d)
        var at = 0L
        for (i in g.times.indices) {
            if (g.times[i] <= now) continue
            val v = spots.maxOf { (dx, dy) -> kotlin.math.abs(g.at("precip", i.toFloat(), place.lon + dx, place.lat + dy)).let { if (it.isNaN()) 0f else it } }
            if (v >= PINK) { at = g.times[i]; break }
        }
        val old = prefs.pinkAt
        val where = place.name
        fun window(t: Long): String { val a = Fmt.dayWord(t - step); return L.t("$a بين ${Fmt.hourText(t - step)} و${Fmt.hourText(t)}", "$a between ${Fmt.hourText(t - step)} and ${Fmt.hourText(t)}") }
        val ch = "pink"; val chName = L.t("المنطقة الزهرية على الخريطة", "Pink band on the map")
        when {
            at == 0L && old == 0L -> return
            at == 0L -> {
                if (old - step > now) notify(ctx, L.t("لم تعد المنطقة الزهرية متوقعة فوق $where", "Pink band no longer expected over $where"),
                    L.t("آخر تحديث للخريطة لا يُظهر مطراً بهذه الشدة فوق $where في الأيام القادمة.", "The latest map update shows no rain this heavy over $where in the coming days."), 9, ch, chName)
                prefs.pinkAt = 0; prefs.pinkSoon = 0
            }
            old == 0L || old <= now -> {
                notify(ctx, L.t("المنطقة الزهرية قادمة إلى $where", "Pink band coming to $where"),
                    L.t("تتوقع الخريطة مطراً متوسطاً أو أغزر (4 ملم في الساعة فأكثر) فوق $where ${window(at)}.",
                        "The map forecasts moderate or heavier rain (4 mm an hour or more) over $where ${window(at)}."), 9, ch, chName)
                prefs.pinkAt = at
                prefs.pinkSoon = if (at - step - now <= 3 * 3600) at else 0
            }
            kotlin.math.abs(at - old) >= step -> {
                val sooner = at < old
                notify(ctx, L.t(if (sooner) "المنطقة الزهرية صارت أقرب إلى $where" else "تأخّر وصول المنطقة الزهرية إلى $where",
                        if (sooner) "Pink band now sooner over $where" else "Pink band now later over $where"),
                    L.t("صار موعدها ${window(at)}، بدل ${window(old)}.", "It is now due ${window(at)}, instead of ${window(old)}."), 9, ch, chName)
                prefs.pinkAt = at
                prefs.pinkSoon = if (at - step - now <= 3 * 3600) at else 0
            }
        }
        val a = prefs.pinkAt
        if (a > now && a - step - now <= 3 * 3600 && prefs.pinkSoon != a) {
            notify(ctx, L.t("المنطقة الزهرية تقترب من $where", "Pink band close to $where"),
                L.t("مطر متوسط أو أغزر متوقع ${window(a)}.", "Moderate or heavier rain is due ${window(a)}."), 9, ch, chName)
            prefs.pinkSoon = a
        }
    }

    /** Once a day, at the first check after the chosen hour and before 11: the day ahead in two lines. */
    private fun morning(ctx: Context, prefs: Prefs, place: Place, f: Forecast) {
        val hour = prefs.morningHour
        if (hour <= 0) return
        val cal = java.util.Calendar.getInstance(f.tz)
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val day = cal.get(java.util.Calendar.YEAR) * 10000 + (cal.get(java.util.Calendar.MONTH) + 1) * 100 + cal.get(java.util.Calendar.DAY_OF_MONTH)
        if (h < hour || h >= 11 || prefs.lastMorning == day) return
        val now = System.currentTimeMillis() / 1000
        val next = f.hoursAhead(now).take(12)
        val prob = next.maxOfOrNull { it.prob } ?: 0
        val wet = prob >= 40 || next.sumOf { it.precip } >= 1
        val body = Summary.today(f) + L.t(". ", ". ") +
            (if (wet) L.t("خذ المظلة اليوم.", "Take an umbrella today.") else Summary.nextHours(f.current, f.quarters, now).first)
        notify(ctx, L.t("صباح الخير، طقس اليوم في ${place.name}", "Good morning: today in ${place.name}"), body, 8, "morning",
            L.t("ملخص الصباح", "Morning summary"))
        prefs.lastMorning = day
    }

    private fun notify(ctx: Context, title: String, body: String, id: Int = 7, channel: String = CHANNEL, channelName: String = L.t("تنبيه المطر", "Rain alerts")) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }
}

class WeatherWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Widgets.update(ctx, null)
        Alerts.schedule(ctx)
        Alerts.runSoon(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: Bundle) {
        Widgets.update(ctx, null)
    }
}

/** Home-screen widget, drawn as one picture. */
object Widgets {
    fun update(ctx: Context, forecast: Forecast?) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, WeatherWidget::class.java))
        if (ids.isEmpty()) return
        val place = Prefs(ctx).place()
        val f = forecast ?: Weather.cached(ctx, place)
        val pi = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val d = ctx.resources.displayMetrics.density
        for (id in ids) {
            val o = mgr.getAppWidgetOptions(id)
            val wDp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250).coerceAtLeast(110)
            val hDp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 120).coerceAtLeast(60)
            // Keep the picture small enough for the home screen.
            val scale = min(d, 2.5f)
            val bmp = render(f, place, (wDp * scale).toInt(), (hDp * scale).toInt(), scale)
            val rv = RemoteViews(ctx.packageName, R.layout.widget)
            rv.setImageViewBitmap(R.id.img, bmp)
            rv.setOnClickPendingIntent(R.id.img, pi)
            mgr.updateAppWidget(id, rv)
        }
    }

    fun render(f: Forecast?, place: Place, w: Int, h: Int, s: Float): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Palette.BG_TOP, Palette.BG_BOTTOM, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 22 * s, 22 * s, p)
        p.shader = null
        val pad = 14 * s
        // "right" is where text starts: the right edge in Arabic, the left edge in English.
        val right = if (L.en) pad else w - pad
        val sign = if (L.en) -1 else 1
        p.textAlign = if (L.en) Paint.Align.LEFT else Paint.Align.RIGHT
        p.color = Palette.ON_DARK
        p.textSize = 14 * s
        p.typeface = Typeface.DEFAULT_BOLD
        c.drawText(place.name, right, pad + 12 * s, p)
        p.typeface = Typeface.DEFAULT
        if (f == null) {
            p.color = Palette.ON_DARK_DIM
            c.drawText(L.t("افتح البرنامج لتحميل الطقس", "Open the app to load the weather"), right, pad + 40 * s, p)
            return bmp
        }
        val cur = f.current
        p.textSize = 40 * s
        p.color = Palette.ON_DARK
        c.drawText(Fmt.temp(cur.temp), right, pad + 58 * s, p)
        val tw = p.measureText(Fmt.temp(cur.temp))
        p.textSize = 13 * s
        p.color = Palette.ON_DARK_DIM
        c.drawText(Wmo.text(cur.code), right - sign * (tw + 10 * s), pad + 40 * s, p)
        val d0 = f.days.firstOrNull()
        if (d0 != null) c.drawText("↑ " + Fmt.temp(d0.max) + "  ↓ " + Fmt.temp(d0.min), right - sign * (tw + 10 * s), pad + 58 * s, p)
        val iconSize = min(64 * s, h * 0.5f)
        Icons.draw(c, Wmo.kind(cur.code), cur.isDay, if (L.en) w - pad - iconSize / 2 else pad + iconSize / 2, pad + iconSize / 2 + 4 * s, iconSize)
        var y = pad + 82 * s
        if (y < h - 8 * s) {
            p.color = Palette.ON_DARK
            p.textSize = 13 * s
            val sentence = Summary.nextHours(cur, f.quarters).first
            c.drawText(sentence, right, y, p)
            y += 12 * s
        }
        // Next hours, if the widget is tall enough.
        val hours = f.hoursAhead().drop(1).take(6)
        if (y + 56 * s < h && hours.isNotEmpty()) {
            val colW = (w - 2 * pad) / hours.size
            hours.forEachIndexed { i, hr ->
                val cx = right - sign * colW * (i + 0.5f)
                p.textAlign = Paint.Align.CENTER
                p.color = Palette.ON_DARK_DIM; p.textSize = 11 * s
                c.drawText(Fmt.hour(hr.t, f.tz), cx, y + 12 * s, p)
                Icons.draw(c, Wmo.kind(hr.code), hr.isDay, cx, y + 28 * s, 20 * s)
                p.color = Palette.ON_DARK; p.textSize = 13 * s
                c.drawText(Fmt.temp(hr.temp), cx, y + 52 * s, p)
            }
        }
        return bmp
    }
}

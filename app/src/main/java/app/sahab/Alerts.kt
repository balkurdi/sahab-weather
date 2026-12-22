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

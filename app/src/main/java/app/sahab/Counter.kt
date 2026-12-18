package app.sahab

import android.content.Context
import android.webkit.WebSettings
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * A visitor count on GoatCounter: one hit each time the app opens.
 * It sends the version name and the screen size only. GoatCounter works out
 * the country and the phone type itself, and keeps no personal data.
 * Nothing is sent while CODE is empty.
 */
object Counter {
    const val CODE = "balkurdi"

    fun hit(ctx: Context) {
        if (CODE.isEmpty()) return
        val app = ctx.applicationContext
        Thread {
            try {
                val m = app.resources.displayMetrics
                val ua = try { WebSettings.getDefaultUserAgent(app) } catch (e: Exception) { Net.UA }
                val url = "https://$CODE.goatcounter.com/count?p=" + URLEncoder.encode("/android", "UTF-8") +
                    "&t=" + URLEncoder.encode("Sahab Android", "UTF-8") +
                    "&s=" + m.widthPixels + "," + m.heightPixels + "," + m.density +
                    "&rnd=" + System.nanoTime()
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 10000
                c.setRequestProperty("User-Agent", ua)
                c.inputStream.use { it.readBytes() }
                c.disconnect()
            } catch (e: Exception) {
            }
        }.start()
    }
}

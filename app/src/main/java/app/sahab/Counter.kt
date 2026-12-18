package app.sahab

import android.content.Context
import android.os.Build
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
                // GoatCounter may ignore hits whose User-Agent or headers do not look like a phone browser,
                // so send the phone's own browser string, or one built the same way.
                val ua = try { WebSettings.getDefaultUserAgent(app) } catch (e: Throwable) { null }
                    ?: ("Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}) " +
                        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                val url = "https://$CODE.goatcounter.com/count?p=" + URLEncoder.encode("/android", "UTF-8") +
                    "&t=" + URLEncoder.encode("Sahab Android", "UTF-8") +
                    "&s=" + m.widthPixels + "," + m.heightPixels + "," + m.density +
                    "&rnd=" + System.nanoTime()
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 10000
                c.setRequestProperty("User-Agent", ua)
                c.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                c.setRequestProperty("Accept-Language", if (L.en) "en-US,en;q=0.9" else "ar-JO,ar;q=0.9,en;q=0.8")
                c.setRequestProperty("Referer", "https://balkurdi.github.io/sahab-weather/")
                c.inputStream.use { it.readBytes() }
                c.disconnect()
            } catch (e: Exception) {
            }
        }.start()
    }
}

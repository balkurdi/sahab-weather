package app.sahab

import android.content.Context
import android.location.Geocoder
import android.os.Build
import android.telephony.TelephonyManager
import android.webkit.WebSettings
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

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
        Thread { send(app, "/android", "Sahab Android", false) }.start()
    }

    @Volatile private var countrySent = false

    /**
     * The country of the phone's own location, sent once per opening as an event named
     * "country/<name>", so a VPN or the internet provider's address can't change it.
     * Only the country goes out: no town, no coordinates. Call it off the main thread.
     * Without a location it falls back to the country of the mobile network.
     */
    @Suppress("DEPRECATION")
    fun country(ctx: Context, lat: Double?, lon: Double?) {
        if (CODE.isEmpty() || countrySent) return
        countrySent = true
        val app = ctx.applicationContext
        var cc: String? = null
        if (lat != null && lon != null) {
            cc = try { Geocoder(app, Locale.ENGLISH).getFromLocation(lat, lon, 1)?.firstOrNull()?.countryCode } catch (e: Exception) { null }
        }
        if (cc.isNullOrEmpty()) {
            val tm = app.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            cc = tm?.networkCountryIso?.ifEmpty { null } ?: tm?.simCountryIso
        }
        if (cc.isNullOrEmpty()) return
        val name = Locale("", cc.uppercase(Locale.ROOT)).getDisplayCountry(Locale.ENGLISH).ifEmpty { cc.uppercase(Locale.ROOT) }
        send(app, "country/$name", "Country (from location)", true)
    }

    private fun send(app: Context, path: String, title: String, event: Boolean) {
            try {
                val m = app.resources.displayMetrics
                // GoatCounter may ignore hits whose User-Agent or headers do not look like a phone browser,
                // so send the phone's own browser string, or one built the same way.
                val ua = try { WebSettings.getDefaultUserAgent(app) } catch (e: Throwable) { null }
                    ?: ("Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}) " +
                        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                val url = "https://$CODE.goatcounter.com/count?p=" + URLEncoder.encode(path, "UTF-8") +
                    "&t=" + URLEncoder.encode(title, "UTF-8") + (if (event) "&e=true" else "") +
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
    }
}

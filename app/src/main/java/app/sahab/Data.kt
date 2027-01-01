package app.sahab

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone

/** Plain HTTP GET with a clear app name, as the data services ask. */
object Net {
    const val UA = "Sahab-Weather/1.0 (personal Android app)"

    fun get(url: String, timeout: Int = 20000): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout
        c.readTimeout = timeout
        c.setRequestProperty("User-Agent", UA)
        try {
            val code = c.responseCode
            if (code != 200) throw IOException("HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun text(url: String, timeout: Int = 20000): String = String(get(url, timeout), Charsets.UTF_8)
}

/** Words in the chosen language, with Western digits to match the numbers drawn on the screen. */
val AR: Locale get() = L.loc

class Current(
    val t: Long, val temp: Double, val feels: Double, val humidity: Int, val isDay: Boolean,
    val precip: Double, val code: Int, val cloud: Int, val wind: Double, val windDir: Double,
    val gust: Double, val pressure: Double,
)

class Quarter(val t: Long, val precip: Double, val code: Int)

class Hour(
    val t: Long, val temp: Double, val feels: Double, val precip: Double, val prob: Int,
    val code: Int, val cloud: Int, val wind: Double, val uv: Double, val isDay: Boolean,
)

class Day(
    val t: Long, val code: Int, val max: Double, val min: Double, val precip: Double, val prob: Int,
    val sunrise: Long, val sunset: Long, val uv: Double, val wind: Double,
    val feelMax: Double = Double.NaN, val feelMin: Double = Double.NaN, val snow: Double = 0.0, val gust: Double = Double.NaN,
)

class Forecast(
    val lat: Double, val lon: Double, val tz: TimeZone, val current: Current,
    val quarters: List<Quarter>, val hours: List<Hour>, val days: List<Day>, val fetched: Long,
) {
    /** Hours from the current hour on. */
    fun hoursAhead(now: Long = System.currentTimeMillis() / 1000): List<Hour> =
        hours.filter { it.t + 3600 > now }

    fun quartersAhead(now: Long = System.currentTimeMillis() / 1000): List<Quarter> =
        quarters.filter { it.t + 900 > now }
}

private fun JSONArray.d(i: Int): Double = if (isNull(i)) Double.NaN else optDouble(i)
private fun JSONArray.n(i: Int): Int = if (isNull(i)) 0 else optInt(i)
private fun JSONObject.d(k: String): Double = if (isNull(k)) Double.NaN else optDouble(k)

object Weather {
    private const val BASE = "https://api.open-meteo.com/v1/forecast"

    fun url(lat: Double, lon: Double): String =
        "$BASE?latitude=${fmt(lat)}&longitude=${fmt(lon)}" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,is_day,precipitation," +
            "weather_code,cloud_cover,wind_speed_10m,wind_direction_10m,wind_gusts_10m,pressure_msl" +
            "&minutely_15=precipitation,weather_code&forecast_minutely_15=12&past_minutely_15=1" +
            "&hourly=temperature_2m,apparent_temperature,precipitation,precipitation_probability," +
            "weather_code,cloud_cover,wind_speed_10m,uv_index,is_day&forecast_hours=48&past_hours=1" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum," +
            "precipitation_probability_max,sunrise,sunset,uv_index_max,wind_speed_10m_max," +
            "apparent_temperature_max,apparent_temperature_min,snowfall_sum,wind_gusts_10m_max" +
            "&forecast_days=10&timezone=auto&timeformat=unixtime&wind_speed_unit=kmh"

    fun fmt(v: Double) = String.format(Locale.US, "%.4f", v)

    fun fetch(ctx: Context, p: Place): Forecast {
        val raw = Net.text(url(p.lat, p.lon))
        val f = parse(raw, System.currentTimeMillis())
        cacheFile(ctx, p).writeText(System.currentTimeMillis().toString() + "\n" + raw)
        return f
    }

    fun cached(ctx: Context, p: Place): Forecast? = try {
        val s = cacheFile(ctx, p).readText()
        val nl = s.indexOf('\n')
        parse(s.substring(nl + 1), s.substring(0, nl).toLong())
    } catch (e: Exception) {
        null
    }

    private fun cacheFile(ctx: Context, p: Place) =
        File(ctx.filesDir, "fc-" + (if (p.gps) "gps" else fmt(p.lat) + "_" + fmt(p.lon)) + ".json")

    fun parse(raw: String, fetched: Long): Forecast {
        val o = JSONObject(raw)
        val tz = TimeZone.getTimeZone(o.optString("timezone", "GMT"))
        val c = o.getJSONObject("current")
        val cur = Current(
            c.getLong("time"), c.d("temperature_2m"), c.d("apparent_temperature"),
            c.optInt("relative_humidity_2m"), c.optInt("is_day", 1) == 1, c.d("precipitation"),
            c.optInt("weather_code"), c.optInt("cloud_cover"), c.d("wind_speed_10m"),
            c.d("wind_direction_10m"), c.d("wind_gusts_10m"), c.d("pressure_msl"),
        )
        val quarters = ArrayList<Quarter>()
        o.optJSONObject("minutely_15")?.let { m ->
            val t = m.getJSONArray("time")
            val pr = m.getJSONArray("precipitation")
            val wc = m.optJSONArray("weather_code")
            for (i in 0 until t.length()) {
                quarters.add(Quarter(t.getLong(i), pr.d(i).let { if (it.isNaN()) 0.0 else it }, wc?.n(i) ?: 0))
            }
        }
        val hours = ArrayList<Hour>()
        o.optJSONObject("hourly")?.let { h ->
            val t = h.getJSONArray("time")
            for (i in 0 until t.length()) {
                hours.add(
                    Hour(
                        t.getLong(i), h.getJSONArray("temperature_2m").d(i),
                        h.getJSONArray("apparent_temperature").d(i),
                        h.getJSONArray("precipitation").d(i).let { if (it.isNaN()) 0.0 else it },
                        h.getJSONArray("precipitation_probability").n(i),
                        h.getJSONArray("weather_code").n(i), h.getJSONArray("cloud_cover").n(i),
                        h.getJSONArray("wind_speed_10m").d(i), h.getJSONArray("uv_index").d(i),
                        h.getJSONArray("is_day").n(i) == 1,
                    )
                )
            }
        }
        val days = ArrayList<Day>()
        o.optJSONObject("daily")?.let { d ->
            val t = d.getJSONArray("time")
            for (i in 0 until t.length()) {
                days.add(
                    Day(
                        t.getLong(i), d.getJSONArray("weather_code").n(i),
                        d.getJSONArray("temperature_2m_max").d(i), d.getJSONArray("temperature_2m_min").d(i),
                        d.getJSONArray("precipitation_sum").d(i).let { if (it.isNaN()) 0.0 else it },
                        d.getJSONArray("precipitation_probability_max").n(i),
                        d.getJSONArray("sunrise").optLong(i), d.getJSONArray("sunset").optLong(i),
                        d.getJSONArray("uv_index_max").d(i), d.getJSONArray("wind_speed_10m_max").d(i),
                        d.optJSONArray("apparent_temperature_max")?.d(i) ?: Double.NaN,
                        d.optJSONArray("apparent_temperature_min")?.d(i) ?: Double.NaN,
                        d.optJSONArray("snowfall_sum")?.d(i)?.let { if (it.isNaN()) 0.0 else it } ?: 0.0,
                        d.optJSONArray("wind_gusts_10m_max")?.d(i) ?: Double.NaN,
                    )
                )
            }
        }
        return Forecast(o.getDouble("latitude"), o.getDouble("longitude"), tz, cur, quarters, hours, days, fetched)
    }

    /** Short request used by the background rain check. */
    fun soon(lat: Double, lon: Double): Pair<Current, List<Quarter>> {
        val raw = Net.text(
            "$BASE?latitude=${fmt(lat)}&longitude=${fmt(lon)}" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,is_day,precipitation," +
                "weather_code,cloud_cover,wind_speed_10m,wind_direction_10m,wind_gusts_10m,pressure_msl" +
                "&minutely_15=precipitation,weather_code&forecast_minutely_15=8" +
                "&timezone=auto&timeformat=unixtime&wind_speed_unit=kmh"
        )
        val o = JSONObject(raw)
        val c = o.getJSONObject("current")
        val cur = Current(
            c.getLong("time"), c.d("temperature_2m"), c.d("apparent_temperature"),
            c.optInt("relative_humidity_2m"), c.optInt("is_day", 1) == 1, c.d("precipitation"),
            c.optInt("weather_code"), c.optInt("cloud_cover"), c.d("wind_speed_10m"),
            c.d("wind_direction_10m"), c.d("wind_gusts_10m"), c.d("pressure_msl"),
        )
        val q = ArrayList<Quarter>()
        o.optJSONObject("minutely_15")?.let { m ->
            val t = m.getJSONArray("time")
            val pr = m.getJSONArray("precipitation")
            val wc = m.optJSONArray("weather_code")
            for (i in 0 until t.length()) q.add(Quarter(t.getLong(i), pr.d(i).let { if (it.isNaN()) 0.0 else it }, wc?.n(i) ?: 0))
        }
        return cur to q
    }
}

/** Place search by name, in Arabic or English. */
object Geo {
    class Hit(val name: String, val detail: String, val lat: Double, val lon: Double)

    fun search(q: String): List<Hit> {
        val raw = Net.text(
            "https://geocoding-api.open-meteo.com/v1/search?name=" +
                URLEncoder.encode(q.trim(), "UTF-8") + "&count=15&language=" + (if (L.en) "en" else "ar") + "&format=json"
        )
        val arr = JSONObject(raw).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<Hit>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val detail = listOf(o.optString("admin1"), o.optString("country"))
                .filter { it.isNotBlank() }.joinToString(L.sep)
            out.add(Hit(o.optString("name"), detail, o.getDouble("latitude"), o.getDouble("longitude")))
        }
        return out
    }
}

class Place(val name: String, val lat: Double, val lon: Double, val gps: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("name", name).put("lat", lat).put("lon", lon).put("gps", gps)

    companion object {
        fun from(o: JSONObject): Place {
            val p = Place(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), o.optBoolean("gps"))
            // Amman, added by the app, takes the name in the chosen language.
            return if (!p.gps && p.lat == 31.9539 && p.lon == 35.9106) AMMAN else p
        }
        val AMMAN get() = Place(L.t("عمّان", "Amman"), 31.9539, 35.9106)
    }
}

/** Saved places and settings. The first place is always "my location". */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("sahab", Context.MODE_PRIVATE)

    init { L.init(sp); Fmt.fahr = sp.getBoolean("fahr", false) }

    var lang: String
        get() = if (L.en) "en" else "ar"
        set(v) { sp.edit().putString("lang", v).remove("gpsName").apply(); L.en = v == "en" }

    /** Every time the weather was checked: where, on which phone, and when. Newest first. */
    var checks: MutableList<Check>
        get() {
            val out = ArrayList<Check>()
            try {
                val a = JSONArray(sp.getString("checks", "[]"))
                for (i in 0 until a.length()) out.add(Check.from(a.getJSONObject(i)))
            } catch (e: Exception) { }
            return out
        }
        set(v) {
            val a = JSONArray()
            v.take(500).forEach { a.put(it.json()) }
            sp.edit().putString("checks", a.toString()).apply()
        }

    var places: MutableList<Place>
        get() {
            val s = sp.getString("places", null)
            val list = ArrayList<Place>()
            if (s != null) {
                val a = JSONArray(s)
                for (i in 0 until a.length()) list.add(Place.from(a.getJSONObject(i)))
            }
            if (list.none { it.gps }) list.add(0, gpsPlace)
            if (list.size == 1) list.add(Place.AMMAN)
            return list
        }
        set(v) {
            val a = JSONArray()
            v.forEach { a.put(it.json()) }
            sp.edit().putString("places", a.toString()).apply()
        }

    /** Last position found by the phone, kept for the "my location" place. */
    var gpsPlace: Place
        get() = Place(
            sp.getString("gpsName", null) ?: L.t("موقعي الحالي", "My location"),
            sp.getFloat("gpsLat", Place.AMMAN.lat.toFloat()).toDouble(),
            sp.getFloat("gpsLon", Place.AMMAN.lon.toFloat()).toDouble(), true,
        )
        set(v) {
            sp.edit().putString("gpsName", v.name).putFloat("gpsLat", v.lat.toFloat())
                .putFloat("gpsLon", v.lon.toFloat()).putBoolean("gpsKnown", true).apply()
        }

    val gpsKnown get() = sp.getBoolean("gpsKnown", false)

    var selected: Int
        get() = sp.getInt("selected", 0)
        set(v) = sp.edit().putInt("selected", v).apply()

    fun place(): Place {
        val l = places
        val i = selected.coerceIn(0, l.size - 1)
        return if (l[i].gps) gpsPlace else l[i]
    }

    var alerts: Boolean
        get() = sp.getBoolean("alerts", true)
        set(v) = sp.edit().putBoolean("alerts", v).apply()

    /** Alert when the pink band of the map (moderate rain or heavier) is forecast over the chosen place. */
    var pinkAlert: Boolean
        get() = sp.getBoolean("pinkAlert", true)
        set(v) = sp.edit().putBoolean("pinkAlert", v).apply()

    /** When the pink band was last forecast to arrive (end of its three-hour window), 0 when none. */
    var pinkAt: Long
        get() = sp.getLong("pinkAt", 0)
        set(v) = sp.edit().putLong("pinkAt", v).apply()

    /** The arrival the "about three hours away" reminder was sent for. */
    var pinkSoon: Long
        get() = sp.getLong("pinkSoon", 0)
        set(v) = sp.edit().putLong("pinkSoon", v).apply()

    /** Evening alert when tomorrow's high is this many degrees (Celsius) below today's; 0 means off. */
    var dropAlert: Int
        get() = sp.getInt("dropAlert", 6).let { if (it in listOf(0, 4, 6, 8)) it else 6 }
        set(v) = sp.edit().putInt("dropAlert", v).apply()

    /** The day (yyyymmdd) the temperature drop alert was last sent. */
    var lastDrop: Int
        get() = sp.getInt("lastDrop", 0)
        set(v) = sp.edit().putInt("lastDrop", v).apply()

    /** Alerts for frost, snow, strong wind or dust, and morning fog. */
    var frostAlert: Boolean
        get() = sp.getBoolean("frostAlert", true)
        set(v) = sp.edit().putBoolean("frostAlert", v).apply()
    var snowAlert: Boolean
        get() = sp.getBoolean("snowAlert", true)
        set(v) = sp.edit().putBoolean("snowAlert", v).apply()
    var windAlert: Boolean
        get() = sp.getBoolean("windAlert", true)
        set(v) = sp.edit().putBoolean("windAlert", v).apply()
    var fogAlert: Boolean
        get() = sp.getBoolean("fogAlert", true)
        set(v) = sp.edit().putBoolean("fogAlert", v).apply()

    /** Alerts already sent, as "kind:yyyymmdd", so each goes once for the day it is about. */
    var dayAlerts: Set<String>
        get() = sp.getStringSet("dayAlerts", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("dayAlerts", v).apply()

    /** When GitHub was last asked for a newer build, and the newest build already offered. */
    var updateChecked: Long
        get() = sp.getLong("updateChecked", 0)
        set(v) = sp.edit().putLong("updateChecked", v).apply()
    var updateAsked: Int
        get() = sp.getInt("updateAsked", 0)
        set(v) = sp.edit().putInt("updateAsked", v).apply()
    var updateNotified: Int
        get() = sp.getInt("updateNotified", 0)
        set(v) = sp.edit().putInt("updateNotified", v).apply()
    /** The forecaster's analysis last fetched, as the service's JSON, with the place it is for. */
    var analysis: String
        get() = sp.getString("analysis", "")!!
        set(v) = sp.edit().putString("analysis", v).apply()
    var updateJobAt: Long
        get() = sp.getLong("updateJobAt", 0)
        set(v) = sp.edit().putLong("updateJobAt", v).apply()

    var lastAlert: Long
        get() = sp.getLong("lastAlert", 0)
        set(v) = sp.edit().putLong("lastAlert", v).apply()

    var mapLayer: Int
        get() = sp.getInt("mapLayer2", 2)
        set(v) = sp.edit().putInt("mapLayer2", v).apply()

    /** Light map under the weather (the default), or dark. */
    /** Map play speed: 1, 1.25, 2 or 3. */
    var speed: Float
        get() = sp.getFloat("speed", 1.25f).let { if (it in MapPanel.SPEEDS) it else 1.25f }
        set(v) = sp.edit().putFloat("speed", v).apply()

    var mapLight: Boolean
        get() = sp.getBoolean("mapLight", true)
        set(v) = sp.edit().putBoolean("mapLight", v).apply()

    /** Optional free key from CARTO for a sharper dark map. */
    var cartoKey: String
        get() = sp.getString("cartoKey", "")!!
        set(v) = sp.edit().putString("cartoKey", v.trim()).apply()

    /** Detail of the wide map: "0p1" for 9 km, "0p25" for 25 km. */
    var res: String
        get() = if (sp.getString("res", "0p1") == "0p25") "0p25" else "0p1"
        set(v) = sp.edit().putString("res", v).apply()

    /** Temperatures in Fahrenheit instead of Celsius. */
    var fahr: Boolean
        get() = sp.getBoolean("fahr", false)
        set(v) { sp.edit().putBoolean("fahr", v).apply(); Fmt.fahr = v }

    /** A morning summary of the day, as a notification, at about this hour (0 = off). */
    var morningHour: Int
        get() = sp.getInt("morningHour", 7)
        set(v) = sp.edit().putInt("morningHour", v).apply()

    /** The day (yyyymmdd) the last morning summary went out. */
    var lastMorning: Int
        get() = sp.getInt("lastMorning", 0)
        set(v) = sp.edit().putInt("lastMorning", v).apply()

    var askedPerms: Boolean
        get() = sp.getBoolean("askedPerms", false)
        set(v) = sp.edit().putBoolean("askedPerms", v).apply()
}

/** One weather check, kept on the phone only. */
class Check(
    val t: Long, val name: String, val lat: Double, val lon: Double, val gps: Boolean,
    val acc: Float, val device: String, val temp: Double, val code: Int,
) {
    fun json(): JSONObject = JSONObject().put("t", t).put("name", name).put("lat", lat).put("lon", lon)
        .put("gps", gps).put("acc", acc.toDouble()).put("device", device).put("temp", if (temp.isNaN()) JSONObject.NULL else temp).put("code", code)

    companion object {
        fun from(o: JSONObject) = Check(
            o.getLong("t"), o.optString("name"), o.getDouble("lat"), o.getDouble("lon"), o.optBoolean("gps"),
            o.optDouble("acc", 0.0).toFloat(), o.optString("device"), o.optDouble("temp", Double.NaN), o.optInt("code"),
        )
    }
}

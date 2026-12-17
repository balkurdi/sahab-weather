package app.sahab

import android.content.SharedPreferences
import android.view.View
import java.util.Locale

/** The app's language: Arabic (right to left) or English (left to right). */
object L {
    var en = false

    fun t(ar: String, en: String) = if (this.en) en else ar

    val rtl get() = !en
    val dir get() = if (en) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
    val loc: Locale get() = if (en) Locale.US else Locale.forLanguageTag("ar-u-nu-latn")
    val sep get() = if (en) ", " else "، "

    fun init(sp: SharedPreferences) {
        val def = if (Locale.getDefault().language == "ar") "ar" else "en"
        en = sp.getString("lang", def) == "en"
    }
}

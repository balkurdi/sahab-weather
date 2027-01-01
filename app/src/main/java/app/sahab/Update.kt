package app.sahab

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File

/**
 * Finds a newer build of Sahab on GitHub and installs it. Each build is published as the release
 * "Sahab build N", and N is also the app's version code, so a higher N means a newer app.
 */
object Update {
    private const val API = "https://api.github.com/repos/balkurdi/sahab-weather/releases/tags/latest"
    private const val APK = "https://github.com/balkurdi/sahab-weather/releases/download/latest/Sahab.apk"

    fun current(ctx: Context): Int =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else @Suppress("DEPRECATION") it.versionCode }

    /** The newest build number on GitHub, or 0 when it can't be read. Call off the main thread. */
    fun latest(): Int = try {
        val name = JSONObject(Net.text(API, 15000)).optString("name")
        Regex("build (\\d+)").find(name)?.groupValues?.get(1)?.toInt() ?: 0
    } catch (e: Exception) { 0 }

    /** On opening the app: asks once for each new build; [always] also says when it is up to date. */
    fun check(act: Activity, always: Boolean = false) {
        val prefs = Prefs(act)
        if (!always && System.currentTimeMillis() - prefs.updateChecked < 3 * 3600_000L) return
        val ui = Handler(Looper.getMainLooper())
        Thread {
            val n = latest()
            ui.post {
                if (act.isFinishing) return@post
                if (n > 0) prefs.updateChecked = System.currentTimeMillis()
                val mine = current(act)
                when {
                    n > mine && (always || prefs.updateAsked < n) -> { prefs.updateAsked = n; offer(act, n) }
                    always && n == 0 -> Toast.makeText(act, L.t("لم أستطع الوصول إلى صفحة التحديثات. جرّب لاحقاً.", "Couldn't reach the updates page. Try later."), Toast.LENGTH_LONG).show()
                    always -> Toast.makeText(act, L.t("عندك أحدث نسخة (رقم $mine).", "You have the latest version (build $mine)."), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    fun offer(act: Activity, n: Int) {
        AlertDialog.Builder(act)
            .setTitle(L.t("نسخة جديدة من سُحُب", "A new version of Sohob"))
            .setMessage(L.t("النسخة رقم $n متوفرة، وعندك رقم ${current(act)}. يبقى مكانك وإعداداتك كما هي.",
                "Build $n is ready; you have build ${current(act)}. Your places and settings stay as they are."))
            .setPositiveButton(L.t("تحديث الآن", "Update now")) { _, _ -> download(act) }
            .setNegativeButton(L.t("لاحقاً", "Later"), null)
            .show()
    }

    private fun download(act: Activity) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, L.t("اسمح لسُحُب بتثبيت التحديثات، ثم ارجع واضغط تحديث من جديد.", "Allow Sohob to install updates, then come back and tap Update again."), Toast.LENGTH_LONG).show()
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName)))
            return
        }
        Toast.makeText(act, L.t("أنزّل النسخة الجديدة…", "Downloading the new version…"), Toast.LENGTH_SHORT).show()
        val ui = Handler(Looper.getMainLooper())
        Thread {
            val file = try {
                val dir = File(act.cacheDir, "share").apply { mkdirs() }
                dir.listFiles()?.filter { it.name.endsWith(".apk") }?.forEach { it.delete() }
                File(dir, "Sahab-update.apk").also { it.writeBytes(Net.get(APK, 120000)) }
            } catch (e: Exception) { null }
            ui.post {
                if (file == null) {
                    Toast.makeText(act, L.t("لم يكتمل التنزيل. أفتح صفحة التنزيل في المتصفح.", "The download didn't finish. Opening the download page in the browser."), Toast.LENGTH_LONG).show()
                    act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(APK)))
                    return@post
                }
                val uri = Uri.parse("content://${act.packageName}.share/${file.name}")
                try {
                    act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (e: Exception) {
                    act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(APK)))
                }
            }
        }.start()
    }
}

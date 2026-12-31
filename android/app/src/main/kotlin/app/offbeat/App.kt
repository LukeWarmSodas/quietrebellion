package app.offbeat

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import java.io.File
import kotlin.system.exitProcess

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> Crash.die(this, t, e) }
    }
}

/** Keeps what went wrong, so it can be copied from the phone. Nothing is sent anywhere. */
object Crash {
    private val ADDRESS = Regex("(?:[0-9A-Fa-f]{2}[:_-]){5}[0-9A-Fa-f]{2}")

    private fun file(c: Context) = File(c.filesDir, "crash.txt")

    /** Phone, version and the error itself. Bluetooth addresses are blanked. */
    fun describe(c: Context, where: String, e: Throwable): String {
        val version = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
        return "Offbeat $version, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.DEVICE}, in $where\n\n" +
            Log.getStackTraceString(e).ifEmpty { e.toString() }.replace(ADDRESS, "(address)").take(12_000)
    }

    fun die(c: Context, t: Thread, e: Throwable) {
        try {
            Log.e(TAG, "crash in ${t.name}", e)
            val text = describe(c, t.name, e)
            file(c).writeText(text)
            c.startActivity(Intent(c, CrashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("text", text))
        } catch (_: Throwable) {
            // The file is shown the next time the app is opened.
        }
        Process.killProcess(Process.myPid())
        exitProcess(10)
    }

    fun last(c: Context): String? = runCatching { file(c).takeIf { it.exists() }?.readText() }.getOrNull()

    fun forget(c: Context) { file(c).delete() }
}

/** Shown after a crash. Runs in its own process, so it works when the app itself doesn't. */
class CrashActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val text = intent.getStringExtra("text") ?: Crash.last(this) ?: return finish()
        Crash.forget(this)
        val kit = Kit(this, Look.of(null))
        val root = kit.column().apply { setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(24)) }
        root.addView(kit.text(getString(R.string.crash_title), 26f, bold = true), kit.wide())
        root.addView(kit.text(getString(R.string.crash_sub), 14f, kit.look.dim), kit.wide(top = 2))
        root.addView(kit.copyRow(this, text), kit.wide(top = 16))
        root.addView(kit.button(getString(R.string.crash_again)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }, kit.wide(top = 10))
        root.addView(kit.log(text), kit.wide(top = 14))
        setContentView(frame(kit, root))
    }
}

/** Raw text in a box. */
fun Kit.log(s: String) = text(s, 12f).apply {
    typeface = android.graphics.Typeface.MONOSPACE
    setTextIsSelectable(true)
    background = round(look.well, 16)
    setPadding(dp(14), dp(14), dp(14), dp(14))
}

/** Copy and Share for a text. */
fun Kit.copyRow(a: Activity, s: String) = row().apply {
    addView(button(a.getString(R.string.copy), true) {
        a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Offbeat", s))
        android.widget.Toast.makeText(a, R.string.copied, android.widget.Toast.LENGTH_SHORT).show()
    }, share())
    addView(button(a.getString(R.string.share)) {
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s), null))
    }, share(start = 10))
}

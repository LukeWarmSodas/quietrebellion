package app.offbeat

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.Toast
import app.offbeat.bmap.Noise

/** Everything the widget, the app shortcuts and other apps can ask for. */
object Do {
    const val ACTION = "app.offbeat.DO"
    const val START_MODE = "start_mode"
    val PUBLIC = listOf("sleep", "stop", "quiet", "anc", "ambient")

    /** @return false when Android did not allow it to start from here. */
    fun run(c: Context, what: String?, minutes: Int = 0): Boolean = when (what) {
        "sleep" -> Sleep.start(c, if (minutes > 0) minutes else Sleep.minutes(c))
        "stop" -> { Sleep.stop(); true }
        "quiet", "anc", "ambient" -> DoService.run(c, what)
        else -> true
    }

    /** The part that talks to the buds. */
    fun switch(c: Context, what: String, done: (Boolean) -> Unit) = when (what) {
        START_MODE -> Hub.runStartMode(done)
        "quiet" -> Hub.setQuietest(done)
        "anc" -> Hub.setNoise(Noise.ANC, done = done)
        "ambient" -> Hub.setNoise(Noise.AMBIENT, done = done)
        else -> done(true)
    }

    fun otherAppsAllowed(c: Context) = c.packageManager.getComponentEnabledSetting(ComponentName(c, DoReceiver::class.java)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Both ways in stay switched off in the system itself until the user turns this on. */
    fun allowOtherApps(c: Context, on: Boolean) {
        for (name in listOf(DoReceiver::class.java.name, "app.offbeat.DoFromOutside")) c.packageManager.setComponentEnabledSetting(
            ComponentName(c, name),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }
}

/** Invisible stop between a tap on the widget or a shortcut and the service that does it. */
class DoActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Hub.init(this)
        val what = intent.getStringExtra("do")
        if (!Hub.allowed(this)) startActivity(Intent(this, MainActivity::class.java))
        else if (what in Do.PUBLIC) {
            Do.run(this, what, intent.getIntExtra("minutes", 0).coerceIn(0, 180))
            if (what == "sleep") Toast.makeText(this, R.string.sleep_started, Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}

/** For Tasker and the like. Disabled in the manifest, switched on in the app. */
class DoReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val what = i.getStringExtra("do")
        if (i.action != Do.ACTION || what !in Do.PUBLIC) return
        Hub.init(c)
        if (!Hub.allowed(c) || Do.run(c, what, i.getIntExtra("minutes", 0).coerceIn(0, 180)) || what == "sleep") return
        // No service from the background, but a switch is quick enough to do right here.
        val wait = goAsync()
        Do.switch(c, what!!) { runCatching { wait.finish() } }
    }
}

class Widget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = ids.forEach { m.updateAppWidget(it, views(c)) }

    companion object {
        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c) ?: return
            val ids = m.getAppWidgetIds(ComponentName(c, Widget::class.java)) ?: return
            if (ids.isNotEmpty()) m.updateAppWidget(ids, views(c))
        }

        fun views(c: Context) = RemoteViews(c.packageName, R.layout.widget).apply {
            val half = Hub.isHalfway(c) || Hub.prefs(c).getString("quietest", null) == null
            setTextViewText(R.id.w_sleep, c.getString(if (Sleep.running) R.string.sleep_stop else R.string.sleep))
            setTextViewText(R.id.w_quiet, c.getString(if (half) R.string.half else R.string.off))
            for ((n, p) in listOf(R.id.w_sleep to (if (Sleep.running) "stop" else "sleep"), R.id.w_quiet to "quiet", R.id.w_anc to "anc", R.id.w_ambient to "ambient").withIndex()) {
                val i = Intent(c, DoActivity::class.java).putExtra("do", p.second).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                setOnClickPendingIntent(p.first, PendingIntent.getActivity(c, 10 + n, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
        }
    }
}

/** Quick settings tile for sleep mode. */
class SleepTile : TileService() {
    private val show = {
        qsTile?.apply {
            state = if (Sleep.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = getString(R.string.sleep)
            if (Build.VERSION.SDK_INT >= 29) subtitle = Sleep.status(this@SleepTile) ?: getString(R.string.off_state)
            updateTile()
        }
        Unit
    }

    override fun onStartListening() { Sleep.watch(show); show() }
    override fun onStopListening() = Sleep.unwatch(show)

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        Hub.init(this)
        if (Sleep.running) return Sleep.stop()
        if (Hub.allowed(this) && Sleep.start(this)) return
        val i = Intent(this, DoActivity::class.java).putExtra("do", "sleep").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 20, i, PendingIntent.FLAG_IMMUTABLE))
            else @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}

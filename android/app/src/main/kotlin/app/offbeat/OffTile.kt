package app.offbeat

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.offbeat.bmap.Noise

/** Quick settings tile: switches between Off and whatever was on before. */
class OffTile : TileService(), Hub.Listener {
    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
    }

    override fun onStartListening() {
        // Shows the last known state. It does not connect just because the shade was pulled down.
        show(last() == Noise.OFF)
    }

    private fun last() = runCatching { Noise.valueOf(Hub.prefs(this).getString("lastNoise", "")!!) }.getOrNull()

    override fun onClick() {
        val prefs = Hub.prefs(this)
        val now = last()
        val before = runCatching { Noise.valueOf(prefs.getString("beforeOff", "")!!) }.getOrDefault(Noise.ANC)
        val to = if (now == Noise.OFF) before else Noise.OFF
        if (to == Noise.OFF && (now == Noise.ANC || now == Noise.AMBIENT)) prefs.edit().putString("beforeOff", now.name).apply()
        qsTile?.apply { subtitleCompat(getString(R.string.tile_busy)); updateTile() }
        Hub.add(this)
        Hub.setNoise(to) { ok ->
            Hub.remove(this)
            if (ok) show(to == Noise.OFF) else {
                show(last() == Noise.OFF)
                openApp()
            }
        }
    }

    /** Something needs the user, for example the first time Off is saved on the buds. */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(i)
            }
        }
    }

    override fun onUi(ui: Ui) {}

    private fun show(off: Boolean) {
        qsTile?.apply {
            state = if (off) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = getString(R.string.tile_label)
            subtitleCompat(getString(if (off) R.string.on else R.string.off_state))
            updateTile()
        }
    }

    private fun Tile.subtitleCompat(s: String) {
        if (Build.VERSION.SDK_INT >= 29) subtitle = s
    }
}

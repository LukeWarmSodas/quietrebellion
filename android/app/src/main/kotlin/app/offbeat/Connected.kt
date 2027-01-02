package app.offbeat

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/** Runs each time the buds' audio connects: switches to the start mode and begins watching the battery, if asked to. */
class ConnectedReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) return
        if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return
        if (!Hub.allowed(c)) return
        @Suppress("DEPRECATION")
        val d: BluetoothDevice = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (d.address != Hub.prefs(c).getString("address", null)) return
        if (LowBattery.wanted(c)) LowBattery.watch(c)
        if (Hub.startMode(c) != null) DoService.run(c, Do.START_MODE)
    }
}

/** Lives for a few seconds: switches the buds once and leaves. */
class DoService : Service(), Hub.Listener {
    private val main = Handler(Looper.getMainLooper())
    private var tries = 0
    private var what = ""

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel("auto", getString(R.string.auto_channel), NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "auto").setSmallIcon(R.drawable.ic_half).setContentTitle(getString(R.string.auto_running)).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
        Hub.add(this)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        what = i?.getStringExtra("do") ?: return START_NOT_STICKY.also { stopSelf() }
        tries = 0
        main.removeCallbacksAndMessages(null)
        // Right after connecting, the buds are still busy with their own connections.
        if (what == Do.START_MODE) main.postDelayed(::attempt, 4000) else attempt()
        return START_NOT_STICKY
    }

    private fun attempt() {
        tries++
        Do.switch(this, what) { ok -> if (ok || tries >= 3) stopSelf() else main.postDelayed(::attempt, 5000) }
    }

    override fun onUi(ui: Ui) {}

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        Hub.remove(this)
        super.onDestroy()
    }

    companion object {
        fun run(c: Context, what: String): Boolean = try {
            c.startForegroundService(Intent(c, DoService::class.java).putExtra("do", what))
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "$what could not start: ${e.message}")
            false
        }
    }
}

/**
 * Warns once per connection when the buds run low. It reads the level Android already knows, every
 * half hour, so the buds are not contacted for it.
 */
class LowBattery : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(c: Context, i: Intent) {
        val prefs = Hub.prefs(c)
        val d = if (Hub.allowed(c)) Bluetooth.adapter(c)?.bondedDevices.orEmpty().firstOrNull { it.address == prefs.getString("address", null) } else null
        if (!wanted(c) || d == null || !Bluetooth.isConnected(d)) return alarm(c).cancel(pending(c))
        val level = Bluetooth.battery(d) ?: return
        if (level > LOW) return
        alarm(c).cancel(pending(c))
        warn(c, level)
    }

    companion object {
        const val LOW = 20

        fun wanted(c: Context) = Hub.prefs(c).getBoolean("lowBattery", false)

        private fun alarm(c: Context) = c.getSystemService(AlarmManager::class.java)!!
        private fun pending(c: Context) = PendingIntent.getBroadcast(c, 3, Intent(c, LowBattery::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun watch(c: Context) = alarm(c).setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 60_000, AlarmManager.INTERVAL_HALF_HOUR, pending(c),
        )

        fun warn(c: Context, level: Int) {
            val nm = c.getSystemService(NotificationManager::class.java)!!
            nm.createNotificationChannel(NotificationChannel("battery", c.getString(R.string.low_battery), NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(3, Notification.Builder(c, "battery").setSmallIcon(R.drawable.ic_half).setAutoCancel(true).setContentIntent(open)
                .setContentTitle(c.getString(R.string.low_title, level)).build())
        }
    }
}

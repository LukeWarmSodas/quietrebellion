package app.offbeat

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
import android.util.Log

/** "Start with ANC off", or halfway: runs once each time the buds' audio connects, if the user switched it on. */
class AutoOffReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) return
        if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return
        val prefs = Hub.prefs(c)
        if (!prefs.getBoolean("autoOff", false) || !Hub.allowed(c)) return
        @Suppress("DEPRECATION")
        val d: BluetoothDevice = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (d.address != prefs.getString("address", null)) return
        try {
            c.startForegroundService(Intent(c, AutoOffService::class.java))
        } catch (e: RuntimeException) {
            Log.w(TAG, "auto off could not start: ${e.message}")
        }
    }
}

/** Lives for a few seconds: waits for the buds to settle, switches once, leaves. */
class AutoOffService : Service(), Hub.Listener {
    private val main = Handler(Looper.getMainLooper())
    private var tries = 0

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel("auto", getString(R.string.auto_channel), NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "auto").setSmallIcon(R.drawable.ic_off)
            .setContentTitle(getString(if (Hub.isHalfway(this)) R.string.auto_running_half else R.string.auto_running)).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
        Hub.add(this)
        // The buds are still busy with their own connections right now.
        main.postDelayed(::attempt, 4000)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int) = START_NOT_STICKY

    private fun attempt() {
        tries++
        Hub.setQuietest { ok -> if (ok || tries >= 3) stopSelf() else main.postDelayed(::attempt, 5000) }
    }

    override fun onUi(ui: Ui) {}

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        Hub.remove(this)
        super.onDestroy()
    }
}

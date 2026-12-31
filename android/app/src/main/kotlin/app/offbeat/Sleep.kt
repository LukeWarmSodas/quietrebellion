package app.offbeat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import java.util.Date

/** Sleep mode: turns the ANC down, and after a while fades the music out, pauses it and puts the volume back. */
object Sleep {
    const val FADE_MS = 60_000L
    private const val STOP = "stop"
    private const val MORE = "more"

    /** Elapsed-realtime end of the timer, or 0 when sleep mode is off. */
    @Volatile var end = 0L
        internal set
    val running get() = end > 0

    private val watchers = LinkedHashSet<() -> Unit>()
    fun watch(w: () -> Unit) { watchers += w }
    fun unwatch(w: () -> Unit) { watchers -= w }
    internal fun changed(c: Context) {
        watchers.toList().forEach { it() }
        Widget.refresh(c)
    }

    fun minutes(c: Context) = Hub.prefs(c).getInt("sleepMinutes", 30)

    /** @return false when Android does not allow it from the background. */
    fun start(c: Context, minutes: Int = minutes(c)): Boolean = send(c, Intent(c, SleepService::class.java).putExtra("minutes", minutes))

    /** The service while it runs. Told directly, because Android refuses new starts from the background. */
    internal var service: SleepService? = null
    fun stop() { service?.leave() }
    fun more() { service?.longer() }

    private fun intent(c: Context, action: String) = Intent(c, SleepService::class.java).setAction(action)

    private fun send(c: Context, i: Intent) = try {
        c.startForegroundService(i)
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "sleep could not start: ${e.message}")
        false
    }

    /** What to show about it, or null when it is off. */
    fun status(c: Context): String? = when {
        !running -> null
        SystemClock.elapsedRealtime() >= end -> c.getString(R.string.sleep_night)
        else -> c.getString(R.string.sleep_until, SleepService.until(c))
    }

    /** Puts the volume back if the phone died in the middle of a fade. */
    fun recover(c: Context) {
        val was = Hub.prefs(c).getInt("sleepVolume", -1)
        if (running || was < 0) return
        c.getSystemService(AudioManager::class.java)?.setStreamVolume(AudioManager.STREAM_MUSIC, was, 0)
        Hub.prefs(c).edit().remove("sleepVolume").remove("sleepEnd").apply()
    }

    /** The volume to be at with [left] ms to go. */
    fun fade(from: Int, left: Long): Int = if (left <= 0) 0 else ((from * left + FADE_MS - 1) / FADE_MS).toInt().coerceIn(0, from)

    internal fun isStop(i: Intent?) = i?.action == STOP
    internal fun isMore(i: Intent?) = i?.action == MORE
    internal fun pending(c: Context, more: Boolean): PendingIntent =
        PendingIntent.getForegroundService(c, if (more) 1 else 2, intent(c, if (more) MORE else STOP), PendingIntent.FLAG_IMMUTABLE)
}

class SleepService : Service(), Hub.Listener {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var audio: AudioManager
    private var wake: PowerManager.WakeLock? = null
    private var sound: SoundPlayer? = null
    private var focus: AudioFocusRequest? = null

    /** Volume before the fade, and the last one set by it. -1 while not fading. */
    private var before = -1
    private var last = -1
    private var ending = false

    /** Buds out of reach: Android moves the sound to the speaker, so everything stops first. */
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = leave()
    }

    override fun onBind(i: Intent?): IBinder? = null
    override fun onUi(ui: Ui) {}

    override fun onCreate() {
        super.onCreate()
        Sleep.service = this
        Hub.init(this)
        audio = getSystemService(AudioManager::class.java)!!
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        // Held so the timer runs with the screen off and in battery saver.
        wake = getSystemService(PowerManager::class.java)!!.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "offbeat:sleep").apply { acquire(6 * 3600_000L) }
        Hub.prefs(this).registerOnSharedPreferenceChangeListener(live)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val prefs = Hub.prefs(this)
        val now = SystemClock.elapsedRealtime()
        when {
            Sleep.isStop(i) -> { show(); leave(); return START_NOT_STICKY }
            Sleep.isMore(i) -> { longer(); return START_STICKY }
            i == null -> {
                // Android restarted the service. Carry on where it was, or tidy up.
                val left = prefs.getLong("sleepEnd", 0) - System.currentTimeMillis()
                before = prefs.getInt("sleepVolume", -1)
                Sleep.end = now + left.coerceAtLeast(1)
            }
            else -> {
                Sleep.end = now + i.getIntExtra("minutes", Sleep.minutes(this)).coerceIn(1, 180) * 60_000L
                putBack()
                ending = false
                // Only for the switch. The buds' control channel is not kept busy all night.
                Hub.add(this)
                Hub.setSleepLevel { Hub.remove(this) }
            }
        }
        begin()
        return START_STICKY
    }

    private fun begin() {
        Hub.prefs(this).edit().putLong("sleepEnd", System.currentTimeMillis() + Sleep.end - SystemClock.elapsedRealtime()).apply()
        show()
        updateSound()
        Sleep.changed(this)
        main.removeCallbacksAndMessages(null)
        tick()
    }

    /** Another quarter of an hour. */
    fun longer() {
        putBack()
        ending = false
        Sleep.end = maxOf(Sleep.end, SystemClock.elapsedRealtime()) + 15 * 60_000L
        begin()
    }

    private fun tick() {
        if (!Sleep.running) return
        val left = Sleep.end - SystemClock.elapsedRealtime()
        val stay = keepsSound()
        if (!stay && left <= Sleep.FADE_MS) fade(left)
        if (left <= 0 && !ending) return finish(stay)
        main.postDelayed(::tick, if (left > Sleep.FADE_MS + 5000) 5000 else 1000)
    }

    private fun volume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    private fun setVolume(v: Int) = try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } catch (e: SecurityException) { Log.w(TAG, "volume: ${e.message}"); Unit }

    private fun fade(left: Long) {
        val now = volume()
        if (last < 0) {
            if (before < 0) before = now
            last = now
            Hub.prefs(this).edit().putInt("sleepVolume", before).apply()
        } else if (now > last) {
            // Turned up during the fade, so someone is still listening.
            before = -1
            last = -1
            Hub.prefs(this).edit().remove("sleepVolume").apply()
            Sleep.end = SystemClock.elapsedRealtime() + 10 * 60_000L
            show()
            Sleep.changed(this)
            return
        }
        val to = minOf(now, Sleep.fade(before, left))
        if (to < now) setVolume(to)
        last = to
    }

    private fun putBack() {
        if (before >= 0) setVolume(before)
        before = -1
        last = -1
        Hub.prefs(this).edit().remove("sleepVolume").apply()
    }

    private fun finish(stay: Boolean) {
        ending = true
        if (stay) {
            // The sound plays on, so taking the focus is what pauses the music.
            takeFocus()
            show()
            return Sleep.changed(this)
        }
        sound?.stop()
        sound = null
        if (audio.isMusicActive) {
            for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) audio.dispatchMediaKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_MEDIA_PAUSE))
            main.postDelayed({ if (audio.isMusicActive) takeFocus(); main.postDelayed(::whenQuiet, 1500) }, 1500)
        } else whenQuiet()
    }

    /** Players pause when another app takes the audio focus for good. */
    private fun takeFocus() {
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener({ }, main).build()
        focus = f
        audio.requestAudioFocus(f)
    }

    /** Only puts the volume back once nothing plays, or it would wake someone up. */
    private fun whenQuiet() {
        if (audio.isMusicActive) main.postDelayed(::whenQuiet, 5000) else leave()
    }

    fun leave() {
        sound?.stop()
        sound = null
        putBack()
        Sleep.end = 0
        Hub.prefs(this).edit().remove("sleepEnd").apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        Sleep.changed(this)
    }

    // Sleep sounds

    private fun keepsSound() = sound != null && Hub.prefs(this).getBoolean("soundAllNight", false)

    private fun updateSound() {
        val prefs = Hub.prefs(this)
        val kind = Sound.of(prefs.getString("sound", null))
        if (kind != sound?.kind) {
            sound?.stop()
            sound = if (kind == null) null else SoundPlayer(kind).also { it.start() }
        }
        sound?.volume = prefs.getInt("soundVolume", 20)
    }

    private val live = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "sound" || key == "soundVolume") if (Sleep.running && !(ending && !keepsSound())) updateSound()
    }

    // The notification every such service must have

    private fun show() {
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel("sleep", getString(R.string.sleep), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "sleep").setSmallIcon(R.drawable.ic_sleep).setOngoing(true)
            .setContentTitle(getString(R.string.sleep))
            .setContentText(Sleep.status(this))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.sleep_more), Sleep.pending(this, true)).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.sleep_stop), Sleep.pending(this, false)).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(2, n)
    }

    override fun onDestroy() {
        Sleep.service = null
        main.removeCallbacksAndMessages(null)
        Hub.prefs(this).unregisterOnSharedPreferenceChangeListener(live)
        unregisterReceiver(noisy)
        sound?.stop()
        focus?.let(audio::abandonAudioFocusRequest)
        wake?.let { if (it.isHeld) it.release() }
        Hub.remove(this)
        if (Sleep.running) { Sleep.end = 0; Sleep.changed(this) }
        super.onDestroy()
    }

    companion object {
        /** Clock time the music fades out, in the phone's own format. */
        fun until(c: Context): String =
            android.text.format.DateFormat.getTimeFormat(c).format(Date(System.currentTimeMillis() + Sleep.end - SystemClock.elapsedRealtime()))
    }
}

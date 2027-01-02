package app.offbeat

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ClipboardManager
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.os.Looper
import android.service.quicksettings.Tile
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.offbeat.bmap.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.time.Duration

/** The whole app against pretend buds: real screens, real packets, no Bluetooth. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun allow() { shadowOf(app).grantPermissions(android.Manifest.permission.BLUETOOTH_CONNECT) }

    private fun with(f: FakeBuds, name: String = "Bose QC Ultra Earbuds") = Hub.startWith(app, finder(f, name))

    private fun finder(f: FakeBuds, name: String = "Bose QC Ultra Earbuds") = object : Hub.Finder {
        override fun find() = Status.READY to Hub.Finder.Found(name) { push, closed -> Buds(Session(f.link, push, closed)).also { check(it.hello()) } }
    }

    private fun until(what: String, ms: Long = 8000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ok()) return
            assertTrue("timed out: $what, now ${Hub.ui.status} ${Hub.ui.buds?.noise} mode ${Hub.ui.buds?.mode}", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private fun open(): Activity = Robolectric.buildActivity(MainActivity::class.java).setup().get().also { until("connect") { Hub.ui.full }; until("drawn") { it.views().any { v -> v.contentDescription == "ember" } } }

    private fun View.all(): List<View> = listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()
    private fun Activity.views() = window.decorView.all()
    private fun Activity.texts() = views().filterIsInstance<TextView>().map { it.text.toString() }
    private fun Activity.tap(label: String) {
        val v = views().first { (it.contentDescription ?: (it as? TextView)?.text)?.toString() == label }
        generateSequence(v) { it.parent as? View }.first { it.isClickable }.performClick()
    }

    private fun shot(a: Activity, name: String) {
        val dir = System.getProperty("shots") ?: return
        val scroll = a.findViewById<ViewGroup>(android.R.id.content)!!.getChildAt(0) as ViewGroup
        val w = 1080
        val content = scroll.getChildAt(0)
        content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = maxOf(content.measuredHeight, 2338)
        scroll.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        scroll.layout(0, 0, w, h)
        draw(scroll, File(dir, "$name.png"))
    }

    private fun draw(v: View, to: File) {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        to.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun offOnNewerFirmwareAsksThenWorks() {
        val f = FakeBuds.newerScotty(); with(f)
        val a = open()
                a.tap("Off")
        until("question") { ShadowAlertDialog.getLatestDialog() != null && Hub.ui.pending == null }
        assertTrue(f.received.none { it.op == Op.SETGET && it.addr == A.MODE_CONFIG })
        val d = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(shadowOf(d).message.toString().contains("empty slot 3"))
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        until("off") { Hub.ui.buds?.noise == Noise.OFF && Hub.ui.pending == null }
        assertEquals(3, f.mode)
        until("lit") { a.views().first { it.contentDescription == "Off" }.isSelected }
        until("lit") { "Remove the Off mode from my buds" in a.texts() }
        a.tap("Ambient"); until("ambient") { Hub.ui.buds?.noise == Noise.AMBIENT }
        a.tap("Remove the Off mode from my buds"); until("removed") { Hub.ui.buds?.ourOff == null }
        assertTrue(Slot.parse(f.slots[3])!!.isEmpty)
    }

    @Test fun modelWithoutSwitchHasNoFakeOff() {
        val f = FakeBuds.qcEarbuds2(); with(f, "Bose QC Earbuds II")
        val a = open()
        assertTrue(a.texts().any { "ignore a real ANC off" in it })
        assertTrue(a.views().none { it.contentDescription == "Off" && (it as? ViewGroup)?.childCount == 2 })
        shot(a, "3-no-switch")
    }

    @Test fun secondGenShowsLevelAndPushes() {
        val f = FakeBuds.edith(); with(f, "Bose QC Ultra 2 Earbuds")
        val a = open()
        assertTrue("Noise cancelling level" in a.texts())
        f.send(Frame(A.LIVE, Op.STATUS, payload(4, 0, 0, 0, 1)))
        until("push") { Hub.ui.buds?.live?.cnc == 4 }
        until("shown") { a.views().any { it.contentDescription == "Noise cancelling level, 6" } }
        shot(a, "4-second-gen")
    }

    @Test fun changesFromTheScreenReachTheBuds() {
        val f = FakeBuds.scotty(); f.userMode(3, "Focus", 4); with(f)
        val a = open()
        a.tap("Focus"); until("mode") { f.mode == 3 && Hub.ui.buds?.mode == 3 && Hub.ui.canLevel }
        a.tap("Touch controls"); until("touch") { f.settings[1 to 34]!![0] == 0 }
        a.tap("Motion"); until("immersive") { f.spatial == 2 }
        a.tap("Two devices at once"); until("multipoint") { f.settings[1 to 10]!![0] == 6 }
        a.tap("Hold left bud"); until("list") { ShadowAlertDialog.getLatestDialog() != null }
        shadowOf(ShadowAlertDialog.getLatestDialog() as AlertDialog).clickOnItem(2)
        until("shortcut") { f.shortcuts[1][2] == 14 }
        until("shown") { "Nothing" in a.texts() }
    }

    @Test fun losingTheBudsAndTryingAgain() {
        val f = FakeBuds.scotty(); with(f)
        val a = open()
        f.drop()
        until("lost") { Hub.ui.status == Status.NOT_CONNECTED }
        shot(a, "5-lost")
        Hub.finder = finder(FakeBuds.scotty())
        a.tap("Try again"); until("back") { Hub.ui.full }
    }

    @Test fun checkScreenIsReadyToSend() {
        val f = FakeBuds.scotty(); f.userMode(4, "Myown", 4); with(f)
        val a = Robolectric.buildActivity(CheckActivity::class.java).setup().get()
        until("report", 15000) { a.texts().any { "Off way: NONE" in it } }
        a.tap("Copy")
        val clip = app.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip, "firmware 4.9.32" in clip); assertFalse("Myown" in clip)
        shot(a, "6-check")
        System.getProperty("shots")?.let { File(it, "report.txt").writeText(clip) }
    }

    @Test fun tileSwitchesBothWays() {
        val f = FakeBuds.newerScotty(); f.slots[3] = f.record(3, 0, "Off", true, 0, 0, 0); f.mode = 1; with(f)
        Hub.prefs(app).edit().putString("lastNoise", "AMBIENT").putString("quietest", "OFF").apply()
        val t = Robolectric.buildService(OffTile::class.java).create().get()
        t.onClick(); until("off") { f.mode == 3 && t.qsTile.state == Tile.STATE_ACTIVE }
        t.onClick(); until("back to ambient") { f.mode == 1 && t.qsTile.state == Tile.STATE_INACTIVE }
    }

    @Test fun startsWithAncOffWhenAsked() {
        val f = FakeBuds.newerScotty(); f.slots[3] = f.record(3, 0, "Off", true, 0, 0, 0); with(f)
        val d = app.getSystemService(BluetoothManager::class.java)!!.adapter.getRemoteDevice("00:11:22:33:44:55")
        val connected = Intent(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            .putExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, d)
        val prefs = Hub.prefs(app).edit().putString("address", d.address)
        prefs.putString("startMode", "none").apply()
        ConnectedReceiver().onReceive(app, connected)
        assertNull("off by default", shadowOf(app).nextStartedService)
        prefs.putString("startMode", Hub.QUIETEST).apply()
        ConnectedReceiver().onReceive(app, connected)
        assertNotNull(shadowOf(app).nextStartedService)
        val c = Robolectric.buildService(DoService::class.java, Intent().putExtra("do", Do.START_MODE)).create().startCommand(0, 1)
        assertEquals("waits for the buds to settle", 0, f.received.size)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        until("off") { f.mode == 3 && shadowOf(c.get()).isStoppedBySelf }
    }

    @Test @Config(qualifiers = "es-w411dp-h891dp-420dpi") fun spanish() {
        with(FakeBuds.scotty()); val a = open()
        assertTrue("Control de ruido" in a.texts())
        shot(a, "7-spanish")
        assertNull(ShadowToast.getLatestToast())
    }

    @Test fun firstGenHalfway() {
        val f = FakeBuds.scotty(); with(f)
        val a = open()
        assertTrue(a.texts().any { "ignore a real ANC off" in it }); assertTrue("Leave as is" in a.texts())
        assertTrue(a.views().any { it is Ring && it.contentDescription.startsWith("Left") }); assertTrue("no ring that can only show a dash", a.views().none { it is Ring && it.contentDescription.startsWith("Case") })
        shot(a, "1-connected")
        a.tap("Halfway")
        until("question") { ShadowAlertDialog.getLatestDialog() != null && Hub.ui.pending == null }
        assertTrue(f.received.none { it.op == Op.SETGET && it.addr == A.MODE_CONFIG })
        (ShadowAlertDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        until("halfway") { Hub.ui.buds?.noise == Noise.HALF && Hub.ui.canLevel && Hub.ui.pending == null }
        until("level") { a.views().any { it.contentDescription == "Noise cancelling level, 5" } }
        assertTrue(a.texts().any { "Not a real Off" in it })
        shot(a, "2-halfway")
        // The slider goes all the way to the buds, and stays where it was put.
        fun slide(v: Int) {
            val s = a.views().first { it is Slide && it.contentDescription.startsWith("Noise cancelling level") }
            val x = (12 + (s.width / 2.625f - 24) * v / 10) * 2.625f
            for (e in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) s.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, e, x, 20f, 0))
        }
        slide(8); until("level 8") { f.slots[3][42] == 2 && f.mode == 3 && Hub.ui.buds?.cnc?.step == 2 && Hub.ui.pending == null }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10); if (it > 5) assertTrue(a.views().any { v -> v.contentDescription == "Noise cancelling level, 8" }) }
        until("line") { "On now: Halfway, level 8" in a.texts() }
        a.tap("ANC"); until("anc") { f.mode == 0 && Hub.ui.pending == null }
        slide(3); until("straight to halfway") { f.mode == 3 && f.slots[3][42] == 7 && Hub.ui.pending == null }
        until("line") { "On now: Halfway, level 3" in a.texts() }

        val t = Robolectric.buildService(OffTile::class.java).create().get()
        t.onClick(); until("back") { f.mode == 0 && t.qsTile.state == Tile.STATE_INACTIVE && Hub.ui.buds?.noise == Noise.ANC && Hub.ui.pending == null }
        t.onClick(); until("halfway again") { f.mode == 3 && t.qsTile.state == Tile.STATE_ACTIVE }
        assertEquals("Halfway ANC", t.qsTile.label.toString())
        a.tap("Remove the halfway mode from my buds"); until("removed") { Hub.ui.buds?.ourHalf == null }
        assertTrue(Slot.parse(f.slots[3])!!.isEmpty)
    }

    @Test fun oddAnswersNeverCloseTheApp() {
        val r = java.util.Random(3)
        repeat(12) {
            with(FakeBuds(firmware = if (it % 2 == 0) "4.9.32" else "4.10", garble = { a -> if (a.addr == A.PRODUCT || r.nextInt(3) > 0) a else Frame(a.addr, a.op, IntArray(r.nextInt(60)) { r.nextInt(256) }) }))
            val a = Robolectric.buildActivity(MainActivity::class.java).setup()
            until("settled", 30000) { Hub.ui.full || Hub.ui.status == Status.NO_ANSWER }
            shadowOf(Looper.getMainLooper()).idle(); shot(a.get(), "z-odd"); a.pause().stop().destroy()
        }
    }

    @Test fun crashesCanBeCopied() {
        val text = Crash.describe(app, "main", IllegalStateException("no 04:52:C7:AA:BB:CC", RuntimeException("why")))
        assertTrue(text, "Offbeat 0." in text && "IllegalStateException" in text && "why" in text); assertFalse("AA:BB" in text)
        File(app.filesDir, "crash.txt").writeText(text)
        val m = Robolectric.buildActivity(MainActivity::class.java).create().get()
        assertTrue(m.isFinishing)
        assertEquals(CrashActivity::class.java.name, shadowOf(m).nextStartedActivity.component!!.className)
        val a = Robolectric.buildActivity(CrashActivity::class.java).setup().get()
        shot(a, "8-crash")
        a.tap("Copy")
        assertEquals(text, app.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0).text.toString())
        assertNull("shown once", Crash.last(app))
    }

    private val audio get() = app.getSystemService(AudioManager::class.java)!!
    private fun volume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    private fun later(s: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(s))

    private fun sleeping(minutes: Int = 30, set: android.content.SharedPreferences.Editor.() -> Unit = {}): org.robolectric.android.controller.ServiceController<SleepService> {
        Hub.prefs(app).edit().putInt("sleepLevel", 3).apply { set() }.apply()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        shadowOf(audio).setIsMusicActive(true)
        return Robolectric.buildService(SleepService::class.java, Intent().putExtra("minutes", minutes)).create().startCommand(0, 1)
    }

    private fun withHalfway() = FakeBuds.scotty().also { it.slots[3] = it.record(3, 0, "Halfway", true, 5, 0, 1); with(it) }

    @Test fun sleepLowersAncThenFadesPausesAndPutsTheVolumeBack() {
        val f = withHalfway()
        val c = sleeping()
        until("level") { f.mode == 3 && f.slots[3][42] == 7 }
        later(28 * 60); assertEquals("nothing until the last minute", 10, volume()); assertTrue(Sleep.running)
        later(90); val mid = volume(); assertTrue("$mid", mid in 3..7)
        later(28); assertTrue(volume() in 0..1); assertTrue(shadowOf(audio).dispatchedMediaKeyEvents.isEmpty())
        later(4)
        assertEquals(listOf(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE), shadowOf(audio).dispatchedMediaKeyEvents.map { it.keyCode })
        assertEquals("stays silent while the player still plays", 0, volume())
        later(20); assertEquals(0, volume()); assertNotNull("asked for the focus instead", shadowOf(audio).lastAudioFocusRequest)
        shadowOf(audio).setIsMusicActive(false); later(6)
        assertEquals(10, volume()); assertFalse(Sleep.running); assertTrue(shadowOf(c.get()).isStoppedBySelf)
        assertTrue("the equalizer is theirs", f.received.none { it.addr == A.EQ && it.op != Op.GET }); assertEquals(listOf(10, 10, 10), f.eq.toList())
        c.destroy()
    }

    @Test fun turningItUpDuringTheFadeMeansStillAwake() {
        withHalfway(); val c = sleeping(10)
        later(9 * 60 + 40); assertTrue(volume() < 8)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 9, 0); later(30)
        assertEquals(9, volume()); assertTrue(Sleep.running)
        later(9 * 60 + 50); assertTrue(volume() < 9)
        Sleep.more(); assertEquals("fifteen more, at the old volume", 9, volume()); later(14 * 60); assertEquals(9, volume())
        later(90); assertTrue(volume() < 9)
        Sleep.stop()
        assertEquals("back to where they left it", 9, volume()); assertFalse(Sleep.running)
        c.destroy()
    }

    @Test fun sleepSoundCanStayOnAllNight() {
        withHalfway(); val c = sleeping(5) { putString("sound", "brown").putBoolean("soundAllNight", true) }
        later(6 * 60)
        assertEquals("the sound is not faded", 10, volume()); assertTrue(Sleep.running)
        assertNotNull(shadowOf(audio).lastAudioFocusRequest)
        assertEquals("Music is paused, the sound stays on", Sleep.status(app))
        // Out of reach: nothing may end up on the speaker.
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); later(1)
        assertFalse(Sleep.running); c.destroy()
    }

    @Test fun aRestartInTheMiddleOfAFadePutsTheVolumeBack() {
        with(FakeBuds.scotty()); audio.setStreamVolume(AudioManager.STREAM_MUSIC, 2, 0)
        Hub.prefs(app).edit().putInt("sleepVolume", 11).putLong("sleepEnd", 5).apply()
        Sleep.recover(app)
        assertEquals(11, volume()); assertEquals(-1, Hub.prefs(app).getInt("sleepVolume", -1))
    }

    @Test fun sleepOnTheScreen() {
        val f = FakeBuds.scotty(); with(f); val a = open()
        a.tap("Start sleep")
        assertEquals(SleepService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        val c = sleeping(30) { putString("sound", "rain") }
        // Halfway has to be saved first, and that still asks.
        until("question") { ShadowAlertDialog.getLatestDialog() != null }
        (ShadowAlertDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        until("sleep level") { f.mode == 3 && f.slots[3][42] == 7 && Hub.ui.pending == null }
        assertTrue(a.texts().any { it.startsWith("Music fades out at") }); assertTrue(a.views().any { it is Pup })
        shot(a, "9-sleep")
        val pup = a.views().first { it is Pup }
        repeat(4) { pup.performClick() }; assertNull(ShadowDialog.getLatestDialog().takeIf { it !is AlertDialog })
        pup.performClick(); val shown = ShadowDialog.getLatestDialog().takeIf { it !is AlertDialog && it.isShowing }
        assertEquals("a photo only in builds that have one", Pal.photo(app) != null, shown != null)
        later(1); shot(a, "11-hearts")
        shown?.let { d ->
            assertTrue("the photo is on screen", d.window!!.decorView.width > 0)
            System.getProperty("shots")?.let { dir -> draw(d.window!!.decorView, File(dir, "12-pal.png")) }
            d.dismiss()
        }
        a.tap("Pink"); assertEquals("pink", Hub.prefs(app).getString("sound", null))
        c.withIntent(Intent().setAction("stop")).startCommand(0, 2); c.destroy()
        until("card") { "Start sleep" in a.texts() }
        // The level for daytime is its own.
        a.tap("Halfway"); until("daytime level") { f.slots[3][42] == 5 }
    }

    @Test fun startModeIsPickedOnTheScreen() {
        val f = FakeBuds.scotty(); f.userMode(4, "Myown", 3); with(f); val a = open()
        a.tap("When my buds connect"); until("list") { ShadowAlertDialog.getLatestDialog() != null }
        val d = shadowOf(ShadowAlertDialog.getLatestDialog() as AlertDialog)
        assertEquals(listOf("Leave as is", "Halfway", "ANC", "Ambient", "Immersion", "Myown"), d.items.map { it.toString() })
        d.clickOnItem(5); assertEquals("slot 4", Hub.startMode(app))
        val c = Robolectric.buildService(DoService::class.java, Intent().putExtra("do", Do.START_MODE)).create().startCommand(0, 1)
        later(5); until("own mode") { f.mode == 4 }; c.destroy()
    }

    @Test fun otherAppsOnlyWhenAllowedAndOnlyTheList() {
        val f = FakeBuds.scotty(); with(f); val a = open()
        assertFalse(Do.otherAppsAllowed(app))
        a.tap("Let other apps trigger Offbeat"); assertTrue(Do.otherAppsAllowed(app))
        fun send(what: String) = DoReceiver().onReceive(app, Intent(Do.ACTION).putExtra("do", what))
        while (shadowOf(app).nextStartedService != null) Unit
        send("ambient"); assertEquals("ambient", shadowOf(app).nextStartedService.getStringExtra("do"))
        send("sleep"); assertEquals(SleepService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        send(Do.START_MODE); send("reset"); assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun widgetAndLowBattery() {
        val w = Widget.views(app).apply(app, android.widget.FrameLayout(app))
        assertEquals(listOf("Sleep", "Halfway", "ANC", "Ambient"), w.all().filterIsInstance<TextView>().map { it.text.toString() })
        System.getProperty("shots")?.let {
            w.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)); w.layout(0, 0, 900, 200)
            val b = Bitmap.createBitmap(900, 200, Bitmap.Config.ARGB_8888); w.draw(Canvas(b)); File(it, "10-widget.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 100, o) }
        }
        LowBattery.warn(app, 15)
        val n = shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications.last()
        assertEquals("Your buds are at 15%", shadowOf(n).contentTitle)
    }

    @Test fun soundsAreCleanAndSteady() {
        for (k in Sound.entries) {
            val src = k.source(44100, 42); val x = FloatArray(44100 * 6) { src() }
            val rms = kotlin.math.sqrt(x.fold(0.0) { a, v -> a + v * v } / x.size)
            assertTrue("$k rms $rms", rms in 0.08..0.3); assertTrue("$k peak ${x.max()}", x.all { kotlin.math.abs(it) < 1.0f })
            val dc = x.average(); assertTrue("$k dc $dc", kotlin.math.abs(dc) < 0.03)
        }
        assertTrue("starts quiet", SoundPlayer(Sound.BROWN).gain() < 0.05f)
    }
}

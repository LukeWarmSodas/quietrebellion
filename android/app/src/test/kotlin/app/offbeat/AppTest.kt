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

    private fun open(): Activity = Robolectric.buildActivity(MainActivity::class.java).setup().get().also { until("connect") { Hub.ui.full } }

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
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        scroll.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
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
        assertFalse("Start with ANC off" in a.texts())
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
        prefs.putBoolean("autoOff", false).apply()
        AutoOffReceiver().onReceive(app, connected)
        assertNull("off by default", shadowOf(app).nextStartedService)
        prefs.putBoolean("autoOff", true).apply()
        AutoOffReceiver().onReceive(app, connected)
        assertNotNull(shadowOf(app).nextStartedService)
        val c = Robolectric.buildService(AutoOffService::class.java).create()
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
        assertTrue(a.texts().any { "ignore a real ANC off" in it }); assertFalse("Start with ANC off" in a.texts())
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
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10); assertTrue(a.views().any { it.contentDescription == "Noise cancelling level, 8" }) }
        until("line") { "On now: Halfway, level 8" in a.texts() }
        a.tap("ANC"); until("anc") { f.mode == 0 && Hub.ui.pending == null }
        slide(3); until("straight to halfway") { f.mode == 3 && f.slots[3][42] == 7 && Hub.ui.pending == null }
        until("line") { "On now: Halfway, level 3" in a.texts() }

        val t = Robolectric.buildService(OffTile::class.java).create().get()
        t.onClick(); until("back") { f.mode == 0 && t.qsTile.state == Tile.STATE_INACTIVE }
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
}

package app.offbeat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.offbeat.bmap.Buds
import app.offbeat.bmap.BudsException
import app.offbeat.bmap.BudsState
import app.offbeat.bmap.Frame
import app.offbeat.bmap.NeedsMode
import app.offbeat.bmap.NoFreeSlot
import app.offbeat.bmap.Noise
import app.offbeat.bmap.NotConfirmed
import java.util.concurrent.Executors

enum class Status { NO_PERMISSION, BT_OFF, NONE_PAIRED, NOT_CONNECTED, CONNECTING, READY, NO_ANSWER }

enum class Problem { NO_FREE_SLOT, NOT_CONFIRMED, REFUSED, LOST }

data class Ui(
    val status: Status = Status.CONNECTING,
    val name: String = "",
    val buds: BudsState? = null,
    val canLevel: Boolean = false,
    /** The rest of the settings has been read too. */
    val full: Boolean = false,
    /** Tapped, and not confirmed by the buds yet. */
    val pending: Noise? = null,
    val pendingMode: Int? = null,
)

/**
 * Owns the one connection to the buds. The screen, the tile and "start with ANC off" all go through
 * here, and all Bluetooth work runs on one background thread.
 */
@SuppressLint("StaticFieldLeak") // application context only
object Hub {
    const val QUIETEST = "quietest"
    const val SLEEP_LEVEL = 2

    interface Listener {
        fun onUi(ui: Ui)
        fun onProblem(p: Problem, detail: String) {}
        fun onNeedsMode(kind: Noise, slot: Int) {}
    }

    /** Swapped for pretend buds in tests. */
    interface Finder {
        class Found(val name: String, val open: (push: (Frame) -> Unit, closed: () -> Unit) -> Buds)

        /** Returns a status when there is nothing to open. */
        fun find(): Pair<Status, Found?>
    }

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "buds").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()
    private lateinit var context: Context
    lateinit var finder: Finder
    private var buds: Buds? = null

    @Volatile var ui = Ui()
        private set

    fun init(c: Context) {
        if (::context.isInitialized) return
        context = c.applicationContext
        if (!::finder.isInitialized) finder = PhoneFinder(context)
    }

    /** Tests start over with their own buds. */
    fun startWith(c: Context, f: Finder) {
        context = c.applicationContext
        finder = f
        buds = null
        listeners.clear()
        ui = Ui()
    }

    fun prefs(c: Context) = c.getSharedPreferences("offbeat", Context.MODE_PRIVATE)!!

    fun allowed(c: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // Listeners live on the main thread.

    fun add(l: Listener) {
        main.removeCallbacks(closeLater)
        listeners += l
        l.onUi(ui)
    }

    /** The link is given up shortly after nobody looks, so the Bose app and other phones can use it. */
    fun remove(l: Listener) {
        listeners -= l
        if (listeners.isEmpty()) main.postDelayed(closeLater, 15_000)
    }

    private val closeLater = Runnable { if (listeners.isEmpty()) disconnect() }

    private fun publish(next: Ui) {
        ui = next
        next.buds?.let { prefs(context).edit().putString("lastNoise", it.noise.name).putString("quietest", it.quietest?.name).apply() }
        main.post { listeners.toList().forEach { it.onUi(ui) } }
    }

    private fun problem(p: Problem, detail: String) {
        Log.w(TAG, "$p $detail")
        main.post { listeners.toList().forEach { it.onProblem(p, detail) } }
    }

    fun connect() = worker.execute { connectNow() }

    fun disconnect() = worker.execute {
        buds?.close()
        buds = null
    }

    /** Worker thread only. */
    private fun connectNow(): Buds? {
        buds?.let { if (it.isOpen) return it }
        buds = null
        val (status, found) = try {
            finder.find()
        } catch (e: RuntimeException) {
            Log.w(TAG, "find", e)
            Status.NOT_CONNECTED to null
        }
        if (found == null) {
            publish(Ui(status))
            return null
        }
        publish(Ui(Status.CONNECTING, found.name))
        var self: Buds? = null
        return try {
            val b = found.open(
                { f ->
                    // Runs on the reader. A push in a layout nobody has seen is skipped, not fatal.
                    try {
                        self?.let { if (it.onPush(f)) refresh(it) }
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "push $f", e)
                    }
                },
                { self?.let(::lost) },
            )
            self = b
            b.loadNoise()
            buds = b
            publish(Ui(Status.READY, found.name, b.state, b.canSetLevel))
            // Noise control works by now, so a setting these buds don't answer for must not end it.
            runCatching { b.loadRest() }.onFailure { Log.w(TAG, "settings: ${it.message}") }
            runCatching { b.subscribe() }.onFailure { Log.w(TAG, "subscribe: ${it.message}") }
            check(b.isOpen) { "closed while reading settings" }
            publish(Ui(Status.READY, found.name, b.state, b.canSetLevel, full = true))
            b
        } catch (e: Exception) {
            Log.w(TAG, "connect: ${e.message}")
            self?.close()
            buds = null
            publish(Ui(Status.NO_ANSWER, found.name))
            null
        }
    }

    private fun refresh(b: Buds) {
        if (ui.status == Status.READY && ui.pending == null) publish(ui.copy(buds = b.state, canLevel = b.canSetLevel))
    }

    private fun lost(b: Buds) = worker.execute {
        if (buds === b) {
            buds = null
            publish(Ui(Status.NOT_CONNECTED, ui.name))
        }
    }

    /** Runs a change on the buds, connecting first when needed, and shows what they report after it. */
    fun change(pending: Noise? = null, pendingMode: Int? = null, done: (Boolean) -> Unit = {}, block: (Buds) -> Unit) {
        // Shown at once, also while the buds are still busy with something else.
        if (ui.status == Status.READY && (pending != null || pendingMode != null)) publish(ui.copy(pending = pending, pendingMode = pendingMode))
        worker.execute { changeNow(done, block) }
    }

    private fun changeNow(done: (Boolean) -> Unit, block: (Buds) -> Unit) {
        val b = connectNow()
        var ok = false
        if (b != null) {
            b.announce = prefs(context).getBoolean("announce", false)
            try {
                block(b)
                ok = true
            } catch (e: NeedsMode) {
                main.post { listeners.toList().forEach { it.onNeedsMode(e.kind, e.slot) } }
            } catch (_: NoFreeSlot) {
                problem(Problem.NO_FREE_SLOT, "")
            } catch (e: NotConfirmed) {
                problem(Problem.NOT_CONFIRMED, e.message.orEmpty())
            } catch (e: Exception) {
                problem(if (b.isOpen) Problem.REFUSED else Problem.LOST, e.message.orEmpty())
            }
            if (b.isOpen) publish(ui.copy(buds = b.state, canLevel = b.canSetLevel, pending = null, pendingMode = null))
        }
        val result = ok
        main.post {
            done(result)
            if (listeners.isEmpty()) main.postDelayed(closeLater, 15_000)
        }
    }

    fun setNoise(n: Noise, mayCreate: Boolean = false, done: (Boolean) -> Unit = {}) =
        change(n, done = done) { apply(it, n, mayCreate) }

    /** Halfway goes to the level picked on the main screen, also after sleep used another one. */
    private fun apply(b: Buds, n: Noise, mayCreate: Boolean = false) {
        if (n == Noise.HALF) b.quietAt(prefs(context).getInt("halfLevel", 5), mayCreate) else b.setNoise(n, mayCreate)
    }

    fun setSleepLevel(mayCreate: Boolean = false, done: (Boolean) -> Unit = {}) = change(done = done) { it.quietAt(prefs(context).getInt("sleepLevel", SLEEP_LEVEL), mayCreate) }

    /** What to switch to when the buds connect: nothing, a [Noise] name, or "slot N" for a mode of the user's own. */
    fun startMode(c: Context): String? = prefs(c).run { getString("startMode", null) ?: if (getBoolean("autoOff", false)) QUIETEST else null }?.takeIf { it != "none" }

    fun runStartMode(done: (Boolean) -> Unit) {
        val m = startMode(context) ?: return done(true)
        when {
            m == QUIETEST -> setQuietest(done)
            m.startsWith("slot ") -> change(done = done) { it.setMode(m.substringAfter(' ').toInt()) }
            else -> setNoise(Noise.valueOf(m), done = done)
        }
    }

    fun setMode(slot: Int) = change(pendingMode = slot) { it.setMode(slot) }

    /** Off, or halfway on buds without a real Off. For the tile and the automatic start. */
    fun setQuietest(done: (Boolean) -> Unit) = change(done = done) { apply(it, it.state.quietest ?: throw BudsException("no quiet mode")) }

    /** Whether that is on, as far as the last connection knew. */
    fun isQuietest(c: Context): Boolean = prefs(c).getString("lastNoise", null).let { it != null && it == prefs(c).getString("quietest", "OFF") }

    fun isHalfway(c: Context): Boolean = prefs(c).getString("quietest", null) == Noise.HALF.name

    /** The check screen's text, or null when the buds can't be reached. */
    fun report(done: (String?) -> Unit) = worker.execute {
        val text = runCatching {
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            connectNow()?.report("version $version", "Android ${Build.VERSION.RELEASE}")
        }.getOrNull()
        main.post { done(text) }
    }
}

private class PhoneFinder(private val c: Context) : Hub.Finder {
    @SuppressLint("MissingPermission")
    override fun find(): Pair<Status, Hub.Finder.Found?> {
        if (!Hub.allowed(c)) return Status.NO_PERMISSION to null
        val adapter = Bluetooth.adapter(c)
        if (adapter?.isEnabled != true) return Status.BT_OFF to null
        val prefs = Hub.prefs(c)
        val picked = prefs.getString("address", null)
        val device = adapter.bondedDevices.orEmpty().firstOrNull { it.address == picked }
            ?: Bluetooth.paired(adapter).firstOrNull()
            ?: return Status.NONE_PAIRED to null
        // Opening a channel to buds that are elsewhere would pull them away from the other device.
        if (!Bluetooth.isConnected(device)) return Status.NOT_CONNECTED to null
        return Status.READY to Hub.Finder.Found(device.name ?: "Bose") { push, closed ->
            val (buds, channel) = Bluetooth.open(device, prefs.getInt("channel", 0), push, closed)
            prefs.edit().putInt("channel", channel).putString("address", device.address).apply()
            buds
        }
    }
}

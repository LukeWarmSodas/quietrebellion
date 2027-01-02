package app.offbeat.bmap

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The two ends of an open connection. Bluetooth on the phone, a pipe in the tests. */
class Link(val input: InputStream, val output: OutputStream, private val closer: Closeable) : Closeable {
    override fun close() = closer.close()
}

/**
 * The only commands that may leave this app. Firmware, pairing, device keys, factory reset and
 * the blocks behind Bose's login are not on it, and neither is plain SET.
 */
object Allowed {
    private val setGet = setOf(
        A.CNC, A.EQ, A.BUTTONS, A.MULTIPOINT, A.SELF_VOICE, A.IN_EAR, A.AUTO_PAUSE, A.AUTO_ANSWER, A.AUTO_AWARE,
        A.TOUCH, A.SPATIAL, A.NOTIFY, A.REMEMBER_MODE, A.MODE_CONFIG, A.FAVORITES, A.LIVE,
    )
    private val get = setGet + setOf(
        A.PRODUCT, A.BLOCKS, A.FIRMWARE, A.MODEL_NAME, A.PROMPTS, A.BATTERY, A.MODE_CAPS, A.MODE,
    )

    fun check(f: Frame) = when (f.op) {
        Op.GET -> f.addr in get
        Op.SETGET -> f.addr in setGet
        // Reset without a slot number is not sent: it must name the one mode to clear.
        Op.START -> (f.addr == A.MODE && f.payload.size == 2) || (f.addr == A.MODE_RESET && f.payload.size == 1)
        else -> false
    }
}

class BudsException(message: String) : IOException(message)

/** Request and reply over a [Link]. Frames nobody asked for go to [onPush]. */
class Session(private val link: Link, private val onPush: (Frame) -> Unit = {}, private val onClosed: () -> Unit = {}) : Closeable {
    private class Waiter(val request: Frame) {
        val replies = LinkedBlockingQueue<Frame>()

        fun wants(f: Frame): Boolean {
            if (f.addr != request.addr) return false
            if (f.isError) return true
            return when (request.op) {
                Op.START -> f.op == Op.RESULT || f.op == Op.PROCESSING
                // Several slots can be pushed at once, so a slot must be the one that was asked for.
                else -> f.op == Op.STATUS && (f.addr != A.MODE_CONFIG || f.payload.firstOrNull() == request.payload.firstOrNull())
            }
        }
    }

    @Volatile private var waiter: Waiter? = null
    @Volatile var isOpen = true
        private set

    /** What was written and what came back, for the check screen. No names, serials or addresses pass here. */
    val writes = ArrayDeque<String>()

    private val reader = Thread({ readLoop() }, "buds-reader").apply { isDaemon = true; start() }

    private fun readLoop() {
        val parser = FrameParser()
        val buf = ByteArray(1024)
        try {
            while (true) {
                val n = link.input.read(buf)
                if (n < 0) break
                for (f in parser.feed(buf, n)) {
                    val w = waiter
                    if (w != null && w.wants(f)) w.replies.put(f) else onPush(f)
                }
            }
        } catch (_: IOException) {
            // The buds left or we closed the link. Both end here.
        }
        val wasOpen = isOpen
        isOpen = false
        if (wasOpen) onClosed()
    }

    /** All replies to one request: the first within [timeoutMs], then more until [quietMs] of silence. */
    @Synchronized
    fun requestAll(f: Frame, timeoutMs: Long = 2000, quietMs: Long = 0): List<Frame> {
        check(Allowed.check(f)) { "not an allowed command: $f" }
        if (!isOpen) throw BudsException("closed")
        val w = Waiter(f)
        waiter = w
        try {
            link.output.write(f.encode())
            link.output.flush()
            val out = mutableListOf<Frame>()
            var end = System.nanoTime() + timeoutMs * 1_000_000
            while (true) {
                val left = end - System.nanoTime()
                val r = (if (left > 0) w.replies.poll(left, TimeUnit.NANOSECONDS) else null) ?: break
                out += r
                if (r.op == Op.PROCESSING) continue
                if (quietMs == 0L || r.isError) break
                end = System.nanoTime() + quietMs * 1_000_000
            }
            if (f.op != Op.GET) log(f, out)
            return out
        } finally {
            waiter = null
        }
    }

    fun request(f: Frame, timeoutMs: Long = 2000): Frame =
        requestAll(f, timeoutMs).lastOrNull() ?: throw BudsException("no answer to $f")

    /** null when the buds refuse or do not know the address. */
    fun get(a: Addr, vararg args: Int): IntArray? =
        requestAll(Frame(a, Op.GET, args)).lastOrNull()?.takeIf { it.op == Op.STATUS }?.payload

    fun set(a: Addr, p: IntArray): IntArray {
        val r = request(Frame(a, Op.SETGET, p))
        if (r.isError) throw BudsException("$a ${errorName(r.errorCode)}")
        return r.payload
    }

    fun start(a: Addr, p: IntArray) {
        val r = request(Frame(a, Op.START, p))
        if (r.isError) throw BudsException("$a ${errorName(r.errorCode)}")
    }

    private fun log(f: Frame, replies: List<Frame>) = synchronized(writes) {
        val back = replies.joinToString(" | ") { "${Op.name(it.op)} ${it.hex()}" }.ifEmpty { "no answer" }
        writes.addLast("$f -> $back")
        while (writes.size > 40) writes.removeFirst()
    }

    override fun close() {
        isOpen = false
        try { link.close() } catch (_: IOException) { }
    }
}

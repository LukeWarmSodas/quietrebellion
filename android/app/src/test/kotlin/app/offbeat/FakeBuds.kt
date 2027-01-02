package app.offbeat

import app.offbeat.bmap.*
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Pretend buds on the other end of a pipe. They answer the way the notes and captures say the
 * real ones do, including what they refuse. They prove the app's logic, not the real hardware.
 */
class FakeBuds(
    val product: Int = 0x4072,
    val recordSize: Int = 48,
    presets: Int = 3,
    custom: Int = 7,
    /** [31.2] flags, or null when it is not answered. Bit 5 is the ANC switch. */
    val capsFlags: Int? = 0x37,
    val hasLive: Boolean = false,
    /** Buds that take the write but keep ANC on in the saved mode. */
    val ignoresAnc: Boolean = false,
    /** Real 1st gen earbuds: the ANC byte is 0 in every mode, whatever was written. */
    val noAncByte: Boolean = false,
    /** Buds that only load a changed mode when it is picked from another one. */
    val lazy: Boolean = false,
    val cncFlags: Int = 3,
    /** 1st gen buds report byte 4 as 0 for every slot. */
    val inUseByte: Boolean = false,
    val chop: Int = 0,
    val rightOnly: Boolean = false,
    val firmware: String = "4.9.32+gde62a9b",
    /** Changes an answer before it goes out, for layouts nobody has seen. */
    val garble: (Frame) -> Frame = { it },
) {
    private val toApp = PipedOutputStream()
    private val fromApp = PipedOutputStream()
    private val appIn = PipedInputStream(toApp, 65536)
    private val budsIn = PipedInputStream(fromApp, 65536)
    val link = Link(appIn, fromApp) { runCatching { fromApp.close() }; runCatching { toApp.close() } }

    val slots = Array(presets + custom) { i ->
        when {
            i == 0 -> record(0, 1, "Quiet", false, 0, 0, 1)
            i == 1 -> record(1, 2, "Aware", false, 10, 0, 1)
            i == 2 && presets > 2 -> record(2, 0x22, "Immersion", false, 0, 2, 1)
            i == 3 && presets > 3 -> record(3, 0x24, "Cinema", false, 0, 1, 1)
            else -> record(i, 0, "None", true, 10, 0, 1)
        }
    }
    var mode = 0
        set(v) { field = v; if (!lazy) step = slots.getOrNull(v)?.get(42) ?: 5 }
    private var step = 0
    val live = intArrayOf(0, 0, 0, 0, 1)
    var spatial = 0
    val eq = intArrayOf(10, 10, 10)
    var cncOn = cncFlags and 1
    var favorites = 0b111
    val settings = mutableMapOf(1 to 16 to intArrayOf(0x0F, 0x07), 1 to 34 to intArrayOf(1), 1 to 11 to intArrayOf(1, 2, 15), 1 to 10 to intArrayOf(7), 31 to 5 to intArrayOf(0))
    val shortcuts = mutableListOf(intArrayOf(3, 9, 17, 0, 0x0B, 0x40, 2), intArrayOf(4, 9, 19, 0, 0x0B, 0x40, 2))
    val received = CopyOnWriteArrayList<Frame>()

    fun record(i: Int, id: Int, name: String, editable: Boolean, level: Int, spatial: Int, anc: Int): IntArray {
        val r = IntArray(recordSize)
        r[0] = i; r[2] = id; r[3] = if (editable) 1 else 0
        r[4] = if (inUseByte && editable && name != "None") 1 else 0
        name.toByteArray().forEachIndexed { k, b -> r[6 + k] = b.toInt() and 0xFF }
        r[42] = level
        if (recordSize >= 45) r[44] = spatial
        if (recordSize >= 48) r[47] = if (noAncByte) 0 else anc
        if (noAncByte) { r[41] = if (editable) 5 else if (level == 10) 2 else 0; r[45] = r[3] }
        return r
    }

    fun userMode(i: Int, name: String, level: Int, id: Int = 0x0D) { slots[i] = record(i, id, name, true, level, 0, 1) }

    private val thread = Thread {
        val p = FrameParser(); val b = ByteArray(1024)
        try {
            while (true) { val n = budsIn.read(b); if (n < 0) break; p.feed(b, n).forEach(::handle) }
        } catch (_: java.io.IOException) { }
    }.apply { isDaemon = true; start() }

    fun send(f: Frame) = synchronized(toApp) {
        val e = garble(f).encode()
        if (chop > 0) e.toList().chunked(chop).forEach { toApp.write(it.toByteArray()); toApp.flush() }
        else { toApp.write(e); toApp.flush() }
    }

    fun drop() { toApp.close() }

    private fun status(a: Addr, vararg p: Int) = send(Frame(a, Op.STATUS, p))
    private fun error(a: Addr, code: Int) = send(Frame(a, Op.ERROR, intArrayOf(code)))

    private fun handle(f: Frame) {
        received += f
        val a = f.addr; val p = f.payload
        val key = a.block to a.function
        when {
            a == A.PRODUCT -> status(a, product shr 8, product and 255, 1)
            a == A.FIRMWARE -> status(a, *firmware.map { it.code }.toIntArray())
            a == A.MODEL_NAME -> status(a, *"Bose QC Ultra Earbuds".map { it.code }.toIntArray())
            a == A.BLOCKS -> status(a, 0x87, 0xCC, 0x23, 0xFF)
            a == A.BATTERY && rightOnly -> status(a, 90, 255, 255, 1, 90, 255, 255, 4)
            a == A.BATTERY && noAncByte -> status(a, 100, 255, 255, 1, 100, 255, 255, 2, 100, 255, 255, 4)
            a == A.BATTERY -> status(a, 80, 255, 255, 1, 90, 255, 255, 2, 80, 255, 255, 4, 60, 255, 255, 3)
            a == A.NOTIFY -> status(a, p[1], p[2], p[3], p[4])
            a == A.CNC && f.op == Op.GET -> status(a, 11, if (hasLive) live[0] else step, cncFlags and 2 or cncOn)
            a == A.CNC && cncFlags and 2 != 0 -> error(a, 5)
            a == A.CNC -> { cncOn = p[1]; status(a, 11, p[0], cncFlags and 2 or cncOn) }
            a == A.EQ -> {
                if (f.op == Op.SETGET) eq[p[1]] = p[0].toByte().toInt()
                status(a, *eq.flatMapIndexed { i, v -> listOf(0xF6, 0x0A, v and 255, i) }.toIntArray())
            }
            a == A.BUTTONS && f.op == Op.SETGET -> {
                shortcuts.first { it[0] == p[0] }[2] = p[2]
                status(a, *shortcuts.first { it[0] == p[0] })
            }
            a == A.BUTTONS -> shortcuts.forEach { status(a, *it) }
            a == A.SPATIAL && hasLive -> error(a, 4)
            a == A.SPATIAL -> { if (f.op == Op.SETGET) { spatial = p[0]; mode = 0xFF }; status(a, spatial) }
            a == A.LIVE && !hasLive -> error(a, 4)
            a == A.LIVE -> {
                if (f.op == Op.SETGET) {
                    if (p[1] != 0) return error(a, 8)
                    p.copyInto(live)
                    mode = 0xFF
                    status(A.MODE, mode) // the change is announced before the answer
                }
                status(a, *live)
            }
            a == A.MODE_CAPS -> if (capsFlags == null) error(a, 4) else status(a, slots.count { it[3] == 0 }, slots.count { it[3] == 1 }, 0, 0, 0, capsFlags, 2)
            a == A.MODE && f.op == Op.START -> {
                if (!lazy || mode != p[0]) step = slots[p[0]][42]
                mode = p[0]
                val s = slots[mode]
                live[0] = s[42]; live[2] = s.getOrElse(44) { 0 }; live[4] = s.getOrElse(47) { 1 }
                status(a, mode)
                send(Frame(a, Op.PROCESSING))
                send(Frame(a, Op.RESULT, intArrayOf(mode)))
            }
            a == A.MODE -> status(a, mode)
            a == A.MODE_CONFIG && p.isEmpty() -> error(a, 6)
            a == A.MODE_CONFIG && p[0] >= slots.size -> error(a, 8)
            a == A.MODE_CONFIG && f.op == Op.SETGET -> {
                val s = slots[p[0]]
                val want = when (recordSize) { 44 -> 37; 45, 47 -> 39; else -> 40 }
                if (s[3] == 0) return error(a, 8)
                if (p.size != want) return error(a, 1)
                s[1] = p[1]; s[2] = p[2]; s[4] = if (inUseByte) 1 else 0
                for (i in 0 until 32) s[6 + i] = p[3 + i]
                s[42] = p[35]; s[43] = p[36]
                if (want >= 39) { s[44] = p[37]; s[46] = p[38] }
                if (want >= 40) s[47] = if (noAncByte) 0 else if (ignoresAnc) 1 else p[39]
                status(a, *s)
            }
            a == A.MODE_CONFIG -> status(a, *slots[p[0]])
            a == A.MODE_RESET -> {
                if (slots[p[0]][3] == 0 || mode == p[0]) return error(a, 8)
                slots[p[0]] = record(p[0], 0, "None", true, 10, 0, 1)
                send(Frame(a, Op.RESULT))
            }
            a == A.FAVORITES -> {
                if (f.op == Op.SETGET) {
                    val m = p[1] * 256 + p[2]
                    if (Integer.bitCount(m) < 2) return error(a, 8)
                    favorites = m
                }
                status(a, slots.size, favorites shr 8, favorites and 255)
            }
            a == A.IN_EAR && f.op == Op.SETGET -> { settings[key] = intArrayOf(0x0E or p[0], p[1]); status(a, *settings[key]!!) }
            key in settings -> {
                if (f.op == Op.SETGET) settings[key] = p + settings[key]!!.drop(p.size).toIntArray()
                status(a, *settings[key]!!)
            }
            else -> error(a, 4)
        }
    }

    companion object {
        /** The way a real 1st gen pair on 4.9.32 answered the bud check. */
        fun scotty(chop: Int = 0, rightOnly: Boolean = false, lazy: Boolean = false) =
            FakeBuds(capsFlags = 0x17, noAncByte = true, chop = chop, rightOnly = rightOnly, lazy = lazy).apply {
                settings -= 1 to 16; settings -= 31 to 5
                settings += mapOf(1 to 24 to intArrayOf(1), 1 to 27 to intArrayOf(1), 1 to 29 to intArrayOf(0), 1 to 11 to intArrayOf(1, 3, 15))
                shortcuts[0] = intArrayOf(3, 9, 8, 0, 0x0B, 0x41, 2); shortcuts[1] = intArrayOf(4, 9, 17, 0, 0x0B, 0x41, 2)
            }

        /** 1st gen, if a firmware ever adds the ANC switch. */
        fun newerScotty() = FakeBuds(firmware = "4.10.1+g0000000")
        fun edith() = FakeBuds(0x4062, 48, 4, 7, 0x7F, hasLive = true, inUseByte = true)
        fun qcEarbuds2() = FakeBuds(0x4064, 44, 2, 2, 0x11)
    }
}

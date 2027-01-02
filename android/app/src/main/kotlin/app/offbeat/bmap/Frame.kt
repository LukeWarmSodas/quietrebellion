/*
 * BMAP packets: [block, function, flags(op in the low 4 bits), length, payload...].
 * Started from BmapProtocol.kt in Quiet Rebellion, which is a port of aaronsb/bosectl.
 */
package app.offbeat.bmap

object Op {
    const val SET = 0
    const val GET = 1
    const val SETGET = 2
    const val STATUS = 3
    const val ERROR = 4
    const val START = 5
    const val RESULT = 6
    const val PROCESSING = 7

    fun name(op: Int) = when (op) {
        SET -> "SET"; GET -> "GET"; SETGET -> "SETGET"; STATUS -> "STATUS"
        ERROR -> "ERROR"; START -> "START"; RESULT -> "RESULT"; PROCESSING -> "PROCESSING"
        else -> "op$op"
    }
}

fun errorName(code: Int) = when (code) {
    1 -> "Length"
    2 -> "Checksum"
    3 -> "BlockNotSupported"
    4 -> "FunctionNotSupported"
    5 -> "OperatorNotSupported"
    6 -> "InvalidData"
    7 -> "DataUnavailable"
    8 -> "Runtime"
    9 -> "Timeout"
    10 -> "InvalidState"
    12 -> "Busy"
    20 -> "InsecureTransport"
    24 -> "AccessDenied"
    else -> "Error$code"
}

/** A function address, written [block.function] like the bosectl notes do. */
data class Addr(val block: Int, val function: Int) {
    override fun toString() = "[$block.$function]"
}

class Frame(val addr: Addr, val op: Int, val payload: IntArray = IntArray(0)) {
    fun encode(): ByteArray {
        require(payload.size <= 255)
        val out = ByteArray(4 + payload.size)
        out[0] = addr.block.toByte()
        out[1] = addr.function.toByte()
        out[2] = op.toByte()
        out[3] = payload.size.toByte()
        payload.forEachIndexed { i, v -> out[4 + i] = v.toByte() }
        return out
    }

    val isError get() = op == Op.ERROR
    val errorCode get() = if (isError) payload.firstOrNull() ?: 0 else -1

    fun hex() = payload.joinToString("") { "%02x".format(it) }

    override fun toString() =
        if (isError) "$addr ERROR ${errorName(errorCode)} (${hex()})" else "$addr ${Op.name(op)} ${hex()}"
}

fun payload(vararg v: Int) = v

/** Rebuilds frames from a byte stream. RFCOMM may split or join them anywhere. */
class FrameParser {
    private var buf = ByteArray(0)

    fun feed(data: ByteArray, n: Int = data.size): List<Frame> {
        buf += data.copyOf(n)
        val out = mutableListOf<Frame>()
        var at = 0
        while (buf.size - at >= 4) {
            val block = buf[at].toInt() and 0xFF
            // Function blocks end at 0x1f. Anything above is the "ff 55" beacon of a wrong channel.
            if (block > 0x3F) { at++; continue }
            val len = buf[at + 3].toInt() and 0xFF
            if (buf.size - at < 4 + len) break
            out += Frame(
                Addr(block, buf[at + 1].toInt() and 0xFF),
                buf[at + 2].toInt() and 0x0F,
                IntArray(len) { buf[at + 4 + it].toInt() and 0xFF },
            )
            at += 4 + len
        }
        buf = buf.copyOfRange(at, buf.size)
        return out
    }
}

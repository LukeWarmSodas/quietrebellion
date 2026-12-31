package app.offbeat.bmap

object A {
    val PRODUCT = Addr(0, 3)
    val BLOCKS = Addr(0, 2)
    val FIRMWARE = Addr(0, 5)
    val MODEL_NAME = Addr(0, 15)
    val CNC = Addr(1, 5)
    val EQ = Addr(1, 7)
    val BUTTONS = Addr(1, 9)
    val MULTIPOINT = Addr(1, 10)
    val SELF_VOICE = Addr(1, 11)
    val IN_EAR = Addr(1, 16)
    val AUTO_PAUSE = Addr(1, 24)
    val AUTO_ANSWER = Addr(1, 27)
    val AUTO_AWARE = Addr(1, 29)
    val TOUCH = Addr(1, 34)
    val BATTERY = Addr(2, 2)
    val SPATIAL = Addr(5, 15)
    val NOTIFY = Addr(9, 2)
    val MODE_CAPS = Addr(31, 2)
    val MODE = Addr(31, 3)
    val REMEMBER_MODE = Addr(31, 5)
    val MODE_CONFIG = Addr(31, 6)
    val FAVORITES = Addr(31, 8)
    val MODE_RESET = Addr(31, 9)
    val LIVE = Addr(31, 10)
}

data class Battery(val left: Int?, val right: Int?, val case: Int?, val both: Int?) {
    val any get() = left ?: right ?: case ?: both

    companion object {
        /** Groups of [level, minutes hi, minutes lo, part]. 1 right, 2 left, 3 case, 0 or 4 overall. */
        fun parse(p: IntArray): Battery {
            val byPart = HashMap<Int, Int>()
            for (i in 0..p.size - 4 step 4) if (p[i] <= 100) byPart[p[i + 3]] = p[i]
            val single = if (p.size in 1..3 && p[0] <= 100) p[0] else null
            return Battery(byPart[2], byPart[1], byPart[3], byPart[4] ?: byPart[0] ?: single)
        }
    }
}

/** [1.5]: number of steps, current step (0 cancels most), flags. */
data class Cnc(val steps: Int, val step: Int, val flags: Int) {
    val on get() = flags and 1 != 0
    /** Bit 1 clear means the user may switch noise cancelling off right here. */
    val canSwitchOff get() = flags and 2 == 0

    companion object {
        fun parse(p: IntArray) = if (p.size >= 3) Cnc(p[0], p[1], p[2]) else null
    }
}

/** [31.10]: the settings in use now, on models that have it. */
data class Live(val cnc: Int, val auto: Int, val spatial: Int, val wind: Int, val anc: Int) {
    fun bytes() = payload(cnc, auto, spatial, wind, anc)

    companion object {
        fun parse(p: IntArray) = if (p.size >= 5) Live(p[0], p[1], p[2], p[3], p[4]) else null
    }
}

/** [31.2]: how many modes there are and which switches a mode has. */
data class ModeCaps(val presets: Int, val custom: Int, val flags: Int) {
    val hasAncSwitch get() = flags and 0x20 != 0

    companion object {
        fun parse(p: IntArray) = if (p.size >= 6) ModeCaps(p[0], p[1], p[5]) else null
    }
}

/**
 * One saved mode, from a [31.6] STATUS.
 * [0] slot, [1-2] name id, [3] editable, [4] in use, [5] favorite, [6-37] name,
 * [42] level, [43] auto, [44] immersive (45+ bytes), [46] wind (47+), [47] ANC (48+).
 */
data class Slot(
    val index: Int,
    val nameId: Int,
    val editable: Boolean,
    val inUseFlag: Boolean,
    val name: String,
    val size: Int,
    val level: Int,
    val auto: Int,
    val spatial: Int,
    val wind: Int,
    /** null when the record is too short to have the switch. */
    val anc: Int?,
) {
    /** 1st gen buds leave the "in use" flag at 0 even for Quiet, so the name id and name count too. */
    val isEmpty get() = editable && !inUseFlag && nameId == 0 && (name.isEmpty() || name == "None")
    val isOff get() = !isEmpty && anc == 0
    val isOurs get() = editable && isOff && name == OFF_NAME && nameId == 0
    /** The halfway mode this app saved. Modes from the Bose app have a name id, this one has none. */
    val isHalf get() = editable && nameId == 0 && name == HALF_NAME

    companion object {
        const val OFF_NAME = "Off"
        const val HALF_NAME = "Halfway"
        const val QUIET = 1
        const val AWARE = 2

        fun parse(p: IntArray): Slot? {
            if (p.size < 44) return null
            val raw = ByteArray(32) { p[6 + it].toByte() }
            val end = raw.indexOf(0).let { if (it < 0) 32 else it }
            return Slot(
                index = p[0],
                nameId = p[1] * 256 + p[2],
                editable = p[3] and 1 != 0,
                inUseFlag = p[4] != 0,
                name = String(raw, 0, end, Charsets.UTF_8).trim(),
                size = p.size,
                level = p[42],
                auto = p[43],
                spatial = p.getOrElse(44) { 0 },
                wind = if (p.size >= 47) p[46] else 0,
                anc = p.getOrNull(47),
            )
        }

        /** The write is shorter than the reply: 44 -> 37, 45 and 47 -> 39, 48 -> 40 bytes. */
        fun write(size: Int, index: Int, nameId: Int, name: String, level: Int, spatial: Int, wind: Int, anc: Int): IntArray {
            val raw = name.toByteArray(Charsets.UTF_8).copyOf(32)
            val head = payload(index, nameId shr 8, nameId and 0xFF) + IntArray(32) { raw[it].toInt() and 0xFF } + payload(level, 0)
            return when {
                size >= 48 -> head + payload(spatial, wind, anc)
                size >= 45 -> head + payload(spatial, wind)
                else -> head
            }
        }
    }
}

data class Band(val id: Int, val min: Int, val max: Int, val value: Int) {
    companion object {
        /** A band whose range makes no sense is left out, so an unknown layout shows no equalizer. */
        fun parse(p: IntArray): List<Band> = (0..p.size - 4 step 4).map { i ->
            Band(p[i + 3], p[i].toByte().toInt(), p[i + 1].toByte().toInt(), p[i + 2].toByte().toInt())
        }.filter { it.min < it.max && it.value in it.min..it.max }
    }
}

/** [1.10]: bit 0 on, bit 1 supported, bit 2 may be switched off. */
data class Multipoint(val raw: Int) {
    val on get() = raw and 1 != 0
    val canSwitch get() = raw and 4 != 0
}

data class SelfVoice(val keep: Int, val level: Int)

/** One touch and hold shortcut from [1.9]. Bit N of the mask means action N can be picked. */
data class Shortcut(val button: Int, val event: Int, val action: Int, val mask: Int) {
    val actions get() = (1..31).filter { mask ushr it and 1 == 1 }

    companion object {
        const val RIGHT = 3
        const val LEFT = 4

        fun parse(p: IntArray): Shortcut? {
            if (p.size < 4) return null
            var mask = 0
            for (i in 3 until minOf(7, p.size)) mask = mask shl 8 or p[i]
            return Shortcut(p[0], p[1], p[2], mask)
        }
    }
}

/** [31.8]: slot count, then a big-endian bit per slot. Older models send one mask byte, newer two. */
data class Favorites(val count: Int, val mask: Int, val bytes: Int) {
    operator fun contains(slot: Int) = mask ushr slot and 1 == 1
    fun with(slot: Int, on: Boolean) = copy(mask = if (on) mask or (1 shl slot) else mask and (1 shl slot).inv())
    fun payload() = if (bytes == 1) payload(count, mask and 0xFF) else payload(count, mask shr 8 and 0xFF, mask and 0xFF)

    companion object {
        fun parse(p: IntArray): Favorites? = when {
            p.size == 2 -> Favorites(p[0], p[1], 1)
            p.size >= 3 -> Favorites(p[0], p[1] shl 8 or p[2], 2)
            else -> null
        }
    }
}

/** [1.16]: byte 0 has "on" and what is supported, byte 1 what is switched on. */
data class InEar(val b0: Int, val b1: Int) {
    val on get() = b0 and 1 != 0
    fun supports(bit: Int) = b0 ushr (bit + 1) and 1 == 1
    fun enabled(bit: Int) = on && b1 ushr bit and 1 == 1
    fun write(bit: Int, value: Boolean): IntArray {
        val base = if (on) b1 else 0
        val next = if (value) base or (1 shl bit) else base and (1 shl bit).inv()
        // Keep detection itself on: Bose's own app switches it separately.
        return payload(if (value || on) 1 else 0, next)
    }

    companion object {
        const val PLAY = 0
        const val ANSWER = 1
        const val AWARE = 2
        fun parse(p: IntArray) = if (p.size >= 2) InEar(p[0], p[1]) else null
    }
}

/** HALF is a saved mode between ANC and Ambient, for buds that can't switch ANC off. */
enum class Noise { OFF, HALF, ANC, AMBIENT, OTHER }

/** How Off is done on these buds, and how sure that is. */
enum class OffWay {
    /** [31.10] has a live ANC switch. */
    LIVE,
    /** A saved mode with the ANC byte at 0. */
    MODE,
    /** Same, but the buds did not clearly say they support it. Worth one try, on request. */
    MODE_UNSURE,
    /** [1.5] has an on/off flag the user may change. */
    LEVEL_FLAG,
    /** The buds have no switch for it. */
    NONE,
}

enum class Toggle(val addr: Addr, val inEarBit: Int = -1) {
    TOUCH(A.TOUCH),
    AUTO_PAUSE(A.AUTO_PAUSE, InEar.PLAY),
    AUTO_ANSWER(A.AUTO_ANSWER, InEar.ANSWER),
    AUTO_AWARE(A.AUTO_AWARE, InEar.AWARE),
    REMEMBER_MODE(A.REMEMBER_MODE),
}

data class BudsState(
    val productId: Int = 0,
    val firmware: String = "",
    val battery: Battery? = null,
    val cnc: Cnc? = null,
    val live: Live? = null,
    val caps: ModeCaps? = null,
    val slots: List<Slot> = emptyList(),
    val mode: Int = -1,
    val favorites: Favorites? = null,
    /** Immersive audio from [5.15], on models without [31.10]. */
    val spatial: Int? = null,
    val eq: List<Band> = emptyList(),
    val multipoint: Multipoint? = null,
    val selfVoice: SelfVoice? = null,
    val inEar: InEar? = null,
    val toggles: Map<Toggle, Boolean> = emptyMap(),
    val shortcuts: List<Shortcut> = emptyList(),
) {
    val model get() = Models.of(productId)
    val current get() = slots.firstOrNull { it.index == mode }
    val quiet get() = slots.firstOrNull { it.nameId == Slot.QUIET && !it.editable }?.index ?: model.quietSlot
    val aware get() = slots.firstOrNull { it.nameId == Slot.AWARE && !it.editable }?.index ?: model.awareSlot
    val ourOff get() = slots.firstOrNull { it.isOurs }
    val ourHalf get() = slots.firstOrNull { it.isHalf }
    val freeSlot get() = slots.firstOrNull { it.isEmpty }
    val hasModes get() = slots.isNotEmpty()

    val offWay: OffWay
        get() = when {
            live != null -> OffWay.LIVE
            // Shown on real buds to do nothing. A newer firmware gets a fresh chance.
            model.ignoresOff(firmware) -> OffWay.NONE
            slots.any { it.size >= 48 } -> when {
                caps?.hasAncSwitch == true -> OffWay.MODE
                // A preset that says "ANC on" means the byte is really used.
                caps == null && slots.any { !it.editable && it.anc == 1 } -> OffWay.MODE
                else -> OffWay.MODE_UNSURE
            }
            cnc?.canSwitchOff == true -> OffWay.LEVEL_FLAG
            else -> OffWay.NONE
        }

    val noise: Noise
        get() = when {
            live != null && live.anc == 0 -> Noise.OFF
            live == null && cnc != null && cnc.canSwitchOff && !cnc.on -> Noise.OFF
            live == null && offWay in setOf(OffWay.MODE, OffWay.MODE_UNSURE) && current?.isOff == true && current?.editable == true -> Noise.OFF
            current?.isHalf == true -> Noise.HALF
            mode == quiet -> Noise.ANC
            mode == aware -> Noise.AMBIENT
            mode == -1 && cnc != null -> if (cnc.step == 0) Noise.ANC else Noise.OTHER
            else -> Noise.OTHER
        }

    /** What the first button does: a real Off, or the closest thing, or null when the buds have neither. */
    val quietest: Noise?
        get() = when {
            offWay != OffWay.NONE -> Noise.OFF
            slots.any { it.editable } -> Noise.HALF
            else -> null
        }

    val spatialNow get() = live?.spatial ?: spatial
}

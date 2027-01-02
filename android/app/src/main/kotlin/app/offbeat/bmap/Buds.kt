package app.offbeat.bmap

import java.io.Closeable

/** Off, or halfway, needs a mode saved on the buds first, and that needs a yes. */
class NeedsMode(val kind: Noise, val slot: Int) : Exception()

/** No empty place for that mode. The user's own modes are never replaced. */
class NoFreeSlot : Exception()

/** The buds accepted the change but report something else afterwards. */
class NotConfirmed(message: String) : Exception(message)

/** Everything the app does with the buds. One caller at a time, never on the main thread. */
class Buds(private val s: Session) : Closeable {
    @Volatile var state = BudsState()
        private set

    val isOpen get() = s.isOpen

    /** True when a real BMAP device answers here. A wrong RFCOMM channel only sends its beacon. */
    fun hello(): Boolean {
        val p = s.requestAll(Frame(A.PRODUCT, Op.GET), 1500).lastOrNull() ?: return false
        if (p.op != Op.STATUS || p.payload.size < 2) return false
        state = BudsState(productId = p.payload[0] * 256 + p.payload[1])
        return true
    }

    /** Noise control first, so the main buttons are ready before the rest is read. */
    fun loadNoise(): BudsState {
        val caps = s.get(A.MODE_CAPS)?.let(ModeCaps::parse)
        val last = minOf(state.model.lastSlot, if (caps != null && caps.presets + caps.custom > 0) caps.presets + caps.custom - 1 else 99)
        val slots = mutableListOf<Slot>()
        state = state.copy(caps = caps)
        for (i in 0..last) slots += readSlot(i) ?: break
        state = state.copy(
            firmware = s.get(A.FIRMWARE)?.let { p -> String(CharArray(p.size) { p[it].toChar() }).trimEnd('\u0000') } ?: "",
            battery = s.get(A.BATTERY)?.let(Battery::parse),
            caps = caps,
            slots = slots,
            mode = s.get(A.MODE)?.firstOrNull() ?: -1,
            live = s.get(A.LIVE)?.let(Live::parse),
            cnc = s.get(A.CNC)?.let(Cnc::parse),
        )
        return state
    }

    private fun readSlot(i: Int) = s.get(A.MODE_CONFIG, i)?.let(::slotFrom)

    /**
     * Buds without the ANC switch still send the byte, and it always reads 0 there, for Quiet and
     * Aware too. It must not be taken for "ANC off", so it is dropped unless they have the switch.
     */
    private fun slotFrom(p: IntArray): Slot? = Slot.parse(p)?.let { if (state.caps?.hasAncSwitch == true) it else it.copy(anc = null) }

    fun loadRest(): BudsState {
        val inEar = s.get(A.IN_EAR)?.let(InEar::parse)
        val toggles = LinkedHashMap<Toggle, Boolean>()
        for (t in Toggle.entries) {
            val own = s.get(t.addr)?.firstOrNull()
            if (own != null) toggles[t] = own and 1 == 1
            else if (inEar != null && t.inEarBit >= 0 && inEar.supports(t.inEarBit)) toggles[t] = inEar.enabled(t.inEarBit)
        }
        state = state.copy(
            favorites = s.get(A.FAVORITES)?.let(Favorites::parse),
            spatial = if (state.live == null) s.get(A.SPATIAL)?.firstOrNull() else null,
            eq = s.get(A.EQ)?.let(Band::parse) ?: emptyList(),
            multipoint = s.get(A.MULTIPOINT)?.firstOrNull()?.let(::Multipoint),
            selfVoice = s.get(A.SELF_VOICE)?.takeIf { it.size >= 2 }?.let { SelfVoice(it[0], it[1]) },
            inEar = inEar,
            toggles = toggles,
            shortcuts = readShortcuts(),
        )
        return state
    }

    /** Asks for changes to be sent as they happen, for example a touch on the bud. */
    fun subscribe() {
        // Settings, status, audio and modes: bit N is block N.
        runCatching { s.set(A.NOTIFY, payload(1, 0x80, 0, 0, 0x26)) }
    }

    /** Takes in a frame the buds sent on their own. Returns whether something visible changed. */
    fun onPush(f: Frame): Boolean {
        if (f.op != Op.STATUS) return false
        val p = f.payload
        val old = state
        state = when (f.addr) {
            A.MODE -> old.copy(mode = p.firstOrNull() ?: old.mode)
            A.LIVE -> old.copy(live = Live.parse(p) ?: old.live)
            A.CNC -> old.copy(cnc = Cnc.parse(p) ?: old.cnc)
            A.BATTERY -> old.copy(battery = Battery.parse(p))
            A.SPATIAL -> if (old.live == null) old.copy(spatial = p.firstOrNull()) else old
            A.MODE_CONFIG -> slotFrom(p)?.let(::withSlot) ?: old
            A.EQ -> Band.parse(p).takeIf { it.size >= old.eq.size }?.let { old.copy(eq = it) } ?: old
            else -> old
        }
        return state != old
    }

    /** Whether the buds say the name of a mode when it is picked. */
    @Volatile var announce = false

    private fun select(slot: Int) = s.start(A.MODE, payload(slot, if (announce) 1 else 0))

    // Noise control

    /**
     * Switches noise control and reads it back.
     * @param mayCreate the user said yes to saving a mode for it in an empty slot.
     */
    fun setNoise(to: Noise, mayCreate: Boolean = false): BudsState {
        when (to) {
            Noise.OFF -> switchOff(mayCreate)
            Noise.HALF -> return quietAt(state.ourHalf?.let { 10 - it.level } ?: 5, mayCreate)
            Noise.ANC -> switchTo(state.quiet)
            Noise.AMBIENT -> switchTo(state.aware)
            Noise.OTHER -> return state
        }
        refreshNoise()
        if (state.noise != to) throw NotConfirmed("asked for $to, buds report ${state.noise}")
        return state
    }

    /**
     * Cancels noise at the given level: live where the buds allow it, otherwise in the halfway mode.
     * @param level 0 lets everything in, 10 cancels most.
     */
    fun quietAt(level: Int, mayCreate: Boolean = false): BudsState {
        val wire = 10 - level.coerceIn(0, 10)
        if (state.live != null) {
            if (state.noise != Noise.ANC) setNoise(Noise.ANC)
            return setLevel(level)
        }
        val half = state.ourHalf ?: create(Noise.HALF, mayCreate, wire)
        writeLevel(half, wire)
        if (state.noise != Noise.HALF) throw NotConfirmed("asked for halfway, buds report ${state.noise}")
        return state
    }

    /** Saves the level in one of the user's modes, picks it again so it counts, and reads it back. */
    private fun writeLevel(m: Slot, wire: Int) {
        if (m.level != wire) {
            s.set(A.MODE_CONFIG, Slot.write(m.size, m.index, m.nameId, m.name, wire, m.spatial, m.wind, m.anc ?: 1))
            readSlot(m.index)?.let { state = withSlot(it) }
        }
        select(m.index)
        if (!settles(m.index, wire)) {
            // Still on the old level: leaving the mode and coming back makes the buds load it again.
            select(state.quiet)
            select(m.index)
            settles(m.index, wire)
        }
        val now = state.current
        if (now?.index != m.index || now.level != wire || state.cnc?.let { it.step != wire } == true)
            throw NotConfirmed("asked for level $wire in mode ${m.index}, buds report mode ${state.mode}, level ${now?.level}, [1.5] ${state.cnc?.step}")
    }

    /** [1.5] is what the buds really use. It can lag a moment behind the switch. */
    private fun settles(slot: Int, wire: Int): Boolean {
        for (i in 1..4) {
            refreshNoise()
            if (state.mode == slot && (state.cnc == null || state.cnc?.step == wire)) return true
            Thread.sleep(150)
        }
        return false
    }

    private fun switchOff(mayCreate: Boolean) {
        val st = state
        when (st.offWay) {
            OffWay.LIVE -> {
                val now = s.get(A.LIVE)?.let(Live::parse) ?: throw BudsException("no live settings")
                // Only the ANC byte changes. "auto" is refused by the buds unless it is 0.
                s.set(A.LIVE, now.copy(auto = 0, anc = 0).bytes())
            }
            OffWay.LEVEL_FLAG -> s.set(A.CNC, payload(st.cnc!!.step, 0))
            OffWay.MODE -> select((st.ourOff ?: create(Noise.OFF, mayCreate)).index)
            OffWay.NONE -> throw BudsException("no ANC switch on these buds")
        }
    }

    private fun create(kind: Noise, allowed: Boolean, level: Int = 0): Slot {
        val free = state.freeSlot ?: throw NoFreeSlot()
        if (!allowed) throw NeedsMode(kind, free.index)
        // Look again right before writing: the slot may have been filled from the Bose app meanwhile.
        val fresh = readSlot(free.index) ?: throw BudsException("slot ${free.index} did not answer")
        if (!fresh.isEmpty) { state = withSlot(fresh); return create(kind, false, level) }
        val p = if (kind == Noise.OFF) Slot.write(fresh.size, free.index, 0, Slot.OFF_NAME, level = 0, spatial = 0, wind = 0, anc = 0)
        else Slot.write(fresh.size, free.index, 0, Slot.HALF_NAME, level, spatial = 0, wind = 0, anc = 1)
        s.set(A.MODE_CONFIG, p)
        val saved = readSlot(free.index) ?: throw BudsException("slot ${free.index} did not answer")
        state = withSlot(saved)
        if (if (kind == Noise.OFF) !(saved.isOurs && saved.isOff) else !(saved.isHalf && saved.level == level)) {
            // An Off with ANC still on would be a fake one. Clear what was saved.
            if (!saved.isEmpty) runCatching { removeSlot(saved) }
            throw NotConfirmed("the buds did not keep the saved mode")
        }
        return saved
    }

    private fun switchTo(slot: Int) {
        val cnc = state.cnc
        if (state.offWay == OffWay.LEVEL_FLAG && cnc != null && !cnc.on) s.set(A.CNC, payload(cnc.step, 1))
        if (!state.hasModes) return
        select(slot)
        if (state.live != null) {
            // Quiet normally brings ANC back by itself. Make sure.
            val now = s.get(A.LIVE)?.let(Live::parse)
            if (now != null && now.anc == 0) s.set(A.LIVE, now.copy(auto = 0, anc = 1).bytes())
        }
    }

    private fun refreshNoise() {
        state = state.copy(
            mode = s.get(A.MODE)?.firstOrNull() ?: state.mode,
            live = if (state.live != null) s.get(A.LIVE)?.let(Live::parse) ?: state.live else null,
            cnc = s.get(A.CNC)?.let(Cnc::parse) ?: state.cnc,
            spatial = if (state.spatial != null) s.get(A.SPATIAL)?.firstOrNull() ?: state.spatial else null,
        )
    }

    fun setMode(slot: Int): BudsState {
        select(slot)
        refreshNoise()
        return state
    }

    /** Clears the Off or the halfway mode this app saved, and nothing else. */
    fun remove(kind: Noise): BudsState {
        val ours = (if (kind == Noise.HALF) state.ourHalf else state.ourOff) ?: return state
        // The slot in use can't be cleared from under itself.
        if (state.mode == ours.index) setNoise(Noise.ANC)
        removeSlot(ours)
        refreshNoise()
        state = state.copy(favorites = s.get(A.FAVORITES)?.let(Favorites::parse) ?: state.favorites)
        return state
    }

    private fun removeSlot(slot: Slot) {
        s.start(A.MODE_RESET, payload(slot.index))
        readSlot(slot.index)?.let { state = withSlot(it) }
    }

    private fun withSlot(slot: Slot) = state.copy(slots = state.slots.map { if (it.index == slot.index) slot else it })

    /** Where the level slider may be used: live settings, or the user's own mode that is on now. */
    val canSetLevel: Boolean
        get() {
            val cur = state.current
            return state.noise != Noise.OFF && (state.live != null || (cur != null && cur.editable && !cur.isEmpty))
        }

    /** @param level 0 lets everything in, 10 cancels most. The buds count the other way round. */
    fun setLevel(level: Int): BudsState {
        val wire = 10 - level.coerceIn(0, 10)
        val live = state.live
        val cur = state.current
        if (live != null) {
            s.set(A.LIVE, live.copy(cnc = wire, auto = 0).bytes())
        } else if (cur != null && cur.editable && !cur.isOff) {
            writeLevel(cur, wire)
            return state
        }
        refreshNoise()
        return state
    }

    /** Whether a mode can be reached with touch and hold on the buds. They want at least two. */
    fun setFavorite(slot: Int, on: Boolean): BudsState {
        val next = (state.favorites ?: return state).with(slot, on)
        val back = s.set(A.FAVORITES, next.payload())
        state = state.copy(favorites = Favorites.parse(back) ?: next)
        return state
    }

    // Everything else

    fun setSpatial(v: Int): BudsState {
        val live = state.live
        if (live != null) state = state.copy(live = Live.parse(s.set(A.LIVE, live.copy(auto = 0, spatial = v).bytes())) ?: live)
        else state = state.copy(spatial = s.set(A.SPATIAL, payload(v)).firstOrNull())
        refreshNoise()
        return state
    }

    fun setEq(band: Int, value: Int): BudsState {
        val b = state.eq.firstOrNull { it.id == band } ?: return state
        val back = Band.parse(s.set(A.EQ, payload(value.coerceIn(b.min, b.max) and 0xFF, band)))
        state = state.copy(eq = if (back.size >= state.eq.size) back else Band.parse(s.get(A.EQ) ?: return state))
        return state
    }

    fun setMultipoint(on: Boolean): BudsState {
        val now = state.multipoint ?: return state
        // The other bits must stay as they are or the buds ignore the write.
        val back = s.set(A.MULTIPOINT, payload(now.raw and 0xFE or (if (on) 1 else 0)))
        state = state.copy(multipoint = Multipoint(back.firstOrNull() ?: now.raw))
        return state
    }

    fun setSelfVoice(level: Int): BudsState {
        val now = state.selfVoice ?: return state
        s.set(A.SELF_VOICE, payload(now.keep, level))
        state = state.copy(selfVoice = s.get(A.SELF_VOICE)?.takeIf { it.size >= 2 }?.let { SelfVoice(it[0], it[1]) } ?: now)
        return state
    }

    fun setToggle(t: Toggle, on: Boolean): BudsState {
        val inEar = state.inEar
        val own = s.get(t.addr) != null
        val value = if (own) s.set(t.addr, payload(if (on) 1 else 0)).firstOrNull()?.let { it and 1 == 1 } ?: on
        else {
            s.set(A.IN_EAR, (inEar ?: return state).write(t.inEarBit, on))
            val now = s.get(A.IN_EAR)?.let(InEar::parse) ?: inEar
            state = state.copy(inEar = now)
            now.enabled(t.inEarBit)
        }
        state = state.copy(toggles = state.toggles + (t to value))
        return state
    }

    fun setShortcut(sc: Shortcut, action: Int): BudsState {
        require(action in sc.actions)
        s.set(A.BUTTONS, payload(sc.button, sc.event, action))
        state = state.copy(shortcuts = readShortcuts())
        return state
    }

    /** Each bud answers with a frame of its own. */
    private fun readShortcuts() = s.requestAll(Frame(A.BUTTONS, Op.GET), quietMs = 350)
        .filter { it.op == Op.STATUS }.mapNotNull { Shortcut.parse(it.payload) }.distinctBy { it.button }

    /** The check screen: only reads, and nothing that says whose buds these are. */
    fun report(app: String, phone: String): String {
        val st = state
        val out = StringBuilder()
        out.appendLine("Offbeat check, $app, $phone")
        out.appendLine("Model: ${st.model.name} (0x%04X), firmware ${st.firmware}".format(st.productId))
        out.appendLine("Known: ${st.model.source}")
        out.appendLine("Off way: ${st.offWay}, now: ${st.noise}, mode ${st.mode}")
        out.appendLine()
        val reads = listOf(
            A.BLOCKS, A.PRODUCT, A.MODEL_NAME, A.PROMPTS, A.CNC, A.EQ, A.BUTTONS, A.MULTIPOINT, A.SELF_VOICE, A.IN_EAR, A.AUTO_PAUSE,
            A.AUTO_ANSWER, A.AUTO_AWARE, A.TOUCH, A.BATTERY, A.SPATIAL, A.MODE_CAPS, A.MODE, A.REMEMBER_MODE, A.FAVORITES, A.LIVE,
        )
        for (a in reads) out.appendLine(line(Frame(a, Op.GET), if (a == A.BUTTONS) 350 else 0))
        for (i in 0..st.model.lastSlot) out.appendLine(line(Frame(A.MODE_CONFIG, Op.GET, payload(i)), 0))
        out.appendLine()
        out.appendLine("Changes sent:")
        synchronized(s.writes) { if (s.writes.isEmpty()) out.appendLine("none") else s.writes.forEach { out.appendLine(it) } }
        return out.toString()
    }

    private fun line(f: Frame, quietMs: Long): String {
        val r = s.requestAll(f, 1500, quietMs)
        if (r.isEmpty()) return "$f: no answer"
        return "${f.addr}${if (f.payload.isEmpty()) "" else " ${f.hex()}"}: " + r.joinToString(" | ") {
            when {
                it.isError -> "ERROR ${errorName(it.errorCode)} (${it.hex()})"
                it.addr == A.MODE_CONFIG -> hideName(it.payload)
                else -> it.hex()
            }
        }
    }

    /** People name modes after themselves, so a name they typed is left out. */
    private fun hideName(p: IntArray): String {
        val slot = Slot.parse(p) ?: return Frame(A.MODE_CONFIG, Op.STATUS, p).hex()
        fun hex(from: Int, to: Int) = p.slice(from until to).joinToString("") { "%02x".format(it) }
        val name = if (!slot.editable || slot.isEmpty || slot.isOurs || slot.isHalf) slot.name else "(hidden)"
        return "${hex(0, 6)} \"$name\" ${hex(38, p.size)} (${p.size} bytes)"
    }

    override fun close() = s.close()
}

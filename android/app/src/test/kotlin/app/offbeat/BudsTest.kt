package app.offbeat

import app.offbeat.bmap.*
import org.junit.Assert.*
import org.junit.Test

class BudsTest {
    private fun open(f: FakeBuds): Buds {
        lateinit var b: Buds
        b = Buds(Session(f.link, { b.onPush(it) }))
        assertTrue(b.hello())
        b.loadNoise(); b.loadRest()
        return b
    }

    private fun FakeBuds.writes() = received.filter { it.op != Op.GET }

    @Test fun framesSurviveAnySplit() {
        val a = Frame(A.MODE, Op.STATUS, payload(3)).encode() + Frame(A.BATTERY, Op.STATUS, payload(80, 255, 255, 1)).encode()
        for (cut in 0..a.size) {
            val p = FrameParser()
            val got = p.feed(a.copyOfRange(0, cut)) + p.feed(a.copyOfRange(cut, a.size))
            assertEquals(listOf("[31.3] STATUS 03", "[2.2] STATUS 50ffff01"), got.map { it.toString() })
        }
    }

    @Test fun beaconOfAWrongChannelIsNotAReply() {
        val beacon = byteArrayOf(-1, 0x55, 2, 0, -18, 0x10)
        assertTrue(FrameParser().feed(beacon).none { it.addr == A.PRODUCT })
        // And real frames after it are still found.
        assertEquals("[31.3] STATUS 01", FrameParser().feed(byteArrayOf(-1, -18) + Frame(A.MODE, Op.STATUS, payload(1)).encode()).single().toString())
    }

    @Test fun edithBatteryCapture() {
        // fixtures/packets/qc-ultra2-earbuds/battery-status.hex in bosectl
        val hex = "3cffff013cffff023cffff0450ffff03"
        val b = Battery.parse(hex.chunked(2).map { it.toInt(16) }.toIntArray())
        assertEquals(Battery(60, 60, 80, 60), b)
        assertEquals(80, Battery.parse(payload(0x50, 255, 255, 0)).any)
        assertNull(Battery.parse(payload(255, 255, 255, 3)).case)
    }

    @Test fun writeLengthFollowsTheRecord() {
        assertEquals(listOf(37, 39, 39, 40), listOf(44, 45, 47, 48).map { Slot.write(it, 3, 0, "Off", 0, 0, 0, 0).size })
        val off = Slot.write(48, 3, 0, "Off", 0, 0, 0, 0)
        assertEquals("0300004f6666" + "00".repeat(34), Frame(A.MODE_CONFIG, Op.SETGET, off).hex())
    }

    @Test fun newerFirstGenOffIsASavedModeAndAsksFirst() {
        val f = FakeBuds.newerScotty(); val b = open(f)
        assertEquals(OffWay.MODE, b.state.offWay)
        assertEquals(Noise.ANC, b.state.noise)
        val ask = assertThrows(NeedsMode::class.java) { b.setNoise(Noise.OFF) }
        assertEquals(3, ask.slot)
        assertTrue("nothing is written before the yes", f.writes().isEmpty())

        assertEquals(Noise.OFF, b.setNoise(Noise.OFF, mayCreate = true).noise)
        assertEquals(3, f.mode); assertEquals(0, f.slots[3][47])
        // The second time it only switches.
        b.setNoise(Noise.ANC); f.received.clear()
        assertEquals(Noise.OFF, b.setNoise(Noise.OFF).noise)
        assertEquals(listOf("[31.3] START 0300"), f.writes().map { it.toString() })
        assertEquals(Noise.AMBIENT, b.setNoise(Noise.AMBIENT).noise)
    }

    @Test fun offIsFoundAgainAfterReconnecting() {
        val f = FakeBuds.newerScotty(); f.slots[5] = f.record(5, 0, "Off", true, 0, 0, 0)
        val b = open(f)
        assertEquals(5, b.state.ourOff!!.index)
        b.setNoise(Noise.OFF)
        assertEquals(5, f.mode)
    }

    @Test fun neverTouchesTheUsersModes() {
        val f = FakeBuds.newerScotty(); f.userMode(3, "Focus", 4); f.userMode(4, "Gym", 6, id = 0)
        val before = listOf(3, 4).map { f.slots[it].toList() }
        val b = open(f)
        b.setNoise(Noise.OFF, mayCreate = true)
        assertEquals(5, f.mode)
        b.remove(Noise.OFF)
        assertEquals(before, listOf(3, 4).map { f.slots[it].toList() })
        assertTrue(b.state.slots[5].isEmpty)
        assertEquals(Noise.ANC, b.state.noise)

        for (i in 3..9) f.userMode(i, "Mine$i", 5)
        val full = open(FakeBuds.newerScotty().also { n -> for (i in 3..9) n.userMode(i, "Mine$i", 5) })
        assertThrows(NoFreeSlot::class.java) { full.setNoise(Noise.OFF, mayCreate = true) }
    }

    @Test fun slotFilledMeanwhileIsLeftAlone() {
        val f = FakeBuds.newerScotty(); val b = open(f)
        f.userMode(3, "Focus", 4)
        assertThrows(NeedsMode::class.java) { b.setNoise(Noise.OFF, mayCreate = true) }
        assertTrue(f.writes().isEmpty())
        assertEquals(4, b.state.freeSlot!!.index)
    }

    @Test fun secondGenUsesLiveSettings() {
        val f = FakeBuds.edith(); val b = open(f)
        assertEquals(OffWay.LIVE, b.state.offWay)
        assertEquals(Noise.OFF, b.setNoise(Noise.OFF).noise)
        assertEquals(listOf(0, 0, 0, 0, 0), f.live.toList())
        assertTrue(f.writes().none { it.addr == A.MODE_CONFIG })
        assertEquals(Noise.ANC, b.setNoise(Noise.ANC).noise)
        b.setLevel(7); assertEquals(3, f.live[0]); assertEquals(1, f.live[4])
    }

    @Test fun modelsWithoutTheSwitchSaySo() {
        val f = FakeBuds.qcEarbuds2(); val b = open(f)
        assertEquals(OffWay.NONE, b.state.offWay)
        assertThrows(BudsException::class.java) { b.setNoise(Noise.OFF, mayCreate = true) }
        assertTrue(f.writes().isEmpty())
    }

    @Test fun levelFlagModels() {
        val f = FakeBuds(0x4024, 47, 2, 0, null, cncFlags = 1); val b = open(f)
        assertEquals(OffWay.LEVEL_FLAG, b.state.offWay)
        assertEquals(Noise.OFF, b.setNoise(Noise.OFF).noise)
        assertEquals(Noise.ANC, b.setNoise(Noise.ANC).noise)
        assertEquals(1, f.cncOn)
    }

    @Test fun levelOnlyEditsTheUsersOwnActiveMode() {
        val f = FakeBuds.scotty(); f.userMode(3, "Focus", 4); val b = open(f)
        assertFalse(b.canSetLevel)
        b.setMode(3); assertTrue(b.canSetLevel)
        b.setLevel(8)
        val s = Slot.parse(f.slots[3])!!
        assertEquals("Focus", s.name); assertEquals(2, s.level); assertEquals(0x0D, s.nameId)
    }

    @Test fun togglesOfTheirOwn() {
        val f = FakeBuds.scotty(); val b = open(f)
        assertEquals(mapOf(Toggle.TOUCH to true, Toggle.AUTO_PAUSE to true, Toggle.AUTO_ANSWER to true, Toggle.AUTO_AWARE to false), b.state.toggles)
        b.setToggle(Toggle.AUTO_AWARE, true)
        assertEquals(1, f.settings[1 to 29]!![0]); assertTrue(b.state.toggles[Toggle.AUTO_AWARE]!!)
    }

    @Test fun otherSettings() {
        val f = FakeBuds(chop = 3); val b = open(f)
        b.setEq(0, -4); b.setEq(2, 25)
        assertEquals(listOf(-4, 10, 10), f.eq.toList()); assertEquals(listOf(-4, 10, 10), b.state.eq.map { it.value })
        b.setMultipoint(false); assertEquals(6, f.settings[1 to 10]!![0]); assertFalse(b.state.multipoint!!.on)
        b.setSelfVoice(0); assertEquals(listOf(1, 0, 15), f.settings[1 to 11]!!.toList())
        assertEquals(setOf(Toggle.TOUCH, Toggle.AUTO_PAUSE, Toggle.AUTO_ANSWER, Toggle.AUTO_AWARE, Toggle.REMEMBER_MODE), b.state.toggles.keys)
        b.setToggle(Toggle.AUTO_ANSWER, false)
        assertEquals(listOf(0x0F, 0b101), f.settings[1 to 16]!!.toList())
        assertFalse(b.state.toggles[Toggle.AUTO_ANSWER]!!); assertTrue(b.state.toggles[Toggle.AUTO_PAUSE]!!)
        assertEquals(listOf(1, 14, 16, 17, 19), b.state.shortcuts[0].actions)
        b.setShortcut(b.state.shortcuts[1], 14); assertEquals(14, b.state.shortcuts[1].action)
        b.setSpatial(2); assertEquals(2, f.spatial); assertEquals(2, b.state.spatialNow)
        b.setFavorite(2, false); assertEquals(0b11, f.favorites)
        assertThrows(BudsException::class.java) { b.setFavorite(1, false) }
        assertTrue(1 in b.state.favorites!!)
    }

    @Test fun touchOnTheBudShowsUp() {
        val f = FakeBuds.scotty(); val b = open(f)
        f.send(Frame(A.MODE, Op.STATUS, payload(1)))
        val end = System.currentTimeMillis() + 2000
        while (b.state.noise != Noise.AMBIENT && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals(Noise.AMBIENT, b.state.noise)
    }

    @Test fun riskyCommandsCannotLeave() {
        val f = FakeBuds.scotty(); val s = Session(f.link)
        val bad = listOf(
            Frame(Addr(3, 1), Op.START, payload(1)), Frame(Addr(3, 0), Op.GET), Frame(Addr(4, 7), Op.START), Frame(Addr(4, 8), Op.START, payload(1)),
            Frame(Addr(18, 19), Op.START), Frame(Addr(0, 7), Op.GET), Frame(Addr(4, 4), Op.GET), Frame(Addr(8, 7), Op.GET),
            Frame(A.MODE_CONFIG, Op.SET, payload(3)), Frame(A.MODE_RESET, Op.START), Frame(Addr(7, 4), Op.START, payload(0)),
        )
        for (b in bad) assertThrows(b.toString(), IllegalStateException::class.java) { s.request(b) }
        assertTrue(f.received.isEmpty())
    }

    @Test fun reportIsReadOnlyAndHidesNames() {
        val f = FakeBuds.scotty(); f.userMode(3, "Bertos mode", 4); val b = open(f)
        f.received.clear()
        val r = b.report("0.1", "test")
        assertTrue(f.writes().isEmpty())
        assertTrue(r, "[31.10]: ERROR FunctionNotSupported (04)" in r)
        assertTrue(r, "\"Quiet\"" in r && "(48 bytes)" in r && "Off way: NONE" in r)
        assertFalse("Bertos" in r)
        assertTrue(r, r.lines().any { it.startsWith("[1.9]: ") && " | " in it })
    }

    @Test fun lostLinkIsReported() {
        val f = FakeBuds.scotty(); var closed = false
        val s = Session(f.link, onClosed = { closed = true }); val b = Buds(s)
        assertTrue(b.hello())
        f.drop()
        val end = System.currentTimeMillis() + 2000
        while (!closed && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(closed); assertFalse(b.isOpen)
        assertThrows(BudsException::class.java) { b.setNoise(Noise.ANC) }
    }

    @Test fun firstGenGetsHalfwayInsteadOfAnOffItIgnores() {
        val f = FakeBuds.scotty(); f.userMode(3, "Focus", 4); val b = open(f)
        assertEquals(OffWay.NONE, b.state.offWay); assertEquals(Noise.HALF, b.state.quietest)
        assertThrows(BudsException::class.java) { b.setNoise(Noise.OFF, mayCreate = true) }
        val ask = assertThrows(NeedsMode::class.java) { b.setNoise(Noise.HALF) }
        assertEquals(Noise.HALF to 4, ask.kind to ask.slot)
        assertTrue(f.writes().isEmpty())

        assertEquals(Noise.HALF, b.setNoise(Noise.HALF, mayCreate = true).noise)
        val s = Slot.parse(f.slots[4])!!
        assertEquals(listOf(5, 0, 0, 0), listOf(s.level, s.spatial, s.wind, s.anc))
        assertTrue(b.canSetLevel)
        b.setLevel(3)
        assertEquals(7, f.slots[4][42]); assertEquals(Noise.HALF, b.state.noise)
        // The level they found is kept when they come back to it.
        b.setNoise(Noise.ANC); b.setNoise(Noise.HALF); assertEquals(7, f.slots[4][42])

        b.remove(Noise.HALF)
        assertTrue(b.state.slots[4].isEmpty); assertEquals("Focus", Slot.parse(f.slots[3])!!.name)
        assertEquals(Noise.ANC, b.state.noise)
    }

    @Test fun leftoverOffIsNotShownAsOff() {
        val f = FakeBuds.scotty(); f.slots[3] = f.record(3, 0, "Off", true, 0, 0, 0); f.mode = 3
        val b = open(f)
        assertEquals(Noise.OTHER, b.state.noise)
        b.setNoise(Noise.HALF, mayCreate = true)
        assertEquals("another empty slot is used", 4, f.mode)
        b.remove(Noise.OFF)
        assertTrue(b.state.slots[3].isEmpty); assertNotNull(b.state.ourHalf)
    }

    @Test fun noFakeOffWhenTheBudsKeepAncOn() {
        val f = FakeBuds(ignoresAnc = true); val b = open(f)
        assertThrows(NotConfirmed::class.java) { b.setNoise(Noise.OFF, mayCreate = true) }
        assertEquals("the try is cleaned up", "None", Slot.parse(f.slots[3])!!.name)
        assertEquals(Noise.ANC, b.state.noise); assertEquals(0, f.mode)
    }

    /** Real answers from a 1st gen pair, firmware 4.9.32. */
    @Test fun realFirstGenAncByteIsNotOff() {
        fun slot(head: String, name: String, tail: String) = (head.chunked(2) + name.padEnd(32, '\u0000').map { "%02x".format(it.code) } + tail.chunked(2)).map { it.toInt(16) }.toIntArray()
        val half = slot("030000010101", "Halfway", "00000005050000010000")
        val f = FakeBuds.scotty()
        f.slots[0] = slot("000001000001", "Quiet", "00000000000000000000")
        f.slots[1] = slot("010002000001", "Aware", "000000020a0000000000")
        f.slots[3] = half; f.mode = 3
        val b = open(f)
        assertEquals(48, half.size); assertEquals(OffWay.NONE, b.state.offWay); assertEquals(Noise.HALF, b.state.noise)
        assertTrue(b.state.slots.none { it.isOff }); assertTrue(b.canSetLevel)
        b.setLevel(8)
        assertEquals(listOf("[31.6] SETGET 030000" + "48616c66776179" + "00".repeat(25) + "0200000001", "[31.3] START 0300"), f.writes().map { it.toString() })
        assertEquals(2, b.state.cnc!!.step); assertEquals(2, b.state.current!!.level); assertEquals(1, b.state.battery.let { FakeBuds.scotty(rightOnly = true).let(::open).state.battery!!.onlyOne })
    }

    @Test fun levelReachesBudsThatOnlyReloadAMode() {
        val f = FakeBuds.scotty(lazy = true); val b = open(f)
        b.quietAt(5, mayCreate = true); assertEquals(5, b.state.cnc!!.step)
        for (v in listOf(9, 0, 3)) { b.quietAt(v); assertEquals(10 - v, b.state.cnc!!.step); assertEquals(Noise.HALF, b.state.noise) }
        b.setLevel(6); assertEquals(4, b.state.cnc!!.step)
    }

    @Test fun oddAnswersNeverBreakIt() {
        val r = java.util.Random(7)
        repeat(6) {
            val f = FakeBuds(firmware = "4.10.1", garble = { a -> if (a.addr == A.PRODUCT || r.nextInt(3) > 0) a else Frame(a.addr, a.op, IntArray(r.nextInt(60)) { r.nextInt(256) }) })
            val b = Buds(Session(f.link)); b.hello(); b.loadNoise(); b.loadRest()
            b.state.run { noise; offWay; quietest; spatialNow; shortcuts.forEach { it.actions }; eq.forEach { assertTrue(it.min < it.max) } }
            for (a in listOf(A.MODE, A.LIVE, A.CNC, A.BATTERY, A.SPATIAL, A.MODE_CONFIG, A.EQ, A.BUTTONS)) b.onPush(Frame(a, Op.STATUS, IntArray(r.nextInt(60)) { r.nextInt(256) }))
            b.close()
        }
    }
}

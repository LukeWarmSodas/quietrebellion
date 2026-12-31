package app.offbeat

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import app.offbeat.bmap.BudsState
import app.offbeat.bmap.Noise
import app.offbeat.bmap.OffWay
import app.offbeat.bmap.Shortcut
import app.offbeat.bmap.Slot
import app.offbeat.bmap.Toggle

/** Shared by both screens: the gradient, and room for the system bars. */
fun Activity.frame(kit: Kit, content: View): ScrollView = ScrollView(this).apply {
    isFillViewport = true
    clipToPadding = false
    background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(kit.look.top, kit.look.bottom))
    addView(content)
    setOnApplyWindowInsetsListener { v, i ->
        if (Build.VERSION.SDK_INT >= 30) {
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
        } else {
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
        }
        i
    }
}

class MainActivity : Activity(), Hub.Listener {
    private lateinit var kit: Kit
    private lateinit var root: LinearLayout
    private var shape: Any? = null
    private val binders = mutableListOf<(Ui, BudsState) -> Unit>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Crash.last(this) != null) {
            startActivity(Intent(this, CrashActivity::class.java))
            return finish()
        }
        Hub.init(this)
        setUp()
        if (!Hub.allowed(this)) askPermission()
    }

    private fun setUp() {
        kit = Kit(this, Look.of(Hub.prefs(this).getString("look", null)))
        root = kit.column().apply { setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(24)) }
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 35) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        setContentView(frame(kit, root))
        shape = null
    }

    override fun onStart() {
        super.onStart()
        Sleep.recover(this)
        Hub.add(this)
        Sleep.watch(sleepChanged)
        Hub.connect()
    }

    private val sleepChanged = { shape = null; onUi(Hub.ui) }

    override fun onStop() {
        Sleep.unwatch(sleepChanged)
        Hub.remove(this)
        super.onStop()
    }

    private fun askPermission() {
        if (Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) { if (code == 1) Hub.connect() }

    // What the hub reports

    override fun onUi(ui: Ui) {
        // Rebuild only when different parts are shown. Otherwise just put in the new values.
        val s = ui.buds
        val next: Any = if (ui.status != Status.READY || s == null) listOf(ui.status, ui.name)
        else listOf(
            ui.name, ui.full, s.battery?.case != null, s.offWay, s.quietest, s.slots.map { Triple(it.index, it.isEmpty, it.name) }, ui.canLevel, s.spatialNow != null, s.eq.size,
            s.toggles.keys, s.shortcuts.map { it.button }, s.multipoint?.canSwitch, s.selfVoice != null, s.favorites != null, s.firmware,
        )
        if (next != shape) {
            shape = next
            binders.clear()
            root.removeAllViews()
            if (ui.status == Status.READY && s != null) buildReady(ui, s) else buildWaiting(ui)
        }
        if (s != null) binders.forEach { it(ui, s) }
    }

    override fun onNeedsMode(kind: Noise, slot: Int) {
        val half = kind == Noise.HALF
        val text = getString(if (half) R.string.half_text else R.string.need_text, slot)
        AlertDialog.Builder(this).setTitle(if (half) R.string.half_title else R.string.need_title).setMessage(text)
            .setPositiveButton(R.string.need_yes) { _, _ -> if (half && Sleep.running) Hub.setSleepLevel(mayCreate = true) else Hub.setNoise(kind, mayCreate = true) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    override fun onProblem(p: Problem, detail: String) {
        val s = when (p) {
            Problem.NO_FREE_SLOT -> R.string.p_no_slot
            Problem.NOT_CONFIRMED -> R.string.p_not_confirmed
            Problem.REFUSED -> R.string.p_refused
            Problem.LOST -> R.string.p_lost
        }
        Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    }

    // Screens

    private fun header(name: String, sub: String) {
        root.addView(kit.text(getString(R.string.app_name), 14f, kit.look.accent, bold = true), kit.wide())
        root.addView(kit.text(name, 26f, bold = true).apply { maxLines = 2 }, kit.wide(top = 2))
        root.addView(kit.text(sub, 14f, kit.look.dim), kit.wide(top = 2))
    }

    private fun buildWaiting(ui: Ui) {
        val text = when (ui.status) {
            Status.NO_PERMISSION -> R.string.st_permission
            Status.BT_OFF -> R.string.st_bt_off
            Status.NONE_PAIRED -> R.string.st_none
            Status.NOT_CONNECTED -> R.string.st_not_connected
            Status.CONNECTING, Status.READY -> R.string.st_connecting
            Status.NO_ANSWER -> R.string.st_no_answer
        }
        header(ui.name.ifEmpty { getString(R.string.your_buds) }, getString(text))
        if (ui.status == Status.CONNECTING) return
        val main = when (ui.status) {
            Status.NO_PERMISSION -> kit.button(getString(R.string.act_allow), true) { askPermission() }
            Status.BT_OFF, Status.NONE_PAIRED -> kit.button(getString(R.string.act_bt), true) { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            else -> kit.button(getString(R.string.act_retry), true) { Hub.connect() }
        }
        root.addView(main, kit.wide(top = 24))
        if (ui.status in setOf(Status.NONE_PAIRED, Status.NOT_CONNECTED, Status.NO_ANSWER)) {
            root.addView(kit.button(getString(R.string.act_pick)) { pickBuds() }, kit.wide(top = 10))
        }
    }

    @SuppressLint("MissingPermission")
    private fun pickBuds() {
        if (!Hub.allowed(this)) return askPermission()
        val all = Bluetooth.adapter(this)?.let(Bluetooth::pairedAudio).orEmpty()
        if (all.isEmpty()) return startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        AlertDialog.Builder(this).setTitle(R.string.act_pick)
            .setItems(all.map { it.name ?: "?" }.toTypedArray()) { _, i ->
                Hub.prefs(this).edit().putString("address", all[i].address).remove("channel").apply()
                Hub.disconnect()
                Hub.connect()
            }.show()
    }

    private fun buildReady(ui: Ui, s: BudsState) {
        header(ui.name, if (s.firmware.isEmpty()) getString(R.string.st_ready) else getString(R.string.fw, s.model.name, s.firmware.substringBefore('+')))
        battery(s)
        noise(ui, s)
        sleep(s)
        if (!ui.full) return
        modes(s)
        immersive(s)
        equalizer(s)
        touch(s)
        calls(s)
        extras()
        looks()
        footer(s)
    }

    private fun section(v: View) = root.addView(v, kit.wide(top = 14))

    private fun battery(s: BudsState) {
        val left = Ring(kit, getString(R.string.left))
        val right = Ring(kit, getString(R.string.right))
        val case = Ring(kit, getString(R.string.case_))
        val one = s.battery?.let { it.left == null && it.right == null && it.case == null } == true
        section(kit.row().apply {
            // 1st gen buds never mention the case, so there is no ring that could only show a dash.
            val rings = if (one) listOf(left) else listOfNotNull(left, right, case.takeIf { s.battery?.case != null })
            rings.forEach { addView(it, kit.share()) }
        })
        val alone = kit.text("", 13f, kit.look.accent).apply { gravity = Gravity.CENTER }
        root.addView(alone, kit.wide(top = 8))
        binders += { _, st ->
            val side = if (one) null else st.battery?.onlyOne
            alone.visibility = if (side == null) View.GONE else View.VISIBLE
            if (side != null) alone.text = getString(if (side == 1) R.string.only_right else R.string.only_left)
            left.set(if (one) st.battery?.any else st.battery?.left)
            right.set(st.battery?.right)
            case.set(st.battery?.case)
        }
    }

    private fun noise(ui: Ui, s: BudsState) {
        val card = kit.card(getString(R.string.noise))
        val first = s.quietest ?: Noise.OFF
        val half = first == Noise.HALF
        val kinds = listOf(first, Noise.ANC, Noise.AMBIENT)
        val choice = Choice(
            kit, listOf(getString(if (half) R.string.half else R.string.off), getString(R.string.anc), getString(R.string.ambient)),
            listOf(if (half) R.drawable.ic_half else R.drawable.ic_off, R.drawable.ic_anc, R.drawable.ic_ambient), 92,
        ) { Hub.setNoise(kinds[it]) }
        choice.enable(0, s.quietest != null)
        card.addView(choice, kit.wide(top = 12))
        val now = kit.text("", 15f, bold = true)
        card.addView(now, kit.wide(top = 12))
        binders += { u, st ->
            val name = st.current?.let(::slotName) ?: getString(R.string.mode_custom)
            val level = st.live?.cnc ?: st.current?.level
            now.text = when {
                u.pending != null || u.pendingMode != null -> getString(R.string.switching)
                st.noise == Noise.OFF || level == null -> getString(R.string.now_on, name)
                else -> getString(R.string.now_on_level, name, 10 - level)
            }
        }
        val note = kit.text("", 13f, kit.look.dim)
        card.addView(note, kit.wide(top = 10))
        binders += { u, st ->
            choice.select(kinds.indexOf(u.pending ?: st.noise), u.pending != null)
            val text = when {
                st.noise == Noise.HALF -> getString(R.string.half_tune)
                !half && st.offWay == OffWay.NONE -> getString(R.string.off_none)
                half -> getString(R.string.half_why)
                else -> ""
            }
            note.text = text
            note.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
        if (ui.canLevel || half) {
            // Without a live level, moving the slider also switches to the halfway mode, which has one.
            val slide = Slide(kit, getString(R.string.level), 0, 10, { it.toString() }) { v ->
                val st = Hub.ui.buds
                if (half && !(Hub.ui.canLevel && st?.current?.isHalf == false)) {
                    Hub.prefs(this).edit().putInt("halfLevel", v).apply()
                    Hub.setNoise(Noise.HALF)
                } else Hub.change { it.setLevel(v) }
            }
            card.addView(slide, kit.wide(top = 12))
            binders += { u, st -> if (u.pending == null) slide.set(10 - (st.live?.cnc ?: st.current?.level ?: 0)) }
        }
        if (s.quietest != null) {
            val (row, set) = kit.valueRow(getString(R.string.on_connect)) { pickStart() }
            card.addView(row, kit.wide(top = 8))
            binders += { _, st -> set(startName(Hub.startMode(this), st)) }
        }
        if (s.hasModes) {
            val prefs = Hub.prefs(this)
            val (row, set) = kit.switchRow(getString(R.string.announce)) { prefs.edit().putBoolean("announce", it).apply() }
            card.addView(row, kit.wide(top = 4))
            binders += { _, _ -> set(prefs.getBoolean("announce", false)) }
        }
        section(card)
    }

    private fun startName(m: String?, s: BudsState): String = when {
        m == null -> getString(R.string.start_none)
        m == Hub.QUIETEST -> getString(if (s.quietest == Noise.HALF) R.string.half else R.string.off)
        m == Noise.ANC.name -> getString(R.string.anc)
        m == Noise.AMBIENT.name -> getString(R.string.ambient)
        else -> m.substringAfter(' ').toIntOrNull().let { n -> s.slots.firstOrNull { it.index == n && !it.isEmpty } }?.let(::slotName) ?: getString(R.string.start_none)
    }

    private fun pickStart() {
        val s = Hub.ui.buds ?: return
        val own = s.slots.filter { !it.isEmpty && !it.isHalf && !it.isOurs && it.index != s.quiet && it.index != s.aware }
        val ids = listOf("none", Hub.QUIETEST, Noise.ANC.name, Noise.AMBIENT.name) + own.map { "slot ${it.index}" }
        val names = ids.map { startName(it.takeIf { id -> id != "none" }, s) }
        AlertDialog.Builder(this).setTitle(R.string.on_connect)
            .setSingleChoiceItems(names.toTypedArray(), ids.indexOf(Hub.startMode(this) ?: "none")) { d, i ->
                d.dismiss()
                Hub.prefs(this).edit().putString("startMode", ids[i]).apply()
                val b = Hub.ui.buds
                // Also the moment to save the mode for it, while someone is here to say yes.
                val saved = b?.offWay in setOf(OffWay.LIVE, OffWay.LEVEL_FLAG) || (if (b?.quietest == Noise.HALF) b.ourHalf else b?.ourOff) != null
                if (ids[i] == Hub.QUIETEST && b?.quietest != null && !saved) Hub.setNoise(b.quietest!!)
                onUi(Hub.ui)
            }.show()
    }

    private fun sleep(s: BudsState) {
        val card = kit.card(getString(R.string.sleep), getString(R.string.sleep_sub))
        val prefs = Hub.prefs(this)
        fun save(key: String, v: Int) = prefs.edit().putInt(key, v).apply()
        if (Sleep.running) {
            card.addView(Pup(this, kit) { Pal.show(this) }, kit.wide(top = 8))
            card.addView(kit.text(Sleep.status(this).orEmpty(), 15f, bold = true).apply { gravity = Gravity.CENTER }, kit.wide(top = 8))
            card.addView(kit.row().apply {
                addView(kit.button(getString(R.string.sleep_more)) { Sleep.more() }, kit.share())
                addView(kit.button(getString(R.string.sleep_stop), true) { Sleep.stop() }, kit.share(start = 10))
            }, kit.wide(top = 12))
        } else {
            val time = Slide(kit, getString(R.string.sleep_after), 1, 24, { getString(R.string.minutes, it * 5) }) { save("sleepMinutes", it * 5) }
            time.set(Sleep.minutes(this) / 5)
            card.addView(time, kit.wide(top = 12))
        }
        if (s.live != null || s.quietest == Noise.HALF) {
            val level = Slide(kit, getString(R.string.sleep_level), 0, 10, { it.toString() }) {
                save("sleepLevel", it)
                if (Sleep.running) Hub.setSleepLevel()
            }
            level.set(prefs.getInt("sleepLevel", Hub.SLEEP_LEVEL))
            card.addView(level, kit.wide(top = if (Sleep.running) 16 else 6))
        }
        val kinds = listOf(null) + Sound.entries
        val now = Sound.of(prefs.getString("sound", null))
        card.addView(kit.text(getString(R.string.sound), 14f), kit.wide(top = 8))
        val choice = Choice(kit, listOf(R.string.sound_none, R.string.sound_brown, R.string.sound_pink, R.string.sound_rain).map(::getString)) {
            prefs.edit().putString("sound", kinds[it]?.id).apply()
            sleepChanged()
        }
        choice.select(kinds.indexOf(now))
        card.addView(choice, kit.wide(top = 8))
        if (now != null) {
            val loud = Slide(kit, getString(R.string.sound_volume), 1, 100, { "$it%" }) { save("soundVolume", it) }
            loud.set(prefs.getInt("soundVolume", 20))
            card.addView(loud, kit.wide(top = 10))
            val (row, set) = kit.switchRow(getString(R.string.sound_night), getString(R.string.sound_night_sub)) { prefs.edit().putBoolean("soundAllNight", it).apply() }
            set(prefs.getBoolean("soundAllNight", false))
            card.addView(row, kit.wide())
        }
        if (!Sleep.running) card.addView(kit.button(getString(R.string.sleep_start), true) { Sleep.start(this) }, kit.wide(top = 12))
        section(card)
    }

    private fun extras() {
        val card = kit.card(getString(R.string.extras))
        val prefs = Hub.prefs(this)
        val (battery, setBattery) = kit.switchRow(getString(R.string.low_battery), getString(R.string.low_sub, LowBattery.LOW)) { on ->
            prefs.edit().putBoolean("lowBattery", on).apply()
            if (on) {
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                LowBattery.watch(this)
            }
        }
        setBattery(LowBattery.wanted(this))
        val (others, setOthers) = kit.switchRow(getString(R.string.others), getString(R.string.others_sub)) { Do.allowOtherApps(this, it) }
        setOthers(Do.otherAppsAllowed(this))
        card.addView(battery, kit.wide())
        card.addView(others, kit.wide(top = 6))
        section(card)
    }

    private fun slotName(s: Slot) = when {
        s.isHalf -> getString(R.string.half)
        s.name.isNotEmpty() && s.name != "None" -> s.name
        else -> getString(R.string.mode_n, s.index)
    }

    private fun modes(s: BudsState) {
        val used = s.slots.filter { !it.isEmpty }
        if (used.isEmpty()) return
        val card = kit.card(getString(R.string.modes), if (s.favorites != null) getString(R.string.modes_sub) else null)
        for (slot in used) {
            val name = kit.text(slotName(slot), 15f)
            val dot = kit.text("", 15f, kit.look.accent, bold = true)
            val row = kit.row().apply {
                minimumHeight = kit.dp(52)
                background = kit.pressable(kit.round(0, 12), 12)
                addView(name, kit.share())
                addView(dot)
                asButton()
                onTap { Hub.setMode(slot.index) }
            }
            val line = kit.row().apply { addView(row, kit.share()) }
            val star = kit.text("", 22f, kit.look.accent).apply {
                gravity = Gravity.CENTER
                background = kit.pressable(kit.round(0, 24), 24)
                asButton()
                setOnClickListener {
                    val now = Hub.ui.buds?.favorites ?: return@setOnClickListener
                    Hub.change { it.setFavorite(slot.index, slot.index !in now) }
                }
            }
            if (s.favorites != null) line.addView(star, LinearLayout.LayoutParams(kit.dp(48), kit.dp(48)))
            card.addView(line, kit.wide())
            binders += { u, st ->
                val on = (u.pendingMode ?: st.mode) == slot.index
                name.setTextColor(if (on) kit.look.accent else kit.look.text)
                dot.text = if (!on) "" else if (u.pendingMode != null) "…" else "●"
                row.isSelected = on
                val starred = st.favorites?.contains(slot.index) == true
                star.text = if (starred) "★" else "☆"
                star.contentDescription = "${slotName(slot)}, ${getString(if (starred) R.string.star_on else R.string.star_off)}"
            }
        }
        section(card)
    }

    private fun immersive(s: BudsState) {
        if (s.spatialNow == null) return
        val card = kit.card(getString(R.string.immersive))
        val choice = Choice(kit, listOf(R.string.off, R.string.still, R.string.motion).map(::getString)) { v -> Hub.change { it.setSpatial(v) } }
        card.addView(choice, kit.wide(top = 12))
        binders += { _, st -> choice.select(st.spatialNow ?: 0) }
        section(card)
    }

    private fun equalizer(s: BudsState) {
        if (s.eq.isEmpty()) return
        val card = kit.card(getString(R.string.eq))
        val names = listOf(R.string.bass, R.string.mid, R.string.treble)
        for (band in s.eq) {
            val label = names.getOrNull(band.id)?.let(::getString) ?: "${band.id}"
            val slide = Slide(kit, label, band.min, band.max, { if (it > 0) "+$it" else "$it" }) { v -> Hub.change { it.setEq(band.id, v) } }
            card.addView(slide, kit.wide(top = 10))
            binders += { _, st -> st.eq.firstOrNull { it.id == band.id }?.let { slide.set(it.value) } }
        }
        val flat = kit.button(getString(R.string.flat)) { Hub.change { b -> b.state.eq.forEach { b.setEq(it.id, 0) } } }
        card.addView(flat, kit.wide(top = 8))
        section(card)
    }

    private fun action(id: Int) = when (id) {
        1 -> getString(R.string.a_assistant)
        2 -> getString(R.string.a_anc)
        3 -> getString(R.string.a_battery)
        4 -> getString(R.string.a_play)
        8 -> getString(R.string.a_switch)
        10 -> getString(R.string.a_next)
        11 -> getString(R.string.a_prev)
        13 -> getString(R.string.a_wind)
        0, 14 -> getString(R.string.a_nothing)
        16 -> getString(R.string.a_spotify)
        17 -> getString(R.string.a_modes)
        19 -> getString(R.string.a_immersive)
        else -> getString(R.string.a_other, id)
    }

    private fun touch(s: BudsState) {
        val order = listOf(
            Toggle.TOUCH to R.string.t_touch, Toggle.AUTO_PAUSE to R.string.t_pause, Toggle.AUTO_ANSWER to R.string.t_answer,
            Toggle.AUTO_AWARE to R.string.t_aware, Toggle.REMEMBER_MODE to R.string.t_remember,
        ).filter { it.first in s.toggles }
        if (order.isEmpty() && s.shortcuts.isEmpty()) return
        val card = kit.card(getString(R.string.touch))
        for (sc in s.shortcuts.sortedByDescending { it.button }) {
            val title = getString(when (sc.button) { Shortcut.LEFT -> R.string.hold_left; Shortcut.RIGHT -> R.string.hold_right; else -> R.string.hold_any })
            val (row, set) = kit.valueRow(title) { pickAction(title, sc.button) }
            card.addView(row, kit.wide())
            binders += { _, st -> st.shortcuts.firstOrNull { it.button == sc.button }?.let { set(action(it.action)) } }
        }
        for ((t, name) in order) {
            val (row, set) = kit.switchRow(getString(name)) { on -> Hub.change { it.setToggle(t, on) } }
            card.addView(row, kit.wide())
            binders += { _, st -> set(st.toggles[t] == true) }
        }
        section(card)
    }

    private fun pickAction(title: String, button: Int) {
        val sc = Hub.ui.buds?.shortcuts?.firstOrNull { it.button == button } ?: return
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(sc.actions.map(::action).toTypedArray(), sc.actions.indexOf(sc.action)) { d, i ->
                d.dismiss()
                Hub.change { it.setShortcut(sc, sc.actions[i]) }
            }.show()
    }

    private fun calls(s: BudsState) {
        val multi = s.multipoint?.canSwitch == true
        if (!multi && s.selfVoice == null) return
        val card = kit.card(getString(R.string.calls))
        if (multi) {
            val (row, set) = kit.switchRow(getString(R.string.multipoint)) { on -> Hub.change { it.setMultipoint(on) } }
            card.addView(row, kit.wide())
            binders += { _, st -> set(st.multipoint?.on == true) }
        }
        if (s.selfVoice != null) {
            card.addView(kit.text(getString(R.string.self_voice), 15f), kit.wide(top = 10))
            val levels = listOf(0, 3, 2, 1) // the buds count off, high, medium, low
            val choice = Choice(kit, listOf(R.string.off, R.string.low, R.string.medium, R.string.high).map(::getString)) { i -> Hub.change { it.setSelfVoice(levels[i]) } }
            card.addView(choice, kit.wide(top = 10))
            binders += { _, st -> choice.select(levels.indexOf(st.selfVoice?.level)) }
        }
        section(card)
    }

    private fun looks() {
        val card = kit.card(getString(R.string.look))
        val row = kit.row()
        for (l in Look.all) {
            val swatch = View(this).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(l.accent, l.top)).apply {
                    cornerRadius = kit.dp(16f)
                    if (l == kit.look) setStroke(kit.dp(3), kit.look.text)
                }
                contentDescription = l.id
                isSelected = l == kit.look
                asButton()
                setOnClickListener {
                    Hub.prefs(this@MainActivity).edit().putString("look", l.id).apply()
                    setUp()
                    onUi(Hub.ui)
                }
            }
            row.addView(swatch, LinearLayout.LayoutParams(0, kit.dp(52), 1f).apply { if (row.childCount > 0) marginStart = kit.dp(10) })
        }
        card.addView(row, kit.wide(top = 12))
        section(card)
    }

    private fun footer(s: BudsState) {
        root.addView(kit.button(getString(R.string.check)) { startActivity(Intent(this, CheckActivity::class.java)) }, kit.wide(top = 14))
        if (s.offWay != OffWay.LIVE) for ((kind, slot) in listOf(Noise.HALF to s.ourHalf, Noise.OFF to s.ourOff)) {
            if (slot == null) continue
            root.addView(kit.button(getString(if (kind == Noise.HALF) R.string.remove_half else R.string.remove_off)) {
                Hub.prefs(this).edit().putString("startMode", "none").apply()
                Hub.change(done = { ok -> if (ok) Toast.makeText(this, R.string.removed, Toast.LENGTH_SHORT).show() }) { it.remove(kind) }
            }, kit.wide(top = 10))
        }
        root.addView(kit.text(getString(R.string.not_bose), 12f, kit.look.dim).apply { gravity = Gravity.CENTER }, kit.wide(top = 18))
    }
}

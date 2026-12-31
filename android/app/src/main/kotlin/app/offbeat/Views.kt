package app.offbeat

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Colors. Ember is the default. */
data class Look(val id: String, val top: Int, val bottom: Int, val card: Int, val well: Int, val accent: Int, val onAccent: Int, val text: Int, val dim: Int) {
    companion object {
        private fun c(v: Long) = v.toInt()
        val all = listOf(
            Look("ember", c(0xFF3A1810), c(0xFF170A07), c(0x14FFFFFF), c(0x33000000), c(0xFFFF9A62), c(0xFF2A0F06), c(0xFFFFF1EA), c(0xFFCDA899)),
            Look("lake", c(0xFF12455A), c(0xFF061C27), c(0x14FFFFFF), c(0x33000000), c(0xFF88D4D5), c(0xFF06262F), c(0xFFFFF4CF), c(0xFF9FC0C4)),
            Look("grape", c(0xFF2C1248), c(0xFF10071D), c(0x14FFFFFF), c(0x33000000), c(0xFFCFA2FF), c(0xFF210B38), c(0xFFF6EEFF), c(0xFFB5A3C9)),
            Look("black", c(0xFF000000), c(0xFF000000), c(0xFF141414), c(0xFF000000), c(0xFFE8E8E8), c(0xFF111111), c(0xFFFFFFFF), c(0xFFA0A0A0)),
        )

        fun of(id: String?) = all.firstOrNull { it.id == id } ?: all[0]
    }
}

class Kit(val c: Context, val look: Look) {
    private val density = c.resources.displayMetrics.density
    fun dp(v: Int) = (v * density).roundToInt()
    fun dp(v: Float) = v * density

    fun round(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius.toFloat()) }

    fun pressable(base: Drawable, radius: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(look.accent and 0xFFFFFF or 0x33000000), base, round(-1, radius))

    fun text(s: CharSequence, size: Float, color: Int = look.text, bold: Boolean = false) = TextView(c).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun column() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun card(title: String, sub: String? = null) = column().apply {
        background = round(look.card, 24)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        addView(text(title, 16f, bold = true).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        if (sub != null) addView(text(sub, 13f, look.dim), wide(top = 2))
    }

    fun wide(top: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { topMargin = dp(top) }

    fun share(start: Int = 0) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(start) }

    fun button(s: String, strong: Boolean = false, onClick: () -> Unit) = text(s, 15f, if (strong) look.onAccent else look.text, bold = true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = pressable(round(if (strong) look.accent else look.card, 24), 24)
        asButton()
        onTap { onClick() }
    }

    /** A row with a label, an optional second line and a switch. */
    fun switchRow(title: String, sub: String? = null, onChange: (Boolean) -> Unit): Pair<View, (Boolean) -> Unit> {
        val sw = Switch(c).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            thumbTintList = states(look.accent, look.dim)
            trackTintList = states(look.accent and 0xFFFFFF or 0x66000000, look.dim and 0xFFFFFF or 0x55000000)
        }
        val row = row().apply {
            minimumHeight = dp(56)
            background = pressable(round(0, 12), 12)
            addView(column().apply {
                addView(text(title, 15f))
                if (sub != null) addView(text(sub, 13f, look.dim))
            }, share())
            addView(sw, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name
                    info.isCheckable = true
                    info.isChecked = sw.isChecked
                }
            }
            onTap { sw.isChecked = !sw.isChecked; onChange(sw.isChecked) }
        }
        return row to { v: Boolean -> sw.isChecked = v }
    }

    private fun states(on: Int, off: Int) = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on, off))

    /** A row with a value on the right that opens a list. */
    fun valueRow(title: String, onClick: () -> Unit): Pair<View, (String) -> Unit> {
        val value = text("", 15f, look.accent)
        val row = row().apply {
            minimumHeight = dp(56)
            background = pressable(round(0, 12), 12)
            addView(text(title, 15f), share())
            addView(value)
            asButton()
            onTap { onClick() }
        }
        return row to { s: String -> value.text = s }
    }
}

/** A tap with a small buzz, so it is felt before the buds have answered. */
fun View.onTap(block: () -> Unit) = setOnClickListener {
    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    block()
}

fun View.asButton() {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = android.widget.Button::class.java.name
        }
    }
}

/** A few choices side by side, one of them on. */
class Choice(kit: Kit, labels: List<String>, icons: List<Int> = emptyList(), height: Int = 48, private val onPick: (Int) -> Unit) : LinearLayout(kit.c) {
    private val look = kit.look
    private val items = labels.mapIndexed { i, s ->
        kit.column().apply {
            gravity = Gravity.CENTER
            minimumHeight = kit.dp(height)
            isClickable = true
            isFocusable = true
            contentDescription = s
            if (icons.isNotEmpty()) addView(ImageView(kit.c).apply { setImageResource(icons[i]) }, LayoutParams(kit.dp(30), kit.dp(30)))
            addView(kit.text(s, if (icons.isEmpty()) 14f else 15f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, if (icons.isEmpty()) 0 else kit.dp(6), 0, 0) })
            onTap { if (this@Choice.isEnabled) onPick(i) }
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = host.isSelected
                }
            }
        }
    }
    private val on = kit.look.accent
    private val kitRef = kit

    init {
        orientation = HORIZONTAL
        background = kit.round(look.well, 20)
        val p = kit.dp(4)
        setPadding(p, p, p, p)
        items.forEachIndexed { i, v -> addView(v, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = p }) }
        select(-1)
    }

    /** @param waiting shown lighter until the buds confirm it. */
    fun select(index: Int, waiting: Boolean = false) = items.forEachIndexed { i, v ->
        val sel = i == index
        v.isSelected = sel
        v.background = kitRef.pressable(kitRef.round(if (sel) on else 0, 16), 16)
        v.background.alpha = if (sel && waiting) 120 else 255
        val color = if (sel) look.onAccent else look.text
        for (k in 0 until v.childCount) when (val c = v.getChildAt(k)) {
            is TextView -> c.setTextColor(color)
            is ImageView -> c.imageTintList = ColorStateList.valueOf(color)
        }
    }

    fun enable(index: Int, on: Boolean) {
        items[index].isEnabled = on
        items[index].alpha = if (on) 1f else 0.35f
    }
}

/** Battery ring with the percentage inside. */
class Ring(private val kit: Kit, private val label: String) : View(kit.c) {
    private var level: Int? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = kit.dp(5f) }
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val oval = RectF()

    init { set(null) }

    fun set(v: Int?) {
        level = v
        contentDescription = context.getString(R.string.battery_a11y, label, v?.let { "$it%" } ?: "—")
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (kit.dp(62f) + t.run { textSize = sp(13f); fontSpacing } + kit.dp(6f)).toInt())

    private fun sp(v: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    override fun onDraw(c: Canvas) {
        val r = kit.dp(28f)
        val x = width / 2f
        val y = kit.dp(31f)
        oval.set(x - r, y - r, x + r, y + r)
        p.color = kit.look.text and 0xFFFFFF or 0x22000000
        c.drawArc(oval, 0f, 360f, false, p)
        level?.let {
            p.color = if (it <= 15) 0xFFFF6B5E.toInt() else kit.look.accent
            c.drawArc(oval, -90f, 3.6f * it, false, p)
        }
        t.color = kit.look.text
        t.textSize = kit.dp(16f)
        c.drawText(level?.toString() ?: "—", x, y - (t.ascent() + t.descent()) / 2, t)
        t.color = kit.look.dim
        t.textSize = sp(13f)
        c.drawText(label, x, height - t.descent(), t)
    }
}

/** A slider that reports once, when the finger lifts, because every step is a message to the buds. */
class Slide(private val kit: Kit, private val label: String, private val min: Int, private val max: Int, private val show: (Int) -> String, private val onSet: (Int) -> Unit) : FrameLayout(kit.c) {
    private var value = min
    private var dragging = false
    private val number = kit.text("", 14f, kit.look.accent, bold = true)
    private val track = object : View(kit.c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            val pad = kit.dp(12f)
            val y = height / 2f
            val h = kit.dp(4f)
            fun x(v: Int) = pad + (width - 2 * pad) * (v - min) / (max - min)
            p.color = kit.look.text and 0xFFFFFF or 0x26000000
            r.set(pad, y - h, width - pad, y + h)
            c.drawRoundRect(r, h, h, p)
            p.color = kit.look.accent
            // An equalizer band fills from its middle, a level from its start.
            val from = x(if (min < 0) 0 else min)
            val to = x(value)
            r.set(minOf(from, to), y - h, maxOf(from, to), y + h)
            c.drawRoundRect(r, h, h, p)
            c.drawCircle(to, y, kit.dp(if (dragging) 12f else 10f), p)
        }
    }

    init {
        val top = kit.row().apply {
            addView(kit.text(label, 14f), kit.share())
            addView(number)
        }
        addView(kit.column().apply { addView(top); addView(track, kit.wide(height = kit.dp(40))) })
        isFocusable = true
        set(min)
    }

    fun set(v: Int) {
        if (dragging) return
        put(v)
    }

    private fun put(v: Int) {
        value = v.coerceIn(min, maxOf(min, max))
        number.text = show(value)
        contentDescription = "$label, ${show(value)}"
        track.invalidate()
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    private var startX = 0f
    private var startY = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val pad = kit.dp(12f)
        fun at() = (min + (e.x - pad) / (width - 2 * pad) * (max - min)).roundToInt()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = e.x; startY = e.y }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - startX) > kit.dp(6) && abs(e.x - startX) > abs(e.y - startY)) {
                    dragging = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) put(at())
            }
            MotionEvent.ACTION_UP -> { put(at()); dragging = false; track.invalidate(); performClick(); performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onSet(value) }
            MotionEvent.ACTION_CANCEL -> { dragging = false; track.invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.SeekBar::class.java.name
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: android.os.Bundle?): Boolean {
        val step = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
            else -> return super.performAccessibilityAction(action, args)
        }
        put(value + step)
        onSet(value)
        return true
    }
}

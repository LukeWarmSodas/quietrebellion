package app.offbeat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/** A chihuahua that naps while sleep mode is on. */
@SuppressLint("ViewConstructor")
class Pup(c: Context, private val kit: Kit) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coat = 0xFFD9A066.toInt()
    private val shade = 0xFFB97F48.toInt()
    private val cream = 0xFFF6E2C4.toInt()
    private val pink = 0xFFE7A08E.toInt()
    private val ink = 0xFF3A2216.toInt()
    private val path = Path()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), kit.dp(132))

    private inline fun Canvas.fill(color: Int, build: Path.() -> Unit) {
        path.reset(); path.build()
        p.style = Paint.Style.FILL; p.color = color
        drawPath(path, p)
    }

    private inline fun Canvas.line(color: Int, width: Float, build: Path.() -> Unit) {
        path.reset(); path.build()
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = width; p.color = color
        drawPath(path, p)
    }

    /** Drawn on a 200 by 120 grid. */
    override fun onDraw(c: Canvas) {
        val t = SystemClock.uptimeMillis() / 1000.0
        val breath = sin(t * 2 * PI / 4.2).toFloat() // one breath in about four seconds
        val s = height / 120f
        c.save()
        c.translate((width - 200 * s) / 2, 0f)
        c.scale(s, s)

        // Cushion
        c.fill(kit.look.accent and 0xFFFFFF or 0x55000000) { addOval(12f, 88f, 188f, 118f, Path.Direction.CW) }
        c.fill(kit.look.accent and 0xFFFFFF or 0x40000000) { addOval(24f, 86f, 176f, 108f, Path.Direction.CW) }

        // Curled up body, rising a little with each breath
        c.save()
        c.scale(1f + breath * 0.008f, 1f + breath * 0.03f, 112f, 102f)
        c.fill(coat) {
            moveTo(62f, 101f)
            cubicTo(66f, 66f, 92f, 48f, 122f, 49f)
            cubicTo(154f, 50f, 172f, 72f, 169f, 92f)
            cubicTo(168f, 101f, 160f, 104f, 146f, 104f)
            close()
        }
        // Haunch
        c.line(shade, 2.4f) { moveTo(128f, 99f); cubicTo(122f, 80f, 138f, 66f, 154f, 74f) }
        c.restore()
        // Tail around the side, and a back paw
        c.line(shade, 8f) { moveTo(166f, 92f); cubicTo(172f, 104f, 150f, 108f, 128f, 104f) }
        c.fill(cream) { addOval(112f, 96f, 136f, 106f, Path.Direction.CW) }

        // Head resting on the front paws
        c.save()
        c.translate(0f, -breath * 0.7f)
        ear(c, 46f, 60f, -34f)
        ear(c, 88f, 56f, 20f)
        c.fill(coat) {
            moveTo(34f, 80f)
            cubicTo(32f, 58f, 50f, 46f, 68f, 47f)
            cubicTo(88f, 48f, 100f, 62f, 97f, 80f)
            cubicTo(94f, 98f, 80f, 103f, 64f, 103f)
            cubicTo(46f, 103f, 36f, 96f, 34f, 80f)
            close()
        }
        // Blaze and muzzle
        c.fill(cream) {
            moveTo(64f, 50f)
            cubicTo(60f, 64f, 52f, 76f, 47f, 86f)
            cubicTo(44f, 98f, 54f, 103f, 64f, 103f)
            cubicTo(75f, 103f, 85f, 97f, 81f, 86f)
            cubicTo(76f, 76f, 69f, 64f, 68f, 50f)
            close()
        }
        // Closed eyes
        c.line(ink, 2.6f) { moveTo(42f, 77f); quadTo(48f, 82.5f, 54f, 78f) }
        c.line(ink, 2.6f) { moveTo(76f, 78f); quadTo(82f, 82.5f, 88f, 77f) }
        c.fill(ink) { moveTo(59f, 86f); quadTo(65f, 83f, 71f, 86f); quadTo(69f, 92f, 65f, 92.5f); quadTo(61f, 92f, 59f, 86f); close() }
        c.line(ink, 1.8f) { moveTo(65f, 92f); lineTo(65f, 95f); moveTo(58f, 95.5f); quadTo(61.5f, 98.5f, 65f, 95f); quadTo(68.5f, 98.5f, 72f, 95.5f) }
        c.restore()
        // Front paws
        c.fill(cream) { addRoundRect(40f, 98f, 63f, 108f, 5f, 5f, Path.Direction.CW); addRoundRect(66f, 98f, 89f, 108f, 5f, 5f, Path.Direction.CW) }
        c.line(shade, 1.4f) { moveTo(47f, 103f); lineTo(47f, 107f); moveTo(53f, 103f); lineTo(53f, 107f); moveTo(74f, 103f); lineTo(74f, 107f); moveTo(80f, 103f); lineTo(80f, 107f) }

        // Zs drifting up
        for (i in 0..2) {
            val k = ((t / 5 + i / 3.0) % 1).toFloat()
            val size = 5f + 6f * k
            val x = 104f + 26f * k + 3f * sin(k * 7f + i)
            val y = 46f - 36f * k
            val alpha = (sin(k * PI) * 210).toInt()
            c.line(kit.look.text and 0xFFFFFF or (alpha shl 24), 2f) { moveTo(x, y); lineTo(x + size, y); lineTo(x, y + size); lineTo(x + size, y + size) }
        }
        c.restore()
        if (isShown && animate) postInvalidateDelayed(66)
    }

    /** Off when the user switched animations off, and for still pictures. */
    private val animate = android.animation.ValueAnimator.areAnimatorsEnabled()

    /** One of those enormous ears. [lean] turns it around its base. */
    private fun ear(c: Canvas, x: Float, y: Float, lean: Float) {
        c.save()
        c.rotate(lean, x, y)
        c.fill(coat) { moveTo(x - 15f, y + 5f); cubicTo(x - 20f, y - 22f, x - 8f, y - 42f, x, y - 48f); cubicTo(x + 9f, y - 41f, x + 20f, y - 20f, x + 15f, y + 5f); close() }
        c.fill(pink) { moveTo(x - 8.5f, y + 2f); cubicTo(x - 12f, y - 18f, x - 5f, y - 31f, x, y - 37f); cubicTo(x + 6f, y - 31f, x + 12f, y - 17f, x + 8.5f, y + 2f); close() }
        c.restore()
    }
}

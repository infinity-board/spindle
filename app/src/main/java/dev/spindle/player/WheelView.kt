package dev.spindle.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * The touch wheel. Drag around the ring to step through lists, tap the centre
 * to select, and tap the four ring labels for menu / back, previous, next and
 * play-pause. Drawn in flat black and white with no animation for e-ink.
 */
class WheelView(context: Context) : View(context) {
    interface Listener {
        fun onStep(delta: Int)
        fun onCenter()
        fun onMenu()
        fun onPrev()
        fun onNext()
        fun onPlayPause()
    }

    var listener: Listener? = null

    private val d = resources.displayMetrics.density
    private val glyph = Color.rgb(0x78, 0x78, 0x78)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = glyph; style = Paint.Style.FILL }
    private val well = Paint(Paint.ANTI_ALIAS_FLAG)          // recess the wheel sits in
    private val wellEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xC6, 0xC6, 0xC6); style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val ringFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(40, 0, 0, 0) }
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x9C, 0x9C, 0x9C); strokeWidth = 1.5f * d }
    private val seamLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 1.2f * d }
    private val ringEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xA8, 0xA8, 0xA8); style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val groove = Paint(Paint.ANTI_ALIAS_FLAG)
    private val button = Paint(Paint.ANTI_ALIAS_FLAG)
    private val buttonDown = Paint(Paint.ANTI_ALIAS_FLAG)
    private val buttonEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xA4, 0xA4, 0xA4); style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = glyph; textAlign = Paint.Align.CENTER; letterSpacing = 0.05f
    }

    private var cx = 0f; private var cy = 0f; private var outer = 0f; private var inner = 0f
    /** Ring style: inner edge of the narrow outer band that holds the four controls. */
    private val bandIn get() = outer * 0.80f
    private var centerDown = false
    private var pressedSeg = -1 // 0 menu, 1 next, 2 play, 3 prev

    // Touch tracking
    private var downX = 0f; private var downY = 0f
    private var lastAngle = 0.0
    private var accum = 0.0
    private var rotated = false
    private var inCenter = false
    private var lastStepAt = 0L

    private val stepDegrees = 8.0 // finer steps: less finger travel per click

    /** "ring": four labelled sections on the wheel. "buttons": a row of round keys above a plain wheel. */
    var style: String = "ring"
        set(v) { field = v; layoutWheel(); invalidate() }
    private val keyX = FloatArray(4)   // prev, menu, play, next
    private val keyOrder = intArrayOf(3, 0, 2, 1) // the segment action each key triggers
    private var keyY = 0f; private var keyR = 0f
    private var downKey = -1
    private val keyFill = Array(4) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val keyDown = Array(4) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val keyHalo = Array(4) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val clicker = Clicker(context)

    fun applyFonts() {
        label.typeface = Fonts.bold(context)
        label.textSize = outer * 0.12f * Fonts.scale(context)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutWheel()

    private fun layoutWheel() {
        val w = width.toFloat(); val h = height.toFloat()
        if (w == 0f) return
        cx = w / 2f
        // Both styles share one centre point and one centre-button size, taken from the
        // 3rd-gen layout, so switching styles never moves where you press.
        keyR = w * 0.07f
        printed.textSize = keyR * 0.34f
        keyY = keyR + 16 * d
        val top = keyY + keyR + 24 * d
        val keysOuter = min(w * 0.34f, (h - top) / 2f - 12 * d)
        cy = top + (h - top) / 2f
        inner = keysOuter * 0.37f
        if (style == "buttons") {
            val span = w * ScreenView.PANEL_W // row is as wide as the screen
            for (i in 0 until 4) keyX[i] = (w - span) / 2f + keyR + i * (span - 2 * keyR) / 3f
            outer = keysOuter
            for (i in 0 until 4) {
                val x = keyX[i]
                // Soft pads: lit from above, gently darker at the rim, set in a faint shadow.
                keyFill[i].shader = RadialGradient(x, keyY - keyR * 0.35f, keyR * 1.25f,
                    intArrayOf(Color.WHITE, Color.rgb(0xF2, 0xF2, 0xF0), Color.rgb(0xDC, 0xDC, 0xDA)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
                keyDown[i].shader = RadialGradient(x, keyY + keyR * 0.2f, keyR * 1.25f,
                    intArrayOf(Color.rgb(0xDA, 0xDA, 0xD8), Color.rgb(0xE8, 0xE8, 0xE6), Color.rgb(0xD0, 0xD0, 0xCE)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
                keyHalo[i].shader = RadialGradient(x, keyY + 2 * d, keyR + 7 * d,
                    intArrayOf(Color.argb(55, 0, 0, 0), Color.argb(0, 0, 0, 0)), floatArrayOf(keyR / (keyR + 7 * d), 1f), Shader.TileMode.CLAMP)
            }
        } else {
            // The ring is bigger, so it grows around the shared centre as far as the edges allow.
            outer = minOf(w * 0.37f, h - cy - 12 * d, cy - 10 * d)
        }
        applyFonts()
        // The body dips into a shallow well around the wheel: darker at its top edge.
        shadeRing()
    }

    /** Ring-style gradients, oriented so light comes from opposite the gravity direction. */
    private fun shadeRing() {
        if (outer == 0f) return
        val lx = lightX; val ly = lightY
        fun lin(r: Float, from: Int, to: Int) =
            LinearGradient(cx - lx * r, cy - ly * r, cx + lx * r, cy + ly * r, from, to, Shader.TileMode.CLAMP)
        well.shader = lin(outer + 8 * d, Color.rgb(0xD2, 0xD2, 0xD0), Color.rgb(0xF4, 0xF4, 0xF2))
        ringFill.shader = RadialGradient(cx - lx * outer * 0.35f - ly * outer * 0.15f, cy - ly * outer * 0.35f + lx * outer * 0.15f, outer * 1.4f,
            intArrayOf(Color.WHITE, Color.rgb(0xF1, 0xF1, 0xF1), Color.rgb(0xD8, 0xD8, 0xD8)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        groove.shader = lin(inner + 6 * d, Color.rgb(0xB8, 0xB8, 0xB8), Color.rgb(0xE6, 0xE6, 0xE6))
        button.shader = lin(inner, Color.WHITE, Color.rgb(0xDA, 0xDA, 0xDA))
        buttonDown.shader = lin(inner, Color.rgb(0xC6, 0xC6, 0xC6), Color.rgb(0xE6, 0xE6, 0xE6))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(ScreenView.BODY)
        canvas.drawCircle(cx, cy, outer + 8 * d, well)
        if (style != "buttons") canvas.drawCircle(cx, cy, outer + 8 * d, wellEdge)
        canvas.drawCircle(cx, cy, outer, ringFill)

        if (style == "buttons") {
            canvas.drawColor(ScreenView.BODY)
            drawRecess(canvas, cx, cy, outer, false)
            drawRecess(canvas, cx, cy, inner + 5 * d, false)
            drawRecess(canvas, cx, cy, inner, centerDown, raised = true)
            drawKeys(canvas)
            return
        }

        // Shade a segment of the outer band while it is held down.
        if (pressedSeg >= 0) {
            val start = -135f + pressedSeg * 90f
            val o = RectF(cx - outer, cy - outer, cx + outer, cy + outer)
            val p = Path().apply {
                arcTo(o, start, 90f)
                val ir = bandIn
                arcTo(RectF(cx - ir, cy - ir, cx + ir, cy + ir), start + 90f, -90f)
                close()
            }
            canvas.drawPath(p, pressedFill)
        }

        // Four seams split the outer band into menu / next / play / previous.
        for (k in 0 until 4) {
            val a = Math.toRadians(45.0 + 90.0 * k)
            val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
            val r0 = bandIn; val r1 = outer
            canvas.drawLine(cx + ca * r0 + d, cy + sa * r0 + d, cx + ca * r1 + d, cy + sa * r1 + d, seamLight)
            canvas.drawLine(cx + ca * r0, cy + sa * r0, cx + ca * r1, cy + sa * r1, seam)
        }
        canvas.drawCircle(cx, cy, outer, ringEdge)

        // Small labels around the band.
        val mid = (outer + bandIn) / 2f
        val old = printed.textSize
        printed.textSize = (outer - bandIn) * 0.40f
        canvas.drawText("menu", cx, cy - mid + printed.textSize * 0.36f, printed)
        printed.textSize = old
        val g = (outer - bandIn) * 0.32f
        drawSkip(canvas, cx + mid, cy, g, forward = true)
        drawSkip(canvas, cx - mid, cy, g, forward = false)
        drawPlayPause(canvas, cx, cy + mid, g)

        // Inside the band: the scroll wheel, separated by a groove, then the centre button.
        canvas.drawCircle(cx, cy, bandIn - 3 * d, groove)
        canvas.drawCircle(cx, cy, bandIn - 3 * d, ringEdge)
        canvas.drawCircle(cx, cy, bandIn - 7 * d, ringFill)
        canvas.drawCircle(cx, cy, bandIn - 7 * d, ringEdge)
        drawCentre(canvas, soft = false)
    }

    private val printed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = glyph; textAlign = Paint.Align.CENTER; letterSpacing = 0.06f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val recessPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val lipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }

    /**
     * A shape moulded into the body: the same colour as the body, with a soft
     * shadow just inside its upper edge, a light lip along its lower edge and a
     * very faint rim. raised = a gently domed surface instead (the centre button).
     */
    /** Settings > Shading: how strong the moulded shading is drawn (fraction of full). */
    var shading = 0.3f
        set(v) { field = v; invalidate() }
    /** Direction the shading falls (unit vector in screen space); straight down unless Tilt is on. */
    private var lightX = 0f
    private var lightY = 1f
    fun setLight(x: Float, y: Float) {
        if (x != lightX || y != lightY) { lightX = x; lightY = y; shadeRing(); invalidate() }
    }
    private fun a(v: Int) = (v * shading).toInt().coerceIn(0, 255)

    private fun drawRecess(canvas: Canvas, x: Float, y: Float, r: Float, pressed: Boolean, raised: Boolean = false) {
        // E-ink flattens soft gradients, so the shading uses a crisp crescent
        // of shadow inside the top edge plus a clear mid-grey groove line.
        val shift = (r * 0.08f).coerceIn(3 * d, 7 * d)
        val crescent = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addCircle(x, y, r, Path.Direction.CW)
            addCircle(x + lightX * shift, y + lightY * shift, r, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(Path().apply { addCircle(x, y, r, Path.Direction.CW) })
        recessPaint.shader = null
        recessPaint.color = Color.argb(if (pressed) 60 else a(80), 0, 0, 0)
        canvas.drawPath(crescent, recessPaint)
        // A softer second band below it so the edge fades rather than steps.
        recessPaint.color = Color.argb(if (pressed) 25 else a(30), 0, 0, 0)
        val crescent2 = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addCircle(x + lightX * shift, y + lightY * shift, r, Path.Direction.CW)
            addCircle(x + lightX * shift * 2.2f, y + lightY * shift * 2.2f, r, Path.Direction.CW)
        }
        canvas.drawPath(crescent2, recessPaint)
        if (pressed) { recessPaint.color = Color.argb(24, 0, 0, 0); canvas.drawCircle(x, y, r, recessPaint) }
        canvas.restore()
        // Groove line round the edge.
        rimPaint.strokeWidth = 1.8f * d
        rimPaint.color = Color.argb(a(if (raised) 90 else 120), 0, 0, 0)
        canvas.drawCircle(x, y, r, rimPaint)
    }

    private fun drawKeys(canvas: Canvas) {
        val g = keyR * 0.34f
        for (i in 0 until 4) {
            val x = keyX[i]
            // Each key sits in its own small recess.
            drawRecess(canvas, x, keyY, keyR, downKey == i)
            when (i) {
                0 -> drawSkip(canvas, x, keyY, g, forward = false)
                1 -> {
                    // Printed on the case, so always a plain sans, whatever the screen font.
                    canvas.drawText("MENU", x, keyY + printed.textSize * 0.36f, printed)
                }
                2 -> drawPlayPause(canvas, x - g * 0.1f, keyY, g)
                3 -> drawSkip(canvas, x, keyY, g, forward = true)
            }
        }
    }

    private fun drawCentre(canvas: Canvas, soft: Boolean) {
        canvas.drawCircle(cx, cy, inner + 6 * d, groove)
        if (!soft) canvas.drawCircle(cx, cy, inner + 6 * d, ringEdge)
        canvas.drawCircle(cx, cy, inner, if (centerDown) buttonDown else button)
        if (!soft) canvas.drawCircle(cx, cy, inner, buttonEdge)
    }

    private fun tri(canvas: Canvas, x: Float, y: Float, g: Float, right: Boolean) {
        val p = Path()
        if (right) { p.moveTo(x - g / 2, y - g / 2); p.lineTo(x + g / 2, y); p.lineTo(x - g / 2, y + g / 2) }
        else { p.moveTo(x + g / 2, y - g / 2); p.lineTo(x - g / 2, y); p.lineTo(x + g / 2, y + g / 2) }
        p.close(); canvas.drawPath(p, fill)
    }

    private fun drawSkip(canvas: Canvas, x: Float, y: Float, g: Float, forward: Boolean) {
        val s = if (forward) 1 else -1
        tri(canvas, x - s * g * 0.6f, y, g, forward)
        tri(canvas, x + s * g * 0.3f, y, g, forward)
        val bx = x + s * (g * 0.85f)
        canvas.drawRect(bx - g * 0.09f, y - g / 2, bx + g * 0.09f, y + g / 2, fill)
    }

    private fun drawPlayPause(canvas: Canvas, x: Float, y: Float, g: Float) {
        tri(canvas, x - g * 0.6f, y, g, true)
        val w = g * 0.18f
        canvas.drawRect(x + g * 0.25f, y - g / 2, x + g * 0.25f + w, y + g / 2, fill)
        canvas.drawRect(x + g * 0.6f, y - g / 2, x + g * 0.6f + w, y + g / 2, fill)
    }

    private fun fire(seg: Int) = when (seg) {
        0 -> listener?.onMenu()
        1 -> listener?.onNext()
        2 -> listener?.onPlayPause()
        else -> listener?.onPrev()
    }

    /** -180..180 degrees, 0 = right, 90 = down. */
    private fun segment(a: Double) = when {
        a >= -135 && a < -45 -> 0
        a >= -45 && a < 45 -> 1
        a >= 45 && a < 135 -> 2
        else -> 3
    }

    private fun angleOf(x: Float, y: Float) = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble()))

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val r = hypot(e.x - cx, e.y - cy)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downKey = -1
                if (style == "buttons") {
                    for (i in 0 until 4) if (hypot(e.x - keyX[i], e.y - keyY) < keyR + 6 * d) {
                        downKey = i; invalidate(); return true
                    }
                }
                if (r > outer + 24 * d) return false
                downX = e.x; downY = e.y
                inCenter = r < inner
                lastAngle = angleOf(e.x, e.y)
                accum = 0.0; rotated = false
                if (inCenter) { centerDown = true; invalidate() }
                else if (r > bandIn && style == "ring") { pressedSeg = segment(lastAngle); invalidate() }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downKey >= 0) return true
                if (r < inner * 0.6f) return true // too close to the middle to read an angle
                val a = angleOf(e.x, e.y)
                var delta = a - lastAngle
                if (delta > 180) delta -= 360
                if (delta < -180) delta += 360
                lastAngle = a
                accum += delta
                while (abs(accum) >= stepDegrees) {
                    val dir = if (accum > 0) 1 else -1
                    accum -= dir * stepDegrees
                    if (!rotated && (centerDown || pressedSeg >= 0)) { centerDown = false; pressedSeg = -1; invalidate() }
                    rotated = true
                    val now = SystemClock.uptimeMillis()
                    // Spin fast to move faster through long lists.
                    val mult = if (now - lastStepAt < 35) 4 else if (now - lastStepAt < 70) 2 else 1
                    lastStepAt = now
                    clicker.tick()
                    listener?.onStep(dir * mult)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (downKey >= 0) {
                    val k = downKey; downKey = -1; invalidate()
                    if (hypot(e.x - keyX[k], e.y - keyY) < keyR + 12 * d) {
                        clicker.press()
                        fire(keyOrder[k])
                    }
                    return true
                }
                if (centerDown || pressedSeg >= 0) { centerDown = false; pressedSeg = -1; invalidate() }
                if (rotated || hypot(e.x - downX, e.y - downY) > 30 * d) return true
                clicker.press()
                if (inCenter) { listener?.onCenter(); return true }
                if (style == "ring" && hypot(downX - cx, downY - cy) > bandIn) fire(segment(angleOf(downX, downY)))
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (centerDown || pressedSeg >= 0) { centerDown = false; pressedSeg = -1; invalidate() }
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}

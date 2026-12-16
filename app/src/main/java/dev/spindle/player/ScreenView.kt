package dev.spindle.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View

class Row(val label: String, val detail: String = "", val arrow: Boolean = false, val action: () -> Unit)

sealed class Screen(val title: String)

class MenuScreen(
    title: String,
    var rows: List<Row> = emptyList(),
    val loader: (suspend () -> List<Row>)? = null,
) : Screen(title) {
    var sel = 0
    var top = 0
    var loading = loader != null
}

class NowPlayingScreen : Screen(ScreenView.CLOCK) {
    /** What the wheel does on this screen: "volume" or "seek". */
    var wheelMode = "volume"
}

class MessageScreen(title: String, val lines: List<String>, val big: String? = null) : Screen(title)

data class NowInfo(
    val counter: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val art: Bitmap? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val barLabel: String? = null, // shown instead of the progress bar, e.g. "Volume"
    val barValue: Float = 0f,
)

/** The upper "display": a title bar plus a list, the now-playing page, or a message. */
class ScreenView(context: Context) : View(context) {
    companion object {
        val BODY = Color.rgb(0xF7, 0xF7, 0xF5)
        val LCD = Color.rgb(0xE2, 0xE1, 0xDA)
        val INK = Color.rgb(0x26, 0x26, 0x26)
        /** A screen title that shows the current time instead. */
        const val CLOCK = "\u0000clock"
        const val PANEL_W = 0.74f      // screen width / body width
        const val PANEL_ASPECT = 0.80f // screen height / screen width
        const val TOP_GAP = 28f        // dp between the status bar and the screen
        const val BOTTOM_GAP = 18f
    }

    var screen: Screen? = null
        set(v) { field = v; invalidate() }
    var playing = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var now = NowInfo()
        set(v) { field = v; if (screen is NowPlayingScreen) invalidate() }
    /** Now Playing as centred text only, without album art. */
    var textOnlyNow = false
        set(v) { field = v; invalidate() }
    var onRowTapped: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val headerH = 40 * d
    /** Five rows fill the screen under the title bar. */
    var rowH = 44 * d
        private set
    private val pad = 16 * d

    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; textSize = 18 * d; typeface = Fonts.bold(context); textAlign = Paint.Align.CENTER
    }
    private val rowText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; textSize = 20 * d; typeface = Fonts.bold(context)
    }
    private val detail = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; textSize = 15 * d; typeface = Fonts.regular(context); textAlign = Paint.Align.RIGHT
    }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; textSize = 19 * d; typeface = Fonts.regular(context); textAlign = Paint.Align.CENTER
    }
    private val big = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; textSize = 44 * d; typeface = Fonts.bold(context)
        textAlign = Paint.Align.CENTER; letterSpacing = 0.15f
    }
    private val grey = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }

    /** Re-reads the chosen font (Settings > Font) and sizes it to match. */
    fun applyFonts() {
        val k = Fonts.scale(context)
        val b = Fonts.bold(context); val r = Fonts.regular(context)
        title.typeface = b; title.textSize = 18 * d * k
        rowText.typeface = b; rowText.textSize = 20 * d * k
        detail.typeface = r; detail.textSize = 15 * d * k
        body.typeface = r; body.textSize = 19 * d * k
        big.typeface = b; big.textSize = 44 * d * k
        invalidate()
    }

    init { applyFonts() }

    // Redraw on each new minute so the clock stays right.
    private val minute = object : Runnable {
        override fun run() {
            if (screen?.title == CLOCK) invalidate()
            postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 50)
        }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(minute) }
    override fun onDetachedFromWindow() { removeCallbacks(minute); super.onDetachedFromWindow() }

    val visibleRows: Int get() = ((ph - headerH) / rowH).toInt().coerceAtLeast(1)

    // The "LCD" sits inset in the body; all content is drawn in its coordinates.
    private var pw = 0
    private var ph = 0
    private val margin get() = 14 * d
    private val panel = RectF()
    private val lcdFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LCD }
    private val bezel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x8C, 0x8C, 0x8C); style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val bodyEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xD0, 0xD0, 0xD0); style = Paint.Style.STROKE; strokeWidth = 3 * d }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)

    // Screen size relative to the body width; the view is just tall enough for it.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (TOP_GAP * d + w * PANEL_W * PANEL_ASPECT + BOTTOM_GAP * d).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val pwid = w * PANEL_W
        panel.set((w - pwid) / 2f, TOP_GAP * d, (w + pwid) / 2f, TOP_GAP * d + pwid * PANEL_ASPECT)
        pw = panel.width().toInt(); ph = panel.height().toInt()
        rowH = (ph - headerH) / 5f
        shade.shader = android.graphics.LinearGradient(0f, panel.top, 0f, panel.top + 10 * d,
            Color.argb(90, 0, 0, 0), Color.argb(0, 0, 0, 0), android.graphics.Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(BODY)
        val r = 10 * d
        // Recessed window: a soft outer rim, the glass, and an inner shadow along the top edge.
        val rim = RectF(panel).apply { inset(-3 * d, -3 * d) }
        c.drawRoundRect(rim, r + 3 * d, r + 3 * d, bodyEdge)
        c.drawRoundRect(panel, r, r, lcdFill)
        c.drawRoundRect(panel, r, r, shade)
        c.drawRoundRect(panel, r, r, bezel)
        c.save()
        val clip = Path().apply { addRoundRect(panel, r, r, Path.Direction.CW) }
        c.clipPath(clip)
        c.translate(panel.left, panel.top)
        drawContent(c)
        c.restore()
    }

    private fun drawContent(c: Canvas) {
        val s = screen ?: return
        drawHeader(c, s.title)
        when (s) {
            is MenuScreen -> drawMenu(c, s)
            is NowPlayingScreen -> drawNow(c, s)
            is MessageScreen -> drawMessage(c, s)
        }
    }

    private fun ellipsize(t: String, p: TextPaint, w: Float) = TextUtils.ellipsize(t, p, w, TextUtils.TruncateAt.END).toString()

    private fun drawHeader(c: Canvas, raw: String) {
        val text = if (raw == CLOCK) android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date()) else raw
        c.drawText(ellipsize(text, title, pw - 120 * d), pw / 2f, headerH / 2f + title.textSize * 0.35f, title)
        c.drawRect(0f, headerH - 2 * d, pw.toFloat(), headerH, black)
        // Playback state, top left.
        val g = 13 * d; val x = pad; val y = headerH / 2f
        if (playing) {
            val p = Path().apply { moveTo(x, y - g / 2); lineTo(x + g, y); lineTo(x, y + g / 2); close() }
            c.drawPath(p, black)
        } else if (now.title.isNotEmpty()) {
            c.drawRect(x, y - g / 2, x + g * 0.35f, y + g / 2, black)
            c.drawRect(x + g * 0.65f, y - g / 2, x + g, y + g / 2, black)
        }
        // Battery, top right.
        val bw = 30 * d; val bh = 14 * d; val bx = pw - pad - bw - 3 * d; val by = y - bh / 2
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; style = Paint.Style.STROKE; strokeWidth = 2 * d }
        c.drawRect(bx, by, bx + bw, by + bh, outline)
        c.drawRect(bx + bw, y - bh * 0.22f, bx + bw + 3 * d, y + bh * 0.22f, black)
        val level = battery()
        val bars = ((level + 12) / 25).coerceIn(0, 4)
        val inner = bw - 6 * d; val segW = inner / 4
        for (i in 0 until bars) {
            val sx = bx + 3 * d + i * segW
            c.drawRect(sx, by + 3 * d, sx + segW - 2 * d, by + bh - 3 * d, black)
        }
    }

    private fun battery(): Int = try {
        (context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager)
            .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
    } catch (e: Exception) { 100 }

    private fun drawMenu(c: Canvas, m: MenuScreen) {
        if (m.loading) { centered(c, listOf("Loading…")); return }
        if (m.rows.isEmpty()) { centered(c, listOf("Nothing here")); return }
        val vis = visibleRows
        if (m.sel < m.top) m.top = m.sel
        if (m.sel >= m.top + vis) m.top = m.sel - vis + 1
        val overflow = m.rows.size > vis
        val sbW = 13 * d // scroll column, flush to the right edge of the screen
        val listRight = if (overflow) pw - sbW else pw.toFloat()
        val right = listRight - if (overflow) pad * 0.6f else pad
        for (i in 0 until vis) {
            val idx = m.top + i
            if (idx >= m.rows.size) break
            val row = m.rows[idx]
            val y0 = headerH + i * rowH
            val selected = idx == m.sel
            val fg = if (selected) LCD else INK
            if (selected) c.drawRect(0f, y0, listRight, y0 + rowH, black)
            rowText.color = fg; detail.color = fg
            val baseline = y0 + rowH / 2 + rowText.textSize * 0.35f
            var textRight = right
            if (row.arrow) {
                // A short, heavy chevron built from square steps, like a bitmap glyph.
                val u = 2.2f * d; val ax = right - 4 * u; val ay = y0 + rowH / 2
                val ap = Paint().apply { color = fg }
                for (k in -3..3) {
                    val dx = (3 - kotlin.math.abs(k)) * u
                    c.drawRect(ax + dx, ay + k * u - u / 2, ax + dx + 2 * u, ay + k * u + u / 2, ap)
                }
                textRight = ax - 10 * d
            }
            if (row.detail.isNotEmpty()) {
                val dw = detail.measureText(row.detail)
                c.drawText(row.detail, textRight, baseline, detail)
                textRight -= dw + 12 * d
            }
            c.drawText(ellipsize(row.label, rowText, textRight - pad), pad, baseline, rowText)
        }
        rowText.color = INK; detail.color = INK
        if (overflow) {
            // A framed column down the right side with a solid thumb, like old LCD players.
            val top = headerH; val bot = ph.toFloat()
            c.drawLine(listRight, top, listRight, bot, stroke)
            val inset = 3 * d
            val trackTop = top + inset; val trackBot = bot - inset - 6 * d // clear of the rounded corner
            val h = ((trackBot - trackTop) * vis / m.rows.size).coerceAtLeast(14 * d)
            val t = trackTop + (trackBot - trackTop - h) * m.top / (m.rows.size - vis).coerceAtLeast(1)
            c.drawRect(listRight + inset + d, t, pw - inset, t + h, black)
        }
    }

    private fun drawNow(c: Canvas, s: NowPlayingScreen) {
        val n = now
        if (n.title.isEmpty()) { centered(c, listOf("Nothing playing")); return }
        var y = headerH + 14 * d
        detail.textAlign = Paint.Align.LEFT
        c.drawText(n.counter, pad, y + detail.textSize, detail)
        detail.textAlign = Paint.Align.RIGHT
        y += detail.textSize + 14 * d

        val by = ph - 46 * d
        if (textOnlyNow) {
            // Centred title, artist and album, no art.
            val cp = TextPaint(rowText).apply { textAlign = Paint.Align.CENTER }
            val cs = TextPaint(body).apply { textAlign = Paint.Align.CENTER }
            val lines = wrap(n.title, cp, pw - 2 * pad, 2).map { it to cp } +
                wrap(n.artist, cs, pw - 2 * pad, 1).map { it to cs } +
                wrap(n.album, cs, pw - 2 * pad, 1).map { it to cs }
            val total = lines.sumOf { (it.second.textSize * 1.3f).toDouble() }.toFloat()
            var ty = y + (by - y - total) / 2f + cp.textSize
            for ((t, p) in lines) { c.drawText(t, pw / 2f, ty, p); ty += p.textSize * 1.3f }
        } else drawArtAndText(c, n, y, by)
        drawProgress(c, n, by)
    }

    private fun drawArtAndText(c: Canvas, n: NowInfo, y: Float, by: Float) {
        // Album art on the left, text on the right.
        val artSize = minOf(pw * 0.40f, by - y - 14 * d).coerceAtLeast(0f)
        val art = RectF(pad, y, pad + artSize, y + artSize)
        if (n.art != null) c.drawBitmap(n.art, Rect(0, 0, n.art.width, n.art.height), art, grey)
        c.drawRect(art, stroke)

        val tx = art.right + 16 * d; val tw = pw - tx - pad
        var ty = y + rowText.textSize
        for (line in wrap(n.title, rowText, tw, 3)) { c.drawText(line, tx, ty, rowText); ty += rowText.textSize * 1.2f }
        ty += 6 * d
        val small = TextPaint(body).apply { textAlign = Paint.Align.LEFT; textSize = 17 * d * Fonts.scale(context) }
        for (line in wrap(n.artist, small, tw, 2)) { c.drawText(line, tx, ty, small); ty += small.textSize * 1.25f }
        for (line in wrap(n.album, small, tw, 2)) { c.drawText(line, tx, ty, small); ty += small.textSize * 1.25f }

    }

    private fun drawProgress(c: Canvas, n: NowInfo, by: Float) {
        // Progress, or volume / seek while the wheel is turning.
        val bl = pad; val br = pw - pad
        val frac = if (n.barLabel != null) n.barValue
            else if (n.durationMs > 0) (n.positionMs.toFloat() / n.durationMs).coerceIn(0f, 1f) else 0f
        // Rounded track with a rounded fill inside it.
        val bh = 12 * d; val rr = bh / 2
        val track = RectF(bl, by, br, by + bh)
        c.drawRoundRect(track, rr, rr, stroke)
        val inset = 2.5f * d
        val fw = (br - bl - 2 * inset) * frac
        if (fw > 0) {
            val fr = (bh - 2 * inset) / 2
            c.drawRoundRect(RectF(bl + inset, by + inset, bl + inset + fw.coerceAtLeast(2 * fr), by + bh - inset), fr, fr, black)
        }
        val ly = by + 12 * d + detail.textSize + 6 * d
        detail.textAlign = Paint.Align.LEFT
        c.drawText(n.barLabel ?: time(n.positionMs), bl, ly, detail)
        detail.textAlign = Paint.Align.RIGHT
        val rightText = if (n.barLabel != null) "${(n.barValue * 100).toInt()}%" else "-" + time((n.durationMs - n.positionMs).coerceAtLeast(0))
        c.drawText(rightText, br, ly, detail)
    }

    private fun drawMessage(c: Canvas, s: MessageScreen) {
        if (s.big == null) { centered(c, s.lines); return }
        var y = headerH + 40 * d
        for (l in s.lines) {
            for (w in wrap(l, body, pw - 2 * pad, 4)) { c.drawText(w, pw / 2f, y, body); y += body.textSize * 1.3f }
            y += 6 * d
        }
        y += big.textSize + 10 * d
        c.drawText(s.big, pw / 2f, y, big)
    }

    private fun centered(c: Canvas, lines: List<String>) {
        var y = headerH + (ph - headerH) / 2f - (lines.size - 1) * body.textSize * 0.7f
        for (l in lines) {
            for (w in wrap(l, body, pw - 2 * pad, 3)) { c.drawText(w, pw / 2f, y, body); y += body.textSize * 1.4f }
        }
    }

    private fun wrap(text: String, p: TextPaint, w: Float, maxLines: Int): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var rest = text
        while (rest.isNotEmpty() && out.size < maxLines) {
            if (out.size == maxLines - 1 || p.measureText(rest) <= w) { out += ellipsize(rest, p, w); break }
            var n = p.breakText(rest, true, w, null)
            val space = rest.lastIndexOf(' ', n)
            if (space > 0) n = space
            out += rest.substring(0, n).trim()
            rest = rest.substring(n).trim()
        }
        return out
    }

    private fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val m = screen as? MenuScreen ?: return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) return true
        val ty = e.y - panel.top
        if (e.actionMasked == MotionEvent.ACTION_UP && ty > headerH && e.x in panel.left..panel.right) {
            val idx = m.top + ((ty - headerH) / rowH).toInt()
            if (idx in m.rows.indices) onRowTapped?.invoke(idx)
        }
        return true
    }
}

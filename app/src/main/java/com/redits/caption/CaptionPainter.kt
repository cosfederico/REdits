package com.redits.caption

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import com.redits.model.Align
import com.redits.model.Backdrop
import com.redits.model.Caption
import com.redits.model.CaptionStyle
import com.redits.model.CaptionTrack
import com.redits.model.Highlight
import com.redits.model.TextFit
import com.redits.model.Reveal
import com.redits.model.Word
import com.redits.model.moves
import com.redits.model.reveal
import com.redits.model.shown
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** One laid out word. Coordinates are pixels relative to the caption centre. */
class WordBox(val index: Int, val text: String, val style: CaptionStyle, val width: Float, val unit: Float) {
    var cx = 0f
    var cy = 0f
    var baseline = 0f
    var height = 0f
    var turn = 0f
    var line = 0
    var lineHeight = 0f
    val area get() = RectF(cx - width / 2, cy - lineHeight / 2, cx + width / 2, cy + lineHeight / 2)
}

private fun List<WordBox>.bounds() = RectF(minOf { it.area.left }, minOf { it.area.top }, maxOf { it.area.right }, maxOf { it.area.bottom })

class CaptionLayout(val boxes: List<WordBox>, val lines: Int, val width: Float, val height: Float, val shrink: Float)

/** Lines from edge to edge look better than a little more height filled. */
private const val FULL_WIDTH = 0.75f

object CaptionPainter {
    fun unit(w: Int, h: Int) = min(w, h) / 1080f

    private fun paint(s: CaptionStyle, unit: Float) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        val real = s.bold && Fonts.bends(s.font)
        typeface = Fonts.typeface(s.font, if (!real) s.weight else if (s.weight < 600) 700 else 900)
        isFakeBoldText = s.bold && !real
        if (s.italic) textSkewX = -0.22f
        textSize = s.size * unit
        letterSpacing = s.letterSpacing / s.size
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    fun layout(track: CaptionTrack, c: Caption, w: Int, h: Int, visible: (Int) -> Boolean = { true }): CaptionLayout {
        val base = track.styleOf(c)
        if (base.fit == TextFit.DYNAMIC) return fitted(track, c, base, w, h, visible)
        var shrink = 1f
        while (true) {
            val l = wrapped(track, c, base, w, h, shrink, visible)
            // Too long for the allowed lines, the area or the canvas: scale down instead of dropping words
            if (l.width <= base.width * w + 1 && holds(l, base, h) || shrink < 0.05f) return l
            shrink *= if (base.fit == TextFit.NONE) 0.93f else 0.98f
        }
    }

    private fun holds(l: CaptionLayout, s: CaptionStyle, h: Int) =
        if (s.fit == TextFit.NONE) l.lines <= s.maxLines && (l.lines == 1 || l.height <= h) else l.height <= s.height * h + 1

    /** Whether the words fit into one caption at their full size. */
    fun fits(track: CaptionTrack, words: List<Word>, style: CaptionStyle?, w: Int, h: Int): Boolean {
        val c = Caption(startUs = 0, endUs = 1, words = words, style = style)
        val s = track.styleOf(c)
        return s.fit == TextFit.DYNAMIC || wrapped(track, c, s, w, h, 1f) { true }.let { if (s.fit == TextFit.NONE) it.lines <= s.maxLines else holds(it, s, h) }
    }

    private fun measure(track: CaptionTrack, c: Caption, unit: Float, visible: (Int) -> Boolean): List<WordBox> = c.shown(track.censor) { track.styleOf(c, it) }.mapIndexedNotNull { i, t ->
        if (!visible(i) || t.isEmpty()) null else track.styleOf(c, c.words[i]).let { s -> WordBox(i, t, s, paint(s, unit).measureText(t), unit) }
    }

    /** Line breaks before each box, those of words that do not show included. */
    private fun breaks(c: Caption, boxes: List<WordBox>) = boxes.mapIndexed { n, b -> ((boxes.getOrNull(n - 1)?.index ?: -1) + 1..b.index).maxOf { c.words[it].breaks } }

    private fun gap(s: CaptionStyle, unit: Float) = paint(s, unit).measureText(" ") + s.wordSpacing * unit

    /** Breaks lines at the width of the area; [TextFit.JUSTIFY] then widens the gaps. */
    private fun wrapped(track: CaptionTrack, c: Caption, base: CaptionStyle, w: Int, h: Int, shrink: Float, visible: (Int) -> Boolean): CaptionLayout {
        val unit = unit(w, h) * shrink
        val max = base.width * w
        val gap = gap(base, unit)
        val lines = mutableListOf<MutableList<WordBox>>()
        var x = 0f
        val all = measure(track, c, unit, visible)
        val typed = breaks(c, all)
        val starts = all.filterIndexed { n, _ -> typed[n] > 0 }.toSet()
        all.forEachIndexed { n, b ->
            val breaks = typed[n]
            if (lines.isNotEmpty()) repeat(breaks - 1) { lines += mutableListOf<WordBox>() }
            if (lines.isEmpty() || breaks > 0 || x + gap + b.width > max) { lines += mutableListOf(b); x = b.width }
            else { lines.last() += b; x += gap + b.width }
        }
        val gaps = lines.mapIndexed { n, l ->
            val ends = n == lines.lastIndex || (lines[n + 1].firstOrNull()?.let { it in starts } ?: true)
            if (base.fit != TextFit.JUSTIFY || l.size < 2 || ends && base.align != Align.FULL) gap
            else maxOf(gap, (max - l.sumOf { it.width.toDouble() }.toFloat()) / (l.size - 1))
        }
        val blank = base.size * base.lineHeight * unit
        return place(lines, gaps, lines.map { l -> l.maxOfOrNull { it.style.size * it.style.lineHeight * unit } ?: blank }, base, w, h, shrink)
    }

    /** Finds the line breaks that cover most of the area when every line is scaled to its full width. */
    private fun fitted(track: CaptionTrack, c: Caption, base: CaptionStyle, w: Int, h: Int, visible: (Int) -> Boolean): CaptionLayout {
        val unit = unit(w, h)
        val gap = gap(base, unit)
        val all = measure(track, c, unit, visible)
        val n = all.size
        if (n == 0) return CaptionLayout(emptyList(), 0, 0f, 0f, 1f)
        val ends = FloatArray(n + 1); for (i in 0 until n) ends[i + 1] = ends[i] + all[i].width + gap
        fun width(a: Int, b: Int) = maxOf(1f, ends[b] - ends[a] - gap)
        val typed = breaks(c, all)
        val forced = BooleanArray(n) { it > 0 && typed[it] > 0 }
        // cost[k][j]: words before j on k lines of widths as even as possible; from: where the last of them starts
        val most = min(n, 40)
        val cost = Array(most + 1) { DoubleArray(n + 1) { Double.MAX_VALUE } }
        val from = Array(most + 1) { IntArray(n + 1) }
        cost[0][0] = 0.0
        for (k in 1..most) for (j in k..n) for (i in j - 1 downTo k - 1) {
            if (cost[k - 1][i] < Double.MAX_VALUE) {
                val v = width(i, j).toDouble()
                if (cost[k - 1][i] + v * v < cost[k][j]) { cost[k][j] = cost[k - 1][i] + v * v; from[k][j] = i }
            }
            // A typed break starts a line, so none can reach across it
            if (forced[i]) break
        }
        val wide = base.width * w; val high = base.height * h
        fun height(a: Int, b: Int) = (a until b).maxOf { all[it].style.size * all[it].style.lineHeight } * unit
        val options = (1..most).filter { cost[it][n] < Double.MAX_VALUE }.map { k ->
            val cuts = IntArray(k + 1); cuts[k] = n
            for (i in k downTo 1) cuts[i - 1] = from[i][cuts[i]]
            val total = (0 until k).sumOf { (height(cuts[it], cuts[it + 1]) * wide / width(cuts[it], cuts[it + 1])).toDouble() }.toFloat()
            cuts to total
        }
        // More typed breaks than lines to try, which takes over 40 of them: fall back to wrapping
        val (cuts, total) = options.maxByOrNull { (_, t) -> if (t <= high) t else high * high / t * FULL_WIDTH } ?: return wrapped(track, c, base.copy(fit = TextFit.NONE, maxLines = Int.MAX_VALUE), w, h, .3f, visible)
        val down = min(1f, high / total)
        val scales = (0 until cuts.size - 1).map { wide / width(cuts[it], cuts[it + 1]) * down }
        val lines = scales.mapIndexed { l, k -> all.subList(cuts[l], cuts[l + 1]).map { WordBox(it.index, it.text, it.style, it.width * k, unit * k) } }
        // Outlines and shadows keep their size, unless the letters get smaller than usual
        return place(lines, scales.map { gap * it }, scales.mapIndexed { l, k -> height(cuts[l], cuts[l + 1]) * k }, base, w, h, min(1f, scales.min()))
    }

    private fun place(lines: List<List<WordBox>>, gaps: List<Float>, heights: List<Float>, base: CaptionStyle, w: Int, h: Int, shrink: Float): CaptionLayout {
        val widths = lines.mapIndexed { n, l -> l.sumOf { it.width.toDouble() }.toFloat() + gaps[n] * maxOf(0, l.size - 1) }
        val block = if (base.fit == TextFit.NONE) widths.maxOrNull() ?: 0f else base.width * w
        var y = -heights.sum() / 2
        lines.forEachIndexed { n, line ->
            var left = when (base.align) { Align.LEFT -> -block / 2; Align.RIGHT -> block / 2 - widths[n]; else -> -widths[n] / 2 }
            line.forEach { b ->
                val m = paint(b.style, b.unit).fontMetrics
                b.cx = left + b.width / 2 + (b.style.x - base.x) * w
                b.cy = y + heights[n] / 2 + (b.style.y - base.y) * h
                b.baseline = -(m.ascent + m.descent) / 2
                b.height = b.style.size * b.unit
                b.turn = b.style.rotation - base.rotation
                b.line = n
                b.lineHeight = heights[n]
                left += b.width + gaps[n]
            }
            y += heights[n]
        }
        return CaptionLayout(lines.flatten(), lines.size, widths.maxOrNull() ?: 0f, heights.sum(), shrink)
    }

    /** What is on screen at a time; equal keys paint equal pixels. */
    class Frame(val caption: Caption, val alpha: FloatArray, val style: CaptionStyle, private val highlight: Highlight?, private val censor: Boolean) {
        val key: List<Any?> get() = listOf(caption, alpha.map { (it * 255).toInt() }, style, highlight, censor)
    }

    fun at(track: CaptionTrack, us: Long): Frame? {
        val c = track.items.firstOrNull { us >= it.startUs && us < it.endUs } ?: return null
        val s = track.styleOf(c)
        return Frame(c, c.reveal(us, s), s, track.highlight, track.censor).takeIf { f -> f.alpha.any { it > 0f } }
    }

    class Painted(val bitmap: Bitmap, val left: Int, val top: Int, val width: Int, val height: Int)

    /** Paints only the area the caption covers. [reuse] is recycled as pixel storage when large enough. */
    fun paint(track: CaptionTrack, f: Frame, w: Int, h: Int, reuse: Bitmap?): Painted? {
        val compact = f.style.reveal == Reveal.WORD || f.style.reveal == Reveal.ACCUMULATE
        val l = layout(track, f.caption, w, h) { !compact || f.alpha[it] > 0f }
        if (l.boxes.isEmpty()) return null
        val unit = unit(w, h) * l.shrink
        val place = Matrix().apply {
            postRotate(f.style.rotation)
            postTranslate(f.style.x * w, f.style.y * h)
        }
        val area = RectF()
        val back = f.style.backdrop
        l.boxes.forEach { b ->
            val sh = b.style.shadow
            val pad = b.height * 0.6f + (if (b.style.outline.on) b.style.outline.width * unit else 0f) +
                (if (sh.on) (sh.blur * 2 + sh.spread + maxOf(abs(sh.dx), abs(sh.dy))) * unit else 0f) + maxOf(if (back.on) back.pad else 0f, if (b.style.backdrop.on) b.style.backdrop.pad else 0f) * unit
            val r = RectF(-b.width / 2 - pad, -b.height / 2 - pad, b.width / 2 + pad, b.height / 2 + pad)
            Matrix().apply { postRotate(b.turn); postTranslate(b.cx, b.cy); postConcat(place) }.mapRect(r)
            if (area.isEmpty) area.set(r) else area.union(r)
        }
        // An animation can bring in what hangs over the edge
        val slack = if (f.style.moves) .25f else 0f
        if (!area.intersect(-slack * w, -slack * h, w * (1 + slack), h * (1 + slack))) return null
        val left = floor(area.left).toInt(); val top = floor(area.top).toInt()
        val bw = ceil(area.right).toInt() - left; val bh = ceil(area.bottom).toInt() - top
        if (bw <= 0 || bh <= 0) return null
        val bmp = if (reuse != null && reuse.allocationByteCount >= bw * bh * 4) reuse.apply { reconfigure(bw, bh, Bitmap.Config.ARGB_8888); eraseColor(0) }
        else Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(-left.toFloat(), -top.toFloat())
        canvas.concat(place)
        if (back.on) backdrop(canvas, if (back.lines) l.boxes.filter { f.alpha[it.index] > 0f }.groupBy { it.line }.values.toList() else listOf(l.boxes), back, l.boxes.maxOf { f.alpha[it.index] }, unit)
        // Marked words get a shape of their own, neighbours with the same one share it
        l.boxes.filter { f.alpha[it.index] > 0f && it.style.backdrop.on && it.style.backdrop != back }.fold(emptyList<List<WordBox>>()) { out, b ->
            val last = out.lastOrNull()
            if (last != null && last.last().let { it.index == b.index - 1 && it.line == b.line && it.style.backdrop == b.style.backdrop }) out.dropLast(1) + listOf(last + b) else out + listOf(listOf(b))
        }.forEach { g -> backdrop(canvas, listOf(g), g[0].style.backdrop.copy(lines = true), g.maxOf { f.alpha[it.index] }, unit) }
        val block = l.boxes.bounds()
        // Shadows, then outlines, then fills, so no word paints over its neighbour's letters
        for (pass in 0..2) l.boxes.forEachIndexed { i, b -> word(canvas, b, l.boxes.getOrNull(i + 1)?.takeIf { it.line == b.line && f.alpha[it.index] > 0f }, f.alpha[b.index], unit, pass, if (b.style.color == f.style.color && b.style.gradient == f.style.gradient) block else b.area) }
        return Painted(bmp, left, top, bw, bh)
    }

    private fun backdrop(canvas: Canvas, parts: List<List<WordBox>>, s: Backdrop, alpha: Float, unit: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val shape = Path()
        parts.forEach { b -> shape.op(Path().apply { addRoundRect(b.bounds().apply { inset(-s.pad * unit, -s.pad * unit * if (s.lines) .35f else 1f) }, s.radius * unit, s.radius * unit, Path.Direction.CW) }, Path.Op.UNION) }
        p.color = s.color; p.alpha = (s.opacity * alpha * 255).toInt().coerceIn(0, 255)
        canvas.drawPath(shape, p)
    }

    /** Runs across [area], measured from the centre of the word it paints. */
    private fun gradient(s: CaptionStyle, area: RectF, b: WordBox): Shader {
        val r = Math.toRadians(s.gradient.angle.toDouble())
        val dx = cos(r).toFloat(); val dy = sin(r).toFloat()
        val reach = (abs(dx) * area.width() + abs(dy) * area.height()) / 2
        val x = area.centerX() - b.cx; val y = area.centerY() - b.cy
        return LinearGradient(x - dx * reach, y - dy * reach, x + dx * reach, y + dy * reach, s.color, s.gradient.color, Shader.TileMode.CLAMP)
    }

    private fun word(canvas: Canvas, b: WordBox, next: WordBox?, alpha: Float, unit: Float, pass: Int, area: RectF) {
        if (alpha <= 0f) return
        val s = b.style
        val p = paint(s, b.unit)
        fun opacity(o: Float) = (o * alpha * 255).toInt().coerceIn(0, 255)
        var dx = 0f; var dy = 0f
        when (pass) {
            0 -> {
                if (!s.shadow.on) return
                p.color = s.shadow.color; p.alpha = opacity(s.shadow.opacity)
                p.style = Paint.Style.FILL_AND_STROKE
                p.strokeWidth = (s.shadow.spread * 2 + if (s.outline.on) s.outline.width * 2 else 0f) * unit
                if (s.shadow.blur > 0) p.maskFilter = BlurMaskFilter(s.shadow.blur * unit, BlurMaskFilter.Blur.NORMAL)
                dx = s.shadow.dx * unit; dy = s.shadow.dy * unit
            }
            1 -> {
                if (!s.outline.on || s.outline.width <= 0) return
                p.color = s.outline.color; p.alpha = opacity(1f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = s.outline.width * 2 * unit
            }
            else -> { p.color = s.color; if (s.gradient.on) p.shader = gradient(s, area, b); p.alpha = opacity(1f) }
        }
        canvas.save()
        canvas.translate(b.cx + dx, b.cy + dy)
        canvas.rotate(b.turn)
        canvas.drawText(b.text, -b.width / 2, b.baseline, p)
        // Lines go on under the gap when the next word has one too
        fun rule(y: Float, thick: Float, on: (CaptionStyle) -> Boolean) {
            if (on(s)) canvas.drawRect(-b.width / 2, y - thick / 2, b.width / 2 + if (next != null && on(next.style)) maxOf(0f, next.cx - next.width / 2 - b.cx - b.width / 2) else 0f, y + thick / 2, p)
        }
        rule(b.baseline + b.height * .13f, b.height * .065f) { it.underline }
        rule(b.baseline - b.height * .27f, b.height * .065f) { it.strike }
        canvas.restore()
    }
}

package com.redits.caption

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import com.redits.model.Caption
import com.redits.model.CaptionStyle
import com.redits.model.CaptionTrack
import com.redits.model.Reveal
import com.redits.model.Word
import com.redits.model.moves
import com.redits.model.reveal
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** One laid out word. Coordinates are pixels relative to the caption centre. */
class WordBox(val index: Int, val text: String, val style: CaptionStyle, val width: Float) {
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

object CaptionPainter {
    fun unit(w: Int, h: Int) = min(w, h) / 1080f

    private fun paint(s: CaptionStyle, unit: Float) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Fonts.typeface(s.font, s.weight)
        textSize = s.size * unit
        letterSpacing = s.letterSpacing / s.size
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private fun shown(s: CaptionStyle, t: String) = if (s.uppercase) t.uppercase() else t

    fun layout(track: CaptionTrack, c: Caption, w: Int, h: Int, visible: (Int) -> Boolean = { true }): CaptionLayout {
        val base = track.styleOf(c)
        var shrink = 1f
        while (true) {
            val l = layoutAt(track, c, base, w, h, shrink, visible)
            // Too long for the allowed lines or the canvas: scale down instead of dropping words
            if (l.lines <= base.maxLines && l.width <= base.width * w + 1 && (l.lines == 1 || l.height <= h) || shrink < 0.05f) return l
            shrink *= 0.93f
        }
    }

    fun fits(track: CaptionTrack, words: List<Word>, style: CaptionStyle?, w: Int, h: Int): Boolean {
        val c = Caption(startUs = 0, endUs = 1, words = words, style = style)
        return layoutAt(track, c, track.styleOf(c), w, h, 1f) { true }.lines <= track.styleOf(c).maxLines
    }

    private fun layoutAt(
        track: CaptionTrack, c: Caption, base: CaptionStyle, w: Int, h: Int, shrink: Float, visible: (Int) -> Boolean,
    ): CaptionLayout {
        val unit = unit(w, h) * shrink
        val max = base.width * w
        val gap = paint(base, unit).measureText(" ") + base.wordSpacing * unit
        val lines = mutableListOf<MutableList<WordBox>>()
        var x = 0f
        c.words.forEachIndexed { i, word ->
            if (!visible(i)) return@forEachIndexed
            val s = track.styleOf(c, word)
            val text = shown(s, word.text)
            val b = WordBox(i, text, s, paint(s, unit).measureText(text))
            if (lines.isNotEmpty()) repeat(word.breaks - 1) { lines += mutableListOf<WordBox>() }
            if (lines.isEmpty() || word.breaks > 0 || x + gap + b.width > max) { lines += mutableListOf(b); x = b.width }
            else { lines.last() += b; x += gap + b.width }
        }
        val heights = lines.map { l -> (l.maxOfOrNull { it.style.size * it.style.lineHeight } ?: (base.size * base.lineHeight)) * unit }
        val widths = lines.map { l -> l.sumOf { it.width.toDouble() }.toFloat() + gap * (l.size - 1) }
        var y = -heights.sum() / 2
        lines.forEachIndexed { n, line ->
            var left = -widths[n] / 2
            line.forEach { b ->
                val m = paint(b.style, unit).fontMetrics
                b.cx = left + b.width / 2 + (b.style.x - base.x) * w
                b.cy = y + heights[n] / 2 + (b.style.y - base.y) * h
                b.baseline = -(m.ascent + m.descent) / 2
                b.height = b.style.size * unit
                b.turn = b.style.rotation - base.rotation
                b.line = n
                b.lineHeight = heights[n]
                left += b.width + gap
            }
            y += heights[n]
        }
        return CaptionLayout(lines.flatten(), lines.size, widths.maxOrNull() ?: 0f, heights.sum(), shrink)
    }

    /** What is on screen at a time; equal keys paint equal pixels. */
    class Frame(val caption: Caption, val alpha: FloatArray, val style: CaptionStyle) {
        val key: List<Any> get() = listOf(caption, alpha.map { (it * 255).toInt() }, style)
    }

    fun at(track: CaptionTrack, us: Long): Frame? {
        val c = track.items.firstOrNull { us >= it.startUs && us < it.endUs } ?: return null
        val s = track.styleOf(c)
        return Frame(c, c.reveal(us, s), s).takeIf { f -> f.alpha.any { it > 0f } }
    }

    class Painted(val bitmap: Bitmap, val left: Int, val top: Int, val width: Int, val height: Int)

    /** Paints only the area the caption covers. [reuse] is recycled as pixel storage when large enough. */
    fun paint(track: CaptionTrack, f: Frame, w: Int, h: Int, reuse: Bitmap?): Painted? {
        val compact = f.style.reveal == Reveal.WORD || f.style.reveal == Reveal.ACCUMULATE
        val l = layout(track, f.caption, w, h) { !compact || f.alpha[it] > 0f }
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
                (if (sh.on) (sh.blur * 2 + sh.spread + maxOf(abs(sh.dx), abs(sh.dy))) * unit else 0f) + (if (back.on) back.pad * unit else 0f)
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
        if (back.on) backdrop(canvas, l, f, unit)
        val block = l.boxes.bounds()
        // Shadows, then outlines, then fills, so no word paints over its neighbour's letters
        for (pass in 0..2) l.boxes.forEach { b -> word(canvas, b, f.alpha[b.index], unit, pass, if (b.style.color == f.style.color && b.style.gradient == f.style.gradient) block else b.area) }
        return Painted(bmp, left, top, bw, bh)
    }

    private fun backdrop(canvas: Canvas, l: CaptionLayout, f: Frame, unit: Float) {
        val s = f.style.backdrop
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // Lines grow with the words that are there, a box stands from the first one on
        val parts = if (s.lines) l.boxes.filter { f.alpha[it.index] > 0f }.groupBy { it.line }.values else listOf(l.boxes)
        val shape = android.graphics.Path()
        parts.forEach { b -> shape.op(android.graphics.Path().apply { addRoundRect(b.bounds().apply { inset(-s.pad * unit, -s.pad * unit * if (s.lines) .35f else 1f) }, s.radius * unit, s.radius * unit, android.graphics.Path.Direction.CW) }, android.graphics.Path.Op.UNION) }
        p.color = s.color; p.alpha = (s.opacity * l.boxes.maxOf { f.alpha[it.index] } * 255).toInt().coerceIn(0, 255)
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

    private fun word(canvas: Canvas, b: WordBox, alpha: Float, unit: Float, pass: Int, area: RectF) {
        if (alpha <= 0f) return
        val s = b.style
        val p = paint(s, unit)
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
        canvas.restore()
    }
}

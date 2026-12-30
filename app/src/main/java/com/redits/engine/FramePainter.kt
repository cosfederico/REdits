package com.redits.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import com.redits.model.FrameKind
import com.redits.model.VideoFrame
import kotlin.math.min
import kotlin.math.roundToInt

/** Paints the frame around a picture. Everything is measured by the short side, and what repeats is spread evenly over a side. */
object FramePainter {
    fun paint(f: VideoFrame, w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        val unit = min(w, h).toFloat()
        val size = f.size * unit
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = f.color }
        val whole = RectF(0f, 0f, w.toFloat(), h.toFloat())
        /** Fills all around a window with round corners. */
        fun around(hole: RectF) {
            // The corners of a window can only be as round as half of it
            val r = min(f.radius * unit, min(hole.width(), hole.height()) / 2)
            c.drawPath(Path().apply { fillType = Path.FillType.EVEN_ODD; addRect(whole, Path.Direction.CW); addRoundRect(hole, r, r, Path.Direction.CW) }, fill)
        }
        when (f.kind) {
            FrameKind.NONE -> Unit
            FrameKind.ROUNDED -> around(RectF(size, size, w - size, h - size))
            FrameKind.BARS -> { c.drawRect(0f, 0f, w.toFloat(), size, fill); c.drawRect(0f, h - size, w.toFloat(), h.toFloat(), fill) }
            FrameKind.POLAROID -> around(RectF(size, size, w - size, h - size * 3.4f))
            FrameKind.FILM -> film(c, f, w.toFloat(), h.toFloat(), size, ::around)
            FrameKind.CAMERA -> camera(c, f, w.toFloat(), h.toFloat(), size, unit)
        }
    }

    /** Stands in for a video or an image that is missing. Border and text keep to the middle, [part] of the width and height. */
    fun missing(name: String, w: Int, h: Int, part: Pair<Float, Float>): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        val inW = w * part.first; val inH = h * part.second
        val unit = min(inW, inH)
        val yellow = 0xFFFFC23D.toInt()
        c.drawColor(0xFF1F1F1F.toInt())
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = yellow; style = Paint.Style.STROKE; strokeWidth = unit * .02f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        val edge = unit * .01f
        c.drawRect((w - inW) / 2 + edge, (h - inH) / 2 + edge, (w + inW) / 2 - edge, (h + inH) / 2 - edge, line)
        val x = w / 2f; val top = h / 2f - unit * .24f; val s = unit * .24f
        c.drawPath(Path().apply { moveTo(x, top); lineTo(x + s * .58f, top + s); lineTo(x - s * .58f, top + s); close() }, line)
        c.drawLine(x, top + s * .38f, x, top + s * .64f, line)
        c.drawPoint(x, top + s * .82f, line)
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = unit * .1f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText("Missing media", x, top + s + unit * .16f, text)
        text.color = 0xFFB0B0B0.toInt(); text.textSize = unit * .062f; text.typeface = Typeface.DEFAULT
        c.drawText(TextUtils.ellipsize(name, text, inW - unit * .16f, TextUtils.TruncateAt.MIDDLE).toString(), x, top + s + unit * .27f, text)
    }

    /** The film runs along the long side. */
    private fun film(c: Canvas, f: VideoFrame, w: Float, h: Float, band: Float, around: (RectF) -> Unit) {
        val tall = h > w
        val end = band * .22f
        around(if (tall) RectF(band, end, w - band, h - end) else RectF(end, band, w - end, h - band))
        val dark = Color.luminance(f.color) < .5f
        val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xFFF4EDE0.toInt() else 0xFF15120F.toInt() }
        val length = if (tall) h else w
        val count = (length / (band * .74f)).roundToInt().coerceAtLeast(1)
        val step = length / count
        val along = step * .52f; val across = band * .46f
        for (i in 0 until count) for (far in listOf(false, true)) {
            val at = step * (i + .5f); val mid = (if (far) (if (tall) w else h) - band / 2 else band / 2)
            val r = if (tall) RectF(mid - across / 2, at - along / 2, mid + across / 2, at + along / 2) else RectF(at - along / 2, mid - across / 2, at + along / 2, mid + across / 2)
            c.drawRoundRect(r, along * .22f, along * .22f, hole)
        }
    }

    private fun camera(c: Canvas, f: VideoFrame, w: Float, h: Float, edge: Float, unit: Float) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = f.color; style = Paint.Style.STROKE; strokeWidth = unit * .006f; strokeCap = Paint.Cap.SQUARE }
        val arm = unit * .1f
        for (x in listOf(edge to 1, w - edge to -1)) for (y in listOf(edge to 1, h - edge to -1)) {
            c.drawLine(x.first, y.first, x.first + arm * x.second, y.first, line)
            c.drawLine(x.first, y.first, x.first, y.first + arm * y.second, line)
        }
        val cross = unit * .035f
        c.drawLine(w / 2 - cross, h / 2, w / 2 + cross, h / 2, line); c.drawLine(w / 2, h / 2 - cross, w / 2, h / 2 + cross, line)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = f.color; textSize = unit * .045f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        val x = edge + unit * .04f; val y = edge + unit * .06f
        c.drawCircle(x + unit * .014f, y, unit * .014f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF3B30.toInt() })
        c.drawText("REC", x + unit * .045f, y - (text.ascent() + text.descent()) / 2, text)
        // A battery with one of its three parts used
        val bw = unit * .075f; val bh = unit * .036f; val r = w - edge - unit * .045f
        c.drawRect(r - bw, y - bh / 2, r, y + bh / 2, line)
        val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = f.color }
        c.drawRect(r, y - bh / 5, r + unit * .009f, y + bh / 5, solid)
        for (i in 0..1) c.drawRect(r - bw + unit * .009f + i * bw * .29f, y - bh / 2 + unit * .009f, r - bw + unit * .009f + i * bw * .29f + bw * .22f, y + bh / 2 - unit * .009f, solid)
    }
}

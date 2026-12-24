package com.redits.ui.editor

import android.view.HapticFeedbackConstants
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.redits.audio.gainToDb
import com.redits.caption.CaptionPainter
import com.redits.data.Store
import com.redits.model.*
import com.redits.engine.sizeOn
import com.redits.ui.Tone
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Composable
fun Preview(e: Editor, modifier: Modifier = Modifier) = BoxWithConstraints(modifier, Alignment.Center) {
    val p = e.project
    val ratio = p.width.toFloat() / p.height
    val wide = maxWidth / maxHeight > ratio
    val w = if (wide) maxHeight * ratio else maxWidth
    val h = if (wide) maxHeight else maxWidth / ratio
    Box(Modifier.size(w, h).background(Color.Black)) {
        AndroidView({ c ->
            SurfaceView(c).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {}
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = e.player.setSurface(holder.surface, width, height)
                    override fun surfaceDestroyed(holder: SurfaceHolder) = e.player.setSurface(null)
                })
            }
        }, Modifier.fillMaxSize())
        val clip = e.clip
        if (e.panel == Panel.CROP && clip != null) CropOverlay(e, clip) else Touch(e)
    }
}

private const val PAD = 8
private val SIDES = listOf(-1, 0, 1).flatMap { x -> listOf(-1, 0, 1).map { y -> IntOffset(x, y) } } - IntOffset.Zero

/** A caption or a text layer; a layer comes as a track with one caption. */
private class Shown(val track: CaptionTrack, val caption: Caption, val select: (String?) -> Sel = { Sel.OfCaption(caption.id, setOfNotNull(it)) })

private fun shown(t: TextLayer) = t.track.let { Shown(it, it.items[0]) { w -> Sel.OfText(t.id, setOfNotNull(w)) } }

private fun Offset.turned(degrees: Float): Offset {
    val r = Math.toRadians(degrees.toDouble())
    return Offset((x * cos(r) - y * sin(r)).toFloat(), (x * sin(r) + y * cos(r)).toFloat())
}

@Composable
private fun Touch(e: Editor) {
    val position by e.player.position.collectAsState()
    val view = LocalView.current
    val d = LocalDensity.current.density
    var guideX by remember { mutableStateOf(false) }
    var guideY by remember { mutableStateOf(false) }

    fun selected(): Shown? = e.caption?.let { Shown(e.project.captions, it) } ?: e.text?.let(::shown)

    /** Texts on screen, front to back. */
    fun visible(): List<Shown> = e.project.let { p ->
        val t = p.sample(position)
        val (over, under) = p.texts.filter { !it.hidden && t >= it.startUs && t < it.endUs }.asReversed().partition { it.above }
        over.map(::shown) + listOfNotNull(p.captions.items.takeIf { !p.captions.hidden }?.firstOrNull { t >= it.startUs && t < it.endUs }?.let { Shown(p.captions, it) }) + under.map(::shown)
    }

    /** Frontmost overlay clip under a point. */
    fun clipAt(o: Offset, size: IntSize): Clip? = e.project.let { p ->
        p.placed().lastOrNull { q ->
            val m = Store.media.value[q.clip.mediaId]
            q.track != MAIN && position in q && p.overlays.none { it.id == q.track && it.hidden } && m != null && q.clip.let { c ->
                val (w, h) = c.sizeOn(m, size.width.toFloat(), size.height.toFloat())
                val at = (o - Offset(size.width * (.5f + c.x), size.height * (.5f + c.y))).turned(-c.rotation)
                abs(at.x) < w / 2 && abs(at.y) < h / 2
            }
        }?.clip
    }

    /** Box of a text (or of one word) around its centre, in view pixels. */
    fun frame(c: Shown, word: String?, size: IntSize): Triple<Offset, Size, Float> {
        val s = c.track.styleOf(c.caption)
        val l = CaptionPainter.layout(c.track, c.caption, size.width, size.height)
        val at = Offset(s.x * size.width, s.y * size.height)
        if (word == null && s.fit != TextFit.NONE) return Triple(at, Size(s.width * size.width, s.height * size.height), s.rotation)
        val b = word?.let { id -> l.boxes.find { c.caption.words[it.index].id == id } }
        if (word == null) return Triple(at, Size(l.width, l.height), s.rotation)
        // Words that do not show, like hidden punctuation, are nowhere to be tapped
        if (b == null) return Triple(Offset(-10_000f, -10_000f), Size.Zero, 0f)
        return Triple(at + Offset(b.cx, b.cy).turned(s.rotation), Size(b.width, b.height), s.rotation + b.turn)
    }

    /** Handles by direction from the centre. A free text has one corner to resize and turn with, an area can be pulled at all sides. */
    fun handles(c: Shown, size: IntSize): Map<IntOffset, Offset> {
        val area = c.track.styleOf(c.caption).fit != TextFit.NONE
        val (at, b, turn) = frame(c, null, size)
        val pad = if (area) 0f else PAD * d
        return (if (area) SIDES else listOf(IntOffset(1, 1))).associateWith { at + Offset(it.x * (b.width / 2 + pad), it.y * (b.height / 2 + pad)).turned(turn) }
    }

    Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Preview" }.pointerInput(e) {
        awaitEachGesture {
            val first = awaitFirstDown()
            val start = first.position
            var moved = false
            val own = selected()
            val pulled = own?.let { o ->
                val (at, box, turn) = frame(o, null, size)
                val p = (start - at).turned(-turn)
                // Handles reach less far into a small box, or it could not be moved any more
                val inside = abs(p.x) < box.width / 2 && abs(p.y) < box.height / 2
                val reach = if (inside) min(24 * d, min(box.width, box.height) * .3f) else 24 * d
                handles(o, size).minByOrNull { (it.value - start).getDistance() }?.takeIf { (it.value - start).getDistance() < reach }?.key
            }
            val resize = pulled != null && own.track.styleOf(own.caption).fit != TextFit.NONE
            val handle = pulled != null && !resize
            val cap = (listOfNotNull(own) + visible()).firstOrNull {
                val (at, box, turn) = frame(it, null, size)
                val o = (start - at).turned(-turn)
                abs(o.x) < box.width / 2 + 24 * d && abs(o.y) < box.height / 2 + 24 * d
            }
            var last = start
            var x = 0f; var y = 0f; var turn = 0f; var scale = 0f
            var ready = false
            while (true) {
                val ev = awaitPointerEvent()
                if (ev.changes.none { it.pressed }) break
                var pan = ev.calculatePan(); var zoom = ev.calculateZoom(); var rot = ev.calculateRotation()
                if (!moved && (ev.changes.first().position - start).getDistance() < viewConfiguration.touchSlop && ev.calculateCentroidSize() == 0f) continue
                if (!moved) {
                    moved = true
                    e.player.pause()
                    if (cap != null && own == null) e.select(cap.select(null))
                    else if (own == null && e.clip == null) clipAt(start, size)?.let { e.select(Sel.OfClip(it.id)) }
                }
                if (resize) {
                    // The opposite side stays where it is
                    val s = e.whole
                    val by = (ev.changes.first().position - last).turned(-s.rotation)
                    last = ev.changes.first().position
                    val least = MIN_AREA * size.width; val low = MIN_AREA * size.height
                    val dx = if (pulled!!.x == 0) 0f else (by.x * pulled.x).coerceIn(least - s.width * size.width, (e.areaLimit - s.width) * size.width)
                    val dy = if (pulled.y == 0) 0f else (by.y * pulled.y).coerceIn(low - s.height * size.height, (e.areaLimit - s.height) * size.height)
                    val move = Offset(dx * pulled.x / 2, dy * pulled.y / 2).turned(s.rotation)
                    e.area(s.x + move.x / size.width, s.y + move.y / size.height, s.width + dx / size.width, s.height + dy / size.height)
                    ev.changes.forEach { it.consume() }
                    continue
                }
                if (handle) {
                    val s = own.let { it!!.track.styleOf(it.caption) }
                    val centre = Offset(s.x * size.width, s.y * size.height)
                    val a = last - centre; val b = ev.changes.first().position - centre
                    last = ev.changes.first().position
                    pan = Offset.Zero
                    zoom = if (min(a.getDistance(), b.getDistance()) < d) 1f else b.getDistance() / a.getDistance()
                    rot = Math.toDegrees((atan2(b.y, b.x) - atan2(a.y, a.x)).toDouble()).toFloat().let { if (it > 180) it - 360 else if (it < -180) it + 360 else it }
                }
                if (e.caption != null || e.text != null) {
                    if (!ready) { e.style.let { x = it.x; y = it.y; turn = it.rotation }; ready = true }
                    x += pan.x / size.width; y += pan.y / size.height; turn += rot
                    val sx = abs(x - .5f) * size.width < 8 * d; val sy = abs(y - .5f) * size.height < 8 * d
                    if (sx && !guideX || sy && !guideY) if (Store.settings.value.haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    guideX = sx; guideY = sy
                    val level = Math.round(turn / 90f) * 90f
                    e.place(if (sx) .5f else x.coerceIn(0f, 1f), if (sy) .5f else y.coerceIn(0f, 1f), if (abs(turn - level) < 3) level else turn)
                    if (zoom != 1f) e.scale(zoom)
                } else e.clip?.let { c ->
                    if (!ready) { x = c.x; y = c.y; turn = c.rotation; scale = c.scale; ready = true }
                    x += pan.x / size.width; y += pan.y / size.height; turn += rot; scale = (scale * zoom).coerceIn(.1f, 10f)
                    val sx = abs(x) * size.width < 8 * d; val sy = abs(y) * size.height < 8 * d
                    guideX = sx; guideY = sy
                    val level = Math.round(turn / 90f) * 90f
                    e.updateClip { it.copy(x = if (sx) 0f else x, y = if (sy) 0f else y, scale = scale, rotation = if (abs(turn - level) < 3) level else turn) }
                }
                ev.changes.forEach { it.consume() }
            }
            guideX = false; guideY = false
            e.end()
            if (!moved) {
                when {
                    cap == null -> e.select(clipAt(start, size)?.let { Sel.OfClip(it.id) } ?: Sel.None)
                    own?.caption?.id != cap.caption.id -> e.select(cap.select(null))
                    else -> {
                        // A second tap goes into the text and picks a word
                        val hit = cap.caption.words.firstOrNull { w -> val (at, box, _) = frame(cap, w.id, size); abs(start.x - at.x) < box.width / 2 + 4 * d && abs(start.y - at.y) < box.height / 2 + 6 * d }
                        // While styling, every tap adds a word
                        if (e.panel == Panel.STYLE) e.choose(hit?.id) else e.select(cap.select(hit?.id.takeIf { it != e.word?.id }))
                    }
                }
            }
        }
    }) {
        val s = IntSize(size.width.toInt(), size.height.toInt())
        if (guideX) drawLine(Tone.Scene, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), d)
        if (guideY) drawLine(Tone.Scene, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), d)
        // Only what shows of the clip gets the outline, or it would vanish past the edges
        e.clip?.let { k ->
            val m = Store.media.value[k.mediaId] ?: return@let
            // At the end the last frame stays on screen
            val at = min(position, e.project.durationUs - 1)
            if (e.project.placed().any { it.clip.id == k.id && at in it }) {
                val (w, h) = k.sizeOn(m, size.width, size.height)
                val turned = Path().apply {
                    addRect(Rect(Offset(-w / 2, -h / 2), Size(w, h)))
                    transform(Matrix().apply { translate(size.width * (.5f + k.x), size.height * (.5f + k.y)); rotateZ(k.rotation) })
                }
                val view = Path().apply { addRect(Rect(Offset.Zero, size).deflate(d)) }
                drawPath(Path.combine(PathOperation.Intersect, turned, view), Color.White, style = Stroke(2 * d))
            }
        }
        val c = selected()
        if (c != null && s.width > 0 && e.project.sample(position) in c.caption.startUs until c.caption.endUs) {
            fun box(word: String?, color: Color) {
                val (at, b, turn) = frame(c, word, s)
                val pad = if (word != null) 2 * d else if (c.track.styleOf(c.caption).fit != TextFit.NONE) 0f else PAD * d
                rotate(turn, at) { drawRoundRect(color, Offset(at.x - b.width / 2 - pad, at.y - b.height / 2 - pad), Size(b.width + pad * 2, b.height + pad * 2), CornerRadius(6 * d), style = Stroke(1.5f * d)) }
            }
            box(null, Color.White.copy(alpha = if (e.words.isEmpty()) 1f else .4f))
            e.words.forEach { box(it.id, Color.White) }
            val small = c.track.styleOf(c.caption).fit != TextFit.NONE
            handles(c, s).values.forEach { drawCircle(Color.Black, (if (small) 5f else 9f) * d, it); drawCircle(Color.White, (if (small) 4f else 7.5f) * d, it) }
        }
    }
}

// ---- Crop

val Ratios = listOf("16:9" to 16f / 9, "9:16" to 9f / 16, "1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "4:5" to 4f / 5, "5:4" to 5f / 4, "3:2" to 3f / 2, "2:3" to 2f / 3, "2:1" to 2f, "21:9" to 21f / 9)

/** Largest centred crop with a pixel [ratio], keeping the centre of [near] where possible. */
fun cropTo(m: Media, ratio: Float, near: Crop = Crop()): Crop {
    val source = m.displayWidth.toFloat() / m.displayHeight
    val w = min(1f, ratio / source); val h = min(1f, source / ratio)
    val l = ((near.left + near.right - w) / 2).coerceIn(0f, 1 - w); val t = ((near.top + near.bottom - h) / 2).coerceIn(0f, 1 - h)
    return Crop(l, t, l + w, t + h)
}

@Composable
private fun CropOverlay(e: Editor, clip: Clip) {
    val m = Store.media.value[clip.mediaId] ?: return
    val d = LocalDensity.current.density

    fun area(s: Size): Rect {
        val k = min(s.width / m.displayWidth, s.height / m.displayHeight)
        val w = m.displayWidth * k; val h = m.displayHeight * k
        return Rect(Offset((s.width - w) / 2, (s.height - h) / 2), Size(w, h))
    }
    fun Crop.on(a: Rect) = Rect(a.left + left * a.width, a.top + top * a.height, a.left + right * a.width, a.top + bottom * a.height)

    Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Crop" }.pointerInput(clip.id) {
        awaitEachGesture {
            val first = awaitFirstDown()
            val a = area(Size(size.width.toFloat(), size.height.toFloat()))
            val c0 = e.clip?.crop ?: return@awaitEachGesture
            val r = c0.on(a)
            val o = first.position
            val near = 28 * d
            val ex = when { abs(o.x - r.left) < near -> -1; abs(o.x - r.right) < near -> 1; else -> 0 }
            val ey = when { abs(o.y - r.top) < near -> -1; abs(o.y - r.bottom) < near -> 1; else -> 0 }
            if (ex == 0 && ey == 0 && !r.contains(o)) return@awaitEachGesture
            val lock = e.cropRatio?.let { it * m.displayHeight / m.displayWidth }
            val least = .05f
            while (true) {
                val ev = awaitPointerEvent()
                val ch = ev.changes.first()
                if (!ch.pressed) break
                ch.consume()
                val dx = (ch.position.x - o.x) / a.width; val dy = (ch.position.y - o.y) / a.height
                val c = if (ex == 0 && ey == 0) {
                    val l = (c0.left + dx).coerceIn(0f, 1 - c0.width); val t = (c0.top + dy).coerceIn(0f, 1 - c0.height)
                    Crop(l, t, l + c0.width, t + c0.height)
                } else if (lock == null) Crop(
                    if (ex < 0) (c0.left + dx).coerceIn(0f, c0.right - least) else c0.left, if (ey < 0) (c0.top + dy).coerceIn(0f, c0.bottom - least) else c0.top,
                    if (ex > 0) (c0.right + dx).coerceIn(c0.left + least, 1f) else c0.right, if (ey > 0) (c0.bottom + dy).coerceIn(c0.top + least, 1f) else c0.bottom,
                ) else {
                    // The opposite corner stays, the ratio decides the other side
                    val grow = if (ex != 0) c0.width + dx * ex else (c0.height + dy * ey) * lock
                    val maxW = if (ex < 0) c0.right else 1 - c0.left
                    val maxH = if (ey < 0) c0.bottom else 1 - c0.top
                    val w = grow.coerceIn(least, min(maxW, maxH * lock)); val h = w / lock
                    val l = if (ex < 0) c0.right - w else c0.left; val t = if (ey < 0) c0.bottom - h else c0.top
                    Crop(l, t, l + w, t + h)
                }
                e.updateClip { it.copy(crop = c) }
            }
            e.end()
        }
    }) {
        val r = (e.clip?.crop ?: clip.crop).on(area(size))
        val shade = Color.Black.copy(alpha = .6f)
        drawRect(shade, Offset.Zero, Size(size.width, r.top)); drawRect(shade, Offset(0f, r.bottom), Size(size.width, size.height - r.bottom))
        drawRect(shade, Offset(0f, r.top), Size(r.left, r.height)); drawRect(shade, Offset(r.right, r.top), Size(size.width - r.right, r.height))
        for (i in 1..2) {
            drawLine(Color.White.copy(alpha = .35f), Offset(r.left + r.width * i / 3, r.top), Offset(r.left + r.width * i / 3, r.bottom), d)
            drawLine(Color.White.copy(alpha = .35f), Offset(r.left, r.top + r.height * i / 3), Offset(r.right, r.top + r.height * i / 3), d)
        }
        drawRect(Color.White, r.topLeft, r.size, style = Stroke(1.5f * d))
        val k = 18 * d; val b = 4 * d
        for (x in listOf(r.left to 1, r.right to -1)) for (y in listOf(r.top to 1, r.bottom to -1)) {
            drawLine(Color.White, Offset(x.first, y.first), Offset(x.first + k * x.second, y.first), b)
            drawLine(Color.White, Offset(x.first, y.first), Offset(x.first, y.first + k * y.second), b)
        }
    }
}

// ---- Meter

/** Output level, -48..0 dBFS per channel. The cap turns red and stays red once the mix goes over. */
@Composable
fun Meter(e: Editor, modifier: Modifier) {
    val level by e.player.level.collectAsState()
    var l by remember { mutableFloatStateOf(0f) }
    var r by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(e) {
        while (true) withFrameMillis {
            val v = e.player.level.value
            fun pos(g: Float) = ((gainToDb(g) + 48) / 48).coerceIn(0f, 1f)
            l = max(pos(v.left), l - .02f); r = max(pos(v.right), r - .02f)
        }
    }
    Canvas(modifier.semantics { contentDescription = if (level.clipped) "Output level, clipping" else "Output level" }) {
        val w = size.width * .4f
        val cap = 5.dp.toPx(); val gap = 3.dp.toPx()
        for ((i, v) in listOf(l, r).withIndex()) {
            val x = i * (size.width - w)
            val top = cap + gap; val h = size.height - top
            drawRect(if (level.clipped) Tone.Cut else Tone.Line, Offset(x, 0f), Size(w, cap))
            drawRect(Tone.Raised, Offset(x, top), Size(w, h))
            // Green up to -12 dB, amber to -3, red above
            for ((a, b, c) in listOf(Triple(0f, .75f, Tone.Audio), Triple(.75f, .9375f, Tone.Scene), Triple(.9375f, 1f, Tone.Cut)))
                if (v > a) { val t = min(v, b); drawRect(c, Offset(x, top + h * (1 - t)), Size(w, h * (t - a))) }
        }
    }
}

package com.redits.ui.editor

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.LruCache
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import com.redits.audio.dbToGain
import com.redits.data.Store
import com.redits.data.Strip
import com.redits.data.WAVE_RATE
import com.redits.model.*
import com.redits.ui.IconBtn
import com.redits.ui.MenuItem
import com.redits.ui.PopupMenu
import com.redits.ui.Tone
import com.redits.ui.clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private sealed interface Hit {
    data object Empty : Hit
    data class Add(val track: String) : Hit
    /** The button on the cut before the clip [id]. */
    data class OnJoin(val id: String) : Hit
    /** A row of keyframes, and one in it. */
    data object OnKeys : Hit
    data class OnKey(val id: String, val us: Long) : Hit
    /** A row of videos, beside its clips. */
    data class OnTrack(val id: String) : Hit
    data class OnClip(val id: String, val edge: Int) : Hit
    data class OnAudio(val id: String, val edge: Int) : Hit
    /** The row of the captions, beside them. */
    data object OnCaptions : Hit
    data class OnCaption(val id: String, val edge: Int) : Hit
    data class OnWord(val id: String, val word: String) : Hit
    data class OnText(val id: String, val edge: Int) : Hit
    data class OnMark(val id: String) : Hit
}

/** Height of a row of keyframes, in dp. */
const val KEY_ROW = 24

/** Height of the row of markers, which is there when there are some. */
const val MARK_ROW = 18

/** Where rows sit, in pixels from the top. [keys] rows of keyframes unfold below the row whose top [open] finds. */
private class Rows(private val d: Float, val words: Boolean, val captions: Boolean, texts: Int, private val over: Int, videos: Int, lanes: Int, scroll: Float, private val keys: Int = 0, marks: Boolean = false, open: (Rows) -> Pair<Float, Float> = { 0f to 0f }) {
    val ruler = (if (marks) 22 + MARK_ROW else 22) * d
    private val gap = 5 * d
    val textH = 28 * d
    val capH = if (captions) 28 * d else 0f
    val wordH = if (words) 28 * d else 0f
    val clipH = 58 * d
    val laneH = 38 * d
    private val first = ruler + 4 * d - scroll
    private val capAt = first + over * (textH + gap)
    private val wordAt = capAt + capH + (if (captions) gap else 0f)
    private val textAt = wordAt + wordH + (if (words) gap else 0f)
    private fun textRow(i: Int) = if (i < over) first + i * (textH + gap) else textAt + (i - over) * (textH + gap)
    private val videoAt = textRow(texts)
    private val laneAt = videoAt + (videos + 1) * (clipH + gap)
    private var split = Float.MAX_VALUE
    private var tall = 0f
    init { if (keys > 0) open(this).let { (top, h) -> tall = h; split = top } }
    private fun below(y: Float) = if (y > split + 1) y + keys * KEY_ROW * d + gap else y

    val capTop = below(capAt)
    val wordTop = below(wordAt)
    /** The first rows are those in front of the captions. */
    fun text(i: Int) = below(textRow(i))
    val videoTop = below(videoAt)
    /** Overlay tracks from the front one down, then the main video. */
    fun video(i: Int) = below(videoAt + i * (clipH + gap))
    val clipTop = video(videos)
    fun lane(i: Int) = below(laneAt + i * (laneH + gap))
    val bottom = lane(lanes) + scroll
    fun key(i: Int) = split + tall + 3 * d + i * KEY_ROW * d
}

@Composable
fun Timeline(e: Editor, modifier: Modifier = Modifier, onReplace: () -> Unit = {}, onSearch: () -> Unit = {}, onAdd: (track: String) -> Unit) {
    val d = LocalDensity.current.density
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val texts = rememberTextMeasurer(256)
    val position by e.player.position.collectAsState()
    val settings by Store.settings.collectAsState()
    val thumbs = remember { LruCache<Pair<Strip, Int>, ImageBitmap>(300) }
    val add by rememberUpdatedState(onAdd)

    // While something is dragged the view can be somewhere else than the playhead
    var held by remember { mutableStateOf<Double?>(null) }
    var down by remember { mutableFloatStateOf(0f) }
    /** The finger, while something is dragged. */
    var fingerY by remember { mutableFloatStateOf(0f) }
    var fling by remember { mutableStateOf<Job?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    var height by remember { mutableFloatStateOf(1f) }

    fun at(): Double = held ?: position.toDouble()
    fun px(us: Double) = (width / 2 + (us - at()) / 1e6 * e.zoom * d).toFloat()
    fun usAt(x: Float) = at() + (x - width / 2) / d / e.zoom * 1e6
    fun rows(p: Project = e.project): Rows {
        val texts = textRows(p.texts)
        return Rows(d, e.caption != null, p.captions.items.isNotEmpty(), (texts.values.maxOrNull() ?: -1) + 1, p.texts.filter { it.above }.maxOfOrNull { texts.getValue(it.id) + 1 } ?: 0, p.overlays.size, (lanes(p.audio).values.maxOrNull() ?: -1) + 1, down, if (e.unfolded) e.keyed.size else 0, p.marks.isNotEmpty()) { r ->
            e.text?.let { t -> r.text(texts[t.id] ?: 0) to r.textH } ?: e.audio?.let { a -> r.lane(lanes(p.audio)[a.id] ?: 0) to r.laneH } ?: (r.video(p.tracks.lastIndex - p.tracks.indexOfFirst { it.id == e.track }.coerceAtLeast(0)) to r.clipH)
        }
    }
    /** Every video track with its clips and the top of its row, the main one last. */
    fun videoRows(p: Project, r: Rows): List<Triple<String, List<Placed>, Float>> {
        val all = p.placed().groupBy { it.track }
        return (p.overlays.map { it.id }.asReversed() + MAIN).mapIndexed { i, t -> Triple(t, all[t].orEmpty(), r.video(i)) }
    }
    /** Place from the back of the video track at the height [y], one more than there are when it is over all of them. */
    fun trackAt(y: Float, p: Project): Int {
        val r = rows(p)
        val last = p.tracks.lastIndex
        if (y < r.video(0) - 6 * d) return last + 1
        return last - ((0..last).lastOrNull { y >= r.video(it) } ?: 0)
    }
    /** The finger between the middles of these is on the button of a cut. */
    fun joins(q: Placed, before: Placed?) = before != null && touches(before, q) && min(q.clip.durationUs, before.clip.durationUs) / 1e6 * e.zoom > 26
    /** The name of a marker, cut short where the next of [l] begins. */
    fun tag(l: List<Mark>, i: Int): TextLayoutResult? {
        val room = l.getOrNull(i + 1)?.let { px(it.us.toDouble()) - px(l[i].us.toDouble()) - 20 * d } ?: Float.MAX_VALUE
        if (l[i].name.isEmpty() || room < 14 * d) return null
        return texts.measure(l[i].name, TextStyle(if (l[i].id == e.mark?.id) Tone.Scene else Color.White, 11.sp, FontWeight.SemiBold), TextOverflow.Ellipsis, false, 1, Constraints(maxWidth = min(room, 1000 * d).toInt()))
    }
    var ticked by remember { mutableLongStateOf(0L) }
    fun tick(strong: Boolean = false) {
        // Racing past a row of beats should not turn into a buzz
        val now = SystemClock.uptimeMillis()
        if (!strong && now - ticked < 60) return
        ticked = now
        if (Store.settings.value.haptics) view.performHapticFeedback(if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.CLOCK_TICK)
    }

    fun hit(o: Offset): Hit {
        val p = e.project
        val r = rows()
        val grab = 18 * d
        /** -1 left handle, 1 right handle, 0 body, null outside. Handles sit outside the element and exist only when selected. */
        fun edge(a: Long, b: Long, on: Boolean): Int? {
            val l = px(a.toDouble()); val q = px(b.toDouble())
            val inner = min(grab, (q - l) / 4)
            return when {
                on && o.x in l - grab..l + inner -> -1
                on && o.x in q - inner..q + grab -> 1
                o.x in l..q -> 0
                else -> null
            }
        }
        if (p.marks.isNotEmpty() && o.y in 16 * d..r.ruler) {
            val l = p.marks.sortedBy { it.us }
            l.minBy { abs(px(it.us.toDouble()) - o.x) }.takeIf { abs(px(it.us.toDouble()) - o.x) < grab }?.let { return Hit.OnMark(it.id) }
            l.indices.lastOrNull { px(l[it].us.toDouble()) <= o.x }?.let { i -> tag(l, i)?.let { t -> if (o.x <= px(l[i].us.toDouble()) + 9 * d + t.size.width) return Hit.OnMark(l[i].id) } }
            return Hit.Empty
        }
        e.caption?.let { c ->
            if (o.y in r.wordTop..r.wordTop + r.wordH) {
                val xs = c.words.indices.map { px(minOf(c.wordStart(it), c.endUs).toDouble()) }
                if (xs.isNotEmpty() && o.x in xs[0] - grab..px(c.endUs.toDouble()) + grab) {
                    // The selected marker is easy to catch, but never at the cost of its neighbours
                    val i = c.words.indexOfFirst { it.id == e.word?.id }
                    if (i >= 0) {
                        val room = listOfNotNull(xs.getOrNull(i - 1), xs.getOrNull(i + 1)).minOfOrNull { abs(it - xs[i]) / 2 } ?: grab
                        if (abs(o.x - xs[i]) <= room.coerceIn(8 * d, grab)) return Hit.OnWord(c.id, c.words[i].id)
                    }
                    return Hit.OnWord(c.id, c.words[max(0, xs.indexOfLast { it <= o.x + 6 * d })].id)
                }
            }
        }
        if (r.captions && o.y in r.capTop..r.capTop + r.capH) {
            e.caption?.let { c -> edge(c.startUs, c.endUs, true)?.let { return Hit.OnCaption(c.id, it) } }
            p.captions.items.forEach { c -> edge(c.startUs, c.endUs, false)?.let { return Hit.OnCaption(c.id, 0) } }
            return Hit.OnCaptions
        }
        if (e.unfolded) e.keyed.forEachIndexed { i, k ->
            if (o.y !in r.key(i)..r.key(i) + KEY_ROW * d) return@forEachIndexed
            val item = e.item!!
            return item.keys.getValue(k.id).filter { it.us + item.originUs in item.startUs..item.endUs }.minByOrNull { abs(px((it.us + item.originUs).toDouble()) - o.x) }?.takeIf { abs(px((it.us + item.originUs).toDouble()) - o.x) < grab }?.let { Hit.OnKey(k.id, it.us) } ?: Hit.OnKeys
        }
        val row = textRows(p.texts)
        p.texts.sortedBy { it.id != e.text?.id }.forEach { t ->
            val top = r.text(row.getValue(t.id))
            if (o.y in top..top + r.textH) edge(t.startUs, t.endUs, t.id == e.text?.id)?.let { return Hit.OnText(t.id, it) }
        }
        videoRows(p, r).forEach { (track, clips, top) ->
            if (o.y !in top..top + r.clipH) return@forEach
            // The handles of a selected clip lie over the buttons next to it
            clips.zipWithNext().find { (a, b) -> a.clip.id != e.clip?.id && b.clip.id != e.clip?.id && joins(b, a) && abs(o.x - px(b.startUs.toDouble())) < 11 * d && abs(o.y - top - r.clipH / 2) < 16 * d }?.let { return Hit.OnJoin(it.second.clip.id) }
            clips.find { it.clip.id == e.clip?.id }?.let { q -> edge(q.startUs, q.endUs, true)?.let { return Hit.OnClip(q.clip.id, it) } }
            clips.forEach { q -> edge(q.startUs, q.endUs, false)?.let { return Hit.OnClip(q.clip.id, 0) } }
            val x = px((clips.lastOrNull()?.endUs ?: 0L).toDouble())
            return if (o.x in x..x + 66 * d) Hit.Add(track) else Hit.OnTrack(track)
        }
        val lane = lanes(p.audio)
        p.audio.sortedBy { it.id != e.audio?.id }.forEach { a ->
            val top = r.lane(lane.getValue(a.id))
            if (o.y in top..top + r.laneH) edge(a.startUs, a.endUs, a.id == e.audio?.id)?.let { return Hit.OnAudio(a.id, it) }
        }
        return Hit.Empty
    }

    /** Marker or playhead close enough to grab [us]; the haptic fires once per marker. */
    var stuck by remember { mutableStateOf<Long?>(null) }
    fun snap(us: Double, marks: List<Marker>): Long {
        val p = e.project
        val range = (9 / e.zoom * 1e6).toLong()
        val t = us.toLong()
        val m = if (!p.snap.on) null else {
            val near = marks.nearest(t, range)?.us
            val head = at().toLong().takeIf { abs(it - t) <= range }
            listOfNotNull(near, head).minByOrNull { abs(it - t) }
        }
        if (m != null && m != stuck) tick()
        stuck = m
        return m ?: p.toFrame(t)
    }

    fun stick(f: Fit?): Fit? {
        if (f != null && f.at != stuck) tick()
        stuck = f?.at
        return f
    }

    fun reach(dp: Int) = (dp / e.zoom * 1e6).toLong()
    fun align(marks: List<Marker>, points: List<Long>, dp: Int): Fit? = if (e.project.snap.on) marks.align(points, reach(dp)) else null

    /** Frame the playhead stops at for a view scrolled to [us]. */
    fun park(us: Double): Long {
        val m = if (e.project.snap.on) e.markers.pull(us.toLong(), reach(6)) else null
        stick(m?.let { Fit(0, it.us) })
        return e.project.toFrame(m?.us ?: us.toLong())
    }

    /** Where an item was held and let go of again without moving. */
    var menu by remember { mutableStateOf<Offset?>(null) }

    /** True when the finger goes on to move. Otherwise this was a tap, or held long enough it opens the menu of the item. */
    suspend fun AwaitPointerEventScope.moves(start: Offset, h: Hit): Boolean {
        var moved = beyondSlop(start, HOLD_MS)
        if (moved == null) { tick(true); if (beyondSlop(start) == true) moved = true }
        if (moved == false) tap(h, e, add)
        if (moved == null) { h.item?.let(e::select); menu = start }
        return moved == true
    }

    suspend fun AwaitPointerEventScope.drag(startX: Float, scroll: Boolean = true, rowsToo: Boolean = false, move: (x: Float) -> Unit) {
        var x = startX
        var armed = false
        if (held == null) held = position.toDouble()
        while (true) {
            // Keeps running while the finger rests at the border, to scroll there
            val ev: PointerEvent? = withTimeoutOrNull(16) { awaitPointerEvent() }
            if (ev != null) {
                val c = ev.changes.first()
                x = c.position.x
                fingerY = c.position.y
                c.consume()
                if (c.changedToUp() || !c.pressed) break
            }
            val zone = 40 * d
            // Something grabbed near the border only scrolls once the finger heads further out
            if (x in zone..width - zone || x < min(startX, zone) - 12 * d || x > max(startX, width - zone) + 12 * d) armed = true
            val push = if (!scroll || !armed) 0f else if (x < zone) x - zone else if (x > width - zone) x - (width - zone) else 0f
            if (push != 0f) held = (held!! + push / d / e.zoom * 1e6 * 0.15).coerceIn(0.0, e.project.durationUs * 1.0 + 1e6)
            // More tracks than fit scroll by when the finger is near the top or the bottom
            val lift = if (!rowsToo) 0f else if (fingerY < rows().ruler) -4 * d else if (fingerY > height - 12 * d) 4 * d else 0f
            val was = down
            if (lift != 0f) down = (down + lift).coerceIn(0f, max(0f, rows().bottom - height))
            if (ev != null || push != 0f || was != down) move(x)
            // Scrolling is the one thing that takes the playhead along
            if (push != 0f) e.player.seek(held!!.toLong())
        }
    }

    fun release() {
        e.end()
        val from = held ?: return
        stuck = null
        scope.launch {
            animate(0f, 1f) { k, _ -> held = from + (e.player.position.value - from) * k }
            held = null
        }
    }

    /** Takes a clip along, over the timeline and to other tracks. */
    suspend fun AwaitPointerEventScope.carry(c: Clip, start: Offset) {
        val p0 = e.project
        val track = p0.trackOf(c.id)!!
        val scenes = if (p0.snap.scenes) Store.media.value[c.mediaId]?.scenes.orEmpty() else emptyList()
        val others = p0.onTrack(track) { it - c }.markers(Store.media.value)
        val from = usAt(start.x)
        val (beats, cuts) = others.partition { it.kind == MarkerKind.BEAT }
        val head = listOf(Marker(at().toLong(), MarkerKind.CUT))
        val above = newId()
        var on = track
        fingerY = start.y
        drag(start.x, rowsToo = true) { x ->
            val free = max(0L, c.startUs + (usAt(x) - from).toLong())
            val ends = listOf(free, free + c.durationUs)
            val inside = scenes.filter { it > c.inUs && it < c.outUs }.map { free + it - c.inUs }
            val fit = stick(align(others, ends, 9) ?: align(head, ends, 9) ?: align(cuts, inside, 5) ?: align(head, inside, 5) ?: align(beats, inside, 3))
            val to = p0.tracks.getOrNull(trackAt(fingerY, p0))?.id ?: above
            if (to != on) { tick(); on = to }
            e.moveClip(c.id, to, if (fit != null) free + fit.shift else p0.toFrame(free))
        }
        release()
    }

    LaunchedEffect(e) { e.player.playing.collect { if (it) { fling?.cancel(); held = null } } }

    Box(modifier.fillMaxSize().clipToBounds()) {
    Canvas(
        Modifier.fillMaxSize().systemGestureExclusion().semantics { contentDescription = "Timeline" }.pointerInput(e) {
            awaitEachGesture {
                val first = awaitFirstDown()
                fling?.cancel()
                held = null
                e.player.pause()
                val start = first.position
                val h = hit(start)
                val p0 = e.project
                val fixed = e.markers
                val media = Store.media.value

                when {
                    // Another part of the footage in the same place
                    h is Hit.OnClip && h.id == e.clip?.id && e.panel == Panel.SLIDE -> {
                        val q = p0.placed().first { it.clip.id == h.id }
                        val m = media[q.clip.mediaId]
                        val scenes = if (p0.snap.scenes) m?.scenes.orEmpty() else emptyList()
                        val own = scenes.map { q.zeroUs + it }.toSet()
                        val marks = fixed.filter { it.kind != MarkerKind.SCENE || it.us !in own }
                        val from = usAt(start.x)
                        if (beyondSlop(start) == true) {
                            drag(start.x, scroll = false) { x ->
                                val free = q.clip.slide(-(usAt(x) - from).toLong(), m?.durationUs ?: q.clip.outUs)
                                val fit = stick(align(marks, scenes.filter { it > free.inUs && it < free.outUs }.map { q.startUs + it - free.inUs }, 5))
                                e.changeClip(h.id) { free.slide(-(fit?.shift ?: 0), m?.durationUs ?: free.outUs) }
                            }
                            release()
                        }
                        return@awaitEachGesture
                    }

                    h is Hit.OnClip && h.id == e.clip?.id -> {
                        val c = e.clip!!
                        if (h.edge == 0) { if (moves(start, h)) carry(c, start); return@awaitEachGesture }
                        val track = p0.trackOf(c.id)!!
                        val all = p0.clipsOf(track)
                        // Where two clips touch, a tap on the handle is for the cut
                        val cut = all.zipWithNext().find { (a, b) -> touches(a, b) && (if (h.edge < 0) b else a).id == c.id }?.second
                        if (cut != null && beyondSlop(start) != true) { tap(Hit.OnJoin(cut.id), e, add); return@awaitEachGesture }
                        val m = media[c.mediaId]
                        val zero = c.zeroUs
                        val scenes = if (p0.snap.scenes) m?.scenes.orEmpty() else emptyList()
                        val row = all.filter { it.id != c.id }.map { it.span }
                        val from = usAt(start.x)
                        // The footage stays, so its own cuts do as well
                        val marks = (p0.onTrack(track) { it - c }.markers(media) + scenes.map { Marker(zero + it, MarkerKind.SCENE) }).sortedBy { it.us }
                        val lo = maxOf(0L, zero, row.filter { it.to <= c.startUs }.maxOfOrNull { it.to } ?: 0L)
                        val hi = min(zero + (m?.durationUs ?: c.outUs), row.filter { it.from >= c.endUs }.minOfOrNull { it.from } ?: Long.MAX_VALUE)
                        drag(start.x) { x ->
                            val t = snap((if (h.edge < 0) c.startUs else c.endUs) + usAt(x) - from, marks)
                            e.changeClip(c.id) { if (h.edge < 0) t.coerceIn(lo, c.endUs - p0.frameUs).let { s -> c.copy(startUs = s, inUs = s - zero) } else c.copy(outUs = t.coerceIn(c.startUs + p0.frameUs, max(hi, c.startUs + p0.frameUs)) - zero) }
                        }
                        release()
                        return@awaitEachGesture
                    }

                    h is Hit.OnMark && h.id == e.mark?.id -> {
                        val m = e.mark!!
                        val from = usAt(start.x) - m.us
                        val marks = fixed.filter { it.kind != MarkerKind.MARK || it.us != m.us }
                        if (moves(start, h)) {
                            drag(start.x) { x -> snap(usAt(x) - from, marks).coerceIn(0, max(p0.durationUs, m.us)).let { us -> e.changeMark(m.id) { it.copy(us = us) } } }
                            release()
                        }
                        return@awaitEachGesture
                    }

                    h is Hit.OnKey -> {
                        val item = e.item!!
                        if (beyondSlop(start) != true) { tap(h, e, add); return@awaitEachGesture }
                        val from = usAt(start.x) - h.us - item.originUs
                        // The other keyframes and the ends of the item pull as well, and what is inside it
                        val own = item.keys.flatMap { (id, l) -> l.filter { id != h.id || it.us != h.us }.map { it.us + item.originUs } } + item.startUs + item.endUs
                        val marks = (fixed + own.map { Marker(it, MarkerKind.CUT) }).sortedBy { it.us }
                        drag(start.x) { x -> e.moveKey(h.id, h.us, snap(usAt(x) - from, marks).coerceIn(item.startUs, item.endUs) - item.originUs) }
                        release()
                        return@awaitEachGesture
                    }

                    h is Hit.OnAudio && h.id == e.audio?.id -> {
                        val a = e.audio!!
                        val sliding = e.panel == Panel.SLIDE
                        val length = media[a.mediaId]?.let { a.fromFile(it.durationUs) } ?: a.outUs
                        val own = media[a.mediaId]?.let(a::beatTimes).orEmpty().toSet()
                        val marks = fixed.filter { it.kind != MarkerKind.BEAT || it.us !in own }
                        if (h.edge != 0 && !sliding) {
                            val grab = usAt(start.x) - if (h.edge < 0) a.startUs else a.endUs
                            drag(start.x) { x ->
                                val t = snap(usAt(x) - grab, if (h.edge > 0) fixed else marks)
                                e.updateAudio {
                                    if (h.edge < 0) { val s = t.coerceIn(max(0L, a.zeroUs), a.endUs - p0.frameUs); a.copy(startUs = s, inUs = a.inUs + s - a.startUs) }
                                    else a.copy(outUs = a.inUs + (t - a.startUs).coerceIn(p0.frameUs, length - a.inUs))
                                }
                            }
                            release()
                            return@awaitEachGesture
                        }
                        if (if (sliding) beyondSlop(start) == true else moves(start, h)) {
                            val from = usAt(start.x)
                            val (beats, cuts) = marks.partition { it.kind == MarkerKind.BEAT }
                            fun times(q: AudioClip) = if (p0.snap.beats) media[q.mediaId]?.let(q::beatTimes).orEmpty() else emptyList()
                            // Cuts and the playhead pull stronger than the beats of other songs, which are everywhere
                            fun inside(q: AudioClip) = times(q).let { t -> align(cuts, t, 5) ?: align(listOf(Marker(at().toLong(), MarkerKind.CUT)), t, 5) ?: align(beats, t, 3) }
                            drag(start.x, scroll = !sliding) { x ->
                                val moved = (usAt(x) - from).toLong()
                                val free = if (sliding) a.slide(-moved, length) else a.copy(startUs = max(0L, a.startUs + moved))
                                val ends = listOf(free.startUs, free.endUs)
                                val fit = stick(
                                    if (sliding) inside(free)
                                    else align(marks, ends, 9) ?: align(listOf(Marker(at().toLong(), MarkerKind.CUT)), ends, 9) ?: inside(free),
                                )
                                e.updateAudio {
                                    if (sliding) free.slide(-(fit?.shift ?: 0), length)
                                    else free.copy(startUs = max(0L, if (fit != null) free.startUs + fit.shift else p0.toFrame(free.startUs)))
                                }
                            }
                            release()
                        }
                        return@awaitEachGesture
                    }

                    h is Hit.OnCaption && h.id == e.caption?.id -> {
                        val c = e.caption!!
                        val track = p0.captions
                        val from = usAt(start.x)
                        if (h.edge != 0) drag(start.x) { x ->
                            val t = snap((if (h.edge < 0) c.startUs else c.endUs) + usAt(x) - from, fixed)
                            e.liveTrack { track.place(if (h.edge < 0) c.copy(startUs = min(t, c.endUs - MIN_CAPTION_US)) else c.copy(endUs = max(t, c.startUs + MIN_CAPTION_US))) }
                        } else if (moves(start, h)) drag(start.x) { x -> e.liveTrack { track.move(c, snap(c.startUs + usAt(x) - from, fixed)) } }
                        else return@awaitEachGesture
                        release()
                        return@awaitEachGesture
                    }

                    h is Hit.OnText && h.id == e.text?.id -> {
                        val t = e.text!!
                        val from = usAt(start.x)
                        if (h.edge != 0) drag(start.x) { x ->
                            val to = snap((if (h.edge < 0) t.startUs else t.endUs) + usAt(x) - from, fixed)
                            e.updateText { if (h.edge < 0) t.from(to.coerceIn(0, t.endUs - p0.frameUs)) else t.copy(endUs = max(to, t.startUs + p0.frameUs)) }
                        } else if (moves(start, h)) drag(start.x) { x ->
                            val free = t.startUs + (usAt(x) - from).toLong()
                            val ends = listOf(free, free + t.endUs - t.startUs)
                            val fit = stick(align(fixed, ends, 9) ?: align(listOf(Marker(at().toLong(), MarkerKind.CUT)), ends, 9))
                            val s = max(0L, if (fit != null) free + fit.shift else p0.toFrame(free))
                            e.updateText { t.copy(startUs = s, endUs = s + t.endUs - t.startUs) }
                        } else return@awaitEachGesture
                        release()
                        return@awaitEachGesture
                    }

                    h is Hit.OnWord && h.word == e.word?.id -> {
                        val c = e.caption!!
                        val i = c.words.indexOfFirst { it.id == h.word }
                        val from = usAt(start.x) - min(c.wordStart(i), c.endUs)
                        if (beyondSlop(start) != true) { tap(h, e, add); return@awaitEachGesture }
                        drag(start.x) { x -> e.liveTrack { p0.captions.moveWord(c.id, i, snap(usAt(x) - from, fixed), p0.frameUs) } }
                        release()
                        return@awaitEachGesture
                    }
                }

                // Everything else: tap, hold to move a clip or a track, two fingers to zoom, or scroll
                val carried = (h as? Hit.OnClip)?.let { q -> p0.allClips.find { it.id == q.id } }
                val moved = if (h.item != null && carried == null) { if (!moves(start, h)) return@awaitEachGesture; true } else beyondSlop(start, if (carried != null || h is Hit.OnTrack) HOLD_MS else Long.MAX_VALUE)
                if (moved == false) { tap(h, e, add); return@awaitEachGesture }
                if (moved == null) {
                    tick(true)
                    e.select(if (carried != null) Sel.OfClip(carried.id) else Sel.OfTrack((h as Hit.OnTrack).id))
                    if (beyondSlop(start) != true) { if (carried != null) menu = start }
                    else if (carried != null) carry(carried, start)
                    else {
                        val id = (h as Hit.OnTrack).id
                        var on = p0.tracks.indexOfFirst { it.id == id }
                        drag(start.x, scroll = false, rowsToo = true) { trackAt(fingerY, p0).coerceAtMost(p0.tracks.lastIndex).let { to -> if (to != on) { tick(); on = to; e.moveTrack(id, to) } } }
                        release()
                    }
                    return@awaitEachGesture
                }
                val speed = VelocityTracker()
                // The finger moves on evenly while the playhead goes from frame to frame
                var free = position.toDouble()
                var multi = false
                var vertical: Boolean? = null
                var lastMove = 0L
                var lifted = 0L
                while (true) {
                    val ev = awaitPointerEvent()
                    val on = ev.changes.filter { it.pressed }
                    lifted = ev.changes.first().uptimeMillis
                    if (on.isEmpty()) break
                    if (on.size >= 2) {
                        multi = true
                        val now = abs(on[0].position.x - on[1].position.x); val was = abs(on[0].previousPosition.x - on[1].previousPosition.x)
                        if (was > 10) e.zoom = (e.zoom * now / was).coerceIn(4f, 900f)
                    } else {
                        val c = on[0]
                        val delta = c.position - c.previousPosition
                        if (vertical == null) vertical = abs(c.position.y - start.y) > abs(c.position.x - start.x) * 1.5f && rows().bottom > height
                        if (vertical == true) down = (down - delta.y).coerceIn(0f, max(0f, rows().bottom - height))
                        else if (!multi) {
                            speed.addPosition(c.uptimeMillis, c.position)
                            if (delta.x != 0f) lastMove = c.uptimeMillis
                            free = (free - delta.x / d / e.zoom * 1e6).coerceIn(0.0, e.project.durationUs.toDouble())
                            e.player.seek(park(free))
                        }
                    }
                    ev.changes.forEach { if (it.positionChanged()) it.consume() }
                }
                val v = if (multi || vertical == true || lifted - lastMove > 60) 0f else -speed.calculateVelocity().x / d / e.zoom
                stuck = null
                if (abs(v) < 0.5f) return@awaitEachGesture
                fling = scope.launch {
                    val base = e.player.position.value
                    AnimationState(0f, v).animateDecay(exponentialDecay(1.6f)) {
                        val t = base + (value * 1e6).toLong()
                        e.player.seek(t)
                        if (t < 0 || t > e.project.durationUs) cancelAnimation()
                    }
                    held = e.player.position.value.toDouble()
                    e.player.seek(park(held!!))
                    release()
                }
            }
        },
    ) {
        width = size.width; height = size.height
        val p = e.project
        // Fewer rows or a taller timeline leave less to scroll
        max(0f, rows().bottom - height).let { if (down > it) down = it }
        val r = rows()
        val media = Store.media.value
        e.version
        val from = usAt(-80 * d); val to = usAt(size.width + 80 * d)
        fun seen(a: Long, b: Long) = b >= from && a <= to

        ruler(p, r, d, e.zoom, from, to, ::px, texts)

        clipRect(top = r.ruler) {
            // The rows go on behind everything, also left of the start where their switches are
            val rowsAt = buildList {
                if (r.captions) add(r.capTop to r.capH)
                (textRows(p.texts).values.maxOrNull() ?: -1).let { n -> for (i in 0..n) add(r.text(i) to r.textH) }
                for (i in 0..p.overlays.size) add(r.video(i) to r.clipH)
                (lanes(p.audio).values.maxOrNull() ?: -1).let { n -> for (i in 0..n) add(r.lane(i) to r.laneH) }
            }
            rowsAt.forEach { (y, h) -> drawRect(Color(0xFF0D0D0D), Offset(0f, y), Size(size.width, h)) }

            // Captions
            // Also with one caption selected, as most changes are for all of them
            if (e.sel.ofCaptions) drawRect(Color.White.copy(alpha = .16f), Offset(0f, r.capTop - 2 * d), Size(size.width, r.capH + 4 * d))
            val sync = p.captions.syncAll
            p.captions.items.forEach { c ->
                if (!seen(c.startUs, c.endUs)) return@forEach
                val on = c.id == e.caption?.id
                block(px(c.startUs.toDouble()), px(c.endUs.toDouble()), r.capTop, r.capH, d, Tone.Caption.copy(alpha = (if (on) 1f else 0.55f) * if (p.captions.hidden) .4f else 1f)) { l, w ->
                    label(texts, c.text, l, r.capTop, w, r.capH, d, if (c.style != null && !sync) Tone.Scene else Color.White)
                }
            }
            e.caption?.let { c ->
                // A word has no length here, only the moment it appears
                c.words.forEachIndexed { i, w ->
                    val at0 = minOf(c.wordStart(i), c.endUs); val at1 = c.words.getOrNull(i + 1)?.startUs?.coerceIn(at0, c.endUs) ?: c.endUs
                    if (!seen(at0, at1)) return@forEachIndexed
                    val on = e.words.any { it.id == w.id }
                    val l = px(at0.toDouble()); val q = px(at1.toDouble())
                    val tint = if (on) Color.White else Tone.Dim
                    clipRect(left = l, right = max(l, q - 3 * d)) { label(texts, w.text, l, r.wordTop + 3 * d, max(q - l, 14 * d), r.wordH, d, tint) }
                    drawLine(tint, Offset(l, r.wordTop + 4 * d), Offset(l, r.clipTop), if (on) 3 * d else 1.5f * d)
                    drawCircle(tint, if (on) 6 * d else 3 * d, Offset(l, r.wordTop + 4 * d))
                }
                frame(px(c.startUs.toDouble()), px(c.endUs.toDouble()), r.capTop, r.capH, d)
            }

            // Texts
            val row = textRows(p.texts)
            p.texts.forEach { t ->
                if (!seen(t.startUs, t.endUs)) return@forEach
                val top = r.text(row.getValue(t.id))
                val a = px(t.startUs.toDouble()); val b = px(t.endUs.toDouble())
                val on = t.id == e.text?.id
                block(a, b, top, r.textH, d, Tone.Layer.copy(alpha = (if (on) 1f else .6f) * if (t.hidden) .4f else 1f)) { l, w -> label(texts, t.text.replace('\n', ' '), l, top, w, r.textH, d, Color.White) }
                diamonds(t, top + r.textH - 5 * d, d, ::px)
                if (on) frame(a, b, top, r.textH, d)
            }

            // Video
            videoRows(p, r).forEach { (track, clips, top) ->
            val over = p.overlays.find { it.id == track }
            val hidden = over?.hidden ?: p.videoHidden
            // With one clip selected only if the others change with it
            if (e.track == track && (e.sel is Sel.OfTrack || p.synced(track))) drawRect(Color.White.copy(alpha = .16f), Offset(0f, top - 2 * d), Size(size.width, r.clipH + 4 * d))
            clips.forEach { placed ->
                val c = placed.clip
                val s = placed.startUs; val end = placed.endUs
                if (seen(s, end)) {
                    val l = px(s.toDouble()); val q = px(end.toDouble())
                    val lost = media[c.mediaId]?.lost == true
                    val a = if (hidden || lost) 0.35f else 1f
                    block(l, q, top, r.clipH, d, Tone.Raised) { _, _ ->
                        val m = media[c.mediaId]
                        e.strips[c.mediaId]?.let { strip(it, c, l, q, top, r.clipH, d, e.zoom, thumbs, a) }
                        val wave = e.wave(c)
                        if (wave != null && !c.muted && !(over?.muted ?: p.videoMuted)) { wave(wave, c, s, l, q, top + r.clipH * 0.7f, r.clipH * 0.3f, d, e.zoom, Color.White.copy(alpha = .75f), ::px); fades(c, l, q, top + r.clipH * .7f, r.clipH * .3f, d) }
                        m?.scenes?.forEach { t ->
                            if (t > c.inUs && t < c.outUs) {
                                val x = px((s + t - c.inUs).toDouble())
                                drawLine(Tone.Scene, Offset(x, top), Offset(x, top + r.clipH), 1.5f * d)
                                drawCircle(Tone.Scene, 3 * d, Offset(x, top + 5 * d))
                            }
                        }
                    }
                    fun veil(from: Float, to: Float) = drawPath(Path().apply { moveTo(from, top + r.clipH); lineTo(from, top); lineTo(to, top); close() }, Color.Black.copy(alpha = .6f))
                    if (placed.from == null) c.enter?.let { veil(l, min(q, l + (it.us / 1e6 * e.zoom * d).toFloat())) }
                    if (placed.to == null) c.leave?.let { veil(q, max(l, q - (it.us / 1e6 * e.zoom * d).toFloat())) }
                    diamonds(c, top + r.clipH - 7 * d, d, ::px)
                    if (lost) warning(l, q, top, r.clipH, d)
                }
            }
            // Over the clips on both of its sides
            clips.zipWithNext().forEach { (a, b) ->
                // The handles of a selected clip are there instead
                if (!seen(b.startUs, b.startUs) || !joins(b, a) || e.clip?.id == a.clip.id || e.clip?.id == b.clip.id) return@forEach
                val x = px(b.startUs.toDouble()); val y = top + r.clipH / 2
                val on = b.clip.id == e.join?.second?.id
                b.from?.let { j -> (j.halfUs / 1e6 * e.zoom * d).toFloat().let { w -> drawRect(Tone.Scene.copy(alpha = .28f), Offset(x - w, top), Size(2 * w, r.clipH)) } }
                if (on) drawRect(Tone.Scene, Offset(x - 2 * d, top - 2 * d), Size(4 * d, r.clipH + 4 * d))
                val s = 9 * d
                drawRoundRect(Color.Black, Offset(x - s - d, y - s - d), Size(2 * s + 2 * d, 2 * s + 2 * d), CornerRadius(6 * d))
                drawRoundRect(if (on) Tone.Scene else Color.White, Offset(x - s, y - s), Size(2 * s, 2 * s), CornerRadius(5 * d))
                if (b.from == null) drawLine(Color.Black, Offset(x, y - 5 * d), Offset(x, y + 5 * d), 2 * d)
                else drawPath(Path().apply { moveTo(x - 6 * d, y - 5 * d); lineTo(x, y); lineTo(x - 6 * d, y + 5 * d); close(); moveTo(x + 6 * d, y - 5 * d); lineTo(x, y); lineTo(x + 6 * d, y + 5 * d); close() }, Color.Black)
            }
            clips.find { it.clip.id == e.clip?.id }?.let { frame(px(it.startUs.toDouble()), px(it.endUs.toDouble()), top, r.clipH, d) }
            val plus = px((clips.lastOrNull()?.endUs ?: 0L).toDouble()) + 8 * d
            if (plus < size.width) {
                drawRoundRect(Color.White, Offset(plus, top + r.clipH / 2 - 20 * d), Size(40 * d, 40 * d), CornerRadius(12 * d))
                val o = Offset(plus + 20 * d, top + r.clipH / 2)
                drawLine(Color.Black, o - Offset(8 * d, 0f), o + Offset(8 * d, 0f), 2.5f * d); drawLine(Color.Black, o - Offset(0f, 8 * d), o + Offset(0f, 8 * d), 2.5f * d)
            }
            }
            // Music
            val lane = lanes(p.audio)
            p.audio.forEach { a ->
                if (!seen(a.startUs, a.endUs)) return@forEach
                val top = r.lane(lane.getValue(a.id))
                val l = px(a.startUs.toDouble()); val q = px(a.endUs.toDouble())
                val m = media[a.mediaId]
                val on = a.id == e.audio?.id
                block(l, q, top, r.laneH, d, if (m?.deleted == true) Tone.Line else Color(0xFF0E3A33)) { left, w ->
                    e.wave(a)?.let { wave(it, a, a.startUs, l, q, top + 2 * d, r.laneH - 4 * d, d, e.zoom, Tone.Audio.copy(alpha = if (a.muted) .25f else .8f), ::px) }
                    fades(a, l, q, top, r.laneH, d)
                    if (m != null) a.beatTimes(m).forEach { t -> px(t.toDouble()).let { x -> if (x in 0f..size.width) drawCircle(Color.White, 2.2f * d, Offset(x, top + r.laneH - 5 * d)) } }
                    label(texts, (if (a.percent == 100) "" else times(a.percent) + "  ") + (if (m?.deleted == true) "Not downloaded  ·  " else "") + (m?.name ?: ""), left, top - r.laneH * .24f, w, r.laneH, d, Color.White)
                }
                diamonds(a, top + r.laneH / 2, d, ::px)
                if (on) frame(l, q, top, r.laneH, d)
            }

            // Keyframes of the selected item, a row for every property
            if (e.unfolded) e.item?.let { item -> e.keyed.forEachIndexed { i, k ->
                val top = r.key(i); val h = KEY_ROW * d; val y = top + h / 2
                val l = px(item.startUs.toDouble()); val q = px(item.endUs.toDouble())
                drawRect(Color(0xFF191919), Offset(l, top + d), Size(q - l, h - 2 * d))
                val list = item.keys.getValue(k.id).filter { it.us + item.originUs in item.startUs..item.endUs }
                if (list.isNotEmpty()) drawLine(Tone.Dim.copy(alpha = .5f), Offset(px((list.first().us + item.originUs).toDouble()), y), Offset(px((list.last().us + item.originUs).toDouble()), y), d)
                // At the edge of the screen, where keyframes only pass by
                val name = texts.measure(k.label, TextStyle(Tone.Dim, 11.sp, FontWeight.SemiBold), maxLines = 1)
                drawRoundRect(Color.Black.copy(alpha = .75f), Offset(4 * d, top + 3 * d), Size(name.size.width + 10 * d, h - 6 * d), CornerRadius(5 * d))
                drawText(name, topLeft = Offset(9 * d, top + (h - name.size.height) / 2))
                list.forEach { a -> (e.key == k.id to a.us).let { on -> diamond(px((a.us + item.originUs).toDouble()), y, (if (on) 8 else 6) * d, if (on) Tone.Scene else Color.White, d) } }
            } }

            // Only the inside of this one moves now
            if (e.panel == Panel.SLIDE) (e.audio?.let { Triple(it.startUs to it.endUs, r.lane(lanes(p.audio).getValue(it.id)), r.laneH) } ?: e.clip?.let { c -> Triple(c.startUs to c.endUs, videoRows(p, r).first { it.first == e.track }.third, r.clipH) })?.let { (at, top, h) ->
                sliding(px(at.first.toDouble()), px(at.second.toDouble()), top, h, r.ruler, d)
            }

            // Where ends would look for something to snap to, and what they would take
            if (e.panel == Panel.SNAP) {
                val (top, h) = e.text?.let { r.text(textRows(p.texts).getValue(it.id)) to r.textH } ?: e.audio?.let { r.lane(lanes(p.audio).getValue(it.id)) to r.laneH } ?: e.track?.let { t -> videoRows(p, r).first { it.first == t }.third to r.clipH } ?: (r.capTop to r.capH)
                val from = min(top, r.videoTop)
                e.snapped(true, settings.snapWindowMs * 1000L)?.second?.filter { seen(it.area.first, it.area.last) }?.forEach { (area, at) ->
                    val l = px(area.first.toDouble()); val w = px(area.last.toDouble()) - l
                    drawRect(Tone.Scene.copy(alpha = .14f), Offset(l, from), Size(w, r.bottom - from))
                    drawRect(Tone.Scene.copy(alpha = .3f), Offset(l, top), Size(w, h))
                    if (at != null) { val x = px(at.toDouble()); drawLine(Tone.Scene, Offset(x, from), Offset(x, r.bottom), 2 * d) }
                }
            }

            // Down over the waveforms, so a word can be lined up with where it sounds
            e.caption?.let { c ->
                c.words.forEachIndexed { i, w ->
                    val x = px(minOf(c.wordStart(i), c.endUs).toDouble())
                    val on = e.words.any { it.id == w.id }
                    if (x in 0f..size.width) drawLine(Color.White.copy(alpha = if (on) .9f else .45f), Offset(x, r.videoTop), Offset(x, r.bottom), if (on) 1.5f * d else d)
                }
            }
        }

        drawLine(Color.White, Offset(size.width / 2, r.ruler - 4 * d), Offset(size.width / 2, size.height), 2 * d)
        stuck?.let { val x = px(it.toDouble()); drawLine(Tone.Scene, Offset(x, r.ruler - 4 * d), Offset(x, size.height), 2 * d) }
        // Over the playhead, which often stands on one
        p.marks.sortedBy { it.us }.let { l -> l.forEachIndexed { i, m ->
            val x = px(m.us.toDouble()); val on = m.id == e.mark?.id
            if (x > size.width + 10 * d) return@forEachIndexed
            tag(l, i)?.let { drawText(it, topLeft = Offset(x + 9 * d, r.ruler - 10 * d - it.size.height / 2)) }
            if (on) drawLine(Tone.Scene.copy(alpha = .6f), Offset(x, r.ruler), Offset(x, size.height), d)
            val y = r.ruler - 2 * d; val s = 5 * d
            drawPath(Path().apply { moveTo(x, y); lineTo(x - s, y - 6 * d); lineTo(x - s, y - 14 * d); lineTo(x + s, y - 14 * d); lineTo(x + s, y - 6 * d); close() }, if (on) Tone.Scene else Color.White)
        } }
    }
    menu?.let { at ->
        Box(Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }) {
            val mark = e.mark
            PopupMenu(true, { menu = null }, if (mark != null) listOf(MenuItem("Rename", Icons.Rounded.Edit) { e.naming = mark }, MenuItem("Delete", Icons.Rounded.DeleteOutline, danger = true, click = e::delete)) else listOfNotNull(
                MenuItem("Search", Icons.Rounded.Search, click = onSearch).takeIf { e.missing },
                MenuItem("Replace", Icons.Rounded.Autorenew, click = onReplace).takeIf { e.sound != null },
                MenuItem("Duplicate", Icons.Rounded.ContentCopy, click = e::duplicate), MenuItem("Delete", Icons.Rounded.DeleteOutline, danger = true, click = e::delete)))
        }
    }
    val p = e.project
    // They would lie under the arrows, and other rows are not what this is about
    if (e.panel == Panel.SLIDE) return@Box
    @Composable
    fun Switch(row: String, sees: Boolean, on: Boolean, top: (Rows) -> Float, tall: Int, change: (Project) -> Project) = IconBtn(
        if (sees) (if (on) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff) else if (on) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
        (if (sees) (if (on) "Hide " else "Show ") else if (on) "Mute " else "Unmute ") + row,
        // At the left edge until the start of the row pushes it out
        Modifier.offset { val r = rows(); val y = top(r); IntOffset(min(8 * d, px(0.0) - 52 * d).roundToInt(), if (y < r.ruler) -10_000 else y.roundToInt()) }.size(44.dp, tall.dp),
        tint = if (on) Tone.Dim else Tone.Scene, size = 20.dp,
    ) { e.edit(f = change) }
    if (p.captions.items.isNotEmpty()) Switch("captions", true, !p.captions.hidden, { it.capTop }, 28) { it.copy(captions = it.captions.copy(hidden = !it.captions.hidden)) }
    textRows(p.texts).entries.groupBy({ it.value }, { it.key }).forEach { (row, ids) -> key(row) { Switch("text ${row + 1}", true, p.texts.any { it.id in ids && !it.hidden }, { it.text(row) }, 28) { it.toggleTexts(row) } } }
    val media by Store.media.collectAsState()
    @Composable
    fun Switches(row: String, clips: List<Clip>, at: Int, hidden: Boolean, muted: Boolean, hide: (Project) -> Project, mute: (Project) -> Project) {
        val sound = clips.any { media[it.mediaId]?.hasAudio == true }
        Switch(row, true, !hidden, { it.video(at) }, if (sound) 29 else 58, hide)
        if (sound) Switch(row, false, !muted, { it.video(at) + it.clipH / 2 }, 29, mute)
    }
    if (p.clips.isNotEmpty()) Switches("video", p.clips, p.overlays.size, p.videoHidden, p.videoMuted, { it.copy(videoHidden = !it.videoHidden) }) { it.copy(videoMuted = !it.videoMuted) }
    p.overlays.forEachIndexed { i, t -> key(t.id) {
        fun change(q: Project, f: (VideoTrack) -> VideoTrack) = q.copy(overlays = q.overlays.map { if (it.id == t.id) f(it) else it })
        Switches("overlay ${i + 1}", t.clips, p.overlays.lastIndex - i, t.hidden, t.muted, { q -> change(q) { it.copy(hidden = !it.hidden) } }) { q -> change(q) { it.copy(muted = !it.muted) } }
    } }
    lanes(p.audio).entries.groupBy({ it.value }, { it.key }).forEach { (lane, ids) -> key(lane) { Switch("music ${lane + 1}", false, p.audio.any { it.id in ids && !it.muted }, { it.lane(lane) }, 38) { it.toggleLane(lane) } } }
    }
}

private const val HOLD_MS = 350L

/** What a hit selects when it is on an item that has a menu. */
private val Hit.item: Sel? get() = when (this) {
    is Hit.OnClip -> Sel.OfClip(id)
    is Hit.OnAudio -> Sel.OfAudio(id)
    is Hit.OnCaption -> Sel.OfCaption(id)
    is Hit.OnText -> Sel.OfText(id)
    is Hit.OnMark -> Sel.OfMark(id)
    else -> null
}

private fun tap(h: Hit, e: Editor, add: (String) -> Unit) {
    when (h) {
        is Hit.Add -> add(h.track)
        is Hit.OnJoin -> { e.select(Sel.OfJoin(h.id)); e.open(Panel.TRANSITION) }
        Hit.OnKeys -> e.key = null
        is Hit.OnKey -> { e.item?.let { e.player.seek(h.us + it.originUs) }; if (e.panel != Panel.ANIMATE) e.open(Panel.ANIMATE); e.key = h.id to h.us }
        is Hit.OnTrack -> e.select(Sel.OfTrack(h.id).takeIf { it != e.sel } ?: Sel.None)
        Hit.Empty -> e.select(Sel.None)
        is Hit.OnClip -> e.select(if (e.clip?.id == h.id) Sel.OfTrack(e.track!!) else Sel.OfClip(h.id))
        is Hit.OnAudio -> e.select(if (e.audio?.id == h.id) Sel.None else Sel.OfAudio(h.id))
        Hit.OnCaptions -> e.select(if (e.sel == Sel.Captions) Sel.None else Sel.Captions)
        is Hit.OnCaption -> e.select(if (e.caption?.id == h.id && e.words.isEmpty()) Sel.Captions else Sel.OfCaption(h.id))
        is Hit.OnText -> e.select(if (e.text?.id == h.id && e.words.isEmpty()) Sel.None else Sel.OfText(h.id))
        is Hit.OnMark -> e.select(if (e.mark?.id == h.id) Sel.None else Sel.OfMark(h.id))
        is Hit.OnWord -> e.select(if (e.word?.id == h.word) Sel.OfCaption(h.id) else Sel.OfCaption(h.id, setOf(h.word)))
    }
}

/** True once the finger moved (or a second one landed), false when it lifted first, null after [hold] ms at rest. */
private suspend fun AwaitPointerEventScope.beyondSlop(start: Offset, hold: Long = Long.MAX_VALUE): Boolean? = withTimeoutOrNull(hold) {
    while (true) {
        val ev = awaitPointerEvent()
        if (ev.changes.size > 1) return@withTimeoutOrNull true
        val c = ev.changes.first()
        if (!c.pressed) return@withTimeoutOrNull false
        if ((c.position - start).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull true
    }
    @Suppress("UNREACHABLE_CODE") true
}

// ---- Drawing

private fun DrawScope.ruler(p: Project, r: Rows, d: Float, zoom: Float, from: Double, to: Double, px: (Double) -> Float, texts: TextMeasurer) {
    val style = TextStyle(Tone.Dim, 10.sp)
    val steps = listOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600)
    val step = (steps.firstOrNull { it * zoom >= 64 } ?: 600)
    var s = (max(0.0, from) / 1e6 / step).toLong() * step
    while (s * 1e6 <= to) {
        val x = px(s * 1e6)
        val t = texts.measure(clock(s * 1_000_000), style)
        drawText(t, topLeft = Offset(x - t.size.width / 2, 3 * d))
        s += step
    }
    // Single frames once they are wide enough to aim at
    if (zoom / p.fps >= 5) {
        var f = p.frameAt(max(0.0, from).toLong())
        while (p.frameToUs(f) <= to) { px(p.frameToUs(f).toDouble()).let { drawLine(Tone.Line, Offset(it, 18 * d), Offset(it, 22 * d), d) }; f++ }
    }
}

private inline fun DrawScope.block(l: Float, q: Float, top: Float, h: Float, d: Float, color: Color, content: DrawScope.(left: Float, width: Float) -> Unit) {
    val gap = min(1f * d, (q - l) / 4)
    val rect = Rect(l + gap, top, max(q - gap, l + gap + 1), top + h)
    val radius = CornerRadius(min(7 * d, rect.width / 2))
    val path = Path().apply { addRoundRect(RoundRect(rect, radius)) }
    drawPath(path, color)
    clipPath(path) { content(max(rect.left, 0f), min(rect.right, size.width) - max(rect.left, 0f)) }
}

private fun DrawScope.diamond(x: Float, y: Float, s: Float, color: Color, d: Float) {
    fun shape(k: Float) = Path().apply { moveTo(x - k, y); lineTo(x, y - k); lineTo(x + k, y); lineTo(x, y + k); close() }
    drawPath(shape(s + 1.5f * d), Color.Black); drawPath(shape(s), color)
}

/** Small marks on an item where it has keyframes. */
private fun DrawScope.diamonds(t: Keyed<*>, y: Float, d: Float, px: (Double) -> Float) {
    if (t.keys.isNotEmpty()) t.keyTimes.forEach { us -> px(us.toDouble()).let { x -> if (x in 0f..size.width) diamond(x, y, 3.5f * d, Color.White, d) } }
}

/** White outline with grab bars for the selected element. */
private fun DrawScope.frame(l: Float, q: Float, top: Float, h: Float, d: Float) {
    val bar = 14 * d
    drawRoundRect(Color.White, Offset(l - bar, top), Size(bar + 3 * d, h), CornerRadius(6 * d))
    drawRoundRect(Color.White, Offset(q - 3 * d, top), Size(bar + 3 * d, h), CornerRadius(6 * d))
    drawRect(Color.White, Offset(l, top), Size(q - l, h), style = Stroke(2 * d))
    for (x in listOf(l - bar / 2, q + bar / 2)) drawLine(Color.Black, Offset(x, top + h * .32f), Offset(x, top + h * .68f), 2 * d)
}

/** Arrows on both sides of an item whose inside can be pulled, in sight also when its ends are not. Everything else is dimmed. */
private fun DrawScope.sliding(l: Float, q: Float, top: Float, h: Float, from: Float, d: Float) {
    clipRect(l, top, q, top + h, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = .6f), Offset(0f, from), Size(size.width, size.height - from)) }
    if (q < 0 || l > size.width) return
    drawRect(Tone.Scene.copy(alpha = .16f), Offset(l, top), Size(q - l, h))
    drawRect(Tone.Scene, Offset(l, top), Size(q - l, h), style = Stroke(2.5f * d))
    val w = 24 * d
    for ((x, by) in listOf(max(l - w, 0f) to -1, min(q, size.width - w) to 1)) {
        drawRoundRect(Tone.Scene, Offset(x, top - d), Size(w, h + 2 * d), CornerRadius(7 * d))
        val c = Offset(x + w / 2, top + h / 2)
        drawPath(Path().apply { moveTo(c.x - 3 * d * by, c.y - 7 * d); lineTo(c.x + 4 * d * by, c.y); lineTo(c.x - 3 * d * by, c.y + 7 * d) }, Color.Black, style = Stroke(3 * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Marks an item whose file is missing. The sign stays in sight for as long as the item is. */
private fun DrawScope.warning(l: Float, q: Float, top: Float, h: Float, d: Float) {
    val w = 2.5f * d
    drawRoundRect(Tone.Scene, Offset(l + w, top + w), Size(max(0f, q - l - 2 * w), h - 2 * w), CornerRadius(5 * d), Stroke(w))
    val a = max(l, 0f); val b = min(q, size.width)
    if (b - a < 34 * d) return
    val x = (a + b) / 2; val y = top + h / 2
    drawCircle(Color.Black.copy(alpha = .75f), 17 * d, Offset(x, y))
    drawPath(Path().apply { moveTo(x, y - 10 * d); lineTo(x + 10 * d, y + 7 * d); lineTo(x - 10 * d, y + 7 * d); close() }, Tone.Scene, style = Stroke(2 * d, join = StrokeJoin.Round))
    drawLine(Tone.Scene, Offset(x, y - 3.5f * d), Offset(x, y + d), 2 * d)
    drawCircle(Tone.Scene, 1.2f * d, Offset(x, y + 4 * d))
}

private fun DrawScope.label(texts: TextMeasurer, text: String, left: Float, top: Float, w: Float, h: Float, d: Float, color: Color) {
    if (w < 14 * d || text.isEmpty()) return
    val t = texts.measure(text.take(60), TextStyle(color, 11.sp, FontWeight.SemiBold), maxLines = 1, softWrap = false)
    drawText(t, topLeft = Offset(left + 7 * d, top + (h - t.size.height) / 2))
}

private fun thumb(s: Strip, i: Int, cache: LruCache<Pair<Strip, Int>, ImageBitmap>): ImageBitmap {
    val k = i.coerceIn(0, s.count - 1)
    return cache.get(s to k) ?: s.picture(k).asImageBitmap().also { cache.put(s to k, it) }
}

private fun DrawScope.strip(s: Strip, c: Clip, l: Float, q: Float, top: Float, h: Float, d: Float, zoom: Float, cache: LruCache<Pair<Strip, Int>, ImageBitmap>, alpha: Float) {
    val w = h * s.width / s.height
    val tileUs = w / d / zoom * 1e6
    // Tiles are tied to source time, so pictures stay put while trimming
    var k = (c.inUs / tileUs).toLong()
    while (true) {
        val x = l + ((k * tileUs - c.inUs) / 1e6 * zoom * d).toFloat()
        if (x > q || x > size.width) break
        if (x + w > 0) {
            val b = thumb(s, ((k + .5) * tileUs / s.stepUs).toInt(), cache)
            drawImage(b, dstOffset = IntOffset(x.roundToInt(), top.roundToInt()), dstSize = IntSize(w.roundToInt() + 1, h.roundToInt()), alpha = alpha)
        }
        k++
    }
}

/** Darkens what the fades of a sound take away, above the curve that is heard. */
private fun DrawScope.fades(s: Sound, l: Float, q: Float, top: Float, h: Float, d: Float) {
    val f = Fade(s.durationUs.toDouble(), s.fadeInUs.toDouble(), s.fadeOutUs.toDouble())
    if (f.none) return
    fun side(end: Float, us: Double, by: Int) {
        if (us <= 0) return
        val w = (us / s.durationUs * (q - l)).toFloat() * by
        val line = Path().apply { moveTo(end, top + h); for (i in 1..32) lineTo(end + w * i / 32, top + h * (1 - sin(i / 64f * PI.toFloat()))) }
        drawPath(Path().apply { addPath(line); lineTo(end, top); close() }, Color.Black.copy(alpha = .6f))
        drawPath(line, Color.White.copy(alpha = .8f), style = Stroke(1.2f * d))
    }
    side(l, f.head, 1); side(q, f.tail, -1)
}

private fun DrawScope.wave(w: ByteArray, s: Sound, startUs: Long, l: Float, q: Float, top: Float, h: Float, d: Float, zoom: Float, color: Color, px: (Double) -> Float) {
    val step = 3 * d
    val gain = if (VOLUME in s.keys) 1f else dbToGain(s.gainDb)
    val level = s.keys[VOLUME]
    val perPx = 1e6 / zoom / d
    val rate = WAVE_RATE * s.percent / 100.0
    val x0 = px(startUs.toDouble())
    val points = ArrayList<Offset>()
    var x = max(l, 0f).let { it - (it - x0).mod(step) }
    val end = min(q, size.width)
    while (x < end) {
        val a = ((s.inUs + (x - x0) * perPx) / 1e6 * rate).toInt()
        val b = max(a + 1, ((s.inUs + (x + step - x0) * perPx) / 1e6 * rate).toInt())
        var m = 0
        for (i in max(a, 0) until min(b, w.size)) m = max(m, w[i].toInt())
        val half = max(.5f * d, min(1f, m / 127f * gain * if (level == null) 1f else dbToGain(level.value(s.inUs + ((x - x0) * perPx).toLong(), 0))) * h / 2)
        points += Offset(x, top + h / 2 - half); points += Offset(x, top + h / 2 + half)
        x += step
    }
    drawPoints(points, PointMode.Lines, color, 1.8f * d)
}

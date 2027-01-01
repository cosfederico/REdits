package com.redits.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.redits.engine.FramePainter
import com.redits.data.Store
import com.redits.model.*
import com.redits.ui.*

private fun seconds(us: Long) = "%.1f s".format(us / 1e6)
private val eases = Ease.entries.map { it to it.label }

/** Ready-made moves for clips, and the keyframes of whatever is selected. */
@Composable
fun AnimatePanel(e: Editor) {
    val clip = e.clip
    var presets by remember(clip?.id) { mutableStateOf(clip != null && clip.keys.isEmpty()) }
    val first = clip != null && presets && e.key == null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (clip != null) Chips(listOf(true to "Presets", false to "Keyframes"), first) { presets = it; e.key = null }
        Swap(first) { if (it) e.clip?.let { c -> Presets(e, c) } else Keyframes(e) }
    }
}

@Composable
private fun Presets(e: Editor, c: Clip) {
    fun set(f: (Move) -> Move) = e.updateClip { q -> q.copy(move = q.move?.let(f)) }
    val clock = rememberClock()
    val still = e.still(c, c.inUs + c.durationUs / 2)
    Samples(listOf(null to "None") + Moves.entries.map { it to it.label }, c.move?.kind, Modifier.padding(bottom = 6.dp), pick = { k -> e.updateClip { q -> q.copy(move = k?.let { q.move?.copy(kind = it) ?: Move(it) }) }; e.end() }) { k ->
        val shown = Clip("", "", 0, PLAYED_US, move = k?.let { Move(it, c.move?.span ?: .2f, ease = c.move?.ease ?: Ease.LINEAR) })
        Canvas(Modifier.fillMaxSize()) { scene(still, shown.shownAt(minOf(clock.longValue % (PLAYED_US + REST_US), PLAYED_US)), Veil(), WARM) }
    }
    Swap(c.move, key = { it == null }) { m ->
        if (m == null) return@Swap
        val length = m.lengthUs(c)
        val pace = m.span / (length / 1e6f)
        Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            SlideRow("Span", m.span, .02f..1f, pct(m.span), done = e::end) { v -> set { it.copy(span = v) } }
            // The other way to say how long it takes
            SlideRow("Speed", pace, .01f..1f, "${pct(pace)}/s", done = e::end) { v -> set { it.copy(us = (it.span / v * 1e6).toLong().coerceIn(100_000, maxOf(100_000, c.durationUs))) } }
            Eases(m.ease, clock) { v -> set { it.copy(ease = v) }; e.end() }
            SwitchRow("As long as the clip", m.us <= 0) { on -> set { it.copy(us = if (on) 0 else c.durationUs) }; e.end() }
            Reveal(m.us > 0) { SlideRow("Duration", length / 1e6f, .1f..maxOf(.2f, c.durationUs / 1e6f), seconds(length), done = e::end) { v -> set { it.copy(us = (v * 1e6).toLong()) } } }
            Scroller(Modifier.padding(vertical = 6.dp)) { Pill("Turn into keyframes", icon = Rhombus, filled = false) { e.updateOnly(c.id) { it.moveToKeys() }; e.end() } }
        }
    }
}

// ---- What the choices look like, with the pictures of the clips themselves

private const val PLAYED_US = 2_000_000L
private const val REST_US = 500_000L
/** In place of pictures that are not there yet. */
private val WARM = listOf(Color(0xFFFFB347), Color(0xFF7A2E5D))
private val COLD = listOf(Color(0xFF6FC3FF), Color(0xFF1C2B5E))

/** A small picture of [c] at [us] of its file, the one in the timeline. */
@Composable
fun Editor.still(c: Clip?, us: Long): ImageBitmap? = still(c?.mediaId, us)

@Composable
fun Editor.still(media: String?, us: Long): ImageBitmap? {
    val s = strips[media ?: return null] ?: return null
    val i = ((us + s.stepUs / 2) / s.stepUs).toInt()
    return remember(s, i) { s.picture(i).asImageBitmap() }
}

/** Draws [b] over all of the card, placed like [c] and colored by [v], as the renderer would. */
fun DrawScope.scene(b: ImageBitmap?, c: Clip, v: Veil, instead: List<Color>, alpha: Float = 1f) {
    val tint = if (v.keep == 1f && v.add == 0f) null else ColorFilter.colorMatrix(ColorMatrix(FloatArray(20) { if (it == 18) 1f else if (it < 15 && it % 6 == 0) v.keep else if (it < 15 && it % 5 == 4) v.add * 255 else 0f }))
    withTransform({ translate(c.x * size.width, c.y * size.height); scale(c.scale, c.scale) }) {
        if (b == null) return@withTransform drawRect(Brush.linearGradient(instead), alpha = alpha * v.alpha, colorFilter = tint)
        val k = maxOf(size.width / b.width, size.height / b.height)
        withTransform({ translate((size.width - b.width * k) / 2, (size.height - b.height * k) / 2); scale(k, k, Offset.Zero) }) { drawImage(b, alpha = alpha * v.alpha, colorFilter = tint) }
    }
}

@Composable
private fun Eases(value: Ease?, clock: LongState, enabled: Boolean = true, pick: (Ease) -> Unit) = Samples(eases, value, Modifier.padding(vertical = 6.dp), DpSize(84.dp, 48.dp), enabled, pick) { v ->
    Canvas(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 11.dp)) {
        fun at(k: Float) = Offset(size.width * k, size.height * (1 - v.of(k)))
        val curve = Path().apply { moveTo(0f, size.height); for (i in 1..24) at(i / 24f).let { lineTo(it.x, it.y) } }
        drawPath(curve, Tone.Dim, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(Color.White, 3.5.dp.toPx(), at((clock.longValue % (PLAYED_US + REST_US) / PLAYED_US.toFloat()).coerceAtMost(1f)))
    }
}

@Composable
private fun Keyframes(e: Editor) {
    val item = e.item ?: return
    val some = item.keys.isNotEmpty()
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(Icons.Rounded.SkipPrevious, "Previous keyframe", enabled = some) { e.skipKey(-1) }
        IconBtn(Icons.Rounded.SkipNext, "Next keyframe", enabled = some) { e.skipKey(1) }
        Box(Modifier.weight(1f))
        if (e.keyNow != null) IconBtn(Icons.Rounded.DeleteOutline, "Delete keyframe") { e.deleteKey() }
        IconBtn(if (e.unfolded) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore, if (e.unfolded) "Hide keyframes in the timeline" else "Show keyframes in the timeline", enabled = some) { e.unfolded = !e.unfolded }
    }
    // Always there, so the panel keeps its size from one keyframe to the next
    if (some) Eases(e.keyNow?.ease, rememberClock(), e.keyNow != null) { e.easeKey(it) }
    Column(Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState())) {
        // Voice and the rest have to be known first. Those that move come first
        val split = e.sound?.let { Store.isolated(it) } == true
        item.dials.filter { split || it.id != VOICE && it.id != REST || it.id in item.keys }.sortedBy { it.id !in item.keys }.forEach { d ->
            val here = e.hasKey(d.id)
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(d.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                item.keys[d.id]?.let { Text("${it.size}", color = Tone.Dim, style = MaterialTheme.typography.labelMedium) }
                IconBtn(Rhombus, "${if (here) "Remove" else "Add"} keyframe: ${d.label}", tint = if (here) Tone.Scene else if (d.id in item.keys) Tone.Text else Tone.Dim, size = 20.dp) { e.toggleKey(d.id) }
            }
        }
    }
}

/** For the selected cut, or for both ends of the selected clip. */
@Composable
fun TransitionPanel(e: Editor) {
    e.join?.let { (a, b) -> TransitionPage(e, a, b, b.join, minOf(a.durationUs, b.durationUs)) { t -> e.updateOnly(b.id) { it.copy(join = t) } }; return }
    val c = e.clip ?: return
    var out by remember(c.id) { mutableStateOf(false) }
    val row = e.track?.let(e.project::clipsOf).orEmpty()
    val i = row.indexOfFirst { it.id == c.id }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chips(listOf(false to "In", true to "Out"), out) { out = it }
        Swap(out) { out ->
            val taken = if (out) joinOf(c, row.getOrNull(i + 1)) else joinOf(row.getOrNull(i - 1), c)
            if (taken != null) Text("The transition at the cut is used here", Modifier.padding(horizontal = 16.dp), color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
            else TransitionPage(e, c.takeIf { out }, c.takeIf { !out }, if (out) c.leave else c.enter, c.durationUs) { t -> e.updateOnly(c.id) { if (out) it.copy(leave = t) else it.copy(enter = t) } }
        }
    }
}

/** From [a] to [b]; one of them is missing at the end of a single clip. */
@Composable
private fun TransitionPage(e: Editor, a: Clip?, b: Clip?, t: Transition?, room: Long, set: (Transition?) -> Unit) {
    val clock = rememberClock()
    // Close to the cut, but not so close that both halves of a split clip look the same
    val before = e.still(a, a?.let { it.outUs - it.durationUs / 4 } ?: 0); val after = e.still(b, b?.let { it.inUs + it.durationUs / 4 } ?: 0)
    Samples(listOf(null to "None") + Cut.entries.map { it to it.label }, t?.kind, Modifier.padding(bottom = 6.dp), pick = { k -> set(k?.let { t?.copy(kind = it) ?: Transition(it) }); e.end() }) { k ->
        val ease = t?.ease ?: Ease.LINEAR
        // A small project with nothing but the transition
        val shown = remember(k, ease, a == null, b == null) {
            val cut = k?.let { Transition(it, 1_000_000, ease) }; val half = PLAYED_US / 2
            Project(name = "", clips = listOfNotNull(
                a?.let { Clip("a", "", 0, half, leave = cut.takeIf { b == null }) },
                b?.let { Clip("b", "", 0, half, startUs = half, enter = cut.takeIf { a == null }, join = cut.takeIf { a != null }) },
            )).placed()
        }
        Canvas(Modifier.fillMaxSize().background(Color.Black)) {
            val us = clock.longValue % PLAYED_US
            val l = shown.filter { it.shows(us) }
            // Over the first one at full strength, which comes to the same as adding up both
            l.forEachIndexed { i, q -> scene(if (q.clip.id == "a") before else after, q.clip, q.veil(us), if (q.clip.id == "a") WARM else COLD, if (i == 1) q.weight(us) else 1f) }
        }
    }
    Swap(t, key = { it == null }) { t ->
        if (t == null) return@Swap
        val most = room.coerceIn(2 * MIN_TRANSITION, 5_000_000)
        SlideRow("Duration", minOf(t.us, most) / 1e6f, MIN_TRANSITION / 1e6f..most / 1e6f, "%.2f s".format(minOf(t.us, most) / 1e6), done = e::end) { v -> set(t.copy(us = (v * 1e6).toLong())) }
        Eases(t.ease, clock) { set(t.copy(ease = it)); e.end() }
    }
}

@Composable
fun FramePanel(e: Editor) {
    val p = e.project
    val f = p.frame
    fun set(g: (VideoFrame) -> VideoFrame) = e.live { it.copy(frame = g(it.frame)) }
    val under = remember { e.player.position.value.let { at -> p.clips.find { at in it.startUs until it.endUs } to at } }
    val still = e.still(under.first, under.first?.let { under.second - it.startUs + it.inUs } ?: 0)
    // Cards in the format of the project, as large as fits
    val k = minOf(150f / p.width, 96f / p.height)
    val card = DpSize((p.width * k).dp, (p.height * k).dp)
    Samples(FrameKind.entries.map { it to it.label }, f.kind, Modifier.padding(bottom = 6.dp), card, pick = { k -> set { k.start(it.above) }; e.end() }) { kind ->
        val shown = if (kind == f.kind) f else kind.start()
        val density = LocalDensity.current
        val frame = remember(shown.copy(opacity = 1f), card, density) { with(density) { FramePainter.paint(shown, card.width.roundToPx().coerceAtLeast(1), card.height.roundToPx().coerceAtLeast(1)) }.asImageBitmap() }
        Canvas(Modifier.fillMaxSize()) { scene(still, Clip("", "", 0, 1), Veil(), WARM); drawImage(frame, alpha = shown.opacity) }
    }
    Swap(f, key = { it.kind == FrameKind.NONE }) { f ->
        if (f.kind == FrameKind.NONE) return@Swap
        Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            ColorRow(f.color, e::end) { c -> set { it.copy(color = c) } }
            SlideRow(if (f.kind == FrameKind.CAMERA) "Margin" else "Size", f.size, .01f..if (f.kind == FrameKind.BARS) .6f else .25f, pct(f.size), done = e::end) { v -> set { it.copy(size = v) } }
            Reveal(f.kind != FrameKind.BARS && f.kind != FrameKind.CAMERA) { SlideRow("Corners", f.radius, 0f..0.5f, pct(f.radius), done = e::end) { v -> set { it.copy(radius = v) } } }
            SlideRow("Opacity", f.opacity, 0f..1f, pct(f.opacity), done = e::end) { v -> set { it.copy(opacity = v) } }
            SwitchRow("In front of texts", f.above) { v -> set { it.copy(above = v) }; e.end() }
        }
    }
}

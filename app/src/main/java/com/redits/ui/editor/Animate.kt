package com.redits.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.redits.model.*
import com.redits.ui.*

private fun seconds(us: Long) = "%.1f s".format(us / 1e6)
private val eases = Ease.entries.map { it to it.label }

/** Ready-made moves for clips, and the keyframes of whatever is selected. */
@Composable
fun AnimatePanel(e: Editor) {
    val clip = e.clip
    var presets by remember(clip?.id) { mutableStateOf(clip != null && clip.keys.isEmpty()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (clip != null) Chips(listOf(true to "Presets", false to "Keyframes"), presets && e.key == null) { presets = it; e.key = null }
        if (clip != null && presets && e.key == null) Presets(e, clip) else Keyframes(e)
    }
}

@Composable
private fun Presets(e: Editor, c: Clip) {
    val m = c.move
    fun set(f: (Move) -> Move) = e.updateClip { q -> q.copy(move = q.move?.let(f)) }
    Column(Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
        Chips(listOf(null to "None") + Moves.entries.map { it to it.label }, m?.kind, Modifier.padding(bottom = 6.dp)) { k -> e.updateClip { q -> q.copy(move = k?.let { q.move?.copy(kind = it) ?: Move(it) }) }; e.end() }
        if (m == null) return@Column
        val length = m.lengthUs(c)
        val pace = m.span / (length / 1e6f)
        SlideRow("Span", m.span, .02f..1f, pct(m.span), done = e::end) { v -> set { it.copy(span = v) } }
        // The other way to say how long it takes
        SlideRow("Speed", pace, .01f..1f, "${pct(pace)}/s", done = e::end) { v -> set { it.copy(us = (it.span / v * 1e6).toLong().coerceIn(100_000, maxOf(100_000, c.durationUs))) } }
        SwitchRow("As long as the clip", m.us <= 0) { on -> set { it.copy(us = if (on) 0 else c.durationUs) }; e.end() }
        if (m.us > 0) SlideRow("Duration", length / 1e6f, .1f..maxOf(.2f, c.durationUs / 1e6f), seconds(length), done = e::end) { v -> set { it.copy(us = (v * 1e6).toLong()) } }
        Chips(eases, m.ease, Modifier.padding(vertical = 6.dp)) { v -> set { it.copy(ease = v) }; e.end() }
        Scroller(Modifier.padding(vertical = 6.dp)) { Pill("Turn into keyframes", icon = Rhombus, filled = false) { e.updateOnly(c.id) { it.moveToKeys() }; e.end() } }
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
    e.keyNow?.let { k -> Chips(eases, k.ease) { e.easeKey(it) } }
    Column(Modifier.heightIn(max = 190.dp).verticalScroll(rememberScrollState())) {
        // Those that move come first
        item.dials.sortedBy { it.id !in item.keys }.forEach { d ->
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
    e.join?.let { (a, b) -> TransitionPage(b.join, minOf(a.durationUs, b.durationUs), e::end) { t -> e.updateOnly(b.id) { it.copy(join = t) } }; return }
    val c = e.clip ?: return
    var out by remember(c.id) { mutableStateOf(false) }
    val row = e.track?.let(e.project::clipsOf).orEmpty()
    val i = row.indexOfFirst { it.id == c.id }
    val taken = if (out) joinOf(c, row.getOrNull(i + 1)) else joinOf(row.getOrNull(i - 1), c)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chips(listOf(false to "In", true to "Out"), out) { out = it }
        if (taken != null) Text("The transition at the cut is used here", Modifier.padding(horizontal = 16.dp), color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
        else TransitionPage(if (out) c.leave else c.enter, c.durationUs, e::end) { t -> e.updateOnly(c.id) { if (out) it.copy(leave = t) else it.copy(enter = t) } }
    }
}

@Composable
private fun TransitionPage(t: Transition?, room: Long, done: () -> Unit, set: (Transition?) -> Unit) = Column {
    Chips(listOf(null to "None") + Cut.entries.map { it to it.label }, t?.kind, Modifier.padding(bottom = 6.dp)) { k -> set(k?.let { t?.copy(kind = it) ?: Transition(it) }); done() }
    if (t == null) return@Column
    val most = room.coerceIn(2 * MIN_TRANSITION, 5_000_000)
    SlideRow("Duration", minOf(t.us, most) / 1e6f, MIN_TRANSITION / 1e6f..most / 1e6f, "%.2f s".format(minOf(t.us, most) / 1e6), done = done) { v -> set(t.copy(us = (v * 1e6).toLong())) }
    Chips(eases, t.ease, Modifier.padding(top = 6.dp)) { set(t.copy(ease = it)); done() }
}

@Composable
fun FramePanel(e: Editor) {
    val f = e.project.frame
    fun set(g: (VideoFrame) -> VideoFrame) = e.live { it.copy(frame = g(it.frame)) }
    Column(Modifier.heightIn(max = 270.dp).verticalScroll(rememberScrollState())) {
        Chips(FrameKind.entries.map { it to it.label }, f.kind, Modifier.padding(bottom = 6.dp)) { k -> set { k.start(it.above) }; e.end() }
        if (f.kind == FrameKind.NONE) return@Column
        ColorRow(f.color, e::end) { c -> set { it.copy(color = c) } }
        SlideRow(if (f.kind == FrameKind.CAMERA) "Margin" else "Size", f.size, .01f..if (f.kind == FrameKind.BARS) .6f else .25f, pct(f.size), done = e::end) { v -> set { it.copy(size = v) } }
        if (f.kind != FrameKind.BARS && f.kind != FrameKind.CAMERA) SlideRow("Corners", f.radius, 0f..0.5f, pct(f.radius), done = e::end) { v -> set { it.copy(radius = v) } }
        SlideRow("Opacity", f.opacity, 0f..1f, pct(f.opacity), done = e::end) { v -> set { it.copy(opacity = v) } }
        SwitchRow("In front of texts", f.above) { v -> set { it.copy(above = v) }; e.end() }
    }
}

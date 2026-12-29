package com.redits.ui.editor

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.redits.audio.Loudness
import com.redits.data.Store
import com.redits.ml.Kind
import com.redits.ml.Model
import com.redits.ml.Models
import com.redits.model.*
import com.redits.ui.*
import com.redits.work.Jobs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private fun db(v: Float) = if (v <= -60f) "Off" else "%+.1f dB".format(v)
fun pct(v: Float) = "${(v * 100).roundToInt()}%"

@Composable
fun PanelBody(e: Editor, panel: Panel) = when (panel) {
    Panel.CROP -> CropPanel(e)
    Panel.ADJUST -> AdjustPanel(e)
    Panel.VOLUME -> VolumePanel(e)
    Panel.SPEED -> SpeedPanel(e)
    Panel.VOICE -> VoicePanel(e)
    Panel.BEATS -> BeatsPanel(e)
    Panel.SLIDE -> SlidePanel(e)
    Panel.LEVELS -> LevelsPanel(e)
    Panel.SNAP -> SnapPanel(e)
    Panel.CAPTIONS -> CaptionsPanel(e)
    Panel.STYLE -> StylePanel(e)
    Panel.BLEND -> BlendPanel(e)
    Panel.MASK -> MaskPanel(e)
    Panel.TEXT -> LayerTextPanel(e)
    Panel.ANIMATE -> AnimatePanel(e)
    Panel.TRANSITION -> TransitionPanel(e)
    Panel.FRAME -> FramePanel(e)
    // A sheet of its own
    Panel.LINES -> Unit
}

@Composable
private fun CropPanel(e: Editor) {
    val c = e.clipNow ?: return
    val m = Store.media.value[c.mediaId] ?: return
    LaunchedEffect(c.id) { e.cropRatio = null }
    fun set(r: Float?, crop: Crop) { e.cropRatio = r; e.updateClip { it.copy(crop = crop) }; e.end() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Scroller {
            Chip("Original", c.crop == Crop() && e.cropRatio == null) { set(null, Crop()) }
            Chip("Custom", c.crop != Crop() && e.cropRatio == null) { e.cropRatio = null }
            Ratios.forEach { (n, r) -> Chip(n, e.cropRatio == r) { set(r, cropTo(m, r, c.crop)) } }
        }
        Scroller {
            Chip("Fit", !c.fill) { e.updateClip { it.copy(fill = false) }; e.end() }
            Chip("Fill", c.fill) { e.updateClip { it.copy(fill = true) }; e.end() }
            Chip("Reset", false) { e.cropRatio = null; e.updateClip { it.copy(crop = Crop(), scale = 1f, x = 0f, y = 0f, rotation = 0f) }; e.end() }
        }
    }
}

@Composable
private fun AdjustPanel(e: Editor) {
    val a = e.clipNow?.adjust ?: return
    fun set(f: (Adjust) -> Adjust) = e.updateClip { it.copy(adjust = f(it.adjust)) }
    Column(Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
        SlideRow("Brightness", a.brightness, -1f..1f, pct(a.brightness), done = e::end) { v -> set { it.copy(brightness = v) } }
        SlideRow("Contrast", a.contrast, -1f..1f, pct(a.contrast), done = e::end) { v -> set { it.copy(contrast = v) } }
        SlideRow("Saturation", a.saturation, -1f..1f, pct(a.saturation), done = e::end) { v -> set { it.copy(saturation = v) } }
        SlideRow("Sharpness", a.sharpness, 0f..5f, pct(a.sharpness), done = e::end) { v -> set { it.copy(sharpness = v) } }
        SlideRow("Radius", a.radius, .1f..20f, "%.1f px".format(a.radius), done = e::end) { v -> set { it.copy(radius = v) } }
        SlideRow("Threshold", a.threshold, 0f..60f, "${a.threshold.roundToInt()}", done = e::end) { v -> set { it.copy(threshold = v) } }
        SlideRow("Detail", a.detail, 0f..2f, pct(a.detail), done = e::end) { v -> set { it.copy(detail = v) } }
        Scroller(Modifier.padding(vertical = 6.dp)) {
            Chip("Reset", false) { set { Adjust() }; e.end() }
            e.track?.let { t -> if (e.project.clipsOf(t).size > 1 && !e.project.synced(t)) Chip("Apply to all", false) { e.edit { p -> p.onTrack(t) { l -> l.map { it.copy(adjust = a) } } } } }
        }
    }
}

@Composable
private fun VolumePanel(e: Editor) {
    val s = e.soundNow ?: return
    val most = (s.durationUs / 1e6f).coerceIn(.1f, 10f)
    fun shown(us: Long) = if (us == 0L) "Off" else "%.1f s".format(us / 1e6)
    fun us(v: Float) = if (v < .05f) 0L else (v * 1e6).toLong()
    val target = Store.settings.collectAsState().value.clipLufs
    val l = e.loudness[s.id]?.takeIf { it.lufs > -70 }
    LaunchedEffect(s.id, s.inUs, s.outUs, s.speed, s.keepPitch, s.part, e.wave(s)) { if (l != null) delay(300); e.measure(s) }
    Column {
        Scroller(Modifier.padding(bottom = 6.dp)) {
            Pill("Auto", icon = Icons.Rounded.AutoFixHigh, enabled = l != null) { e.levelTo(target); e.end() }
            LufsPicker(target, e::end) { v -> Store.setSettings { it.copy(clipLufs = v) }; e.levelTo(v) }
            if (l != null) Level(l, s.gainDb)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(if (s.muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, if (s.muted) "Unmute" else "Mute", Modifier.padding(start = 8.dp)) { e.setSound(muted = !s.muted); e.end() }
            SlideRow("Volume", s.gainDb, -60f..24f, db(s.gainDb), done = e::end) { v -> e.setSound(gain = if (v in -1f..1f) 0f else v) }
        }
        SlideRow("Fade in", s.fadeInUs / 1e6f, 0f..most, shown(s.fadeInUs), done = e::end) { e.fade(fadeIn = us(it)) }
        SlideRow("Fade out", s.fadeOutUs / 1e6f, 0f..most, shown(s.fadeOutUs), done = e::end) { e.fade(fadeOut = us(it)) }
    }
}

@Composable
private fun SpeedPanel(e: Editor) {
    val a = e.audio ?: return
    val keep = Store.settings.collectAsState().value.speedKeepsLength
    Column {
        Scroller(Modifier.padding(bottom = 6.dp)) {
            listOf(50, 67, 75, 100, 110).forEach { v -> Chip(times(v), a.percent == v) { e.setSpeed(v / 100f); e.end() } }
        }
        SlideRow("Speed", a.percent.toFloat(), MIN_SPEED.toFloat()..MAX_SPEED.toFloat(), times(a.percent), done = e::end) { v -> e.setSpeed((if (v in 98f..102f) 100 else v.roundToInt()) / 100f) }
        SwitchRow("Preserve pitch", a.keepPitch) { v -> e.updateAudio { it.copy(keepPitch = v) }; e.end() }
        SwitchRow("Keep length", keep) { v -> Store.setSettings { it.copy(speedKeepsLength = v) } }
    }
}

/** 0.67× */
fun times(percent: Int) = "%.2f".format(java.util.Locale.ROOT, percent / 100f).trimEnd('0').let { if (it.endsWith('.')) it + "0" else it } + "×"

/** Downloaded models come first, the others carry a download icon. */
@Composable
private fun ModelChips(models: List<Model>, value: String, pick: (String) -> Unit) {
    val ready by Models.ready.collectAsState()
    Chips(models.sortedBy { it.id !in ready }.map { it.id to "${it.label}  ${megabytes(it.bytes)}" }, value, icon = { id -> Icons.Rounded.Download.takeIf { id !in ready } }, pick = pick)
}

/** Dragging scrolls the value, a tap offers common ones. */
@Composable
private fun LufsPicker(value: Float, done: () -> Unit = {}, change: (Float) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val view = LocalView.current
    val now by rememberUpdatedState(value)
    val set by rememberUpdatedState(change)
    val end by rememberUpdatedState(done)
    Box {
        Row(
            Modifier.clip(CircleShape).background(Tone.Raised).pointerInput(Unit) {
                var at = 0f
                detectDragGestures({ at = now }, { end() }, { end() }) { c, by ->
                    c.consume()
                    val was = at.roundToInt()
                    at = (at + (by.x - by.y) / 12.dp.toPx()).coerceIn(-30f, -6f)
                    if (at.roundToInt() != was) { if (Store.settings.value.haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); set(at.roundToInt().toFloat()) }
                }
            }.clickable { open = true }.padding(start = 16.dp, end = 10.dp).height(40.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            Text("${value.roundToInt()} LUFS", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Icon(Icons.Rounded.UnfoldMore, "Target loudness", Modifier.size(18.dp), tint = Tone.Dim)
        }
        PopupMenu(open, { open = false }, listOf(-8, -10, -12, -14, -16, -18, -20, -23).map { v -> MenuItem("$v LUFS") { set(v.toFloat()); end() } })
    }
}

@Composable
private fun VoicePanel(e: Editor) {
    val s = e.sound ?: return
    val jobs by Jobs.running.collectAsState()
    val set by Store.settings.collectAsState()
    val job = jobs["voice:${s.mediaId}"]
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Scroller {
            listOf(Part.ALL to "Original", Part.VOICE to "Voice only", Part.REST to if (e.clip == null) "Music only" else "Background only").forEach { (p, name) -> Chip(name, s.part == p) { if (s.part != p) e.play(p) } }
            job?.let { Progress(it.progress, 26.dp); IconBtn(Icons.Rounded.Close, "Cancel") { Jobs.cancel(it.key) } }
        }
        Scroller {
            Chip("Cut only", set.voiceCutOnly) { Store.setSettings { it.copy(voiceCutOnly = true) } }
            Chip("Whole file", !set.voiceCutOnly) { Store.setSettings { it.copy(voiceCutOnly = false) } }
            if (s.part != Part.ALL && job == null) Pill("Run again", icon = Icons.Rounded.Refresh, filled = false) { e.play(s.part, redo = true) }
        }
        ModelChips(Models.voice, set.voiceModel) { v -> Store.setSettings { it.copy(voiceModel = v) } }
    }
}

@Composable
private fun BeatsPanel(e: Editor) {
    val a = e.audio ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chips(listOf(MarkerMode.PEAKS to "Peaks", MarkerMode.BEATS to "Beats", MarkerMode.OFF to "Off"), a.markers) { v -> e.updateAudio { it.copy(markers = v) }; e.end() }
        if (a.markers == MarkerMode.PEAKS) SlideRow("Sensitivity", a.sensitivity, 0.02f..1f, pct(a.sensitivity), done = e::end) { v -> e.updateAudio { it.copy(sensitivity = v) } }
    }
}

@Composable
private fun SlidePanel(e: Editor) {
    e.clip?.let { c ->
        val length = Store.media.value[c.mediaId]?.durationUs ?: return
        SlideRow("Video start", c.inUs / 1e6f, 0f..(length - c.durationUs).coerceAtLeast(1) / 1e6f, clock(c.inUs), done = e::end) { v -> e.changeClip(c.id) { it.slide((v * 1e6).toLong() - it.inUs, length) } }
        return
    }
    val a = e.audio ?: return
    val length = Store.media.value[a.mediaId]?.let { a.fromFile(it.durationUs) } ?: return
    val room = (length - a.durationUs).coerceAtLeast(1)
    SlideRow("Song start", a.inUs / 1e6f, 0f..room / 1e6f, clock(a.toFile(a.inUs)), done = e::end) { v -> e.updateAudio { it.slide((v * 1e6).toLong() - it.inUs, length) } }
}

/** Loudness and peak as they come out after [gainDb]. */
@Composable
private fun Level(l: Loudness, gainDb: Float) {
    val peak = l.peakDb + gainDb
    Text("%.1f LUFS".format(l.lufs + gainDb), Modifier.padding(end = 10.dp), color = Tone.Dim, style = MaterialTheme.typography.labelSmall)
    Text("%.1f dB".format(peak), color = if (peak > 0) Tone.Cut else Tone.Dim, style = MaterialTheme.typography.labelSmall)
}

private fun clipName(p: Project, id: String): String? {
    val t = p.trackOf(id) ?: return null
    return (if (t == MAIN) "" else "Overlay ${p.overlays.indexOfFirst { it.id == t } + 1}, ") + "Clip ${p.clipsOf(t).indexOfFirst { it.id == id } + 1}"
}

@Composable
private fun BlendPanel(e: Editor) {
    val c = e.clipNow ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SlideRow("Opacity", c.opacity, 0f..1f, pct(c.opacity), done = e::end) { v -> e.updateClip { it.copy(opacity = v) } }
        // Behind the main video there is nothing to blend with
        if (e.track != MAIN) BlendChips(c.blend) { v -> e.updateClip { it.copy(blend = v) }; e.end() }
    }
}

/** One choice with the outline of a mask. */
@Composable
private fun ShapeButton(a: Mask, name: String, on: Boolean, number: Int? = null, click: () -> Unit) = Row(
    Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Color.White else Tone.Raised).selectable(on, role = Role.RadioButton, onClick = click).semantics { contentDescription = name }.padding(horizontal = 12.dp),
    Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
) {
    val tint = if (on) Color.Black else Color.White
    Canvas(Modifier.size(20.dp)) { drawPath(Path().apply { a.copy(width = 1f, height = 1f).outline().let { o -> for (i in o.indices step 2) (size.width * (.5f + o[i]) to size.height * (.5f + o[i + 1])).let { (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) } }; close() }, tint) }
    if (number != null) Text("$number", color = tint, style = MaterialTheme.typography.labelLarge)
}

/** The masks of the clip in their order on top, below them the chosen one. */
@Composable
private fun MaskPanel(e: Editor) {
    val c = e.clip ?: return
    val a = e.mask
    var menu by remember { mutableStateOf(false) }
    fun set(f: (Mask) -> Mask) = e.updateMask(f)
    if (a != null) Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Scroller(Modifier.weight(1f)) {
            c.masks.forEachIndexed { i, m -> ShapeButton(m, "Mask ${i + 1}", m.id == a.id, i + 1) { e.maskId = m.id } }
            IconBtn(Icons.Rounded.Add, "Add mask") { e.addMask(a.shape) }
        }
        if (c.masks.size > 1) Box {
            IconBtn(Icons.Rounded.SwapVert, "Order", size = 22.dp) { menu = true }
            PopupMenu(menu, { menu = false }, listOfNotNull(
                MenuItem("Move earlier", Icons.Rounded.ChevronLeft) { e.reorderMask(-1) }.takeIf { a.id != c.masks.first().id },
                MenuItem("Move later", Icons.Rounded.ChevronRight) { e.reorderMask(1) }.takeIf { a.id != c.masks.last().id },
            ))
        }
        IconBtn(Icons.Rounded.DeleteOutline, "Delete mask", size = 22.dp) { e.removeMask() }
    }
    Column(Modifier.heightIn(max = 210.dp).verticalScroll(rememberScrollState())) {
        Scroller(Modifier.padding(vertical = 6.dp)) {
            MaskShape.entries.forEach { s -> ShapeButton(Mask(shape = s), s.label, a?.shape == s) { if (a == null) e.addMask(s) else { set { it.copy(shape = s) }; e.end() } } }
        }
        if (a == null) return@Column
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            // A single mask has nothing to work with
            if (c.masks.size > 1 || a.mode != MaskMode.ADD) Segments(MaskMode.entries, a.mode, { it.label }, { v -> set { it.copy(mode = v) }; e.end() }, Modifier.weight(1f)) { v, tint -> Text(v.label, color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
            Chip("Invert", a.invert) { set { it.copy(invert = !it.invert) }; e.end() }
        }
        SlideRow("Size", a.size, MIN_MASK..2f, pct(a.size), done = e::end) { v -> set { it.scaled(v / it.size) } }
        SlideRow("Feather", a.feather, 0f..1f, pct(a.feather), done = e::end) { v -> set { it.copy(feather = v) } }
        SlideRow("Width", a.width, MIN_MASK..2f, pct(a.width), done = e::end) { v -> set { it.copy(width = v) } }
        SlideRow("Height", a.height, MIN_MASK..2f, pct(a.height), done = e::end) { v -> set { it.copy(height = v) } }
        SlideRow("Rotation", a.rotation, -180f..180f, "${a.rotation.roundToInt()}°", done = e::end) { v -> set { it.copy(rotation = if (v in -3f..3f) 0f else v) } }
        if (a.shape == MaskShape.RECTANGLE) SlideRow("Corners", a.corners, 0f..1f, pct(a.corners), done = e::end) { v -> set { it.copy(corners = v) } }
    }
}

@Composable
fun BlendChips(value: Blend, pick: (Blend) -> Unit) = Chips(Blend.entries.map { it to it.name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase) }, value, pick = pick)

@Composable
private fun LevelsPanel(e: Editor) {
    val media by Store.media.collectAsState()
    val target = Store.settings.collectAsState().value.targetLufs
    Column {
        Scroller(Modifier.padding(bottom = 6.dp)) { Pill("Auto level", icon = Icons.Rounded.AutoFixHigh) { e.autoLevel() }; LufsPicker(target) { v -> Store.setSettings { it.copy(targetLufs = v) } } }
        LazyColumn(Modifier.heightIn(max = 230.dp)) {
            items(e.project.allClips.filter { media[it.mediaId]?.isImage != true } + e.project.audio, { it.id }) { s ->
                Column(Modifier.padding(top = 8.dp)) {
                    val l = e.loudness[s.id]
                    Row(Modifier.padding(horizontal = 16.dp)) {
                        // The photo picker hides file names, so video clips go by their place
                        Text(clipName(e.project, s.id) ?: media[s.mediaId]?.name.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        if (l != null && l.lufs > -70) Level(l, s.gainDb)
                    }
                    SlideRow("Volume", s.gainDb, -60f..24f, db(s.gainDb), done = e::end) { v -> e.setSound(gain = if (v in -1f..1f) 0f else v, id = s.id) }
                }
            }
        }
    }
}

@Composable
private fun SnapPanel(e: Editor) {
    val s = e.project.snap
    val set by Store.settings.collectAsState()
    fun set(f: (SnapTo) -> SnapTo) = e.edit { it.copy(snap = f(it.snap)) }
    val captions = e.sel.ofCaptions
    val clips = e.sel is Sel.OfClip || e.sel is Sel.OfTrack
    val whole = e.sel == Sel.Captions || e.sel is Sel.OfTrack
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Scroller {
            Chip("Clip cuts", s.cuts, dot = Tone.Cut) { set { it.copy(cuts = !it.cuts) } }
            Chip("Video cuts", s.scenes, dot = Tone.Scene) { set { it.copy(scenes = !it.scenes) } }
            Chip("Music", s.beats, dot = Tone.Beat) { set { it.copy(beats = !it.beats) } }
        }
        SlideRow("Reach", set.snapWindowMs.toFloat(), 40f..1500f, "${set.snapWindowMs} ms") { v -> Store.setSettings { it.copy(snapWindowMs = v.roundToInt()) } }
        Scroller {
            if (!whole) Pill("Snap this", icon = Icons.Rounded.AutoFixHigh) { e.snap(false) }
            Pill(if (captions) "Snap all captions" else if (clips) "Snap all clips" else "Snap whole track", icon = Icons.Rounded.AutoFixHigh.takeIf { whole }, filled = whole) { e.snap(true) }
        }
    }
}

val Languages = listOf("" to "Auto", "it" to "Italiano", "en" to "English", "es" to "Español", "fr" to "Français", "de" to "Deutsch", "pt" to "Português", "nl" to "Nederlands", "pl" to "Polski", "ro" to "Română", "sv" to "Svenska", "el" to "Ελληνικά", "tr" to "Türkçe", "ru" to "Русский", "uk" to "Українська", "ar" to "العربية", "hi" to "हिन्दी", "zh" to "中文", "ja" to "日本語", "ko" to "한국어")

@Composable
private fun CaptionsPanel(e: Editor) {
    val set by Store.settings.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val job = jobs["captions:${e.project.id}"]
    val some = e.project.captions.items.isNotEmpty()
    var from by rememberSaveable { mutableStateOf(if (e.project.clips.isEmpty()) Listen.MUSIC else Listen.VIDEO) }
    var replace by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Scroller {
            if (job != null) {
                Progress(job.progress, 30.dp); Text(pct(job.progress), style = MaterialTheme.typography.labelMedium)
                IconBtn(Icons.Rounded.Close, "Cancel") { Jobs.cancel(job.key) }
            } else Pill("Generate", icon = Icons.Rounded.AutoAwesome, enabled = e.project.durationUs > 0) { if (some) replace = true else e.transcribe(from) }
            // Later it is among the tools of the captions
            if (!some) Pill("Add caption", icon = Icons.Rounded.Add, filled = false, enabled = roomForCaption(e)) { e.addCaption() }
        }
        Chips(Listen.entries.map { it to it.label }, from) { from = it }
        ModelChips(Models.speech, set.speechModel) { v -> Store.setSettings { it.copy(speechModel = v) } }
        if (Models.find(set.speechModel)?.kind == Kind.WHISPER) Chips(Languages, set.language) { v -> Store.setSettings { it.copy(language = v) } }
        SlideRow("Words per caption", set.wordsPerCaption.toFloat(), 1f..12f, "${set.wordsPerCaption}") { v -> Store.setSettings { it.copy(wordsPerCaption = v.roundToInt()) } }
        if (some) Scroller {
            Pill("Auto split", icon = Icons.Rounded.ContentCut, filled = false) { e.autoSplit(set.wordsPerCaption) }
        }
    }
    if (replace) Confirm("Replace captions?", "Replace", { replace = false }) { e.transcribe(from) }
}

/** Whether a new caption fits at the playhead. */
@Composable
fun roomForCaption(e: Editor): Boolean {
    val at = e.player.position.collectAsState()
    return remember(e) { derivedStateOf { e.project.captionRoom(e.project.toFrame(at.value)) != null } }.value
}

/** Every caption as an editable line, or as words to highlight. Enter splits at the cursor, like the button at the top. */
@Composable
fun LinesSheet(e: Editor) {
    // What comes after the sheet has slid away
    var next by remember { mutableStateOf<() -> Unit>({ e.open(null) }) }
    Sheet({ e.end(); next() }) { hide ->
    val items = e.project.captions.items
    val manager = LocalFocusManager.current
    // Opens at the selected caption or the playhead, with a little of what comes before
    val list = rememberLazyListState((items.indexOfLast { c -> e.caption?.let { it.id == c.id } ?: (c.startUs <= e.now) } - 2).coerceAtLeast(0))
    // Words in front of the cursor, for the caption it is in
    var cursor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var replacing by remember { mutableStateOf(false) }
    val c = e.caption
    val at = cursor?.takeIf { it.first == c?.id }?.second
    Column(Modifier.fillMaxHeight(.92f).imePadding()) {
    Row(Modifier.fillMaxWidth().height(46.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Edit Captions", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (!e.marking) Pill("Split", icon = SplitText, filled = false, enabled = c != null && if (at == null) c.words.size > 1 else at in 1 until c.words.size) { e.splitCaption(at) }
        IconBtn(Icons.Rounded.Check, "Done") { hide { manager.clearFocus() } }
    }
    LazyColumn(Modifier.weight(1f), list) {
        itemsIndexed(items, { _, it -> it.id }) { i, c ->
            val on = c.id == e.caption?.id
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Tone.Raised else Color.Transparent).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // Goes there; typing in a line does not
                Text(clock(c.startUs), Modifier.clip(CircleShape).clickable { e.player.seek(e.project.toFrame(c.startUs)) }.padding(horizontal = 10.dp, vertical = 10.dp), color = Tone.Dim, style = MaterialTheme.typography.labelMedium)
                if (e.marking) Marking(e, c, on, Modifier.weight(1f)) else {
                    Line(e, c, on, Modifier.weight(1f)) { cursor = c.id to it }
                    val small = Modifier.width(34.dp)
                    IconBtn(MergeUp, "Merge up", small, i > 0, Tone.Dim, 20.dp) { e.mergeCaption(c.id, false) }
                    IconBtn(MergeDown, "Merge down", small, i < items.lastIndex, Tone.Dim, 20.dp) { e.mergeCaption(c.id, true) }
                    IconBtn(Icons.Rounded.DeleteOutline, "Delete", small, tint = Tone.Dim, size = 20.dp) { e.end(); e.track { t -> t.copy(items = t.items.filter { it.id != c.id }) } }
                }
            }
        }
    }
    // Typing needs the room
    if (WindowInsets.ime.getBottom(LocalDensity.current) == 0) LinesBar(e, { manager.clearFocus() }, { replacing = true }) { then -> hide { manager.clearFocus(); next = then } }
    }
    // Not in the bar, which is gone while its fields are typed in
    if (replacing) ReplaceDialog(e.project.captions, { replacing = false }) { new -> e.end(); e.track { new } }
    }
}

/** What to do with the captions in the list. [leave] closes it and goes on elsewhere. */
@Composable
private fun LinesBar(e: Editor, blur: () -> Unit, replace: () -> Unit, leave: (() -> Unit) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Tone.Line))
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        val round = Modifier.background(Tone.Raised, CircleShape)
        IconBtn(Icons.Rounded.Style, "Style", round, size = 22.dp) { leave { e.open(Panel.STYLE) } }
        Segments(listOf(false, true), e.marking, { if (it) "Highlight" else "Edit" }, { blur(); e.end(); e.marking = it }, Modifier.weight(1f)) { v, tint -> Text(if (v) "Highlight" else "Edit", color = tint, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
        Box {
            IconBtn(if (e.marking) Icons.Rounded.MoreHoriz else Icons.Rounded.Tune, "More", round, size = 22.dp) { menu = true }
            PopupMenu(menu, { menu = false }, if (e.marking) listOf(
                MenuItem("Highlight style", Icons.Rounded.BorderColor) { leave(e::styleHighlight) },
                MenuItem("Remove all", Icons.Rounded.RestartAlt) { e.track { it.mark(false) } },
            ) else listOf(
                MenuItem("Censor profanity", Icons.Rounded.Explicit, on = e.project.captions.censor) { e.track { it.copy(censor = !it.censor) } },
                MenuItem("Find and replace", Icons.Rounded.FindReplace) { blur(); replace() },
            ))
        }
    }
}

@Composable
private fun ReplaceDialog(t: CaptionTrack, close: () -> Unit, done: (CaptionTrack) -> Unit) {
    var find by remember { mutableStateOf("") }
    var with by remember { mutableStateOf("") }
    var whole by remember { mutableStateOf(true) }
    val (new, count) = remember(t, find, with, whole) { t.replace(find, with, whole) }
    AlertDialog(
        onDismissRequest = close, containerColor = Tone.Panel, title = { Text("Find and replace", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(find, { find = it }, label = { Text("Find") }, singleLine = true)
                OutlinedTextField(with, { with = it }, label = { Text("Replace with") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Whole words", Modifier.weight(1f)); Toggle(whole) { whole = it } }
                Text(if (find.isBlank()) "" else "$count found", color = Tone.Dim, style = MaterialTheme.typography.labelMedium)
            }
        },
        confirmButton = { TextButton({ close(); done(new) }, enabled = count > 0) { Text("Replace all") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

/** The words of a caption, highlighted or not. */
@Composable
private fun Marking(e: Editor, c: Caption, on: Boolean, modifier: Modifier) = FlowRow(modifier.padding(vertical = 6.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
    c.words.forEach { w ->
        Text(
            w.text,
            Modifier.clip(CircleShape).background(if (w.marked) Tone.Scene.copy(alpha = .22f) else if (on) Tone.Line else Tone.Raised)
                .toggleable(w.marked, role = Role.Checkbox) { v -> e.select(Sel.OfCaption(c.id)); e.track { t -> t.mark(v) { it.id == w.id } } }.padding(horizontal = 14.dp, vertical = 9.dp),
            color = if (w.marked) Tone.Scene else Color.White, style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** Text of a caption. [moved] tells how many words are in front of the cursor. */
@Composable
private fun Line(e: Editor, c: Caption, on: Boolean, modifier: Modifier, moved: (Int) -> Unit) {
    var field by remember(c.id) { mutableStateOf(TextFieldValue(c.text)) }
    // Edits made elsewhere (undo, merge) win over what was typed
    LaunchedEffect(c.text) {
        // More may have been typed since, so compare with the text as it is now
        val now = e.project.captions.items.find { it.id == c.id }?.text ?: return@LaunchedEffect
        if (tokens(field.text).joinToString(" ") { it.first } != now) field = TextFieldValue(now, TextRange(now.length))
    }
    val focus = remember { FocusRequester() }
    // The keyboard only comes to a window that has the focus
    val ready = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(ready) { if (ready && e.fresh == c.id) { e.fresh = null; field = TextFieldValue(c.text, TextRange(0, c.text.length)); focus.requestFocus() } }
    // What is being edited shows as it is
    val censor = e.project.captions.censor && !on
    BasicTextField(
        field, { v ->
            moved(tokens(v.text.take(v.selection.min)).size)
            val cut = v.text.indexOf('\n')
            if (cut >= 0) {
                val n = v.text.take(cut).split(Regex("\\s+")).count { it.isNotEmpty() }
                e.end(); e.track { it.split(c.id, n) }
            } else {
                field = v
                if (v.text.isNotBlank()) e.liveTrack { t -> t.edit(c.id) { it.retext(v.text, v.selection.min) } }
            }
        },
        modifier.padding(start = 4.dp, top = 14.dp, bottom = 14.dp).focusRequester(focus).onFocusChanged { f ->
            if (f.isFocused) { if (e.caption?.id != c.id) e.select(Sel.OfCaption(c.id)) } else e.end()
        },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White), cursorBrush = SolidColor(Color.White),
        visualTransformation = remember(c.words, censor) { marked(c.words, censor) },
    )
}

/** Shows which words are highlighted, and masks swear words with [censor]. Every letter keeps its place. */
private fun marked(words: List<Word>, censor: Boolean) = VisualTransformation { t ->
    val runs = Regex("\\S+").findAll(t.text).toList()
    val shown = StringBuilder(t.text)
    if (censor) runs.map { it.value }.censored().forEachIndexed { i, w -> shown.setRange(runs[i].range.first, runs[i].range.last + 1, w) }
    TransformedText(buildAnnotatedString {
        append(shown.toString())
        runs.forEachIndexed { i, r -> if (words.getOrNull(i)?.marked == true) addStyle(SpanStyle(Tone.Scene, fontWeight = FontWeight.Bold), r.range.first, r.range.last + 1) }
    }, OffsetMapping.Identity)
}

/** The text of a layer, line breaks included. */
@Composable
private fun LayerTextPanel(e: Editor) {
    val t = e.text ?: return
    val focus = remember { FocusRequester() }
    var field by remember(t.id) { mutableStateOf(TextFieldValue(t.text, TextRange(0, t.text.length))) }
    // Undo wins over what was typed. By the time this runs more may have been typed, so it looks at the text as it is now
    LaunchedEffect(t.text) { e.text?.text?.let { now -> if (tokens(field.text) != tokens(now)) field = TextFieldValue(now, TextRange(now.length)) } }
    LaunchedEffect(t.id) { focus.requestFocus() }
    BasicTextField(
        field, { v -> field = v; if (v.text.isNotBlank()) e.updateText { it.retext(v.text, v.selection.min) } },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 90.dp, max = 180.dp).background(Tone.Raised, RoundedCornerShape(12.dp)).padding(14.dp).focusRequester(focus).onFocusChanged { if (!it.isFocused) e.end() },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White), cursorBrush = SolidColor(Color.White),
    )
}

@Composable
fun NameDialog(title: String, start: String, close: () -> Unit, done: (String) -> Unit) {
    var text by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = close, containerColor = Tone.Panel, title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = { OutlinedTextField(text, { text = it.take(60) }, singleLine = true) },
        confirmButton = { TextButton({ close(); done(text.trim()) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

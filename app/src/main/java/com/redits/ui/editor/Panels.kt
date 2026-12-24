package com.redits.ui.editor

import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.automirrored.rounded.FormatAlignRight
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redits.audio.Loudness
import com.redits.caption.Fonts
import com.redits.data.Store
import com.redits.ml.Kind
import com.redits.ml.Model
import com.redits.ml.Models
import com.redits.model.*
import com.redits.ui.*
import com.redits.work.Jobs
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private fun db(v: Float) = if (v <= -60f) "Off" else "%+.1f dB".format(v)
private fun pct(v: Float) = "${(v * 100).roundToInt()}%"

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
    Panel.TEXT -> LayerTextPanel(e)
    // A sheet of its own
    Panel.LINES -> Unit
}

@Composable
private fun CropPanel(e: Editor) {
    val c = e.clip ?: return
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
    val a = e.clip?.adjust ?: return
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
    val s = e.sound ?: return
    val most = (s.durationUs / 1e6f).coerceIn(.1f, 10f)
    fun shown(us: Long) = if (us == 0L) "Off" else "%.1f s".format(us / 1e6)
    fun us(v: Float) = if (v < .05f) 0L else (v * 1e6).toLong()
    val target = Store.settings.collectAsState().value.clipLufs
    val l = e.loudness[s.id]?.takeIf { it.lufs > -70 }
    LaunchedEffect(s.id, s.inUs, s.outUs, s.speed, s.voiceOnly, e.waves[if (s.voiceOnly) "${s.mediaId}/voice" else s.mediaId]) { if (l != null) delay(300); e.measure(s) }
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

/** Speed and pitch together. */
@Composable
private fun SpeedPanel(e: Editor) {
    val a = e.audio ?: return
    val keep = Store.settings.collectAsState().value.speedKeepsLength
    Column {
        Scroller(Modifier.padding(bottom = 6.dp)) {
            listOf(50, 67, 75, 100, 110).forEach { v -> Chip(times(v), a.percent == v) { e.setSpeed(v / 100f); e.end() } }
        }
        SlideRow("Speed", a.percent.toFloat(), MIN_SPEED.toFloat()..MAX_SPEED.toFloat(), times(a.percent), done = e::end) { v -> e.setSpeed((if (v in 98f..102f) 100 else v.roundToInt()) / 100f) }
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
            Chip("Original", !s.voiceOnly) { e.setSound(voice = false); e.end() }
            Chip("Voice only", s.voiceOnly) { if (!s.voiceOnly) e.voiceOnly() }
            job?.let { Progress(it.progress, 26.dp); IconBtn(Icons.Rounded.Close, "Cancel") { Jobs.cancel(it.key) } }
        }
        Scroller {
            Chip("Cut only", set.voiceCutOnly) { Store.setSettings { it.copy(voiceCutOnly = true) } }
            Chip("Whole file", !set.voiceCutOnly) { Store.setSettings { it.copy(voiceCutOnly = false) } }
            if (s.voiceOnly && job == null) Pill("Run again", icon = Icons.Rounded.Refresh, filled = false) { e.voiceOnly(redo = true) }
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
    val c = e.clip ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SlideRow("Opacity", c.opacity, 0f..1f, pct(c.opacity), done = e::end) { v -> e.updateClip { it.copy(opacity = v) } }
        // Behind the main video there is nothing to blend with
        if (e.track != MAIN) BlendChips(c.blend) { v -> e.updateClip { it.copy(blend = v) }; e.end() }
    }
}

@Composable
private fun BlendChips(value: Blend, pick: (Blend) -> Unit) = Chips(Blend.entries.map { it to it.name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase) }, value, pick = pick)

@Composable
private fun LevelsPanel(e: Editor) {
    val media by Store.media.collectAsState()
    val target = Store.settings.collectAsState().value.targetLufs
    Column {
        Scroller(Modifier.padding(bottom = 6.dp)) { Pill("Auto level", icon = Icons.Rounded.AutoFixHigh) { e.autoLevel() }; LufsPicker(target) { v -> Store.setSettings { it.copy(targetLufs = v) } } }
        LazyColumn(Modifier.heightIn(max = 230.dp)) {
            items(e.project.allClips + e.project.audio, { it.id }) { s ->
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

/** Every caption as an editable line. Enter splits at the cursor, like the button at the top. */
@Composable
fun LinesSheet(e: Editor) = Sheet({ e.end(); e.open(null) }) { hide ->
    val items = e.project.captions.items
    val manager = LocalFocusManager.current
    // Opens at the selected caption or the playhead, with a little of what comes before
    val list = rememberLazyListState((items.indexOfLast { c -> e.caption?.let { it.id == c.id } ?: (c.startUs <= e.now) } - 2).coerceAtLeast(0))
    // Words in front of the cursor, for the caption it is in
    var cursor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val c = e.caption
    val at = cursor?.takeIf { it.first == c?.id }?.second
    Column(Modifier.fillMaxHeight(.92f).imePadding()) {
    Row(Modifier.fillMaxWidth().height(46.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Edit Captions", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Pill("Split", icon = SplitText, filled = false, enabled = c != null && if (at == null) c.words.size > 1 else at in 1 until c.words.size) { e.splitCaption(at) }
        IconBtn(Icons.Rounded.Check, "Done") { hide { manager.clearFocus() } }
    }
    LazyColumn(Modifier.weight(1f), list) {
        itemsIndexed(items, { _, it -> it.id }) { i, c ->
            val on = c.id == e.caption?.id
            Row(Modifier.fillMaxWidth().background(if (on) Tone.Raised else Color.Transparent).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // Goes there; typing in a line does not
                Text(clock(c.startUs), Modifier.clip(CircleShape).background(Tone.Line).clickable { e.player.seek(e.project.toFrame(c.startUs)) }.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall)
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
                BasicTextField(
                    field, { v ->
                        cursor = c.id to tokens(v.text.take(v.selection.min)).size
                        val cut = v.text.indexOf('\n')
                        if (cut >= 0) {
                            val n = v.text.take(cut).split(Regex("\\s+")).count { it.isNotEmpty() }
                            e.end(); e.track { it.split(c.id, n) }
                        } else {
                            field = v
                            if (v.text.isNotBlank()) e.liveTrack { t -> t.edit(c.id) { it.retext(v.text, v.selection.min) } }
                        }
                    },
                    Modifier.weight(1f).padding(start = 10.dp, top = 14.dp, bottom = 14.dp).focusRequester(focus).onFocusChanged { f ->
                        if (f.isFocused) { if (e.caption?.id != c.id) e.select(Sel.OfCaption(c.id)) } else e.end()
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White), cursorBrush = SolidColor(Color.White),
                )
                val small = Modifier.width(34.dp)
                IconBtn(MergeUp, "Merge up", small, i > 0, Tone.Dim, 20.dp) { e.mergeCaption(c.id, false) }
                IconBtn(MergeDown, "Merge down", small, i < items.lastIndex, Tone.Dim, 20.dp) { e.mergeCaption(c.id, true) }
                IconBtn(Icons.Rounded.DeleteOutline, "Delete", small, tint = Tone.Dim, size = 20.dp) { e.end(); e.track { t -> t.copy(items = t.items.filter { it.id != c.id }) } }
            }
        }
    }
    }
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

private enum class Tab(val label: String, val word: Boolean = true) {
    TEMPLATES("Templates"), FONT("Font"), TEXT("Text"), AREA("Area", false), COLOR("Color"), OUTLINE("Outline"), SHADOW("Shadow"), BACKGROUND("Background"),
    BLEND("Blend", false), REVEAL("Reveal", false), ANIMATE("Animate", false), PLACE("Position")
}

/** Which words of the selected text the style is for. Words with a look of their own carry a dot. */
@Composable
private fun WordPicker(e: Editor) {
    val all = e.caption?.words ?: e.text?.words ?: return
    val chosen = e.words.map { it.id }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Scroller(Modifier.weight(1f)) {
            Chip("All", chosen.isEmpty()) { e.choose(null) }
            all.forEach { w -> Chip(w.text, w.id in chosen, dot = Tone.Scene.takeIf { w.style != null }) { e.choose(w.id) } }
        }
        if (all.any { it.style != null && (chosen.isEmpty() || it.id in chosen) }) IconBtn(Icons.Rounded.FormatClear, "Reset words", Modifier.padding(end = 8.dp), size = 22.dp) { e.plain() }
    }
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(start = 16.dp, top = 6.dp), color = Tone.Dim, style = MaterialTheme.typography.labelMedium)

private val motions = listOf(
    Motion.NONE to "None", Motion.FADE to "Fade", Motion.UP to "Up", Motion.DOWN to "Down", Motion.LEFT to "Left", Motion.RIGHT to "Right", Motion.GROW to "Grow", Motion.SHRINK to "Shrink", Motion.SPIN to "Spin",
)

@Composable
private fun StylePanel(e: Editor) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val s = e.style
    val set = e::restyle
    val some = e.words.isNotEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WordPicker(e)
        // Some things only make sense for a text as a whole
        val tabs = Tab.entries.filter { !some || it.word }
        if (Tab.entries[tab] !in tabs) tab = tabs[1].ordinal
        key(some) { Chips(tabs.map { it.ordinal to it.label }, tab) { tab = it } }
        Column(Modifier.heightIn(min = 130.dp, max = 230.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            when (Tab.entries[tab]) {
                Tab.TEMPLATES -> Templates(e, s)
                Tab.FONT -> FontPicker(s) { f -> set { it.copy(font = f) }; e.end() }
                Tab.TEXT -> {
                    Marks(listOf(Triple(Icons.Rounded.FormatBold, "Bold", s.bold), Triple(Icons.Rounded.FormatItalic, "Italic", s.italic), Triple(Icons.Rounded.FormatUnderlined, "Underline", s.underline), Triple(Icons.Rounded.StrikethroughS, "Strikethrough", s.strike))) { i ->
                        set { when (i) { 0 -> it.copy(bold = !s.bold); 1 -> it.copy(italic = !s.italic); 2 -> it.copy(underline = !s.underline); else -> it.copy(strike = !s.strike) } }; e.end()
                    }
                    Segments(Letters.entries, s.capitals, { listOf("Capitals as typed", "All capitals", "No capitals", "Capital at the start")[it.ordinal] }, { v -> set { it.copy(letters = v, uppercase = false) }; e.end() }) { v, tint ->
                        if (v == Letters.AS_TYPED) Icon(Icons.Rounded.Block, null, Modifier.size(20.dp), tint) else Text(listOf("", "AA", "aa", "Aa")[v.ordinal], color = tint, fontWeight = FontWeight.Bold)
                    }
                    SwitchRow("Hide punctuation", s.hidePunctuation, mark = "?!") { v -> set { it.copy(hidePunctuation = v) }; e.end() }
                    // A dynamic text finds its own size; single words can still stand out
                    if (s.fit != TextFit.DYNAMIC || some) SlideRow("Size", s.size, 16f..if (e.text == null) 300f else 600f, "${s.size.roundToInt()}", done = e::end) { v -> set { it.copy(size = v) } }
                    SlideRow("Weight", s.weight.toFloat(), 100f..900f, "${s.weight}", done = e::end) { v -> set { it.copy(weight = (v / 100).roundToInt() * 100) } }
                    if (!some) SlideRow("Word gap", s.wordSpacing, -20f..80f, "${s.wordSpacing.roundToInt()}", done = e::end) { v -> set { it.copy(wordSpacing = v) } }
                    SlideRow("Letter gap", s.letterSpacing, -10f..40f, "${s.letterSpacing.roundToInt()}", done = e::end) { v -> set { it.copy(letterSpacing = v) } }
                    if (!some) SlideRow("Line height", s.lineHeight, .6f..2f, "%.2f".format(s.lineHeight), done = e::end) { v -> set { it.copy(lineHeight = v) } }
                }
                Tab.AREA -> {
                    Chips(listOf(TextFit.NONE to "Free", TextFit.JUSTIFY to "Justify", TextFit.DYNAMIC to "Fit"), s.fit) { v -> set { it.copy(fit = v) }; e.end() }
                    Segments(Align.entries.filter { it != Align.FULL || s.fit == TextFit.JUSTIFY }, s.align, { "Align " + it.name.lowercase() }, { v -> set { it.copy(align = v) }; e.end() }) { v, tint ->
                        Icon(when (v) { Align.LEFT -> Icons.AutoMirrored.Rounded.FormatAlignLeft; Align.CENTER -> Icons.Rounded.FormatAlignCenter; Align.RIGHT -> Icons.AutoMirrored.Rounded.FormatAlignRight; Align.FULL -> Icons.Rounded.FormatAlignJustify }, null, Modifier.size(22.dp), tint)
                    }
                    SlideRow("Word gap", s.wordSpacing, -20f..80f, "${s.wordSpacing.roundToInt()}", done = e::end) { v -> set { it.copy(wordSpacing = v) } }
                    SlideRow("Line height", s.lineHeight, .6f..2f, "%.2f".format(s.lineHeight), done = e::end) { v -> set { it.copy(lineHeight = v) } }
                    SlideRow("Width", s.width, MIN_AREA..if (e.text == null) 1f else 2f, pct(s.width), done = e::end) { v -> e.area(s.x, s.y, v, s.height) }
                    if (s.fit != TextFit.NONE) SlideRow("Height", s.height, MIN_AREA..if (e.text == null) 1f else 2f, pct(s.height), done = e::end) { v -> e.area(s.x, s.y, s.width, v) }
                    else if (e.text == null) SlideRow("Max lines", s.maxLines.toFloat(), 1f..6f, "${s.maxLines}", done = e::end) { v -> set { it.copy(maxLines = v.roundToInt()) } }
                    if (e.text == null && e.project.captions.syncAll) SwitchRow("Sync area", e.project.captions.syncArea, change = e::setSyncArea)
                }
                Tab.COLOR -> {
                    val g = s.gradient
                    fun gradient(f: (Gradient) -> Gradient) = set { it.copy(gradient = f(it.gradient)) }
                    ColorRow(s.color, e::end) { c -> set { it.copy(color = c) } }
                    SwitchRow("Gradient", g.on) { v -> gradient { it.copy(on = v) }; e.end() }
                    if (g.on) {
                        ColorRow(g.color, e::end) { c -> gradient { it.copy(color = c) } }
                        SlideRow("Angle", g.angle, 0f..360f, "${g.angle.roundToInt()}°", done = e::end) { v -> gradient { it.copy(angle = v) } }
                    }
                }
                Tab.OUTLINE -> {
                    SwitchRow("Outline", s.outline.on) { v -> set { it.copy(outline = it.outline.copy(on = v)) }; e.end() }
                    if (s.outline.on) {
                        ColorRow(s.outline.color, e::end) { c -> set { it.copy(outline = it.outline.copy(color = c)) } }
                        SlideRow("Thickness", s.outline.width, 0f..40f, "${s.outline.width.roundToInt()}", done = e::end) { v -> set { it.copy(outline = it.outline.copy(width = v)) } }
                    }
                }
                Tab.SHADOW -> {
                    val w = s.shadow
                    fun shadow(f: (Shadow) -> Shadow) = set { it.copy(shadow = f(it.shadow)) }
                    SwitchRow("Shadow", w.on) { v -> shadow { it.copy(on = v) }; e.end() }
                    if (w.on) {
                        ColorRow(w.color, e::end) { c -> shadow { it.copy(color = c) } }
                        SlideRow("Opacity", w.opacity, 0f..1f, pct(w.opacity), done = e::end) { v -> shadow { it.copy(opacity = v) } }
                        SlideRow("Blur", w.blur, 0f..80f, "${w.blur.roundToInt()}", done = e::end) { v -> shadow { it.copy(blur = v) } }
                        SlideRow("Spread", w.spread, 0f..40f, "${w.spread.roundToInt()}", done = e::end) { v -> shadow { it.copy(spread = v) } }
                        SlideRow("Horizontal", w.dx, -60f..60f, "${w.dx.roundToInt()}", done = e::end) { v -> shadow { it.copy(dx = v) } }
                        SlideRow("Vertical", w.dy, -60f..60f, "${w.dy.roundToInt()}", done = e::end) { v -> shadow { it.copy(dy = v) } }
                    }
                }
                Tab.BACKGROUND -> {
                    val b = s.backdrop
                    fun backdrop(f: (Backdrop) -> Backdrop) = set { it.copy(backdrop = f(it.backdrop)) }
                    SwitchRow("Background", b.on) { v -> backdrop { it.copy(on = v) }; e.end() }
                    if (b.on) {
                        if (!some) Chips(listOf(false to "Box", true to "Lines"), b.lines) { v -> backdrop { it.copy(lines = v) }; e.end() }
                        ColorRow(b.color, e::end) { c -> backdrop { it.copy(color = c) } }
                        SlideRow("Opacity", b.opacity, 0f..1f, pct(b.opacity), done = e::end) { v -> backdrop { it.copy(opacity = v) } }
                        SlideRow("Padding", b.pad, 0f..80f, "${b.pad.roundToInt()}", done = e::end) { v -> backdrop { it.copy(pad = v) } }
                        SlideRow("Corners", b.radius, 0f..80f, "${b.radius.roundToInt()}", done = e::end) { v -> backdrop { it.copy(radius = v) } }
                    }
                }
                Tab.BLEND -> {
                    SlideRow("Opacity", s.opacity, 0f..1f, pct(s.opacity), done = e::end) { v -> set { it.copy(opacity = v) } }
                    BlendChips(s.blend) { v -> set { it.copy(blend = v) }; e.end() }
                }
                Tab.ANIMATE -> {
                    Label("In"); Chips(motions, s.enter) { v -> set { it.copy(enter = v) }; e.end() }
                    if (s.enter != Motion.NONE) SlideRow("Time", s.enterMs.toFloat(), 50f..2000f, "${s.enterMs} ms", done = e::end) { v -> set { it.copy(enterMs = v.roundToInt()) } }
                    Label("Out"); Chips(motions, s.leave) { v -> set { it.copy(leave = v) }; e.end() }
                    if (s.leave != Motion.NONE) SlideRow("Time", s.leaveMs.toFloat(), 50f..2000f, "${s.leaveMs} ms", done = e::end) { v -> set { it.copy(leaveMs = v.roundToInt()) } }
                    Label("Loop"); Chips(listOf(Idle.NONE to "None", Idle.PULSE to "Pulse", Idle.FLOAT to "Float", Idle.SWING to "Swing", Idle.SPIN to "Spin"), s.idle) { v -> set { it.copy(idle = v) }; e.end() }
                }
                Tab.REVEAL -> {
                    Chips(listOf(Reveal.ALL to "All", Reveal.WORD to "One word", Reveal.FADE to "Fade in", Reveal.CUT to "Hard cut", Reveal.ACCUMULATE to "Accumulate"), s.reveal) { v -> set { it.copy(reveal = v) }; e.end() }
                    if (s.reveal == Reveal.FADE) SlideRow("Fade", s.fadeMs.toFloat(), 20f..1000f, "${s.fadeMs} ms", done = e::end) { v -> set { it.copy(fadeMs = v.roundToInt()) } }
                    e.text?.let { t -> if (s.reveal != Reveal.ALL) SlideRow("Per word", t.wordMs.toFloat(), 30f..1500f, "${t.wordMs} ms", done = e::end) { v -> e.updateText { it.copy(wordMs = v.roundToInt()) } } }
                }
                Tab.PLACE -> {
                    SlideRow("X", s.x, 0f..1f, pct(s.x), done = e::end) { v -> e.place(v, s.y, s.rotation) }
                    SlideRow("Y", s.y, 0f..1f, pct(s.y), done = e::end) { v -> e.place(s.x, v, s.rotation) }
                    SlideRow("Rotation", s.rotation, -180f..180f, "${s.rotation.roundToInt()}°", done = e::end) { v -> e.place(s.x, s.y, if (v in -2f..2f) 0f else v) }
                    Scroller { Chip("Center", false) { e.place(.5f, .5f, 0f); e.end() }; Chip("Bottom", false) { e.place(.5f, .8f, 0f); e.end() }; Chip("Top", false) { e.place(.5f, .18f, 0f); e.end() } }
                }
            }
        }
    }
}

@Composable
private fun Templates(e: Editor, s: CaptionStyle) {
    val all by Store.templates.collectAsState()
    var naming by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<Template?>(null) }
    Scroller {
        Box(Modifier.size(104.dp, 76.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, Tone.Line, RoundedCornerShape(12.dp)).clickable { naming = true }, Alignment.Center) { Text("Save", style = MaterialTheme.typography.labelLarge) }
        all.forEach { t ->
            val on = t.style.copy(x = s.x, y = s.y, rotation = s.rotation) == s
            Box(
                Modifier.size(104.dp, 76.dp).clip(RoundedCornerShape(12.dp)).background(Tone.Raised).border(2.dp, if (on) Color.White else Color.Transparent, RoundedCornerShape(12.dp))
                    .combinedClickable(onLongClickLabel = "Delete", onLongClick = { remove = t }) { e.apply(t) }.padding(6.dp),
                Alignment.Center,
            ) {
                Text(when (t.style.capitals) { Letters.UPPER -> t.name.uppercase(); Letters.LOWER -> t.name.lowercase(); else -> t.name }, fontFamily = remember(t.style.font, t.style.weight) { FontFamily(Fonts.typeface(t.style.font, t.style.weight)) }, color = Color(t.style.color), fontSize = 19.sp, textAlign = TextAlign.Center, maxLines = 2)
            }
        }
    }
    if (naming) NameDialog("Template", "", { naming = false }) { n -> Store.setTemplates { it + Template(name = n, style = s) } }
    remove?.let { t -> Confirm("Delete ${t.name}?", "Delete", { remove = null }) { Store.setTemplates { l -> l.filter { it.id != t.id } } } }
}

@Composable
private fun FontPicker(s: CaptionStyle, pick: (String) -> Unit) {
    var fonts by remember { mutableStateOf(Fonts.all()) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { val f = runCatching { Fonts.import(u) }.getOrNull(); if (f == null) Jobs.fail("Unsupported font") else { fonts = Fonts.all(); pick(f.id) } }
    }
    fonts.chunked((fonts.size + 1) / 2).forEachIndexed { i, row ->
        Scroller(Modifier.padding(vertical = 2.dp)) {
            if (i == 0) Chip("Import", false) { open.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream")) }
            if (i == 0 && !Fonts.has(s.font)) Chip("${s.font.substringBeforeLast('.')} is missing", true, dot = Tone.Cut) {}
            row.forEach { f ->
                val on = f.id == s.font
                Box(Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) Color.White else Tone.Raised).clickable { pick(f.id) }.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(f.label, fontFamily = remember(f.id) { FontFamily(Fonts.typeface(f.id, 700)) }, color = if (on) Color.Black else Color.White, fontSize = 18.sp, maxLines = 1)
                }
            }
        }
    }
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

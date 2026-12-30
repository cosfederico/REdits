package com.redits.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.redits.data.Store
import com.redits.data.VideoFormat
import com.redits.engine.ExportSpec
import com.redits.engine.Exporter
import com.redits.model.Project
import com.redits.model.allClips
import com.redits.work.Jobs
import com.redits.work.Lane
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

val FrameRates = listOf(24000 / 1001.0, 24.0, 25.0, 30000 / 1001.0, 30.0, 50.0, 60000 / 1001.0, 60.0)
fun fpsName(v: Double) = if (abs(v - v.roundToInt()) < .001) "${v.roundToInt()} fps" else "%.2f fps".format(v)

private val Canvases = listOf(Triple("9:16", 1080, 1920), Triple("16:9", 1920, 1080), Triple("1:1", 1080, 1080), Triple("4:5", 1080, 1350), Triple("3:4", 1080, 1440), Triple("4:3", 1440, 1080), Triple("21:9", 2520, 1080))

/** What the content is given runs an action, once, and lets the sheet slide away. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(close: () -> Unit, content: @Composable (hide: (() -> Unit) -> Unit) -> Unit) {
    val state = rememberModalBottomSheetState(true)
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    ModalBottomSheet(close, sheetState = state, containerColor = Tone.Panel, scrimColor = Color.Black.copy(alpha = .7f)) {
        Box(Modifier.smooth()) { content { act -> if (!leaving) { leaving = true; act(); scope.launch { try { state.hide() } finally { close() } } } } }
    }
}

@Composable
fun SizePicker(w: Int, h: Int, pick: (Int, Int) -> Unit) {
    Scroller(gap = 10.dp) {
        Canvases.forEach { (n, cw, ch) ->
            val on = w * ch == h * cw
            Column(Modifier.clickable { pick(cw, ch) }.padding(2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.height(64.dp).width(64.dp), Alignment.Center) {
                    val k = 56f / max(cw, ch)
                    Box(Modifier.width((cw * k).dp).height((ch * k).dp).border(2.dp, if (on) Color.White else Tone.Line, RoundedCornerShape(6.dp)))
                }
                Text(n, color = if (on) Color.White else Tone.Dim, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        NumberField("Width", w, Modifier.weight(1f)) { pick(it, h) }
        NumberField("Height", h, Modifier.weight(1f)) { pick(w, it) }
    }
}

@Composable
private fun NumberField(label: String, value: Int, modifier: Modifier, change: (Int) -> Unit) {
    var text by remember { mutableStateOf("$value") }
    if (text.toIntOrNull() != value && (text.toIntOrNull() ?: 0) in 64..4096) text = "$value"
    val ok = (text.toIntOrNull() ?: 0) in 64..4096
    OutlinedTextField(
        text, { t -> text = t.filter(Char::isDigit).take(4); text.toIntOrNull()?.takeIf { it in 64..4096 }?.let(change) }, modifier,
        label = { Text(label) }, singleLine = true, isError = !ok, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
fun ProjectSheet(start: Project, action: String, close: () -> Unit, done: (Project) -> Unit) = Sheet(close) { hide ->
    var name by rememberSaveable { mutableStateOf(start.name) }
    var w by rememberSaveable { mutableIntStateOf(start.width) }
    var h by rememberSaveable { mutableIntStateOf(start.height) }
    var fps by rememberSaveable { mutableStateOf(start.fps) }
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp), Arrangement.spacedBy(16.dp)) {
        OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Name") }, singleLine = true)
        SizePicker(w, h) { a, b -> w = a; h = b }
        Chips(FrameRates.map { it to fpsName(it) }, FrameRates.minBy { abs(it - fps) }) { fps = it }
        // Encoders need even sizes
        Pill(action, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { hide { done(start.copy(name = name.trim().ifEmpty { start.name }, width = w / 2 * 2, height = h / 2 * 2, fps = fps)) } }
    }
}

/** Finished files by project, for this run of the app. */
private val exported = MutableStateFlow<Map<String, Uri>>(emptyMap())

/** Several projects are exported with the same settings, one after the other. */
@Composable
fun ExportSheet(projects: List<Project>, close: () -> Unit) = Sheet(close) {
    val p = projects[0]
    val context = LocalContext.current
    val set by Store.settings.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val files by exported.collectAsState()
    var format by remember { mutableStateOf(set.format) }
    var side by remember { mutableIntStateOf(set.exportSide) }
    val sizes = projects.map { Exporter.size(it, side) }
    val (w, h) = sizes.maxBy { (w, h) -> w * h }
    var mbps by remember(format, side) { mutableFloatStateOf(if (set.exportMbps > 0) set.exportMbps else Exporter.defaultMbps(format, w, h, projects.maxOf { it.fps })) }
    var kbps by remember { mutableIntStateOf(set.audioKbps) }
    val formats = remember(sizes) { VideoFormat.entries.filter { f -> sizes.distinct().all { (w, h) -> Exporter.encoder(ExportSpec(f, w, h, 5f, 128)) != null } } }
    val running = projects.mapNotNull { jobs["export:${it.id}"] }
    val finished = projects.count { it.id in files && "export:${it.id}" !in jobs }
    val done = if (running.isEmpty()) 0f else (finished + running.sumOf { it.progress.toDouble() }.toFloat()) / (finished + running.size)
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp), Arrangement.spacedBy(14.dp)) {
        Text(if (projects.size == 1) "Export" else "Export ${projects.size} projects", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
        if (running.isNotEmpty()) {
            Text("${(done * 100).toInt()}%", Modifier.align(Alignment.CenterHorizontally).padding(top = 20.dp), style = MaterialTheme.typography.headlineMedium)
            LinearProgressIndicator({ done }, Modifier.fillMaxWidth().padding(16.dp), color = Color.White, trackColor = Tone.Line, drawStopIndicator = {})
            Pill("Cancel", Modifier.fillMaxWidth().padding(horizontal = 16.dp), Icons.Rounded.Close, filled = false) { running.forEach { Jobs.cancel(it.key) } }
        } else {
            Chips(VideoFormat.entries.filter { it in formats || it == format }.map { it to it.label }, format) { format = it }
            Chips(listOf(0 to "Project", 480 to "480p", 720 to "720p", 1080 to "1080p", 1440 to "1440p", 2160 to "4K"), side) { side = it }
            SlideRow("Bitrate", mbps, 1f..100f, "%.0f Mbps".format(mbps)) { mbps = it.roundToInt().toFloat() }
            Chips(listOf(128, 192, 256, 320).map { it to "$it kbps" }, kbps) { kbps = it }
            Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                val length = projects.sumOf { it.durationUs }
                (if (projects.size == 1) listOf("$w×$h", fpsName(p.fps)) else emptyList<String>()).plus(listOf(clock(length), "~" + megabytes(((mbps * 1e6 + kbps * 1e3) / 8 * length / 1e6).toLong()))).forEach { Text(it, color = Tone.Dim, style = MaterialTheme.typography.labelMedium) }
            }
            val media by Store.media.collectAsState()
            if (projects.flatMap { it.audio }.any { !it.muted && media[it.mediaId]?.deleted == true }) Text("Songs that are not downloaded will be silent", Modifier.padding(horizontal = 16.dp), color = Tone.Scene, style = MaterialTheme.typography.bodyMedium)
            if (projects.flatMap { it.allClips }.any { media[it.mediaId]?.lost == true }) Text("Missing media will show as a banner in the video", Modifier.padding(horizontal = 16.dp), color = Tone.Scene, style = MaterialTheme.typography.bodyMedium)
            val busy = projects.flatMap { it.mediaIds() }.any { "voice:$it" in jobs }
            Pill(if (busy) "Isolating voice" else "Export", Modifier.fillMaxWidth().padding(horizontal = 16.dp), enabled = format in formats && !busy) {
                exported.update { it - projects.map { p -> p.id }.toSet() }
                val app = context.applicationContext
                projects.zip(sizes).forEach { (p, size) ->
                    val spec = ExportSpec(format, size.first, size.second, mbps, kbps)
                    Jobs.start("export:${p.id}", p.name, Lane.EXPORT, "Export") { progress -> Exporter.run(app, p, spec, progress).let { u -> exported.update { it + (p.id to u) } } }
                }
            }
            if (projects.size > 1 && finished > 0) Text("$finished of ${projects.size} exported", Modifier.padding(horizontal = 16.dp), color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
            if (projects.size == 1) files[p.id]?.let { u ->
                Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
                    Pill("Open", Modifier.weight(1f), Icons.Rounded.PlayArrow, false) { view(context, u, Intent.ACTION_VIEW) }
                    Pill("Share", Modifier.weight(1f), Icons.Rounded.Share, false) { view(context, u, Intent.ACTION_SEND) }
                }
            }
        }
    }
}

private fun view(context: Context, u: Uri, action: String) = runCatching {
    val i = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (action == Intent.ACTION_VIEW) context.startActivity(i.setDataAndType(u, "video/*"))
    else context.startActivity(Intent.createChooser(i.setType("video/*").putExtra(Intent.EXTRA_STREAM, u), null))
}.onFailure { Jobs.fail("No app to open the video") }

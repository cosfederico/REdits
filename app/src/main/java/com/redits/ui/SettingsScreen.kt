package com.redits.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.redits.BuildConfig
import com.redits.data.MusicSource
import com.redits.data.Settings
import com.redits.data.Store
import com.redits.data.VideoFormat
import com.redits.data.rescanCuts
import com.redits.ml.Model
import com.redits.ml.Models
import com.redits.music.Music
import com.redits.ui.editor.Languages
import com.redits.work.Jobs
import com.redits.work.Lane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(modifier: Modifier) {
    val s by Store.settings.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val templates by Store.templates.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun set(f: (Settings) -> Settings) = Store.setSettings(f)
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            ActivityButton()
        }

        Heading("New projects")
        val sizes = listOf(1080 to 1920, 1920 to 1080, 1080 to 1080, 1080 to 1350, 2160 to 3840, 3840 to 2160)
        Choice("Resolution", sizes.map { it to "${it.first}×${it.second}" }, s.width to s.height) { v -> set { it.copy(width = v.first, height = v.second) } }
        Choice("Frame rate", FrameRates.map { it to fpsName(it) }, FrameRates.minBy { abs(it - s.fps) }) { v -> set { it.copy(fps = v) } }
        SwitchRow("Fill frame", s.fillFrame) { v -> set { it.copy(fillFrame = v) } }

        Heading("Editing")
        SwitchRow("Captions follow clips", s.captionsFollow) { v -> set { it.copy(captionsFollow = v) } }
        SwitchRow("Loop playback", s.loop) { v -> set { it.copy(loop = v) } }
        SwitchRow("Haptics", s.haptics) { v -> set { it.copy(haptics = v) } }
        fun rescan() = scope.launch(Dispatchers.IO) { Store.media.value.values.filter { it.isVideo }.forEach { rescanCuts(it.id) } }
        SwitchRow("Detect cuts", s.detectCuts) { v -> set { it.copy(detectCuts = v) }; rescan() }
        if (s.detectCuts) SlideRow("Sensitivity", s.sceneSensitivity, 0f..1f, "${(s.sceneSensitivity * 100).roundToInt()}%", done = { rescan() }) { v -> set { it.copy(sceneSensitivity = v) } }
        SlideRow("Music peaks", s.beatSensitivity, 0f..1f, "${(s.beatSensitivity * 100).roundToInt()}%") { v -> set { it.copy(beatSensitivity = v) } }
        SlideRow("Loudness", s.targetLufs, -30f..-6f, "${s.targetLufs.roundToInt()} LUFS") { v -> set { it.copy(targetLufs = v.roundToInt().toFloat()) } }

        Heading("Captions")
        Choice("Model", Models.speech.map { it.id to it.label }, s.speechModel) { v -> set { it.copy(speechModel = v) } }
        Choice("Language", Languages, s.language) { v -> set { it.copy(language = v) } }
        Choice("Template", listOf(null to "None") + templates.map { it.id to it.name }, s.template) { v -> set { it.copy(template = v) } }
        SlideRow("Words", s.wordsPerCaption.toFloat(), 1f..12f, "${s.wordsPerCaption}") { v -> set { it.copy(wordsPerCaption = v.roundToInt()) } }

        Heading("Music")
        Choice("Source", MusicSource.entries.map { it to it.label }, s.musicSource) { v -> set { it.copy(musicSource = v) } }
        val here = LocalConfiguration.current.locales[0]
        Choice("Catalog", listOf("" to "Auto") + listOf("IT", "US", "GB", "FR", "DE", "ES", "BR", "JP", "KR").map { it to Locale.Builder().setRegion(it).build().getDisplayCountry(here) }, s.country) { v -> set { it.copy(country = v) } }
        SwitchRow("Keep yt-dlp updated", s.updateDownloader) { v -> set { it.copy(updateDownloader = v) } }
        val version by produceState("", s.downloaderUpdatedAt) { value = withContext(Dispatchers.IO) { Music.downloaderVersion(context) }.orEmpty() }
        val updating = jobs["ytdlp"] != null
        Item("yt-dlp", if (updating) "…" else version.ifEmpty { "Update" }) { Jobs.start("ytdlp", "yt-dlp", Lane.NET) { Music.updateDownloader(context.applicationContext) } }

        Heading("Export")
        Choice("Format", VideoFormat.entries.map { it to it.label }, s.format) { v -> set { it.copy(format = v) } }
        Choice("Resolution", listOf(0 to "Project", 480 to "480p", 720 to "720p", 1080 to "1080p", 1440 to "1440p", 2160 to "4K"), s.exportSide) { v -> set { it.copy(exportSide = v) } }
        Choice("Bitrate", listOf(0f to "Auto") + listOf(8f, 12f, 20f, 35f, 50f, 80f).map { it to "${it.roundToInt()} Mbps" }, s.exportMbps) { v -> set { it.copy(exportMbps = v) } }
        Choice("Audio", listOf(128, 192, 256, 320).map { it to "$it kbps" }, s.audioKbps) { v -> set { it.copy(audioKbps = v) } }

        Heading("Models")
        Choice("Voice isolation", Models.voice.map { it.id to it.label }, s.voiceModel) { v -> set { it.copy(voiceModel = v) } }
        SwitchRow("Isolate cut only", s.voiceCutOnly) { v -> set { it.copy(voiceCutOnly = v) } }
        (Models.voice + Models.speech).forEach { ModelRow(it) }
        val cores = Runtime.getRuntime().availableProcessors()
        SlideRow("Threads", s.threads.toFloat(), 1f..cores.toFloat(), "${s.threads}") { v -> set { it.copy(threads = v.roundToInt()) } }
        SwitchRow("Wi-Fi only", s.wifiOnly) { v -> set { it.copy(wifiOnly = v) } }

        Heading("Storage")
        Storage()

        Heading("REdits ${BuildConfig.VERSION_NAME}")
    }
}

@Composable
private fun <T> Choice(label: String, options: List<Pair<T, String>>, value: T, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Column {
            Text(options.find { it.first == value }?.second ?: "$value", color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
            DropdownMenu(open, { open = false }, containerColor = Tone.Raised) { options.forEach { (v, n) -> DropdownMenuItem({ Text(n) }, { open = false; pick(v) }) } }
        }
    }
}

@Composable
private fun Item(label: String, value: String, click: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().clickable(click != null) { click?.invoke() }.padding(horizontal = 16.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    Text(value, color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ModelRow(m: Model) {
    val ready by Models.ready.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(m.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(megabytes(m.bytes), color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
        FetchButton(jobs[Models.key(m)], m.id in ready, Icons.Rounded.Download, Icons.Rounded.DeleteOutline, { Models.download(context.applicationContext, m) }) { Models.delete(m) }
    }
}

private fun File.total(): Long = walkBottomUp().filter { it.isFile }.sumOf { it.length() }

@Composable
private fun Storage() {
    val media by Store.media.collectAsState()
    val projects by Store.projects.collectAsState()
    val ready by Models.ready.collectAsState()
    var clear by remember { mutableStateOf(false) }
    val used = projects.flatMap { it.mediaIds() }.toSet()
    val idle = media.values.filter { it.song == null && it.id !in used }
    val sizes by produceState(listOf(0L, 0L, 0L), media, projects, ready) {
        value = withContext(Dispatchers.IO) { listOf(media.values.filter { it.song != null }.sumOf { Store.mediaDir(it.id).total() }, media.values.filter { it.song == null }.sumOf { Store.mediaDir(it.id).total() }, Store.dir("models").total()) }
    }
    Item("Songs", megabytes(sizes[0]))
    Item("Video cache", megabytes(sizes[1]))
    Item("Models", megabytes(sizes[2]))
    if (idle.isNotEmpty()) Item("Clear unused cache", "${idle.size}") { clear = true }
    if (clear) Confirm("Clear unused cache?", "Clear", { clear = false }) { idle.forEach { Store.deleteMedia(it.id) } }
}

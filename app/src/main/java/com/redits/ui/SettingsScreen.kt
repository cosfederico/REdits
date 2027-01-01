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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.redits.data.MusicSource
import com.redits.data.Settings
import com.redits.data.Store
import com.redits.data.VideoFormat
import com.redits.data.rescanCuts
import com.redits.ml.Model
import com.redits.ml.Models
import com.redits.music.SongPlayer
import com.redits.music.YtDlp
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
        SlideRow("Image length", s.imageMs / 1000f, .5f..15f, "%.1f s".format(s.imageMs / 1000f)) { v -> set { it.copy(imageMs = (v * 10).roundToInt() * 100) } }
        SwitchRow("Captions follow their video", s.captionsFollow) { v -> set { it.copy(captionsFollow = v) } }
        SwitchRow("Loop playback", s.loop) { v -> set { it.copy(loop = v) } }
        SwitchRow("Haptics", s.haptics) { v -> set { it.copy(haptics = v) } }
        fun rescan() = scope.launch(Dispatchers.IO) { Store.media.value.values.filter { it.isVideo }.forEach { rescanCuts(it.id) } }
        SwitchRow("Detect cuts", s.detectCuts) { v -> set { it.copy(detectCuts = v) }; rescan() }
        Reveal(s.detectCuts) { SlideRow("Sensitivity", s.sceneSensitivity, 0f..1f, "${(s.sceneSensitivity * 100).roundToInt()}%", done = { rescan() }) { v -> set { it.copy(sceneSensitivity = v) } } }
        SlideRow("Music peaks", s.beatSensitivity, 0f..1f, "${(s.beatSensitivity * 100).roundToInt()}%") { v -> set { it.copy(beatSensitivity = v) } }
        SlideRow("Loudness", s.targetLufs, -30f..-6f, "${s.targetLufs.roundToInt()} LUFS") { v -> set { it.copy(targetLufs = v.roundToInt().toFloat()) } }

        Heading("Captions")
        Choice("Model", Models.speech.map { it.id to it.label }, s.speechModel) { v -> set { it.copy(speechModel = v) } }
        Choice("Language", Languages, s.language) { v -> set { it.copy(language = v) } }
        Choice("Template", listOf(null to "None") + templates.map { it.id to it.name }, s.template) { v -> set { it.copy(template = v) } }
        SlideRow("Words per caption", s.wordsPerCaption.toFloat(), 1f..12f, "${s.wordsPerCaption}") { v -> set { it.copy(wordsPerCaption = v.roundToInt()) } }
        SlideRow("Stay after phrase", s.captionHoldMs / 1000f, 0f..10f, "%.1f s".format(s.captionHoldMs / 1000f)) { v -> set { it.copy(captionHoldMs = (v * 10).roundToInt() * 100) } }

        Heading("Music")
        Choice("Source", MusicSource.entries.map { it to it.label }, s.musicSource) { v -> set { it.copy(musicSource = v) } }
        val here = LocalConfiguration.current.locales[0]
        Choice("Catalog", listOf("" to "Auto") + listOf("IT", "US", "GB", "FR", "DE", "ES", "BR", "JP", "KR").map { it to Locale.Builder().setRegion(it).build().getDisplayCountry(here) }, s.country) { v -> set { it.copy(country = v) } }
        SwitchRow("Keep yt-dlp updated", s.updateDownloader) { v -> set { it.copy(updateDownloader = v) } }
        val version by produceState("", s.downloaderUpdatedAt) { value = withContext(Dispatchers.IO) { YtDlp.version(context) }.orEmpty() }
        val updating = jobs["ytdlp"] != null
        Item("yt-dlp", if (updating) "…" else version.ifEmpty { "Update" }) { Jobs.start("ytdlp", "yt-dlp", Lane.NET) { YtDlp.update(context.applicationContext) } }

        if (s.logins.isNotEmpty()) Item("Log out", s.logins.joinToString()) { YtDlp.logOut() }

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

        Heading("About")
        About { Choice("Look for updates", UpdateDays, s.updateDays) { v -> set { it.copy(updateDays = v) } } }
    }
}

@Composable
private fun <T> Choice(label: String, options: List<Pair<T, String>>, value: T, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Column {
            Text(options.find { it.first == value }?.second ?: "$value", color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
            PopupMenu(open, { open = false }, options.map { (v, n) -> MenuItem(n) { pick(v) } })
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

private enum class Cache(val label: String) { SONGS("Songs"), VIDEO("Video cache"), MODELS("Models") }

@Composable
private fun Storage() {
    val media by Store.media.collectAsState()
    val projects by Store.projects.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<Cache?>(null) }
    var cleared by remember { mutableIntStateOf(0) }
    val songs = media.values.filter { it.song != null && !it.deleted }.map { it.id }.toSet()
    // A running job may be reading or writing any of these
    val idle = jobs.isEmpty()
    val sizes by produceState(emptyMap<Cache, Long>(), media, idle, cleared) {
        value = withContext(Dispatchers.IO) { mapOf(Cache.SONGS to songs.sumOf { Store.mediaDir(it).total() }, Cache.VIDEO to (media.keys - songs).sumOf { Store.mediaDir(it).total() }, Cache.MODELS to Store.dir("models").total()) }
    }
    Cache.entries.forEach { c ->
        val size = sizes[c] ?: 0L
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(c.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(megabytes(size), color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
            IconBtn(Icons.Rounded.DeleteOutline, "Clear ${c.label}", enabled = idle && size >= 500_000, tint = Tone.Dim) { ask = c }
        }
    }
    ask?.let { c ->
        val used = projects.filter { p -> p.audio.any { it.mediaId in songs } }.joinToString { it.name }
        val title = when (c) {
            Cache.SONGS -> "Delete all songs?" + if (used.isEmpty()) "" else " Some are used in $used, where placeholders stay."
            Cache.VIDEO -> "Clear video cache?"
            Cache.MODELS -> "Delete all models?"
        }
        Confirm(title, if (c == Cache.VIDEO) "Clear" else "Delete", { ask = null }) {
            if (c == Cache.SONGS) SongPlayer.stop()
            scope.launch {
                withContext(Dispatchers.IO) { when (c) { Cache.SONGS -> Store.deleteSongs(songs); Cache.VIDEO -> Store.clearVideoCache(); Cache.MODELS -> Models.deleteAll() } }
                cleared++
            }
        }
    }
}

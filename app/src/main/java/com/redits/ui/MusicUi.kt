package com.redits.ui

import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.redits.data.Importer
import com.redits.data.Store
import com.redits.model.Media
import com.redits.model.Song
import com.redits.music.Music
import com.redits.work.Jobs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
fun MusicSheet(close: () -> Unit, use: (String) -> Unit) = Sheet(close) { MusicBrowser(Modifier.fillMaxHeight(.92f), use) }

/** Plays one short sample at a time. */
private class Sampler {
    var playing by mutableStateOf<String?>(null)
    private var player: MediaPlayer? = null

    fun toggle(id: String, source: String) {
        val stop = playing == id
        release()
        if (stop || source.isEmpty()) return
        playing = id
        player = MediaPlayer().apply {
            setOnPreparedListener { start() }
            setOnCompletionListener { release() }
            setOnErrorListener { _, _, _ -> release(); true }
            runCatching { setDataSource(source); prepareAsync() }.onFailure { release() }
        }
    }

    fun release() { playing = null; player?.release(); player = null }
}

/** Library and catalogue. With [use] set, songs can be put into the open project. */
@Composable
fun MusicBrowser(modifier: Modifier = Modifier, use: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val media by Store.media.collectAsState()
    val projects by Store.projects.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val songs = media.values.filter { it.song != null }.sortedByDescending { it.song!!.addedAt }
    var tab by rememberSaveable { mutableIntStateOf(if (songs.isEmpty()) 1 else 0) }
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Song>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var remove by remember { mutableStateOf<Media?>(null) }
    val sampler = remember { Sampler() }
    DisposableEffect(Unit) { onDispose { sampler.release() } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) Music.import(context.applicationContext, u, Importer.name(context, u)) { m -> use?.invoke(m.id) }
    }

    LaunchedEffect(tab, query, retry) {
        if (tab != 1) return@LaunchedEffect
        found = null; failed = false
        if (query.isNotBlank()) delay(400)
        try { found = if (query.isBlank()) Music.charts() else Music.search(query.trim()) } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = true }
    }

    Column(modifier.fillMaxSize()) {
        TextField(
            query, { query = it; if (tab == 0 && songs.isEmpty()) tab = 1 }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(CircleShape),
            placeholder = { Text("Search") }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
            trailingIcon = { if (query.isNotEmpty()) IconBtn(Icons.Rounded.Close, "Clear", size = 20.dp) { query = "" } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { tab = 1; focus.clearFocus() },
            colors = TextFieldDefaults.colors(focusedContainerColor = Tone.Raised, unfocusedContainerColor = Tone.Raised, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        )
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Chips(listOf(0 to "Library", 1 to "Browse"), tab, Modifier.weight(1f)) { tab = it }
            IconBtn(Icons.Rounded.FolderOpen, "Import audio file", Modifier.padding(end = 8.dp)) { open.launch(arrayOf("audio/*")) }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            // Downloads still on their way
            items(jobs.values.filter { it.key.startsWith("song:") && (tab == 0) }, { it.key }) { j ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).background(Tone.Raised, RoundedCornerShape(8.dp)), Alignment.Center) { Progress(j.progress, 28.dp) }
                    Text(j.title, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconBtn(Icons.Rounded.Close, "Cancel", size = 20.dp) { Jobs.cancel(j.key) }
                }
            }
            if (tab == 0) items(songs.filter { query.isBlank() || "${it.song!!.title} ${it.song.artist}".contains(query.trim(), true) }, { it.id }) { m ->
                val used = projects.filter { m.id in it.mediaIds() }
                SongRow(m.song!!, sampler, m.uri, m.durationUs, used.joinToString { it.name }, use?.let { f -> { f(m.id) } }) {
                    if (use != null) IconBtn(Icons.Rounded.Add, "Add") { use(m.id) } else IconBtn(Icons.Rounded.DeleteOutline, "Delete", tint = Tone.Dim) { remove = m }
                }
            } else {
                items(found.orEmpty(), { it.trackId }) { s ->
                    val id = Music.id(s)
                    val get = { Music.download(context.applicationContext, s); use?.invoke(id); Unit }
                    SongRow(s, sampler, s.previewUrl, s.durationMs * 1000, "", { if (id in media) use!!(id) else get() }.takeIf { use != null }) {
                        if (use != null && id in media) IconBtn(Icons.Rounded.Add, "Add") { use(id) }
                        else FetchButton(jobs[Music.key(s)], id in media, Icons.Rounded.Download, Icons.Rounded.DeleteOutline, get) { remove = media[id] }
                    }
                }
                item {
                    Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) {
                        if (failed) Pill("Retry", icon = Icons.Rounded.Refresh, filled = false) { retry++ }
                        else if (found == null) CircularProgressIndicator()
                        else if (found!!.isEmpty()) Text("No results", color = Tone.Dim)
                    }
                }
            }
        }
    }
    remove?.let { m ->
        val used = projects.filter { m.id in it.mediaIds() }
        Confirm(if (used.isEmpty()) "Delete ${m.name}?" else "Delete ${m.name}? It is used in ${used.joinToString { it.name }}.", "Delete", { remove = null }) {
            sampler.release()
            used.forEach { p -> Store.save(p.copy(audio = p.audio.filter { it.mediaId != m.id })) }
            Store.deleteMedia(m.id)
        }
    }
}

@Composable
private fun SongRow(s: Song, sampler: Sampler, source: String, us: Long, used: String, tap: (() -> Unit)?, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(tap != null) { tap?.invoke() }.padding(start = 16.dp, end = 8.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Tone.Raised).clickable { sampler.toggle(s.trackId, source) }, Alignment.Center) {
            if (s.artwork.isNotEmpty()) AsyncImage(s.artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(Icons.Rounded.MusicNote, null, tint = Tone.Dim)
            val on = sampler.playing == s.trackId
            Box(Modifier.size(28.dp).background(Color.Black.copy(alpha = .55f), CircleShape), Alignment.Center) { Icon(if (on) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (on) "Pause" else "Play", Modifier.size(20.dp)) }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(listOf(s.artist, clock(us)).filter { it.isNotEmpty() }.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Tone.Dim, style = MaterialTheme.typography.bodySmall)
            if (used.isNotEmpty()) Text(used, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Tone.Audio, style = MaterialTheme.typography.labelSmall)
        }
        action()
    }
}

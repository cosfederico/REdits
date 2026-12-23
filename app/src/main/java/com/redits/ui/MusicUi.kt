package com.redits.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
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
import androidx.compose.runtime.mutableFloatStateOf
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
import com.redits.music.SongPlayer
import com.redits.work.Jobs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
fun MusicSheet(close: () -> Unit, use: (String) -> Unit) = Sheet(close) { MusicBrowser(Modifier.fillMaxHeight(.92f), use) }

private const val DOWNLOADED = 0
private const val BOOKMARKED = 1
private const val SEARCH = 2

/** Library and catalogue. With [use] set, songs can be put into the open project. */
@Composable
fun MusicBrowser(modifier: Modifier = Modifier, use: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val media by Store.media.collectAsState()
    val projects by Store.projects.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val songs = media.values.filter { it.song != null }.sortedByDescending { it.song!!.addedAt }
    val bookmarks by Store.bookmarks.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(if (songs.isNotEmpty()) DOWNLOADED else if (bookmarks.isNotEmpty()) BOOKMARKED else SEARCH) }
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Song>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var remove by remember { mutableStateOf<Media?>(null) }
    // Over the open project nothing may keep playing; elsewhere only a full song outlives this screen
    DisposableEffect(Unit) { onDispose { if (use != null || SongPlayer.now?.preview == true) SongPlayer.stop() } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) Music.import(context.applicationContext, u, Importer.name(context, u)) .let { use?.invoke(it) }
    }

    LaunchedEffect(tab, query, retry) {
        if (tab != SEARCH) return@LaunchedEffect
        found = null; failed = false
        if (query.isNotBlank()) delay(400)
        try { found = if (query.isBlank()) Music.charts() else Music.search(query.trim()) } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = true }
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 16.dp, end = if (use == null) 8.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                query, { query = it; if (tab == DOWNLOADED && songs.isEmpty()) tab = SEARCH }, Modifier.weight(1f).clip(CircleShape),
                placeholder = { Text("Search") }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
                trailingIcon = { if (query.isNotEmpty()) IconBtn(Icons.Rounded.Close, "Clear", size = 20.dp) { query = "" } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { tab = SEARCH; focus.clearFocus() },
                colors = TextFieldDefaults.colors(focusedContainerColor = Tone.Raised, unfocusedContainerColor = Tone.Raised, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
            )
            if (use == null) ActivityButton(Modifier.padding(start = 8.dp))
        }
        Row(Modifier.padding(top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Chips(listOf(DOWNLOADED to "Downloaded", BOOKMARKED to "Bookmarked", SEARCH to "Search"), tab, Modifier.weight(1f)) { tab = it }
            // Some file managers report ogg files as application
            Tool(Icons.Rounded.FolderOpen, "Import") { open.launch(arrayOf("audio/*", "application/ogg")) }
        }
        fun matches(s: Song) = query.isBlank() || "${s.title} ${s.artist}".contains(query.trim(), true)
        val listed = if (tab == BOOKMARKED) bookmarks.filter(::matches) else found.orEmpty()
        Box(Modifier.weight(1f).fillMaxWidth()) { LazyColumn(Modifier.fillMaxSize()) {
            // Downloads still on their way
            items(jobs.values.filter { it.key.startsWith("song:") && tab == DOWNLOADED }, { it.key }) { j ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).background(Tone.Raised, RoundedCornerShape(8.dp)), Alignment.Center) { Progress(j.progress, 28.dp) }
                    Text(j.title, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconBtn(Icons.Rounded.Close, "Cancel", size = 20.dp) { Jobs.cancel(j.key) }
                }
            }
            if (tab == DOWNLOADED) items(songs.filter { matches(it.song!!) }, { it.id }) { m ->
                val used = projects.filter { m.id in it.mediaIds() }
                SongRow(m.song!!, m.uri, m.durationUs, used.joinToString { it.name }, { if (use != null) use(m.id) else SongPlayer.full(m.song, m.uri) }) {
                    if (use != null) IconBtn(Icons.Rounded.Add, "Add") { use(m.id) } else IconBtn(Icons.Rounded.DeleteOutline, "Delete", tint = Tone.Dim) { remove = m }
                }
            } else {
                items(listed, { it.trackId }) { s ->
                    val id = Music.id(s)
                    val get = { Music.download(context.applicationContext, s); use?.invoke(id); Unit }
                    val file = media[id]?.uri
                    SongRow(s, file, s.durationMs * 1000, "", if (use != null) { { if (file != null) use(id) else get() } } else file?.let { f -> { SongPlayer.full(s, f) } }) {
                        if (use != null && id in media) IconBtn(Icons.Rounded.Add, "Add") { use(id) }
                        else FetchButton(jobs[Music.key(s)], id in media, Icons.Rounded.Download, Icons.Rounded.DeleteOutline, get) { remove = media[id] }
                    }
                }
                item {
                    Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) {
                        if (tab == BOOKMARKED) { if (listed.isEmpty()) Icon(Icons.Rounded.BookmarkBorder, null, Modifier.size(64.dp), tint = Tone.Line) }
                        else if (failed) Pill("Retry", icon = Icons.Rounded.Refresh, filled = false) { retry++ }
                        else if (found == null) CircularProgressIndicator()
                        else if (found!!.isEmpty()) Text("No results", color = Tone.Dim)
                    }
                }
            }
        }
            if (SongPlayer.fetching) Row(
                Modifier.align(Alignment.BottomCenter).padding(12.dp).background(Color.White, CircleShape).padding(horizontal = 16.dp, vertical = 10.dp),
                Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Color.Black, strokeWidth = 2.dp)
                Text("Fetching preview", color = Color.Black, style = MaterialTheme.typography.labelLarge)
            }
        }
        if (use != null) MiniPlayer()
    }
    remove?.let { m ->
        val used = projects.filter { m.id in it.mediaIds() }
        Confirm(if (used.isEmpty()) "Delete ${m.name}?" else "Delete ${m.name}? It is used in ${used.joinToString { it.name }}.", "Delete", { remove = null }) {
            if (SongPlayer.now?.song?.trackId == m.song?.trackId) SongPlayer.stop()
            Store.deleteSongs(setOf(m.id))
        }
    }
}

@Composable
private fun SongRow(s: Song, file: String?, us: Long, used: String, tap: (() -> Unit)?, action: @Composable () -> Unit) {
    val playable = file != null || s.previewUrl.isNotEmpty()
    Row(Modifier.fillMaxWidth().clickable(tap != null) { tap?.invoke() }.padding(start = 16.dp, end = 8.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Tone.Raised).clickable(playable) { SongPlayer.preview(s, file) }, Alignment.Center) {
            Cover(s)
            val on = SongPlayer.playing && SongPlayer.now?.song?.trackId == s.trackId
            if (playable) Box(Modifier.size(28.dp).background(Color.Black.copy(alpha = .55f), CircleShape), Alignment.Center) { Icon(if (on) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (on) "Pause" else "Play", Modifier.size(20.dp)) }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(listOf(s.artist, clock(us)).filter { it.isNotEmpty() }.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Tone.Dim, style = MaterialTheme.typography.bodySmall)
            if (used.isNotEmpty()) Text(used, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Tone.Audio, style = MaterialTheme.typography.labelSmall)
        }
        val marked = Store.bookmarks.collectAsState().value.any { it.trackId == s.trackId }
        IconBtn(if (marked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, if (marked) "Remove bookmark" else "Bookmark", tint = if (marked) Color.White else Tone.Dim) { Store.toggleBookmark(s) }
        action()
    }
}

@Composable
private fun Cover(s: Song) = if (s.artwork.isNotEmpty()) AsyncImage(s.artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(Icons.Rounded.MusicNote, null, tint = Tone.Dim)

@Composable
fun MiniPlayer(modifier: Modifier = Modifier) {
    val now = SongPlayer.now ?: return
    // Under the finger the bar follows the finger, not the song
    var drag by remember(now) { mutableFloatStateOf(-1f) }
    val at = if (drag >= 0) drag else SongPlayer.position.toFloat()
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp).background(Tone.Raised, RoundedCornerShape(14.dp)).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(Tone.Line), Alignment.Center) { Cover(now.song) }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(now.song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                Text(if (now.preview) "Preview" else now.song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Tone.Dim, style = MaterialTheme.typography.bodySmall)
            }
            if (now.preview && now.file != null) Chip("Full song", true) { SongPlayer.full(now.song, now.file) }
            IconBtn(if (SongPlayer.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (SongPlayer.playing) "Pause" else "Play", size = 30.dp) { SongPlayer.toggle() }
            IconBtn(Icons.Rounded.Close, "Close", size = 20.dp) { SongPlayer.stop() }
        }
        Row(Modifier.height(30.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(clock(at.toLong() * 1000), color = Tone.Dim, style = MaterialTheme.typography.labelSmall)
            Bar("Position", at, 0f..SongPlayer.length.coerceAtLeast(1).toFloat(), Modifier.weight(1f).padding(horizontal = 10.dp), 12.dp, { SongPlayer.seek(drag.toInt()); drag = -1f }) { drag = it }
            Text(clock(SongPlayer.length * 1000L), color = Tone.Dim, style = MaterialTheme.typography.labelSmall)
        }
    }
}

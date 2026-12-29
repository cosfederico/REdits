package com.redits.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.redits.data.Store
import com.redits.data.Strip
import com.redits.model.Project
import com.redits.model.newId
import com.redits.ui.editor.NameDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(modifier: Modifier, open: (String) -> Unit) {
    val projects by Store.projects.collectAsState()
    val (archived, active) = projects.partition { it.archived }
    var archive by rememberSaveable { mutableStateOf(false) }
    // Nothing is left to show once the last one is taken out
    val inside = archive && archived.isNotEmpty()
    LaunchedEffect(inside) { archive = inside }
    BackHandler(inside) { archive = false }
    var create by remember { mutableStateOf(false) }
    var download by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Project?>(null) }
    var delete by remember { mutableStateOf<Project?>(null) }
    Column(modifier.fillMaxSize()) {
        if (inside) Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Back") { archive = false }
            Text("Archived", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.headlineMedium)
            ActivityButton()
        } else Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("REdits", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            IconBtn(Icons.Rounded.Download, "Download video", Modifier.padding(end = 8.dp).background(Tone.Raised, CircleShape), size = 20.dp) { download = true }
            Pill("New project", icon = Icons.Rounded.Add) { create = true }
            ActivityButton(Modifier.padding(start = 8.dp))
        }
        VideoDownloads()
        if (projects.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) { Icon(Icons.Rounded.Movie, null, Modifier.fillMaxWidth(.2f).aspectRatio(1f), tint = Tone.Line) }
        LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (!inside && archived.isNotEmpty()) item("archive", { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Tone.Raised).clickable(role = Role.Button) { archive = true }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Archive, null, Modifier.size(20.dp))
                    Text("Archived", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleSmall)
                    Text("${archived.size}", color = Tone.Dim, style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(if (inside) archived else active, { it.id }) { p -> Card(p, { open(p.id) }, { rename = p }, { delete = p }) }
        }
    }
    if (download) DownloadSheet { download = false }
    if (create) {
        val s by Store.settings.collectAsState()
        ProjectSheet(Project(name = "Project ${projects.size + 1}", width = s.width, height = s.height, fps = s.fps), "Create", { create = false }) { create = false; Store.save(it); open(it.id) }
    }
    rename?.let { p -> NameDialog("Rename", p.name, { rename = null }) { n -> Store.save(p.copy(name = n)) } }
    delete?.let { p -> Confirm("Delete ${p.name}?", "Delete", { delete = null }) { Store.deleteProject(p.id) } }
}

@Composable
private fun Card(p: Project, open: () -> Unit, rename: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val media by Store.media.collectAsState()
    val first = p.clips.firstOrNull()
    val cover by produceState<ImageBitmap?>(null, first, first?.let { media[it.mediaId] }) {
        value = first?.let { c -> withContext(Dispatchers.IO) {
            Strip.open(c.mediaId)?.let { s -> Bitmap.createBitmap(s.width, s.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(s.pixels((c.inUs / s.stepUs).toInt() + 1)) }.asImageBitmap() }
        } }
    }
    Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = open)) {
        Box(Modifier.fillMaxWidth().aspectRatio(.8f).clip(RoundedCornerShape(14.dp)).background(Tone.Raised), Alignment.Center) {
            cover?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: Icon(Icons.Rounded.Movie, null, tint = Tone.Dim)
            Text(clock(p.durationUs), Modifier.align(Alignment.BottomStart).padding(8.dp).background(Tone.Bg.copy(alpha = .65f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text("${p.width}×${p.height}", color = Tone.Dim, style = MaterialTheme.typography.labelSmall)
            }
            Box {
                IconBtn(Icons.Rounded.MoreVert, "More", size = 20.dp) { menu = true }
                PopupMenu(menu, { menu = false }, listOf(
                    MenuItem("Rename", Icons.Rounded.Edit, click = rename),
                    MenuItem("Duplicate", Icons.Rounded.ContentCopy) { System.currentTimeMillis().let { t -> Store.save(p.copy(id = newId(), name = "${p.name} copy", createdAt = t, modifiedAt = t)) } },
                    if (p.archived) MenuItem("Unarchive", Icons.Rounded.Unarchive) { Store.save(p.copy(archived = false)) }
                    else MenuItem("Archive", Icons.Rounded.Archive) { Store.save(p.copy(archived = true)) },
                    MenuItem("Delete", Icons.Rounded.DeleteOutline, danger = true, click = delete),
                ))
            }
        }
    }
}

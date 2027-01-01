package com.redits.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.redits.data.Finder
import com.redits.work.Jobs

/** An app to pick media with. Without [open] it is the photo picker of Android. */
private class Source(val name: String, val icon: ImageBitmap, val open: Intent?)

private val KINDS = arrayOf("image/*", "video/*")

private fun sources(context: Context, many: Boolean): List<Source> {
    val pm = context.packageManager
    fun intent(action: String) = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, KINDS).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    fun icon(pack: String) = runCatching { pm.getApplicationIcon(pack).toBitmap(144, 144).asImageBitmap() }.getOrNull()
    fun handler(i: Intent) = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val files = handler(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"))
    // These come first and last, and would be there twice
    val own = setOfNotNull(context.packageName, files, handler(Intent(MediaStore.ACTION_PICK_IMAGES)))
    val apps = KINDS.flatMap { k -> pm.queryIntentActivities(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(k), PackageManager.MATCH_DEFAULT_ONLY) }
        .map { it.activityInfo }.filter { it.exported && it.packageName !in own && "photopicker" !in it.packageName && "providers.media" !in it.packageName }.distinctBy { it.packageName }
        .mapNotNull { a -> icon(a.packageName)?.let { Source(a.applicationInfo.loadLabel(pm).toString(), it, intent(Intent.ACTION_GET_CONTENT).setComponent(ComponentName(a.packageName, a.name))) } }.sortedBy { it.name.lowercase() }
    val blank = pm.defaultActivityIcon.toBitmap(144, 144).asImageBitmap()
    return listOf(Source("Android", icon("com.google.android.photopicker") ?: icon("android") ?: blank, null)) + apps +
        Source("Files", files?.let(::icon) ?: blank, intent(Intent.ACTION_OPEN_DOCUMENT))
}

/** What it returns asks which app to pick videos and images with, and opens that. [got] is only called with something in it, in the order of the app. */
@Composable
fun mediaPicker(many: Boolean, got: (List<Uri>) -> Unit): () -> Unit {
    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    var next by remember { mutableStateOf<Intent?>(null) }
    fun take(l: List<Uri>) { if (l.isNotEmpty()) got(l) }
    val one = rememberLauncherForActivityResult(PickVisualMedia()) { take(listOfNotNull(it)) }
    val several = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { take(it) }
    val app = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data.takeIf { r.resultCode == Activity.RESULT_OK } ?: return@rememberLauncherForActivityResult
        take(d.clipData?.let { c -> List(c.itemCount) { c.getItemAt(it).uri }.filterNotNull() }?.ifEmpty { null } ?: listOfNotNull(d.data))
    }
    fun open() { next?.let { i -> runCatching { app.launch(i) }.onFailure { Jobs.fail("Cannot open the app") } }; next = null }
    // Without it the files still come, as copies
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { open() }
    if (asking) Sheet({ asking = false }) { hide ->
        val all = remember { sources(context, many) }
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
            all.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { s ->
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable {
                            hide {
                                next = s.open
                                if (s.open == null) PickVisualMediaRequest(PickVisualMedia.ImageAndVideo, isOrderedSelection = many).let { if (many) several.launch(it) else one.launch(it) }
                                else if (s.open.action == Intent.ACTION_OPEN_DOCUMENT || Finder.permissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) open()
                                else ask.launch(Finder.permissions)
                            }
                        }.padding(vertical = 10.dp, horizontal = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                            Image(s.icon, null, Modifier.size(52.dp))
                            Text(s.name, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    return { asking = true }
}

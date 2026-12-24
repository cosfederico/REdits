package com.redits.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.redits.data.Store
import com.redits.music.NEEDS_LOGIN
import com.redits.music.Videos
import com.redits.music.link
import com.redits.music.site
import com.redits.work.Jobs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Link in, quality, download. */
@Composable
fun DownloadSheet(close: () -> Unit) = Sheet(close) { hide ->
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var url by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var found by remember { mutableStateOf<Videos.Found?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableIntStateOf(0) }
    var login by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(url, attempt) {
        found = null; error = null
        val u = url ?: return@LaunchedEffect
        try {
            found = Videos.look(context.applicationContext, u).also { f -> pick = f.qualities.indexOfFirst { it.lines <= 1080 }.coerceAtLeast(0) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Cannot open link" }
    }
    fun go(t: String) { focus.clearFocus(); val u = link(t); if (u == null) { url = null; error = "Not a link" } else if (u == url) attempt++ else url = u }
    Column(Modifier.fillMaxWidth().heightIn(min = 220.dp).imePadding().navigationBarsPadding().padding(bottom = 16.dp), Arrangement.spacedBy(16.dp)) {
        TextField(
            text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(CircleShape), placeholder = { Text("Link") }, singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Link, null) },
            trailingIcon = {
                if (text.isEmpty()) IconBtn(Icons.Rounded.ContentPaste, "Paste", size = 20.dp) {
                    context.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { text = link(it) ?: it.take(500); go(it) }
                } else IconBtn(Icons.Rounded.Close, "Clear", size = 20.dp) { text = ""; url = null; error = null }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions { go(text) },
            colors = TextFieldDefaults.colors(focusedContainerColor = Tone.Raised, unfocusedContainerColor = Tone.Raised, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        )
        val f = found
        when {
            error != null -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text(error!!, Modifier.weight(1f), color = Tone.Cut, style = MaterialTheme.typography.bodyMedium)
                val site = url?.let(::site)
                // Google does not allow logging in from inside an app
                if (error == NEEDS_LOGIN && site != null && site !in listOf("youtube.com", "youtu.be")) Pill("Log in") { login = site }
                if (url != null) Pill("Retry", icon = Icons.Rounded.Refresh, filled = false) { attempt++ }
            }
            f != null -> {
                Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Box(Modifier.size(112.dp, 72.dp).clip(RoundedCornerShape(10.dp)).background(Tone.Raised), Alignment.Center) {
                        Icon(Icons.Rounded.Movie, null, tint = Tone.Dim)
                        f.info.thumbnail?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    }
                    Column {
                        Text(f.info.title.orEmpty().ifBlank { "Video" }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(listOfNotNull(f.info.uploader?.takeIf { it.isNotBlank() }, f.info.duration?.let { clock((it * 1e6).toLong()) }).joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Tone.Dim, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Chips(f.qualities.mapIndexed { i, q -> i to q.label + if (q.bytes > 0) "  ${megabytes(q.bytes)}" else "" }, pick) { pick = it }
                Pill("Download", Modifier.fillMaxWidth().padding(horizontal = 16.dp), Icons.Rounded.Download) { hide { Videos.download(context.applicationContext, f, f.qualities[pick]) } }
            }
            url != null -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
            else -> Pill("Find", Modifier.fillMaxWidth().padding(horizontal = 16.dp), enabled = text.isNotBlank()) { go(text) }
        }
    }
    login?.let { s -> LoginDialog(s, { login = null }) { login = null; attempt++ } }
}

private val LOGIN = mapOf("tiktok.com" to "https://www.tiktok.com/login", "instagram.com" to "https://www.instagram.com/accounts/login/")

/** The login page of a site. What is typed goes to the site alone; the app only keeps the cookies it sets. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginDialog(site: String, close: () -> Unit, done: () -> Unit) = Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
    Column(Modifier.fillMaxSize().background(Tone.Bg).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(site, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconBtn(Icons.Rounded.Close, "Cancel", click = close)
            Pill("Done") { CookieManager.getInstance().flush(); Store.setSettings { it.copy(logins = it.logins + site) }; done() }
        }
        AndroidView({ c ->
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // Links stay in here instead of opening the site's app or a browser
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme !in listOf("http", "https")
                }
                loadUrl(LOGIN[site] ?: "https://$site/")
            }
        }, Modifier.fillMaxSize().padding(top = 8.dp), onRelease = { it.destroy() })
    }
}

/** Downloads on their way and those that failed. */
@Composable
fun VideoDownloads() {
    val running by Jobs.running.collectAsState()
    val ended by Jobs.ended.collectAsState()
    val context = LocalContext.current
    Column {
        running.values.filter { it.key.startsWith(Videos.KEY) }.forEach { j ->
            Line(j.title, listOf(j.detail, if (j.progress > 0f) "${(j.progress * 100).toInt()}%" else "", j.left()).filter { it.isNotEmpty() }.joinToString("  ·  "), Tone.Dim, { Progress(j.progress, 28.dp) }) {
                IconBtn(Icons.Rounded.Close, "Cancel", size = 20.dp) { Jobs.cancel(j.key) }
            }
        }
        ended.filter { it.key.startsWith(Videos.KEY) && it.error != null }.forEach { j ->
            Line(j.title, j.error.orEmpty(), Tone.Cut, { Icon(Icons.Rounded.Download, null, Modifier.size(20.dp), tint = Tone.Cut) }) {
                IconBtn(Icons.Rounded.Refresh, "Retry", size = 20.dp, click = j.retry)
                IconBtn(Icons.Rounded.Close, "Dismiss", size = 20.dp) { Videos.forget(context, j.key) }
            }
        }
    }
}

@Composable
private fun Line(title: String, line: String, tint: Color, icon: @Composable () -> Unit, action: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(44.dp).background(Tone.Raised, RoundedCornerShape(10.dp)), Alignment.Center) { icon() }
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
        Text(line, maxLines = 2, overflow = TextOverflow.Ellipsis, color = tint, style = MaterialTheme.typography.bodySmall)
    }
    action()
}

/** Asks about every finished download, one after the other. */
@Composable
fun DownloadedDialog(open: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val d = Videos.done.collectAsState().value.firstOrNull() ?: return
    fun next() = Videos.done.update { it - d }
    AlertDialog(
        onDismissRequest = ::next, containerColor = Tone.Panel,
        title = { Text("Create a project?", style = MaterialTheme.typography.titleMedium) },
        text = { Text("${d.title}\nSaved in Downloads", color = Tone.Dim, maxLines = 4, overflow = TextOverflow.Ellipsis) },
        confirmButton = {
            TextButton({
                scope.launch {
                    val p = runCatching { Videos.project(context.applicationContext, d, FrameRates) }.onFailure { Jobs.fail(it.message ?: "Cannot open video") }.getOrNull()
                    next()
                    p?.let { open(it.id) }
                }
            }) { Text("Create project") }
        },
        dismissButton = { TextButton(::next) { Text("Not now") } },
    )
}

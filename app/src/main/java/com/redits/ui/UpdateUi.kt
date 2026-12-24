package com.redits.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.redits.BuildConfig
import com.redits.data.Store
import com.redits.work.Jobs
import com.redits.work.Updates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException

/** How much of the changelog fits into the dialog; the rest is a tap away. */
private const val NOTES = 4

/** A new version: what is in it, its download, and the way to the installer. */
@Composable
fun UpdateDialog() {
    val r = Updates.found.collectAsState().value ?: return
    if (!Updates.shown.collectAsState().value) return
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val ready by Updates.ready.collectAsState()
    val jobs by Jobs.running.collectAsState()
    val job = jobs[Updates.JOB]
    val others = jobs.keys.any { it != Updates.JOB }
    // Whoever waited here wants it installed, unless that would stop other work
    var waiting by remember { mutableStateOf(false) }
    LaunchedEffect(ready, job == null) { if (ready && job == null && waiting) { waiting = false; if (!others) Updates.install(context, r) } }
    fun hide() { Updates.shown.value = false }
    AlertDialog(
        onDismissRequest = ::hide, containerColor = Tone.Panel,
        title = { Text("REdits ${r.version}", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                r.notes.take(NOTES).forEach { Row { Text("•", Modifier.padding(end = 8.dp)); Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) } }
                Text(if (r.notes.size > NOTES) "${r.notes.size - NOTES} more changes" else "Full changelog", Modifier.clickable { links.openUri(r.page) }.padding(vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.labelLarge)
                if (job != null) LinearProgressIndicator({ job.progress }, Modifier.fillMaxWidth(), color = Color.White, trackColor = Tone.Line, gapSize = 0.dp, drawStopIndicator = {})
                else if (ready && others) Text("Installing stops the tasks that are running.", color = Tone.Cut, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (job != null) TextButton({}, enabled = false) { Text("${(job.progress * 100).toInt()}%") }
            else if (ready) TextButton({ Updates.install(context, r) }) { Text("Install") }
            else TextButton({ waiting = true; Updates.download(context, r) }) { Text("Update  ${megabytes(r.apk.bytes)}") }
        },
        dismissButton = { TextButton(::hide) { Text(if (job != null) "Hide" else "Later") } },
    )
}

/** The end of the settings: version, updates and credits. */
@Composable
fun About(days: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    val found by Updates.found.collectAsState()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    fun check() = scope.launch {
        checking = true
        result = try { if (Updates.check() == null) "Up to date" else "" } catch (e: CancellationException) { throw e } catch (e: IOException) { "No connection" } catch (e: Exception) { e.message ?: "Check failed" }
        checking = false
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("REdits ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyLarge)
            val line = found?.let { "${it.version} is available" } ?: result
            if (line.isNotEmpty()) Text(line, color = Tone.Dim, style = MaterialTheme.typography.bodySmall)
        }
        if (found != null) Pill("Update") { Updates.shown.value = true }
        else Pill(if (checking) "Checking" else "Check for updates", filled = false, enabled = !checking) { check() }
    }
    days()
    Text(
        "Made by cosfederico. Free software under the GPL 3.0, with thanks to sherpa-onnx, ONNX Runtime, Silero VAD, yt-dlp and the UVR community.",
        Modifier.fillMaxWidth().clickable { links.openUri(Updates.REPO) }.padding(horizontal = 16.dp, vertical = 14.dp), color = Tone.Dim, style = MaterialTheme.typography.bodySmall,
    )
}

/** Days between two checks. */
val UpdateDays = listOf(0 to "Never", 1 to "Every day", 7 to "Every week")

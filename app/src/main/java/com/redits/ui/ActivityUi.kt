package com.redits.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.redits.work.JobEnd
import com.redits.work.JobState
import com.redits.work.Jobs
import kotlinx.coroutines.delay

/** When the list was last looked at; a failure after that puts a dot on the button. */
private var seenAt by mutableLongStateOf(0L)

@Composable
fun ActivityButton(modifier: Modifier = Modifier) {
    val running by Jobs.running.collectAsState()
    val ended by Jobs.ended.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box(modifier.size(44.dp), Alignment.Center) {
        if (running.isNotEmpty()) Progress(running.values.map { it.progress }.average().toFloat(), 38.dp)
        IconBtn(Icons.Rounded.Notifications, "Activity") { open = true }
        if (running.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).size(17.dp).background(Color.White, CircleShape), Alignment.Center) {
            Text("${running.size}", color = Color.Black, style = MaterialTheme.typography.labelSmall)
        } else if (ended.any { it.error != null && it.at > seenAt }) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(9.dp).background(Tone.Cut, CircleShape))
    }
    if (open) Sheet({ open = false; seenAt = System.currentTimeMillis() }) { Activity(running.values.toList(), ended) }
}

@Composable
private fun Activity(running: List<JobState>, ended: List<JobEnd>) = Column(Modifier.fillMaxWidth().heightIn(min = 280.dp).navigationBarsPadding()) {
    val now by produceState(SystemClock.elapsedRealtime()) { while (true) { delay(1000); value = SystemClock.elapsedRealtime() } }
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Activity", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (ended.isNotEmpty()) Pill("Clear", filled = false) { Jobs.clearEnded() }
    }
    if (running.isEmpty() && ended.isEmpty()) Box(Modifier.fillMaxWidth().padding(56.dp), Alignment.Center) { Icon(Icons.Rounded.Notifications, null, Modifier.size(64.dp), tint = Tone.Line) }
    LazyColumn {
        items(running, { it.key }) { j ->
            Entry(j.key, j.title, line(j.detail, if (j.progress > 0f) "${(j.progress * 100).toInt()}%" else "", j.left(now)), Tone.Dim, {
                val bar = Modifier.fillMaxWidth().padding(top = 8.dp)
                if (j.progress > 0f) LinearProgressIndicator({ j.progress }, bar, color = Color.White, trackColor = Tone.Line, gapSize = 0.dp, drawStopIndicator = {})
                else if (!j.waiting) LinearProgressIndicator(bar, color = Color.White, trackColor = Tone.Line, gapSize = 0.dp)
            }) { IconBtn(Icons.Rounded.Close, "Cancel", size = 20.dp) { Jobs.cancel(j.key) } }
        }
        items(ended, { "ended " + it.key }) { j ->
            Entry(j.key, j.title, line(j.detail, j.error.orEmpty()), if (j.error == null) Tone.Dim else Tone.Cut) {
                Box(Modifier.size(44.dp), Alignment.Center) { if (j.error == null) Icon(Icons.Rounded.Check, "Done", Modifier.size(20.dp), tint = Tone.Audio) else Icon(Icons.Rounded.ErrorOutline, "Failed", Modifier.size(20.dp), tint = Tone.Cut) }
            }
        }
    }
}

@Composable
private fun Entry(key: String, title: String, line: String, tint: Color, bar: @Composable () -> Unit = {}, action: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Box(Modifier.size(40.dp).background(Tone.Raised, CircleShape), Alignment.Center) { Icon(kind(key), null, Modifier.size(20.dp)) }
    Column(Modifier.weight(1f)) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
        if (line.isNotEmpty()) Text(line, maxLines = 2, overflow = TextOverflow.Ellipsis, color = tint, style = MaterialTheme.typography.bodySmall)
        bar()
    }
    action()
}

private fun line(vararg parts: String) = parts.filter { it.isNotEmpty() }.joinToString("  ·  ")

private fun kind(key: String) = when (key.substringBefore(':')) {
    "song" -> Icons.Rounded.MusicNote
    "voice" -> Icons.Rounded.RecordVoiceOver
    "captions" -> Icons.Rounded.ClosedCaption
    "audio" -> Icons.Rounded.GraphicEq
    "beats" -> Icons.Rounded.Equalizer
    "scan" -> Icons.Rounded.ContentCut
    "export" -> Icons.Rounded.Movie
    else -> Icons.Rounded.Download
}

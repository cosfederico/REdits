package com.redits.ui.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.ui.unit.sp
import com.redits.data.Finder
import com.redits.data.Store
import com.redits.model.*
import com.redits.music.Music
import com.redits.ui.*
import com.redits.work.Jobs
import kotlinx.coroutines.delay
import kotlin.reflect.KClass

private val TRANSPORT = 58.dp
/** Height of the row of tools. */
private val TOOLS = 72.dp
private val LEAST_STYLE = 240.dp

private enum class Sheet { MUSIC, EXPORT, PROJECT }

@Composable
fun EditorScreen(project: Project, e: Editor = LocalContext.current.applicationContext.let { app -> remember(project.id) { Editor(app, project) } }, close: () -> Unit) {
    val view = LocalView.current
    val focus = LocalFocusManager.current
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    // Track the picked files are for, null for a new one
    var into by remember { mutableStateOf<String?>(MAIN) }
    val pick = mediaPicker(true) { e.addMedia(it, into) }
    fun addMedia(track: String?) { into = track; pick() }

    // The song the music sheet is for, null for a new one
    var instead by remember { mutableStateOf<String?>(null) }
    val swap = mediaPicker(false) { e.replace(it[0]) }
    fun replace() { if (e.audio != null) { instead = e.audio?.id; sheet = Sheet.MUSIC } else swap() }

    val context = LocalContext.current
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) e.search(it) }
    // What may be seen is searched even without the permission
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { e.search() }
    var known by remember(e) { mutableStateOf(emptySet<String>()) }
    val gone = e.gone
    fun search() { known = known + gone.map { it.id }; if (Finder.allowed(context)) e.search() else ask.launch(Finder.permissions) }
    fun names(l: List<Media>) = l.take(3).joinToString("\n") { it.name } + if (l.size > 3) "\nand ${l.size - 3} more" else ""
    if (gone.any { it.id !in known }) Confirm("Missing media", "Search", { known = known + gone.map { it.id } }, (if (gone.size == 1) "This file was moved or deleted:" else "These files were moved or deleted:") + "\n\n" + names(gone), Color.White, "Not now") { search() }
    else if (e.unfound.isNotEmpty()) Confirm("Not found", "Choose folder", { e.unfound = emptyList() }, names(e.unfound) + "\n\nNothing with the same name and length is in the gallery or the folder you chose. You can look in another folder, or hold a clip and replace it.", Color.White) { folder.launch(null) }

    DisposableEffect(e) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false; e.close() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { e.player.pause(); e.end(); e.save() }
    BackHandler { if (e.panel != null) { focus.clearFocus(); e.open(null) } else if (e.sel != Sel.None) e.select(Sel.None) else close() }

    var bottom by remember { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().imePadding()) { val total = maxHeight; Column {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.AutoMirrored.Rounded.ArrowBackIos, "Back", size = 20.dp, click = close)
            Text(e.project.name, Modifier.weight(1f).clickable { sheet = Sheet.PROJECT }.padding(8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Column(Modifier.clip(CircleShape).background(Tone.Raised).clickable { sheet = Sheet.PROJECT }.padding(horizontal = 14.dp, vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${e.project.width}×${e.project.height}", style = MaterialTheme.typography.labelSmall)
                Text(fpsName(e.project.fps), color = Tone.Dim, style = MaterialTheme.typography.labelSmall)
            }
            Pill("Export", Modifier.padding(start = 8.dp), enabled = e.project.durationUs > 0) { e.player.pause(); sheet = Sheet.EXPORT }
            ActivityButton()
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0C0C0C))) {
            Row {
                Box(Modifier.width(20.dp))
                Preview(e, Modifier.weight(1f).fillMaxHeight())
                Meter(e, Modifier.padding(vertical = 14.dp, horizontal = 5.dp).width(10.dp).fillMaxHeight())
            }
            e.notice?.let { n ->
                LaunchedEffect(n) { delay(2500); e.say(null) }
                Bubble(n.text, Modifier.align(Alignment.BottomCenter).padding(12.dp))
            }
        }
        val lanes = (lanes(e.project.audio).values.maxOrNull() ?: -1) + 1
        val texts = (textRows(e.project.texts).values.maxOrNull() ?: -1) + 1
        val rows = 22 + (if (e.project.marks.isEmpty()) 0 else MARK_ROW) + 72 + minOf(e.project.overlays.size, 2) * 63 + minOf(texts, 3) * 33 + (if (e.project.captions.items.isEmpty()) 0 else 33) + (if (e.caption == null) 0 else 33) + minOf(lanes, 2) * 43 + 10 + if (e.unfolded && e.keyed.isNotEmpty()) minOf(e.keyed.size, 3) * KEY_ROW + 5 else 0
        // The player keeps at least 120 dp, unless the rows alone need the room
        val most = maxOf(rows.dp, total - 52.dp - TRANSPORT - with(LocalDensity.current) { bottom.toDp() } - 120.dp)
        // An open panel needs room itself, so there a taller timeline lasts only as long as the panel
        val panel = e.panel.takeIf { it != Panel.LINES }
        val paneled = panel != null
        // Masks are pulled in the picture, so there it starts out small
        val masking = panel == Panel.MASK
        var extra by remember(paneled, masking) { mutableFloatStateOf(Store.settings.value.timelineExtra.let { if (masking) minOf(it, 110f - rows) else if (paneled) minOf(it, 0f) else it }) }
        var dragging by remember { mutableStateOf(false) }
        // What is being typed should be seen, so the keyboard takes its room from the timeline
        val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val tall = if (typing) 96.dp else (rows + extra).dp.coerceIn(110.dp, most)
        // Styling is about the picture, so there the panel covers the timeline and the player keeps its size
        val styling = panel == Panel.STYLE
        var cover by remember { mutableFloatStateOf(Store.settings.value.styleHeight) }
        val space = maxOf(LEAST_STYLE, total - 52.dp - TRANSPORT - 120.dp)
        // As it was when the panel opened: picking another caption meanwhile changes the rows
        val covered = remember(styling) { maxOf((rows + Store.settings.value.timelineExtra).dp + TOOLS, 330.dp) }
        val covering = (if (cover > 0) cover.dp else covered).coerceIn(LEAST_STYLE, space)
        val height by animateDpAsState(if (styling) 0.dp else tall, if (dragging) snap() else tween(SLIDE_MS))
        val size by rememberUpdatedState(if (styling) Triple(covering, LEAST_STYLE, space) else Triple(tall, 110.dp, most))
        val content by rememberUpdatedState(rows)
        val pull = Modifier.pointerInput(paneled, masking, styling) {
            var at = 0.dp
            fun stop() { dragging = false; if (styling) Store.setSettings { it.copy(styleHeight = cover) } else if (!paneled) Store.setSettings { it.copy(timelineExtra = extra) } }
            detectVerticalDragGestures({ at = size.first; dragging = true }, ::stop, ::stop) { c, by ->
                c.consume()
                at -= by.toDp()
                val now = at.coerceIn(size.second, size.third).value
                if (styling) cover = now else extra = now - content
            }
        }
        Transport(e, !styling, pull)
        // Slides behind the panel in full
        if (height > 0.dp) Box(Modifier.height(height).clipToBounds()) { Timeline(e, Modifier.wrapContentHeight(Alignment.Top, unbounded = true).height(maxOf(height, 96.dp)), ::replace, ::search, ::addMedia) }
        Box(Modifier.onSizeChanged { bottom = it.height }) {
        // Both hang from the top edge, so a panel slides up and down with it
        AnimatedContent(panel to e.sel::class, contentKey = { (p, kind) -> p ?: if (kind == Sel.OfCaption::class) Sel.Captions::class else kind }, transitionSpec = {
            val bars = initialState.first == null && targetState.first == null
            (if (bars) slideInVertically(tween(SLIDE_MS)) { it } else fadeIn(tween(SLIDE_MS / 2))) togetherWith
                (if (bars) slideOutVertically(tween(SLIDE_MS)) { it } else fadeOut(tween(SLIDE_MS))) using SizeTransform { _, _ -> tween(SLIDE_MS) }
        }, label = "panel") { (p, kind) ->
            if (p == null) Tools(e, kind, ::addMedia, ::replace, ::search) { instead = null; sheet = Sheet.MUSIC } else Column((if (p == Panel.STYLE) Modifier.height(covering).clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) else Modifier).fillMaxWidth().background(Tone.Panel).then(if (p == Panel.STYLE) Modifier else Modifier.smooth().padding(bottom = 12.dp))) {
                if (p == Panel.STYLE) Box(pull.fillMaxWidth().height(46.dp).padding(start = 16.dp, end = 4.dp)) {
                    Grip("Resize panel", Color.White, Modifier.align(Alignment.TopCenter).padding(top = 12.dp))
                    if (e.text == null && e.words.isEmpty()) Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) { SyncAll(e.project.captions.syncAll, e::setSync) }
                    IconBtn(Icons.Rounded.Check, "Done", Modifier.align(Alignment.CenterEnd)) { focus.clearFocus(); e.open(null) }
                } else Row(Modifier.fillMaxWidth().height(46.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(p.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    e.track?.let { t -> if (p in listOf(Panel.CROP, Panel.ADJUST, Panel.BLEND, Panel.MASK) && e.project.clipsOf(t).size > 1) SyncAll(e.project.synced(t), e::setVideoSync) }
                    IconBtn(Icons.Rounded.Check, "Done") { focus.clearFocus(); e.open(null) }
                }
                PanelBody(e, p)
            }
        }
        }
    }
        // Only to be seen: taps go through to what is below
        Crossfade(e.stepped, Modifier.align(Alignment.Center), label = "step") { n -> if (n != null) {
            LaunchedEffect(n) { delay(1500); if (e.stepped === n) e.stepped = null }
            Bubble(n.text)
        } }
    }
    if (e.panel == Panel.LINES) LinesSheet(e)
    e.naming?.let { m -> NameDialog("Name", m.name, { e.naming = null }, true) { n -> e.changeMark(m.id) { it.copy(name = n) }; e.end() } }
    when (sheet) {
        Sheet.MUSIC -> MusicSheet({ sheet = null }) { m -> e.addWhenReady(m, instead) }
        Sheet.EXPORT -> { e.end(); ExportSheet(listOf(e.project)) { sheet = null } }
        Sheet.PROJECT -> ProjectSheet(e.project, "Done", { sheet = null }) { p -> e.edit { it.copy(name = p.name, width = p.width, height = p.height, fps = p.fps) } }
        null -> Unit
    }
}

@Composable
private fun SyncAll(on: Boolean, change: (Boolean) -> Unit) {
    Text("Sync all", Modifier.padding(end = 10.dp), color = Tone.Dim, style = MaterialTheme.typography.labelLarge)
    Toggle(on, change = change)
}

private val Panel.title get() = when (this) {
    Panel.CROP -> "Crop"; Panel.ADJUST -> "Adjust"; Panel.VOLUME -> "Volume"; Panel.SPEED -> "Speed"; Panel.VOICE -> "Voice"; Panel.BEATS -> "Beats"; Panel.SLIDE -> "Slide"
    Panel.LEVELS -> "Levels"; Panel.SNAP -> "Snap"; Panel.CAPTIONS -> "Generate"; Panel.LINES -> "Edit Captions"; Panel.STYLE -> "Style"; Panel.TEXT -> "Text"; Panel.BLEND -> "Blend"; Panel.MASK -> "Mask"; Panel.ANIMATE -> "Animate"; Panel.TRANSITION -> "Transition"; Panel.FRAME -> "Frame"
}

private fun timecode(p: Project, us: Long): String {
    val f = p.frameAt(us)
    val s = us / 1_000_000
    // Frames counted from the start of the running second
    val inSecond = f - Math.ceil(s * p.fps - 1e-3).toLong()
    return "%02d:%02d:%02d".format(s / 60, s % 60, inSecond.coerceAtLeast(0))
}

@Composable
private fun Transport(e: Editor, grip: Boolean, modifier: Modifier) {
    val at by e.player.position.collectAsState()
    val playing by e.player.playing.collectAsState()
    Column(modifier.fillMaxWidth().height(TRANSPORT)) {
        // The Style panel has its own
        if (grip) Grip("Resize timeline", Tone.Line, Modifier.align(Alignment.CenterHorizontally).padding(top = 5.dp)) else Box(Modifier.height(9.dp))
        Row(Modifier.weight(1f).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            // Digits differ in width, and the button beside them should not move with them
            Column(Modifier.width(with(LocalDensity.current) { 62.sp.toDp() })) {
            Text(timecode(e.project, at), softWrap = false, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            Text(timecode(e.project, e.project.durationUs), style = MaterialTheme.typography.labelSmall, color = Tone.Dim)
        }
            IconBtn(AddMark, "Add marker", Modifier.width(36.dp), size = 22.dp) { e.addMark() }
        }
        IconBtn(Icons.Rounded.ChevronLeft, "Previous frame") { e.step(-1) }
        IconBtn(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", size = 34.dp) { e.toggle() }
        IconBtn(Icons.Rounded.ChevronRight, "Next frame") { e.step(1) }
        Row(Modifier.weight(1f), Arrangement.End) {
            IconBtn(Icons.AutoMirrored.Rounded.Undo, "Undo", Modifier.width(38.dp), e.canUndo, size = 22.dp) { e.undo() }
            IconBtn(Icons.AutoMirrored.Rounded.Redo, "Redo", Modifier.width(38.dp), e.canRedo, size = 22.dp) { e.redo() }
            val snap = e.project.snap.on
            IconBtn(Magnet, if (snap) "Snapping on" else "Snapping off", Modifier.width(38.dp), tint = if (snap) Tone.Scene else Tone.Dim, size = 22.dp) { e.edit { it.copy(snap = it.snap.copy(on = !snap)) } }
        }
        }
    }
}

/** For a selection of [kind], which may be gone already while the tools slide away. */
@Composable
private fun Tools(e: Editor, kind: KClass<out Sel>, addMedia: (String?) -> Unit, replace: () -> Unit, search: () -> Unit, music: () -> Unit) {
    val jobs by Jobs.running.collectAsState()
    val media by Store.media.collectAsState()
    val s = e.sound
    val making = jobs["captions:${e.project.id}"]
    val context = LocalContext.current
    var lost by remember { mutableStateOf<Media?>(null) }
    val find = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> lost?.let { if (u != null) Music.import(context.applicationContext, u, it.name, it.id) } }
    var clear by remember { mutableStateOf(false) }
    if (clear) Confirm(if (e.sel is Sel.OfTrack) "Delete everything on this track?" else "Delete all captions?", "Delete", { clear = false }) { e.delete() }
    Row(Modifier.padding(vertical = 4.dp).height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        // Stays put while the tools scroll
        if (kind != Sel.None::class) Box(
            Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp).width(28.dp).fillMaxHeight().clip(RoundedCornerShape(10.dp)).background(Tone.Raised).clickable(role = Role.Button) { e.select(Sel.None) },
            Alignment.Center,
        ) { Icon(Icons.Rounded.ChevronLeft, "Deselect", Modifier.size(22.dp)) }
        Scroller(Modifier.weight(1f), gap = 2.dp) {
        when (kind) {
            Sel.OfClip::class, Sel.OfAudio::class -> {
                media[s?.mediaId]?.takeIf { it.deleted }?.let { m ->
                    val song = m.song!!
                    val job = jobs[Music.key(song)]
                    // Songs that came from the phone are nowhere to be downloaded
                    if (Music.id(song) == song.trackId) Tool(Icons.Rounded.FolderOpen, "Find file", badge = job) { lost = m; find.launch(arrayOf("audio/*", "application/ogg")) }
                    else Tool(Icons.Rounded.Download, "Download", badge = job) { Music.download(context.applicationContext, song) }
                }
                if (kind == Sel.OfClip::class && e.missing) {
                    Tool(Icons.Rounded.Search, "Search", enabled = !e.searching, click = search)
                    Tool(Icons.Rounded.Autorenew, "Replace", click = replace)
                }
                Tool(Icons.Rounded.ContentCut, "Split") { e.split() }
                if (kind == Sel.OfClip::class) {
                    if (media[s?.mediaId]?.isImage != true) Tool(Icons.Rounded.SwapHoriz, "Slide") { e.open(Panel.SLIDE) }
                    Tool(Icons.Rounded.Crop, "Crop") { e.open(Panel.CROP) }
                    Tool(Icons.Rounded.Tune, "Adjust") { e.open(Panel.ADJUST) }
                    Tool(Icons.Rounded.Vignette, "Mask", on = e.clip?.masks?.isNotEmpty() == true) { e.open(Panel.MASK) }
                    Tool(Icons.Rounded.Opacity, "Blend") { e.open(Panel.BLEND) }
                } else {
                    Tool(Icons.Rounded.SwapHoriz, "Slide") { e.open(Panel.SLIDE) }
                    Tool(Icons.Rounded.Speed, "Speed") { e.open(Panel.SPEED) }
                    Tool(Icons.Rounded.GraphicEq, "Beats") { e.open(Panel.BEATS) }
                }
                val sound = media[s?.mediaId]?.hasAudio == true
                Tool(Icons.AutoMirrored.Rounded.VolumeUp, "Volume", enabled = sound) { e.open(Panel.VOLUME) }
                Tool(Icons.Rounded.RecordVoiceOver, "Voice", on = s != null && s.part != Part.ALL, enabled = sound, badge = jobs["voice:${s?.mediaId}"]) { e.open(Panel.VOICE) }
                Tool(Rhombus, "Animate", on = e.clip?.move != null || e.item?.keys?.isNotEmpty() == true) { e.open(Panel.ANIMATE) }
                if (kind == Sel.OfClip::class) Tool(Icons.Rounded.AutoAwesomeMotion, "Transition", on = e.clip?.let { it.enter != null || it.leave != null } == true) { e.open(Panel.TRANSITION) }
                Tool(Magnet, "Snap") { e.open(Panel.SNAP) }
                Tool(Icons.Rounded.ContentCopy, "Duplicate") { e.duplicate() }
                Tool(Icons.Rounded.DeleteOutline, "Delete") { e.delete() }
            }
            Sel.OfTrack::class -> {
                val t = e.track.orEmpty()
                val some = e.project.clipsOf(t).isNotEmpty()
                Tool(Icons.Rounded.VideoLibrary, "Add media") { addMedia(t) }
                Tool(Icons.Rounded.Sync, "Sync all", on = e.project.synced(t), enabled = some) { e.setVideoSync(!e.project.synced(t)) }
                Tool(Magnet, "Snap", enabled = some) { e.open(Panel.SNAP) }
                val at = e.project.tracks.indexOfFirst { it.id == t }
                Tool(Icons.Rounded.FlipToFront, "Forward", enabled = at < e.project.tracks.lastIndex) { e.moveTrack(t, at + 1); e.end() }
                Tool(Icons.Rounded.FlipToBack, "Backward", enabled = at > 0) { e.moveTrack(t, at - 1); e.end() }
                Tool(Icons.Rounded.Compress, "Close gaps", enabled = e.project.let { it.closeGaps(t) != it }) { e.closeGaps() }
                Tool(Icons.Rounded.DeleteOutline, "Delete", enabled = some) { clear = true }
            }
            Sel.Captions::class, Sel.OfCaption::class -> {
                Tool(Icons.Rounded.AutoAwesome, "Generate", badge = making) { e.open(Panel.CAPTIONS) }
                Tool(Icons.Rounded.Style, "Style") { e.open(Panel.STYLE) }
                Tool(Icons.Rounded.Edit, "Edit") { e.open(Panel.LINES) }
                Tool(Icons.Rounded.Add, "Add caption", enabled = roomForCaption(e)) { e.addCaption() }
                Tool(Magnet, "Snap") { e.open(Panel.SNAP) }
                Tool(Icons.Rounded.DeleteOutline, "Delete") { if (e.sel == Sel.Captions) clear = true else e.delete() }
            }
            Sel.OfText::class -> {
                val id = e.text?.id.orEmpty()
                Tool(Icons.Rounded.Style, "Style") { e.open(Panel.STYLE) }
                Tool(Icons.Rounded.Edit, "Edit") { e.open(Panel.TEXT) }
                Tool(Rhombus, "Keyframes", on = e.text?.keys?.isNotEmpty() == true) { e.open(Panel.ANIMATE) }
                Tool(Icons.Rounded.FlipToFront, "Forward", enabled = e.project.let { it.reorder(id, 1) !== it }) { e.reorder(1) }
                Tool(Icons.Rounded.FlipToBack, "Backward", enabled = e.project.let { it.reorder(id, -1) !== it }) { e.reorder(-1) }
                Tool(Icons.Rounded.ContentCut, "Split") { e.split() }
                Tool(Magnet, "Snap") { e.open(Panel.SNAP) }
                Tool(Icons.Rounded.ContentCopy, "Duplicate") { e.duplicate() }
                Tool(Icons.Rounded.DeleteOutline, "Delete") { e.delete() }
            }
            Sel.OfMark::class -> {
                Tool(Icons.Rounded.Edit, "Rename") { e.naming = e.mark }
                Tool(Icons.Rounded.SkipPrevious, "Previous", enabled = e.markBeside(-1) != null) { e.goToMark(-1) }
                Tool(Icons.Rounded.SkipNext, "Next", enabled = e.markBeside(1) != null) { e.goToMark(1) }
                Tool(Icons.Rounded.DeleteOutline, "Delete") { e.delete() }
            }
            Sel.OfJoin::class -> {
                Tool(Icons.Rounded.AutoAwesomeMotion, "Transition", on = e.join?.second?.join != null) { e.open(Panel.TRANSITION) }
                Tool(Icons.Rounded.DeleteOutline, "Delete", enabled = e.join?.second?.join != null) { e.delete() }
            }
            else -> {
                Tool(Icons.Rounded.VideoLibrary, "Media") { addMedia(MAIN) }
                Tool(Icons.Rounded.PictureInPicture, "Overlay") { addMedia(null) }
                Tool(Icons.Rounded.MusicNote, "Music", badge = jobs.values.firstOrNull { it.key.startsWith("song:") }, click = music)
                Tool(Icons.Rounded.ClosedCaption, "Captions", badge = making) { if (e.project.captions.items.isEmpty()) e.open(Panel.CAPTIONS) else e.select(Sel.Captions) }
                Tool(Icons.Rounded.TextFields, "Add text") { e.addText() }
                Tool(Icons.Rounded.ContentCut, "Split", enabled = e.project.durationUs > 0) { e.split() }
                Tool(Icons.Rounded.FilterFrames, "Frame", on = e.project.frame.kind != FrameKind.NONE) { e.open(Panel.FRAME) }
                Tool(Icons.Rounded.Equalizer, "Levels", enabled = e.project.durationUs > 0) { e.open(Panel.LEVELS) }
            }
        }
        }
    }
}

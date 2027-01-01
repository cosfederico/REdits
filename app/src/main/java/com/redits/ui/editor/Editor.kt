package com.redits.ui.editor

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.redits.audio.Loudness
import com.redits.audio.Mixer
import com.redits.audio.levelGains
import com.redits.caption.CaptionPainter
import com.redits.data.Finder
import com.redits.data.Importer
import com.redits.data.findBeats
import com.redits.data.Store
import com.redits.data.Strip
import com.redits.data.writeWave
import com.redits.engine.Player
import com.redits.ml.Models
import com.redits.ml.Transcriber
import com.redits.ml.VoiceIsolator
import com.redits.model.*
import com.redits.ui.clock
import com.redits.work.Jobs
import com.redits.work.Lane
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

sealed interface Sel {
    data object None : Sel
    /** The captions as a whole. */
    data object Captions : Sel
    data class OfClip(val id: String) : Sel
    /** A video track as a whole, [MAIN] or an overlay. */
    data class OfTrack(val id: String) : Sel
    /** The cut between the clip [id] and the one before it. */
    data class OfJoin(val id: String) : Sel
    data class OfAudio(val id: String) : Sel
    data class OfMark(val id: String) : Sel
    /** A text, or some of its words. */
    sealed interface OfWords : Sel { val id: String; val words: Set<String> }
    data class OfCaption(override val id: String, override val words: Set<String> = emptySet()) : OfWords
    data class OfText(override val id: String, override val words: Set<String> = emptySet()) : OfWords
}

/** Shares the menu of the captions. */
val Sel.ofCaptions: Boolean get() = this == Sel.Captions || this is Sel.OfCaption

enum class Panel { CROP, ADJUST, VOLUME, SPEED, VOICE, BEATS, SLIDE, LEVELS, SNAP, CAPTIONS, LINES, STYLE, TEXT, BLEND, MASK, ANIMATE, TRANSITION, FRAME }
/** Pages of the Style panel. [word] is false for what only makes sense for a text as a whole. */
enum class Page(val label: String, val word: Boolean = true) { TEMPLATES("Templates"), TEXT("Text"), LOOK("Look"), HIGHLIGHT("Highlight", false), MOTION("Animate", false) }
/** Smallest side of an area, as a fraction of the canvas. */
const val MIN_AREA = 0.06f

enum class Listen(val label: String) { VIDEO("Video"), MUSIC("Music"), ALL("All") }

/** What captions are written from. Of songs it is the isolated voice, whatever part of them plays; alone they are also heard at full volume. */
fun Project.heard(from: Listen): Project = when (from) {
    Listen.VIDEO -> copy(audio = emptyList(), videoMuted = false)
    Listen.MUSIC -> eachClip { it.copy(muted = true) }.copy(audio = audio.map { it.copy(voiceOnly = false, stem = Part.VOICE, voiceDb = 0f, gainDb = 0f, fadeInUs = 0, fadeOutUs = 0, keys = it.keys - SOUND_DIALS) })
    Listen.ALL -> copy(audio = audio.map { it.copy(voiceOnly = false, stem = Part.VOICE, voiceDb = 0f, keys = it.keys - VOICE) })
}

/** State and actions of one open project. Main thread only. */
class Editor(private val context: Context, saved: Project) {
    private val start = saved.tidy()
    private val scope: CoroutineScope = MainScope()
    var project by mutableStateOf(start); private set
    var sel by mutableStateOf<Sel>(Sel.None); private set
    var panel by mutableStateOf<Panel?>(null); private set
    var zoom by mutableFloatStateOf(60f)
    var page by mutableStateOf(Page.TEXT)
    /** Whether the list of captions highlights words instead of editing them. */
    var marking by mutableStateOf(false)
    /** Pixel ratio the crop tool is locked to, null for free. */
    var cropRatio by mutableStateOf<Float?>(null)
    /** The mask chosen in the panel. */
    var maskId by mutableStateOf<String?>(null)
    var version by mutableLongStateOf(0); private set
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    var loudness by mutableStateOf<Map<String, Loudness>>(emptyMap()); private set

    val player = Player(context, start).also { it.loop = Store.settings.value.loop }
    val strips = mutableStateMapOf<String, Strip>()
    val waves = mutableStateMapOf<String, ByteArray>()
    val markers by derivedStateOf { version; project.markers(Store.media.value) }

    /** The project before or after a change, and what that was. */
    private class Step(val project: Project, val name: String)
    private val past = ArrayDeque<Step>()
    private val future = ArrayDeque<Step>()
    private var before: Project? = null
    private var saving: Job? = null
    /** Songs on their way, with the one in the timeline they are for if there is one. */
    private val waiting = mutableMapOf<String, String?>()
    private val tried = mutableSetOf<Pair<String, Span>>()
    /** Songs whose music was looked at for beats, and how old their voice was. */
    private val detected = mutableMapOf<String, Long>()
    private var voices = emptyMap<String, List<Span>>()
    /** The files that [strips] and [waves] were made from. */
    private var files = emptyMap<String, String?>()

    /** Follows the playhead, for whatever has to be composed again when that moves. */
    private var head by mutableLongStateOf(0)
    /** Whether the keyframes of the selected item have rows of their own in the timeline. */
    var unfolded by mutableStateOf(true)
    /** The chosen keyframe: its property and its time. */
    var key by mutableStateOf<Pair<String, Long>?>(null)

    val clip: Clip? get() = (sel as? Sel.OfClip)?.let { s -> project.allClips.find { it.id == s.id } }
    /** The selected items as they are at the playhead. */
    val clipNow: Clip? get() = clip?.let { if (it.keys.isEmpty()) it else { head; it.at(spot(it)) } }
    val textNow: TextLayer? get() = text?.let { if (it.keys.isEmpty()) it else { head; it.at(spot(it)) } }
    val soundNow: Sound? get() = clipNow ?: audio?.let { if (it.keys.isEmpty()) it else { head; it.at(spot(it)) } }
    /** The selected item when it is one that can have keyframes. */
    val item: Keyed<*>? get() = clip ?: audio ?: text
    /** Its properties that have some, as they are listed in the timeline. */
    val keyed: List<Dial<*>> get() = item?.let { i -> i.dials.filter { it.id in i.keys } }.orEmpty()
    /** The playhead, or the end of [t] next to it. */
    fun spot(t: Timed): Long = now.coerceIn(t.startUs, t.endUs)
    private val touch: Long get() = project.frameUs / 2
    /** The clips on both sides of the selected cut. */
    val join: Pair<Clip, Clip>? get() = (sel as? Sel.OfJoin)?.let { s -> project.trackOf(s.id)?.let(project::clipsOf)?.zipWithNext()?.find { (a, b) -> b.id == s.id && touches(a, b) } }
    val mask: Mask? get() = clipNow?.masks?.let { l -> l.find { it.id == maskId } ?: l.lastOrNull() }
    /** The selected video track, or the one of the selected clip. */
    val track: String? get() = (sel as? Sel.OfTrack)?.id ?: (clip ?: join?.second)?.let { project.trackOf(it.id) }
    val audio: AudioClip? get() = (sel as? Sel.OfAudio)?.let { s -> project.audio.find { it.id == s.id } }
    val caption: Caption? get() = (sel as? Sel.OfCaption)?.let { s -> project.captions.items.find { it.id == s.id } }
    val text: TextLayer? get() = (sel as? Sel.OfText)?.let { s -> project.texts.find { it.id == s.id } }
    /** Chosen words of the selected text. */
    val words: List<Word> get() = (sel as? Sel.OfWords)?.words.orEmpty().let { ids -> if (ids.isEmpty()) emptyList() else (caption?.words ?: text?.words).orEmpty().filter { it.id in ids } }
    /** The chosen word when it is only one. */
    val word: Word? get() = words.singleOrNull()
    val sound: Sound? get() = clip ?: audio
    val mark: Mark? get() = (sel as? Sel.OfMark)?.let { s -> project.marks.find { it.id == s.id } }
    /** The marker that is being given a name. */
    var naming by mutableStateOf<Mark?>(null)
    val now: Long get() = project.toFrame(player.position.value)
    val style: CaptionStyle get() = words.firstOrNull().let { w -> textNow?.let { w?.style ?: it.style } ?: project.captions.let { t -> caption?.let { c -> w?.let { t.styleOf(c, it) } ?: t.styleOf(c) } ?: t.style } }

    init {
        current = this
        project.mediaIds().forEach { id -> Store.media.value[id]?.let { Importer.analyse(context, it) } }
        // Analysis results arrive while editing
        scope.launch { Store.media.collect { refresh() } }
        scope.launch { Jobs.running.collect { refresh() } }
        scope.launch { player.playing.collect { push() } }
        scope.launch { player.position.collect { head = it } }
    }

    private suspend fun refresh() {
        val media = Store.media.value
        waiting.filter { media[it.key]?.deleted == false }.forEach { (id, at) -> waiting -= id; if (at == null) addAudio(media.getValue(id)) else swapAudio(at, media.getValue(id)) }
        val ids = project.mediaIds()
        // The isolated waveform changes with every part that is added
        val now = ids.associateWith { media[it]?.voice.orEmpty() }
        now.filter { (id, v) -> v != voices[id] }.keys.forEach { waves.remove("$it/voice"); waves.remove("$it/rest") }
        voices = now
        // Another file in the place of a missing one has other pictures and sounds
        val from = ids.associateWith { media[it]?.uri }
        files.filter { (id, uri) -> id in from && from[id] != uri }.keys.forEach { id -> strips.remove(id); listOf(id, "$id/voice", "$id/rest").forEach(waves::remove) }
        files = from
        withContext(Dispatchers.IO) {
            ids.flatMap { id ->
                // Voices isolated before 2.2 came without it
                if (Store.mediaFile(id, "voice.bin").isFile && !Store.mediaFile(id, "rest.bin").isFile && Store.mediaFile(id, "audio.pcm").length() == Store.mediaFile(id, "voice.pcm").length()) writeWave(id, "audio.pcm", "rest.bin", minus = "voice.pcm")
                listOf("wave.bin" to id, "voice.bin" to "$id/voice", "rest.bin" to "$id/rest").filter { (_, k) -> k !in waves }
                    .mapNotNull { (f, k) -> Store.mediaFile(id, f).takeIf { it.isFile }?.let { k to it.readBytes() } }
            } to ids.filter { it !in strips }.mapNotNull { id -> Strip.open(id)?.let { id to it } }
        }.let { (w, s) ->
            // The file may have been replaced while the old one was read
            fun current(id: String) = files[id] == from[id]
            w.forEach { (k, v) -> if (current(k.substringBefore('/'))) waves[k] = v }; s.forEach { (k, v) -> if (current(k)) strips[k] = v }
        }
        version++
        player.redraw()
        extendVoice()
    }

    // ---- Editing

    private fun set(p: Project) {
        project = p
        // Selections of removed things go away, and panels about them
        val some = p.captions.items.isNotEmpty()
        val lost = when (val s = sel) { Sel.None -> false; is Sel.OfTrack -> s.id != MAIN && p.overlays.none { it.id == s.id }; is Sel.OfJoin -> join == null; else -> clip == null && audio == null && caption == null && text == null && mark == null }
        if (lost) {
            sel = if (some && sel.ofCaptions) Sel.Captions else Sel.None
            if (sel == Sel.None && panel !in listOf(Panel.LEVELS, Panel.CAPTIONS, Panel.LINES, Panel.FRAME)) panel = null
        }
        // They were just made in there
        if (some && sel == Sel.None && panel == Panel.CAPTIONS) sel = Sel.Captions
        push()
        if (player.position.value > p.durationUs) player.seek(p.durationUs)
        saving?.cancel()
        saving = scope.launch { delay(400); withContext(Dispatchers.IO) { Store.save(project) } }
    }

    /** What the player shows. Words being styled are there even before their time, until playback starts. */
    val shown: Project get() = if (panel != Panel.STYLE || words.isEmpty() || player.playing.value) project
        else text?.let { t -> project.text(t.id) { it.copy(style = it.style.copy(reveal = Reveal.ALL)) } }
            ?: project.track { t -> t.edit(caption!!.id) { it.copy(style = t.styleOf(it).copy(reveal = Reveal.ALL)) } }

    private fun push() = player.update(shown, if (panel == Panel.CROP) clip?.id else null)

    /** One undoable change. The [name] is only needed where [change] could not tell what it was. */
    fun edit(name: String? = null, f: (Project) -> Project) { live(f); end(name) }

    /** A step of a continuous change; [end] turns all of them into one undo entry. */
    fun live(f: (Project) -> Project) {
        if (before == null) before = project
        val next = f(project)
        if (next != project) set(next)
    }

    fun end(name: String? = null) {
        val b = before ?: return
        before = null
        project.tidy().let { if (it != project) set(it) }
        if (b == project) return
        past += Step(b, name ?: change(b, project))
        if (past.size > 200) past.removeFirst()
        future.clear()
        project = project.copy(modifiedAt = System.currentTimeMillis())
        marks()
        extendVoice()
    }

    private fun marks() { canUndo = past.isNotEmpty(); canRedo = future.isNotEmpty() }
    fun undo() { end(); past.removeLastOrNull()?.let { future += Step(project, it.name); set(it.project); marks(); stepped = Notice("Undo: ${it.name}") } }
    fun redo() { future.removeLastOrNull()?.let { past += Step(project, it.name); set(it.project); marks(); stepped = Notice("Redo: ${it.name}") } }

    /** What was just undone or done again. */
    var stepped by mutableStateOf<Notice?>(null)

    fun select(s: Sel) {
        if (s == sel) return
        val same = s::class == sel::class || s.ofCaptions && sel.ofCaptions
        sel = s
        key = null
        // The text list selects the caption being typed in
        if (!same && !(panel == Panel.LINES && s.ofCaptions)) panel = null
        // There is no other part of an image to show
        if (panel == Panel.SLIDE && Store.media.value[clip?.mediaId]?.isImage == true) panel = null
        push()
    }

    fun open(p: Panel?) {
        if (p != panel) { page = Page.TEXT; marking = false }
        panel = p
        if (panel == Panel.LEVELS) measure()
        // Masks are worked on in the picture, so it has to be there
        if (panel == Panel.MASK) clip?.let { c -> project.placed().first { it.clip.id == c.id } }?.let { if (minOf(now, project.durationUs - 1) !in it) player.seek(it.startUs) }
        push()
    }

    fun save() { saving?.cancel(); Store.save(project) }
    fun close() {
        if (current === this) current = null
        end(); save(); player.close(); scope.cancel()
    }

    private companion object {
        var current: Editor? = null

        /** Hands the result of a long job to the open editor, or to the saved project when it was closed meanwhile. */
        fun deliver(projectId: String, name: String, f: (Project) -> Project) {
            val open = current?.takeIf { it.project.id == projectId }
            if (open != null) open.edit(name, f)
            else Store.project(projectId)?.let { Store.save(f(it)) }
        }
    }

    // ---- Transport

    fun step(frames: Int) {
        player.pause()
        val f = project.frameAt(player.position.value) + frames
        player.seek(project.frameToUs(f.coerceIn(0, project.frameCount)))
    }

    fun toggle() = if (player.playing.value) player.pause() else player.play()

    // ---- Clips

    /** Adds videos and images to a track at the playhead, or without [track] to a new one in front of the others. */
    fun addMedia(uris: List<Uri>, track: String?) = scope.launch {
        val new = withContext(Dispatchers.IO) {
            uris.mapNotNull { u -> runCatching { Importer.media(context, u) }.onFailure { Jobs.fail(it.message ?: "Cannot open file") }.getOrNull() }
        }
        if (new.isEmpty()) return@launch
        // Smaller than the canvas, or it would look as if the main video was gone
        val clips = new.map { m -> (if (m.isImage) Clip(mediaId = m.id, inUs = IMAGE_US / 2, outUs = IMAGE_US / 2 + Store.settings.value.imageMs * 1000L) else Clip(mediaId = m.id, inUs = 0, outUs = m.durationUs)).let { if (track == MAIN) it.copy(fill = Store.settings.value.fillFrame) else it.copy(scale = .6f) } }
        val at = if (track == null && now >= project.durationUs - project.frameUs) 0L else now
        val over = track ?: VideoTrack().let { t -> edit { it.copy(overlays = it.overlays + t.copy(clips = emptyList())).addTo(t.id, clips, at) }; t.id }
        if (track != null) edit { it.addTo(over, clips, at) } else select(Sel.OfClip(clips[0].id))
        refresh()
    }

    /** Files of this project that are not where they were. */
    val gone: List<Media> get() { version; return project.mediaIds().mapNotNull { Store.media.value[it] }.filter { it.lost } }
    /** Whether the file of the selected clip is one of them. */
    val missing: Boolean get() = gone.any { it.id == clip?.mediaId }
    var searching by mutableStateOf(false); private set
    /** What the last search did not find. */
    var unfound by mutableStateOf<List<Media>>(emptyList())

    /** Looks for all missing files, in the gallery or in a [folder]. */
    fun search(folder: Uri? = null) {
        val all = gone
        if (searching || all.isEmpty()) return
        searching = true
        say("Searching")
        scope.launch {
            try { unfound = Finder.find(context, all, folder, true) } finally { searching = false }
            say(if (unfound.isNotEmpty()) null else if (all.size == 1) "Found ${all[0].name}" else "Found ${all.size} files")
        }
    }

    /** Puts another file in the place of the selected clip. When it is the one that was missing, all clips made from it are back. */
    fun replace(uri: Uri) {
        val c = clip ?: return
        val old = Store.media.value[c.mediaId]
        scope.launch {
            val new = withContext(Dispatchers.IO) {
                if (old?.lost == true && Finder.relink(context, old, uri)) null
                else runCatching { Importer.media(context, uri) }.onFailure { Jobs.fail(it.message ?: "Cannot open file") }.getOrNull() ?: return@withContext old
            }
            if (new == null) say("Found ${old?.name}")
            else if (new.id != c.mediaId) edit("Replace clip") { p -> p.eachClip { if (it.id == c.id) it.over(new, old) else it } }
            refresh()
        }
    }

    /** Marks the playhead, or selects the marker that is there already. */
    fun addMark() {
        val at = now
        val there = project.marks.find { abs(it.us - at) <= touch }
        if (there != null) select(Sel.OfMark(there.id)) else edit { it.copy(marks = it.marks + Mark(us = at)) }
    }
    /** The marker [by] places after the selected one. */
    fun markBeside(by: Int): Mark? = project.marks.sortedBy { it.us }.let { l -> l.indexOfFirst { it.id == mark?.id }.takeIf { it >= 0 }?.let { l.getOrNull(it + by) } }
    /** Selects that one and takes the playhead there. */
    fun goToMark(by: Int) { val m = markBeside(by) ?: return; player.pause(); player.seek(m.us.coerceAtMost(project.durationUs)); select(Sel.OfMark(m.id)) }
    fun changeMark(id: String, f: (Mark) -> Mark) = live { p -> p.copy(marks = p.marks.map { if (it.id == id) f(it) else it }) }

    /** Clips moved from this project to [new]; the captions of their videos go along if they should. */
    private fun Project.follow(new: Project) = if (Store.settings.value.captionsFollow) following(new) else new

    /** Changes place or part of a clip. Works from the state before the drag, so captions cut off on the way return when dragging back. */
    fun changeClip(id: String, f: (Clip) -> Clip) {
        val base = before ?: project
        live { base.trackOf(id)?.let { t -> base.follow(base.onTrack(t) { l -> l.map { if (it.id == id) f(it) else it } }) } ?: base }
    }

    fun setVideoSync(on: Boolean) { val t = track ?: return; edit { it.syncVideo(t, on, clip?.id) } }
    fun reorderTrack(by: Int) { val t = track ?: return; edit { it.reorderTrack(t, by) } }

    /** Like [changeClip], for a clip on its way to a place in any track. */
    fun moveClip(id: String, to: String, us: Long) { val base = before ?: project; live { base.follow(base.moveClip(id, to, us)) } }
    /** Puts the selected track at the place [to] from the back. Works from the state before the drag as well. */
    fun moveTrack(id: String, to: Int) {
        val base = before ?: project
        val new = base.moveTrack(id, to)
        live { new }
        sel = Sel.OfTrack(new.tracks[to].id)
    }
    fun closeGaps() { val t = track ?: return; edit("Close gaps") { it.follow(it.closeGaps(t)) } }

    /** Changes the look of the selected clip, and of its whole track when that is synced. What has keyframes changes at the playhead. */
    fun updateClip(f: (Clip) -> Clip) { val id = clip?.id ?: return; live { p -> p.restyleClip(id) { it.tuned(spot(it), touch, f) } } }
    /** Changes one clip and never the others of its track. */
    fun updateOnly(id: String, f: (Clip) -> Clip) = live { p -> p.eachClip { if (it.id == id) f(it) else it } }

    // ---- Keyframes

    private interface Op { fun <T : Keyed<T>> on(t: T): T }
    private fun rekey(op: Op) {
        val base = before ?: project
        val id = when (val s = sel) { is Sel.OfClip -> s.id; is Sel.OfAudio -> s.id; is Sel.OfText -> s.id; else -> return }
        live { if (clip != null) base.restyleClip(id) { op.on(it) } else base.copy(audio = base.audio.map { if (it.id == id) op.on(it) else it }, texts = base.texts.map { if (it.id == id) op.on(it) else it }) }
    }
    /** Sets a keyframe at the playhead, or takes away the one there. */
    fun toggleKey(id: String) { val i = item ?: return; val us = spot(i); rekey(object : Op { override fun <T : Keyed<T>> on(t: T) = t.toggleKey(id, us - i.originUs + t.originUs, touch) }); end() }
    fun hasKey(id: String): Boolean { head; return item?.let { i -> i.keys[id]?.near(spot(i) - i.originUs, touch) } != null }
    val keyNow: Key? get() = key?.let { (id, us) -> item?.keys?.get(id)?.find { it.us == us } }
    fun deleteKey() { val (id, us) = key ?: return; rekey(object : Op { override fun <T : Keyed<T>> on(t: T) = if (t.keys[id].orEmpty().any { it.us == us }) t.toggleKey(id, us + t.originUs, 0) else t }); key = null; end() }
    fun easeKey(ease: Ease) { val (id, us) = key ?: return; rekey(object : Op { override fun <T : Keyed<T>> on(t: T) = t.easeKey(id, us, ease) }); end() }
    /** A step of dragging a keyframe that was at [from]. */
    fun moveKey(id: String, from: Long, to: Long) { rekey(object : Op { override fun <T : Keyed<T>> on(t: T) = t.moveKey(id, from, to, touch) }); key = id to to }
    /** Goes to the keyframe before (-1) or after (1) the playhead. */
    fun skipKey(by: Int) {
        val l = item?.keyTimes ?: return
        (if (by > 0) l.firstOrNull { it > now + touch } else l.lastOrNull { it < now - touch })?.let { player.pause(); player.seek(it); key = null }
    }

    /** Turns the chosen mask into what [make] gives, or adds one when there is none or a [new] one is wanted. */
    fun makeMask(new: Boolean = false, make: (Mask) -> Mask) {
        val c = clip ?: return
        val old = mask.takeIf { !new }
        val m = make(Mask(old?.id ?: newId(), x = (c.crop.left + c.crop.right) / 2, y = (c.crop.top + c.crop.bottom) / 2, mode = old?.mode ?: MaskMode.ADD, invert = old?.invert ?: false, zeroUs = c.inUs))
        // Another pattern has other properties
        updateClip { q -> q.copy(masks = if (old == null) q.masks.with(m) else q.masks.map { if (it.id == m.id) m else it }, keys = q.keys.filterKeys { !it.startsWith(maskDial(m.id, "")) }) }; end()
        maskId = m.id
    }

    /** Masks the clip with a file from the phone. */
    fun maskWith(uri: Uri) = scope.launch {
        val m = withContext(Dispatchers.IO) { runCatching { Importer.media(context, uri) }.onFailure { Jobs.fail(it.message ?: "Cannot open file") }.getOrNull() } ?: return@launch
        matte { it.copy(from = MatteFrom.MEDIA, mediaId = m.id) }
        refresh()
    }

    /** Changes the picture the chosen mask works with. */
    fun matte(f: (Matte) -> Matte) {
        if (mask?.matte == null) makeMask(true) { it.copy(matte = f(Matte()), width = 1f, height = 1f, feather = 1f) }
        else { updateMask { m -> m.copy(matte = f(m.matte!!)) }; end() }
    }

    /** In the middle of what shows of the clip, a little aside from the masks already there. */
    fun addMask(shape: MaskShape) {
        val c = clip ?: return
        val m = Store.media.value[c.mediaId] ?: return
        val w = m.displayWidth.toFloat(); val h = m.displayHeight.toFloat()
        val side = .6f * minOf(c.crop.width * w, c.crop.height * h) / minOf(w, h)
        val off = .06f * (c.masks.size % 5)
        makeMask(true) { it.copy(shape = shape, x = c.crop.left + c.crop.width * (.5f + off), y = c.crop.top + c.crop.height * (.5f + off), width = side, height = side) }
    }
    fun updateMask(f: (Mask) -> Mask) { val id = mask?.id ?: return; updateClip { c -> c.copy(masks = c.masks.map { if (it.id == id) f(it) else it }) } }
    fun removeMask() { val id = mask?.id ?: return; updateClip { c -> c.copy(masks = c.masks.filter { it.id != id }, keys = c.keys.filterKeys { !it.startsWith(maskDial(id, "")) }) }; end() }
    fun reorderMask(by: Int) { val id = mask?.id ?: return; maskId = id; updateClip { it.copy(masks = it.masks.moved(id, by)) }; end() }

    fun updateAudio(f: (AudioClip) -> AudioClip) { val id = audio?.id ?: return; live { p -> p.copy(audio = p.audio.map { if (it.id == id) f(it) else it }) } }

    fun split() {
        val t = now
        when (val s = sel) {
            is Sel.OfAudio -> edit("Split song") { it.splitAudio(s.id, t) }
            is Sel.OfCaption -> splitCaption()
            is Sel.OfText -> edit("Split text") { it.splitText(s.id, t) }
            is Sel.OfClip -> edit("Split clip") { it.splitClip(s.id, t) }
            Sel.None, Sel.Captions, is Sel.OfTrack, is Sel.OfJoin, is Sel.OfMark -> project.splitAll(t).let { new -> if (new == project) say("Nothing to split here") else edit("Split everything") { new } }
        }
    }

    /** Puts a copy behind the selected item, in the same row, and selects it. */
    fun duplicate() {
        val p = project
        val (from, at, new) = when (val s = sel) {
            is Sel.OfClip -> clip!!.let { old -> val (q, c) = p.duplicate(old); edit("Duplicate clip") { q }; Triple(old.endUs, c.startUs, Sel.OfClip(c.id)) }
            is Sel.OfAudio -> audio!!.let { a -> val (q, c) = p.duplicate(a); edit("Duplicate song") { q }; Triple(a.endUs, c.startUs, Sel.OfAudio(c.id)) }
            is Sel.OfText -> text!!.let { t -> val (q, c) = p.duplicate(t); edit("Duplicate text") { q }; Triple(t.endUs, c.startUs, Sel.OfText(c.id)) }
            is Sel.OfCaption -> caption!!.let { o -> val (q, c) = p.duplicate(o) ?: return say("No room for a copy"); edit("Duplicate caption") { q }; Triple(o.endUs, c.startUs, Sel.OfCaption(c.id)) }
            Sel.Captions, Sel.None, is Sel.OfTrack, is Sel.OfJoin, is Sel.OfMark -> return
        }
        select(new)
        // It may be far out of sight
        if (at > from) say("Copied to ${clock(at)}")
    }

    fun delete() = edit { p ->
        when (val s = sel) {
            is Sel.OfClip -> p.follow(p.onTrack(track!!) { l -> l.filter { it.id != s.id } })
            is Sel.OfTrack -> p.follow(if (s.id == MAIN) p.copy(clips = emptyList()) else p.copy(overlays = p.overlays.filter { it.id != s.id }))
            is Sel.OfAudio -> p.copy(audio = p.audio.filter { it.id != s.id })
            is Sel.OfCaption -> p.copy(captions = p.captions.let { t ->
                val c = caption
                if (words.isNotEmpty() && c != null && c.words.size > words.size) t.edit(s.id) { it.copy(words = it.words.filter { w -> w.id !in s.words }) }
                else t.copy(items = t.items.filter { it.id != s.id })
            })
            is Sel.OfText -> p.copy(texts = p.texts.filter { it.id != s.id })
            is Sel.OfMark -> p.copy(marks = p.marks.filter { it.id != s.id })
            Sel.Captions -> p.copy(captions = p.captions.copy(items = emptyList()))
            is Sel.OfJoin -> p.eachClip { if (it.id == s.id) it.copy(join = null) else it }
            Sel.None -> p
        }
    }

    // ---- Sound

    /** Adds a song at the playhead, or at the start when that is at the very end. Over the video it is cut to the end of the video. */
    fun addAudio(m: Media) = edit { p ->
        val start = now.takeIf { it < p.durationUs - p.frameUs } ?: 0L
        val length = if (start >= p.clipsUs - p.frameUs) m.durationUs else minOf(m.durationUs, p.clipsUs - start)
        AudioClip(mediaId = m.id, startUs = start, inUs = 0, outUs = length, sensitivity = Store.settings.value.beatSensitivity).let {
            sel = Sel.OfAudio(it.id)
            p.copy(audio = p.audio + it)
        }
    }

    /** Plays [m] from its start where the song [id] is. */
    private fun swapAudio(id: String, m: Media) = edit("Replace song") { p ->
        p.copy(audio = p.audio.map { a -> if (a.id != id) a else a.copy(mediaId = m.id, inUs = 0, outUs = minOf(a.durationUs, a.fromFile(m.durationUs)), keys = a.keys.shifted(-a.inUs)) })
    }

    /** Adds a song as soon as it is there, or puts it in the place of [instead]. */
    fun addWhenReady(mediaId: String, instead: String? = null) { waiting[mediaId] = instead; scope.launch { refresh() } }

    /** Waveform of what is heard of a sound. */
    fun wave(s: Sound): ByteArray? = when (s.part) {
        Part.ALL -> if (!s.split || VOICE in s.keys || REST in s.keys || !Store.isolated(s)) null else if (s.restDb <= OFF_DB) waves["${s.mediaId}/voice"] else if (s.voiceDb <= OFF_DB) waves["${s.mediaId}/rest"] else null
        Part.VOICE -> waves["${s.mediaId}/voice"]
        Part.REST -> waves["${s.mediaId}/rest"].takeIf { Store.isolated(s) }
    } ?: waves[s.mediaId]

    /** With an [id] the volume changes as a whole, else at the playhead when it has keyframes. */
    fun setSound(gain: Float? = null, muted: Boolean? = null, part: Part? = null, id: String? = null) = if (gain != null) live { p ->
        val one = id ?: sound?.id
        p.eachClip { c -> if (c.id != one) c else if (id != null) c.leveled(gain) else c.tuned(spot(c), touch) { it.copy(gainDb = gain) } }
            .copy(audio = p.audio.map { a -> if (a.id != one) a else if (id != null) a.leveled(gain) else a.tuned(spot(a), touch) { it.copy(gainDb = gain) } })
    } else flags(muted, part, id ?: sound?.id)

    private fun flags(muted: Boolean?, part: Part?, id: String?) = live { p ->
        p.eachClip { if (it.id == id) it.copy(muted = muted ?: it.muted, voiceOnly = part == null && it.voiceOnly, stem = part ?: it.stem) else it }.copy(
            audio = p.audio.map { if (it.id == id) it.copy(muted = muted ?: it.muted, voiceOnly = part == null && it.voiceOnly, stem = part ?: it.stem) else it },
        )
    }

    /**
     * Level of the [voice] or of the rest of a sound: as a [whole], else at the playhead when it has keyframes. A part that was
     * left out comes back with it, and the one that was heard alone keeps its level.
     */
    fun setLevel(s: Sound, voice: Boolean, db: Float, whole: Boolean = false) {
        val part = if (s.part != (if (voice) Part.REST else Part.VOICE)) s.part else if (db <= OFF_DB) return else Part.ALL
        fun keys(k: Map<String, List<Key>>, was: Float) = k.louder(db - was, if (voice) VOICE else REST)
        fun clip(c: Clip) = c.copy(voiceOnly = false, stem = part, voiceDb = if (voice) db else c.voiceDb, restDb = if (voice) c.restDb else db)
        fun song(a: AudioClip) = a.copy(voiceOnly = false, stem = part, voiceDb = if (voice) db else a.voiceDb, restDb = if (voice) a.restDb else db)
        live { p ->
            p.eachClip { c -> if (c.id != s.id) c else if (whole) clip(c).copy(keys = keys(c.keys, if (voice) c.voiceDb else c.restDb)) else c.tuned(spot(c), touch, ::clip) }
                .copy(audio = p.audio.map { a -> if (a.id != s.id) a else if (whole) song(a).copy(keys = keys(a.keys, if (voice) a.voiceDb else a.restDb)) else a.tuned(spot(a), touch, ::song) })
        }
    }

    private fun levels(id: String, part: Part, voice: Float, rest: Float) = live { p ->
        fun keys(k: Map<String, List<Key>>) = if (part == Part.ALL) k - VOICE - REST else k
        p.eachClip { if (it.id == id) it.copy(voiceOnly = false, stem = part, voiceDb = voice, restDb = rest, keys = keys(it.keys)) else it }
            .copy(audio = p.audio.map { if (it.id == id) it.copy(voiceOnly = false, stem = part, voiceDb = voice, restDb = rest, keys = keys(it.keys)) else it })
    }

    /** Isolates the voice of the selected sound without changing what plays. */
    fun splitVoice() { sound?.let { s -> isolate(s.mediaId, Store.media.value[s.mediaId]?.voice.orEmpty().missing(wanted(s))) } }

    private fun wanted(s: Sound): Span {
        val whole = Store.media.value[s.mediaId]?.durationUs ?: s.outUs
        return if (Store.settings.value.voiceCutOnly) s.heard else Span(0, whole)
    }

    /** Plays only a part of the selected sound, isolating the voice where that is still missing. [redo] runs again with the chosen model. */
    fun play(part: Part, redo: Boolean = false) {
        val s = sound ?: return
        if (!redo) {
            // The original is as it was recorded, and a part that was turned off comes back when it is chosen
            fun on(db: Float) = if (part == Part.ALL || db <= OFF_DB) 0f else db
            levels(s.id, part, on(s.voiceDb), on(s.restDb)); end()
            if (part == Part.ALL) return
        }
        val have = Store.media.value[s.mediaId]?.voice.orEmpty()
        val parts = if (redo) listOf(wanted(s)) else if (Store.isolated(s)) emptyList() else have.missing(wanted(s))
        if (parts.isNotEmpty()) isolate(s.mediaId, parts)
    }

    private fun voiceModel() = Models.voice.find { it.id == Store.settings.value.voiceModel } ?: Models.voice.last()

    private fun isolate(mediaId: String, parts: List<Span>) {
        tried += parts.map { mediaId to it }
        val m = voiceModel()
        Jobs.start("voice:$mediaId", "Voice", Lane.MODEL, Store.media.value[mediaId]?.name.orEmpty()) { progress ->
            val get = m.id !in Models.ready.value
            if (get) Models.fetch(context, m) { progress(it * 0.3f) }
            VoiceIsolator.run(mediaId, parts, m, Store.settings.value.threads) { progress(if (get) 0.3f + it * 0.7f else it) }
        }
    }

    /** Longer trims can reach sound that was never isolated; that part is added on its own, once. */
    private fun extendVoice() {
        (project.allClips + project.audio).filter { it.split || it is AudioClip && it.musicOnly }.groupBy { it.mediaId }.forEach { (id, l) ->
            if (Jobs.running.value.containsKey("voice:$id") || !Store.mediaFile(id, "audio.pcm").isFile) return@forEach
            // A song on its way back has its sound before it is saved
            val have = Store.media.value[id]?.takeIf { !it.deleted }?.voice ?: return@forEach
            val parts = l.flatMap { have.missing(it.heard) }.fold(emptyList<Span>()) { out, s -> out.with(s) }.filter { (id to it) !in tried }
            if (parts.isNotEmpty()) isolate(id, parts)
        }
        project.audio.filter { it.musicOnly && it.markers != MarkerMode.OFF }.map { it.mediaId }.distinct().forEach { id ->
            val m = Store.media.value[id] ?: return@forEach
            val voice = Store.mediaFile(id, "voice.pcm")
            if (m.deleted || m.musicPeaks != null || m.voice.isEmpty() || "voice:$id" in Jobs.running.value || "beats:$id" in Jobs.running.value || !voice.isFile) return@forEach
            // Once for each state of the voice, also when it fails
            if (detected.put(id, voice.lastModified()) != voice.lastModified()) Jobs.start("beats:$id", "Beats", Lane.MEDIA, m.name) { findBeats(id, true) }
        }
    }

    /** Always works from the state before the drag, so a song that ran out at high speed gets its end back when dragging down again. */
    fun setSpeed(speed: Float) {
        val a = (before ?: project).audio.find { it.id == audio?.id } ?: return
        val length = Store.media.value[a.mediaId]?.durationUs ?: return
        updateAudio { a.at(speed, length, Store.settings.value.speedKeepsLength) }
    }

    fun fade(fadeIn: Long? = null, fadeOut: Long? = null) {
        val id = sound?.id ?: return
        live { p ->
            p.eachClip { if (it.id == id) it.copy(fadeInUs = fadeIn ?: it.fadeInUs, fadeOutUs = fadeOut ?: it.fadeOutUs) else it }.copy(
                audio = p.audio.map { if (it.id == id) it.copy(fadeInUs = fadeIn ?: it.fadeInUs, fadeOutUs = fadeOut ?: it.fadeOutUs) else it },
            )
        }
    }

    private suspend fun loud(p: Project): Map<String, Loudness> = withContext(Dispatchers.Default) {
        val mixer = Mixer(Store::isolated, Store::pcm)
        (p.allClips + p.audio).associate { it.id to mixer.loudness(it) }
    }

    fun measure() = scope.launch { loudness = loud(project) }

    suspend fun measure(s: Sound) {
        val l = withContext(Dispatchers.Default) { Mixer(Store::isolated, Store::pcm).loudness(s) }
        loudness = loudness + (s.id to l)
    }

    /** Sets the volume of the selected sound to reach [lufs], or as close as its peaks allow. */
    fun levelTo(lufs: Float) {
        val l = loudness[sound?.id] ?: return
        levelGains(listOf(l), lufs)[0]?.let { setSound(gain = it.coerceIn(-60f, 24f), id = sound?.id) }
    }

    fun autoLevel() = scope.launch {
        val p = project
        val l = loud(p)
        val sounds = ((if (p.videoMuted) emptyList() else p.clips) + p.overlays.filter { !it.muted }.flatMap { it.clips } + p.audio).filter { !it.muted }
        val gains = sounds.map { it.id }.zip(levelGains(sounds.map { l.getValue(it.id) }, Store.settings.value.targetLufs)).toMap()
        fun <T : Sound> gain(s: T) = (gains[s.id] ?: s.gainDb).coerceIn(-60f, 24f)
        edit("Auto level") { q -> q.eachClip { it.leveled(gain(it)) }.copy(audio = q.audio.map { it.leveled(gain(it)) }) }
        loudness = l
    }

    // ---- Captions

    private fun Project.track(f: (CaptionTrack) -> CaptionTrack) = copy(captions = f(captions))
    fun track(name: String? = null, f: (CaptionTrack) -> CaptionTrack) = edit(name) { it.track(f) }
    fun liveTrack(f: (CaptionTrack) -> CaptionTrack) = live { it.track(f) }

    fun restyle(f: (CaptionStyle) -> CaptionStyle) {
        val ids = words.map { it.id }.toSet()
        if (text != null) return updateText { t -> if (ids.isEmpty()) t.tuned(spot(t), touch) { it.restyle(ids, f) } else t.restyle(ids, f) }
        liveTrack { it.restyle(caption?.id, ids, f) }
    }

    /** Makes the selected text larger or smaller. A layer grows as a whole, so its lines stay as they are. */
    fun scale(by: Float) = restyle { s ->
        val k = (s.size * by).coerceIn(12f, 1500f) / s.size
        if (words.isNotEmpty()) s.copy(size = s.size * k)
        else s.copy(size = s.size * k, width = if (text != null || s.fit != TextFit.NONE) (s.width * k).coerceIn(MIN_AREA, areaLimit) else s.width, height = if (s.fit != TextFit.NONE) (s.height * k).coerceIn(MIN_AREA, areaLimit) else s.height)
    }

    /** How highlighted words look in the selected caption. */
    val highlight: CaptionStyle get() = project.captions.lit(whole)
    fun restyleHighlight(f: (CaptionStyle) -> CaptionStyle) = liveTrack { it.restyleHighlight(whole, f) }

    /** Opens the look of highlighted words, at a moment that shows some. */
    fun styleHighlight() {
        val lit = project.captions.items.filter { c -> c.words.any { it.marked } }
        val c = caption?.takeIf { it in lit } ?: lit.minByOrNull { abs(it.startUs - now) }
        if (c != null) player.seek(project.toFrame(c.wordStart(c.words.indexOfLast { it.marked })))
        // Without chosen words, those have a look of their own
        (c ?: caption)?.let { select(Sel.OfCaption(it.id)) }
        open(Panel.STYLE)
        page = Page.HIGHLIGHT
    }

    /** Captions stay on the canvas, layers may hang over. */
    val areaLimit: Float get() = if (text != null) 3f else 1f

    /** Style of the selected text itself, whatever words are chosen in it. */
    val whole: CaptionStyle get() = textNow?.style ?: project.captions.let { t -> caption?.let(t::styleOf) ?: t.style }

    /** Resizes the area around a new centre. It belongs to the text as a whole. */
    fun area(x: Float, y: Float, width: Float, height: Float) {
        val dx = x - whole.x; val dy = y - whole.y
        val f = { s: CaptionStyle -> s.copy(x = s.x + dx, y = s.y + dy, width = width.coerceIn(MIN_AREA, areaLimit), height = height.coerceIn(MIN_AREA, areaLimit)) }
        if (text != null) updateText { t -> t.tuned(spot(t), touch) { it.restyle(emptySet(), f) } } else liveTrack { it.area(caption?.id, f) }
    }

    fun setSyncArea(on: Boolean) = track { t -> t.syncArea(on, caption?.let(t::styleOf) ?: t.style) }

    /** Drags the selected text. Words with their own place keep their distance to the caption. */
    fun place(x: Float, y: Float, rotation: Float) {
        val s = style
        val dx = x - s.x; val dy = y - s.y; val dr = rotation - s.rotation
        fun moved(q: CaptionStyle) = q.copy(x = q.x + dx, y = q.y + dy, rotation = q.rotation + dr)
        if (text != null || words.isNotEmpty()) restyle(::moved) else liveTrack { it.area(caption?.id, ::moved) }
    }

    /** Adds a word to the chosen ones or takes it out; null chooses the whole text again. */
    fun choose(word: String?) {
        fun with(s: Sel.OfWords) = if (word == null) emptySet() else if (word in s.words) s.words - word else s.words + word
        when (val s = sel) { is Sel.OfCaption -> select(s.copy(words = with(s))); is Sel.OfText -> select(s.copy(words = with(s))); else -> Unit }
    }

    /** Chosen words, or all of them, look like the rest of the text again. */
    fun plain() {
        val ids = (words.ifEmpty { (caption?.words ?: text?.words).orEmpty() }).map { it.id }.toSet()
        fun of(l: List<Word>) = l.map { if (it.id in ids) it.copy(style = null) else it }
        text?.let { t -> edit { p -> p.text(t.id) { it.copy(words = of(it.words)) } } } ?: caption?.let { c -> track { t -> t.edit(c.id) { it.copy(words = of(it.words)) } } }
    }

    fun setSync(on: Boolean) = track { t -> if (on) t.copy(syncAll = true).unify(caption?.let(t::styleOf) ?: t.style) else t.copy(syncAll = false) }

    /** Position belongs to the project, not to a template, and so does an area that is in use. */
    fun apply(t: Template) { restyle { s -> if (s.fit != TextFit.NONE) t.style.over(s) else t.style.copy(x = s.x, y = s.y, rotation = s.rotation) };end("Template ${t.name}") }

    private fun fits(t: CaptionTrack, w: List<Word>, s: CaptionStyle?) = CaptionPainter.fits(t, w, s, project.width, project.height)

    fun autoSplit(words: Int) = track("Split captions") { t -> t.autoSplit(words, Store.settings.value.captionHoldMs * 1000L, project.durationUs) { w, s -> fits(t, w, s) } }

    /** Three seconds at the playhead, or the last three when that is at the very end. */
    fun addText() {
        val length = 3_000_000L
        val start = if (now < project.durationUs - project.frameUs || project.durationUs == 0L) now else project.toFrame((project.durationUs - length).coerceAtLeast(0))
        val t = TextLayer(startUs = start, endUs = start + length, words = listOf(Word(text = "Text", startUs = 0, endUs = 0)), above = project.texts.lastOrNull()?.above == true)
        edit { it.copy(texts = it.texts + t) }
        select(Sel.OfText(t.id))
        open(Panel.TEXT)
    }

    fun updateText(f: (TextLayer) -> TextLayer) { val id = text?.id ?: return; live { it.text(id, f) } }

    fun reorder(by: Int) { val id = text?.id ?: return; edit { it.reorder(id, by) } }

    /** New caption whose text the list should put the cursor in. */
    var fresh: String? = null

    /** At the playhead, ready to be typed in. */
    fun addCaption() {
        player.pause()
        val (start, end) = project.captionRoom(now) ?: return
        val c = Caption(startUs = start, endUs = end, words = listOf(Word(text = "Text", startUs = start, endUs = end)))
        track { q -> q.copy(items = (q.items + c).sortedBy { it.startUs }) }
        fresh = c.id
        select(Sel.OfCaption(c.id))
        open(Panel.LINES)
    }

    /** Before the word number [at], or the selected word, or at the word under the playhead. */
    fun splitCaption(at: Int? = null) {
        end()
        val c = caption ?: return
        val i = at ?: word?.let { w -> c.words.indexOfFirst { it.id == w.id } }?.takeIf { it > 0 } ?: c.words.indices.firstOrNull { it > 0 && c.wordStart(it) >= now } ?: c.words.lastIndex
        val new = project.captions.split(c.id, i)
        if (new == project.captions) say("Too short to split") else track("Split caption") { new }
    }

    /** Joins a caption with the one after it, or with the one before. The result is selected. */
    fun mergeCaption(id: String, next: Boolean) {
        val items = project.captions.items
        val i = items.indexOfFirst { it.id == id } - if (next) 0 else 1
        if (i !in 0 until items.lastIndex) return
        end()
        val first = items[i].id
        track("Merge captions") { it.mergeWithNext(first) }
        select(Sel.OfCaption(first))
    }

    /** Short message over the player. */
    var notice by mutableStateOf<Notice?>(null); private set
    class Notice(val text: String)
    fun say(text: String?) { notice = text?.let(::Notice) }

    /**
     * The project with the selection snapped, and the edges that looked for something. With [all] that is everything in the same row,
     * otherwise only the selected item. Captions only move their ends, so the timing of words is safe.
     */
    fun snapped(all: Boolean, range: Long = Store.settings.value.snapWindowMs * 1000L): Pair<Project, List<Edge>>? {
        val p = project
        val media = Store.media.value
        return when (val s = sel) {
            is Sel.OfClip -> p.snapClips(track!!, s.id.takeIf { !all }, media, range).let { (q, e) -> p.follow(q) to e }
            is Sel.OfTrack -> p.snapClips(s.id, null, media, range).let { (q, e) -> p.follow(q) to e }
            is Sel.OfAudio -> p.snapSongs(s.id, all, media, range)
            is Sel.OfText -> p.snapTexts(s.id, all, media, range)
            Sel.Captions, is Sel.OfCaption -> {
                val m = p.markers(media)
                val only = caption?.id.takeIf { !all }
                p.track { it.snapEnds(m, range, p.frameUs, only) } to
                    p.captions.items.indices.filter { only == null || p.captions.items[it].id == only }.mapNotNull { i -> p.captions.reach(i, range, p.frameUs)?.let { Edge(it, p.captions.landing(i, m, range, p.frameUs)) } }
            }
            Sel.None, is Sel.OfJoin, is Sel.OfMark -> null
        }
    }

    fun snap(all: Boolean) {
        val (new, edges) = snapped(all) ?: return
        val old = project
        val (name, moved) = when (sel) {
            is Sel.OfClip, is Sel.OfTrack -> "clip" to (new.allClips - old.allClips.toSet()).size
            is Sel.OfAudio -> "song" to (new.audio - old.audio.toSet()).size
            is Sel.OfText -> "text" to (new.texts - old.texts.toSet()).size
            else -> "caption" to (new.captions.items - old.captions.items.toSet()).size
        }
        if (moved > 0) edit("Snap ${if (moved == 1) name else "$moved ${name}s"}") { new }
        say(when {
            moved == 1 -> "1 $name snapped"
            moved > 1 -> "$moved ${name}s snapped"
            edges.isEmpty() && sel.ofCaptions -> "No gap after a phrase"
            edges.any { it.at != null } -> "Already snapped"
            else -> "Nothing in reach to snap to"
        })
    }

    fun transcribe(from: Listen) {
        val p = project
        val set = Store.settings.value
        val m = Models.speech.firstOrNull { it.id == set.speechModel } ?: Models.speech[0]
        val heard = p.heard(from)
        val voice = voiceModel()
        Jobs.start("captions:${p.id}", "Captions", Lane.MODEL, p.name) { progress ->
            // Looked up only now, as a job before this one may have isolated some of it
            val missing = heard.audio.filter { !it.muted && !Store.isolated(it) && Store.mediaFile(it.mediaId, "audio.pcm").isFile }.groupBy { it.mediaId }
                .mapValues { (id, l) -> Store.media.value[id]?.voice.orEmpty().let { have -> l.flatMap { have.missing(wanted(it)) }.fold(emptyList<Span>()) { out, s -> out.with(s) } } }.filterValues { it.isNotEmpty() }
            withContext(Dispatchers.Main) { missing.forEach { (id, l) -> tried += l.map { id to it } } }
            // Each step with its share of the time
            val steps = buildList<Pair<Float, suspend ((Float) -> Unit) -> Unit>> {
                if (missing.isNotEmpty() && voice.id !in Models.ready.value) add(1f to { Models.fetch(context, voice, it) })
                missing.forEach { (id, l) -> add(3f / missing.size to { VoiceIsolator.run(id, l, voice, set.threads, it) }) }
                if (m.id !in Models.ready.value) add(1f to { Models.fetch(context, m, it) })
            }
            val total = steps.sumOf { it.first.toDouble() }.toFloat() + 1f
            var done = 0f
            steps.forEach { (share, run) -> val at = done; run { progress((at + it * share) / total) }; done += share }
            val words = Transcriber.run(context, heard, m, set.language, set.threads) { progress((done + it) / total) }
            check(words.isNotEmpty()) { "No speech" }
            withContext(Dispatchers.Main) {
                val look = set.template?.let { id -> Store.templates.value.find { it.id == id } }
                deliver(p.id, "Generate captions") { q0 -> q0.track { t ->
                    val style = if (t.items.isEmpty() && look != null) look.style else t.style
                    val q = t.copy(style = style)
                    val items = phrases(words, set.wordsPerCaption) { w -> fits(q, w, null) }
                        .map { w -> Caption(startUs = w.first().startUs, endUs = maxOf(w.last().endUs, w.first().startUs + MIN_CAPTION_US), words = w, mediaId = heard.speaker((w.first().startUs + w.last().endUs) / 2, Store.media.value)) }.withoutOverlap()
                        // Times are estimates; running past the last sound would add black frames at the end
                        .filter { it.startUs < q0.soundUs }.map { it.copy(endUs = minOf(it.endUs, q0.soundUs)) }
                    q.copy(items = items.linger(set.captionHoldMs * 1000L, q0.soundUs))
                } }
            }
        }
    }
}

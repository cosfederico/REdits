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
import com.redits.data.Importer
import com.redits.data.Store
import com.redits.data.Strip
import com.redits.engine.Player
import com.redits.ml.Models
import com.redits.ml.Transcriber
import com.redits.ml.VoiceIsolator
import com.redits.model.*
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

sealed interface Sel {
    data object None : Sel
    data class OfClip(val id: String) : Sel
    data class OfAudio(val id: String) : Sel
    /** A text, or some of its words. */
    sealed interface OfWords : Sel { val id: String; val words: Set<String> }
    data class OfCaption(override val id: String, override val words: Set<String> = emptySet()) : OfWords
    data class OfText(override val id: String, override val words: Set<String> = emptySet()) : OfWords
}

enum class Panel { CROP, ADJUST, VOLUME, SPEED, VOICE, BEATS, SLIDE, LEVELS, SNAP, CAPTIONS, STYLE, TEXT }
/** Smallest side of an area, as a fraction of the canvas. */
const val MIN_AREA = 0.06f

enum class Listen(val label: String) { VIDEO("Video"), MUSIC("Music"), ALL("All") }

/** State and actions of one open project. Main thread only. */
class Editor(private val context: Context, saved: Project) {
    private val start = saved.tidy()
    private val scope: CoroutineScope = MainScope()
    var project by mutableStateOf(start); private set
    var sel by mutableStateOf<Sel>(Sel.None); private set
    var panel by mutableStateOf<Panel?>(null); private set
    var zoom by mutableFloatStateOf(60f)
    /** Pixel ratio the crop tool is locked to, null for free. */
    var cropRatio by mutableStateOf<Float?>(null)
    var version by mutableLongStateOf(0); private set
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    var loudness by mutableStateOf<Map<String, Loudness>>(emptyMap()); private set

    val player = Player(context, start).also { it.loop = Store.settings.value.loop }
    val strips = mutableStateMapOf<String, Strip>()
    val waves = mutableStateMapOf<String, ByteArray>()
    val markers by derivedStateOf { version; project.markers(Store.media.value) }

    private val past = ArrayDeque<Project>()
    private val future = ArrayDeque<Project>()
    private var before: Project? = null
    private var saving: Job? = null
    private val waiting = mutableSetOf<String>()
    private val tried = mutableSetOf<Pair<String, Span>>()
    private var voices = emptyMap<String, List<Span>>()

    val clip: Clip? get() = (sel as? Sel.OfClip)?.let { s -> project.clips.find { it.id == s.id } }
    val audio: AudioClip? get() = (sel as? Sel.OfAudio)?.let { s -> project.audio.find { it.id == s.id } }
    val caption: Caption? get() = (sel as? Sel.OfCaption)?.let { s -> project.captions.items.find { it.id == s.id } }
    val text: TextLayer? get() = (sel as? Sel.OfText)?.let { s -> project.texts.find { it.id == s.id } }
    /** Chosen words of the selected text. */
    val words: List<Word> get() = (sel as? Sel.OfWords)?.words.orEmpty().let { ids -> if (ids.isEmpty()) emptyList() else (caption?.words ?: text?.words).orEmpty().filter { it.id in ids } }
    /** The chosen word when it is only one. */
    val word: Word? get() = words.singleOrNull()
    val sound: Sound? get() = clip ?: audio
    val now: Long get() = project.toFrame(player.position.value)
    val style: CaptionStyle get() = words.firstOrNull().let { w -> text?.let { w?.style ?: it.style } ?: project.captions.let { t -> caption?.let { c -> w?.let { t.styleOf(c, it) } ?: t.styleOf(c) } ?: t.style } }

    init {
        current = this
        project.mediaIds().forEach { id -> Store.media.value[id]?.let { Importer.analyse(context, it) } }
        // Analysis results arrive while editing
        scope.launch { Store.media.collect { refresh() } }
        scope.launch { Jobs.running.collect { refresh() } }
        scope.launch { player.playing.collect { push() } }
    }

    private suspend fun refresh() {
        val media = Store.media.value
        waiting.filter { it in media }.forEach { waiting -= it; addAudio(media.getValue(it)) }
        val ids = project.mediaIds()
        // The isolated waveform changes with every part that is added
        val now = ids.associateWith { media[it]?.voice.orEmpty() }
        now.filter { (id, v) -> v != voices[id] }.keys.forEach { waves.remove("$it/voice") }
        voices = now
        withContext(Dispatchers.IO) {
            ids.flatMap { id ->
                listOf("wave.bin" to id, "voice.bin" to "$id/voice").filter { (_, k) -> k !in waves }
                    .mapNotNull { (f, k) -> Store.mediaFile(id, f).takeIf { it.isFile }?.let { k to it.readBytes() } }
            } to ids.filter { it !in strips }.mapNotNull { id -> Strip.open(id)?.let { id to it } }
        }.let { (w, s) -> w.forEach { (k, v) -> waves[k] = v }; s.forEach { (k, v) -> strips[k] = v } }
        version++
        player.redraw()
        extendVoice()
    }

    // ---- Editing

    private fun set(p: Project) {
        project = p
        // Selections of removed things go away
        if (clip == null && audio == null && caption == null && text == null) { sel = Sel.None; if (panel !in listOf(null, Panel.LEVELS, Panel.SNAP, Panel.CAPTIONS, Panel.TEXT)) panel = null }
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

    /** One undoable change. */
    fun edit(f: (Project) -> Project) { live(f); end() }

    /** A step of a continuous change; [end] turns all of them into one undo entry. */
    fun live(f: (Project) -> Project) {
        if (before == null) before = project
        val next = f(project)
        if (next != project) set(next)
    }

    fun end() {
        val b = before ?: return
        before = null
        project.tidy().let { if (it != project) set(it) }
        if (b == project) return
        past += b.copy()
        if (past.size > 200) past.removeFirst()
        future.clear()
        project = project.copy(modifiedAt = System.currentTimeMillis())
        marks()
        extendVoice()
    }

    private fun marks() { canUndo = past.isNotEmpty(); canRedo = future.isNotEmpty() }
    fun undo() { end(); past.removeLastOrNull()?.let { future += project; set(it); marks() } }
    fun redo() { future.removeLastOrNull()?.let { past += project; set(it); marks() } }

    fun select(s: Sel) {
        if (s == sel) return
        val same = s::class == sel::class
        sel = s
        // The text list selects the caption being typed in
        if (!same && !(panel == Panel.TEXT && s is Sel.OfCaption)) panel = null
        push()
    }

    fun open(p: Panel?) {
        panel = if (panel == p) null else p
        if (panel == Panel.LEVELS) measure()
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
        fun deliver(projectId: String, f: (Project) -> Project) {
            val open = current?.takeIf { it.project.id == projectId }
            if (open != null) open.edit(f)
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

    fun addVideos(uris: List<Uri>) = scope.launch {
        val new = withContext(Dispatchers.IO) {
            uris.mapNotNull { u -> runCatching { Importer.video(context, u) }.onFailure { Jobs.fail(it.message ?: "Cannot open video") }.getOrNull() }
        }
        if (new.isEmpty()) return@launch
        val fill = Store.settings.value.fillFrame
        edit { p ->
            val at = if (p.clips.isEmpty()) 0 else {
                val i = p.clipIndexAt(player.position.value)
                if (player.position.value - p.clipStart(i) < p.clips[i].durationUs / 2) i else i + 1
            }
            val clips = new.map { Clip(mediaId = it.id, inUs = 0, outUs = it.durationUs, fill = fill) }
            p.withClips(p.clips.take(at) + clips + p.clips.drop(at), Store.settings.value.captionsFollow)
        }
        refresh()
    }

    private fun Project.clips(f: (List<Clip>) -> List<Clip>) = withClips(f(clips), Store.settings.value.captionsFollow)

    /** Works from the state before the drag, so captions cut off on the way return when dragging back. */
    fun trimClip(id: String, inUs: Long, outUs: Long) {
        val base = before ?: project
        live { base.clips { l -> l.map { if (it.id == id) it.copy(inUs = inUs, outUs = outUs) else it } } }
    }


    fun moveClip(id: String, to: Int) = edit { p -> p.clips { l -> val c = l.first { it.id == id }; (l - c).toMutableList().apply { add(to.coerceIn(0, size), c) } } }
    fun updateClip(f: (Clip) -> Clip) { val id = clip?.id ?: return; live { p -> p.copy(clips = p.clips.map { if (it.id == id) f(it) else it }) } }
    fun updateAudio(f: (AudioClip) -> AudioClip) { val id = audio?.id ?: return; live { p -> p.copy(audio = p.audio.map { if (it.id == id) f(it) else it }) } }

    fun split() {
        val t = now
        when (val s = sel) {
            is Sel.OfAudio -> edit { it.splitAudio(s.id, t) }
            is Sel.OfCaption -> splitCaption()
            is Sel.OfText -> edit { it.splitText(s.id, t) }
            else -> edit { it.splitClip(t) }
        }
    }

    fun duplicate() = edit { p ->
        clip?.let { c -> p.clips { l -> l.flatMap { if (it.id == c.id) listOf(it, it.copy(id = newId())) else listOf(it) } } }
            ?: audio?.let { a -> p.copy(audio = p.audio + a.copy(id = newId(), startUs = a.endUs)) }
            // In front of the original and a little off, or it would seem that nothing happened
            ?: text?.let { t ->
                val c = t.copy(id = newId(), style = t.style.copy(x = t.style.x + .04f, y = t.style.y + .04f))
                sel = Sel.OfText(c.id)
                p.copy(texts = p.texts.flatMap { if (it.id == t.id) listOf(it, c) else listOf(it) })
            } ?: p
    }

    fun delete() = edit { p ->
        when (val s = sel) {
            is Sel.OfClip -> p.clips { l -> l.filter { it.id != s.id } }
            is Sel.OfAudio -> p.copy(audio = p.audio.filter { it.id != s.id })
            is Sel.OfCaption -> p.copy(captions = p.captions.let { t ->
                val c = caption
                if (words.isNotEmpty() && c != null && c.words.size > words.size) t.edit(s.id) { it.copy(words = it.words.filter { w -> w.id !in s.words }) }
                else t.copy(items = t.items.filter { it.id != s.id })
            })
            is Sel.OfText -> p.copy(texts = p.texts.filter { it.id != s.id })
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

    fun addWhenReady(mediaId: String) { waiting += mediaId; scope.launch { refresh() } }

    fun setSound(gain: Float? = null, muted: Boolean? = null, voice: Boolean? = null, id: String? = sound?.id) = live { p ->
        p.copy(
            clips = p.clips.map { if (it.id == id) it.copy(gainDb = gain ?: it.gainDb, muted = muted ?: it.muted, voiceOnly = voice ?: it.voiceOnly) else it },
            audio = p.audio.map { if (it.id == id) it.copy(gainDb = gain ?: it.gainDb, muted = muted ?: it.muted, voiceOnly = voice ?: it.voiceOnly) else it },
        )
    }

    private fun wanted(s: Sound): Span {
        val whole = Store.media.value[s.mediaId]?.durationUs ?: s.outUs
        return if (Store.settings.value.voiceCutOnly) s.heard else Span(0, whole)
    }

    private fun covered(s: Sound) = Store.media.value[s.mediaId]?.voice.orEmpty().missing(s.heard).isEmpty()

    /** Switches the selected sound to its voice, isolating what is still missing. [redo] runs again with the chosen model. */
    fun voiceOnly(redo: Boolean = false) {
        val s = sound ?: return
        setSound(voice = true); end()
        val have = Store.media.value[s.mediaId]?.voice.orEmpty()
        val parts = if (redo) listOf(wanted(s)) else if (covered(s)) emptyList() else have.missing(wanted(s))
        if (parts.isNotEmpty()) isolate(s.mediaId, parts)
    }

    private fun isolate(mediaId: String, parts: List<Span>) {
        tried += parts.map { mediaId to it }
        val m = Models.voice.find { it.id == Store.settings.value.voiceModel } ?: Models.voice.last()
        Jobs.start("voice:$mediaId", "Voice", Lane.MODEL, Store.media.value[mediaId]?.name.orEmpty()) { progress ->
            val get = m.id !in Models.ready.value
            if (get) Models.fetch(context, m) { progress(it * 0.3f) }
            VoiceIsolator.run(mediaId, parts, m, Store.settings.value.threads) { progress(if (get) 0.3f + it * 0.7f else it) }
        }
    }

    /** Longer trims can reach sound that was never isolated; that part is added on its own, once. */
    private fun extendVoice() {
        (project.clips + project.audio).filter { it.voiceOnly }.groupBy { it.mediaId }.forEach { (id, l) ->
            if (Jobs.running.value.containsKey("voice:$id") || !Store.mediaFile(id, "audio.pcm").isFile) return@forEach
            val have = Store.media.value[id]?.voice ?: return@forEach
            val parts = l.flatMap { have.missing(it.heard) }.fold(emptyList<Span>()) { out, s -> out.with(s) }.filter { (id to it) !in tried }
            if (parts.isNotEmpty()) isolate(id, parts)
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
            p.copy(
                clips = p.clips.map { if (it.id == id) it.copy(fadeInUs = fadeIn ?: it.fadeInUs, fadeOutUs = fadeOut ?: it.fadeOutUs) else it },
                audio = p.audio.map { if (it.id == id) it.copy(fadeInUs = fadeIn ?: it.fadeInUs, fadeOutUs = fadeOut ?: it.fadeOutUs) else it },
            )
        }
    }

    private suspend fun loud(p: Project): Map<String, Loudness> = withContext(Dispatchers.Default) {
        val mixer = Mixer(Store::pcm)
        (p.clips + p.audio).associate { it.id to mixer.loudness(it) }
    }

    fun measure() = scope.launch { loudness = loud(project) }

    suspend fun measure(s: Sound) {
        val l = withContext(Dispatchers.Default) { Mixer(Store::pcm).loudness(s) }
        loudness = loudness + (s.id to l)
    }

    /** Sets the volume of the selected sound to reach [lufs], or as close as its peaks allow. */
    fun levelTo(lufs: Float) {
        val l = loudness[sound?.id] ?: return
        levelGains(listOf(l), lufs)[0]?.let { setSound(gain = it.coerceIn(-60f, 24f)) }
    }

    fun autoLevel() = scope.launch {
        val p = project
        val l = loud(p)
        val sounds = ((if (p.videoMuted) emptyList() else p.clips) + p.audio).filter { !it.muted }
        val gains = sounds.map { it.id }.zip(levelGains(sounds.map { l.getValue(it.id) }, Store.settings.value.targetLufs)).toMap()
        fun <T : Sound> gain(s: T) = (gains[s.id] ?: s.gainDb).coerceIn(-60f, 24f)
        edit { q -> q.copy(clips = q.clips.map { it.copy(gainDb = gain(it)) }, audio = q.audio.map { it.copy(gainDb = gain(it)) }) }
        loudness = l
    }

    // ---- Captions

    private fun Project.track(f: (CaptionTrack) -> CaptionTrack) = copy(captions = f(captions))
    fun track(f: (CaptionTrack) -> CaptionTrack) = edit { it.track(f) }
    fun liveTrack(f: (CaptionTrack) -> CaptionTrack) = live { it.track(f) }

    fun restyle(f: (CaptionStyle) -> CaptionStyle) {
        val ids = words.map { it.id }.toSet()
        if (text != null) return updateText { it.restyle(ids, f) }
        liveTrack { it.restyle(caption?.id, ids, f) }
    }

    /** Makes the selected text larger or smaller. A layer grows as a whole, so its lines stay as they are. */
    fun scale(by: Float) = restyle { s ->
        val k = (s.size * by).coerceIn(12f, 1500f) / s.size
        if (words.isNotEmpty()) s.copy(size = s.size * k)
        else s.copy(size = s.size * k, width = if (text != null || s.fit != TextFit.NONE) (s.width * k).coerceIn(MIN_AREA, areaLimit) else s.width, height = if (s.fit != TextFit.NONE) (s.height * k).coerceIn(MIN_AREA, areaLimit) else s.height)
    }

    /** Captions stay on the canvas, layers may hang over. */
    val areaLimit: Float get() = if (text != null) 3f else 1f

    /** Style of the selected text itself, whatever words are chosen in it. */
    val whole: CaptionStyle get() = text?.style ?: project.captions.let { t -> caption?.let(t::styleOf) ?: t.style }

    /** Resizes the area around a new centre. It belongs to the text as a whole. */
    fun area(x: Float, y: Float, width: Float, height: Float) {
        val dx = x - whole.x; val dy = y - whole.y
        val f = { s: CaptionStyle -> s.copy(x = s.x + dx, y = s.y + dy, width = width.coerceIn(MIN_AREA, areaLimit), height = height.coerceIn(MIN_AREA, areaLimit)) }
        if (text != null) updateText { it.restyle(emptySet(), f) } else liveTrack { it.area(caption?.id, f) }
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
    fun apply(t: Template) { restyle { s -> if (s.fit != TextFit.NONE) t.style.over(s) else t.style.copy(x = s.x, y = s.y, rotation = s.rotation) }; end() }

    private fun fits(t: CaptionTrack, w: List<Word>, s: CaptionStyle?) = CaptionPainter.fits(t, w, s, project.width, project.height)

    fun autoSplit(words: Int) = track { t -> t.autoSplit(words, Store.settings.value.captionHoldMs * 1000L, project.durationUs) { w, s -> fits(t, w, s) } }

    /** Three seconds at the playhead, or the last three when that is at the very end. */
    fun addText() {
        val length = 3_000_000L
        val start = if (now < project.durationUs - project.frameUs || project.durationUs == 0L) now else project.toFrame((project.durationUs - length).coerceAtLeast(0))
        val t = TextLayer(startUs = start, endUs = start + length, words = listOf(Word(text = "Text", startUs = 0, endUs = 0)))
        edit { it.copy(texts = it.texts + t) }
        select(Sel.OfText(t.id))
        open(Panel.TEXT)
    }

    fun updateText(f: (TextLayer) -> TextLayer) { val id = text?.id ?: return; live { it.text(id, f) } }

    fun reorder(by: Int) { val id = text?.id ?: return; edit { it.copy(texts = it.texts.reorder(id, by)) } }

    fun addCaption() {
        val t = now
        val p = project
        val next = p.captions.items.firstOrNull { it.endUs > t }
        val start = if (next != null && next.startUs <= t) next.endUs else t
        val limit = p.captions.items.firstOrNull { it.startUs >= start }?.startUs ?: Long.MAX_VALUE
        val end = minOf(start + 1_500_000, limit)
        if (end - start < MIN_CAPTION_US) return say("No room for text here")
        val c = Caption(startUs = start, endUs = end, words = listOf(Word(text = "Text", startUs = start, endUs = end)))
        track { q -> q.copy(items = (q.items + c).sortedBy { it.startUs }) }
        select(Sel.OfCaption(c.id))
        open(Panel.TEXT)
    }

    /** Before the word number [at], or the selected word, or at the word under the playhead. */
    fun splitCaption(at: Int? = null) {
        end()
        val c = caption ?: return
        val i = at ?: word?.let { w -> c.words.indexOfFirst { it.id == w.id } }?.takeIf { it > 0 } ?: c.words.indices.firstOrNull { it > 0 && c.wordStart(it) >= now } ?: c.words.lastIndex
        val new = project.captions.split(c.id, i)
        if (new == project.captions) say("Too short to split") else track { new }
    }

    /** Joins the caption with the one after it, or with the one before. The result stays selected. */
    fun mergeCaption(next: Boolean) {
        val items = project.captions.items
        val i = items.indexOfFirst { it.id == caption?.id } - if (next) 0 else 1
        if (i !in 0 until items.lastIndex) return
        end()
        val first = items[i].id
        track { it.mergeWithNext(first) }
        select(Sel.OfCaption(first))
    }

    /** New word after the selected one (or the last), sharing its time. */
    fun addWord() {
        val c = caption ?: return
        val i = word?.let { w -> c.words.indexOfFirst { it.id == w.id } } ?: c.words.lastIndex
        val a = c.words[i]
        val until = maxOf(c.words.getOrNull(i + 1)?.startUs ?: c.endUs, a.startUs + 2)
        val room = until - a.endUs
        val start = if (room > 100_000) a.endUs else (a.startUs + until) / 2
        val w = Word(text = "Text", startUs = start, endUs = until, style = a.style)
        track { t -> t.edit(c.id) { q -> q.copy(words = q.words.take(i) + a.copy(endUs = minOf(a.endUs, start)) + w + q.words.drop(i + 1)) } }
        select(Sel.OfCaption(c.id, setOf(w.id)))
    }

    /** Short message over the player. */
    var notice by mutableStateOf<Notice?>(null); private set
    class Notice(val text: String)
    fun say(text: String?) { notice = text?.let(::Notice) }

    /** Moves only ends of phrases, so the timing of words is safe. */
    fun snapCaptions(to: SnapTo, all: Boolean) {
        val m = project.markers(Store.media.value, to)
        val only = if (all) null else caption?.id ?: return
        val range = Store.settings.value.snapWindowMs * 1000L
        val old = project.captions
        val new = old.snapEnds(m, range, project.frameUs, only)
        val moved = new.items.zip(old.items).count { (a, b) -> a.endUs != b.endUs }
        if (moved > 0) track { new }
        val ends = old.items.indices.filter { (only == null || old.items[it].id == only) && old.reach(it, range, project.frameUs) != null }
        say(when {
            moved == 1 -> "1 caption snapped"
            moved > 1 -> "$moved captions snapped"
            ends.isEmpty() -> "No gap after a phrase"
            ends.any { old.landing(it, m, range, project.frameUs) != null } -> "Already snapped"
            else -> "Nothing in reach to snap to"
        })
    }

    fun transcribe(from: Listen) {
        val p = project
        val set = Store.settings.value
        val m = Models.speech.firstOrNull { it.id == set.speechModel } ?: Models.speech[0]
        val heard = when (from) {
            Listen.VIDEO -> p.copy(audio = emptyList(), videoMuted = false)
            Listen.MUSIC -> p.copy(clips = p.clips.map { it.copy(muted = true) })
            Listen.ALL -> p
        }
        Jobs.start("captions:${p.id}", "Captions", Lane.MODEL, p.name) { progress ->
            val get = m.id !in Models.ready.value
            if (get) Models.fetch(context, m) { progress(it * 0.5f) }
            val words = Transcriber.run(context, heard, m, set.language, set.threads) { progress(if (get) 0.5f + it * 0.5f else it) }
            check(words.isNotEmpty()) { "No speech" }
            withContext(Dispatchers.Main) {
                val look = set.template?.let { id -> Store.templates.value.find { it.id == id } }
                deliver(p.id) { q0 -> q0.track { t ->
                    val style = if (t.items.isEmpty() && look != null) look.style else t.style
                    val q = t.copy(style = style)
                    val items = phrases(words, set.wordsPerCaption) { w -> fits(q, w, null) }
                        .map { w -> Caption(startUs = w.first().startUs, endUs = maxOf(w.last().endUs, w.first().startUs + MIN_CAPTION_US), words = w) }.withoutOverlap()
                        // Times are estimates; running past the last sound would add black frames at the end
                        .filter { it.startUs < q0.soundUs }.map { it.copy(endUs = minOf(it.endUs, q0.soundUs)) }
                    q.copy(items = items.linger(set.captionHoldMs * 1000L, q0.soundUs))
                } }
            }
        }
    }
}

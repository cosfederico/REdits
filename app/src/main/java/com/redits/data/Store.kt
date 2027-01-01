package com.redits.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.redits.audio.Pcm
import com.redits.model.CaptionStyle
import com.redits.model.Media
import com.redits.model.Outline
import com.redits.model.Project
import com.redits.model.Reveal
import com.redits.model.Shadow
import com.redits.model.Song
import com.redits.model.Sound
import com.redits.model.Template
import com.redits.model.heard
import com.redits.model.missing
import com.redits.model.upgraded
import com.redits.work.Jobs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class MusicSource(val label: String) { YOUTUBE("YouTube"), YOUTUBE_MUSIC("YouTube Music"), SOUNDCLOUD("SoundCloud") }
enum class VideoFormat(val label: String, val mime: String, val webm: Boolean = false) {
    H264("MP4 H.264", "video/avc"),
    HEVC("MP4 HEVC", "video/hevc"),
    AV1("MP4 AV1", "video/av01"),
    VP9("WebM VP9", "video/x-vnd.on2.vp9", true),
}

@Serializable
data class Settings(
    val width: Int = 1080,
    val height: Int = 1920,
    val fps: Double = 30.0,
    val fillFrame: Boolean = false,
    /** How long an image is when it is added. */
    val imageMs: Int = 3000,
    val captionsFollow: Boolean = true,
    /** Changing the speed of a song leaves its start and end on the timeline alone. */
    val speedKeepsLength: Boolean = true,
    val haptics: Boolean = true,
    val loop: Boolean = false,
    val detectCuts: Boolean = true,
    val sceneSensitivity: Float = 0.5f,
    val beatSensitivity: Float = 0.15f,
    val snapWindowMs: Int = 250,
    val speechModel: String = "whisper-base",
    val language: String = "",
    val wordsPerCaption: Int = 5,
    /** How long a caption stays after its last word when nothing follows. */
    val captionHoldMs: Int = 2000,
    val template: String? = null,
    val voiceModel: String = "kim-vocal-2",
    val voiceCutOnly: Boolean = true,
    val threads: Int = 4,
    val targetLufs: Float = -14f,
    /** Last target used for a single clip. */
    val clipLufs: Float = -14f,
    /** How much taller than its content the timeline was dragged, in dp. */
    val timelineExtra: Float = 0f,
    /** Height the style panel was dragged to, in dp. 0 covers the timeline. */
    val styleHeight: Float = 0f,
    val country: String = "",
    val musicSource: MusicSource = MusicSource.YOUTUBE,
    val updateDownloader: Boolean = true,
    val downloaderUpdatedAt: Long = 0,
    /** Days between two looks for a new version of the app, 0 for never. */
    val updateDays: Int = 1,
    val updatesCheckedAt: Long = 0,
    /** Sites the user logged in to for downloads. */
    val logins: Set<String> = emptySet(),
    val wifiOnly: Boolean = false,
    val format: VideoFormat = VideoFormat.H264,
    val exportSide: Int = 0,
    val exportMbps: Float = 0f,
    val audioKbps: Int = 256,
)

/** Everything the app remembers. JSON files under filesDir, mirrored in memory. */
object Store {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private lateinit var root: File
    private val pcms = ConcurrentHashMap<String, Pcm>()

    private val _projects = MutableStateFlow<List<Project>>(emptyList())
    private val _media = MutableStateFlow<Map<String, Media>>(emptyMap())
    private val _templates = MutableStateFlow<List<Template>>(emptyList())
    private val _bookmarks = MutableStateFlow<List<Song>>(emptyList())
    private val _settings = MutableStateFlow(Settings())
    val projects: StateFlow<List<Project>> = _projects
    val media: StateFlow<Map<String, Media>> = _media
    val templates: StateFlow<List<Template>> = _templates
    /** Newest first. */
    val bookmarks: StateFlow<List<Song>> = _bookmarks
    val settings: StateFlow<Settings> = _settings

    fun init(context: Context) {
        root = context.filesDir
        _settings.value = read(File(root, "settings.json"), Settings.serializer()) ?: Settings()
        _templates.value = read(File(root, "templates.json"), ListSerializer(Template.serializer())) ?: starters
        _bookmarks.value = read(File(root, "bookmarks.json"), ListSerializer(Song.serializer())).orEmpty()
        _projects.value = dir("projects").listFiles().orEmpty().filter { it.extension == "json" }
            .mapNotNull { read(it, Project.serializer())?.upgraded() }.sortedByDescending { it.modifiedAt }
        _media.value = dir("media").listFiles().orEmpty()
            .mapNotNull { read(File(it, "media.json"), Media.serializer()) }.associateBy { it.id }
    }

    fun dir(name: String) = File(root, name).apply { mkdirs() }
    fun mediaDir(id: String) = dir("media/$id")
    fun mediaFile(id: String, name: String) = File(mediaDir(id), name)

    // ---- Projects

    fun project(id: String) = _projects.value.find { it.id == id }

    @Synchronized
    fun save(project: Project) {
        val p = project.upgraded()
        write(File(dir("projects"), "${p.id}.json"), Project.serializer(), p)
        _projects.update { l -> (l.filter { it.id != p.id } + p).sortedByDescending { it.modifiedAt } }
    }

    fun deleteProject(id: String) {
        val gone = project(id) ?: return
        File(dir("projects"), "$id.json").delete()
        Covers.forget(id)
        _projects.update { l -> l.filter { it.id != id } }
        // Songs stay in the library, video analysis and places of deleted songs nobody else uses go away
        gone.mediaIds().filter { m -> media.value[m].let { it?.song == null || it.deleted } && _projects.value.none { m in it.mediaIds() } }.forEach(::deleteMedia)
    }

    // ---- Media

    @Synchronized
    fun save(m: Media) {
        write(mediaFile(m.id, "media.json"), Media.serializer(), m)
        _media.update { it + (m.id to m) }
    }

    @Synchronized
    fun updateMedia(id: String, f: (Media) -> Media) { media.value[id]?.let { save(f(it)) } }

    fun deleteMedia(id: String) {
        listOf("audio", "scan", "beats", "voice").forEach { Jobs.cancel("$it:$id") }
        val uri = media.value[id]?.uri
        _media.update { it - id }
        uri?.let(::dropCopy)
        pcms.keys.removeAll { it.startsWith("$id/") }
        mediaDir(id).deleteRecursively()
    }

    /** Files other apps only lent are kept here. */
    const val COPIES = "copies"

    /** Deletes the file at [uri] if it is such a copy and nothing uses it any more. */
    fun dropCopy(uri: String) { Uri.parse(uri).path?.let(::File)?.takeIf { it.parentFile == dir(COPIES) && media.value.values.none { m -> m.uri == uri } }?.delete() }

    /** Notes whether the file at [uri] is gone. Only the file system knows, so it is not saved. */
    @Synchronized
    fun setLost(id: String, uri: String, lost: Boolean) = _media.update { l -> l[id]?.takeIf { it.uri == uri && it.lost != lost }?.let { l + (id to it.copy(lost = lost)) } ?: l }

    /** Drops all files of [m] and keeps what is known about it. */
    fun empty(m: Media) {
        forgetPcm(m.id)
        mediaDir(m.id).listFiles().orEmpty().filter { it.name != "media.json" }.forEach { it.delete() }
        save(m.copy(hasVoice = false, voiced = emptyList()))
    }

    /** Removes songs from the library. Projects that use them keep their place. */
    fun deleteSongs(ids: Set<String>) {
        val used = projects.value.flatMap { it.mediaIds() }.toSet()
        ids.forEach { id ->
            val m = media.value[id]
            if (m == null || id !in used) deleteMedia(id) else {
                listOf("beats", "voice").forEach { Jobs.cancel("$it:$id") }
                empty(m.copy(hasAudio = false))
            }
        }
        // Songs from the phone cannot be downloaded again, so nothing is left to bookmark
        setBookmarks { l -> l.filter { it.trackId !in ids } }
    }

    /** Cleans up after a song that could not be fetched. */
    fun dropFailed(id: String) { val m = media.value[id]; if (m == null) mediaDir(id).deleteRecursively() else if (m.deleted) empty(m) }

    /** Drops everything made from videos. Those still in a project are analysed again when it opens. */
    fun clearVideoCache() {
        val used = projects.value.flatMap { it.mediaIds() }.toSet()
        media.value.values.filter { it.song == null }.forEach { m ->
            if (m.id !in used) deleteMedia(m.id) else empty(m)
        }
    }

    fun pcm(id: String, voice: Boolean): Pcm? {
        val key = "$id/${if (voice) "voice" else "audio"}"
        pcms[key]?.let { return it }
        val f = mediaFile(id, if (voice) "voice.pcm" else "audio.pcm")
        if (!f.isFile || f.length() < 4) return if (voice) pcm(id, false) else null
        return pcms.getOrPut(key) { Pcm(f) }
    }

    /** Whether the voice in all that is heard of a sound has been isolated. */
    fun isolated(s: Sound): Boolean = media.value[s.mediaId]?.voice.orEmpty().missing(s.heard).isEmpty()

    fun forgetPcm(id: String) { pcms.keys.removeAll { it.startsWith("$id/") } }

    // ---- Settings and templates

    @Synchronized
    fun setSettings(f: (Settings) -> Settings) {
        _settings.update(f)
        write(File(root, "settings.json"), Settings.serializer(), _settings.value)
    }

    @Synchronized
    fun setTemplates(f: (List<Template>) -> List<Template>) {
        _templates.update(f)
        write(File(root, "templates.json"), ListSerializer(Template.serializer()), _templates.value)
    }

    @Synchronized
    private fun setBookmarks(f: (List<Song>) -> List<Song>) {
        _bookmarks.update(f)
        write(File(root, "bookmarks.json"), ListSerializer(Song.serializer()), _bookmarks.value)
    }

    fun toggleBookmark(s: Song) = setBookmarks { l -> l.filter { it.trackId != s.trackId }.let { if (it.size < l.size) it else listOf(s) + it } }

    private fun <T> read(f: File, s: KSerializer<T>): T? = if (!f.isFile) null else
        runCatching { json.decodeFromString(s, f.readText()) }.onFailure { Log.e("Store", "Unreadable ${f.name}", it) }.getOrNull()

    /** Writes beside the target first, so a crash never leaves half a project. */
    private fun <T> write(f: File, s: KSerializer<T>, value: T) {
        val tmp = File(f.parentFile, "${f.name}.tmp")
        tmp.writeText(json.encodeToString(s, value))
        check(tmp.renameTo(f)) { "Cannot write ${f.name}" }
    }

    private val starters = listOf(
        Template("clean", "Clean", CaptionStyle(shadow = Shadow(on = true))),
        Template("bold", "Bold", CaptionStyle(font = "Montserrat", weight = 900, size = 84f, uppercase = true, outline = Outline(true, width = 9f), reveal = Reveal.WORD, maxLines = 1)),
        Template("pop", "Pop", CaptionStyle(font = "Anton", size = 104f, uppercase = true, color = 0xFFFFE14A.toInt(), outline = Outline(true, width = 7f), reveal = Reveal.ACCUMULATE)),
        Template("editor", "Editor", CaptionStyle(font = "InstrumentSerif", size = 92f, reveal = Reveal.FADE, fadeMs = 300)),
        Template("type", "Typewriter", CaptionStyle(font = "CourierPrime", size = 58f, reveal = Reveal.CUT)),
        Template("neon", "Neon", CaptionStyle(font = "Pacifico", size = 84f, color = 0xFFFFD6F5.toInt(), shadow = Shadow(true, 0xFFFF2BD0.toInt(), 1f, 22f, 3f, 0f, 0f), reveal = Reveal.FADE)),
    )
}

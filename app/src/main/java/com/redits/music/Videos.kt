package com.redits.music

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import com.redits.data.Finder
import com.redits.data.Importer
import com.redits.data.Store
import com.redits.data.toOpus
import com.redits.model.Clip
import com.redits.model.Project
import com.redits.work.Jobs
import com.redits.work.Lane
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What yt-dlp says about one downloadable stream. */
@Serializable
class Format(
    @SerialName("format_id") val id: String,
    val ext: String? = null,
    val vcodec: String? = null,
    val acodec: String? = null,
    val width: Double? = null,
    val height: Double? = null,
    val fps: Double? = null,
    val tbr: Double? = null,
    val filesize: Double? = null,
    @SerialName("filesize_approx") val about: Double? = null,
    @SerialName("dynamic_range") val range: String? = null,
    @SerialName("language_preference") val language: Double? = null,
    val protocol: String? = null,
)

@Serializable
class VideoInfo(
    val title: String? = null,
    val uploader: String? = null,
    val thumbnail: String? = null,
    val duration: Double? = null,
    val formats: List<Format> = emptyList(),
)

/** One choice for the user. [ids] are the streams it takes: one, or picture and sound apart. */
class Quality(val lines: Int, val fps: Double, val ids: List<String>, val sizes: List<Long>) {
    val label get() = (if (lines > 0) "${lines}p" else "Original") + if (fps > 31) " ${fps.roundToInt()}" else ""
    val bytes get() = sizes.sum()
}

/**
 * The best stream of every resolution, largest first. H.264 wins because every phone edits it smoothly. Android joins
 * separate streams without converting the picture, so sound should suit it: AAC with MP4, Opus with WebM.
 */
fun VideoInfo.qualities(): List<Quality> {
    fun size(f: Format) = (f.filesize ?: f.about ?: ((f.tbr ?: 0.0) * 125 * (duration ?: 0.0))).toLong()
    fun codec(f: Format) = f.vcodec.orEmpty().lowercase().let { c ->
        when {
            c.startsWith("avc") || c.startsWith("h264") -> 0
            c.startsWith("hev") || c.startsWith("hvc") || c.startsWith("h265") || c.startsWith("bytevc1") -> 1
            c.startsWith("vp9") || c.startsWith("vp09") -> 2
            c.isEmpty() -> 3
            c.startsWith("av01") -> 4
            else -> 9
        }
    }
    val sounds = formats.filter { it.vcodec == "none" && it.acodec != null && it.acodec != "none" }
    fun best(ok: (Format) -> Boolean) = sounds.filter(ok).maxWithOrNull(compareBy({ it.language ?: 0.0 }, { "drc" !in it.id }, { it.tbr ?: 0.0 }))
    val aac = best { it.acodec!!.startsWith("mp4a") || it.acodec.startsWith("aac") || it.ext == "m4a" }
    val opus = best { it.acodec == "opus" }
    class Choice(val f: Format, val sound: Format?, val rank: Int)
    return formats.filter { it.vcodec != "none" && it.ext != "mhtml" && (it.range == null || it.range == "SDR") && codec(it) < 9 && (it.vcodec != null || it.height != null || it.acodec == null) }.map { f ->
        val split = f.acodec == "none"
        val sound = if (!split) null else if (codec(f) == 2 && f.ext == "webm") opus else aac
        val streamed = f.protocol.orEmpty().startsWith("m3u8")
        // A silent stream is worth taking only when there is no sound to be had at all
        val mute = split && sound == null && (sounds.isNotEmpty() || formats.any { it.acodec != "none" && it.vcodec != "none" })
        Choice(f, sound, (if (mute) 100 else 0) + codec(f) * 4 + (if (streamed) 2 else 0) + if (split) 1 else 0)
    }.groupBy { c ->
        val a = min(c.f.width ?: 0.0, c.f.height ?: 0.0).takeIf { it > 0 } ?: c.f.height ?: 0.0
        // Wide films count by their width, as sites name them
        max(a, max(c.f.width ?: 0.0, c.f.height ?: 0.0) * 9 / 16).roundToInt()
    }.toSortedMap(reverseOrder()).mapNotNull { (lines, l) ->
        val c = l.minWith(compareBy({ it.rank }, { -(it.f.fps ?: 0.0) }, { -(it.f.tbr ?: 0.0) }))
        if (c.rank >= 100) null else listOfNotNull(c.f, c.sound).let { s -> Quality(lines, c.f.fps ?: 0.0, s.map { it.id }, s.map(::size)) }
    }
}

/** The first link in a text, as sharing often copies more than that. */
fun link(text: String): String? =
    Regex("https?://\\S+").find(text)?.value ?: text.trim().takeIf { Regex("[\\w-]+(\\.[\\w-]+)+/\\S+").matches(it) }?.let { "https://$it" }

/** Videos from the web, saved to the Downloads folder of the phone. */
object Videos {
    class Found(val url: String, val info: VideoInfo, val qualities: List<Quality>, internal val raw: String)
    class Done(val uri: Uri, val title: String, val fps: Double)

    /** Downloads the user has not been asked about yet. */
    val done = MutableStateFlow<List<Done>>(emptyList())

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    const val KEY = "video:"

    suspend fun look(context: Context, url: String): Found = withContext(Dispatchers.IO) {
        YtDlp.prepare(context)
        val r = YoutubeDLRequest(url).apply { addOption("--no-playlist"); addOption("--playlist-items", "1"); addOption("--dump-json") }
        val raw = checkNotNull(YtDlp.run(r, "look:$url", url).lineSequence().firstOrNull { it.startsWith("{") }) { "No video found" }
        val info = json.decodeFromString(VideoInfo.serializer(), raw)
        Found(url, info, info.qualities().ifEmpty { error("No video found") }, raw)
    }

    fun download(context: Context, v: Found, q: Quality) {
        val key = KEY + Integer.toHexString("${v.url} ${q.ids}".hashCode())
        val title = v.info.title?.trim().orEmpty().ifEmpty { "Video" }
        Jobs.start(key, title, Lane.NET, q.label) { progress ->
            YtDlp.prepare(context)
            val dir = folder(context, key).apply { mkdirs() }
            try {
                val info = File(dir, "info.json").apply { writeText(v.raw) }
                val r = YoutubeDLRequest(emptyList<String>()).apply {
                    // Saves asking the site again; yt-dlp does that by itself once the links have expired
                    addOption("--load-info-json", info.path)
                    addOption("--no-mtime"); addOption("--fixup", "never")
                    addOption("-f", q.ids.joinToString(","))
                    addOption("-o", "${dir.path}/%(format_id)s.%(ext)s")
                }
                var part = 0
                var last = 0f
                val total = q.bytes.coerceAtLeast(1).toFloat()
                YtDlp.run(r, key, v.url) { p ->
                    if (p < last - 50 && part < q.ids.lastIndex) part++
                    last = p
                    val share = if (q.sizes.all { it > 0 }) q.sizes[part] / total else 1f / q.ids.size
                    val before = if (q.sizes.all { it > 0 }) q.sizes.take(part).sum() / total else part / q.ids.size.toFloat()
                    progress((before + share * p.coerceIn(0f, 100f) / 100) * .9f)
                }
                val files = q.ids.map { id -> checkNotNull(dir.listFiles()?.firstOrNull { it.nameWithoutExtension == id && it.extension != "part" }) { "Download failed" } }
                val uri = store(context, files, title) { progress(.9f + it * .1f) }
                dir.deleteRecursively()
                done.update { it + Done(uri, title, q.fps) }
                // It may be one that a project has been missing
                Finder.check(context)
            } catch (e: Throwable) {
                // After a failure the part that is there helps the next try
                if (!currentCoroutineContext().isActive) dir.deleteRecursively()
                throw e
            }
        }
    }

    private fun folder(context: Context, key: String) = File(context.cacheDir, "videos/${key.substringAfter(':')}")

    /** Gives up on a failed download and what is there of it. */
    fun forget(context: Context, key: String) { Jobs.clearEnded(key); folder(context, key).deleteRecursively() }

    /** Parts of downloads that nobody can retry any more, and logins of runs that were killed. */
    fun tidy(context: Context) { File(context.cacheDir, "videos").deleteRecursively(); Store.dir("tmp").deleteRecursively() }

    private enum class Kind { MP4, WEBM, OTHER }

    private fun kind(f: File): Kind = ByteArray(12).also { b -> f.inputStream().use { it.read(b) } }.let { b ->
        if (String(b, 4, 4, Charsets.ISO_8859_1) == "ftyp") Kind.MP4 else if (b[0] == 0x1A.toByte() && b[1] == 0x45.toByte()) Kind.WEBM else Kind.OTHER
    }

    /** Type of the first picture or sound track in a file, null without one. */
    private fun mime(f: File, type: String): String? {
        val x = MediaExtractor()
        try { x.setDataSource(f.path); return (0 until x.trackCount).firstNotNullOfOrNull { i -> x.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.takeIf { it.startsWith(type) } } } finally { x.release() }
    }

    /** Puts the finished video into Downloads and returns where. */
    suspend fun store(context: Context, files: List<File>, title: String, progress: (Float) -> Unit): Uri {
        val whole = files.size == 1 && kind(files[0]) != Kind.OTHER
        // Some sites put VP9 into MP4, which Android reads but cannot write
        val webm = if (whole) kind(files[0]) == Kind.WEBM else mime(files[0], "video/").let { it == MediaFormat.MIMETYPE_VIDEO_VP9 || it == MediaFormat.MIMETYPE_VIDEO_VP8 }
        val ext = if (webm) "webm" else "mp4"
        val name = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}\\s]+"), " ").trim().trimStart('.').take(80).trim().ifEmpty { "Video" }
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$name.$ext")
            put(MediaStore.Downloads.MIME_TYPE, "video/$ext")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download")
            put(MediaStore.Downloads.IS_PENDING, 1)
        })) { "No storage" }
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { fd ->
                if (whole) files[0].inputStream().use { i -> java.io.FileOutputStream(fd.fileDescriptor).use { i.copyTo(it) } }
                else if (webm && files.firstNotNullOfOrNull { mime(it, "audio/") }.let { it != null && it != MediaFormat.MIMETYPE_AUDIO_OPUS && it != MediaFormat.MIMETYPE_AUDIO_VORBIS }) {
                    // WebM takes no AAC
                    val sound = File(files[0].parentFile, "sound.webm")
                    try {
                        toOpus(context, files.first { mime(it, "audio/") != null }, sound) { progress(it * .7f) }
                        // In this order, as the picture may come with the old sound
                        join(listOf(sound, files[0]), fd.fileDescriptor, true) { progress(.7f + it * .3f) }
                    } finally { sound.delete() }
                }
                else join(files, fd.fileDescriptor, webm, progress)
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private class Stream(val x: MediaExtractor, val format: MediaFormat, broadcast: Boolean) {
        var index = -1
        var more = true
        /** Broadcast streams keep a header on every AAC frame and hand over several at once. */
        val adts = format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC && broadcast
    }

    /** Start and length of the bare frames in [b], or nothing when it does not hold ADTS from start to end. */
    private fun adts(b: ByteBuffer, size: Int): List<Pair<Int, Int>> {
        fun at(i: Int) = b.get(i).toInt() and 255
        val out = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i + 7 <= size) {
            if (at(i) != 0xFF || at(i + 1) and 0xF6 != 0xF0) return emptyList()
            val head = if (at(i + 1) and 1 == 1) 7 else 9
            val n = (at(i + 3) and 3 shl 11) or (at(i + 4) shl 3) or (at(i + 5) shr 5)
            if (n <= head || i + n > size) return emptyList()
            out += i + head to n - head
            i += n
        }
        return if (i == size) out else emptyList()
    }

    /** Copies picture and sound into one file without encoding them again. */
    private suspend fun join(files: List<File>, out: FileDescriptor, webm: Boolean, progress: (Float) -> Unit) {
        val open = mutableListOf<MediaExtractor>()
        val muxer = MediaMuxer(out, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            fun stream(type: String): Stream? = files.firstNotNullOfOrNull { f ->
                val x = MediaExtractor().also { open += it }
                x.setDataSource(f.path)
                (0 until x.trackCount).firstOrNull { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(type) }?.let { x.selectTrack(it); Stream(x, x.getTrackFormat(it), kind(f) == Kind.OTHER) }
            }
            val streams = listOfNotNull(checkNotNull(stream("video/")) { "Unsupported video" }, stream("audio/"))
            val f = streams[0].format
            if (f.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION))
            val length = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1) else 1L
            streams.forEach { it.index = muxer.addTrack(it.format) }
            muxer.start()
            var buffer = ByteBuffer.allocateDirect(1 shl 20)
            val info = MediaCodec.BufferInfo()
            // Encoders put silence before the start of the sound. The muxer would not mark it, and everything would come late
            streams.forEach { s -> while (s.more && s.x.sampleTime < 0) s.more = s.x.advance() }
            // Streams cut from a broadcast do not start at zero
            val zero = streams.filter { it.more }.minOfOrNull { it.x.sampleTime } ?: error("Unsupported video")
            while (true) {
                currentCoroutineContext().ensureActive()
                val s = streams.filter { it.more }.minByOrNull { it.x.sampleTime } ?: break
                val size = s.x.sampleSize.toInt()
                if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size * 2)
                info.set(0, s.x.readSampleData(buffer, 0), s.x.sampleTime - zero, if (s.x.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                val frames = if (s.adts) adts(buffer, info.size) else emptyList()
                if (frames.isEmpty()) muxer.writeSampleData(s.index, buffer, info)
                else frames.forEachIndexed { i, (at, n) ->
                    muxer.writeSampleData(s.index, buffer, MediaCodec.BufferInfo().apply { set(at, n, info.presentationTimeUs + i * 1_024_000_000L / s.format.getInteger(MediaFormat.KEY_SAMPLE_RATE), MediaCodec.BUFFER_FLAG_KEY_FRAME) })
                }
                if (s === streams[0]) progress(info.presentationTimeUs.toFloat() / length)
                s.more = s.x.advance()
            }
            muxer.stop()
        } finally {
            open.forEach { it.release() }
            runCatching { muxer.release() }
        }
    }

    /** A project of the size and frame rate of the video, with the video in it. */
    suspend fun project(context: Context, d: Done, rates: List<Double>): Project = withContext(Dispatchers.IO) {
        val m = checkNotNull(Importer.media(context, d.uri))
        val fps = if (d.fps > 0) rates.minBy { abs(it - d.fps) } else Store.settings.value.fps
        Project(name = d.title.take(60), width = m.displayWidth / 2 * 2, height = m.displayHeight / 2 * 2, fps = fps, clips = listOf(Clip(mediaId = m.id, inUs = 0, outUs = m.durationUs))).also(Store::save)
    }
}

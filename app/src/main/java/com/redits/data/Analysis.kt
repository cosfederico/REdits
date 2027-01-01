package com.redits.data

import android.graphics.Bitmap
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.webkit.MimeTypeMap
import android.opengl.GLES30
import androidx.core.graphics.scale
import com.redits.audio.Pcm
import com.redits.audio.RATE
import com.redits.audio.Resampler
import com.redits.audio.framesToUs
import com.redits.audio.onsetEnvelope
import com.redits.audio.pickPeaks
import com.redits.audio.trackBeats
import com.redits.engine.Egl
import com.redits.engine.FrameRenderer
import com.redits.engine.OES
import com.redits.engine.Program
import com.redits.engine.VideoSource
import com.redits.engine.decodeImage
import com.redits.engine.floats
import com.redits.engine.int
import com.redits.engine.track
import com.redits.model.IMAGE_US
import com.redits.model.Media
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.net.URLConnection
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs

const val WAVE_RATE = 100

/** Reads size, length and rotation. Throws when the file is not playable. */
fun probe(context: Context, id: String, uri: Uri, name: String): Media {
    val type = context.contentResolver.getType(uri) ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(uri.path.orEmpty().substringAfterLast('.').lowercase()) ?: URLConnection.guessContentTypeFromName(uri.path.orEmpty())
    if (type?.startsWith("image/") == true) return decodeImage(context, uri).let { Media(id, uri.toString(), name, false, IMAGE_US, it.width, it.height, hasAudio = false, isImage = true) }
    val x = MediaExtractor()
    try {
        x.setDataSource(context, uri, null)
        val v = x.track("video/")
        val a = x.track("audio/")
        check(v >= 0 || a >= 0) { "Unsupported file" }
        val r = MediaMetadataRetriever()
        val (ms, turn) = try {
            r.setDataSource(context, uri)
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) to
                (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0)
        } finally { r.release() }
        val f = x.getTrackFormat(if (v >= 0) v else a)
        val us = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else ms * 1000
        check(us > 0) { "Unsupported file" }
        fun size(key: String, lo: String, hi: String) =
            if (f.containsKey(lo) && f.containsKey(hi)) f.getInteger(hi) - f.getInteger(lo) + 1 else f.int(key, 0)
        return Media(
            id, uri.toString(), name, v >= 0, us,
            size(MediaFormat.KEY_WIDTH, "crop-left", "crop-right"), size(MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom"), turn, a >= 0,
        )
    } finally { x.release() }
}

/** Decodes the audio track to audio.pcm and writes the waveform overview. */
suspend fun decodeAudio(context: Context, m: Media, progress: (Float) -> Unit) {
    val raw = Store.mediaFile(m.id, "raw.tmp")
    val rate = decodeRaw(context, m, raw) { progress(it * 0.8f) }
    val out = Store.mediaFile(m.id, "audio.pcm")
    if (rate == RATE) check(raw.renameTo(out)) else {
        convert(raw, rate, RATE, Store.mediaFile(m.id, "conv.tmp")) { progress(0.8f + it * 0.2f) }
        raw.delete()
        check(Store.mediaFile(m.id, "conv.tmp").renameTo(out))
    }
    Store.forgetPcm(m.id)
    writeWave(m.id, "audio.pcm", "wave.bin")
}

private suspend fun decodeRaw(context: Context, m: Media, file: File, progress: (Float) -> Unit): Int {
    val x = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        x.setDataSource(context, Uri.parse(m.uri), null)
        val t = x.track("audio/")
        x.selectTrack(t)
        val format = x.getTrackFormat(t)
        val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
        c.configure(format, null, null, 0)
        c.start()
        var rate = format.int(MediaFormat.KEY_SAMPLE_RATE, RATE)
        var channels = format.int(MediaFormat.KEY_CHANNEL_COUNT, 2)
        var float = false
        var written = 0L
        var input = true
        val info = MediaCodec.BufferInfo()
        file.outputStream().buffered(1 shl 18).use { sink ->
            var chunk = ByteArray(0)
            while (true) {
                currentCoroutineContext().ensureActive()
                if (input) c.dequeueInputBuffer(2_000).takeIf { it >= 0 }?.let { i ->
                    val n = x.readSampleData(c.getInputBuffer(i)!!, 0)
                    if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); input = false }
                    else { c.queueInputBuffer(i, 0, n, x.sampleTime, 0); x.advance() }
                }
                val o = c.dequeueOutputBuffer(info, 2_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = c.outputFormat.int(MediaFormat.KEY_SAMPLE_RATE, rate)
                    channels = c.outputFormat.int(MediaFormat.KEY_CHANNEL_COUNT, channels)
                    float = c.outputFormat.int(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_FLOAT
                }
                if (o < 0) continue
                if (info.size > 0) {
                    // Holes in the track (or a late start) become silence, so sound never drifts from the picture
                    val due = info.presentationTimeUs * rate / 1_000_000
                    if (due - written > rate / 40) { repeat((due - written).toInt()) { sink.write(ZERO) }; written = due }
                    val b = c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val frames = info.size / channels / if (float) 4 else 2
                    val skip = if (due < 0) (-due).coerceAtMost(frames.toLong()).toInt() else 0
                    if (chunk.size < frames * 4) chunk = ByteArray(frames * 4)
                    var k = 0
                    val at = info.offset
                    fun s(f: Int, ch: Int): Int = if (float) (b.getFloat(at + (f * channels + ch) * 4) * 32767f).toInt() else b.getShort(at + (f * channels + ch) * 2).toInt()
                    for (f in skip until frames) {
                        val center = if (channels > 2) s(f, 2) * 0.7f else 0f
                        val l = (s(f, 0) + center).toInt().coerceIn(-32768, 32767)
                        val r = (s(f, if (channels > 1) 1 else 0) + center).toInt().coerceIn(-32768, 32767)
                        chunk[k++] = l.toByte(); chunk[k++] = (l shr 8).toByte()
                        chunk[k++] = r.toByte(); chunk[k++] = (r shr 8).toByte()
                    }
                    sink.write(chunk, 0, k)
                    written += frames - skip
                    progress((info.presentationTimeUs.toFloat() / m.durationUs).coerceIn(0f, 1f))
                }
                c.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        return rate
    } finally {
        codec?.release()
        x.release()
    }
}

private val ZERO = ByteArray(4)

/** Encodes the sound of [from] as Opus into the WebM file [to]. */
suspend fun toOpus(context: Context, from: File, to: File, progress: (Float) -> Unit) {
    val raw = File(to.path + ".raw"); val pcm = File(to.path + ".pcm")
    val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    val muxer = MediaMuxer(to.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM)
    try {
        val rate = decodeRaw(context, probe(context, "", Uri.fromFile(from), ""), raw) { progress(it * .5f) }
        if (rate == RATE) check(raw.renameTo(pcm)) else convert(raw, rate, RATE, pcm)
        val src = Pcm(pcm)
        c.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 2).apply { setInteger(MediaFormat.KEY_BIT_RATE, 192_000) }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        val info = MediaCodec.BufferInfo()
        var at = 0L
        var input = true
        while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
            currentCoroutineContext().ensureActive()
            if (input) c.dequeueInputBuffer(2_000).takeIf { it >= 0 }?.let { i ->
                val b = c.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                val n = minOf(src.frames - at, b.capacity() / 4L).toInt()
                for (k in 0 until n * 2) b.putShort(k * 2, src.data[(at * 2).toInt() + k])
                input = at + n < src.frames
                c.queueInputBuffer(i, 0, n * 4, framesToUs(at), if (input) 0 else MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                at += n
                progress(.5f + .5f * at / src.frames.coerceAtLeast(1))
            }
            val o = c.dequeueOutputBuffer(info, 2_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { muxer.addTrack(c.outputFormat); muxer.start() }
            if (o < 0) continue
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(0, c.getOutputBuffer(o)!!, info)
            c.releaseOutputBuffer(o, false)
        }
        muxer.stop()
    } finally {
        c.release()
        runCatching { muxer.release() }
        raw.delete(); pcm.delete()
    }
}

/** Changes the sample rate of a raw stereo file. */
suspend fun convert(from: File, fromRate: Int, toRate: Int, to: File, progress: (Float) -> Unit = {}) {
    val src = Pcm(from)
    val r = Resampler(fromRate, toRate)
    val total = r.outFrames(src.frames)
    val buf = FloatArray(1 shl 15)
    val bytes = ByteBuffer.allocate(buf.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    to.outputStream().use { sink ->
        var f = 0L
        while (f < total) {
            currentCoroutineContext().ensureActive()
            val n = minOf(total - f, buf.size / 2L).toInt()
            r.read(src.data, src.frames, f, n, buf)
            bytes.clear()
            for (i in 0 until n * 2) bytes.putShort((buf[i] * 32768f).toInt().coerceIn(-32768, 32767).toShort())
            sink.write(bytes.array(), 0, n * 4)
            f += n
            progress(f.toFloat() / total)
        }
    }
}

/** Loudest sample of every hundredth of a second. With [minus] it is that of the difference between two files. */
fun writeWave(id: String, pcm: String, wave: String, minus: String? = null) {
    val p = Pcm(Store.mediaFile(id, pcm))
    val less = minus?.let { Pcm(Store.mediaFile(id, it)).data.duplicate() }
    val other = ShortArray(RATE / WAVE_RATE * 2)
    val step = RATE / WAVE_RATE
    val block = ShortArray(step * 2)
    val d = p.data.duplicate()
    val out = ByteArray((p.frames / step).toInt()) {
        d.get(block)
        less?.get(other)
        var m = 0
        for (i in block.indices) m = maxOf(m, abs(block[i] - other[i]))
        (m shr 7).coerceAtMost(127).toByte()
    }
    Store.mediaFile(id, wave).writeBytes(out)
}

fun findBeats(id: String, musicOnly: Boolean = false) {
    val pcm = Store.pcm(id, false) ?: return
    val parts = Store.media.value[id]?.voice.orEmpty()
    val env = onsetEnvelope(pcm.frames, if (musicOnly) pcm.without(Store.pcm(id, true) ?: return, parts) else pcm::mono)
    val peaks = pickPeaks(env)
    val beats = trackBeats(env)
    // More of the voice may have been isolated meanwhile
    Store.updateMedia(id) { if (!musicOnly) it.copy(peaks = peaks, beats = beats) else if (it.voice == parts) it.copy(musicPeaks = peaks, musicBeats = beats) else it }
}

// ---- Picture

/** Filmstrip on disk: small RGBA pictures at a fixed interval. */
class Strip private constructor(val width: Int, val height: Int, val stepUs: Long, private val data: ByteBuffer) {
    val count = (data.capacity() - HEAD) / (width * height * 4)
    fun pixels(i: Int): ByteBuffer = data.duplicate().apply {
        position(HEAD + i.coerceIn(0, count - 1) * width * height * 4)
        limit(position() + width * height * 4)
    }.slice()

    fun picture(i: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels(i)) }

    companion object {
        const val HEAD = 16
        const val FILE = "strip.bin"
        fun open(id: String): Strip? {
            val f = Store.mediaFile(id, FILE)
            if (!f.isFile || f.length() <= HEAD) return null
            val b = RandomAccessFile(f, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }.order(ByteOrder.LITTLE_ENDIAN)
            return Strip(b.getInt(0), b.getInt(4), b.getLong(8), b).takeIf { it.count > 0 }
        }
    }
}

private fun stripWidth(m: Media, h: Int) = (h * m.displayWidth / m.displayHeight.coerceAtLeast(1)).coerceIn(24, 256)
private fun stripHead(w: Int, h: Int, stepUs: Long) = ByteBuffer.allocate(Strip.HEAD).order(ByteOrder.LITTLE_ENDIAN).putInt(w).putInt(h).putLong(stepUs).array()

/** A filmstrip with a single picture. */
fun stripImage(context: Context, m: Media) {
    val h = 96
    val w = stripWidth(m, h)
    val small = decodeImage(context, Uri.parse(m.uri)).scale(w, h)
    val tmp = Store.mediaFile(m.id, "strip.tmp")
    tmp.writeBytes(stripHead(w, h, m.durationUs) + ByteBuffer.allocate(w * h * 4).also(small::copyPixelsToBuffer).array())
    check(tmp.renameTo(Store.mediaFile(m.id, Strip.FILE)))
}

/** One pass over the video that builds the filmstrip and finds cuts inside the footage. */
suspend fun scanVideo(context: Context, m: Media, progress: (Float) -> Unit) {
    val h = 96
    val w = stripWidth(m, h)
    val step = maxOf(500_000L, m.durationUs / 400)
    val egl = Egl()
    val surface = egl.offscreen(w, h)
    var source: VideoSource? = null
    val tmp = Store.mediaFile(m.id, "strip.tmp")
    try {
        egl.use(surface)
        val s = VideoSource(context, Uri.parse(m.uri)).also { source = it }
        val program = Program(FrameRenderer.PICTURE)
        // Upside down on purpose: glReadPixels returns the bottom row first
        val quad = floats(16)
        for ((x, y, uv) in listOf(Triple(-1f, 1f, 0f to 1f), Triple(1f, 1f, 1f to 1f), Triple(-1f, -1f, 0f to 0f), Triple(1f, -1f, 1f to 0f))) {
            val (u, v) = uv
            val (tu, tv) = when (Math.floorMod(m.rotation, 360)) { 90 -> v to 1 - u; 180 -> 1 - u to 1 - v; 270 -> 1 - v to u; else -> u to v }
            quad.put(x).put(y).put(tu).put(1 - tv)
        }
        val px = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        var prev = ByteArray(w * h * 4)
        var cur = ByteArray(w * h * 4)
        val times = mutableListOf<Long>()
        val scores = mutableListOf<Float>()
        tmp.outputStream().buffered().use { sink ->
            sink.write(stripHead(w, h, step))
            var due = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val us = s.advance() ?: break
                program.use()
                GLES30.glViewport(0, 0, w, h)
                program.texture("tex", 0, s.textureId, OES)
                GLES30.glUniformMatrix4fv(program.at("m"), 1, false, s.matrix, 0)
                program.set("adjust", 0f, 0f, 0f, 0f)
                program.quad(quad)
                px.clear()
                GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
                px.get(cur)
                while (us >= due) { sink.write(cur); due += step }
                scores += if (times.isEmpty()) 0f else frameDifference(prev, cur)
                times += us
                val t = prev; prev = cur; cur = t
                progress((us.toFloat() / m.durationUs).coerceIn(0f, 1f))
            }
        }
        check(tmp.renameTo(Store.mediaFile(m.id, Strip.FILE)))
        Store.mediaFile(m.id, "scores.bin").writeBytes(
            ByteBuffer.allocate(times.size * 12).order(ByteOrder.LITTLE_ENDIAN).apply { times.indices.forEach { putLong(times[it]).putFloat(scores[it]) } }.array(),
        )
        rescanCuts(m.id)
    } finally {
        source?.release()
        egl.destroy(surface)
        egl.release()
        tmp.delete()
    }
}

/** Applies the current settings to a scanned video without decoding again. */
fun rescanCuts(id: String) {
    val set = Store.settings.value
    val f = Store.mediaFile(id, "scores.bin").takeIf { it.isFile } ?: return
    val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    val rows = List(b.capacity() / 12) { b.getLong() to b.getFloat() }
    Store.updateMedia(id) { m -> m.copy(scenes = if (set.detectCuts) findCuts(rows.map { it.first }, rows.map { it.second }, set.sceneSensitivity) else emptyList()) }
}

/** Mean change of luma and chroma between two RGBA pictures, 0..255. */
fun frameDifference(a: ByteArray, b: ByteArray): Float {
    var sum = 0L
    var i = 0
    while (i < a.size) {
        val dr = (a[i].toInt() and 255) - (b[i].toInt() and 255)
        val dg = (a[i + 1].toInt() and 255) - (b[i + 1].toInt() and 255)
        val db = (a[i + 2].toInt() and 255) - (b[i + 2].toInt() and 255)
        val dy = (dr * 54 + dg * 183 + db * 19) shr 8
        sum += abs(dy) + (abs(dr - dy) + abs(db - dy)) / 2
        i += 4
    }
    return sum.toFloat() / (a.size / 4)
}

/** A cut stands out from its neighbours; steady motion raises them all and is ignored. */
fun findCuts(times: List<Long>, scores: List<Float>, sensitivity: Float): List<Long> {
    val floor = 32f - 26f * sensitivity
    val ratio = 4f - 2f * sensitivity
    val out = mutableListOf<Long>()
    for (i in 1 until scores.size) {
        if (scores[i] < floor) continue
        val near = (i - 3..i + 3).filter { it != i && it in 1 until scores.size }.map { scores[it] }.sorted()
        // The highest neighbour is dropped so two cuts close together both count
        val around = if (near.size > 1) near.dropLast(1).average().toFloat() else 0f
        if (scores[i] >= ratio * maxOf(around, 1f) && (out.isEmpty() || times[i] - out.last() > 150_000)) out += times[i]
    }
    return out
}

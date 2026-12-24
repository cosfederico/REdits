package com.redits.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import com.redits.audio.Mixer
import com.redits.audio.RATE
import com.redits.audio.framesToUs
import com.redits.audio.usToFrames
import com.redits.data.Store
import com.redits.data.VideoFormat
import com.redits.model.Project
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

data class ExportSpec(val format: VideoFormat, val width: Int, val height: Int, val mbps: Float, val audioKbps: Int)

object Exporter {
    /** Android's AAC encoder puts two frames of silence before the sound and MediaMuxer does not mark them. */
    private const val AAC_PRIMING_PACKETS = 2

    /** Project size scaled so its short side is [side] (0 keeps it), rounded to even numbers. */
    fun size(p: Project, side: Int): Pair<Int, Int> {
        val k = if (side == 0) 1.0 else side.toDouble() / min(p.width, p.height)
        fun even(v: Int) = ((v * k) / 2).roundToInt().coerceAtLeast(8) * 2
        return even(p.width) to even(p.height)
    }

    /** Roughly 0.11 bits per pixel for H.264, less for the newer codecs. */
    fun defaultMbps(f: VideoFormat, w: Int, h: Int, fps: Double): Float {
        val bits = w * h * fps * if (f == VideoFormat.H264) 0.17 else 0.11
        return (bits / 1_000_000).toFloat().coerceIn(1f, 150f)
    }

    private fun video(s: ExportSpec, fps: Double) = MediaFormat.createVideoFormat(s.format.mime, s.width, s.height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, (s.mbps * 1_000_000).toInt())
        setFloat(MediaFormat.KEY_FRAME_RATE, fps.toFloat())
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }

    /** Name of an encoder that can do this size, or null. */
    fun encoder(s: ExportSpec): String? =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(MediaFormat.createVideoFormat(s.format.mime, s.width, s.height))

    suspend fun run(context: Context, p: Project, s: ExportSpec, progress: (Float) -> Unit): Uri {
        val ext = if (s.format.webm) "webm" else "mp4"
        val name = p.name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "REdits" }
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name ${System.currentTimeMillis() / 1000}.$ext")
            put(MediaStore.Video.Media.MIME_TYPE, "video/$ext")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/REdits")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        })) { "No storage" }
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { fd ->
                val muxer = MediaMuxer(fd.fileDescriptor, if (s.format.webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try { encode(context, p, s, muxer, progress) } finally { runCatching { muxer.release() } }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private class Track(val codec: MediaCodec, var skip: Int = 0) {
        val shiftUs = framesToUs(skip * 1024L)
        var index = -1
        var done = false
        val waiting = ArrayDeque<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    }

    private suspend fun encode(context: Context, p: Project, s: ExportSpec, muxer: MediaMuxer, progress: (Float) -> Unit) {
        val video = Track(MediaCodec.createByCodecName(checkNotNull(encoder(s)) { "Format not supported" }))
        val audio = Track(MediaCodec.createEncoderByType(if (s.format.webm) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_AAC),
            if (s.format.webm) 0 else AAC_PRIMING_PACKETS)
        val tracks = listOf(video, audio)
        val info = MediaCodec.BufferInfo()
        var started = false

        fun drain(t: Track, wait: Long) {
            while (!t.done) {
                val i = t.codec.dequeueOutputBuffer(info, wait)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    t.index = muxer.addTrack(t.codec.outputFormat)
                    if (tracks.all { it.index >= 0 }) {
                        muxer.start(); started = true
                        tracks.forEach { q -> q.waiting.forEach { (b, bi) -> muxer.writeSampleData(q.index, b, bi) }; q.waiting.clear() }
                    }
                    continue
                }
                if (i < 0) return
                val b = t.codec.getOutputBuffer(i)!!
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && t.skip-- <= 0) {
                    info.presentationTimeUs = maxOf(0, info.presentationTimeUs - t.shiftUs)
                    b.position(info.offset); b.limit(info.offset + info.size)
                    if (started) muxer.writeSampleData(t.index, b, info)
                    else t.waiting += ByteBuffer.allocateDirect(info.size).put(b).apply { flip() } to
                        MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) t.done = true
                t.codec.releaseOutputBuffer(i, false)
            }
        }

        val egl = Egl()
        val idle = egl.offscreen(1, 1)
        var frames: FrameRenderer? = null
        try {
            video.codec.configure(video(s, p.fps), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = video.codec.createInputSurface()
            video.codec.start()
            audio.codec.configure(MediaFormat.createAudioFormat(if (s.format.webm) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, s.audioKbps * 1000)
                if (!s.format.webm) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audio.codec.start()

            val window = egl.window(surface)
            egl.use(window)
            val renderer = FrameRenderer(context).also { frames = it }
            val mixer = Mixer(Store::isolated, Store::pcm)
            val total = p.frameCount
            val media = Store.media.value
            val soundEnd = usToFrames(p.frameToUs(total))
            var sound = 0L
            var soundDone = false
            var mix = FloatArray(0)

            /** Queues sound up to [untilUs] so both tracks grow together. */
            fun feed(untilUs: Long) {
                while (!soundDone && framesToUs(sound) <= untilUs) {
                    val i = audio.codec.dequeueInputBuffer(0)
                    if (i < 0) return
                    val b = audio.codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                    b.clear()
                    val n = min(min(soundEnd - sound, 1024L), b.capacity() / 4L).toInt()
                    if (mix.size < n * 2) mix = FloatArray(n * 2)
                    mixer.mix(p, sound, n, mix)
                    for (k in 0 until n * 2) b.putShort((mix[k] * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                    val at = framesToUs(sound)
                    sound += n
                    soundDone = sound >= soundEnd
                    audio.codec.queueInputBuffer(i, 0, n * 4, at, if (soundDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    drain(audio, 0)
                }
            }

            for (n in 0 until total) {
                currentCoroutineContext().ensureActive()
                val us = p.frameToUs(n)
                renderer.draw(p, media, us, s.width, s.height)
                egl.time(window, us * 1000)
                egl.swap(window)
                drain(video, 0)
                feed(us + 500_000)
                drain(audio, 0)
                progress((n + 1f) / total)
            }
            video.codec.signalEndOfInputStream()
            val deadline = System.nanoTime() + 60_000_000_000
            while (tracks.any { !it.done }) {
                currentCoroutineContext().ensureActive()
                check(System.nanoTime() < deadline) { "Encoder stalled" }
                feed(Long.MAX_VALUE)
                tracks.forEach { drain(it, 5_000) }
            }
            muxer.stop()
        } finally {
            egl.use(idle)
            frames?.release()
            egl.release()
            tracks.forEach { it.codec.release() }
        }
    }
}

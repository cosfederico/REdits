package com.redits.engine

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface

fun MediaFormat.int(key: String, or: Int): Int = if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(or) else or

fun MediaExtractor.track(prefix: String): Int =
    (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(prefix) } ?: -1

/**
 * Decodes one video and shows the frame that covers a requested source time in a GL texture.
 * [prepare] may run on any thread; [show] and [release] need the GL thread.
 */
class VideoSource(context: Context, uri: Uri) {
    private class Out(val index: Int, val us: Long)

    private val extractor = MediaExtractor().apply { setDataSource(context, uri, null) }
    private val texture = SurfaceTexture(false)
    private val surface = Surface(texture)
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var held: Out? = null
    private var next: Out? = null
    private var shownUs = NONE
    private var coverFrom = NONE
    private var inputDone = false
    private var outputDone = false
    private var arrived = 0
    private val lock = Object()

    var textureId = 0; private set
    val matrix = FloatArray(16)

    init {
        val track = extractor.track("video/")
        check(track >= 0) { "No video track" }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        // The renderer applies rotation itself, decoders disagree on whether they do
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        val transfer = format.int(MediaFormat.KEY_COLOR_TRANSFER, 0)
        if (Build.VERSION.SDK_INT >= 31 && (transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084))
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        texture.setOnFrameAvailableListener({ synchronized(lock) { arrived++; lock.notifyAll() } }, callbacks)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release(); surface.release(); texture.release(); extractor.release()
            throw e
        }
    }

    private fun seek(us: Long) {
        held = null; next = null
        codec.flush()
        extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        inputDone = false; outputDone = false
        shownUs = NONE; coverFrom = NONE
    }

    /** Next decoded frame, or null at the end of the stream. */
    private fun dequeue(): Out? {
        val deadline = System.nanoTime() + 4_000_000_000
        while (!outputDone) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(0)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 4_000)
            if (o >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                if (info.size > 0) return Out(o, info.presentationTimeUs)
                codec.releaseOutputBuffer(o, false)
            }
            check(System.nanoTime() < deadline) { "Decoder stalled" }
        }
        return null
    }

    /** Decodes up to the frame that covers [us] without showing it. */
    fun prepare(us: Long) {
        val at = held?.us ?: shownUs
        if (at == NONE || us < coverFrom || us > at + 1_500_000) seek(us)
        while (true) {
            val n = next ?: dequeue()?.also { next = it } ?: break
            val first = held == null && shownUs == NONE
            if (!first && n.us > us) break
            held?.let { codec.releaseOutputBuffer(it.index, false) }
            held = n; next = null
            coverFrom = minOf(n.us, us)
        }
    }

    fun covers(us: Long): Boolean = (held?.us ?: shownUs).let { it != NONE && us >= coverFrom && us <= it + 1_500_000 }

    fun show(us: Long) {
        attach()
        prepare(us)
        present()
    }

    /** Shows the following frame. Returns its time, or null at the end. */
    fun advance(): Long? {
        attach()
        if (held == null) held = next?.also { next = null } ?: dequeue() ?: return null
        present()
        return shownUs
    }

    private fun attach() {
        if (textureId == 0) {
            textureId = newTexture(OES)
            texture.attachToGLContext(textureId)
        }
    }

    private fun present() {
        val f = held ?: return
        val before = synchronized(lock) { arrived }
        codec.releaseOutputBuffer(f.index, true)
        held = null
        shownUs = f.us
        synchronized(lock) {
            val end = System.nanoTime() + 1_000_000_000
            while (arrived == before && System.nanoTime() < end) lock.wait(100)
        }
        texture.updateTexImage()
        texture.getTransformMatrix(matrix)
    }

    fun release() {
        runCatching { codec.stop() }
        codec.release()
        surface.release()
        texture.release()
        extractor.release()
        if (textureId != 0) GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
        val callbacks = Handler(HandlerThread("frames").apply { start() }.looper)
    }
}

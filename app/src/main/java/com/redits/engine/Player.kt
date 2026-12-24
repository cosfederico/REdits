package com.redits.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.opengl.EGLSurface
import android.util.Log
import android.view.Surface
import com.redits.audio.Mixer
import com.redits.audio.RATE
import com.redits.audio.framesToUs
import com.redits.audio.usToFrames
import com.redits.data.Store
import com.redits.model.Project
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/** Peak level per channel (1 = full scale) and whether it went over since playback began. */
data class Level(val left: Float = 0f, val right: Float = 0f, val clipped: Boolean = false)

/** Real-time preview. Sound is the clock; the picture shows whichever frame that clock is on. [position] is always the start of a frame. */
class Player(private val context: Context, @Volatile private var project: Project) {
    private class Sound(val track: AudioTrack, val startFrame: Long) { @Volatile var stop = false }

    private val lock = Object()
    private val _position = MutableStateFlow(0L)
    private val _playing = MutableStateFlow(false)
    private val _level = MutableStateFlow(Level())
    val position: StateFlow<Long> = _position
    val playing: StateFlow<Boolean> = _playing
    val level: StateFlow<Level> = _level

    private var dirty = true
    private var closed = false
    private var surfaceChange: Triple<Surface?, IntArray, CountDownLatch>? = null
    @Volatile private var uncropped: String? = null
    @Volatile private var sound: Sound? = null
    @Volatile var loop = false

    private val renderer = thread(name = "render") { renderLoop() }

    fun update(p: Project, uncroppedClip: String? = null) {
        project = p
        // Another frame rate has other frames
        if (!_playing.value) _position.value = p.toFrame(_position.value)
        uncropped = uncroppedClip
        redraw()
    }

    fun redraw() = synchronized(lock) { dirty = true; lock.notifyAll() }

    fun setSurface(s: Surface?, w: Int = 0, h: Int = 0) {
        val done = CountDownLatch(1)
        synchronized(lock) { surfaceChange = Triple(s, intArrayOf(w, h), done); lock.notifyAll() }
        // The system destroys the surface as soon as this returns
        if (s == null) done.await(2, TimeUnit.SECONDS)
    }

    fun seek(us: Long) {
        val resume = _playing.value
        if (resume) pause()
        _position.value = project.toFrame(us.coerceIn(0, project.durationUs))
        redraw()
        if (resume) play()
    }

    fun play() {
        val p = project
        if (_playing.value || p.durationUs <= 0) return
        val from = if (_position.value >= p.durationUs - p.frameUs) 0L else _position.value
        _position.value = from
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(format).setBufferSizeInBytes(maxOf(min, RATE / 12 * 8)).build()
        val s = Sound(track, usToFrames(from))
        sound = s
        _level.value = Level()
        _playing.value = true
        thread(name = "sound", priority = Thread.MAX_PRIORITY) { soundLoop(s) }
        redraw()
    }

    fun pause() {
        val s = sound ?: return
        _position.value = project.let { it.frameToUs(it.frameAt(clock(s).coerceIn(0, it.durationUs))) }
        s.stop = true
        sound = null
        _playing.value = false
        _level.value = _level.value.copy(left = 0f, right = 0f)
        redraw()
    }

    fun close() {
        pause()
        synchronized(lock) { closed = true; lock.notifyAll() }
        renderer.join(3000)
    }

    private fun soundLoop(s: Sound) {
        val mixer = Mixer(Store::isolated, Store::pcm)
        val n = RATE / 50
        val buf = FloatArray(n * 2)
        var frame = s.startFrame
        try {
            s.track.play()
            while (!s.stop) {
                mixer.mix(project, frame, n, buf)
                var l = 0f; var r = 0f
                for (i in 0 until n) {
                    l = maxOf(l, abs(buf[i * 2])); r = maxOf(r, abs(buf[i * 2 + 1]))
                    buf[i * 2] = buf[i * 2].coerceIn(-1f, 1f); buf[i * 2 + 1] = buf[i * 2 + 1].coerceIn(-1f, 1f)
                }
                if (s.track.write(buf, 0, n * 2, AudioTrack.WRITE_BLOCKING) < 0) break
                if (!s.stop) _level.value = Level(l, r, _level.value.clipped || l > 1f || r > 1f)
                frame += n
            }
        } finally {
            runCatching { s.track.pause(); s.track.flush() }
            s.track.release()
        }
    }

    private val stamp = AudioTimestamp()

    /** Timeline time being heard now. */
    private fun clock(s: Sound): Long = runCatching {
        val head = s.track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        val heard = if (s.track.getTimestamp(stamp) && stamp.framePosition > 0)
            stamp.framePosition + (System.nanoTime() - stamp.nanoTime) * RATE / 1_000_000_000 else 0L
        framesToUs(s.startFrame + heard.coerceIn(0, head))
    }.getOrDefault(_position.value)

    private fun renderLoop() {
        val egl = Egl()
        val idle = egl.offscreen(1, 1)
        egl.use(idle)
        val frames = FrameRenderer(context)
        var window: EGLSurface? = null
        var size = intArrayOf(0, 0)
        var last = -1L
        while (true) {
            var force = false
            synchronized(lock) {
                while (!closed && surfaceChange == null && !dirty && sound == null) lock.wait()
                surfaceChange?.let { (s, wh, done) ->
                    egl.use(idle)
                    window?.let(egl::destroy)
                    window = s?.let { runCatching { egl.window(it) }.getOrNull() }
                    window?.let(egl::use)
                    // Without a window nothing plays, so give the decoders back
                    if (window == null) frames.closeSources()
                    size = wh
                    surfaceChange = null
                    dirty = true
                    done.countDown()
                }
                force = dirty
                dirty = false
            }
            if (closed) break
            val p = project
            val s = sound
            val us = if (s != null) clock(s) else _position.value
            if (s != null && us >= p.durationUs) {
                pause()
                _position.value = if (loop) 0L else p.toFrame(p.durationUs)
                if (loop) play()
                continue
            }
            val frame = p.frameAt(us)
            if (!force && frame == last) { Thread.sleep(2); continue }
            val w = window
            if (w != null) try {
                // The end of the timeline keeps showing the last frame
                frames.draw(p, Store.media.value, p.frameToUs(minOf(frame, p.frameCount - 1)), size[0], size[1], uncropped = uncropped)
                egl.swap(w)
            } catch (e: Exception) {
                Log.e("Player", "Frame failed", e)
                frames.closeSources()
            } else Thread.sleep(5)
            last = frame
            if (s != null && s === sound) _position.value = p.frameToUs(frame)
        }
        frames.release()
        window?.let(egl::destroy)
        egl.destroy(idle)
        egl.release()
    }
}

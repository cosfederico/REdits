package com.redits.audio

import com.redits.model.Fade
import com.redits.model.Part
import com.redits.model.Project
import com.redits.model.Sound
import com.redits.model.VOLUME
import com.redits.model.percent
import com.redits.model.tracks
import com.redits.model.value
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel

/** Decoded audio on disk: 48 kHz stereo 16-bit, memory mapped. */
class Pcm(file: File) {
    val data: ShortBuffer = RandomAccessFile(file, "r").use {
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    }
    val frames: Long = (data.limit() / 2).toLong()

    /** Adds [count] frames from [first] into [out], ignoring anything outside the file. */
    fun addTo(out: FloatArray, outFrame: Int, first: Long, count: Int, gain: Float, tmp: ShortArray, fade: Fade? = null, fadeFrame: Long = 0) {
        val a = maxOf(first, 0L)
        val b = minOf(first + count, frames)
        if (b <= a) return
        val n = ((b - a) * 2).toInt()
        data.duplicate().apply { position((a * 2).toInt()) }.get(tmp, 0, n)
        val o = (outFrame + (a - first).toInt()) * 2
        val g = gain / 32768f
        if (fade == null || fade.none) { for (i in 0 until n) out[o + i] += tmp[i] * g; return }
        val t = fadeFrame + a - first
        for (i in 0 until n / 2) {
            val k = g * fade.at((t + i).toDouble())
            out[o + i * 2] += tmp[i * 2] * k
            out[o + i * 2 + 1] += tmp[i * 2 + 1] * k
        }
    }

    fun mono(first: Long, out: FloatArray) {
        for (i in out.indices) {
            val f = first + i
            out[i] = if (f < 0 || f >= frames) 0f else (data[(f * 2).toInt()] + data[(f * 2 + 1).toInt()]) / 65536f
        }
    }
}

/**
 * Sums every sound of a project. Preview, export, captions and meters all read from here. [isolated] tells whether the voice in
 * all of a sound is known; until then the original plays in place of what is left without it.
 */
class Mixer(private val isolated: (Sound) -> Boolean = { true }, private val pcm: (mediaId: String, voice: Boolean) -> Pcm?) {
    private var tmp = ShortArray(0)
    private var wide = FloatArray(0)
    private val speeds = HashMap<Int, Resampler>()
    private val stretchers = HashMap<Pair<List<Pcm>, Int>, Stretcher>()

    fun mix(p: Project, first: Long, count: Int, out: FloatArray, music: Boolean = true) {
        out.fill(0f, 0, count * 2)
        p.tracks.forEach { t -> if (!t.muted) t.clips.forEach { add(it, it.startUs, first, count, out) } }
        if (music) {
            val end = usToFrames(p.durationUs)
            val n = (end - first).coerceIn(0, count.toLong()).toInt()
            p.audio.forEach { add(it, it.startUs, first, n, out) }
        }
    }

    private fun add(s: Sound, startUs: Long, first: Long, count: Int, out: FloatArray) {
        if (s.muted) return
        val from = usToFrames(startUs)
        val to = usToFrames(startUs + s.durationUs)
        val a = maxOf(from, first)
        val b = minOf(to, first + count)
        if (b <= a) return
        val src = layers(s).ifEmpty { return }
        val fade = Fade((to - from).toDouble(), usToFrames(s.fadeInUs).toDouble(), usToFrames(s.fadeOutUs).toDouble(), s.keys[VOLUME]?.let { k -> { t -> dbToGain(k.value(s.inUs + framesToUs(t.toLong()), 0)) } })
        read(src, s, out, (a - first).toInt(), usToFrames(s.inUs) + a - from, (b - a).toInt(), if (VOLUME in s.keys) 1f else dbToGain(s.gainDb), fade, a - from)
    }

    /** The files a sound is made of. The second one is taken away from the first. */
    private fun layers(s: Sound): List<Pcm> {
        val all = listOfNotNull(pcm(s.mediaId, s.part == Part.VOICE))
        return if (s.part != Part.REST || all.isEmpty() || !isolated(s)) all else all + listOfNotNull(pcm(s.mediaId, true))
    }

    private fun raw(src: List<Pcm>, out: FloatArray, at: Int, first: Long, count: Int, gain: Float, fade: Fade? = null, fadeFrame: Long = 0) {
        if (tmp.size < count * 2) tmp = ShortArray(count * 2)
        src.forEachIndexed { i, p -> p.addTo(out, at, first, count, if (i == 0) gain else -gain, tmp, fade, fadeFrame) }
    }

    /** [first] and [fadeFrame] count frames at the speed of the sound. */
    private fun read(src: List<Pcm>, s: Sound, out: FloatArray, at: Int, first: Long, count: Int, gain: Float, fade: Fade?, fadeFrame: Long) {
        if (s.percent == 100) return raw(src, out, at, first, count, gain, fade, fadeFrame)
        if (wide.size < count * 2) wide = FloatArray(count * 2)
        fun add(gain: Float) {
            for (i in 0 until count) {
                val k = if (fade == null || fade.none) gain else gain * fade.at((fadeFrame + i).toDouble())
                out[(at + i) * 2] += wide[i * 2] * k
                out[(at + i) * 2 + 1] += wide[i * 2 + 1] * k
            }
        }
        if (s.keepPitch) {
            stretchers.getOrPut(src to s.percent) { Stretcher(s.percent) { f, n, o -> o.fill(0f, 0, n * 2); raw(src, o, 0, f, n, 1f) } }.read(first, count, wide)
            add(gain)
        } else src.forEachIndexed { i, p ->
            speeds.getOrPut(s.percent) { Resampler(s.percent, 100) }.read(p.data, p.frames, first, count, wide)
            add(if (i == 0) gain else -gain)
        }
    }

    fun loudness(s: Sound): Loudness {
        val meter = LoudnessMeter()
        val src = layers(s).ifEmpty { return meter.result() }
        val buf = FloatArray(RATE / 5)
        var f = usToFrames(s.inUs)
        val end = usToFrames(s.outUs)
        while (f < end) {
            val n = minOf(end - f, buf.size / 2L).toInt()
            buf.fill(0f)
            read(src, s, buf, 0, f, n, 1f, null, 0)
            meter.add(buf, n)
            f += n
        }
        return meter.result()
    }
}

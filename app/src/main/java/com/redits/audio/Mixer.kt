package com.redits.audio

import com.redits.model.Fade
import com.redits.model.OFF_DB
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

/** A file and how loud it is in a sum. */
private typealias Layer = Pair<Pcm, Float>

/**
 * Sums every sound of a project. Preview, export, captions and meters all read from here. [isolated] tells whether the voice in
 * all of a sound is known; until then the original plays in place of what is left without it.
 */
class Mixer(private val isolated: (Sound) -> Boolean = { true }, private val pcm: (mediaId: String, voice: Boolean) -> Pcm?) {
    private var tmp = ShortArray(0)
    private var wide = FloatArray(0)
    private val speeds = HashMap<Int, Resampler>()
    private val stretchers = HashMap<Pair<List<Layer>, Int>, Stretched>()

    /** Lines up the windows by [guide], so they stay in place when the levels of the [now] playing parts change. */
    private inner class Stretched(percent: Int, guide: List<Layer>) {
        var now = guide
        private fun source(l: () -> List<Layer>) = { f: Long, n: Int, o: FloatArray -> o.fill(0f, 0, n * 2); raw(l(), o, 0, f, n, 1f) }
        val stretcher = Stretcher(percent, source { guide }, source { now })
    }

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

    /** The files a sound is made of. What is not voice is the original without the voice. [flat] leaves out the levels of both. */
    private fun layers(s: Sound, flat: Boolean = false): List<Layer> {
        fun gain(db: Float) = if (flat) 1f else if (db <= OFF_DB) 0f else dbToGain(db)
        if (s.part == Part.VOICE) return listOfNotNull(pcm(s.mediaId, true)).map { it to gain(s.voiceDb) }
        val all = pcm(s.mediaId, false) ?: return emptyList()
        val rest = gain(s.restDb); val voice = if (s.part == Part.REST) 0f else gain(s.voiceDb)
        return if (rest == 1f && voice == 1f || !isolated(s)) listOf(all to 1f) else listOf(all to rest) + listOfNotNull(pcm(s.mediaId, true)).map { it to voice - rest }
    }

    private fun raw(src: List<Layer>, out: FloatArray, at: Int, first: Long, count: Int, gain: Float, fade: Fade? = null, fadeFrame: Long = 0) {
        if (tmp.size < count * 2) tmp = ShortArray(count * 2)
        src.forEach { (p, level) -> p.addTo(out, at, first, count, gain * level, tmp, fade, fadeFrame) }
    }

    /** [first] and [fadeFrame] count frames at the speed of the sound. */
    private fun read(src: List<Layer>, s: Sound, out: FloatArray, at: Int, first: Long, count: Int, gain: Float, fade: Fade?, fadeFrame: Long) {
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
            layers(s, flat = true).let { guide -> stretchers.getOrPut(guide to s.percent) { Stretched(s.percent, guide) } }.apply { now = src }.stretcher.read(first, count, wide)
            add(gain)
        } else src.forEach { (p, level) ->
            speeds.getOrPut(s.percent) { Resampler(s.percent, 100) }.read(p.data, p.frames, first, count, wide)
            add(gain * level)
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

package com.redits.audio

import com.redits.model.Span
import com.redits.model.Fade
import com.redits.model.OFF_DB
import com.redits.model.REST
import com.redits.model.VOICE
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

    /** Like [mono], without the [voice] in those [parts] where that was isolated. Elsewhere it is the whole sound. */
    fun without(voice: Pcm, parts: List<Span>): (Long, FloatArray) -> Unit {
        val spans = parts.map { usToFrames(it.from) to usToFrames(it.to) }
        var tmp = FloatArray(0)
        return { first, out ->
            if (tmp.size != out.size) tmp = FloatArray(out.size)
            mono(first, out); voice.mono(first, tmp)
            spans.forEach { (a, b) -> for (i in maxOf(0L, a - first).toInt() until minOf(out.size.toLong(), b - first).toInt()) out[i] -= tmp[i] }
        }
    }

    fun mono(first: Long, out: FloatArray) {
        for (i in out.indices) {
            val f = first + i
            out[i] = if (f < 0 || f >= frames) 0f else (data[(f * 2).toInt()] + data[(f * 2 + 1).toInt()]) / 65536f
        }
    }
}

/** A file and how loud it is in a sum. When that changes, [level] tells it for every frame after the start of the sound. */
private class Layer(val pcm: Pcm, val gain: Float, val level: ((Double) -> Float)? = null)

/**
 * Sums every sound of a project. Preview, export, captions and meters all read from here. [isolated] tells whether the voice in
 * all of a sound is known; until then the original plays in place of what is left without it.
 */
class Mixer(private val isolated: (Sound) -> Boolean = { true }, private val pcm: (mediaId: String, voice: Boolean) -> Pcm?) {
    private var tmp = ShortArray(0)
    private var wide = FloatArray(0)
    private val speeds = HashMap<Int, Resampler>()
    private val stretchers = HashMap<Triple<List<Pcm>, Int, Part>, Stretched>()

    /** Lines up the windows by [guide], so they are the same for all layers and stay in place when levels change. Plays [now]. */
    private inner class Stretched(percent: Int, guide: List<Layer>) {
        var now = guide[0].pcm
        private fun source(l: () -> List<Layer>) = { f: Long, n: Int, o: FloatArray -> o.fill(0f, 0, n * 2); raw(l(), o, f, n) }
        val stretcher = Stretcher(percent, source { guide }, source { listOf(Layer(now, 1f)) })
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
        val volume = s.over(VOLUME, ::dbToGain)
        read(src, s, out, (a - first).toInt(), usToFrames(s.inUs) + a - from, (b - a).toInt(), if (volume != null) 1f else dbToGain(s.gainDb), a - from) { level ->
            Fade((to - from).toDouble(), usToFrames(s.fadeInUs).toDouble(), usToFrames(s.fadeOutUs).toDouble(), if (volume == null || level == null) volume ?: level else { t -> volume(t) * level(t) })
        }
    }

    /** What the keyframes of a level make of it, by frames after the start of the sound. */
    private fun Sound.over(id: String, gain: (Float) -> Float): ((Double) -> Float)? = keys[id]?.let { k -> { t -> gain(k.value(inUs + framesToUs(t.toLong()), 0)) } }

    /** The files a sound is made of. What is not voice is the original without the voice. [flat] leaves out the levels of both. */
    private fun layers(s: Sound, flat: Boolean = false): List<Layer> {
        fun gain(db: Float) = if (flat) 1f else if (db <= OFF_DB) 0f else dbToGain(db)
        fun over(id: String) = if (flat) null else s.over(id, ::gain)
        if (s.part == Part.VOICE) return listOfNotNull(pcm(s.mediaId, true)).map { Layer(it, gain(s.voiceDb), over(VOICE)) }.map { if (it.level == null) it else Layer(it.pcm, 1f, it.level) }
        val all = pcm(s.mediaId, false) ?: return emptyList()
        val rest = gain(s.restDb); val voice = if (s.part == Part.REST) 0f else gain(s.voiceDb)
        val restAt = over(REST); val voiceAt = if (s.part == Part.REST) null else over(VOICE)
        if (!isolated(s) || rest == 1f && voice == 1f && restAt == null && voiceAt == null) return listOf(Layer(all, 1f))
        val only = pcm(s.mediaId, true) ?: return listOf(Layer(all, 1f))
        return listOf(if (restAt == null) Layer(all, rest) else Layer(all, 1f, restAt),
            if (restAt == null && voiceAt == null) Layer(only, voice - rest) else Layer(only, 1f) { t -> (voiceAt?.invoke(t) ?: voice) - (restAt?.invoke(t) ?: rest) })
    }

    private fun raw(src: List<Layer>, out: FloatArray, first: Long, count: Int) {
        if (tmp.size < count * 2) tmp = ShortArray(count * 2)
        src.forEach { it.pcm.addTo(out, 0, first, count, it.gain, tmp) }
    }

    /** [first] and [fadeFrame] count frames at the speed of the sound. [fading] makes the fade of a layer from its level. */
    private fun read(src: List<Layer>, s: Sound, out: FloatArray, at: Int, first: Long, count: Int, gain: Float, fadeFrame: Long, fading: (level: ((Double) -> Float)?) -> Fade) {
        if (s.percent == 100) {
            if (tmp.size < count * 2) tmp = ShortArray(count * 2)
            return src.forEach { it.pcm.addTo(out, at, first, count, gain * it.gain, tmp, fading(it.level), fadeFrame) }
        }
        if (wide.size < count * 2) wide = FloatArray(count * 2)
        fun add(l: Layer) {
            val fade = fading(l.level); val gain = gain * l.gain
            for (i in 0 until count) {
                val k = if (fade.none) gain else gain * fade.at((fadeFrame + i).toDouble())
                out[(at + i) * 2] += wide[i * 2] * k
                out[(at + i) * 2 + 1] += wide[i * 2 + 1] * k
            }
        }
        if (s.keepPitch) {
            val guide = layers(s, flat = true)
            val one = stretchers.getOrPut(Triple(guide.map { it.pcm }, s.percent, s.part)) { Stretched(s.percent, guide) }
            src.forEach { one.now = it.pcm; one.stretcher.read(first, count, wide); add(it) }
        } else src.forEach {
            speeds.getOrPut(s.percent) { Resampler(s.percent, 100) }.read(it.pcm.data, it.pcm.frames, first, count, wide)
            add(it)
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
            read(src, s, buf, 0, f, n, 1f, f - usToFrames(s.inUs)) { Fade((end - usToFrames(s.inUs)).toDouble(), 0.0, 0.0, it) }
            meter.add(buf, n)
            f += n
        }
        return meter.result()
    }
}

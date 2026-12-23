package com.redits.audio

import com.redits.model.Fade
import com.redits.model.Project
import com.redits.model.Sound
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

/** Sums every sound of a project. Preview, export, captions and meters all read from here. */
class Mixer(private val pcm: (mediaId: String, voice: Boolean) -> Pcm?) {
    private var tmp = ShortArray(0)

    fun mix(p: Project, first: Long, count: Int, out: FloatArray, music: Boolean = true) {
        out.fill(0f, 0, count * 2)
        if (tmp.size < count * 2) tmp = ShortArray(count * 2)
        var start = 0L
        p.clips.forEach { c ->
            add(c, start, first, count, out)
            start += c.durationUs
        }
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
        val src = pcm(s.mediaId, s.voiceOnly) ?: return
        src.addTo(out, (a - first).toInt(), usToFrames(s.inUs) + a - from, (b - a).toInt(), dbToGain(s.gainDb), tmp, Fade((to - from).toDouble(), usToFrames(s.fadeInUs).toDouble(), usToFrames(s.fadeOutUs).toDouble()), a - from)
    }

    fun loudness(s: Sound): Loudness {
        val meter = LoudnessMeter()
        val src = pcm(s.mediaId, s.voiceOnly) ?: return meter.result()
        val buf = FloatArray(RATE / 5)
        val t = ShortArray(buf.size)
        var f = usToFrames(s.inUs)
        val end = usToFrames(s.outUs)
        while (f < end) {
            val n = minOf(end - f, buf.size / 2L).toInt()
            buf.fill(0f)
            src.addTo(buf, 0, f, n, 1f, t)
            meter.add(buf, n)
            f += n
        }
        return meter.result()
    }
}

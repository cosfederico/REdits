package com.redits.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.redits.audio.Fft
import com.redits.audio.Pcm
import com.redits.audio.RATE
import com.redits.audio.Resampler
import com.redits.audio.framesToUs
import com.redits.audio.usToFrames
import com.redits.data.Store
import com.redits.data.convert
import com.redits.data.writeWave
import com.redits.model.Span
import com.redits.model.with
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos

/** Runs a vocal model over parts of a media file and patches the result into voice.pcm. */
object VoiceIsolator {
    private const val MODEL_RATE = 44_100
    private const val HOP = 1024

    /** Smallest step that is whole in both rates: 160 frames at 48 kHz are 147 at 44.1 kHz. */
    private const val STEP = 160
    private const val MODEL_STEP = 147

    /** Extra sound around each part, so a small trim later needs no new run. */
    private const val MARGIN = RATE / 2
    private const val BLEND = RATE / 50

    suspend fun run(mediaId: String, spans: List<Span>, model: Model, threads: Int, progress: (Float) -> Unit) {
        val src = checkNotNull(Store.pcm(mediaId, false)) { "No audio" }
        val voice = Store.mediaFile(mediaId, "voice.pcm")
        if (voice.length() != src.frames * 4) {
            // Starts as a copy of the original, so parts not isolated yet still sound
            val copy = Store.mediaFile(mediaId, "voice.new")
            Store.mediaFile(mediaId, "audio.pcm").copyTo(copy, overwrite = true)
            check(copy.renameTo(voice))
            Store.forgetPcm(mediaId)
        }
        val parts = spans.map { s ->
            val a = (usToFrames(s.from) - MARGIN).coerceAtLeast(0) / STEP * STEP
            a to (usToFrames(s.to) + MARGIN).coerceAtMost(src.frames)
        }.filter { it.second > it.first }
        val total = parts.sumOf { it.second - it.first }.toFloat()
        var before = 0L
        open(model, threads).use { net ->
            for ((a, b) in parts) {
                val raw = Store.mediaFile(mediaId, "voice44.tmp")
                val out = Store.mediaFile(mediaId, "voice48.tmp")
                try {
                    raw.outputStream().buffered(1 shl 18).use { sink ->
                        separate(net, src, a / STEP * MODEL_STEP, ((b + STEP - 1) / STEP) * MODEL_STEP, { progress((before + it * (b - a)) / total) }) { samples, n ->
                            val bytes = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until n * 2) bytes.putShort((samples[i] * 32768f).toInt().coerceIn(-32768, 32767).toShort())
                            sink.write(bytes.array())
                        }
                    }
                    convert(raw, MODEL_RATE, RATE, out)
                    patch(voice, out, a, minOf(b - a, out.length() / 4), a > 0, b < src.frames)
                } finally { raw.delete(); out.delete() }
                before += b - a
                // Before the media update, which makes the editor reload it
                writeWave(mediaId, "voice.pcm", "voice.bin")
                writeWave(mediaId, "audio.pcm", "rest.bin", minus = "voice.pcm")
                Store.updateMedia(mediaId) { it.copy(musicPeaks = null, voiced = it.voice.with(Span(
                    if (a == 0L) 0 else framesToUs(a + BLEND), if (b == src.frames) maxOf(it.durationUs, framesToUs(b)) else framesToUs(b - BLEND),
                ))) }
            }
        }
    }

    /** Overwrites part of a stereo 16-bit file, cross-fading at the ends that touch other sound. */
    fun patch(file: File, part: File, at: Long, frames: Long, head: Boolean, tail: Boolean) {
        val buf = ByteArray(1 shl 16)
        val old = ByteArray(buf.size)
        val a = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val b = ByteBuffer.wrap(old).order(ByteOrder.LITTLE_ENDIAN)
        DataInputStream(part.inputStream().buffered(buf.size)).use { from ->
            RandomAccessFile(file, "rw").use { to ->
                var f = 0L
                while (f < frames) {
                    val n = minOf(frames - f, buf.size / 4L).toInt()
                    from.readFully(buf, 0, n * 4)
                    to.seek((at + f) * 4)
                    if (head && f < BLEND || tail && f + n > frames - BLEND) {
                        to.readFully(old, 0, n * 4)
                        to.seek((at + f) * 4)
                        for (i in 0 until n) {
                            val k = minOf(if (head) (f + i).toFloat() / BLEND else 1f, if (tail) (frames - 1 - f - i).toFloat() / BLEND else 1f, 1f)
                            for (c in 0..2 step 2) a.putShort(i * 4 + c, (a.getShort(i * 4 + c) * k + b.getShort(i * 4 + c) * (1 - k)).toInt().toShort())
                        }
                    }
                    to.write(buf, 0, n * 4)
                    f += n
                }
            }
        }
    }

    // ---- Networks

    /** Turns the spectrum of a mix into the spectrum of its voice, in place. Planes: left re, left im, right re, right im; each bins x frames. */
    private abstract class Net(val fft: Int, val bins: Int, val frames: Int) : AutoCloseable {
        protected val env: OrtEnvironment = OrtEnvironment.getEnvironment()
        val spec = Array(4) { FloatArray(bins * frames) }
        abstract fun run()
        protected fun buffer(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        protected fun session(path: String, threads: Int): OrtSession =
            OrtSession.SessionOptions().use { it.setIntraOpNumThreads(threads); env.createSession(path, it) }
    }

    private fun open(m: Model, threads: Int): Net = if (m.kind == Kind.SPLEETER) Spleeter(m, threads) else Mdx(m, threads)

    private class Mdx(private val m: Model, threads: Int) : Net(m.fft, m.bins, 256) {
        private val net = session(m.file(0).path, threads)
        private val x = buffer(4 * bins * frames)
        override fun run() {
            x.clear(); spec.forEach { x.put(it) }; x.rewind()
            OnnxTensor.createTensor(env, x, longArrayOf(1, 4, bins.toLong(), frames.toLong())).use { t ->
                net.run(mapOf(net.inputNames.first() to t)).use { r ->
                    val y = (r[0] as OnnxTensor).floatBuffer
                    for (p in spec) for (i in p.indices) { val v = y.get() * m.gain; p[i] = if (m.music) p[i] - v else v }
                }
            }
        }
        override fun close() = net.close()
    }

    /** Two networks guess the loudness of voice and music; their ratio masks the mix. */
    private class Spleeter(m: Model, threads: Int) : Net(m.fft, m.bins, 512) {
        private val nets = listOf(session(m.file(0).path, threads), session(m.file(1).path, threads))
        private val x = buffer(2 * bins * frames)
        override fun run() {
            for (c in 0..1) for (t in 0 until frames) for (f in 0 until bins) {
                val i = f * frames + t
                x.put((c * frames + t) * bins + f, kotlin.math.hypot(spec[c * 2][i], spec[c * 2 + 1][i]))
            }
            x.rewind()
            OnnxTensor.createTensor(env, x, longArrayOf(2, 1, frames.toLong(), bins.toLong())).use { t ->
                val (v, a) = nets.map { n -> n.run(mapOf(n.inputNames.first() to t)).use { (it[0] as OnnxTensor).floatBuffer } }
                for (c in 0..1) for (k in 0 until frames) for (f in 0 until bins) {
                    val o = (c * frames + k) * bins + f
                    val p = v.get(o) * v.get(o); val q = a.get(o) * a.get(o)
                    val mask = (p + 5e-11f) / (p + q + 1e-10f)
                    val i = f * frames + k
                    spec[c * 2][i] *= mask; spec[c * 2 + 1][i] *= mask
                }
            }
        }
        override fun close() = nets.forEach { it.close() }
    }

    // ---- Overlapping windows

    /** Isolates model-rate frames [first] until [end] of [src]. */
    private suspend fun separate(net: Net, src: Pcm, first: Long, end: Long, progress: (Float) -> Unit, emit: (FloatArray, Int) -> Unit) {
        val size = net.fft; val bins = net.bins; val frames = net.frames
        val (lr, li, rr, ri) = net.spec
        val chunk = HOP * (frames - 1)
        val gen = chunk - size
        val resampler = Resampler(RATE, MODEL_RATE)
        val fft = Fft(size)
        val win = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
        val norm = FloatArray(chunk + size).also { d -> for (t in 0 until frames) for (i in 0 until size) d[t * HOP + i] += win[i] * win[i] }
        val input = FloatArray((chunk + size) * 2)
        val sum = FloatArray((chunk + size) * 2)
        val re = FloatArray(size); val im = FloatArray(size)
        val out = FloatArray(gen * 2)
        var at = first
        while (at < end) {
            currentCoroutineContext().ensureActive()
            // One window of real context on each side
            readPadded(resampler, src, at - size, input)
            for (t in 0 until frames) {
                // Both real channels go through one complex transform
                for (i in 0 until size) { re[i] = input[(t * HOP + i) * 2] * win[i]; im[i] = input[(t * HOP + i) * 2 + 1] * win[i] }
                fft.forward(re, im)
                for (f in 0 until bins) {
                    val g = if (f == 0) 0 else size - f
                    val i = f * frames + t
                    lr[i] = (re[f] + re[g]) / 2; li[i] = (im[f] - im[g]) / 2
                    rr[i] = (im[f] + im[g]) / 2; ri[i] = (re[g] - re[f]) / 2
                }
            }
            net.run()
            sum.fill(0f)
            for (t in 0 until frames) {
                re.fill(0f); im.fill(0f)
                for (f in 0 until bins) {
                    val i = f * frames + t
                    re[f] = lr[i] - ri[i]; im[f] = li[i] + rr[i]
                    if (f > 0) { re[size - f] = lr[i] + ri[i]; im[size - f] = rr[i] - li[i] }
                }
                fft.inverse(re, im)
                for (i in 0 until size) { sum[(t * HOP + i) * 2] += re[i] * win[i]; sum[(t * HOP + i) * 2 + 1] += im[i] * win[i] }
            }
            val n = minOf(gen.toLong(), end - at).toInt()
            for (i in 0 until n) {
                val d = norm[size + i].coerceAtLeast(1e-6f)
                out[i * 2] = sum[(size + i) * 2] / d
                out[i * 2 + 1] = sum[(size + i) * 2 + 1] / d
            }
            emit(out, n)
            at += n
            progress((at - first).toFloat() / (end - first))
        }
    }

    /** Resampler reads need a non-negative start, so anything before the file is silence. */
    private fun readPadded(r: Resampler, src: Pcm, first: Long, out: FloatArray) {
        val lead = (-first).coerceIn(0, out.size / 2L).toInt()
        val part = FloatArray(out.size - lead * 2)
        r.read(src.data, src.frames, first + lead, part.size / 2, part)
        out.fill(0f, 0, lead * 2)
        part.copyInto(out, lead * 2)
    }
}

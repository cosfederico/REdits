package com.redits.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.redits.audio.Fft
import com.redits.audio.Pcm
import com.redits.audio.RATE
import com.redits.audio.Resampler
import com.redits.data.Store
import com.redits.data.convert
import com.redits.data.writeWave
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos

/** Runs an MDX-NET vocal model (Kim Vocal 2 and friends) over a media file and writes voice.pcm. */
object VoiceIsolator {
    private const val MODEL_RATE = 44_100
    private const val HOP = 1024
    private const val FRAMES = 256

    // shortcut: always processes the whole file; isolate only the used range if long recordings become common
    suspend fun run(mediaId: String, model: Model, threads: Int, progress: (Float) -> Unit) {
        val src = checkNotNull(Store.pcm(mediaId, false)) { "No audio" }
        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) }
        val tmp = Store.mediaFile(mediaId, "voice44.tmp")
        try {
            env.createSession(model.file(0).path, options).use { session ->
                tmp.outputStream().buffered(1 shl 18).use { sink ->
                    separate(env, session, model.fft, model.bins, src, progress = { progress(it * 0.95f) }) { samples, n ->
                        val bytes = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until n * 2) bytes.putShort((samples[i] * 32768f).toInt().coerceIn(-32768, 32767).toShort())
                        sink.write(bytes.array())
                    }
                }
            }
            val out = Store.mediaFile(mediaId, "voice.tmp")
            convert(tmp, MODEL_RATE, RATE, out) { progress(0.95f + it * 0.05f) }
            check(out.renameTo(Store.mediaFile(mediaId, "voice.pcm")))
            writeWave(mediaId, "voice.pcm", "voice.bin")
            Store.forgetPcm(mediaId)
            Store.updateMedia(mediaId) { it.copy(hasVoice = true) }
        } finally {
            options.close()
            tmp.delete()
        }
    }

    private suspend fun separate(
        env: OrtEnvironment, session: OrtSession, size: Int, bins: Int, src: Pcm,
        progress: (Float) -> Unit, emit: (FloatArray, Int) -> Unit,
    ) {
        val trim = size / 2
        val chunk = HOP * (FRAMES - 1)
        val gen = chunk - 2 * trim
        val resampler = Resampler(RATE, MODEL_RATE)
        val total = resampler.outFrames(src.frames)
        val fft = Fft(size)
        val win = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
        val norm = FloatArray(chunk + size).also { d -> for (t in 0 until FRAMES) for (i in 0 until size) d[t * HOP + i] += win[i] * win[i] }
        // Half a window of context on each side stands in for the usual reflect padding
        val input = FloatArray((chunk + size) * 2)
        val sum = FloatArray((chunk + size) * 2)
        val spec: FloatBuffer = ByteBuffer.allocateDirect(4 * bins * FRAMES * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val re = FloatArray(size); val im = FloatArray(size)
        val out = FloatArray(gen * 2)
        val plane = bins * FRAMES
        var at = 0L
        while (at < total) {
            currentCoroutineContext().ensureActive()
            readPadded(resampler, src, at - trim - size / 2, input)
            for (t in 0 until FRAMES) {
                // Both real channels go through one complex transform
                for (i in 0 until size) { re[i] = input[(t * HOP + i) * 2] * win[i]; im[i] = input[(t * HOP + i) * 2 + 1] * win[i] }
                fft.forward(re, im)
                for (f in 0 until bins) {
                    val g = if (f == 0) 0 else size - f
                    spec.put(f * FRAMES + t, (re[f] + re[g]) / 2)
                    spec.put(plane + f * FRAMES + t, (im[f] - im[g]) / 2)
                    spec.put(2 * plane + f * FRAMES + t, (im[f] + im[g]) / 2)
                    spec.put(3 * plane + f * FRAMES + t, (re[g] - re[f]) / 2)
                }
            }
            spec.rewind()
            sum.fill(0f)
            OnnxTensor.createTensor(env, spec, longArrayOf(1, 4, bins.toLong(), FRAMES.toLong())).use { x ->
                session.run(mapOf(session.inputNames.first() to x)).use { r ->
                    val y = (r[0] as OnnxTensor).floatBuffer
                    for (t in 0 until FRAMES) {
                        re.fill(0f); im.fill(0f)
                        for (f in 0 until bins) {
                            val lr = y.get(f * FRAMES + t); val li = y.get(plane + f * FRAMES + t)
                            val rr = y.get(2 * plane + f * FRAMES + t); val ri = y.get(3 * plane + f * FRAMES + t)
                            re[f] = lr - ri; im[f] = li + rr
                            if (f > 0) { re[size - f] = lr + ri; im[size - f] = rr - li }
                        }
                        fft.inverse(re, im)
                        for (i in 0 until size) { sum[(t * HOP + i) * 2] += re[i] * win[i]; sum[(t * HOP + i) * 2 + 1] += im[i] * win[i] }
                    }
                }
            }
            val n = minOf(gen.toLong(), total - at).toInt()
            val from = trim + size / 2
            for (i in 0 until n) {
                val d = norm[from + i].coerceAtLeast(1e-6f)
                out[i * 2] = sum[(from + i) * 2] / d
                out[i * 2 + 1] = sum[(from + i) * 2 + 1] / d
            }
            emit(out, n)
            at += n
            progress(at.toFloat() / total)
        }
    }

    /** Resampler reads need a non-negative start, so the lead-in of the first chunk is written as silence. */
    private fun readPadded(r: Resampler, src: Pcm, first: Long, out: FloatArray) {
        val lead = (-first).coerceIn(0, out.size / 2L).toInt()
        val part = FloatArray(out.size - lead * 2)
        r.read(src.data, src.frames, first + lead, part.size / 2, part)
        out.fill(0f, 0, lead * 2)
        part.copyInto(out, lead * 2)
    }
}

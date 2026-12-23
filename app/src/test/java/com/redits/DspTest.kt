package com.redits

import com.redits.audio.*
import com.redits.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.*
import kotlin.random.Random

class DspTest {
    @Test fun fftMatchesDftAndInverts() {
        for (n in intArrayOf(1024, 60, 7680, 6144)) {
            val r = Random(1); val x = FloatArray(n) { r.nextFloat() - .5f }
            val re = x.copyOf(); val im = FloatArray(n)
            val f = Fft(n); f.forward(re, im)
            for (k in intArrayOf(0, 1, 7, n / 2, n - 3)) {
                var a = 0.0; var b = 0.0
                for (i in 0 until n) { val w = -2 * PI * ((i.toLong() * k) % n) / n; a += x[i] * cos(w); b += x[i] * sin(w) }
                assertEquals(a, re[k].toDouble(), 2e-2); assertEquals(b, im[k].toDouble(), 2e-2)
            }
            f.inverse(re, im)
            for (i in 0 until n) assertEquals(x[i], re[i], 1e-4f)
        }
    }

    @Test fun resamplerKeepsToneAndTiming() {
        for ((from, to) in listOf(44100 to 48000, 48000 to 44100, 48000 to 16000, 22050 to 48000)) {
            val n = from
            val s = ShortBuffer.wrap(ShortArray(n * 2) { (sin(2 * PI * 440 * (it / 2) / from) * 16000).toInt().toShort() })
            val r = Resampler(from, to)
            val out = FloatArray(4000)
            r.read(s, n.toLong(), 3000, 2000, out)
            for (i in 0 until 2000) assertEquals(sin(2 * PI * 440 * (i + 3000) / to) * 16000 / 32768, out[i * 2].toDouble(), 2e-3)
        }
    }

    private fun clicks(bpm: Double, seconds: Int, offset: Double = 0.25): Pair<FloatArray, List<Double>> {
        val x = FloatArray(seconds * RATE); val r = Random(2)
        for (i in x.indices) x[i] = (sin(2 * PI * 220 * i / RATE) * .05).toFloat()
        val times = generateSequence(offset) { it + 60 / bpm }.takeWhile { it < seconds - .2 }.toList()
        times.forEach { t -> val s = (t * RATE).toInt(); for (i in 0 until 4000) x[s + i] += (r.nextFloat() - .5f) * exp(-i / 700f) }
        return x to times
    }

    private fun env(x: FloatArray) = onsetEnvelope(x.size.toLong()) { f, o -> for (i in o.indices) o[i] = x.getOrElse((f + i).toInt()) { 0f } }

    @Test fun transientsLandOnClicks() {
        val (x, times) = clicks(97.0, 12)
        val peaks = pickPeaks(env(x)).filter { it.strength > .5f }
        assertEquals(times.size, peaks.size)
        val err = times.zip(peaks) { t, p -> p.us / 1e6 - t }
        println("onset error ms: ${err.map { (it * 1000).roundToInt() }}")
        assertTrue(err.all { abs(it) < .012 })
    }

    @Test fun beatsFollowTempo() {
        for (bpm in listOf(90.0, 128.0)) {
            val (x, times) = clicks(bpm, 20)
            val beats = trackBeats(env(x))
            assertEquals(times.size.toDouble(), beats.size.toDouble(), 2.0)
            assertTrue(beats.drop(1).dropLast(1).all { b -> times.any { abs(it - b / 1e6) < .03 } })
        }
    }

    private fun tone(db: Float, sec: Int = 3) = FloatArray(sec * RATE * 2) { (sin(2 * PI * 997 * (it / 2) / RATE) * dbToGain(db)).toFloat() }

    @Test fun loudnessMatchesStandard() {
        // BS.1770: 997 Hz sine at -20 dBFS in both channels reads -20 LUFS
        val l = LoudnessMeter().apply { tone(-20f).let { add(it, it.size / 2) } }.result()
        assertEquals(-20f, l.lufs, .1f); assertEquals(-20f, l.peakDb, .1f)
    }

    @Test fun levelingEqualisesWithoutClipping() {
        val s = listOf(Loudness(-30f, -20f), Loudness(-10f, -.5f), Loudness(-28f, -4f), Loudness(-120f, -120f))
        val g = levelGains(s, -14f)
        val after = s.zip(g).mapNotNull { (l, x) -> x?.let { l.lufs + it } }
        assertTrue(after.all { abs(it - after[0]) < 1e-3 })
        s.zip(g).forEach { (l, x) -> if (x != null) assertTrue(l.peakDb + x <= -1f + 1e-3) }
        assertNull(g[3])
    }

    @Test fun mixerIsSampleAccurate() {
        val file = File.createTempFile("pcm", null).apply { deleteOnExit() }
        val b = ByteBuffer.allocate(RATE * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until RATE) { b.putShort((i % 1000).toShort()); b.putShort(0) }
        file.writeBytes(b.array())
        val pcm = Pcm(file)
        val p = Project(name = "p", clips = listOf(Clip("a", "m", 0, 250_000), Clip("b", "m", 500_000, 750_000)),
            audio = listOf(AudioClip(mediaId = "m", startUs = 100_000, inUs = 0, outUs = 1_000_000)))
        val out = FloatArray(200); val mixer = Mixer { _, _ -> pcm }
        mixer.mix(p, 11_950, 100, out, music = false)
        for (i in 0 until 100) assertEquals(((if (i < 50) 11_950 + i else 24_000 + i - 50) % 1000) / 32768f, out[i * 2], 1e-6f)
        mixer.mix(p, 24_000, 100, out)
        assertTrue(out.all { it == 0f })
    }
}

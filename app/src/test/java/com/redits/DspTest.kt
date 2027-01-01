package com.redits

import com.redits.audio.*
import com.redits.ml.VoiceIsolator
import com.redits.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.*
import kotlin.random.Random

private const val S = 1_000_000L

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

    private fun file(s: ShortArray) = java.io.File.createTempFile("pcm", ".pcm").apply { deleteOnExit(); writeBytes(java.nio.ByteBuffer.allocate(s.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> s.forEach(b::putShort) }.array()) }

    @Test fun peaksOfTheMusicLeaveOutTheVoice() {
        fun pcm(vararg at: Double) = ShortArray(RATE * 4 * 2).let { s -> val r = Random(3); at.forEach { t -> for (i in 0 until 4000) { val v = ((r.nextFloat() - .5f) * 20_000 * exp(-i / 700f)).toInt().toShort(); val f = (t * RATE).toInt() + i; s[f * 2] = v; s[f * 2 + 1] = v } }; s }
        val voice = pcm(1.5, 2.5); val music = pcm(1.0, 2.0, 3.0)
        val all = Pcm(file(ShortArray(voice.size) { (voice[it] + music[it]).toShort() })); val own = Pcm(file(voice))
        fun found(vararg parts: Span) = pickPeaks(onsetEnvelope(all.frames, all.without(own, parts.toList()))).filter { it.strength > .5f }.map { (it.us / 1e5).roundToInt() }
        assertEquals(listOf(10, 20, 30), found(Span(0, 4_000_000)))
        // Only known up to here
        assertEquals(listOf(10, 20, 25, 30), found(Span(0, 2_200_000))); assertEquals(5, found().size)
        val m = Media("m", "", "", false, 4_000_000, peaks = listOf(Peak(1, 1f)), beats = listOf(2)); val a = AudioClip("a", "m", 0, 0, 9); val b = m.copy(musicPeaks = listOf(Peak(3, 1f)), musicBeats = listOf(4))
        assertEquals(listOf(listOf(1L), listOf(1L), listOf(3L)), listOf(a.beatTimes(b), a.copy(musicOnly = true).beatTimes(m), a.copy(musicOnly = true).beatTimes(b)))
        assertEquals(listOf(4L), a.copy(musicOnly = true, markers = MarkerMode.BEATS).beatTimes(b))
    }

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

    private fun constant(frames: Int, v: Int) = File.createTempFile("pcm", null).apply {
        deleteOnExit()
        writeBytes(ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(frames * 2) { putShort(v.toShort()) } }.array())
    }

    @Test fun mixerFades() {
        val pcm = Pcm(constant(RATE, 16384))
        val p = Project(name = "p", clips = listOf(Clip("a", "m", 0, S), Clip("b", "m", 0, S, fadeInUs = S / 2, fadeOutUs = S / 4))).upgraded()
        val out = FloatArray(RATE * 4)
        Mixer { _, _ -> pcm }.mix(p, 0, RATE * 2, out)
        fun at(s: Double) = out[(s * RATE).toInt() * 2]
        assertEquals(.5f, at(.99), 1e-4f); assertEquals(0f, at(1.0), 1e-4f)
        assertEquals(.35355f, at(1.25), 1e-3f); assertEquals(.5f, at(1.6), 1e-4f); assertEquals(.35355f, at(1.875), 1e-3f)
        // The same whatever block size asks for it
        val part = FloatArray(200); Mixer { _, _ -> pcm }.mix(p, 60_000, 100, part)
        for (i in 0 until 200) assertEquals(out[120_000 + i], part[i], 0f)
    }

    @Test fun patchBlendsOnlyAtSeams() {
        val file = constant(48_000, 1000)
        VoiceIsolator.patch(file, constant(24_000, 5000), 12_000, 24_000, head = true, tail = false)
        val d = Pcm(file).data
        assertEquals(1000, d[11_999 * 2].toInt()); assertEquals(1000, d[12_000 * 2].toInt())
        assertEquals(3000.0, d[12_480 * 2].toDouble(), 10.0)
        assertEquals(5000, d[12_960 * 2].toInt()); assertEquals(5000, d[35_999 * 2 + 1].toInt()); assertEquals(1000, d[36_000 * 2].toInt())
    }

    @Test fun mixerIsSampleAccurate() {
        val file = File.createTempFile("pcm", null).apply { deleteOnExit() }
        val b = ByteBuffer.allocate(RATE * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until RATE) { b.putShort((i % 1000).toShort()); b.putShort(0) }
        file.writeBytes(b.array())
        val pcm = Pcm(file)
        val p = Project(name = "p", clips = listOf(Clip("a", "m", 0, 250_000), Clip("b", "m", 500_000, 750_000)),
            audio = listOf(AudioClip(mediaId = "m", startUs = 100_000, inUs = 0, outUs = 1_000_000))).upgraded()
        val out = FloatArray(200); val mixer = Mixer { _, _ -> pcm }
        mixer.mix(p, 11_950, 100, out, music = false)
        for (i in 0 until 100) assertEquals(((if (i < 50) 11_950 + i else 24_000 + i - 50) % 1000) / 32768f, out[i * 2], 1e-6f)
        // Past the video the music goes on alone, up to its own end
        mixer.mix(p, 24_000, 100, out)
        for (i in 0 until 100) assertEquals(((19_200 + i) % 1000) / 32768f, out[i * 2], 1e-6f)
        mixer.mix(p, 52_800, 100, out)
        assertTrue(out.all { it == 0f })
    }

    /** A 1 kHz tone of 6 s, mapped like a decoded song. */
    private fun tone(): Pcm {
        val b = java.nio.ByteBuffer.allocate(RATE * 6 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until RATE * 6) { val v = (sin(2 * PI * 1000 * i / RATE) * 16000).toInt().toShort(); b.putShort(v).putShort(v) }
        return Pcm(java.io.File.createTempFile("tone", ".pcm").apply { deleteOnExit(); writeBytes(b.array()) })
    }

    @Test fun pitchGoesWithSpeed() {
        val pcm = tone()
        for (v in listOf(.5f, .67f, .75f, 1f, 1.1f, 2f)) {
            val a = AudioClip("a", "s", 0, 1_000_000, 3_000_000).at(v, 6_000_000, true)
            val p = Project(name = "p", audio = listOf(a))
            val out = FloatArray(RATE * 2)
            Mixer { _, _ -> pcm }.mix(p, 0, RATE, out)
            // An item starts on a whole sample of played time
            val first = usToFrames(a.inUs)
            for (i in 200 until 20_000) assertEquals("$v at $i", sin(2 * PI * 1000 * (first + i) * a.percent / 100.0 / RATE) * 16000 / 32768, out[i * 2].toDouble(), 4e-3)
        }
    }

    /** Strength of [hz] in a second of [x] from frame [from] on; 1 for a full-scale sine. */
    private fun strength(x: FloatArray, hz: Double, from: Int = 10_000): Double {
        var re = 0.0; var im = 0.0
        for (i in 0 until RATE) { val w = 2 * PI * hz * i / RATE; re += x[(from + i) * 2] * cos(w); im += x[(from + i) * 2] * sin(w) }
        return 2 * hypot(re, im) / RATE
    }

    @Test fun pitchStaysWhenItIsPreserved() {
        // A chord with its bass, which never lines up as easily as a single tone
        val hz = listOf(55.0, 220.0, 277.2, 1000.0)
        val b = ByteBuffer.allocate(RATE * 12 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until RATE * 12) { val v = (hz.sumOf { sin(2 * PI * it * i / RATE) } * 6000).toInt().toShort(); b.putShort(v).putShort(v) }
        val pcm = Pcm(File.createTempFile("chord", ".pcm").apply { deleteOnExit(); writeBytes(b.array()) })
        for (v in listOf(.5f, .67f, .75f, 1.1f, 1.5f, 2f)) {
            val out = FloatArray(RATE * 4)
            Mixer { _, _ -> pcm }.mix(Project(name = "p", audio = listOf(AudioClip("a", "s", 0, 0, 2_000_000, keepPitch = true).at(v, 12_000_000, true))), 0, RATE * 2, out)
            // Lining up one tone of a chord can shift another one by a hair
            val heard = hz.map { h -> sqrt((-2..2).sumOf { strength(out, h + it).pow(2) }) * 32768 / 6000 }
            assertTrue("$v $heard", heard.all { it > .95 && it < 1.05 })
            assertTrue("$v", strength(out, 1000.0 * v) * 32768 / 6000 < .1)
        }
    }

    @Test fun soundsKeepTheirTimeWhenPitchIsPreserved() {
        val b = ByteBuffer.allocate(RATE * 12 * 4).order(ByteOrder.LITTLE_ENDIAN); val r = Random(3)
        for (i in 0 until RATE * 12) { val k = i % 24_000; val v = (sin(2 * PI * 200 * i / RATE) * 800 + if (k < 3000) (r.nextFloat() - .5f) * 40_000 * exp(-k / 500f) else 0f).toInt().toShort(); b.putShort(v).putShort(v) }
        val pcm = Pcm(File.createTempFile("clicks", ".pcm").apply { deleteOnExit(); writeBytes(b.array()) })
        for (v in listOf(.5f, .75f, 1.5f)) {
            val a = AudioClip("a", "s", 0, 0, 5_000_000, keepPitch = true).at(v, 12_000_000, true)
            val out = FloatArray(RATE * 10); Mixer { _, _ -> pcm }.mix(Project(name = "p", audio = listOf(a)), 0, RATE * 5, out)
            for (n in 1..4) {
                val due = (n * 24_000 / v).toInt(); if (due + 4000 > RATE * 5) break
                val at = (due - 6000..due + 6000).maxBy { abs(out[it * 2]) }
                assertEquals("$v click $n", due / 48.0, at / 48.0, 25.0)
            }
        }
    }

    @Test fun whatIsLeftWithoutTheVoice() {
        val pcm = tone(); val voice = Pcm(constant(RATE * 6, 4000))
        val a = AudioClip("a", "s", 0, 1_000_000, 3_000_000, stem = Part.REST)
        fun mix(a: AudioClip, ready: Boolean = true) = FloatArray(9600).also { Mixer({ ready }) { _, v -> if (v) voice else pcm }.mix(Project(name = "p", audio = listOf(a)), 9600, 4800, it) }
        val all = mix(a.copy(stem = Part.ALL)); val only = mix(a.copy(stem = Part.VOICE))
        assertTrue(all.indices.all { abs(all[it] - only[it] - mix(a)[it]) < 1e-6 }.also { assertEquals(4000 / 32768f, only[0], 1e-6f) })
        // Until the voice is known nothing is missing
        assertArrayEquals(all, mix(a, false), 0f)
        assertArrayEquals(only, mix(a.copy(voiceOnly = true, stem = Part.ALL)), 0f)
        val slow = a.copy(speed = .75f)
        val whole = mix(slow.copy(stem = Part.ALL)); val left = mix(slow)
        assertTrue(whole.indices.all { abs(whole[it] - left[it] - 4000 / 32768f) < 1e-3f })
        // The windows find their own places, so with the pitch kept only the missing part itself can be compared
        val kept = mix(slow.copy(keepPitch = true))
        assertEquals(-4000 / 32768.0, kept.average(), 5e-3)
    }

    @Test fun voiceAndRestHaveLevelsOfTheirOwn() {
        val pcm = tone(); val voice = Pcm(constant(RATE * 6, 4000))
        val a = AudioClip("a", "s", 0, 1_000_000, 3_000_000)
        val mixer = Mixer { _, v -> if (v) voice else pcm }
        fun mix(a: AudioClip, m: Mixer = mixer) = FloatArray(9600).also { m.mix(Project(name = "p", audio = listOf(a)), 9600, 4800, it) }
        for (b in listOf(a, a.copy(speed = .75f))) {
            val only = mix(b.copy(stem = Part.VOICE)); val rest = mix(b.copy(stem = Part.REST)); val both = mix(b.copy(voiceDb = -6f, restDb = 6f))
            assertTrue(both.indices.all { abs(both[it] - only[it] * dbToGain(-6f) - rest[it] * dbToGain(6f)) < 1e-3f })
            assertTrue(mix(b.copy(voiceDb = OFF_DB)).let { m -> m.indices.all { abs(m[it] - rest[it]) < 1e-3f } })
            assertTrue(mix(b.copy(restDb = OFF_DB)).let { m -> m.indices.all { abs(m[it] - only[it]) < 1e-3f } })
            // A level of a part that is left out does nothing
            assertArrayEquals(only, mix(b.copy(stem = Part.VOICE, restDb = 9f)), 0f)
        }
        // Unknown yet, so it plays as recorded
        assertArrayEquals(mix(a), mix(a.copy(voiceDb = 9f), Mixer({ false }) { _, v -> if (v) voice else pcm }), 0f)
        // With the pitch kept, a level that was changed while playing ends up the same as one that was there from the start
        val kept = a.copy(speed = .75f, keepPitch = true); mix(kept); mix(kept.copy(voiceDb = 3f))
        assertArrayEquals(mix(kept.copy(voiceDb = -9f), Mixer { _, v -> if (v) voice else pcm }), mix(kept.copy(voiceDb = -9f)), 0f)
    }

    @Test fun levelsOfVoiceAndRestFollowTheirKeyframes() {
        val pcm = tone(); val voice = Pcm(constant(RATE * 6, 4000)); val mixer = Mixer { _, v -> if (v) voice else pcm }
        // The voice rises from off to 0 dB over the second that is listened to, while the rest stays at -6 dB
        val a = AudioClip("a", "s", 0, 0, 3_000_000, restDb = -6f, keys = mapOf(VOICE to listOf(Key(0, listOf(-40f)), Key(1_000_000, listOf(0f)))))
        fun mix(a: AudioClip, at: Long) = FloatArray(960).also { mixer.mix(Project(name = "p", audio = listOf(a)), at, 480, it) }
        for (b in listOf(a, a.copy(keepPitch = true, speed = .75f), a.copy(speed = .75f))) for ((at, db) in listOf(0L to -40f, 24_000L to -20f, 60_000L to 0f)) {
            val still = b.copy(keys = emptyMap(), voiceDb = db)
            val x = mix(b, at); val y = mix(still, at); assertTrue("$at", x.indices.all { abs(x[it] - y[it]) < 4e-3f })
            assertTrue(mix(b.copy(stem = Part.VOICE), at).let { v -> v.indices.all { abs(v[it] - 4000 / 32768f * dbToGain(db)) < 4e-3f } })
        }
        assertEquals("Only the sound itself, not the look", setOf(VOICE), Clip("x", "m", 0, 9, keys = a.keys).look(Clip("y", "m", 0, 9, keys = mapOf(REST to a.keys.getValue(VOICE)))).keys.keys)
    }

    @Test fun mutedVideoRowLeavesTheMusic() {
        val pcm = tone()
        fun peak(p: Project) = FloatArray(9600).also { Mixer { _, _ -> pcm }.mix(p, 4800, 4800, it) }.max()
        val p = Project(name = "p", clips = listOf(Clip("a", "s", 0, 1_000_000)), audio = listOf(AudioClip("m", "s", 0, 0, 1_000_000)))
        assertEquals(2 * peak(p.copy(audio = emptyList())), peak(p), .01f)
        assertEquals(peak(p.copy(clips = emptyList())), peak(p.copy(videoMuted = true)), 0f)
        assertEquals(0f, peak(p.copy(audio = emptyList(), videoMuted = true)), 0f)
        // A video track sounds where its clip lies
        val over = p.copy(clips = emptyList(), audio = emptyList(), overlays = listOf(VideoTrack("t", listOf(Clip("o", "s", 0, 1_000_000)))))
        assertEquals(peak(p.copy(audio = emptyList())), peak(over), 0f)
        assertEquals(0f, peak(over.copy(overlays = over.overlays.map { it.copy(muted = true) })), 0f)
    }

    /** The player asks for 960 frames at a time from anywhere, the exporter for 1024 from the start. */
    @Test fun previewAndExportMixTheSameSamples() {
        val pcm = tone()
        for (keep in listOf(false, true)) {
        val one = AudioClip("a", "s", 100_000, 500_000, 2_500_000, fadeInUs = 300_000, fadeOutUs = 300_000, keepPitch = keep).at(.67f, 6_000_000, true)
        val p = Project(name = "p", audio = listOf(one))
        fun mix(q: Project, step: Int, from: Int = 0): FloatArray {
            val m = Mixer { _, _ -> pcm }; val all = FloatArray(RATE * 5); var f = from
            while (f < RATE * 5 / 2) { val n = minOf(step, RATE * 5 / 2 - f); val b = FloatArray(n * 2); m.mix(q, f.toLong(), n, b); b.copyInto(all, f * 2); f += n }
            return all
        }
        val export = mix(p, 1024)
        assertTrue(export.any { it > .4f })
        assertArrayEquals(export, mix(p, 960), 0f)
        val late = mix(p, 960, 48_123)
        assertArrayEquals(export.copyOfRange(96_246, export.size), late.copyOfRange(96_246, late.size), 0f)
        // A cut in the middle is not heard
        val cut = mix(p.splitAudio("a", 1_000_000), 1024)
        assertEquals(0.0, export.indices.maxOf { abs(export[it] - cut[it]) }.toDouble(), 2e-3)
        // Loudness does not change with speed for a steady tone, apart from the weighting of its pitch
        val m = Mixer { _, _ -> pcm }
        assertEquals(m.loudness(one.copy(speed = 1f)).peakDb, m.loudness(one).peakDb, .3f)
        }
    }
}

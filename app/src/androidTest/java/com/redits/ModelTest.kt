package com.redits

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.audio.Mixer
import com.redits.audio.Pcm
import com.redits.data.*
import com.redits.ml.*
import com.redits.model.*
import com.redits.ui.editor.Editor
import com.redits.ui.editor.Listen
import com.redits.ui.editor.Sel
import com.redits.work.Jobs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.log10

/** Downloads the real models once, then checks them on speech mixed with synthetic music. Needs a network. */
@RunWith(AndroidJUnit4::class)
class ModelTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext

    private fun load(id: String, asset: String): Media = runBlocking {
        val f = Store.mediaFile(id, asset)
        inst.context.assets.open(asset).use { i -> f.outputStream().use(i::copyTo) }
        probe(app, id, Uri.fromFile(f), asset).also { Store.save(it); decodeAudio(app, it) {} }
    }

    /** Signal-to-distortion ratio in dB of [x] against the clean voice, between two frames. */
    private fun sdr(x: Pcm, ref: Pcm, from: Long, to: Long): Double {
        val n = minOf(x.frames, ref.frames, to).toInt()
        var xr = 0.0; var rr = 0.0; var xx = 0.0
        for (i in from.toInt() until n) { val a = x.data[i * 2].toDouble(); val b = ref.data[i * 2].toDouble(); xr += a * b; rr += b * b; xx += a * a }
        val s = xr * xr / rr
        return 10 * log10(s / (xx - s))
    }

    /** Isolates seconds 3 to 6 only, first checking that nothing outside changed. */
    private fun isolate(id: String, better: Double = 8.0) = runBlocking {
        val clean = load("test-voice", "voice.ogg"); val mix = load("test-mix", "mix.m4a")
        Store.mediaFile(mix.id, "voice.pcm").delete(); Store.forgetPcm(mix.id)
        val m = Models.voice.first { it.id == id }
        Models.fetch(app, m) {}
        val t = System.nanoTime()
        VoiceIsolator.run(mix.id, listOf(Span(3_000_000, 6_000_000)), m, 8) {}
        val cut = (System.nanoTime() - t) / 1_000_000
        val ref = Store.pcm(clean.id, false)!!; val orig = Store.pcm(mix.id, false)!!
        Store.pcm(mix.id, true)!!.let { v ->
            assertEquals(orig.frames, v.frames)
            for (f in listOf(48_000L, 100_000L, 400_000L)) assertEquals(orig.data[(f * 2).toInt()], v.data[(f * 2).toInt()])
            assertTrue(sdr(v, ref, 144_000, 288_000) > sdr(orig, ref, 144_000, 288_000) + better)
        }
        val media = Store.media.value.getValue(mix.id)
        assertTrue(media.voice.missing(Span(3_000_000, 6_000_000)).isEmpty())
        VoiceIsolator.run(mix.id, media.voice.missing(Span(0, media.durationUs)), m, 8) {}
        assertTrue(Store.media.value.getValue(mix.id).voice.missing(Span(0, media.durationUs)).isEmpty())
        val v = Store.pcm(mix.id, true)!!
        val after = sdr(v, ref, 0, ref.frames)
        // A click at a seam would be a jump far above anything in the speech itself
        val seam = listOf(120_000, 312_000).maxOf { s -> (s - 2000..s + 2000).maxOf { kotlin.math.abs(v.data[it * 2] - v.data[it * 2 - 2]) } }
        Log.i("EngineTest", "$id ${m.bytes / 1_000_000} MB: 3 s cut in $cut ms, sdr ${"%.1f".format(sdr(orig, ref, 0, ref.frames))} -> ${"%.1f".format(after)}, seam step $seam")
        assertTrue(after > sdr(orig, ref, 0, ref.frames) + better)
        assertTrue("$seam", seam < 4000)
    }

    @Test fun spleeter() = isolate("spleeter", 6.0)
    @Test fun mdxNet9703() = isolate("mdx-net-9703")
    @Test fun mdxNet9482() = isolate("mdx-net-9482")
    @Test fun mdxNetKaraoke() = isolate("mdx-net-kara")
    @Test fun instHq3() = isolate("inst-hq-3")
    @Test fun vocFt() = isolate("voc-ft")
    @Test fun kimVocal2() = isolate("kim-vocal-2")

    @Test fun longerTrimIsolatesOnlyWhatIsMissing() {
        val before = Store.settings.value
        val m = load("test-mix", "mix.m4a")
        Store.mediaFile(m.id, "voice.pcm").delete(); Store.forgetPcm(m.id)
        Store.setSettings { it.copy(voiceModel = "spleeter", voiceCutOnly = true) }
        lateinit var e: Editor
        fun voice() = Store.media.value.getValue(m.id).voice
        fun until(what: String, ok: () -> Boolean) { val end = System.nanoTime() + 25_000_000_000; while (!ok()) { assertTrue(what, System.nanoTime() < end); Thread.sleep(50) } }
        try {
            inst.runOnMainSync {
                e = Editor(app, Project(id = "test-voice-ui", name = "t", audio = listOf(AudioClip("a", m.id, 0, 6_000_000, 8_000_000))))
                e.select(Sel.OfAudio("a")); e.play(Part.VOICE)
            }
            until("cut") { voice().missing(Span(6_000_000, 8_000_000)).isEmpty() }
            assertEquals(1, voice().size); assertTrue("${voice()}", voice()[0].from > 5_000_000 && voice()[0].to < 9_000_000)
            until("idle") { "voice:${m.id}" !in Jobs.running.value }
            inst.runOnMainSync { e.updateAudio { it.copy(inUs = 2_000_000) }; e.end() }
            until("extended") { voice().missing(Span(2_000_000, 8_000_000)).isEmpty() }
            assertTrue("${voice()}", voice()[0].from > 1_000_000)
            until("idle again") { "voice:${m.id}" !in Jobs.running.value }
            // What is left needs no run of its own
            inst.runOnMainSync { e.play(Part.REST) }
            assertTrue(Jobs.running.value.isEmpty())
            until("waveform") { e.wave(e.audio!!).let { it != null && it === e.waves["${m.id}/rest"] } }
            val sound = e.audio!!
            fun mix(p: Part) = FloatArray(96_000).also { Mixer(Store::isolated, Store::pcm).mix(Project(name = "t", audio = listOf(sound.copy(stem = p))), 48_000, 48_000, it) }
            val all = mix(Part.ALL); val one = mix(Part.VOICE); val rest = mix(Part.REST)
            assertTrue(all.indices.all { kotlin.math.abs(all[it] - one[it] - rest[it]) < 1e-5 }); assertTrue(rest.any { it > .02f })
            // Peaks of the music alone, found again when more of the voice is known
            fun peaks() = Store.media.value.getValue(m.id).musicPeaks
            assertNull(peaks()); inst.runOnMainSync { e.updateAudio { it.copy(musicOnly = true) }; e.end() }
            until("peaks") { peaks() != null }
            inst.runOnMainSync { e.updateAudio { it.copy(inUs = 0) }; e.end() }
            until("more voice") { voice().missing(Span(0, 8_000_000)).isEmpty() }; until("peaks again") { Jobs.running.value.isEmpty() && peaks() != null }
        } finally {
            inst.runOnMainSync { e.close(); Store.deleteProject("test-voice-ui") }
            Store.setSettings { before }
        }
    }

    @Test fun captionsOfASongComeFromItsVoice() {
        val before = Store.settings.value
        val m = load("test-mix", "mix.m4a")
        Store.mediaFile(m.id, "voice.pcm").delete(); Store.forgetPcm(m.id)
        Store.setSettings { it.copy(voiceModel = "mdx-net-9703", speechModel = "fastconformer-110m", voiceCutOnly = true) }
        // Nearly silent, and only its background plays
        val song = AudioClip("a", m.id, 0, 0, m.durationUs, gainDb = -40f, stem = Part.REST)
        lateinit var e: Editor
        try {
            // Nothing is isolated on its own account, so the job for the captions has to do it
            inst.runOnMainSync { e = Editor(app, Project(id = "test-song-captions", name = "t", audio = listOf(song))); e.transcribe(Listen.MUSIC) }
            val end = System.nanoTime() + 200_000_000_000
            while (e.project.captions.items.isEmpty()) { assertTrue("${Jobs.ended.value.map { it.error }}", System.nanoTime() < end); Thread.sleep(100) }
            val words = e.project.captions.items.flatMap { it.words }.map { w -> w.text.lowercase().filter { it.isLetter() } }
            Log.i("EngineTest", "song: $words")
            assertTrue("$words", truth.count { it.first in words } > truth.size * .7)
            assertTrue(Store.media.value.getValue(m.id).voice.missing(Span(0, m.durationUs)).isEmpty())
            assertEquals("The song is left alone", listOf(song), e.project.audio)
        } finally {
            inst.runOnMainSync { e.close(); Store.deleteProject("test-song-captions") }
            Store.setSettings { before }
        }
    }

    private fun transcribe(id: String, asset: String = "voice.ogg"): List<Word> = runBlocking {
        val v = load("test-$asset", asset)
        val m = Models.speech.first { it.id == id }
        Models.fetch(app, m) {}
        val p = Project(name = "t", audio = listOf(AudioClip(mediaId = v.id, startUs = 1_000_000, inUs = 0, outUs = v.durationUs)))
        val t = System.nanoTime()
        Transcriber.run(app, p, m, "", 8) {}.also { w ->
            Log.i("EngineTest", "$id $asset ${(System.nanoTime() - t) / 1_000_000} ms: " + w.joinToString(" ") { "${it.text}[${it.startUs / 1000}-${it.endUs / 1000}]" })
            assertTrue(w.zipWithNext().all { (a, b) -> a.startUs <= b.startUs && a.endUs <= b.startUs + 60_000 })
            assertTrue(w.first().startUs >= 1_000_000)
        }
    }

    /** Word starts of voice.ogg from the MFA forced aligner, in ms. */
    private val truth = TRUTH.split(" ").map { it.split(":").let { (w, ms) -> w to ms.toLong() } }

    private fun times(id: String, median: Long) {
        fun key(w: String) = w.lowercase().filter { it.isLetter() }
        val got = transcribe(id).groupBy { key(it.text) }.filter { it.value.size == 1 }
        val off = truth.filter { t -> truth.count { it.first == t.first } == 1 }.mapNotNull { (w, ms) -> got[w]?.let { kotlin.math.abs(it[0].startUs / 1000 - 1000 - ms) } }.sorted()
        Log.i("EngineTest", "$id: ${off.size} words, start off by median ${off[off.size / 2]} ms, worst ${off.last()} ms")
        assertTrue(off.size >= 14); assertTrue(off[off.size / 2] <= median)
    }

    @Test fun whisperBase() = times("whisper-base", 90)
    @Test fun whisperTiny() = times("whisper-tiny", 100)
    @Test fun fastConformer() = times("fastconformer-110m", 110)
    @Test fun parakeet110m() = times("parakeet-110m-en", 70)
    @Test fun parakeetV3() = times("parakeet-v3", 70)
    /** The same speech with 10 s of silence cut in: no word may reach into it. */
    @Test fun longSilenceBelongsToNoWord() = runBlocking {
        val v = load("test-voice.ogg", "voice.ogg")
        val cut = 6_200_000L
        val p = Project(name = "t", audio = listOf(AudioClip(mediaId = v.id, startUs = 0, inUs = 0, outUs = cut), AudioClip(mediaId = v.id, startUs = cut + 10_000_000, inUs = cut, outUs = v.durationUs)))
        val bad = Models.speech.filter { it.id in listOf("fastconformer-110m", "whisper-tiny", "parakeet-110m-en", "whisper-base", "parakeet-v3") }.filterNot { m ->
            Models.fetch(app, m) {}
            val w = Transcriber.run(app, p, m, "", 8) {}
            val before = w.last { it.startUs < cut + 5_000_000 }; val after = w.first { it.startUs >= cut + 5_000_000 }
            Log.i("EngineTest", "${m.id}: ${before.text} ${before.startUs / 1000}-${before.endUs / 1000} | ${after.text} ${after.startUs / 1000}")
            before.endUs < cut + 500_000 && after.startUs > cut + 9_700_000
        }
        assertEquals(emptyList<String>(), bad.map { it.id })
    }

    @Test fun italian() {
        for (id in listOf("fastconformer-110m", "whisper-tiny", "parakeet-v3")) assertTrue(transcribe(id, "italian.ogg").size > 4)
    }
}

private const val TRUTH = "god:310 as:719 a:899 direct:939 consequence:1359 of:2069 the:2149 sin:2309 which:2669 man:2869 thus:3189 punished:3439 had:4289 given:4469 her:4749 a:4929 lovely:5089 child:5499 whose:6349 place:6519 was:6959 on:7129 that:7399 same:7589 dishonored:7969 bosom:8659 to:9170 connect:9260 her:9740 parent:9800 forever:10650"

package com.redits

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.audio.Pcm
import com.redits.data.*
import com.redits.ml.*
import com.redits.model.*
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

    /** Signal-to-distortion ratio in dB of [x] against the clean voice. */
    private fun sdr(x: Pcm, ref: Pcm): Double {
        val n = minOf(x.frames, ref.frames).toInt()
        var xr = 0.0; var rr = 0.0; var xx = 0.0
        for (i in 0 until n) { val a = x.data[i * 2].toDouble(); val b = ref.data[i * 2].toDouble(); xr += a * b; rr += b * b; xx += a * a }
        val s = xr * xr / rr
        return 10 * log10(s / (xx - s))
    }

    private fun isolate(id: String) = runBlocking {
        val clean = load("test-voice", "voice.ogg"); val mix = load("test-mix", "mix.m4a")
        val m = Models.voice.first { it.id == id }
        Models.fetch(app, m) {}
        val t = System.nanoTime()
        VoiceIsolator.run(mix.id, m, 8) {}
        val before = sdr(Store.pcm(mix.id, false)!!, Store.pcm(clean.id, false)!!)
        val after = sdr(Store.pcm(mix.id, true)!!, Store.pcm(clean.id, false)!!)
        Log.i("EngineTest", "$id sdr $before -> $after in ${(System.nanoTime() - t) / 1_000_000} ms")
        assertTrue(after > before + 8)
    }

    @Test fun mdxNetIsolatesVoice() = isolate("mdx-net-9482")
    @Test fun kimIsolatesVoice() = isolate("kim-vocal-2")

    @Test fun whisperTimesWords() = runBlocking {
        val v = load("test-voice", "voice.ogg")
        val m = Models.speech.first { it.id == "whisper-base" }
        Models.fetch(app, m) {}
        val p = Project(name = "t", audio = listOf(AudioClip(mediaId = v.id, startUs = 1_000_000, inUs = 0, outUs = v.durationUs)))
        val t = System.nanoTime()
        val words = Transcriber.run(app, p, m, "", 8) {}
        Log.i("EngineTest", "whisper ${(System.nanoTime() - t) / 1_000_000} ms: " + words.joinToString(" ") { "${it.text}[${it.startUs / 1000}-${it.endUs / 1000}]" })
        assertTrue(words.size > 10)
        assertTrue(words.zipWithNext().all { (a, b) -> a.startUs <= b.startUs && a.endUs <= b.startUs + 60_000 })
        assertTrue(words.first().startUs >= 1_000_000)
    }
}

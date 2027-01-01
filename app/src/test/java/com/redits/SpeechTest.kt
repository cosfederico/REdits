package com.redits

import com.redits.data.findCuts
import com.redits.ml.isSpoken
import com.redits.ml.ModelFile
import com.redits.ml.joinSpans
import com.redits.ml.startOnSound
import com.redits.ml.unpack
import com.redits.ml.wordsOf
import com.redits.model.Song
import com.redits.model.Word
import com.redits.music.mismatch
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import java.io.File
import java.nio.file.Files

class SpeechTest {
    @Test fun tokensBecomeTimedWords() {
        val w = wordsOf("Hello, wonderful world.", listOf(" Hello", ",", " wonder", "ful", " world", "."), listOf(0f, .4f, .6f, .8f, 1.2f, 1.6f), emptyList(), 5_000_000, 7_000_000)
        assertEquals(listOf("Hello,", "wonderful", "world."), w.map { it.text })
        assertEquals(listOf(5_000_000L, 5_600_000L, 6_200_000L), w.map { it.startUs })
        assertEquals(listOf(5_400_000L, 6_200_000L, 6_600_000L), w.map { it.endUs })
    }

    @Test fun musicIsNotAWord() {
        assertEquals(listOf("It's", "[a", "1"), listOf("♪", "[Music]", "It's", "♪♪", "[Applause].", "[a", "1").filter(::isSpoken))
    }

    @Test fun wordsStartOnSound() {
        val audio = FloatArray(32_000) { if (it in 8_000 until 24_000) (if (it % 20 < 10) .3f else -.3f) else .001f }
        fun w(from: Long, to: Long) = Word(text = "a", startUs = from, endUs = to)
        val r = startOnSound(listOf(w(300_000, 900_000), w(1_000_000, 1_200_000), w(1_600_000, 1_900_000)), audio, 16_000)
        assertEquals(listOf(500_000L, 1_000_000L, 1_600_000L), r.map { it.startUs })
        // Never past the end of the word
        assertEquals(300_000L, startOnSound(listOf(w(300_000, 510_000)), audio, 16_000)[0].startUs)
    }

    @Test fun lagIsTakenOut() {
        val w = wordsOf("a b", listOf(" a", " b"), listOf(.1f, 1f), emptyList(), 1_000_000, 3_000_000, 200_000)
        assertEquals(listOf(1_000_000L, 1_800_000L), w.map { it.startUs })
    }

    @Test fun pauseIsNotPartOfAWord() {
        val w = wordsOf("ciao mondo", listOf(" ciao", " mondo"), listOf(0f, 3f), emptyList(), 0, 9_000_000)
        assertTrue(w[0].endUs < 600_000); assertTrue(w[1].endUs < 3_700_000)
    }

    @Test fun modelsCannotStretchAWordOverSilence() {
        // Ends as FastConformer (durations) and Whisper (punctuation) report them before a 10 s pause
        assertTrue(wordsOf("a b", listOf(" a", " b"), listOf(0f, 10f), listOf(10f, .2f), 0, 11_000_000)[0].endUs < 1_200_000)
        assertTrue(wordsOf("a. b", listOf(" a", ".", " b"), listOf(0f, 9.9f, 10f), emptyList(), 0, 11_000_000)[0].endUs < 1_200_000)
    }

    @Test fun unpackTakesOnlyWantedFiles() = runBlocking {
        val dir = Files.createTempDirectory("tar").toFile()
        val a = File(dir, "a.tar.bz2")
        TarArchiveOutputStream(BZip2CompressorOutputStream(a.outputStream())).use { t ->
            for ((n, b) in listOf("./x/model.onnx" to 300_000, "./x/big.wav" to 10, "./x/../../tokens.txt" to 5)) {
                t.putArchiveEntry(TarArchiveEntry(n).apply { size = b.toLong() }); t.write(ByteArray(b) { it.toByte() }); t.closeArchiveEntry()
            }
        }
        unpack(a, listOf(ModelFile("", "model.onnx", 300_000), ModelFile("", "tokens.txt", 5))) { File(dir, it) }
        assertEquals(300_000L, File(dir, "model.onnx").length()); assertEquals(5L, File(dir, "tokens.txt").length())
        assertEquals(3, dir.listFiles()!!.size)
    }

    @Test fun brokenBytesFallBackToText() {
        val w = wordsOf("perché no", listOf(" perch", "\uFFFD", "\uFFFD", " no"), listOf(0f, .1f, .2f, .5f), emptyList(), 0, 1_000_000)
        assertEquals(listOf("perché", "no"), w.map { it.text })
        assertEquals(2, wordsOf("a b", emptyList(), emptyList(), emptyList(), 0, 1_000_000).size)
        assertTrue(wordsOf(" ", emptyList(), emptyList(), emptyList(), 0, 1).isEmpty())
    }

    @Test fun spansJoinUpToTheLimit() {
        assertEquals(listOf(0 to 20, 25 to 40), joinSpans(listOf(0 to 10, 12 to 20, 25 to 40), 28))
        assertEquals(listOf(0 to 14, 20 to 24), joinSpans(listOf(0 to 10, 12 to 14, 20 to 24), 28, 5))
    }

    @Test fun cutsStandOutFromMotion() {
        val t = List(60) { it * 33_333L }
        val calm = MutableList(60) { 1f }.apply { this[20] = 60f; this[40] = 45f }
        assertEquals(listOf(t[20], t[40]), findCuts(t, calm, .5f))
        assertTrue(findCuts(t, List(60) { 30f }, .5f).isEmpty())
    }

    @Test fun matchPrefersOriginal() {
        val s = Song("1", "One More Time", "Daft Punk", durationMs = 320_000)
        val best = listOf("Daft Punk - One More Time (Live)" to 322.0, "Daft Punk - One More Time (Official Audio)" to 321.0, "One More Time 1 hour" to 3600.0)
            .minBy { mismatch(s, it.first, it.second) }
        assertEquals(321.0, best.second, 0.0)
    }
}

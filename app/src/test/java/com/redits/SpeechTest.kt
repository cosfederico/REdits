package com.redits

import com.redits.data.findCuts
import com.redits.ml.joinSpans
import com.redits.ml.wordsOf
import com.redits.model.Song
import com.redits.music.mismatch
import org.junit.Assert.*
import org.junit.Test

class SpeechTest {
    @Test fun tokensBecomeTimedWords() {
        val w = wordsOf("Hello, wonderful world.", listOf(" Hello", ",", " wonder", "ful", " world", "."), listOf(0f, .4f, .6f, .8f, 1.2f, 1.6f), emptyList(), 5_000_000, 7_000_000)
        assertEquals(listOf("Hello,", "wonderful", "world."), w.map { it.text })
        assertEquals(listOf(5_000_000L, 5_600_000L, 6_200_000L), w.map { it.startUs })
        assertEquals(listOf(5_400_000L, 6_200_000L, 6_600_000L), w.map { it.endUs })
    }

    @Test fun brokenBytesFallBackToText() {
        val w = wordsOf("perché no", listOf(" perch", "\uFFFD", "\uFFFD", " no"), listOf(0f, .1f, .2f, .5f), emptyList(), 0, 1_000_000)
        assertEquals(listOf("perché", "no"), w.map { it.text })
        assertEquals(2, wordsOf("a b", emptyList(), emptyList(), emptyList(), 0, 1_000_000).size)
        assertTrue(wordsOf(" ", emptyList(), emptyList(), emptyList(), 0, 1).isEmpty())
    }

    @Test fun spansJoinUpToTheLimit() {
        assertEquals(listOf(0 to 20, 25 to 40), joinSpans(listOf(0 to 10, 12 to 20, 25 to 40), 28))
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

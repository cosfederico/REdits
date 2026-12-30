package com.redits

import com.redits.model.*
import org.junit.Assert.*
import org.junit.Test

private const val S = 1_000_000L

class KeysTest {
    private val by = 16_000L
    /** From second 2 of its file on, at 10 s. */
    private val c = Clip("c", "m", 2 * S, 6 * S, startUs = 10 * S)

    @Test fun valuesRunFromKeyToKey() {
        val k = c.toggleKey(OPACITY, 11 * S, by).tuned(13 * S, by) { it.copy(opacity = 0f, x = .2f) }
        // What has no keyframes changes as a whole
        assertEquals(.2f, k.x); assertEquals(setOf(OPACITY), k.keys.keys); assertEquals(listOf(3 * S, 5 * S), k.keys.getValue(OPACITY).map { it.us })
        assertEquals(listOf(1f, 1f, .5f, 0f, 0f), listOf(10, 11, 12, 13, 14).map { k.at(it * S).opacity })
        // A trim leaves them on the footage, a move takes them along
        assertEquals(.5f, k.copy(inUs = 3 * S, startUs = 11 * S).at(12 * S).opacity); assertEquals(.5f, k.copy(startUs = 0).at(2 * S).opacity)
        assertEquals(listOf(11 * S, 13 * S), k.keyTimes); assertEquals(listOf(13 * S), k.copy(inUs = 4 * S, startUs = 12 * S).keyTimes)
        // Near enough counts as the same one
        assertEquals(2, k.tuned(13 * S + 9000, by) { it.copy(opacity = .3f) }.keys.getValue(OPACITY).size)
        // Without the last one it stays as it was there
        val gone = k.toggleKey(OPACITY, 11 * S, by).toggleKey(OPACITY, 13 * S, by); assertTrue(gone.keys.isEmpty()); assertEquals(0f, gone.opacity)
        assertEquals(listOf(4 * S, 5 * S), k.moveKey(OPACITY, 3 * S, 4 * S, by).keys.getValue(OPACITY).map { it.us })
    }

    @Test fun curvesAreSoftWhereTheyShouldBe() {
        for (e in Ease.entries) { val l = (0..100).map { e.of(it / 100f) }; assertEquals(0f, l.first()); assertEquals(1f, l.last()); l.zipWithNext { a, b -> assertTrue(b >= a) } }
        assertEquals(.5f, Ease.BOTH.of(.5f), 1e-3f); assertTrue(Ease.IN.of(.2f) < .1f); assertTrue(Ease.OUT.of(.8f) > .9f); assertEquals(.3f, Ease.LINEAR.of(.3f))
        // Slows down into the second key
        val k = listOf(Key(0, listOf(0f)), Key(100, listOf(1f), Ease.IN)); assertTrue(k.value(80, 0) > .9f); assertEquals(1f, k.value(500, 0))
    }

    @Test fun textsKeepTheirKeysThroughTrimsAndSplits() {
        val t = TextLayer("t", 2 * S, 6 * S, listOf(Word("w", "a", 0, 0)), CaptionStyle(color = 0xFFFF0000.toInt())).toggleKey("color", 2 * S, by).tuned(4 * S, by) { it.copy(style = it.style.copy(color = 0xFF0000FF.toInt())) }
        assertEquals(0xFF800080.toInt(), t.at(3 * S).style.color); assertEquals(t.at(3 * S).style.color, t.from(S).at(3 * S).style.color)
        val p = Project(name = "p", texts = listOf(t)).splitText("t", 3 * S)
        assertEquals(listOf(0xFF800080.toInt(), 0xFF0000FF.toInt()), listOf(3 * S, 5 * S).map { p.texts.last().at(it).style.color })
    }

    @Test fun songsKeepTheirKeysAtAnySpeed() {
        val a = AudioClip("a", "s", 0, 2 * S, 10 * S).toggleKey(VOLUME, 4 * S, by).tuned(6 * S, by) { it.copy(gainDb = -10f) }
        // Second 6 of the file comes later when it is slower
        val slow = a.at(.5f, 20 * S, false); assertEquals(0f, slow.at(8 * S).gainDb); assertEquals(-10f, slow.at(12 * S).gainDb)
        assertEquals(listOf(5f, -5f), a.leveled(-5f).let { l -> listOf(l.at(4 * S).gainDb, l.at(6 * S).gainDb) })
    }

    @Test fun movesFitTheirClipOrEndEarlier() {
        val z = c.copy(move = Move(Moves.ZOOM_IN, .5f))
        assertEquals(listOf(1f, 1.25f, 1.5f), listOf(10, 12, 14).map { z.shownAt(it * S).scale }); assertEquals(1.5f, z.copy(outUs = 4 * S).shownAt(12 * S).scale)
        val early = z.copy(move = Move(Moves.ZOOM_IN, .5f, 2 * S)); assertEquals(1.5f, early.shownAt(12 * S).scale); assertEquals(1.5f, early.shownAt(14 * S).scale)
        // A pan never shows an edge, and the picture goes against the camera
        for (k in listOf(Moves.LEFT, Moves.RIGHT, Moves.UP, Moves.DOWN)) for (us in 10 * S..14 * S step S / 2) c.copy(move = Move(k, .3f)).shownAt(us).let { assertTrue(maxOf(it.x, it.y, -it.x, -it.y) <= (it.scale - 1) / 2 + 1e-4f) }
        c.copy(move = Move(Moves.RIGHT)).let { assertTrue(it.shownAt(14 * S).x < it.shownAt(10 * S).x) }
        // As keyframes it is the same, also in two halves
        for (m in Moves.entries) for (e in Ease.entries) {
            val a = c.copy(move = Move(m, .3f, 3 * S, e)); val b = a.moveToKeys(); assertNull(b.move)
            val halves = Project(name = "p", clips = listOf(a), loose = true).splitClip("c", 12 * S).clips
            for (us in 10 * S until 14 * S step 250_000) { val want = a.shownAt(us)
                for (got in listOf(b, halves.first { us in it.startUs until it.endUs }).map { it.shownAt(us) }) { assertEquals("$m $e $us", want.scale, got.scale, 2e-3f); assertEquals(want.x, got.x, 2e-3f); assertEquals(want.y, got.y, 2e-3f) } }
        }
    }

    @Test fun transitionsLieOnTheCut() {
        fun two(t: Transition, at: Long = 14 * S) = Project(name = "p", clips = listOf(c, c.copy(id = "d", startUs = at, join = t)), loose = true)
        val (a, b) = two(Transition(Cut.CROSSFADE, 2 * S)).placed()
        assertTrue(a.shows(15 * S - 1) && !a.shows(15 * S)); assertTrue(b.shows(13 * S) && !b.shows(13 * S - 1)); assertEquals(.5f, b.weight(14 * S))
        // No longer than the clips, and gone with the neighbour
        assertEquals(2 * S, two(Transition(Cut.CROSSFADE, 60 * S)).placed()[1].leadUs); assertEquals(0L, two(Transition(Cut.CROSSFADE), 15 * S).placed()[1].leadUs)
        assertNull(two(Transition(Cut.BLACK), 15 * S).tidy().clips[1].join); assertNotNull(two(Transition(Cut.BLACK)).tidy().clips[1].join)
        val (x, y) = two(Transition(Cut.BLACK, 2 * S)).placed()
        assertEquals(1f, x.veil(12 * S).keep); assertEquals(.5f, x.veil(13 * S + S / 2).keep, 1e-3f); assertEquals(0f, y.veil(14 * S).keep); assertEquals(1f, y.veil(15 * S).keep)
        two(Transition(Cut.WHITE, 2 * S)).placed()[1].veil(14 * S).let { assertEquals(Veil(1f, 0f, 1f), it) }
        // On its own the clip fades from what is behind it
        val alone = Placed(c.copy(enter = Transition(Cut.CROSSFADE, 2 * S), leave = Transition(Cut.CROSSFADE, S)), MAIN)
        assertEquals(listOf(0f, .5f, 1f, .5f), listOf(10 * S, 11 * S, 12 * S, 13 * S + S / 2).map { alone.veil(it).alpha })
    }
}

package com.redits

import com.redits.engine.MaskSpace
import com.redits.model.*
import org.junit.Assert.*
import org.junit.Test

private const val S = 1_000_000L

class MaskTest {
    private val m = Media("m", "", "m", true, 60 * S, 1920, 1080)
    private val c = Clip("c", "m", 0, S)

    @Test fun everyShapeFillsItsBox() {
        for (s in MaskShape.entries) for (corners in listOf(0f, .5f, 1f)) {
            val o = Mask(shape = s, width = .8f, height = .4f, corners = corners).outline()
            assertTrue(o.size / 2 in 3..MASK_POINTS && o.none { it.isNaN() })
            val x = o.filterIndexed { i, _ -> i % 2 == 0 }; val y = o.filterIndexed { i, _ -> i % 2 == 1 }
            for ((want, got) in listOf(-.4f to x.min(), .4f to x.max(), -.2f to y.min(), .2f to y.max())) assertEquals("$s", want, got, 1e-3f)
        }
    }

    @Test fun masksHoldOnToTheFootage() {
        val a = Mask(x = .25f, y = .5f, width = .2f, height = .2f)
        fun at(c: Clip) = MaskSpace(c, m, 1920f, 1080f).at(a)
        assertEquals(480f, at(c).first, .1f); assertEquals(540f, at(c).second, .1f)
        assertEquals(1080f, MaskSpace(c, m, 1920f, 1080f).unit, .1f)
        // The left half alone fills the height, in the middle of the canvas
        assertEquals(960f, at(c.copy(crop = Crop(right = .5f))).first, .1f)
        // Turned by 90 degrees, what was on the left is on top
        assertEquals(60f, at(c.copy(rotation = 90f)).second, .1f); assertEquals(960f, at(c.copy(rotation = 90f)).first, .1f)
        // Dragging follows the finger on a turned clip too
        val turned = MaskSpace(c.copy(rotation = 30f, scale = .5f), m, 1920f, 1080f)
        val (x0, y0) = turned.at(a); val (x1, y1) = turned.at(turned.moved(a, 30f, -40f))
        assertEquals(30f, x1 - x0, .1f); assertEquals(-40f, y1 - y0, .1f)
    }

    @Test fun masksKeepTheirProportionsAndChangePlaces() {
        assertEquals(MAX_MASK, Mask(width = 1f, height = .5f).scaled(100f).width, 1e-4f); assertEquals(MAX_MASK / 2, Mask(width = 1f, height = .5f).scaled(100f).height, 1e-4f)
        val l = listOf("a", "b", "c").map { Mask(it) }
        assertEquals(listOf("b", "a", "c"), l.moved("a", 1).map { it.id }); assertEquals(l, l.moved("a", -1))
        val p = Project(name = "p", clips = listOf(c, c.copy(id = "d")), videoSync = true).restyleClip("c") { it.copy(masks = l) }
        assertEquals(listOf(l, l), p.clips.map { it.masks })
    }

    @Test fun patternsMoveWithTheFootage() {
        val a = PatternKind.CHECKER.on(Mask("a", zeroUs = 1_000_000)).let { it.copy(pattern = it.pattern!!.copy(moves = mapOf(PatternMove.ROTATE to 30f, PatternMove.SLIDE to .1f, PatternMove.GROW to 5f))) }
        a.playing(1_000_000).let { assertEquals(0f, it.rotation, 0f); assertEquals(.5f, it.x, 0f) }
        a.playing(3_000_000).let { assertEquals(60f, it.rotation, 1e-3f); assertEquals(.7f, it.x, 1e-4f); assertEquals("Squares do not grow", 0f, it.pattern!!.shift, 0f) }
        PatternKind.STRIPES.on(Mask("s")).copy(rotation = 90f).let { it.copy(pattern = it.pattern!!.copy(moves = mapOf(PatternMove.SLIDE to .1f))) }.playing(1_000_000).let { assertEquals("Across the stripes", .6f, it.y, 1e-4f); assertEquals(.5f, it.x, 1e-4f) }
        // Both halves of a cut go on as the whole did
        val p = Project(name = "p", clips = listOf(Clip("c", "m", 1_000_000, 9_000_000, masks = listOf(a)))); val cut = p.splitClip("c", 4_000_000)
        assertEquals(2, cut.clips.size); assertEquals(p.clips[0].shownAt(5_000_000).masks, cut.clips[1].shownAt(5_000_000).masks)
        // On another clip it starts as far after the beginning
        assertEquals(5_000_000, Clip("d", "m", 5_000_000, 6_000_000).look(p.clips[0]).masks[0].zeroUs)
        val keyed = p.clips[0].tuned(0, 0) { it.toggleKey(maskDial("a", "coverage"), 0, 0) }.toggleKey(maskDial("a", "coverage"), 0, 0)
        assertEquals(.9f, keyed.tuned(2_000_000, 0) { c -> c.copy(masks = c.masks.map { it.copy(pattern = it.pattern!!.copy(cover = .9f)) }) }.at(8_000_000).masks[0].pattern!!.cover, 1e-4f)
    }

    @Test fun mattesLoopAndFollowTheirTrack() {
        val m = Mask("a", matte = Matte(MatteFrom.TRACK, mediaId = "x", track = "o"), zeroUs = 100)
        assertEquals(listOf(0L, 9L, 0L, 9L), listOf(100L, 109L, 110L, 99L).map { m.loop(it, 10) })
        val p = Project(name = "p", clips = listOf(Clip("c", "m", 0, 10, masks = listOf(m))), overlays = listOf(VideoTrack("o", listOf(Clip("d", "n", 0, 10)))), loose = true)
        assertEquals("Only files in use", setOf("m", "n"), p.mediaIds())
        fun track(q: Project) = q.allClips.first { it.id == "c" }.masks[0].matte!!.track
        val swapped = p.moveTrack("o", 0); assertEquals("d", swapped.clips[0].id); assertEquals(MAIN, track(swapped)); assertEquals(swapped.trackOf("d"), track(swapped))
        assertEquals("o", track(swapped.moveTrack("o", 0)))
        assertEquals(setOf("m", "n", "x"), p.eachClip { c -> c.copy(masks = c.masks.map { it.copy(matte = it.matte!!.copy(from = MatteFrom.MEDIA)) }) }.mediaIds())
        m.copy(matte = Matte()).through(Channel.COLOR).let { assertTrue(it.invert); assertFalse(it.through(Channel.RED).invert); assertEquals(.5f, it.through(Channel.RED).matte!!.level, 0f) }
    }
}

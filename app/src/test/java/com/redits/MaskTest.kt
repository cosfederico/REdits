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
}

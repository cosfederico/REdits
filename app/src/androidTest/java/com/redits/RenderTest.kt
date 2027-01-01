package com.redits

import android.graphics.Bitmap
import android.net.Uri
import android.opengl.GLES30
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.caption.CaptionPainter
import com.redits.data.Store
import com.redits.data.Strip
import com.redits.data.probe
import com.redits.data.stripImage
import com.redits.engine.Egl
import com.redits.engine.FrameRenderer
import com.redits.model.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val S = 1_000_000L

/** Reads back what the renderer draws; there is no video, so everything is text on black. */
@RunWith(AndroidJUnit4::class)
class RenderTest {
    private val egl = Egl()
    private lateinit var frames: FrameRenderer

    @Before fun open() { egl.use(egl.offscreen(1080, 1920)); frames = FrameRenderer(InstrumentationRegistry.getInstrumentation().targetContext) }
    @After fun close() { frames.release(); egl.release() }

    private class Shot(val w: Int, val h: Int, private val px: IntArray) {
        /** Red, green, blue at a place given in fractions, from the top left. */
        fun at(x: Float, y: Float) = px[(h - 1 - (y * h).toInt()) * w + (x * w).toInt()].let { listOf(it and 255, it shr 8 and 255, it shr 16 and 255) }
        fun light(x: Int, y: Int) = px[(h - 1 - y) * w + x].let { (it and 255) + (it shr 8 and 255) + (it shr 16 and 255) } / 3
        /** Left, top, right, bottom of everything that is not black. */
        fun ink(): List<Int> {
            var l = w; var t = h; var r = -1; var b = -1
            for (y in 0 until h) for (x in 0 until w) if (light(x, y) > 40) { l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y) }
            return listOf(l, t, r, b)
        }
        fun small(k: Int) = FloatArray((w / k) * (h / k)) { i -> var s = 0; for (y in 0 until k) for (x in 0 until k) s += light(i % (w / k) * k + x, i / (w / k) * k + y); s / (k * k).toFloat() }
    }

    private fun shot(p: Project, us: Long = 0, w: Int = 270, h: Int = 480, media: Map<String, Media> = emptyMap()): Shot {
        frames.draw(p, media, us, w, h)
        val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.LITTLE_ENDIAN)
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
        assertEquals(GLES30.GL_NO_ERROR, GLES30.glGetError())
        return Shot(w, h, IntArray(w * h).also { b.asIntBuffer().get(it) })
    }

    private fun text(s: String, style: CaptionStyle = CaptionStyle(size = 110f, y = .5f, reveal = Reveal.ALL), id: String = s) =
        TextLayer(id, 0, 4 * S, listOf(Word(text = "x", startUs = 0, endUs = 0)), style).retext(s)

    /** A plain box of one colour in the middle. */
    private fun box(color: Long, id: String, f: (CaptionStyle) -> CaptionStyle = { it }) =
        text("M", f(CaptionStyle(size = 200f, y = .5f, reveal = Reveal.ALL, color = color.toInt(), backdrop = Backdrop(true, color.toInt(), 1f, 80f, 0f))), id)

    private fun project(vararg t: TextLayer) = Project(name = "t", width = 1080, height = 1920, texts = t.toList())

    private fun near(want: List<Int>, got: List<Int>, by: Int = 3, what: String = "") = assertTrue("$what wanted $want got $got", want.zip(got).all { (a, b) -> abs(a - b) <= by })

    @Test fun lastTextIsInFront() {
        val p = project(box(0xFFFF0000, "a"), box(0xFF00FF00, "b"))
        near(listOf(0, 255, 0), shot(p).at(.5f, .5f))
        near(listOf(255, 0, 0), shot(p.reorder("a", 1)).at(.5f, .5f))
        assertEquals(listOf(0, 0, 0), shot(p, 4 * S + 1).at(.5f, .5f))
        assertEquals(listOf(0, 0, 0), shot(p).at(.05f, .05f))
    }

    @Test fun blendModesMatchTheirFormulas() {
        val b = listOf(200, 100, 40); val s = listOf(120, 220, 60)
        fun soft(b: Double, s: Double) = if (s < .5) b - (1 - 2 * s) * b * (1 - b) else b + (2 * s - 1) * (sqrt(b) - b)
        val formulas = mapOf<Blend, (Double, Double) -> Double>(
            Blend.NORMAL to { _, y -> y }, Blend.MULTIPLY to { x, y -> x * y }, Blend.SCREEN to { x, y -> x + y - x * y },
            Blend.OVERLAY to { x, y -> if (x < .5) 2 * x * y else 1 - 2 * (1 - x) * (1 - y) }, Blend.SOFT_LIGHT to ::soft, Blend.ADD to { x, y -> min(1.0, x + y) },
            Blend.DARKEN to { x, y -> min(x, y) }, Blend.LIGHTEN to { x, y -> max(x, y) }, Blend.DIFFERENCE to { x, y -> abs(x - y) },
        )
        assertEquals(Blend.entries.toSet(), formulas.keys)
        for ((mode, f) in formulas) for (o in listOf(1f, .5f)) {
            val got = shot(project(box(0xFFC86428, "a"), box(0xFF78DC3C, "b") { it.copy(blend = mode, opacity = o) })).at(.5f, .5f)
            near(b.zip(s).map { (x, y) -> (255 * (x / 255.0 * (1 - o) + f(x / 255.0, y / 255.0) * o)).toInt() }, got, 4, "$mode $o")
        }
    }

    /** White around the picture in [w] × [h], and how far the corner reaches in on both sides. */
    @Test fun framesKeepTheirCornersInEveryFormat() {
        val f = VideoFrame(FrameKind.ROUNDED, .05f, .2f, 0xFFFFFFFF.toInt())
        for ((w, h) in listOf(270 to 480, 480 to 270, 300 to 300)) {
            val s = shot(Project(name = "t", width = w * 4, height = h * 4, frame = f), w = w, h = h)
            val edge = (.05f * min(w, h)).toInt()
            assertTrue(s.light(edge / 2, h / 2) > 250 && s.light(w / 2, edge / 2) > 250); assertEquals(0, s.light(w / 2, h / 2))
            // Along both sides the round part ends after the same length, in all corners
            fun across(y: Int, back: Boolean) = (0 until w / 2).first { s.light(if (back) w - 1 - it else it, y) < 128 }
            fun down(x: Int, back: Boolean) = (0 until h / 2).first { s.light(x, if (back) h - 1 - it else it) < 128 }
            val k = edge + 6
            val reach = listOf(across(k, false), across(k, true), across(h - 1 - k, false), down(k, false), down(k, true), down(w - 1 - k, false))
            assertTrue("$w $h $reach", reach.max() - reach.min() <= 2 && reach.min() > edge + 6)
        }
        for (k in FrameKind.entries) shot(Project(name = "t", width = 1080, height = 1920, frame = k.start())).ink().let { if (k in listOf(FrameKind.POLAROID, FrameKind.CAMERA, FrameKind.FILM)) assertTrue("$k", it[2] > 0) }
        val t = box(0xFFFF0000, "a") { it.copy(x = 0f) }
        near(listOf(255, 0, 0), shot(project(t).copy(frame = f)).at(.02f, .5f)); near(listOf(255, 255, 255), shot(project(t).copy(frame = f.copy(above = true))).at(.02f, .5f))
    }

    @Test fun hiddenTextsAreNotDrawn() {
        val a = box(0xFFFF0000, "a"); val b = box(0xFF00FF00, "b")
        near(listOf(255, 0, 0), shot(project(a, b.copy(hidden = true))).at(.5f, .5f))
        val c = CaptionTrack(CaptionStyle(size = 400f, y = .5f), items = listOf(Caption("c", 0, S, listOf(Word("w", "MMM", 0, S)))))
        assertTrue(shot(project().copy(captions = c)).ink()[2] > 0); assertEquals(-1, shot(project().copy(captions = c.copy(hidden = true))).ink()[2])
    }

    @Test fun videosLieOverEachOther() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val f = Store.mediaFile("test-over", "sync.mp4")
        inst.context.assets.open("sync.mp4").use { i -> f.outputStream().use(i::copyTo) }
        val m = probe(inst.targetContext, "test-over", Uri.fromFile(f), "o"); val media = mapOf(m.id to m)
        try {
            val main = Clip("a", m.id, 0, S, fill = true)
            fun over(f: (Clip) -> Clip) = Project(name = "t", width = 1080, height = 1920, clips = listOf(main), overlays = listOf(VideoTrack("v", listOf(f(Clip("b", m.id, 2 * S + S / 2, 3 * S + S / 2, fill = true))))))
            fun at(p: Project, x: Float = .5f, y: Float = .5f) = shot(p, S / 2, media = media).at(x, y)
            val back = at(over { it }.copy(overlays = emptyList())); val front = at(over { it })
            Log.i("RenderTest", "videos $back $front"); assertTrue(back.zip(front).any { (a, b) -> abs(a - b) > 40 })
            fun mixed(f: (Int, Int) -> Double) = back.zip(front).map { (a, b) -> f(a, b).toInt().coerceIn(0, 255) }
            near(mixed { a, b -> (a + b) / 2.0 }, at(over { it.copy(opacity = .5f) }), 4, "opacity")
            near(mixed { a, b -> a * b / 255.0 }, at(over { it.copy(blend = Blend.MULTIPLY) }), 4, "multiply")
            near(mixed { a, b -> a + b.toDouble() }, at(over { it.copy(blend = Blend.ADD) }), 4, "add")
            near(mixed { a, b -> a + b / 2.0 }, at(over { it.copy(blend = Blend.ADD, opacity = .5f) }), 4, "half add")
            // Halfway through a crossfade both are there in equal parts, with nothing of the black behind them
            val joined = Project(name = "t", width = 1080, height = 1920, clips = listOf(main, Clip("b", m.id, 2 * S + S / 2, 3 * S + S / 2, fill = true, startUs = S)), loose = true)
            fun cut(t: Transition?, us: Long) = shot(joined.copy(clips = listOf(joined.clips[0], joined.clips[1].copy(join = t))), us, media = media).at(.5f, .5f)
            val a0 = shot(joined.copy(clips = listOf(main.copy(outUs = 2 * S))), S, media = media).at(.5f, .5f); val b0 = cut(null, S)
            near(a0.zip(b0).map { (a, b) -> (a + b) / 2 }, cut(Transition(Cut.CROSSFADE, S), S), 5, "crossfade")
            near(listOf(0, 0, 0), cut(Transition(Cut.BLACK, S), S), 3, "black"); near(listOf(255, 255, 255), cut(Transition(Cut.WHITE, S), S), 3, "white"); near(listOf(255, 255, 255), cut(Transition(Cut.FLASH, S), S), 3, "flash")
            near(mixed { a, b -> (a + b) / 2.0 }, at(over { it.copy(keys = mapOf(OPACITY to listOf(Key(2 * S + S / 2, listOf(0f)), Key(3 * S + S / 2, listOf(1f))))) }), 5, "keyframes")
            assertEquals("gap", listOf(0, 0, 0), shot(joined.copy(clips = listOf(joined.clips[1])), S / 2, media = media).at(.5f, .5f))
            // Smaller and cropped it only covers its own part, also with a blend mode or a filter
            for (g in listOf<(Clip) -> Clip>({ it }, { it.copy(adjust = Adjust(sharpness = 1f, detail = .5f)) })) {
                val small = over { c -> g(c.copy(scale = .5f, x = .25f, crop = Crop(right = .5f))) }
                near(back, at(small, .1f), 3, "beside"); near(front, at(small, .75f), 6, "inside")
            }
            assertEquals(back, at(over { it }.let { p -> p.copy(overlays = p.overlays.map { it.copy(hidden = true) }) }))
            // Without a main video it is on black
            assertEquals(listOf(0, 0, 0), at(over { it.copy(scale = .3f) }.copy(videoHidden = true), .05f))
        } finally { Store.deleteMedia("test-over") }
    }

    /** Red on top, blue below, and clear at the right. Lies on the phone as a PNG of 400 × 400. */
    private fun image(run: (Media) -> Unit) {
        val f = Store.mediaFile("test-image", "image.png")
        val b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        for (y in 0 until 400) for (x in 0 until 300) b.setPixel(x, y, if (y < 200) 0xFFFF0000.toInt() else 0xFF0000FF.toInt())
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        try { run(probe(app, "test-image", Uri.fromFile(f), "i")) } finally { Store.deleteMedia("test-image") }
    }

    private val red = listOf(255, 0, 0); private val blue = listOf(0, 0, 255); private val none = listOf(0, 0, 0)

    @Test fun imagesAreDrawnUprightAndSeeThrough() = image { m ->
        assertTrue(m.isImage && !m.isVideo && !m.hasAudio); assertEquals(400 to 400, m.width to m.height)
        val c = Clip("i", m.id, IMAGE_US / 2, IMAGE_US / 2 + 3 * S)
        val p = Project(name = "t", width = 1080, height = 1080, clips = listOf(c))
        fun at(p: Project, x: Float, y: Float, us: Long = 2 * S) = shot(p, us, 400, 400, mapOf(m.id to m)).at(x, y)
        near(red, at(p, .3f, .3f)); near(blue, at(p, .3f, .7f)); near(none, at(p, .9f, .3f)); near(none, at(p, .3f, .3f, 3 * S + 1))
        // Over another one the clear part shows what is behind, also with a filter
        for (a in listOf(Adjust(), Adjust(sharpness = 1f))) {
            val two = p.copy(overlays = listOf(VideoTrack("v", listOf(c.copy(id = "o", rotation = 180f, adjust = a)))))
            near(red, at(two, .1f, .2f)); near(blue, at(two, .5f, .2f)); near(red, at(two, .9f, .8f))
        }
        // The timeline shows it too
        stripImage(InstrumentationRegistry.getInstrumentation().targetContext, m)
        val s = Strip.open(m.id)!!; assertEquals(1, s.count); assertEquals(255, s.pixels(9)[(10 * s.width + 10) * 4].toInt() and 255)
    }

    @Test fun masksCombineInTheirOrder() = image { m ->
        fun at(x: Float, y: Float, vararg a: Mask, f: (Clip) -> Clip = { it }) =
            shot(Project(name = "t", width = 1080, height = 1080, clips = listOf(f(Clip("i", m.id, IMAGE_US / 2, IMAGE_US / 2 + S, masks = a.toList())))), 0, 400, 400, mapOf(m.id to m)).at(x, y)
        val a = Mask("a", MaskShape.RECTANGLE, .3f, .25f, .4f, .3f)
        near(red, at(.3f, .25f, a)); near(red, at(.12f, .12f, a)); near(none, at(.3f, .45f, a)); near(none, at(.55f, .25f, a))
        near(none, at(.3f, .25f, a.copy(invert = true))); near(blue, at(.3f, .7f, a.copy(invert = true)))
        // A circle leaves out the corners, a turned square reaches further than before
        near(red, at(.3f, .25f, a.copy(shape = MaskShape.ELLIPSE))); near(none, at(.12f, .12f, a.copy(shape = MaskShape.ELLIPSE))); near(red, at(.3f, .07f, a.copy(rotation = 90f)))
        val b = Mask("b", MaskShape.RECTANGLE, .3f, .25f, .1f, .1f)
        near(none, at(.3f, .25f, a, b.copy(mode = MaskMode.SUBTRACT))); near(red, at(.15f, .25f, a, b.copy(mode = MaskMode.SUBTRACT)))
        near(red, at(.3f, .25f, a, b.copy(mode = MaskMode.INTERSECT))); near(none, at(.15f, .25f, a, b.copy(mode = MaskMode.INTERSECT)))
        // The hole first is filled again by what is added after it
        near(red, at(.3f, .25f, b.copy(mode = MaskMode.SUBTRACT), a)); near(none, at(.3f, .25f, b.copy(mode = MaskMode.SUBTRACT))); near(blue, at(.3f, .7f, b.copy(mode = MaskMode.SUBTRACT)))
        // Half way at the edge of a feather, and on a filtered clip the same
        for (g in listOf<(Clip) -> Clip>({ it }, { it.copy(adjust = Adjust(detail = .5f)) }))
            near(listOf(128, 0, 0), at(.3f, .4f, a.copy(feather = .1f), f = g), 8, "feather")
        near(red, at(.3f, .25f, a.copy(feather = .1f)))
        // Goes along with the clip
        near(red, at(.4f, .375f, a) { it.copy(scale = .5f) }); near(none, at(.3f, .25f, a) { it.copy(scale = .5f) })
    }

    @Test fun textsCanCoverTheCaptions() {
        val c = CaptionTrack(CaptionStyle(size = 200f, y = .5f, reveal = Reveal.ALL, color = 0xFFFF0000.toInt(), backdrop = Backdrop(true, 0xFFFF0000.toInt(), 1f, 80f, 0f)), items = listOf(Caption("c", 0, S, listOf(Word("w", "M", 0, S)))))
        val p = project(box(0xFF00FF00, "a")).copy(captions = c)
        near(listOf(255, 0, 0), shot(p).at(.5f, .5f))
        near(listOf(0, 255, 0), shot(p.reorder("a", 1)).at(.5f, .5f))
    }

    @Test fun animationMovesWithoutRepainting() {
        val p = project(box(0xFFFFFFFF, "a") { it.copy(enter = Motion.FADE, enterMs = 1000, leave = Motion.LEFT, leaveMs = 1000) })
        near(List(3) { 131 }, shot(p, S / 2).at(.5f, .5f), 6)
        near(List(3) { 255 }, shot(p, 2 * S).at(.5f, .5f))
        val rest = shot(p, 2 * S).ink(); val going = shot(p, 3 * S + S / 2).ink()
        assertTrue("$rest $going", going[0] < rest[0] - 3 && going[2] < rest[2] - 3 && going[1] == rest[1])
    }

    @Test fun gradientRunsAcrossTheWholeText() {
        val s = CaptionStyle(size = 200f, y = .5f, reveal = Reveal.ALL, color = 0xFFFF0000.toInt(), gradient = Gradient(true, 0xFF0000FF.toInt(), 0f))
        val shot = shot(project(text("MM MM", s)))
        val (l, t, r, b) = shot.ink()
        fun side(from: Int, to: Int) = (t..b).flatMap { y -> (from..to).map { x -> shot.at(x / 270f + .001f, y / 480f + .001f) } }.filter { it.sum() > 200 }.let { c -> List(3) { k -> c.map { it[k] }.average() } }
        val left = side(l, l + 12); val right = side(r - 12, r)
        assertTrue("$left $right", left[0] > 200 && left[2] < 60 && right[2] > 200 && right[0] < 60)
    }

    @Test fun previewLooksLikeTheExport() {
        val fancy = CaptionStyle(font = "Montserrat", weight = 800, size = 120f, x = .45f, y = .4f, rotation = -12f, reveal = Reveal.ALL, shadow = Shadow(true), outline = Outline(true, 0xFFFF4646.toInt(), 10f), backdrop = Backdrop(true, 0xFF5A6BFF.toInt(), .8f, 24f, 30f, true), enter = Motion.GROW, idle = Idle.SWING)
        val p = project(text("Hello there\nmy friend 🎉", fancy), text("overlay", CaptionStyle(font = "Pacifico", size = 160f, y = .45f, blend = Blend.OVERLAY, reveal = Reveal.ALL)))
        for (us in listOf(200_000L, 1_300_000L)) {
            val a = shot(p, us, 270, 480).small(3); val b = shot(p, us, 1080, 1920).small(12)
            val off = a.indices.map { abs(a[it] - b[it]) }
            Log.i("RenderTest", "preview against export: mean ${off.average()} most ${off.max()}")
            assertTrue("${off.average()}", off.average() < 2.0); assertTrue(b.max() > 150)
        }
    }

    @Test fun longTextStaysOnTheCanvas() {
        val words = List(120) { "overflowing" }.joinToString(" ")
        val l = text(words).let { CaptionPainter.layout(it.track, it.caption, 1080, 1920) }
        assertTrue("${l.height}", l.height <= 1920 && l.width <= .84f * 1080 + 1); assertEquals(120, l.boxes.size)
        val one = text("Donaudampfschifffahrtsgesellschaft").let { CaptionPainter.layout(it.track, it.caption, 1080, 1920) }
        assertTrue(one.width <= .84f * 1080 + 1)
        // An empty line takes room
        fun height(s: String) = text(s).let { CaptionPainter.layout(it.track, it.caption, 1080, 1920) }.height
        assertEquals(height("a\nb\nc"), height("a\n\nc"), .5f)
    }

    private fun area(s: String, f: (CaptionStyle) -> CaptionStyle) =
        text(s, f(CaptionStyle(size = 60f, y = .5f, reveal = Reveal.ALL, width = .6f, height = .3f))).let { CaptionPainter.layout(it.track, it.caption, 1080, 1920) }

    private val edge = .6f * 1080 / 2
    private val tall = .3f * 1920

    @Test fun justifiedLinesReachBothEdges() {
        val s = "The quick brown fox jumps over the lazy dog and then runs away into the deep dark forest"
        val l = area(s) { it.copy(fit = TextFit.JUSTIFY, align = Align.LEFT) }
        val lines = l.boxes.groupBy { it.line }.values.toList()
        assertTrue(lines.size > 2)
        fun left(b: List<com.redits.caption.WordBox>) = b.first().let { it.cx - it.width / 2 }
        fun right(b: List<com.redits.caption.WordBox>) = b.last().let { it.cx + it.width / 2 }
        lines.dropLast(1).filter { it.size > 1 }.forEach { assertEquals(-edge, left(it), .5f); assertEquals(edge, right(it), .5f) }
        assertEquals(-edge, left(lines.last()), .5f); assertTrue(right(lines.last()) < edge - 5)
        val full = area(s) { it.copy(fit = TextFit.JUSTIFY, align = Align.FULL) }.boxes.groupBy { it.line }.values.last()
        if (full.size > 1) { assertEquals(-edge, left(full), .5f); assertEquals(edge, right(full), .5f) }
        // The last line before a typed break is not stretched either
        val broken = area("one two\nthree four five six seven eight nine ten eleven") { it.copy(fit = TextFit.JUSTIFY, align = Align.RIGHT) }.boxes.groupBy { it.line }.values.first()
        assertEquals(2, broken.size); assertEquals(edge, right(broken), .5f); assertTrue(left(broken) > -edge + 50)
        // Too much text gets smaller until it fits the height
        val small = area(List(80) { "word" }.joinToString(" ")) { it.copy(fit = TextFit.JUSTIFY) }
        assertTrue(small.height <= tall + 1 && small.shrink < 1f); assertEquals(80, small.boxes.size)
    }

    @Test fun dynamicTextFillsItsArea() {
        for (s in listOf("GO", "Hello world", "This is what a dynamic text looks like when it fills", "a b c d e f g h i j", "Supercalifragilistic is\nlong", List(90) { "many" }.joinToString(" "))) {
            for ((w, h) in listOf(.6f to .3f, .9f to .08f, .2f to .6f)) {
                val l = area(s) { it.copy(fit = TextFit.DYNAMIC, width = w, height = h) }
                val wide = w * 1080; val high = h * 1920
                assertEquals(tokens(s).size, l.boxes.size)
                assertTrue("$s in $w $h: ${l.width} ${l.height}", l.width <= wide + 1 && l.height <= high + 1)
                assertTrue("$s in $w $h touches no side: ${l.width}/$wide ${l.height}/$high", l.width > wide - 1 || l.height > high - 1)
                // Every line is as wide as the others
                val widths = l.boxes.groupBy { it.line }.values.map { b -> b.last().let { it.cx + it.width / 2 } - b.first().let { it.cx - it.width / 2 } }
                assertTrue("$widths", widths.max() - widths.min() < 1.5f)
            }
        }
        val typed = area("one two three\nfour") { it.copy(fit = TextFit.DYNAMIC) }.boxes
        assertTrue(typed[3].line > typed[2].line)
        // A larger gap takes room from the letters
        fun size(gap: Float) = area("wide open") { it.copy(fit = TextFit.DYNAMIC, height = .08f, wordSpacing = gap) }.boxes[0].height
        assertTrue(size(80f) < size(0f))
        // One size for the letters and another one for a word still counts
        val t = text("small BIG", CaptionStyle(size = 60f, y = .5f, fit = TextFit.DYNAMIC, height = .1f, reveal = Reveal.ALL)); val big = t.restyle(setOf(t.words[1].id)) { it.copy(size = 120f) }
        CaptionPainter.layout(big.track, big.caption, 1080, 1920).boxes.let { assertEquals(2f, it[1].height / it[0].height, .01f) }
    }

    @Test fun pictureStaysInsideTheArea() {
        for (fit in listOf(TextFit.JUSTIFY, TextFit.DYNAMIC)) {
            val ink = shot(project(text("Fill this box with some words please", CaptionStyle(size = 60f, y = .5f, reveal = Reveal.ALL, width = .6f, height = .3f, fit = fit, align = Align.FULL)))).ink()
            Log.i("RenderTest", "$fit ink $ink")
            assertTrue("$fit $ink", ink[0] >= 53 && ink[2] <= 217 && ink[1] >= 167 && ink[3] <= 313)
            assertTrue("$fit $ink", ink[0] <= 58 && ink[2] >= 211 || fit == TextFit.DYNAMIC && ink[1] <= 180 && ink[3] >= 300)
        }
    }

    @Test fun fittingIsFastEnoughToDrag() {
        val t = text(List(120) { "word$it" }.joinToString(" "), CaptionStyle(size = 60f, y = .5f, height = .5f, fit = TextFit.DYNAMIC, reveal = Reveal.ALL))
        val start = SystemClock.elapsedRealtime()
        repeat(20) { CaptionPainter.layout(t.track.copy(style = t.style.copy(maxLines = 1000, width = .5f + it * .01f)), t.caption, 1080, 1920) }
        val ms = (SystemClock.elapsedRealtime() - start) / 20
        Log.i("RenderTest", "120 words fitted in $ms ms")
        assertTrue("$ms", ms < 40)
    }

    @Test fun wordsCarryTheirOwnLook() {
        val s = CaptionStyle(size = 120f, y = .5f, reveal = Reveal.ALL)
        val t = text("mono mono 🎉", s)
        fun with(i: Int, f: (CaptionStyle) -> CaptionStyle) = t.restyle(setOf(t.words[i].id), f)
        fun boxes(l: TextLayer) = CaptionPainter.layout(l.track, l.caption, 270, 480).boxes
        val plain = shot(project(t)); val at = boxes(t)
        fun x(i: Int) = .5f + at[i].cx / 270
        val y = .5f + at[0].cy / 480
        // Only the second of two equal words turns red
        val red = shot(project(with(1) { it.copy(color = 0xFFFF0000.toInt()) }))
        fun colours(shot: Shot, i: Int) = (-20..20).flatMap { dx -> (-8..8).map { dy -> shot.at(x(i) + dx / 270f, y + dy / 480f) } }.filter { it.max() > 200 }
        assertTrue(colours(red, 0).all { it[1] > 150 }); assertTrue(colours(red, 1).isNotEmpty() && colours(red, 1).all { it[1] < 60 })
        // Marked word: its box is filled, the other one stays black
        val mark = shot(project(with(1) { it.copy(color = 0xFF000000.toInt(), backdrop = Backdrop(true, 0xFFFFFF00.toInt(), 1f, 4f, 0f)) }))
        near(listOf(255, 255, 0), mark.at(x(1), y - at[1].lineHeight * .4f / 480)); near(listOf(0, 0, 0), mark.at(x(0), y - at[0].lineHeight * .4f / 480))
        // Heavier letters are wider, in a font of one weight too
        assertTrue(boxes(with(0) { it.copy(bold = true) })[0].width > at[0].width + .5f)
        val anton = text("mono", s.copy(font = "Anton")); fun light(l: TextLayer) = shot(project(l)).small(1).sum()
        assertTrue(light(anton.copy(style = anton.style.copy(bold = true))) > light(anton) * 1.03f)
        assertFalse(com.redits.caption.Fonts.bends("Anton")); assertTrue(com.redits.caption.Fonts.bends("Montserrat"))
        // Underline is below the letters and runs through the gap between two words
        val gap = (at[0].cx + at[0].width / 2 + at[1].cx - at[1].width / 2) / 2
        val line = shot(project(t.copy(style = s.copy(underline = true)))); val under = y + (at[0].baseline + at[0].height * .13f) / 480
        assertTrue(line.at(.5f + gap / 270, under).max() > 150); assertEquals(listOf(0, 0, 0), plain.at(.5f + gap / 270, under))
        val one = shot(project(with(0) { it.copy(underline = true) })); assertEquals(0, one.at(x(1), under).max()); assertTrue(one.at(x(0), under).max() > 150)
        assertNotEquals(plain.ink(), shot(project(t.copy(style = s.copy(italic = true)))).ink())
    }

    @Test fun styledWordsAppearWithTheirWord() {
        val s = CaptionStyle(size = 150f, y = .5f, reveal = Reveal.CUT)
        val c = Caption("c", 0, 2 * S, listOf(Word("a", "one", 0, S), Word("b", "two", S, 2 * S, s.copy(color = 0xFFFF0000.toInt(), underline = true, backdrop = Backdrop(true, 0xFF0000FF.toInt(), 1f)))))
        val p = Project(name = "t", captions = CaptionTrack(s, items = listOf(c)))
        fun blue(us: Long) = shot(p, us).let { q -> (0 until 270).sumOf { x -> (200 until 280).count { y -> q.at((x + .5f) / 270, (y + .5f) / 480).let { it[2] > 200 && it[0] < 60 } } } }
        assertEquals(0, blue(S / 2)); assertTrue(blue(S + S / 2) > 200)
        val word = p.copy(captions = p.captions.copy(style = s.copy(reveal = Reveal.WORD)))
        assertEquals(0, shot(word, S / 2).let { q -> (0 until 270).count { x -> q.at((x + .5f) / 270, .5f)[2] in 201..255 && q.at((x + .5f) / 270, .5f)[0] < 60 } })
    }

    @Test fun hiddenPunctuationTakesNoRoom() {
        fun boxes(s: String, hide: Boolean, fit: TextFit = TextFit.NONE) = text(s, CaptionStyle(size = 60f, y = .5f, fit = fit, hidePunctuation = hide, reveal = Reveal.ALL)).let { CaptionPainter.layout(it.track, it.caption, 1080, 1920) }
        for (fit in TextFit.entries) {
            val a = boxes("one — two!", true, fit); val b = boxes("one two", false, fit)
            assertEquals(b.boxes.map { it.text to it.cx }, a.boxes.map { it.text to it.cx }); assertEquals(listOf(0, 2), a.boxes.map { it.index })
            // The break in front of a hidden word is still there
            assertEquals(listOf(0, 1), boxes("one\n— two", true, fit).boxes.map { it.line })
        }
        // Nothing left to show is not an error
        assertEquals(-1, shot(project(text("...", CaptionStyle(y = .5f, hidePunctuation = true, reveal = Reveal.ALL, backdrop = Backdrop(true, -1, 1f))))).ink()[2])
        assertEquals(0, boxes("?!", true, TextFit.DYNAMIC).boxes.size)
    }

    @Test fun missingFontShowsAsTheDefault() {
        fun ink(font: String) = shot(project(text("Hamburg", CaptionStyle(font = font, size = 140f, y = .5f, reveal = Reveal.ALL)))).ink()
        assertEquals(ink("TikTokSans"), ink("Gone.ttf")); assertNotEquals(ink("TikTokSans"), ink("Pacifico"))
        assertFalse(com.redits.caption.Fonts.has("Gone.ttf")); assertTrue(com.redits.caption.Fonts.has("Pacifico"))
    }

    @Test fun manyLayersStayCheap() {
        val p = project(*Array(60) { i -> text("Layer $i", CaptionStyle(size = 90f, x = .3f + i % 5 * .1f, y = .1f + i * .013f, reveal = Reveal.ALL, shadow = Shadow(true), idle = Idle.FLOAT), "l$i") })
        fun time(from: Int, n: Int): Long { val t = SystemClock.elapsedRealtime(); for (i in from until from + n) shot(p, i * 33_333L, 540, 960); return (SystemClock.elapsedRealtime() - t) / n }
        val first = time(0, 1); val next = time(1, 15)
        Log.i("RenderTest", "60 layers: first frame $first ms, then $next ms")
        // Software rendering here; what counts is that painting happens once
        assertTrue("$first $next", next < first)
    }

    @Test fun missingMediaShowsABannerInItsPlace() {
        val m = Media("test-lost", "file:///none.mp4", "none", true, 4 * S, 1920, 1080, rotation = 90, lost = true)
        fun at(f: (Clip) -> Clip) = shot(Project(name = "t", width = 1080, height = 1920, clips = listOf(f(Clip("a", m.id, 0, 4 * S)))), S, media = mapOf(m.id to m))
        // Upright, as the picture would be, over all of it: the yellow edge is at every side
        near(listOf(0, 0, 269, 479), at { it }.ink()); at { it }.let { s -> near(listOf(255, 194, 61), s.at(.5f, .002f), 20); near(listOf(31, 31, 31), s.at(.5f, .1f), 3) }
        // It follows the clip, and a crop makes it smaller instead of cutting it off
        near(listOf(67, 120, 202, 359), at { it.copy(scale = .5f) }.ink())
        val c = at { it.copy(scale = .5f, crop = Crop(top = .5f)) }; near(listOf(67, 180, 202, 299), c.ink())
        near(at { it.copy(scale = .5f) }.at(.5f, .3f).map { it / 2 }, at { it.copy(scale = .5f, opacity = .5f) }.at(.5f, .3f), 3)
    }

    /** The image as a clip with [a] in a square canvas, 400 px large. */
    private fun masked(m: Media, vararg a: Mask, us: Long = 0, f: (Project) -> Project = { it }) =
        shot(f(Project(name = "t", width = 1080, height = 1080, clips = listOf(Clip("i", m.id, IMAGE_US / 2, IMAGE_US / 2 + 4 * S, masks = a.toList())), loose = true)), us, 400, 400, mapOf(m.id to m))

    @Test fun patternsCoverWhatTheySay() = image { m ->
        val zero = Mask("a", zeroUs = IMAGE_US / 2)
        // Squares of a tenth, counted from the middle: those next to it that show touch at their corners
        val checks = PatternKind.CHECKER.on(zero).copy(width = .1f, height = .1f)
        masked(m, checks).let { s -> near(red, s.at(.45f, .45f)); near(none, s.at(.55f, .45f)); near(blue, s.at(.55f, .55f)); near(none, s.at(.45f, .55f)) }
        near(red, masked(m, checks.copy(invert = true)).at(.55f, .45f)); near(red, masked(m, checks.copy(x = .6f)).at(.55f, .45f))
        // A shape over a pattern leaves a hole in it, and circles start where they are told to
        masked(m, checks, Mask("b", MaskShape.ELLIPSE, .45f, .45f, .05f, .05f, mode = MaskMode.SUBTRACT)).let { near(none, it.at(.45f, .45f)); near(red, it.at(.415f, .415f)); near(blue, it.at(.55f, .55f)) }
        PatternKind.RINGS.on(zero).copy(x = .3f, y = .3f).let { a -> masked(m, a).let { near(red, it.at(.3f, .3f)); near(none, it.at(.3f, .2f)); near(none, it.at(.4f, .3f)); near(red, it.at(.5f, .3f)) } }
        // The share of white pixels is about the coverage, for all of them, and the ends leave nothing out
        for (k in PatternKind.entries) {
            fun share(c: Float, vary: Float = 0f) = masked(m, k.on(zero).let { it.copy(feather = 0f, pattern = it.pattern!!.copy(cover = c, vary = vary)) }).let { s -> (0 until 70).sumOf { x -> (5 until 95).count { y -> s.at(x / 100f, y / 100f).max() > 128 } } / 6300f }
            assertEquals("$k at 0", 0f, share(0f), .002f); assertEquals("$k at 1", 1f, share(1f), .002f)
            val half = share(.5f); Log.i("RenderTest", "$k $half"); assertTrue("$k $half", half in .2f..k.let { if (it == PatternKind.CLOUDS) .8f else .62f })
            if (k.varied) assertTrue("$k varies", share(.5f, 1f) in .02f..half - .05f)
        }
        // Each animation changes the picture, and a second later in the same way again
        for (k in PatternKind.entries) for (v in k.moves) {
            val a = k.on(zero).let { it.copy(pattern = it.pattern!!.copy(vary = .6f, moves = mapOf(v to v.start))) }
            fun seen(us: Long) = masked(m, a, us = us).small(20)
            assertTrue("$k $v", seen(0).zip(seen(S / 2)) { x, y -> abs(x - y) }.max() > 8)
        }
    }

    @Test fun clipsAreMaskedByChannelsFilesAndTracks() = image { m ->
        val self = Mask("a", width = 1f, height = 1f, feather = 1f, matte = Matte())
        fun Mask.by(f: (Matte) -> Matte) = copy(matte = f(matte!!))
        // Red is 21 % bright and blue 7 %
        masked(m, self).let { near(listOf(54, 0, 0), it.at(.3f, .3f)); near(listOf(0, 0, 18), it.at(.3f, .7f)) }
        masked(m, self.by { it.copy(channel = Channel.BLUE) }).let { near(none, it.at(.3f, .3f)); near(blue, it.at(.3f, .7f)) }
        masked(m, self.through(Channel.COLOR).by { it.copy(color = 0xFFFF0000.toInt()) }).let { near(none, it.at(.3f, .3f)); near(blue, it.at(.3f, .7f)) }
        // Another file: the same image a quarter smaller, so its edge lies within the clip. Its clear part hides
        val file = self.by { Matte(MatteFrom.MEDIA, m.id, channel = Channel.ALPHA) }.copy(width = .5f, height = .5f)
        masked(m, file).let { near(none, it.at(.1f, .3f)); near(red, it.at(.3f, .3f)); near(none, it.at(.7f, .3f)) }
        masked(m, file.copy(rotation = 180f)).let { near(none, it.at(.3f, .3f)); near(red, it.at(.5f, .3f)) }
        near(red, masked(m, file.by { it.copy(mediaId = "gone") }).at(.1f, .3f))
        // A hidden track above, whose clip is there for the first second
        val track = self.by { Matte(MatteFrom.TRACK, track = "o", channel = Channel.RED) }
        fun over(us: Long, hidden: Boolean = true, a: Mask = track) = masked(m, a, us = us) { it.copy(overlays = listOf(VideoTrack("o", listOf(Clip("o", m.id, IMAGE_US / 2, IMAGE_US / 2 + S, scale = .5f, y = .25f)), hidden = hidden))) }
        over(0).let { near(none, it.at(.3f, .3f)); near(blue, it.at(.3f, .6f)); near(none, it.at(.3f, .9f)) }
        near(red, over(0, false).at(.3f, .6f)); near(none, over(2 * S).at(.3f, .6f))
        near(red, over(0, a = track.by { it.copy(track = "deleted") }).at(.3f, .3f)); near(red, over(0, a = track.by { it.copy(track = MAIN) }).at(.3f, .3f))
        // The track has a mask of its own: blue is taken out of it, and nothing of that is left behind
        val blue0 = self.through(Channel.COLOR).by { it.copy(color = 0xFF0000FF.toInt()) }
        masked(m, track.by { it.copy(channel = Channel.ALPHA) }) { it.copy(overlays = listOf(VideoTrack("o", listOf(Clip("o", m.id, IMAGE_US / 2, IMAGE_US / 2 + S, masks = listOf(blue0))), hidden = true))) }.let { near(red, it.at(.3f, .3f)); near(none, it.at(.3f, .7f)) }
        // Two that use each other come to an end, and a shape still cuts into what a picture left
        masked(m, track) { it.copy(overlays = listOf(VideoTrack("o", listOf(Clip("o", m.id, IMAGE_US / 2, IMAGE_US / 2 + S, masks = listOf(track.by { t -> t.copy(track = MAIN) })))))) }
        near(none, masked(m, self.by { it.copy(channel = Channel.ALPHA) }, Mask("b", MaskShape.RECTANGLE, .3f, .3f, .2f, .2f, mode = MaskMode.SUBTRACT)).at(.3f, .3f))
    }

    @Test fun masksFromVideosPlayAndStartOver() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val f = Store.mediaFile("test-over", "sync.mp4")
        inst.context.assets.open("sync.mp4").use { i -> f.outputStream().use(i::copyTo) }
        val v = probe(inst.targetContext, "test-over", Uri.fromFile(f), "o")
        try { image { m ->
            val a = Mask("a", width = 1f, height = 1f, feather = 1f, matte = Matte(MatteFrom.MEDIA, v.id), zeroUs = IMAGE_US / 2)
            val p = Project(name = "t", width = 1080, height = 1080, clips = listOf(Clip("i", m.id, IMAGE_US / 2, IMAGE_US / 2 + 3 * v.durationUs, masks = listOf(a))), loose = true)
            fun seen(us: Long) = shot(p, us, 400, 400, mapOf(m.id to m, v.id to v)).small(20)
            fun far(a: FloatArray, b: FloatArray) = a.zip(b) { x, y -> abs(x - y) }.max()
            val first = seen(S / 2); val second = seen(2 * S + S / 2)
            assertTrue("It plays", far(first, second) > 5); assertTrue("It starts over", far(first, seen(v.durationUs + S / 2)) < 3)
        } } finally { Store.deleteMedia("test-over") }
    }
}

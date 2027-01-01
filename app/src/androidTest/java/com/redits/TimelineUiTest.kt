package com.redits

import android.app.UiAutomation
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.caption.CaptionPainter
import com.redits.data.Store
import com.redits.data.probe
import com.redits.model.*
import com.redits.ui.HomeScreen
import com.redits.ui.REditsTheme
import com.redits.ui.editor.Editor
import com.redits.ui.editor.EditorScreen
import com.redits.ui.editor.Page
import com.redits.ui.editor.Panel
import com.redits.ui.editor.Preview
import com.redits.ui.editor.Sel
import com.redits.ui.editor.Timeline
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

private const val S = 1_000_000L

/** Real touches on the real timeline, 1 s = 60 dp, playhead in the middle. */
@RunWith(AndroidJUnit4::class)
class TimelineUiTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ui: UiAutomation = inst.uiAutomation
    private lateinit var scene: ActivityScenario<MainActivity>
    private lateinit var e: Editor
    private var mid = 0f
    private var d = 1f

    private fun word(id: String, a: Long, b: Long) = Word(id, id, a, b)

    @Before fun open() {
        val app = inst.targetContext
        val f = Store.mediaFile("test-sync", "sync.mp4")
        inst.context.assets.open("sync.mp4").use { i -> f.outputStream().use(i::copyTo) }
        Store.save(probe(app, "test-sync", Uri.fromFile(f), "sync").copy(scenes = listOf(2 * S, 4 * S)))
        val p = Project(id = "test-ui", name = "t", clips = listOf(Clip("a", "test-sync", 0, 3 * S), Clip("b", "test-sync", 3 * S, 6 * S)),
            captions = CaptionTrack(items = listOf(Caption("c", S / 2, 2 * S + S / 2, listOf(word("w1", S / 2, S), word("w2", S, 2 * S), word("w3", 2 * S, 5 * S / 2)), mediaId = "test-sync")))).upgraded()
        scene = ActivityScenario.launch(MainActivity::class.java)
        scene.onActivity { a ->
            e = Editor(app, p)
            mid = a.resources.displayMetrics.widthPixels / 2f; d = a.resources.displayMetrics.density
            a.setContent { REditsTheme { Column { Timeline(e, Modifier.fillMaxWidth().height(260.dp)) {}; Preview(e, Modifier.fillMaxWidth().height(300.dp)) } } }
        }
        idle(); SystemClock.sleep(400)
    }

    @After fun close() { scene.onActivity { e.close(); Store.deleteProject("test-ui"); Store.deleteMedia("test-song"); Store.media.value.values.filter { it.name == "image" || it.uri.endsWith("image.png") }.forEach { Store.deleteMedia(it.id) }; Store.deleteMedia("test-image") }; scene.close(); SystemClock.sleep(500) }

    // Row centres with captions, before and after a caption is selected
    private val captionY get() = 40 * d
    private val wordY get() = 73 * d
    private val clipY get() = if (e.caption == null) 88 * d else 121 * d
    private fun x(us: Long) = mid + (us - e.player.position.value) / 1e6f * e.zoom * d

    private fun send(t0: Long, action: Int, vararg at: Pair<Float, Float>) {
        val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val pos = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first; y = at[i].second; pressure = 1f; size = 1f } }
        val ev = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, at.size, props, pos, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        ui.injectInputEvent(ev, true); ev.recycle()
    }

    private fun drag(x0: Float, y: Float, x1: Float, hold: Long = 0, y1: Float = y) {
        val t = SystemClock.uptimeMillis()
        send(t, MotionEvent.ACTION_DOWN, x0 to y); SystemClock.sleep(hold)
        for (i in 1..12) { send(t, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 12 to y + (y1 - y) * i / 12); SystemClock.sleep(16) }
        SystemClock.sleep(120)
        send(t, MotionEvent.ACTION_UP, x1 to y1); SystemClock.sleep(700); idle()
    }

    private fun tap(x: Float, y: Float) { val t = SystemClock.uptimeMillis(); send(t, MotionEvent.ACTION_DOWN, x to y); send(t, MotionEvent.ACTION_UP, x to y); SystemClock.sleep(250); idle() }

    /** Samples that play can keep a slow device from ever being idle. */
    private fun idle() { val done = java.util.concurrent.CountDownLatch(1); inst.waitForIdle { done.countDown() }; done.await(2, java.util.concurrent.TimeUnit.SECONDS) }

    /** Where something with this text or description is on screen, null when it is not there. */
    private fun find(label: String): android.graphics.Rect? {
        // It would answer with what was there before
        if (android.os.Build.VERSION.SDK_INT >= 34) ui.clearCache()
        return generateSequence(listOfNotNull(ui.rootInActiveWindow)) { l -> l.flatMap { p -> (0 until p.childCount).mapNotNull(p::getChild) }.ifEmpty { null } }.flatten()
            .firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }?.let { n -> android.graphics.Rect().also(n::getBoundsInScreen) }
    }

    /** Waits until something is on screen, or gone from there. */
    private fun sees(label: String, there: Boolean = true) {
        val end = SystemClock.uptimeMillis() + 5_000
        while ((find(label) != null) != there) { assertTrue("$label, expected $there", SystemClock.uptimeMillis() < end); SystemClock.sleep(100) }
    }

    private fun press(label: String) { sees(label); val r = find(label) ?: error("No $label"); tap(r.exactCenterX(), r.exactCenterY()); SystemClock.sleep(400) }

    @Test fun pinchZooms() {
        val t = SystemClock.uptimeMillis(); val y = clipY; val s = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(t, MotionEvent.ACTION_DOWN, mid - 60 to y); send(t, MotionEvent.ACTION_POINTER_DOWN or s, mid - 60 to y, mid + 60 to y)
        for (i in 1..12) { send(t, MotionEvent.ACTION_MOVE, mid - 60 - i * 15 to y, mid + 60 + i * 15 to y); SystemClock.sleep(16) }
        send(t, MotionEvent.ACTION_POINTER_UP or s, mid - 240 to y, mid + 240 to y); send(t, MotionEvent.ACTION_UP, mid - 240 to y)
        idle()
        assertEquals(240f, e.zoom, 30f)
    }

    @Test fun markersAreTappedMovedNamedAndDeleted() {
        fun marks() = e.project.marks.map { it.us to it.name }
        scene.onActivity { a -> a.setContent { REditsTheme { EditorScreen(e.project, e) {} } } }; idle()
        press("Add marker"); assertEquals(listOf(0L to ""), marks()); assertEquals(Sel.None, e.sel)
        // There is one already
        press("Add marker"); assertEquals(1, marks().size); assertEquals(Sel.OfMark(e.project.marks[0].id), e.sel)
        SystemClock.sleep(700); val y = find("Timeline")!!.top + 30 * d
        // It snaps to the cut, where others snap to it
        drag(x(0), y, x(3 * S) - 6 * d); assertEquals(listOf(3 * S to ""), marks())
        tap(x(3 * S), y); assertEquals(Sel.None, e.sel)
        drag(x(3 * S), y, x(3 * S), 900); press("Rename"); sees("Save")
        press("Cancel"); assertEquals(Sel.OfMark(e.project.marks[0].id), e.sel)
        scene.onActivity { e.changeMark(e.mark!!.id) { it.copy(us = S, name = "A rather long name") }; e.end(); e.select(Sel.None) }; idle()
        // Also its name selects it
        tap(x(S) + 30 * d, y); assertEquals(Sel.OfMark(e.project.marks[0].id), e.sel)
        // From one to the next, and no further
        scene.onActivity { e.edit { it.copy(marks = it.marks + Mark("m2", 2 * S)) } }; idle()
        press("Previous"); assertEquals(S, e.mark!!.us)
        press("Next"); assertEquals("m2", e.mark!!.id); assertEquals(2 * S, e.player.position.value)
        press("Next"); assertEquals("m2", e.mark!!.id)
        val button = find("Add marker"); press("Previous"); assertEquals(S, e.player.position.value); assertEquals("It stays beside any timecode", button, find("Add marker"))
        scene.onActivity { e.edit { it.copy(marks = it.marks.filter { m -> m.id != "m2" }) } }; idle()
        press("Delete"); assertEquals(0, marks().size); assertEquals(Sel.None, e.sel)
    }

    @Test fun scrollMovesPlayhead() {
        drag(mid + 100, clipY, mid + 100 - 120 * d)
        assertEquals(2.0, e.player.position.value / 1e6, .25)
    }

    /** Scrolls by exactly [us]; the first step is the one that passes the touch slop and does not count. */
    private fun scroll(us: Long) {
        val t = SystemClock.uptimeMillis(); val x0 = mid + 100 * d; val x1 = x0 - 20 * d; val y = clipY
        // Without the pauses Android predicts the finger further along than it went
        send(t, MotionEvent.ACTION_DOWN, x0 to y); SystemClock.sleep(100); send(t, MotionEvent.ACTION_MOVE, x1 to y); SystemClock.sleep(100)
        for (i in 1..12) { SystemClock.sleep(16); send(t, MotionEvent.ACTION_MOVE, x1 - us / 1e6f * 60 * d * i / 12 to y) }
        SystemClock.sleep(120)
        send(t, MotionEvent.ACTION_UP, x1 - us / 1e6f * 60 * d to y); SystemClock.sleep(500); idle()
    }

    @Test fun playheadStaysOnFramesAndSnaps() {
        scroll(1_310_000)
        assertEquals(e.project.toFrame(1_310_000), e.player.position.value)
        scene.onActivity { e.player.seek(1_000_000) }
        // 2 dp short of the video cut at 2 s
        scroll(970_000)
        assertEquals(2 * S, e.player.position.value)
        scene.onActivity { e.edit { it.copy(snap = it.snap.copy(on = false)) }; e.player.seek(1_000_000) }
        scroll(970_000)
        assertEquals(e.project.toFrame(1_970_000), e.player.position.value)
    }

    /** Puts one song under the clips and selects it. Its row is in the middle of [songY]. */
    private fun song(inUs: Long, outUs: Long, vararg beats: Long) {
        Store.save(Media("test-song", "", "s", false, 6 * S, beats = beats.toList(), song = Song("s", "s", "")))
        scene.onActivity { e.edit { it.copy(audio = listOf(AudioClip("m", "test-song", 0, inUs, outUs, markers = MarkerMode.BEATS))) }; e.select(Sel.OfAudio("m")) }
        idle()
    }
    private val songY get() = 141 * d

    @Test fun beatInsideMovedSongMeetsCut() {
        song(0, 2_500_000, 700_000, 2_300_000)
        // Brings the first beat 3 dp short of the cut at 2 s, where neither end is near anything
        drag(x(S), songY, x(S) + 1.25f * 60 * d)
        assertEquals(1_300_000, e.project.audio[0].startUs)
    }

    @Test fun beatInsideSlidSongMeetsCut() {
        song(500_000, 2_500_000, 2_300_000)
        scene.onActivity { e.open(Panel.SLIDE) }
        drag(x(S), songY, x(S) + .17f * 60 * d)
        val a = e.project.audio[0]
        assertEquals(0, a.startUs); assertEquals(300_000, a.inUs); assertEquals(2_300_000, a.outUs)
        // Its ends do not trim here, a tap does not end it, and after it the song moves again
        drag(x(2 * S) + 6 * d, songY, x(2 * S) - 54 * d); e.project.audio[0].let { assertEquals(0, it.startUs); assertEquals(2 * S, it.durationUs); assertTrue(it.inUs > S) }
        tap(x(S), songY); assertEquals(Panel.SLIDE, e.panel)
        scene.onActivity { e.open(null) }; drag(x(S), songY, x(S) + 60 * d); assertTrue(e.project.audio[0].startUs > S / 2)
    }

    @Test fun cutInsideTrimmedClipMeetsBeat() {
        song(0, 2_500_000, 1_200_000)
        tap(x(2 * S), clipY)
        // Released 2 dp short of the beat at 1.2 s
        drag(x(0) - 6 * d, clipY, x(0) - 6 * d + 1.17f * 60 * d)
        assertEquals(listOf(1_200_000L, 1_200_000L, 3 * S), e.project.clips[0].let { listOf(it.startUs, it.inUs, it.endUs) })
    }

    @Test fun trimSnapsToVideoCut() {
        tap(x(2 * S), clipY)
        assertEquals(Sel.OfClip("a"), e.sel)
        // Released 4 dp away from the cut at 2 s
        drag(x(3 * S) + 6 * d, clipY, x(2 * S) + 10 * d)
        assertEquals(2 * S, e.project.clips[0].outUs)
        // The next one stays where it is
        assertEquals(3 * S, e.project.clips[1].startUs); assertEquals(6 * S, e.project.durationUs)
        scene.onActivity { e.undo() }
        assertEquals(3 * S, e.project.clips[0].outUs)
    }

    @Test fun playheadStaysWhenOthersMove() {
        scene.onActivity { e.player.seek(S / 5) }
        idle(); SystemClock.sleep(200)
        val at = e.player.position.value
        scene.onActivity { e.open(Panel.LINES); e.select(Sel.OfCaption("c")) }
        assertEquals(Panel.LINES, e.panel)
        scene.onActivity { e.select(Sel.None) }
        assertNull(e.panel)
        idle()
        fun still(what: String) = assertEquals(what, at, e.player.position.value)
        tap(x(3 * S + S / 5), clipY); assertEquals(Sel.OfClip("b"), e.sel); still("clip")
        tap(x(S), captionY); assertEquals("c", e.caption?.id); still("caption")
        tap(x(9 * S / 4), wordY); assertEquals("w3", e.word?.id); still("word")
        drag(x(5 * S / 2) + 6 * d, captionY, x(5 * S / 2) + 6 * d - 12 * d); still("caption end")
        val c = e.project.captions.items[0]
        assertEquals(2.3, c.endUs / 1e6, .04); assertEquals(c.endUs, c.words.last().endUs)
        tap(x(2 * S), clipY); drag(x(3 * S) + 6 * d, clipY, x(3 * S) + 6 * d - 25 * d); assertTrue(e.project.clips[0].outUs < 3 * S); still("clip end")
    }

    @Test fun leftTrimLeavesTheCaption() {
        tap(x(2 * S), clipY)
        val t = SystemClock.uptimeMillis(); val x0 = x(0) - 6 * d; val y = clipY
        send(t, MotionEvent.ACTION_DOWN, x0 to y)
        for (i in 1..10) { send(t, MotionEvent.ACTION_MOVE, x0 + 9 * d * i to y); SystemClock.sleep(16) }
        idle()
        assertEquals(1.5, e.project.clips[0].inUs / 1e6, .05)
        assertEquals("w1 w2 w3", e.project.captions.items[0].text)
        for (i in 9 downTo 0) { send(t, MotionEvent.ACTION_MOVE, x0 + 9 * d * i to y); SystemClock.sleep(16) }
        send(t, MotionEvent.ACTION_UP, x0 to y); SystemClock.sleep(500)
        assertEquals("w1 w2 w3", e.project.captions.items[0].text)
    }

    @Test fun holdReorders() {
        scene.onActivity { e.zoom = 25f }
        idle()
        drag(mid + 25 * d, clipY, mid + 5 * 25 * d, hold = 600)
        assertEquals(listOf("b", "a"), e.project.clips.map { it.id })
        // The caption went along with its clip
        assertEquals(3.5, e.project.captions.items[0].startUs / 1e6, .01)
    }

    @Test fun wordMarkerMovesAlone() {
        tap(x(S), captionY)
        assertEquals("c", e.caption?.id)
        tap(x(3 * S / 2), wordY)
        assertEquals("w2", e.word?.id)
        drag(x(S) + 6 * d, wordY, x(S) + 6 * d + 24 * d)
        val c = e.project.captions.items[0]
        assertEquals(1.4, c.words[1].startUs / 1e6, .06)
        assertEquals(S / 2, c.words[0].startUs); assertEquals(2 * S, c.words[2].startUs)
        assertEquals(S / 2 to 5 * S / 2, c.startUs to c.endUs)
    }

    private fun layer(id: String, from: Long, to: Long) = TextLayer(id, from, to, listOf(Word(text = "Text", startUs = 0, endUs = 0)))

    @Test fun textsMoveAndStackInTheTimeline() {
        scene.onActivity { e.edit { it.copy(texts = listOf(layer("t", 3 * S / 2, 5 * S / 2), layer("u", 0, S / 2))) } }
        idle()
        // Rows of captions, then texts
        val y = 73 * d
        tap(x(2 * S), y); assertEquals(Sel.OfText("t"), e.sel)
        drag(x(2 * S), y, x(2 * S) - 50 * d)
        val t = e.project.texts[0]
        assertEquals(.7, t.startUs / 1e6, .06); assertEquals(S, t.endUs - t.startUs); assertEquals(e.project.toFrame(t.startUs), t.startUs)
        // The end lands on the cut at 2 s
        drag(x(t.endUs) + 6 * d, y, x(2 * S) + 9 * d)
        assertEquals(t.startUs to 2 * S, e.project.texts[0].let { it.startUs to it.endUs })
        drag(x(t.startUs) - 6 * d, y, x(t.startUs) - 6 * d - 24 * d)
        // Now they overlap, so u in front keeps its row and t goes below
        assertEquals(mapOf("u" to 0, "t" to 1), textRows(e.project.texts))
        tap(x(S), 106 * d); assertEquals(Sel.None, e.sel)
        scene.onActivity { repeat(3) { e.undo() } }
        assertEquals(3 * S / 2 to 5 * S / 2, e.project.texts[0].let { it.startUs to it.endUs })
    }

    @Test fun textMovesGrowsAndTurnsInThePreview() {
        scene.onActivity { e.edit { it.copy(captions = CaptionTrack(), texts = listOf(layer("under", 0, 3 * S), layer("over", 0, 3 * S))) } }
        idle()
        val h = 300 * d; val w = h * 1080 / 1920; val top = 260 * d
        fun text() = e.project.texts.last()
        tap(mid, top + h / 2); assertEquals(Sel.OfText("over"), e.sel)
        drag(mid, top + h / 2, mid + w * .2f, y1 = top + h * .7f)
        assertEquals(.7f, text().style.x, .06f); assertEquals(.7f, text().style.y, .06f)
        scene.onActivity { e.edit { p -> p.text("over") { it.copy(style = it.style.copy(x = .5f, y = .5f)) } } }
        idle()
        val l = CaptionPainter.layout(text().track, text().caption, w.toInt(), h.toInt())
        val cx = l.width / 2 + 8 * d; val cy = l.height / 2 + 8 * d
        drag(mid + cx, top + h / 2 + cy, mid + 2 * cx, y1 = top + h / 2 + 2 * cy)
        assertEquals(220f, text().style.size, 12f); assertEquals(1.68f, text().style.width, .1f); assertEquals(0f, text().style.rotation, 1f); assertEquals(.5f, text().style.x, .01f)
        scene.onActivity { e.undo() }
        assertEquals(110f, text().style.size, .01f)
        // Around the centre by a quarter
        drag(mid + cx, top + h / 2 + cy, mid - cy, y1 = top + h / 2 + cx)
        assertEquals(90f, text().style.rotation, 4f)
        assertEquals("only one of them", 0f, e.project.texts[0].style.rotation, 0f)
        tap(mid - w * .45f, top + h * .05f); assertEquals(Sel.None, e.sel)
    }

    @Test fun areaIsPulledAtItsSides() {
        val style = CaptionStyle(y = .5f, width = .6f, height = .3f, fit = TextFit.DYNAMIC, reveal = Reveal.ALL)
        scene.onActivity { e.edit { it.copy(captions = CaptionTrack(style, items = it.captions.items.map { c -> c.copy(startUs = 0) } + Caption("z", 5 * S / 2, 3 * S, listOf(word("w9", 5 * S / 2, 3 * S))))) }; e.select(Sel.OfCaption("c")) }
        idle()
        val h = 300 * d; val w = h * 1080 / 1920; val top = 260 * d; val cy = top + h / 2
        fun area() = e.project.captions.let { t -> t.styleOf(t.items[0]) }
        // Right side outwards by a tenth: the left one stays
        drag(mid + .3f * w, cy, mid + .4f * w)
        assertEquals(.7f, area().width, .02f); assertEquals(.55f, area().x, .01f); assertEquals(.3f, area().height, .001f)
        // Top left corner inwards
        val l = mid + (area().x - .5f - area().width / 2) * w
        drag(l, cy - .15f * h, l + .1f * w, y1 = cy - .05f * h)
        assertEquals(.6f, area().width, .02f); assertEquals(.2f, area().height, .02f); assertEquals(.55f, area().y, .01f)
        assertTrue("synced", e.project.captions.items.all { it.style == null })
        // A chosen word does not get in the way
        scene.onActivity { e.choose("w2") }
        val right = mid + (area().x - .5f + area().width / 2) * w; val start = area().width
        drag(right, top + area().y * h, right - .1f * w)
        assertEquals(start - .1f, area().width, .02f); assertTrue(e.project.captions.items[0].words.all { it.style == null })
        drag(right - .1f * w, top + area().y * h, right)
        scene.onActivity { e.choose(null) }
        scene.onActivity { e.setSyncArea(false) }
        val before = e.project.captions.style
        drag(mid + (area().x - .5f) * w, top + (area().y + area().height / 2) * h, mid + (area().x - .5f) * w, y1 = top + (area().y + area().height / 2 + .1f) * h)
        assertEquals(.3f, area().height, .02f)
        assertEquals(before, e.project.captions.style); assertNull(e.project.captions.items[1].style)
        // From the middle it moves as a whole
        val size = area().let { it.width to it.height }
        drag(mid + (area().x - .5f) * w, top + area().y * h, mid + (area().x - .75f) * w, y1 = top + (area().y - .1f) * h)
        assertEquals(.35f, area().x, .06f); assertEquals(size, area().let { it.width to it.height })
        // It cannot be pulled inside out
        drag(mid + (area().x - .5f + area().width / 2) * w, top + area().y * h, mid - w)
        assertEquals(.06f, area().width, .001f)
    }

    @Test fun tapsInThePreviewChooseWordsToStyle() {
        scene.onActivity { e.edit { it.copy(captions = CaptionTrack(), texts = listOf(TextLayer("t", 0, 3 * S, listOf(word("a", 0, 0), word("b", 0, 0), word("c", 0, 0)), CaptionStyle(size = 200f, y = .5f, wordSpacing = 80f, reveal = Reveal.ALL)))) }; e.select(Sel.OfText("t")); e.open(Panel.STYLE) }
        idle()
        val h = 300 * d; val w = h * 1080 / 1920
        val boxes = e.text!!.let { CaptionPainter.layout(it.track, it.caption, w.toInt(), h.toInt()).boxes }
        fun tapWord(i: Int) = tap(mid + boxes[i].cx, 260 * d + h / 2 + boxes[i].cy)
        tapWord(0); tapWord(2)
        assertEquals(listOf("a", "c"), e.words.map { it.id }); assertNull(e.word); assertEquals(Panel.STYLE, e.panel)
        scene.onActivity { e.restyle { it.copy(color = 1) }; e.end() }
        assertEquals(listOf(1, null, 1), e.text!!.words.map { it.style?.color })
        tapWord(0); assertEquals("c", e.word?.id)
        // Words show while they are styled, whatever the reveal, but not during playback
        scene.onActivity { e.edit { p -> p.text("t") { it.copy(style = it.style.copy(reveal = Reveal.CUT)) } } }
        assertEquals(Reveal.ALL, e.shown.texts[0].style.reveal); assertEquals(Reveal.CUT, e.project.texts[0].style.reveal)
        scene.onActivity { e.toggle(); assertEquals(Reveal.CUT, e.shown.texts[0].style.reveal); e.toggle() }
        scene.onActivity { e.plain() }
        assertEquals(listOf(1, null, null), e.text!!.words.map { it.style?.color })
        scene.onActivity { e.choose(null); e.plain() }
        assertTrue(e.text!!.words.all { it.style == null })
    }

    @Test fun switchesLeftOfTheRowsHideAndMute() {
        song(0, 3 * S)
        scene.onActivity { e.select(Sel.None); e.edit { it.copy(texts = listOf(layer("t", 0, S), layer("u", S / 2, 2 * S))) }; e.player.seek(0) }
        idle(); SystemClock.sleep(200)
        val x = 30 * d
        // Rows: captions, two of texts, video, music
        tap(x, captionY); assertTrue(e.project.captions.hidden); assertEquals(Sel.None, e.sel)
        tap(x, 73 * d); assertEquals(listOf("u"), e.project.texts.filter { it.hidden }.map { it.id })
        tap(x, 106 * d); assertEquals(listOf("t", "u"), e.project.texts.filter { it.hidden }.map { it.id })
        // The video has an eye over a speaker
        tap(x, 139 * d); assertTrue(e.project.videoHidden); assertFalse(e.project.videoMuted)
        tap(x, 168 * d); assertTrue(e.project.videoHidden && e.project.videoMuted); assertTrue(e.project.clips.none { it.muted })
        tap(x, 139 * d); assertFalse(e.project.videoHidden); assertTrue(e.project.videoMuted)
        tap(x, 207 * d); assertTrue(e.project.audio.single().muted)
        tap(x, captionY); assertFalse(e.project.captions.hidden)
        scene.onActivity { repeat(8) { e.undo() } }
        assertFalse(e.project.videoMuted || e.project.videoHidden || e.project.captions.hidden || e.project.audio.single().muted || e.project.texts.any { it.hidden })
        // Out of the way once the row starts further left
        scene.onActivity { e.player.seek(6 * S) }
        idle(); SystemClock.sleep(200)
        tap(x, 139 * d); tap(x, 168 * d); assertFalse(e.project.videoMuted || e.project.videoHidden)
    }

    @Test fun captionsMergeTowardsTheChosenSide() {
        scene.onActivity { e.select(Sel.OfCaption("c")); e.splitCaption(1); e.project.captions.items.last().let { e.select(Sel.OfCaption(it.id)) }; e.splitCaption(1) }
        fun texts() = e.project.captions.items.map { it.text }
        assertEquals(listOf("w1", "w2", "w3"), texts())
        val mid = e.project.captions.items[1].id
        scene.onActivity { e.mergeCaption(mid, false) }
        assertEquals(listOf("w1 w2", "w3"), texts()); assertEquals("w1 w2", e.caption?.text)
        scene.onActivity { e.undo(); e.mergeCaption(mid, true) }
        assertEquals(listOf("w1", "w2 w3"), texts()); assertEquals(mid, e.caption?.id)
        // Nothing on that side
        scene.onActivity { e.mergeCaption(mid, true) }; assertEquals(2, texts().size)
        scene.onActivity { e.mergeCaption("c", false) }; assertEquals(2, texts().size)
    }

    @Test fun styleStaysOpenWhateverChanges() {
        scene.onActivity { e.select(Sel.None); e.open(Panel.STYLE); e.restyle { it.copy(bold = true) }; e.end() }
        assertEquals(Panel.STYLE, e.panel)
        scene.onActivity { e.undo() }; assertEquals(Panel.STYLE, e.panel)
        scene.onActivity { e.select(Sel.OfCaption("c")); e.open(Panel.STYLE); e.restyle { it.copy(bold = true) }; e.end() }
        assertEquals(Panel.STYLE, e.panel)
        // It was the last one
        scene.onActivity { e.delete() }; assertNull(e.panel); assertEquals(Sel.None, e.sel)
    }

    @Test fun newCaptionGoesToThePlayhead() {
        scene.onActivity { e.player.seek(S); e.addCaption() }
        assertEquals(1, e.project.captions.items.size); assertNull(e.panel)
        scene.onActivity { e.player.seek(3 * S); e.addCaption() }
        val c = e.caption!!
        assertEquals(3 * S to 5 * S, c.startUs to c.endUs); assertEquals(Panel.LINES, e.panel); assertEquals(c.id, e.fresh)
    }

    @Test fun holdingAnItemOpensItsMenu() {
        song(0, 2 * S)
        scene.onActivity { e.select(Sel.None); e.edit { it.copy(texts = listOf(layer("t", 0, 2 * S))) } }; idle()
        fun hold(x: Float, y: Float) { val t = SystemClock.uptimeMillis(); send(t, MotionEvent.ACTION_DOWN, x to y); SystemClock.sleep(600); send(t, MotionEvent.ACTION_UP, x to y); SystemClock.sleep(600); idle() }
        // Rows with nothing selected: captions, text, video, music. At rest a hold moves nothing
        val before = e.project
        for ((y, s) in listOf(captionY to Sel.OfCaption("c"), 73 * d to Sel.OfText("t"), 121 * d to Sel.OfClip("a"), 174 * d to Sel.OfAudio("m"))) {
            fun size() = e.project.let { listOf(it.captions.items.size, it.texts.size, it.clips.size, it.audio.size).sum() }
            scene.onActivity { e.select(Sel.None) }; idle()
            hold(x(S), y); assertEquals(s, e.sel); assertEquals(before, e.project.copy(modifiedAt = before.modifiedAt))
            press("Duplicate"); assertEquals("$s", 6, size()); assertNotEquals(s, e.sel); assertEquals(s::class, e.sel::class)
            scene.onActivity { e.undo(); e.select(Sel.None) }; idle()
            hold(x(S), y); press("Delete")
            // Only that: the caption stays without the clip it was spoken in
            assertEquals("$s", 4, size())
            scene.onActivity { e.undo() }
        }
        // The selected item too
        scene.onActivity { e.select(Sel.OfText("t")) }; idle()
        hold(x(S), 73 * d); press("Delete"); assertTrue(e.project.texts.isEmpty())
    }

    @Test fun captionsRowSelectsTheTrack() {
        // Right of the only caption, which ends at 2.5 s
        tap(x(2 * S + 9 * S / 10), captionY); assertEquals(Sel.Captions, e.sel)
        tap(x(S), captionY); assertEquals("c", e.caption?.id)
        tap(x(S), captionY); assertEquals(Sel.Captions, e.sel)
        // Styling goes on when a caption is picked meanwhile
        scene.onActivity { e.open(Panel.STYLE); e.select(Sel.OfCaption("c")) }; assertEquals(Panel.STYLE, e.panel)
        scene.onActivity { e.select(Sel.Captions); e.delete() }
        assertTrue(e.project.captions.items.isEmpty()); assertEquals(Sel.None, e.sel); assertNull(e.panel)
        scene.onActivity { e.undo() }; assertEquals("c", e.project.captions.items.single().id)
        // One of several gone leaves the others selected
        scene.onActivity { e.select(Sel.OfCaption("c")); e.splitCaption(1); e.delete() }; assertEquals(Sel.Captions, e.sel)
    }

    @Test fun rowsInFrontOfTheCaptionsAreAboveThem() {
        scene.onActivity { e.edit { it.copy(texts = listOf(layer("t", 0, 2 * S))) } }; idle()
        tap(x(S), 73 * d); assertEquals(Sel.OfText("t"), e.sel)
        scene.onActivity { e.reorder(1); e.select(Sel.None) }; idle()
        assertTrue(e.project.texts[0].above)
        tap(x(S), captionY); assertEquals(Sel.OfText("t"), e.sel)
        tap(x(S), 73 * d); assertEquals("c", e.caption?.id)
        tap(x(S), 106 * d); assertTrue(e.sel is Sel.OfWords && e.words.size == 1)
        tap(x(S), 154 * d); assertEquals(Sel.OfClip("a"), e.sel)
    }

    /** One second of the same footage from 1.5 s on, over the main video at 1 s. Its row is where the main one was. */
    private fun overlay(f: (Clip) -> Clip = { it }) {
        scene.onActivity { e.edit { it.copy(overlays = listOf(VideoTrack("v", listOf(f(Clip("o", "test-sync", 3 * S / 2, 5 * S / 2, startUs = S)))))) }; e.select(Sel.None) }
        idle(); SystemClock.sleep(200)
    }
    private val overY get() = if (e.caption == null) 88 * d else 121 * d

    @Test fun videoTracksAreSelectedBesideTheirClips() {
        overlay()
        // Behind the button that adds a video
        val free = x(13 * S / 4)
        tap(free, overY); assertEquals(Sel.OfTrack("v"), e.sel); tap(free, overY); assertEquals(Sel.None, e.sel)
        tap(x(3 * S / 2), overY); assertEquals(Sel.OfClip("o"), e.sel); tap(x(3 * S / 2), overY); assertEquals(Sel.OfTrack("v"), e.sel)
        tap(x(S), overY + 63 * d); assertEquals(Sel.OfClip("a"), e.sel); assertEquals(MAIN, e.track)
        // Eye and speaker of each row
        tap(30 * d, overY - 15 * d); assertTrue(e.project.overlays[0].hidden); tap(30 * d, overY + 15 * d); assertTrue(e.project.overlays[0].muted)
        tap(30 * d, overY + 48 * d); assertTrue(e.project.videoHidden); assertFalse(e.project.videoMuted)
        scene.onActivity { repeat(3) { e.undo() }; e.select(Sel.OfTrack("v")); e.delete() }
        assertTrue(e.project.overlays.isEmpty()); assertEquals(Sel.None, e.sel)
    }

    @Test fun overlayClipsMoveAndSnapToOtherTracks() {
        overlay()
        tap(x(3 * S / 2), overY)
        // 4 dp short of the cut in the main footage at 2 s
        drag(x(3 * S / 2), overY, x(3 * S / 2) + 56 * d)
        val c = e.clip!!; assertEquals(2 * S, c.startUs); assertEquals(3 * S / 2, c.inUs)
        // The end stops at the join of the main clips; its own footage stays
        scene.onActivity { e.undo(); e.player.seek(3 * S / 2) }; idle(); SystemClock.sleep(200)
        drag(x(2 * S) + 6 * d, overY, x(3 * S) + 2 * d)
        assertEquals(3 * S, e.clip!!.endUs); assertEquals(S, e.clip!!.startUs); assertEquals(7 * S / 2, e.clip!!.outUs)
        // The start cannot go back further than its file or the start of the timeline
        drag(x(S) - 6 * d, overY, x(0) - 40 * d)
        assertEquals(0L, e.clip!!.startUs); assertEquals(S / 2, e.clip!!.inUs)
        assertEquals(2, e.project.clips.size); assertEquals(6 * S, e.project.durationUs)
    }

    @Test fun clipsAndTracksMoveUpAndDown() {
        overlay()
        scene.onActivity { e.zoom = 30f }; idle()
        val main = overY + 63 * d
        fun ids() = e.project.tracks.map { t -> t.clips.map { it.id } }
        // Held and pulled up into the row above, behind what is there
        drag(x(5 * S), main, x(5 * S), hold = 600, y1 = overY)
        assertEquals(listOf(listOf("a"), listOf("o", "b")), ids()); assertEquals(3 * S, e.clip!!.startUs)
        // Over all rows it gets one of its own, and a gap in the main video is fine
        scene.onActivity { e.undo() }; idle(); assertEquals(listOf(listOf("a", "b"), listOf("o")), ids())
        drag(x(S / 2), main, x(S / 2), hold = 600, y1 = -30 * d)
        assertEquals(listOf(listOf("b"), listOf("o"), listOf("a")), ids()); assertEquals(3 * S, e.project.clips[0].startUs)
        // The caption stays with its clip
        assertEquals(S / 2, e.project.captions.items[0].startUs)
        scene.onActivity { e.undo(); e.select(Sel.None) }; idle()
        // The row of the overlay, held beside its clip, goes behind the main video
        drag(x(5 * S), overY, x(5 * S), hold = 600, y1 = main + 5 * d)
        assertEquals(listOf(listOf("o"), listOf("a", "b")), ids()); assertEquals(Sel.OfTrack(MAIN), e.sel)
        scene.onActivity { e.undo() }; assertEquals(listOf(listOf("a", "b"), listOf("o")), ids())
    }

    @Test fun cutsBetweenClipsTakeTransitions() {
        tap(x(3 * S), clipY)
        assertEquals(Sel.OfJoin("b"), e.sel); assertEquals(Panel.TRANSITION, e.panel)
        scene.onActivity { e.updateOnly("b") { it.copy(join = Transition(Cut.CROSSFADE)) }; e.end() }
        // With a clip selected its handle is there, and a tap on that does the same
        tap(x(2 * S), clipY); assertEquals(Sel.OfClip("a"), e.sel); tap(x(3 * S) + 4 * d, clipY); assertEquals(Sel.OfJoin("b"), e.sel)
        assertEquals(6 * S, e.project.durationUs)
        // Pulled apart there is no cut any more
        tap(x(2 * S), clipY); drag(x(3 * S) + 6 * d, clipY, x(3 * S) - 40 * d); assertNull(e.project.clips[1].join)
    }

    @Test fun keyframesUnfoldAndSnap() {
        scene.onActivity { e.select(Sel.OfClip("a")); e.toggleKey(OPACITY); e.player.seek(S); e.updateClip { it.copy(opacity = .2f) }; e.end(); e.player.seek(0) }
        idle(); SystemClock.sleep(200)
        fun keys() = e.project.clips[0].keys.getValue(OPACITY).map { it.us }
        assertEquals(listOf(0L, S), keys())
        // Below the clip, whose lower end is at 117 dp
        val y = 132 * d
        tap(x(S), y); assertEquals(OPACITY to S, e.key); assertEquals(S, e.player.position.value); assertEquals(Panel.ANIMATE, e.panel); assertEquals(.2f, e.clipNow!!.opacity)
        // 3 dp short of the cut in the footage at 2 s
        drag(x(S), y, x(2 * S) - 3 * d); assertEquals(listOf(0L, 2 * S), keys()); assertEquals(OPACITY to 2 * S, e.key)
        scene.onActivity { e.skipKey(-1) }; assertEquals(0L, e.player.position.value); scene.onActivity { e.skipKey(1) }; assertEquals(2 * S, e.player.position.value)
        scene.onActivity { e.key = OPACITY to 2 * S; e.easeKey(Ease.BOTH) }; assertEquals(Ease.BOTH, e.keyNow!!.ease)
        scene.onActivity { e.deleteKey() }; assertEquals(listOf(0L), keys())
        scene.onActivity { repeat(3) { e.undo() } }; assertEquals(listOf(0L, S), keys())
    }

    @Test fun slidingAVideoTakesItsCaptionsAlong() {
        tap(x(2 * S + S / 4), clipY); assertEquals(Sel.OfClip("a"), e.sel)
        scene.onActivity { e.changeClip("a") { it.copy(outUs = 5 * S / 2) }; e.end(); e.open(Panel.SLIDE) }; idle()
        drag(x(S), clipY, x(S) - 30 * d)
        val c = e.project.clips[0]; val by = c.inUs
        assertEquals(.5, by / 1e6, .1); assertEquals(5 * S / 2 + by, c.outUs)
        assertEquals(listOf(S / 2 - by, 5 * S / 2 - by), e.project.captions.items[0].let { listOf(maxOf(0, it.startUs), it.endUs) })
        assertEquals(Panel.SLIDE, e.panel)
    }

    /** The whole screen, because its tools slide away after what they were for is gone. */
    @Test fun everythingCanBeSelectedAndDeselected() {
        song(0, 3 * S)
        overlay()
        scene.onActivity { a -> e.edit { it.copy(texts = listOf(layer("t", 0, S), layer("u", S / 2, 2 * S))).onTrack(MAIN) { l -> l.map { c -> if (c.id == "b") c.copy(join = Transition(Cut.BLACK)) else c } } }; a.setContent { REditsTheme { EditorScreen(e.project, e) {} } } }
        idle(); SystemClock.sleep(400)
        val all = listOf(Sel.OfText("t"), Sel.Captions, Sel.OfCaption("c"), Sel.OfClip("a"), Sel.OfJoin("b"), Sel.OfClip("o"), Sel.OfTrack("v"), Sel.OfTrack(MAIN), Sel.OfAudio("m"))
        for (s in all + all.reversed()) {
            for (next in listOf(Sel.None, s)) { scene.onActivity { e.select(next) }; SystemClock.sleep(120) }
            // With a panel open, and then without the thing it was for
            scene.onActivity { e.open(if (s is Sel.OfWords || s == Sel.Captions) Panel.STYLE else Panel.VOLUME) }; SystemClock.sleep(120)
            scene.onActivity { e.select(Sel.None) }; SystemClock.sleep(400)
            scene.onActivity { e.select(s); e.open(Panel.SNAP) }; SystemClock.sleep(200)
            scene.onActivity { e.delete() }; SystemClock.sleep(400)
            scene.onActivity { e.undo() }; SystemClock.sleep(120)
        }
        assertEquals(2, e.project.texts.size)
    }

    @Test fun stylePagesKeepTheirPlaceOnScreen() {
        val set = Store.settings.value
        try {
            Store.setSettings { it.copy(styleHeight = 0f) }
            scene.onActivity { a -> a.setContent { REditsTheme { EditorScreen(e.project, e) {} } }; e.select(Sel.OfCaption("c")) }
            idle(); SystemClock.sleep(700)
            fun top() = find("Resize panel")!!.top
            assertNotNull(find("Timeline"))
            scene.onActivity { e.open(Panel.STYLE) }; idle(); SystemClock.sleep(700)
            // It lies over the timeline
            assertNull(find("Timeline"))
            val start = top()
            for (page in listOf("Templates", "Look", "Animate", "Text")) { press(page); assertEquals(page, start, top()) }
            // Pulled up it takes room from the player, as far as that keeps enough, and stays so
            fun pull(by: Float) { val r = find("Resize panel")!!; drag(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), y1 = r.exactCenterY() + by * d) }
            pull(-150f); val high = top(); assertEquals(150f, (start - high) / d, 14f)
            press("Look"); press("Outline"); assertTrue(e.project.captions.style.outline.on); assertEquals(high, top())
            press("Animate"); press("One word"); assertEquals(Reveal.WORD, e.project.captions.style.reveal)
            scene.onActivity { e.open(null) }; idle(); SystemClock.sleep(500); assertNotNull(find("Timeline"))
            scene.onActivity { e.open(Panel.STYLE) }; idle(); SystemClock.sleep(700); assertEquals(high.toFloat(), top().toFloat(), 2f)
            pull(-250f); assertEquals("room of the player", 120f, find("Preview")!!.height() / d, 3f)
            pull(420f); assertTrue("${top()} $start", top() > start); press("Animate"); assertNotNull(find("Reveal"))
            // Animations are for a text as a whole, so chosen words get another page instead
            scene.onActivity { e.choose("w2") }; idle(); SystemClock.sleep(300)
            assertNull(find("Animate")); assertNotNull(find("Color"))
        } finally { Store.setSettings { set } }
    }

    @Test fun wordsAreHighlightedInTheListAndStyled() {
        scene.onActivity { a -> a.setContent { REditsTheme { EditorScreen(e.project, e) {} } }; e.select(Sel.Captions); e.open(Panel.LINES) }
        idle(); SystemClock.sleep(900)
        fun marked() = e.project.captions.items.flatMap { it.words }.filter { it.marked }.map { it.text }
        fun look(i: Int) = e.project.captions.let { t -> t.styleOf(t.items[0], t.items[0].words[i]) }
        press("Highlight"); press("w2"); press("w3"); assertEquals(listOf("w2", "w3"), marked())
        press("w3"); assertEquals(listOf("w2"), marked()); assertNotEquals(look(0), look(1)); assertEquals(look(0), look(2))
        press("More"); press("Highlight style"); SystemClock.sleep(700)
        assertEquals(Panel.STYLE to Page.HIGHLIGHT, e.panel to e.page); assertNotNull(find("1 highlighted"))
        // At a moment that shows the word
        assertEquals(e.project.toFrame(e.caption!!.wordStart(1)), e.player.position.value)
        press("Color FF4646"); assertEquals(0xFFFF4646.toInt(), look(1).color); assertNotEquals(look(1).color, look(0).color)
        press("Choose words"); SystemClock.sleep(700); press("More"); press("Remove all"); assertTrue(marked().isEmpty()); assertEquals(look(0), look(1))
        // Not a word is lost by masking, and replacing keeps the times
        press("Edit"); press("More"); press("Censor profanity"); assertTrue(e.project.captions.censor)
        assertEquals("w1 w2 w3", e.project.captions.items[0].text)
        // The dialog stays when the keyboard comes
        press("More"); press("Find and replace"); press("Find"); SystemClock.sleep(900); inst.sendStringSync("W2"); SystemClock.sleep(300)
        assertNotNull(find("1 found")); press("Replace with"); inst.sendStringSync("two"); SystemClock.sleep(300); press("Replace all")
        assertEquals("w1 two w3", e.project.captions.items[0].text)
        SystemClock.sleep(500); press("Done"); SystemClock.sleep(700); assertNull(e.panel)
    }

    @Test fun imagesArePulledAsLongAsWanted() {
        val f = Store.mediaFile("test-image", "image.png")
        f.outputStream().use { android.graphics.Bitmap.createBitmap(300, 400, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val set = Store.settings.value
        try {
            // Shorter than the free room, so it comes in whole
            Store.setSettings { it.copy(imageMs = 1500) }
            scene.onActivity { e.addMedia(listOf(Uri.fromFile(f)), null); e.addMedia(listOf(Uri.fromFile(f)), MAIN) }
            SystemClock.sleep(1500); idle()
            assertEquals(listOf(3 * S, 3 * S, 3 * S / 2), e.project.clips.map { it.durationUs })
            val id = e.project.overlays.single().clips.single().id
            scene.onActivity { e.player.seek(2 * S); e.changeClip(id) { it.copy(startUs = S) }; e.end(); e.select(Sel.OfClip(id)) }; idle(); SystemClock.sleep(200)
            assertEquals(S to 5 * S / 2, e.clip!!.let { it.startUs to it.endUs })
            // Both ends, although nothing of the file would be left at either
            drag(x(S) - 6 * d, overY, x(S) - 36 * d); assertEquals(.5, e.clip!!.startUs / 1e6, .1); assertEquals(5 * S / 2, e.clip!!.endUs)
            drag(x(5 * S / 2) + 6 * d, overY, x(5 * S / 2) + 66 * d); assertEquals(3.5, e.clip!!.endUs / 1e6, .2)
        } finally { Store.setSettings { set } }
    }

    @Test fun projectsGoIntoTheArchiveAndBack() {
        // The newest one is the first in the list
        Store.save(Project(id = "test-ui", name = "to archive", modifiedAt = Long.MAX_VALUE))
        scene.onActivity { a -> a.setContent { REditsTheme { HomeScreen(Modifier) {} } } }; idle(); SystemClock.sleep(500)
        press("More"); press("Archive"); sees("Archived"); assertTrue(Store.project("test-ui")!!.archived); sees("to archive", false)
        press("Archived"); sees("New project", false); sees("to archive")
        press("More"); press("Unarchive"); SystemClock.sleep(500)
        // With others in there it stays open
        if (find("Back") != null) press("Back")
        sees("New project"); sees("to archive"); assertFalse(Store.project("test-ui")!!.archived)
        // It does not open by itself with the next one
        press("More"); press("Archive"); sees("Archived"); sees("New project")
    }

    @Test fun severalProjectsAreChosenAndChangedTogether() {
        val ids = listOf("test-ui", "test-ui-2")
        ids.forEachIndexed { i, id -> Store.save(Project(id = id, name = "many $i", modifiedAt = Long.MAX_VALUE - i)) }
        try {
            scene.onActivity { a -> a.setContent { REditsTheme { HomeScreen(Modifier) { error("opened") } } } }; idle(); SystemClock.sleep(500)
            val r = find("many 0")!!; hold(r)
            sees("Cancel selection"); press("many 1"); sees("2")
            // The circle takes all and none
            press("Select all"); sees("Deselect all"); press("Deselect all"); sees("Cancel selection", false)
            hold(r); press("many 1"); sees("2")
            press("Archive"); sees("Cancel selection", false); assertTrue(ids.all { Store.project(it)!!.archived })
        } finally { Store.deleteProject("test-ui-2") }
    }

    private fun hold(r: android.graphics.Rect) {
        val t = SystemClock.uptimeMillis(); val at = r.exactCenterX() to r.exactCenterY()
        send(t, MotionEvent.ACTION_DOWN, at); SystemClock.sleep(800); send(t, MotionEvent.ACTION_UP, at); SystemClock.sleep(400)
    }

    @Test fun missingMediaIsAnnouncedAndUndoSaysWhatItDid() {
        val m = Store.media.value.getValue("test-sync")
        try {
            scene.onActivity { a -> a.setContent { REditsTheme { EditorScreen(e.project, e) {} } } }; idle()
            Store.setLost(m.id, m.uri, true)
            sees("Missing media"); press("Not now"); sees("Missing media", false)
            scene.onActivity { e.select(Sel.OfClip("a")) }; sees("Replace"); sees("Search")
            // Back again, and nothing is left of it
            Store.setLost(m.id, m.uri, false); sees("Replace", false); assertEquals(2, e.project.clips.size)
            scene.onActivity { e.updateClip { it.copy(opacity = .5f) }; e.end() }; idle()
            press("Undo"); sees("Undo: Clip opacity"); assertEquals(1f, e.clip!!.opacity); sees("Undo: Clip opacity", false)
            press("Redo"); sees("Redo: Clip opacity"); assertEquals(.5f, e.clip!!.opacity)
        } finally { Store.setLost(m.id, m.uri, false) }
    }

    @Test fun aReplacedFileShowsItsOwnPictures() {
        fun image(name: String, color: Int) = java.io.File(inst.targetContext.cacheDir, name).also { f -> android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.let { b -> f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } }
        val red = image("image.png", 0xFFFF0000.toInt()); val blue = image("other.png", 0xFF0000FF.toInt())
        fun shows(color: Int) { val end = SystemClock.uptimeMillis() + 8_000; while (e.strips["test-image"]?.picture(0)?.getPixel(5, 5) != color) { assertTrue("%x".format(color), SystemClock.uptimeMillis() < end); SystemClock.sleep(50) } }
        val m = probe(inst.targetContext, "test-image", Uri.fromFile(red), "image").also(Store::save)
        scene.onActivity { e.edit { it.copy(clips = listOf(Clip("i", m.id, IMAGE_US / 2, IMAGE_US / 2 + S))) }; e.select(Sel.OfClip("i")) }
        com.redits.data.Importer.analyse(inst.targetContext, m); shows(0xFFFF0000.toInt())
        // As long and as large as the one that is gone, but another picture
        red.delete(); Store.setLost(m.id, m.uri, true)
        scene.onActivity { e.replace(Uri.fromFile(blue)) }; shows(0xFF0000FF.toInt())
        assertEquals("test-image", e.project.clips.single().mediaId); blue.delete()
    }

    @Test fun deletedSongsOfferTheWayBack() {
        fun song(track: String) = Media("test-song", "", "s", false, 5 * S, hasAudio = false, song = Song(track, "s", ""))
        Store.save(song("1"))
        scene.onActivity { a ->
            e.edit { it.copy(audio = listOf(AudioClip("x", "test-song", 0, 0, 3 * S))) }
            a.setContent { REditsTheme { EditorScreen(e.project, e) {} } }; e.select(Sel.OfAudio("x"))
        }
        sees("Download")
        // From the phone, so there is nothing to download
        Store.save(song("song-1")); sees("Find file"); sees("Download", false)
        Store.save(song("1").copy(hasAudio = true)); sees("Find file", false); sees("Download", false)
    }

    /** Heights of the player, frame by frame, while [act] changes what is below it. */
    private fun heights(act: () -> Unit): List<Int> {
        val out = mutableListOf<Int>()
        fun surface(v: View): View? = if (v is SurfaceView || v is TextureView) v else (v as? ViewGroup)?.children?.firstNotNullOfOrNull(::surface)
        lateinit var root: View; val note = ViewTreeObserver.OnPreDrawListener { surface(root)?.let { out += it.height }; true }
        scene.onActivity { root = it.window.decorView; out += surface(root)!!.height; root.viewTreeObserver.addOnPreDrawListener(note) }
        act(); SystemClock.sleep(4500)
        scene.onActivity { root.viewTreeObserver.removeOnPreDrawListener(note) }
        return out
    }

    @Test fun panelsChangeTheirSizeSmoothly() {
        // Slowed down, or a slow device shows too few frames of it to tell. The setting of the system does not always reach a second activity
        val slow = object : MotionDurationScale { override val scaleFactor = 12f }
        scene.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setParentCompositionContext(a.window.decorView.createLifecycleAwareWindowRecomposer(slow, a.lifecycle))
                setContent { REditsTheme { EditorScreen(e.project, e) {} } }
            })
            e.select(Sel.OfClip("a")); e.open(Panel.TRANSITION)
        }
        SystemClock.sleep(4500)
        fun smooth(label: String) = heights { press(label) }.let { l ->
            val way = abs(l.last() - l.first()); val step = l.zipWithNext { a, b -> abs(a - b) }.max()
            assertTrue("$label ${l.distinct()}", way > 20 * d && l.distinct().size > 5 && step < way * .6f)
        }
        smooth("Crossfade"); smooth("None")
        scene.onActivity { e.open(Panel.ANIMATE) }; SystemClock.sleep(4500)
        smooth("Zoom in"); smooth("Keyframes")
    }

    @Test fun masksAreMadeInThePanelAndPulledInThePicture() {
        scene.onActivity { a -> a.setContent { REditsTheme { EditorScreen(e.project, e) {} } }; e.player.seek(4 * S); e.select(Sel.OfClip("a")) }
        idle(); SystemClock.sleep(700)
        scene.onActivity { e.open(Panel.MASK) }; idle(); SystemClock.sleep(700)
        // Goes to where the clip can be seen
        assertEquals(0L, e.player.position.value)
        press("Circle"); val a = e.mask!!; assertEquals(MaskShape.ELLIPSE, a.shape)
        val media = Store.media.value.getValue("test-sync")
        fun box() = find("Masks")!!
        fun at(m: Mask, x: Float, y: Float) = box().let { r -> com.redits.engine.MaskSpace(e.clip!!, media, r.width().toFloat(), r.height().toFloat()).at(m, x * m.width, y * m.height).let { (px, py) -> r.left + px to r.top + py } }
        // The right side alone makes it wider, and the left one stays
        val left = at(a, -.5f, 0f); at(a, .5f, 0f).let { (px, py) -> drag(px, py, px + 30 * d) }
        assertTrue(e.mask!!.width > a.width); assertEquals(a.height, e.mask!!.height, 1e-4f); assertEquals(left.first, at(e.mask!!, -.5f, 0f).first, 2f)
        // From the middle it moves
        val b = e.mask!!; at(b, 0f, 0f).let { (px, py) -> drag(px, py, px - 25 * d) }
        assertTrue(e.mask!!.x < b.x); assertEquals(b.width, e.mask!!.width, 1e-4f); assertEquals(b.y, e.mask!!.y, .02f)
        press("Star"); assertEquals(MaskShape.STAR, e.mask!!.shape); assertEquals(1, e.clip!!.masks.size)
        // The second one is chosen until the first is picked again
        press("Add mask"); assertEquals(2, e.clip!!.masks.size); assertEquals(e.clip!!.masks[1].id, e.mask!!.id)
        press("Subtract"); assertEquals(MaskMode.SUBTRACT, e.mask!!.mode); press("Invert"); assertTrue(e.mask!!.invert)
        val second = e.mask!!.id; press("Order"); press("Move earlier"); assertEquals(second, e.clip!!.masks[0].id); assertEquals(second, e.mask!!.id)
        press("Mask 2"); assertEquals(a.id, e.mask!!.id); press("Delete mask"); assertEquals(second, e.clip!!.masks.single().id)
        scene.onActivity { e.undo() }; assertEquals(2, e.clip!!.masks.size)
    }

    @Test fun voiceAndMusicHaveFaders() {
        val id = "test-song"; Store.save(Media(id, "", "s", false, 6 * S, song = Song("s", "s", "")))
        scene.onActivity { a -> a.setContent { REditsTheme { EditorScreen(e.project, e) {} } }; e.edit { it.copy(audio = listOf(AudioClip("m", id, 0, 0, 3 * S))) }; e.select(Sel.OfAudio("m")); e.open(Panel.VOLUME) }
        fun heard() = e.project.audio[0].let { listOf(it.part, it.voiceDb, it.restDb) }
        fun on(f: () -> Unit) { scene.onActivity { f(); e.end() }; idle() }
        run {
            sees("Fade in"); sees("Music", false)
            Store.updateMedia(id) { it.copy(voiced = listOf(Span(0, it.durationUs))) }
            sees("Music"); sees("Voice")
            on { e.play(Part.VOICE) }; sees("Off"); on { e.setLevel(e.sound!!, false, OFF_DB) }; assertEquals(Part.VOICE, e.sound!!.part)
            on { e.setLevel(e.sound!!, true, 3f) }; assertEquals(listOf(Part.VOICE, 3f, 0f), heard())
            // The music comes back at the level its fader was pulled to
            on { e.setLevel(e.sound!!, false, -12f) }; assertEquals(listOf(Part.ALL, 3f, -12f), heard()); sees("-12.0 dB")
            on { e.undo() }; assertEquals(listOf(Part.VOICE, 3f, 0f), heard())
            on { e.setLevel(e.sound!!, true, OFF_DB); e.play(Part.REST) }; on { e.play(Part.VOICE) }; assertEquals("It is not silent", listOf(Part.VOICE, 0f, 0f), heard())
            on { e.setLevel(e.sound!!, false, -12f); e.open(Panel.VOICE) }; sees("Run again"); sees("-12.0 dB")
            press("Original"); assertEquals(listOf(Part.ALL, 0f, 0f), heard())
            // Keyframes: the fader works at the playhead, in the levels it moves all of them
            on { e.player.seek(S); e.toggleKey(VOICE); e.player.seek(2 * S); e.setLevel(e.sound!!, true, -10f) }
            fun keys() = e.project.audio[0].keys[VOICE]?.map { it.us to it.at[0] }
            assertEquals(listOf(S to 0f, 2 * S to -10f), keys()); assertEquals(-10f, e.soundNow!!.voiceDb)
            on { e.setLevel(e.project.audio[0], true, e.project.audio[0].voiceDb - 5f, whole = true) }; assertEquals(listOf(S to -5f, 2 * S to -15f), keys())
            press("Original"); assertNull(keys())
        }
    }

    @Test fun patternsAndPicturesAreMasksToo() {
        scene.onActivity { a -> a.setContent { REditsTheme { EditorScreen(e.project, e) {} } }; e.edit { it.copy(overlays = listOf(VideoTrack("o", listOf(Clip("x", "test-sync", 0, 2 * S))))) }; e.select(Sel.OfClip("a")); e.open(Panel.MASK) }
        idle(); SystemClock.sleep(700)
        press("Patterns"); assertTrue("Looking changes nothing", e.clip!!.masks.isEmpty())
        press("Spiral"); val id = e.mask!!.id; assertEquals(PatternKind.SPIRAL, e.mask!!.pattern!!.kind); sees("Arms")
        press("Animation"); press("Rotate"); press("Grow"); assertEquals(setOf(PatternMove.ROTATE, PatternMove.GROW), e.mask!!.pattern!!.moves.keys)
        press("Rings"); assertEquals("It cannot rotate", setOf(PatternMove.GROW), e.mask!!.pattern!!.moves.keys); press("Pulse"); assertEquals(2, e.mask!!.pattern!!.moves.size); scene.onActivity { e.undo() }; assertEquals(1, e.mask!!.pattern!!.moves.size)
        // It is pulled anywhere in the picture
        val r = find("Masks")!!; val x = e.mask!!.x; drag(r.exactCenterX() + 30 * d, r.exactCenterY() + 20 * d, r.exactCenterX() + 60 * d); assertTrue(e.mask!!.x > x)
        // Every section adds a mask of its own, and shapes lie on top
        press("Media"); press("This clip"); assertEquals(2, e.clip!!.masks.size); assertEquals(Channel.LUMA, e.mask!!.matte!!.channel)
        press("Overlay 1"); assertEquals("o", e.mask!!.matte!!.track)
        press("Green"); assertEquals(Channel.GREEN, e.mask!!.matte!!.channel)
        scene.onActivity { e.updateMask { it.through(Channel.COLOR) }; e.end() }; sees("Pick a color")
        press("Shapes"); press("Star"); assertEquals(listOf(MaskKind.PATTERN, MaskKind.MEDIA, MaskKind.SHAPE), e.clip!!.masks.map { it.kind })
        press("Patterns"); assertEquals("The one that is there is chosen", id, e.mask!!.id); press("Delete mask"); press("Patterns"); press("Rings")
        assertEquals(listOf(MaskKind.MEDIA, MaskKind.PATTERN, MaskKind.SHAPE), e.clip!!.masks.map { it.kind })
    }

    @Test fun repeatedSplitsStayUsable() {
        scene.onActivity { e.select(Sel.OfCaption("c")); repeat(6) { _ -> e.project.captions.items.forEach { e.select(Sel.OfCaption(it.id)); e.splitCaption() } } }
        val l = e.project.captions.items
        assertEquals(listOf("w1", "w2", "w3"), l.map { it.text })
        assertTrue("$l", l.all { it.endUs - it.startUs >= MIN_CAPTION_US })
    }
}

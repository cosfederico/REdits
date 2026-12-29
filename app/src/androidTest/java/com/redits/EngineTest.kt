package com.redits

import android.net.Uri
import android.opengl.GLES30
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.data.*
import com.redits.engine.*
import com.redits.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import kotlin.math.abs

/** sync.mp4: 6 s at 30 fps, cuts at 2 s and 4 s, a white frame and a click together at 1 s and 5 s. */
@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private lateinit var media: Media

    @Before fun load() = runBlocking {
        val f = Store.mediaFile("test-sync", "sync.mp4")
        inst.context.assets.open("sync.mp4").use { i -> f.outputStream().use(i::copyTo) }
        media = probe(app, "test-sync", Uri.fromFile(f), "sync")
        Store.save(media)
        decodeAudio(app, media) {}
    }

    private fun clicks(id: String): List<Double> {
        val p = Store.pcm(id, false)!!
        val out = mutableListOf<Double>()
        var i = 0L
        while (i < p.frames) {
            if (abs(p.data[(i * 2).toInt()].toInt()) > 4000) { out += i / 48000.0; i += 24_000 } else i++
        }
        return out
    }

    /** Average RGB of every frame. */
    private fun frames(uri: Uri): List<Pair<Long, IntArray>> {
        val egl = Egl(); val s = egl.offscreen(8, 8); egl.use(s)
        val v = VideoSource(app, uri); val prog = Program(FrameRenderer.PICTURE)
        val quad = floats(16).apply { put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)) }
        val px = ByteBuffer.allocateDirect(256)
        val out = mutableListOf<Pair<Long, IntArray>>()
        while (true) {
            val us = v.advance() ?: break
            prog.use(); GLES30.glViewport(0, 0, 8, 8)
            prog.texture("tex", 0, v.textureId, OES)
            GLES30.glUniformMatrix4fv(prog.at("m"), 1, false, v.matrix, 0)
            prog.set("adjust", 0f, 0f, 0f, 0f); prog.quad(quad)
            px.clear(); GLES30.glReadPixels(0, 0, 8, 8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
            out += us to IntArray(3) { c -> (0 until 64).sumOf { px.get(it * 4 + c).toInt() and 255 } / 64 }
        }
        v.release(); egl.release()
        return out
    }

    private fun flashes(f: List<Pair<Long, IntArray>>) = f.withIndex().filter { (_, v) -> v.second.all { it > 235 } }.map { it.index }

    private fun export(p: Project, format: VideoFormat = VideoFormat.H264, w: Int = p.width, h: Int = p.height): Media = runBlocking {
        val uri = Exporter.run(app, p, ExportSpec(format, w, h, 3f, 192)) {}
        // Copied next to other media so that the test can delete the gallery entry
        val f = Store.mediaFile("test-out", "out")
        app.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use(i::copyTo) }
        app.contentResolver.delete(uri, null, null)
        probe(app, "test-out", Uri.fromFile(f), "out").also { decodeAudio(app, it) {} }
    }

    @Test fun importKeepsSoundInPlace() {
        assertEquals(320, media.width); assertEquals(6.0, media.durationUs / 1e6, .05)
        val c = clicks(media.id)
        Log.i("EngineTest", "import clicks $c")
        assertEquals(2, c.size); assertEquals(1.0, c[0], .002); assertEquals(5.0, c[1], .002)
    }

    @Test fun scanFindsCuts() = runBlocking {
        scanVideo(app, media) {}
        val cuts = Store.media.value.getValue(media.id).scenes!!
        Log.i("EngineTest", "cuts $cuts")
        assertTrue(cuts.any { abs(it - 2_000_000) < 1000 }); assertTrue(cuts.any { abs(it - 4_000_000) < 1000 })
        assertNotNull(Strip.open(media.id))
    }

    @Test fun exportIsFrameExact() {
        val p = Project(name = "t", width = 320, height = 240, clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 6_000_000)))
        val out = export(p)
        val f = frames(Uri.parse(out.uri))
        val c = clicks(out.id)
        Log.i("EngineTest", "frames ${f.size} flashes ${flashes(f)} clicks $c")
        assertEquals(180, f.size)
        assertEquals(listOf(30, 150), flashes(f))
        assertEquals(1.0, c[0], .005); assertEquals(5.0, c[1], .005)
    }

    @Test fun hiddenVideoIsBlackButHeard() {
        val out = export(Project(name = "t", width = 320, height = 240, clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 6_000_000)), videoHidden = true))
        val f = frames(Uri.parse(out.uri)); val c = clicks(out.id)
        assertEquals(180, f.size); assertTrue(f.all { (_, v) -> v.all { it < 10 } })
        assertEquals(2, c.size); assertEquals(1.0, c[0], .005); assertEquals(5.0, c[1], .005)
    }

    /** Two decoders on the same file: second 1 of the main video, and second 5 in a clip over it that starts at 2 s. */
    @Test fun overlayStaysInSync() {
        val over = Clip(mediaId = media.id, inUs = 4_500_000, outUs = 5_500_000, startUs = 2_000_000, fill = true)
        val out = export(Project(name = "t", width = 320, height = 240, clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 4_000_000)), overlays = listOf(VideoTrack(clips = listOf(over)))))
        val f = frames(Uri.parse(out.uri)); val c = clicks(out.id)
        Log.i("EngineTest", "overlay frames ${f.size} flashes ${flashes(f)} clicks $c")
        assertEquals(120, f.size); assertEquals(listOf(30, 75), flashes(f))
        assertEquals(2, c.size); assertEquals(1.0, c[0], .005); assertEquals(2.5, c[1], .005)
    }

    @Test fun reorderedClipsStayInSyncAtOtherRates() {
        val clips = listOf(Clip(mediaId = media.id, inUs = 4_000_000, outUs = 6_000_000, fill = true), Clip(mediaId = media.id, inUs = 500_000, outUs = 2_000_000, fill = true))
        for (fps in listOf(24.0, 60.0, 30000 / 1001.0)) {
            val out = export(Project(name = "t", width = 240, height = 320, fps = fps, clips = clips).upgraded())
            val f = frames(Uri.parse(out.uri)); val c = clicks(out.id)
            val white = flashes(f)
            Log.i("EngineTest", "fps $fps frames ${f.size} flashes $white clicks $c")
            assertEquals(3.5 * fps, f.size.toDouble(), 1.0)
            for (at in listOf(1.0, 2.5)) assertTrue(white.any { abs(it / fps - at) <= 1 / fps })
            assertEquals(1.0, c[0], .005); assertEquals(2.5, c[1], .005)
        }
    }

    /** Half a second of video, then music until 3 s, then only a caption until 4 s. */
    private fun outlasting(): Project {
        val cap = Caption(startUs = 3_500_000, endUs = 4_000_000, words = listOf(Word(text = "MMM", startUs = 3_500_000, endUs = 4_000_000)))
        return Project(name = "t", width = 320, height = 240, clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 500_000)),
            audio = listOf(AudioClip(mediaId = media.id, startUs = 1_000_000, inUs = 0, outUs = 2_000_000)),
            captions = CaptionTrack(CaptionStyle(size = 700f, y = .5f, maxLines = 1, color = 0xFFFFFFFF.toInt()), items = listOf(cap)))
    }

    @Test fun exportGoesOnAfterTheVideo() {
        val out = export(outlasting())
        val f = frames(Uri.parse(out.uri)).map { it.second.average() }
        val c = clicks(out.id)
        Log.i("EngineTest", "outlasting ${f.size} $c $f")
        assertEquals(120, f.size)
        assertEquals((105..119).toList(), (15..119).filter { f[it] > 10 })
        assertEquals(1, c.size); assertEquals(2.0, c[0], .005)
    }

    /** The click at second 1 of the file is heard at second 2, and second 5 is past the end of the item. */
    @Test fun slowedSongKeepsItsPlaceInTheExport() {
        val song = AudioClip(mediaId = media.id, startUs = 500_000, inUs = 0, outUs = 3_000_000).at(.5f, media.durationUs, true)
        val out = export(Project(name = "t", width = 320, height = 240, clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 4_000_000, muted = true)), audio = listOf(song)))
        val c = clicks(out.id)
        Log.i("EngineTest", "slowed clicks $c")
        assertEquals(1, c.size); assertEquals(2.5, c[0], .005); assertEquals(120, frames(Uri.parse(out.uri)).size)
    }

    @Test fun playbackGoesOnAfterTheVideo() {
        val p = outlasting()
        val player = Player(app, p)
        try {
            player.play()
            val seen = mutableSetOf<Long>()
            val end = android.os.SystemClock.uptimeMillis() + 10_000
            while (player.playing.value && android.os.SystemClock.uptimeMillis() < end) { seen += player.position.value; Thread.sleep(5) }
            Log.i("EngineTest", "played ${seen.size} positions to ${player.position.value}")
            assertTrue(seen.any { it in 1_000_000L..2_000_000L }); assertTrue(seen.any { it > 3_600_000L })
            assertTrue(seen.all { p.toFrame(it) == it })
            assertEquals(4_000_000L, player.position.value)
        } finally { player.close() }
    }

    @Test fun otherFormats() {
        val p = Project(name = "t", width = 320, height = 240, clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 2_000_000)))
        for (f in VideoFormat.entries) {
            val ok = Exporter.encoder(ExportSpec(f, 640, 480, 3f, 128)) != null
            Log.i("EngineTest", "$f supported=$ok")
            if (!ok) continue
            val out = export(p, f, 640, 480)
            Log.i("EngineTest", "$f ${out.width}x${out.height} ${frames(Uri.parse(out.uri)).size} ${clicks(out.id)}")
            assertEquals(640, out.width); assertEquals(1.0, clicks(out.id)[0], .012)
        }
    }

    @Test fun captionsAndSharpeningRender() {
        val style = CaptionStyle(size = 700f, y = .5f, maxLines = 1, color = 0xFFFFFFFF.toInt())
        val cap = Caption(startUs = 500_000, endUs = 900_000, words = listOf(Word(text = "MMM", startUs = 500_000, endUs = 900_000)))
        val p = Project(name = "t", width = 320, height = 240, captions = CaptionTrack(style, items = listOf(cap)),
            clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 1_000_000, adjust = Adjust(sharpness = 2f, detail = .5f))))
        val f = frames(Uri.parse(export(p).uri)).map { it.second[1] }
        Log.i("EngineTest", "green $f")
        assertEquals((15..26).toList(), f.indices.filter { f[it] > 32 })
    }

    /** Flat colour must survive the filters untouched. */
    @Test fun filtersKeepFlatColour() {
        fun rgb(a: Adjust) = frames(Uri.parse(export(Project(name = "t", width = 320, height = 240,
            clips = listOf(Clip(mediaId = media.id, inUs = 0, outUs = 300_000, adjust = a)))).uri))[5].second.toList()
        val source = frames(Uri.parse(media.uri))[5].second.toList()
        val plain = rgb(Adjust()); val sharp = rgb(Adjust(sharpness = 2f)); val detail = rgb(Adjust(detail = .5f))
        Log.i("EngineTest", "source $source plain $plain sharp $sharp detail $detail")
        // Compared with the unfiltered export: some samplers ignore the BT.709 tag, which shifts both equally
        listOf(sharp, detail).forEach { c -> c.zip(plain).forEach { (a, b) -> assertTrue("$c", abs(a - b) <= 2) } }
    }
}

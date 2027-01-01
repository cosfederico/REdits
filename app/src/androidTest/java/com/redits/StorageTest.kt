package com.redits

import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.data.Covers
import com.redits.data.Finder
import com.redits.data.Importer
import com.redits.data.Store
import com.redits.data.Strip
import com.redits.data.probe
import com.redits.model.*
import com.redits.music.Music
import com.redits.music.Videos
import com.redits.work.Jobs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StorageTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext

    private fun video(id: String): Media {
        val f = File(app.cacheDir, "sync.mp4")
        inst.context.assets.open("sync.mp4").use { i -> f.outputStream().use(i::copyTo) }
        return probe(app, id, Uri.fromFile(f), id).copy(voiced = listOf(Span(0, 1_000_000))).also(Store::save)
    }

    private fun analysed(m: Media) {
        Importer.analyse(app, m)
        val end = SystemClock.uptimeMillis() + 30_000
        while (Jobs.running.value.keys.any { it.endsWith(":${m.id}") }) { assertTrue("Timed out", SystemClock.uptimeMillis() < end); SystemClock.sleep(50) }
    }

    @After fun clean() { listOf("test-a", "test-b").forEach(Store::deleteProject); listOf("test-used", "test-free", "test-song").forEach(Store::deleteMedia) }

    @Test fun clearedVideoIsMadeAgain() {
        val used = video("test-used"); video("test-free")
        Store.save(Project(id = "test-a", name = "a", clips = listOf(Clip("c", used.id, 0, 1_000_000))))
        analysed(used)
        assertNotNull(Strip.open(used.id)); assertNotNull(Store.pcm(used.id, false))
        Store.clearVideoCache()
        assertNull(Store.media.value["test-free"])
        assertEquals(listOf("media.json"), Store.mediaDir(used.id).list()!!.toList())
        assertNull(Store.pcm(used.id, false))
        val left = Store.media.value.getValue(used.id)
        assertTrue(left.voice.isEmpty())
        analysed(left)
        assertNotNull(Strip.open(used.id)); assertNotNull(Store.pcm(used.id, false))
    }

    @Test fun deletedSongKeepsItsPlaceInProjects() {
        val beat = listOf(Peak(500_000, 1f))
        Store.save(Media("test-song", "", "s", false, 5_000_000, peaks = beat, voiced = listOf(Span(0, 1_000_000)), song = Song("s", "s", "")))
        Store.mediaFile("test-song", "audio.pcm").writeBytes(ByteArray(400)); assertNotNull(Store.pcm("test-song", false))
        val clip = Clip("c", "test-used", 0, 1_000_000)
        Store.save(Project(id = "test-b", name = "b", clips = listOf(clip), audio = listOf(AudioClip("x", "test-song", 0, 0, 1_000_000), AudioClip("y", "other", 0, 0, 1_000_000))))
        Store.deleteSongs(setOf("test-song"))
        Store.init(app)
        val left = Store.media.value.getValue("test-song")
        assertTrue(left.deleted); assertTrue(left.voice.isEmpty()); assertEquals(beat, left.peaks); assertEquals(5_000_000, left.durationUs)
        assertEquals(listOf("media.json"), Store.mediaDir("test-song").list()!!.toList()); assertNull(Store.pcm("test-song", false))
        val p = Store.project("test-b")!!
        assertEquals(listOf("test-song", "other"), p.audio.map { it.mediaId }); assertEquals(listOf(clip), p.clips)
        // A file from the phone takes the place again
        val f = File(app.cacheDir, "voice.ogg"); inst.context.assets.open("voice.ogg").use { i -> f.outputStream().use(i::copyTo) }
        assertEquals("test-song", Music.import(app, Uri.fromFile(f), "s", "test-song"))
        val end = SystemClock.uptimeMillis() + 20_000
        while (Store.media.value.getValue("test-song").let { it.deleted || it.peaks == null }) { assertTrue("Timed out", SystemClock.uptimeMillis() < end); SystemClock.sleep(50) }
        assertNotNull(Store.pcm("test-song", false))
        // Nobody needs the place any more
        Store.deleteSongs(setOf("test-song")); Store.deleteProject("test-b"); assertNull(Store.media.value["test-song"])
    }

    @Test fun phoneAudioJoinsLibraryAndBookmarks() {
        val f = File(app.cacheDir, "voice.ogg")
        inst.context.assets.open("voice.ogg").use { i -> f.outputStream().use(i::copyTo) }
        val uri = Uri.fromFile(f)
        val id = Music.import(app, uri, "Voice memo")
        try {
            val end = SystemClock.uptimeMillis() + 20_000
            while (Store.media.value[id]?.peaks == null) { assertTrue("Timed out", SystemClock.uptimeMillis() < end); SystemClock.sleep(50) }
            val m = Store.media.value.getValue(id)
            assertEquals("Voice memo", m.song!!.title)
            // The library owns a copy, so the original may go away
            assertTrue(Uri.parse(m.uri).path!!.startsWith(Store.mediaDir(id).path))
            assertEquals(id, Music.id(m.song))
            assertEquals(id, Music.import(app, uri, "Voice memo"))
            Store.toggleBookmark(m.song)
            assertEquals(id, Store.bookmarks.value.first().trackId)
        } finally { Store.deleteSongs(setOf(id)) }
        assertTrue(Store.bookmarks.value.none { it.trackId == id })
    }

    @Test fun bookmarkOutlivesDownloadAndRestart() {
        val s = Song("test-cat", "Catalogue", "Artist", previewUrl = "x")
        Store.toggleBookmark(s)
        try {
            Store.save(Media(Music.id(s), "", "s", false, 5_000_000, song = s))
            Store.deleteSongs(setOf(Music.id(s)))
            Store.init(app)
            assertEquals(s, Store.bookmarks.value.first())
        } finally { if (Store.bookmarks.value.any { it.trackId == s.trackId }) Store.toggleBookmark(s) }
        assertTrue(Store.bookmarks.value.none { it.trackId == s.trackId })
    }

    @Test fun missingVideoIsFoundWhenItIsDownloadedAgain() = runBlocking {
        val f = File(app.cacheDir, "sync.mp4").also { f -> inst.context.assets.open("sync.mp4").use { i -> f.outputStream().use(i::copyTo) } }
        val made = mutableListOf<Uri>()
        suspend fun save(name: String) = Videos.store(app, listOf(f), name) {}.also { made += it }
        var id = ""
        try {
            val first = save("test lost one"); id = Importer.media(app, first)!!.id; analysed(Store.media.value.getValue(id))
            Store.updateMedia(id) { it.copy(scenes = listOf(1_000_000)) }
            Finder.check(app); assertFalse(Store.media.value.getValue(id).lost)
            app.contentResolver.delete(first, null, null); save("test lost two")
            Finder.check(app); assertTrue("Another name is another file", Store.media.value.getValue(id).lost)
            val again = save("test lost one"); Finder.check(app)
            Store.media.value.getValue(id).let { assertFalse(it.lost); assertEquals(again.lastPathSegment, Uri.parse(it.uri).lastPathSegment); assertEquals("What was worked out is kept", listOf(1_000_000L), it.scenes) }
            // Back at the very same place, with what was missing worked out
            Store.setLost(id, Store.media.value.getValue(id).uri, true); Store.mediaFile(id, Strip.FILE).delete()
            Finder.check(app); assertTrue(Jobs.running.value.keys.any { it.endsWith(id) }); analysed(Store.media.value.getValue(id)); assertFalse(Store.media.value.getValue(id).lost); assertTrue(Store.mediaFile(id, Strip.FILE).isFile)
        } finally { made.forEach { app.contentResolver.delete(it, null, null) }; Store.deleteMedia(id) }
    }

    @Test fun lentFilesAreFoundInTheGalleryOrCopied() = runBlocking {
        // Like a gallery app: the file can only be read for now
        val dir = Store.dir("update"); val f = File(dir, "test lent.mp4").also { f -> inst.context.assets.open("sync.mp4").use { i -> f.outputStream().use(i::copyTo) } }
        fun lent(f: File) = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        val made = Videos.store(app, listOf(f), "test lent") {}
        // Saving may write the file anew, so the lent one is made the same
        app.contentResolver.openInputStream(made)!!.use { i -> f.outputStream().use(i::copyTo) }
        val other = f.copyTo(File(dir, "test other.mp4"), true); val ids = mutableListOf<String>()
        try {
            val a = Importer.media(app, lent(f))!!.also { ids += it.id }
            assertEquals("The one in the gallery", made.lastPathSegment, Uri.parse(a.uri).lastPathSegment); assertEquals("test lent", a.name)
            val b = Importer.media(app, lent(other))!!.also { ids += it.id }; val copy = File(Uri.parse(b.uri).path!!)
            assertEquals(Store.dir(Store.COPIES), copy.parentFile); assertEquals("test other", b.name); assertEquals(other.length(), copy.length())
            assertEquals("Picked again it is the same", b.id, Importer.media(app, lent(other))!!.id); assertEquals(1, copy.parentFile!!.list()!!.size)
            analysed(b); other.delete(); Finder.check(app); assertFalse(Store.media.value.getValue(b.id).lost)
            Store.empty(Store.media.value.getValue(b.id)); assertTrue("It is not a cache", copy.isFile)
            Store.deleteMedia(b.id); assertFalse(copy.exists())
        } finally { ids.forEach(Store::deleteMedia); app.contentResolver.delete(made, null, null); f.delete(); other.delete() }
    }

    @Test fun coversShowTheProjectAndFollowItsChanges() = runBlocking {
        val m = video("test-used")
        fun over(color: Long) = TextLayer("t", 0, 4_000_000, listOf(Word("w", "M", 0, 4_000_000)), CaptionStyle(size = 200f, y = .25f, reveal = Reveal.ALL, color = color.toInt(), backdrop = Backdrop(true, color.toInt(), 1f, 200f, 0f)))
        val p = Project(id = "test-a", name = "a", width = 1080, height = 1920, clips = listOf(Clip("c", m.id, 0, 4_000_000, fill = true)), texts = listOf(over(0xFFFF0000)), loose = true).also(Store::save)
        assertNull(Covers.kept(p))
        val b = Covers.fresh(app, p)!!; assertEquals(640 to 1138, b.width to b.height)
        // What is on top is on top, and below it is the video
        b.getPixel(320, 284).let { assertTrue("$it", android.graphics.Color.red(it) > 240 && android.graphics.Color.green(it) < 15) }
        assertTrue((0 until 640 step 20).any { x -> b.getPixel(x, 1000) and 0xFFFFFF != 0 })
        assertNull("Nothing changed", Covers.fresh(app, p.copy(name = "b"))); assertNotNull(Covers.kept(p))
        val q = p.copy(texts = listOf(over(0xFF00FF00)))
        assertTrue(android.graphics.Color.green(Covers.fresh(app, q)!!.getPixel(320, 284)) > 240); assertEquals(1, Store.dir("covers").list()!!.count { it.startsWith("test-a_") })
        // A missing file leaves the old one
        Store.setLost(m.id, m.uri, true); assertNull(Covers.fresh(app, p)); Store.setLost(m.id, m.uri, false)
        Store.deleteProject("test-a"); assertNull(Covers.kept(p))
    }
}

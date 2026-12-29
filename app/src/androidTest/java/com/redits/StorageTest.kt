package com.redits

import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.data.Importer
import com.redits.data.Store
import com.redits.data.Strip
import com.redits.data.probe
import com.redits.model.*
import com.redits.music.Music
import com.redits.work.Jobs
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
}

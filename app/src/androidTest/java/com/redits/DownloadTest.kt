package com.redits

import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.data.Store
import com.redits.data.decodeAudio
import com.redits.data.probe
import com.redits.engine.VideoSource
import com.redits.engine.Egl
import com.redits.model.upgraded
import com.redits.model.Media
import com.redits.music.Videos
import com.redits.music.reason
import com.redits.ui.FrameRates
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Everything after the network: joining streams, the Downloads folder and the project. */
@RunWith(AndroidJUnit4::class)
class DownloadTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val made = mutableListOf<Uri>()

    @After fun clean() { made.forEach { app.contentResolver.delete(it, null, null) }; Store.deleteMedia("test-dl") }

    private fun asset(name: String) = File(app.cacheDir, name).apply { inst.context.assets.open(name).use { i -> outputStream().use(i::copyTo) } }
    private fun store(files: List<File>, title: String) = runBlocking { Videos.store(app, files, title) {} }.also { made += it }
    private fun name(u: Uri) = app.contentResolver.query(u, arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.RELATIVE_PATH, MediaStore.Downloads.IS_PENDING), null, null, null)!!.use { it.moveToFirst(); listOf(it.getString(0), it.getString(1), it.getString(2)) }

    /** Seconds of the clicks, and time stamps of the pictures. */
    private fun check(u: Uri): Pair<List<Double>, List<Long>> {
        val m: Media = probe(app, "test-dl", u, "x"); Store.save(m)
        runBlocking { decodeAudio(app, m) {} }
        val p = Store.pcm("test-dl", false)!!
        val clicks = mutableListOf<Double>(); var i = 0L
        while (i < p.frames) if (abs(p.data[(i * 2).toInt()].toInt()) > 4000) { clicks += i / 48000.0; i += 24_000 } else i++
        val egl = Egl(); egl.use(egl.offscreen(8, 8))
        val v = VideoSource(app, u); val times = generateSequence { v.advance() }.toList()
        v.release(); egl.release()
        return clicks to times
    }

    @Test fun joinedStreamsStayInSync() {
        for ((file, seconds) in listOf("sync.mp4" to 6, "sync.ts" to 6, "sync.webm" to 3, "sync-vp9.mp4" to 3)) {
            val f = asset(file)
            val u = store(if (file == "sync.ts") listOf(f) else listOf(f, f), "Sync / test: \"$file\"?")
            val (clicks, times) = check(u)
            Log.i("DownloadTest", "$file ${name(u)} clicks $clicks frames ${times.size} from ${times.first()} to ${times.last()}")
            // The last picture of a broadcast stream has no end mark and gets lost
            assertEquals(file, seconds * 30 - (if (file == "sync.ts") 1 else 0), times.size); assertEquals(file, 0.0, times.first() / 1e6, .002)
            // Android's reader for broadcast streams moves sound that starts before the picture, here one AAC frame
            assertEquals(file, 1.0, clicks[0], if (file == "sync.ts") .025 else .012)
            assertEquals("Download/", name(u)[1]); assertEquals("0", name(u)[2])
        }
    }

    @Test fun errorsReadTheSameOnAndroid() {
        assertEquals("No connection", reason("WARNING: x\nERROR: [download] Got error: [Errno 7] No address associated with hostname. Giving up after 10 retries\n\n"))
        assertEquals("Video unavailable", reason("ERROR: [youtube] abc: Video unavailable. This video is private"))
    }

    @Test fun plainFileIsCopiedAsItIs() {
        val f = asset("sync.mp4")
        val u = store(listOf(f), "..Name: a/b\nc?")
        assertEquals("Name a b c.mp4", name(u)[0])
        assertArrayEquals(f.readBytes(), app.contentResolver.openInputStream(u)!!.use { it.readBytes() })
    }

    @Test fun brokenFileLeavesNothingBehind() {
        val f = File(app.cacheDir, "bad.bin").apply { writeText("<html>not a video</html>") }
        fun count() = app.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf("_id"), null, null, null)!!.use { it.count }
        val before = count()
        assertThrows(Exception::class.java) { store(listOf(f), "Bad") }
        assertEquals(before, count())
    }

    @Test fun projectTakesTheSizeAndRateOfTheVideo() = runBlocking {
        val u = store(listOf(asset("sync.mp4")), "My video")
        val p = Videos.project(app, Videos.Done(u, "My video", 29.97), FrameRates)
        try {
            assertEquals(listOf(320, 240), listOf(p.width, p.height)); assertEquals(30000 / 1001.0, p.fps, 1e-6)
            assertEquals("My video", p.name); assertEquals(6.0, p.durationUs / 1e6, .05)
            assertEquals(p.upgraded(), Store.project(p.id))
        } finally { Store.deleteProject(p.id) }
    }
}

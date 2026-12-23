package com.redits

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redits.model.Song
import com.redits.music.SongPlayer
import com.redits.work.Jobs
import com.redits.work.Lane
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class BackgroundTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun until(what: String, ms: Long = 8000, ok: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (!on(ok)) { assertTrue("Timed out: $what", SystemClock.uptimeMillis() < end); SystemClock.sleep(30) }
    }

    private fun <T> on(f: () -> T): T { var r: T? = null; inst.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }

    @After fun clean() { on { SongPlayer.stop() }; Jobs.clearEnded() }

    /** Silent mono 8 kHz wave file. */
    private fun song(seconds: Int) = File(inst.targetContext.cacheDir, "s$seconds.wav").apply {
        val n = seconds * 16000
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16).put("data".toByteArray()).putInt(n)
        writeBytes(h.array() + ByteArray(n))
    }.path

    @Test fun previewEndsAfterItsWindow() {
        val s = Song("p", "p", "", durationMs = 60_000)
        on { SongPlayer.preview(s, song(60)) }
        until("running") { SongPlayer.position > 300 }
        assertEquals(30_000, on { SongPlayer.length })
        on { SongPlayer.seek(29_000) }
        SystemClock.sleep(300)
        assertTrue(on { SongPlayer.playing })
        until("preview over", 4000) { SongPlayer.now == null }
    }

    @Test fun fullSongPausesSeeksAndRewinds() {
        val s = Song("f", "f", "", durationMs = 40_000)
        val file = song(40)
        on { SongPlayer.preview(s, file); SongPlayer.full(s, file) }
        until("running") { SongPlayer.position > 300 }
        assertEquals(40_000, on { SongPlayer.length })
        on { SongPlayer.full(s, file) }
        val at = on { SongPlayer.position }
        SystemClock.sleep(500)
        assertEquals(at, on { SongPlayer.position })
        on { SongPlayer.seek(39_000); SongPlayer.toggle() }
        until("end", 5000) { !SongPlayer.playing }
        assertEquals(0, on { SongPlayer.position })
        assertNotNull(on { SongPlayer.now })
        on { SongPlayer.toggle() }
        until("again") { SongPlayer.position in 300..5000 }
    }

    @Test fun cancelledToolIsNotAFailure() {
        Jobs.clearEnded()
        Jobs.start("t:tool", "tool", Lane.EXPORT) { try { awaitCancellation() } catch (e: Throwable) { error("Process killed") } }
        until("started") { Jobs.running.value["t:tool"]?.waiting == false }
        Jobs.cancel("t:tool")
        until("gone") { "t:tool" !in Jobs.running.value }
        SystemClock.sleep(100)
        assertTrue(Jobs.ended.value.isEmpty())
    }

    @Test fun endedJobsKeepTheirResult() {
        Jobs.clearEnded()
        val go = CompletableDeferred<Unit>()
        Jobs.start("t:ok", "ok", Lane.EXPORT, "file") { go.await() }
        until("started") { Jobs.running.value["t:ok"]?.waiting == false }
        Jobs.start("t:stop", "stop", Lane.EXPORT) { awaitCancellation() }
        SystemClock.sleep(100)
        assertTrue(Jobs.running.value.getValue("t:stop").waiting)
        Jobs.cancel("t:stop"); go.complete(Unit)
        until("both gone") { Jobs.running.value.keys.none { it.startsWith("t:") } }
        var broken = true
        Jobs.start("t:bad", "bad", Lane.EXPORT) { check(!broken) { "Broken" } }
        until("failed") { Jobs.ended.value.size == 2 }
        assertEquals(listOf("bad" to "Broken", "ok" to null), Jobs.ended.value.map { it.title to it.error })
        broken = false
        Jobs.ended.value[0].retry()
        until("retried") { Jobs.ended.value.firstOrNull()?.let { it.title == "bad" && it.error == null } == true }
        assertEquals(2, Jobs.ended.value.size)
        Jobs.clearEnded("t:bad"); assertEquals(listOf("ok"), Jobs.ended.value.map { it.title })
    }
}

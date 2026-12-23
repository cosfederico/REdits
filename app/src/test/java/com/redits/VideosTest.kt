package com.redits

import com.redits.music.VideoInfo
import com.redits.music.link
import com.redits.music.qualities
import com.redits.music.reason
import com.redits.music.site
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class VideosTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private fun info(vararg f: String, seconds: Int = 100) = json.decodeFromString(VideoInfo.serializer(), """{"title":"t","duration":$seconds,"formats":[${f.joinToString()}]}""")
    private fun f(id: String, v: String?, a: String?, w: Int?, h: Int?, ext: String = "mp4", more: String = "") =
        """{"format_id":"$id","ext":"$ext","vcodec":${v?.let { "\"$it\"" }},"acodec":${a?.let { "\"$it\"" }},"width":$w,"height":$h$more}"""

    @Test fun youtubeStreamsArePaired() {
        val q = info(
            f("sb0", "none", "none", 160, 90, "mhtml"),
            f("139", "none", "mp4a.40.5", null, null, "m4a", ",\"tbr\":48"), f("140", "none", "mp4a.40.2", null, null, "m4a", ",\"tbr\":129,\"filesize\":1000"),
            f("140-drc", "none", "mp4a.40.2", null, null, "m4a", ",\"tbr\":130"), f("251", "none", "opus", null, null, "webm", ",\"tbr\":130,\"filesize\":2000"),
            f("18", "avc1.42001E", "mp4a.40.2", 640, 360, more = ",\"filesize_approx\":500"),
            f("134", "avc1.4d401e", "none", 640, 360), f("137", "avc1.640028", "none", 1920, 1080, more = ",\"filesize\":9000,\"fps\":25"),
            f("96", "avc1.640028", "mp4a.40.2", 1920, 1080, more = ",\"protocol\":\"m3u8_native\""),
            f("248", "vp9", "none", 1920, 1080, "webm"), f("399", "av01.0.08M.08", "none", 1920, 1080),
            f("315", "vp9", "none", 3840, 2160, "webm", ",\"filesize\":50000,\"fps\":60"), f("337", "vp9.2", "none", 3840, 2160, "webm", ",\"dynamic_range\":\"HDR10\",\"fps\":60"),
        ).qualities()
        assertEquals(listOf(2160, 1080, 360), q.map { it.lines })
        assertEquals(listOf(listOf("315", "251"), listOf("137", "140"), listOf("18")), q.map { it.ids })
        assertEquals(listOf(52000L, 10000L, 500L), q.map { it.bytes })
        assertEquals(listOf("2160p 60", "1080p", "360p"), q.map { it.label })
    }

    @Test fun phoneVideosAndFilmsGetTheirUsualNames() {
        assertEquals(listOf(1080), info(f("a", "h264", "aac", 1080, 1920)).qualities().map { it.lines })
        assertEquals(listOf(1080), info(f("a", "avc1", "aac", 1920, 804)).qualities().map { it.lines })
        assertEquals(listOf(1080), info(f("a", "avc1", "aac", 1080, 1350)).qualities().map { it.lines })
    }

    @Test fun sitesThatSayLittleStillWork() {
        val bare = info(f("0", null, null, null, null)).qualities().single()
        assertEquals("Original" to listOf("0"), bare.label to bare.ids)
        // TikTok's own next generation codec plays nowhere
        assertEquals(listOf("b"), info(f("a", "bytevc2", "aac", 1080, 1920), f("b", "h265", "aac", 1080, 1920)).qualities().single().ids)
        // Without any sound around, a silent video is the video
        assertEquals(listOf("v"), info(f("v", "avc1", "none", 640, 360)).qualities().single().ids)
        assertEquals(listOf("m"), info(f("v", "avc1", "none", 1280, 720), f("m", "avc1", "mp4a", 640, 360)).qualities().flatMap { it.ids })
        assertTrue(info().qualities().isEmpty()); assertTrue(info(f("a", "none", "mp4a", null, null)).qualities().isEmpty())
        // Size from the bitrate when nothing better is known
        assertEquals(12_500_000L, info(f("a", "avc1", "aac", 640, 360, more = ",\"tbr\":1000")).qualities().single().bytes)
    }

    @Test fun linksAreFoundInSharedText() {
        assertEquals("https://vm.tiktok.com/abc/", link("Look at this! https://vm.tiktok.com/abc/ #fun"))
        assertEquals("https://youtu.be/x?t=1", link(" youtu.be/x?t=1 "))
        assertNull(link("hello world")); assertNull(link("")); assertNull(link("3.14"))
    }

    @Test fun sitesShareOneLogin() {
        assertEquals("tiktok.com", site("https://vm.tiktok.com/abc/")); assertEquals("instagram.com", site("https://www.Instagram.com/p/x/?igsh=1"))
        assertNull(site("https://localhost/x")); assertNull(site("nothing"))
    }

    @Test fun errorsAreShortened() {
        val out = "WARNING: old version\nERROR: [youtube] abc123: Video unavailable. This video is private; see https://x for more"
        assertEquals("Video unavailable", reason(out))
        assertEquals("This video needs a login", reason("ERROR: [Instagram] X: Requested content is not available, rate-limit reached or login required. Use --cookies"))
        assertEquals("Unsupported URL: https://a.b/c", reason("ERROR: Unsupported URL: https://a.b/c"))
        assertEquals("Download failed", reason(""))
        assertEquals("No connection", reason("WARNING: ffmpeg-location /x does not exist! Continuing without ffmpeg\nERROR: [download] Got error: [Errno 7] No address associated with hostname. Giving up after 10 retries\n\n"))
        assertEquals("HTTP Error 404: Not Found", reason("ERROR: [generic] Unable to download webpage: HTTP Error 404: Not Found (caused by <HTTPError 404: Not Found>)"))
    }
}

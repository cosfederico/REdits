package com.redits

import com.redits.work.changes
import com.redits.work.newer
import com.redits.work.release
import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    @Test fun versionsCompareByNumber() {
        for ((a, b) in listOf("2.2.1" to "2.2.0", "2.10.0" to "2.9.9", "3" to "2.9", "2.2.0.1" to "2.2.0")) { assertTrue("$a $b", newer(a, b)); assertFalse("$b $a", newer(b, a)) }
        assertFalse(newer("2.2.0", "2.2.0")); assertFalse(newer("2.2", "2.2.0")); assertFalse(newer("", "2.2.0"))
    }

    @Test fun changelogBecomesPlainLines() {
        val text = "### Added\n- *Style* covers\n  the `timeline`.\n- See [here](https://x.y/z).\n\n### Fixed\n- One\nstray\n"
        assertEquals(listOf("Style covers the timeline.", "See here.", "One"), changes(text))
        assertEquals(changes(text), changes(text.replace("\n", "\r\n")))
    }

    @Test fun releaseIsReadFromGitHub() {
        val r = release("""{"tag_name":"v2.3.0","html_url":"https://g/r","draft":false,"body":"- A\n- B","assets":[{"name":"notes.txt","size":1,"browser_download_url":"u"},
            {"name":"REdits-2.3.0.apk","size":42,"digest":"sha256:ab12","browser_download_url":"https://g/a.apk","id":7}]}""")!!
        assertEquals("2.3.0", r.version); assertEquals(listOf("A", "B"), r.notes); assertEquals("https://g/a.apk", r.apk.url); assertEquals(42, r.apk.bytes); assertEquals("ab12", r.sha256)
        // Older answers had no digest, and a release can be there before its APK
        assertNull(release("""{"tag_name":"v2.3.0","html_url":"h","body":null,"assets":[{"name":"a.apk","size":1,"browser_download_url":"u"}]}""")!!.sha256)
        assertNull(release("""{"tag_name":"v2.3.0","html_url":"h","assets":[]}"""))
    }
}

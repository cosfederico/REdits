package com.redits

import com.redits.music.previewStart
import org.junit.Assert.assertEquals
import org.junit.Test

class SongPlayerTest {
    @Test fun previewCoversTheMiddle() {
        assertEquals(75_000, previewStart(180_000))
        assertEquals(0, previewStart(20_000))
    }
}

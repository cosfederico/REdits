package com.redits

import com.redits.work.Pace
import com.redits.work.timeLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaceTest {
    @Test fun steadyJobCountsDown() {
        var p = Pace(0)
        assertNull(p.left(100))
        for (i in 1..20) p = p.step(i / 100f, i * 1000L)
        assertEquals(80_000.0, p.left(20_000)!!.toDouble(), 500.0)
        assertEquals(78_000.0, p.left(22_000)!!.toDouble(), 500.0)
    }

    @Test fun followsAFasterStage() {
        var p = Pace(0).step(.05f, 10_000)
        for (i in 1..20) p = p.step(.05f + i * .02f, 10_000 + i * 500L)
        // 55 % to go at 4 % per second
        assertEquals(13_750.0, p.left(20_000)!!.toDouble(), 4_000.0)
    }

    @Test fun stalledJobHasNoEstimate() = assertNull(Pace(0).step(.5f, 5_000).left(60_000))

    @Test fun reads() {
        assertEquals("Estimating", timeLeft(null))
        assertEquals("1 s left", timeLeft(0))
        assertEquals("35 s left", timeLeft(31_000))
        assertEquals("1 min left", timeLeft(57_000))
        assertEquals("2 min left", timeLeft(61_000))
        assertEquals("1 h 5 min left", timeLeft(3_900_000))
    }
}

package com.redits.work

import kotlin.math.ceil

/** How fast a job moves, in progress per ms. The last seconds count most, because the stages of a job differ in speed. */
data class Pace(val at: Long, val done: Float = 0f, val rate: Double = 0.0) {
    fun step(progress: Float, now: Long): Pace {
        if (progress < done) return Pace(now, progress)
        val dt = now - at
        if (dt < 500) return this
        val fresh = (progress - done) / dt.toDouble()
        return Pace(now, progress, if (rate == 0.0) fresh else rate + (fresh - rate) * dt / (dt + 4000.0))
    }

    /** Null before the first step, and once nothing has moved for much longer than expected. */
    fun left(now: Long): Long? {
        if (rate <= 0) return null
        val waited = now - at
        return if (waited > 5000 + 4 * Jobs.STEP / rate) null else ((1 - done) / rate - waited).toLong().coerceAtLeast(0)
    }
}

fun timeLeft(ms: Long?): String {
    val s = ceil((ms ?: return "Estimating") / 1000.0).toLong().coerceAtLeast(1)
    val m = (s + 59) / 60
    return when {
        s <= 10 -> "$s s left"
        s <= 55 -> "${(s + 4) / 5 * 5} s left"
        m < 60 -> "$m min left"
        else -> "${m / 60} h ${m % 60} min left"
    }
}

package com.redits.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/** Distance of the windows, which are twice as long. Longer ones echo beats, shorter ones roughen the bass. */
private const val HOP = 1200
/** How far a window may move to line up with the one before: half a wave of the lowest bass. */
private const val SEEK = 720
/** The search first runs on sound thinned out by this much. */
private const val THIN = 8
/** Windows that are lined up in one go, 8 s. */
private const val CHAIN = 320

/**
 * Plays sound at [percent] of its speed and keeps the pitch (WSOLA): overlapping windows are laid closer together or further
 * apart, each shifted to where its waves continue those of the window before.
 *
 * Any part can be read in any order and always comes out the same, so preview and export match. For that the shifts start anew
 * every [CHAIN] windows.
 * shortcut: at such a start the waves may not line up for 25 ms, search for a quiet place nearby if that is ever heard.
 *
 * [source] fills an array with stereo frames from any position on, silence outside of the file. [guide] is what the windows are lined
 * up by, which has to stay the same.
 */
class Stretcher(private val percent: Int, private val guide: (first: Long, count: Int, out: FloatArray) -> Unit, private val source: (first: Long, count: Int, out: FloatArray) -> Unit = guide) {
    private class Chain { val shift = IntArray(CHAIN); var known = 1 }

    private val chains = HashMap<Long, Chain>()
    private val window = FloatArray(HOP * 2) { (0.5 - 0.5 * cos(PI * it / HOP)).toFloat() }
    private val part = FloatArray(HOP * 4)
    private val before = FloatArray(HOP * 2)
    private val around = FloatArray((HOP + SEEK * 2) * 2)
    private val a = FloatArray(HOP)
    private val b = FloatArray(HOP + SEEK * 2)
    private val thinA = FloatArray(HOP / THIN)
    private val thinB = FloatArray((HOP + SEEK * 2) / THIN)

    private fun wanted(k: Long) = k * HOP * percent / 100

    /** Place in the file of the middle of window [k]. */
    private fun middle(k: Long): Long {
        val c = chains.getOrPut(Math.floorDiv(k, CHAIN.toLong())) { Chain() }
        val i = Math.floorMod(k, CHAIN.toLong()).toInt()
        while (c.known <= i) {
            val n = k - i + c.known
            c.shift[c.known] = align(wanted(n - 1) + c.shift[c.known - 1], wanted(n))
            c.known++
        }
        return wanted(k) + c.shift[i]
    }

    /** Shift of a window around [next] that fits best to what follows the middle of the last one. */
    private fun align(last: Long, next: Long): Int {
        guide(last, HOP, before)
        guide(next - HOP - SEEK, HOP + SEEK * 2, around)
        for (i in a.indices) a[i] = before[i * 2] + before[i * 2 + 1]
        for (i in b.indices) b[i] = around[i * 2] + around[i * 2 + 1]
        fun thin(from: FloatArray, to: FloatArray) { for (i in to.indices) { var s = 0f; for (j in 0 until THIN) s += from[i * THIN + j]; to[i] = s } }
        thin(a, thinA); thin(b, thinB)
        val rough = best(thinA, thinB, 0..SEEK * 2 / THIN, SEEK / THIN, 1) * THIN
        return best(a, b, maxOf(0, rough - THIN)..minOf(SEEK * 2, rough + THIN), rough, 3) - SEEK
    }

    /** Offset in [range] where [y] is most like [x]. The one closest to [middle] wins when there is little between them. */
    private fun best(x: FloatArray, y: FloatArray, range: IntRange, middle: Int, step: Int): Int {
        var at = middle
        var top = 0f
        for (o in range) {
            var dot = 0f; var power = 1e-6f
            for (i in x.indices step step) { val v = y[o + i]; dot += x[i] * v; power += v * v }
            val score = dot / sqrt(power) * (1f - .05f * abs(o - middle) / (range.last - range.first + 1))
            if (score > top) { top = score; at = o }
        }
        return at
    }

    /** Writes [count] stereo frames from [first] on, both counted at the new speed. */
    fun read(first: Long, count: Int, out: FloatArray) {
        out.fill(0f, 0, count * 2)
        for (k in Math.floorDiv(first, HOP.toLong())..Math.floorDiv(first + count - 1, HOP.toLong()) + 1) {
            val start = k * HOP - HOP
            val lo = maxOf(first, start); val hi = minOf(first + count, start + HOP * 2)
            val n = (hi - lo).toInt()
            if (n <= 0) continue
            source(middle(k) - HOP + lo - start, n, part)
            var o = (lo - first).toInt() * 2
            var w = (lo - start).toInt()
            for (i in 0 until n) { val g = window[w++]; out[o++] += part[i * 2] * g; out[o++] += part[i * 2 + 1] * g }
        }
    }
}

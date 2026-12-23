package com.redits.audio

import com.redits.model.Peak
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

const val RATE = 48_000

fun usToFrames(us: Long): Long = Math.floorDiv(us * 48, 1000L)
fun framesToUs(frames: Long): Long = frames * 1000 / 48
fun dbToGain(db: Float): Float = Math.pow(10.0, db / 20.0).toFloat()
fun gainToDb(g: Float): Float = if (g <= 0f) -120f else 20f * log10(g)

/** Stockham FFT for sizes made of 2, 3 and 5 (MDX models need 7680 and 6144). */
class Fft(val n: Int) {
    private val radices = buildList {
        var m = n
        for (p in intArrayOf(4, 2, 3, 5)) while (m % p == 0) { add(p); m /= p }
        require(m == 1) { "Unsupported FFT size $n" }
    }
    private val cosT = FloatArray(n) { cos(2 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n) { sin(2 * PI * it / n).toFloat() }
    private var tr = FloatArray(n)
    private var ti = FloatArray(n)

    fun forward(re: FloatArray, im: FloatArray) = run(re, im, -1f)

    /** Unscaled inverse followed by 1/n. */
    fun inverse(re: FloatArray, im: FloatArray) {
        run(re, im, 1f)
        val s = 1f / n
        for (i in 0 until n) { re[i] *= s; im[i] *= s }
    }

    private fun run(re: FloatArray, im: FloatArray, sign: Float) {
        var xr = re; var xi = im; var yr = tr; var yi = ti
        var len = n
        var s = 1
        val ar = FloatArray(5); val ai = FloatArray(5)
        for (p in radices) {
            val m = len / p
            val step = n / len
            for (k in 0 until m) for (j in 0 until s) {
                val from = j + s * k
                val to = j + s * p * k
                for (r in 0 until p) { ar[r] = xr[from + s * m * r]; ai[r] = xi[from + s * m * r] }
                for (u in 0 until p) {
                    var br: Float; var bi: Float
                    if (p == 2) {
                        if (u == 0) { br = ar[0] + ar[1]; bi = ai[0] + ai[1] } else { br = ar[0] - ar[1]; bi = ai[0] - ai[1] }
                    } else if (p == 4) {
                        val e = if (u and 1 == 0) 1f else -1f
                        val sr = ar[0] + e * ar[2]; val si = ai[0] + e * ai[2]
                        val dr = ar[1] + e * ar[3]; val di = ai[1] + e * ai[3]
                        when (u) {
                            0 -> { br = sr + dr; bi = si + di }
                            2 -> { br = sr - dr; bi = si - di }
                            1 -> { br = sr - sign * di; bi = si + sign * dr }
                            else -> { br = sr + sign * di; bi = si - sign * dr }
                        }
                    } else {
                        br = ar[0]; bi = ai[0]
                        for (r in 1 until p) {
                            val t = (r * u % p) * (n / p)
                            val c = cosT[t]; val d = sign * sinT[t]
                            br += ar[r] * c - ai[r] * d
                            bi += ar[r] * d + ai[r] * c
                        }
                    }
                    val t = k * u * step
                    val c = cosT[t]; val d = sign * sinT[t]
                    yr[to + s * u] = br * c - bi * d
                    yi[to + s * u] = br * d + bi * c
                }
            }
            val a = xr; val b = xi
            xr = yr; xi = yi; yr = a; yi = b
            len = m; s *= p
        }
        if (xr !== re) { System.arraycopy(xr, 0, re, 0, n); System.arraycopy(xi, 0, im, 0, n) }
    }
}

/** Windowed-sinc rate converter with random access, for interleaved stereo 16-bit audio. */
class Resampler(from: Int, to: Int) {
    private val g = gcd(from, to)
    private val up = to / g
    private val down = from / g
    private val cutoff = min(1.0, to.toDouble() / from) * 0.95
    private val half = (16 / cutoff).toInt()
    private val table = Array(up) { p ->
        val frac = p.toDouble() / up
        val t = FloatArray(half * 2) { i ->
            val x = i - half + 1 - frac
            val w = 0.5 + 0.5 * cos(PI * x / half)
            (if (abs(x) < 1e-9) cutoff else sin(PI * x * cutoff) / (PI * x) * w).toFloat()
        }
        val sum = t.sum()
        FloatArray(t.size) { t[it] / sum }
    }
    private var block = ShortArray(0)

    fun outFrames(inFrames: Long): Long = inFrames * up / down

    /** Writes [count] output frames starting at [first] as floats in -1..1. */
    fun read(src: ShortBuffer, inFrames: Long, first: Long, count: Int, out: FloatArray) {
        val lo = first * down / up - half + 1
        val hi = (first + count) * down / up + half + 1
        val size = ((hi - lo) * 2).toInt()
        if (block.size < size) block = ShortArray(size) else block.fill(0, 0, size)
        val a = max(lo, 0L); val b = min(hi, inFrames)
        if (b > a) src.duplicate().apply { position((a * 2).toInt()) }.get(block, ((a - lo) * 2).toInt(), ((b - a) * 2).toInt())
        for (n in 0 until count) {
            val pos = (first + n) * down
            val t = table[(pos % up).toInt()]
            var i = ((pos / up - half + 1 - lo) * 2).toInt()
            var l = 0f; var r = 0f
            for (w in t) { l += block[i] * w; r += block[i + 1] * w; i += 2 }
            out[n * 2] = l / 32768f
            out[n * 2 + 1] = r / 32768f
        }
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}

// ---- Transients and beats

private const val HOP = 480
private const val WIN = 1024

/** Onset strength 100 times per second. [mono] fills the array with samples starting at a frame. */
fun onsetEnvelope(frames: Long, mono: (Long, FloatArray) -> Unit): FloatArray {
    val count = (frames / HOP).toInt()
    val fft = Fft(WIN)
    val win = FloatArray(WIN) { (0.5 - 0.5 * cos(2 * PI * it / WIN)).toFloat() }
    val bands = 32
    val edge = IntArray(bands + 1) { max(it + 1, (WIN / 2 * Math.pow(2.0, (it - bands) * 8.0 / bands)).toInt()) }
    var prev = FloatArray(bands); var cur = FloatArray(bands)
    val re = FloatArray(WIN); val im = FloatArray(WIN)
    val env = FloatArray(count)
    for (k in 0 until count) {
        // The jump is largest when a transient has just crossed the window centre
        mono(k.toLong() * HOP - WIN / 2 - 128, re)
        for (i in 0 until WIN) { re[i] *= win[i]; im[i] = 0f }
        fft.forward(re, im)
        var flux = 0f
        for (b in 0 until bands) {
            var e = 0f
            for (i in edge[b] until max(edge[b] + 1, edge[b + 1])) e += re[i] * re[i] + im[i] * im[i]
            cur[b] = ln(1f + 100f * sqrt(e))
            if (k > 0) flux += max(0f, cur[b] - prev[b])
        }
        env[k] = flux / bands
        val t = prev; prev = cur; cur = t
    }
    return env
}

fun pickPeaks(env: FloatArray): List<Peak> {
    val raw = mutableListOf<Pair<Int, Float>>()
    var i = 0
    while (i < env.size) {
        val v = env[i]
        val isMax = (max(0, i - 3)..min(env.lastIndex, i + 3)).all { env[it] < v || it >= i && env[it] == v }
        if (isMax && v > 0.05f) {
            var sum = 0f
            val lo = max(0, i - 15); val hi = min(env.lastIndex, i + 15)
            for (j in lo..hi) sum += env[j]
            if (v > 1.5f * sum / (hi - lo + 1) + 0.03f && (raw.isEmpty() || i - raw.last().first >= 6)) raw += i to v
        }
        i++
    }
    if (raw.isEmpty()) return emptyList()
    val top = raw.map { it.second }.sorted().let { it[((it.size - 1) * 0.95).toInt()] }
    return raw.map { (k, v) -> Peak(k * 10_000L, min(1f, v / top)) }
}

/** Beat grid by dynamic programming over the onset envelope (Ellis 2007). */
fun trackBeats(env: FloatArray): List<Long> {
    if (env.size < 300) return emptyList()
    val mean = env.average().toFloat()
    val sd = sqrt(env.fold(0.0) { a, v -> a + (v - mean) * (v - mean) } / env.size).toFloat()
    if (sd < 1e-4f) return emptyList()
    val o = FloatArray(env.size) { env[it] / sd }
    var period = 50; var best = -1.0
    for (lag in 30..100) {
        var s = 0.0
        for (i in lag until o.size) s += (o[i] - mean / sd) * (o[i - lag] - mean / sd)
        val oct = log2(lag / 50.0)
        s = s / (o.size - lag) * exp(-0.5 * oct * oct / 0.81)
        if (s > best) { best = s; period = lag }
    }
    val score = FloatArray(o.size); val from = IntArray(o.size) { -1 }
    val cost = FloatArray(period * 2 + 1) { if (it == 0) 0f else ln(it.toFloat() / period).let { l -> 100f * l * l } }
    for (t in o.indices) {
        var m = 0f
        for (p in period / 2..period * 2) {
            if (p > t) break
            val v = score[t - p] - cost[p]
            if (v > m) { m = v; from[t] = t - p }
        }
        score[t] = o[t] + m
    }
    var t = (max(0, o.size - period)..o.lastIndex).maxBy { score[it] }
    val beats = mutableListOf<Long>()
    while (t >= 0) { beats += t * 10_000L; t = from[t] }
    return beats.reversed()
}

// ---- Loudness (ITU-R BS.1770-4)

data class Loudness(val lufs: Float, val peakDb: Float)

private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    private var z1 = 0.0; private var z2 = 0.0
    fun run(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

class LoudnessMeter {
    // Coefficients of the standard are defined for exactly 48 kHz, the rate used everywhere here
    private val shelf = Array(2) { Biquad(1.53512485958697, -2.69169618940638, 1.19839281085285, -1.69065929318241, 0.73248077421585) }
    private val high = Array(2) { Biquad(1.0, -2.0, 1.0, -1.99004745483398, 0.99007225036621) }
    private val parts = mutableListOf<Double>()
    private var acc = 0.0; private var n = 0; private var peak = 0f

    fun add(stereo: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            for (c in 0..1) {
                val x = stereo[i * 2 + c]
                if (abs(x) > peak) peak = abs(x)
                val y = high[c].run(shelf[c].run(x.toDouble()))
                acc += y * y
            }
            if (++n == RATE / 10) { parts += acc / n; acc = 0.0; n = 0 }
        }
    }

    fun result(): Loudness {
        if (n > 0 && parts.size < 4) parts += acc / n
        val size = min(4, max(1, parts.size))
        val blocks = parts.windowed(size) { it.average() }
        fun lufs(e: Double) = if (e <= 0) -120.0 else -0.691 + 10 * log10(e)
        val loud = blocks.filter { lufs(it) > -70 }
        val lufs = if (loud.isEmpty()) -120.0 else {
            val gate = lufs(loud.average()) - 10
            lufs(loud.filter { lufs(it) > gate }.average())
        }
        return Loudness(lufs.toFloat(), gainToDb(peak))
    }
}

/**
 * Gains (dB) that bring all sounds to one loudness: the target, or lower when some sound would exceed [ceilingDb] peak on the way.
 * Silent entries return null.
 */
fun levelGains(sounds: List<Loudness>, targetLufs: Float, ceilingDb: Float = -1f): List<Float?> {
    val audible = sounds.filter { it.lufs > -70 }
    val target = audible.minOfOrNull { min(targetLufs, it.lufs + ceilingDb - it.peakDb) } ?: return sounds.map { null }
    return sounds.map { if (it.lufs > -70) target - it.lufs else null }
}

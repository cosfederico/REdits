package com.redits.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class MaskShape(val label: String) { ELLIPSE("Circle"), RECTANGLE("Square"), TRIANGLE("Triangle"), DIAMOND("Diamond"), HEXAGON("Hexagon"), STAR("Star"), HEART("Heart") }

/** What a mask does to the ones before it. */
enum class MaskMode(val label: String) { ADD("Add"), SUBTRACT("Subtract"), INTERSECT("Intersect") }

enum class MaskKind(val label: String) { SHAPE("Shapes"), PATTERN("Patterns"), MEDIA("Media") }

/** Keeps a part of a clip: a shape, unless it has a [pattern] or a [matte]. The place is a fraction of the uncropped picture, lengths are fractions of its short side, so a circle stays round. */
@Serializable
data class Mask(
    val id: String = newId(),
    val shape: MaskShape = MaskShape.ELLIPSE,
    val x: Float = .5f,
    val y: Float = .5f,
    val width: Float = .6f,
    val height: Float = .6f,
    val rotation: Float = 0f,
    /** Width of the soft edge, half of it inside the shape. */
    val feather: Float = 0f,
    /** Roundness of a rectangle, 1 as round as it gets. */
    val corners: Float = 0f,
    val invert: Boolean = false,
    val mode: MaskMode = MaskMode.ADD,
    val pattern: Pattern? = null,
    val matte: Matte? = null,
    /** Where animations and the video of a [matte] start, in the time of the file of the clip, so a cut does not disturb them. */
    val zeroUs: Long = 0,
) {
    val kind: MaskKind get() = if (pattern != null) MaskKind.PATTERN else if (matte != null) MaskKind.MEDIA else MaskKind.SHAPE
    /** Whether it has a place in the picture that can be changed. */
    val free: Boolean get() = matte == null || matte.from == MatteFrom.MEDIA

    val size: Float get() = sqrt(width * height)

    /** Larger or smaller in the same proportions. */
    fun scaled(by: Float): Mask {
        val k = by.coerceIn(MIN_MASK / min(width, height), MAX_MASK / maxOf(width, height))
        return copy(width = width * k, height = height * k)
    }
}

const val MIN_MASK = .02f
const val MAX_MASK = 3f
/** Most corners an outline has; the shader has room for as many. */
const val MASK_POINTS = 96

private fun ring(n: Int, f: (Double) -> Pair<Double, Double>) = List(n) { f(2 * PI * it / n) }

/** Corners of the shape around its centre as x, y, x, y..., before it is turned. */
fun Mask.outline(): FloatArray {
    val raw = when (shape) {
        MaskShape.ELLIPSE -> ring(MASK_POINTS) { cos(it) to sin(it) }
        MaskShape.RECTANGLE -> {
            val r = corners * min(width, height) / 2.0
            val a = width / 2 - r; val b = height / 2 - r
            // A quarter circle for every corner
            if (r <= 0) listOf(-a to -b, a to -b, a to b, -a to b)
            else (0..3).flatMap { q -> (0..12).map { i -> (PI / 2 * (q + i / 12.0)).let { t -> (if (q == 0 || q == 3) a else -a) + r * cos(t) to (if (q < 2) b else -b) + r * sin(t) } } }
        }
        MaskShape.TRIANGLE -> listOf(0.0 to 0.0, 1.0 to 1.0, -1.0 to 1.0)
        MaskShape.DIAMOND -> ring(4) { cos(it) to sin(it) }
        MaskShape.HEXAGON -> ring(6) { cos(it) to sin(it) }
        MaskShape.STAR -> List(10) { i -> (if (i % 2 == 0) 1.0 else .4).let { r -> r * sin(PI * i / 5) to -r * cos(PI * i / 5) } }
        MaskShape.HEART -> ring(64) { 16 * sin(it).pow(3) to -(13 * cos(it) - 5 * cos(2 * it) - 2 * cos(3 * it) - cos(4 * it)) }
    }
    // Every shape fills its box
    val l = raw.minOf { it.first }; val t = raw.minOf { it.second }
    val w = raw.maxOf { it.first } - l; val h = raw.maxOf { it.second } - t
    return FloatArray(raw.size * 2) { i -> raw[i / 2].let { (x, y) -> if (i % 2 == 0) ((x - l) / w - .5) * width else ((y - t) / h - .5) * height }.toFloat() }
}

/** Moves a mask to an earlier (-1) or later (1) place. */
fun List<Mask>.moved(id: String, by: Int): List<Mask> {
    val i = indexOfFirst { it.id == id }
    return if (i < 0 || i + by !in indices) this else toMutableList().apply { add(i + by, removeAt(i)) }
}

/** Adds [m] on top. What fills the whole picture goes below the shapes, so they cut into it and not the other way round. */
fun List<Mask>.with(m: Mask): List<Mask> {
    val i = if (m.kind == MaskKind.SHAPE) -1 else indexOfFirst { it.kind == MaskKind.SHAPE }
    return if (i < 0) this + m else take(i) + m + drop(i)
}

fun List<Mask>.shifted(by: Long): List<Mask> = if (by == 0L) this else map { it.copy(zeroUs = it.zeroUs + by) }

// ---- Patterns, which fill the whole picture

/** What a pattern does by itself. The number that goes with it is its speed per second. */
enum class PatternMove(val label: String, val start: Float, val most: Float) {
    ROTATE("Rotate", 30f, 360f), SLIDE("Pan sideways", .1f, 1f), CLIMB("Pan up", .1f, 1f), GROW("Grow", .5f, 4f), PULSE("Pulse", .5f, 4f), EVOLVE("Evolve", .3f, 3f);
    /** Whether it can run backwards. */
    val both: Boolean get() = this != PULSE && this != EVOLVE
}

private val FLAT = setOf(PatternMove.ROTATE, PatternMove.SLIDE, PatternMove.CLIMB, PatternMove.PULSE, PatternMove.EVOLVE)

/** In the order of the shader. [count] and [bend] are the names of those sliders where a pattern has them. */
enum class PatternKind(val label: String, val moves: Set<PatternMove> = FLAT, val count: String? = null, val bend: String? = null) {
    SUNBURST("Sunburst", setOf(PatternMove.ROTATE, PatternMove.PULSE, PatternMove.EVOLVE), "Rays", "Twist"),
    SPIRAL("Spiral", FLAT - PatternMove.SLIDE - PatternMove.CLIMB + PatternMove.GROW, "Arms"),
    RINGS("Rings", setOf(PatternMove.GROW, PatternMove.PULSE, PatternMove.EVOLVE)),
    STRIPES("Stripes", FLAT - PatternMove.CLIMB), WAVES("Waves", bend = "Height"), ZIGZAG("Zigzag", bend = "Height"),
    CHECKER("Checkerboard"), DOTS("Dots"), HALFTONE("Halftone", bend = "Fade"), HONEYCOMB("Honeycomb"), TRIANGLES("Triangles"), BRICKS("Bricks"), PIXELS("Pixels"), CLOUDS("Clouds");

    /** Whether its parts are set by [count] alone. */
    val sized: Boolean get() = this != SUNBURST
    /** Whether single parts can differ from each other. The last two are random anyway. */
    val varied: Boolean get() = this != PIXELS && this != CLOUDS
}

/** Repeats over the whole picture. Place, size, rotation and soft edges are those of its [Mask]. */
@Serializable
data class Pattern(
    val kind: PatternKind,
    val count: Float = 12f,
    /** How much of the picture shows, 0 nothing and 1 everything. */
    val cover: Float = .5f,
    val bend: Float = 0f,
    /** How much parts differ in thickness. */
    val vary: Float = 0f,
    /** Turns the random parts into others, the same again at every whole number. */
    val phase: Float = 0f,
    /** Moves rings outwards, by one for every whole number. */
    val shift: Float = 0f,
    val moves: Map<PatternMove, Float> = emptyMap(),
)

const val MAX_COUNT = 60f

/** [m] as a pattern of this kind with its usual look. */
fun PatternKind.on(m: Mask): Mask {
    fun of(size: Float, feather: Float = 0f, p: Pattern = Pattern(this)) = m.copy(pattern = p, matte = null, width = size, height = size, rotation = 0f, feather = feather)
    return when (this) {
        PatternKind.SUNBURST -> of(1f)
        PatternKind.SPIRAL -> of(.4f, p = Pattern(this, count = 3f))
        PatternKind.RINGS, PatternKind.CHECKER, PatternKind.TRIANGLES -> of(.2f)
        PatternKind.STRIPES -> of(.15f)
        PatternKind.WAVES, PatternKind.ZIGZAG -> of(.18f, p = Pattern(this, bend = .5f))
        PatternKind.DOTS -> of(.15f)
        PatternKind.HALFTONE -> of(.08f, p = Pattern(this, bend = 1f))
        PatternKind.HONEYCOMB -> of(.2f, p = Pattern(this, cover = .85f))
        PatternKind.BRICKS -> of(.14f, p = Pattern(this, cover = .85f))
        PatternKind.PIXELS -> of(.07f)
        PatternKind.CLOUDS -> of(.4f, .2f)
    }
}

/** The mask as its animations leave it at [us] of the file. */
fun Mask.playing(us: Long): Mask {
    val p = pattern?.takeIf { it.moves.isNotEmpty() } ?: return this
    val t = (us - zeroUs) / 1e6
    fun of(m: PatternMove): Double = if (m in p.kind.moves) (p.moves[m] ?: 0f) * t else 0.0
    val turn = rotation + of(PatternMove.ROTATE)
    // Stripes look the same all along, so they always move across
    val across = if (p.kind == PatternKind.STRIPES) turn * PI / 180 else 0.0
    return copy(
        rotation = Math.IEEEremainder(turn, 360.0).toFloat(), x = (x + of(PatternMove.SLIDE) * cos(across)).toFloat(), y = (y - of(PatternMove.CLIMB) + of(PatternMove.SLIDE) * sin(across)).toFloat(),
        pattern = p.copy(cover = (p.cover * (.55 + .45 * cos(2 * PI * of(PatternMove.PULSE)))).toFloat(), phase = (p.phase + of(PatternMove.EVOLVE)).toFloat(), shift = (p.shift + of(PatternMove.GROW)).toFloat(), moves = emptyMap()),
    )
}

// ---- Mattes: pictures that say how much of a clip shows

enum class MatteFrom { SELF, MEDIA, TRACK }

/** In the order of the shader. */
enum class Channel(val label: String) { LUMA("Brightness"), RED("Red"), GREEN("Green"), BLUE("Blue"), ALPHA("Opacity"), COLOR("Color") }

/** Uses the clip itself, another file or a video track as the mask. The soft edge of the [Mask] says how gradual it is. */
@Serializable
data class Matte(
    val from: MatteFrom = MatteFrom.SELF,
    val mediaId: String? = null,
    val track: String? = null,
    val channel: Channel = Channel.LUMA,
    /** What [Channel.COLOR] looks for. */
    val color: Int = 0xFF00B140.toInt(),
    /** The value that is half visible, or how far a color may be off. */
    val level: Float = .5f,
)

/** The mask with another channel. A color usually is the background that has to go, the others take the picture as it is. */
fun Mask.through(c: Channel): Mask {
    val m = matte ?: return this
    return if (m.channel == c) this else if (c == Channel.COLOR) copy(matte = m.copy(channel = c, level = .15f), feather = .1f, invert = m.from == MatteFrom.SELF)
    else if (m.channel == Channel.COLOR) copy(matte = m.copy(channel = c, level = .5f), feather = 1f, invert = false) else copy(matte = m.copy(channel = c))
}

/** Time in a file of [lengthUs] that starts over whenever it ends. */
fun Mask.loop(us: Long, lengthUs: Long): Long = Math.floorMod(us - zeroUs, lengthUs.coerceAtLeast(1))

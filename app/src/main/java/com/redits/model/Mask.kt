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

/** Keeps a part of a clip. The place is a fraction of the uncropped picture, lengths are fractions of its short side, so a circle stays round. */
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
) {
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

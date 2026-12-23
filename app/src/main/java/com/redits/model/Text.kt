package com.redits.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** A text of its own, free to overlap anything. Its words carry no times; [caption] deals them out. */
@Serializable
data class TextLayer(
    val id: String = newId(),
    val startUs: Long,
    val endUs: Long,
    val words: List<Word>,
    val style: CaptionStyle = CaptionStyle(size = 110f, y = 0.5f, reveal = Reveal.ALL),
    /** Time from one word to the next when they are revealed one by one. */
    val wordMs: Int = 250,
) {
    val text: String get() = words.withIndex().joinToString("") { (i, w) -> (if (i == 0) "" else if (w.breaks > 0) "\n".repeat(w.breaks) else " ") + w.text }

    /** The same text as a caption, which is what gets laid out and painted. All words are there before the end. */
    val caption: Caption get() {
        val step = min(wordMs * 1000L, (endUs - startUs) / max(1, words.size))
        return Caption(id, startUs, endUs, words.mapIndexed { i, w -> w.copy(startUs = startUs + i * step, endUs = startUs + (i + 1) * step) })
    }

    /** Lines are only limited by what was typed. */
    val track: CaptionTrack get() = CaptionTrack(style.copy(maxLines = Int.MAX_VALUE), items = listOf(caption))
}

/** Words of a typed text with the number of line breaks before each. */
fun tokens(text: String): List<Pair<String, Int>> = Regex("\\S+").findAll(text).toList().let { all ->
    all.mapIndexed { i, m -> m.value to if (i == 0) 0 else text.substring(all[i - 1].range.last + 1, m.range.first).count { it == '\n' } }
}

/** Applies typed text; words that are still there keep their style. */
fun TextLayer.retext(text: String): TextLayer {
    val new = tokens(text)
    return copy(words = caption.retext(text).words.mapIndexed { i, w -> w.copy(startUs = 0, endUs = 0, breaks = new[i].second) })
}

fun TextLayer.restyle(wordId: String?, f: (CaptionStyle) -> CaptionStyle): TextLayer =
    if (wordId == null) copy(style = f(style), words = words.map { w -> w.copy(style = w.style?.let(f)) })
    else copy(words = words.map { w -> if (w.id == wordId) w.copy(style = f(w.style ?: style)) else w })

fun Project.text(id: String, f: (TextLayer) -> TextLayer): Project = copy(texts = texts.map { if (it.id == id) f(it) else it })

private fun TextLayer.meets(o: TextLayer) = startUs < o.endUs && o.startUs < endUs

/** Timeline row of every text. Rows further up are further in front, and texts that share a time never share a row. */
fun textRows(texts: List<TextLayer>): Map<String, Int> {
    val rows = HashMap<String, Int>()
    for (i in texts.indices.reversed())
        rows[texts[i].id] = (i + 1..texts.lastIndex).filter { texts[it].meets(texts[i]) }.maxOfOrNull { rows.getValue(texts[it].id) + 1 } ?: 0
    return rows
}

/** Moves a text in front of ([by] 1) or behind (-1) the next one it overlaps in time. Same list when there is none. */
fun List<TextLayer>.reorder(id: String, by: Int): List<TextLayer> {
    val i = indexOfFirst { it.id == id }
    val to = generateSequence(i + by) { it + by }.takeWhile { it in indices }.firstOrNull { this[it].meets(this[i]) } ?: return this
    return toMutableList().apply { add(to, removeAt(i)) }
}

/** The first half does not leave and the second one does not come in again, so the cut is invisible. */
fun Project.splitText(id: String, us: Long): Project {
    val t = texts.find { it.id == id } ?: return this
    if (us - t.startUs < frameUs * 9 / 10 || t.endUs - us < frameUs * 9 / 10) return this
    return copy(texts = texts.flatMap {
        if (it.id != id) listOf(it)
        else listOf(t.copy(endUs = us, style = t.style.copy(leave = Motion.NONE)), t.copy(id = newId(), startUs = us, style = t.style.copy(enter = Motion.NONE, reveal = Reveal.ALL)))
    })
}

/** Where an animated text is: moved by [dx], [dy] in the pixels of [CaptionStyle], around its own centre. */
data class Pose(val alpha: Float = 1f, val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f, val turn: Float = 0f)

val CaptionStyle.moves: Boolean get() = enter != Motion.NONE || leave != Motion.NONE || idle != Idle.NONE

/** Animation [us] after the start of a text that lasts [length]. In and out shrink together when they do not both fit. */
fun CaptionStyle.pose(us: Long, length: Long): Pose {
    if (!moves) return Pose()
    val a = if (enter == Motion.NONE) 0.0 else enterMs * 1000.0
    val b = if (leave == Motion.NONE) 0.0 else leaveMs * 1000.0
    val fit = if (a + b > length) length / (a + b) else 1.0
    val s = us / 1e6
    var p = when (idle) {
        Idle.NONE -> Pose()
        Idle.PULSE -> Pose(scale = 1 + .06f * sin(s * 2 * PI).toFloat())
        Idle.FLOAT -> Pose(dy = 14 * sin(s * PI).toFloat())
        Idle.SWING -> Pose(turn = 4 * sin(s * 2 * PI).toFloat())
        Idle.SPIN -> Pose(turn = (s * 90 % 360).toFloat())
    }
    /** [k] goes from 0 (gone) to 1 (in place). */
    fun mix(m: Motion, k: Double, out: Float) {
        val far = (1 - k).pow(3).toFloat()
        val fade = p.copy(alpha = p.alpha * min(1.0, k * 1.6).toFloat())
        p = when (m) {
            Motion.NONE -> p
            Motion.FADE -> p.copy(alpha = p.alpha * k.toFloat())
            Motion.UP -> fade.copy(dy = p.dy + SLIDE * far * out)
            Motion.DOWN -> fade.copy(dy = p.dy - SLIDE * far * out)
            Motion.LEFT -> fade.copy(dx = p.dx + SLIDE * far * out)
            Motion.RIGHT -> fade.copy(dx = p.dx - SLIDE * far * out)
            Motion.GROW -> fade.copy(scale = p.scale * (1 - .6f * far * out))
            Motion.SHRINK -> fade.copy(scale = p.scale * (1 + .6f * far * out))
            Motion.SPIN -> fade.copy(scale = p.scale * (1 - .6f * far), turn = p.turn - 120 * far * out)
        }
    }
    if (a > 0 && us < a * fit) mix(enter, us / (a * fit), 1f)
    if (b > 0 && length - us < b * fit) mix(leave, (length - us) / (b * fit), -1f)
    return p
}

private const val SLIDE = 180f

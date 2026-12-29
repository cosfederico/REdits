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
    override val startUs: Long,
    override val endUs: Long,
    val words: List<Word>,
    val style: CaptionStyle = CaptionStyle(size = 110f, y = 0.5f, reveal = Reveal.ALL),
    /** Time from one word to the next when they are revealed one by one. */
    val wordMs: Int = 250,
    val hidden: Boolean = false,
    /** In front of the captions. In [Project.texts] these come last. */
    val above: Boolean = false,
    /** Highest row it may take, so that a copy stays in the one of its original. */
    val row: Int = 0,
    /** Counted from the start of the text. */
    override val keys: Map<String, List<Key>> = emptyMap(),
) : Keyed<TextLayer> {
    override val originUs: Long get() = startUs
    override val dials: List<Dial<TextLayer>> get() = textDials
    override fun with(keys: Map<String, List<Key>>) = copy(keys = keys)

    /** Starts at [us] instead, and the keyframes stay where they are on the timeline. */
    fun from(us: Long) = copy(startUs = us, keys = keys.shifted(startUs - us))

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
fun TextLayer.retext(text: String, cursor: Int = text.length): TextLayer {
    val new = tokens(text)
    return copy(words = caption.retext(text, cursor).words.mapIndexed { i, w -> w.copy(startUs = 0, endUs = 0, breaks = new[i].second) })
}

fun TextLayer.restyle(chosen: Set<String>, f: (CaptionStyle) -> CaptionStyle): TextLayer =
    if (chosen.isEmpty()) f(style).let { copy(style = it, words = words.follow({ style }, { _ -> it })) } else copy(words = words.restyle(chosen, { style }, f))

fun Project.text(id: String, f: (TextLayer) -> TextLayer): Project = copy(texts = texts.map { if (it.id == id) f(it) else it })

private fun TextLayer.meets(o: TextLayer) = startUs < o.endUs && o.startUs < endUs

/**
 * Timeline row of every text. Rows further up are further in front, and texts that share a time never share a row, nor do those
 * in front of the captions and those behind.
 */
fun textRows(texts: List<TextLayer>): Map<String, Int> {
    val rows = HashMap<String, Int>()
    var over = 0
    for (i in texts.indices.reversed()) {
        val row = max(texts[i].row, (i + 1..texts.lastIndex).filter { texts[it].meets(texts[i]) }.maxOfOrNull { rows.getValue(texts[it].id) + 1 } ?: 0)
        rows[texts[i].id] = if (texts[i].above) row.also { over = max(over, it + 1) } else max(row, over)
    }
    return rows.packed()
}

/** The same order of rows without empty ones. */
fun Map<String, Int>.packed(): Map<String, Int> = values.distinct().sorted().let { used -> mapValues { used.indexOf(it.value) } }

/** Hides a whole row of texts, or shows it when nothing in it is visible. */
fun Project.toggleTexts(row: Int): Project {
    val ids = textRows(texts).filterValues { it == row }.keys
    val hide = texts.any { it.id in ids && !it.hidden }
    return copy(texts = texts.map { if (it.id in ids) it.copy(hidden = hide) else it })
}

/** Mutes a whole row of songs, or unmutes it when all of them are silent. */
fun Project.toggleLane(lane: Int): Project {
    val ids = lanes(audio).filterValues { it == lane }.keys
    val mute = audio.any { it.id in ids && !it.muted }
    return copy(audio = audio.map { if (it.id in ids) it.copy(muted = mute) else it })
}

/** Moves a text in front of ([by] 1) or behind (-1) the captions or the next text it overlaps in time. Same project when there is none. */
fun Project.reorder(id: String, by: Int): Project {
    // The captions are the null among the texts
    val l = texts.filter { !it.above } + null + texts.filter { it.above }
    val i = l.indexOfFirst { it?.id == id }
    val t = l.getOrNull(i) ?: return this
    val to = generateSequence(i + by) { it + by }.takeWhile { it in l.indices }.firstOrNull { l[it]?.meets(t) ?: captions.items.isNotEmpty() } ?: return this
    val new = l.toMutableList().apply { add(to, removeAt(i)) }
    return copy(texts = new.mapIndexedNotNull { k, x -> x?.copy(above = k > new.indexOf(null), row = if (x.id == id) 0 else x.row) })
}

/** The first half does not leave and the second one does not come in again, so the cut is invisible. */
fun Project.splitText(id: String, us: Long): Project {
    val t = texts.find { it.id == id } ?: return this
    if (us - t.startUs < frameUs * 9 / 10 || t.endUs - us < frameUs * 9 / 10) return this
    return copy(texts = texts.flatMap {
        if (it.id != id) listOf(it)
        else listOf(t.copy(endUs = us, style = t.style.copy(leave = Motion.NONE)), t.from(us).copy(id = newId(), style = t.style.copy(enter = Motion.NONE, reveal = Reveal.ALL)))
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

// ---- What is shown of a text; the text itself stays as it was typed

private const val MARKS = ".,;:!?…\"“”„‟«»‹›()[]{}¿¡‘‚—–-。，、！？；：「」『』（）【】·،؛؟।"

/** Leaves out punctuation, but not what holds a word or a number together, as in it's, well-known, 3.5 or 10:30. */
fun String.withoutPunctuation(): String {
    val quoted = length > 2 && first() == '\'' && last() == '\''
    val t = if (quoted) substring(1, length - 1) else this
    return t.filterIndexed { i, c ->
        val before = t.getOrNull(i - 1)?.isLetterOrDigit() == true
        c !in MARKS || before && t.getOrNull(i + 1)?.isLetterOrDigit() == true || c in "-." && !before && t.getOrNull(i + 1)?.isDigit() == true
    }
}

private fun String.capitalized(): String = indexOfFirst(Char::isLetter).let { if (it < 0) this else substring(0, it) + substring(it, it + 1).uppercase() + substring(it + 1) }

private val String.endsSentence get() = trimEnd('"', '”', '»', '\'', '’', ')').lastOrNull()?.let { it in ".!?…。！？" } == true

/** Every word as [style] wants it. Words of nothing but hidden punctuation come out empty. */
fun Caption.shown(censor: Boolean = false, style: (Word) -> CaptionStyle): List<String> = words.map { it.text }.let { if (censor) it.censored() else it }.mapIndexed { i, word ->
    val s = style(words[i])
    val t = when (s.capitals) {
        Letters.AS_TYPED -> word
        Letters.UPPER -> word.uppercase()
        Letters.LOWER -> word.lowercase()
        Letters.SENTENCE -> if (i == 0 || words[i - 1].text.endsSentence) word.capitalized() else word
    }
    if (s.hidePunctuation) t.withoutPunctuation() else t
}

// ---- Swear words

/** English, Italian, Spanish, French, German and Portuguese. A ~ stands for any further letters. */
private val rude = Regex(
    listOf(
        "(mother)?fuck~", "(bull|horse|dip)?shit(?!ake)~", "bitch~", "assholes?", "arseholes?", "cunts?", "dick(head)?s?", "cocks?", "cocksuck~", "puss(y|ies)", "whores?", "sluts?", "nigg(a|er)s?", "fag(got)?s?", "wank~", "twats?", "goddamn~",
        "(in)?cazz(?!uol)~", "stronz~", "merd~", "(vaf)?fancul~", "cul[oi]", "incul(?!c)~", "coglion~", "minchi~", "puttan~", "troi[ae]", "mignott~", "zoccol[ae]", "bastard~", "fig(a|he)", "fott~", "froci~", "ricchion~", "porcodd?io", "diocane", "dioporco", "pompin[oi]",
        "mierd~", "put[aeo]s?", "hijoputas?", "gilipollas", "joder", "jodid[oa]s?", "coño", "cabr[oó]n(es)?", "pendej[oa]s?", "chinga~", "cojon~", "maric[oó]n(es)?",
        "putain~", "connard~", "connasse~", "salope~", "encul~", "niqu(e|er|é)", "couilles?", "foutre",
        "schei(ß|ss)~", "fick(?!le)~", "arschl[oö]ch~", "hurensohn", "hurens[oö]hne", "huren?", "fotzen?", "wichs~", "schlampen?",
        "porra", "caralh~", "foda~", "foder", "buceta", "viados?",
    ).joinToString("|").replace("~", "\\p{L}*"), RegexOption.IGNORE_CASE,
)

/** Harmless words that are not when they follow one another. */
// shortcut: not found when a caption ends between the two, look at the whole track if that turns out to matter
private val rudePairs = setOf("porco dio", "dio porco", "dio cane", "dio bestia", "dio maiale", "porca madonna", "madonna troia", "porca troia")
private val run = Regex("\\p{L}+")

/** Swear words with only their first letter left. Every word keeps its length. */
fun List<String>.censored(): List<String> {
    fun letters(i: Int) = getOrNull(i)?.lowercase()?.filter(Char::isLetter)
    val pairs = indices.filter { "${letters(it)} ${letters(it + 1)}" in rudePairs }.flatMap { listOf(it, it + 1) }.toSet()
    return mapIndexed { i, w -> run.replace(w) { m -> if (i in pairs || rude.matches(m.value)) m.value.take(1) + "*".repeat(m.value.length - 1) else m.value } }
}

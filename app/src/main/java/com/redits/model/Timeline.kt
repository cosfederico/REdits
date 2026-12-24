package com.redits.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class MarkerKind { CUT, SCENE, BEAT }
data class Marker(val us: Long, val kind: MarkerKind)

const val MIN_CAPTION_US = 80_000L

// ---- Clips

fun Project.clipStart(index: Int): Long = clips.take(index).sumOf { it.durationUs }

fun Project.clipIndexAt(us: Long): Int {
    var start = 0L
    clips.forEachIndexed { i, c ->
        start += c.durationUs
        if (us < start) return i
    }
    return clips.lastIndex
}

fun Project.splitClip(us: Long): Project {
    val i = clipIndexAt(us)
    val c = clips.getOrNull(i) ?: return this
    val at = c.inUs + us - clipStart(i)
    if (at - c.inUs < frameUs * 9 / 10 || c.outUs - at < frameUs * 9 / 10) return this
    return copy(clips = clips.toMutableList().apply {
        this[i] = c.copy(outUs = at, fadeOutUs = 0)
        add(i + 1, c.copy(id = newId(), inUs = at, fadeInUs = 0))
    })
}

fun Project.splitAudio(id: String, us: Long): Project {
    val a = audio.find { it.id == id } ?: return this
    if (us - a.startUs < frameUs * 9 / 10 || a.endUs - us < frameUs * 9 / 10) return this
    val at = a.inUs + us - a.startUs
    return copy(audio = audio.flatMap {
        if (it.id == id) listOf(a.copy(outUs = at, fadeOutUs = 0), a.copy(id = newId(), startUs = us, inUs = at, fadeInUs = 0)) else listOf(it)
    })
}

/** Cuts everything under [us]. A caption is cut at the nearest word, so its words still appear when they did. */
fun Project.splitAll(us: Long): Project {
    var p = splitClip(us)
    audio.forEach { p = p.splitAudio(it.id, us) }
    texts.forEach { p = p.splitText(it.id, us) }
    overlays.forEach { t -> t.clips.forEach { p = p.splitOverlay(it.id, us) } }
    val c = captions.items.find { us > it.startUs && us < it.endUs } ?: return p
    val word = (1..c.words.lastIndex).minByOrNull { abs(c.wordStart(it) - us) } ?: return p
    return p.copy(captions = p.captions.split(c.id, word))
}

/** Replaces the clips of the main video and, when [follow] is set, keeps every caption on the footage it was spoken over. */
fun Project.withClips(new: List<Clip>, follow: Boolean, media: Map<String, Media> = emptyMap()): Project = copy(clips = new).let { if (follow) following(it, media) else it }

// ---- Audio

/** Moves a song or a video under a fixed cut: the in/out points stay on the timeline, what is heard or seen changes. */
fun AudioClip.slide(deltaUs: Long, mediaUs: Long): AudioClip = slip(deltaUs, mediaUs).let { copy(inUs = inUs + it, outUs = outUs + it) }
fun Clip.slide(deltaUs: Long, mediaUs: Long): Clip = slip(deltaUs, mediaUs).let { copy(inUs = inUs + it, outUs = outUs + it) }

/** How far the audible part can really move in a file of [mediaUs]. */
private fun Sound.slip(deltaUs: Long, mediaUs: Long): Long = deltaUs.coerceIn(-inUs, (mediaUs - outUs).coerceAtLeast(-inUs))

/** Speed in whole percent, which keeps preview, export and markers on exactly the same samples. */
val Sound.percent: Int get() = (speed * 100).roundToInt().coerceIn(MIN_SPEED, MAX_SPEED)
const val MIN_SPEED = 50
const val MAX_SPEED = 200

/** Place in the file of a moment in played time, and back. */
fun Sound.toFile(us: Long): Long = us * percent / 100
fun Sound.fromFile(us: Long): Long = us * 100 / percent

/** What of the file is heard. */
val Sound.heard: Span get() = Span(toFile(inUs), toFile(outUs))

/**
 * Changes the speed from the start of the item, which keeps its place in the song. With [keep] it also keeps its end, unless
 * the song runs out before; otherwise the item gets longer or shorter so that the same part is heard.
 */
fun AudioClip.at(speed: Float, mediaUs: Long, keep: Boolean): AudioClip {
    val new = copy(speed = speed)
    val a = new.fromFile(toFile(inUs))
    val b = if (keep) a + durationUs else new.fromFile(toFile(outUs))
    val end = min(b, new.fromFile(mediaUs))
    return if (end <= a) this else new.copy(inUs = a, outUs = end)
}

/** Volume of a sound [us] after its start: equal-power fades, squeezed together when they do not both fit. */
class Fade(private val length: Double, fadeIn: Double, fadeOut: Double) {
    private val fit = if (fadeIn + fadeOut > length) length / (fadeIn + fadeOut) else 1.0
    private val head = fadeIn * fit
    private val tail = fadeOut * fit
    val none = head <= 0 && tail <= 0

    fun at(t: Double): Float {
        val a = if (t < head) t / head else 1.0
        val b = if (t > length - tail) (length - t) / tail else 1.0
        return (sin(a.coerceIn(0.0, 1.0) * PI / 2) * sin(b.coerceIn(0.0, 1.0) * PI / 2)).toFloat()
    }
}

/** Adds a span and joins the ones that touch. */
fun List<Span>.with(s: Span): List<Span> = (this + s).sortedBy { it.from }.fold(emptyList()) { out, n ->
    val l = out.lastOrNull()
    if (l != null && n.from <= l.to) out.dropLast(1) + Span(l.from, maxOf(l.to, n.to)) else out + n
}

/** Parts of [s] not covered yet. Slivers below 10 ms do not count. */
fun List<Span>.missing(s: Span): List<Span> = fold(listOf(s)) { left, c ->
    left.flatMap { listOf(Span(it.from, minOf(it.to, c.from)), Span(maxOf(it.from, c.to), it.to)) }
}.filter { it.to - it.from > 10_000 }

/** Lane of each audio clip so overlapping ones stack. */
fun lanes(audio: List<AudioClip>): Map<String, Int> {
    val ends = mutableListOf<Long>()
    return audio.sortedBy { it.startUs }.associate { a ->
        val lane = generateSequence(a.row) { it + 1 }.first { (ends.getOrNull(it) ?: 0L) <= a.startUs }
        while (ends.size <= lane) ends += 0L
        ends[lane] = a.endUs
        a.id to lane
    }.packed()
}

// ---- Copies

/** First moment from [us] on where [length] fits between the items of a row. */
fun List<Span>.gap(us: Long, length: Long): Long = sortedBy { it.from }.fold(us) { at, s -> if (s.to > at && s.from < at + length) s.to else at }

/** Puts a copy behind [t] in its row, at the first place where it fits. Both keep to that row from then on. */
fun Project.duplicate(t: TextLayer): Pair<Project, TextLayer> {
    val rows = textRows(texts)
    val length = t.endUs - t.startUs
    val at = texts.filter { rows[it.id] == rows[t.id] }.map { it.span }.gap(t.endUs, length)
    val own = t.copy(row = rows.getValue(t.id))
    val new = own.copy(id = newId(), startUs = at, endUs = at + length)
    return copy(texts = texts.flatMap { if (it.id == t.id) listOf(own, new) else listOf(it) }) to new
}

fun Project.duplicate(a: AudioClip): Pair<Project, AudioClip> {
    val lanes = lanes(audio)
    val at = audio.filter { lanes[it.id] == lanes[a.id] }.map { it.span }.gap(a.endUs, a.durationUs)
    val own = a.copy(row = lanes.getValue(a.id))
    val new = own.copy(id = newId(), startUs = at)
    return copy(audio = audio.map { if (it.id == a.id) own else it } + new) to new
}

/** Null when it would only fit past the end of the video. */
fun Project.duplicate(c: Caption): Pair<Project, Caption>? {
    val at = captions.items.map { it.span }.gap(c.endUs, c.endUs - c.startUs)
    val new = c.shift(at - c.startUs).let { n -> n.copy(id = newId(), words = n.words.map { it.copy(id = newId()) }) }
    return if (soundUs > 0 && new.endUs > soundUs) null else copy(captions = captions.copy(items = (captions.items + new).sortedBy { it.startUs })) to new
}

// ---- Markers

fun AudioClip.beatTimes(media: Media): List<Long> = when (markers) {
    MarkerMode.OFF -> emptyList()
    MarkerMode.BEATS -> media.beats
    MarkerMode.PEAKS -> media.peaks.orEmpty().filter { it.strength >= 1f - sensitivity }.map { it.us }
}.map(::fromFile).filter { it in inUs until outUs }.map { it - inUs + startUs }

fun Project.markers(media: Map<String, Media>, to: SnapTo = snap): List<Marker> = buildList {
    var start = 0L
    clips.forEach { c ->
        if (to.cuts) add(Marker(start, MarkerKind.CUT))
        if (to.scenes) media[c.mediaId]?.scenes?.forEach {
            if (it > c.inUs && it < c.outUs) add(Marker(start + it - c.inUs, MarkerKind.SCENE))
        }
        start += c.durationUs
    }
    if (to.cuts && clips.isNotEmpty()) add(Marker(start, MarkerKind.CUT))
    overlays.forEach { t -> t.clips.forEach { c ->
        if (to.cuts) { add(Marker(c.startUs, MarkerKind.CUT)); add(Marker(c.endUs, MarkerKind.CUT)) }
        if (to.scenes) media[c.mediaId]?.scenes?.forEach { if (it > c.inUs && it < c.outUs) add(Marker(c.startUs + it - c.inUs, MarkerKind.SCENE)) }
    } }
    if (to.beats) audio.forEach { a -> media[a.mediaId]?.let { m -> a.beatTimes(m).forEach { add(Marker(it, MarkerKind.BEAT)) } } }
}.sortedBy { it.us }

/** Closest marker within [range], or null. */
fun List<Marker>.nearest(us: Long, range: Long): Marker? {
    var i = binarySearchBy(us) { it.us }
    if (i >= 0) return this[i]
    i = -i - 1
    return listOfNotNull(getOrNull(i - 1), getOrNull(i)).filter { abs(it.us - us) <= range }.minByOrNull { abs(it.us - us) }
}

/** [nearest] for something that moves freely: between crowded markers half of the way stays without pull. */
fun List<Marker>.pull(us: Long, range: Long): Marker? {
    val i = binarySearchBy(us) { it.us }
    if (i >= 0) return this[i]
    val a = getOrNull(-i - 2); val b = getOrNull(-i - 1)
    return nearest(us, if (a != null && b != null) minOf(range, (b.us - a.us) / 4) else range)
}

/** Moving by [shift] puts something exactly on the marker [at]. */
data class Fit(val shift: Long, val at: Long)

/** Smallest move within [range] that brings one of [points] onto a marker. */
fun List<Marker>.align(points: List<Long>, range: Long): Fit? =
    points.mapNotNull { p -> nearest(p, range)?.let { Fit(it.us - p, it.us) } }.minByOrNull { abs(it.shift) }

// ---- Snapping on demand

/** An edge that can snap: where it looks, and what it would take. */
data class Edge(val area: LongRange, val at: Long?)

private fun List<Marker>.edge(us: Long, range: Long, lo: Long, hi: Long): Edge? {
    val area = maxOf(us - range, lo)..minOf(us + range, hi)
    return if (area.isEmpty()) null else Edge(area, filter { it.us in area }.minByOrNull { abs(it.us - us) }?.us)
}

/**
 * Snaps both ends of the items of a row, or of the one numbered [only]. They stay in their [room] and at least [min] long and do
 * not get over each other. Ends that touch go together when both may move.
 */
fun List<Marker>.snapRow(row: List<Span>, range: Long, min: Long, only: Int? = null, room: (Int) -> LongRange = { 0L..Long.MAX_VALUE }): Pair<List<Span>, List<Edge>> {
    val out = row.toMutableList()
    val edges = mutableListOf<Edge>()
    fun look(us: Long, lo: Long, hi: Long) = edge(us, range, lo, hi)?.also { edges += it }?.at ?: us
    fun joined(i: Int) = only == null && i in 1..row.lastIndex && row[i].from - row[i - 1].to <= min
    row.forEachIndexed { i, s ->
        if (only != null && i != only) return@forEachIndexed
        val before = out.getOrNull(i - 1)?.to ?: 0L
        val from = if (!joined(i)) look(s.from, maxOf(before, room(i).first), s.to - min) else if (before == row[i - 1].to) s.from else maxOf(before, room(i).first)
        val limit = if (i == row.lastIndex) Long.MAX_VALUE else if (joined(i + 1)) row[i + 1].to - min else row[i + 1].from
        out[i] = Span(from, look(s.to, from + min, minOf(limit, room(i).last)))
    }
    return out to edges
}

/** Snaps the text [id], or with [all] everything in its row. */
fun Project.snapTexts(id: String, all: Boolean, media: Map<String, Media>, range: Long): Pair<Project, List<Edge>> {
    val rows = textRows(texts)
    val row = texts.filter { rows[it.id] == rows[id] }.sortedBy { it.startUs }
    val (spans, edges) = markers(media).snapRow(row.map { it.span }, range, frameUs, if (all) null else row.indexOfFirst { it.id == id })
    val new = row.map { it.id }.zip(spans).toMap()
    return copy(texts = texts.map { t -> new[t.id]?.let { t.copy(startUs = it.from, endUs = it.to) } ?: t }) to edges
}

/** Snaps the song [id], or with [all] everything in its row, by cutting it. What is heard stays where it is. */
fun Project.snapSongs(id: String, all: Boolean, media: Map<String, Media>, range: Long): Pair<Project, List<Edge>> {
    val lanes = lanes(audio)
    val row = audio.filter { lanes[it.id] == lanes[id] }.sortedBy { it.startUs }
    // Beats of the row itself would always be in reach
    val (spans, edges) = copy(audio = audio - row.toSet()).markers(media).snapRow(row.map { it.span }, range, frameUs, if (all) null else row.indexOfFirst { it.id == id }) { i ->
        val a = row[i]
        maxOf(0, a.zeroUs)..a.zeroUs + (media[a.mediaId]?.let { a.fromFile(it.durationUs) } ?: a.outUs)
    }
    val new = row.map { it.id }.zip(spans).toMap()
    return copy(audio = audio.map { a -> new[a.id]?.let { a.copy(startUs = it.from, inUs = a.inUs + it.from - a.startUs, outUs = a.outUs + it.to - a.endUs) } ?: a }) to edges
}

/** Snaps the end of the clip [id] of the main video, or of one clip after the other, to the music, the other tracks and the cuts in its own footage. */
fun Project.snapClips(id: String?, media: Map<String, Media>, range: Long, follow: Boolean): Pair<Project, List<Edge>> {
    // What stays where it is when the clips move up
    val fixed = copy(clips = emptyList()).markers(media)
    val edges = mutableListOf<Edge>()
    var p = this
    clips.forEachIndexed { i, c ->
        if (id != null && c.id != id) return@forEachIndexed
        val zero = p.clipStart(i) - c.inUs
        val m = media[c.mediaId]
        val own = if (snap.scenes) m?.scenes.orEmpty().filter { it > c.inUs }.map { Marker(zero + it, MarkerKind.SCENE) } else emptyList()
        val e = (fixed + own).edge(zero + c.outUs, range, zero + c.inUs + frameUs, zero + (m?.durationUs ?: c.outUs)) ?: return@forEachIndexed
        edges += e
        if (e.at != null) p = p.withClips(p.clips.map { if (it.id == c.id) it.copy(outUs = e.at - zero) else it }, follow, media)
    }
    return p to edges
}

// ---- Captions

fun Caption.shift(d: Long): Caption =
    copy(startUs = startUs + d, endUs = endUs + d, words = words.map { it.copy(startUs = it.startUs + d, endUs = it.endUs + d) })

fun List<Caption>.withoutOverlap(): List<Caption> = mapIndexed { i, c ->
    val next = getOrNull(i + 1)
    if (next != null && c.endUs > next.startUs) c.copy(endUs = maxOf(next.startUs, c.startUs + 1)) else c
}

/** When each word appears. The first one always comes with the caption itself. */
fun Caption.wordStart(i: Int): Long = if (i == 0) startUs else maxOf(words[i].startUs, startUs)

/** Opacity of every word at [us] (0 = hidden). */
fun Caption.reveal(us: Long, style: CaptionStyle): FloatArray {
    val a = FloatArray(words.size)
    if (us < startUs || us >= endUs) return a
    val last = words.indices.lastOrNull { wordStart(it) <= us } ?: return a
    for (i in words.indices) a[i] = when (style.reveal) {
        Reveal.ALL -> 1f
        Reveal.WORD -> if (i == last) 1f else 0f
        Reveal.CUT, Reveal.ACCUMULATE -> if (i <= last) 1f else 0f
        Reveal.FADE ->
            if (i > last) 0f
            else if (style.fadeMs <= 0) 1f
            else ((us - wordStart(i)) / (style.fadeMs * 1000f)).coerceIn(0f, 1f)
    }
    return a
}

fun CaptionTrack.edit(id: String, f: (Caption) -> Caption): CaptionTrack = copy(items = items.map { if (it.id == id) f(it) else it })

/**
 * Gives the caption the start and end of [c], kept between its neighbours. The first and last word go along with the edge
 * they touch, so an edge stops [min] before it would swallow its word.
 */
fun CaptionTrack.place(c: Caption, min: Long = MIN_CAPTION_US): CaptionTrack {
    val i = items.indexOfFirst { it.id == c.id }
    val old = items.getOrNull(i) ?: return this
    val lo = items.getOrNull(i - 1)?.endUs ?: 0L
    val hi = items.getOrNull(i + 1)?.startUs ?: Long.MAX_VALUE
    val words = old.words.toMutableList()
    var s = old.startUs; var e = old.endUs
    if (c.startUs != s) {
        val most = minOf(words.getOrNull(1)?.startUs ?: maxOf(e, c.endUs), words.firstOrNull()?.takeIf { words.size > 1 }?.endUs ?: Long.MAX_VALUE) - min
        s = c.startUs.coerceIn(lo, maxOf(lo, most))
        if (words.isNotEmpty()) words[0] = words[0].copy(startUs = s)
    }
    if (c.endUs != e) {
        val least = maxOf(words.lastOrNull()?.startUs ?: s, s) + min
        e = c.endUs.coerceIn(minOf(least, hi), hi)
        if (words.isNotEmpty()) words[words.lastIndex] = words.last().copy(endUs = e)
    }
    return edit(c.id) { c.copy(startUs = s, endUs = e, words = words) }
}

/** Moves a whole caption with its words, stopping at the neighbours. */
fun CaptionTrack.move(c: Caption, startUs: Long): CaptionTrack {
    val i = items.indexOfFirst { it.id == c.id }
    val lo = items.getOrNull(i - 1)?.endUs ?: 0L
    val hi = (items.getOrNull(i + 1)?.startUs ?: Long.MAX_VALUE) - (c.endUs - c.startUs)
    val s = startUs.coerceIn(lo, maxOf(lo, hi))
    return edit(c.id) { c.shift(s - c.startUs) }
}

/** Cuts before [word]. Both halves stay long enough to see and grab; a caption too short for that is left alone. */
fun CaptionTrack.split(id: String, word: Int): CaptionTrack = copy(items = items.flatMap { c ->
    if (c.id != id || word !in 1..c.words.lastIndex || c.endUs - c.startUs < 2 * MIN_CAPTION_US) listOf(c)
    else {
        val at = c.wordStart(word).coerceIn(c.startUs + MIN_CAPTION_US, c.endUs - MIN_CAPTION_US)
        val tail = c.words.drop(word).map { w -> maxOf(w.startUs, at).let { w.copy(startUs = it, endUs = maxOf(w.endUs, it + 1)) } }
        listOf(c.copy(endUs = at, words = c.words.take(word)), c.copy(id = newId(), startUs = at, words = tail))
    }
})

/** Moves the moment word [i] appears, between its neighbours. The first word appears with the caption, so it takes the caption's start along. */
fun CaptionTrack.moveWord(id: String, i: Int, us: Long, min: Long): CaptionTrack {
    val c = items.find { it.id == id } ?: return this
    if (i == 0) return place(c.copy(startUs = us))
    val old = c.words[i]
    val next = c.words.getOrNull(i + 1)?.startUs ?: c.endUs
    val lo = c.wordStart(i - 1) + min
    val s = us.coerceIn(lo, maxOf(lo, next - min))
    return edit(id) { it.copy(words = it.words.mapIndexed { k, w ->
        when (k) {
            i -> w.copy(startUs = s, endUs = w.endUs.coerceIn(s + 1, maxOf(next, s + 1)))
            // How long a word is heard only shows up in pauses, and there was none if they touched
            i - 1 -> w.copy(endUs = if (w.endUs >= old.startUs) s else minOf(w.endUs, s))
            else -> w
        }
    }) }
}

private val Caption.tiny get() = words.isEmpty() || endUs - startUs < MIN_CAPTION_US * 9 / 10

/** Captions too short to see or grab give their words to a neighbour they touch, or go away. */
fun CaptionTrack.tidy(): CaptionTrack {
    var t = this
    while (true) {
        val i = t.items.indexOfFirst { it.tiny }
        if (i < 0) return t
        val c = t.items[i]
        fun touch(a: Caption?, b: Caption?) = a != null && b != null && b.startUs - a.endUs < 1000
        t = when {
            c.words.isEmpty() -> t.copy(items = t.items - c)
            touch(t.items.getOrNull(i - 1), c) -> t.mergeWithNext(t.items[i - 1].id)
            touch(c, t.items.getOrNull(i + 1)) -> t.mergeWithNext(c.id)
            else -> t.copy(items = t.items - c)
        }
    }
}

/** Leaves out whatever became too short to handle: clips, songs and texts under a frame, tiny captions. */
fun Project.tidy(): Project {
    val short = frameUs * 9 / 10
    val c = clips.filter { it.durationUs >= short }
    val p = if (c.size == clips.size) this else withClips(c, true)
    return p.copy(audio = p.audio.filter { it.durationUs >= short }, captions = p.captions.tidy(), texts = p.texts.filter { it.endUs - it.startUs >= short },
        overlays = p.overlays.map { t -> t.copy(clips = t.clips.filter { it.durationUs >= short }) }.filter { it.clips.isNotEmpty() })
}

fun CaptionTrack.mergeWithNext(id: String): CaptionTrack {
    val i = items.indexOfFirst { it.id == id }
    val a = items.getOrNull(i) ?: return this
    val b = items.getOrNull(i + 1) ?: return this
    // Words of b that followed its own look keep it
    val words = if (b.style == a.style) b.words else b.words.map { it.copy(style = it.style ?: b.style?.let { s -> around(it, s) }) }
    return copy(items = items.take(i) + a.copy(endUs = b.endUs, words = a.words + words) + items.drop(i + 2))
}

/**
 * Re-cuts captions into phrases of at most [maxWords] that satisfy [fits], also breaking at sentence ends and pauses.
 * Captions with their own style never merge into others. Phrases stay as [linger] says.
 */
fun CaptionTrack.autoSplit(maxWords: Int, holdUs: Long = 0, limitUs: Long = Long.MAX_VALUE, fits: (List<Word>, CaptionStyle?) -> Boolean): CaptionTrack {
    val out = mutableListOf<Caption>()
    val kept = mutableMapOf<String, Long>()
    var i = 0
    while (i < items.size) {
        var j = i
        while (j + 1 < items.size && items[j + 1].style == items[i].style) j++
        val group = items.subList(i, j + 1)
        val ends = group.flatMap { c -> c.words.map { it.id to c.endUs } }.toMap()
        phrases(group.flatMap { it.words }, maxWords) { fits(it, group[0].style) }.forEach { p ->
            out += Caption(startUs = p.first().startUs, endUs = maxOf(p.last().endUs, p.first().startUs + MIN_CAPTION_US), words = p, style = group[0].style)
        }
        // An end the user dragged past the last word stays
        group.last().let { g -> out.lastOrNull()?.let { if (g.words.isNotEmpty() && it.words.last().id == g.words.last().id) kept[it.id] = ends.getValue(it.words.last().id) } }
        i = j + 1
    }
    return copy(items = out.withoutOverlap().linger(holdUs, limitUs).map { it.copy(endUs = maxOf(it.endUs, kept[it.id] ?: 0)) }.withoutOverlap())
}

fun phrases(words: List<Word>, maxWords: Int, fits: (List<Word>) -> Boolean = { true }): List<List<Word>> {
    val out = mutableListOf<List<Word>>()
    var cur = listOf<Word>()
    words.forEach { w ->
        val prev = cur.lastOrNull()
        val stop = prev != null &&
            (cur.size >= maxWords || prev.text.last() in ".!?…" || w.startUs - prev.endUs > 600_000 || !fits(cur + w))
        if (stop) { out += cur; cur = listOf(w) } else cur = cur + w
    }
    if (cur.isNotEmpty()) out += cur
    return out
}

/**
 * Applies typed text while keeping id, timing and style of every word that is still there. An edit ends at the [cursor], so
 * the words behind it are the same as before; that tells equal words apart. Words spread evenly stay so when there are more
 * or fewer of them.
 */
fun Caption.retext(text: String, cursor: Int = text.length): Caption {
    val typed = Regex("\\S+").findAll(text).toList()
    val behind = typed.asReversed().withIndex().takeWhile { (i, m) -> m.range.first >= cursor && words.getOrNull(words.lastIndex - i)?.text == m.value }.count()
    val tail = words.takeLast(behind)
    val new = typed.dropLast(behind).map { it.value }
    val old = words.dropLast(behind)
    val lcs = Array(old.size + 1) { IntArray(new.size + 1) }
    for (i in old.indices.reversed()) for (j in new.indices.reversed())
        lcs[i][j] = if (old[i].text == new[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
    val out = arrayOfNulls<Word>(new.size)
    var i = 0
    var j = 0
    val freeOld = mutableListOf<Word>()
    val freeNew = mutableListOf<Int>()
    fun flush(untilUs: Long) {
        if (freeNew.size == freeOld.size) freeNew.forEachIndexed { k, n -> out[n] = freeOld[k].copy(text = new[n]) }
        else if (freeNew.isNotEmpty()) {
            // Spread the changed words over the time they replace, or squeeze them in before the next kept word
            val prev = freeNew.first().let { if (it > 0) out[it - 1] else null }
            val from = freeOld.firstOrNull()?.startUs ?: prev?.let { (it.startUs + it.endUs) / 2 } ?: startUs
            if (freeOld.isEmpty() && prev != null) out[freeNew.first() - 1] = prev.copy(endUs = from)
            val to = maxOf(freeOld.lastOrNull()?.endUs ?: untilUs, from + freeNew.size)
            val step = (to - from) / freeNew.size
            freeNew.forEachIndexed { k, n -> out[n] = Word(text = new[n], startUs = from + step * k, endUs = from + step * (k + 1), style = freeOld.getOrNull(k)?.style, marked = freeOld.getOrNull(k)?.marked == true) }
        }
        freeOld.clear(); freeNew.clear()
    }
    while (i < old.size || j < new.size) {
        if (i < old.size && j < new.size && old[i].text == new[j]) {
            flush(old[i].startUs); out[j++] = old[i++]
        } else if (j >= new.size || (i < old.size && lcs[i + 1][j] >= lcs[i][j + 1])) freeOld += old[i++]
        else freeNew += j++
    }
    flush(tail.firstOrNull()?.startUs ?: endUs)
    val all = out.filterNotNull() + tail
    return copy(words = if (all.size != words.size && even) spread(all) else all)
}

/** Shares the time of the caption evenly between [words]. */
private fun Caption.spread(words: List<Word>): List<Word> {
    fun at(i: Int) = startUs + (endUs - startUs) * i / words.size
    return words.mapIndexed { i, w -> w.copy(startUs = at(i), endUs = at(i + 1)) }
}
private val Caption.even get() = spread(words).zip(words).all { (a, b) -> abs(a.startUs - b.startUs) < 1000 }

/** Where a caption of up to [lengthUs] fits from [us] on. Null when one is there already or the video is about to end. */
fun Project.captionRoom(us: Long, lengthUs: Long = 2_000_000): Span? {
    val next = captions.items.firstOrNull { it.endUs > us }?.startUs ?: Long.MAX_VALUE
    val end = minOf(us + lengthUs, next, if (soundUs > 0) soundUs else Long.MAX_VALUE)
    return if (end - us < MIN_CAPTION_US) null else Span(us, end)
}

/** Latest moment a word that starts at [startUs] can plausibly still be heard. */
fun longest(startUs: Long, text: String): Long = startUs + 1_000_000 + 90_000L * text.length

/** Lets phrases stay for up to [holdUs] after their last word, but not into the next one or past [limitUs]. Holes too short to notice close anyway. */
fun List<Caption>.linger(holdUs: Long, limitUs: Long): List<Caption> = mapIndexed { i, c ->
    val next = getOrNull(i + 1)?.startUs ?: limitUs
    c.copy(endUs = maxOf(c.endUs, if (next - c.endUs <= maxOf(holdUs, 250_000)) next else c.endUs + holdUs))
}

/**
 * Where the end of caption [i] may land when it snaps: up to [range] away on both sides, not before its last word shows nor
 * over the next caption.
 * Null when the next one follows directly ([touch] or closer), as moving a shared edge would shift its words.
 */
fun CaptionTrack.reach(i: Int, range: Long, touch: Long): LongRange? {
    val c = items[i]
    val next = items.getOrNull(i + 1)?.startUs ?: Long.MAX_VALUE
    if (next - c.endUs <= touch) return null
    val shown = minOf(maxOf(c.startUs, c.words.lastOrNull()?.startUs ?: 0) + MIN_CAPTION_US, c.endUs)
    return maxOf(c.endUs - range, shown)..minOf(c.endUs + range, next)
}

fun CaptionTrack.landing(i: Int, markers: List<Marker>, range: Long, touch: Long): Long? {
    val r = reach(i, range, touch) ?: return null
    return markers.filter { it.us in r }.minByOrNull { abs(it.us - items[i].endUs) }?.us
}

/** Pulls the ends of phrases onto the nearest marker. Starts and words never move. */
fun CaptionTrack.snapEnds(markers: List<Marker>, range: Long, touch: Long, only: String? = null): CaptionTrack =
    copy(items = items.mapIndexed { i, c -> if (only != null && c.id != only) c else landing(i, markers, range, touch)?.let { end ->
        c.copy(endUs = end, words = c.words.map { it.copy(endUs = minOf(it.endUs, end)) })
    } ?: c })

// ---- Styling

/**
 * A word's own style after the style around it went from [old] to [new]: what the word never changed goes along, what makes
 * it stand out stays. Size and place keep their relation.
 */
fun CaptionStyle.follow(old: CaptionStyle, new: CaptionStyle): CaptionStyle {
    fun <T> of(f: (CaptionStyle) -> T): T = if (f(this) == f(old)) f(new) else f(this)
    return CaptionStyle(
        font = of { it.font }, weight = of { it.weight }, size = if (size == old.size) new.size else size * new.size / old.size, color = of { it.color },
        uppercase = of { it.uppercase }, wordSpacing = of { it.wordSpacing }, letterSpacing = of { it.letterSpacing }, lineHeight = of { it.lineHeight },
        maxLines = of { it.maxLines }, width = of { it.width }, x = if (x == old.x) new.x else x + new.x - old.x, y = if (y == old.y) new.y else y + new.y - old.y,
        rotation = if (rotation == old.rotation) new.rotation else rotation + new.rotation - old.rotation, shadow = of { it.shadow }, outline = of { it.outline },
        reveal = of { it.reveal }, fadeMs = of { it.fadeMs }, gradient = of { it.gradient }, backdrop = of { it.backdrop }, opacity = of { it.opacity }, blend = of { it.blend },
        enter = of { it.enter }, enterMs = of { it.enterMs }, leave = of { it.leave }, leaveMs = of { it.leaveMs }, idle = of { it.idle }, fit = of { it.fit }, align = of { it.align },
        height = of { it.height }, bold = of { it.bold }, italic = of { it.italic }, underline = of { it.underline }, strike = of { it.strike },
        letters = of { it.letters }, hidePunctuation = of { it.hidePunctuation },
    )
}

/** Own styles after what is around each word went from [old] to [new]. Those that no longer differ from that go away. */
fun List<Word>.follow(old: (Word) -> CaptionStyle, new: (Word) -> CaptionStyle): List<Word> = map { w ->
    val s = w.style ?: return@map w
    val a = old(w); val b = new(w)
    if (a == b) w else w.copy(style = s.follow(a, b).takeIf { it != b })
}

fun List<Word>.restyle(ids: Set<String>, around: (Word) -> CaptionStyle, f: (CaptionStyle) -> CaptionStyle): List<Word> =
    map { w -> if (w.id in ids) around(w).let { a -> w.copy(style = f(w.style ?: a).takeIf { it != a }) } else w }

private fun CaptionTrack.dress(c: Caption, new: CaptionStyle, own: Boolean) =
    styleOf(c).let { old -> c.copy(style = if (own) new else null, words = c.words.follow({ around(it, old) }, { around(it, new) })) }

/** Changes the chosen [words], or else everything when sync is on, or else the one caption. */
fun CaptionTrack.restyle(captionId: String?, words: Set<String>, f: (CaptionStyle) -> CaptionStyle): CaptionTrack = when {
    captionId != null && words.isNotEmpty() -> edit(captionId) { c -> c.copy(words = c.words.restyle(words, { around(it, styleOf(c)) }, f)) }
    syncAll || captionId == null -> everywhere(f)
    else -> edit(captionId) { c -> dress(c, f(styleOf(c)), true) }
}

private fun CaptionTrack.everywhere(f: (CaptionStyle) -> CaptionStyle): CaptionTrack =
    f(style).let { new -> copy(style = new, items = items.map { c -> dress(c, c.style?.let(f) ?: new, c.style != null) }) }

/** Every caption takes one style and individual changes are dropped, except for areas while they are not synced. Words that stand out still do. */
fun CaptionTrack.unify(s: CaptionStyle): CaptionTrack = copy(style = s, items = items.map { c ->
    val new = if (syncArea) s else s.over(styleOf(c))
    dress(c, new, new != s)
})

/** This look at the place and in the area of [o]. */
fun CaptionStyle.over(o: CaptionStyle) = copy(x = o.x, y = o.y, rotation = o.rotation, width = o.width, height = o.height)

/** True when moving one caption moves all of them. */
val CaptionTrack.oneArea: Boolean get() = syncAll && syncArea

/** Gives all captions the area of [s], or lets them have their own from now on. */
fun CaptionTrack.syncArea(on: Boolean, s: CaptionStyle): CaptionTrack {
    if (!on) return copy(syncArea = false)
    val look = style.over(s)
    return copy(syncArea = true, style = look, items = items.map { c -> (c.style ?: style).over(s).let { new -> dress(c, new, new != look) } })
}

/** Changes the area of one caption, or of all when those are synced. */
fun CaptionTrack.area(captionId: String?, f: (CaptionStyle) -> CaptionStyle): CaptionTrack =
    if (oneArea || captionId == null) everywhere(f) else edit(captionId) { c -> dress(c, f(styleOf(c)), true) }

// ---- Highlighted words

/** Highlights the [chosen] words or takes that back. What the highlight changes wins over a look the word has of its own, the rest of that stays. */
fun CaptionTrack.mark(on: Boolean, chosen: (Word) -> Boolean = { true }): CaptionTrack = copy(items = items.map { c ->
    val plain = styleOf(c); val lit = lit(plain)
    c.copy(words = c.words.map { w ->
        if (w.marked == on || !chosen(w)) w
        else w.copy(marked = on, style = w.style?.let { if (on) lit.follow(plain, it) else it.follow(lit, plain) }?.takeIf { it != if (on) lit else plain })
    })
})

/** Changes how highlighted words look among others that look like [s], and with that everywhere. */
fun CaptionTrack.restyleHighlight(s: CaptionStyle, f: (CaptionStyle) -> CaptionStyle): CaptionTrack = copy(highlight = Highlight(f(lit(s)), s)).let { new ->
    new.copy(items = items.map { c -> val base = styleOf(c); c.copy(words = c.words.follow({ around(it, base) }, { new.around(it, base) })) })
}

/** Replaces [find] in every caption, whatever its capitals, and tells how often. [whole] leaves longer words that contain it alone. */
fun CaptionTrack.replace(find: String, with: String, whole: Boolean): Pair<CaptionTrack, Int> {
    val wanted = find.trim().split(Regex("\\s+")).joinToString(" ")
    if (wanted.isEmpty()) return this to 0
    val edge = "[\\p{L}\\p{N}]"
    val regex = Regex(Regex.escape(wanted).let { if (whole) "(?<!$edge)$it(?!$edge)" else it }, RegexOption.IGNORE_CASE)
    var count = 0
    val new = items.map { c ->
        val n = regex.findAll(c.text).count()
        count += n
        if (n == 0) c else c.retext(regex.replace(c.text) { with })
    }
    return copy(items = new) to count
}

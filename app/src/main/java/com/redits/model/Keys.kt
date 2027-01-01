package com.redits.model

import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Which end of a change is soft. */
enum class Ease(val label: String, val start: Boolean, val end: Boolean) { LINEAR("Linear", false, false), IN("Ease in", true, false), OUT("Ease out", false, true), BOTH("Ease in & out", true, true) }

/** A cubic Bézier curve through 0 and 1. Without a soft end it is the line. */
fun bend(k: Float, start: Boolean, end: Boolean): Float {
    if (k <= 0f) return 0f
    if (k >= 1f) return 1f
    if (!start && !end) return k
    fun at(t: Float, a: Float, b: Float) = 3 * (1 - t) * (1 - t) * t * a + 3 * (1 - t) * t * t * b + t * t * t
    val x1 = if (start) .42f else 1 / 3f; val x2 = if (end) .58f else 2 / 3f
    var lo = 0f; var hi = 1f
    repeat(18) { val t = (lo + hi) / 2; if (at(t, x1, x2) < k) lo = t else hi = t }
    return at((lo + hi) / 2, if (start) 0f else 1 / 3f, if (end) 1f else 2 / 3f)
}

fun Ease.of(k: Float): Float = bend(k, start, end)

/**
 * What a property is at a moment, counted from [Keyed.originUs]. The ease is that of the keyframe itself: in slows down on the way
 * to it, out starts slowly from it.
 */
@Serializable
data class Key(val us: Long, val at: List<Float>, val ease: Ease = Ease.LINEAR)

/** One property that can have keyframes. Things that belong together, like the two sides of a position, are one. */
class Dial<T>(val id: String, val label: String, val get: (T) -> List<Float>, val set: (T, List<Float>) -> T)

private fun <T> dial(id: String, label: String, get: (T) -> Float, set: (T, Float) -> T) = Dial<T>(id, label, { listOf(get(it)) }) { t, v -> set(t, v[0]) }

/** An item whose properties can change over time. */
interface Keyed<T : Keyed<T>> : Timed {
    /** Keyframes in order of time, by the id of their [Dial]. */
    val keys: Map<String, List<Key>>
    /** Where on the timeline the time 0 of the keyframes is. */
    val originUs: Long
    val dials: List<Dial<T>>
    fun with(keys: Map<String, List<Key>>): T
}

const val VOLUME = "volume"
const val VOICE = "voice"
const val REST = "background"
/** Those of the sound, which are not part of the look of a clip. */
val SOUND_DIALS = setOf(VOLUME, VOICE, REST)
const val PLACE = "place"
const val SCALE = "scale"
const val TURN = "turn"
const val OPACITY = "opacity"

/** Value number [i] at a moment. Before the first keyframe and after the last one nothing moves. */
fun List<Key>.value(us: Long, i: Int): Float {
    if (us <= first().us) return first().at[i]
    if (us >= last().us) return last().at[i]
    var n = 1
    while (this[n].us < us) n++
    val a = this[n - 1]; val b = this[n]
    val k = bend(((us - a.us).toDouble() / (b.us - a.us)).toFloat(), a.ease.end, b.ease.start)
    return a.at[i] + (b.at[i] - a.at[i]) * k
}

fun List<Key>.value(us: Long): List<Float> = List(first().at.size) { value(us, it) }

fun List<Key>.near(us: Long, by: Long): Key? = minByOrNull { abs(it.us - us) }?.takeIf { abs(it.us - us) <= by }

/** Adds a keyframe, in place of one less than [by] away, whose ease it keeps. */
fun List<Key>.put(k: Key, by: Long): List<Key> = near(k.us, by).let { old -> (filter { abs(it.us - k.us) > by } + if (old == null) k else k.copy(ease = old.ease)).sortedBy { it.us } }

/** The item as it is at [us] on the timeline. */
fun <T : Keyed<T>> T.at(us: Long): T = if (keys.isEmpty()) this else dials.fold(this) { t, d -> keys[d.id]?.let { d.set(t, it.value(us - originUs)) } ?: t }

/** Changes the item as it is at [us]. Properties with keyframes get one there, the others change as a whole. */
fun <T : Keyed<T>> T.tuned(us: Long, by: Long, f: (T) -> T): T {
    if (keys.isEmpty()) return f(this)
    val was = at(us)
    val new = f(was)
    return new.with(new.dials.filter { it.id in new.keys && it.get(new) != it.get(was) }.fold(new.keys) { m, d -> m + (d.id to m.getValue(d.id).put(Key(us - originUs, d.get(new)), by)) })
}

/** Sets a keyframe at [us], or takes away the one that is there. With the last one gone the property stays as that was. */
fun <T : Keyed<T>> T.toggleKey(id: String, us: Long, by: Long): T {
    val d = dials.find { it.id == id } ?: return this
    val old = keys[id].orEmpty()
    val hit = old.near(us - originUs, by) ?: return with(keys + (id to old.put(Key(us - originUs, d.get(at(us))), by)))
    return if (old.size > 1) with(keys + (id to old - hit)) else d.set(this, hit.at).with(keys - id)
}

/** Moves a keyframe. One that is already there gives way. */
fun <T : Keyed<T>> T.moveKey(id: String, from: Long, to: Long, by: Long): T {
    val k = keys[id]?.find { it.us == from } ?: return this
    return with(keys + (id to (keys.getValue(id).filter { it != k && abs(it.us - to) > by } + k.copy(us = to)).sortedBy { it.us }))
}

fun <T : Keyed<T>> T.easeKey(id: String, us: Long, ease: Ease): T = with(keys.mapValues { (k, l) -> if (k == id) l.map { if (it.us == us) it.copy(ease = ease) else it } else l })

/** A sound with the volume [db]. One that changes over time gets louder or quieter as a whole. */
fun Clip.leveled(db: Float) = copy(gainDb = db, keys = keys.louder(db - gainDb))
fun AudioClip.leveled(db: Float) = copy(gainDb = db, keys = keys.louder(db - gainDb))
fun Map<String, List<Key>>.louder(by: Float, what: String = VOLUME) = mapValues { (id, l) -> if (id == what) l.map { it.copy(at = listOf(it.at[0] + by)) } else l }

fun Map<String, List<Key>>.shifted(by: Long) = if (by == 0L) this else mapValues { (_, l) -> l.map { it.copy(us = it.us + by) } }

/** Times on the timeline of all keyframes that lie within the item. */
val Keyed<*>.keyTimes: List<Long> get() = keys.values.flatten().map { it.us + originUs }.filter { it in startUs..endUs }.distinct().sorted()

// ---- What can be animated

private fun rgba(c: Int) = listOf(24, 16, 8, 0).map { (c ushr it and 255).toFloat() }
private fun rgba(v: List<Float>) = v.fold(0) { c, x -> (c shl 8) or Math.round(x).coerceIn(0, 255) }

private val clipDials: List<Dial<Clip>> = listOf(
    Dial(PLACE, "Position", { listOf(it.x, it.y) }) { c, (x, y) -> c.copy(x = x, y = y) },
    dial(SCALE, "Scale", { it.scale }) { c, v -> c.copy(scale = v) },
    dial(TURN, "Rotation", { it.rotation }) { c, v -> c.copy(rotation = v) },
    dial(OPACITY, "Opacity", { it.opacity }) { c, v -> c.copy(opacity = v) },
    Dial("crop", "Crop", { it.crop.run { listOf(left, top, right, bottom) } }) { c, (l, t, r, b) -> c.copy(crop = Crop(l, t, r, b)) },
    dial("brightness", "Brightness", { it.adjust.brightness }) { c, v -> c.copy(adjust = c.adjust.copy(brightness = v)) },
    dial("contrast", "Contrast", { it.adjust.contrast }) { c, v -> c.copy(adjust = c.adjust.copy(contrast = v)) },
    dial("saturation", "Saturation", { it.adjust.saturation }) { c, v -> c.copy(adjust = c.adjust.copy(saturation = v)) },
    dial("sharpness", "Sharpness", { it.adjust.sharpness }) { c, v -> c.copy(adjust = c.adjust.copy(sharpness = v)) },
    dial("radius", "Radius", { it.adjust.radius }) { c, v -> c.copy(adjust = c.adjust.copy(radius = v)) },
    dial("threshold", "Threshold", { it.adjust.threshold }) { c, v -> c.copy(adjust = c.adjust.copy(threshold = v)) },
    dial("detail", "Detail", { it.adjust.detail }) { c, v -> c.copy(adjust = c.adjust.copy(detail = v)) },
    dial(VOLUME, "Volume", { it.gainDb }) { c, v -> c.copy(gainDb = v) },
    dial(VOICE, "Voice", { it.voiceDb }) { c, v -> c.copy(voiceDb = v) },
    dial(REST, "Background", { it.restDb }) { c, v -> c.copy(restDb = v) },
)

/** Name of the [Dial] of a mask for what it does, like "size". */
fun maskDial(id: String, what: String) = "mask:$id:$what"

private fun maskDials(n: Int, a: Mask): List<Dial<Clip>> {
    val id = a.id
    fun of(what: String, get: (Mask) -> List<Float>, set: (Mask, List<Float>) -> Mask) = Dial<Clip>(maskDial(id, what), "Mask $n $what", { c -> c.masks.find { it.id == id }?.let(get).orEmpty() }) { c, v -> c.copy(masks = c.masks.map { if (it.id == id) set(it, v) else it }) }
    fun look(what: String, get: (Pattern) -> Float, set: (Pattern, Float) -> Pattern) = of(what, { m -> m.pattern?.let { listOf(get(it)) }.orEmpty() }) { m, v -> m.copy(pattern = m.pattern?.let { set(it, v[0]) }) }
    val place = listOf(
        of("position", { listOf(it.x, it.y) }) { m, (x, y) -> m.copy(x = x, y = y) },
        of("size", { listOf(it.width, it.height) }) { m, (w, h) -> m.copy(width = w, height = h) },
        of("rotation", { listOf(it.rotation) }) { m, v -> m.copy(rotation = v[0]) },
    )
    val soft = of("feather", { listOf(it.feather) }) { m, v -> m.copy(feather = v[0]) }
    a.pattern?.let { p ->
        return place + soft + listOfNotNull(
            p.kind.count?.let { look(it.lowercase(), { it.count }) { q, v -> q.copy(count = v) } },
            look("coverage", { it.cover }) { q, v -> q.copy(cover = v) },
            p.kind.bend?.let { look(it.lowercase(), { it.bend }) { q, v -> q.copy(bend = v) } },
            if (p.kind.varied) look("variation", { it.vary }) { q, v -> q.copy(vary = v) } else null,
            look("phase", { it.phase }) { q, v -> q.copy(phase = v) },
            if (PatternMove.GROW in p.kind.moves) look("shift", { it.shift }) { q, v -> q.copy(shift = v) } else null,
        )
    }
    a.matte?.let { t ->
        return (if (a.free) place else emptyList()) + soft + of("level", { m -> m.matte?.let { listOf(it.level) }.orEmpty() }) { m, v -> m.copy(matte = m.matte?.copy(level = v[0])) } +
            if (t.channel == Channel.COLOR) listOf(of("color", { m -> m.matte?.let { rgba(it.color) }.orEmpty() }) { m, v -> m.copy(matte = m.matte?.copy(color = rgba(v))) }) else emptyList()
    }
    return place + listOf(
        soft,
        of("corners", { listOf(it.corners) }) { m, v -> m.copy(corners = v[0]) },
    )
}

val Clip.allDials: List<Dial<Clip>> get() = if (masks.isEmpty()) clipDials else clipDials + masks.flatMapIndexed { i, m -> maskDials(i + 1, m) }

val songDials: List<Dial<AudioClip>> = listOf(
    dial(VOLUME, "Volume", { it.gainDb }) { a, v -> a.copy(gainDb = v) },
    dial(VOICE, "Voice", { it.voiceDb }) { a, v -> a.copy(voiceDb = v) },
    dial(REST, "Music", { it.restDb }) { a, v -> a.copy(restDb = v) },
)

/** Words with a look of their own go along, as when the style is changed by hand. */
private fun style(id: String, label: String, get: (CaptionStyle) -> List<Float>, set: (CaptionStyle, List<Float>) -> CaptionStyle) = Dial<TextLayer>(id, label, { get(it.style) }) { t, v -> t.restyle(emptySet()) { set(it, v) } }
private fun one(id: String, label: String, get: (CaptionStyle) -> Float, set: (CaptionStyle, Float) -> CaptionStyle) = style(id, label, { listOf(get(it)) }) { s, v -> set(s, v[0]) }
private fun tint(id: String, label: String, get: (CaptionStyle) -> Int, set: (CaptionStyle, Int) -> CaptionStyle) = style(id, label, { rgba(get(it)) }) { s, v -> set(s, rgba(v)) }

val textDials: List<Dial<TextLayer>> = listOf(
    style(PLACE, "Position", { listOf(it.x, it.y) }) { s, (x, y) -> s.copy(x = x, y = y) },
    // A text grows as a whole, so its lines stay as they are
    style(SCALE, "Size", { listOf(it.size, it.width, it.height) }) { s, (size, w, h) -> s.copy(size = size, width = w, height = h) },
    one(TURN, "Rotation", { it.rotation }) { s, v -> s.copy(rotation = v) },
    one(OPACITY, "Opacity", { it.opacity }) { s, v -> s.copy(opacity = v) },
    tint("color", "Color", { it.color }) { s, v -> s.copy(color = v) },
    tint("gradient", "Gradient", { it.gradient.color }) { s, v -> s.copy(gradient = s.gradient.copy(color = v)) },
    one("angle", "Angle", { it.gradient.angle }) { s, v -> s.copy(gradient = s.gradient.copy(angle = v)) },
    tint("outline", "Outline color", { it.outline.color }) { s, v -> s.copy(outline = s.outline.copy(color = v)) },
    one("thickness", "Outline", { it.outline.width }) { s, v -> s.copy(outline = s.outline.copy(width = v)) },
    tint("shadow", "Shadow color", { it.shadow.color }) { s, v -> s.copy(shadow = s.shadow.copy(color = v)) },
    one("shade", "Shadow opacity", { it.shadow.opacity }) { s, v -> s.copy(shadow = s.shadow.copy(opacity = v)) },
    one("blur", "Shadow blur", { it.shadow.blur }) { s, v -> s.copy(shadow = s.shadow.copy(blur = v)) },
    one("spread", "Shadow spread", { it.shadow.spread }) { s, v -> s.copy(shadow = s.shadow.copy(spread = v)) },
    style("cast", "Shadow position", { listOf(it.shadow.dx, it.shadow.dy) }) { s, (x, y) -> s.copy(shadow = s.shadow.copy(dx = x, dy = y)) },
    tint("back", "Background color", { it.backdrop.color }) { s, v -> s.copy(backdrop = s.backdrop.copy(color = v)) },
    one("cover", "Background opacity", { it.backdrop.opacity }) { s, v -> s.copy(backdrop = s.backdrop.copy(opacity = v)) },
    one("pad", "Background padding", { it.backdrop.pad }) { s, v -> s.copy(backdrop = s.backdrop.copy(pad = v)) },
    one("round", "Background corners", { it.backdrop.radius }) { s, v -> s.copy(backdrop = s.backdrop.copy(radius = v)) },
    one("letters", "Letter spacing", { it.letterSpacing }) { s, v -> s.copy(letterSpacing = v) },
    one("words", "Word spacing", { it.wordSpacing }) { s, v -> s.copy(wordSpacing = v) },
    one("lines", "Line spacing", { it.lineHeight }) { s, v -> s.copy(lineHeight = v) },
)

// ---- Moves: ready-made animations that keep to the length of their clip

/** What the camera does. [zoom], [dx] and [dy] say where it goes. */
enum class Moves(val label: String, val zoom: Int = 0, val dx: Int = 0, val dy: Int = 0) {
    ZOOM_IN("Zoom in", zoom = 1), ZOOM_OUT("Zoom out", zoom = -1), LEFT("Pan left", dx = -1), RIGHT("Pan right", dx = 1), UP("Pan up", dy = -1), DOWN("Pan down", dy = 1)
}

/** [span] is how far it goes, as a part of the picture. [us] is how long it takes, 0 for as long as the clip. */
@Serializable
data class Move(val kind: Moves, val span: Float = .2f, val us: Long = 0, val ease: Ease = Ease.LINEAR)

fun Move.lengthUs(clip: Clip): Long = if (us <= 0) clip.durationUs else minOf(us, clip.durationUs)

/** The clip as its [Clip.move] leaves it at [us] on the timeline. */
fun Clip.moving(us: Long): Clip {
    val m = move ?: return this
    val k = m.ease.of(((us - startUs).toDouble() / m.lengthUs(this).coerceAtLeast(1)).toFloat())
    if (m.kind.zoom != 0) return copy(scale = scale * (1 + m.span * if (m.kind.zoom > 0) k else 1 - k))
    // Just large enough that no edge comes into view. The picture goes the other way than the camera
    val off = m.span * (.5f - k)
    return copy(scale = scale * (1 + m.span), x = x + off * m.kind.dx, y = y + off * m.kind.dy)
}

/** Everything that moves at [us] applied. */
fun Clip.shownAt(us: Long): Clip = at(us).moving(us).let { c -> if (c.masks.none { it.pattern != null }) c else c.copy(masks = c.masks.map { it.playing(us - originUs) }) }

/** The same move as keyframes. */
fun Clip.moveToKeys(): Clip {
    val m = move ?: return this
    val a = inUs; val b = inUs + m.lengthUs(this)
    val new = clipDials.filter { it.id == SCALE || it.id == PLACE && m.kind.zoom == 0 }.associate { d ->
        val old = keys[d.id].orEmpty()
        fun key(us: Long, ease: Ease) = Key(us, d.get(shownAt(us + originUs)), ease)
        d.id to (old.filter { it.us != a && it.us != b }.map { key(it.us, it.ease) } + key(a, if (m.ease.start) Ease.OUT else Ease.LINEAR) + key(b, if (m.ease.end) Ease.IN else Ease.LINEAR)).sortedBy { it.us }
    }
    return copy(move = null, keys = keys + new)
}

// ---- Transitions

enum class Cut(val label: String) { CROSSFADE("Crossfade"), BLACK("Fade to black"), WHITE("Fade to white"), FLASH("White flash") }

@Serializable
data class Transition(val kind: Cut, val us: Long = 500_000, val ease: Ease = Ease.LINEAR)

const val MIN_TRANSITION = 50_000L

fun touches(a: Timed, b: Timed) = abs(b.startUs - a.endUs) < 1000

/** A transition over the cut between two clips, no longer than both have room for: half of it lies on each side. */
class Join(val t: Transition, val halfUs: Long)

fun joinOf(a: Clip?, b: Clip?): Join? = b?.join?.takeIf { a != null && touches(a, b) }?.let { Join(it, minOf(it.us, a!!.durationUs, b.durationUs) / 2) }

/** What a transition does to a picture: [alpha] of (color * [keep] + [add]). */
data class Veil(val alpha: Float = 1f, val keep: Float = 1f, val add: Float = 0f) {
    /** [k] goes from 0, where the picture is gone, to 1. */
    fun under(kind: Cut, k: Float): Veil = when (kind) {
        Cut.CROSSFADE -> copy(alpha = alpha * k)
        Cut.BLACK -> copy(keep = keep * k, add = add * k)
        Cut.WHITE -> copy(keep = keep * k, add = add * k + 1 - k)
        Cut.FLASH -> copy(add = add + 1 - k)
    }
}

/** Part of a flash that comes before the cut. */
private const val FLASH_LEAD = .2f

/** The transitions of a clip at [us], except for crossfades with its neighbours, which need both pictures. */
fun Placed.veil(us: Long): Veil {
    var v = Veil()
    val length = clip.durationUs
    val a = if (from == null) clip.enter else null
    val b = if (to == null) clip.leave else null
    val fit = ((a?.us ?: 0) + (b?.us ?: 0)).let { if (it > length) length / it.toDouble() else 1.0 }
    fun part(t: Long, of: Double) = if (of <= 0) 1f else (t / of).toFloat()
    a?.let { v = v.under(it.kind, it.ease.of(part(us - startUs, it.us * fit))) }
    b?.let { v = v.under(it.kind, 1 - it.ease.of(1 - part(endUs - us, it.us * fit))) }
    from?.takeIf { it.t.kind != Cut.CROSSFADE }?.let { j -> v = v.under(j.t.kind, j.t.ease.of(part(us - startUs, j.halfUs * if (j.t.kind == Cut.FLASH) 2.0 * (1 - FLASH_LEAD) else 1.0))) }
    to?.takeIf { it.t.kind != Cut.CROSSFADE }?.let { j -> v = v.under(j.t.kind, 1 - j.t.ease.of(1 - part(endUs - us, j.halfUs * if (j.t.kind == Cut.FLASH) 2.0 * FLASH_LEAD else 1.0))) }
    return v
}

/** How much of the later clip shows in a crossfade with the one before it. */
fun Placed.weight(us: Long): Float = from!!.let { j -> j.t.ease.of(((us - startUs + j.halfUs).toDouble() / (2 * j.halfUs).coerceAtLeast(1)).toFloat()) }

// ---- Frames around the picture

enum class FrameKind(val label: String) { NONE("None"), ROUNDED("Rounded"), FILM("Film"), BARS("Black bars"), POLAROID("Polaroid"), CAMERA("Viewfinder") }

/** Lengths are fractions of the short side of the canvas, so corners and borders look the same in every format. */
@Serializable
data class VideoFrame(
    val kind: FrameKind = FrameKind.NONE,
    val size: Float = .05f,
    val radius: Float = .08f,
    val color: Int = 0xFF000000.toInt(),
    val opacity: Float = 1f,
    /** In front of texts and captions. */
    val above: Boolean = false,
)

/** How each frame starts out. */
fun FrameKind.start(above: Boolean = false): VideoFrame = when (this) {
    FrameKind.NONE, FrameKind.ROUNDED -> VideoFrame(this)
    FrameKind.FILM -> VideoFrame(this, size = .11f, radius = .04f, color = 0xFF0B0A09.toInt())
    FrameKind.BARS -> VideoFrame(this, size = .16f)
    FrameKind.POLAROID -> VideoFrame(this, size = .06f, radius = 0f, color = 0xFFF6F3EC.toInt())
    FrameKind.CAMERA -> VideoFrame(this, size = .07f, color = 0xFFFFFFFF.toInt())
}.copy(above = above)

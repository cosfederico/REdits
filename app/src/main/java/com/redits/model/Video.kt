package com.redits.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max

/** A row of videos. Its clips lie where their [Clip.startUs] says and never overlap each other. */
@Serializable
data class VideoTrack(
    val id: String = newId(),
    val clips: List<Clip> = emptyList(),
    /** All clips share one look. */
    val syncAll: Boolean = false,
    val muted: Boolean = false,
    val hidden: Boolean = false,
)

/** Id of the main video, the track behind all others. */
const val MAIN = "main"

/** A clip with its track and the transitions it shares with its neighbours. */
class Placed(val clip: Clip, val track: String, val from: Join? = null, val to: Join? = null) : Timed {
    override val startUs: Long get() = clip.startUs
    override val endUs: Long get() = clip.endUs
    /** Where the first moment of its file would be. */
    val zeroUs: Long get() = startUs - clip.inUs
    /** How long before its start and after its end the clip already or still shows in a crossfade. */
    val leadUs: Long get() = from?.takeIf { it.t.kind == Cut.CROSSFADE }?.halfUs ?: 0
    val trailUs: Long get() = to?.takeIf { it.t.kind == Cut.CROSSFADE }?.halfUs ?: 0
    operator fun contains(us: Long) = us in startUs until endUs
    fun shows(us: Long) = us in startUs - leadUs until endUs + trailUs
}

/** All video tracks, back to front, so the main one comes first. */
val Project.tracks: List<VideoTrack> get() = listOf(VideoTrack(MAIN, clips, videoSync, videoMuted, videoHidden)) + overlays

/** Puts [l] in place of all tracks. The first one is the main video, and the one that was hands its id over to it. */
fun Project.withTracks(l: List<VideoTrack>): Project {
    val first = l[0]
    // Masks go on using the track they were made with
    fun new(id: String?) = if (id == MAIN) first.id else if (id == first.id) MAIN else id
    val p = copy(clips = first.clips, videoSync = first.syncAll, videoMuted = first.muted, videoHidden = first.hidden, overlays = l.drop(1).map { if (it.id == MAIN) it.copy(id = first.id) else it })
    return if (first.id == MAIN || allClips.none { c -> c.masks.any { it.matte?.track != null } }) p else p.eachClip { c -> c.copy(masks = c.masks.map { m -> m.copy(matte = m.matte?.let { it.copy(track = new(it.track)) }) }) }
}

/** The clips of all tracks, back to front. */
fun Project.placed(): List<Placed> = tracks.flatMap { t ->
    t.clips.mapIndexed { i, c -> Placed(c, t.id, joinOf(t.clips.getOrNull(i - 1), c), joinOf(c, t.clips.getOrNull(i + 1))) }
}

/** The moment [part] of the way through, or the middle of the clip nearest to that when there is no picture. */
fun Project.coverUs(part: Double = .5): Long {
    val mid = (durationUs * part).toLong()
    val seen = tracks.filter { !it.hidden }.flatMap { it.clips }
    return if (seen.isEmpty() || seen.any { mid in it.startUs until it.endUs }) mid else seen.minBy { if (it.startUs > mid) it.startUs - mid else mid - it.endUs }.let { (it.startUs + it.endUs) / 2 }
}

/** Lays the clips of a track one after the other, from the very start on. */
fun Project.closeGaps(track: String): Project = onTrack(track) { l -> var at = 0L; l.map { c -> c.copy(startUs = at).also { at = it.endUs } } }

/** Projects from before 3.0 only knew the order of the clips of the main video. */
fun Project.upgraded(): Project = if (loose) this else closeGaps(MAIN).copy(loose = true)

val Project.allClips: List<Clip> get() = clips + overlays.flatMap { it.clips }
fun Project.trackOf(clip: String): String? = if (clips.any { it.id == clip }) MAIN else overlays.find { t -> t.clips.any { it.id == clip } }?.id
fun Project.clipsOf(track: String): List<Clip> = if (track == MAIN) clips else overlays.find { it.id == track }?.clips.orEmpty()
fun Project.synced(track: String): Boolean = if (track == MAIN) videoSync else overlays.any { it.id == track && it.syncAll }

/** Changes the clips of a track and nothing else. */
fun Project.onTrack(track: String, f: (List<Clip>) -> List<Clip>): Project {
    fun new(l: List<Clip>) = f(l).sortedBy { it.startUs }
    return if (track == MAIN) copy(clips = new(clips)) else copy(overlays = overlays.map { if (it.id == track) it.copy(clips = new(it.clips)) else it })
}

fun Project.eachClip(f: (Clip) -> Clip): Project = copy(clips = clips.map(f), overlays = overlays.map { it.copy(clips = it.clips.map(f)) })

/** Everything about the picture as in [o]. */
fun Clip.look(o: Clip): Clip = copy(crop = o.crop, fill = o.fill, scale = o.scale, x = o.x, y = o.y, rotation = o.rotation, adjust = o.adjust, opacity = o.opacity, blend = o.blend, masks = o.masks.shifted(inUs - o.inUs), move = o.move,
    keys = (o.keys - SOUND_DIALS).shifted(inUs - o.inUs) + keys.filterKeys { it in SOUND_DIALS })

/**
 * The clip with the file [m] in the place of [old], as long as before if that is long enough. The same footage goes on where it
 * was, other footage starts at its beginning.
 */
fun Clip.over(m: Media, old: Media?): Clip {
    val from = if (old != null && m.like(old)) inUs.coerceIn(0, maxOf(0, m.durationUs - durationUs)) else if (m.isImage) IMAGE_US / 2 else 0
    return copy(mediaId = m.id, inUs = from, outUs = minOf(from + durationUs, m.durationUs), keys = keys.shifted(from - inUs), masks = masks.shifted(from - inUs))
}

/** Changes a clip. On a synced track all others then look like it. */
fun Project.restyleClip(id: String, f: (Clip) -> Clip): Project {
    val track = trackOf(id) ?: return this
    val new = f(clipsOf(track).first { it.id == id })
    return onTrack(track) { l -> l.map { if (it.id == id) new else if (synced(track)) it.look(new) else it } }
}

/** With [on] all clips of the track take the look of the clip [like], or of the first one. */
fun Project.syncVideo(track: String, on: Boolean, like: String? = null): Project {
    val p = if (track == MAIN) copy(videoSync = on) else copy(overlays = overlays.map { if (it.id == track) it.copy(syncAll = on) else it })
    val look = clipsOf(track).let { l -> l.find { it.id == like } ?: l.firstOrNull() }
    return if (!on || look == null) p else p.onTrack(track) { l -> l.map { it.look(look) } }
}

/** Free time from [us] on, 0 when something is there already. */
fun List<Span>.room(us: Long): Long = if (any { us >= it.from && us < it.to }) 0 else (filter { it.from >= us }.minOfOrNull { it.from } ?: Long.MAX_VALUE) - us

/** Start nearest to [want] where [length] fits between the others. */
fun List<Span>.nearest(want: Long, length: Long): Long =
    (listOf(maxOf(0, want)) + flatMap { listOf(it.to, it.from - length) }).filter { s -> s >= 0 && none { s < it.to && it.from < s + length } }.minBy { abs(it - want) }

/**
 * Adds clips to a track: at [us] for as long as there is room, or at the end when there is none. In the main video they only go
 * into a gap; behind the last clip they follow on that.
 */
fun Project.addTo(track: String, new: List<Clip>, us: Long): Project {
    val look = clipsOf(track).firstOrNull().takeIf { synced(track) }
    val clips = new.map { c -> look?.let(c::look) ?: c }
    var at = if (track == MAIN) minOf(us, clipsUs) else us
    return onTrack(track) { l ->
        clips.fold(l) { out, c ->
            val room = out.map { it.span }.room(at)
            val put = if (room >= 100_000) c.copy(startUs = at, outUs = c.inUs + minOf(c.durationUs, room)) else c.copy(startUs = out.maxOf { it.endUs })
            at = put.endUs
            out + put
        }
    }
}

/** Cuts a clip in two that look as before. */
fun Project.splitClip(id: String, us: Long): Project {
    val c = allClips.find { it.id == id }?.moveToKeys() ?: return this
    if (us - c.startUs < frameUs * 9 / 10 || c.endUs - us < frameUs * 9 / 10) return this
    val at = c.inUs + us - c.startUs
    return onTrack(trackOf(id)!!) { l -> l.flatMap { if (it.id == id) listOf(c.copy(outUs = at, fadeOutUs = 0, leave = null), c.copy(id = newId(), startUs = us, inUs = at, fadeInUs = 0, enter = null, join = null)) else listOf(it) } }
}

/** Puts a copy behind a clip in its track, at the first place where it fits. */
fun Project.duplicate(c: Clip): Pair<Project, Clip> {
    val track = trackOf(c.id)!!
    val new = c.copy(id = newId(), join = null, startUs = clipsOf(track).map { it.span }.gap(c.endUs, c.durationUs))
    return onTrack(track) { it + new } to new
}

/** Moves a track to the place [to] among [tracks]. The one that ends up first is the main video. Same project when it is there already. */
fun Project.moveTrack(id: String, to: Int): Project {
    val l = tracks
    val i = l.indexOfFirst { it.id == id }
    return if (i < 0 || i == to || to !in l.indices) this else withTracks(l.toMutableList().apply { add(to, removeAt(i)) })
}

/** Moves a track in front of ([by] 1) or behind (-1) the next one. Same project when there is none. */
fun Project.reorderTrack(id: String, by: Int): Project = moveTrack(id, tracks.indexOfFirst { it.id == id } + by)

/**
 * Moves a clip to [us] in the track [to], which is made in front of all others when there is none with that id. Where another
 * clip is in the way it goes to the nearest free place, and held over the middle of one it takes that place: within a track the
 * clips in between close up behind it, in another track the later ones make room.
 */
fun Project.moveClip(id: String, to: String, us: Long): Project {
    val c = allClips.find { it.id == id } ?: return this
    val from = trackOf(id)
    val p = onTrack(from!!) { l -> l.filter { it.id != id } }
    if (p.tracks.none { it.id == to }) return p.copy(overlays = p.overlays + VideoTrack(to, listOf(c.copy(startUs = max(0, us)))))
    val new = p.clipsOf(to).firstOrNull().takeIf { p.synced(to) && to != from }?.let(c::look) ?: c
    val length = c.durationUs
    val mid = max(0, us) + length / 2
    return p.onTrack(to) { l ->
        val hit = l.find { mid in it.startUs until it.endUs }
        val behind = hit != null && mid >= hit.startUs + hit.durationUs / 2
        val right = hit != null && hit.startUs > c.startUs
        val between = if (hit == null || to != from) emptyList() else if (right) l.filter { it.startUs > c.startUs && (it.startUs < hit.startUs || behind && it.id == hit.id) }
            else l.filter { it.startUs < c.startUs && (it.startUs > hit.startUs || !behind && it.id == hit.id) }
        if (between.isNotEmpty()) {
            val put = if (right) between.last().endUs - length else between.first().startUs
            l.map { if (it in between) it.copy(startUs = it.startUs + if (right) -length else length) else it } + new.copy(startUs = put)
        } else if (hit != null && to != from) {
            val put = if (behind) hit.endUs else hit.startUs
            var at = put + length
            l.map { if (it.startUs < put) it else it.copy(startUs = max(at, it.startUs)).also { k -> at = k.endUs } } + new.copy(startUs = put)
        } else l + new.copy(startUs = l.map { it.span }.nearest(us, length))
    }
}

/** Without transitions to a clip that is not next to it any more. */
fun List<Clip>.parted(): List<Clip> = mapIndexed { i, c -> if (c.join == null || i > 0 && touches(this[i - 1], c)) c else c.copy(join = null) }

/** Snaps both ends of the clip [id] of a track, or of all its clips, to the other tracks, the music and cuts in the footage. */
fun Project.snapClips(track: String, id: String?, media: Map<String, Media>, range: Long): Pair<Project, List<Edge>> {
    val row = clipsOf(track)
    val own = if (snap.scenes) row.flatMap { c -> media[c.mediaId]?.scenes.orEmpty().map { Marker(c.zeroUs + it, MarkerKind.SCENE) } } else emptyList()
    val (spans, edges) = (onTrack(track) { emptyList() }.markers(media) + own).snapRow(row.map { it.span }, range, frameUs, id?.let { row.indexOfFirst { c -> c.id == it } }) { i ->
        row[i].zeroUs.let { z -> maxOf(0, z)..z + (media[row[i].mediaId]?.durationUs ?: row[i].outUs) }
    }
    return onTrack(track) { l -> l.zip(spans) { c, s -> c.copy(startUs = s.from, inUs = s.from - c.zeroUs, outUs = s.to - c.zeroUs) } } to edges
}

// ---- Captions stay on the footage they were spoken over

/** The clip heard at [us]: the main video, unless that is silent and another one is not. */
private fun Project.speaker(us: Long, all: List<Placed>, media: Map<String, Media>): Placed? {
    val here = all.filter { us in it }
    val loud = here.filter { p -> !p.clip.muted && media[p.clip.mediaId]?.hasAudio != false && if (p.track == MAIN) !videoMuted else overlays.none { it.id == p.track && it.muted } }
    return loud.firstOrNull { it.track == MAIN } ?: loud.lastOrNull() ?: here.firstOrNull { it.track == MAIN }
}

/** [new], which has the same captions as this but other clips, with every caption moved along with its clip. */
fun Project.following(new: Project, media: Map<String, Media> = emptyMap()): Project {
    if (captions.items.isEmpty()) return new
    val old = placed()
    val now = new.placed().associateBy { it.clip.id }
    val moved = captions.items.mapNotNull { c ->
        // Anchor on whatever part of the caption survives the edit
        val spoken = listOf(c.startUs, (c.startUs + c.endUs) / 2, c.endUs - 1).mapNotNull { us -> speaker(us, old, media)?.let { us to it } }
        if (spoken.isEmpty()) return@mapNotNull c
        val (was, to) = spoken.firstNotNullOfOrNull { (us, p) -> now[p.clip.id]?.takeIf { us - p.zeroUs in it.clip.inUs until it.clip.outUs }?.let { p to it } } ?: return@mapNotNull null
        val s = c.shift(to.zeroUs - was.zeroUs)
        val from = if (c.startUs >= was.startUs) maxOf(s.startUs, to.startUs) else maxOf(s.startUs, 0)
        val end = if (c.endUs <= was.endUs) minOf(s.endUs, to.endUs) else s.endUs
        val words = s.words.filter { it.endUs > from && it.startUs < end }
        if (words.isEmpty() || end - from < MIN_CAPTION_US * 9 / 10) null else s.copy(startUs = from, endUs = end, words = words)
    }
    return new.copy(captions = new.captions.copy(items = moved.sortedBy { it.startUs }.withoutOverlap()))
}

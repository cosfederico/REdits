package com.redits.model

import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Further videos over the main one. Its clips lie where their [Clip.startUs] says and never overlap each other. */
@Serializable
data class VideoTrack(
    val id: String = newId(),
    val clips: List<Clip> = emptyList(),
    /** All clips share one look. */
    val syncAll: Boolean = false,
    val muted: Boolean = false,
    val hidden: Boolean = false,
)

/** Id of the main video, whose clips follow one another without gaps. */
const val MAIN = "main"

/** A clip of any track where it lies on the timeline. */
class Placed(val clip: Clip, override val startUs: Long, val track: String) : Timed {
    override val endUs: Long get() = startUs + clip.durationUs
    /** Where the first moment of its file would be. */
    val zeroUs: Long get() = startUs - clip.inUs
    operator fun contains(us: Long) = us in startUs until endUs
}

/** The clips of all tracks, back to front. */
fun Project.placed(): List<Placed> {
    var s = 0L
    return clips.map { c -> Placed(c, s, MAIN).also { s += c.durationUs } } + overlays.flatMap { t -> t.clips.map { Placed(it, it.startUs, t.id) } }
}

val Project.allClips: List<Clip> get() = clips + overlays.flatMap { it.clips }
fun Project.trackOf(clip: String): String? = if (clips.any { it.id == clip }) MAIN else overlays.find { t -> t.clips.any { it.id == clip } }?.id
fun Project.clipsOf(track: String): List<Clip> = if (track == MAIN) clips else overlays.find { it.id == track }?.clips.orEmpty()
fun Project.synced(track: String): Boolean = if (track == MAIN) videoSync else overlays.any { it.id == track && it.syncAll }

/** Changes the clips of a track and nothing else. */
fun Project.onTrack(track: String, f: (List<Clip>) -> List<Clip>): Project =
    if (track == MAIN) copy(clips = f(clips)) else copy(overlays = overlays.map { if (it.id == track) it.copy(clips = f(it.clips).sortedBy { c -> c.startUs }) else it })

fun Project.eachClip(f: (Clip) -> Clip): Project = copy(clips = clips.map(f), overlays = overlays.map { it.copy(clips = it.clips.map(f)) })

/** Everything about the picture as in [o]. */
fun Clip.look(o: Clip): Clip = copy(crop = o.crop, fill = o.fill, scale = o.scale, x = o.x, y = o.y, rotation = o.rotation, adjust = o.adjust, opacity = o.opacity, blend = o.blend, masks = o.masks)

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
 * Adds clips to a track: at [us] for as long as there is room, or at the end when there is none. The main video has no gaps, so
 * there they always go to the end.
 */
fun Project.addTo(track: String, new: List<Clip>, us: Long): Project {
    val look = clipsOf(track).firstOrNull().takeIf { synced(track) }
    val clips = new.map { c -> look?.let(c::look) ?: c }
    if (track == MAIN) return onTrack(track) { it + clips }
    var at = us
    return onTrack(track) { l ->
        clips.fold(l) { out, c ->
            val room = out.map { it.span }.room(at)
            val put = if (room >= 100_000) c.copy(startUs = at, outUs = c.inUs + minOf(c.durationUs, room)) else c.copy(startUs = out.maxOf { it.endUs })
            at = put.endUs
            out + put
        }
    }
}

/** Cuts a clip that lies on an overlay track. */
fun Project.splitOverlay(id: String, us: Long): Project {
    val c = overlays.flatMap { it.clips }.find { it.id == id } ?: return this
    if (us - c.startUs < frameUs * 9 / 10 || c.endUs - us < frameUs * 9 / 10) return this
    val at = c.inUs + us - c.startUs
    return onTrack(trackOf(id)!!) { l -> l.flatMap { if (it.id == id) listOf(c.copy(outUs = at, fadeOutUs = 0), c.copy(id = newId(), startUs = us, inUs = at, fadeInUs = 0)) else listOf(it) } }
}

/** Puts a copy behind a clip of an overlay track, at the first place where it fits. */
fun Project.duplicateOverlay(c: Clip): Pair<Project, Clip> {
    val track = trackOf(c.id)!!
    val new = c.copy(id = newId(), startUs = clipsOf(track).map { it.span }.gap(c.endUs, c.durationUs))
    return onTrack(track) { it + new } to new
}

/** Moves a track in front of ([by] 1) or behind (-1) the next one. Same project when there is none. */
fun Project.reorderTrack(id: String, by: Int): Project {
    val i = overlays.indexOfFirst { it.id == id }
    if (i < 0 || i + by !in overlays.indices) return this
    return copy(overlays = overlays.toMutableList().apply { add(i + by, removeAt(i)) })
}

/** Snaps both ends of the clip [id] of an overlay track, or of all its clips, to the other tracks, the music and cuts in the footage. */
fun Project.snapOverlay(track: String, id: String?, media: Map<String, Media>, range: Long): Pair<Project, List<Edge>> {
    val row = clipsOf(track)
    val own = if (snap.scenes) row.flatMap { c -> media[c.mediaId]?.scenes.orEmpty().map { Marker(c.zeroUs + it, MarkerKind.SCENE) } } else emptyList()
    val (spans, edges) = (copy(overlays = overlays.filter { it.id != track }).markers(media) + own).snapRow(row.map { it.span }, range, frameUs, id?.let { row.indexOfFirst { c -> c.id == it } }) { i ->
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

package com.redits

import com.redits.model.*
import org.junit.Assert.*
import org.junit.Test

private const val S = 1_000_000L

class VideoTest {
    private fun clip(id: String, at: Long, from: Long, to: Long, media: String = "o") = Clip(id, media, from, to, startUs = at)
    private fun cap(id: String, a: Long, b: Long) = Caption(id, a, b, listOf(Word("$id-w", "w", a, b)))
    private val media = mapOf("m" to Media("m", "", "m", true, 60 * S), "o" to Media("o", "", "o", true, 20 * S, scenes = listOf(3 * S, 5 * S)), "silent" to Media("silent", "", "s", true, 60 * S, hasAudio = false))
    /** Ten seconds of video, and over it b-roll at 2..4 s and 6..7 s. */
    private val p = Project(name = "p", clips = listOf(Clip("a", "m", 0, 10 * S)), overlays = listOf(VideoTrack("t", listOf(clip("x", 2 * S, 0, 2 * S), clip("y", 6 * S, 0, S)))))
    private fun Project.spans(track: String = "t") = clipsOf(track).map { it.startUs to it.endUs }

    @Test fun newVideosTakeTheFreeSpaceOrGoToTheEnd() {
        fun add(us: Long, vararg seconds: Int, to: String = "t") = p.addTo(to, seconds.mapIndexed { i, s -> Clip("n$i", "o", 0, s * S) }, us)
        // Cut where the next one starts
        assertEquals(listOf(2 * S to 4 * S, 5 * S to 6 * S, 6 * S to 7 * S), add(5 * S, 9).spans())
        // On top of another one there is no room
        assertEquals(7 * S to 16 * S, add(3 * S, 9).spans().last())
        // Several follow each other as long as that works
        assertEquals(listOf(4 * S to 5 * S, 5 * S to 6 * S, 7 * S to 9 * S), add(4 * S, 1, 3, 2).spans().filter { it !in p.spans() })
        assertEquals(20 * S to 21 * S, add(20 * S, 1).spans().last())
        // The main video has no gaps
        assertEquals(listOf("a", "n0"), add(S, 1, to = MAIN).clips.map { it.id })
    }

    @Test fun clipsFindTheNearestPlaceBetweenOthers() {
        val row = listOf(Span(2 * S, 4 * S), Span(6 * S, 7 * S))
        assertEquals(0, row.nearest(-S, S)); assertEquals(4 * S, row.nearest(3 * S + 900_000, S)); assertEquals(S, row.nearest(2 * S, S))
        // Two seconds fit exactly between the others, three only behind them
        assertEquals(4 * S, row.nearest(5 * S, 2 * S)); assertEquals(7 * S, row.nearest(5 * S, 3 * S))
    }

    @Test fun syncedTracksShareTheLook() {
        val one = p.restyleClip("x") { it.copy(opacity = .5f, blend = Blend.SCREEN, crop = Crop(.1f), scale = .4f) }
        assertEquals(listOf(.5f, 1f), one.clipsOf("t").map { it.opacity }); assertEquals(p.clips, one.clips)
        val synced = one.syncVideo("t", true, "x")
        assertEquals(1, synced.clipsOf("t").map { it.copy(id = "", inUs = 0, outUs = 0, startUs = 0) }.toSet().size)
        val both = synced.restyleClip("y") { it.copy(x = .3f, gainDb = -3f) }
        assertEquals(listOf(.3f, .3f), both.clipsOf("t").map { it.x }); assertEquals(listOf(0f, -3f), both.clipsOf("t").map { it.gainDb })
        assertEquals(p.spans(), both.spans())
        // What comes later joins in, unless it is switched off
        assertEquals(.3f, both.addTo("t", listOf(Clip("n", "o", 0, S)), 9 * S).clipsOf("t").last().x)
        assertEquals(0f, both.syncVideo("t", false).addTo("t", listOf(Clip("n", "o", 0, S)), 9 * S).clipsOf("t").last().x)
    }

    @Test fun captionsFollowTheVideoThatSpeaks() {
        val q = p.copy(captions = CaptionTrack(items = listOf(cap("c", 2 * S + S / 2, 3 * S))))
        fun moved(r: Project) = r.following(r.onTrack("t") { l -> l.map { if (it.id == "x") it.copy(startUs = it.startUs + S) else it } }, media).captions.items.singleOrNull()?.startUs
        // Sound of the main video wins
        assertEquals(2 * S + S / 2, moved(q))
        val muted = q.copy(videoMuted = true)
        assertEquals(3 * S + S / 2, moved(muted)); assertEquals(3 * S + S / 2, moved(q.copy(clips = listOf(Clip("a", "silent", 0, 10 * S)))))
        assertEquals(2 * S + S / 2, moved(muted.copy(overlays = muted.overlays.map { it.copy(muted = true) })))
        // A slide takes them along and cuts them at the edge, in both kinds of track
        fun slide(r: Project, id: String, by: Long) = r.following(r.onTrack(r.trackOf(id)!!) { l -> l.map { if (it.id == id) it.slide(by, 60 * S) else it } }, media).captions.items.map { it.startUs to it.endUs }
        assertEquals(listOf(2 * S + 200_000 to 2 * S + 700_000), slide(muted, "x", 300_000))
        assertEquals(listOf(2 * S to 2 * S + 200_000), slide(muted, "x", 800_000)); assertEquals(emptyList<Any>(), slide(muted, "x", 2 * S))
        assertEquals(listOf(S to S + S / 2), slide(q, "a", S + S / 2)); assertEquals(listOf(2 * S + S / 2 to 3 * S), slide(q, "x", S))
        // Trims of the main video leave captions of the other one alone
        assertEquals(2 * S + S / 2, muted.withClips(listOf(Clip("a", "m", 5 * S, 10 * S)), true, media).captions.items.single().startUs)
    }

    @Test fun overlayClipsSplitCopyAndSnap() {
        val s = p.splitOverlay("x", 3 * S).clipsOf("t")
        assertEquals(listOf(0L to S, S to 2 * S, 0L to S), s.map { it.inUs to it.outUs }); assertEquals(listOf(2 * S, 3 * S, 6 * S), s.map { it.startUs })
        assertEquals(3, p.splitAll(3 * S).clipsOf("t").size)
        val (q, c) = p.duplicateOverlay(p.clipsOf("t")[0]); assertEquals(4 * S, c.startUs); assertEquals(3, q.clipsOf("t").size)
        assertEquals(listOf(0L, 2 * S, 4 * S, 6 * S, 7 * S, 10 * S), p.markers(media).map { it.us })
        // Footage from 1 s on, so the cut at 3 s of the file is at 4 s
        val far = p.copy(clips = listOf(Clip("a", "m", 0, 2 * S - 90_000), Clip("b", "m", 0, 9 * S)), overlays = listOf(VideoTrack("t", listOf(clip("x", 2 * S, S, 2 * S + 900_000)))))
        assertEquals(listOf(2 * S - 90_000 to 4 * S), far.snapOverlay("t", "x", media, 200_000).first.spans())
        assertEquals(910_000, far.snapOverlay("t", null, media, 200_000).first.clipsOf("t")[0].inUs)
        // A clip of the main video snaps to an edge in the other track
        assertEquals(2 * S, far.snapClips("a", media, 100_000, false).first.clips[0].outUs)
    }

    @Test fun tracksReorderAndEmptyOnesGo() {
        val two = p.copy(overlays = p.overlays + VideoTrack("u", listOf(clip("z", 0, 0, S))))
        assertEquals(listOf("u", "t"), two.reorderTrack("t", 1).overlays.map { it.id }); assertSame(two, two.reorderTrack("u", 1)); assertSame(two, two.reorderTrack("", 1))
        assertEquals(listOf("t"), two.onTrack("u") { emptyList() }.tidy().overlays.map { it.id })
        assertEquals(setOf("m", "o"), p.mediaIds()); assertEquals(12 * S, p.onTrack("t") { it + clip("z", 11 * S, 0, S) }.durationUs)
    }
}

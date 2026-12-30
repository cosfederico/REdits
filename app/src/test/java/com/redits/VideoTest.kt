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
        // In the main video they follow the last one, unless there is a gap
        assertEquals(listOf(0L to 10 * S, 10 * S to 11 * S), add(30 * S, 1, to = MAIN).spans(MAIN))
        assertEquals(S to 2 * S, p.copy(clips = listOf(clip("a", 5 * S, 0, 5 * S))).addTo(MAIN, listOf(Clip("n", "o", 0, S)), S).spans(MAIN).first())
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
        assertEquals(2 * S + S / 2, muted.following(muted.copy(clips = listOf(Clip("a", "m", 5 * S, 10 * S))), media).captions.items.single().startUs)
    }

    @Test fun overlayClipsSplitCopyAndSnap() {
        val s = p.splitClip("x", 3 * S).clipsOf("t")
        assertEquals(listOf(0L to S, S to 2 * S, 0L to S), s.map { it.inUs to it.outUs }); assertEquals(listOf(2 * S, 3 * S, 6 * S), s.map { it.startUs })
        assertEquals(3, p.splitAll(3 * S).clipsOf("t").size)
        val (q, c) = p.duplicate(p.clipsOf("t")[0]); assertEquals(4 * S, c.startUs); assertEquals(3, q.clipsOf("t").size)
        assertEquals(listOf(0L, 2 * S, 4 * S, 6 * S, 7 * S, 10 * S), p.markers(media).map { it.us })
        // Footage from 1 s on, so the cut at 3 s of the file is at 4 s
        val far = p.copy(clips = listOf(Clip("a", "m", 0, 2 * S - 90_000), Clip("b", "m", 0, 9 * S, startUs = 2 * S - 90_000)), overlays = listOf(VideoTrack("t", listOf(clip("x", 2 * S, S, 2 * S + 900_000)))))
        assertEquals(listOf(2 * S - 90_000 to 4 * S), far.snapClips("t", "x", media, 200_000).first.spans())
        assertEquals(910_000, far.snapClips("t", null, media, 200_000).first.clipsOf("t")[0].inUs)
        // A clip of the main video snaps to an edge in the other track
        assertEquals(2 * S, far.copy(clips = far.clips.take(1)).snapClips(MAIN, "a", media, 100_000).first.clips[0].outUs)
    }

    @Test fun tracksReorderAndEmptyOnesGo() {
        val two = p.copy(overlays = p.overlays + VideoTrack("u", listOf(clip("z", 0, 0, S))))
        assertEquals(listOf("u", "t"), two.reorderTrack("t", 1).overlays.map { it.id }); assertSame(two, two.reorderTrack("u", 1))
        // The one that goes behind all others is the main video from then on, with all that belongs to its track
        val back = two.copy(videoMuted = true).moveTrack("t", 0)
        assertEquals(listOf("x", "y"), back.clips.map { it.id }); assertEquals(listOf(listOf("a"), listOf("z")), back.overlays.map { t -> t.clips.map { it.id } })
        assertEquals(listOf(false, true), listOf(back.videoMuted, back.overlays[0].muted)); assertEquals(two.copy(videoMuted = true).tracks.map { it.clips }, back.moveTrack(MAIN, 1).tracks.map { it.clips })
        assertEquals(listOf("t"), two.onTrack("u") { emptyList() }.tidy().overlays.map { it.id })
        assertEquals(setOf("m", "o"), p.mediaIds()); assertEquals(12 * S, p.onTrack("t") { it + clip("z", 11 * S, 0, S) }.durationUs)
    }

    @Test fun oldProjectsLookTheSame() {
        // Before 3.0 only the order counted, whatever the start said
        val old = Project(name = "p", clips = listOf(clip("a", 7 * S, 0, 2 * S), clip("b", 0, 3 * S, 4 * S)))
        val new = old.upgraded()
        assertEquals(listOf("a", "b"), new.clips.map { it.id }); assertEquals(listOf(0L to 2 * S, 2 * S to 3 * S), new.spans(MAIN)); assertSame(new, new.upgraded())
        // A gap made since then stays
        val gap = new.onTrack(MAIN) { l -> l.map { if (it.id == "b") it.copy(startUs = 9 * S) else it } }
        assertEquals(9 * S, gap.upgraded().clips[1].startUs); assertEquals(10 * S, gap.durationUs); assertEquals(2 * S, gap.closeGaps(MAIN).clips[1].startUs)
    }

    @Test fun clipsMoveFreelyAndTakePlaces() {
        val q = Project(name = "p", clips = listOf(clip("a", 0, 0, 2 * S), clip("b", 2 * S, 0, 3 * S), clip("c", 5 * S, 0, S)), overlays = p.overlays, loose = true)
        fun Project.at(track: String = MAIN) = clipsOf(track).map { it.id to it.startUs / S }
        assertEquals(listOf("a" to 0L, "b" to 2L, "c" to 9L), q.moveClip("c", MAIN, 9 * S).at())
        // Held over the middle of others it takes their place, and nothing else moves
        assertEquals(listOf("c" to 0L, "a" to 1L, "b" to 3L), q.moveClip("c", MAIN, 0).at())
        assertEquals(listOf("b" to 0L, "a" to 3L, "c" to 5L), q.moveClip("a", MAIN, 3 * S).at())
        assertEquals(q, q.moveClip("b", MAIN, 2 * S + S / 10))
        // To another track, where later ones make room, and back
        val over = q.moveClip("b", "t", 2 * S)
        assertEquals(listOf("a" to 0L, "c" to 5L), over.at()); assertEquals(listOf("x" to 2L, "b" to 4L, "y" to 7L), over.at("t"))
        assertEquals(q.at(), over.moveClip("b", MAIN, 2 * S).at())
        val top = q.moveClip("a", "new", 4 * S)
        assertEquals(listOf(MAIN, "t", "new"), top.tracks.map { it.id }); assertEquals(listOf("a" to 4L), top.at("new"))
        for (id in listOf("a", "b", "c", "x")) for (to in listOf(MAIN, "t")) for (us in 0L..100L) q.moveClip(id, to, us * S / 10).tracks.forEach { t -> t.clips.zipWithNext { a, b -> assertTrue("$id $to $us", a.endUs <= b.startUs) } }
    }

    @Test fun anotherFileTakesThePlaceOfAClip() {
        val c = clip("x", 2 * S, 5 * S, 9 * S).copy(scale = .5f, keys = mapOf(OPACITY to listOf(Key(6 * S, listOf(1f)))))
        fun file(us: Long, image: Boolean = false) = Media("n", "", "n", !image, us, isImage = image)
        val old = media.getValue("o")
        // The same footage goes on where it was, also when it lost a moment at its end
        c.over(file(20 * S - 1000), old).let { assertEquals(listOf(5 * S, 9 * S, 2 * S), listOf(it.inUs, it.outUs, it.startUs)); assertEquals("n", it.mediaId); assertEquals(c.keys, it.keys); assertEquals(.5f, it.scale) }
        // Other footage starts at its beginning, and what it has too little of is left empty
        c.over(file(3 * S), old).let { assertEquals(listOf(0L, 3 * S, 2 * S), listOf(it.inUs, it.outUs, it.startUs)); assertEquals(S, it.keys.getValue(OPACITY)[0].us) }
        c.over(file(IMAGE_US, true), old).let { assertEquals(IMAGE_US / 2 to 4 * S, it.inUs to it.durationUs) }
    }

    @Test fun changesHaveNames() {
        val song = AudioClip("m", "s", 0, 0, 5 * S); val text = TextLayer("t", 0, S, listOf(Word("w", "Hi", 0, S)))
        val q = p.copy(audio = listOf(song), texts = listOf(text), captions = CaptionTrack(items = listOf(cap("c", 0, S), cap("d", 2 * S, 3 * S))))
        fun x(f: (Clip) -> Clip) = change(q, q.eachClip { if (it.id == "x") f(it) else it })
        val all = listOf(
            "Move clip" to x { it.copy(startUs = 3 * S) }, "Trim clip" to x { it.copy(outUs = S) }, "Slide clip" to x { it.copy(inUs = S, outUs = 3 * S) }, "Replace clip" to x { it.copy(mediaId = "m") },
            "Clip size" to x { it.copy(scale = 2f) }, "Clip placement" to x { it.copy(scale = 2f, x = .1f) }, "Clip brightness" to x { it.copy(adjust = Adjust(brightness = .1f)) }, "Mute clip" to x { it.copy(muted = true) },
            "Clip transition" to x { it.copy(join = Transition(Cut.BLACK)) }, "Add mask to clip" to x { it.copy(masks = listOf(Mask())) }, "Add opacity keyframe to clip" to x { it.toggleKey(OPACITY, 2 * S, 0) },
            "Volume of 3 clips" to change(q, q.eachClip { it.copy(gainDb = 3f) }), "Delete clip" to change(q, q.onTrack("t") { it.drop(1) }), "Add 2 clips" to change(q.copy(overlays = emptyList()), q),
            "Move track" to change(q, q.moveTrack("t", 0)), "Move clip" to change(q, q.moveClip("x", "new", 2 * S)),
            "Song speed" to change(q, q.copy(audio = listOf(song.copy(speed = 2f, outUs = 2 * S)))), "Delete song" to change(q, q.copy(audio = emptyList())),
            "Edit text" to change(q, q.text("t") { it.retext("Ho") }), "Text color" to change(q, q.text("t") { it.copy(style = it.style.copy(color = 1)) }), "Text size" to change(q, q.text("t") { it.copy(style = it.style.copy(size = 9f, width = .1f)) }),
            "Caption outline" to change(q, q.copy(captions = q.captions.copy(style = CaptionStyle(outline = Outline(true))))), "Hide captions" to change(q, q.copy(captions = q.captions.copy(hidden = true))),
            "Move caption" to change(q, q.copy(captions = q.captions.move(q.captions.items[1], 4 * S))), "Film frame" to change(q, q.copy(frame = FrameKind.FILM.start())), "Frame size" to change(q, q.copy(frame = q.frame.copy(size = .2f))),
            "Mute video" to change(q, q.copy(videoMuted = true)), "Hide overlay" to change(q, q.copy(overlays = q.overlays.map { it.copy(hidden = true) })), "Turn off snapping" to change(q, q.copy(snap = SnapTo(on = false))), "Canvas size" to change(q, q.copy(width = 1)),
        )
        all.forEach { (want, got) -> assertEquals(want, got) }
    }

    @Test fun coversShowTheMiddleOrTheClipNearestToIt() {
        assertEquals(5 * S, p.coverUs()); assertEquals(3 * S, p.coverUs(.3))
        // Music goes on after the video
        assertEquals(3 * S, Project(name = "q", clips = listOf(clip("a", 0, 0, S), clip("b", 2 * S, 0, 2 * S)), audio = listOf(AudioClip("m", "s", 0, 0, 20 * S))).coverUs())
        assertEquals(2 * S, Project(name = "q", texts = listOf(TextLayer("t", 0, 4 * S, emptyList()))).coverUs())
    }
}

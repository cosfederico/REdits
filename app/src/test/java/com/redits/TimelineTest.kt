package com.redits

import com.redits.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

private const val S = 1_000_000L

class TimelineTest {
    private fun words(vararg t: String, step: Long = S / 2) =
        t.mapIndexed { i, s -> Word(id = "w$i", text = s, startUs = i * step, endUs = (i + 1) * step) }

    private fun caption(id: String, from: Long, to: Long, text: String = id) =
        Caption(id = id, startUs = from, endUs = to, words = listOf(Word(text = text, startUs = from, endUs = to)))

    private val two = Project(name = "p", clips = listOf(Clip("a", "m", 0, 4 * S), Clip("b", "m", 10 * S, 12 * S))).upgraded()
    /** With these clips one after the other. */
    private fun Project.laid(vararg c: Clip) = following(copy(clips = c.toList()).closeGaps(MAIN))

    @Test fun framesRoundTripAtEveryRate() {
        for (fps in listOf(24000 / 1001.0, 24.0, 25.0, 30000 / 1001.0, 30.0, 60000 / 1001.0, 60.0)) {
            val p = Project(name = "p", fps = fps)
            for (f in 0L..5000L) assertEquals(f, p.frameAt(p.frameToUs(f)))
        }
    }

    @Test fun elementsStartOnTheNearestFrame() {
        val p = Project(name = "p", fps = 30.0)
        for (us in listOf(122_000L, 100_000L, 110_000L, 133_333L)) {
            assertTrue(p.sample(p.toFrame(us)) >= us)
            assertTrue(p.sample(p.toFrame(us) - p.frameUs) < us)
        }
    }

    @Test fun lengthIsWhateverEndsLast() {
        val song = AudioClip("m", "s", 5 * S, 0, 4 * S)
        val text = Caption("c", 10 * S, 11 * S, listOf(Word("w", "w", 10 * S, 11 * S)))
        assertEquals(6 * S, two.durationUs)
        assertEquals(9 * S, two.copy(audio = listOf(song)).durationUs)
        val all = two.copy(audio = listOf(song), captions = CaptionTrack(items = listOf(text)))
        assertEquals(11 * S, all.durationUs); assertEquals(9 * S, all.soundUs)
        assertEquals(11 * S, all.copy(clips = emptyList(), audio = emptyList()).durationUs)
    }

    @Test fun splitKeepsDuration() {
        val p = two.splitClip("a", S)
        assertEquals(listOf(S, 3 * S, 2 * S), p.clips.map { it.durationUs })
        assertEquals(two.durationUs, p.durationUs)
        assertEquals(3, p.clips.map { it.id }.toSet().size)
        assertSame(two, two.splitClip("a", 0))
    }

    @Test fun captionsFollowTheirVideoAndAreNeverLost() {
        val p = two.copy(captions = CaptionTrack(items = listOf(caption("x", S, 2 * S), caption("y", 4 * S, 5 * S)).map { c -> c.copy(mediaId = two.clips.first { c.startUs in it.startUs until it.endUs }.mediaId) }))
        fun Project.starts() = captions.items.map { it.id to it.startUs }
        assertEquals(listOf("x" to S / 2, "y" to 7 * S / 2), p.laid(p.clips[0].copy(inUs = S / 2), p.clips[1]).starts())
        assertEquals(listOf("y" to 0L, "x" to 3 * S), p.laid(p.clips[1], p.clips[0]).starts())
        // Without their video, or where that is trimmed away, they stay where they are
        assertEquals(p.captions, p.following(p.copy(clips = p.clips.drop(1))).captions); assertEquals(p.captions, p.following(p.copy(clips = emptyList())).captions)
        assertEquals(p.captions, p.following(p.copy(clips = listOf(p.clips[0].copy(outUs = p.clips[0].inUs + 3 * S / 2), p.clips[1]))).captions)
        // Those of nobody, or of another video, do not move
        listOf(null, "other").forEach { m -> val q = p.copy(captions = p.captions.copy(items = p.captions.items.map { it.copy(mediaId = m) })); assertEquals(q.captions, q.laid(q.clips[1], q.clips[0]).captions) }
        // Pulled over the start, all words are still there
        val long = p.copy(captions = CaptionTrack(items = listOf(Caption("c", 0, 2 * S, words("a", "b", "c", "d"), mediaId = two.clips[0].mediaId))))
        long.laid(long.clips[0].copy(inUs = 3 * S / 4), long.clips[1]).captions.items.single().let { assertEquals("a b c d", it.text); assertEquals(0L to 5 * S / 4, it.startUs to it.endUs) }
    }

    @Test fun markersPullAndHaveNames() {
        val p = two.copy(snap = SnapTo(cuts = false, scenes = false, beats = false), marks = listOf(Mark("b", 2 * S), Mark("a", S, "Drop")))
        assertEquals(listOf(S, 2 * S), p.markers(emptyMap()).map { it.us }); assertEquals(listOf("a", "b"), p.tidy().marks.map { it.id })
        assertEquals("Add marker", change(two, two.copy(marks = p.marks.take(1)))); assertEquals("Delete marker", change(p, p.copy(marks = p.marks.take(1))))
        assertEquals("Move marker", change(p, p.copy(marks = p.marks.map { if (it.id == "a") it.copy(us = 0) else it }))); assertEquals("Rename marker", change(p, p.copy(marks = p.marks.map { if (it.id == "a") it.copy(name = "") else it })))
        // No clip takes them along
        assertEquals(p.marks, p.laid(p.clips[1]).marks)
    }

    @Test fun spansMergeAndReportGaps() {
        val have = emptyList<Span>().with(Span(5 * S, 7 * S)).with(Span(S, 2 * S)).with(Span(2 * S, 3 * S))
        assertEquals(listOf(Span(S, 3 * S), Span(5 * S, 7 * S)), have)
        assertEquals(listOf(Span(0, S), Span(3 * S, 5 * S), Span(7 * S, 8 * S)), have.missing(Span(0, 8 * S)))
        assertTrue(have.missing(Span(5 * S, 6 * S)).isEmpty())
        assertEquals(listOf(Span(0, 20 * S)), Media("m", "", "", true, 20 * S, hasVoice = true).voice)
    }

    @Test fun fadesAreEqualPowerAndFit() {
        val f = Fade(100.0, 20.0, 40.0)
        assertEquals(listOf(0f, .7071f, 1f, 1f, .7071f, 0f), listOf(0.0, 10.0, 20.0, 60.0, 80.0, 100.0).map { Math.round(f.at(it) * 10000) / 10000f })
        // Longer than the sound: both shrink and meet
        assertEquals(1f, Fade(100.0, 300.0, 100.0).at(75.0), 1e-3f)
        val c = two.copy(clips = listOf(two.clips[0].copy(fadeInUs = 1, fadeOutUs = 2))).splitClip("a", S).clips
        assertEquals(listOf(1L to 0L, 0L to 2L), c.map { it.fadeInUs to it.fadeOutUs })
    }

    @Test fun slideKeepsCutPoints() {
        val a = AudioClip(mediaId = "s", startUs = S, inUs = 2 * S, outUs = 5 * S)
        val b = a.slide(100 * S, 8 * S)
        assertEquals(listOf(S, 4 * S, 5 * S, 8 * S), listOf(b.startUs, b.endUs, b.inUs, b.outUs))
        assertEquals(0L, a.slide(-100 * S, 8 * S).inUs)
    }

    @Test fun speedChangesWhatIsHeardButNotWhere() {
        // Seconds 2 to 10 of a 12 s song, from second 1 of the timeline
        val a = AudioClip("a", "s", S, 2 * S, 10 * S, fadeInUs = S, fadeOutUs = S / 2)
        val m = Media("s", "", "", false, 12 * S, beats = listOf(S, 2 * S, 3 * S, 5 * S))
        val half = a.at(.5f, m.durationUs, true)
        assertEquals(listOf(S, 9 * S, S, S / 2), listOf(half.startUs, half.endUs, half.fadeInUs, half.fadeOutUs))
        assertEquals(Span(2 * S, 6 * S), half.heard)
        // The beats spread out from the start of the item
        fun beats(c: AudioClip) = c.copy(markers = MarkerMode.BEATS).beatTimes(m)
        assertEquals(listOf(S, 2 * S, 4 * S), beats(a)); assertEquals(listOf(S, 3 * S, 7 * S), beats(half))
        // Twice as fast there are only 5 s of song left
        val fast = a.at(2f, m.durationUs, true)
        assertEquals(6 * S, fast.endUs); assertEquals(Span(2 * S, 12 * S), fast.heard)
        assertEquals(a, half.at(1f, m.durationUs, true))
        // The other way the same part is heard and the item changes its length
        val free = a.at(.5f, m.durationUs, false)
        assertEquals(17 * S, free.endUs); assertEquals(a.heard, free.heard); assertEquals(5 * S, a.at(2f, m.durationUs, false).endUs)
        for (v in 50..200) a.at(v / 100f, m.durationUs, true).let { assertEquals(v, it.percent); assertEquals(S, it.startUs); assertTrue(it.heard.to <= m.durationUs && abs(it.heard.from - 2 * S) <= 2) }
    }

    @Test fun splitsAndSlidesWorkAtAnySpeed() {
        val a = AudioClip("a", "s", S, 2 * S, 10 * S, fadeInUs = S, fadeOutUs = S).at(.67f, 12 * S, true)
        val (x, y) = two.copy(audio = listOf(a)).splitAudio("a", 4 * S).audio
        assertEquals(x.endUs, y.startUs); assertEquals(x.outUs, y.inUs); assertEquals(x.heard.to, y.heard.from); assertEquals(a.endUs, y.endUs)
        assertEquals(.67f to .67f, x.speed to y.speed)
        val slid = a.slide(100 * S, a.fromFile(12 * S))
        assertEquals(a.startUs to a.endUs, slid.startUs to slid.endUs); assertEquals(12.0, slid.heard.to / 1e6, 1e-4)
    }

    @Test fun revealStyles() {
        val c = Caption(startUs = 0, endUs = 2 * S, words = words("hello", "this", "is"))
        fun at(r: Reveal, us: Long) = c.reveal(us, CaptionStyle(reveal = r, fadeMs = 200)).toList()
        assertEquals(listOf(0f, 1f, 0f), at(Reveal.WORD, S / 2))
        assertEquals(listOf(1f, 1f, 0f), at(Reveal.CUT, S / 2))
        assertEquals(listOf(1f, .5f, 0f), at(Reveal.FADE, S / 2 + 100_000))
        assertEquals(listOf(0f, 0f, 0f), at(Reveal.ALL, 2 * S))
        // A caption pulled earlier shows its first word at once
        assertEquals(1f, c.copy(words = c.words.map { it.copy(startUs = it.startUs + S / 4) }).reveal(0, CaptionStyle())[0])
    }

    @Test fun splitAndMergeAreInverse() {
        val t = CaptionTrack(items = listOf(Caption(id = "c", startUs = 0, endUs = 2 * S, words = words("a", "b", "c"))))
        val s = t.split("c", 2)
        assertEquals(listOf("a b", "c"), s.items.map { it.text })
        assertEquals(S, s.items[0].endUs)
        assertEquals(t, s.mergeWithNext("c"))
        assertEquals(t, t.split("c", 0))
    }

    @Test fun autoSplitBreaksOnSentencePauseAndSize() {
        val w = words("One", "two.", "Three", "four", "five", "six").mapIndexed { i, x -> if (i == 5) x.copy(startUs = 9 * S, endUs = 10 * S) else x }
        val t = CaptionTrack(items = listOf(Caption(startUs = 0, endUs = 10 * S, words = w)))
        assertEquals(listOf("One two.", "Three four", "five", "six"), t.autoSplit(2) { _, _ -> true }.items.map { it.text })
        assertEquals(t.items[0].words, t.autoSplit(2) { _, _ -> true }.items.flatMap { it.words })
    }

    @Test fun retextKeepsTimings() {
        val c = Caption(startUs = 0, endUs = 2 * S, words = words("hello", "wrld", "again"))
        val fixed = c.retext("hello world again")
        assertEquals(c.words.map { it.startUs }, fixed.words.map { it.startUs })
        assertEquals(c.words.map { it.id }, fixed.words.map { it.id })
        val added = c.retext("hello my dear wrld again")
        assertEquals(listOf("hello", "my", "dear", "wrld", "again"), added.words.map { it.text })
        assertEquals(added.words.map { it.startUs }, added.words.map { it.startUs }.sorted())
        assertEquals(c.words[1], added.words[3])
        assertTrue(c.retext("").words.isEmpty())
    }

    /** One word from [a] to [b], shown until [end]. */
    private fun phrase(id: String, a: Long, b: Long, end: Long) = Caption(id, a, end, listOf(Word("$id-w", "word", a, b)))
    private fun marks(vararg us: Long) = us.map { Marker(it, MarkerKind.BEAT) }

    @Test fun onlyFreeEndsSnap() {
        val t = CaptionTrack(items = listOf(phrase("a", S, 2 * S, 2 * S), phrase("b", 2 * S, 2 * S + S / 2, 3 * S), phrase("c", 5 * S, 5 * S + S / 2, 6 * S)))
        // Every edge has a marker 50 ms away
        val r = t.snapEnds(marks(S + 50_000, 2 * S - 50_000, 3 * S - 50_000, 5 * S + 50_000, 6 * S + 50_000), 200_000, 33_333).items
        assertEquals(listOf(S to 2 * S, 2 * S to 3 * S - 50_000, 5 * S to 6 * S + 50_000), r.map { it.startUs to it.endUs })
        assertEquals(t.items.map { it.words }, r.map { it.words })
        assertEquals(t.items[2], t.snapEnds(marks(3 * S - 50_000, 6 * S + 50_000), 200_000, 33_333, "b").items[2])
    }

    @Test fun endsSnapToBothSides() {
        val t = CaptionTrack(items = listOf(phrase("a", S, 2 * S, 2 * S), phrase("b", 3 * S, 4 * S, 4 * S)))
        assertEquals(2 * S - 200_000..2 * S + 200_000, t.reach(0, 200_000, 33_333))
        // The nearer one wins, also when the caption gets shorter
        val cut = t.snapEnds(marks(2 * S - 140_000, 2 * S + 150_000), 200_000, 33_333).items[0]
        assertEquals(2 * S - 140_000, cut.endUs); assertEquals(cut.endUs, cut.words.last().endUs)
        // Not over the next caption, and the last word still shows
        assertEquals(S + MIN_CAPTION_US..3 * S, t.reach(0, 3 * S, 33_333))
        assertNull(t.landing(0, marks(S + 70_000, 3 * S + 10_000), 3 * S, 33_333))
    }

    @Test fun rowsSnapAtBothEndsWithoutOverlap() {
        val m = marks(S, 2 * S, 3 * S, 4 * S)
        fun snap(range: Long, only: Int?, vararg s: Pair<Long, Long>) = m.snapRow(s.map { Span(it.first, it.second) }, range, 33_333, only).first.map { it.from to it.to }
        assertEquals(listOf(S to 2 * S), snap(200_000, null, S - 100_000 to 2 * S + 100_000))
        // Too far away
        assertEquals(listOf(S - 300_000 to 2 * S), snap(200_000, null, S - 300_000 to 2 * S + 100_000))
        // Ends that touch stay together, both ways
        assertEquals(listOf(S to 2 * S, 2 * S to 3 * S), snap(200_000, null, S to 2 * S + 100_000, 2 * S + 100_000 to 3 * S))
        assertEquals(listOf(S to 2 * S, 2 * S to 3 * S), snap(200_000, null, S to 2 * S - 100_000, 2 * S - 100_000 to 3 * S))
        // On its own an item keeps off its neighbours
        assertEquals(listOf(S to 2 * S - 100_000, 2 * S - 100_000 to 3 * S), snap(200_000, 0, S to 2 * S - 100_000, 2 * S - 100_000 to 3 * S))
        // Never shorter than a frame
        assertTrue(snap(900_000, null, S + 10_000 to S + 60_000).single().let { (a, b) -> b - a >= 33_333 })
    }

    @Test fun songsAndClipsSnapWithinTheirMedia() {
        val media = mapOf("v" to Media("v", "", "v", true, 10 * S, scenes = listOf(3 * S)), "s" to Media("s", "", "s", false, 4 * S, beats = listOf(S, 2 * S + 100_000, 3 * S)))
        val p = Project(name = "p", clips = listOf(Clip("a", "v", 0, 2 * S), Clip("b", "v", 5 * S, 6 * S)),
            audio = listOf(AudioClip("x", "s", 50_000, 50_000, 3 * S + 100_000, markers = MarkerMode.BEATS))).upgraded()
        // To the start of the video, and to its end; what is heard does not move
        val song = p.snapSongs("x", false, media, 200_000).first.audio.single()
        assertEquals(listOf(0L, 0L, 3 * S), listOf(song.startUs, song.inUs, song.outUs))
        // There is nothing in the file before its start
        assertEquals(50_000L, p.copy(audio = p.audio.map { it.copy(inUs = 0, outUs = 3 * S) }).snapSongs("x", false, media, 200_000).first.audio.single().startUs)
        // The cut goes to the beat at 2.1 s and both clips with it, the end is there already
        val all = p.snapClips(MAIN, null, media, 200_000).first
        assertEquals(listOf(0L to 2 * S + 100_000, 2 * S + 100_000 to 3 * S), all.clips.map { it.startUs to it.endUs })
        assertEquals(listOf(0L, 5 * S + 100_000), all.clips.map { it.inUs })
        // A cut in the footage behind the end counts too
        assertEquals(3 * S, p.copy(clips = listOf(Clip("a", "v", 0, 3 * S - 100_000)), audio = emptyList()).snapClips(MAIN, "a", media, 200_000).first.clips[0].outUs)
    }

    @Test fun splitAllCutsEverythingUnderThePlayhead() {
        val w = listOf(Word("w1", "a", S, 2 * S), Word("w2", "b", 2 * S, 3 * S))
        val p = Project(name = "p", clips = listOf(Clip("a", "v", 0, 5 * S)), audio = listOf(AudioClip("x", "s", 0, 0, 5 * S), AudioClip("y", "s", 0, 0, S)),
            captions = CaptionTrack(items = listOf(Caption("c", S, 3 * S, w))), texts = listOf(TextLayer("t", S, 4 * S, w), TextLayer("u", 3 * S, 4 * S, w)))
        val q = p.splitAll(2 * S + 200_000)
        assertEquals(listOf(2, 3, 2, 3), listOf(q.clips.size, q.audio.size, q.captions.items.size, q.texts.size))
        assertEquals(2 * S + 200_000, q.clips[0].outUs)
        // The word stays whole
        assertEquals(2 * S, q.captions.items[0].endUs)
        assertEquals(p, p.splitAll(5 * S))
    }

    @Test fun newCaptionTakesTheGapAtThePlayhead() {
        val p = Project(name = "p", clips = listOf(Clip(mediaId = "m", inUs = 0, outUs = 10 * S)), captions = CaptionTrack(items = listOf(phrase("a", S, 2 * S, 2 * S), phrase("b", 5 * S, 6 * S, 6 * S))))
        assertNull(p.captionRoom(S)); assertNull(p.captionRoom(2 * S - 1))
        assertEquals(Span(2 * S, 4 * S), p.captionRoom(2 * S))
        assertEquals(Span(4 * S, 5 * S), p.captionRoom(4 * S))
        // Nothing past the end of the video
        assertEquals(Span(9 * S, 10 * S), p.captionRoom(9 * S)); assertNull(p.captionRoom(10 * S))
    }

    @Test fun typedWordsShareTheTimeEvenly() {
        val new = Caption(startUs = S, endUs = 3 * S, words = listOf(Word(text = "Text", startUs = S, endUs = 3 * S)))
        val typed = "one two  three four".indices.fold(new) { c, i -> c.retext("one two  three four".take(i + 1)) }
        assertEquals(listOf("one", "two", "three", "four"), typed.words.map { it.text })
        assertEquals(listOf(S, S + S / 2, 2 * S, 2 * S + S / 2), typed.words.map { it.startUs })
        assertEquals(3 * S, typed.words.last().endUs)
    }

    @Test fun phrasesStayForAWhile() {
        val l = listOf(phrase("a", 0, S, S), phrase("b", 2 * S, 3 * S, 3 * S), phrase("c", 13 * S, 14 * S, 14 * S))
        assertEquals(listOf(2 * S, 5 * S, 15 * S), l.linger(2 * S, 15 * S).map { it.endUs })
        assertEquals(listOf(S, 3 * S, 14 * S), l.linger(0, 15 * S).map { it.endUs })
        val t = CaptionTrack(items = l).autoSplit(5, 2 * S, 15 * S) { _, _ -> true }
        assertEquals(listOf(2 * S, 5 * S, 15 * S), t.items.map { it.endUs })
        // Again changes nothing
        assertEquals(t.items.map { it.endUs }, t.autoSplit(5, 2 * S, 15 * S) { _, _ -> true }.items.map { it.endUs })
    }

    @Test fun placeStopsAtNeighbours() {
        val t = CaptionTrack(items = listOf(caption("a", 0, S), caption("b", 2 * S, 3 * S), caption("c", 4 * S, 5 * S)))
        val b = t.items[1]
        assertEquals(S to 4 * S, t.place(b.copy(startUs = 0, endUs = 9 * S)).items[1].let { it.startUs to it.endUs })
        assertEquals(3 * S, t.move(b, 9 * S).items[1].startUs)
        assertEquals(3 * S, t.move(b, 9 * S).items[1].words[0].startUs)
    }

    @Test fun edgeWordsFollowTheCaption() {
        // Words a, b, c of half a second each
        val c = Caption(id = "c", startUs = S, endUs = S + 3 * S / 2, words = words("a", "b", "c").map { it.copy(startUs = it.startUs + S, endUs = it.endUs + S) })
        val t = CaptionTrack(items = listOf(c))
        fun times(q: Caption) = q.words.map { it.startUs to it.endUs }
        val mid = times(c)[1]
        val longer = t.place(c.copy(endUs = 4 * S), 1000).items[0]
        assertEquals(listOf(times(c)[0], mid, 2 * S to 4 * S), times(longer)); assertEquals(4 * S, longer.endUs)
        assertEquals(2 * S + 100_000, t.place(c.copy(endUs = 2 * S + 100_000), 1000).items[0].words[2].endUs)
        val earlier = t.place(c.copy(startUs = 0), 1000).items[0]
        assertEquals(listOf(0L to 3 * S / 2, mid, times(c)[2]), times(earlier))
        // An edge cannot pass its own word
        assertEquals(2 * S + 1000, t.place(c.copy(endUs = S), 1000).items[0].let { q -> assertEquals(q.endUs, q.words[2].endUs); q.endUs })
        assertEquals(3 * S / 2 - 1000, t.place(c.copy(startUs = 3 * S), 1000).items[0].let { q -> assertEquals(q.startUs, q.words[0].startUs); q.startUs })
        assertEquals(t, t.place(c))
    }

    private fun three() = Caption(id = "c", startUs = S, endUs = 5 * S / 2, words = words("a", "b", "c").map { it.copy(startUs = it.startUs + S, endUs = it.endUs + S) })

    @Test fun splitsNeverLeaveSlivers() {
        // The last word starts after the caption ends, as in captions that were cut short
        val c = three().copy(endUs = 2 * S)
        var t = CaptionTrack(items = listOf(c)).split("c", 2)
        assertEquals(listOf(S to 2 * S - MIN_CAPTION_US, 2 * S - MIN_CAPTION_US to 2 * S), t.items.map { it.startUs to it.endUs })
        repeat(5) { n -> t.items.forEach { t = t.split(it.id, 1 + n % 2) } }
        assertTrue(t.items.all { it.endUs - it.startUs >= MIN_CAPTION_US }); assertEquals("a b c", t.items.joinToString(" ") { it.text })
        val short = CaptionTrack(items = listOf(three().copy(endUs = S + 100_000)))
        assertEquals(short, short.split("c", 1))
    }

    @Test fun sliversGoAwayAndKeepTheirWords() {
        val a = caption("a", 0, S); val sliver = caption("x", S, S + 1); val b = caption("b", 2 * S, 3 * S)
        assertEquals(listOf("a x" to S + 1, "b" to 3 * S), CaptionTrack(items = listOf(a, sliver, b)).tidy().items.map { it.text to it.endUs })
        assertEquals(listOf("x b"), CaptionTrack(items = listOf(caption("x", 2 * S - 1, 2 * S), b)).tidy().items.map { it.text })
        assertEquals(listOf("b"), CaptionTrack(items = listOf(caption("x", S, S + 1), b)).tidy().items.map { it.text })
        val p = two.copy(clips = two.clips + Clip("s", "m", 0, 5), audio = listOf(AudioClip("m", "s", 0, 0, 9), AudioClip("n", "s", 0, 0, S)), captions = CaptionTrack(items = listOf(b)))
        assertEquals(listOf("a", "b"), p.tidy().clips.map { it.id }); assertEquals(listOf("n"), p.tidy().audio.map { it.id })
        assertEquals(two, two.tidy())
    }

    @Test fun wordMarkersMoveBetweenNeighbours() {
        val t = CaptionTrack(items = listOf(three()))
        fun starts(q: CaptionTrack) = q.items[0].words.map { it.startUs }
        assertEquals(listOf(S, S + 700_000, 2 * S), starts(t.moveWord("c", 1, S + 700_000, 1000)))
        assertEquals(S + 700_000, t.moveWord("c", 1, S + 700_000, 1000).items[0].words[0].endUs)
        assertEquals(listOf(S, 2 * S - 1000, 2 * S), starts(t.moveWord("c", 1, 9 * S, 1000)))
        assertEquals(listOf(S, S + 1000, 2 * S), starts(t.moveWord("c", 1, 0, 1000)))
        // The first one is the start of the caption
        val first = t.moveWord("c", 0, S / 2, 1000).items[0]
        assertEquals(S / 2, first.startUs); assertEquals(S / 2, first.words[0].startUs); assertEquals(5 * S / 2, first.endUs)
    }

    @Test fun styleScopes() {
        val t = CaptionTrack(items = listOf(Caption(id = "c", startUs = 0, endUs = S, words = words("a", "b", "d")), caption("d", S, 2 * S)))
        val big: (CaptionStyle) -> CaptionStyle = { it.copy(size = 100f) }
        val none = emptySet<String>()
        assertEquals(100f, t.restyle("c", none, big).style.size)
        val solo = t.copy(syncAll = false)
        val cap = solo.restyle("c", none, big)
        assertEquals(listOf(100f, 72f), cap.items.map { cap.styleOf(it).size })
        assertEquals(t.items, cap.unify(CaptionStyle()).items)
        // Chosen words are always on their own, with sync too
        for (q in listOf(t, solo)) {
            val word = q.restyle("c", setOf("w0", "w2"), big)
            assertEquals(q.style, word.style)
            assertEquals(listOf(100f, 72f, 100f), word.items[0].let { c -> c.words.map { word.styleOf(c, it).size } })
            assertEquals(t.items, word.restyle("c", setOf("w0", "w2")) { it.copy(size = 72f) }.items)
        }
    }

    @Test fun wordsFollowExceptForTheirOwnLook() {
        val t = CaptionTrack(items = listOf(Caption(id = "c", startUs = 0, endUs = S, words = words("a", "b")))).restyle("c", setOf("w1")) { it.copy(color = 1, italic = true, size = 144f) }
        fun word(q: CaptionTrack) = q.items[0].let { q.styleOf(it, it.words[1]) }
        val font = t.restyle(null, emptySet()) { it.copy(font = "Anton", color = 2, size = 36f, x = .3f) }
        assertEquals("Anton", word(font).font); assertEquals(1, word(font).color); assertTrue(word(font).italic)
        assertEquals(72f, word(font).size, 1e-3f); assertEquals(.3f, word(font).x, 1e-6f)
        // Turning sync off and on leaves the highlight alone
        assertEquals(1, word(font.copy(syncAll = false).unify(font.style)).color)
        // A template does too
        assertEquals(1, word(t.restyle(null, emptySet()) { CaptionStyle(font = "Pacifico", color = 9) }).color)
        // Once the text looks the same there is nothing own left
        assertNull(CaptionTrack(items = t.items).restyle("c", setOf("w1")) { CaptionStyle() }.items[0].words[1].style)
    }

    /** Every property has to be listed in follow, or words would lose it. */
    @Test fun followKnowsEveryProperty() {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val plain = CaptionStyle()
        fun other(name: String, e: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement = when (e) {
            is kotlinx.serialization.json.JsonObject -> kotlinx.serialization.json.JsonObject(e.mapValues { (k, v) -> other(k, v) })
            is kotlinx.serialization.json.JsonPrimitive -> kotlinx.serialization.json.JsonPrimitive(e.content).let {
                when {
                    e.content == "true" || e.content == "false" -> kotlinx.serialization.json.JsonPrimitive(e.content != "true")
                    !e.isString -> kotlinx.serialization.json.JsonPrimitive(if ('.' in e.content) e.content.toFloat() + 1 else e.content.toInt() + 1)
                    else -> mapOf("reveal" to "WORD", "blend" to "ADD", "enter" to "UP", "leave" to "UP", "idle" to "SPIN", "fit" to "JUSTIFY", "align" to "LEFT", "letters" to "UPPER")[name].let { v -> kotlinx.serialization.json.JsonPrimitive(v ?: "Anton") }
                }
            }
            else -> e
        }
        val fields = json.encodeToJsonElement(CaptionStyle.serializer(), plain) as kotlinx.serialization.json.JsonObject
        val changed = json.decodeFromJsonElement(CaptionStyle.serializer(), other("", fields))
        val after = json.encodeToJsonElement(CaptionStyle.serializer(), changed) as kotlinx.serialization.json.JsonObject
        fields.keys.forEach { assertNotEquals(it, fields[it], after[it]) }
        assertEquals(changed, plain.follow(plain, changed)); assertEquals(changed.copy(size = changed.size), changed.follow(plain, plain))
    }

    @Test fun cursorTellsEqualWordsApart() {
        val c = Caption(startUs = 0, endUs = 2 * S, words = words("no", "no", "no").mapIndexed { i, w -> if (i == 1) w.copy(style = CaptionStyle(color = 1)) else w })
        fun ids(q: Caption) = q.words.map { it.id }
        assertEquals(listOf("w1", "w2"), ids(c.retext("no no", 0)))
        assertEquals(listOf("w0", "w2"), ids(c.retext("no no", 3)))
        assertEquals(listOf("w0", "w1"), ids(c.retext("no no", 5)))
        // One more in front leaves the others as they are, with their times
        val more = c.retext("no no no no", 2)
        assertEquals(listOf("w0", "w1", "w2"), ids(more).drop(1)); assertEquals(c.words, more.words.drop(1).mapIndexed { i, w -> c.words[i].copy(startUs = w.startUs, endUs = w.endUs) })
        assertEquals(more.words.map { it.startUs }.sorted(), more.words.map { it.startUs })
        // Punctuation and emojis typed onto a word keep its look
        assertEquals(1, c.retext("no no!🎉 no", 7).words[1].style?.color)
    }

    @Test fun areasAreSharedOrTheirOwn() {
        val t = CaptionTrack(items = listOf(caption("a", 0, S), caption("b", S, 2 * S)))
        val narrow: (CaptionStyle) -> CaptionStyle = { it.copy(width = .3f, y = .2f) }
        assertEquals(listOf(.3f, .3f), t.area("a", narrow).let { q -> q.items.map { q.styleOf(it).width } })
        val own = t.syncArea(false, t.style).area("a", narrow)
        assertEquals(listOf(.3f, .84f), own.items.map { own.styleOf(it).width })
        // The look stays common, and so does the area of each through it
        val red = own.restyle("b", emptySet()) { it.copy(color = 1) }
        assertEquals(listOf(.3f to 1, .84f to 1), red.items.map { red.styleOf(it).let { s -> s.width to s.color } })
        assertEquals(listOf(.3f, .84f), red.unify(red.style).let { q -> q.items.map { q.styleOf(it).width } })
        // Back together: the area of the selected one counts, nothing else changes
        val same = red.syncArea(true, red.styleOf(red.items[0]))
        assertEquals(listOf(null, null), same.items.map { it.style }); assertEquals(.3f to 1, same.style.width to same.style.color)
        // With separate styles everything is separate
        assertEquals(listOf(.3f, .84f), t.copy(syncAll = false).area("a", narrow).let { q -> q.items.map { q.styleOf(it).width } })
    }

    @Test fun crowdedMarkersLeaveRoom() {
        val m = listOf(0L, 400_000L, 3_000_000L).map { Marker(it, MarkerKind.BEAT) }
        assertEquals(400_000L, m.pull(320_000, S)?.us)
        assertNull(m.pull(200_000, S))
        assertEquals(3_000_000L, m.pull(3_100_000, 150_000)?.us)
        assertNull(m.pull(3_200_000, 150_000))
    }

    @Test fun closestPointDecidesAlignment() {
        val m = listOf(1_000_000L, 2_000_000L).map { Marker(it, MarkerKind.CUT) }
        assertEquals(Fit(-20_000, 2_000_000), m.align(listOf(950_000, 1_400_000, 2_020_000), 100_000))
        assertNull(m.align(listOf(1_400_000), 100_000))
    }

    @Test fun markersFollowTrimAndSensitivity() {
        val media = mapOf(
            "m" to Media("m", "", "", true, 20 * S, scenes = listOf(S, 11 * S, 15 * S)),
            "s" to Media("s", "", "", false, 20 * S, peaks = listOf(Peak(3 * S, 1f), Peak(4 * S, .2f))),
        )
        val p = two.copy(audio = listOf(AudioClip(mediaId = "s", startUs = 0, inUs = 2 * S, outUs = 6 * S)))
        val m = p.markers(media)
        assertEquals(listOf(S, 5 * S), m.filter { it.kind == MarkerKind.SCENE }.map { it.us })
        assertEquals(listOf(S), m.filter { it.kind == MarkerKind.BEAT }.map { it.us })
        assertEquals(listOf(0L, 4 * S, 6 * S), m.filter { it.kind == MarkerKind.CUT }.map { it.us })
        assertNull(m.nearest(3 * S, S / 2))
    }

    @Test fun highlightedWordsShareALookThatFollows() {
        val t = CaptionTrack(syncAll = false, items = listOf(Caption("a", 0, S, words("a", "b", "c")), Caption("b", S, 2 * S, listOf(Word("x", "x", S, 2 * S)), CaptionStyle(size = 36f, font = "Anton"))))
        fun look(q: CaptionTrack, i: Int, k: Int) = q.items[i].let { q.styleOf(it, it.words[k]) }
        val on = t.mark(true) { it.id in setOf("w1", "x") }
        assertEquals(CaptionStyle(), look(on, 0, 0)); assertNotEquals(CaptionStyle().color, look(on, 0, 1).color); assertEquals(CaptionStyle().color, look(on, 0, 2).color)
        assertEquals("Anton", look(on, 1, 0).font)
        // Twice as large and blue, next to whatever is around
        val big = on.restyleHighlight(CaptionStyle()) { it.copy(size = 144f, color = 5) }
        assertEquals(listOf(144f, 72f), listOf(look(big, 0, 1).size, look(big, 1, 0).size)); assertEquals(5, look(big, 1, 0).color)
        val other = big.restyle(null, emptySet()) { it.copy(font = "Pacifico", size = 100f, color = 7) }
        assertEquals("Pacifico" to 200f, look(other, 0, 1).let { it.font to it.size }); assertEquals(5, look(other, 0, 1).color)
        assertEquals(t.items, big.mark(false).items)
        // Yellow captions need another color
        assertNotEquals(look(on, 0, 1).color, on.restyle(null, emptySet()) { it.copy(color = look(on, 0, 1).color) }.let { look(it, 0, 1).color })
    }

    @Test fun highlightAndOwnLookOfAWord() {
        val t = CaptionTrack(items = listOf(Caption("a", 0, S, words("a", "b")))).restyle("a", setOf("w1")) { it.copy(color = 1, italic = true) }
        fun look(q: CaptionTrack) = q.items[0].let { q.styleOf(it, it.words[1]) }
        val on = t.mark(true)
        assertNotEquals(1, look(on).color); assertTrue(look(on).italic)
        assertEquals(CaptionStyle(italic = true), look(on.mark(false)))
        // One highlighted word made larger still takes the color of the others
        val own = on.restyle("a", setOf("w1")) { it.copy(size = 144f) }
        assertEquals(9 to 144f, look(own.restyleHighlight(own.style) { it.copy(color = 9) }).let { it.color to it.size })
        // It survives cutting, joining and typing
        val c = on.split("a", 1).let { it.mergeWithNext(it.items[0].id) }; assertTrue(c.items[0].words.all { it.marked })
        assertEquals(listOf(true, true), on.items[0].retext("a bee").words.map { it.marked })
    }

    @Test fun findAndReplace() {
        val t = CaptionTrack(items = listOf(Caption("a", 0, S, words("No,", "I", "know")), Caption("b", S, 2 * S, words("NO", "way")))).mark(true) { it.text == "know" }
        fun texts(q: Pair<CaptionTrack, Int>) = q.first.items.map { it.text } to q.second
        assertEquals(listOf("Yes, I know", "Yes way") to 2, texts(t.replace(" no ", "Yes", true)))
        assertEquals(3, t.replace("no", "x", false).second)
        assertEquals(listOf("No, I'm sure $1", "NO way") to 1, texts(t.replace("i  know", "I'm sure $1", true)))
        // Times stay, highlights too, and a caption without words goes away
        val q = t.replace("no", "Yes", true).first; assertEquals(t.items[0].words.map { it.startUs to it.marked }, q.items[0].words.map { it.startUs to it.marked })
        assertEquals(listOf("No, I know"), t.replace("no way", "", true).first.tidy().items.map { it.text })
        assertEquals(t to 0, t.replace("  ", "x", true)); assertEquals(0, t.replace(".*", "x", false).second)
    }
}

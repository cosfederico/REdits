package com.redits

import com.redits.model.*
import org.junit.Assert.*
import org.junit.Test

private const val S = 1_000_000L

class TextTest {
    private fun layer(id: String, from: Long, to: Long, text: String = id, style: CaptionStyle = CaptionStyle(reveal = Reveal.ALL)) =
        TextLayer(id, from, to, listOf(Word(text = "x", startUs = 0, endUs = 0)), style).retext(text)

    @Test fun lineBreaksSurviveEditing() {
        val t = layer("a", 0, S, "one two\nthree\n\nfour")
        assertEquals("one two\nthree\n\nfour", t.text)
        assertEquals(listOf(0, 0, 1, 2), t.words.map { it.breaks })
        val red = t.restyle(setOf(t.words[2].id)) { it.copy(color = 1) }
        val edited = red.retext("one\ntwo three four 🎉")
        assertEquals("one\ntwo three four 🎉", edited.text)
        assertEquals(listOf(null, null, 1, null, null), edited.words.map { it.style?.color })
        assertEquals(t.words[0].id, edited.words[0].id)
    }

    @Test fun everyWordComesBeforeTheEnd() {
        val t = layer("a", S, 2 * S, "a b c d").copy(wordMs = 5000)
        assertEquals(listOf(S, S + S / 4, S + S / 2, S + 3 * S / 4), t.caption.words.map { it.startUs })
        assertEquals(S + 100_000, t.copy(wordMs = 100).caption.words[1].startUs)
    }

    @Test fun rowsFollowTheStack() {
        // c lies in front of b, b in front of a; d shares no time with c
        val l = listOf(layer("a", 0, 10 * S), layer("b", 5 * S, 15 * S), layer("c", 0, 6 * S), layer("d", 20 * S, 21 * S))
        assertEquals(mapOf("d" to 0, "c" to 0, "b" to 1, "a" to 2), textRows(l))
        val p = Project(name = "p", texts = l)
        assertEquals(listOf("b", "a", "c", "d"), p.reorder("a", 1).texts.map { it.id })
        assertEquals(listOf("a", "c", "b", "d"), p.reorder("c", -1).texts.map { it.id })
        assertSame(p, p.reorder("c", 1)); assertSame(p, p.reorder("d", -1))
        // Tools that slide away after a deselection still ask
        assertSame(p, p.reorder("", 1)); assertSame(p, p.reorder("", -1))
        assertTrue(textRows(emptyList()).isEmpty())
    }

    @Test fun textsGoInFrontOfTheCaptionsAndBack() {
        val captions = CaptionTrack(items = listOf(Caption("c", 0, S, listOf(Word("w", "w", 0, S)))))
        val p = Project(name = "p", captions = captions, texts = listOf(layer("a", 0, S), layer("b", 0, S), layer("far", 5 * S, 6 * S)))
        fun order(q: Project) = q.texts.map { it.id + if (it.above) "^" else "" }
        val one = p.reorder("a", 1); assertEquals(listOf("b", "a", "far"), order(one))
        val over = one.reorder("a", 1); assertEquals(listOf("b", "far", "a^"), order(over))
        assertSame(over, over.reorder("a", 1))
        // The next one lands between the captions and the one in front already
        val both = over.reorder("b", 1); assertEquals(listOf("far", "b^", "a^"), order(both))
        assertEquals(listOf("b", "far", "a^"), order(both.reorder("b", -1)).sortedBy { it != "b" })
        // Rows in front of the captions are never shared with those behind
        assertEquals(mapOf("a" to 0, "b" to 1, "far" to 2), textRows(both.texts))
        // A text away from every caption can go in front as well
        assertEquals("far^", order(p.reorder("far", 1)).last())
    }

    @Test fun copiesFollowInTheSameRow() {
        // b lies in front of a, so a is in the second row
        val p = Project(name = "p", texts = listOf(layer("a", 0, 4 * S), layer("b", 0, S)), audio = listOf(AudioClip("x", "s", 0, 0, 3 * S), AudioClip("y", "s", S, 0, 3 * S), AudioClip("z", "s", 5 * S, 0, S)))
        val (two, t) = p.duplicate(p.texts[0]); assertEquals(4 * S to 8 * S, t.startUs to t.endUs)
        val texts = two.texts; assertEquals(listOf("a", t.id, "b"), texts.map { it.id })
        assertEquals(1, textRows(texts).getValue(t.id)); assertEquals(1, textRows(texts)["a"])
        // Without the text in front there is no empty row
        assertEquals(setOf(0), textRows(texts.take(2)).values.toSet())
        // x ends at 3 s, but z leaves no room before 6 s
        val lanes = lanes(p.audio); assertEquals(lanes["x"], lanes["z"])
        assertEquals(6 * S, p.duplicate(p.audio[0]).second.startUs)
        val (more, y) = p.duplicate(p.audio[1]); assertEquals(4 * S, y.startUs); assertEquals(lanes["y"], lanes(more.audio)[y.id])
        fun cap(id: String, a: Long, b: Long) = Caption(id, a, b, listOf(Word("$id-w", "w", a, b)))
        val q = p.copy(texts = emptyList(), captions = CaptionTrack(items = listOf(cap("c", 0, S), cap("d", S, 2 * S))))
        val c = q.duplicate(q.captions.items[0])!!.second
        assertEquals(2 * S to 3 * S, c.startUs to c.endUs); assertEquals(2 * S, c.words[0].startUs); assertNotEquals("c-w", c.words[0].id)
        assertNull(q.copy(audio = q.audio.take(1).map { it.copy(outUs = 2 * S) }).duplicate(q.captions.items[0]))
    }

    @Test fun rowsAreHiddenAndMutedAsAWhole() {
        val p = Project(name = "p", texts = listOf(layer("under", 0, 9 * S), layer("a", 0, S), layer("b", 2 * S, 3 * S)),
            audio = listOf(AudioClip("x", "s", 0, 0, S, muted = true), AudioClip("y", "s", S, 0, S), AudioClip("z", "s", 0, 0, 9 * S)))
        fun hidden(q: Project) = q.texts.filter { it.hidden }.map { it.id }
        assertEquals(listOf("a", "b"), hidden(p.toggleTexts(0))); assertEquals(listOf("under"), hidden(p.toggleTexts(1)))
        assertTrue(hidden(p.toggleTexts(0).toggleTexts(0)).isEmpty())
        val row = lanes(p.audio).getValue("y"); assertEquals(row, lanes(p.audio)["x"])
        // One of the two was silent already, so the first tap silences the other
        assertEquals(listOf("x", "y"), p.toggleLane(row).audio.filter { it.muted }.map { it.id })
        assertTrue(p.toggleLane(row).toggleLane(row).audio.none { it.muted })
    }

    private fun shown(text: String, s: CaptionStyle) = layer("a", 0, S, text).caption.shown { it.style ?: s }

    @Test fun capitalsAreOnlyShown() {
        val t = "hey McFly, it's \"over. now\" ¿qué? ok"
        assertEquals("HEY MCFLY, IT'S \"OVER. NOW\" ¿QUÉ? OK", shown(t, CaptionStyle(letters = Letters.UPPER)).joinToString(" "))
        assertEquals("hey mcfly, it's \"over. now\" ¿qué? ok", shown(t, CaptionStyle(letters = Letters.LOWER)).joinToString(" "))
        assertEquals("Hey McFly, it's \"over. Now\" ¿qué? Ok", shown(t, CaptionStyle(letters = Letters.SENTENCE)).joinToString(" "))
        assertEquals(t, shown(t, CaptionStyle()).joinToString(" "))
        // From projects of older versions
        assertEquals(listOf("HI"), shown("hi", CaptionStyle(uppercase = true)))
        assertEquals("¿Qué", shown("¿qué", CaptionStyle(letters = Letters.SENTENCE)).single()); assertEquals("🎉", shown("🎉", CaptionStyle(letters = Letters.SENTENCE)).single())
        // One word can differ
        val l = layer("a", 0, S, "one two"); assertEquals(listOf("one", "TWO"), l.restyle(setOf(l.words[1].id)) { it.copy(letters = Letters.UPPER) }.caption.shown { it.style ?: l.style })
    }

    @Test fun punctuationHidesButWordsHoldTogether() {
        fun hide(s: String) = shown(s, CaptionStyle(hidePunctuation = true))
        assertEquals(listOf("Wait", "what", "No", "", "really", "yes"), hide("Wait, what?! No — \"really\" (yes)..."))
        assertEquals(listOf("it's", "don’t", "well-known", "3.5", "10:30", "1,000", "-5", ".5", "U.S", "po'", "quoted"), hide("it's, don’t well-known 3.5 10:30 1,000 -5 .5 U.S. po' 'quoted'"))
        assertEquals(listOf("50%", "#tag", "@me", "a&b", "$5", "👩‍👩‍👧", "😀"), hide("50% #tag @me a&b $5! 👩‍👩‍👧! 😀..."))
        assertEquals(listOf("你好", "мир"), hide("你好。 «мир»"))
        // A new sentence still gets its capital when the full stop is hidden
        assertEquals(listOf("End", "New"), shown("end. new", CaptionStyle(hidePunctuation = true, letters = Letters.SENTENCE)))
    }

    @Test fun splitHidesTheCut() {
        val s = CaptionStyle(enter = Motion.UP, leave = Motion.FADE, reveal = Reveal.CUT)
        val p = Project(name = "p", texts = listOf(layer("a", 0, 4 * S, "a b", s))).splitText("a", S)
        assertEquals(listOf(0L to S, S to 4 * S), p.texts.map { it.startUs to it.endUs })
        assertEquals(listOf(Motion.UP to Motion.NONE, Motion.NONE to Motion.FADE), p.texts.map { it.style.enter to it.style.leave })
        assertEquals(Reveal.ALL, p.texts[1].style.reveal)
        assertEquals(4 * S, p.durationUs)
        assertEquals(p, p.splitText("a", S))
    }

    @Test fun animationsStartAndEndInPlace() {
        for (m in Motion.entries - Motion.NONE) {
            val s = CaptionStyle(enter = m, leave = m)
            assertEquals("$m", 0f, s.pose(0, 4 * S).alpha, 1e-3f); assertEquals("$m", 0f, s.pose(4 * S, 4 * S).alpha, 1e-3f)
            assertEquals("$m", Pose(), s.pose(2 * S, 4 * S))
        }
        val up = CaptionStyle(enter = Motion.UP, leave = Motion.UP)
        assertTrue(up.pose(50_000, 4 * S).dy > 0); assertTrue(up.pose(4 * S - 50_000, 4 * S).dy < 0)
        // Both take 400 ms but only 400 ms are there: they meet in the middle, fully visible
        assertEquals(1f, up.pose(200_000, 400_000).alpha, 1e-3f)
        assertEquals(Pose(), CaptionStyle().pose(0, S))
    }

    @Test fun textsSurviveOtherEdits() {
        val p = Project(name = "p", clips = listOf(Clip("a", "m", 0, 4 * S)), texts = listOf(layer("t", S, 9 * S), layer("s", S, S + 5)))
        assertEquals(9 * S, p.durationUs)
        assertEquals(listOf("t"), p.tidy().texts.map { it.id })
        assertEquals(p.texts, p.following(p.copy(clips = emptyList())).texts)
    }

    @Test fun swearWordsAreMasked() {
        fun mask(s: String) = s.split(" ").censored().joinToString(" ")
        assertEquals("what the f***, S***! m***********", mask("what the fuck, Shit! motherfucker"))
        assertEquals("che c****, s******. M**** sch***".replace("sch***", "S******"), mask("che cazzo, stronzo. Merda Scheiße"))
        assertEquals("P**** D** e d** c***", mask("Porco Dio e dio cane"))
        val fine = "Dio mio un porco con il cane, fagotto cocktail inculcare cazzuola fickle shitake Scunthorpe put class analysis"
        assertEquals(fine, mask(fine))
        val c = layer("a", 0, S, "oh fuck. ok").caption
        assertEquals(listOf("Oh", "f***.", "Ok"), c.shown(true) { CaptionStyle(letters = Letters.SENTENCE) }); assertEquals("fuck.", c.shown { CaptionStyle() }[1])
    }
}

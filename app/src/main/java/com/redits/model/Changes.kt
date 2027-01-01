package com.redits.model

/** One thing that happened to an item. A verb is followed by what it happened to, a noun is a property of that. */
private class Did(val text: String, val verb: Boolean = false)

private fun nouns(vararg l: Pair<String, Boolean>) = l.filter { it.second }.map { Did(it.first) }
private fun verb(text: String, on: Boolean = true) = if (on) listOf(Did(text, true)) else emptyList()
private fun switch(on: String, off: String, was: Boolean, now: Boolean) = verb(if (now) on else off, was != now)

private val PLACING = setOf("position", "size", "rotation")

/** What was done to get from [a] to [b], in a few words, like "Move clip" or "Song volume". */
fun change(a: Project, b: Project): String {
    val rows = a.tracks.map { t -> t.clips.map { it.id } }; val now = b.tracks.map { t -> t.clips.map { it.id } }
    val clips = edits("clip", a.allClips, b.allClips, { it.id }) { p, q -> verb("Move", a.trackOf(p.id) != b.trackOf(p.id)) + clip(p, q) }
    return when {
        rows != now && rows.toSet() == now.toSet() -> "Move track"
        clips != null -> clips
        else -> edits("song", a.audio, b.audio, { it.id }, ::song)
            ?: edits("text", a.texts, b.texts, { it.id }, ::text)
            ?: "Order of texts".takeIf { a.texts != b.texts }
            ?: edits("caption", a.captions.items, b.captions.items, { it.id }, ::caption)
            ?: edits("marker", a.marks, b.marks, { it.id }) { p, q -> verb("Move", p.us != q.us) + verb("Rename", p.name != q.name) }
            ?: whole(a, b)
    }
}

private fun whole(a: Project, b: Project): String {
    val s = a.captions; val t = b.captions
    val track = a.overlays.firstNotNullOfOrNull { o -> b.overlays.find { it.id == o.id && it != o }?.let { o to it } }
    fun flip(on: String, off: String, was: Boolean, now: Boolean) = if (was == now) null else if (now) on else off
    return flip("Hide captions", "Show captions", s.hidden, t.hidden) ?: flip("Censor captions", "Uncensor captions", s.censor, t.censor)
        ?: flip("Sync captions", "Unsync captions", s.syncAll, t.syncAll) ?: flip("Sync caption areas", "Unsync caption areas", s.syncArea, t.syncArea)
        ?: "Highlight style".takeIf { s.highlight != t.highlight } ?: "Caption ${one(look(s.style, t.style))}".takeIf { s.style != t.style }
        ?: flip("Hide video", "Show video", a.videoHidden, b.videoHidden) ?: flip("Mute video", "Unmute video", a.videoMuted, b.videoMuted) ?: flip("Sync video", "Unsync video", a.videoSync, b.videoSync)
        ?: track?.let { (o, n) -> flip("Hide overlay", "Show overlay", o.hidden, n.hidden) ?: flip("Mute overlay", "Unmute overlay", o.muted, n.muted) ?: flip("Sync overlay", "Unsync overlay", o.syncAll, n.syncAll) }
        ?: a.frame.let { o -> val n = b.frame
            if (o.kind != n.kind) (if (n.kind == FrameKind.NONE) "Remove frame" else "${n.kind.label} frame")
            else if (o != n) "Frame ${one(nouns("size" to (o.size != n.size), "corners" to (o.radius != n.radius), "color" to (o.color != n.color), "opacity" to (o.opacity != n.opacity), "order" to (o.above != n.above)))}" else null }
        ?: flip("Turn on snapping", "Turn off snapping", a.snap.on, b.snap.on) ?: "Snapping".takeIf { a.snap != b.snap }
        ?: "Canvas size".takeIf { a.width != b.width || a.height != b.height } ?: "Frame rate".takeIf { a.fps != b.fps } ?: "Rename project".takeIf { a.name != b.name } ?: "Edit"
}

/** Null when nothing about these items is different. */
private fun <T> edits(kind: String, old: List<T>, new: List<T>, id: (T) -> String, what: (T, T) -> List<Did>): String? {
    val was = old.associateBy(id); val now = new.associateBy(id)
    fun many(n: Int) = if (n == 1) kind else "$n ${kind}s"
    val added = (now.keys - was.keys).size; val gone = (was.keys - now.keys).size
    if (added > 0 && gone > 0) return "Change ${kind}s"
    if (added > 0) return "Add ${many(added)}"
    if (gone > 0) return "Delete ${many(gone)}"
    val all = new.map { what(was.getValue(id(it)), it) }.filter { it.isNotEmpty() }
    val l = all.firstOrNull() ?: return null
    l.find { it.verb }?.let { return "${it.text} ${many(all.size)}" }
    val name = one(l)
    return if (all.size == 1) "${kind.replaceFirstChar(Char::uppercase)} $name" else "${name.replaceFirstChar(Char::uppercase)} of ${all.size} ${kind}s"
}

/** One name for several properties that changed together. */
private fun one(l: List<Did>): String = l.map { it.text }.distinct().let { n -> n.singleOrNull() ?: if (n.isNotEmpty() && PLACING.containsAll(n)) "placement" else "look" }

private fun <T : Keyed<T>> keyed(a: T, b: T): List<Did> = (a.keys.keys + b.keys.keys).filter { a.keys[it] != b.keys[it] }.map { id ->
    val name = (b.dials + a.dials).find { it.id == id }?.label.orEmpty().lowercase()
    val o = a.keys[id].orEmpty(); val n = b.keys[id].orEmpty()
    when {
        n.size > o.size -> Did("Add $name keyframe to", true)
        n.size < o.size -> Did("Delete $name keyframe from", true)
        n.map { it.us } != o.map { it.us } -> Did("Move $name keyframe of", true)
        n.map { it.at } == o.map { it.at } -> Did("Ease $name keyframe of", true)
        else -> Did(if (name == "scale") "size" else name)
    }
}

/** Moved, trimmed, or neither. */
private fun <T> timing(a: T, b: T, from: Long = 0, to: Long = 0): List<Did> where T : Timed = when {
    a.startUs == b.startUs && a.endUs == b.endUs -> verb("Slide", from != to)
    a.endUs - a.startUs == b.endUs - b.startUs -> verb("Move")
    else -> verb("Trim")
}

private fun sound(a: Sound, b: Sound): List<Did> = switch("Mute", "Unmute", a.muted, b.muted) + nouns(
    "volume" to (a.gainDb != b.gainDb), "voice" to (a.part != b.part), "voice volume" to (a.part == b.part && a.voiceDb != b.voiceDb), "background volume" to (a.part == b.part && a.restDb != b.restDb), "fade in" to (a.fadeInUs != b.fadeInUs), "fade out" to (a.fadeOutUs != b.fadeOutUs),
)

private fun clip(a: Clip, b: Clip): List<Did> = verb("Replace", a.mediaId != b.mediaId) + timing(a, b, a.inUs, b.inUs) + keyed(a, b) + sound(a, b) +
    verb(if (b.masks.size > a.masks.size) "Add mask to" else "Delete mask from", a.masks.size != b.masks.size) + nouns(
        "mask" to (a.masks != b.masks), "crop" to (a.crop != b.crop), "fit" to (a.fill != b.fill), "size" to (a.scale != b.scale), "position" to (a.x != b.x || a.y != b.y), "rotation" to (a.rotation != b.rotation),
        "opacity" to (a.opacity != b.opacity), "blend mode" to (a.blend != b.blend), "animation" to (a.move != b.move), "transition" to (a.join != b.join),
        "transition in" to (a.enter != b.enter), "transition out" to (a.leave != b.leave),
    ) + a.adjust.let { p -> val q = b.adjust
        nouns("brightness" to (p.brightness != q.brightness), "contrast" to (p.contrast != q.contrast), "saturation" to (p.saturation != q.saturation), "sharpness" to (p.sharpness != q.sharpness), "radius" to (p.radius != q.radius), "threshold" to (p.threshold != q.threshold), "detail" to (p.detail != q.detail)) }

private fun song(a: AudioClip, b: AudioClip): List<Did> = verb("Replace", a.mediaId != b.mediaId) +
    (if (a.speed != b.speed) nouns("speed" to true) else timing(a, b, a.inUs, b.inUs) + keyed(a, b) + sound(a, b) + nouns("pitch" to (a.keepPitch != b.keepPitch), "beats" to (a.markers != b.markers || a.sensitivity != b.sensitivity || a.musicOnly != b.musicOnly)))

private fun words(a: List<Word>, b: List<Word>): List<Did> = verb("Edit", a.map { it.text to it.breaks } != b.map { it.text to it.breaks }) + verb("Highlight words of", a.map { it.marked } != b.map { it.marked }) +
    nouns("word timing" to (a.map { it.startUs } != b.map { it.startUs })) + a.zip(b).filter { (o, n) -> o.style != n.style }.let { l -> if (l.isEmpty()) emptyList() else listOf(Did("word style")) }

private fun text(a: TextLayer, b: TextLayer): List<Did> = timing(a, b) + switch("Hide", "Show", a.hidden, b.hidden) + verb("Edit", a.text != b.text) + keyed(a, b) + look(a.style, b.style).ifEmpty { words(a.words, b.words) } + nouns("order" to (a.above != b.above), "word speed" to (a.wordMs != b.wordMs))

/** With a caption that moves its words do as well, so its own times come first. */
private fun caption(a: Caption, b: Caption): List<Did> = timing(a, b) + (a.style?.let { o -> b.style?.let { look(o, it) } } ?: nouns("style" to (a.style != b.style))) + words(a.words, b.words)

private fun look(a: CaptionStyle, b: CaptionStyle): List<Did> = nouns(
    "font" to (a.font != b.font), "weight" to (a.weight != b.weight || a.bold != b.bold), "size" to (a.size != b.size), "color" to (a.color != b.color), "position" to (a.x != b.x || a.y != b.y), "rotation" to (a.rotation != b.rotation),
    // A text that grows takes its area along
    "area" to (a.size == b.size && (a.width != b.width || a.height != b.height)), "word spacing" to (a.wordSpacing != b.wordSpacing), "letter spacing" to (a.letterSpacing != b.letterSpacing), "line spacing" to (a.lineHeight != b.lineHeight),
    "lines" to (a.maxLines != b.maxLines), "shadow" to (a.shadow != b.shadow), "outline" to (a.outline != b.outline), "gradient" to (a.gradient != b.gradient), "background" to (a.backdrop != b.backdrop),
    "reveal" to (a.reveal != b.reveal || a.fadeMs != b.fadeMs), "opacity" to (a.opacity != b.opacity), "blend mode" to (a.blend != b.blend), "animation in" to (a.enter != b.enter || a.enterMs != b.enterMs), "animation out" to (a.leave != b.leave || a.leaveMs != b.leaveMs),
    "motion" to (a.idle != b.idle), "fit" to (a.fit != b.fit), "alignment" to (a.align != b.align), "italics" to (a.italic != b.italic), "underline" to (a.underline != b.underline), "strikethrough" to (a.strike != b.strike),
    "capitals" to (a.capitals != b.capitals), "punctuation" to (a.hidePunctuation != b.hidePunctuation),
)

package com.redits.ui.editor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.automirrored.rounded.FormatAlignRight
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatAlignJustify
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatClear
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.StrikethroughS
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redits.caption.Fonts
import com.redits.data.Store
import com.redits.model.*
import com.redits.ui.*
import com.redits.work.Jobs
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun StylePanel(e: Editor) {
    val some = e.words.isNotEmpty()
    val pages = Page.entries.filter { (!some || it.word) && (it != Page.HIGHLIGHT || e.text == null) }
    val page = e.page.takeIf { it in pages } ?: Page.LOOK
    Column(Modifier.fillMaxHeight()) {
        Pages(pages, page) { e.page = it }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Tone.Line))
        if (page != Page.HIGHLIGHT) WordPicker(e)
        // Every page starts at its top
        key(page) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 12.dp)) {
                when (page) {
                    Page.TEMPLATES -> Templates(e, e.style)
                    Page.TEXT -> TextPage(e, e.style, some)
                    Page.LOOK -> LookPage(e, e.style, some)
                    Page.HIGHLIGHT -> HighlightPage(e)
                    Page.MOTION -> MotionPage(e, e.style)
                }
            }
        }
    }
}

@Composable
private fun Pages(pages: List<Page>, value: Page, pick: (Page) -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 4.dp)) {
    pages.forEach { p ->
        val tint = if (p == value) Color.White else Tone.Dim
        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).selectable(p == value, role = Role.Tab) { pick(p) }.padding(vertical = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
            when (p) {
                Page.TEMPLATES -> Icons.Rounded.Style
                Page.TEXT -> Icons.Rounded.TextFields
                Page.LOOK -> null
                Page.HIGHLIGHT -> Icons.Rounded.BorderColor
                Page.MOTION -> Icons.Rounded.Animation
            }?.let { Icon(it, null, Modifier.size(24.dp), tint) } ?: Box(Modifier.size(24.dp).padding(1.dp).background(Brush.sweepGradient(Rainbow), CircleShape))
            Text(p.label, color = tint, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** Everything about highlighted words, wherever they are. */
@Composable
private fun ColumnScope.HighlightPage(e: Editor) {
    val count = e.project.captions.items.sumOf { c -> c.words.count { it.marked } }
    Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Pill("Choose words", icon = Icons.Rounded.BorderColor, filled = count == 0) { e.open(Panel.LINES); e.marking = true }
        Text("$count highlighted", color = Tone.Dim, style = MaterialTheme.typography.labelMedium)
    }
    LookPage(e, e.highlight, true, e::restyleHighlight)
    Divider()
    Label("Text")
    TextPage(e, e.highlight, true, e::restyleHighlight, placed = false)
}

/** Which words of the selected text the style is for. Words with a look of their own carry a dot. */
@Composable
private fun WordPicker(e: Editor) {
    val all = e.caption?.words ?: e.text?.words ?: return
    val chosen = e.words.map { it.id }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Scroller(Modifier.weight(1f)) {
            Chip("All", chosen.isEmpty()) { e.choose(null) }
            all.forEach { w -> Chip(w.text, w.id in chosen, dot = Tone.Scene.takeIf { w.style != null }) { e.choose(w.id) } }
        }
        if (all.any { it.style != null && (chosen.isEmpty() || it.id in chosen) }) IconBtn(Icons.Rounded.FormatClear, "Reset words", Modifier.padding(end = 8.dp), size = 22.dp) { e.plain() }
    }
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp), color = Tone.Dim, style = MaterialTheme.typography.labelLarge)

@Composable
private fun Divider() = Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().height(1.dp).background(Tone.Line))

/** Font, letters, how they are set, and where. */
@Composable
private fun ColumnScope.TextPage(e: Editor, s: CaptionStyle, some: Boolean, change: ((CaptionStyle) -> CaptionStyle) -> Unit = e::restyle, placed: Boolean = true) {
    fun once(f: (CaptionStyle) -> CaptionStyle) { change(f); e.end() }
    FontPicker(s) { f -> once { it.copy(font = f) } }
    // A dynamic text finds its own size; single words can still stand out
    if (s.fit != TextFit.DYNAMIC || some) SlideRow("Size", s.size, 16f..if (e.text == null) 300f else 600f, "${s.size.roundToInt()}", done = e::end) { v -> change { it.copy(size = v) } }
    SlideRow("Weight", s.weight.toFloat(), 100f..900f, "${s.weight}", done = e::end) { v -> change { it.copy(weight = (v / 100).roundToInt() * 100) } }
    Marks(listOf(Triple(Icons.Rounded.FormatBold, "Bold", s.bold), Triple(Icons.Rounded.FormatItalic, "Italic", s.italic), Triple(Icons.Rounded.FormatUnderlined, "Underline", s.underline), Triple(Icons.Rounded.StrikethroughS, "Strikethrough", s.strike))) { i ->
        once { when (i) { 0 -> it.copy(bold = !s.bold); 1 -> it.copy(italic = !s.italic); 2 -> it.copy(underline = !s.underline); else -> it.copy(strike = !s.strike) } }
    }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
        Segments(Letters.entries, s.capitals, { listOf("Capitals as typed", "All capitals", "No capitals", "Capital at the start")[it.ordinal] }, { v -> once { it.copy(letters = v, uppercase = false) } }, Modifier.weight(1f)) { v, tint ->
            if (v == Letters.AS_TYPED) Icon(Icons.Rounded.Block, null, Modifier.size(18.dp), tint) else Text(listOf("", "AA", "aa", "Aa")[v.ordinal], color = tint, fontWeight = FontWeight.Bold)
        }
        if (!some) Segments(Align.entries.filter { it != Align.FULL || s.fit == TextFit.JUSTIFY }, s.align, { "Align " + it.name.lowercase() }, { v -> once { it.copy(align = v) } }, Modifier.weight(1f)) { v, tint ->
            Icon(when (v) { Align.LEFT -> Icons.AutoMirrored.Rounded.FormatAlignLeft; Align.CENTER -> Icons.Rounded.FormatAlignCenter; Align.RIGHT -> Icons.AutoMirrored.Rounded.FormatAlignRight; Align.FULL -> Icons.Rounded.FormatAlignJustify }, null, Modifier.size(20.dp), tint)
        }
    }
    SwitchRow("Hide punctuation", s.hidePunctuation, mark = "?!") { v -> once { it.copy(hidePunctuation = v) } }
    Divider()
    Label("Spacing")
    SlideRow("Letters", s.letterSpacing, -10f..40f, "${s.letterSpacing.roundToInt()}", done = e::end) { v -> change { it.copy(letterSpacing = v) } }
    if (!some) {
        SlideRow("Words", s.wordSpacing, -20f..80f, "${s.wordSpacing.roundToInt()}", done = e::end) { v -> change { it.copy(wordSpacing = v) } }
        SlideRow("Lines", s.lineHeight, .6f..2f, "%.2f".format(s.lineHeight), done = e::end) { v -> change { it.copy(lineHeight = v) } }
        Divider()
        Label("Area")
        Chips(listOf(TextFit.NONE to "Free", TextFit.JUSTIFY to "Justify", TextFit.DYNAMIC to "Fit"), s.fit) { v -> once { it.copy(fit = v) } }
        val most = if (e.text == null) 1f else 2f
        SlideRow("Width", s.width, MIN_AREA..most, pct(s.width), done = e::end) { v -> e.area(s.x, s.y, v, s.height) }
        if (s.fit != TextFit.NONE) SlideRow("Height", s.height, MIN_AREA..most, pct(s.height), done = e::end) { v -> e.area(s.x, s.y, s.width, v) }
        else if (e.text == null) SlideRow("Max lines", s.maxLines.toFloat(), 1f..6f, "${s.maxLines}", done = e::end) { v -> change { it.copy(maxLines = v.roundToInt()) } }
        if (e.text == null && e.project.captions.syncAll) SwitchRow("Sync area", e.project.captions.syncArea, change = e::setSyncArea)
    }
    if (!placed) return SlideRow("Rotation", s.rotation, -180f..180f, "${s.rotation.roundToInt()}°", done = e::end) { v -> change { it.copy(rotation = if (v in -2f..2f) 0f else v) } }
    Divider()
    Label("Position")
    Scroller { listOf("Top" to .18f, "Center" to .5f, "Bottom" to .8f).forEach { (n, y) -> Chip(n, false) { e.place(.5f, y, 0f); e.end() } } }
    SlideRow("X", s.x, 0f..1f, pct(s.x), done = e::end) { v -> e.place(v, s.y, s.rotation) }
    SlideRow("Y", s.y, 0f..1f, pct(s.y), done = e::end) { v -> e.place(s.x, v, s.rotation) }
    SlideRow("Rotation", s.rotation, -180f..180f, "${s.rotation.roundToInt()}°", done = e::end) { v -> e.place(s.x, s.y, if (v in -2f..2f) 0f else v) }
}

/** Color and everything painted around the letters. */
@Composable
private fun ColumnScope.LookPage(e: Editor, s: CaptionStyle, some: Boolean, change: ((CaptionStyle) -> CaptionStyle) -> Unit = e::restyle) {
    fun gradient(f: (Gradient) -> Gradient) = change { it.copy(gradient = f(it.gradient)) }
    fun outline(f: (Outline) -> Outline) = change { it.copy(outline = f(it.outline)) }
    fun shadow(f: (Shadow) -> Shadow) = change { it.copy(shadow = f(it.shadow)) }
    fun backdrop(f: (Backdrop) -> Backdrop) = change { it.copy(backdrop = f(it.backdrop)) }
    Label("Color")
    ColorRow(s.color, e::end) { c -> change { it.copy(color = c) } }
    val g = s.gradient
    SwitchRow("Gradient", g.on) { v -> gradient { it.copy(on = v) }; e.end() }
    if (g.on) {
        ColorRow(g.color, e::end) { c -> gradient { it.copy(color = c) } }
        SlideRow("Angle", g.angle, 0f..360f, "${g.angle.roundToInt()}°", done = e::end) { v -> gradient { it.copy(angle = v) } }
    }
    Divider()
    val o = s.outline
    SwitchRow("Outline", o.on) { v -> outline { it.copy(on = v) }; e.end() }
    if (o.on) {
        ColorRow(o.color, e::end) { c -> outline { it.copy(color = c) } }
        SlideRow("Thickness", o.width, 0f..40f, "${o.width.roundToInt()}", done = e::end) { v -> outline { it.copy(width = v) } }
    }
    Divider()
    val w = s.shadow
    SwitchRow("Shadow", w.on) { v -> shadow { it.copy(on = v) }; e.end() }
    if (w.on) {
        ColorRow(w.color, e::end) { c -> shadow { it.copy(color = c) } }
        SlideRow("Opacity", w.opacity, 0f..1f, pct(w.opacity), done = e::end) { v -> shadow { it.copy(opacity = v) } }
        SlideRow("Blur", w.blur, 0f..80f, "${w.blur.roundToInt()}", done = e::end) { v -> shadow { it.copy(blur = v) } }
        SlideRow("Spread", w.spread, 0f..40f, "${w.spread.roundToInt()}", done = e::end) { v -> shadow { it.copy(spread = v) } }
        SlideRow("Horizontal", w.dx, -60f..60f, "${w.dx.roundToInt()}", done = e::end) { v -> shadow { it.copy(dx = v) } }
        SlideRow("Vertical", w.dy, -60f..60f, "${w.dy.roundToInt()}", done = e::end) { v -> shadow { it.copy(dy = v) } }
    }
    Divider()
    val b = s.backdrop
    SwitchRow("Background", b.on) { v -> backdrop { it.copy(on = v) }; e.end() }
    if (b.on) {
        if (!some) Chips(listOf(false to "Box", true to "Lines"), b.lines, Modifier.padding(bottom = 10.dp)) { v -> backdrop { it.copy(lines = v) }; e.end() }
        ColorRow(b.color, e::end) { c -> backdrop { it.copy(color = c) } }
        SlideRow("Opacity", b.opacity, 0f..1f, pct(b.opacity), done = e::end) { v -> backdrop { it.copy(opacity = v) } }
        SlideRow("Padding", b.pad, 0f..80f, "${b.pad.roundToInt()}", done = e::end) { v -> backdrop { it.copy(pad = v) } }
        SlideRow("Corners", b.radius, 0f..80f, "${b.radius.roundToInt()}", done = e::end) { v -> backdrop { it.copy(radius = v) } }
    }
    if (!some) {
        Divider()
        Label("Blend")
        BlendChips(s.blend) { v -> change { it.copy(blend = v) }; e.end() }
        SlideRow("Opacity", s.opacity, 0f..1f, pct(s.opacity), done = e::end) { v -> change { it.copy(opacity = v) } }
    }
}

// ---- Animations, shown on a sample

/** How long a sample stays, and how long it is gone before it starts again. */
private const val SHOWN_US = 2_400_000L
private const val GONE_US = 350_000L
private val sample = "Make it yours".split(" ").mapIndexed { i, w -> Word("$i", w, i * 500_000L, (i + 1) * 500_000L) }.let { Caption("sample", 0, SHOWN_US, it) }

private val reveals = listOf(Reveal.ALL to "All", Reveal.WORD to "One word", Reveal.FADE to "Fade in", Reveal.CUT to "Hard cut", Reveal.ACCUMULATE to "Accumulate")
private val motions = listOf(
    Motion.NONE to "None", Motion.FADE to "Fade", Motion.UP to "Up", Motion.DOWN to "Down", Motion.LEFT to "Left", Motion.RIGHT to "Right", Motion.GROW to "Grow", Motion.SHRINK to "Shrink", Motion.SPIN to "Spin",
)
private val idles = listOf(Idle.NONE to "None", Idle.PULSE to "Pulse", Idle.FLOAT to "Float", Idle.SWING to "Swing", Idle.SPIN to "Spin")

@Composable
private fun ColumnScope.MotionPage(e: Editor, s: CaptionStyle) {
    val clock = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis { clock.longValue = (it - start) * 1000 }
    }
    fun once(f: (CaptionStyle) -> CaptionStyle) { e.restyle(f); e.end() }
    val plain = CaptionStyle(font = s.font, weight = s.weight, reveal = Reveal.ALL, fadeMs = 350, enterMs = 700, leaveMs = 700)
    Label("Reveal")
    Samples(reveals, s.reveal, clock, { plain.copy(reveal = it) }) { v -> once { it.copy(reveal = v) } }
    if (s.reveal == Reveal.FADE) SlideRow("Fade", s.fadeMs.toFloat(), 20f..1000f, "${s.fadeMs} ms", done = e::end) { v -> e.restyle { it.copy(fadeMs = v.roundToInt()) } }
    e.text?.let { t -> if (s.reveal != Reveal.ALL) SlideRow("Per word", t.wordMs.toFloat(), 30f..1500f, "${t.wordMs} ms", done = e::end) { v -> e.updateText { it.copy(wordMs = v.roundToInt()) } } }
    Label("In")
    Samples(motions, s.enter, clock, { plain.copy(enter = it) }) { v -> once { it.copy(enter = v) } }
    if (s.enter != Motion.NONE) SlideRow("Time", s.enterMs.toFloat(), 50f..2000f, "${s.enterMs} ms", done = e::end) { v -> e.restyle { it.copy(enterMs = v.roundToInt()) } }
    Label("Out")
    Samples(motions, s.leave, clock, { plain.copy(leave = it) }) { v -> once { it.copy(leave = v) } }
    if (s.leave != Motion.NONE) SlideRow("Time", s.leaveMs.toFloat(), 50f..2000f, "${s.leaveMs} ms", done = e::end) { v -> e.restyle { it.copy(leaveMs = v.roundToInt()) } }
    Label("Loop")
    Samples(idles, s.idle, clock, { plain.copy(idle = it) }) { v -> once { it.copy(idle = v) } }
}

/** One card per choice that plays it, with its name below. */
@Composable
private fun <T> Samples(items: List<Pair<T, String>>, value: T, clock: LongState, style: (T) -> CaptionStyle, pick: (T) -> Unit) {
    ChoiceRow(items, value) { v, name, mark ->
        val on = v == value
        Column(mark.clip(RoundedCornerShape(12.dp)).selectable(on, role = Role.RadioButton) { pick(v) }, Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally) {
            Sample(style(v), on, clock)
            Text(name, Modifier.padding(bottom = 4.dp), color = if (on) Color.White else Tone.Dim, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Plays [s] with the same functions the renderer uses. The time is only read while drawing, so nothing recomposes. */
@Composable
private fun Sample(s: CaptionStyle, on: Boolean, clock: LongState) {
    val texts = rememberTextMeasurer()
    val words = remember(s.font, s.weight) {
        val look = TextStyle(Color.White, 17.sp, fontFamily = FontFamily(Fonts.typeface(s.font, s.weight)))
        sample.words.map { texts.measure(it.text, look) }
    }
    val shape = RoundedCornerShape(12.dp)
    Canvas(Modifier.size(112.dp, 62.dp).clip(shape).background(Tone.Raised).border(2.dp, if (on) Color.White else Color.Transparent, shape)) {
        val still = s.reveal == Reveal.ALL && !s.moves
        val us = if (still) 0 else if (s.idle != Idle.NONE) clock.longValue else clock.longValue % (SHOWN_US + GONE_US)
        if (us >= SHOWN_US && s.idle == Idle.NONE) return@Canvas
        val alpha = sample.reveal(us % SHOWN_US, s)
        val pose = s.pose(us, if (s.idle != Idle.NONE) Long.MAX_VALUE else SHOWN_US)
        val gap = 5.dp.toPx()
        // These two leave no room for words that are not there
        val there = words.indices.filter { alpha[it] > 0f || s.reveal != Reveal.WORD && s.reveal != Reveal.ACCUMULATE }
        fun width(l: List<Int>) = l.sumOf { words[it].size.width } + gap * (l.size - 1)
        val fit = min(1f, size.width * .84f / width(words.indices.toList()))
        // Moves are as large next to the letters as they are in a video
        val unit = 17.sp.toPx() / s.size
        withTransform({
            translate(center.x + pose.dx * unit, center.y + pose.dy * unit)
            rotate(pose.turn, Offset.Zero)
            scale(pose.scale * fit, pose.scale * fit, Offset.Zero)
        }) {
            var x = -width(there) / 2
            there.forEach { i ->
                drawText(words[i], topLeft = Offset(x, -words[i].size.height / 2f), alpha = alpha[i] * pose.alpha)
                x += words[i].size.width + gap
            }
        }
    }
}

@Composable
private fun Templates(e: Editor, s: CaptionStyle) {
    val all by Store.templates.collectAsState()
    var naming by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<Template?>(null) }
    val shape = RoundedCornerShape(12.dp)
    // The first place is for saving a new one
    (listOf(null) + all).chunked(3).forEach { row ->
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
            repeat(3) { i ->
                val card = Modifier.weight(1f).height(76.dp).clip(shape)
                val t = row.getOrNull(i)
                if (i >= row.size) Box(card)
                else if (t == null) Box(card.border(1.dp, Tone.Line, shape).clickable { naming = true }, Alignment.Center) { Text("Save", style = MaterialTheme.typography.labelLarge) }
                else {
                    val on = t.style.copy(x = s.x, y = s.y, rotation = s.rotation) == s
                    Box(card.background(Tone.Raised).border(2.dp, if (on) Color.White else Color.Transparent, shape).combinedClickable(onLongClickLabel = "Delete", onLongClick = { remove = t }) { e.apply(t) }.padding(6.dp), Alignment.Center) {
                        Text(when (t.style.capitals) { Letters.UPPER -> t.name.uppercase(); Letters.LOWER -> t.name.lowercase(); else -> t.name }, fontFamily = remember(t.style.font, t.style.weight) { FontFamily(Fonts.typeface(t.style.font, t.style.weight)) }, color = Color(t.style.color), autoSize = TextAutoSize.StepBased(10.sp, 19.sp), textAlign = TextAlign.Center, maxLines = 1)
                    }
                }
            }
        }
    }
    if (naming) NameDialog("Template", "", { naming = false }) { n -> Store.setTemplates { it + Template(name = n, style = s) } }
    remove?.let { t -> Confirm("Delete ${t.name}?", "Delete", { remove = null }) { Store.setTemplates { l -> l.filter { it.id != t.id } } } }
}

@Composable
private fun FontPicker(s: CaptionStyle, pick: (String) -> Unit) {
    var fonts by remember { mutableStateOf(Fonts.all()) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { val f = runCatching { Fonts.import(u) }.getOrNull(); if (f == null) Jobs.fail("Unsupported font") else { fonts = Fonts.all(); pick(f.id) } }
    }
    fonts.chunked((fonts.size + 1) / 2).forEachIndexed { i, row ->
        Scroller(Modifier.padding(vertical = 4.dp)) {
            if (i == 0) Chip("Import", false) { open.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream")) }
            if (i == 0 && !Fonts.has(s.font)) Chip("${s.font.substringBeforeLast('.')} is missing", true, dot = Tone.Cut) {}
            row.forEach { f ->
                val on = f.id == s.font
                Box(Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) Color.White else Tone.Raised).clickable { pick(f.id) }.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(f.label, fontFamily = remember(f.id) { FontFamily(Fonts.typeface(f.id, 700)) }, color = if (on) Color.Black else Color.White, fontSize = 18.sp, maxLines = 1)
                }
            }
        }
    }
}

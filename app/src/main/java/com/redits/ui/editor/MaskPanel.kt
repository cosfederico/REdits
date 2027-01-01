package com.redits.ui.editor

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.redits.data.Store
import com.redits.engine.patternPictures
import com.redits.model.*
import com.redits.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** One choice with the outline of a mask, or a sign for what has none. */
@Composable
private fun ShapeButton(a: Mask, name: String, on: Boolean, number: Int? = null, click: () -> Unit) = Row(
    Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Color.White else Tone.Raised).selectable(on, role = Role.RadioButton, onClick = click).semantics { contentDescription = name }.padding(horizontal = 12.dp),
    Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
) {
    val tint = if (on) Color.Black else Color.White
    val picture = a.pattern?.let { p -> cards()?.get(p.kind.ordinal) }
    if (a.kind == MaskKind.MEDIA) Icon(if (a.matte!!.from == MatteFrom.TRACK) Icons.Rounded.Layers else Icons.Rounded.Image, null, Modifier.size(20.dp), tint)
    else Canvas(Modifier.size(20.dp)) {
        if (a.kind == MaskKind.PATTERN) picture?.let { b -> b.height.let { drawImage(b, IntOffset((b.width - it) / 2, 0), IntSize(it, it), dstSize = IntSize(size.width.toInt(), size.height.toInt()), colorFilter = ColorFilter.tint(tint)) } }
        else drawPath(Path().apply { a.copy(width = 1f, height = 1f).outline().let { o -> for (i in o.indices step 2) (size.width * (.5f + o[i]) to size.height * (.5f + o[i + 1])).let { (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) } }; close() }, tint)
    }
    if (number != null) Text("$number", color = tint, style = MaterialTheme.typography.labelLarge)
}

/** The masks of the clip in their order on top, below them the kinds there are, and the chosen one. */
@Composable
fun MaskPanel(e: Editor) {
    val c = e.clip ?: return
    val a = e.mask
    var menu by remember { mutableStateOf(false) }
    var page by remember(c.id, a?.id, a?.kind) { mutableStateOf(a?.kind ?: MaskKind.SHAPE) }
    if (a != null) Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Scroller(Modifier.weight(1f)) {
            c.masks.forEachIndexed { i, m -> ShapeButton(m, "Mask ${i + 1}", m.id == a.id, i + 1) { e.maskId = m.id; page = m.kind } }
            IconBtn(Icons.Rounded.Add, "Add mask") {
                when (page) {
                    MaskKind.SHAPE -> e.addMask(a.shape)
                    MaskKind.PATTERN -> e.makeMask(true) { (a.pattern?.kind ?: PatternKind.SUNBURST).on(it) }
                    MaskKind.MEDIA -> e.makeMask(true) { it.copy(matte = Matte(), width = 1f, height = 1f, feather = 1f) }
                }
            }
        }
        if (c.masks.size > 1) Box {
            IconBtn(Icons.Rounded.SwapVert, "Order", size = 22.dp) { menu = true }
            PopupMenu(menu, { menu = false }, listOfNotNull(
                MenuItem("Move earlier", Icons.Rounded.ChevronLeft) { e.reorderMask(-1) }.takeIf { a.id != c.masks.first().id },
                MenuItem("Move later", Icons.Rounded.ChevronRight) { e.reorderMask(1) }.takeIf { a.id != c.masks.last().id },
            ))
        }
        IconBtn(Icons.Rounded.DeleteOutline, "Delete mask", size = 22.dp) { e.removeMask() }
    }
    Chips(MaskKind.entries.map { it to it.label }, page, Modifier.padding(vertical = 6.dp)) { k ->
        page = k
        if (a?.kind != k) c.masks.lastOrNull { it.kind == k }?.let { e.maskId = it.id }
    }
    Swap(page) { p ->
        // Choosing something from a section without a mask adds one, which combines with the others
        val mine = a?.takeIf { it.kind == p }
        Column(Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
            when (p) {
                MaskKind.SHAPE -> Shapes(e, mine)
                MaskKind.PATTERN -> Patterns(e, c, mine)
                MaskKind.MEDIA -> Mattes(e, c, mine)
            }
        }
    }
}

/** What the mask does to the ones before it. */
@Composable
private fun Mix(e: Editor, a: Mask) = Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    // A single mask has nothing to work with
    if (e.clip?.masks.orEmpty().size > 1 || a.mode != MaskMode.ADD) Segments(MaskMode.entries, a.mode, { it.label }, { v -> e.updateMask { it.copy(mode = v) }; e.end() }, Modifier.weight(1f)) { v, tint -> Text(v.label, color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
    Chip("Invert", a.invert) { e.updateMask { it.copy(invert = !it.invert) }; e.end() }
}

@Composable
private fun Turn(e: Editor, a: Mask) = SlideRow("Rotation", a.rotation, -180f..180f, "${a.rotation.roundToInt()}°", done = e::end) { v -> e.updateMask { it.copy(rotation = if (v in -3f..3f) 0f else v) } }

@Composable
private fun Place(e: Editor, a: Mask) {
    // Some patterns start from a point
    val name = if (a.pattern?.kind in setOf(PatternKind.SUNBURST, PatternKind.SPIRAL, PatternKind.RINGS)) "Center" else null
    SlideRow(name?.let { "$it X" } ?: "Horizontal", a.x - .5f, -.5f..0.5f, pct(a.x - .5f), done = e::end) { v -> e.updateMask { it.copy(x = .5f + if (v in -.01f..0.01f) 0f else v) } }
    SlideRow(name?.let { "$it Y" } ?: "Vertical", a.y - .5f, -.5f..0.5f, pct(a.y - .5f), done = e::end) { v -> e.updateMask { it.copy(y = .5f + if (v in -.01f..0.01f) 0f else v) } }
}

@Composable
private fun Shapes(e: Editor, a: Mask?) {
    fun set(f: (Mask) -> Mask) = e.updateMask(f)
    Scroller(Modifier.padding(vertical = 6.dp)) {
        MaskShape.entries.forEach { s -> ShapeButton(Mask(shape = s), s.label, a?.shape == s) { if (a == null) e.addMask(s) else { set { it.copy(shape = s) }; e.end() } } }
    }
    if (a == null) return
    Mix(e, a)
    SlideRow("Size", a.size, MIN_MASK..2f, pct(a.size), done = e::end) { v -> set { it.scaled(v / it.size) } }
    SlideRow("Feather", a.feather, 0f..1f, pct(a.feather), done = e::end) { v -> set { it.copy(feather = v) } }
    SlideRow("Width", a.width, MIN_MASK..2f, pct(a.width), done = e::end) { v -> set { it.copy(width = v) } }
    SlideRow("Height", a.height, MIN_MASK..2f, pct(a.height), done = e::end) { v -> set { it.copy(height = v) } }
    Turn(e, a)
    if (a.shape == MaskShape.RECTANGLE) SlideRow("Corners", a.corners, 0f..1f, pct(a.corners), done = e::end) { v -> set { it.copy(corners = v) } }
}

// ---- Patterns

/** Size of the pictures on the cards, drawn by the same shader as the real thing. */
private const val CARD_W = 224
private const val CARD_H = 124
/** Small enough that the sliders below can be seen. */
private val CARD = DpSize(96.dp, 54.dp)
/** Steps and length of a sample that moves. */
private const val STEPS = 30
private const val LOOP_US = 3_000_000L

private var drawn: List<ImageBitmap>? = null

/** One picture for every kind of pattern. They never change, so they are drawn once. */
@Composable
private fun cards(): List<ImageBitmap>? = produceState(drawn) {
    if (value == null) value = withContext(Dispatchers.Default) { patternPictures(PatternKind.entries.map { it.on(Mask()) }, CARD_W, CARD_H).map(Bitmap::asImageBitmap) }.also { drawn = it }
}.value

/** Behind the picture of the clip, so the pattern can also be seen in a dark one. */
private val BEHIND = Brush.linearGradient(listOf(Color(0xFF7FCBFF), Color(0xFF4A62E0)))
private val BEFORE = listOf(Color(0xFFFFB347), Color(0xFF7A2E5D))

/** The clip with the mask that [mask] gives while drawing. */
@Composable
private fun Cut(still: ImageBitmap?, mask: () -> ImageBitmap?) = Box(Modifier.fillMaxSize().background(BEHIND)) {
    Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        scene(still, Clip("", "", 0, 1), Veil(), BEFORE)
        mask()?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), blendMode = BlendMode.DstIn) }
    }
}

@Composable
private fun Patterns(e: Editor, c: Clip, a: Mask?) {
    val still = e.still(c, c.inUs + c.durationUs / 2)
    val cards = cards()
    Samples(PatternKind.entries.map { it to it.label }, a?.pattern?.kind, Modifier.padding(vertical = 4.dp), CARD, pick = { k ->
        // The look goes along from one to the next as far as it is the same for both
        if (a?.pattern?.kind != k) e.makeMask(a == null) { m -> k.on(m).let { n -> if (a == null) n else n.copy(x = a.x, y = a.y, rotation = a.rotation, zeroUs = a.zeroUs, pattern = n.pattern!!.copy(moves = a.pattern!!.moves.filterKeys { it in k.moves }, vary = a.pattern.vary)) } }
    }) { k -> Cut(still) { cards?.get(k.ordinal) } }
    val p = a?.pattern ?: return
    var moving by remember { mutableStateOf(false) }
    Chips(listOf(false to "Look", true to "Animation"), moving, Modifier.padding(bottom = 4.dp)) { moving = it }
    fun set(f: (Pattern) -> Pattern) = e.updateMask { m -> m.copy(pattern = m.pattern?.let(f)) }
    Swap(moving) { on ->
        if (on) PatternMoves(e, p, still, ::set) else {
            Mix(e, a)
            p.kind.count?.let { name -> SlideRow(name, p.count, 1f..MAX_COUNT, "${p.count.roundToInt()}", done = e::end) { v -> set { it.copy(count = v.roundToInt().toFloat()) } } }
            SlideRow("Thickness", p.cover, 0f..1f, pct(p.cover), done = e::end) { v -> set { it.copy(cover = v) } }
            if (p.kind.sized) SlideRow("Size", a.size, MIN_MASK..1f, pct(a.size), done = e::end) { v -> e.updateMask { it.scaled(v / it.size) } }
            p.kind.bend?.let { name -> SlideRow(name, p.bend, (if (name == "Height") 0f else -2f)..2f, pct(p.bend), done = e::end) { v -> set { it.copy(bend = if (v in -.04f..0.04f) 0f else v) } } }
            SlideRow("Feather", a.feather, 0f..1f, pct(a.feather), done = e::end) { v -> e.updateMask { it.copy(feather = v) } }
            if (p.kind != PatternKind.RINGS) Turn(e, a)
            Place(e, a)
            if (p.kind.varied) SlideRow("Variation", p.vary, 0f..1f, pct(p.vary), done = e::end) { v -> set { it.copy(vary = v) } }
            if (!p.kind.varied || p.vary > 0f) SlideRow("Randomize", p.phase, 0f..1f, pct(p.phase), done = e::end) { v -> set { it.copy(phase = v) } }
            if (PatternMove.GROW in p.kind.moves) SlideRow("Shift", p.shift, 0f..1f, pct(p.shift), done = e::end) { v -> set { it.copy(shift = v) } }
        }
    }
}

/** Any number of animations at once, each with its own speed. */
@Composable
private fun PatternMoves(e: Editor, p: Pattern, still: ImageBitmap?, set: ((Pattern) -> Pattern) -> Unit) {
    val moves = PatternMove.entries.filter { it in p.kind.moves }
    // A little faster than they start out, as the card is small
    val films by produceState<Map<PatternMove, List<ImageBitmap>>>(emptyMap(), p.kind) {
        value = emptyMap()
        value = withContext(Dispatchers.Default) {
            val shots = moves.flatMap { m -> val a = p.kind.on(Mask()).let { it.copy(pattern = it.pattern!!.copy(vary = if (m == PatternMove.EVOLVE && p.kind.varied) 1f else 0f, moves = mapOf(m to m.start * 1.5f))) }; List(STEPS) { a.playing(LOOP_US * it / STEPS) } }
            moves.zip(patternPictures(shots, CARD_W * 3 / 4, CARD_H * 3 / 4).map(Bitmap::asImageBitmap).chunked(STEPS)).toMap()
        }
    }
    val clock = rememberClock()
    Samples(moves.map { it to it.label }, null, Modifier.padding(vertical = 4.dp), CARD, pick = { m ->
        // Parts that are all the same have nothing to change into
        set { q -> if (m in q.moves) q.copy(moves = q.moves - m) else q.copy(moves = q.moves + (m to m.start), vary = if (m == PatternMove.EVOLVE && q.kind.varied && q.vary == 0f) .6f else q.vary) }; e.end()
    }, chosen = { it in p.moves }) { m -> Cut(still) { films[m]?.get((clock.longValue % LOOP_US * STEPS / LOOP_US).toInt()) } }
    moves.forEach { m ->
        val v = p.moves[m]
        Reveal(v != null) {
            val now = v ?: m.start
            SlideRow(m.label, now, (if (m.both) -m.most else .05f)..m.most, when (m) { PatternMove.ROTATE -> "${now.roundToInt()}°/s"; PatternMove.SLIDE, PatternMove.CLIMB -> "${pct(now)}/s"; else -> "%.2f/s".format(now) }, done = e::end) { to -> set { it.copy(moves = it.moves + (m to to)) } }
        }
    }
}

// ---- Pictures as masks

/** Where a picture comes from: the clip itself, a file, or a track by its id. */
private data class Origin(val from: MatteFrom, val track: String? = null)

/** What is left of a picture in one channel. */
private fun Channel.gray(): ColorFilter? {
    val l = when (this) { Channel.LUMA -> listOf(.2126f, .7152f, .0722f, 0f); Channel.RED -> listOf(1f, 0f, 0f, 0f); Channel.GREEN -> listOf(0f, 1f, 0f, 0f); Channel.BLUE -> listOf(0f, 0f, 1f, 0f); Channel.ALPHA -> listOf(0f, 0f, 0f, 1f); Channel.COLOR -> return null }
    return ColorFilter.colorMatrix(ColorMatrix(FloatArray(20) { i -> if (i == 19) 255f else if (i < 15 && i % 5 < 4) l[i % 5] else 0f }))
}

@Composable
private fun Mattes(e: Editor, c: Clip, a: Mask?) {
    val p = e.project
    val t = a?.matte
    val media by Store.media.collectAsState()
    val at by e.player.position.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) e.maskWith(it) }
    val own = p.trackOf(c.id)
    fun under(track: String?): Clip? = p.clipsOf(track.orEmpty()).let { l -> l.find { at in it.startUs until it.endUs } ?: l.firstOrNull() }
    fun Clip.here() = (at - startUs + inUs).coerceIn(inUs, outUs)
    @Composable fun picture(o: Origin): ImageBitmap? = when (o.from) {
        MatteFrom.SELF -> e.still(c, c.here())
        MatteFrom.MEDIA -> t?.mediaId?.let { id -> e.still(id, if (media[id]?.isImage == true) 0 else a.loop(c.here(), media[id]?.durationUs ?: 1)) }
        MatteFrom.TRACK -> under(o.track).let { e.still(it, it?.here() ?: 0) }
    }
    val origins = listOf(Origin(MatteFrom.SELF) to "This clip", Origin(MatteFrom.MEDIA) to "Photo or video") +
        p.tracks.filter { it.id != own && it.clips.isNotEmpty() }.map { Origin(MatteFrom.TRACK, it.id) to if (it.id == MAIN) "Main video" else "Overlay ${p.overlays.indexOf(it) + 1}" }
    val now = t?.let { Origin(it.from, it.track.takeIf { _ -> t.from == MatteFrom.TRACK }) }
    Samples(origins, now, Modifier.padding(vertical = 4.dp), CARD, pick = { o ->
        if (o.from == MatteFrom.MEDIA) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) else e.matte { it.copy(from = o.from, track = o.track) }
    }) { o ->
        val b = picture(o)
        if (b != null) Canvas(Modifier.fillMaxSize()) { scene(b, Clip("", "", 0, 1), Veil(), BEFORE) }
        else Box(Modifier.fillMaxSize(), Alignment.Center) { Icon(if (o.from == MatteFrom.MEDIA) Icons.Rounded.AddPhotoAlternate else Icons.Rounded.Layers, null, Modifier.size(26.dp)) }
    }
    if (a == null || t == null || now == null) return
    val still = picture(now)
    Samples(Channel.entries.map { it to it.label }, t.channel, Modifier.padding(vertical = 4.dp), CARD, pick = { v -> e.updateMask { it.through(v) }; e.end() }) { v ->
        val gray = remember(v) { v.gray() }
        Canvas(Modifier.fillMaxSize()) {
            val k = if (still == null) 1f else maxOf(size.width / still.width, size.height / still.height)
            if (still == null) drawRect(Brush.linearGradient(BEFORE), colorFilter = gray)
            else drawImage(still, dstOffset = IntOffset(((size.width - still.width * k) / 2).toInt(), ((size.height - still.height * k) / 2).toInt()), dstSize = IntSize((still.width * k).roundToInt(), (still.height * k).roundToInt()), colorFilter = gray)
            if (v == Channel.COLOR) { drawCircle(Color.White, 13.dp.toPx()); drawCircle(Color(t.color), 11.dp.toPx()) }
        }
    }
    Mix(e, a)
    if (t.channel == Channel.COLOR) {
        fun paint(color: Int) = e.updateMask { m -> m.copy(matte = m.matte?.copy(color = color)) }
        still?.let { Dropper(it, ::paint, e::end) }
        ColorRow(t.color, e::end, ::paint)
        SlideRow("Tolerance", t.level, 0f..0.6f, pct(t.level / .6f), done = e::end) { v -> e.updateMask { m -> m.copy(matte = m.matte?.copy(level = v)) } }
        SlideRow("Softness", a.feather, 0f..0.5f, pct(a.feather * 2), done = e::end) { v -> e.updateMask { it.copy(feather = v) } }
    } else {
        SlideRow("Threshold", t.level, 0f..1f, pct(t.level), done = e::end) { v -> e.updateMask { m -> m.copy(matte = m.matte?.copy(level = v)) } }
        SlideRow("Softness", a.feather, 0f..1f, pct(a.feather), done = e::end) { v -> e.updateMask { it.copy(feather = v) } }
    }
    if (t.from == MatteFrom.MEDIA) { SlideRow("Size", a.size, .1f..MAX_MASK, pct(a.size), done = e::end) { v -> e.updateMask { it.scaled(v / it.size) } }; Turn(e, a); Place(e, a) }
    p.tracks.find { it.id == t.track && t.from == MatteFrom.TRACK }?.let { o -> SwitchRow("Hide the track itself", o.hidden) { on -> e.edit { q -> q.withTracks(q.tracks.map { if (it.id == o.id) it.copy(hidden = on) else it }) } } }
}

/** A picture to take a color from, by a tap or while the finger moves over it. */
@Composable
private fun Dropper(b: ImageBitmap, pick: (Int) -> Unit, done: () -> Unit) = Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
    var spot by remember { mutableStateOf<Offset?>(null) }
    Canvas(Modifier.height(130.dp).aspectRatio(b.width / b.height.toFloat()).clip(RoundedCornerShape(12.dp)).semantics { contentDescription = "Pick a color" }.pointerInput(b) {
        val pixels = b.asAndroidBitmap()
        awaitEachGesture {
            var c = awaitFirstDown()
            while (true) {
                c.consume()
                val o = Offset((c.position.x / size.width).coerceIn(0f, 1f), (c.position.y / size.height).coerceIn(0f, 1f))
                spot = o
                pick(pixels.getPixel((o.x * (b.width - 1)).roundToInt(), (o.y * (b.height - 1)).roundToInt()) or 0xFF000000.toInt())
                if (!c.pressed) break
                c = awaitPointerEvent().changes.first()
            }
            done()
        }
    }) {
        drawImage(b, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
        spot?.let { o -> Offset(o.x * size.width, o.y * size.height).let { drawCircle(Color.Black, 10.dp.toPx(), it, style = Stroke(4.dp.toPx())); drawCircle(Color.White, 10.dp.toPx(), it, style = Stroke(2.dp.toPx())) } }
    }
    Text("Tap the picture to take a color from it", color = Tone.Dim, style = MaterialTheme.typography.labelMedium)
}

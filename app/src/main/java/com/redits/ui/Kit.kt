package com.redits.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.redits.work.JobState
import com.redits.work.Jobs

@Composable
fun Tool(icon: ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, badge: JobState? = null, click: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled, role = Role.Button, onClick = click)
            .alpha(if (enabled) 1f else 0.35f).defaultMinSize(minWidth = 66.dp).padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (badge != null) Progress(badge.progress, 24.dp) else Icon(icon, null, Modifier.size(24.dp), tint = if (on) Color.Black else Color.White)
            if (on && badge == null) Box(Modifier.size(34.dp, 28.dp).background(Color.White, RoundedCornerShape(8.dp)), Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = Color.Black) }
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (on) Color.White else Tone.Dim, maxLines = 1)
    }
}

@Composable
fun Progress(value: Float, size: Dp) {
    if (value <= 0f) CircularProgressIndicator(Modifier.size(size), strokeWidth = 2.5.dp)
    else CircularProgressIndicator({ value }, Modifier.size(size), strokeWidth = 2.5.dp, trackColor = Tone.Line)
}

/** Says its name when it is held. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IconBtn(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Color.White, size: Dp = 24.dp, click: () -> Unit) {
    Box(modifier.size(44.dp), propagateMinConstraints = true) {
        TooltipBox(TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above), { PlainTooltip(shape = CircleShape, containerColor = Color.White, contentColor = Color.Black) { Text(label, Modifier.padding(horizontal = 6.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge) } }, rememberTooltipState()) {
            Box(Modifier.fillMaxSize().clip(CircleShape).clickable(enabled, role = Role.Button, onClick = click).alpha(if (enabled) 1f else 0.3f), Alignment.Center) { Icon(icon, label, Modifier.size(size), tint) }
        }
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, filled: Boolean = true, enabled: Boolean = true, click: () -> Unit) {
    Row(
        modifier.clip(CircleShape).background(if (!filled) Tone.Raised else if (enabled) Color.White else Tone.Dim).clickable(enabled, role = Role.Button, onClick = click)
            .defaultMinSize(minHeight = 40.dp).padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        val c = if (filled) Color.Black else if (enabled) Color.White else Tone.Dim
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = c)
        Text(text, color = c, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
fun Chip(text: String, on: Boolean, modifier: Modifier = Modifier, dot: Color? = null, icon: ImageVector? = null, click: () -> Unit) {
    Row(
        modifier.clip(CircleShape).background(if (on) Color.White else Tone.Raised)
            .clickable(role = Role.Button, onClick = click).defaultMinSize(minHeight = 36.dp).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) Box(Modifier.size(8.dp).background(dot, CircleShape))
        Text(text, color = if (on) Color.Black else Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (icon != null) Icon(icon, "Not downloaded", Modifier.size(16.dp), tint = if (on) Color.Black else Color.White)
    }
}

@Composable
fun Scroller(modifier: Modifier = Modifier, gap: Dp = 8.dp, state: ScrollState = rememberScrollState(), content: @Composable RowScope.() -> Unit) = Row(
    modifier.fillMaxWidth().horizontalScroll(state).padding(horizontal = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically, content = content,
)

@Composable
fun <T> Chips(items: List<Pair<T, String>>, value: T?, modifier: Modifier = Modifier, icon: (T) -> ImageVector? = { null }, pick: (T) -> Unit) {
    ChoiceRow(items, value, modifier) { v, name, mark -> Chip(name, v == value, mark, icon = icon(v)) { pick(v) } }
}

/** A [Scroller] that starts at the chosen item. Only the row moves there, not the page it lies on. */
@Composable
fun <T> ChoiceRow(items: List<Pair<T, String>>, value: T?, modifier: Modifier = Modifier, item: @Composable (T, String, Modifier) -> Unit) {
    val state = rememberScrollState()
    var middle by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(middle != null) { middle?.let { state.scrollTo((it - state.viewportSize / 2).toInt()) } }
    Scroller(modifier, state = state) {
        items.forEach { (v, name) -> item(v, name, if (v == value && middle == null) Modifier.onPlaced { middle = it.positionInParent().x + it.size.width / 2f } else Modifier) }
    }
}

/** How long menus take to change their size or give way to others. */
const val SLIDE_MS = 240

/** Follows changes in the size of its content smoothly. What lies in it can appear and leave at once. */
fun Modifier.smooth() = animateContentSize(tween(SLIDE_MS))

/** Pages that fade into each other. Whatever is around them follows their size with [smooth]. */
@Composable
fun <T> Swap(page: T, modifier: Modifier = Modifier, key: (T) -> Any? = { it }, content: @Composable (T) -> Unit) = AnimatedContent(
    page, modifier, { fadeIn(tween(SLIDE_MS)) togetherWith fadeOut(tween(SLIDE_MS / 2)) using SizeTransform(false) { _, _ -> snap() } }, label = "swap", contentKey = key,
) { Column { content(it) } }

/** Rows that unfold in the middle of a page. */
@Composable
fun Reveal(on: Boolean, content: @Composable () -> Unit) = AnimatedVisibility(on, enter = expandVertically(tween(SLIDE_MS)) + fadeIn(tween(SLIDE_MS)), exit = shrinkVertically(tween(SLIDE_MS)) + fadeOut(tween(SLIDE_MS / 2))) { Column { content() } }

/** Microseconds that run on, for samples that play. Read it only while drawing, so nothing recomposes. */
@Composable
fun rememberClock(): LongState {
    val clock = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis { clock.longValue = (it - start) * 1000 }
    }
    return clock
}

/** One card per choice that shows what it looks like, with its name below. */
@Composable
fun <T> Samples(items: List<Pair<T, String>>, value: T?, modifier: Modifier = Modifier, size: DpSize = DpSize(112.dp, 62.dp), enabled: Boolean = true, pick: (T) -> Unit, chosen: (T) -> Boolean = { it == value }, show: @Composable (T) -> Unit) {
    ChoiceRow(items, value, modifier.alpha(if (enabled) 1f else .35f)) { v, name, mark ->
        val on = chosen(v)
        val shape = RoundedCornerShape(12.dp)
        Column(mark.clip(shape).selectable(on, enabled, Role.RadioButton) { pick(v) }, Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally) {
            Box(Modifier.size(size).clip(shape).background(Tone.Raised).border(2.dp, if (on) Color.White else Color.Transparent, shape)) { show(v) }
            Text(name, Modifier.padding(bottom = 4.dp), color = if (on) Color.White else Tone.Dim, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** A few exclusive choices, each drawn by [show]. */
@Composable
fun <T> Segments(items: List<T>, value: T, name: (T) -> String, pick: (T) -> Unit, modifier: Modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), show: @Composable (T, Color) -> Unit) = Row(
    modifier.clip(RoundedCornerShape(12.dp)).background(Tone.Raised).padding(3.dp),
) {
    items.forEach { v ->
        Box(Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(9.dp)).background(if (v == value) Color.White else Color.Transparent).selectable(v == value, role = Role.RadioButton) { pick(v) }.semantics { contentDescription = name(v) }, Alignment.Center) {
            show(v, if (v == value) Color.Black else Color.White)
        }
    }
}

/** Icons that are on or off independently: icon, name, state. */
@Composable
fun Marks(items: List<Triple<ImageVector, String, Boolean>>, flip: (Int) -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
    items.forEachIndexed { i, (icon, name, on) ->
        Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Color.White else Tone.Raised).toggleable(on, role = Role.Checkbox) { flip(i) }, Alignment.Center) {
            Icon(icon, name, Modifier.size(22.dp), tint = if (on) Color.Black else Color.White)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Bar(label: String, value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier, knob: Dp, done: () -> Unit, change: (Float) -> Unit) = Slider(
    value.coerceIn(range), change, modifier.semantics { contentDescription = label }, valueRange = range, onValueChangeFinished = done,
    thumb = { Box(Modifier.size(knob).background(Color.White, CircleShape)) },
    track = { SliderDefaults.Track(it, Modifier.height(3.dp), thumbTrackGapSize = 0.dp, drawStopIndicator = null, colors = SliderDefaults.colors(activeTrackColor = Color.White, inactiveTrackColor = Tone.Line)) },
)

@Composable
fun SlideRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, modifier: Modifier = Modifier,
    done: () -> Unit = {}, change: (Float) -> Unit,
) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp).height(42.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(92.dp), style = MaterialTheme.typography.labelMedium, color = Tone.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Bar(label, value, range, Modifier.weight(1f), 18.dp, done, change)
        Text(shown, Modifier.width(62.dp).padding(start = 10.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
fun SwitchRow(label: String, on: Boolean, modifier: Modifier = Modifier, mark: String? = null, enabled: Boolean = true, change: (Boolean) -> Unit) = Row(
    modifier.fillMaxWidth().alpha(if (enabled) 1f else .3f).clickable(enabled, role = Role.Switch) { change(!on) }.padding(horizontal = 16.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically,
) {
    if (mark != null) Text(mark, Modifier.width(36.dp), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    Toggle(on, enabled, change)
}

@Composable
fun Toggle(on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) = Switch(
    on, change, enabled = enabled,
    colors = SwitchDefaults.colors(checkedTrackColor = Color.White, checkedThumbColor = Color.Black, uncheckedTrackColor = Tone.Raised, uncheckedThumbColor = Tone.Dim, uncheckedBorderColor = Tone.Line),
)

val Swatches = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFFFFE14A, 0xFFFFA21F, 0xFFFF4646, 0xFFFF3D9A, 0xFFB45CFF, 0xFF5A6BFF, 0xFF27B4FF, 0xFF23E0C2, 0xFF3BE05A, 0xFFB9F73E, 0xFF9A9A9A, 0xFF5B3A29,
).map { it.toInt() }

@Composable
fun ColorRow(color: Int, done: () -> Unit, change: (Int) -> Unit) {
    var custom by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Scroller(gap = 10.dp) {
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Brush.sweepGradient(Rainbow)).clickable { custom = !custom }.semantics { contentDescription = "Custom color" },
                Alignment.Center,
            ) { Box(Modifier.size(20.dp).background(Color(color), CircleShape).border(1.5.dp, Color.Black, CircleShape)) }
            Swatches.forEach { c ->
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(Color(c)).border(if (c == color) 3.dp else 1.dp, if (c == color) Color.White else Tone.Line, CircleShape)
                        .clickable { change(c); done() }.semantics { contentDescription = "Color %06X".format(c and 0xFFFFFF) },
                )
            }
        }
        if (custom) HsvPicker(color, done, change)
    }
}

val Rainbow = listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)

@Composable
private fun HsvPicker(color: Int, done: () -> Unit, change: (Int) -> Unit) {
    val start = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) } }
    var h by remember { mutableFloatStateOf(start[0]) }
    var s by remember { mutableFloatStateOf(start[1]) }
    var v by remember { mutableFloatStateOf(start[2]) }
    fun send() = change(Color.hsv(h.coerceIn(0f, 360f), s, v).toArgb())
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Area(Modifier.fillMaxWidth().height(110.dp), Offset(s, 1 - v), done, listOf(Brush.horizontalGradient(listOf(Color.White, Color.hsv(h.coerceIn(0f, 360f), 1f, 1f))), Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))) { s = it.x; v = 1 - it.y; send() }
        Area(Modifier.fillMaxWidth().height(24.dp), Offset(h / 360f, .5f), done, listOf(Brush.horizontalGradient(Rainbow))) { h = it.x * 360f; send() }
    }
}

@Composable
private fun Area(modifier: Modifier, at: Offset, done: () -> Unit, paint: List<Brush>, pick: (Offset) -> Unit) {
    val go by androidx.compose.runtime.rememberUpdatedState(pick)
    val end by androidx.compose.runtime.rememberUpdatedState(done)
    Box(
        modifier.clip(RoundedCornerShape(10.dp)).drawBehind {
            paint.forEach { drawRect(it) }
            drawCircle(Color.White, 9.dp.toPx(), Offset(at.x * size.width, at.y * size.height), style = Stroke(3.dp.toPx()))
        }.pointerInput(Unit) {
            detectTapGestures { go(Offset((it.x / size.width).coerceIn(0f, 1f), (it.y / size.height).coerceIn(0f, 1f))); end() }
        }.pointerInput(Unit) {
            detectDragGestures(onDragEnd = { end() }) { c, _ -> c.consume(); go(Offset((c.position.x / size.width).coerceIn(0f, 1f), (c.position.y / size.height).coerceIn(0f, 1f))) }
        },
    )
}

@Composable
fun Confirm(title: String, action: String, close: () -> Unit, text: String? = null, tint: Color = Tone.Cut, cancel: String = "Cancel", run: () -> Unit) = AlertDialog(
    onDismissRequest = close, containerColor = Tone.Panel,
    title = { Text(title, style = MaterialTheme.typography.titleMedium) },
    confirmButton = { TextButton({ close(); run() }) { Text(action, color = tint) } },
    dismissButton = { TextButton(close) { Text(cancel) } },
    text = text?.let { { Text(it, style = MaterialTheme.typography.bodyMedium) } },
)

/** Download, progress, or done state of a file the app can fetch. */
@Composable
fun FetchButton(job: JobState?, ready: Boolean, download: ImageVector, delete: ImageVector, get: () -> Unit, remove: () -> Unit) = when {
    job != null -> Box(Modifier.size(44.dp).clip(CircleShape).clickable { Jobs.cancel(job.key) }, Alignment.Center) {
        Progress(job.progress, 30.dp)
        Icon(Icons.Rounded.Close, "Cancel", Modifier.size(16.dp))
    }
    ready -> IconBtn(delete, "Delete", tint = Tone.Dim, click = remove)
    else -> IconBtn(download, "Download", click = get)
}

/** One line of a [PopupMenu]. */
class MenuItem(val label: String, val icon: ImageVector? = null, val danger: Boolean = false, val on: Boolean = false, val click: () -> Unit)

/** The one popup menu of the app, next to whatever it is placed in. */
@Composable
fun PopupMenu(open: Boolean, close: () -> Unit, items: List<MenuItem>) = DropdownMenu(open, close, shape = RoundedCornerShape(16.dp), containerColor = Tone.Raised, border = BorderStroke(1.dp, Tone.Line)) {
    items.forEach { m ->
        val tint = if (m.danger) Tone.Cut else Color.White
        DropdownMenuItem(
            { Text(m.label, color = tint, style = MaterialTheme.typography.labelLarge) }, { close(); m.click() }, Modifier.height(44.dp),
            leadingIcon = m.icon?.let { { Icon(it, null, Modifier.size(20.dp), tint) } }, trailingIcon = if (m.on) ({ Icon(Icons.Rounded.Check, "On", Modifier.size(20.dp), tint) }) else null, contentPadding = PaddingValues(horizontal = 16.dp),
        )
    }
}

/** The line on top of whatever can be pulled larger. */
@Composable
fun Grip(label: String, color: Color, modifier: Modifier = Modifier) = Box(modifier.size(36.dp, 4.dp).background(color, CircleShape).semantics { contentDescription = label })

/** Short message floating over other things. */
@Composable
fun Bubble(text: String, modifier: Modifier = Modifier, busy: Boolean = false) = Row(
    modifier.background(Color.White, CircleShape).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = Color.Black, strokeWidth = 2.dp)
    Text(text, color = Color.Black, style = MaterialTheme.typography.labelLarge)
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = 16.dp, end = 16.dp, top = 26.dp, bottom = 6.dp), color = Tone.Dim, style = MaterialTheme.typography.labelLarge)

val Magnet: ImageVector by lazy {
    ImageVector.Builder("Magnet", 24.dp, 24.dp, 24f, 24f).addPath(
        PathParser().parsePathString("M4,3h5v9a3,3 0 0 0 6,0V3h5v9a8,8 0 0 1 -16,0z M4,8.2h5v1.6H4z M15,8.2h5v1.6h-5z").toNodes(),
        fill = SolidColor(Color.White), pathFillType = PathFillType.EvenOdd,
    ).build()
}

/** Adds a marker: one as it looks in the timeline, with a small plus. */
val AddMark: ImageVector by lazy {
    fun path(d: String) = PathParser().parsePathString(d).toNodes()
    ImageVector.Builder("AddMark", 24.dp, 24.dp, 24f, 24f)
        .addPath(path("M5 4h9v9l-4.5 5l-4.5 -5z"), fill = SolidColor(Color.White), stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineJoin = StrokeJoin.Round)
        .addPath(path("M18.5 15v6 M15.5 18h6"), stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round).build()
}

/** A keyframe. */
val Rhombus: ImageVector by lines("Rhombus", "M12 4 L20 12 L12 20 L4 12 Z")

private fun lines(name: String, path: String) = lazy {
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
}

/** An arrow leaving the open side of a line of text, towards the one it is joined with. */
val MergeUp by lines("MergeUp", "M12,15V4 M8,8l4,-4l4,4 M4,13v5a2,2 0 0 0 2,2h12a2,2 0 0 0 2,-2v-5")
val MergeDown by lines("MergeDown", "M12,9v11 M8,16l4,4l4,-4 M4,11V6a2,2 0 0 1 2,-2h12a2,2 0 0 1 2,2v5")
val SplitText by lines("SplitText", "M8,4H6a2,2 0 0 0 -2,2v12a2,2 0 0 0 2,2h2 M16,4h2a2,2 0 0 1 2,2v12a2,2 0 0 1 -2,2h-2 M12,3v3 M12,10.5v3 M12,18v3")

fun clock(us: Long): String { val s = us / 1_000_000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

fun megabytes(b: Long): String = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "${(b + 500_000) / 1_000_000} MB"

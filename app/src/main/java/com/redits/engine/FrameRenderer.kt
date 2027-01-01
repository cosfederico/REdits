package com.redits.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.util.Log
import com.redits.caption.CaptionPainter
import com.redits.model.Blend
import com.redits.model.CaptionTrack
import com.redits.model.Adjust
import com.redits.model.Clip
import com.redits.model.Mask
import com.redits.model.MaskKind
import com.redits.model.MaskMode
import com.redits.model.MatteFrom
import com.redits.model.loop
import com.redits.model.MASK_POINTS
import com.redits.model.Crop
import com.redits.model.Media
import com.redits.model.MAIN
import com.redits.model.Placed
import com.redits.model.Project
import com.redits.model.Veil
import com.redits.model.VideoFrame
import com.redits.model.FrameKind
import com.redits.model.at
import com.redits.model.outline
import com.redits.model.placed
import com.redits.model.pose
import com.redits.model.shownAt
import com.redits.model.tracks
import com.redits.model.veil
import com.redits.model.weight
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Width and height of the clip on a canvas of [w] × [h], before its rotation. */
fun Clip.sizeOn(m: Media, w: Float, h: Float): Pair<Float, Float> {
    val cw = crop.width * m.displayWidth
    val ch = crop.height * m.displayHeight
    val fit = (if (fill) max(w / cw, h / ch) else min(w / cw, h / ch)) * scale
    return cw * fit to ch * fit
}

/** Where the masks of a clip lie on a canvas of [w] × [h]. They hold on to the footage, so a crop does not move them. */
class MaskSpace(private val c: Clip, m: Media, private val w: Float, private val h: Float) {
    private val scale = c.sizeOn(m, w, h).first / (c.crop.width * m.displayWidth)
    /** Size of the whole uncropped picture. */
    val fullW = m.displayWidth * scale
    val fullH = m.displayHeight * scale
    /** Pixels of the length 1. */
    val unit = min(fullW, fullH)

    private fun turned(x: Float, y: Float, degrees: Float): Pair<Float, Float> {
        val r = Math.toRadians(degrees.toDouble()); val cos = cos(r).toFloat(); val sin = sin(r).toFloat()
        return x * cos - y * sin to x * sin + y * cos
    }

    fun turn(a: Mask) = c.rotation + a.rotation

    /** Place on the canvas of a point given from the centre of the mask, before that is turned. */
    fun at(a: Mask, x: Float = 0f, y: Float = 0f): Pair<Float, Float> {
        val (cx, cy) = turned((a.x - (c.crop.left + c.crop.right) / 2) * fullW, (a.y - (c.crop.top + c.crop.bottom) / 2) * fullH, c.rotation)
        val (dx, dy) = turned(x * unit, y * unit, turn(a))
        return (.5f + c.x) * w + cx + dx to (.5f + c.y) * h + cy + dy
    }

    /** The outline on the canvas as x, y, x, y... */
    fun points(a: Mask): FloatArray = a.outline().also { o -> for (i in o.indices step 2) at(a, o[i], o[i + 1]).let { (x, y) -> o[i] = x; o[i + 1] = y } }

    /** The mask moved by pixels of the canvas. Its centre stays on what shows of the clip, or it could get lost. */
    fun moved(a: Mask, dx: Float, dy: Float): Mask {
        val (x, y) = turned(dx, dy, -c.rotation)
        return a.copy(x = (a.x + x / fullW).coerceIn(c.crop.left, c.crop.right), y = (a.y + y / fullH).coerceIn(c.crop.top, c.crop.bottom))
    }
}

/** Draws the finished picture of a project at any time. GL thread only. */
class FrameRenderer(private val context: Context) {
    private class Slot(val mediaId: String, val uri: String, val source: Future<Source?>)

    private val slots = LinkedHashMap<String, Slot>()
    private val opener = Executors.newSingleThreadExecutor()
    private val picture = Program(PICTURE)
    private val still = Program(STILL)
    private val shape = Program(SHAPE)
    private val pattern = Program(PATTERN)
    private val key = Program(KEY)
    private val blur = Program(BLUR)
    private val sharpen = Program(SHARPEN)
    private val copy = Program(COPY)
    private val base = Target()
    private val sharp = Target()
    private val t1 = Target(); private val t2 = Target()
    private val t3 = Target(); private val t4 = Target()
    private val quad = floats(16)
    private val full = floats(16).apply { put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)) }
    /** The same for a bitmap, whose first row is the top one. */
    private val turned = floats(16).apply { put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)) }

    /** A painted text stays on the GPU while it is on screen, so moving or fading it costs nothing. */
    private class Painting { val texture = newTexture(); var key: Any? = null; var area: CaptionPainter.Painted? = null }

    private val mixer = Program(MIX)
    private val behind = Target()
    /** Two clips on their way from one to the other. */
    private val pair = Target()
    /** The picture a clip is masked with. */
    private val matte = Target()
    /** The track a clip is masked with. Its own clips can need [matte] meanwhile. */
    private val layer = Target()
    /** What the current frame has for masks: clips of the tracks they use, and files by [slot]. */
    private var layers = emptyMap<String, List<Part>>()
    private var mattes = emptyMap<String, Source?>()
    private var media = emptyMap<String, Media>()
    private val around = Painting()
    private val paintings = HashMap<String, Painting>()
    private var pixels: Bitmap? = null
    /** What shows in the place of missing files, by clip. */
    private val banners = HashMap<String, Painting>()

    /** The masks of a clip put together, drawn again only when the clip changes. */
    private class Stencil { val target = Target(); var key: Any? = null }
    private val stencils = HashMap<String, Stencil>()

    /** [uncropped] names a clip to show whole and without the other videos, for the crop tool. */
    fun draw(p: Project, media: Map<String, Media>, us: Long, w: Int, h: Int, output: Int = 0, uncropped: String? = null) {
        this.media = media
        val all = p.placed()
        val hidden = p.tracks.filter { it.hidden }.map { it.id }
        val shown = all.filter { it.shows(us) && if (uncropped != null) it.clip.id == uncropped else it.track !in hidden }
        // Tracks that others are masked with are needed even when they are hidden
        val masking = if (uncropped != null) emptySet() else all.filter { it.track !in hidden }.flatMap { q -> q.clip.masks.mapNotNull { m -> m.matte?.takeIf { it.from == MatteFrom.TRACK }?.track } }.toSet()
        val under = all.filter { it.track in masking && it.shows(us) && it !in shown }
        // The next one of every track gets its decoder a second early
        val soon = all.filter { (it.track !in hidden || it.track in masking) && it.startUs - it.leadUs > us && it.startUs - it.leadUs - us < 1_000_000 }.groupBy { it.track }.map { (_, l) -> l.minBy { it.startUs } }
        /** Files the masks of a clip use, by their slots, with the time each of them is at. */
        fun files(q: Placed, us: Long) = if (uncropped != null) emptyList() else q.clip.masks.mapNotNull { a -> a.matte?.takeIf { it.from == MatteFrom.MEDIA }?.let { media[it.mediaId] }?.takeIf { !it.lost }?.let { m -> Triple(slot(q.clip, a), m, if (m.isImage) 0 else a.loop(us - q.zeroUs + p.frameUs / 2, m.durationUs)) } }
        val drawn = shown + under
        val loaded = drawn.flatMap { files(it, us) }
        val later = soon.flatMap { files(it, it.startUs - it.leadUs) }
        val keep = ((drawn + soon).map { it.clip.id } + (loaded + later).map { it.first }).toSet()
        // What went missing, came back or was replaced needs another source
        fun check(key: String, mediaId: String?) { slots[key]?.let { s -> if (media[mediaId].let { it == null || it.lost || it.id != s.mediaId || it.uri != s.uri }) slots.remove(key)?.source?.get()?.release() } }
        if (slots.isNotEmpty()) all.forEach { q -> check(q.clip.id, q.clip.mediaId); q.clip.masks.forEach { a -> a.matte?.let { check(slot(q.clip, a), it.mediaId) } } }
        // Sampling mid-frame picks the nearest source frame, so equal rates never stutter
        val sources = drawn.associate { q -> q.clip.id to media[q.clip.mediaId]?.takeIf { !it.lost }?.let { m -> (us - q.zeroUs + p.frameUs / 2).coerceIn(0, max(q.clip.outUs, min(q.clip.outUs + q.trailUs, m.durationUs)) - 1).let { at -> open(q.clip.id, m, at, keep)?.also { it.show(at) } } } }
        soon.forEach { n -> if (n.leadUs > 0 || shown.none { it.track == n.track && continues(it, n) }) media[n.clip.mediaId]?.takeIf { !it.lost }?.let { preload(n.clip.id, it, max(0, n.clip.inUs - n.leadUs) + p.frameUs / 2) } }
        mattes = loaded.associate { (id, m, at) -> id to open(id, m, at, keep)?.also { it.show(at) } }
        later.forEach { (id, m, at) -> preload(id, m, at) }
        if (drawn.isNotEmpty() || soon.isNotEmpty()) trim(keep)

        /** The clips of a track as they are now, two of them in a crossfade. */
        fun parts(l: List<Placed>) = l.mapNotNull { q ->
            val source = sources[q.clip.id]; val track = q.track
            val clip = q.clip.shownAt(us).let { if (track == MAIN) it.copy(blend = Blend.NORMAL) else it }
            if (source == null && media[clip.mediaId]?.lost != true) null
            else if (uncropped != null) Part(clip.copy(crop = Crop(), scale = 1f, x = 0f, y = 0f, rotation = 0f, fill = false, opacity = 1f, blend = Blend.NORMAL, masks = emptyList()), media.getValue(clip.mediaId), source, Veil(), track)
            else Part(clip, media.getValue(clip.mediaId), source, q.veil(us), track, if (l.size < 2) null else l[1].weight(us).let { if (q === l[1]) it else 1 - it })
        }
        // A track without a clip at this time hides everything, one that was deleted does nothing
        layers = masking.filter { t -> p.tracks.any { it.id == t } }.associateWith { t -> parts(drawn.filter { it.track == t }) }

        glDisable(GL_BLEND)
        bindOutput(output, w, h)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        shown.groupBy { it.track }.values.forEach { l -> parts(l).let { if (l.size == 2 && uncropped == null) cross(it, w, h, output) else it.forEach { q -> video(q, w, h, output) } } }
        (stencils.keys - drawn.map { it.clip.id }.toSet()).forEach { stencils.remove(it)!!.target.delete() }
        (banners.keys - drawn.map { it.clip.id }.toSet()).forEach { glDeleteTextures(1, intArrayOf(banners.remove(it)!!.texture), 0) }
        val framed = uncropped == null && p.frame.kind != FrameKind.NONE && p.frame.opacity > 0f
        if (framed && !p.frame.above) frame(p.frame, w, h, output)
        texts(p, us, w, h, output)
        if (framed && p.frame.above) frame(p.frame, w, h, output)
    }

    private fun frame(f: VideoFrame, w: Int, h: Int, output: Int) {
        val key = listOf(f.copy(opacity = 1f, above = false), w, h)
        if (key != around.key) {
            around.key = key
            val b = FramePainter.paint(f, w, h)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, around.texture)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0)
            b.recycle()
        }
        compose(around.texture, turned, f.opacity, Blend.NORMAL, w, h, output)
    }

    /** A clip as it is at one moment. Without a [source] its file is missing. [share] is how much of it there is in a crossfade. */
    private class Part(val clip: Clip, val media: Media, val source: Source?, val veil: Veil, val track: String = "", val share: Float? = null)
    private fun slot(c: Clip, a: Mask) = "${c.id}:${a.id}"

    /** Adds up both clips of a crossfade before they go over the picture, or it would show through halfway. */
    private fun cross(parts: List<Part>, w: Int, h: Int, output: Int) {
        sum(parts, pair, w, h)
        compose(pair.texture, full, 1f, parts.lastOrNull()?.clip?.blend ?: return, w, h, output)
    }

    /** Draws the clips of one track into [into]. */
    private fun sum(parts: List<Part>, into: Target, w: Int, h: Int) {
        into.bind(w, h); glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
        parts.forEach { q ->
            val own = apart(q, w, h)
            into.bind(w, h)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, if (q.share != null) GL_ONE else GL_ONE_MINUS_SRC_ALPHA)
            copy.use()
            copy.texture("tex", 0, own)
            copy.set("alpha", q.clip.opacity * q.veil.alpha * (q.share ?: 1f))
            copy.quad(full)
            glDisable(GL_BLEND)
        }
    }

    private fun video(q: Part, w: Int, h: Int, output: Int) {
        val alpha = q.clip.opacity * q.veil.alpha
        // Filters, masks and blend modes need the clip as a picture of its own
        if (q.clip.adjust.let { it.sharpness > 0f || it.detail > 0f } || q.clip.blend != Blend.NORMAL || q.clip.masks.isNotEmpty()) return compose(apart(q, w, h), full, alpha, q.clip.blend, w, h, output)
        bindOutput(output, w, h)
        glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        fill(q, alpha, w, h)
        glDisable(GL_BLEND)
    }

    /** Draws the clip into whatever is bound. */
    private fun fill(q: Part, alpha: Float, w: Int, h: Int) {
        val source = q.source
        val a = q.clip.adjust
        val flat = source == null || q.media.isImage
        val texture = source?.textureId ?: banner(q.clip, q.media, w, h)
        // The banner fills just what shows of the clip, so no crop cuts into it
        if (source == null) place(q.clip.copy(crop = Crop()), shownOf(q.clip, q.media), w, h) else place(q.clip, q.media, w, h)
        val program = if (flat) still else picture
        program.use()
        program.texture("tex", 0, texture, if (flat) GL_TEXTURE_2D else OES)
        glUniformMatrix4fv(program.at("m"), 1, false, source?.matrix ?: TOP_FIRST, 0)
        program.set("adjust", a.brightness, a.contrast, a.saturation, 1 - alpha)
        program.set("veil", 1 - q.veil.keep, q.veil.add)
        program.quad(quad)
    }

    /** A file as large as the part of [m] that is left by the crop of [c]. */
    private fun shownOf(c: Clip, m: Media) = m.copy(width = max(1, (c.crop.width * m.displayWidth).toInt()), height = max(1, (c.crop.height * m.displayHeight).toInt()), rotation = 0)

    private fun banner(c: Clip, m: Media, w: Int, h: Int): Int {
        val on = banners.getOrPut(c.id) { Painting() }
        val s = shownOf(c, m)
        val k = 1080f / max(s.width, s.height)
        // A clip larger than the canvas has its text where it can be seen. In steps, so a slow zoom does not paint it for every frame
        val (fullW, fullH) = c.sizeOn(m, w.toFloat(), h.toFloat())
        fun part(of: Float, all: Float) = (floor(min(1f, of / max(1f, all)) * 100) / 100).coerceAtLeast(.01f)
        val part = part(w.toFloat(), fullW) to part(h.toFloat(), fullH)
        val bw = max(1, (s.width * k).toInt()); val bh = max(1, (s.height * k).toInt())
        val key = listOf(m.name, bw, bh, part)
        if (key != on.key) {
            on.key = key
            val b = FramePainter.missing(m.name, bw, bh, part)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, on.texture)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0)
            b.recycle()
        }
        return on.texture
    }

    /** Draws the clip with its filters and masks into a texture, which stays until the next one. */
    private fun apart(q: Part, w: Int, h: Int): Int {
        val a = q.clip.adjust
        val stencil = stencil(q, w, h)
        base.bind(w, h); glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
        fill(q, 1f, w, h)
        val filtered = a.sharpness > 0f || a.detail > 0f
        if (filtered) sharpen(a, w, h)
        val own = if (filtered) sharp else base
        if (stencil != null) {
            own.bind(w, h)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ZERO, GL_SRC_ALPHA)
            copy.use()
            copy.texture("tex", 0, stencil)
            copy.set("alpha", 1f)
            copy.quad(full)
            glDisable(GL_BLEND)
        }
        return own.texture
    }

    /** Whether [a] has a picture to work with. Masks without one do nothing. */
    private fun works(q: Part, a: Mask) = when (a.matte?.from) {
        null -> true
        MatteFrom.SELF -> q.source != null
        MatteFrom.MEDIA -> mattes[slot(q.clip, a)] != null
        MatteFrom.TRACK -> a.matte.track != q.track && a.matte.track in layers
    }

    /** Draws the picture that [a] takes its channel from, and returns its texture. */
    private fun matte(q: Part, a: Mask, space: MaskSpace, w: Int, h: Int): Int {
        val t = a.matte!!
        // Masked tracks can use each other, but not in turns without an end
        if (t.from == MatteFrom.TRACK) { sum(layers.getValue(t.track!!).map { o -> Part(o.clip.copy(masks = o.clip.masks.filter { it.matte?.from != MatteFrom.TRACK }), o.media, o.source, o.veil, o.track, o.share) }, layer, w, h); return layer.texture }
        matte.bind(w, h); glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
        // As it was recorded, so adjusting the clip does not change what is found
        if (t.from == MatteFrom.SELF) { fill(Part(q.clip.copy(adjust = Adjust()), q.media, q.source, Veil()), 1f, w, h); return matte.texture }
        val m = media.getValue(t.mediaId!!)
        val (x, y) = space.at(a)
        // Covers the whole picture at 100 %
        val c = Clip(mediaId = m.id, inUs = 0, outUs = 1, x = x / w - .5f, y = y / h - .5f, rotation = space.turn(a))
        fill(Part(c.copy(scale = a.size * max(space.fullW / m.displayWidth, space.fullH / m.displayHeight) * m.displayWidth / c.sizeOn(m, w.toFloat(), h.toFloat()).first), m, mattes[slot(q.clip, a)], Veil()), 1f, w, h)
        return matte.texture
    }

    /** Texture that tells how much of the clip shows at every place of the canvas, null when it is all of it. */
    private fun stencil(q: Part, w: Int, h: Int): Int? {
        val clip = q.clip
        val masks = clip.masks.filter { works(q, it) }
        if (masks.isEmpty()) return null
        val s = stencils.getOrPut(clip.id) { Stencil() }
        // Other pictures change with every frame
        val now = if (masks.any { it.kind == MaskKind.MEDIA }) null else listOf(w, h, clip)
        if (now != null && now == s.key) return s.target.texture
        s.key = now
        val space = MaskSpace(clip, q.media, w.toFloat(), h.toFloat())
        s.target.bind(w, h)
        // The first one is added to nothing, or takes away from the whole picture
        val start = if (masks[0].mode == MaskMode.ADD) 0f else 1f
        glClearColor(start, start, start, start)
        glClear(GL_COLOR_BUFFER_BIT)
        masks.forEach { a ->
            val from = if (a.matte != null) matte(q, a, space, w, h).also { s.target.bind(w, h) } else 0
            glEnable(GL_BLEND)
            when (a.mode) {
                MaskMode.ADD -> glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
                MaskMode.SUBTRACT -> glBlendFunc(GL_ZERO, GL_ONE_MINUS_SRC_ALPHA)
                MaskMode.INTERSECT -> glBlendFunc(GL_ZERO, GL_SRC_ALPHA)
            }
            if (a.kind == MaskKind.PATTERN) return@forEach pattern.pattern(a, space.at(a), space.turn(a), space.unit, space.fullH, w, h, full)
            a.matte?.let { t ->
                key.use()
                key.texture("tex", 0, from)
                glUniform1i(key.at("channel"), t.channel.ordinal)
                key.set("pick", (t.color shr 16 and 255) / 255f, (t.color shr 8 and 255) / 255f, (t.color and 255) / 255f, 1f)
                key.set("k", t.level, a.feather, if (a.invert) 1f else 0f, 0f)
                return@forEach key.quad(full)
            }
            shape.use()
            shape.set("size", w.toFloat(), h.toFloat())
            val points = space.points(a)
            glUniform2fv(shape.at("points"), points.size / 2, points, 0)
            glUniform1i(shape.at("count"), points.size / 2)
            // Half a pixel to each side even without a feather, or the edge would be jagged
            shape.set("soft", max(.5f, a.feather * space.unit / 2))
            shape.set("invert", if (a.invert) 1f else 0f)
            shape.quad(full)
        }
        glDisable(GL_BLEND)
        return s.target.texture
    }

    private fun bindOutput(fbo: Int, w: Int, h: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glViewport(0, 0, w, h)
    }

    // ---- Sources

    private fun continues(a: Placed, b: Placed) = b.startUs - a.endUs < 1000 && a.clip.mediaId == b.clip.mediaId && b.clip.inUs >= a.clip.outUs && b.clip.inUs - a.clip.outUs < 1_000_000

    private fun open(id: String, m: Media, at: Long, keep: Set<String>): Source? {
        if (id !in slots) {
            // A clip that carries on in the same file takes over the running decoder, unless another track still needs that
            slots.entries.lastOrNull { it.key !in keep && it.value.mediaId == m.id && it.value.uri == m.uri && it.value.source.isDone && it.value.source.get()?.covers(at) == true }
                ?.let { slots.remove(it.key); slots[id] = it.value }
                ?: preload(id, m, at)
        }
        return slots.getValue(id).source.get()
    }

    private fun preload(id: String, m: Media, at: Long) {
        if (id in slots) return
        slots[id] = Slot(m.id, m.uri, opener.submit<Source?> {
            // A file that was moved or revoked renders as black instead of taking the editor down
            runCatching { (if (m.isImage) ImageSource(context, Uri.parse(m.uri)) else VideoSource(context, Uri.parse(m.uri))).also { it.prepare(at) } }
                .onFailure { Log.e("FrameRenderer", "Cannot open ${m.name}", it) }.getOrNull()
        })
    }

    private fun trim(keep: Set<String>) {
        val drop = slots.keys.filter { it !in keep }
        drop.dropLast(max(0, 2 - slots.keys.count { it in keep })).forEach { slots.remove(it)?.source?.get()?.release() }
    }

    fun closeSources() {
        slots.values.forEach { it.source.get()?.release() }
        slots.clear()
    }

    // ---- Geometry

    private fun place(c: Clip, m: Media, w: Int, h: Int) {
        val (fullW, fullH) = c.sizeOn(m, w.toFloat(), h.toFloat())
        val hw = fullW / 2; val hh = fullH / 2
        val rad = Math.toRadians(c.rotation.toDouble())
        val cos = cos(rad).toFloat(); val sin = sin(rad).toFloat()
        quad.position(0)
        for (k in 0..3) {
            val sx = if (k % 2 == 0) -1f else 1f
            val sy = if (k < 2) 1f else -1f // y grows downwards here
            val x = sx * hw * cos - sy * hh * sin + (0.5f + c.x) * w
            val y = sx * hw * sin + sy * hh * cos + (0.5f + c.y) * h
            val u = if (sx < 0) c.crop.left else c.crop.right
            val v = if (sy < 0) c.crop.top else c.crop.bottom
            val (tu, tv) = when (Math.floorMod(m.rotation, 360)) {
                90 -> v to 1 - u
                180 -> 1 - u to 1 - v
                270 -> 1 - v to u
                else -> u to v
            }
            quad.put(x / w * 2 - 1).put(1 - y / h * 2).put(tu).put(1 - tv)
        }
    }

    // ---- Filters

    private fun blurInto(src: Int, a: Target, b: Target, w: Int, h: Int, sigma: Float): Int {
        blur.use()
        blur.set("sigma", sigma)
        a.bind(w, h); blur.texture("tex", 0, src); blur.set("dir", 1f / w, 0f); blur.quad(full)
        b.bind(w, h); blur.texture("tex", 0, a.texture); blur.set("dir", 0f, 1f / h); blur.quad(full)
        return b.texture
    }

    /** From [base] into [sharp]. */
    private fun sharpen(a: Adjust, w: Int, h: Int) {
        val unit = CaptionPainter.unit(w, h)
        val fine = if (a.sharpness > 0) blurInto(base.texture, t1, t2, w, h, max(0.3f, a.radius * unit)) else base.texture
        val wide = if (a.detail > 0) blurInto(base.texture, t3, t4, max(1, w / 4), max(1, h / 4), max(0.5f, 6f * unit)) else base.texture
        sharp.bind(w, h)
        sharpen.use()
        sharpen.texture("tex", 0, base.texture)
        sharpen.texture("fine", 1, fine)
        sharpen.texture("wide", 2, wide)
        sharpen.set("k", a.sharpness, a.threshold / 255f, a.detail, 0f)
        sharpen.quad(full)
    }

    // ---- Texts

    private fun texts(p: Project, us: Long, w: Int, h: Int, output: Int) {
        val t = p.sample(us)
        val (over, under) = p.texts.filter { !it.hidden && t >= it.startUs && t < it.endUs }.map { it.at(us) }.partition { it.above }
        val shown = under.map { it.id to it.track } + listOf(CAPTIONS to p.captions).filter { !p.captions.hidden } + over.map { it.id to it.track }
        shown.forEach { (id, track) -> text(id, track, t, w, h, output) }
        (paintings.keys - shown.map { it.first }.toSet()).forEach { glDeleteTextures(1, intArrayOf(paintings.remove(it)!!.texture), 0) }
    }

    private fun text(id: String, track: CaptionTrack, us: Long, w: Int, h: Int, output: Int) {
        val f = CaptionPainter.at(track, us) ?: return
        val on = paintings.getOrPut(id) { Painting() }
        val key = f.key + listOf(w, h)
        if (key != on.key) {
            on.key = key
            on.area = CaptionPainter.paint(track, f, w, h, pixels)?.also {
                pixels = it.bitmap
                glActiveTexture(GL_TEXTURE0)
                glBindTexture(GL_TEXTURE_2D, on.texture)
                GLUtils.texImage2D(GL_TEXTURE_2D, 0, it.bitmap, 0)
            }
        }
        val t = on.area ?: return
        val pose = f.style.pose(us - f.caption.startUs, f.caption.endUs - f.caption.startUs)
        val alpha = f.style.opacity * pose.alpha
        if (alpha <= 0f) return
        val unit = CaptionPainter.unit(w, h)
        val cx = f.style.x * w; val cy = f.style.y * h
        val rad = Math.toRadians(pose.turn.toDouble())
        val cos = cos(rad).toFloat() * pose.scale; val sin = sin(rad).toFloat() * pose.scale
        quad.position(0)
        for (k in 0..3) {
            val u = (k % 2).toFloat(); val v = if (k < 2) 1f else 0f
            val x = t.left + u * t.width - cx; val y = t.top + v * t.height - cy
            quad.put((x * cos - y * sin + cx + pose.dx * unit) / w * 2 - 1).put(1 - (x * sin + y * cos + cy + pose.dy * unit) / h * 2).put(u).put(v)
        }
        compose(on.texture, quad, alpha, f.style.blend, w, h, output)
    }

    /** Puts a texture with premultiplied alpha over the picture so far. */
    private fun compose(texture: Int, quad: FloatBuffer, alpha: Float, blend: Blend, w: Int, h: Int, output: Int) {
        if (blend == Blend.NORMAL) {
            bindOutput(output, w, h)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            copy.use()
            copy.texture("tex", 0, texture)
            copy.set("alpha", alpha)
            copy.quad(quad)
            glDisable(GL_BLEND)
            return
        }
        behind.bind(w, h)
        bindOutput(output, w, h)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, behind.texture)
        glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h)
        mixer.use()
        mixer.texture("tex", 0, texture)
        mixer.texture("behind", 1, behind.texture)
        mixer.set("size", w.toFloat(), h.toFloat())
        mixer.set("alpha", alpha)
        mixer.set("mode", blend.ordinal.toFloat())
        mixer.quad(quad)
    }

    fun release() {
        closeSources()
        opener.shutdown()
        listOf(picture, still, shape, pattern, key, blur, sharpen, copy, mixer).forEach { it.delete() }
        listOf(base, sharp, t1, t2, t3, t4, behind, pair, matte, layer).forEach { it.delete() }
        stencils.values.forEach { it.target.delete() }
        (paintings.values + banners.values + around).forEach { glDeleteTextures(1, intArrayOf(it.texture), 0) }
    }

    companion object {
        private const val CAPTIONS = "captions"
        private const val ADJUST = """uniform mat4 m; uniform vec4 adjust; uniform vec2 veil;
in vec2 uv; out vec4 color;
void main() {
  vec4 t = read((m * vec4(uv, 0.0, 1.0)).xy);
  vec3 c = t.a > 0.0 ? t.rgb / t.a : vec3(0.0);
  c += adjust.x * 0.5;
  c = (c - 0.5) * (adjust.y > 0.0 ? 1.0 + adjust.y * 1.5 : 1.0 + adjust.y * 0.8) + 0.5;
  c = mix(vec3(dot(c, vec3(0.2126, 0.7152, 0.0722))), c, 1.0 + adjust.z);
  color = vec4(clamp(clamp(c, 0.0, 1.0) * (1.0 - veil.x) + veil.y, 0.0, 1.0), 1.0) * t.a * (1.0 - adjust.w);
}"""
        const val PICTURE = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES tex;
vec4 read(vec2 at) { return vec4(texture(tex, at).rgb, 1.0); }
$ADJUST"""
        /** The same for an image, which can be transparent. */
        const val STILL = """#version 300 es
precision highp float;
uniform sampler2D tex;
vec4 read(vec2 at) { return texture(tex, at); }
$ADJUST"""
        /** How much a mask covers, from the distance to its outline. */
        const val SHAPE = """#version 300 es
precision highp float;
uniform vec2 points[$MASK_POINTS]; uniform int count; uniform vec2 size; uniform float soft; uniform float invert;
in vec2 uv; out vec4 color;
void main() {
  vec2 p = vec2(uv.x, 1.0 - uv.y) * size;
  float near = 1e12; float side = 1.0;
  for (int i = 0; i < count; i++) {
    vec2 a = points[i]; vec2 e = points[i == 0 ? count - 1 : i - 1] - a; vec2 w = p - a;
    vec2 b = w - e * clamp(dot(w, e) / max(dot(e, e), 1e-6), 0.0, 1.0);
    near = min(near, dot(b, b));
    bvec3 c = bvec3(w.y >= 0.0, w.y < e.y, e.x * w.y > e.y * w.x);
    if (all(c) || all(not(c))) side = -side;
  }
  float on = 1.0 - smoothstep(-soft, soft, side * sqrt(near));
  color = vec4(mix(on, 1.0 - on, invert));
}"""
        const val BLUR = """#version 300 es
precision highp float;
uniform sampler2D tex; uniform vec2 dir; uniform float sigma;
in vec2 uv; out vec4 color;
void main() {
  int n = min(int(ceil(sigma * 3.0)), 48);
  vec4 sum = texture(tex, uv); float total = 1.0;
  for (int i = 1; i <= n; i++) {
    float x = float(i); float w = exp(-0.5 * x * x / (sigma * sigma));
    sum += (texture(tex, uv + dir * x) + texture(tex, uv - dir * x)) * w; total += 2.0 * w;
  }
  color = sum / total;
}"""
        const val SHARPEN = """#version 300 es
precision highp float;
uniform sampler2D tex; uniform sampler2D fine; uniform sampler2D wide; uniform vec4 k;
in vec2 uv; out vec4 color;
void main() {
  vec4 t = texture(tex, uv);
  vec3 c = t.rgb;
  vec3 d = c - texture(fine, uv).rgb;
  float keep = step(k.y, max(max(abs(d.r), abs(d.g)), abs(d.b)));
  float local = dot(c - texture(wide, uv).rgb, vec3(0.2126, 0.7152, 0.0722));
  color = vec4(clamp(c + d * k.x * keep + local * k.z, 0.0, t.a), t.a);
}"""
        const val COPY = """#version 300 es
precision mediump float;
uniform sampler2D tex; uniform float alpha; in vec2 uv; out vec4 color;
void main() { color = texture(tex, uv) * alpha; }"""
        /** Blend modes in the order of [Blend], worked out on a copy of the picture so far. */
        const val MIX = """#version 300 es
precision highp float;
uniform sampler2D tex; uniform sampler2D behind; uniform vec2 size; uniform float alpha; uniform float mode;
in vec2 uv; out vec4 color;
void main() {
  vec4 t = texture(tex, uv) * alpha;
  vec3 b = texture(behind, gl_FragCoord.xy / size).rgb;
  vec3 s = t.a > 0.0 ? clamp(texture(tex, uv).rgb / texture(tex, uv).a, 0.0, 1.0) : vec3(0.0);
  int m = int(mode + 0.5);
  vec3 c = m == 1 ? b * s
    : m == 2 ? b + s - b * s
    : m == 3 ? mix(2.0 * b * s, 1.0 - 2.0 * (1.0 - b) * (1.0 - s), step(0.5, b))
    : m == 4 ? mix(b - (1.0 - 2.0 * s) * b * (1.0 - b), b + (2.0 * s - 1.0) * (sqrt(b) - b), step(0.5, s))
    : m == 5 ? min(b + s, 1.0)
    : m == 6 ? min(b, s)
    : m == 7 ? max(b, s)
    : m == 8 ? abs(b - s) : s;
  color = vec4(mix(b, c, t.a), 1.0);
}"""
    }
}

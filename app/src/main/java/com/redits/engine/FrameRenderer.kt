package com.redits.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.util.Log
import com.redits.caption.CaptionPainter
import com.redits.model.Adjust
import com.redits.model.Clip
import com.redits.model.Crop
import com.redits.model.Media
import com.redits.model.Project
import com.redits.model.clipIndexAt
import com.redits.model.clipStart
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.cos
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

/** Draws the finished picture of a project at any time. GL thread only. */
class FrameRenderer(private val context: Context) {
    private class Slot(val mediaId: String, val source: Future<VideoSource?>)

    private val slots = LinkedHashMap<String, Slot>()
    private val opener = Executors.newSingleThreadExecutor()
    private val picture = Program(PICTURE)
    private val blur = Program(BLUR)
    private val sharpen = Program(SHARPEN)
    private val copy = Program(COPY)
    private val base = Target()
    private val t1 = Target(); private val t2 = Target()
    private val t3 = Target(); private val t4 = Target()
    private val quad = floats(16)
    private val full = floats(16).apply { put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)) }

    private val textTexture = newTexture()
    private var textKey: Any? = null
    private var text: CaptionPainter.Painted? = null
    private var pixels: Bitmap? = null

    /** [uncropped] names a clip to show whole, for the crop tool. */
    fun draw(p: Project, media: Map<String, Media>, us: Long, w: Int, h: Int, output: Int = 0, uncropped: String? = null) {
        val i = p.clipIndexAt(us)
        val clip = p.clips.getOrNull(i)?.takeIf { us < p.clipsUs }
        val m = clip?.let { media[it.mediaId] }
        var source: VideoSource? = null
        if (clip != null && m != null) {
            val local = us - p.clipStart(i)
            // Sampling mid-frame picks the nearest source frame, so equal rates never stutter
            val at = min(clip.inUs + local + p.frameUs / 2, clip.outUs - 1)
            source = open(clip, m, at)
            source?.show(at)
            val next = p.clips.getOrNull(i + 1)
            if (next != null && clip.durationUs - local < 1_000_000 && !continues(clip, next)) media[next.mediaId]?.let { preload(next, it, next.inUs + p.frameUs / 2) }
            trim(setOfNotNull(clip.id, next?.id))
        }

        glDisable(GL_BLEND)
        val a = clip?.adjust ?: Adjust()
        val filtered = source != null && (a.sharpness > 0f || a.detail > 0f)
        if (filtered) base.bind(w, h) else bindOutput(output, w, h)
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        if (source != null && clip != null && m != null) {
            place(if (clip.id == uncropped) clip.copy(crop = Crop(), scale = 1f, x = 0f, y = 0f, rotation = 0f, fill = false) else clip, m, w, h)
            picture.use()
            picture.texture("tex", 0, source.textureId, OES)
            glUniformMatrix4fv(picture.at("m"), 1, false, source.matrix, 0)
            picture.set("adjust", a.brightness, a.contrast, a.saturation, 0f)
            picture.quad(quad)
        }
        if (filtered) sharpen(a, w, h, output)
        caption(p, us, w, h)
    }

    private fun bindOutput(fbo: Int, w: Int, h: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glViewport(0, 0, w, h)
    }

    // ---- Sources

    private fun continues(a: Clip, b: Clip) = a.mediaId == b.mediaId && b.inUs >= a.outUs && b.inUs - a.outUs < 1_000_000

    private fun open(clip: Clip, m: Media, at: Long): VideoSource? {
        if (clip.id !in slots) {
            // A clip that carries on in the same file takes over the running decoder
            slots.entries.lastOrNull { it.value.mediaId == m.id && it.value.source.isDone && it.value.source.get()?.covers(at) == true }
                ?.let { slots.remove(it.key); slots[clip.id] = it.value }
                ?: preload(clip, m, at)
        }
        return slots.getValue(clip.id).source.get()
    }

    private fun preload(clip: Clip, m: Media, at: Long) {
        if (clip.id in slots) return
        slots[clip.id] = Slot(m.id, opener.submit<VideoSource?> {
            // A file that was moved or revoked renders as black instead of taking the editor down
            runCatching { VideoSource(context, Uri.parse(m.uri)).also { it.prepare(at) } }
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

    private fun sharpen(a: Adjust, w: Int, h: Int, output: Int) {
        val unit = CaptionPainter.unit(w, h)
        val fine = if (a.sharpness > 0) blurInto(base.texture, t1, t2, w, h, max(0.3f, a.radius * unit)) else base.texture
        val wide = if (a.detail > 0) blurInto(base.texture, t3, t4, max(1, w / 4), max(1, h / 4), max(0.5f, 6f * unit)) else base.texture
        bindOutput(output, w, h)
        sharpen.use()
        sharpen.texture("tex", 0, base.texture)
        sharpen.texture("fine", 1, fine)
        sharpen.texture("wide", 2, wide)
        sharpen.set("k", a.sharpness, a.threshold / 255f, a.detail, 0f)
        sharpen.quad(full)
    }

    // ---- Captions

    private fun caption(p: Project, us: Long, w: Int, h: Int) {
        val f = CaptionPainter.at(p.captions, p.sample(us)) ?: return
        val key = f.key + listOf(w, h)
        if (key != textKey) {
            textKey = key
            text = CaptionPainter.paint(p.captions, f, w, h, pixels)?.also {
                pixels = it.bitmap
                glActiveTexture(GL_TEXTURE0)
                glBindTexture(GL_TEXTURE_2D, textTexture)
                GLUtils.texImage2D(GL_TEXTURE_2D, 0, it.bitmap, 0)
            }
        }
        val t = text ?: return
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        val l = t.left * 2f / w - 1; val r = (t.left + t.width) * 2f / w - 1
        val top = 1 - t.top * 2f / h; val bottom = 1 - (t.top + t.height) * 2f / h
        quad.position(0)
        quad.put(floatArrayOf(l, bottom, 0f, 1f, r, bottom, 1f, 1f, l, top, 0f, 0f, r, top, 1f, 0f))
        copy.use()
        copy.texture("tex", 0, textTexture)
        copy.quad(quad)
        glDisable(GL_BLEND)
    }

    fun release() {
        closeSources()
        opener.shutdown()
        listOf(picture, blur, sharpen, copy).forEach { it.delete() }
        listOf(base, t1, t2, t3, t4).forEach { it.delete() }
        glDeleteTextures(1, intArrayOf(textTexture), 0)
    }

    companion object {
        const val PICTURE = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES tex; uniform mat4 m; uniform vec4 adjust;
in vec2 uv; out vec4 color;
void main() {
  vec3 c = texture(tex, (m * vec4(uv, 0.0, 1.0)).xy).rgb;
  c += adjust.x * 0.5;
  c = (c - 0.5) * (adjust.y > 0.0 ? 1.0 + adjust.y * 1.5 : 1.0 + adjust.y * 0.8) + 0.5;
  c = mix(vec3(dot(c, vec3(0.2126, 0.7152, 0.0722))), c, 1.0 + adjust.z);
  color = vec4(clamp(c, 0.0, 1.0), 1.0);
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
  vec3 c = texture(tex, uv).rgb;
  vec3 d = c - texture(fine, uv).rgb;
  float keep = step(k.y, max(max(abs(d.r), abs(d.g)), abs(d.b)));
  float local = dot(c - texture(wide, uv).rgb, vec3(0.2126, 0.7152, 0.0722));
  color = vec4(clamp(c + d * k.x * keep + local * k.z, 0.0, 1.0), 1.0);
}"""
        const val COPY = """#version 300 es
precision mediump float;
uniform sampler2D tex; in vec2 uv; out vec4 color;
void main() { color = texture(tex, uv); }"""
    }
}

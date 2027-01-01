package com.redits.engine

import android.graphics.Bitmap
import android.opengl.GLES30.*
import com.redits.model.Mask
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Draws the pattern of [a] over all of what is bound. [unit] is the length 1 and [tall] the height of the picture, both in pixels. */
fun Program.pattern(a: Mask, centre: Pair<Float, Float>, turn: Float, unit: Float, tall: Float, w: Int, h: Int, quad: java.nio.FloatBuffer) {
    val p = a.pattern!!
    use()
    glUniform1i(at("kind"), p.kind.ordinal)
    val r = turn * PI / 180
    set("size", w.toFloat(), h.toFloat())
    set("centre", centre.first, centre.second)
    set("axis", cos(r).toFloat(), sin(r).toFloat())
    set("px", unit * a.size, tall)
    set("look", p.count.roundToInt().coerceAtLeast(1).toFloat(), p.cover.coerceIn(0f, 1f), p.bend, p.vary)
    set("more", p.phase, p.shift, a.feather, if (a.invert) 1f else 0f)
    quad(quad)
}

/** White pictures of patterns of [w] × [h], see-through where they hide something. Not for the main thread. */
fun patternPictures(masks: List<Mask>, w: Int, h: Int): List<Bitmap> {
    val egl = Egl()
    try {
        val surface = egl.offscreen(w, h)
        egl.use(surface)
        val program = Program(PATTERN)
        // Upside down, so the first row read back is the top one
        val quad = floats(16).apply { put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)) }
        val pixels = ByteBuffer.allocateDirect(w * h * 4)
        glViewport(0, 0, w, h)
        return masks.map { m ->
            program.pattern(m, m.x * w to m.y * h, m.rotation, w * .8f, h.toFloat(), w, h, quad)
            pixels.clear()
            glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
        }.also { program.delete(); egl.destroy(surface) }
    } finally { egl.release() }
}

/** How much shows at every place. The numbers are those of [com.redits.model.PatternKind]. */
const val PATTERN = """#version 300 es
precision highp float; precision highp int;
uniform int kind; uniform vec2 size; uniform vec2 centre; uniform vec2 axis; uniform vec2 px; uniform vec4 look; uniform vec4 more;
in vec2 uv; out vec4 color;
const float TAU = 6.2831853;
float rnd(vec3 v) {
  uvec3 q = uvec3(ivec3(floor(v + 0.5))) * uvec3(1597334673u, 3812015801u, 2798796415u);
  uint n = (q.x ^ q.y ^ q.z) * 1597334673u; n ^= n >> 15; n *= 2798796415u;
  return float(n >> 8) / 16777216.0;
}
/* Coverage of one part, less for some of them */
float cover(vec2 id) { return look.y * (1.0 - look.w * (0.5 + 0.5 * sin(TAU * (rnd(vec3(id, 7.0)) + more.x)))); }
float soft(float cell) { return max(0.5, more.z * cell * 0.5); }
/* Parts that grow from their middle until they meet the next, which is [most] away. At 0 nothing is left, at 1 no gap */
float grow(float d, float most, float cell, float c) { float s = soft(cell); return 1.0 - smoothstep(-s, s, d - (c * (most + 2.0 * s) - s)); }
/* Two kinds of parts side by side: [d] is the distance to the border, negative inside those that show */
float side(float d, float most, float cell, float c) { float s = soft(cell); return 1.0 - smoothstep(-s, s, d - (2.0 * c - 1.0) * (most + s)); }
/* Bands around the whole numbers of t, which grows by [slope] per pixel. They repeat after [n] when that is not 0 */
float band(float t, float slope, float n) {
  float id = floor(t + 0.5); float cell = 1.0 / max(slope, 1e-6);
  return grow(abs(t - id) * cell, cell * 0.5, cell, cover(vec2(n > 0.0 ? mod(id, n) : id, 0.0)));
}
float noise(vec3 p) {
  vec3 i = floor(p); vec3 f = p - i; f = f * f * (3.0 - 2.0 * f);
  vec4 a = vec4(rnd(i), rnd(i + vec3(1, 0, 0)), rnd(i + vec3(0, 1, 0)), rnd(i + vec3(1, 1, 0)));
  vec4 b = vec4(rnd(i + vec3(0, 0, 1)), rnd(i + vec3(1, 0, 1)), rnd(i + vec3(0, 1, 1)), rnd(i + vec3(1, 1, 1)));
  vec4 m = mix(a, b, f.z); vec2 n = mix(m.xz, m.yw, f.x); return mix(n.x, n.y, f.y);
}
/* Place from the middle of the nearest hexagon, whose sides are 0.5 away */
vec2 hex(vec2 q) {
  vec2 r = vec2(1.0, 1.7320508); vec2 a = mod(q, r) - r * 0.5; vec2 b = mod(q - r * 0.5, r) - r * 0.5;
  return dot(a, a) < dot(b, b) ? a : b;
}
float shows(vec2 at) {
  vec2 o = at - centre;
  vec2 p = vec2(o.x * axis.x + o.y * axis.y, o.y * axis.x - o.x * axis.y);
  float cell = px.x; vec2 q = p / cell; float r = max(length(p), 1e-3); float turn = atan(p.y, p.x) / TAU;
  if (kind == 0) { float k = look.z * 0.5 / px.x; return band((turn + k * r) * look.x, look.x * length(vec2(1.0 / (TAU * r), k)), look.x); }
  if (kind == 1) return band(turn * look.x + r / cell - more.y, length(vec2(look.x / (TAU * r), 1.0 / cell)), look.x);
  if (kind == 2) return band(r / cell - more.y, 1.0 / cell, 0.0);
  if (kind == 3) return band(q.x, 1.0 / cell, 0.0);
  if (kind == 4) { float k = TAU / 3.0; return band(q.x + look.z * sin(q.y * k), length(vec2(1.0, look.z * k * cos(q.y * k))) / cell, 0.0); }
  if (kind == 5) { float k = look.z * 4.0 / 2.0; return band(q.x + k * (abs(fract(q.y / 2.0) - 0.5) - 0.25) * 2.0, length(vec2(1.0, k)) / cell, 0.0); }
  if (kind == 6) { vec2 i = floor(q); vec2 f = abs(q - i - 0.5); float e = (0.5 - max(f.x, f.y)) * cell; return side(mod(i.x + i.y, 2.0) < 0.5 ? -e : e, cell * 0.5, cell, cover(i)); }
  if (kind == 7) { vec2 g = hex(q); return grow(length(g) * cell, cell * 0.57735, cell, cover((q - g) * 4.0)); }
  if (kind == 8) { vec2 i = floor(q); float c = cover(i) + 2.0 * min(look.y, 1.0 - look.y) * look.z * ((i.y + 0.5) * cell / px.y); return grow(length(q - i - 0.5) * cell, cell * 0.70711, cell, clamp(c, 0.0, 1.0)); }
  if (kind == 9) { vec2 g = hex(q); return grow(max(dot(abs(g), vec2(0.5, 0.8660254)), abs(g.x)) * cell, cell * 0.5, cell, cover((q - g) * 4.0)); }
  if (kind == 10) {
    vec3 t = vec3(q.y, q.x * 0.8660254 - q.y * 0.5, -q.x * 0.8660254 - q.y * 0.5); vec3 i = floor(t); vec3 f = t - i;
    bool up = i.x + i.y + i.z > -1.5; vec3 g = up ? f : 1.0 - f; float e = min(g.x, min(g.y, g.z)) * cell;
    return side(up ? -e : e, cell / 3.0, cell, cover(i.xy));
  }
  if (kind == 11) {
    float row = floor(q.y); float x = q.x * 0.5 + mod(row, 2.0) * 0.5; float i = floor(x);
    vec2 f = vec2(abs(x - i - 0.5) * 2.0, abs(q.y - row - 0.5)); return grow(max(f.x - 0.5, f.y) * cell, cell * 0.5, cell, cover(vec2(i, row)));
  }
  if (kind == 12) { float f = max(0.002, more.z * 0.5); float n = abs(fract(rnd(vec3(floor(q), 3.0)) + more.x) * 2.0 - 1.0); return 1.0 - smoothstep(-f, f, n - look.y * (1.0 + 2.0 * f) + f); }
  float n = 0.0; float k = 0.53; vec3 v = vec3(q, more.x * 2.0);
  for (int i = 0; i < 4; i++) { n += k * noise(v); v = vec3(v.xy * 2.03 + 17.0, v.z * 1.5 + 5.0); k *= 0.5; }
  float f = max(0.01, more.z * 0.4); float h = 0.5 - look.y; float e = 0.5 + h * (0.64 + 2.0 * f) + h * h * h * 1.44; return smoothstep(e - f, e + f, n);
}
void main() {
  vec2 at = vec2(uv.x, 1.0 - uv.y) * size;
  float on;
  /* Parts of different size end at hard borders, which only more samples can smooth */
  if (kind == 12 || look.w > 0.0) on = (shows(at + vec2(-0.25, -0.125)) + shows(at + vec2(0.125, -0.25)) + shows(at + vec2(0.25, 0.125)) + shows(at + vec2(-0.125, 0.25))) * 0.25;
  else on = shows(at);
  color = vec4(mix(on, 1.0 - on, more.w));
}"""

/** How much a picture lets through. The channels are those of [com.redits.model.Channel]. */
const val KEY = """#version 300 es
precision highp float;
uniform sampler2D tex; uniform int channel; uniform vec4 pick; uniform vec4 k; in vec2 uv; out vec4 color;
/* Lightness counts less than hue, as a screen is never lit evenly */
vec3 tone(vec3 c) { float y = dot(c, vec3(0.2126, 0.7152, 0.0722)); return vec3(y * 0.35, (c.b - y) / 1.8556, (c.r - y) / 1.5748); }
void main() {
  vec4 t = texture(tex, uv); float on;
  if (channel == 5) on = t.a <= 0.0 ? 0.0 : t.a * (1.0 - smoothstep(k.x, k.x + max(k.y, 0.004), distance(tone(t.rgb / t.a), tone(pick.rgb))));
  else {
    float v = channel == 0 ? dot(t.rgb, vec3(0.2126, 0.7152, 0.0722)) : channel == 1 ? t.r : channel == 2 ? t.g : channel == 3 ? t.b : t.a;
    on = clamp((v - k.x) / max(k.y, 0.004) + 0.5, 0.0, 1.0);
  }
  color = vec4(mix(on, 1.0 - on, k.z));
}"""

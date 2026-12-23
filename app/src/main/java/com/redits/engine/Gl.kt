package com.redits.engine

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class Egl {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY).also {
        val v = IntArray(2)
        check(EGL14.eglInitialize(it, v, 0, v, 1)) { "EGL init failed" }
    }
    private val config: EGLConfig = run {
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            0x3142 /* EGL_RECORDABLE_ANDROID */, 1, EGL14.EGL_NONE,
        )
        val out = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(display, attrs, 0, out, 0, 1, n, 0) && n[0] > 0) { "No EGL config" }
        out[0]!!
    }
    private val context = EGL14.eglCreateContext(
        display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
    ).also { check(it != EGL14.EGL_NO_CONTEXT) { "No GL context" } }

    fun window(s: Surface): EGLSurface = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)
        .also { check(it != null && it != EGL14.EGL_NO_SURFACE) { "No EGL surface" } }

    fun offscreen(w: Int, h: Int): EGLSurface =
        EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)

    fun use(s: EGLSurface) = check(EGL14.eglMakeCurrent(display, s, s, context)) { "eglMakeCurrent failed" }
    fun swap(s: EGLSurface): Boolean = EGL14.eglSwapBuffers(display, s)
    fun time(s: EGLSurface, ns: Long) { EGLExt.eglPresentationTimeANDROID(display, s, ns) }
    fun destroy(s: EGLSurface) { EGL14.eglDestroySurface(display, s) }
    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}

fun floats(size: Int): FloatBuffer = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

class Program(fragment: String) {
    private val id = glCreateProgram()
    private val uniforms = HashMap<String, Int>()

    init {
        val shaders = listOf(GL_VERTEX_SHADER to VERTEX, GL_FRAGMENT_SHADER to fragment).map { (type, src) ->
            glCreateShader(type).also {
                glShaderSource(it, src)
                glCompileShader(it)
                val ok = IntArray(1)
                glGetShaderiv(it, GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { glGetShaderInfoLog(it) }
                glAttachShader(id, it)
            }
        }
        glBindAttribLocation(id, 0, "aPos")
        glBindAttribLocation(id, 1, "aUv")
        glLinkProgram(id)
        val ok = IntArray(1)
        glGetProgramiv(id, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { glGetProgramInfoLog(id) }
        shaders.forEach(::glDeleteShader)
    }

    fun use() = glUseProgram(id)
    fun at(name: String) = uniforms.getOrPut(name) { glGetUniformLocation(id, name) }
    fun set(name: String, vararg v: Float) = when (v.size) {
        1 -> glUniform1f(at(name), v[0])
        2 -> glUniform2f(at(name), v[0], v[1])
        else -> glUniform4f(at(name), v[0], v[1], v[2], v[3])
    }
    fun texture(name: String, unit: Int, tex: Int, target: Int = GL_TEXTURE_2D) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(target, tex)
        glUniform1i(at(name), unit)
    }

    /** Draws a strip of 4 vertices: x, y in clip space and u, v. */
    fun quad(v: FloatBuffer) {
        glEnableVertexAttribArray(0); glEnableVertexAttribArray(1)
        v.position(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 16, v)
        v.position(2); glVertexAttribPointer(1, 2, GL_FLOAT, false, 16, v)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    fun delete() = glDeleteProgram(id)

    private companion object {
        const val VERTEX = """#version 300 es
in vec2 aPos; in vec2 aUv; out vec2 uv;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); uv = aUv; }"""
    }
}

fun newTexture(target: Int = GL_TEXTURE_2D): Int = IntArray(1).also { glGenTextures(1, it, 0) }[0].also {
    glBindTexture(target, it)
    glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
    glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
    glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
}

/** Texture that can be drawn into. */
class Target {
    private var w = 0; private var h = 0
    val texture = newTexture()
    private val fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]

    fun bind(width: Int, height: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        if (w != width || h != height) {
            w = width; h = height
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, texture)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
        }
        glViewport(0, 0, w, h)
    }

    fun delete() {
        glDeleteTextures(1, intArrayOf(texture), 0)
        glDeleteFramebuffers(1, intArrayOf(fbo), 0)
    }
}

const val OES = GLES11Ext.GL_TEXTURE_EXTERNAL_OES

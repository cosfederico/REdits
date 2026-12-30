package com.redits.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.opengl.GLES30
import android.util.Log
import com.redits.engine.Egl
import com.redits.engine.FrameRenderer
import com.redits.model.Project
import com.redits.model.coverUs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/** Pictures of the projects on the start screen: a frame of each as it would be exported, kept as a file until the project changes. */
object Covers {
    /** Short side, enough for the width of a card on any phone. */
    private const val SIDE = 640
    private val PARTS = listOf(.5, .4, .6, .3, .7, .2, .8)
    private const val BRIGHT = 40
    /** Decoders are few, so one at a time. */
    private val queue = Dispatchers.IO.limitedParallelism(1)

    private fun files(id: String) = Store.dir("covers").listFiles().orEmpty().filter { it.name.substringBeforeLast('_') == id }
    fun forget(id: String) = files(id).forEach { it.delete() }

    /** The last one made, which may be from before the latest changes. */
    suspend fun kept(p: Project): Bitmap? = withContext(Dispatchers.IO) { files(p.id).firstOrNull()?.let { BitmapFactory.decodeFile(it.path) } }

    /** The cover of [p] as it is now, or null when there is none to be had or [kept] is still right. */
    suspend fun fresh(context: Context, p: Project): Bitmap? = withContext(queue) {
        if (p.durationUs <= 0) return@withContext null
        val media = p.mediaIds().mapNotNull { Store.media.value[it] }
        val old = files(p.id)
        // Better the picture from before a file went missing than a banner
        if (old.isNotEmpty() && media.any { it.lost }) return@withContext null
        val key = (p.copy(name = "", archived = false, modifiedAt = 0).toString() + media.map { it.uri to it.lost }).hashCode()
        val file = File(Store.dir("covers"), "${p.id}_${Integer.toHexString(key)}")
        if (file in old) return@withContext null
        runCatching { paint(context, p) }.onFailure { Log.e("Covers", "No cover for ${p.id}", it) }.getOrNull()?.also { b ->
            // Aside first, so one that was cut short is never taken for a cover
            val tmp = File(file.parentFile, "tmp")
            tmp.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            old.forEach { it.delete() }
            tmp.renameTo(file)
        }
    }

    /** Average brightness from 0 to 255, by the green of every 16th pixel. */
    private fun light(b: ByteBuffer): Int { var sum = 0L; var n = 0; for (i in 1 until b.capacity() step 64) { sum += b.get(i).toInt() and 255; n++ }; return (sum / n).toInt() }

    private fun paint(context: Context, p: Project): Bitmap {
        val k = SIDE / min(p.width, p.height).toFloat()
        val w = (p.width * k).roundToInt(); val h = (p.height * k).roundToInt()
        val egl = Egl()
        try {
            val surface = egl.offscreen(w, h)
            egl.use(surface)
            val frames = FrameRenderer(context)
            try {
                val pixels = ByteBuffer.allocateDirect(w * h * 4)
                fun draw(us: Long): Int {
                    frames.draw(p, Store.media.value, us, w, h)
                    pixels.clear()
                    GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
                    return light(pixels)
                }
                // Little can be seen of a dark scene, so then another moment stands for the project, as near to the middle as possible
                val times = PARTS.map { p.toFrame(p.coverUs(it)) }.distinct()
                val seen = mutableListOf<Int>()
                for (us in times) { seen += draw(us); if (seen.last() >= BRIGHT) break }
                if (seen.last() < BRIGHT) draw(times[seen.indexOf(seen.max())])
                // The first row is the lowest one
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
                return Bitmap.createBitmap(b, 0, 0, w, h, Matrix().apply { setScale(1f, -1f) }, false)
            } finally { frames.release(); egl.destroy(surface) }
        } finally { egl.release() }
    }
}

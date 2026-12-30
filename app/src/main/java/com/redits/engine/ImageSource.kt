package com.redits.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.opengl.GLES30
import android.opengl.GLUtils
import kotlin.math.max
import kotlin.math.roundToInt

/** Shows the picture of a clip at a time of its file. [prepare] may run on any thread; [show] and [release] need the GL thread. */
interface Source {
    val textureId: Int
    /** From places in the picture, counted from the bottom left, to places in the texture. */
    val matrix: FloatArray
    fun prepare(us: Long)
    fun covers(us: Long): Boolean
    fun show(us: Long)
    fun release()
}

/** Longest side an image is read with. Every phone can draw that, and it is enough for 4K. */
private const val IMAGE_SIDE = 4096

/** Reads an image upright, in sRGB. */
fun decodeImage(context: Context, uri: Uri): Bitmap {
    val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
        val k = IMAGE_SIDE / max(info.size.width, info.size.height).toFloat()
        if (k < 1) d.setTargetSize(max(1, (info.size.width * k).roundToInt()), max(1, (info.size.height * k).roundToInt()))
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    return if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
}

/** Matrix of a texture made from a bitmap, which starts with the top row. */
val TOP_FIRST = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)

/** One image, the same at any time. */
class ImageSource(private val context: Context, private val uri: Uri) : Source {
    private var bitmap: Bitmap? = null
    override var textureId = 0; private set
    override val matrix = TOP_FIRST

    override fun prepare(us: Long) { if (textureId == 0 && bitmap == null) bitmap = decodeImage(context, uri) }
    override fun covers(us: Long) = true

    override fun show(us: Long) {
        prepare(us)
        val b = bitmap ?: return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        textureId = newTexture()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        // A photo is often much larger than the canvas and would flicker while it moves
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        bitmap = null
    }

    override fun release() { if (textureId != 0) GLES30.glDeleteTextures(1, intArrayOf(textureId), 0) }
}

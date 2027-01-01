package com.redits.data

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.redits.model.Media
import com.redits.work.Jobs
import com.redits.work.Lane
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.UUID

object Importer {
    fun name(context: Context, uri: Uri): String = title(context, uri)?.substringBeforeLast('.') ?: "Video"

    /** The photo picker only tells a number. That is the one of the file, whose name shows if the app made it or may read all of them. */
    private fun title(context: Context, uri: Uri): String? = uri.lastPathSegment?.toLongOrNull()?.takeIf { Finder.picked(uri.toString()) && "photopicker" in uri.path.orEmpty() }
        ?.let { ask(context, ContentUris.withAppendedId(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), it)) } ?: ask(context, uri)

    private fun ask(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** Registers a video or an image, which stays where it is on the phone if possible. Null when copying it did not work out. Call off the main thread. */
    suspend fun media(context: Context, from: Uri): Media? {
        val uri = lasting(context, from) ?: return null
        val id = "v-" + java.util.UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString().take(13)
        // It may have been away for a while
        Store.media.value[id]?.let { if (it.lost) Store.setLost(id, it.uri, !Finder.opens(context, it.uri)) }
        val m = Store.media.value[id] ?: probe(context, id, uri, name(context, from)).also {
            check((it.isVideo || it.isImage) && it.width > 0) { "Unsupported file" }
            Store.save(it)
        }
        analyse(context, m)
        return m
    }

    /** Where a picked file can still be read after a restart. Most apps only lend it, so it is looked up in the gallery, or else copied. */
    suspend fun lasting(context: Context, uri: Uri): Uri? {
        if (uri.scheme != "content" || runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess) return uri
        val (title, size) = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null }
        }.getOrNull() ?: (null to 0L)
        Finder.inGallery(context, uri, title, size)?.let { return it }
        val type = context.contentResolver.getType(uri)
        val end = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: title?.substringAfterLast('.', "").orEmpty()
        val to = File(Store.dir(Store.COPIES), UUID.nameUUIDFromBytes((if (title != null && size > 0) "$title/$size" else uri.toString()).toByteArray()).toString() + ".$end")
        if (!to.isFile) {
            // A job, as it may have to come from the cloud
            val key = "copy:${UUID.randomUUID()}"
            Jobs.start(key, "Copy", Lane.MEDIA, title.orEmpty()) { progress ->
                val part = File(to.path + ".${key.takeLast(6)}")
                try {
                    checkNotNull(context.contentResolver.openInputStream(uri)) { "Cannot open file" }.use { i -> part.outputStream().use { o ->
                        val buf = ByteArray(1 shl 18); var done = 0L
                        while (true) { currentCoroutineContext().ensureActive(); val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n; if (size > 0) progress((done.toFloat() / size).coerceAtMost(1f)) }
                    } }
                    check(part.renameTo(to)) { "Cannot copy file" }
                } finally { part.delete() }
            }
            Jobs.running.first { key !in it }
        }
        return if (to.isFile) Uri.fromFile(to) else null
    }

    /** Starts whatever analysis is still missing. */
    fun analyse(context: Context, m: Media) {
        if (m.lost) return
        if (m.hasAudio && !Store.mediaFile(m.id, "wave.bin").isFile) Jobs.start("audio:${m.id}", "Audio", Lane.MEDIA, m.name) { decodeAudio(context, m, it) }
        if (m.isVideo && !Store.mediaFile(m.id, Strip.FILE).isFile) Jobs.start("scan:${m.id}", "Cuts", Lane.MEDIA, m.name) { scanVideo(context, m, it) }
        if (m.isImage && !Store.mediaFile(m.id, Strip.FILE).isFile) Jobs.start("scan:${m.id}", "Image", Lane.MEDIA, m.name) { stripImage(context, m) }
        if (m.song != null && m.peaks == null && Store.mediaFile(m.id, "wave.bin").isFile) Jobs.start("beats:${m.id}", "Beats", Lane.MEDIA, m.name) { findBeats(m.id) }
    }
}

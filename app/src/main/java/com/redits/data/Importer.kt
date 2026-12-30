package com.redits.data

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.redits.model.Media
import com.redits.work.Jobs
import com.redits.work.Lane

object Importer {
    fun name(context: Context, uri: Uri): String = title(context, uri)?.substringBeforeLast('.') ?: "Video"

    /** The photo picker only tells a number. That is the one of the file, whose name shows if the app made it or may read all of them. */
    private fun title(context: Context, uri: Uri): String? = uri.lastPathSegment?.toLongOrNull()?.takeIf { Finder.picked(uri.toString()) && "photopicker" in uri.path.orEmpty() }
        ?.let { ask(context, ContentUris.withAppendedId(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), it)) } ?: ask(context, uri)

    private fun ask(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** Registers a video or an image that stays where it is on the phone. Call off the main thread. */
    fun media(context: Context, uri: Uri): Media {
        // Without this grant the project would lose the file after a restart
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val id = "v-" + java.util.UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString().take(13)
        // It may have been away for a while
        Store.media.value[id]?.let { if (it.lost) Store.setLost(id, it.uri, !Finder.opens(context, it.uri)) }
        val m = Store.media.value[id] ?: probe(context, id, uri, name(context, uri)).also {
            check((it.isVideo || it.isImage) && it.width > 0) { "Unsupported file" }
            Store.save(it)
        }
        analyse(context, m)
        return m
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

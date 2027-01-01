package com.redits.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import com.redits.model.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Notices videos and images that are no longer where they were, and finds them again. */
object Finder {
    /** [ms] is null when only opening the file would tell its length. */
    private class Found(val uri: Uri, val name: String, val isImage: Boolean, val ms: Long?)

    val permissions: Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Without this only files made by the app itself can be seen. */
    fun allowed(context: Context) = permissions[0].let { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun opens(context: Context, uri: String): Boolean = runCatching { context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")!!.close() }.isSuccess

    /** Whether a file came from the photo picker, which does not tell names. */
    fun picked(uri: String) = "/picker" in uri

    /** A name without its ending and the number a second copy gets. */
    fun plain(name: String) = name.replace(Regex(" ?\\(\\d+\\)$"), "").trim().lowercase()

    /** Looks whether all files are still there. Those that came back under the same name are taken again right away, the others are marked. */
    suspend fun check(context: Context) = withContext(Dispatchers.IO) {
        val (there, gone) = Store.media.value.values.filter { it.song == null }.partition { opens(context, it.uri) }
        there.filter { it.lost }.forEach { m ->
            Store.setLost(m.id, m.uri, false)
            // Nothing could be worked out while it was away
            Store.media.value[m.id]?.let { Importer.analyse(context, it) }
        }
        if (gone.isNotEmpty()) find(context, gone, null, false).forEach { Store.setLost(it.id, it.uri, true) }
    }

    /**
     * Looks for [wanted] by name and length, in the gallery or in a [folder] and all that is in it, and returns what is still missing.
     * Files without a known name can only be told by their exact length and size; that is less certain, so it takes [lengths].
     */
    suspend fun find(context: Context, wanted: List<Media>, folder: Uri?, lengths: Boolean): List<Media> = withContext(Dispatchers.IO) {
        val files = if (folder == null) gallery(context) else walk(context, folder)
        val left = wanted.filter { m ->
            currentCoroutineContext().ensureActive()
            fun look(l: List<Found>) = l.asSequence().mapNotNull { f -> read(context, m, f.uri, f.name)?.takeIf { it.like(m) } }
            val kind = files.filter { it.isImage == m.isImage }
            val hit = look(kind.filter { plain(it.name) == plain(m.name) }).minByOrNull { abs(it.durationUs - m.durationUs) }
                ?: if (lengths && m.isVideo && picked(m.uri)) look(kind.filter { it.ms == null || abs(it.ms - m.durationUs / 1000) < 500 }).filter { it.same(m) }.take(2).toList().singleOrNull() else null
            hit?.let { take(context, m, it, it.same(m)) }
            hit == null
        }
        if (folder != null && left.size < wanted.size) keep(context, folder)
        left
    }

    /** Uses [uri] for everything that needs [m], if it has the same footage. */
    suspend fun relink(context: Context, m: Media, from: Uri): Boolean {
        val name = if (picked(from.toString()) && !picked(m.uri)) m.name else Importer.name(context, from)
        val uri = Importer.lasting(context, from) ?: return false
        val new = read(context, m, uri, name)?.takeIf { it.like(m) } ?: return false
        // Chosen by hand it can be other footage that only happens to be as long
        take(context, m, new, false)
        return true
    }

    private fun keep(context: Context, uri: Uri) { runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }

    private fun read(context: Context, m: Media, uri: Uri, name: String): Media? = runCatching { probe(context, m.id, uri, name) }.getOrNull()

    /** Unless it is the [same] file, everything is worked out again. */
    private fun take(context: Context, m: Media, new: Media, same: Boolean) {
        if (same) Store.updateMedia(m.id) { it.copy(uri = new.uri, name = new.name, lost = false) } else Store.empty(new)
        Store.dropCopy(m.uri)
        Store.media.value[m.id]?.let { Importer.analyse(context, it) }
    }

    /** The place of a file in the gallery, if the app may read it there for good: by its number, or by name and [size]. */
    fun inGallery(context: Context, uri: Uri, name: String?, size: Long): Uri? = runCatching {
        val number = uri.lastPathSegment?.toLongOrNull()?.takeIf { uri.authority == MediaStore.AUTHORITY && !picked(uri.toString()) }
        val (where, what) = if (number != null) "${FileColumns._ID} = ?" to arrayOf("$number") else if (name != null && size > 0) "${FileColumns.DISPLAY_NAME} = ? AND ${FileColumns.SIZE} = ?" to arrayOf(name, "$size") else return null
        context.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(FileColumns._ID, FileColumns.MEDIA_TYPE), where, what, null)?.use { c ->
            if (c.moveToFirst()) place(c.getLong(0), c.getInt(1) == FileColumns.MEDIA_TYPE_IMAGE) else null
        }?.takeIf { opens(context, it.toString()) }
    }.getOrNull()

    private fun place(id: Long, image: Boolean) = ContentUris.withAppendedId(if (image) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), id)

    private fun gallery(context: Context): List<Found> = runCatching {
        val columns = arrayOf(FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.MEDIA_TYPE, FileColumns.DURATION)
        val out = mutableListOf<Found>()
        context.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), columns, "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})", null, null)?.use { c ->
            while (c.moveToNext()) {
                val image = c.getInt(2) == FileColumns.MEDIA_TYPE_IMAGE
                out += Found(place(c.getLong(0), image), c.getString(1).orEmpty().substringBeforeLast('.'), image, if (c.isNull(3)) null else c.getLong(3))
            }
        }
        out
    }.getOrDefault(emptyList())

    private suspend fun walk(context: Context, tree: Uri): List<Found> {
        val out = mutableListOf<Found>()
        val folders = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree)))
        while (folders.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val at = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folders.removeFirst())
            // One that cannot be read should not end the search in the others
            runCatching {
                context.contentResolver.query(at, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0); val type = c.getString(2).orEmpty()
                        if (type == Document.MIME_TYPE_DIR) folders += id
                        else if (type.startsWith("video/") || type.startsWith("image/")) out += Found(DocumentsContract.buildDocumentUriUsingTree(tree, id), c.getString(1).orEmpty().substringBeforeLast('.'), type.startsWith("image/"), null)
                    }
                }
            }
        }
        return out
    }
}

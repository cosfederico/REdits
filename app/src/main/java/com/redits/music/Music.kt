package com.redits.music

import android.content.Context
import android.net.Uri
import com.redits.data.MusicSource
import com.redits.data.Store
import com.redits.data.decodeAudio
import com.redits.data.findBeats
import com.redits.data.probe
import com.redits.ml.requireNetwork
import com.redits.model.Song
import com.redits.work.Jobs
import com.redits.work.Lane
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

/** Song data comes from Apple Music, the sound itself from yt-dlp. */
object Music {
    private val country get() = Store.settings.value.country.ifEmpty { Locale.getDefault().country.ifEmpty { "US" } }.lowercase()

    private fun get(url: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
    }

    private fun JSONObject.objects(key: String) = optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
    private fun art(url: String) = url.replace("100x100bb", "300x300bb")

    private fun song(o: JSONObject) = Song(
        o.getLong("trackId").toString(), o.getString("trackName"), o.getString("artistName"), o.optString("collectionName"),
        art(o.optString("artworkUrl100")), o.optLong("trackTimeMillis"), o.optString("previewUrl"),
    )

    suspend fun search(term: String): List<Song> = withContext(Dispatchers.IO) {
        get("https://itunes.apple.com/search?media=music&entity=song&limit=50&country=$country&term=${URLEncoder.encode(term, "UTF-8")}")
            .objects("results").filter { it.has("trackId") }.map(::song)
    }

    /** Most played now. The chart has no previews or lengths, so those are looked up in one more call. */
    suspend fun charts(): List<Song> = withContext(Dispatchers.IO) {
        val ids = get("https://rss.marketingtools.apple.com/api/v2/$country/music/most-played/50/songs.json").getJSONObject("feed").objects("results").map { it.getString("id") }
        val found = get("https://itunes.apple.com/lookup?country=$country&id=${ids.joinToString(",")}").objects("results").filter { it.has("trackId") }.map(::song).associateBy { it.trackId }
        ids.mapNotNull { found[it] }
    }

    // ---- Download

    /** Songs from the phone already use their media id. */
    fun id(s: Song) = if (s.trackId.startsWith("song-")) s.trackId else "song-${s.trackId}"
    fun key(s: Song) = "song:${s.trackId}"

    private class Hit(val url: String, val title: String, val seconds: Double)

    private fun ready(context: Context) = YoutubeDL.getInstance().init(context.applicationContext)

    /** YouTube changes often; an old yt-dlp is the usual reason downloads stop working. */
    fun updateDownloader(context: Context) {
        ready(context)
        YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel._STABLE)
        Store.setSettings { it.copy(downloaderUpdatedAt = System.currentTimeMillis()) }
    }

    fun downloaderVersion(context: Context): String? = runCatching { ready(context); YoutubeDL.getInstance().versionName(context.applicationContext) }.getOrNull()

    fun download(context: Context, s: Song) = Jobs.start(key(s), s.title, Lane.NET, s.artist) { progress ->
        requireNetwork(context)
        val set = Store.settings.value
        if (set.updateDownloader && System.currentTimeMillis() - set.downloaderUpdatedAt > 3 * 86_400_000L) runCatching { updateDownloader(context) }
        ready(context)
        val best = find(s, set.musicSource)
        progress(0.05f)
        val id = id(s)
        val dir = Store.mediaDir(id)
        try {
            val r = YoutubeDLRequest(best.url).apply {
                addOption("--no-playlist"); addOption("--no-mtime"); addOption("--no-part")
                addOption("--fixup", "never")
                addOption("-f", "bestaudio[ext=m4a]/bestaudio[ext=mp3]/bestaudio[ext=webm]/bestaudio")
                addOption("-o", "${dir.path}/source.%(ext)s")
            }
            execute(r, key(s)) { p -> progress(0.05f + p.coerceIn(0f, 100f) / 100 * 0.65f) }
            val file = checkNotNull(dir.listFiles()?.firstOrNull { it.name.startsWith("source.") }) { "Download failed" }
            val m = probe(context, id, Uri.fromFile(file), s.title).copy(song = s.copy(addedAt = System.currentTimeMillis()))
            decodeAudio(context, m) { progress(0.7f + it * 0.2f) }
            // Listed only once it can be played
            Store.save(m)
            findBeats(id)
        } catch (e: Throwable) {
            if (Store.media.value[id] == null) dir.deleteRecursively()
            throw e
        }
    }

    /** Adds an audio file from the phone to the library and returns the id it will have there. */
    fun import(context: Context, uri: Uri, name: String): String {
        val id = "song-" + Integer.toHexString(uri.toString().hashCode())
        if (Store.media.value[id] != null) return id
        Jobs.start("song:$id", name, Lane.MEDIA) { progress ->
            val file = Store.mediaFile(id, "source")
            try {
                checkNotNull(context.contentResolver.openInputStream(uri)) { "Cannot open file" }.use { i -> file.outputStream().use(i::copyTo) }
                val p = probe(context, id, Uri.fromFile(file), name)
                check(p.hasAudio) { "No audio" }
                val m = p.copy(isVideo = false, song = Song(id, name, "", durationMs = p.durationUs / 1000, addedAt = System.currentTimeMillis()))
                decodeAudio(context, m) { progress(it * 0.9f) }
                Store.save(m)
                findBeats(id)
            } catch (e: Throwable) {
                if (Store.media.value[id] == null) Store.mediaDir(id).deleteRecursively()
                throw e
            }
        }
        return id
    }

    private suspend fun execute(r: YoutubeDLRequest, id: String, progress: (Float) -> Unit = {}): String = try {
        runInterruptible { YoutubeDL.getInstance().execute(r, id) { p, _, _ -> progress(p) }.out }
    } catch (e: CancellationException) {
        YoutubeDL.getInstance().destroyProcessById(id)
        throw e
    } catch (e: YoutubeDL.CanceledException) {
        throw CancellationException("Cancelled")
    }

    private suspend fun find(s: Song, source: MusicSource): Hit {
        val q = "${s.artist} ${s.title}"
        val target = when (source) {
            MusicSource.YOUTUBE -> "ytsearch8:$q audio"
            MusicSource.YOUTUBE_MUSIC -> "https://music.youtube.com/search?q=${URLEncoder.encode(q, "UTF-8")}#songs"
            MusicSource.SOUNDCLOUD -> "scsearch8:$q"
        }
        val r = YoutubeDLRequest(target).apply { addOption("--flat-playlist"); addOption("--dump-json"); addOption("--playlist-end", 8) }
        val hits = execute(r, "find:${s.trackId}").lineSequence().filter { it.startsWith("{") }.mapNotNull { line ->
            runCatching { JSONObject(line) }.getOrNull()?.let { o ->
                val url = o.optString("webpage_url").ifEmpty { o.optString("url") }
                if (url.isEmpty()) null else Hit(url, o.optString("title"), o.optDouble("duration", 0.0))
            }
        }.toList()
        return checkNotNull(hits.withIndex().minByOrNull { (i, h) -> mismatch(s, h.title, h.seconds) + i }?.value) { "Not found" }
    }
}

private val VARIANTS = listOf("live", "cover", "remix", "karaoke", "instrumental", "sped up", "slowed", "nightcore", "8d", "reaction", "loop", "1 hour")

/** Lower is a better match: length difference in seconds plus a penalty for versions nobody asked for. */
fun mismatch(s: Song, title: String, seconds: Double): Double {
    val t = title.lowercase()
    val wanted = s.title.lowercase()
    val length = if (seconds <= 0 || s.durationMs <= 0) 15.0 else abs(seconds - s.durationMs / 1000.0).coerceAtMost(120.0)
    val variant = VARIANTS.count { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(t) && it !in wanted } * 40
    val name = if (wanted.substringBefore(" (").substringBefore(" - ") in t) 0 else 30
    return length + variant + name
}

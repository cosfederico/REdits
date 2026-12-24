package com.redits.music

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.redits.data.Store
import com.redits.ml.requireNetwork
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runInterruptible
import java.io.File

/** The bundled yt-dlp, shared by songs and videos. */
object YtDlp {
    private fun ready(context: Context) = YoutubeDL.getInstance().init(context.applicationContext)

    /** Sites change often; an old yt-dlp is the usual reason downloads stop working. */
    fun update(context: Context) {
        ready(context)
        YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel._STABLE)
        Store.setSettings { it.copy(downloaderUpdatedAt = System.currentTimeMillis()) }
    }

    fun version(context: Context): String? = runCatching { ready(context); YoutubeDL.getInstance().versionName(context.applicationContext) }.getOrNull()

    /** Checks the network and brings yt-dlp up to date when that is due. */
    fun prepare(context: Context) {
        requireNetwork(context)
        val set = Store.settings.value
        if (set.updateDownloader && System.currentTimeMillis() - set.downloaderUpdatedAt > 3 * 86_400_000L) runCatching { update(context) }
        ready(context)
    }

    /** Runs until done and returns what was printed. Cancelling ends the process. With [url], a login to that site is used. */
    suspend fun run(r: YoutubeDLRequest, id: String, url: String? = null, progress: (Float) -> Unit = {}): String {
        val jar = url?.let(::site)?.takeIf { it in Store.settings.value.logins }?.let(::cookies)
        if (jar != null) r.addOption("--cookies", jar.path)
        return try { run(r, id, progress) } finally { jar?.delete() }
    }

    /** The login as a file yt-dlp understands. It holds only what the site itself set, and is gone after the run. */
    private fun cookies(site: String): File? {
        val all = CookieManager.getInstance().getCookie("https://www.$site/") ?: return null
        val lines = all.split("; ").filter { '=' in it }.map { listOf(".$site", "TRUE", "/", "TRUE", "0", it.substringBefore('='), it.substringAfter('=')).joinToString("\t") }
        return File.createTempFile("login", ".txt", Store.dir("tmp")).apply { writeText("# Netscape HTTP Cookie File\n" + lines.joinToString("\n") + "\n") }
    }

    fun logOut() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        Store.setSettings { it.copy(logins = emptySet()) }
    }

    private suspend fun run(r: YoutubeDLRequest, id: String, progress: (Float) -> Unit): String = try {
        runInterruptible { YoutubeDL.getInstance().execute(r, id) { p, _, _ -> progress(p) }.out }
    } catch (e: CancellationException) {
        YoutubeDL.getInstance().destroyProcessById(id)
        throw e
    } catch (e: YoutubeDL.CanceledException) {
        throw CancellationException("Cancelled")
    } catch (e: YoutubeDLException) {
        throw IllegalStateException(reason(e.message.orEmpty()), e)
    }
}

const val NEEDS_LOGIN = "This video needs a login"

/** tiktok.com for https://vm.tiktok.com/x */
fun site(url: String): String? = Regex("^https?://([^/:?#]+)").find(url)?.groupValues?.get(1)?.split('.')?.takeIf { it.size > 1 }?.takeLast(2)?.joinToString(".")?.lowercase()

/** The part of yt-dlp's output that says what went wrong, without warnings, site tags and advice for its command line. */
fun reason(output: String): String {
    val line = output.lines().lastOrNull { it.trim().startsWith("ERROR:") } ?: return output.lines().firstOrNull { it.isNotBlank() } ?: "Download failed"
    var text = line.substringAfter("ERROR:").trim()
    if (text.startsWith("[")) {
        text = text.substringAfter("] ")
        // The id of the video
        if (' ' !in text.substringBefore(": ", " ")) text = text.substringAfter(": ")
    }
    fun has(vararg s: String) = s.any { text.contains(it, true) }
    return when {
        has("log in", "login", "sign in", "cookies", "account") -> NEEDS_LOGIN
        has("[Errno 7]", "[Errno 101]", "[Errno -", "timed out", "Connection re", "resolve host") -> "No connection"
        else -> text.substringAfter("Unable to download webpage: ").substringBefore(" (caused by").substringBefore("; ").substringBefore(". ").removeSuffix(".").ifBlank { "Download failed" }
    }
}

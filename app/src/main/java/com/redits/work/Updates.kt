package com.redits.work

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.redits.BuildConfig
import com.redits.data.Store
import com.redits.ml.ModelFile
import com.redits.ml.Models
import com.redits.ml.requireNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A version on GitHub that is newer than the installed one. [notes] are the entries of its changelog. */
class Release(val version: String, val notes: List<String>, val page: String, val apk: ModelFile, val sha256: String?) {
    val file: File get() = File(Store.dir("update"), apk.name)
}

object Updates {
    const val REPO = "https://github.com/cosfederico/REdits"
    private const val LATEST = "https://api.github.com/repos/cosfederico/REdits/releases/latest"
    const val JOB = "update"
    private const val DAY = 86_400_000L

    private val _found = MutableStateFlow<Release?>(null)
    private val _ready = MutableStateFlow(false)
    val found: StateFlow<Release?> = _found
    /** The found version is downloaded and as GitHub describes it. */
    val ready: StateFlow<Boolean> = _ready
    /** Whether the found version is being shown. */
    val shown = MutableStateFlow(false)

    /** Looks for a newer version and shows it. Null when there is none. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val c = URL(LATEST).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        val r = try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            release(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
        Store.setSettings { it.copy(updatesCheckedAt = System.currentTimeMillis()) }
        val new = r?.takeIf { newer(it.version, BuildConfig.VERSION_NAME) }
        if (new?.version != _found.value?.version) { _found.value = new; _ready.value = false }
        shown.value = new != null
        new
    }

    /** Deletes downloads of versions that are installed by now. */
    fun tidy() = Store.dir("update").listFiles().orEmpty().filter { !newer(it.name.substringAfter('-').substringBefore(".apk"), BuildConfig.VERSION_NAME) }.forEach { it.delete() }

    /** The check at every start of the app, as often as the settings want it. Without a connection it waits for the next start. */
    suspend fun checkWhenDue() {
        val s = Store.settings.value
        if (s.updateDays > 0 && System.currentTimeMillis() - s.updatesCheckedAt >= s.updateDays * DAY) runCatching { check() }
    }

    fun download(context: Context, r: Release) {
        val app = context.applicationContext
        Jobs.start(JOB, "REdits ${r.version}", Lane.NET) { progress ->
            requireNetwork(app)
            Models.fetchFile(r.apk, r.file) { progress(it.toFloat() / r.apk.bytes) }
            if (r.sha256 != null && r.file.sha256() != r.sha256) { r.file.delete(); error("Damaged download") }
            _ready.value = true
            shown.value = true
        }
    }

    /** Hands the APK to Android, which asks, checks that it is signed like this app, and installs it. */
    fun install(context: Context, r: Release) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", r.file)
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { Jobs.fail("Cannot open the installer") }
    }

    private fun File.sha256(): String {
        val d = MessageDigest.getInstance("SHA-256")
        inputStream().use { i -> val buf = ByteArray(1 shl 16); while (true) { val n = i.read(buf); if (n < 0) break; d.update(buf, 0, n) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}

@Serializable
private class Asset(val name: String, val size: Long, val digest: String? = null, @SerialName("browser_download_url") val url: String)

@Serializable
private class Latest(@SerialName("tag_name") val tag: String, val body: String? = null, @SerialName("html_url") val page: String, val assets: List<Asset> = emptyList())

private val json = Json { ignoreUnknownKeys = true }

/** What GitHub answers. Null when the release has no APK. */
fun release(answer: String): Release? {
    val l = json.decodeFromString(Latest.serializer(), answer)
    val a = l.assets.firstOrNull { it.name.endsWith(".apk") } ?: return null
    // The name becomes a file
    return Release(l.tag.removePrefix("v"), changes(l.body.orEmpty()), l.page, ModelFile(a.url, a.name.substringAfterLast('/'), a.size), a.digest?.removePrefix("sha256:"))
}

/** Compares versions number by number, so 2.10 comes after 2.9. */
fun newer(a: String, b: String): Boolean {
    fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val x = parts(a); val y = parts(b)
    return (0 until maxOf(x.size, y.size)).map { (x.getOrNull(it) ?: 0).compareTo(y.getOrNull(it) ?: 0) }.firstOrNull { it != 0 }?.let { it > 0 } ?: false
}

/** The entries of a changelog as plain text, wherever its lines are broken. */
fun changes(markdown: String): List<String> = markdown.lines().fold(emptyList<String>()) { out, line ->
    when {
        line.startsWith("- ") -> out + line.drop(2).trim()
        line.startsWith("  ") && line.isNotBlank() && out.isNotEmpty() -> out.dropLast(1) + "${out.last()} ${line.trim()}"
        else -> out
    }
}.map { it.replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1").replace(Regex("[*`]"), "") }

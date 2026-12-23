package com.redits.ml

import android.content.Context
import android.net.ConnectivityManager
import com.redits.data.Store
import com.redits.work.Jobs
import com.redits.work.Lane
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** [bytes] doubles as the integrity check; urls are pinned to a repository revision. */
class ModelFile(val url: String, val name: String, val bytes: Long)

class Model(val id: String, val label: String, val files: List<ModelFile>, val fft: Int = 0, val bins: Int = 0) {
    val bytes = files.sumOf { it.bytes }
    fun file(name: String) = File(Store.dir("models/$id"), name)
    fun file(part: Int) = file(files[part].name)
}

object Models {
    private const val HF = "https://huggingface.co"
    private const val UVR = "$HF/seanghay/uvr_models/resolve/6f4fc0cfb0717c9033ffed12471a53008f145b20"

    val voice = listOf(
        Model("kim-vocal-2", "Kim Vocal 2", listOf(ModelFile("$UVR/Kim_Vocal_2.onnx", "model.onnx", 66759214)), 7680, 3072),
        Model("mdx-net-9482", "MDX-NET 9482", listOf(ModelFile("$UVR/UVR_MDXNET_9482.onnx", "model.onnx", 29704436)), 6144, 2048),
    )

    /** Whisper exports with cross-attention outputs, needed for word timing. Order: encoder, decoder, (joiner,) tokens. */
    private fun whisper(id: String, label: String, repo: String, size: String, enc: Long, dec: Long) = Model(id, label, listOf(
        ModelFile("$HF/$repo/$size-encoder.int8.onnx", "encoder.onnx", enc),
        ModelFile("$HF/$repo/$size-decoder.int8.onnx", "decoder.onnx", dec),
        ModelFile("$HF/$repo/$size-tokens.txt", "tokens.txt", 816730),
    ))

    private const val PARAKEET = "$HF/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/47ae16ffe8296c615b38407145d645adf5f9e8c0"
    val speech = listOf(
        whisper("whisper-base", "Whisper Base", "clairemcw/sherpa-onnx-whisper-base-attention/resolve/d4a913286986b5d3124ae76eeeb992eb1b679b9b", "base", 29122009, 130804195),
        whisper("whisper-small", "Whisper Small", "clairemcw/sherpa-onnx-whisper-small-attention/resolve/9a896a02c311676d366ebfda3797753df4153fe2", "small", 112445386, 262482583),
        whisper("whisper-turbo", "Whisper Large v3 Turbo", "cohearo/sherpa-onnx-whisper-large-v3-turbo-attention-int8/resolve/2113f27d685916e4963627c86699e3fb1e61470a", "turbo", 674716477, 361152887),
        Model("parakeet-v3", "Parakeet v3", listOf(
            ModelFile("$PARAKEET/encoder.int8.onnx", "encoder.onnx", 653312901),
            ModelFile("$PARAKEET/decoder.int8.onnx", "decoder.onnx", 11845274),
            ModelFile("$PARAKEET/joiner.int8.onnx", "joiner.onnx", 6355277),
            ModelFile("$PARAKEET/tokens.txt", "tokens.txt", 93939),
        )),
    )

    private val _ready = MutableStateFlow<Set<String>>(emptySet())
    val ready: StateFlow<Set<String>> = _ready

    fun find(id: String) = (voice + speech).find { it.id == id }
    fun refresh() { _ready.value = (voice + speech).filter(::complete).map { it.id }.toSet() }
    private fun complete(m: Model) = m.files.all { m.file(it.name).length() == it.bytes }
    fun key(m: Model) = "model:${m.id}"

    fun download(context: Context, m: Model) = Jobs.start(key(m), m.label, Lane.NET) { fetch(context, m, it) }

    fun delete(m: Model) {
        Store.dir("models/${m.id}").deleteRecursively()
        _ready.update { it - m.id }
    }

    suspend fun fetch(context: Context, m: Model, progress: (Float) -> Unit) {
        if (complete(m)) { _ready.update { it + m.id }; return }
        requireNetwork(context)
        var before = 0L
        m.files.forEach { f ->
            fetchFile(f, m.file(f.name)) { progress((before + it).toFloat() / m.bytes) }
            before += f.bytes
        }
        _ready.update { it + m.id }
    }

    private suspend fun fetchFile(f: ModelFile, to: File, progress: (Long) -> Unit) {
        if (to.length() == f.bytes) return
        val part = File(to.path + ".part")
        if (part.length() >= f.bytes) part.delete()
        val c = URL(f.url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        if (part.length() > 0) c.setRequestProperty("Range", "bytes=${part.length()}-")
        try {
            check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
            val resume = c.responseCode == 206
            var done = if (resume) part.length() else 0L
            c.inputStream.use { i ->
                FileOutputStream(part, resume).use { o ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        progress(done)
                    }
                }
            }
        } finally { c.disconnect() }
        if (part.length() != f.bytes) { part.delete(); error("Incomplete download") }
        check(part.renameTo(to)) { "Cannot store ${f.name}" }
    }
}

fun requireNetwork(context: Context) {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    checkNotNull(cm.activeNetwork) { "No connection" }
    check(!Store.settings.value.wifiOnly || !cm.isActiveNetworkMetered) { "Waiting for Wi-Fi" }
}

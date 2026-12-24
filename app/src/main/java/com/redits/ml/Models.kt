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
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** [bytes] doubles as the integrity check; Hugging Face urls are pinned to a repository revision. */
class ModelFile(val url: String, val name: String, val bytes: Long)

enum class Kind { WHISPER, TDT, CTC, MDX, SPLEETER }

/**
 * [archive] is a tar.bz2 that holds [files]. MDX models carry the values UVR uses for them:
 * FFT size, frequency bins, volume compensation, and whether they output the music instead of the voice.
 * [lagMs] is how late a speech model reports words, as a median against the MFA forced aligner.
 */
class Model(
    val id: String, val label: String, val kind: Kind, val files: List<ModelFile>, private val archive: ModelFile? = null,
    val fft: Int = 0, val bins: Int = 0, val gain: Float = 1f, val music: Boolean = false, val lagMs: Int = 0,
) {
    val downloads = archive?.let(::listOf) ?: files
    val bytes = downloads.sumOf { it.bytes }
    fun file(name: String) = File(Store.dir("models/$id"), name)
    fun file(part: Int) = file(files[part].name)
}

/** Lists run from the lightest to the heaviest. */
object Models {
    private const val HF = "https://huggingface.co"
    private const val SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"

    private fun mdx(id: String, label: String, file: String, bytes: Long, fft: Int, bins: Int, gain: Float, music: Boolean = false, base: String = "$HF/seanghay/uvr_models/resolve/6f4fc0cfb0717c9033ffed12471a53008f145b20") =
        Model(id, label, Kind.MDX, listOf(ModelFile("$base/$file", "model.onnx", bytes)), null, fft, bins, gain, music)

    private const val SPLEETER = "$HF/csukuangfj/sherpa-onnx-spleeter-2stems-fp16/resolve/93ba771920ade509f8cbd6825b1a90856c797e08"
    val voice = listOf(
        Model("spleeter", "Spleeter", Kind.SPLEETER, listOf(ModelFile("$SPLEETER/vocals.fp16.onnx", "vocals.onnx", 19681017), ModelFile("$SPLEETER/accompaniment.fp16.onnx", "music.onnx", 19681024)), fft = 4096, bins = 1024),
        mdx("mdx-net-9703", "MDX-NET 9703", "UVR_MDXNET_1_9703.onnx", 29704436, 6144, 2048, 1.03f),
        mdx("mdx-net-9482", "MDX-NET 9482", "UVR_MDXNET_9482.onnx", 29704436, 6144, 2048, 1.035f),
        mdx("mdx-net-kara", "MDX-NET Karaoke", "UVR_MDXNET_KARA.onnx", 29704436, 6144, 2048, 1.035f),
        mdx("inst-hq-3", "Inst HQ 3", "UVR-MDX-NET-Inst_HQ_3.onnx", 66759214, 6144, 3072, 1.022f, music = true),
        mdx("voc-ft", "Voc FT", "UVR-MDX-NET-Voc_FT.onnx", 66762490, 7680, 3072, 1.021f, base = "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models"),
        mdx("kim-vocal-2", "Kim Vocal 2", "Kim_Vocal_2.onnx", 66759214, 7680, 3072, 1.009f),
    )

    /** Whisper exports with cross-attention outputs, needed for word timing. Order: encoder, decoder, tokens. */
    private fun whisper(id: String, label: String, repo: String, size: String, enc: Long, dec: Long, lagMs: Int) = Model(id, label, Kind.WHISPER, listOf(
        ModelFile("$HF/$repo/$size-encoder.int8.onnx", "encoder.onnx", enc),
        ModelFile("$HF/$repo/$size-decoder.int8.onnx", "decoder.onnx", dec),
        ModelFile("$HF/$repo/$size-tokens.txt", "tokens.txt", 816730),
    ), lagMs = lagMs)

    private fun ctc(id: String, label: String, name: String, packed: Long, model: Long, tokens: Long, lagMs: Int) = Model(
        id, label, Kind.CTC, listOf(ModelFile("", "model.int8.onnx", model), ModelFile("", "tokens.txt", tokens)), ModelFile("$SHERPA/$name.tar.bz2", "model.tar.bz2", packed), lagMs = lagMs,
    )

    private const val PARAKEET = "$HF/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/47ae16ffe8296c615b38407145d645adf5f9e8c0"
    val speech = listOf(
        ctc("fastconformer-110m", "FastConformer 110M", "sherpa-onnx-nemo-fast-conformer-ctc-be-de-en-es-fr-hr-it-pl-ru-uk-20k-int8", 102261698, 132445134, 24057, 75),
        whisper("whisper-tiny", "Whisper Tiny", "clairemcw/sherpa-onnx-whisper-tiny-attention/resolve/c592e68e4eae6ebe0c838a9a89e9e95c048ada63", "tiny", 12938775, 89944699, 60),
        ctc("parakeet-110m-en", "Parakeet 110M English", "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8", 104337827, 131652171, 9953, 95),
        whisper("whisper-base", "Whisper Base", "clairemcw/sherpa-onnx-whisper-base-attention/resolve/d4a913286986b5d3124ae76eeeb992eb1b679b9b", "base", 29122009, 130804195, -50),
        whisper("whisper-small", "Whisper Small", "clairemcw/sherpa-onnx-whisper-small-attention/resolve/9a896a02c311676d366ebfda3797753df4153fe2", "small", 112445386, 262482583, -60),
        Model("parakeet-v3", "Parakeet v3", Kind.TDT, listOf(
            ModelFile("$PARAKEET/encoder.int8.onnx", "encoder.onnx", 653312901),
            ModelFile("$PARAKEET/decoder.int8.onnx", "decoder.onnx", 11845274),
            ModelFile("$PARAKEET/joiner.int8.onnx", "joiner.onnx", 6355277),
            ModelFile("$PARAKEET/tokens.txt", "tokens.txt", 93939),
        )),
        whisper("whisper-turbo", "Whisper Large v3 Turbo", "cohearo/sherpa-onnx-whisper-large-v3-turbo-attention-int8/resolve/2113f27d685916e4963627c86699e3fb1e61470a", "turbo", 674716477, 361152887, -35),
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

    /** Also takes unfinished downloads. */
    fun deleteAll() {
        Store.dir("models").deleteRecursively()
        _ready.value = emptySet()
    }

    suspend fun fetch(context: Context, m: Model, progress: (Float) -> Unit) {
        if (complete(m)) { _ready.update { it + m.id }; return }
        requireNetwork(context)
        var before = 0L
        m.downloads.forEach { f ->
            fetchFile(f, m.file(f.name)) { progress((before + it).toFloat() / m.bytes) }
            before += f.bytes
        }
        if (m.downloads !== m.files) m.file(m.downloads[0].name).let { packed ->
            unpack(packed, m.files) { m.file(it) }
            packed.delete()
        }
        check(complete(m)) { "Incomplete model" }
        _ready.update { it + m.id }
    }

    /** Goes on where an earlier try stopped. */
    suspend fun fetchFile(f: ModelFile, to: File, progress: (Long) -> Unit) {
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

/** Takes the wanted files out of a tar.bz2, whatever folder they are in. */
suspend fun unpack(archive: File, wanted: List<ModelFile>, to: (String) -> File) {
    TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(1 shl 16))).use { tar ->
        while (true) {
            val e = tar.nextTarEntry ?: break
            val f = wanted.find { it.name == e.name.substringAfterLast('/') && it.bytes == e.size } ?: continue
            to(f.name).outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = tar.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                }
            }
        }
    }
}

fun requireNetwork(context: Context) {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    checkNotNull(cm.activeNetwork) { "No connection" }
    check(!Store.settings.value.wifiOnly || !cm.isActiveNetworkMetered) { "Waiting for Wi-Fi" }
}

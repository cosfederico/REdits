package com.redits.ml

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.redits.audio.Mixer
import com.redits.audio.Pcm
import com.redits.audio.RATE
import com.redits.audio.Resampler
import com.redits.audio.usToFrames
import com.redits.data.Store
import com.redits.model.Project
import com.redits.model.Word
import com.redits.model.longest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10

/** WhisperX-style pipeline: voice activity cuts the audio, a recogniser writes it, attention alignment times each word. */
object Transcriber {
    private const val HZ = 16_000

    suspend fun run(context: Context, p: Project, model: Model, language: String, threads: Int, progress: (Float) -> Unit): List<Word> {
        val audio = listen(p)
        val spans = speech(context, audio)
        if (spans.isEmpty()) return emptyList()
        val asr = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
            whisper = if (model.kind == Kind.WHISPER) OfflineWhisperModelConfig(model.file(0).path, model.file(1).path, language, enableTokenTimestamps = true) else OfflineWhisperModelConfig(),
            transducer = if (model.kind == Kind.TDT) OfflineTransducerModelConfig(model.file(0).path, model.file(1).path, model.file(2).path) else OfflineTransducerModelConfig(),
            nemo = if (model.kind == Kind.CTC) OfflineNemoEncDecCtcModelConfig(model.file(0).path) else OfflineNemoEncDecCtcModelConfig(),
            tokens = model.file(model.files.lastIndex).path,
            modelType = when (model.kind) { Kind.WHISPER -> "whisper"; Kind.TDT -> "nemo_transducer"; else -> "nemo_ctc" },
            numThreads = threads,
        )))
        try {
            val words = spans.flatMapIndexed { i, (from, to) ->
                currentCoroutineContext().ensureActive()
                progress(i.toFloat() / spans.size)
                val s = asr.createStream()
                try {
                    s.acceptWaveform(audio.copyOfRange(from, to), HZ)
                    asr.decode(s)
                    val r = asr.getResult(s)
                    wordsOf(r.text, r.tokens.asList(), r.timestamps.asList(), r.durations.asList(), from * 1_000_000L / HZ, to * 1_000_000L / HZ, model.lagMs * 1000L)
                } finally { s.release() }
            }
            return startOnSound(words.filter { isSpoken(it.text) }, audio, HZ)
        } finally { asr.release() }
    }

    /** The project's mix as 16 kHz mono. */
    private fun listen(p: Project): FloatArray {
        val tmp = java.io.File.createTempFile("mix", ".pcm")
        try {
            val mixer = Mixer(Store::isolated, Store::pcm)
            val total = usToFrames(p.durationUs)
            val n = 1 shl 14
            val buf = FloatArray(n * 2)
            val bytes = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
            tmp.outputStream().use { o ->
                for (f in 0 until total step n.toLong()) {
                    mixer.mix(p, f, n, buf)
                    bytes.clear()
                    for (v in buf) bytes.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                    o.write(bytes.array())
                }
            }
            val pcm = Pcm(tmp)
            val r = Resampler(RATE, HZ)
            val out = FloatArray(r.outFrames(total).toInt())
            var at = 0
            while (at < out.size) {
                val c = minOf(n, out.size - at)
                r.read(pcm.data, pcm.frames, at.toLong(), c, buf)
                for (i in 0 until c) out[at + i] = (buf[i * 2] + buf[i * 2 + 1]) / 2
                at += c
            }
            return out
        } finally { tmp.delete() }
    }

    /** Speech ranges joined into chunks of at most 28 s, the window Whisper works in. */
    private fun speech(context: Context, audio: FloatArray): List<Pair<Int, Int>> {
        val vad = Vad(context.assets, VadModelConfig(SileroVadModelConfig("silero_vad.onnx", threshold = 0.4f, minSilenceDuration = 0.3f, minSpeechDuration = 0.15f, maxSpeechDuration = 20f), sampleRate = HZ))
        val found = mutableListOf<Pair<Int, Int>>()
        fun take() { while (!vad.empty()) { val s = vad.front(); found += s.start.toInt() to s.start.toInt() + s.samples.size; vad.pop() } }
        try {
            for (i in 0..audio.size - 512 step 512) { vad.acceptWaveform(audio.copyOfRange(i, i + 512)); take() }
            vad.flush(); take()
        } finally { vad.release() }
        return joinSpans(found.map { (a, b) -> maxOf(0, a - HZ / 5) to minOf(audio.size, b + HZ / 5) }, 28 * HZ, HZ)
    }
}

/** Whisper also writes down that there is music, as notes or as [Music]. */
fun isSpoken(word: String) = word.any { it !in "♪♫♬" } && !(word.startsWith("[") && word.trimEnd('.', ',').endsWith("]"))

/** A word reported during silence starts where the sound does, if that is within 0.4 s. */
fun startOnSound(words: List<Word>, audio: FloatArray, hz: Int): List<Word> {
    val step = hz / 100
    val level = FloatArray(audio.size / step) { k ->
        var e = 0f
        for (i in k * step until (k + 1) * step) e += audio[i] * audio[i]
        10 * log10(e / step + 1e-10f)
    }
    if (level.isEmpty()) return words
    val sorted = level.sortedArray()
    val quiet = sorted[sorted.size / 10]
    val loud = quiet + (sorted[(sorted.size - 1) * 95 / 100] - quiet) * 0.35f
    return words.mapIndexed { i, w ->
        val k = (w.startUs / 10_000).toInt()
        val on = (k..k + 40).firstOrNull { it in level.indices && level[it] > loud } ?: return@mapIndexed w
        val us = on * 10_000L
        val limit = minOf(w.endUs, words.getOrNull(i + 1)?.startUs ?: Long.MAX_VALUE) - 30_000
        if (on > k && us < limit) w.copy(startUs = us) else w
    }
}

/** Joins neighbours up to [max] long. A hole above [gap] keeps them apart: models stretch words over silence they are given. */
fun joinSpans(spans: List<Pair<Int, Int>>, max: Int, gap: Int = Int.MAX_VALUE): List<Pair<Int, Int>> = buildList {
    spans.forEach { s ->
        val l = lastOrNull()
        if (l != null && s.second - l.first <= max && s.first - l.second <= gap) this[lastIndex] = l.first to s.second else add(s)
    }
}

/** Groups recogniser tokens into words. A token that starts with a space starts a word. */
fun wordsOf(text: String, tokens: List<String>, starts: List<Float>, durations: List<Float>, offsetUs: Long, endUs: Long, lagUs: Long = 0): List<Word> {
    val n = minOf(tokens.size, starts.size)
    val plain = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (plain.isEmpty()) return emptyList()
    fun at(i: Int) = (offsetUs + (starts[i] * 1_000_000).toLong() - lagUs).coerceIn(offsetUs, endUs)
    class Group(var text: String, val first: Int) { var stop = -1 }
    val groups = mutableListOf<Group>()
    for (i in 0 until n) {
        val t = tokens[i].replace('▁', ' ')
        if (t.isBlank()) continue
        if (groups.isEmpty() || t.startsWith(" ")) groups += Group(t.trim(), i)
        else groups.last().let { g ->
            // Trailing punctuation begins where the word stops sounding
            if (g.stop < 0 && t.none(Char::isLetterOrDigit)) g.stop = i
            g.text += t
        }
    }
    if (groups.isEmpty()) {
        val step = (endUs - offsetUs) / plain.size
        return plain.mapIndexed { i, w -> Word(text = w, startUs = offsetUs + step * i, endUs = offsetUs + step * (i + 1)) }
    }
    // Tokens can split a letter into raw bytes, the full text cannot
    val names = if (plain.size == groups.size) plain else groups.map { it.text }
    return groups.mapIndexed { k, g ->
        val next = groups.getOrNull(k + 1)?.let { at(it.first) } ?: endUs
        val start = at(g.first)
        val lastToken = (groups.getOrNull(k + 1)?.first ?: n) - 1
        val end = when {
            durations.size >= n -> at(lastToken) + (durations[lastToken] * 1_000_000).toLong()
            g.stop >= 0 -> at(g.stop)
            // No end known: a pause after the word must not count as part of it
            else -> minOf(next, start + 250_000 + 60_000L * g.text.length)
        }.coerceAtMost(minOf(next, longest(start, g.text)))
        Word(text = names[k], startUs = start, endUs = end.coerceIn(minOf(start + 60_000, maxOf(next, start + 1)), maxOf(next, start + 60_000)))
    }
}

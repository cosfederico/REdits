package com.redits.music

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.redits.model.Song
import com.redits.work.Jobs

const val PREVIEW_MS = 30_000

/** Where a preview starts so that it covers the middle of the song. */
fun previewStart(lengthMs: Int) = ((lengthMs - PREVIEW_MS) / 2).coerceAtLeast(0)

/** Plays one library or catalogue song at a time, whole or as a preview. Main thread only. */
object SongPlayer {
    /** [file] is set for downloaded songs, the only ones that can play in full. */
    class Now(val song: Song, val file: String?, val preview: Boolean)

    var now by mutableStateOf<Now?>(null); private set
    var playing by mutableStateOf(false); private set
    /** Both in milliseconds and relative to the part being played. */
    var position by mutableIntStateOf(0); private set
    var length by mutableIntStateOf(0); private set

    private lateinit var audio: AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sound).setOnAudioFocusChangeListener({ if (it < 0) pause() }, main).build()
    private var player: MediaPlayer? = null
    private var ready by mutableStateOf(false)
    /** A catalogue preview is still on its way from the network. */
    val fetching get() = now?.let { it.preview && it.file == null } == true && !ready
    private var from = 0

    fun init(context: Context) { audio = context.getSystemService(AudioManager::class.java) }

    /** Plays the middle of a downloaded [file], or the catalogue's own 30 s sample. */
    fun preview(s: Song, file: String?) = if (now?.song?.trackId == s.trackId) toggle() else open(Now(s, file, true))

    fun full(s: Song, file: String) = if (now?.let { it.song.trackId == s.trackId && !it.preview } == true) toggle() else open(Now(s, file, false))

    fun toggle() = if (playing) pause() else resume()

    fun pause() {
        playing = false
        if (ready) player?.pause()
        main.removeCallbacks(tick)
        audio.abandonAudioFocusRequest(focus)
    }

    private fun resume() {
        if (player == null || audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        playing = true
        if (ready) { player?.start(); main.post(tick) }
    }

    fun seek(ms: Int) {
        if (!ready) return
        position = ms.coerceIn(0, length)
        player?.seekTo(from + position)
    }

    fun stop() {
        if (now == null) return
        pause()
        now = null
        ready = false
        player?.release()
        player = null
    }

    private fun open(n: Now) {
        stop()
        now = n
        position = 0; from = 0
        length = if (n.preview) PREVIEW_MS else n.song.durationMs.toInt()
        val p = MediaPlayer()
        player = p
        p.setAudioAttributes(sound)
        p.setOnPreparedListener {
            ready = true
            if (n.preview && n.file != null) from = previewStart(p.duration)
            length = if (n.preview) minOf(PREVIEW_MS, p.duration - from) else p.duration
            if (from > 0) p.seekTo(from) else begin()
        }
        p.setOnSeekCompleteListener { begin() }
        p.setOnCompletionListener { end() }
        p.setOnErrorListener { _, _, _ -> stop(); Jobs.fail("Cannot play ${n.song.title}"); true }
        try { p.setDataSource(n.file ?: n.song.previewUrl); p.prepareAsync() } catch (e: Exception) { stop(); Jobs.fail("Cannot play ${n.song.title}"); return }
        resume()
    }

    private fun begin() { if (playing) { player?.start(); main.removeCallbacks(tick); main.post(tick) } }

    /** Previews go away when done, full songs wait at their start. */
    private fun end() { if (now?.preview == true) stop() else { pause(); seek(0) } }

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            position = (p.currentPosition - from).coerceIn(0, length)
            if (now?.preview == true && position >= length) end() else main.postDelayed(this, 200)
        }
    }
}

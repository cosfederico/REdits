package com.redits.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

fun newId(): String = UUID.randomUUID().toString().take(12)

/** All times are microseconds. They are only rounded to frames when editing or rendering, so changing fps never drifts. */
@Serializable
data class Project(
    val id: String = newId(),
    val name: String,
    val width: Int = 1080,
    val height: Int = 1920,
    val fps: Double = 30.0,
    val createdAt: Long = System.currentTimeMillis(),
    val modifiedAt: Long = createdAt,
    val clips: List<Clip> = emptyList(),
    val audio: List<AudioClip> = emptyList(),
    val captions: CaptionTrack = CaptionTrack(),
    /** Back to front. */
    val texts: List<TextLayer> = emptyList(),
    val snap: SnapTo = SnapTo(),
    /** Mutes the whole video row; what each clip has set itself stays. */
    val videoMuted: Boolean = false,
    /** Black instead of the video row, which can still be heard. */
    val videoHidden: Boolean = false,
    /** Kept apart from the others on the start screen. */
    val archived: Boolean = false,
    /** All clips of the main video share one look. */
    val videoSync: Boolean = false,
    /** Further video tracks, back to front. */
    val overlays: List<VideoTrack> = emptyList(),
    /** The clips of the main video lie where their [Clip.startUs] says. Before 3.0 they always followed one another; [upgraded] places those. */
    val loose: Boolean = false,
    val frame: VideoFrame = VideoFrame(),
    /** Moments of the timeline itself, in order. */
    val marks: List<Mark> = emptyList(),
) {
    /** End of the main video. */
    val clipsUs: Long get() = clips.maxOfOrNull { it.endUs } ?: 0

    /** End of everything that can be heard. */
    val soundUs: Long get() = maxOf(clipsUs, audio.maxOfOrNull { it.endUs } ?: 0, overlays.maxOfOrNull { t -> t.clips.maxOfOrNull { it.endUs } ?: 0 } ?: 0)

    /** Whatever ends last decides the length: past the video, music, captions and texts go on over black. */
    val durationUs: Long get() = maxOf(soundUs, captions.items.maxOfOrNull { it.endUs } ?: 0, texts.maxOfOrNull { it.endUs } ?: 0)

    fun frameToUs(frame: Long): Long = (frame * 1_000_000.0 / fps).roundToLong()

    /** Frame on screen at [us]. The 1 µs tolerance absorbs rounding in [frameToUs]. */
    fun frameAt(us: Long): Long = ((us + 1) * fps / 1_000_000.0).toLong()

    /** Middle of the frame on screen at [us]. Elements are judged there, so each starts on the frame nearest to its time. */
    fun sample(us: Long): Long = frameToUs(frameAt(us)) + frameUs / 2

    fun toFrame(us: Long): Long = frameToUs((us * fps / 1_000_000.0).roundToLong())
    val frameUs: Long get() = frameToUs(1)
    val frameCount: Long get() = (durationUs * fps / 1_000_000.0).roundToLong().coerceAtLeast(1)

    fun mediaIds(): Set<String> = allClips.flatMap { c -> c.masks.mapNotNull { m -> m.matte?.takeIf { it.from == MatteFrom.MEDIA }?.mediaId } + c.mediaId }.toSet() + audio.map { it.mediaId }
}

/** A moment the user marked. It belongs to no item and nothing but the user moves it. */
@Serializable
data class Mark(val id: String = newId(), val us: Long, val name: String = "")

@Serializable
data class SnapTo(val on: Boolean = true, val cuts: Boolean = true, val scenes: Boolean = true, val beats: Boolean = true)

@Serializable
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

@Serializable
data class Adjust(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    /** Unsharp mask: amount 1 = 100 %, radius in pixels of a 1080 px wide frame, threshold in 0..255 levels. */
    val sharpness: Float = 0f,
    val radius: Float = 1.5f,
    val threshold: Float = 0f,
    val detail: Float = 0f,
)

/** What is heard of a recording: everything, its isolated voice, or what is left without the voice. */
enum class Part { ALL, VOICE, REST }

const val OFF_DB = -60f

interface Sound {
    val id: String
    val mediaId: String
    val inUs: Long
    val outUs: Long
    val gainDb: Float
    val muted: Boolean
    /** Only set by versions before 2.2; [stem] took over. */
    val voiceOnly: Boolean
    val stem: Part
    val fadeInUs: Long
    val fadeOutUs: Long
    /** 1 plays as recorded. Pitch goes with it, as on a record player, unless [keepPitch] is set. */
    val speed: Float get() = 1f
    val keepPitch: Boolean get() = false
    val part: Part get() = if (voiceOnly) Part.VOICE else stem
    /** Levels of the voice and of the rest, on top of [gainDb]. [OFF_DB] is silent. */
    val voiceDb: Float get() = 0f
    val restDb: Float get() = 0f
    /** Those two with what [part] leaves out. */
    val voiceLevel: Float get() = if (part == Part.REST) OFF_DB else voiceDb
    val restLevel: Float get() = if (part == Part.VOICE) OFF_DB else restDb
    /** Whether the sound is needed in two parts. */
    val split: Boolean get() = part != Part.ALL || voiceDb != 0f || restDb != 0f || VOICE in keys || REST in keys
    val keys: Map<String, List<Key>>
    val durationUs: Long get() = outUs - inUs
}

/** Something with a place on the timeline. */
interface Timed {
    val startUs: Long
    val endUs: Long
    val span: Span get() = Span(startUs, endUs)
}

/** Where on the timeline the first moment of the file would be. */
val <T> T.zeroUs: Long where T : Sound, T : Timed get() = startUs - inUs

@Serializable
data class Clip(
    override val id: String = newId(),
    override val mediaId: String,
    override val inUs: Long,
    override val outUs: Long,
    override val gainDb: Float = 0f,
    override val muted: Boolean = false,
    override val voiceOnly: Boolean = false,
    override val fadeInUs: Long = 0,
    override val fadeOutUs: Long = 0,
    val crop: Crop = Crop(),
    val fill: Boolean = false,
    val scale: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0f,
    val rotation: Float = 0f,
    val adjust: Adjust = Adjust(),
    val opacity: Float = 1f,
    val blend: Blend = Blend.NORMAL,
    override val startUs: Long = 0,
    override val stem: Part = Part.ALL,
    override val voiceDb: Float = 0f,
    override val restDb: Float = 0f,
    /** Each works on what the ones before it left. */
    val masks: List<Mask> = emptyList(),
    /** In the time of the file, so they stay on the footage when an end is trimmed. */
    override val keys: Map<String, List<Key>> = emptyMap(),
    val move: Move? = null,
    /** Transitions at the start and the end of the clip on its own. */
    val enter: Transition? = null,
    val leave: Transition? = null,
    /** Transition from the clip before, for as long as that one touches it. Then it takes the place of the other two there. */
    val join: Transition? = null,
) : Sound, Keyed<Clip> {
    override val endUs: Long get() = startUs + durationUs
    override val originUs: Long get() = startUs - inUs
    override val dials: List<Dial<Clip>> get() = allDials
    override fun with(keys: Map<String, List<Key>>) = copy(keys = keys)
}

enum class MarkerMode { OFF, PEAKS, BEATS }

@Serializable
data class AudioClip(
    override val id: String = newId(),
    override val mediaId: String,
    override val startUs: Long,
    override val inUs: Long,
    override val outUs: Long,
    override val gainDb: Float = 0f,
    override val muted: Boolean = false,
    override val voiceOnly: Boolean = false,
    override val fadeInUs: Long = 0,
    override val fadeOutUs: Long = 0,
    val markers: MarkerMode = MarkerMode.PEAKS,
    /** 0 keeps only the strongest transients, 1 keeps all of them. */
    // Saved projects leave this out when it is 0.5, so new songs get their value from the settings instead
    val sensitivity: Float = 0.5f,
    /** [inUs] and [outUs] count played time: at half speed, second 10 of the file is at 20. So everything on the timeline fits as it is. */
    override val speed: Float = 1f,
    /** Highest lane it may take, so that a copy stays in the one of its original. */
    val row: Int = 0,
    override val stem: Part = Part.ALL,
    override val voiceDb: Float = 0f,
    override val restDb: Float = 0f,
    override val keepPitch: Boolean = false,
    /** Peaks and beats are those of the music without its voice, once that is isolated. */
    val musicOnly: Boolean = false,
    /** In played time, like [inUs]. */
    override val keys: Map<String, List<Key>> = emptyMap(),
) : Sound, Keyed<AudioClip> {
    override val endUs: Long get() = startUs + durationUs
    override val originUs: Long get() = startUs - inUs
    override val dials: List<Dial<AudioClip>> get() = songDials
    override fun with(keys: Map<String, List<Key>>) = copy(keys = keys)
}

enum class Reveal { ALL, WORD, FADE, CUT, ACCUMULATE }

@Serializable
data class Shadow(
    val on: Boolean = false,
    val color: Int = 0xFF000000.toInt(),
    val opacity: Float = 0.7f,
    val blur: Float = 14f,
    val spread: Float = 0f,
    val dx: Float = 0f,
    val dy: Float = 6f,
)

@Serializable
data class Outline(val on: Boolean = false, val color: Int = 0xFF000000.toInt(), val width: Float = 8f)

/** From the text color to [color]. 0 degrees runs left to right, 90 top to bottom. */
@Serializable
data class Gradient(val on: Boolean = false, val color: Int = 0xFFFF3D9A.toInt(), val angle: Float = 90f)

/** Filled shape behind the text: one box, or one per line with [lines]. */
@Serializable
data class Backdrop(
    val on: Boolean = false,
    val color: Int = 0xFF000000.toInt(),
    val opacity: Float = 0.7f,
    val pad: Float = 18f,
    val radius: Float = 18f,
    val lines: Boolean = false,
)

/** How a text fills its area: as it comes, lines stretched to both edges, or every line as large as the area allows. */
enum class TextFit { NONE, JUSTIFY, DYNAMIC }

/** How capitals are shown. [SENTENCE] starts a phrase, and every sentence in it, with one. */
enum class Letters { AS_TYPED, UPPER, LOWER, SENTENCE }

/** [FULL] stretches the last line of a justified text too. */
enum class Align { LEFT, CENTER, RIGHT, FULL }

enum class Blend { NORMAL, MULTIPLY, SCREEN, OVERLAY, SOFT_LIGHT, ADD, DARKEN, LIGHTEN, DIFFERENCE }

/** How a text comes in or goes away. Directions say where it moves to. */
enum class Motion { NONE, FADE, UP, DOWN, LEFT, RIGHT, GROW, SHRINK, SPIN }

/** What a text keeps doing while it is there. */
enum class Idle { NONE, PULSE, FLOAT, SWING, SPIN }

/** Lengths are pixels of a canvas whose short side is 1080. Positions are fractions of the canvas. */
@Serializable
data class CaptionStyle(
    val font: String = "TikTokSans",
    val weight: Int = 700,
    val size: Float = 72f,
    val color: Int = 0xFFFFFFFF.toInt(),
    /** Only set by versions before 2.0; [letters] took over. */
    val uppercase: Boolean = false,
    val wordSpacing: Float = 0f,
    val letterSpacing: Float = 0f,
    val lineHeight: Float = 1.1f,
    val maxLines: Int = 2,
    val width: Float = 0.84f,
    val x: Float = 0.5f,
    val y: Float = 0.72f,
    val rotation: Float = 0f,
    val shadow: Shadow = Shadow(),
    val outline: Outline = Outline(),
    val reveal: Reveal = Reveal.CUT,
    val fadeMs: Int = 180,
    val gradient: Gradient = Gradient(),
    val backdrop: Backdrop = Backdrop(),
    val opacity: Float = 1f,
    val blend: Blend = Blend.NORMAL,
    val enter: Motion = Motion.NONE,
    val enterMs: Int = 400,
    val leave: Motion = Motion.NONE,
    val leaveMs: Int = 400,
    val idle: Idle = Idle.NONE,
    val fit: TextFit = TextFit.NONE,
    val align: Align = Align.CENTER,
    /** Height of the area as a fraction of the canvas, like [width]. Only a [fit] has one. */
    val height: Float = 0.25f,
    /** Heavier than [weight], also in fonts that come in one weight only. */
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val letters: Letters = Letters.AS_TYPED,
    val hidePunctuation: Boolean = false,
) {
    val capitals: Letters get() = if (uppercase) Letters.UPPER else letters
}

/** A null style follows the parent: word -> caption -> track. */
@Serializable
data class Word(
    val id: String = newId(),
    val text: String,
    val startUs: Long,
    val endUs: Long,
    val style: CaptionStyle? = null,
    /** Line breaks typed before this word. */
    val breaks: Int = 0,
    /** Highlighted, so it takes the look of [CaptionTrack.lit]. */
    val marked: Boolean = false,
)

@Serializable
data class Caption(
    val id: String = newId(),
    override val startUs: Long,
    override val endUs: Long,
    val words: List<Word>,
    val style: CaptionStyle? = null,
    /** The video it was written from, which takes it along. Null for songs, for what was typed, and before 3.1. */
    val mediaId: String? = null,
) : Timed {
    val text: String get() = words.joinToString(" ") { it.text }
}

/** Look of highlighted words, chosen where the words around them looked like [from]. Only the difference counts. */
@Serializable
data class Highlight(val style: CaptionStyle, val from: CaptionStyle)

private const val YELLOW = 0xFFFFE14A.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

@Serializable
data class CaptionTrack(
    val style: CaptionStyle = CaptionStyle(),
    val syncAll: Boolean = true,
    /** Off lets every caption have its own place and area while the look stays common. */
    val syncArea: Boolean = true,
    val hidden: Boolean = false,
    val items: List<Caption> = emptyList(),
    /** Null until it is changed; then highlighted words only get another color. */
    val highlight: Highlight? = null,
    /** Masks swear words where captions are shown; the text itself stays. */
    val censor: Boolean = false,
) {
    fun styleOf(c: Caption): CaptionStyle = c.style ?: style
    fun styleOf(c: Caption, w: Word): CaptionStyle = w.style ?: around(w, styleOf(c))

    /** Look of highlighted words among others that look like [s]. */
    fun lit(s: CaptionStyle): CaptionStyle = highlight?.let { it.style.follow(it.from, s) }
        ?: s.copy(color = if (s.color == YELLOW) WHITE else YELLOW, gradient = s.gradient.copy(on = false))

    /** Look of a word in a caption that looks like [s], before what the word changes itself. */
    fun around(w: Word, s: CaptionStyle): CaptionStyle = if (w.marked) lit(s) else s
}

@Serializable
data class Template(val id: String = newId(), val name: String, val style: CaptionStyle)

@Serializable
data class Span(val from: Long, val to: Long)

@Serializable
data class Peak(val us: Long, val strength: Float)

/** Per-file facts, shared by every project that uses the file. */
@Serializable
data class Media(
    val id: String,
    val uri: String,
    val name: String,
    val isVideo: Boolean,
    val durationUs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val rotation: Int = 0,
    val hasAudio: Boolean = true,
    val scenes: List<Long>? = null,
    val peaks: List<Peak>? = null,
    val beats: List<Long> = emptyList(),
    /** The same without the voice. Null until a project needs them, and again when more of the voice is isolated. */
    val musicPeaks: List<Peak>? = null,
    val musicBeats: List<Long> = emptyList(),
    /** Set by 1.0.0, which always isolated the whole file. */
    val hasVoice: Boolean = false,
    /** Parts of voice.pcm that hold the isolated voice; the rest is still the original sound. */
    val voiced: List<Span> = emptyList(),
    val song: Song? = null,
    /** Lasts [IMAGE_US], and its clips start in the middle of that. So both ends can be pulled as far as anybody wants. */
    val isImage: Boolean = false,
    /** The file is not where it was. Looked up again whenever the app comes to the front. */
    @Transient val lost: Boolean = false,
) {
    /** Size as displayed, after container rotation. */
    val displayWidth: Int get() = if (rotation % 180 == 0) width else height
    val displayHeight: Int get() = if (rotation % 180 == 0) height else width

    /** A song that was deleted while projects use it: they keep its place, and it can be downloaded again. */
    val deleted: Boolean get() = song != null && !hasAudio

    /** Whether [o] is most likely the same footage, as after downloading it again. */
    fun like(o: Media): Boolean = isImage == o.isImage && isVideo == o.isVideo && abs(durationUs - o.durationUs) <= 1_000_000

    /** Whether everything worked out from [o] holds for this file as well. */
    fun same(o: Media): Boolean = like(o) && durationUs == o.durationUs && width == o.width && height == o.height && rotation == o.rotation && hasAudio == o.hasAudio

    val voice: List<Span> get() = if (hasVoice && voiced.isEmpty()) listOf(Span(0, durationUs)) else voiced
}

const val IMAGE_US = 86_400_000_000L

@Serializable
data class Song(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val artwork: String = "",
    val durationMs: Long = 0,
    val previewUrl: String = "",
    val addedAt: Long = 0,
)

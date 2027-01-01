# How REdits works

One Gradle module, `app`, in Kotlin with Jetpack Compose. The packages under `com.redits`:

| Package | What it does |
| --- | --- |
| `model` | Project data and the timeline logic, as pure functions without Android |
| `audio` | FFT, resampler, transients and beats, loudness, the mixer |
| `engine` | OpenGL renderer, video decoder, images, player, exporter |
| `caption` | Fonts, layout and painting of captions and texts |
| `ml` | Model downloads, voice isolation, speech recognition |
| `music` | Song search, song and video downloads, the preview player |
| `work` | Background jobs, their progress and the foreground service |
| `data` | JSON storage, import, analysis of videos |
| `ui` | Screens; the editor is in `ui/editor` |

## Time

Every position is stored in microseconds and becomes a frame number only when something is drawn. Changing the frame
rate of a project therefore moves nothing. The playhead rests on frame starts, and captions are judged at the middle of
a frame, so each one appears on the frame nearest to its time.

Every clip carries its own start, on the main video as on overlay tracks. The main video is the track at the back, and
`moveTrack` can put another one there. Before 3.0 its clips followed one another and only their order counted, so
`Project.upgraded` lays them out once when an old project is read; the flag `loose` tells the two apart.

A generated caption knows the file it was written from (`Caption.mediaId`, by `Project.speaker`): the video heard there, and none if a
song plays as well. When clips of that file move, `Project.following` shifts the caption by as much. It never cuts or removes one, so
without its footage a caption stays where it is.

`Project.marks` are moments of the timeline itself. They only join the list of things to snap to (`Project.markers`), so no
edit of clips touches them.

A project lasts until its last clip, song or caption ends. Past the video the picture is black.

## Keyframes and transitions

A `Dial` reads and writes one property of a clip, text or song as a list of numbers. Keyframes are lists of such values by the id
of their dial, and `at` gives the item as it is at a moment. The renderer, the preview and the panels all go through it, so
nothing else needs to know about keyframes. `tuned` is the way back: it changes the item at the playhead and sets keyframes for
the properties that have some. The times of clips and songs count from the start of the file, so keyframes stay on the footage
when it is trimmed; those of texts count from the start of the text.

A move is kept as what it is (`Move`) and worked out from the length of the clip, which is how it adapts to trims.

A transition between two clips belongs to the later one and counts only while they touch. Half of it lies on each side of the
cut. In a crossfade both clips run on past the cut, as far as their files go, and are added up in a texture of their own; if they were
drawn over each other, what is behind would show through halfway. The other transitions only change the colors of one clip at a time.

## Picked files

`mediaPicker` lists the apps that answer `GET_CONTENT`, next to the photo picker and the file browser of Android. Those two give
lasting access, other apps usually only until REdits is closed. `Importer.lasting` therefore looks the file up in the gallery, by
its number or by name and size, and uses that address. What is not there, or may not be read, is copied to `files/copies` as a
job. A copy is not a cache: it is deleted with its `Media`.

## Missing files

Videos and images stay where they are on the phone, so they can disappear. `Finder.check` opens each of them when the app comes to
the front and after a download. For one that is gone it looks for a file with the same name and a length within a second, and puts
the new address into the `Media`; clips only know its id, so all of them are back at once. What is still missing gets the flag
`Media.lost`, which is never saved. The renderer then draws a banner instead of the frame, through the same steps as any clip.
Without permission to read the gallery only files the app made itself can be seen, so that is asked for when the user starts a
search. The photo picker hides names; files from there can only be found by their exact length and size, and only in such a search.

The pictures on the start screen are frames from the middle of each project, drawn by the same renderer; when that is a dark scene, the nearest bright one is taken. `Covers` keeps them as
files named after what the project and its media look like, so one is only drawn again after a change.

## Undo

The editor keeps whole projects. `change` compares the one before with the one after and names the difference, so new properties
need a line there. Where the result could mean several things, like a copy, `edit` is given the name.

## Sound

Each file is decoded once to 48 kHz stereo, 16 bit, and memory-mapped from then on. `Mixer` adds up clips and songs
sample by sample with gain and fades. The player, the exporter, the transcriber and the meters all call it.

A song at another speed is read through the same windowed-sinc resampler that converts sample rates, so pitch and speed
change together. With *Preserve pitch* a `Stretcher` reads it instead: windows of 50 ms are laid closer together or further
apart, each moved by up to 15 ms to where its waves continue the last one (WSOLA). The search starts anew every 8 seconds at
fixed places, so any part sounds the same wherever reading begins. Its in and out points count played time, not file time: at half speed, second 10 of the file is at 20.
Trimming, sliding, splitting and fades therefore need no special case. Speeds are whole percents, which puts preview and
export on exactly the same samples.

Loudness follows ITU-R BS.1770: K-weighting, 400 ms blocks, absolute gate at -70 LUFS and relative gate at -10 LU. Auto
level brings every sound to the same loudness. When a peak would pass -1 dBFS on the way, it lowers the common target.

## Picture

`FrameRenderer` draws a project at any time, on screen or into the encoder. It places the clip, applies brightness,
contrast and saturation, then the unsharp mask and local detail, and puts the texts and the caption on top. Overlay tracks come after the main video, back to front. A clip with a filter
or a blend mode is drawn into a picture of its own first. Every track that shows something has a decoder. The radius of the unsharp
mask scales with the output size, so a 480p proof looks like the 4K file.

An image is a file that lasts 24 hours, and its clips start in the middle of it. Trimming, splitting and snapping therefore
need no special case, and both ends can be pulled for 12 hours. The renderer reads it once, at up to 4096 pixels, and keeps it as
a texture with mipmaps.

A deleted song that projects still use keeps its `media.json` with `hasAudio` off, and loses everything else. Its clips stay where
they are and are silent. A new download writes to the same id, so every project has its sound back at once.

A mask is kept as a fraction of the uncropped picture, so it stays on what it covers when the clip is cropped, moved or turned.
Its outline is a list of points, which the preview draws and the shader measures the distance to; the feather is a ramp over that
distance. The masks of a clip are blended into one texture in their order, and only again when the clip changes.

A pattern and a matte are masks too, so order, modes, keyframes and undo are the same for all. Patterns are formulas in one
shader, which also draws the cards in the panel. Their animations are not keyframes: `shownAt` turns speed and time into plain
values before the renderer sees the clip. Time counts from `zeroUs`, in the time of the file, so a split does not restart them.
A matte is a picture drawn first, whose channel becomes the mask: the clip itself without adjustments, a file with a decoder of
its own, or all of another track, which is decoded even when it is hidden. When two tracks use each other, the matte of the
second is left out. Mattes change with every frame and are never kept.

AAC encoders put two packets of silence in front of the sound. The exporter drops them; otherwise the sound would be
43 ms late.

A frame is painted once for the size of the output and kept as a texture. Its lengths are fractions of the short side.

## Texts

A text layer is handed to the painter as a track with one caption, so both share layout, styles and word reveals. Each
one is painted once into a texture. Moving, fading and turning it during an animation only changes the rectangle the
texture is drawn on. The samples in the Style panel call the same `reveal` and `pose` functions as the renderer. Blend modes other than Normal read a copy of the picture so far.

*Fit* tries every number of lines. For each it finds the breaks that make the lines most even, scales every line to the
full width, and keeps the version that covers most of the area.

The style of a word is stored whole. When the style around it changes, `follow` compares the two: properties that were the
same go along, the others stay.

Highlighted words are only marked. The track keeps their look together with the one it was chosen next to, and `lit` puts the
difference on top of whatever a caption looks like. Masking swear words happens in `shown`, like capitals and hidden
punctuation, so the text itself never changes.

## Video downloads

yt-dlp lists the streams, and `qualities` keeps the best one per resolution. H.264 comes first, because phones decode it
fastest. Above 1080p YouTube has only VP9 and AV1, so VP9 goes into WebM together with Opus. Picture and sound that come
apart are joined with `MediaMuxer`, without ffmpeg and without encoding anything again. Encoder silence in front of the
sound is dropped on the way.

Instagram and others also put VP9 into MP4 with AAC. `MediaMuxer` writes VP9 only into WebM, and WebM takes no AAC, so there the
sound is encoded again as Opus. The picture is copied as always.

## Cuts and beats

A scan of each imported video builds the filmstrip and compares every frame with the one before. A cut is a jump that
stands out from its neighbours, which keeps fast motion from counting.

Songs are analysed with spectral flux for transients and with dynamic programming for the beat. Transients keep their
strength, and the sensitivity slider is a threshold on it. With `musicOnly` the isolated voice is subtracted first. Those results are
kept next to the others in the `Media`, and dropped whenever more of the voice is isolated.

## Captions

Songs are heard through their isolated voice, whatever part of them plays (`Project.heard`). The job isolates what is missing of it
before it transcribes, so there is no second job to wait for.

1. Silero VAD finds the speech. Stretches less than a second apart are joined, up to 28 s. Longer silences stay out,
   because models stretch words over silence they are given.
2. The model transcribes each stretch. Whisper gets its word times from cross-attention, FastConformer and Parakeet from
   the frames of their CTC or transducer output.
3. The median delay of the model, measured against the Montreal Forced Aligner, is subtracted (`lagMs` in `Models.kt`).
4. A word that would start in silence moves to where the sound begins, if that is within 0.4 s.
5. Words are grouped into phrases by count, pause, punctuation and the lines the style allows.

A word also keeps an end time. It is never shown; it serves to find pauses.

## Voice isolation

MDX-NET models work on the spectrogram at 44.1 kHz, with the FFT size and the volume compensation UVR uses for each of
them. Spleeter estimates voice and music and splits the spectrum by their ratio. The result is written next to the
original, part by part with short cross-fades, so a longer trim only has to process what is missing.

What is left without the voice is not stored. The mixer adds the original and subtracts the voice, sample by sample. Until
the voice in all of a clip is known, it plays the original. Levels of both parts work the same way: the original at the level of the
rest, plus the voice at the difference. With the pitch kept, windows are lined up by the sound without those levels, so moving a
fader does not shift them.

## Updates

`Updates` asks GitHub for the latest release and compares its version number with the installed one. The APK is downloaded
as a job, compared with the size and the SHA-256 that GitHub gives for it, and handed to Android's installer. Android only
installs it over the app when both carry the same signature.

## Tests

The unit tests cover the timeline, the DSP and the parsing of model output. The device tests export real files and
decode them again to compare flashes and clicks with their expected times, read back rendered texts pixel by pixel, join
downloaded streams and measure their sync, inject touches into the timeline and the preview, and run all voice models and
five speech models.

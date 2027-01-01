<p align="center">
  <img src="docs/images/hero.png" alt="REdits: word-timed captions, music-synced cuts and real loudness metering, on Android." width="100%">
</p>

<p align="center">
  <a href="https://github.com/cosfederico/REdits/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/cosfederico/REdits?style=flat-square&color=8E7BFF"></a>
  <a href="https://github.com/cosfederico/REdits/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/cosfederico/REdits/total?style=flat-square&color=8E7BFF"></a>
  <a href="https://github.com/cosfederico/REdits/stargazers"><img alt="GitHub stars" src="https://img.shields.io/github/stars/cosfederico/REdits?style=flat-square"></a>
  <a href="LICENSE"><img alt="License: GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-blue?style=flat-square"></a>
</p>

<p align="center">
  <img alt="Android 10+" src="https://img.shields.io/badge/-Android%2010%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/-Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white">
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/-Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white">
  <img alt="OpenGL ES 3" src="https://img.shields.io/badge/-OpenGL%20ES%203-5586A4?style=flat-square&logo=opengl&logoColor=white">
  <img alt="ONNX Runtime" src="https://img.shields.io/badge/-ONNX%20Runtime-005CED?style=flat-square&logo=onnx&logoColor=white">
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#under-the-hood">Under the hood</a> ·
  <a href="#get-started">Get started</a> ·
  <a href="#privacy">Privacy</a> ·
  <a href="#troubleshooting">Troubleshooting</a> ·
  <a href="#build-from-source">Build from source</a>
</p>

<div align="center">

<table>
<tr>
<td width="25%" align="center">
  <a href="https://github.com/cosfederico/REdits/releases/latest"><strong>Download</strong></a><br>
  <sub>APK for Android 10 and later</sub>
</td>
<td width="25%" align="center">
  <a href="CHANGELOG.md"><strong>What's new</strong></a><br>
  <sub>Every version, newest first</sub>
</td>
<td width="25%" align="center">
  <a href="docs/ARCHITECTURE.md"><strong>How it works</strong></a><br>
  <sub>Engine, audio, models, tests</sub>
</td>
<td width="25%" align="center">
  <a href="https://github.com/cosfederico/REdits/issues"><strong>Report a problem</strong></a><br>
  <sub>Bugs and ideas</sub>
</td>
</tr>
</table>

</div>

---

REdits is an Android video editor for people who edit for a living. It has what casual apps leave out: a timeline
locked to frames, captions you can retime one word at a time, a proper unsharp mask, loudness in LUFS, and a meter
that tells you when the mix clips.

Speech recognition and voice isolation run on the phone. You pick the model, and your footage is never uploaded.

```text
cut → caption → add music → level → export
```

## Features

<table>
  <tr>
    <td width="33%" valign="top">
      <img src="docs/images/caps.webp" alt="Captions panel with the choice of speech model, language and words per caption" width="100%">
      <h3>Captions write themselves</h3>
      Seven speech models, from 102 MB to 1 GB. Each word gets its own timestamp, phrases break at pauses and at the end
      of a sentence, and a caption leaves the screen when the speaker stops. Lyrics come from the isolated voice of a song.
    </td>
    <td width="33%" valign="top">
      <img src="docs/images/words.webp" alt="Timeline with one marker per word running down over the waveform" width="100%">
      <h3>Every word has a marker</h3>
      When the model is a few frames off, drag the word. Its marker runs down over the waveform, so you can put it on the
      exact spot where the word is spoken.
    </td>
    <td width="33%" valign="top">
      <img src="docs/images/style.webp" alt="Style panel on the Look page, with colours and outline" width="100%">
      <h3>Captions in your style</h3>
      Colour, gradient, outline, shadow and background, on one page. Style the whole track, one caption or a single word,
      and save the look as a template.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/search.webp" alt="Music search with previews, bookmarks and downloads" width="100%">
      <h3>Music without leaving the edit</h3>
      Search the Apple catalogue, listen to a preview, bookmark or download. Downloaded songs get their peaks and beats
      detected, and land on the timeline ready to cut to. Your own audio files work too.
    </td>
    <td valign="top">
      <img src="docs/images/voice.webp" alt="Voice panel with the original sound, voice only, background only, a fader for each and the choice of UVR model" width="100%">
      <h3>Voice out of the music</h3>
      Split a clip into voice and background with the models you know from Ultimate Vocal Remover, Kim Vocal 2 included,
      and play either one or balance them with a fader each. It can process only the part you use.
    </td>
    <td valign="top">
      <img src="docs/images/snap.webp" alt="Snap panel with the search range drawn on the timeline and the message 1 caption snapped" width="100%">
      <h3>Snapping you can see</h3>
      Cuts inside your footage and transients in the song become markers. The playhead, clips and songs catch on them, and
      so do beats inside a song you are moving.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/adjust.webp" alt="Adjust panel with contrast, saturation, sharpness, radius and threshold" width="100%">
      <h3>A real unsharp mask</h3>
      Sharpness has amount, radius and threshold, like the effect in After Effects, plus a separate control for local
      detail. Brightness, contrast and saturation sit next to it.
    </td>
    <td valign="top">
      <img src="docs/images/levels.webp" alt="Levels panel during playback, with the output meter in the red and the clipping light on" width="100%">
      <h3>A meter that shows clipping</h3>
      Left and right output level while you play. If the mix goes over full scale, a red light comes on and stays on until
      you play again, so you can't miss it.
    </td>
    <td valign="top">
      <img src="docs/images/volume.webp" alt="Volume panel with the menu of LUFS targets" width="100%">
      <h3>Loudness in LUFS</h3>
      Set a target for one clip or level the whole project. You see the loudness and the peak you end up with. Auto stops
      1 dB below full scale even if the target asks for more.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/font.webp" alt="Style panel on the Text page, with typefaces shown in their own design" width="100%">
      <h3>24 fonts, plus yours</h3>
      The styles you see on Instagram and TikTok are bundled, and you can import any TTF or OTF. Size, capitals, spacing
      and alignment are on the same page.
    </td>
    <td valign="top">
      <img src="docs/images/activity.webp" alt="Activity list with an export, voice isolation and a download, each with progress and time left" width="100%">
      <h3>Keep editing while it works</h3>
      Exports, downloads, captions and voice isolation run in the background. The bell shows what is running, how far it
      is and how long it still needs.
    </td>
    <td valign="top">
      <img src="docs/images/export.webp" alt="Export sheet with format, resolution, video bitrate and audio bitrate" width="100%">
      <h3>Export on your terms</h3>
      H.264, HEVC and AV1 in MP4, VP9 in WebM, whichever your phone can encode. Up to 4K, with video and audio bitrate
      set by you.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/animate.webp" alt="Style panel on the Animate page, with every reveal playing on a sample text" width="100%">
      <h3>Animations you see first</h3>
      Words can appear all at once, one by one, with a fade, or build up the line. Texts come in, go out and loop. Every
      choice plays on a sample in your font.
    </td>
    <td valign="top">
      <img src="docs/images/overlay.webp" alt="Timeline with an overlay track above the main video, and the overlay clip selected in the preview" width="100%">
      <h3>Videos over videos</h3>
      Add overlay tracks with their own clips, move clips and tracks up and down, each with its size, crop, opacity and blend mode. They snap to the cuts of
      every other track and to the music.
    </td>
    <td valign="top">
      <img src="docs/images/texts.webp" alt="Two texts over the video, one with a gradient and one with a background, each on its own row" width="100%">
      <h3>Texts of their own</h3>
      Put as many as you like over the video, in any order. They share all styles with the captions, each
      has its own place, length and row.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/speed.webp" alt="Speed panel at 0.75 times, with preserve pitch and keep length on" width="100%">
      <h3>Slowed songs</h3>
      Set the speed from 0.5× to 2×. Pitch goes with it, or stays with <em>Preserve pitch</em>. Beats and waveform follow,
      and the song stays where it is on the timeline.
    </td>
    <td valign="top">
      <img src="docs/images/highlight.webp" alt="Style panel on the Highlight page, with one word of the caption in pink" width="100%">
      <h3>Words that stand out</h3>
      Tap words in the list of captions to highlight them. They share one look, with its own font, size and colour. A single
      word can also have a style of its own.
    </td>
    <td valign="top">
      <img src="docs/images/link.webp" alt="Sheet with a pasted link, the video it leads to and a choice of qualities" width="100%">
      <h3>Videos from links</h3>
      Paste a link from YouTube, Instagram, TikTok or another site yt-dlp knows, and pick a quality. The file goes to your
      Downloads folder, and a project if you want one.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/mask.webp" alt="Mask panel with a circle and a star, and the circle with its handles over the picture" width="100%">
      <h3>Masks you can pull</h3>
      Seven shapes with a soft edge, for videos and photos. Resize them in the picture or with sliders. Several can add up, cut
      into each other or intersect, in the order you choose.
    </td>
    <td valign="top">
      <img src="docs/images/photo.webp" alt="A photo between two clips of the main video, and another one selected on an overlay track" width="100%">
      <h3>Photos next to videos</h3>
      Put images on the main video or over it, and pull them as long as you need. Crop, masks, filters and blend modes work
      as they do for videos.
    </td>
    <td valign="top">
      <img src="docs/images/song.webp" alt="Timeline with a deleted song as a grey placeholder, and the Download tool below it" width="100%">
      <h3>Songs you can get back</h3>
      Delete songs to free space without losing your edit. Projects keep their place, cuts and beats, and one tap downloads
      them again.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/keyframes.webp" alt="Timeline with rows of keyframes below the selected clip, and the Animate panel" width="100%">
      <h3>Keyframes for everything</h3>
      Position, scale, colour, masks, volume and more. Every property unfolds into its own row, keyframes snap to cuts and
      beats, and zooms and pans come ready made.
    </td>
    <td valign="top">
      <img src="docs/images/transition.webp" alt="The cut between two clips selected in gold, with the choice of transitions below" width="100%">
      <h3>Transitions on the cut</h3>
      Tap between two clips for a crossfade, a fade to black or white, or a flash. Set how long it takes and where it is soft.
      Single clips can come in and go out too.
    </td>
    <td valign="top">
      <img src="docs/images/frame.webp" alt="Film frame around the picture, with the Frame panel open" width="100%">
      <h3>Frames around the picture</h3>
      Rounded corners, film, black bars, a polaroid or a viewfinder. They are drawn for your format, so corners stay round and
      even in all of them.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <img src="docs/images/pattern.webp" alt="Two videos merged by a twisted sunburst, with the patterns and their animations below" width="100%">
      <h3>Patterns that merge videos</h3>
      Sunbursts, spirals, checkerboards, halftone, clouds and nine more. Set thickness, size and twist, and let them rotate,
      pan, pulse or evolve at your speed.
    </td>
    <td valign="top">
      <img src="docs/images/chroma.webp" alt="The sky of a photo replaced by a video, with the color picked from the picture below" width="100%">
      <h3>Green screens and mattes</h3>
      Tap a colour to remove it, or mask by brightness, red, green or blue. The mask can also come from another photo or video,
      or from a track of the timeline.
    </td>
    <td valign="top">
      <img src="docs/images/markers.webp" alt="Timeline with named markers at the top, the first one selected, and its tools Rename, Previous, Next and Delete" width="100%">
      <h3>Markers on the timeline</h3>
      Mark a moment while you listen, and give it a name. Clips, songs, texts and captions snap to it, and it stays where it is
      whatever you edit.
    </td>
  </tr>
</table>

When a video or an image was deleted or moved, REdits marks its clips and looks for the file by name and length. Once it is back,
for example after downloading it again, every clip made from it works as before. You can also search a folder yourself, or hold a
clip and replace it with something else.

The timeline moves in frames. Buttons step one frame back or forward, trims land on frame boundaries, and the
playhead stays where you left it when you select or resize something. You can change the frame rate of a project at any
time, between 23.976 and 60 fps, and everything keeps its place.

Text can also fit itself to an area. Justify a caption or a text between two edges, or let every line grow until it fills
the area you draw. Pull the area at its sides and the text follows.

The list of captions also finds and replaces words, and masks swear words in six languages while the text itself stays.

REdits has no speed changes for video yet, and transitions do not fade the sound.

## Under the hood

### Captions

Silero VAD finds the speech first. The model you chose transcribes it and reports when each word starts. REdits then
subtracts the delay typical of that model and moves words that would start in silence onto the sound.

| Model | Download | Languages | Median error of word starts |
| --- | ---: | --- | ---: |
| FastConformer 110M | 102 MB | 10, including English, Italian, Spanish, French and German | 41 ms |
| Whisper Tiny | 104 MB | Multilingual | 53 ms |
| Parakeet 110M | 104 MB | English | 41 ms |
| Whisper Base | 161 MB | Multilingual | 47 ms |
| Whisper Small | 376 MB | Multilingual | not measured |
| Parakeet v3 | 672 MB | 25 European languages | 41 ms |
| Whisper Large v3 Turbo | 1.0 GB | Multilingual | not measured |

The errors come from an 11 second English recording, compared with the Montreal Forced Aligner. At 24 fps a frame
lasts 42 ms. Single words can be off by much more (440 ms was the worst), which is why you can drag them.

### Voice isolation

The MDX-NET models run on ONNX Runtime with UVR's own FFT sizes and volume compensation.

| Model | Download | SDR on a test mix |
| --- | ---: | ---: |
| Spleeter | 39 MB | 10.6 dB |
| MDX-NET Karaoke | 30 MB | 14.4 dB |
| MDX-NET 9482 | 30 MB | 15.0 dB |
| MDX-NET 9703 | 30 MB | 16.1 dB |
| Inst HQ 3 | 67 MB | 16.1 dB |
| Voc FT | 67 MB | 16.7 dB |
| Kim Vocal 2 | 67 MB | 16.9 dB |

SDR (signal-to-distortion ratio) compares the isolated voice with the clean recording, and higher is better. This was
a single 11 second mix of speech and music that started at 1.8 dB, so expect other numbers on your material.

### Sound

- All audio is decoded once to 48 kHz stereo. Playback, export, captions and meters read from the same mixer, so you
  export what you heard.
- Loudness is integrated LUFS with gating, as in ITU-R BS.1770. On the test files it matches ffmpeg's `ebur128`. Peaks
  are sample peaks.
- The meter covers -48 to 0 dBFS: green up to -12, amber up to -3, red above.
- Transients come from spectral flux. The sensitivity slider decides how many of them become markers.
  With the voice isolated, they can be found in the music alone.

### Sync

The preview and the export use the same OpenGL renderer, and sound is the clock. The tests export a clip with white
flashes and audio clicks at 24, 29.97, 30 and 60 fps, then check that each flash lands within a frame of its time and
each click within 5 ms.

[How it works](docs/ARCHITECTURE.md) goes through the code.

## Get started

1. Download `REdits-<version>.apk` from the [latest release](https://github.com/cosfederico/REdits/releases/latest) and
   open it on your phone. You need Android 10 or later and a 64-bit ARM processor.
2. Android asks you to allow installs from your browser or file manager. The app isn't on the Play Store, so Play
   Protect may ask as well.
3. Create a project, tap *Media*, and start cutting. Models download the first time you use them.

REdits tells you when there is a new version, shows what changed, and downloads it if you want. You can also install the new
APK over the old one yourself. Your projects stay either way.

> [!IMPORTANT]
> Leave a few GB free. The app takes about 91 MB to download, models between 30 MB and 1 GB each, and decoded audio
> about 11 MB per minute. *Settings → Storage* shows what uses the space and clears it.

> [!WARNING]
> Only download music you have the rights to use. Most songs need a licence before you can publish a video with them,
> and downloading may be against the terms of the site they come from.

## Privacy

There is no account, no ads and no tracking. Your videos and projects stay on the phone. REdits goes online for these
things only:

- song search, charts and previews, from Apple
- song downloads, from YouTube, YouTube Music or SoundCloud, as you choose in Settings
- video downloads, from the site of the link you paste
- models, from Hugging Face and GitHub
- updates of the bundled yt-dlp, from GitHub, which you can turn off
- a look for a new version of REdits, from GitHub, once a day, once a week or never, as you choose in *Settings → About*

REdits asks to see your photos and videos only when you search for a missing one or pick some with another app, and looks at them on the phone.

Some sites only show videos to people who are logged in. REdits then opens the site's own login page. The app keeps the
cookies the site sets, on the phone, and sends them to that site only. *Settings → Music → Log out* removes them.

## Troubleshooting

<details>
<summary><strong>A video asks for a login, or doesn't download</strong></summary>

TikTok and Instagram decide by video and by network whether a visitor has to log in. Tap *Log in*, or try another network.
YouTube doesn't allow logging in from inside an app, so private and age-restricted videos there won't work.
</details>

<details>
<summary><strong>Songs stopped downloading</strong></summary>

YouTube changes often and breaks older versions of yt-dlp. Tap *yt-dlp* in *Settings → Music* to update it, or choose
another source there.
</details>

<details>
<summary><strong>HEVC or AV1 is missing in the export sheet</strong></summary>

REdits offers the formats your phone has an encoder for at the chosen size. Try a lower resolution, or use H.264.
</details>

<details>
<summary><strong>The app doesn't install</strong></summary>

Android needs free space well beyond the size of the APK and refuses the install without it. Phones with a 32-bit
system aren't supported.
</details>

<details>
<summary><strong>A clip turned black</strong></summary>

Videos and photos aren't copied into the app. If you delete or move the original file, the clip has nothing to show.
</details>

## Build from source

You need JDK 17 or later and the Android SDK, platform 37.

```
./gradlew :app:assembleRelease             # app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest   # needs a device; the model tests download about 1.5 GB
```

> [!CAUTION]
> Run the device tests on an emulator or a spare phone. They clear the video cache, and Gradle uninstalls the app
> afterwards, projects included.

Release builds are signed with the debug key of the machine that builds them. Set your own `signingConfig` in
`app/build.gradle.kts` before you distribute a build.

Work goes on `develop`. `master` only gets release merges, tagged `vMAJOR.MINOR.PATCH`.

## License

REdits is free software: you can redistribute it and/or modify it under the terms of the
[GNU General Public License](LICENSE) as published by the Free Software Foundation, version 3 or (at your option) any
later version. It comes without any warranty.

It builds on [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), [ONNX Runtime](https://github.com/microsoft/onnxruntime),
[Silero VAD](https://github.com/snakers4/silero-vad), [yt-dlp](https://github.com/yt-dlp/yt-dlp) through
[youtubedl-android](https://github.com/JunkFood02/youtubedl-android), and models trained by the
[UVR](https://github.com/Anjok07/ultimatevocalremovergui) community. The bundled fonts are under the SIL Open Font
License or Apache 2.0.

<sub>The screenshots show <a href="https://durian.blender.org">Sintel</a>, © Blender Foundation, CC BY 3.0, with
"Strength of the Titans" and "The Ice Giants" by Kevin MacLeod (<a href="https://incompetech.com">incompetech.com</a>),
CC BY 4.0. The test recordings use speech from LibriSpeech and sherpa-onnx's sample files, and "Monkeys Spinning
Monkeys" by Kevin MacLeod, CC BY 4.0.</sub>

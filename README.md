# REdits

Android video editor built around word-timed captions, music-synced cuts and models that run on the phone.

## Build

    ./gradlew :app:assembleDebug      # or assembleRelease
    ./gradlew :app:testDebugUnitTest
    ./gradlew :app:connectedDebugAndroidTest   # needs a device; ModelTest downloads about 1.5 GB

Needs JDK 17+ and Android SDK 37. `minSdk` is 29, ABIs are `arm64-v8a` and `x86_64`. Release builds are signed with the debug key; set your own `signingConfig` before publishing.

## How it works

| Package | Role |
| --- | --- |
| `model` | Project data and pure timeline logic. Times are microseconds and only meet frames when rendering, so changing fps never drifts. |
| `audio` | Everything is decoded once to 48 kHz PCM. One mixer feeds playback, export, captions and meters. Transients, beats, BS.1770 loudness. |
| `engine` | One OpenGL renderer draws both preview and export. Audio is the playback clock. |
| `caption` | Fonts, layout and painting of captions. |
| `ml` | Voice isolation (Spleeter and UVR's MDX-NET models, up to Kim Vocal 2) on ONNX Runtime; speech to text (FastConformer, Whisper, Parakeet) on sherpa-onnx with word times. |
| `music` | Apple Music metadata, audio through yt-dlp, song player. |
| `work` | Background jobs, their results and the foreground service. |

Models are downloaded on first use. Word starts are corrected per model by its median offset from the MFA forced aligner (`lagMs` in `Models.kt`).

## Licences

Bundled fonts are under the SIL Open Font License or Apache 2.0. `youtubedl-android` is GPL-3.0, which applies to any APK you distribute. Only download music you have the rights to use.

## Branches

`develop` holds the work. `master` only gets release merges, tagged `vMAJOR.MINOR.PATCH`.

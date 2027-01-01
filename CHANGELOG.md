# Changelog

Versions follow [semantic versioning](https://semver.org). Every version is on the
[releases page](https://github.com/cosfederico/REdits/releases) with its APK.

## [3.1.0] - 2027-01-02

### Added
- Patterns as masks, which fill the whole picture: sunburst, spiral, concentric rings, stripes, waves, zigzag, checkerboard, dots, halftone,
  honeycomb, triangles, bricks, pixels and clouds. Each has sliders for what it is made of, such as the number of rays,
  thickness, size, twist, position and soft edges, and can vary its parts at random.
- Patterns can rotate, pan, grow, pulse and evolve. Combine as many as you like, each with its own speed, or set keyframes for
  every slider.
- Shapes, patterns and media masks combine: each section adds its own, and shapes lie on top, so a circle set to *Subtract*
  leaves a hole in a pattern.
- Channels as masks: brightness, red, green, blue, opacity, or a color you pick from the picture. The color is removed, like a
  green screen, or kept with *Invert*.
- Other pictures as masks: a photo or video from your phone, or another video track of the timeline, which can be hidden. A
  video that is shorter than the clip starts over.
- *Voice* and *Background* or *Music* have a fader each once a clip or a song is split, in *Voice*, *Volume* and the levels of
  the whole project. *Split* does that without changing what plays, and *Original* puts both back. Both can have
  keyframes.
- Choose the app to pick photos and videos with each time, such as your gallery, Google Photos, a cloud drive or the files of the
  phone. What is only in the cloud, or cannot be read in the gallery, is copied into the app.
- Markers on the timeline. The button beside the timecode marks the playhead, also during playback. Tap a marker to select and
  move it, or hold it to rename or delete it. *Previous* and *Next* go from one to another.
  Everything you drag snaps to them, and no edit moves them.
- *Music only* in *Beats* finds the peaks and beats of a song without its voice, once that is isolated.

### Changed
- *Slide* has no slider any more: pull the clip or song itself. Arrows at its ends and a bright frame show that only its inside moves,
  until you close the panel.
- Fades of the sound show in the timeline: what they take away is darker, above the curve you hear.
- Captions stay when you delete or trim the video below them.
- Captions only move along with the video they were written from, and with no other. Those from before this version, from songs, or typed
  by hand stay where they are. *Captions follow their video* in the settings turns it off.
- Captions from *Music* and *All* are written from the isolated voice of the songs. What is missing is isolated first, in the same
  job. The songs themselves stay as they are.
- Captions leave out the notes and remarks like *[Music]* that Whisper writes for music.
- *Mask* has three sections: shapes, patterns and media. Patterns, animations and channels are shown with the picture of your clip.

## [3.0.0] - 2026-12-30

### Added
- Clips move to other tracks. Hold a clip and pull it up or down, also between the main video and overlays, or above all rows
  for a track of its own. Tracks move the same way: hold a row beside its clips, or use *Forward* and *Backward*.
- Keyframes for clips, texts and songs, under *Animate* and *Keyframes*: position, scale, rotation, opacity, crop, all
  adjustments, masks, volume, and the colors and sizes of texts. Each property has its own row below the selected item, where
  you can pull its keyframes. They snap to cuts, beats and each other, and each can ease in, ease out or both.
- Ready-made moves under *Animate*: zoom in and out, and pan in four directions, with span, speed and duration. They follow the
  length of the clip or end earlier, and can be turned into keyframes.
- Transitions: crossfade, fade to black, fade to white and white flash. Tap the button between two clips, or choose
  *Transition* for the start and the end of a single one.
- *Frame* puts something around the whole picture: rounded corners, film, black bars, a polaroid or a viewfinder. Corners and
  borders look the same in every format.
- Frames, transitions, moves and eases are shown as small previews, with the pictures of your own clips.
- Hold a project in the list to select several, and export, archive or delete them together. A single one can be exported from
  its menu too.
- Missing videos and images are marked in yellow in the timeline, and a banner takes their place in the picture. REdits looks for
  them by itself when it opens and after every download, and takes a file with the same name and length as the lost one. For the
  others it offers to search your gallery or a folder.
- *Replace*, when you hold a clip or a song, puts another file in its place and keeps the look, the animations and the position.
- Undo and redo say for a moment what they changed.
- Hold any icon button to see its name.

### Changed
- Panels and sheets change their size smoothly, and their pages fade into each other.
- Projects show a sharp frame from the middle of the edit, with everything in it, instead of the first video they were made from.
- *Adjust* comes before *Mask*, and *Animate* and *Transition* after *Voice*.
- Clips of the main video can be anywhere, with gaps between them. Trimming or deleting one no longer moves the others; *Close
  gaps* on the track brings them together. Projects made with older versions look as before.

## [2.4.0] - 2026-12-29

### Added
- Images, on the main video and on overlay tracks. *Media* and *Overlay* offer them next to your videos. An image starts with
  3 seconds, which you can change in *Settings*, and both of its ends can be pulled as far as you like.
- *Mask* for videos and images: circle, square, triangle, diamond, hexagon, star and heart, with size, rotation and a soft
  edge. Pull a mask in the player or use the sliders. A clip can have several that add to, cut from or intersect the ones
  before them, and you can invert them and change their order.
- *Archive* in the menu of a project. Archived projects are behind the *Archived* button at the top of the project list.

### Changed
- *Video* is called *Media* now.
- Deleting a song leaves it in your projects as a silent placeholder with its beats and cuts. Tap it and choose *Download* to
  get the song back, or *Find file* for one that came from your phone.

### Fixed
- Some qualities of a video failed with "Failed to add the track to the muxer", for example on Instagram. Those are VP9
  pictures in an MP4, which are now saved as WebM.

## [2.3.0] - 2026-12-24

### Added
- Highlighted words. *Edit* for captions has a *Highlight* side where you tap the words that should stand out. All of them
  share one look, which you change on the new *Highlight* page of *Style*: color, outline, background, font, size and more.
- *Find and replace* for captions.
- *Censor profanity* leaves only the first letter of swear words in captions, in English, Italian, Spanish, French, German
  and Portuguese. The text itself stays, so you can turn it off again.

### Changed
- The pages of *Style* have icons, and the handle to resize the panel sits on the panel itself.

## [2.2.1] - 2026-12-24

### Added
- *Check for updates* in *Settings*, under *About*. REdits also looks by itself once a day, once a week or never. A new
  version opens a window with the first entries of its changelog, and is downloaded and installed from there.
- Credits at the end of the settings.

## [2.2.0] - 2026-12-24

### Added
- *Voice* also plays what is left without the voice: *Music only* for songs, *Background only* for videos. It uses the
  isolation you already have, so nothing runs again.
- *Preserve pitch* for songs. Speed then changes the tempo alone.

### Changed
- *Style* covers the timeline, so the player stays large. Drag the handle above it up for more settings or down for more
  video. The height is remembered.

## [2.1.0] - 2026-12-24

### Added
- Reveals and animations play on a sample of three words, in the font of your text, with their name below. You pick them by
  how they look.

### Changed
- *Style* has four pages in place of twelve. *Text* holds font, size, capitals, alignment, spacing, area and position. *Look*
  holds color, outline, shadow, background and blend mode. *Animate* holds reveal, in, out and loop. *Templates* are a grid.
- All pages of *Style* are equally tall and scroll, so the player and the timeline stay where they are.

## [2.0.0] - 2026-12-24

### Added
- Overlay tracks: more videos over the main one, as many tracks as you like. Clips lie anywhere on their track and have their
  own size, crop, opacity and one of nine blend modes, or share one look with *Sync all*. Moving and trimming them snaps to
  the cuts of all other tracks, the cuts inside the footage and the music.
- Video tracks can be selected. New videos go to the selected track, at the playhead for as long as there is room, or at its
  end.
- *Slide* for videos: another part of the footage in the same place. Captions spoken in it move along.
- Texts independent of the captions. They overlap freely, each on its own row, and can be moved, resized, turned, split,
  duplicated and put in front of or behind each other and the captions.
- For captions and texts: gradients, backgrounds as a box or per line, opacity, nine blend modes, and animations in, out
  and in a loop.
- Text areas. Justify stretches the lines to both edges, Fit scales every line until the text fills the area. The area is
  pulled at its sides in the preview. Captions share one area, or each has its own with *Sync area* off.
- Styles for single words or groups of words: font, size, color, bold, italic, underline, strikethrough, outline, shadow
  and background.
- Capitals as typed, all, none, or at the start of the phrase, and a switch that hides punctuation.
- Video downloads from links to YouTube, Instagram, TikTok and other sites, with a choice of quality, progress, cancel and
  retry. The video is saved in Downloads, and the app offers to make a project of it.
- Speed for songs from 0.5× to 2×, with the pitch going along. The song keeps its place, fades and cuts; beats and
  waveform follow. With *Keep length* off the item gets longer or shorter instead.
- An eye or a speaker left of every row of the timeline, to hide or mute it. Video with sound has both, so you can hide the
  picture and keep the sound, or the other way round.
- Retry for everything that failed, in the activity list.

### Changed
- *Text* is now *Edit Captions* and opens over the whole editor. Every line has buttons for Merge up, Merge down and
  Delete, and Split is at the top. They are no longer among the tools of a selected caption.
- *Add text* adds an independent text. *Add caption* puts a caption of up to two seconds at the playhead, if there is none
  yet, and opens the keyboard. The words you type share its time evenly. It replaces *Add word*.
- Captions snap to markers on both sides of their end, so snapping can also shorten them.
- *Snap* is among the tools of every selected item and snaps that item or its whole track. Texts and songs snap at both
  ends, clips at their end.
- The captions have one menu with Generate, Style, Edit, Add caption, Snap and Delete. It opens from *Captions* or with a tap
  on their track, which then is selected as a whole. Delete removes all of them, after a warning.
- Hold any item of the timeline and let go for a menu with Duplicate and Delete. Copies follow in the same track.
- New videos for the main track always go to its end. They used to go to the cut nearest to the playhead.
- With nothing selected, *Split* cuts everything under the playhead.
- Panels, tools and sheets slide in and out.
- Changing the style of the captions no longer resets words with a style of their own, and styling a chosen word changes
  only that word, also with *Sync all* on.
- The player gets more room while you type or change a style.

### Fixed
- Changing the style of all captions closed the Style panel every time.
- Letters could get lost when typing fast in the caption list.
- With equal words in one caption, deleting one could take the timing of another.

## [1.6.4] - 2026-12-23

### Added
- The word markers of a selected caption run down over the clip and the music, so you can line a word up with the
  waveform where it is spoken.
- GPL-3.0 license, this changelog and a new README.

### Fixed
- A download you cancel no longer shows up as failed in the activity list.

## [1.6.3] - 2026-12-23

### Changed
- Words are markers now. A word only has the moment it appears, so the old bubbles with a length are gone. Tap a
  marker, then drag it between its neighbours. The first one moves the start of the caption.

### Fixed
- Splitting a caption several times could leave a piece with practically no length, which then blocked everything next
  to it. Both halves of a split are at least 0.08 s long, and leftovers in existing projects are cleaned up when you
  open them. Their words go to the caption they touch.

## [1.6.2] - 2026-12-23

### Changed
- The playhead stays where you put it. Selecting or resizing something no longer moves it. Scrolling, snapping and
  playback still do, and so does tapping a time in the caption text list.
- Dragging the edge of a caption takes its first or last word along.

### Fixed
- Tapping a line in the caption text list closed the list when nothing was selected.

## [1.6.1] - 2026-12-23

### Changed
- New order for the main tools: Video, Music, Captions, Style, Split, Snap, Levels, Add text.
- The caption text list opens from the Captions panel.

## [1.6.0] - 2026-12-23

### Added
- *Stay after phrase* in Settings: how long a caption remains after its last word when nothing follows. 2 s by default.
- The Snap panel draws the range it searches on the timeline and marks where each caption would end.
- A message says how many captions were snapped, or that nothing was in reach.

### Changed
- Snapping captions only moves ends that have a gap after them. Starts and words are never touched.

### Fixed
- The last word before a long silence lasted through all of it. With Whisper Base the next word could also start
  seconds too early.

## [1.5.1] - 2026-12-23

### Changed
- A project lasts as long as its last element. Music and captions go on over black after the video ends, in playback
  and in the exported file.
- Music peaks start at 15 % sensitivity.

## [1.5.0] - 2026-12-23

### Added
- With snapping on, the playhead catches on beats, video cuts and clip edges.
- Beats inside a song snap to cuts while you move or slide it. Cuts inside a clip snap to beats while you trim its start.

### Changed
- The playhead always sits on a whole frame.

## [1.4.0] - 2026-12-23

### Added
- Time left for every running job, in the app and in the notification.
- The selected clip, caption or word is outlined in the player.
- Volume of a single clip can be set to a LUFS target. Drag the value to scroll it, or tap it for common targets.
- Drag the timeline taller or shorter; the player takes the rest of the screen.
- A button that stays in place next to the tools and deselects.
- A "Fetching preview" message while a song preview loads.

### Changed
- Downloaded models are listed first. The others carry a download icon.

## [1.3.0] - 2026-12-23

### Added
- Bookmarks for songs.
- Downloaded, Bookmarked and Search tabs, in the library and in the music picker of a project.

### Changed
- Importing audio from the phone has a button with a name, and works from a project too.

## [1.2.0] - 2026-12-23

### Added
- Activity list behind the bell: downloads, captions, voice isolation, analysis and exports, with progress and cancel.
- 30 second previews, and a mini player for downloaded songs.
- Buttons in Settings to clear songs, video cache and models.

## [1.1.0] - 2026-12-23

### Added
- Lighter caption models: FastConformer 110M, Whisper Tiny and Parakeet 110M.
- More voice models: Spleeter, MDX-NET 9703, MDX-NET Karaoke, Inst HQ 3 and Voc FT.
- Voice isolation can run on the part of the file you use. If you trim further out later, only the missing part is added.
- Audio fades.

### Changed
- Word starts are corrected for each model's own delay, and a word cannot start in silence.

## [1.0.0] - 2026-12-23

First complete version.

### Added
- Projects with their own resolution and frame rate, and a timeline with trimming, splitting, reordering and undo.
- Crop at fixed ratios or freehand, brightness, contrast, saturation, unsharp mask and detail.
- Automatic captions timed word by word on the phone, with 24 fonts, outline, shadow, five reveal styles and templates.
- Music search through the Apple catalogue, downloads through yt-dlp, peak and beat detection.
- Voice isolation with UVR models, running in the background.
- Automatic detection of cuts inside a video, and snapping to cuts and beats.
- Auto level to a LUFS target, and an output meter with a clipping light.
- Export to H.264, HEVC, AV1 and VP9, as far as the phone has an encoder for them.

## [0.1.0] - 2026-12-23

The empty app: three tabs, the theme and the fonts. Nothing to edit with yet.

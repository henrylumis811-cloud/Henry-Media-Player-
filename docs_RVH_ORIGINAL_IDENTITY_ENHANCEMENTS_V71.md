# RVH Music — Original Identity Enhancements (v71)

## Source and scope
This version is based directly on `RVH_Music_library_queue_consistency_audit_v70_ROOT.zip`
(version 3.53 / versionCode 56). The v82 redesign archive was inspected only as a
reference for two requested interaction ideas; it was not used as the project base,
and none of its redesigned Library, Settings, shell, colour, or surface treatments
were imported.

## Reimplemented improvements

### 1. Draggable Now Playing collapse
- A downward drag on the artwork/visualizer area moves and slightly scales the
  existing Altar surface, then pops the existing Now Playing back-stack entry.
- A short or cancelled drag springs back to its original position.
- The persistent mini-player remains the existing v70 mini-player and is shown
  again by the existing destination-state handling.
- Playback remains owned by the existing MainActivity/PlaybackService. No player
  is recreated, paused, sought, or otherwise modified by the gesture.
- An upward swipe on the persistent mini-player opens Now Playing; tapping it
  continues to work.

### 2. Radial audio visualizer
- Replaced only the Aura drawing routine with a 72-bar circular spectrum around
  the existing circular album artwork.
- Retains the v70 VisualizerView FFT capture, band analysis, smoothing, lifecycle,
  audio-session attachment, and fallback behavior.
- Bars use a restrained cyan-to-turquoise progression and soft glow.
- Radius is kept within the view bounds to avoid clipping on compact screens.

## Preserved
- Original v70 Altar composition, ShaderBackgroundView, GhostBackgroundTextView,
  ring assets, colours, action rail, live lyrics, volume and transport controls.
- Original Library, persistent shell, mini-player styling, Settings, navigation,
  artwork handling, playback engine and release signing configuration.
- No v82 redesigned UI resources or MainActivity visual changes were copied.

## Version
- versionName: 3.54
- versionCode: 57

## Validation
Source-level checks are recorded at packaging time. A signed Android Release build
and physical-device gesture/audio-visualizer testing are still required; this
environment does not claim those tests have passed.

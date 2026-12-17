# RVH Music v72 — Now Playing Gesture Removal

Base: RVH Music v71, which is based directly on the original v70 design.

## Changes
- Removed the artwork/visualizer drag-to-dismiss gesture from `AltarFragment`.
- Disabled the shell's left-edge swipe-dismiss gesture while `AltarFragment` is the active destination.
- Kept normal Now Playing controls, timeline seeking, volume slider, buttons, and system Back navigation.
- Kept the mini-player's swipe-up gesture outside the Now Playing screen; it remains a way to open Now Playing.
- No playback engine, visualizer, artwork, or original visual design changes.

## Version
- versionName: 3.55
- versionCode: 58

## Validation
- Source-level checks and ZIP integrity performed.
- Android Release build not run in this environment.

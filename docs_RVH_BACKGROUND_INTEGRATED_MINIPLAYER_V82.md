# RVH Music v82 — Compact dock background balance

## Refinement
- Reduced the integrated dock height to 74dp.
- Reduced artwork tile to 48dp and play/pause control to 44dp to preserve comfortable visual balance.
- Reduced the dock's bottom scrim from a stronger shade to a lighter 32% maximum shade, with a transparent upper edge.
- Kept the selected/default background image pipeline untouched; the dock continues to reveal whichever background is active.

## Preserved
- Existing collapsed player content and click targets.
- Repeat and play/pause behavior.
- Artwork cache/load behavior and progress updates.
- Tap/swipe-up expansion and swipe-down collapse on the non-interactive expanded Now Playing surface.
- No horizontal track-changing gestures.

## Validation
- XML parse and source assertions are performed during packaging.
- Android Kotlin compilation, signed Release build and physical-device visual testing remain outstanding.

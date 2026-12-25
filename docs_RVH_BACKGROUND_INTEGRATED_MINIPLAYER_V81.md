# RVH Music v81 — Background-integrated collapsed Now Playing dock

## Goal
Make the compact state of unified Now Playing feel attached to the active RVH visual environment, not like a separate opaque card.

## Changes
- Removed the opaque card fill, cyan perimeter stroke, rounded card corners and elevation.
- Made the dock edge-to-edge at the bottom of the main shell.
- Kept a restrained lower gradient scrim so the title, artist and controls remain readable over the active background.
- Kept the shared background pipeline untouched: the default supercar image and the user's selected background continue to be rendered by the activity shell behind the dock.
- Preserved the existing artwork cache/load path, progress updates, repeat control, play/pause control and vertical interaction handling.

## Preserved interaction contract
- Tap or swipe up on the non-control dock surface to expand Now Playing.
- Swipe down on the non-interactive expanded Now Playing surface to collapse.
- No horizontal swipe-to-change-track behavior.
- Playback buttons remain independently clickable.

## Validation status
- XML parsing and source-level assertions are run during packaging.
- Release Kotlin compilation, signed APK generation and physical-device visual/gesture tests remain outstanding.

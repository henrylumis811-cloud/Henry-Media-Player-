# RVH Music v83.3.4 — Music-video filtering and full Library header overlay

## Changes
- Tightened video admission: generic/unknown metadata no longer qualifies on its own.
- Requires credible embedded title + artist metadata, explicit music wording in the filename with a meaningful remaining title, or a conventional artist–title filename pair.
- Rejects generic artist/title labels, hexadecimal identifier names, and common Shorts/social/camera/status descriptors.
- Keeps qualifying music videos in the existing Songs collection and retains the existing Media3 playback architecture.
- Extends the Library fragment behind the shell header on the Library destination only.
- Raises the transparent shell header above the scrolling list and positions the Library search/control shelf below it.
- Preserves reserved header/dock layout on non-Library destinations.
- Retains the v83.3.2 full-screen Now Playing transparent backdrop and v83.3.3 floating mini-player/control shelf work.

## Verification
- Source-level assertions and XML parsing are performed for this archive.
- ZIP integrity is checked.
- Gradle compilation and physical-device playback/visual tests have not been run in this environment.

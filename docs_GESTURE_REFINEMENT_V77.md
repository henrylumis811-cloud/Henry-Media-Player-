# RVH Music v77 — Gesture refinement

Version 3.60, build 63. Based on v76.

## Interaction
- Collapsed dock: swipe upward to expand; tap to open; a restrained translation/scale follows the finger while dragging.
- Expanded Now Playing: use the enlarged 120dp × 48dp top handle to drag down and collapse.
- Both gestures use distance and velocity thresholds, animate to completion, and restore the resting position on cancellation or incomplete drags.
- No gestures are added to artwork, timeline, volume, or transport controls.

## Validation scope
XML well-formedness and source/archive integrity checks are performed when packaging. Android Release compilation and physical-device gesture feel still require GitHub Actions/device testing.

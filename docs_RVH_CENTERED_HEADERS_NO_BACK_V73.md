# RVH Music v73 — centred headers and no in-app back button

- Removed the in-app header back button from the shared shell on every destination.
- Removed the unused header search control from the shared shell.
- Rebuilt the header with equal 48dp left and right slots. Contextual screen titles now remain centred against the full available header width.
- Kept the RVH app mark in the left slot on Library and the Library overflow action in the right slot.
- Kept Android system Back navigation and the existing fragment/back-stack behavior; this is a header-only navigation presentation change.
- Preserved the v72 playback, Now Playing gesture, visualizer, Library, and Settings implementation.
- Version: 3.56 (versionCode 59).
- Validation: XML well-formedness, source-reference checks, and ZIP integrity. A signed Android Release build and device testing have not been performed here.

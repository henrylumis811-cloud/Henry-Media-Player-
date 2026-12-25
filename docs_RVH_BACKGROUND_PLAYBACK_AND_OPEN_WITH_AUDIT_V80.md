# RVH Music v80 — Background Playback and External Audio Handoff

## Scope

This focused reliability pass is based on the v79 source. It preserves the v79 visualizer, RVH visual identity, unified collapsible Now Playing surface, and existing playback engine.

## Background task removal

`PlaybackService.onTaskRemoved` now saves the current playback snapshot and avoids delegating task removal to `MediaSessionService` while playback is active or a service-owned sleep timer is running. This prevents the app's launcher task removal from being treated as an instruction to tear down a session that still has work to do. When neither playback nor a timer is active, the service stops itself.

This is a lifecycle safeguard, not a guarantee against Android/HiOS process termination. Force-stop, OEM battery management, memory pressure, and system policy can still stop a service. Physical-device testing is required.

## File Manager “Open with”

`MainActivity` is exported for audio `ACTION_VIEW` intents using `content://` and legacy `file://` URI schemes with `audio/*` MIME types. The activity retains an incoming URI if it arrives before the MediaController is connected, and plays the external item as a single-item session once the controller is ready. `singleTop` is retained and `onNewIntent` handles subsequent opens delivered to an existing activity.

The display name is queried through `OpenableColumns.DISPLAY_NAME`; a URI-derived fallback title is used when the provider does not expose a display name. Errors are caught and surfaced as a short user-facing message.

## Version

- `versionName`: 3.63
- `versionCode`: 66

## Validation status

- All project XML files parse successfully.
- MainActivity is exported and contains separate `ACTION_VIEW` filters for `content` and `file` audio URIs.
- The pending-URI handoff is present at activity creation, `onNewIntent`, and MediaController connection.
- The active-playback / active-timer task-removal branch returns without calling the superclass handler.
- Kotlin/Android compilation and physical-device tests have not been run in this environment. A GitHub Actions Release build and device checks remain required before treating v80 as a verified release.

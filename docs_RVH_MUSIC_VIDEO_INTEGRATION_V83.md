# RVH Music v83 — Music Video Integration

## Scope

- Video files are scanned from `MediaStore.Video.Media.EXTERNAL_CONTENT_URI` and included in the existing Songs list when Android media-video permission is available.
- Audio and video remain one library/queue model. Audio MediaStore IDs remain positive; video IDs are represented as negative values to prevent collisions between the two MediaStore collections while preserving the existing numeric queue/playlist identity contract.
- Video rows carry `is_video` in `MediaItem.mediaMetadata.extras` and display a compact VIDEO indicator. Audio rows retain their existing artwork and presentation.
- Playback continues through the existing Media3 `DualPlayerBridge` and its two ExoPlayer instances. No second playback service or independent video player is introduced.
- Now Playing attaches a circularly clipped `TextureView` to the currently active ExoPlayer for video items. It detaches the surface when switching to audio or destroying the Now Playing view. Audio playback remains owned by the service and is not stopped when the view is hidden.
- When the bridge swaps its active ExoPlayer during a transition, the video output is rebound to the new active player.
- Library and service MediaStore observers now also watch the video collection.

## Important constraints

- Video scanning is optional on Android 13+: denying `READ_MEDIA_VIDEO` does not block the ordinary audio library.
- The video display is only attached while Now Playing is visible. The collapsed mini-player continues to use its existing compact artwork placeholder for video tracks and does not keep a video surface alive. The bridge disables video track selection on both players by default, enables it only on the active player while the Now Playing surface is attached, and keeps the idle player video-disabled.
- Supported video codecs/containers depend on Android's Media3 decoder support and the device's available decoders.

## Verification still required

This source change has not yet been built with Android Gradle tooling or tested on a physical device in this environment. Before calling v83 complete, run the signed Release workflow and test mixed audio/video queues, video-to-audio and audio-to-video transitions, collapse/reopen without playback restart, screen lock/background playback, queue/playlist operations, and Tecno Spark 30C decoder compatibility.

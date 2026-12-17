# RVH Music v75 — Release compilation repair

The v74 Release compile log reported:
- `pickBackgroundPhoto` unresolved in `MainActivity`.
- `requestPermissions.launch(...)` incorrectly resolved as the Activity permission method.

The Activity Result launcher properties were missing even though their call sites remained.
v75 restores:
- `ActivityResultContracts.RequestMultiplePermissions()` and refreshes media permission state on completion.
- `ActivityResultContracts.PickVisualMedia()` and persists the selected image URI before applying the background.

No player UI or playback behavior is intentionally changed by this repair.
Version: 3.58 (build 61).

Validation boundary: source-level inspection only. A complete Android `clean assembleRelease`
must still run in GitHub Actions, followed by installation and device testing.

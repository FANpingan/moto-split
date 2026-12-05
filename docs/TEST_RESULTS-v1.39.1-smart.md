# moto-split v1.39.1 Smart Viewport test results

Date: 2026-12-05

## Android build

Command:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

- Build: passed.
- Unit tests: 21 tests, 0 failures, 0 errors.
- Lint: passed with 0 errors and 26 warnings.
- APK: `moto-assistant-1.39.1-smart-debug.apk`.
- Version code/name: `46` / `1.39.1-smart`.

The lint warnings are existing localization and legacy-project warnings. The
local Android SDK metadata contains `36.1`, which AGP 8.5.2 cannot parse as an
integer; lint prints that environment warning but the task exits successfully.

## Selection gesture fix

The previous implementation passed every motion event through
`ScaleGestureDetector` and updated the overlay window dimensions during the
pinch. When one finger lifted, the remaining pointer could enter the drag branch
and overwrite the scaled region with the region saved at `ACTION_DOWN`, making
the selection appear to snap back.

The new interaction state machine separates:

- Single-pointer drag.
- Two-pointer scale preview.
- Final scale commit after all pointers lift.

The overlay window is no longer moved or resized during an active pinch, so the
input stream remains attached to the same view. A live percentage is drawn while
scaling and the final geometry is committed on `ACTION_UP`. Cancellation restores
the original selection.

The toolbar also has a new “铺满” action. For a single circular region it expands
to the largest 1:1 source crop possible on the phone; for split mode it expands
the active half to its maximum supported 2:1 source crop.

## Geometry coverage

A new unit test verifies that a large scale reaches the full narrow source
dimension and remains centered:

- Source: 1080x2400 portrait.
- Resulting single-region crop: 1080x1080.
- Horizontal bounds: 0..1080.
- Vertical bounds: 660..1740.

## Verification status

The Android build, all 21 unit tests, lint, and APK generation passed after this
change. The connected USB device became unavailable before the updated APK could
be reinstalled, so physical two-finger retesting of this exact build remains
pending.

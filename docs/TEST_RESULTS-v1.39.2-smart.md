# moto-split v1.39.2 Smart Viewport test results

Date: 2026-12-05

## Android build

Command:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

- Build: passed.
- Unit tests: 21 tests, 0 failures, 0 errors.
- Lint: passed with 0 errors and 26 warnings.
- APK: `moto-assistant-1.39.2-smart-debug.apk`.
- Version code/name: `47` / `1.39.2-smart`.
- APK v2 signature: verified with the local debug certificate.

The lint warnings are existing localization and legacy-project warnings. The
local Android SDK metadata contains `36.1`, which AGP 8.5.2 cannot parse as an
integer; lint prints that environment warning but the task exits successfully.

## Pinch scaling

The floating selection now uses independent pointer-count gesture states:

- One pointer drags the region.
- Two pointers update a scale preview.
- The final size is committed only after all pointers are released.
- A lifted pointer can no longer enter the drag branch and restore the
  `ACTION_DOWN` region.

The device user confirmed that shrink gestures now work in single mode. The same
state machine is used by both split regions.

Enlargement previously showed a square outline because the growing preview path
was clipped by the old selection window. The preview now keeps the original
circle outline during enlargement and displays the scale percentage; after
release, the window is resized once and the complete final circle is drawn.

## Full selection

The toolbar now includes a “铺满” action. It expands the active region to the
largest crop supported by its aspect ratio:

- Single region: largest centered 1:1 crop.
- Split region: largest crop for the active 2:1 half.

## Draggable toolbar

The toolbar is now a narrower floating panel. Dragging its “选择工具” header moves
the overlay window freely within the display, clamped only to keep the panel
on-screen. The moved horizontal and vertical position is retained while buttons
and selection masks change.

Verified on the connected HONOR PPG-AN00, Android 17:

- Version `1.39.2-smart` installed successfully.
- Both `MirrorService` and `ViewportOverlayService` remained active.
- The floating toolbar was dragged from the top toward the middle-right of the
  display and stayed there.
- Its buttons remained scrollable and interactive after being moved.
- The “铺满” action increased the active single-region circle.

## Remaining verification

- Final manual two-finger enlargement check on the exact `1.39.2` build.
- Split-mode pinch confirmation after the app update.
- Physical square LCD validation remains pending.

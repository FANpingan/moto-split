# moto-split v1.39.3 Smart Viewport test results

Date: 2026-12-05

## Android build

Command:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

- Build: passed.
- Unit tests: 22 tests, 0 failures, 0 errors.
- Lint: passed with 0 errors and 26 warnings.
- APK: `moto-assistant-1.39.3-smart-debug.apk`.
- Version code/name: `48` / `1.39.3-smart`.

The lint warnings are existing localization and legacy-project warnings. The
local Android SDK metadata contains `36.1`, which AGP 8.5.2 cannot parse as an
integer; lint prints that environment warning but the task exits successfully.

## Reset and initial single-region size

`ViewportRegion.singleDefault()` now uses a normalized 1:1 request. The source
geometry converts that request to the largest square supported by the shorter
display axis and centers it:

- Portrait source 1080x2400: 1080x1080 source crop.
- Horizontal bounds: 0..1080.
- Vertical bounds: 660..1740.

The initial floating editor and the toolbar’s “复位” action use this default.
No manual pinch is required to reach the maximum width.

## Pinch interaction

The current gesture implementation separates drag and scale modes. During
enlargement it keeps the original circular outline and shows a scale percentage;
the final full circle is applied once after both pointers lift. This avoids the
temporary rectangular clip boundary reported by the device user while enlarging.

The same scale path is used by both regions in split mode.

## Toolbar

The selection toolbar is a narrower floating panel. Holding the
“选择工具” header moves the panel anywhere on screen, constrained only to keep it
visible. The moved position was verified on the connected HONOR PPG-AN00 and
persisted while selection controls changed.

## Remaining verification

- Final manual pinch after installing `1.39.3`.
- Split-mode pinch confirmation on this exact build.
- Physical square LCD validation remains pending.

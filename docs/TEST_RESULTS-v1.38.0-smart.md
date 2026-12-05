# moto-split v1.38.0 Smart Viewport test results

Date: 2026-12-04

## Android build

Command:

```powershell
.\gradlew.bat clean testDebugUnitTest assembleDebug lintDebug
```

- Build: passed.
- Unit tests: 18 tests, 0 failures, 0 errors.
- Lint: passed with 0 errors and 21 warnings.
- APK: `moto-assistant-1.38.0-smart-debug.apk`.
- Version code/name: `42` / `1.38.0-smart`.
- APK v2 signature: verified with the local debug certificate.

The lint warnings are localization and legacy-project warnings
(`SetTextI18n`, existing icon/target/WakeLock checks). The local Android SDK
metadata contains `36.1`, which AGP 8.5.2 cannot parse as an integer; lint prints
that environment warning but the task exits successfully.

## Unit coverage

- Single-region square source geometry.
- Split-region 2:1 geometry.
- Boundary clamping after move and resize.
- Circular mask center and corner behavior.
- Single-region LCD-to-source mapping.
- Top-half mapping and cross-divider rejection.
- Circle-outside touch rejection.
- Layout-version increments, reset behavior and stale-version rejection.
- Keyframe requirement on layout-version change.
- App profile JSON round trip, orientation and touch flag.
- Exact/fallback app-profile selection.
- Same normalized layout under portrait and landscape source sizes.
- Legacy viewport center mapping, outside rejection and zoom/reset versions.

## ESP32-C3

Commands:

```powershell
. .\activate-idf.ps1
idf.py build
idf.py -p COM19 -b 460800 flash
```

- Firmware build: passed.
- App version: `1.29.0`.
- App size: `0xe0130` bytes; 40% app partition free.
- Flash verification: passed on COM19.
- Boot: GC9A01 and CST816D initialized.
- AP: `xshixiong`, `192.168.4.1`, `WIFI_AUTH_OPEN`, no password.
- UDP ports 81, 82 and 83 initialized.
- Free 8-bit heap after boot: approximately 183 KB.
- UDP v5 video decoder and packet format are unchanged.

## Not hardware-verified

The following were verified on a connected HONOR PPG-AN00 running Android 17:

- The updated APK installed and launched.
- Wi-Fi connected to the open `xshixiong` AP and pinged `192.168.4.1`.
- Both whole-screen and single-app MediaProjection started successfully.
- The app connected to the ESP32 UDP stream and received device telemetry.
- The circular selection responded to a drag and visibly moved.
- The single-mode selection outline was verified as circular on the phone.
- The single circle has a visibly tinted fill, while split mode renders a green
  upper semicircle and an orange lower semicircle.
- Split semicircles now use a fixed circular radius instead of an ellipse based
  on a potentially distorted screen rectangle.
- Split mode switched to A-TOP/B-BOTTOM regions, and the top region responded to drag.
- Split editor rendering was rechecked on-device: both selections have circular
  curvature and no longer derive their arc from a distorted screen rectangle.
- A launcher-specific profile with the edited normalized center saved to
  SharedPreferences and became the active profile.
- Editor action buttons were moved above the OEM gesture area and became reachable.
- Floating mode was verified with independent selection/toolbar windows: Back
  reached the app below while the selection overlays remained visible.
- The main configuration screen was rebuilt with a dark card-based product UI.
- Circle/square mask state is persisted in profile JSON, and square mode accepts
  corner touches that circle mode rejects.

The following still need device testing:

- Automated multi-touch pinch resize; explicit size buttons were added as a
  deterministic fallback.
- Overlay editor behavior across other OEM versions.
- Automatic foreground switching across several third-party apps.
- Reverse touch after single/split mapping on the ESP32 panel.
- Long-running CPU/memory and measured network-byte differences.
- Legacy VIEW/CTRL/ZOOM regression on the physical ESP32 touch panel.

# moto-split v1.38.2 Smart Viewport test results

Date: 2026-12-05

## Android build

Command:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

- Build: passed.
- Unit tests: 18 tests, 0 failures, 0 errors.
- Lint: passed with 0 errors and 24 warnings.
- APK: `moto-assistant-1.38.2-smart-debug.apk`.
- Version code/name: `44` / `1.38.2-smart`.
- APK v2 signature: verified with the local debug certificate.

The lint warnings are localization and legacy-project warnings
(`SetTextI18n`, existing icon/target/WakeLock checks). The local Android SDK
metadata contains `36.1`, which AGP 8.5.2 cannot parse as an integer; lint prints
that environment warning but the task exits successfully.

## v1.38.2 regression fix

The floating editor previously changed its `ViewportMask` model but left the
existing overlay view drawing with its old shape. The selection outline only
updated after another touch invalidated the view.

The fix updates the shape of each existing selection view in place and calls
`invalidate()` immediately. It no longer removes and recreates the overlay
windows while switching masks, so the visual update does not disturb the
MediaProjection or mirror foreground services.

Verified on the connected HONOR PPG-AN00 running Android 17:

- Single-region circle switched directly to square on the first tap.
- Single-region square switched directly back to circle on the next tap.
- Split mode changed both upper and lower regions directly between the
  semicircle and rectangular masks.
- The toolbar label changed with the shape in the same interaction.
- `MirrorService` and `ViewportOverlayService` remained running throughout the
  mask changes.
- Cancelling the floating editor removed the overlay windows and left the active
  mirror service connected.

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

The ESP32 firmware is unchanged in this Android-only fix.

- Firmware version: `1.29.0`.
- AP: `xshixiong`, `192.168.4.1`, `WIFI_AUTH_OPEN`, no password.
- UDP video/control protocol: v5, unchanged.
- The installed Android build connected to the ESP32 stream and reported
  approximately 48-50 ms device frame time during the mask regression test.

## Remaining hardware verification

- A physical square LCD remains untested; only the square Android output mask
  geometry has been verified.
- Multi-touch pinch resize across other OEM versions.
- Automatic foreground switching across several third-party apps.
- Reverse touch after single/split mapping on the physical ESP32 panel.
- Long-running CPU/memory and measured network-byte differences.

# moto-split v1.39.0 Smart Viewport test results

Date: 2026-12-05

## Android build

Command:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

- Build: passed.
- Unit tests: 19 tests, 0 failures, 0 errors.
- Lint: passed with 0 errors and 26 warnings.
- APK: `moto-assistant-1.39.0-smart-debug.apk`.
- Version code/name: `45` / `1.39.0-smart`.
- APK v2 signature: verified with the local debug certificate.

The lint warnings are existing localization and legacy-project warnings. The
local Android SDK metadata contains `36.1`, which AGP 8.5.2 cannot parse as an
integer; lint prints that environment warning but the task exits successfully.

## Whole-screen capture request

On Android 14 and newer, the app asks MediaProjection for
`createConfigForDefaultDisplay()`. The operating system still displays its
required recording-consent dialog, but it preselects “整个屏幕” and disables the
“单个应用” option.

Verified on the connected HONOR PPG-AN00, Android 17:

- The system authorization dialog opened with “整个屏幕” selected.
- The “单个应用” row was visibly disabled by Android.
- Accepting the dialog created a `TYPE_SCREEN_CAPTURE` MediaProjection owned by
  `com.esp32.mirror`.

## Simplified device controls

The “画面与传输” card now contains only the RGB332 fast-mode control. The
“中央裁切” and “红蓝互换” entries were removed from the UI. Capture uses the
fixed whole-screen source, and the frame encoder keeps its established default
color order.

The screenshot-preview editor was removed because its live-frame preview was
redundant with the floating editor. The floating editor remains the single
selection workflow.

## Saved configurations

The viewport page now provides:

- The current profile name.
- A “切换配置” picker for applying any saved profile immediately.
- “保存当前为配置” for saving the current visible layout under a new name.
- Human-readable application labels such as 哔哩哔哩, 高德地图, 微信 and 抖音.
- Current foreground application and the actual automatic-switch state.

The profile selector now chooses the most recently saved profile when multiple
profiles target the same package and orientation.

## Foreground auto-switching

The earlier implementation was not observing orientation-only changes, and the
device had the accessibility service disabled. The current implementation:

- Enables both window-state and windows-changed accessibility events.
- Tracks package and orientation changes.
- Persists the last foreground orientation.
- Falls back to the active window package when an event carries System UI.
- Shows a dedicated permission button and an explicit “需要开启前台识别权限”
  state when the service is disabled.

After enabling the service on the connected phone, switching to the Honor
launcher updated `last_package` to `com.hihonor.hiboard` and produced an
automatic-profile log entry. Switching to Bilibili updated `last_package` to
`tv.danmaku.bili`, activated profile `ac304e83-4f61-447b-b356-61c17ae149d5`,
and produced a second automatic-profile log entry.

Android disables the accessibility binding when a debug APK is replaced. After
installing an updated APK, enable “远程触控与前台应用识别” again from the device
page or the permission button on the viewport page.

## ESP32-C3

The ESP32 firmware is unchanged.

- Firmware version: `1.29.0`.
- AP: `xshixiong`, `192.168.4.1`, `WIFI_AUTH_OPEN`, no password.
- UDP video/control protocol: v5.

## Remaining verification

- Automatic profile switching was verified with portrait applications; a
  physical orientation-change test across several landscape apps remains useful.
- The physical square LCD remains untested; only Android mask geometry has been
  verified.
- Long-running memory and thermal behavior remain part of soak testing.

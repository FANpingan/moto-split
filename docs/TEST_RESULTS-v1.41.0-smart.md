# moto-split v1.41.0 automatic screen-off handoff test results

Date: 2026-12-05

## Changed behavior

- Screen-on remains on the existing `ESP32Mirror` live mirror path.
- `ACTION_SCREEN_OFF` switches the capture source to the self-owned 240x240
  `ESP32Navigation` dashboard.
- `ACTION_SCREEN_ON` tears down the dashboard display and recreates the live
  mirror virtual display.
- Dashboard media page exposes separate previous, play/pause and next buttons.
- Previous-track and next-track actions use Android transport controls.

## Build verification

- Unit tests: 26 tests, 0 failures, 0 errors.
- Lint: 0 errors, 27 warnings. The known local SDK `36.1` metadata warning is
  still emitted by AGP 8.5.2 but does not fail the task.
- Unit tests include previous, play/pause and next button hit testing.
- Android build passed and APK v2 signature verification passed.
- ESP32 firmware protocol and `v1.29.0` binaries are unchanged.

## Hardware verification

- Device: HONOR `PPG-AN00`, Android 17.
- Installed package: `1.41.0-smart`, version code 51.
- While the phone screen was on, only `ESP32Mirror` existed and the foreground
  service reported both `mediaProjection` and `dataSync` types.
- Pressing the power key changed the phone to `Dozing`; `ESP32Navigation`
  appeared automatically at 240x240 while the existing mirror display stayed
  alive as a dormant reusable capture surface.
- Dashboard frames continued through the UDP v5 channel while the phone screen
  was off.
- Pressing the power key again changed the phone to `Awake`; the dashboard
  display was released and the existing `ESP32Mirror` path resumed immediately.
- The foreground notification returned from `熄屏导航副屏运行中` to
  `Streaming to 192.168.4.1:81`.
- Three consecutive off/on cycles completed without stopping the foreground
  service or recreating the MediaProjection token.
- Telemetry after the wake transition reported approximately 45 ms frame
  processing and zero missing blocks.

![Automatic screen-off dashboard](screenshots/dashboard-navigation-v1.41.png)

## Not yet replayed

- The three media controls were verified by the new hit-test unit tests and
  compiled into the installed APK.
- Physical presentation clicks for previous/play-pause/next were not replayed
  during this automated run and still need one on-device touch check.

# moto-split v1.43.0 navigation monitor

Date: 2026-12-06

## Added

- New phone-only `Navigation` tab in moto assistant.
- Displays parsed current road, next road, maneuver, distance, remaining
  distance/time, ETA, speed, lane guidance and traffic-light countdown.
- Displays the latest raw Amap notification fields and current visible
  notification package names for diagnosis.
- Also recognizes navigation-looking notifications relayed through another
  package, based on navigation category or Chinese/English navigation terms.
- Keeps the latest 30 Amap notification/broadcast events in memory only.
- Provides manual notification refresh, notification-access settings and clear
  history actions.
- Works without starting ESP32 mirroring.

## Verification

- Unit tests: 43, 0 failures, 0 errors.
- Debug APK build and Android Lint completed successfully.
- Existing lint warning about local SDK `36.1` metadata parsing remains.
- HONOR PPG-AN00 on-device layout check passed.
- A temporary shell notification containing left turn, 300 m, a left lane and
  a green-light countdown was parsed and displayed correctly; the test history
  was then cleared and is not persisted.

## Limitation

This page can display only data that Android actually exposes to the app.
On HONOR Android 17 with Amap `17.05.0.2005`, the Amap navigation notification
is hidden from third-party notification listeners; the page will therefore
show `高德通知不可见` until a compatible data source is available.

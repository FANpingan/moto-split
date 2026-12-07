# moto-split v1.46.0 round navigation UI

Date: 2026-12-08

## Changes

- Replaced the off-screen navigation page with the supplied NaviCN 240x240
  circular design.
- Added geometric Canvas arrows for straight, left, right, slight turns,
  U-turn, merge, exit and arrival.
- Added distance color thresholds, warm-yellow road names, remaining
  distance/time, valid traffic-light countdown and optional live speed.
- Added LinkSDK `type=16` location-speed parsing.
- Stopped sending active legacy navigation packets to the ESP32 while using
  the phone-rendered UI.
- Added a 12-second native-navigation timeout to firmware v1.30.0 so a lost
  stop packet cannot leave the old firmware screen active forever.

## Build verification

- Android unit tests: 60, 0 failures, 0 errors.
- Android `assembleDebug`: successful.
- Android lint: successful, 0 errors and 27 existing style/localization
  warnings.
- Android APK: 1,239,129 bytes.
- Android SHA-256:
  `AA446409A26940C134091013A0229BBCA87030217FDDB7252CF3A194F2FEC0F7`.
- ESP-IDF: v6.1.1.
- Firmware `idf.py build`: successful.
- Firmware image: 918,032 bytes.
- Firmware SHA-256:
  `FD7A3CE2786B65A3E5922E1C8C8584BEFD7FFEA2A1A07724D7CB16B64593EBDD`.

## Hardware verification

- ESP32-C3 detected on `COM19`, 4 MB flash, USB Serial/JTAG.
- Firmware v1.30.0 flashed and verified.
- Android APK v1.46.0 installed on HONOR `PPG-AN00`.
- Real AMap LinkSDK navigation updated while the phone was awake.
- Locking the phone changed `dashboard.active` to `true` and created the
  240x240 `ESP32Navigation` display.
- The rendered circular navigation frame was captured successfully.
- ESP32 serial telemetry continued receiving UDP video packets and frames;
  the observed average processing time was approximately 44-47 ms/frame.
- Waking the phone set `dashboard.active=false` and restored the original
  `ESP32Mirror` video display.
- No active legacy `ESP32MirrorNav` packets were sent during the final test.

![Round navigation UI](screenshots/round-nav-ui-1.46.png)

## Remaining validation

- Current test route did not expose a valid current traffic-light color and
  countdown. The UI correctly fell back to remaining distance/time.
- The navigation simulation reported speed 480 km/h, which exceeds the
  accepted 0-400 km/h range; speed was therefore hidden. A normal road-speed
  session is still needed to visually confirm the `km/h` row.

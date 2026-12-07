# moto-split v1.40.0 off-screen navigation test results

Date: 2026-12-05

## Scope

- Self-owned Android `VirtualDisplay` plus `Presentation` renderer.
- Navigation data from the AMap notification listener.
- Recent notification summaries from Android's notification listener.
- Media metadata and playback/next controls from Android media sessions.
- Reuse of the existing 240x240 UDP v5 video encoder.
- No ESP32 firmware changes required.

## Design checks

- The dashboard display uses `VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY`.
- Navigation frames are processed without the main-display interactive check.
- The MediaProjection virtual display is released while the dashboard is active.
- The projection callback does not stop the foreground service while the
  dashboard is active.
- The dashboard renderer updates from a background-safe notification path.
- Navigation data older than 30 seconds is visibly marked as stale.
- Device swipes switch between navigation, notifications and media pages.
- A media-page tap toggles playback and a long press skips to the next track.

## Verification status

- Android build: passed.
- Unit tests: 24 tests, 0 failures, 0 errors.
- Lint: 0 errors, 27 warnings. The known local SDK `36.1` metadata warning is
  still emitted by AGP 8.5.2 but does not fail the task.
- APK v2 signature: verified.
- Test phone: HONOR `PPG-AN00`, Android 17.
- Installed package: `1.40.0-smart`, version code 50.
- The app created a live 240x240 `ESP32Navigation` virtual display.
- The notification listener received a Chinese test notification while the
  phone was awake.
- The notification listener received another Chinese test notification after
  the phone entered `Dozing`.
- The foreground service remained active with the `dataSync` type while the
  main display was off.
- UDP frame transmission continued while `Dozing`; telemetry reported zero
  missing blocks in the captured runs.
- Measured processing time was approximately 45-69 ms per dashboard frame,
  depending on frame complexity and current CPU scheduling.
- Android process memory after the screen-off run was 93.3 MB PSS total, with
  13.4 MB Java heap and 30.8 MB graphics memory.
- The navigation, message and media layouts were captured directly from the
  240x240 virtual display.

## Visual captures

![Navigation dashboard test](screenshots/dashboard-navigation-test-240.png)

![Media dashboard](screenshots/dashboard-media-240.png)

![Navigation waiting for data](screenshots/dashboard-navigation-waiting-240.png)

## Remaining limits

- On this phone and AMap version, the ongoing navigation notification exposed
  only `高德地图 / 正在导航`; it did not expose distance, turn, road name, ETA or
  traffic-light fields. The AMap window also returned no accessible UI tree.
- The dashboard therefore no longer invents `0 m` or an empty route. It shows
  `导航进行中 / 高德当前未提供路线详情` when only the navigation state is
  available.
- Full off-screen route guidance requires an app-owned navigation renderer
  backed by the AMap SDK, official route APIs, or a vendor-supported data
  source.
- Direct touch interaction on the physical ESP32 display was not replayed
  during this automated session. The ESP32 reported zero missing blocks and
  the Android virtual display rendered all three pages, but hardware swipe,
  media tap and media long-press still need a final physical touch check.

## Conclusion

The off-screen display, notification synchronization, media metadata and UDP
transport are working on the connected phone. What remains is hardware touch
replay plus the separate product decision on obtaining full navigation route
data.

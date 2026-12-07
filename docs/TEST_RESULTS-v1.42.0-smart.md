# moto-split v1.42.0 navigation source test results

Date: 2026-12-06

## Implemented and verified

- Added the unified `NavigationState` model and `NavigationDataProvider` boundary.
- Added `AmapBroadcastParser` for `AUTONAVI_STANDARD_BROADCAST_SEND`.
- Added `NavigationStateCoordinator`: fresh Amap broadcasts take priority over
  notifications, notifications remain available as fallback, and traffic-light
  packets cannot refresh stale route data.
- Added unit coverage for distance and duration conversion, direction mapping,
  traffic-light expiry, malformed values, source priority and broadcast expiry.
- Current unit result: 36 tests, 0 failures, 0 errors.
- `assembleDebug` and `lintDebug` complete successfully. Android Lint still emits
  the known local SDK `36.1` metadata parsing warning.

## On-device verification

Device: HONOR `PPG-AN00`, Android 17.

Amap: `17.05.0.2005`, version code `170500`.

1. A real driving route was started in Amap and remained active for more than
   one minute.
2. The installed Amap APK was inspected for the legacy action string. Neither
   `AUTONAVI_STANDARD_BROADCAST_SEND` nor the known route field names were found.
3. Broadcast history during real navigation contained no Amap broadcast packets.
4. The live Amap notification contains only `高德地图 / 正在导航` plus
   `com.autonavi.minimap.navigating=true`; it does not contain route details.
5. A synthetic `KEY_TYPE=10001` broadcast was delivered to the installed app
   and validated against the actual route shown on screen. This confirms the
   receiver path but is not counted as proof of real Amap broadcast support.
6. Screen-off handoff created the 240x240 `ESP32Navigation` virtual display while
   Amap navigation was active. The foreground service and UDP path remained alive.

## Known limitation

With Amap 17.05.0 as installed, real road, maneuver, distance, ETA, lane and
traffic-light fields are unavailable to third-party apps. The dashboard therefore
shows the generic navigation-running state instead of invented data. Complete
route rendering requires an Amap SDK/data authorization or a compatible navigation
data interface.

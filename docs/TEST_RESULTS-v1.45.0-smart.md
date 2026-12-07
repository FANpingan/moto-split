# moto-split v1.45.0 AMap LinkSDK navigation

Date: 2026-12-07

## Added

- Integrates AMap's exported LinkSDK Binder navigation service directly into
  the existing moto assistant foreground navigation collector.
- Raises LinkSDK above legacy broadcasts and notifications in source priority.
- Parses current road, next road, maneuver, distance to turn, route remaining
  distance/time, lane information and remaining traffic-light count.
- Clears stale route data on explicit AMap type 100/200 stop records.
- Keeps the legacy broadcast and notification paths as fallbacks.
- Keeps rendering on the phone, so ESP32-C3 receives the existing 240x240
  RGB332/RGB565 UDP stream and requires no firmware changes.

## Verification

- Unit tests: 55, 0 failures, 0 errors.
- Debug APK build: successful.
- Android lint: successful, 0 errors and 27 existing style/localization
  warnings.
- Parser coverage includes live guidance, stop records, lane arrays and traffic
  summary records.
- Debug APK: 2,004,678 bytes, SHA-256
  `C0D84F1A28D3B1060B64ABFDD5C5C4C9BEE3677CCFD8C5457A5CE30C830DE46B`.

## On-device verification

- Installed on HONOR `PPG-AN00`, Android 17, with AMap `17.05.0.2005`.
- The final APK reached `BINDING`, `AUTHENTICATING`, and `REGISTERED` without
  restarting the AMap process.
- Real `type=4` guidance updated once per second. Observed roads included
  `武汉绕城高速`, `G0422武深高速`, `G4京港澳高速`, `西凉湖4号特大桥`;
  current/next road, maneuver, segment distance, route distance and remaining
  time all changed with navigation.
- The unit check used a captured frame where `routeTotalDist=1493137`,
  `drivenDist=33508`, and `routeRemainDist=1459629`. The equality confirms that
  these route fields and `segmentRemainDist` are meters, while
  `routeRemainTime` is seconds.
- `type=14` lane arrays and `type=4/21` remaining traffic-light counts were
  displayed. Values observed during the test included 21, 18, 10 and 3
  remaining lights.
- With `mWakefulness=Dozing`, LinkSDK continued producing frames for more than
  20 seconds and changed the next road from `阳光大道` to `金龙大街`.
- After granting MediaProjection, enabling `开启熄屏接力`, and locking the
  phone, `dashboard.active=true`. Android created the 240x240
  `ESP32Navigation` virtual display while `source=AMAP_LINK` remained fresh.
- The foreground service reported `Streaming to 192.168.4.1:81`; the phone
  remained connected to the open `xshixiong` AP.
- The rendered off-screen dashboard was captured directly from the
  `ESP32Navigation` display. It showed a straight-ahead arrow, the next road
  `G4京港澳高速`, the current road `G0422武深高速`, ETA, and 3 remaining
  traffic lights.

![Route 1 off-screen navigation dashboard](screenshots/route1-offscreen-dashboard.png)

The development host did not have a camera or USB serial connection to the
physical ESP32 screen. The exact 240x240 frame sent through the existing UDP
path was captured from Android, and the UDP destination, service state and live
LinkSDK frames were verified on the phone.

# moto-split v1.42.1 navigation notification diagnosis

Date: 2026-12-06

Device: HONOR `PPG-AN00`, Android 17.

Amap: `17.05.0.2005`.

## Observed behavior

- Real Amap voice guidance was active.
- Amap had an ongoing navigation notification:
  `android.title=高德地图`, `android.text=正在导航`,
  `com.autonavi.minimap.navigating=true`.
- The moto assistant notification listener was connected and approved.
- `getActiveNotifications()` returned no `com.autonavi.minimap` record.
- App-side notification filters were removed, notification permission was
  re-approved, sensitive-notification access was enabled, and app data was reset
  and restored from backup. The navigation notification remained unavailable.

## Conclusion

The current HONOR/Amap combination does not expose its navigation notification to
third-party notification listeners. Amap 17.05 also did not emit the legacy
`AUTONAVI_STANDARD_BROADCAST_SEND` broadcast during real navigation.

The app therefore cannot obtain road, maneuver, distance, ETA, lane or traffic
light fields from these public channels without either:

1. using a compatible Amap version that emits navigation data;
2. integrating an authorized Amap navigation SDK/interface; or
3. using a visible-screen fallback, which cannot continue to update after the
   phone screen is turned off.

The app continues to show an unavailable state instead of fabricating data.

## Build

- Version: `1.42.1-smart`, version code `53`.
- Unit tests and debug APK build pass.

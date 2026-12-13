# AMap LinkSDK traffic-light data

Verified on 2026-12-13 with AMap `17.05.0.2005` on HONOR `PPG-AN00`.

## Captured frame

Live navigation emitted `bizType=113` messages containing an undocumented
`type=12` record while approaching a traffic light:

```json
{
  "eventType": 26035,
  "commonInfos": [
    {
      "linkId": "5130191182481065081",
      "remainDis": 6342,
      "pos": {
        "lon": 114.386644,
        "lat": 30.441066
      },
      "statusInfos": [
        {
          "status": 2,
          "remainTime": 17,
          "mainAction": 1,
          "showType": 0
        }
      ]
    }
  ]
}
```

The same record arrived approximately once per second and `remainTime`
decreased continuously: `17, 16, 15, 14, 13, 12, 11, 10`.

## Status mapping

The mapping is taken from AMap's own
`com.amap.bundle.wearable.connect.template.utils.TrafficLightUtil` formatter
inside the installed APK:

| LinkSDK `status` | Meaning |
| --- | --- |
| `2`, `3` | red |
| `4`, `5` | green |
| `8` | yellow |
| other | unavailable; do not invent a color |

AMap normalizes those values internally to `redcount`, `greencount`, and
`yellow`, which confirms the mapping.

The captured sample used `status=2`, so it was a red-light countdown.

## Display rules

- Parse `type=12` with the existing LinkSDK navigation provider.
- Use `remainTime` as the authoritative countdown.
- Ignore records with `showType=2`; AMap's own formatter does the same.
- Keep the traffic-light value for at most three seconds. If `type=12`
  stops arriving, hide it instead of continuing to decrement stale data.
- Do not extend the route-data freshness timestamp for signal-only updates.
- Keep the separately supplied `routeRemainLightCount` as a fallback label
  such as `沿途 13 个红绿灯`; it does not identify the current signal color.
- Prefer a valid current-signal value over `routeRemainLightCount` in monitor
  and dashboard UI.

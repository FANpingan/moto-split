#!/usr/bin/env python3
"""Inspect captured AMap LinkSDK JSONL for guidance/location speed values."""

from __future__ import annotations

import json
import sys
from pathlib import Path


def main() -> int:
    if len(sys.argv) != 2:
        print(f"usage: {Path(sys.argv[0]).name} AMAP_LINK_JSONL")
        return 2

    guidance_speeds: list[dict[str, object]] = []
    location_speeds: list[dict[str, object]] = []
    for raw_line in Path(sys.argv[1]).read_text(encoding="utf-8").splitlines():
        try:
            record = json.loads(raw_line)
            payload = json.loads(record["raw"])
            items = json.loads(payload["datas"])
        except (KeyError, TypeError, ValueError):
            continue
        for item in items:
            data = item.get("data")
            if item.get("type") == 4 and isinstance(data, dict):
                speed = data.get("speed")
                if isinstance(speed, (int, float)) and speed != 0:
                    guidance_speeds.append(
                        {
                            "speed": speed,
                            "averageSpeed": data.get("averageSpeed"),
                            "segmentRemainDist": data.get("segmentRemainDist"),
                            "routeRemainDist": data.get("routeRemainDist"),
                            "routeRemainTime": data.get("routeRemainTime"),
                        }
                    )
            elif item.get("type") == 16 and isinstance(data, str):
                try:
                    location = json.loads(data)
                except ValueError:
                    continue
                speed = location.get("speed")
                if isinstance(speed, (int, float)) and speed != 0:
                    location_speeds.append(
                        {
                            "speed": speed,
                            "heading": location.get("heading"),
                            "timestamp": location.get("timestamp"),
                        }
                    )

    print("guidance_speeds=", guidance_speeds[:20])
    print("location_speeds=", location_speeds[:20])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

# moto助手 v1.52.1

发布日期：2026-12-13

本版本发布 ESP32-C3 无线投屏与导航助手及 Android 控制端，不包含 ShutterPal
源码、资源、页面或品牌内容。

## 主要功能

- ESP32-C3 通过 UDP v5 接收手机生成的 240x240 画面并在 GC9A01 圆屏显示。
- Android 支持整屏镜像、导航副屏、熄屏自动接力和后台导航采集。
- 接入高德 LinkSDK，解析道路、转向、距离、车道和实时红绿灯。
- `type=12` 红绿灯状态支持红灯、绿灯、黄灯及真实倒计时。
- 车道页使用完整官方车道图标，并区分不可走、可走和推荐状态。
- 智能取景支持自由构图、按应用自动切换和矩形宽高独立调整。
- App 使用浅色 iOS 风格界面：首页、设备、取景三栏，右上角关于入口。

## 发布文件

- `moto-assistant-v1.52.1.apk`
- `moto-split-esp32c3-app-v1.52.1.bin`

## 校验值

Android APK SHA-256:

```text
9D636E4F08E54B187D52BAE6DEEFBF00DF8B707235574802D339BD86A9A82540
```

ESP32 固件 SHA-256:

```text
FD7A3CE2786B65A3E5922E1C8C8584BEFD7FFEA2A1A07724D7CB16B64593EBDD
```

## 版权说明

Copyright © 2026 FANpingan. All rights reserved.

本项目仅按 PolyForm Noncommercial License 1.0.0 提供非商业使用。任何商业使用、
预装、销售、收费部署或产品集成都必须事先获得 FANpingan 的单独书面授权：

- [许可证](../LICENSE)
- [商业授权说明](../COMMERCIAL-LICENSE.md)

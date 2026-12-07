# 圆屏导航 UI 1.46

## 实际渲染架构

这块 ESP32-C3 固件不是 LVGL 应用，而是 GC9A01 240x240 流媒体接收端。
因此圆屏导航 UI 仍在手机端按 240x240 精确绘制，再通过现有 UDP v5
块协议发送到 ESP32：

```text
高德 LinkSDK / 广播 / 通知
        ↓
NavigationStateCoordinator
        ↓
Android 240x240 Presentation
        ↓  RGB332/RGB565 tile blocks
ESP32-C3 UDP v5
        ↓
GC9A01 240x240
```

这样保留现有导航解析和通信代码，也避免在 4 MB Flash、无 PSRAM 的
ESP32-C3 上新增 LVGL、全屏 framebuffer 和中文字库。

## 页面结构

- 背景：纯黑 `#000000`。
- 时间：顶部居中，设备本地 24 小时时间。
- 转向：白色 Canvas 路径和实心箭头，包括直行、左右转、左右前方、掉头、
  汇入、驶出和终点。
- 距离：大于 300 m 为绿色，101-300 m 为琥珀色，0-100 m 为红色。
- 道路：暖黄色，最多显示 9 个 Unicode 字形，超出后省略。
- 底部摘要：有有效红绿灯倒计时时显示信号灯圆点和秒数；否则显示全程剩余
  里程和预计时间。
- 车速：只在 `currentSpeedKph` 有效且处于 0-400 km/h 时显示，不伪造成
  `0 km/h`。

导航页不显示页面圆点、标题、调试控件或宣传元素。通知和媒体页仍保留在
现有左右滑动页面中。

## 数据映射

| UI 字段 | 现有数据 |
|---|---|
| 时间 | `LocalTime.now()` |
| 转向箭头 | `NavigationState.maneuver` |
| 下一动作距离 | `NavigationState.maneuverDistanceMeters` |
| 道路名 | `nextRoad`，为空时回退到 `currentRoad` |
| 剩余里程 | `NavigationState.remainingDistanceMeters` |
| 剩余时间 | `NavigationState.remainingDurationSeconds` |
| 红绿灯 | `TrafficLightState.countdownSeconds/color`，过期即隐藏 |
| 车速 | LinkSDK `type=4.data.speed` 或 `type=16.data.speed` |

高德 LinkSDK 当前只稳定提供“沿途剩余红绿灯数量”，没有可靠灯色和倒计时时
不会编造，底部按规范显示剩余里程和时间。

## 亮屏与熄屏切换

- 手机亮屏：继续发送原有整屏或自由取景视频。
- 手机熄屏：创建 240x240 `ESP32Navigation` 虚拟屏并发送新导航 UI。
- 手机重新亮屏：释放导航虚拟屏并恢复原传屏画面。

Android 不再向固件发送“固件内置导航页”的有效导航包。ESP32 固件 v1.30.0
同时增加 12 秒导航输入超时：旧导航包停止后会自动恢复视频画面，避免单个
UDP 包丢失导致屏幕永久停在旧导航页。

## 当前验证

- Android 单元测试通过。
- Android Debug APK 构建通过。
- ESP-IDF v6.1.1 固件构建通过。
- 最新固件已烧录至 ESP32-C3，Flash 校验通过。
- 真实高德导航下验证 LinkSDK 道路、转向、距离和剩余信息更新。
- `Dozing` 时 `dashboard.active=true`，240x240 导航帧持续发送。
- 亮屏后 `dashboard.active=false`，原 `ESP32Mirror` 虚拟屏恢复。

实际虚拟屏输出：

![圆屏导航 UI 1.46](screenshots/round-nav-ui-1.46.png)

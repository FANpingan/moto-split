# moto助手 Android 功能迁移清单

本清单用于把当前投屏 App 的完整功能迁移到另一个 Android 工程。

## 1. 核心源码

将以下包整体复制到目标工程，或先修改包名后整体迁移：

```text
android/app/src/main/java/com/esp32/mirror/
```

主要模块：

- `MirrorService.kt`：MediaProjection 采集、智能取景、UDP v5 视频发送、导航副屏
  虚拟显示和 ESP32 控制通道。
- `NavigationCaptureService.kt`：不依赖录屏的后台导航采集前台服务。
- `AmapLinkNavigationProvider.kt` / `AmapLinkProtocol.kt`：高德 LinkSDK 连接、
  Binder 握手和导航数据解析。
- `AmapBroadcastNavigationProvider.kt` / `AmapBroadcastParser.kt`：高德广播解析。
- `MirrorNotificationListenerService.kt` / `AmapExtraScreenParser.kt`：通知读取和
  导航通知兜底。
- `MirrorAccessibilityService.kt`：远程触控和前台应用识别。
- `NavigationStateCoordinator.kt` / `NavigationData.kt`：多来源导航状态合并。
- `NavigationDashboardPresentation.kt`：240×240 导航副屏 UI。
- `profile/`、`viewport/`、`ViewportOverlayService.kt`：智能取景和应用配置。
- `ui/UiTheme.kt`、`MainActivity.kt`：设置、设备、取景和支持页面。

## 2. Android Manifest

迁移以下组件和权限：

- `MirrorService`
- `NavigationCaptureService`
- `ViewportOverlayService`
- `MirrorAccessibilityService`
- `MirrorNotificationListenerService`

权限、前台服务类型、无障碍配置和通知监听声明必须一并迁移。不要只复制 Kotlin
源码，否则服务无法启动。

## 3. 资源

- `res/drawable-nodpi/lane_pdf_0.png` 至 `lane_pdf_48.png`：完整车道图标状态。
- `res/drawable-nodpi/wechat_support_qr.png`、`alipay_support_qr.jpg`：支持页收款码。
- `res/xml/accessibility_service_config.xml`：无障碍服务配置。
- `res/values/strings.xml`、`colors.xml` 和 launcher 资源。

车道图标转换脚本位于 `tools/convert_lane_icons.ps1`。

## 4. 构建配置

目标工程需要：

- `minSdk 26`
- `targetSdk 35`
- Kotlin 1.9.x 或兼容版本
- Java/Kotlin JVM target 17
- `org.json` 仅用于 JVM 单元测试；Android 运行时使用系统 `org.json`

迁移后先修改 `namespace`、`applicationId`、`R` 引用和源码包名，再检查
`AndroidManifest.xml` 中的组件类名。

## 5. 验证顺序

1. 编译 Debug APK。
2. 启动 App，确认自动请求录屏权限。
3. 确认后台导航采集前台服务运行。
4. 确认 ESP32 能收到手机传屏和导航副屏。
5. 开启通知读取与无障碍权限，验证导航数据和远程触控。
6. 用真实高德导航验证车道图片、方向和推荐高亮。
7. 执行 `testDebugUnitTest` 和 `lintDebug`。

ESP32 固件、UDP v5 协议和 App 源码是独立部分；如果目标 App 没有对应固件，
还需要迁移或兼容现有 ESP32 接收端协议。

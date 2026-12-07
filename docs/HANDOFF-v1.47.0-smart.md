# moto-split / moto助手交接文档

更新日期：2026-12-08

## 1. 当前目标

在执行附件中的 NaviCN 方案 2：4 秒全屏大车道强提醒。

固定产品行为：

- 手机亮屏：维持原有实时传屏。
- 手机熄屏：显示圆屏导航副屏。
- 普通导航 `NORMAL`：白色大转向箭头、距离、道路名、有效红绿灯倒计时、
  剩余里程/时间和真实车速；不再显示常驻小车道条。
- 车道提醒 `LANE_FOCUS`：真实有效车道数据首次出现、导航步骤变化或推荐
  车道实质变化时，显示约 4 秒的大车道卡片，然后自动恢复 `NORMAL`。
- 相同车道数据每秒重复到达时，不重新触发，也不延长截止时间。
- 没有真实车道方向时不进入 `LANE_FOCUS`，不猜测推荐车道。

## 2. 项目与硬件

- 工程：
  `E:\esp32\1.28inch_ESP32-2424S012\projects\screen_mirror`
- MCU：ESP32-C3，单核 160 MHz
- Flash：4 MB，无 PSRAM
- 屏幕：GC9A01，240x240，RGB565，SPI
- 引脚：SCLK GPIO6、MOSI GPIO7、DC GPIO2、CS GPIO10、背光 GPIO3
- 触摸：CST816D，I2C 0x15，SDA GPIO4、SCL GPIO5、RST GPIO1、INT GPIO0
- ESP-IDF：v6.1.1
- 板卡串口：`COM19`
- 手机：HONOR PPG-AN00，Android 17
- 高德：17.05.0.2005

## 3. 关键架构

当前固件不是 LVGL 工程，而是 GC9A01 视频流接收端。导航 UI 由 Android
按 240x240 精确绘制，再通过现有 UDP v5 块协议发送到 ESP32：

```text
高德 LinkSDK / 广播 / 通知
        ↓
NavigationStateCoordinator
        ↓
Android 240x240 Canvas
        ↓ UDP v5 RGB332/RGB565 blocks
ESP32-C3 GC9A01
```

因此：

- 没有新增 LVGL。
- 中文字体由 Android 系统字体渲染。
- ESP32 不需要加载中文字库或完整导航 framebuffer。
- 原有 UDP 分片、压缩、关键帧、缺包修复和 ESP32 固件协议保持不变。

## 4. 本轮车道功能实现

### 4.1 车道数据

`LaneGuidance` 现在同时保留：

```kotlin
data class LaneGuidance(
    val directions: List<Int>,
    val laneDirections: List<List<Int>>,
    val selectedIndex: Int,
    val recommendedIndices: List<Int>,
    val rawText: String
)
```

- `laneDirections` 按道路从左到右保存每条车道的方向组合。
- `recommendedIndices` 支持任意多条推荐车道。
- LinkSDK 数据来自 `type=14`：
  - `backLane/frontLane` 映射每条允许方向。
  - `optimalLane[i] != 255` 标记第 i 条车道为推荐。
- 广播 JSON 车道数据支持 `selected`、`active`、`recommended`。
- 如果推荐数组全部为 255，界面显示“前方车道指引”，全部车道灰色，
  不会把第一条车道擅自标绿。

主要文件：

- `AmapLinkProtocol.kt`
- `AmapBroadcastParser.kt`
- `NavigationData.kt`

### 4.2 4 秒状态机

`RoundNavLaneFocusController.kt` 负责纯状态逻辑：

- 首次真实有效车道出现时立即进入 `LANE_FOCUS`。
- 默认持续 4000 ms。
- 车道签名包含：
  - 当前 maneuver。
  - nextRoad。
  - 车道数量、顺序、方向组合。
  - 推荐车道索引。
- 签名不包含距离、车速、ETA、红绿灯秒数。
- 推荐车道或导航步骤改变时立即重置 4 秒。
- 普通车道方向抖动需要稳定 400 ms 以上，才认为发生实质变化。
- 4 秒过期后保留最近触发签名，同样数据继续刷新不会再次弹出。
- 导航结束、暂停、过期、车道失效或离开导航页时立即取消。

重要：实机曾发现高德 `type=14` 每秒在 3/4/5 条车道之间抖动。早期实现
会因此每秒重启提醒，现已用上述稳定确认解决。不要删除该防抖逻辑。

### 4.3 画面实现

`NavigationDashboardPresentation.kt` 现在包含：

- 普通导航：原有大箭头、距离颜色分级、黄路名、剩余信息、灯秒和车速。
- 全屏车道页：
  - 时间 y=26。
  - 标题 y=43。
  - 车道卡片 y=65，高 69，最大总宽约 196 px。
  - 1-8 条车道自适应宽度。
  - 最多多条绿色推荐车道。
  - 复合方向箭头：直行、左右、左右前方、掉头、汇入、驶出和组合方向。
  - 简短动作 y=158。
  - 大距离 y=200。
  - 路名 y=221。
- UI 只创建一次，所有 Paint/Path 复用，没有每秒重建 View。
- 导航页不绘制旧的常驻小车道条。

## 5. 验证结果

最终构建：

- Android：`1.47.0-smart`，versionCode 58。
- Android 单元测试：69，0 failures，0 errors。
- Android Lint：0 errors，27 个既有样式/本地化警告。
- Android APK：1,258,900 bytes。
- APK SHA-256：
  `83844995B257194246C5D1A1079DDBD199F57E0022CB490E56F196D6EDA2F348`
- ESP-IDF 固件构建成功。
- ESP32 固件：v1.30.0，918,032 bytes。
- 固件 SHA-256：
  `FD7A3CE2786B65A3E5922E1C8C8584BEFD7FFEA2A1A07724D7CB16B64593EBDD`

实体验证：

- 最新固件已烧录到 `COM19`，写入和校验成功。
- 手机亮屏恢复普通传屏，熄屏 `dashboard.active=true`。
- ESP32 串口确认持续收到 UDP 视频帧，平均处理约 44-47 ms/帧。
- 当前高速路段没有有效车道方向，因此最终版本正确停留在 `NORMAL`。
- 城市路段曾收到真实 LinkSDK 车道数据，并暴露了车道数量每秒抖动问题。

注意：最后一次加入防抖和广播推荐解析后，APK 已重新构建，但用户中断了
安装步骤。当前手机里可能是稍早的 `1.47.0` 构建；新对话应先安装工程根目录
的最新 APK。

## 6. 当前 Git 状态

- 分支：`main`
- 本交接文档提交前基础 HEAD：`cf5fe3e`
- 本轮开始前已有 2 个本地提交尚未推送。
- 本次只应本地提交，不推送开源平台。
- 交接 commit 的最终 HEAD 以对话回复或 `git rev-parse --short HEAD` 为准。

## 7. 新对话优先步骤

1. 安装工程根目录最新 `moto-assistant-debug.apk`。
2. 确认 `Android 1.47.0-smart` 和 APK SHA-256。
3. 连接 `xshixiong`，启动“后台采集导航”和“开启熄屏接力”。
4. 找一段有真实车道指引的城市道路或高德模拟导航。
5. 验证：
   - 首次有效车道出现后立即进入大车道页。
   - 推荐车道绿色，其他灰色。
   - 组合方向箭头正确。
   - 相同数据每秒重复时不重新触发。
   - 推荐车道变化时重新显示 4 秒。
   - 4 秒后使用最新距离/速度/灯秒恢复普通页。
   - 高速或无车道数据时保持普通页。
6. 捕获一张实际 `LANE_FOCUS` 虚拟屏截图，更新测试记录。

## 8. 命令

Android 构建：

```powershell
cd E:\esp32\1.28inch_ESP32-2424S012\projects\screen_mirror\android
$env:JAVA_HOME='C:\Program Files\Android\openjdk\jdk-21.0.8'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
$env:GRADLE_USER_HOME='C:\Users\fpa\AppData\Local\Temp\screen-mirror-gradle-round-nav'
.\gradlew.bat --no-daemon testDebugUnitTest assembleDebug lintDebug
```

Android 安装：

```powershell
adb install -r E:\esp32\1.28inch_ESP32-2424S012\projects\screen_mirror\moto-assistant-debug.apk
```

固件构建和烧录：

```powershell
cd E:\esp32\1.28inch_ESP32-2424S012\projects\screen_mirror
.\activate-idf.ps1
idf.py build
idf.py -p COM19 -b 460800 flash
```

虚拟屏抓图：

```powershell
adb shell dumpsys SurfaceFlinger --display-id
adb shell screencap -p -d <ESP32Navigation_display_id> /sdcard/nav.png
adb pull /sdcard/nav.png .\nav.png
```

## 9. 已知风险与未完成项

- 最终防抖构建尚未在真实车道变化场景复测，只完成了状态机单元测试。
- 尚无最终 `LANE_FOCUS` 实机截图。
- 当前高速测试没有真实车道方向，因此不能把普通截图当作车道提醒验证。
- 高德不同版本可能返回不同车道枚举；未知代码目前不会编造箭头或推荐。
- 红绿灯实时倒计时只有在手机明确提供有效灯色和秒数时显示。
- 模拟导航速度可能返回 480 km/h，超出 0-400 合理范围，当前会隐藏车速。

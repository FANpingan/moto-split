# ESP32-C3 240x240 Screen Mirror

这是一个纯传屏版本：ESP32-C3 建立 Wi-Fi 热点，Android 手机把当前屏幕缩放成
240x240 画面，通过聚合 UDP 发送到开发板，GC9A01 屏幕直接显示。

低延迟模式使用 RGB332，并把多个变化图像块合并到同一个 UDP 数据包中发送。开发板
不会把一个 20x20 色块当成一个网络数据包，从而显著减少包数量、丢包和缺块。

它不运行时钟、鱼姬、DeepSeek 余额或内置地图。原来的
`wifi_status` 工程仍完整保留，没有和本工程混在一起。

## 已验证的硬件

- 开发板：ESP32-2424S012N/C
- SoC：ESP32-C3，单核 160 MHz
- Flash：4 MB，无 PSRAM
- 屏幕：GC9A01，240x240 圆形 IPS
- 屏幕引脚：SCLK GPIO6、MOSI GPIO7、DC GPIO2、CS GPIO10、背光 GPIO3
- USB 串口：COM19（以本机当前枚举为准）
- ESP-IDF：`E:\Espressif\frameworks\esp-idf-v6.1.1`

## 目录

- `main/main.c`：Wi-Fi 热点、聚合 UDP 接收、TCP 兼容路径和连接状态
- `main/mirror_display.c`：GC9A01 驱动和状态页
- `main/mirror_protocol.h`：手机与 ESP32 之间的 20 字节帧头
- `android/`：Android 屏幕采集和发送 App
- `projects/wifi_status`：原时钟、鱼姬、余额和导航工程
- `projects/wifi_status_clock_pet_backup`：原工程源码备份
- `projects/wifi_status_clock_pet_backup_2026-11-24.zip`：原工程压缩备份

## 烧录传屏固件

在 PowerShell 中运行：

```powershell
cd E:\esp32\1.28inch_ESP32-2424S012\projects\screen_mirror
. .\activate-idf.ps1
idf.py build
idf.py -p COM19 -b 460800 flash
idf.py -p COM19 monitor
```

启动日志应包含：

```text
AP SSID=ESP32-MIRROR address=192.168.4.1 tcp_port=81
UDP fast path listening on port 81
```

按 `Ctrl+]` 退出串口监视器。

## 安装 Android App

已生成的安装包位于：

```text
ESP32-Screen-Mirror-debug.apk
```

原始构建输出仍在 `android\app\build\outputs\apk\debug\app-debug.apk`。

手机开启 USB 调试并连接电脑后可运行：

```powershell
adb install -r E:\esp32\1.28inch_ESP32-2424S012\projects\screen_mirror\android\app\build\outputs\apk\debug\app-debug.apk
```

也可以直接把 APK 发到手机安装。Android 首次安装时会提示允许安装未知来源应用。

重新构建 APK：

```powershell
cd E:\esp32\1.28inch_ESP32-2424S012\projects\screen_mirror\android
$env:JAVA_HOME='C:\Program Files\Android\openjdk\jdk-21.0.8'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat assembleDebug
```

## 使用

1. 开发板启动后显示 `WAITING FOR PHONE`。
2. 手机连接热点 `ESP32-MIRROR`，密码 `mirror1234`。
3. Android 提示该热点不能上网时，选择继续保持连接，并使用移动数据上网。
4. 打开 `ESP32 Screen Mirror`，保持地址 `192.168.4.1`、端口 `81`。
5. 点击“开始传屏”，允许系统屏幕录制。
6. 打开导航 App。导航需要网络时，确认手机仍连接 ESP32 且移动数据可用。
7. 从通知栏可以停止传屏。

默认启用中央裁切和 RGB332 极速模式，优先降低导航画面的延迟。选择“完整画面适配”
可以查看手机完整屏幕，但圆形屏两侧或上下会出现较大的黑色区域。手机横屏后再开始
传屏，通常更适合导航。画面会相对圆形屏中心向下偏约 2%（5 像素）。如果更重视
颜色精度，可以关闭“极速模式”，改用 RGB565。

如果颜色正确但红蓝颠倒，勾选“红蓝互换”后重新开始传屏。

没有手机时，也可以在已连接 ESP32 热点的电脑上运行内置测试画面：

```powershell
python tools\send_test_pattern.py --host 192.168.4.1
```

画面包含红、绿、蓝、白四个色块和一条移动的黄色竖线，可用于检查网络、颜色和刷新。

## 配置热点和端口

当前生效值在 `sdkconfig`，默认值在 `sdkconfig.defaults`：

```text
CONFIG_APP_MIRROR_AP_SSID="ESP32-MIRROR"
CONFIG_APP_MIRROR_AP_PASSWORD="mirror1234"
CONFIG_APP_MIRROR_TCP_PORT=81
```

可以直接修改这两个文件，也可以运行 `idf.py menuconfig`，然后重新编译。热点密码
必须是 8 到 63 个字符。修改端口后，Android App 中的端口也要保持一致。

## 传屏协议

UDP 和旧版 TCP 兼容路径共用端口 `81`。Android App 使用协议 v3：

```text
0   char[4]  "MIRU"
4   uint16   protocol version = 3
6   uint16   pixel format（1=RGB565，2=RGB332）
8   uint32   frame sequence
12  uint8    datagram index
13  uint8    datagram count
14  uint16   本包 record 数量
16  uint32   本包负载字节数
20  连续排列的多个 tile record
```

每个 tile record 包含 `x、y、width、height` 和像素。一个 UDP 包通常装入多个
tile record，避免逐色块发包。开发板逐记录更新对应区域，不保存完整帧缓冲，适合
这块没有 PSRAM 的 ESP32-C3。

## 常见问题

- 屏幕一直显示等待：确认手机连接的是 `ESP32-MIRROR`；电脑连接热点后可以
  `ping 192.168.4.1`，或运行上面的测试画面脚本。
- 点击开始后没有画面：查看串口日志是否出现 `phone connected` 和
  `first mirror frame`；同时允许 App 的屏幕录制和通知权限。
- 画面红蓝颠倒：在 App 中勾选“红蓝互换”。
- 画面只有中间一条：关闭导航旋转锁定，把手机横屏；中央裁切开启时效果通常最好。
- 打开导航后传屏断开：关闭手机的自动切换网络功能，允许 ESP32 热点保持连接，并
  使用移动数据进行导航。
- 息屏或切后台后停止：关闭针对本 App 的省电限制；App 使用前台服务，但部分手机
  厂商仍会强制清理后台。
- Android 14 及以上每次启动都要确认屏幕录制：这是系统安全策略，无法在普通 App
  中永久绕过。

## 恢复原时钟/鱼姬工程

原始工程没有被删除。需要恢复时直接进入：

```powershell
cd E:\esp32\1.28inch_ESP32-2424S012\projects\wifi_status
. .\activate-idf.ps1
idf.py -p COM19 -b 460800 flash
```

如果主工程以后被修改，也可从 `wifi_status_clock_pet_backup_2026-11-24.zip` 恢复。

## 当前验证状态

- ESP-IDF 固件已针对 ESP32-C3 编译通过并烧录到 COM19。
- 真机启动日志确认 GC9A01 初始化成功、热点为 `ESP32-MIRROR`、地址为
  `192.168.4.1`、TCP 端口为 `81`。
- 启动后内部 8 位堆空闲约 192 KB，最大连续块约 112 KB。
- Android Debug APK 已构建并通过 APK 签名校验。
- Android v17 的聚合 UDP 发送和向下 2% 构图已在 Honor 手机上安装。此前的设备
  日志确认持续收到 `MIRU` 帧；新版构图和长时间稳定性仍需人工目视验收。

# moto-split / moto助手

ESP32-C3 240x240 无线传屏与导航助手。设备热点为 `xshixiong`，默认开放连接、
无密码。

![moto助手图标](assets/branding/moto-assistant-icon.png)

这是一个支持动态视野和反向触控的传屏版本：ESP32-C3 建立 Wi-Fi 热点，Android
手机把当前屏幕按视野参数裁剪、缩放成 240x240 画面，通过聚合 UDP 发送到开发板，
GC9A01 屏幕直接显示。圆盘触摸事件通过独立 UDP 控制通道返回手机，由 Android
`AccessibilityService` 执行单击、滑动和长按。

低延迟模式使用 RGB332，并把多个变化图像块合并到同一个 UDP 数据包中发送。开发板
不会把一个 20x20 色块当成一个网络数据包，从而显著减少包数量、丢包和缺块。

协议 v5 继续借鉴 ESP-EFC-CODEC 的“块操作”思想：手机先判断每个变化块最适合的
编码，纯色块只发一个颜色字节，少量颜色块发送小调色板和位压缩索引，颜色复杂或
照片区域自动回退原始 RGB332。这里没有引入 EFC 解码库，也不需要额外 framebuffer；
因此能降低 UI、导航和图标画面的流量，同时保留原来的 UDP 分片、关键帧和缺包修复。

Android v1.34 和固件 v1.28 增加接收端反馈：

- ESP32 按帧回传处理耗时、分组数和缺包数。
- 手机据此动态调整帧间隔和 UDP 包间隔。
- 少量缺包时，手机从最近两帧缓存中只补发缺失数据包。
- 只有缺包过多、缓存已失效或选择性重传没有解决时才请求完整关键帧。

它不运行时钟、鱼姬、DeepSeek 余额或内置地图。原来的
`wifi_status` 工程仍完整保留，没有和本工程混在一起。

## 已验证的硬件

- 开发板：ESP32-2424S012N/C
- SoC：ESP32-C3，单核 160 MHz
- Flash：4 MB，无 PSRAM
- 屏幕：GC9A01，240x240 圆形 IPS
- 屏幕引脚：SCLK GPIO6、MOSI GPIO7、DC GPIO2、CS GPIO10、背光 GPIO3
- 触摸：CST816D 单点电容触摸，I2C 地址 `0x15`
- 触摸引脚：SDA GPIO4、SCL GPIO5、RST GPIO1、INT GPIO0
- USB 串口：COM19（以本机当前枚举为准）
- ESP-IDF：`E:\Espressif\frameworks\esp-idf-v6.1.1`

## 目录

- `main/main.c`：Wi-Fi 热点、聚合 UDP 接收、视野握手、TCP 兼容路径
- `main/touch_input.c`：CST816D 采样、手势识别和操作模式状态机
- `main/mirror_control.c`：ESP32 到 Android 的轻量 UDP 控制通道
- `main/mirror_display.c`：GC9A01 驱动和状态页
- `main/mirror_protocol.h`：视频协议和视野版本字段
- `ViewportController.kt`：手机端裁剪、缩放、边界约束和坐标反算
- `MirrorAccessibilityService.kt`：Android 无障碍手势注入
- `android/`：Android 屏幕采集、视野管理和反向控制 App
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
AP SSID=xshixiong address=192.168.4.1 tcp_port=81
UDP fast path listening on port 81
```

按 `Ctrl+]` 退出串口监视器。

## 安装 Android App

已生成的安装包位于：

```text
moto-assistant-debug.apk
```

原始构建输出位于 `android\app\build\outputs\apk\debug\moto-assistant-debug.apk`。

手机开启 USB 调试并连接电脑后可运行：

```powershell
adb install -r android\app\build\outputs\apk\debug\moto-assistant-debug.apk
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
2. 手机连接开放热点 `xshixiong`，无需密码。
3. Android 提示该热点不能上网时，选择继续保持连接，并使用移动数据上网。
4. 打开 `moto助手`，保持地址 `192.168.4.1`、端口 `81`。
5. 点击“开启远程触控权限”，在系统无障碍设置中启用 `moto助手`。
   这一步也允许 App 读取高德地图公开给无障碍服务的导航文字。
6. 点击“开启高德锁屏导航权限”，在系统“通知使用权”中允许 `moto助手`。
   通知通道用于手机锁屏后继续接收高德导航更新；代码只处理高德地图包名，不保存其他通知。
7. 返回 App，点击“开始传屏”，允许系统屏幕录制。
8. 打开需要显示或控制的 App。需要网络时，确认手机仍连接 ESP32 且移动数据可用。
9. 从通知栏可以停止传屏。

默认启用中央裁切和 RGB332 极速模式，优先降低导航画面的延迟。选择“完整画面适配”
可以查看手机完整屏幕，但圆形屏两侧或上下会出现较大的黑色区域。手机横屏后再开始
传屏，通常更适合导航。画面会相对圆形屏中心向下偏约 2%（5 像素）。如果更重视
颜色精度，可以关闭“极速模式”，改用 RGB565。

如果颜色正确但红蓝颠倒，勾选“红蓝互换”后重新开始传屏。

## 圆盘操作

触摸硬件是 CST816D 单点触摸，不支持两指捏合。缩放由右上方的 `ZOOM` 入口配合
单指上下拖动完成。设备启动后默认进入控制模式。

| 位置 / 手势 | 视野模式（VIEW） | 控制模式（CTRL，默认） |
| --- | --- | --- |
| 普通单击 | 点击手机对应位置 | 点击手机对应位置 |
| 单指拖动 | 平移手机取景区域 | 向手机发送同方向滑动 |
| 双击画面 | 复位取景中心和缩放 | 不触发视野复位 |
| 普通区域长按约 5 秒 | 不切换模式 | 进入视野模式 |
| 普通区域连续轻点三次 | 返回控制模式 | 不切换模式 |
| 右上方 `ZOOM` 区域轻点 | 进入/退出缩放调节 | 进入/退出缩放调节 |
| 缩放调节时上下拖动 | 上拖放大、下拖缩小 | 上拖放大、下拖缩小 |

模式切换或缩放状态变化后，画面顶部会短暂显示 `VIEW`、`CTRL` 和 `ZOOM+` 提示。
进入视野模式或三击返回控制模式时，手机会短震一次作为模式切换反馈。
视野模式下单击需要等待约 340 ms 以区分双击，控制模式单击立即发送。所有远程手势
都会校验视野版本，手机端视野已经变化时，旧坐标手势会被丢弃，避免点错位置。

没有手机时，也可以在已连接 ESP32 热点的电脑上运行内置测试画面：

```powershell
python tools\send_test_pattern.py --host 192.168.4.1
```

画面包含红、绿、蓝、白四个色块和一条移动的黄色竖线，可用于检查网络、颜色和刷新。

## 配置热点和端口

当前生效值在 `sdkconfig`，默认值在 `sdkconfig.defaults`：

```text
CONFIG_APP_MIRROR_AP_SSID="xshixiong"
CONFIG_APP_MIRROR_AP_PASSWORD=""
CONFIG_APP_MIRROR_TCP_PORT=81
```

可以直接修改这两个文件，也可以运行 `idf.py menuconfig`，然后重新编译。热点密码
留空时使用开放网络；如果设置密码，必须为 8 到 63 个字符。开放热点会被附近设备
发现，只应在可信环境中使用。修改端口后，Android App 中的端口也要保持一致。

## 传屏协议

UDP 视频和旧版 TCP 兼容路径共用端口 `81`。Android App 使用协议 v5：

```text
0   char[4]  "MIRU"
4   uint16   protocol version = 5
6   uint16   pixel format（1=RGB565，2=RGB332）
8   uint32   frame sequence
12  uint8    datagram index
13  uint8    datagram count
14  uint16   本包 record 数量
16  uint32   本包负载字节数
20  uint32   viewport version
24  uint32   本次会话随机 token
28  uint16   手机反向控制监听端口
30  uint16   保留
32  连续排列的多个可变长度 tile record
```

每个 tile record 使用 `x、y、width、height、encoding` 五字节头。`encoding=0`
表示原始像素，`1` 表示纯色，`2..5` 分别表示 2、4、8、16 色调色板，索引按
低位优先位压缩。一个 UDP 包会装入尽可能多的完整 tile record，绝不拆开单个色块。
开发板把压缩块展开到 DMA 行缓冲，并继续合并同一行的相邻色块刷新 LCD；它不保存
完整 framebuffer，适合这块没有 PSRAM 的 ESP32-C3。固件仍接受旧 Android 的 v4
固定长度记录，方便先后升级两端。

ESP32 从有效视频包学习手机地址、控制端口和会话 token，再从 UDP 端口 `82`
发送 64 字节控制消息。普通触摸消息仍在偏移 20 处携带 5 个浮点参数；扩展消息
`type=9` 表示选择性缺包重传，`type=10` 表示流遥测，二者携带帧序号、分组数、
缺包数和 28 字节缺包位图。断线后只有新视频会话可以重新建立有效控制通道。
控制通道只存在于 WPA2 加密的 ESP32 局域网中。

## Android 权限说明

反向点击、滑动和长按必须使用 Android 官方 `AccessibilityService`。普通应用无法
在没有系统授权的情况下注入全局触摸事件。未开启无障碍权限时，传屏、拖动和缩放
仍可正常使用，但手机上的远程点击和滑动不会执行，状态区会提示权限问题。

无障碍服务会读取高德地图当前提供的窗口文字，通知使用权会读取高德地图的通知标题、
正文和展开文本。两者都只把解析后的方向、距离、时间、道路、灯色和倒计时发给已连接的
ESP32，不把原始窗口树或其他应用通知写入日志或存储。

红绿灯倒计时没有出现在高德导航 SDK 的公开 `NaviInfo` 中；`NaviInfo` 只公开路线剩余
红绿灯数量。当前实现依赖高德 App 在其界面或导航通知中实际提供的倒计时文字。高德版本、
地区、导航模式和手机系统不提供该文字时，屏幕会隐藏红绿灯卡片，不会编造灯色或秒数。
手机锁屏持续更新还取决于高德是否继续更新导航通知，以及系统是否允许 App 在后台运行。

## 常见问题

- 屏幕一直显示等待：确认手机连接的是 `xshixiong`；电脑连接热点后可以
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

- v1.28 固件已通过 COM19 烧录到实体 ESP32-C3，并为各写入分区完成校验。
- 真机启动日志确认 GC9A01 初始化成功、热点为 `xshixiong`、地址为
  `192.168.4.1`、TCP 端口为 `81`，热点为开放网络。
- 启动后内部 8 位堆空闲约 182 KB，最大连续块约 112 KB；CST816D 触摸和 UDP
  控制/导航通道均初始化成功。
- Android Debug APK 已构建并通过 APK 签名校验。
- v1.22 固件与 Android APK 已完成编译；固件增加了触摸释放异常恢复，并限制断流期间的
  控制日志频率，避免单核被日志和失效手势拖死。
- Android v1.24 即使 MediaProjection 不再产生新画面回调，也会通过独立心跳每 1.5 秒
  补发一次完整关键帧；ESP32 重启或
  Wi-Fi 重连后无需用户重新开始传屏即可自动恢复画面。
- ESP32 v1.23 会在 Android 会话 token 变化时重置帧序号，避免 App 重启后新帧被旧
  会话的序号过滤逻辑永久丢弃。
- v1.24/v1.25 将相邻色块合并为更大的 LCD 刷新区域，使用 RGB332 颜色查找表，
  减少逐包内存分配，并把 UDP 包间隔从固定 2 ms 降为亚毫秒级发送节奏。
- Android v1.26 将采帧上限从 20 FPS 提高到约 30 FPS，同时保留单帧发送完成后再
  采集下一帧的背压机制，避免延迟堆积。
- v1.25/v1.27 增加缺包快速修复：ESP32 检测到帧内缺少 UDP 分组后，会立即请求
  Android 补发完整关键帧，正常画面不会增加额外修复流量。
- Android v1.28 将修复请求改为独立原子状态，避免与正在发送的帧发生竞争；普通帧
  使用 1.25 ms、修复帧使用 1.5 ms 的保守包间隔，修复帧重复发送。
- Android v1.29 能识别 ESP32 重启造成的控制消息序号归零，避免板子重启后修复请求
  和触摸命令被旧的去重状态拦截。
- Android v1.30 对至少三分之二画面同时变化的“大重绘帧”自动启用重复发送和更保守
  的包间隔，优先保证打开应用等整屏切换场景完整到达。
- Android v1.31 与固件协议 v5 增加按块选择纯色、调色板或原始 RGB332 的编码；
  普通大重绘不再整帧重复发送，只对强制关键帧和缺块修复帧做冗余发送。
- 真机连续全屏左右滑动压力测试中，20 帧统计窗口的平均处理时间约 4 ms，平均发送
  时间约 45 ms，平均传输 31.8 KB/帧，比未压缩 RGB332 少约 41% 网络字节；
  测试期间未再出现画面处理崩溃或无效协议记录。
- Android v1.32 缓存最近两帧的完整 UDP 分包，ESP32 v1.26 对少量缺包发送位图，
  手机据此选择性重传，并用每帧设备耗时反馈调节发送节拍。
- Android v1.34 和固件 v1.28 增加高德锁屏导航通道：通知使用权提供锁屏后的基础导航
  更新，无障碍服务补充可见界面中的数据；导航协议 v2 增加红/绿/黄灯和剩余秒数，
  ESP32 每秒本地递减倒计时，归零后隐藏，避免显示过期秒数。
- Android v1.34 与固件 v1.28 均已编译通过，APK v2 签名校验通过。v1.28 固件已在
  实体板启动验证；手机端锁屏后高德实际更新频率、红绿灯文字是否存在及双端联动效果
  仍待联合验收。

## 许可证

本项目采用 [PolyForm Noncommercial License 1.0.0](LICENSE)。允许个人学习、
研究、教学和非营利使用，禁止商业用途。该许可证带有非商业限制，因此本项目属于
源码公开项目，不是 OSI 定义的开源软件。
- CST816D 是单点触摸；缩放使用右上角 `ZOOM` 加单指上下拖动，不支持双指。
- 动态视野、反向点击、滑动和长按仍需在实体板、实体手机和已启用的无障碍权限下
  进行最终交互验收。

# 车道图标映射 1.49.0

## 来源与授权

- 来源工程：https://github.com/shuhao1022/Navi-Link
- 源目录：`app/src/main/res/drawable`
- 授权：版权方已明确允许将 `lane_pdf_0–23.png` 转换并集成到
  `moto助手` 非商业版本。
- 授权和归属记录：`THIRD_PARTY_NOTICES.md`

## Navi-Link 映射方式

`LaneLineView` 从高德广播 `EXTRA_DRIVE_WAY` 读取
`drive_way_info[].drive_way_lane_Back_icon`，直接把数值拼成资源名
`lane_pdf_{N}`。它不会把左转、直行、掉头等独立图标组合起来。

`moto助手` 现采用相同规则：

```text
backLane[i] -> lane_pdf_{backLane[i]}.png -> 完整车道图标
```

`optimalLane[i] != 255` 仅负责推荐车道高亮。

## 0–23 图标对应

| 编号 | 完整图标 |
|---|---|
| 0 | 灰色直行 |
| 1 | 灰色左转 |
| 2 | 灰色左转 + 直行 |
| 3 | 灰色右转 |
| 4 | 灰色直行 + 右转 |
| 5 | 灰色掉头方向一 |
| 6 | 灰色左转 + 右转 |
| 7 | 灰色左转 + 直行 + 右转 |
| 8 | 灰色掉头方向二 |
| 9 | 灰色直行 + 掉头 |
| 10 | 灰色直行 + 另一方向掉头 |
| 11 | 灰色左转 + 掉头 |
| 12 | 灰色右转 + 右掉头 |
| 13 | 灰色特殊车道分流 + 直行 |
| 14 | 灰色特殊车道分流 + 掉头组合 |
| 15 | 白色直行 |
| 16 | 白色左转 |
| 17 | 白色左转 + 直行 |
| 18 | 白色右转 |
| 19 | 白色直行 + 右转 |
| 20 | 白色掉头方向一 |
| 21 | 白色左转 + 右转 |
| 22 | 白色左转 + 直行 + 右转 |
| 23 | 白色掉头方向二 |

13/14 属于资源自带的特殊车道组合，当前不拆解其内部线条，直接按完整
PNG 显示。15–23 是 0–8 的白色可走版本。

## 转换

- 源资源：53×70 ARGB PNG。
- 转换后：53×70 透明白色蒙版 PNG。
- 保留原始 alpha 轮廓、抗锯齿与透明留白。
- 0–14 在输出时着普通白色。
- 15–23 在输出时着绿色。
- 推荐车道使用亮绿色并保留绿色卡片高亮。

转换脚本：

```powershell
.\tools\convert_lane_icons.ps1 `
  -SourceDir "E:\esp32\sources\Navi-Link\app\src\main\res\drawable" `
  -OutputDir ".\android\app\src\main\res\drawable-nodpi"
```

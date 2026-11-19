# APRS-IS Feed 1.3.0 发行说明

- 版本：`ext.PLUGIN_VERSION = "1.3.0"`，`ATAK_VERSION = 5.6.0`（civ）
- 版本号在面板标题后以小字显示（`v1.3.0`）
- 本地构建产物：`app/build/outputs/apk/civ/debug/ATAK-Plugin-APRSFeed-1.3.0-<vcs>-1-5.6.0-civ-debug.apk`
- 发布（release）与 TPP 流水线构建：release 变体需要 takrepo 注入 `atak.proguard.mapping`，
  GitHub Actions 只能做 civDebug 冒烟构建，正式发行版由 TPP 流水线签名产出

## 新功能：APRS 紧急告警

从「被动看图」变成「出事会叫你」：APRS 收到紧急语义时，屏幕左下角弹红 / 橙提示、地图上报警台站换成
红色铃铛图标、能点、能响、能振、能留痕，并把完整原文投进 ATAK 消息窗口。

### 触发判据

| 来源 | 判据 | 结果 |
|---|---|---|
| Mic-E 位置包 M7 | 目的地址前 3 字符 bit6 = `000` | 红提示 + 声音 + 振动 + 铃铛图标 |
| Mic-E 位置包 M6 | 前 3 字符 bit6 = `001` | 橙红提示，不发声不振动 |
| APRS 文本消息 | `:呼号 :正文`，正文**前 10 个字符**含 `SOS / MAYDAY / EMERGENCY / HELP`（大小写不敏感） | 红提示 + 声音 + 振动 + 铃铛图标 |

- 状态位算法：`code = (A<<2)|(B<<1)|C`，`status = 7 - code`（`0`→M7，`1`→M6 … `7`→M0）
- 实测帧核对：`ABC-1>344QR8…` → M7；`ABC-1>ST4QQ9…` → M1（在途），不误报；`ABCX-7>STTTY6…` → M0
- 位置包 comment、Object 名里的 SOS **不认**（只认直接寻址文本消息）
- **不做白 / 黑名单**：RF 收到即报，APRS-IS 在设置范围内收到就报；
  紧急判据在「显示呼号」精准过滤**之前**执行，二者互不影响

### 展示

- **左下角自绘提示层**（不依赖 ATAK 告警列表渲染），**最多同时叠 3 条**（按时间保留最新）；
  告警列表与 LOG 仍全量保留，不只显示 3 条
- 两行：第一行「紧急 / 优先 + 呼号」；第二行 Mic-E 显示 `Mic-E Mx + 英文状态`，文本消息显示正文
- 第二行宽度预算 **20**（全角 / 中文按 2、ASCII 按 1，≈10 个汉字），超出补 `…`
- 颜色：**M7 / SOS 红色**（`0xFFFF3B30`），**M6 橙红色**
- 地图：报警台站**自己的 marker** 换成「红圆白铃铛」图标（`res/drawable/ic_alert_bell.png`，42×42 px 透明底），
  呼号文字转红；同一台站恢复非紧急状态即还原图标与颜色。**不新增独立告警 marker**
- 点击：`panZoomTo`，视野宽约 **1 km**；条目不清除，可重复点；Mic-E 无坐标条目照常显示，点击不居中

### 声音 / 振动 / 通知

- **M7 与 SOS**：首帧立即响，响 **5 声、间隔 1 秒**，同时振动
- **节流按呼号各自 3 分钟**：不同呼号互不影响（`ABC-1` 与 `ABC-2` 各响各的），同一呼号 3 分钟内不重复响
- **M6 只提示，不发声不振动**
- 报警音三选：`内置双音`（`res/raw/alarm_twotone.wav`，默认）/ `内置脉冲`（`res/raw/alarm_pulse.wav`）/
  `系统提示音（系统需要开启声音通知权限）`（`RingtoneManager` 通知音）
- 声道：报警音走 **`AudioAttributes.USAGE_MEDIA`（媒体通道）**，系统通知那条本身**无声**
- ATAK 消息窗口：完整原文投到专用会话 **「APRS 紧急告警」**，会话标题正常、每条报警都在

### 坐标兜底

SOS 文本报文本身不带坐标，按以下顺序取：

1. 同呼号告警条目里已有的坐标（Mic-E 帧自带的位置）
2. 地图上该台站最后一次上报的位置（`AprsIsMapDisplay.lastPosition`，呼号含 SSID 精确匹配）

命中第 2 种时正文标注 **「（地图上次位置）」**，并在条目上记住这份坐标的来源，
**保证每条 SOS 文本报警都带这句标注**（不是只标第一条）。两处都没有则不标注、点击不居中。

### 撤除与老化

- M7：同一台站发来**非紧急** Mic-E 帧 → 该条立即撤销，并还原地图图标与颜色
- 告警条目（M7 / M6 / SOS 一致）：**10 分钟**未更新即消失，每 20 秒清理一次；地图台站仍按面板老化时间

### LOG

- M7 / SOS 行：**红色**；M6 行：**橙红色**（行首埋控制字符 `\u0002` / `\u0003`，
  面板渲染成 `ForegroundColorSpan`，原始文本仍完整保存在环形缓冲里）
- 另外每个文本消息先写一条灰色旁注「收到消息 呼号→呼号: 正文」，便于区分「报文没进来」与「关键词没命中」

### 设置面板「紧急告警」

四个开关 + 一个下拉，全部中文文案、默认全开：

1. 收到 Mic-E 紧急(M7) / 优先(M6) 时报警
2. 收到含 SOS / MAYDAY / EMERGENCY / HELP 的文本消息时报警
3. 报警发声（响 5 次，间隔 1 秒；勿扰时静音）
4. 报警振动
5. 报警音：内置双音 / 内置脉冲 / 系统提示音（系统需要开启声音通知权限）

**地图图标与消息窗口推送固定开启**，面板不再提供这两个总开关，也不再提供测试按钮。

## 本版一并修掉的两个问题

| 问题 | 现象 | 修复 |
|---|---|---|
| 会话标题 `<unknown>` | 消息列表里会话名显示 `<unknown>` | 会话 `conversationId` 用固定 UUID、与显示名分离；Groups 行按「uid ≠ name」写入，`createdLocally=true`，标题能正常解析 |
| 会话只显示第一条 | 点进会话只看到最早一条，后续报警不出现 | 新消息广播改走 ATAK 自己的 **`AtakBroadcast`**（进程内 LocalBroadcastManager 通道），此前用 `Context.sendBroadcast` 系统广播，`ChatManagerMapComponent` 的接收端根本收不到 |

## 代码改动

| 文件 | 改动 |
|---|---|
| `ax25/AprsParser.java` | `AprsPosition.micEStatus`（-1 = 非 Mic-E）；`parseMicE` 读目的地址 A/B/C 状态位；NO GPS 不再整包丢弃 |
| `AprsIsClient.java` | 透传 `micEStatus`；`Listener.onMessage` / `onMicEEmergency` 两个 default 方法 |
| `AprsFeedLineRouter.java` | 过滤前派发 Mic-E 状态；新增 `parseMessageLine`（时间戳前缀 / 三跳 `}` 拆包）→ `onMessage` |
| `AprsEmergencyAlerts.java`（新） | 告警引擎：条目、左下提示层、声音（按呼号节流）、振动、通知、聊天库注入、老化、坐标兜底 |
| `AprsIsManager.java` | 接 `onMicEEmergency` / `onMessage`；`appendLogColored`；告警开关固定开启；`dispose` 释放 |
| `AprsIsMapDisplay.java` | `setCallAlert`：报警台站换铃铛图标 + 呼号转红，恢复时还原 |
| `AprsIsPrefs.java` | `aprsfeed_alert_*` 系列偏好键 |
| `AprsIsDropDownReceiver.java` | 「紧急告警」设置区；LOG 按行染色；标题后小字版本号 |
| `build.gradle` | `PLUGIN_VERSION = 1.3.0` |
| `res/raw/` | `alarm_twotone.wav`、`alarm_pulse.wav` |
| `res/drawable/ic_alert_bell.png` | 红圆白铃铛，42×42 透明底 |

## 验证记录（真机）

- 本地 `assembleCivDebug` **BUILD SUCCESSFUL**；APK 内已确认含 `res/raw/alarm_twotone.wav`、
  `alarm_pulse.wav`、`res/drawable/ic_alert_bell.png`
- Mic-E 状态位：实测帧 `344QR8` → M7、`ST4QQ9` → M1、`STTTY6` → M0，与 aprs.tv / 离线解码器一致
- 真机（小米平板，ATAK-CIV 5.6.0）逐版本实测：
  - 地图：报警台站显示红圆白铃铛图标 + 红字呼号，**图标尺寸经用户确认合适**
  - 左下提示：多条同时叠加、时间倒序、最多 3 条，点击居中到 1 km
  - 声音：**报警声正常响**（媒体通道），M6 不响不振
  - 消息窗口：会话标题正常，**点进会话能看到全部报警条目**
  - SOS 文本：正文带「（地图上次位置）」标注，连续多条均显示
- 诊断手段：插件写 `/sdcard/atak/aprsfeed-crash.txt`（崩溃栈）与
  `/sdcard/atak/aprsfeed-chat.txt`（聊天注入 / 回读结果，1.3.0 期间用于定位会话问题）

## 已知限制

- release / TPP 构建需要 `atak.proguard.mapping`（由 takrepo 注入），本地与 GitHub Actions 只能出 civDebug
- APRS-IS 侧真实紧急报文链路未单独验证（现场服务器连通性受限）；触发逻辑此前已用面板测试按钮验证过，
  该按钮在本版已移除
- 仅 civ 5.6.0 实测；5.7 及以上未验证

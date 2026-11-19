# APRS-IS Feed 1.3.0 发行说明

- 版本：`ext.PLUGIN_VERSION = "1.3.0"`，`ATAK_VERSION = 5.6.0`（civ）
- 本地构建产物：`app/build/outputs/apk/civ/debug/ATAK-Plugin-APRSFeed-1.3.0-1-5.6.0-civ-debug.apk`

## 新功能：APRS 紧急告警

从「被动看图」变成「出事会叫你」：APRS 收到紧急语义时，在 ATAK 左侧告警列表弹红 / 橙条目，
能点、能响、能振、能留痕。

### 触发判据

| 来源 | 判据 | 结果 |
|---|---|---|
| Mic-E 位置包 M7 | 目的地址前 3 字符 bit6 = `000` | 红条目 + 声音 + 振动 |
| Mic-E 位置包 M6 | 前 3 字符 bit6 = `001` | 橙红条目，不发声 |
| APRS 文本消息 | `:呼号 :正文`，正文**前 10 个字符**含 `SOS / MAYDAY / EMERGENCY / HELP`（大小写不敏感） | 红条目 + 声音 + 振动 |

- 状态位算法：`code = (A<<2)|(B<<1)|C`，`status = 7 - code`（`0`→M7，`1`→M6 … `7`→M0）
- 用实测帧验证：`BG6KYT-1>344QR8…` → `3`,`4`,`4` bit6 全 0 → M7；
  `BG6KYT-1>ST4QR0…` → `S`,`T` bit6=1、`4`=0 → code 6 → M1（在途），不会误报
- 位置包的 comment、Object 名里的 SOS **不认**（只认直接寻址文本消息）
- **不做白 / 黑名单**：RF 收到即报，APRS-IS 在设置范围内收到就报；
  紧急判据在「显示呼号」精准过滤**之前**执行，二者互不影响

### 展示与交互

- 注册在 ATAK 告警图层（`MapOverlayManager.addAlertsOverlay`），条目自带 `GoTo` / `ILocation`
- 第一行：`紧急 <呼号>` / `优先 <呼号>`；第二行：Mic-E 显示 `Mic-E Mx`，文本消息显示正文
- 第二行宽度预算 **20**（全角 / 中文按 2、ASCII 按 1，≈10 个汉字），超出补 `…`
- 点击：`panZoomTo(point, scale, true)`，`resolution = 1000 / 屏宽像素`，即约 **1 km** 视野
- 条目**不消失**，可重复点击；Mic-E **NO GPS** 帧仍进列表（第一行照常显示），点击不居中
- 多条并存按时间倒序全显示，不带距离

### 声音 / 振动 / 通知

- **M7 与 SOS**：响 **5 声、间隔 1 秒**，同时振动；首帧立即响，之后每 **3 分钟**再响一次
  （全局节流：多台同时紧急合并成一次，不叠加轰炸）
- **M6 只提示，不发声不振动**
- 报警音三选：`内置双音`（`res/raw/alarm_twotone.wav`，默认）/ `内置脉冲`（`res/raw/alarm_pulse.wav`）/
  `系统提示音`（`RingtoneManager` 通知音）
- 音频走 `AudioAttributes.USAGE_NOTIFICATION_EVENT`：**系统勿扰时只静音**，其余功能照常，插件不绕勿扰
- 系统通知：Mic-E `APRS 紧急：BG6KYT-1` / SOS `APRS SOS：BI1RFA-7`（`NotificationUtil.RED`，息屏可见）
- ATAK 消息窗口：完整原文投到专用会话 **「APRS 紧急告警」**，正文 `呼号: 原文`

### 撤除与老化

- M7：同一台站发来**非紧急** Mic-E 帧 → 该条立即撤销
- M7 之外：跟随站点老化（面板设置，默认 **61 分钟**）无新帧即消失
- SOS 文本条目：**15 分钟**自动消失（与站点老化无关）
- 列表每 20 秒清理一次

### LOG

- M7 / SOS 行：**红色**；M6 行：**橙红色**（实现方式：LOG 行首埋控制字符 `\u0002` / `\u0003`，
  面板 `renderLog` 解析成 `ForegroundColorSpan`，原始文本仍完整保存在环形缓冲里）

### 设置面板「紧急告警」

四个开关 + 一个下拉，全部中文文案、**默认全开**：

1. 收到 Mic-E 紧急(M7) / 优先(M6) 时报警
2. 收到含 SOS / MAYDAY / EMERGENCY / HELP 的文本消息时报警
3. 报警发声（响 5 次，间隔 1 秒；勿扰时静音）
4. 报警振动
5. 报警音：内置双音 / 内置脉冲 / 系统提示音

## 代码改动

| 文件 | 改动 |
|---|---|
| `ax25/AprsParser.java` | `AprsPosition.micEStatus`（-1 = 非 Mic-E）；`parseMicE` 读目的地址 A/B/C 状态位；NO GPS 不再整包丢弃 |
| `AprsIsClient.java` | `AprsParserPosition.micEStatus`；`Listener.onMessage` / `onMicEEmergency` 两个 default 方法 |
| `AprsFeedLineRouter.java` | 过滤前派发 Mic-E 状态；新增 `parseMessageLine`（时间戳前缀 / 三跳 `}` 拆包）→ `onMessage` |
| `AprsEmergencyAlerts.java`（新） | 告警引擎：条目、图层、GoTo 居中、声音、振动、通知、会话注入、老化 |
| `AprsIsManager.java` | 两个 listener 接 `onMicEEmergency` / `onMessage`；`appendLogColored`；`dispose` 释放 |
| `AprsIsPrefs.java` | 5 个新键（`aprsfeed_alert_*`）+ 读写方法，默认全开 |
| `AprsIsDropDownReceiver.java` | 「紧急告警」设置区；`renderLog` 改 `SpannableStringBuilder` 按行染色 |
| `build.gradle` | `PLUGIN_VERSION = 1.3.0` |
| `res/raw/` | `alarm_twotone.wav`（77,660 B）、`alarm_pulse.wav`（58,256 B） |

## 验证记录

- 本地 `assembleCivDebug` **BUILD SUCCESSFUL**（JDK 21 + compileSdk 36）
- APK 665,166 B，版本名 `1.3.0`，包内确认含 `res/raw/alarm_twotone.wav`、`res/raw/alarm_pulse.wav`
- Mic-E 状态位用两组实测帧手工核对（`344QR8` → M7、`ST4QR0` → M1）

## 未验证 / 需真机确认

1. 告警条目在 ATAK 左侧「告警」列表的实际渲染（FOV 层级、两行标题是否换行显示）
2. 「APRS 紧急告警」会话能否在 ATAK 消息窗口正常显现（`NEW_CHAT_MESSAGE` 需要 `senderUid` 可解析；
   本实现用本机自身 UID）
3. 1 km 视野是否合意（用户口径：先按 1 km，不满意再改）
4. 真机联调：小米 10 发 M7 → 6X 上红条 + 响 5 声 + 振动

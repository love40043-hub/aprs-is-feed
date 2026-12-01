# APRS-IS Feed — 独立 ATAK 插件

兼容威诺 N 系列电台（VR-N75 / VR-N76 / VR-N7500 / VR-N7600）蓝牙接入 + APRS 网关 + APRS 中继 + 双向网关 + 语音网关 + TAKserver 同步 + 当前信道/频率显示的综合 ATAK 插件：
从 APRS-IS 服务器接收位置信标上地图，同时把 N 系列电台 RF 收到的 APRS 信标接入 ATAK（可上传回 APRS-IS 网络 / 同步 TAKserver / 中继回 RF），
并支持经蓝牙音频通道的双向语音网关。**独立插件，不依赖任何其他插件。**

- 显示名：**APRS-IS Feed**
- 当前版本：**1.4.1（versionCode 11401）** — 1.4.0 的收发修复版：补 `g/` 组消息过滤、去掉「未定位就掐断整条数据流」、关「读取服务器数据」时短消息与紧急/SOS 告警照样送达；详见 RELEASE-1.4.1.md
- 包名 / namespace：`com.atakmap.plugins.aprsfeed`
- 插件扩展入口：`assets/plugin.xml` → `ApRsIsLifecycle`
- ATAK 兼容：CIV 5.6.0（SDK：`D:\ATAK\ATAK-CIV-5.6.0-SDK`）

## 功能总览

| 能力 | 说明 |
|---|---|
| APRS-IS 接收 | 从配置的 APRS-IS 服务器（域名或 IP + 端口）读取位置信标，按标准 APRS 符号上地图 |
| 范围过滤 | **半径语义**：只接收以 **ATAK 自身位置**为圆心、半径范围内的台站（服务器端 `r/` 过滤）；2 秒轮询跟随自身位置移动；无自身定位时只是不下发 `r/` 范围（但不掐断数据流，定位后自动补上）；修改/清空范围实时生效 |
| 电台接入（RF） | 蓝牙 KISS TNC 接入电台：**威诺 N 系列**（VR-N75 / VR-N76 / VR-N7500 / VR-N7600）与 **联畅 UV98**（KISS 收 APRS 上地图）；电台 RF 收到的 APRS 信标实时上地图（与 IS 台站同屏） |
| APRS 网关（RF→IS） | 可开关：把电台 RF 收到的 APRS 信标转发到 APRS-IS 服务器（单向） |
| 双向网关（IS→RF） | 可开关：服务器收到的数据按「显示呼号 ∪ 范围内」过滤后经电台发射回 RF（配合网关实现 RF→IS 与 IS→RF 双向互联）；同呼号 30 秒节流；语音发射中自动跳过 |
| APRS 中继（RF→RF） | 可开关：RF 收到的 APRS 信标按标准 WIDE 路径语义重新编码后从电台发射（单发）；中继呼号 = 登录呼号；同呼号 30 秒节流；与语音网关 PTT 时分互斥（可另开「强制开启语音网关」同用） |
| TAKserver 同步（RF→TAKserver） | 可开关：把 RF 收到的 APRS 信标转成 CoT 注入 ATAK SA 网络，复用 ATAK↔TakServer 既有连接自动上行；呼号带 SSID 完整上报 |
| RF 路径连线 | 可开关（**默认开**）：电台 RF 收到的信标按 TNC2 路径画出「源站 → 实际转发过的具名中继」链（橙红虚线），末端中继 → 本机另画一段青蓝点线；0 跳（直连）直接连到 ATAK 自身位置；**整条线按各节点最新坐标重画**——起点（源站）、中间中继、末端中继任何一个位置变动超过 **3 米**就整条重算，300 ms 节流；**连到本机的那一段随终端移动自动跟随**（位移超 10 米即更新，2 秒轮询 + 地图事件）；重画与跟随都不重置 10 分钟老化计时；**本机电台自己上报的信标连线改用黄色**（判据：电台 BSS 设置里读回的 `aprsCallsign+SSID` 与信标源呼号**整串完全相等**（如 `ABC-1`）；读不到时回落登录呼号精确比对，不做基号模糊匹配；与普通 RF 直连的青蓝区分——蓝牙电台就在终端旁边，这条线本来只有几米）；**本机电台信标被中继转发回来的副本只进 LOG、不参与画线**（同一信标常出现两条：`…>N0GHI,WIDE1-1,WIDE2-2:…` 与 `…>N0GHI,XXX-1*,WIDE1*,WIDE2-2:…`，后者只记日志，黄线始终由蓝牙直收那份维持，避免被顶掉）；连线 10 分钟无更新自动消失，同台站换路径旧线立即消失；中继未上报过坐标则跳过该节点并在日志记录「缺少DIGI坐标」；纯 APRS-IS 网络数据不画线 |
| **APRS 站点轨迹** | 可开关（**默认关**，打开之前收到的坐标不补画）：把每个站点（**呼号 + SSID 整串**，`ABC-1` 与 `ABC-7` 是两条轨迹）收到的历次坐标连成一条实线，**RF 与 APRS-IS 两个来源都算**；**零门槛**——收到坐标就落点，只有「与上一个点相距 <0.5 米」（即坐标没变）才跳过，不设距离门槛、不设时间门槛、不设跳点闸、**不设点数上限**；轨迹生命周期完全跟随站点，**没有独立 TTL**——站点按面板设置老化（默认 61 分钟）从地图消失时，轨迹线与磁盘数据一并删除；每个站点一条线、**各自随机配色**（可用色相 76°–164° 与 208°–352° 两段**接成一条 232° 连续色域**，让开路径连线已用的橙红 14°、黄 54°、青蓝 186° 各 ≥22°，饱和度 0.85–1.00 / 明度 0.72–0.88；同呼号哈希只决定**从色域的哪一点开始找**、不决定落在哪一段，然后沿整段按 45° 一档择位，第一个与在场轨迹都够开的就是它，232° 排不下 5 个以上时按 15° 细扫兜底，LOG 打一行 `轨迹站点 ABC-7 配色 #xxxxxx` 便于对照）；落点先攒内存，**每 10 点或每 20 秒批量 append 到 `aprsfeed_tracks/<呼号>.csv`**（一点一行 `时间戳,lat,lon`，绘图只从内存读，写盘走后台单线程），站点消失即删文件；进程被系统杀掉后同一呼号再次上报时**从磁盘接回原有轨迹**（mtime 已超过老化时间的残骸直接丢弃）；CLEAR MAP 与插件销毁删除整个目录 |
| 语音网关 | 可开关：蓝牙音频通道双向语音——手机麦克风经电台发射、电台接收经手机播放（SBC 编码） |
| 信道/频率显示 | 威诺私有协议实时读取当前工作信道与频率，显示在 PTT 键上方；换信道 2-3 秒内更新；同一行右侧显示**从电台 BSS 读回的自身呼号（含 SSID）**，用于现场核对判色判据 |
| 手机坐标喂给电台 | 可开关（**默认关**）：把 ATAK 自身（蓝点）坐标每 15 秒用 `SET_POSITION`（组 2 命令 32，18 字节大端）写进蓝牙电台，并注册 `positionChange`（通知 13）让电台真正发射位置信标；用于电台有 GPS 但室内/冷启动定不上位时（如 VR-N76），开启后它的信标带经纬度，ATAK 能上图、能画线。省电三策：**电台自己定位成功（`GET_POSITION` 读到有效坐标且不是回显我们写入的值）就停止喂** / 手机位移 &lt;3 米不重复写 / 连续 2 次失败退避到 60 秒一次 |
| 操作面板 | 工具栏图标 / 下拉面板：服务器地址、端口、登录呼号、Passcode、显示呼号过滤、范围（默认 50km）、电台选择、各网关开关、START / STOP / CLEAR MAP |
| 服务器自定义 | 地址支持域名或 IPv4/IPv6 字面量；端口任意（默认 14580） |
| 呼号过滤 | 逗号分隔多个呼号；只填基呼号 = 显示该呼号全部后缀（`-0`~`-15`）；填 `基呼号-后缀` = 只显示该精确后缀；留空 = 显示全部台站 |
| 标准 APRS 图标 | 首次启动自动导入内置 `APRS-Symbols-APRSdroid.zip` 图标集，台站按 APRS 符号表/代码显示 |
| 连接可靠性 | IPv6 优先连接、IPv4 回退（逐地址尝试）；断线自动重连（10s）；KISS 帧处理独立工作线程，多网关全开时读链路不阻塞 |
| 过期清理 | 默认超过 61 分钟未更新的台站自动从地图移除（可在面板改，1~1440 分钟）；RF 路径连线单独按 10 分钟老化 |
| **APRS 紧急告警** | Mic-E M7 / M6 与 SOS 文本消息触发；左下角红字提示（最多叠 3 条）+ 地图报警台站换红圆白铃铛图标、呼号转红；M7 / SOS 响 5 声 + 振动（按呼号各自 3 分钟节流），M6 静默；报警音三选、走媒体通道；告警条目 10 分钟自动消失；完整原文进 ATAK 消息窗口「APRS 紧急告警」会话 |

## 数据流

```
RF 电台 ──蓝牙 KISS──▶ 插件 ──▶ ATAK 地图（本地显示）
                        │
                        ├──▶ APRS-IS 服务器（RF→IS 上传，网关开关）
                        ├──▶ ATAK SA 网络 ──▶ TakServer（RF→TAKserver 同步开关，呼号带 SSID）
                        └──▶ RF 电台发射（APRS 中继开关：WIDE 路径重编码，单发）
APRS-IS 服务器 ──TCP──▶ 插件 ──▶ ATAK 地图
APRS-IS 服务器 ──双向网关──▶ 插件 ──▶ RF 电台发射（IS→RF 下行：显示呼号∪范围内）
手机麦克风 ──蓝牙音频──▶ 插件(SBC) ──▶ N76 发射（语音网关）
N76 接收 ──蓝牙音频──▶ 插件(SBC) ──▶ 手机播放（语音网关）
N76 当前信道 ──蓝牙私有协议──▶ 插件 ──▶ PTT 上方信道/频率显示
```

## 源码结构

```
app/src/main/java/com/atakmap/plugins/aprsfeed/
├── ApRsIsLifecycle.java          # 插件生命周期（plugin.xml 入口）
├── ApRsIsMapComponent.java       # 地图组件：注册面板广播 + 图标集自动导入
├── ApRsIsTool.java               # 工具栏快捷图标
├── AprsIsManager.java            # 编排：面板 → 客户端/电台 → 过滤器 → 地图显示 → 网关/中继/同步/下行
├── AprsIsDropDownReceiver.java   # 操作面板（纯代码 UI）：设置、各网关开关、范围、PTT、信道显示
├── AprsIsClient.java             # APRS-IS TCP 客户端（IPv6 优先多地址回退 + 登录 + filter 下发）
├── AprsIsFilter.java             # 客户端呼号匹配（基呼号=全后缀 / 精确后缀）
├── AprsIsLineParser.java         # TNC2 行解析 → AprsParser
├── AprsIsMapDisplay.java         # Marker 创建/更新/过期清理、RF 路径连线（节点位置变动即重画）、终点跟随
├── AprsIsPrefs.java              # 偏好（ATAK 默认 SharedPreferences，aprsfeed_* 前缀）
├── AprsCotInjector.java          # RF 信标 → CoT 注入 ATAK SA 网络（TAKserver 上行，30s 节流）
├── TncBluetoothClient.java       # 蓝牙 SPP KISS TNC：连接/重连、私有协议与 KISS 帧分流、kissWorker 独立线程、RF→IS 上传
├── RadioChannelReader.java       # 威诺私有协议：READ_SETTINGS/HT 状态读取当前信道、poke 立即重查、失败退避重试
├── VoiceGateway.java             # 语音网关：蓝牙音频 SBC 编码双向、PTT 活动回调
├── AprsFeedLineRouter.java       # TNC2 行路由：本地地图 + 上传分流
├── AprsPasscode.java             # APRS-IS passcode 计算
├── BluetoothAudioClient.java / AudioFrames.java   # 蓝牙音频通道与帧缓冲（语音网关底层）
└── ax25/                         # 纯 Java APRS/AX.25 解析/编码链（无 Android 依赖）
    ├── KissDecoder.java          # KISS 帧解码（标准/VGC 双布局）→ TNC2 行
    ├── KissEncoder.java          # TNC2 行 → AX.25 帧 → KISS 编码（中继/双向网关发射）
    ├── AprsDigi.java             # 中继引擎：WIDE 路径语义（WIDE1-1→本台 / WIDE2-x 减一 / WIDE2-1 移除 / 路径含本台不转）
    ├── AprsParser.java           # 非压缩/压缩/Mic-E/对象/第三方封装/天气 位置解析（含坐标合法性上限校验）
    ├── AprsWeatherParser.java / AprsWeather.java
    ├── AprsSymbolMapper.java     # 符号表/代码 → iconset 图标路径
    ├── MeshcoreIconset.java
    └── AprsIconsetInstaller.java # 内置图标集自动导入（ADD_ICONSET 广播）
```

## 本地构建

SDK 文件已就位（来自 `D:\ATAK\ATAK-CIV-5.6.0-SDK`，随仓库强制提交）：

```
app/libs/atak-civ/main.jar          # ATAK-CIV 5.6.0 API（31.2 MB）
app/libs/atak-civ/android_keystore  # 签名（tnttnt / wintec_mapping，SDK 演示密钥）
gradle/takdev/atak-gradle-takdev.jar # takdev 构建插件
```

本机有 JDK 17 + Android SDK 时可本地构建（未装则用 GitHub Actions）：

```bash
./gradlew assembleCivDebug -PlocalDev=true
# 产物：app/build/outputs/apk/civ/debug/*.apk
```

> 注意：`.gitignore` 忽略 `app/libs/atak-civ/` 与 `*.keystore`，首次提交需
> `git add -f app/libs/atak-civ/main.jar app/libs/atak-civ/android_keystore`。

## GitHub Actions 云编译

1. 在 GitHub 新建私有仓库（如 `aprs-is-feed`），推送本工程全部文件（含 SDK 文件，见上）
2. 仓库 Actions 页签 → **Build civDebug APK** → **Run workflow**（手动触发）
3. 等待约几分钟（依赖已缓存）→ 下载 artifact `aprsfeed-civ-debug-apk`
4. 得到的 `*.apk` 传到手机上，用 ATAK 内置插件安装器安装（Settings → Plugins → Install Plugin）

Workflow 已修复可在当前 runner 镜像直接构建：镜像自带 Android SDK、
`chmod +x gradlew`、只装 `platforms;android-33` + `build-tools;34.0.0`。

## 发行版签名与 TPP 提交

发行版（进 TPP 白名单的那一版）**必须用开发者自己的密钥**签名，不能用 SDK demo 密钥。
本工程的 release 签名按这个顺序取密钥：

1. 仓库根 `keystore.properties` 存在 → 用里面的 `storeFile` / `storePassword` / `keyAlias` / `keyPassword`（**该文件与 `*.jks` 都在 `.gitignore` 里，不入库**）
2. 不存在 → 回落到 `app/libs/atak-civ/android_keystore`（`tnttnt` / `wintec_mapping`），只用于调试，保证 CI 与别人 clone 后仍能构建

发行密钥（本机存放，不在仓库里）：

```
D:\Doubao\APRS-IS-Feed-keys\release-keystore.jks   # PKCS12 / 别名 aprsfeed / RSA 3072 / 10000 天
D:\Doubao\chats\2026-10-28\new-chat-1\APRS-IS-Feed\keystore.properties   # 口令与路径
```

TAK.gov 白名单登记用证书指纹（1.3.1 这一版）：

```
证书主体  CN=N0ABC, OU=APRS-IS Feed Plugin, O=love40043-hub, L=Zhengzhou, ST=Henan, C=CN
SHA-256   32:39:FB:F5:6A:04:D2:F4:9F:B8:EF:6D:1D:63:BB:3A:EB:7E:15:A5:33:D7:73:EC:E8:20:F5:BE:E8:49:93:18
SHA-1     B9:B2:7E:2A:F5:17:D6:9C:98:30:94:A1:4C:B7:CC:E0:29:84:02:0B
```

> 密钥库一旦丢失就无法给后续版本做覆盖升级，必须连 `keystore.properties` 一起离线备份。

构建与签名：

```bash
# 1) 有 takrepo 凭据（TPP 官方流水线 / 已接入 ATAK SDK 内网仓库）时，直接出正式发行包
./gradlew assembleCivRelease
# 产物：app/build/outputs/apk/civ/release/ATAK-Plugin-APRSFeed-<版本>-<vcs>-5.6.0-civ-release.apk

# 2) 没有 takrepo（本机 / 云端编译拿回来的 APK）时，用脚本重签
pwsh -File tools/sign-release.ps1 -InputApk <待签名.apk> -OutApk <输出.apk>
```

`tools/sign-release.ps1` 会自动 zipalign（4 字节）+ apksigner（v1 + v2）+ 打印证书指纹，口令从
`keystore.properties` 读取，不落在命令行历史里。

本机无 takrepo 凭据时 `assembleCivRelease` 会在 R8 的 `-applymapping <atak.proguard.mapping>`
这一步失败（缺 ATAK 官方混淆映射）。绕过办法（**仅本机验证用，不要用于正式提交**）：

```powershell
./gradlew assembleCivRelease -Dorg.gradle.jvmargs="-Xmx2048m -Datak.proguard.mapping=D:/Doubao/tmp/empty-mapping.txt"
```

TPP 提交顺序：先在 tak.gov 插件门户用上面的 SHA-256 登记证书 / 申请白名单 →
再把 `APRS-IS-Feed-<版本>-Feed-5.6.0-source-clean.zip` 推进 TPP 源码仓触发云编译 →
拿回 APK 跑一次 `sign-release.ps1` 重签 → 上传 APK 走白名单审核。

## 使用说明

### 1. APRS-IS 接收（基础）

1. 打开 ATAK → 工具栏出现 APRS-IS Feed 图标，点击打开操作面板
2. 填写：
   - **Server**：`china.aprs2.net`（或任意 APRS-IS 服务器域名 / IPv4 / IPv6 地址）
   - **Port**：`14580`
   - **Login callsign**：你的 APRS-IS 登录呼号
   - **Passcode**：与登录呼号配套的 APRS-IS passcode；**留空 = 只读登录（pass -1）**，多数服务器接受
   - **Show callsigns**：过滤呼号，见上表规则（只填基呼号则显示该呼号全部后缀台站）
3. **START** 开始接收；状态栏显示 `connected · 服务器:端口`；**STOP** 断开；**CLEAR MAP** 清空地图台站并**立即向服务器重新请求当前范围推送**（等效断开重连，圈内台站很快重新上地图）

### 2. 电台接入与 APRS 网关（RF）

1. 先在 Android 系统蓝牙里配对电台（KISS TNC 模式）
2. 面板选择电台 MAC（下拉）→ **Connect**；连接成功后状态显示电台名 + MAC
3. 电台 RF 收到的 APRS 信标自动上地图；打开 **APRS 网关**开关后，同时上传回 APRS-IS 服务器（单向 RF→IS）
4. 每次电台收到 RF 数据，插件立即重查信道，保证显示跟随

兼容电台：
- **威诺 N 系列**（VR-N75 / VR-N76 / VR-N7500 / VR-N7600）：KISS 收 APRS 上地图 + APRS 网关 + APRS 中继 + 双向网关 + 语音网关 + 信道/频率显示（N76 已实测；N75 / N7500 / N7600 同系列协议栈，预期兼容）
- **联畅 UV98**：可连接，KISS 收 APRS 信标上地图（含 APRS 网关上传）；**不支持 PTT 控制**——
  语音网关、中继、双向网关与信道/频率显示不可用

### 3. 语音网关

打开 **语音网关** 开关后：PTT 键发射手机麦克风音频；电台接收的语音经蓝牙音频回放。
语音网关与 APRS 网关可同时开启（读线程分流保证互不阻塞）；开启 APRS 中继会默认自动关闭语音网关（共用发射机），
需要同开时勾选「强制开启语音网关」。

### 4. 信道/频率显示

连接 N76 后，PTT 键上方常驻显示当前信道名 + 频率。
通过威诺私有协议 `READ_SETTINGS`（A/B VFO + 活跃位）实时读取，换信道 2-3 秒内更新；
多网关全开时推送受限，退出插件界面再进入即恢复显示（读链路始终正常）。

### 5. APRS 中继（RF→RF）

1. 勾选 **APRS 中继**（呼号自动取登录呼号，需先填写）
2. RF 收到的 APRS 信标按标准 WIDE 路径语义重新编码后从当前信道发射（单发）：
   `WIDE1-1` → 本台呼号；`WIDE2-x` 减一 / `WIDE2-1` 移除；路径已含本台基呼号不转；无 WIDE 路径不转
3. 同呼号 30 秒节流；与语音网关 PTT 时分互斥（开启中继默认自动关语音网关，可「强制开启语音网关」同用）

### 6. RF 信标同步 TAKserver

勾选 **RF 信标同步 TAKserver**（需 ATAK 已连接 TakServer）：插件把 RF 收到的 APRS 信标转成
CoT 注入 ATAK SA 网络，复用 ATAK↔TakServer 既有连接自动上行；呼号带 SSID 完整上报，
其它 ATAK 终端收到的是完整呼号（如 `基呼号-后缀`）。

### 7. 双向网关（IS→RF）

勾选 **双向网关** 后，服务器推送的数据中「显示呼号 ∪ 范围内」的台站会经电台发射回 RF，
与 APRS 网关配合实现 RF↔IS 双向互联；同呼号 30 秒节流，语音发射中自动跳过。

### 8. 范围过滤（半径，圆心 = 自身位置）

1. 面板设置 **范围（km）**（默认 50；留空 / 0 = 不限范围）
2. 范围是**半径**：以 **ATAK 自身位置**为圆心，只接收半径范围内的台站（服务器端 `r/` 过滤）
3. 自身位置移动后 2 秒内自动跟随更新过滤；**无自身定位时暂停读取**，定位后自动恢复
4. 修改范围或清空范围后**实时生效**（无需重连）

### 9. APRS 站点轨迹（1.2.5）

1. 面板勾选 **显示台站轨迹**（默认**不勾**）；只有勾上之后才开始画，**打开之前收到的坐标不补画**
2. 每个站点一条实线，按 **呼号 + SSID 整串**区分：`ABC-1` 与 `ABC-7` 是两条轨迹；RF 与 APRS-IS 两个来源都算
3. **零门槛**——收到坐标就落点，只有「与上一个点相距 < 0.5 米」（坐标没变）才跳过；不设距离门槛、时间门槛、跳点闸，也不设点数上限
4. 每个站点一条线，各自配色（可用色相 76°–164° 与 208°–352° 接成一条 232° 连续色域，让开路径连线已用的橙红 / 黄 / 青蓝；同呼号哈希只定起点、不定色带）
5. 轨迹点临时落盘 `aprsfeed_tracks/<呼号>.csv`，进程被系统杀掉后同一呼号再次上报时从磁盘接回
6. **站点从地图消失时，轨迹线和数据一并清除**（默认 61 分钟老化；CLEAR MAP 与插件销毁时删整个目录）

### 10. APRS 紧急告警（1.3.0）

1. **触发源**：Mic-E **M7**（Emergency，目的地址 A/B/C 三位 = 000）、Mic-E **M6**（Priority = 001）、以及**直接寻址**文本消息（`:呼号 :正文`）中正文**前 10 个字符**含 `SOS / MAYDAY / EMERGENCY / HELP`（大小写不敏感）。位置包 comment、Object 名里的 SOS **不认**
2. **展示**：屏幕左下角自绘提示层（不依赖 ATAK 列表渲染），**最多同时叠加 3 条**（按时间保留最新），列表与 LOG 仍全量保留。两行——第一行「紧急 / 优先 + 呼号」，第二行 Mic-E 显示 `Mic-E Mx + 英文状态`、文本消息显示正文（宽度预算 20，全角按 2 计，超宽补 `…`）；**M7 / SOS 红色**，**M6 橙红色**
3. **地图**：报警台站**自己的 marker** 换成**红圆白铃铛图标（42×42 px）**、呼号文字转红；同一台站恢复非紧急状态即还原图标与颜色（不新增第二个 marker，避免同位置图标互撞）
4. **点击**：地图居中并缩放到约 **1 km** 视野；条目**不清除**，可重复点。Mic-E 无坐标（NO GPS）条目照常进列，点击不居中
5. **声音 / 振动**：M7 与 SOS **首帧立即响**，响 **5 声、间隔 1 秒**并同时振动；**节流按呼号各自 3 分钟**——不同呼号互不影响，同一呼号 3 分钟内不重复响。M6 只提示，**不发声不振动**
6. **报警音三选**：`内置双音`（`res/raw/alarm_twotone.wav`，默认）/ `内置脉冲`（`alarm_pulse.wav`）/ `系统提示音（系统需要开启声音通知权限）`
7. **声道**：报警音走**媒体通道**（`USAGE_MEDIA`），不再依赖通知通道；系统通知那条本身**无声**
8. **生命周期**：告警条目 **10 分钟**自动消失（每 20 秒清理一次）；地图台站仍按面板设置的老化时间
9. **撤除**：同一台站发来**非紧急** Mic-E 帧即撤销该条 M7
10. **LOG 着色**：M7 / SOS 行**红色**，M6 行**橙红色**；另有灰色旁注「收到消息 呼号→呼号: 正文」，用于区分「报文没进来」和「关键词没命中」
11. **ATAK 消息窗口**：完整原文进专用会话 **「APRS 紧急告警」**，会话标题正常显示、每条报警都在（1.3.0 修掉了此前的 `<unknown>` 与「只显示一条」）
12. **SOS 无坐标兜底**：先查同呼号告警条目，再查地图上该台站最后一次位置，命中即标注「（地图上次位置）」——**每条 SOS 都会标**，不是只标第一条
13. **不区分联系人**：RF 收到即报、APRS-IS 在设置范围内收到就报，与「显示呼号」精准过滤**互不影响**
14. 面板「紧急告警」一节：**Mic-E 报警 / SOS 报警 / 报警发声 / 报警振动** 四个开关（默认全开）+ 声音来源三选。**地图图标与消息窗口推送固定开启**，面板上不再提供这两个开关，也不再提供测试按钮

## 版本历史

| 版本 | 内容 |
|---|---|
| 1.4.1 | **网络短信终于能到 + 关显示也报紧急**：①`buildServerFilter` 补 `g/基号*` 组消息过滤（APRS 短消息既没有位置、也不在白名单源站里，只发 `b/`+`r/` 时 aprsc 根本不推）；②删掉读循环里 `!centreValid` 那道闸（无 GPS 时整条数据流被丢光）；③`AprsFeedLineRouter.route(..., allowPositions)`——关「读取服务器数据」只停画台站，网络来的短消息、Mic-E 紧急/优先、SOS/MAYDAY 文本告警照常送达；④收信人判断容忍 `-7`/`-15` 同台站；⑤过滤器改为与上次下发全串比对，改登录呼号/显示呼号也会重下发 || 1.6.5 | **网络短信诊断**：getLoginCall 会回落 N0CALL，1.6.4 拿它做可用判定 → 呼号没填时网络路被静默跳过（LOG 里连一行提示都没有）。新增 getLoginCallRaw（不回落），网络路跳过时明确打 网络短信未发 — …；状态行区分 IS 呼号 未填/已连/校验码空 |
| 1.6.4 | **网络短信（APRS-IS）与电台短信共存**：同一条会话消息同时尝试两路 —— 电台（`本机>APRS::目标:正文{seq`，KISS 发射）与网络（`IS登录呼号>APRS,TCPIP*::目标:正文{seq`，`AprsIsClient.sendLine`）；哪路没连上就只报该路失败，两路都通就都发；重传只补当初成功的那几路；ack 沿进来的链路回去（RF 收→电台 ack，IS 收→网络 ack）。状态行加「网络短信 已开/关（IS 呼号 X 已连/未连）」，面板加开关 |
| 1.6.3 | **ACK 序号清洗 + 帧回显解码**：`AprsParser.sanitizeMessageId` 只保留字母数字（0xFF 填充不再变 `ÿ`，对端能匹配 `:ack40` 而不重传）；`TncBluetoothClient.displayLine` 用严格 UTF-8 回解 ISO-8859-1 串，面板原始帧中文不再乱码 |
| 1.6.2 | **代理拆箱 NPE 修复**：`ChatDatabase.registerChatDatabaseListener` 内部 `ConcurrentLinkedQueue.contains()` 会调 `equals`，1.6.1 的 InvocationHandler 一律 `return null` 导致 `Expected to unbox a boolean`；现按返回类型给默认值（equals/hashCode/toString 单独处理），监听可正常注册 |
| 1.6.1 | **插件通道广播**：注册 `AtakBroadcast` 接收器（Action=`aprs-rf`，extra `MESSAGE`），ATAK 对带 `PluginConnector` 的联系人发送时直接广播并跳过网络投递；状态行加「插件通道已挂/未挂」；库监听注册补 `setAccessible` 并解包 InvocationTargetException 原因 |
| 1.6.0 | **会话内发送改轮询**：`handleOutgoing` 统一分流；每 2.5s 轮询 `ChatDatabase.getPersistedConversationIds()` / `getHistory()` 抓本机新消息（首轮只建基线，不重发历史）；状态行加「库轮询已开/未开」；空目标准入提示友好化 |
| 1.5.0 | **旧会话修复**：旧 `aprs:` 联系人改为全表清理；库监听兼容 `aprs:<呼号>` 会话 id；面板新增「打开与目标呼号的会话」按钮（`openConversation(IndividualContact,true)`），保证会话 id = `APRSIS-呼号` |
| 1.4.0 | **台站联系人长出聊天气泡**：新增 `GeoChatConnector(udp:127.0.0.1:18087)`，ATAK 聊天列表里台站从「插头」变「气泡」、可开单聊；插件起 UDP 监听收 `b-t-f` CoT（`chatgrp@uid0` + `<remarks>`）转 APRS；启动时给已有台站补连接器；与库监听按 `目标\|正文` 3 秒去重 |
| 1.3.9 | **聊天室发送接通 + ack 回传**：库监听不再只认 `APRSIS-` 单聊，聊天室消息按 `@呼号 正文` / `呼号: 正文` 寻址，无目标时广播台站分组；入站按 `呼号\|序号` 去重；收到带序号消息自动回 `:ack序号`，消除对端三连重传与三行重复 |
| 1.3.8 | **会话内发送诊断版**：状态行新增「聊天库监听已挂/未挂」；`onDbChat` 前 20 条事件无条件打印 `聊天库事件：会话=… 发送方=… 文本=…`，用于判断聊天库回调是否存在、ATAK 使用的会话 id 与发送方 uid 实际值。发送逻辑未改 |
| 1.3.7 | **修「ATAK 联系人会话里发不出、只能用面板保底发」**：反编译确认 `ChatManagerMapComponent` 的 `ChatMessageListener` 只在收到消息时回调（内部方法即 `fireChatMessageReceived`），会话内点击发送根本不经过它。改为反射 + 动态代理注册 `ChatDatabase$ChatDatabaseListener`（包内接口），从 `onConversationChanged(conversationId, bundle)` 中挑出 `conversationId` 以 `APRSIS-` 开头、`senderUid` 为本机、正文非空的条目，按 `messageId` 去重后转成 APRS 短消息发射；`uninstall()` 时注销 |
| 1.3.6 | **修「面板发不出去」与「收到但聊天里不显示」**：`sendText(...,manual)` 让面板手动发送跳过「仅无网时走 APRS」判据；`NOCALL/N0CALL/NIL/NONE/EMPTY` 视为无效发信标识并按「电台 BSS → 登录呼号 → ATAK 呼号」继续回退，全空时状态行明确提示；入站注入改为派发后 `ChatDatabase.getChatMessageFromEventUID` 回查，未落库则 `addChat` 兜底并打印行数；`__chat@parent` 改回 `RootContactGroup`；`TncBluetoothClient` 暴露最近写失败原因，发送失败日志带帧长与异常内容；面板状态行 2 秒自刷新并显示电台连接状态 |
| 1.3.5 | **修复「中文发出去变问号」与「收到的消息只进所有聊天室」**：`KissEncoder` 的 INFO 段由 ISO_8859_1 改为 UTF-8，正文按 UTF-8 字节截断 60 字节（中文约 20 字），入站按 UTF-8/GBK 还原；`injectChat` 把 `__chat@chatroom` 从「呼号 (APRS)」改成纯呼号 —— ATAK 的 `ChatMessageParser` 用 `Contacts.getFirstContactWithCallsign(chatroom)` 反查联系人来定会话 id，带后缀就查不到、消息被兜底进「所有聊天室」；同时补 `__chat@senderUid`、`parent` 指向台站分组；`onChatBundle` 增加 conversationId 兜底与未命中诊断日志 |
| 1.3.4 | **修复「台站联系人点不开、发不了消息」**：1.3.3 的联系人 uid 是自造的 `aprs:<呼号>`，与地图标记 `APRSIS-<呼号>` 对不上，ATAK 认不出位置，行点开无反应、也没有会话入口；名字还回退成 uid 显示。改为 uid 与标记同源 `APRSIS-<呼号>`（点联系人即选中地图台站，会话/详情可打开），`setName(呼号)` 显式命名并纠正老条目，`install()` 清理遗留 `aprs:` 联系人；分流判据扩为三档（`APRSIS-` 前缀 / 旧 `aprs:` 前缀 / `aprs-rf` connector），入站会话 id 直接用联系人 uid；面板新增「发送 APRS 短消息」手动入口（目标呼号 + 内容），联系人点不开时也能发 |
| 1.3.3 | **修复「地图上已有对方呼号、联系人列表里没有」**：1.3.2 只在收到对方的 APRS 短消息时才建 `aprs:` 联系人，只收到信标时列表为空、没法主动发起第一条消息。改为 RF 收到该台站的任何位置/信标即建进「APRS 台站」分组（`AprsChatBridge.onRadioStation`，内存集合 + `getContactByUuid` 双判重，上限 200 个台站，排除本机电台，仅 RF 来源不碰 APRS-IS 的千级台站）；建联系人与入站注入统一投主线程；面板新增「RF 收到的台站自动加入」开关（默认开），状态行显示「台站 N 个」 |
| 1.3.2 | **新增「APRS 离线文本消息」**：ATAK 内置聊天里给「APRS 台站」分组（固定 uid `aprsfeed.stations`；联系人 uid `aprs:<呼号>`，带 `aprs-rf` connector）里的联系人发消息，就自动改成标准 APRS 短消息 `<本机>APRS::<地址补空格到9位>:<正文≤60>{序号}` 经蓝牙 KISS TNC 发射；收到 `ack<序号>` / `rej<序号>` 消掉待确认，未确认按 20s / 40s 重传最多 3 次；电台收到的 APRS 短消息组 `b-t-f` GeoChat CoT 经内部 `CotDispatcher` 注入 ATAK 聊天（失败退化为 `ChatDatabase.addChat` 落库），源地址=本机标识的回环帧只取 ack/rej、不注入；分流判据只看 `destinations` 是否带 `aprs:` 前缀，其余消息插件零介入。发信标识按 电台 BSS 呼号 → 登录呼号 → ATAK 呼号 解析，并做 AX.25 字符集校验（`[A-Z0-9]{1,6}(-0..15)`）。面板新增「离线消息（APRS 短消息）」章节：状态行、启用离线消息（默认开）、仅无网时走 APRS（默认关）、实验 AX.25 承载 CoT（测试状态、默认关）、AX.25 链路自检按钮；Manifest 补 `ACCESS_NETWORK_STATE` |
| 1.3.1 | **修复 Android 12 以下误报「需要附近设备权限」**：`BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` 是 API 31 才有的运行时权限，旧代码在 API ≤ 30 上查它恒为 `DENIED`，导致 Android 9 / 10 / 11 用户蓝牙开关和定位都开了、却连不上电台。新增 `BtPerm` 按 `SDK_INT` 分档（≥31 查 `BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN`；≤30 查 `BLUETOOTH` + 设备发现查 `ACCESS_FINE_LOCATION` 与系统定位开关；录音统一查 `RECORD_AUDIO`），提示文案按版本区分（API ≤ 30 不再提「附近的设备」这个不存在的开关），改造 `AprsIsManager.startTnc` / `startVoice` 与 `AprsIsDropDownReceiver.refreshBtDevices`；同日把 release 签名改为读取 `keystore.properties`（发行密钥，缺失回落 demo 密钥），新增 `tools/sign-release.ps1` 一键重签 |
| 1.3.0 | **新增「APRS 紧急告警」**：Mic-E M7 / M6 与 SOS 文本消息（正文前 10 字符）触发；屏幕左下角红字提示层最多叠 3 条 + 地图上报警台站改**红圆白铃铛图标（42×42）**并转红呼号；点击居中并放大到 1 km；M7 / SOS 响 5 声（间隔 1 秒）+ 振动，**节流按呼号各自 3 分钟**，M6 静默；报警音走**媒体通道**，三选（内置双音 / 内置脉冲 / 系统提示音）；告警条目 **10 分钟**自动消失；LOG 红 / 橙着色；完整原文进 ATAK 消息窗口会话；SOS 无坐标时**每条**标注「（地图上次位置）」；修掉会话标题 `<unknown>` 与「只显示一条」（新消息广播改走 ATAK 进程内 `AtakBroadcast`）；面板去掉测试按钮与两个总开关，功能固定开启 |
| 1.2.5 | **新增「APRS 站点轨迹」**（设置面板开关，**默认关**，打开之前收到的坐标不补画）：把每个站点（呼号 + SSID 整串，`-1` 与 `-7` 各一条线）收到的历次坐标连成实线，RF 与 APRS-IS 两个来源都算；**零门槛**——收到坐标就落点，只有「与上一点相距 <0.5 米」才跳过，不设距离门槛 / 时间门槛 / 跳点闸 / 点数上限，轨迹无独立 TTL，**站点 61 分钟老化消失时轨迹与数据一并删除**；每个站点一条线且各自配色（可用色相 76–164° 与 208–352° 接成一条 232° 连续色域，让开路径连线已用的橙红 / 黄 / 青蓝各 ≥22°；哈希只定起点、不定色带，沿整段按 45° 一档择位，5 站以上按 15° 细扫兜底）；轨迹点临时落盘 `aprsfeed_tracks/<呼号>.csv`，进程重启后接回；轨迹与「RF 路径连线」是两套独立折线与 UID |
| 1.2.4 | **连线随节点位置实时重画**：任一被这条线引用的台站（源站 / 中间中继 / 末端中继）上报的位置与已画线的对应点相比超过 **3 米**（按真实距离，`NODE_MOVE_THRESHOLD_M`，不受纬度影响），立刻按最新坐标整条重算并重绘，300 ms 节流；解决「车台（末端中继）自己发新信标，引用它的红线终点仍停在旧位置」的问题；**末端中继 → 本机的青蓝点线保留不动**（支持车停高处当临时中继、手台随身走的场景）；重画与终点跟随都不续期 10 分钟老化，线是否过期仍只由源站自己的 RF 包决定；**本机电台自己上报的连线改为黄色**（判据升级为「电台 BSS 里读回的 `aprsCallsign+SSID` 与源呼号整串相等」，读不到时回落登录呼号精确比对，不做基号模糊匹配；首次读回呼号后已画的线立即重判染色）；**本机电台的中继转发副本丢弃**：源呼号是本机电台且路径带 `*` 中继时只记 LOG、不画线不重画，黄线只由蓝牙直收那份维持 |
| 1.2.3 | RF 连线老化 3 分钟 → **10 分钟**；站台老化默认 30 → **61 分钟**；设置里「显示 RF 连线」默认**改为开启**；中继缺坐标时新增纯日志「缺少DIGI坐标，此条信息纯日志，不画线」（日志不改变画线行为，仍跳过缺坐标中继继续连线）；**连线终点随终端移动跟随**：直连与末端跳的终点按终端位置刷新（位移 ≥10 米才改点，2 秒轮询 + `MAP_MOVED` 事件，1 秒节流，只 `setPoints` 不重建、不重置 10 分钟老化） |
| 1.2.2 | 新增「清空地图」：点击后清空地图台站与插件缓存，并**立即向服务器重发当前范围 filter**，服务器随即重新推送圈内活跃台站（等效断开重连，无需等各台站下一轮 beacon）；filter 重发在后台线程执行，不阻塞界面 |
| 1.2.1 | 修复：①压缩坐标解析上限校验 bug（错误上限拒掉东经/南半球全部真实压缩台站，改回真实合法范围 0..68,566,680 并还原标准公式，新增 aprslib 核验的压缩坐标单测 4 条+垃圾拒绝 2 条）；②范围过滤圆心取错（此前用地图视野中心，改取 ATAK 自身位置 SelfMarker 的真实数据点，人走圆心跟着走） |
| 1.2.0 | 新增：RF 信标同步 TAKserver（CoT 注入 ATAK SA 网络上行，呼号带 SSID）；双向网关（IS→RF 下行，转「显示呼号∪范围内」，30s 节流）；范围过滤改为半径语义且**圆心 = ATAK 自身位置**（2s 跟随、无定位暂停读取、修改/清空实时生效）；范围默认 200→50km；圆心无效（0,0）不误发过滤；压缩坐标解析上限校验（坏报文不上图）；网关文案更新（单向 RF--IS / 双向 RF--IS+IS--RF） |
| 1.1.1 | 新增：APRS 中继（单发，WIDE 路径语义重编码，呼号=登录呼号，30s 节流，语音 PTT 时分互斥）；「强制开启语音网关」选项（中继与语音同开） |
| 1.1.0 | 新增：N76 蓝牙 KISS TNC 电台接入（RF 信标上地图）、APRS 网关（RF→IS 上传）、语音网关（蓝牙音频双向）、PTT 上方当前信道/频率显示（READ_SETTINGS 实时同步）；KISS 帧独立工作线程处理（多网关全开读链路不阻塞）、换信道实时显示（poke / READ_SETTINGS / 失败退避重试） |
| 1.0.x | 纯接收型 APRS-IS 位置信标：服务器自定义（IPv6 优先 + IPv4 回退）、登录呼号/Passcode、呼号过滤、标准 APRS 符号图标、断线重连、过期清理 |

## 验证记录（1.2.2 / 1.2.3 / 1.2.4 / 1.2.5 / 1.3.1 / 1.3.2，本机与真机）

- 1.3.2 本机编译校验（2026-11-30）：android-36 `android.jar` + ATAK `main.jar` + `R.java`/`BuildConfig.java` 桩，全量 `javac` 通过（EXIT=0，仅有 deprecation 提示）；`assembleCivRelease`（空映射占位）通过
- 1.3.2 发行版产物（2026-11-30）：`versionCode 10302`、`versionName 1.3.2 (635afee1) - [5.6.0]`；`apksigner verify` 通过，证书 SHA-256 与 1.3.1 白名单登记值一致；`aapt2 dump badging` 确认 `ACCESS_NETWORK_STATE` 已声明
- 1.3.2 真机首测（2026-12-01）：地图上已显示对端电台呼号、联系人列表却没有该台站 —— 定位为「只在收到短消息时建联系人」的设计缺口，由 1.3.3 修复；入站/出站链路待 1.3.3 复测
- 1.3.3 真机首测（2026-12-01）：联系人已能建进「APRS 台站」分组，但条目点不开、无法发消息（uid 为 `aprs:<呼号>`、显示名也是 uid）—— 由 1.3.4 修复
- 1.3.4 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease`（空映射占位）通过，`versionCode 10304`，`apksigner verify` 与 `zipalign -c 4` 通过
- 1.3.5 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease`（空映射占位）通过，`versionCode 10305`，`apksigner verify` 与 `zipalign -c 4` 通过；中文编码与会话归属待真机复测
- 1.3.6 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease`（空映射占位）通过，`versionCode 10306`，`apksigner verify` 与 `zipalign -c 4` 通过；面板发送与入站落库待真机复测
- 1.3.7 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease`（空映射占位）通过，`versionCode 10307`，`apksigner verify` 与 `zipalign -c 4` 通过；会话内发送待真机复测
- 1.3.8 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease`（空映射占位）通过，`versionCode 10308`，`apksigner verify` 与 `zipalign -c 4` 通过；诊断输出待真机复测
- 1.3.9 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`parseAddressed` 用例实测（`@N0ABC-7 你好`→N0ABC-7、`N0ABC-7: hi`→N0ABC-7、`测试一下`/`Roger Roger`/`hello world`→null）；`assembleCivRelease` 通过，`versionCode 10309`，验签与 `zipalign -c 4` 通过；真机待复测
- 1.4.0 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease` 通过，`versionCode 10400`，验签与 `zipalign -c 4` 通过；气泡/CoT 通道需真机复测
- 1.5.0 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease` 通过，`versionCode 10500`，验签与 `zipalign -c 4` 通过；旧会话转 APRS 与「打开会话」需真机复测
- 1.3.3 本机编译校验（2026-12-01）：全量 `javac`（android-36 `android.jar` + `main.jar` + 桩）EXIT=0；`assembleCivRelease`（空映射占位）通过，`versionCode 10303`、`versionName 1.3.3`，`apksigner verify` 与 `zipalign -c 4` 通过
-
- 1.3.2 真机实测：待 2026-12-01 用两台设备 + VR-N76 验证（入站注入、出站发射与 ack、非 APRS 联系人零介入、AX.25 自检）
- 1.3.1 蓝牙权限修复实测（2026-11-26，两台真机 + 威诺 VR-N76）：**Android 9** 与 **Android 12** 均通过
  —— 蓝牙 SPP 连接、信道名称/频率显示、RF 信标上地图、语音网关四项全通；Android 9 上不再出现「附近设备权限」提示
- 1.3.1 本机编译校验：android-36 `android.jar` + `main.jar` + aapt2 生成 `R.java`，全量 `javac` 通过（110 个 class）
- 1.3.1 发行版构建（2026-11-26）：`assembleCivRelease` 通过（空映射占位），产物 `versionCode=10301`、`versionName=1.3.1 (b15fe7b1) - [5.6.0]`；
  `apksigner verify` v1 + v2 通过，证书 SHA-256 与白名单登记值一致；`zipalign -c 4` 通过

- 全量源码对真实 `main.jar` + Android 框架 stub 编译：**EXIT=0**
- 压缩坐标修复（1.2.1）：旧上限把东经/南半球全部真实压缩台站拒收；用 aprslib 官方库解析真实报文反证标准公式
  （`lat=90-Y/380926`、`lon=-180+X/190463`，合法范围 0..68,566,680），单测 4 条 aprslib 核验压缩用例 + 2 条垃圾拒绝全绿
- filter 圆心修复（1.2.1）：此前 `MapView.getPointWithElevation()` 返回地图视野中心（实测圆心偏南约 110km），
  改取 ATAK 自身位置 SelfMarker 的真实数据点；500km 实测台站全部落圈内、拖动地图圆心不漂移
- 清空地图（1.2.2）：点击后清空台站并立即向服务器重发当前范围 filter，服务器随即重推圈内活跃台站（等效断开重连）；
  filter 重发在**后台线程**执行——`sendLine()` 为同步网络写，若在主线程调用会卡死 UI（1.2.2 真机 ANR 已复现并修复）
- 双向网关实测（2026-11-02/03）：开启「读取服务器数据 + 双向网关」，服务器数据正常经电台发射（IS--RF 正常）
- 范围过滤实测：范围 = 半径（`r/圆心/范围km`）；圆心取 ATAK 自身位置（`MapView.getPointWithElevation()`，
  civ 精简版 SelfMarker.getClickPoint 不可用）；无自身定位暂停读取、定位后自动恢复；
  修改/清空范围实时下发服务器过滤
- 坏报文防御：非标准经度（如 `403,40E` 带逗号）与越界压缩坐标均被解析拒绝，不产生假台站；
  圆心无效（0,0/未初始化）时不再把范围过滤误设到几内亚湾
- 中继/TAKserver 实测（2026-11-02）：APRS 中继单发与 RF→TAKserver 上行均测试可用
- 服务器实测（2026-10-28）：`china.aprs2.net:14580` 按基呼号配置 filter 后 8 秒内即收到匹配台站
  （如 `!3212.66N/12144.99E`，江苏吕四港，符号 /Y）；空 `# filter` 会被服务器拒绝
- N76 实测（2026-11-02）：KISS TNC 蓝牙接入 RF 信标正常上地图；READ_SETTINGS 换信道实时同步
  （`settings chA=.. chB=.. vfoX=.. -> channel=N`）；KISS 事件订阅在固件被拒（`register event N not acked`），
  轮询 + poke 路径为最终方案
- 网络事实：部分运营商网络 IPv4→APRS-IS:14580 被拦、IPv6 可达；客户端已实现 IPv6 优先 + IPv4 回退
- AX.25 位解析修复（1.2.3）：扩展位 E = **0x01**（原错 0x40）、H bit（`*`）= **0x80**（原错 0x20）；
  修复后 `KissProbe` 输出含 `XXX-1*`，末端中继不再被误判为直连
- RF 连线参数调整（1.2.3）：连线老化 3→**10 分钟**、站台老化默认 30→**61 分钟**、「显示 RF 连线」默认**开启**；
  中继缺坐标时跳过该节点并写日志「缺少DIGI坐标」（纯日志，不改变画线）；
  全量源码 javac 对真实 `main.jar` 编译 **EXIT=0**（76 class），TPP 源码包独立断言 13 项全过（含 `SELF_TRACK`）
- 连线终点跟随（1.2.3）：`MAP_MOVED` + 2 秒轮询 self marker，位移 ≥10 米才 `setPoints` 改端点，
  不重建 Polyline、不重置 10 分钟老化；事件只做单次轻量刷新，轮询链全生命周期仅一条（防叠加）
- 连线随节点位置重画（1.2.4）：`onPosition` 记录上一坐标，位移 > **1e-5 度（≈1.1 米）** 作为粗触发，
  随即调 `refreshLinksUsing(callUpper)`，凡 `path` 里含该呼号的连线整条按最新坐标 `updateLink(..., renewTtl=false)`；
  `updateLink` 内再用 `pointsWithin(pts, old.line, 3.0)` 做 **3 米真实距离**门槛——所有节点位移都 <3 米时保留原线只续期；
  末端中继 → 本机的青蓝点线保留（停车当临时中继场景）；
  独立脚本 `aprs_link_refresh_check.py` 用例全过（起点动 / 中间中继动 / 终点动 / 无关站不动 / 蓝线段跟随 / 3 米门槛两侧）；
  全量源码 javac **EXIT=0（77 class）**
- 本机电台连线黄色（1.2.4）：`isSelfRadioCall()` 判据为「**呼号 + SSID 整串完全相等**」，
  优先比 `AprsIsPrefs.getRadioSelfCall()`（由 `RadioChannelReader` 用 `READ_BSS_SETTINGS`（组 2 命令 33）
  从电台 BSS 设置里读回的 `aprsCallsign` 6 字节 + `aprsSsid` 高 4 位，如 `ABC-1`），
  读不到时回落 `getLoginCall()` 的登录呼号，**同样整串精确比对**；不再按基呼号模糊匹配
  （`ABC` 与 `ABC-1` 算两个台站），`N0CALL`（未配置）不着色；直连线与末端线两处
- 面板显示读回呼号 + 手机坐标喂电台（1.2.4）：PTT 上方「信道/频率」行右侧新增黄字
  「电台呼号：ABC-1」（读不到显示「未知」）；读呼号失败原因（超时 / status 非 0 / 载荷过短 + HEX）
  直接写进面板 LOG，未识别回包也打 HEX，首次失败自动重试 2 次，首读延后 2.5 秒避开刚连上丢帧；
  设置面板新增「把手机 GPS 坐标喂给电台」，坐标取自 `MapView.getSelfMarker()`（与连线终点同一个点），
  每 15 秒发 `SET_POSITION`（lat/lon 为 ×60×500 的 24 位定点数，回环实测误差 0.37 m，链路分辨率约 3.7 m），
  并注册 `positionChange`（`00 00 00 0D`）—— 不注册电台不会发射位置信标；
  喂坐标带**三条省电策略**：① 每 60 秒用 `GET_POSITION`（命令 76）查电台自身定位，
      真机实测 N75 回包 19 字节 = 1 字节状态 + 18 字节坐标（解出 `34.68853 / 113.61562`，
      与其真实位置一致），读到有效坐标且与上次写入位置差 ≥20 米（排除「回显我们写入值」的假阳性）即
      **停止喂并打一行「电台已有自身定位，停止喂手机坐标」**（连有定位的 N75 时就会停，连没定位的 N76 时才喂）；
      ② 手机位移 <3 米跳过；
      ③ 连续 2 次失败退避到 60 秒一次（不再每 15 秒白等 5 秒超时拖慢轮询）；
  实测 VR-N75 读回 `ABC-1`、VR-N76 读回 `ABC-7`（与电台菜单一致），N75 黄线真机验证通过；
  全量源码 javac **EXIT=0（79 class）**
  `setStrokeColor` 均改，颜色/末端台站状态已纳入连线 signature（状态变化会触发重绘）；
  读回呼号（含电台侧改 BSS 后重读）时 `refreshAllLinks()` 立刻把已画的线按新判据重判染色；
  电台断开（`stop()`）清空该值并回调一次，线回落登录呼号判色；
  PTT 上方「信道/频率」行右侧新增黄字「电台呼号：ABC-1」（读不到显示「未知」），用于现场核对呼号+SSID；
  命令 33 失败原因（超时 / status 非 0 / 载荷过短 + HEX）直接写进面板 LOG，未识别回包也打 HEX，首次失败自动重试 2 次；
  规则自检 10 用例全过；另在 `onPosition` 的 post 里给连线逻辑加 try/catch，画线异常不再影响 Marker 上图
- 本机电台中继副本丢弃（1.2.4）：真机 LOG 显示同一个信标常成对出现——
  `ABC-7>N0GHI,WIDE1-1,WIDE2-2:=3441.23N/11336.87E-…`（蓝牙直收）与
  `ABC-7>N0GHI,XXX-1*,WIDE1*,WIDE2-2:=3441.23N/11336.87E-…`（经附近中继转发回来）。
  第二份的中继 `XXX-1` 还没坐标画不出链，还会把黄线顶掉。现在 `onPosition` 里先算
  `skipLink = isSelfRadioCall(源呼号) && !isDirectPath(路径)`，命中则该包**只进 LOG、跳过
  `updateLink` 与 `refreshLinksUsing`**（站台 Marker 照常更新），黄线只由蓝牙直收那份维持；
  别家台站的橙红链与末端青蓝不受影响。判据脚本 `aprs_self_relay_skip_check.py` **9/9 PASS**
  （用例取自 14:16:49 / 14:16:51 两份实操路径）；全量源码 javac **EXIT=0（79 class）**
- APRS 站点轨迹（1.2.5）：判据脚本 `aprs_track_check.py` **42/42 PASS**，覆盖三块——
  ① 源码规则：`TRACK_DEDUP_M = 0.5` 存在且无 `TRACK_MIN_MOVE` / `TRACK_MIN_INTERVAL` /
  `TRACK_JUMP` / `TRACK_MAX_POINTS` / `TRACK_TTL` 任何门槛常量；落点只在
  `if (AprsIsPrefs.getShowTrack(context))` 之后调用；UID 前缀 `APRSIS-TRACK-`、实线、
  线宽 3、点数 ≥2 才建 Polyline；站点老化移除处 `removeTrack(callKey(st.displayCall))`、
  路径过滤移除处与 `clearAll()` 同步删轨迹；落盘目录 `aprsfeed_tracks`、后台单线程、攒 10 点批量写、
  恢复时按 mtime 清超龄残骸；开关默认 `false`；版本 1.2.5；两段色带接成 `TRACK_PALETTE_LEN`
  连续色域、45° 最小间隔、**源码里已不存在 `boolean bandA` / `shiftInBand`**（色带不再由哈希决定）。
  ② 配色：用与 Java 同构的算法跑 20 个真实呼号，逐个校验色相落在 76–164° / 208–352°、
  与三条路径线颜色（14.4° / 53.9° / 186.1°）的最小色相距离 ≥22°、无完全同色、
  同呼号两次结果完全一致；**前 5 个站点两两色相差 ≥45°**（232° 色域 45° 档位容量就这么多，
  超出后自动退到 15° 细扫）；**`YYY-14` / `XXX-9` / `XXX-1` 三站不再同时落在绿色段**
  （上一版正是因为哈希把三站都塞进 76–164° 的 A 带，才出现「三个轨迹都差不多、像浅绿」）。
  ③ 落点去重：模拟「首包 → 同坐标重复包 → 0.3 m 重复副本 → 移动 6 m → 移动 2 m →
  量化抖动 18.5 m → 再报同坐标 → 转弯 4 m」，点数序列为 1/1/1/2/3/4/4/5 —— 6 m 与 2 m 的位移都落点
  （若按早前被否决的 30 m 门槛只会剩 2 点），证明确实没有距离门槛，只去重「坐标没变」。
  另有独立 Java 复算（`java.util.Random` 真实取值，非 Python 镜像）：三站得 285.1° `#AB1FD9` /
  332.6° `#BA0A5A` / 101.4° `#42C806`，两两最小 47.4°；五站得 285/333/152/77/210°，最小 47.4°。
  既有四条回归脚本同轮全过（`aprs_link_refresh_check.py` 16、`aprs_path_link_check.py` 11、
  `aprs_self_call_color_check.py` 10、`aprs_self_relay_skip_check.py` 9）；
  全量源码 javac 对真实 `main.jar` 编译 **EXIT=0（80 class，79 + 内部类 `TrackState`）**
- 轨迹的已知视觉表现（已向用户交代）：未压缩格式报文（`0.01 分` 格点 ≈ 18.5 m）在静止时坐标会在相邻格点
  间来回跳，轨迹表现为 20 米级的"小毛球"；压缩格式只有 ±2–5 m GPS 抖动。市区放大能看见，不影响
  「走过哪、在哪拐弯」的判读。另外去掉跳点闸后，APRS-IS 登录时的 initial 回放与 GPS 冷启动漂移
  会拉出一两条横跨很远的直线，这是预期行为。
- 1.6.0 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease` 通过，`versionCode 10600`，验签与 `zipalign -c 4` 通过；「会话里发出 → 轮询抓到 → 转 APRS」需真机复测
- 1.6.1 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease` 通过，`versionCode 10601`，验签与 `zipalign -c 4` 通过；「会话发送 → 插件通道广播 → 电台发射」需真机复测
- 1.6.2 本机编译校验（2026-12-01）：全量 `javac` EXIT=0；`assembleCivRelease` 通过，`versionCode 10602`，验签与 `zipalign -c 4` 通过；「监听挂上 + 会话发送发射」需真机复测
- 1.6.3 本机校验（2026-12-01）：`javac` EXIT=0；`assembleCivRelease` 通过，`versionCode 10603`，验签与 `zipalign -c 4` 通过；`parseMessage` 用例：`{40`+0xFF×2 → `id=[40]`、`text=[测试]`，`{a1}` → `a1`

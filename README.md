# APRS-IS Feed — 独立 ATAK 插件

兼容威诺 N 系列电台（VR-N75 / VR-N76 / VR-N7500 / VR-N7600）蓝牙接入 + APRS 网关 + 语音网关 + 当前信道/频率显示的综合 ATAK 插件：
从 APRS-IS 服务器接收位置信标上地图，同时把 N 系列电台 RF 收到的 APRS 信标接入 ATAK（可上传回 APRS-IS 网络），
并支持经蓝牙音频通道的双向语音网关。**独立插件，不依赖任何其他插件。**

- 显示名：**APRS-IS Feed**
- 当前版本：**1.1.0**（TPP 发行包：`APRS-IS-Feed-1.1.0-Feed-5.6.0-source-clean.zip`）
- 包名 / namespace：`com.atakmap.plugins.aprsfeed`
- 插件扩展入口：`assets/plugin.xml` → `ApRsIsLifecycle`
- ATAK 兼容：CIV 5.6.0（SDK：`D:\ATAK\ATAK-CIV-5.6.0-SDK`）

## 功能总览

| 能力 | 说明 |
|---|---|
| APRS-IS 接收 | 从配置的 APRS-IS 服务器（域名或 IP + 端口）读取位置信标，按标准 APRS 符号上地图 |
| 电台接入（RF） | 蓝牙 KISS TNC 接入电台：**威诺 N 系列**（VR-N75 / VR-N76 / VR-N7500 / VR-N7600）与 **联畅 UV98**（KISS 收 APRS 上地图）；电台 RF 收到的 APRS 信标实时上地图（与 IS 台站同屏） |
| APRS 网关（RF→IS） | 可开关：把电台 RF 收到的 APRS 信标转发到 APRS-IS 服务器（双向互联） |
| 语音网关 | 可开关：蓝牙音频通道双向语音——手机麦克风经电台发射、电台接收经手机播放（SBC 编码） |
| 信道/频率显示 | 威诺私有协议实时读取当前工作信道与频率，显示在 PTT 键上方；换信道 2-3 秒内更新 |
| 操作面板 | 工具栏图标 / 下拉面板：服务器地址、端口、登录呼号、Passcode、显示呼号过滤、电台选择、各网关开关、START / STOP / CLEAR MAP |
| 服务器自定义 | 地址支持域名或 IPv4/IPv6 字面量；端口任意（默认 14580） |
| 呼号过滤 | 逗号分隔多个呼号；只填基呼号 = 显示该呼号全部后缀（`-0`~`-15`）；填 `基呼号-后缀` = 只显示该精确后缀；留空 = 显示全部台站 |
| 标准 APRS 图标 | 首次启动自动导入内置 `APRS-Symbols-APRSdroid.zip` 图标集，台站按 APRS 符号表/代码显示 |
| 连接可靠性 | IPv6 优先连接、IPv4 回退（逐地址尝试）；断线自动重连（10s）；KISS 帧处理独立工作线程，多网关全开时读链路不阻塞 |
| 过期清理 | 超过 30 分钟未更新的台站自动从地图移除（可在面板改） |

## 数据流

```
RF 电台 ──蓝牙 KISS──▶ 插件 ──▶ ATAK 地图（本地显示）
                        │
                        ├──▶ APRS-IS 服务器（RF→IS 上传，网关开关）
APRS-IS 服务器 ──TCP──▶ 插件 ──▶ ATAK 地图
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
├── AprsIsManager.java            # 编排：面板 → 客户端/电台 → 过滤器 → 地图显示 → 网关
├── AprsIsDropDownReceiver.java   # 操作面板（纯代码 UI）：设置、网关开关、PTT、信道显示
├── AprsIsClient.java             # APRS-IS TCP 客户端（IPv6 优先多地址回退 + 登录 + filter 下发）
├── AprsIsFilter.java             # 客户端呼号匹配（基呼号=全后缀 / 精确后缀）
├── AprsIsLineParser.java         # TNC2 行解析 → AprsParser
├── AprsIsMapDisplay.java         # Marker 创建/更新/过期清理，APRS 符号图标
├── AprsIsPrefs.java              # 偏好（ATAK 默认 SharedPreferences，aprsfeed_* 前缀）
├── TncBluetoothClient.java       # 蓝牙 SPP KISS TNC：连接/重连、私有协议与 KISS 帧分流、kissWorker 独立线程、RF→IS 上传
├── RadioChannelReader.java       # 威诺私有协议：READ_SETTINGS/HT 状态读取当前信道、poke 立即重查、失败退避重试
├── VoiceGateway.java             # 语音网关：蓝牙音频 SBC 编码双向、PTT 活动回调
├── AprsFeedLineRouter.java       # TNC2 行路由：本地地图 + 上传分流
└── ax25/                         # 纯 Java APRS/AX.25 解析链（无 Android 依赖）
    ├── KissDecoder.java          # KISS 帧解码（标准/VGC 双布局）→ TNC2 行
    ├── AprsParser.java           # 非压缩/压缩/Mic-E/对象/第三方封装/天气 位置解析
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

## 使用说明

### 1. APRS-IS 接收（基础）

1. 打开 ATAK → 工具栏出现 APRS-IS Feed 图标，点击打开操作面板
2. 填写：
   - **Server**：`china.aprs2.net`（或任意 APRS-IS 服务器域名 / IPv4 / IPv6 地址）
   - **Port**：`14580`
   - **Login callsign**：你的 APRS-IS 登录呼号
   - **Passcode**：与登录呼号配套的 APRS-IS passcode；**留空 = 只读登录（pass -1）**，多数服务器接受
   - **Show callsigns**：过滤呼号，见上表规则（只填基呼号则显示该呼号全部后缀台站）
3. **START** 开始接收；状态栏显示 `connected · 服务器:端口`；**STOP** 断开；**CLEAR MAP** 清空台站

### 2. 电台接入与 APRS 网关（RF）

1. 先在 Android 系统蓝牙里配对电台（KISS TNC 模式）
2. 面板选择电台 MAC（下拉）→ **Connect**；连接成功后状态显示电台名 + MAC
3. 电台 RF 收到的 APRS 信标自动上地图；打开 **APRS 网关**开关后，同时上传回 APRS-IS 服务器
4. 每次电台收到 RF 数据，插件立即重查信道，保证显示跟随

兼容电台：
- **威诺 N 系列**（VR-N75 / VR-N76 / VR-N7500 / VR-N7600）：KISS 收 APRS 上地图 + APRS 网关 + 语音网关 + 信道/频率显示（N76 已实测；N75 / N7500 / N7600 同系列协议栈，预期兼容）
- **联畅 UV98**：可连接，KISS 收 APRS 信标上地图（含 APRS 网关上传）；**不支持 PTT 控制**——
  语音网关与信道/频率显示不可用

### 3. 语音网关

打开 **语音网关** 开关后：PTT 键发射手机麦克风音频；电台接收的语音经蓝牙音频回放。
语音网关与 APRS 网关可同时开启（读线程分流保证互不阻塞）。

### 4. 信道/频率显示

连接 N76 后，PTT 键上方常驻显示当前信道名 + 频率。
通过威诺私有协议 `READ_SETTINGS`（A/B VFO + 活跃位）实时读取，换信道 2-3 秒内更新；
多网关全开时推送受限，退出插件界面再进入即恢复显示（读链路始终正常）。

## 版本历史

| 版本 | 内容 |
|---|---|
| 1.1.0 | 新增：N76 蓝牙 KISS TNC 电台接入（RF 信标上地图）、APRS 网关（RF→IS 上传）、语音网关（蓝牙音频双向）、PTT 上方当前信道/频率显示（READ_SETTINGS 实时同步）；KISS 帧独立工作线程处理（多网关全开读链路不阻塞）、换信道实时显示（poke / READ_SETTINGS / 失败退避重试） |
| 1.0.x | 纯接收型 APRS-IS 位置信标：服务器自定义（IPv6 优先 + IPv4 回退）、登录呼号/Passcode、呼号过滤、标准 APRS 符号图标、断线重连、过期清理 |

## 验证记录（1.1.0，本机）

- 全量源码对真实 `main.jar` + Android 框架 stub 编译：**EXIT=0**，141 个 class
- 单元测试：`AprsIsFilterTest` 19 断言 + `AprsIsLineParserTest` 24 断言 = **43 断言全部通过**
- 服务器实测（2026-10-28）：`china.aprs2.net:14580` 按基呼号配置 filter 后 8 秒内即收到匹配台站
  （如 `!3212.66N/12144.99E`，江苏吕四港，符号 /Y）；空 `# filter` 会被服务器拒绝
- N76 实测（2026-11-02）：KISS TNC 蓝牙接入 RF 信标正常上地图；READ_SETTINGS 换信道实时同步
  （`settings chA=.. chB=.. vfoX=.. -> channel=N`）；KISS 事件订阅在固件被拒（`register event N not acked`），
  轮询 + poke 路径为最终方案
- 网络事实：部分运营商网络 IPv4→APRS-IS:14580 被拦、IPv6 可达；客户端已实现 IPv6 优先 + IPv4 回退

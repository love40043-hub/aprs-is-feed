# APRS-IS Feed 1.4.3 发行说明

**包名** `com.atakmap.plugins.aprsfeed` ｜ **版本名** `1.4.3 (<vcs>) - [5.6.0]` ｜ **versionCode 11403**（1.4.2 是 11402，可直接覆盖安装）

1.4.3 = 1.4.2 的哑光战术风 UI 与全部收发功能，**新增电台信道管理能力与主面板信道四宫格**，并补齐首次打开刷新、哑音弹窗、单守误激活等现场反馈缺陷。收发行为（网络短消息、Mic-E/SOS 紧急告警、组消息过滤、`-7`/`-15` 同台站判断）与 1.4.1 / 1.4.2 一致。

## 一、本版改了什么

| 类别 | 内容 |
|---|---|
| 电台协议 | 移植 N76/N75（威诺与外贸 UVPro 同源）私有协议：`CMD_READ/WRITE_RF_CH`、`CMD_READ/WRITE_SETTINGS`、`BitWriter` 帧格式、`sendCommandSync` + `commandLock`、写后回读校验；新增 `RadioChannelReader` 的信道读写、守候/副频道/APRS 数字信道、单守/双守、删除信道、发射侧切换能力 |
| 信道管理页 | 独立页面：GBK 中文信道名正常显示、180 信道恒列表（空占位 + 稀疏探测）、「只显示有数据」过滤、接收/发射双频率列、预设 51 CTCSS + 104 DCS 哑音选择、自适应列宽、隐藏式编辑区与写入/删除按钮（二次确认防误触） |
| 发消息页 | 战术风重设计，与设置页四 Tab 同色系 |
| 主面板 | 遥测区改为信道四宫格（主信道 / APRS 信道 / 副信道 / PTT），不显示信道号，只显示名称与接收/发射频率；标题行显示电台呼号；单守时副信道格显示「单守模式」；顶部「发消息 / 信道 / 设置」三按钮亮边统一 |
| 发射侧切换 | 主/副信道格去掉跳信道页的点击监听，改为**长按 3 秒**写电台设置切 PTT 发射侧（`doubleChannel` 1↔2，`vfoX` 兜底），选中格亮边高亮；APRS 格不做任何动作，单守时副信道格禁用变灰、点不动 |
| 即时刷新 | 信道页每次写操作完成后主动刷新四宫格；已有 `EVENT_HT_*` 电台事件通知转发给四宫格（900ms 防抖 + 1.5s 节流），解决切模式后必须退出重进才变化 |
| 现场缺陷修复 | 蓝牙连上后首次打开副/APRS 信道格空白（连接回调 + 有限次重试）；点哑音用插件 Context 弹系统对话框导致 ATAK 闪退（改用 MapView UI Context + 内联预设列表兜底）；单守点主信道误激活双守（设置帧 `doubleChannel==0` 时一条写帧都不发） |

## 二、读取信道的时机（未改动）

蓝牙连接成功后只刷新四宫格所需的设置帧与副/APRS 两帧；**全量 180 信道表仍只在进入信道管理页时扫描**。这样避免连接瞬间长时间占用蓝牙命令通道，把读电台呼号、喂 GPS、四宫格刷新挤慢。

## 三、TPP 源码包

**文件** `release/1.4.3/APRS-IS-Feed-1.4.3-Feed-5.6.0-source-clean.zip`（745,746 B）
**SHA-256** `a7370f30091a9c7a7503c56f9e9f615d9a9e93cedaf11f4559daacfb1e3d9d23`

- 顶层目录 `APRS-IS-Feed/`，137 个文件；相对 1.4.2 包只多 `RELEASE-1.4.2.md`，无缺失。
- 生成方式：`git ls-files -z` 已入库集合 + 当前工作区内容，剔除 `app/libs/`（main.jar 由 TPP 注入）、`release/`、`build/`、`.git/`、`.takdev/`、`local.properties`、`keystore.properties`、`*.jks`、根目录历史 zip。
- 保留 `gradlew` + wrapper + `atak-gradle-takdev.jar` + `plugin.xml` + `assets/APRS-Symbols-APRSdroid.zip` + `tools/sign-release.ps1`；`PLUGIN_VERSION=1.4.3`、versionCode 11403。
- **独立重建实测**：解压到全新目录，只补 `app/libs/atak-civ/main.jar` + 测试 keystore + `local.properties` 模拟 TPP 环境，`./gradlew assembleCivDebug -PlocalDev=true` → BUILD SUCCESSFUL 42s，产物 `ATAK-Plugin-APRSFeed-1.4.3-tpc-5.6.0-civ-debug.apk`（595,919 B）。无 `.git` 时 vcs 标签为 `tpc`，属正常差异；该 APK 仅为验证产物，不是发行包。
- 逐项结构/内容校验见 `release/1.4.3/TPP-校验记录.txt` 与 `release/1.4.3/SHA256SUMS.txt`。

## 四、提交与签名

沿用 1.3.1 / 1.4.1 / 1.4.2 同一份发行证书（CN=N0ABC ... love40043-hub，SHA-256 `32:39:FB:F5:6A:04:D2:F4:9F:B8:EF:6D:1D:63:BB:3A:EB:7E:15:A5:33:D7:73:EC:E8:20:F5:BE:E8:49:93:18`），可直接覆盖升级。

流程：tak.gov 门户登记证书 / 申请白名单 → 本版源码包推 TPP 源码仓云编译 → 拿回 APK 用 `tools/sign-release.ps1` 以发行密钥重签 → 上传 APK 走白名单审核。发行密钥与 `keystore.properties` 不入库、也不在源码包内。

本版代码、源码包与说明以 annotated tag **v1.4.3** 作为 TPP 源码备份锚点，与 `v1.4.1` / `v1.4.2` 同例。

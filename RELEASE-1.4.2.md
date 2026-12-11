# APRS-IS Feed 1.4.2 发行说明

**包名** `com.atakmap.plugins.aprsfeed` ｜ **版本名** `1.4.2 (<vcs>) - [5.6.0]` ｜ **versionCode 11402**（1.4.1 是 11401，可直接覆盖安装）

1.4.2 = 1.4.1 的全部收发功能集合，**不新增任何功能开关**，改的是界面与长期运行稳定性。收发行为（网络短消息、Mic-E/SOS 紧急告警、组消息过滤、`-7`/`-15` 同台站判断）与 1.4.1 完全一致。

## 本版改了什么

| 类别 | 内容 |
|---|---|
| 主面板 UI | 重做为哑光战术风：深色底 + 低饱和灰绿强调；三色状态灯、LINK-01 蓝牙电台 / LINK-02 APRS 网络 / TELEMETRY / PTT / LOG 分区；运行时状态色、PTT 按下态同步 |
| 设置 UI | 40+ 控件由单列表平铺改为四个 Tab（连接 LINK / 显示 VIEW / 消息 MSG / 网关 GW），同色系 |
| 图标 | 工具栏图标改为透明底白色剪影（定位针 + 波纹），修复实心底图在 ATAK tint 下变纯白块的问题；覆盖 mdpi～xxxhdpi 五档 |
| 内存稳定性 | `AprsChatBridge` 重传耗尽后清理 `pending`（原来泄漏）；`AprsIsMapDisplay` 轨迹点加 20000 上限滑动窗口 + 超限原子重写（原来无上限增长） |
| 版本号 | `PLUGIN_VERSION` → 1.4.2；面板页脚改为动态读 `BuildConfig.PLUGIN_VERSION`，消除硬编码 |

## TPP 源码包

**文件** `APRS-IS-Feed-1.4.2-Feed-5.6.0-source-clean.zip`（724,437 B）
**SHA-256** `2f4828f88a2f2abe974b7f6424919271604b79cfd7d7aa51494a69b2af6c7cf9`

- 顶层目录 `APRS-IS-Feed/`，140 个文件，结构与历次提交一致。
- 已剔除 `app/libs/`（main.jar 由 TPP 注入）、`release/`、`build/`、`.git/`、`.takdev/`、`local.properties`、keystore/凭据。
- 保留 `gradlew` + wrapper + `atak-gradle-takdev.jar` + `plugin.xml` + `assets/APRS-Symbols-APRSdroid.zip` + `tools/sign-release.ps1`。
- 详细校验见 `release/1.4.2/TPP-校验记录.txt`。

## 提交与签名

沿用 1.4.1/1.6.3 同一份发行证书（CN=N0ABC ... love40043-hub，SHA-256 `32:39:FB:F5:6A:04:D2:F4:9F:B8:EF:6D:1D:63:BB:3A:EB:7E:15:A5:33:D7:73:EC:E8:20:F5:BE:E8:49:93:18`），可直接覆盖升级。
流程：源码包推 TPP 源码仓云编译 → 拿回 APK 用 `tools/sign-release.ps1` 用发行密钥重签 → 上传 tak.gov 白名单审核。

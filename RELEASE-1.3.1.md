# APRS-IS Feed 1.3.1 — 发行说明

- 版本：1.3.1（测试版收敛版；`versionCode` 由 `PLUGIN_VERSION` 自动换算）
- 目标：ATAK-CIV 5.6.0
- 发布时间：2026-11-26

## 本次修复

### Android 12 以下「误报缺少附近设备权限」

现象：在 Android 9 / 10 / 11 上，系统定位已开、蓝牙开关已开、ATAK 权限页也已授予，连接蓝牙电台时插件仍提示「需要附近设备蓝牙权限」，无法连接到电台。

原因：`BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` 是 Android 12（API 31）才引入的运行时权限。在 API ≤ 30 上这两个权限名根本不存在，`checkSelfPermission` 对其查询恒返回 `DENIED`；旧代码无条件查 `BLUETOOTH_CONNECT`，于是恒判为「缺权限」。

修复：新增 `BtPerm`，按 `Build.VERSION.SDK_INT` 分档：

| 场景 | API ≥ 31 | API ≤ 30 |
| --- | --- | --- |
| 建立 SPP 连接 | 检查 `BLUETOOTH_CONNECT` | 检查 `BLUETOOTH`（普通权限，安装即授予） |
| 设备发现（暂未启用） | 检查 `BLUETOOTH_SCAN` | 检查 `ACCESS_FINE_LOCATION` + 系统定位开关 |
| 录音（语音网关） | `RECORD_AUDIO` | `RECORD_AUDIO`（仍为运行时权限，需用户授予） |

同时把提示文案按版本区分：API ≥ 31 提「附近的设备」，API ≤ 30 不再提这个不存在的开关，改为提示确认蓝牙已开、电台已配对、且未被其它 App 占用。

受影响文件：

- `app/src/main/java/com/atakmap/plugins/aprsfeed/BtPerm.java`（新增）
- `app/src/main/java/com/atakmap/plugins/aprsfeed/AprsIsManager.java`（`startTnc` / `startVoice` 权限判断）
- `app/src/main/java/com/atakmap/plugins/aprsfeed/AprsIsDropDownReceiver.java`（配对设备列表 `SecurityException` 日志）
- `build.gradle`（`PLUGIN_VERSION` 1.3.0 → 1.3.1）
- `app/build.gradle`（发行版签名改为读取仓库根 `keystore.properties`，缺失时回落到 SDK demo keystore）
- `.gitignore`（忽略 `*.jks` 与 `keystore.properties`）

## 验证

实机（Android 9 与 Android 12 各一台，均连接 VGC VR-N76 电台）：

- 蓝牙 SPP 连接：通过
- 信道名称/频率显示：通过
- RF 信标（KISS 帧）上图：通过
- 语音网关（双向音频）：通过

编译校验：android-36 `android.jar` + ATAK-CIV 5.6.0 `main.jar` + aapt2 生成的 `R.java`，全量 `javac` 通过（110 个 class，`BuildConfig` 用桩）。

## 已知限制

- 本轮未在真机重跑 APRS-IS 接收链路（4G/Wi-Fi 侧未变，仍为 1.3.0 逻辑）。
- API ≥ 31 的「首次拒绝后再改授权」回退路径未实测；代码在每次连接前重新检查，理论上授权后即可连通。
- API ≤ 30 的语音网关仍需要用户授予一次 `RECORD_AUDIO`，无自动授予路径（非设备管理员身份做不到）。

## 发行版签名

- 密钥库：`D:\Doubao\APRS-IS-Feed-keys\release-keystore.jks`（PKCS12，别名 `aprsfeed`，RSA 3072，有效期 10000 天）
- 证书主题：`CN=BG6KYT, OU=APRS-IS Feed Plugin, O=love40043-hub, L=Zhengzhou, ST=Henan, C=CN`
- SHA-256：`32:39:FB:F5:6A:04:D2:F4:9F:B8:EF:6D:1D:63:BB:3A:EB:7E:15:A5:33:D7:73:EC:E8:20:F5:BE:E8:49:93:18`
- SHA-1：`B9:B2:7E:2A:F5:17:D6:9C:98:30:94:A1:4C:B7:CC:E0:29:84:02:0B`
- 口令写在仓库根 `keystore.properties`（未入库），**必须与 jks 一起备份**：丢了这个密钥库，后续版本无法覆盖升级同一个插件。

## 构建

- 调试包（无需 takrepo）：`./gradlew assembleCivDebug -PlocalDev=true`
- 发行包（TPP 提交通用）：`./gradlew assembleCivRelease`，需要 `takrepo.url` / `takrepo.user` / `takrepo.password` 注入 `atak.proguard.mapping`；GitHub Actions 上没有 takrepo，release 只能在 TPP 官方流水线或本地已配置 takrepo 的环境构建。

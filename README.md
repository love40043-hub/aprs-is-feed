# APRS-IS Feed — 独立 ATAK 插件

纯接收型 APRS-IS 位置信标插件：从用户配置的 APRS-IS 服务器（域名或 IP + 端口）读取位置信标，
以标准 APRS 符号显示在 ATAK 地图上。**独立插件，不依赖任何其他插件。**

- 显示名：**APRS-IS Feed**
- 包名 / namespace：`com.atakmap.plugins.aprsfeed`
- 插件扩展入口：`assets/plugin.xml` → `ApRsIsLifecycle`
- ATAK 兼容：CIV 5.6.0（SDK：`D:\ATAK\ATAK-CIV-5.6.0-SDK`）

## 功能

| 能力 | 说明 |
|---|---|
| 纯接收 | 只从 APRS-IS 服务器收数据并上地图，不向 APRS 网络发任何位置 |
| 操作面板 | 插件工具栏图标 / APRS-IS Feed 面板：服务器地址、端口、登录呼号、Passcode、显示呼号过滤、START / STOP / CLEAR MAP |
| 服务器自定义 | 地址支持域名或 IPv4/IPv6 字面量；端口任意（默认 14580） |
| 呼号过滤 | 逗号分隔多个呼号；`BG6ABC` = 基呼号 + 全部后缀（`-0`~`-15`）；`BG6ABC-9` = 只显示该精确后缀；留空 = 显示服务器推送的全部台站 |
| 标准 APRS 图标 | 首次启动自动导入内置 `APRS-Symbols-APRSdroid.zip` 图标集，台站按 APRS 符号表/代码显示（如 `/Y` 车辆、`/r` 中继） |
| 连接可靠性 | IPv6 优先连接、IPv4 回退（逐地址尝试）；断线自动重连 |
| 过期清理 | 超过 30 分钟未更新的台站自动从地图移除（可在面板改） |

## 源码结构

```
app/src/main/java/com/atakmap/plugins/aprsfeed/
├── ApRsIsLifecycle.java          # 插件生命周期（plugin.xml 入口）
├── ApRsIsMapComponent.java       # 地图组件：注册面板广播 + 图标集自动导入
├── ApRsIsTool.java               # 工具栏快捷图标
├── AprsIsManager.java            # 编排：面板 → 客户端 → 过滤器 → 地图显示
├── AprsIsDropDownReceiver.java   # 操作面板（纯代码 UI，无 XML 布局）
├── AprsIsClient.java             # TCP 客户端（IPv6 优先多地址回退 + 登录 + filter 下发）
├── AprsIsFilter.java             # 客户端呼号匹配（基呼号=全后缀 / 精确后缀）
├── AprsIsLineParser.java         # TNC2 行解析 → AprsParser
├── AprsIsMapDisplay.java         # Marker 创建/更新/过期清理，APRS 符号图标
├── AprsIsPrefs.java              # 偏好（ATAK 默认 SharedPreferences，aprsfeed_* 前缀）
└── ax25/                         # 纯 Java APRS 解析链（无 Android 依赖）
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

1. 打开 ATAK → 工具栏出现 APRS-IS Feed 图标（或下拉面板入口），点击打开操作面板
2. 填写：
   - **Server**：`china.aprs2.net`（或任意 APRS-IS 服务器域名 / IPv4 / IPv6 地址）
   - **Port**：`14580`
   - **Login callsign**：你的 APRS-IS 登录呼号（如 `BG6KYT`）
   - **Passcode**：与登录呼号配套的 APRS-IS passcode；**留空 = 只读登录（pass -1）**，
     多数服务器接受。passcode 算法：`h=0x73e2; for i,c in enumerate(call): h ^= ord(c)<<(8*(i%2)); passcode=h & 0x7fff`
     （例：`BG6KYT` → `11215`）
   - **Show callsigns**：过滤呼号，见上表规则（如 `BG4UVY` 显示该呼号全部后缀台站）
3. **START** 开始接收；状态栏显示 `connected · 服务器:端口`
4. **STOP** 断开；**CLEAR MAP** 清空地图上的 APRS 台站

## 验证记录（本机，2026-10-29）

- 全量源码（16 个文件）对真实 `main.jar` + Android 框架 stub 编译：**EXIT=0，零错误零警告**
- 单元测试：`AprsIsFilterTest` 19 断言 + `AprsIsLineParserTest` 24 断言 = **43 断言全部通过**
- 服务器实测（2026-10-28）：`china.aprs2.net:14580` 订阅 `# filter b/BG4UVY*` 8 秒内即收到
  `bg4uvy-8>...!3212.66N/12144.99E...`（江苏吕四港，符号 /Y）；空 `# filter` 会被服务器拒绝
  （插件只在配置了过滤呼号时才下发 filter，行为正确）
- 网络事实：部分运营商网络 IPv4→APRS-IS:14580 被拦、IPv6 可达；客户端已实现 IPv6 优先 + IPv4 回退

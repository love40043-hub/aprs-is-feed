# APRS-IS Feed 1.4.1 发行说明

**包名** `com.atakmap.plugins.aprsfeed` ｜ **版本名** `1.4.1 (<git短号>) - [5.6.0]` ｜ **versionCode 11401**（1.4.0 是 11400，可直接覆盖安装）
**APK** `ATAK-Plugin-APRSFeed-1.4.1-civ-release.apk`（535,643 B ｜ SHA-256 `15ABD472440654E694608E638790D7BBE07DCD1BC4F684B8E9813E327645230A`）

1.4.1 = 1.4.0 的功能集合（设置里无手动发送、无 AX.25 实验项，聊天库轮询兜底保留，界面示例呼号全是 `N0ABC` 之类假呼号）+ 四个收发缺陷修复。**没有新增任何功能开关**，装完即生效。

## 一、修了什么（「别人从网络发来的消息在 ATAK 里收不到」）

| # | 根因 | 修法 |
|---|---|---|
| 1 | 服务器过滤只发 `b/呼号*`（只收白名单台站**发出**的包）和 `r/纬度/经度/半径`（只收**带位置**的包）；APRS 短消息既没有位置、发送方也不在 `b/` 白名单里 → aprsc 一行都不推 | `buildServerFilter` 增加 `g/基号*` 组消息过滤（对每个本机身份取去掉 SSID 的基号，`-7` 与 `-15` 一并覆盖） |
| 2 | 读循环里 `if (!centreValid) continue;` —— ATAK 没有 GPS 定位（手机顶部 `NO GPS`）时整条数据流被丢，包括发给自己的短信 | 删掉这道闸；未定位时只影响「`r/` 范围过滤是否下发」，不影响收包 |
| 3 | 读循环里 `if (!receiveEnabled) continue;` —— 关掉「读取服务器数据」连消息与告警一起丢 | 主开关只管「画不画台站」：短消息、Mic-E 紧急/优先、SOS/MAYDAY 文本一律照常送达 |
| 4 | 收信人判断按整串比对，对端回给 `-7`（电台）而本机 `-15`（网络）登录时不认 | 新增 `AprsStationId.base()`，`aprSameStation()` 按基号比较，`-7`/`-15` 视为同一台站 |

顺带修的两处：过滤器改为与「上次真正下发过的完整 filter 串」比对（原来只比范围值，改登录呼号/显示呼号不会重下发）；`start()` 里把 filter 串记入 `lastSentFilter`，避免连上后又误判「变化」重发一遍。

## 二、你问的那件事：关掉「读取服务器数据」后，网络来的紧急/求救还会不会提示？

**1.4.1 会；1.4.0 及以前不会。**

| 场景（网络 APRS-IS 数据） | 1.4.0 及以前 | 1.4.1 |
|---|---|---|
| 普通位置信标 | 开关关 → 不显示 | 开关关 → 不显示（原行为保留） |
| 短消息 / 会话注入 | 开关关 → **丢** | 开关关 → **照样进聊天、照样提示** |
| Mic-E 紧急 / 优先（`111` / `110` 状态位） | 开关关 → **不报警**（整行 continue 吃掉） | 开关关 → **报警、弹条目、进日志**，只是不在地图上画这个台站 |
| SOS / MAYDAY / EMERGENCY / HELP 文本（正文前 10 字符命中） | 开关关 → **不报警** | 开关关 → **报警**（弹窗 + 聊天里一条完整 SOS 消息） |

`AprsEmergencyAlerts` 里本来就没有「只对 RF 生效」的条件，唯一的掐断点就是客户端的读闸；所以把读闸改成「只停位置」后，告警链路自然通了。RF（电台）那一路的告警逻辑一直独立，未受影响。

注意：这两个告警自身还有独立开关（设置里「紧急告警」段：Mic-E 告警、SOS 文本告警），**总开关关掉时也不会提示**，那是用户明确关闭，不是 bug。

## 三、装完怎么验

1. 覆盖安装（11401 > 11400，保留设置与联系人）。
2. 打开「设置 → 服务器/呼号/验证码」，确认登录呼号已填；回到主面板点「设置」，在 LOG 里应能看到 `服务器过滤已更新: g/XXXX* b/…` 之类一行（没有 `g/` 就是没生效）。
3. 用另一台设备/另一个软件（aprs.fi 的「发送消息」、或对端电台）给**你的登录呼号基号**（不带 SSID 也行）发一条 APRS 短消息。
4. 手机哪怕顶部是 `NO GPS`，也应看到：
   - 聊天里出现该对端的会话消息；
   - LOG 有 `MSG 收到 ...`（或等价）一行。
5. 再关掉「读取服务器数据」，重复第 3 步：地图上不该多出台站，但聊天消息仍在；发一条正文以 `SOS ` 开头的消息，应弹出 SOS 告警。

## 四、边界（未改，已知）

- 关掉「读取服务器数据」时，网络来的**位置**不进地图、不进台站联系人、不触发 RF 连线，也不参与 SOS 消息的「坐标兜底」（SOS 文本本身不带坐标时，退化为无坐标提示）。
- 呼号脱敏只覆盖插件自带文案/示例与文档；状态行、LOG、联系人里的呼号来自电台与服务器的**实时数据**，仍按真实呼号显示（要隐藏需另做开关）。
- `AprsChatBridge.pending` 重试耗尽不清理、`TrackState.pts` 无上限（轨迹默认关），两处旧隐患仍在。

## 五、构建与签名

- 构建：`gradlew.bat assembleCivRelease --no-daemon "-Dorg.gradle.jvmargs=-Xmx2048m -Datak.proguard.mapping=D:/Doubao/tmp/empty-mapping.txt"`
- 签名证书 SHA-256：`3239fbf56a04d2f49fb8ef6d1d63bb3aeb7e15a533d773ece820f5bee8499318`（与 1.4.0 同一把 keystore，可直接覆盖）
- `zipalign -c 4` 通过；`apksigner verify` 通过（仅两条 `META-INF` 元数据未受签名保护的常规 WARNING）
- dex 反查：`BG6KYT=0`、`BH6IDD=0`、`N0ABC=5`、`AX.25=0`（`ax25` 仅是内部解析包名，不是被删的那两项功能）

## 六、TPP 源码包

**文件** `APRS-IS-Feed-1.4.1-Feed-5.6.0-source-clean.zip`（773,882 B，按 2026-12-01 清理后的 `main` 重新导出）；SHA-256 以发行目录里 `SHA256SUMS.txt` 记录为准（zip 内也有一份同版本源码，故无法自指哈希）。

- 生成方式改为 `git archive HEAD` 导出**已入库内容**，再剔除 `app/libs/`（ATAK SDK 由 TPP 提供）、`release/`、根目录历史源码包；因此包内不会夹带 `.git`、`build/`、`.takdev/`、`keystore.properties`、本地 SDK 路径依赖之外的杂物。
- 顶层目录仍是 `APRS-IS-Feed/`（与 1.2.3–1.3.1 历次提交结构一致），内含 `gradlew` + `gradle/wrapper/gradle-wrapper.jar`、`build.gradle`、`settings.gradle`、`app/` 全量源码、`app/src/main/assets/plugin.xml`。
- **本次修正了一个历史包的隐性缺料**：老做法的 `robocopy /XF *.zip` 连 `app/src/main/assets/APRS-Symbols-APRSdroid.zip`（242,456 B，APRS 图标集）一起排掉了，云端编出的包会缺图标集。1.4.1 的包已把该资产包含在内。
- **已实测验证**（不是只看大小）：把该 zip 解到全新目录、只补上 `app/libs/atak-civ/main.jar` + 测试 keystore 模拟 TPP 环境，`assembleCivRelease` **BUILD SUCCESSFUL 1m26s**，产物 `versionCode 11401`、`versionName 1.4.1 (tpc) - [5.6.0]`、535,567 B（与本机签名包 535,643 B 差 76 B，差异只来自无 `.git` 时 vcs 标签变 `tpc`），`assets/APRS-Symbols-APRSdroid.zip` 在包内，`BG6KYT=0`、`N0ABC=5`、`AX.25=0`。
- 与本地签名包的 76 B 差异不影响功能；TPP 云端编译后仍需用 `tools/sign-release.ps1` 用发行密钥重签再上传。

## 七、仓库清理与 tag 备份（2026-12-01）

- 删除 `release/1.3.2`–`release/1.3.9`、`release/1.4.0`（旧编号）、`release/1.5.0`、`release/1.6.0`–`release/1.6.7` 及其 APK / 源码包 / RELEASE 说明 / 校验和，共 106 个已入库文件；README 中这些版本的历史条目与验证记录一并移除。
- 保留 `release/1.3.1` 及更早版本、`release/1.4.0-clean`、`release/1.4.1`。
- 删除本地与远端标签 `v1.3.2`–`v1.3.9`、`v1.4.0`、`v1.5.0`、`v1.6.0`–`v1.6.7`；`v1.4.1` 重新指向包含本说明与 TPP 源码包的提交，作为 TPP 代码的备份锚点。
- 只在当前分支删除，Git 历史里仍可检索旧文件；未做历史重写。



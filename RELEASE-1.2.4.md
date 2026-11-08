# APRS-IS Feed 1.2.4 发行说明

- 包名（TPP 源码包）：`APRS-IS-Feed-1.2.4-Feed-5.6.0-source-clean.zip`（**待云编译后打包**，本机尚未生成）
- 版本：`ext.PLUGIN_VERSION = "1.2.4"`，`ATAK_VERSION = 5.6.0`
- 根文件夹：`APRS-IS-Feed/`（无空格，TPP 预检硬要求）

## 本次 1.2.4 包含的改动

1. **连线随节点位置实时重画**：任一被这条线引用的台站（起点源站 / 中间中继 / 末端中继）
   上报位置与上次相比变化超过 **1e-5 度（约 1.1 米）**，立刻按最新坐标整条重算并重绘，**300 ms 节流**。
   修复「车台（末端中继）自己发新信标，引用它的红线终点却停在旧位置」。
2. **末端中继 → 本机的青蓝点线保留**：用于车停高处当临时 APRS 中继、手台随身走远时看「电台 → 我」的距离。
3. **本机电台自己上报的信标连线改为黄色**：源呼号（忽略 SSID）等于登录呼号时，直连线/末端线用
   黄色 `0xFFFFEB3B`，与普通 RF 直连的青蓝 `0xFF00E5FF` 区分；蓝牙电台就在终端旁边，这条线本来只有几米。
4. **画线异常隔离**：`onPosition` 里先建/更新 Marker，再用 try/catch 包住连线逻辑，
   画线出任何异常都不会影响站台上图。
5. 重画与终点跟随**都不续期 10 分钟老化**：线是否过期只由源站自己的 RF 包决定。
6. 本行以下沿用 1.2.3：连线老化 10 分钟；站台老化默认 61 分钟；「显示 RF 连线」默认开启；
   中继缺坐标跳过该节点并写日志「缺少DIGI坐标」。

## 行为示意

```
源站 ──橙红虚线──▶ 中间中继 ──橙红虚线──▶ 末端中继 ──青蓝点线──▶ 终端(ATAK self)
   ↑                                          ↑                        ↑
 位置变→重画                                位置变→重画              移动≥10m 或 MAP_MOVED→跟随

本机电台自己（登录呼号，忽略 SSID）上报的信标：──黄色点线──▶ 终端
```

- 橙红段的跳动节奏 = 各中继发信标的节奏（分钟级）；
- 青蓝段的跳动节奏 = 终端位置刷新（2 秒轮询 / 地图事件，位移 ≥10 米）；
- 黄色段只在「源呼号 = 登录呼号（基呼号相同）」时出现，未配置登录呼号（N0CALL）时不着色。

## 已剔除（TPP 规范要求）

- `app/libs/atak-civ/main.jar`
- `app/libs/atak-civ/android_keystore`
- `gradle/takdev/atak-gradle-takdev.jar`

`gradlew` 权限 0755，其余 0644；无中文文件名；不打包旧 zip，也不打包本说明文件。

## 校验记录（本机）

- 全量源码对真实 `main.jar` + Android 框架 stub：`javac` **EXIT=0 / 76 class**
- 连线重画规则独立脚本 `D:\Doubao\tmp\aprs_link_refresh_check.py`：**10/10 PASS**
  （起点动 / 中间中继动 / 末端中继动 / 无关台站不动 / 蓝线段跟随终点）

## 包体存放

本机尚未生成 1.2.4 的 TPP 源码包；待云编译（GitHub Actions `build.yml`，`workflow_dispatch` 手动触发）
确认构建通过后，再用 `D:\Doubao\tmp\pack_tpp_source.py` 打包并跑 `check_tpp_zip.py` 独立校验。

1.2.3 包体已归档在本仓库根目录（`APRS-IS-Feed-1.2.3-Feed-5.6.0-source-clean.zip`，503,070 B，
SHA-256 `44A80029…40CC`，git blob `2fa29534…`）。1.2.4 包体打好后按同样方式归档到根目录；
注意 `.gitignore` 里有 `*.zip`，归档时需 `git add -f APRS-IS-Feed-1.2.4-Feed-5.6.0-source-clean.zip`。

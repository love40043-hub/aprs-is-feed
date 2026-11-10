# APRS-IS Feed 1.2.5 发行说明

- 包名（TPP 源码包）：`APRS-IS-Feed-1.2.5-Feed-5.6.0-source-clean.zip`
- 版本：`ext.PLUGIN_VERSION = "1.2.5"`，`ATAK_VERSION = 5.6.0`
- 根文件夹：`APRS-IS-Feed/`（无空格，TPP 预检硬要求）
- 1.2.5 在 TPP 站点**从未签过**（已签过的是 1.0.1 / 1.2.0 / 1.2.1），不触发「重复版本」预检拒绝

## 本次 1.2.5 唯一的新增功能：APRS 站点轨迹

收到台站坐标就在地图上落点，把同一站点的历次坐标用线连起来，视觉上就是"这个站去过哪"。
RF 电台收的包与 APRS-IS 网络收的包**两个来源都算**——网络数据本来不画路径连线，但照样要画轨迹。

### 口径（全部按用户定的执行，一条没加）

1. **不设距离门槛**：收到坐标就落点。只有「与上一个已落点相距 < **0.5 米**」（等于坐标完全没变）
   才跳过——这不是距离门槛，而是去重：静止台站每隔几十秒重报同一个坐标，不去重会不断堆零长度线段。
   先前被否决的 30 m 门槛不做，原因已确认：智能信标在直线段靠"时间+距离"触发没问题，但**转弯时是连续
   短时间、短距离发信标**，30 m 门槛会把弯道的点全吞掉，一个弯直接拉成直线。
2. **不设时间门槛**：没有最小上报间隔。
3. **不设跳点闸**：只要呼号还没从地图上消失，再收到数据就连线。代价是 APRS-IS 登录时的 initial
   回放、GPS 冷启动漂移会拉出一两条横跨很远的直线——已向用户说明并被接受。
4. **不设点数上限**：点列表只增不减，点数天然被站点老化封顶。
5. **轨迹没有独立 TTL**：完全跟随站点。站点按面板设置的老化时间（默认 **61 分钟**）从地图移除时，
   它的轨迹线与磁盘数据在同一处代码里一起删除。
6. **站点身份 = 呼号 + SSID 整串**（`callKey()` 转大写，与既有"呼号+SSID 整串精确比对"口径一致）：
   `BG6KYT-1` 与 `BG6KYT-7` 是两个站点、两条轨迹，各自颜色。
7. **每个站点一条线、颜色不同**：轨迹颜色在建轨迹时**一次性分配并存进 `TrackState.color`**，
   不每帧重算（否则会闪色）。取色不是纯随机 RGB，而是限定在可用色域内：
   - 已用于路径连线的三种颜色各让开 ≥22°，得两段可用色相：**76°–164°** 与 **208°–352°**，
     **两段接成一条 232° 的连续可用色域**（橙红 `0xFFFF5722` ≈14°、黄 `0xFFFFEB3B` ≈54°、
     青蓝 `0xFF00E5FF` ≈186°）；
   - 饱和度 **0.85–1.00**、明度 **0.72–0.88**（早先 0.80 起的明度压出来偏粉白，细线上看不出差别）；
   - 取色种子来自呼号整串哈希，**同一呼号重启后仍是同色**；但哈希**只决定「从色域的哪一点开始找」，
     不决定落在哪一段**——接着沿这 232° 整段按 **45° 一档**往前试，第一个与所有在场轨迹都够开的就是它，
     232° 排不下 5 个以上时按 15° 细扫兜底；另有 RGB 欧氏距离 <60 的兜底判据；
   - **上一版为什么还是"一片浅绿"**：哈希 `nextBoolean()` 决定色带，色带 A（76°–164°）整段都是绿，
     20 个真实呼号里有 10 个抽到 A 带；而且推档被 `shiftInBand` 锁在带内绕，**永远跳不出绿色**。
     一屏三个站全在 A 带时，就是三片浅绿。现在改成跨色带连续择位，三站实测落到
     285.1° `#AB1FD9`（紫红）/ 332.6° `#BA0A5A`（玫红）/ 101.4° `#42C806`（绿），两两最小 47.4°；
   - LOG 打一行 `轨迹站点 BG6KYT-7 配色 #xxxxxx`，方便现场对照哪条线是谁。
8. **落盘**（用户要求"临时存硬盘，消失后删除"）：
   - 目录 `getFilesDir()/aprsfeed_tracks/<呼号大写>.csv`，格式一点一行 `时间戳,lat,lon`；
   - 写策略：点先进内存缓冲，**攒够 10 点或每 20 秒**批量 append（避免 1 Hz 台站每秒写盘）；
   - **绘图只从内存读**，写盘是"写后不管"，走独立单线程 `trackIo`，绝不阻塞 UI；
   - 站点老化扫掉时**同一帧删文件**；CLEAR MAP 与插件销毁删整个目录；
   - 启动/首次见到某呼号时，若磁盘有它上一轮的轨迹就**接回来重建折线**；文件 mtime 已经超过
     老化时间的残骸直接删掉不恢复。
   - 已知边界：断电 / 被系统强杀时，最多丢最后 <20 秒尚未落盘的点。
9. **设置面板新增复选框「显示台站轨迹（每个站点一条线，各自随机配色）」**，**默认关闭**。
   钩子只在 `onPosition` 里判开关：**开关打开之前收到的数据不补画**，打开那一刻也不做历史回填
   （开关切换时先清空已有轨迹，从下一个包开始重新起线）。关闭开关会清掉已画轨迹（与既有
   「显示 RF 连线」关闭即 `clearLinks()` 的处理方式对齐）。
10. **与既有规则的交互**：
    - 本机电台的中继转发副本（原本 `skipLink` 命中只进 LOG 不画线）**轨迹照样追加**——两份坐标相同，
      会被 0.5 m 去重挡掉；不追加反而会让轨迹断一截。
    - 同一呼号既走 RF 又走 IS，共用一条轨迹；不给 ATAK 自身蓝点画轨迹（ATAK 自带 breadcrumb）。
    - 轨迹与"路径连线"是**两套独立 Polyline、两套独立 UID**（`APRSIS-TRACK-<呼号>` vs
      `APRSIS-LINK-<呼号>`）：路径连线回答"这包怎么来的"，轨迹回答"这站去过哪"，互不干扰。
11. **已知视觉表现**（已交代）：`BG6KYT-7` 发的是未压缩格式报文（`0.01 分` 格点，纬度 18.5 m /
    经度约 11.4 m），静止时坐标会在相邻格点间来回跳，轨迹是一个 20 米级的"小毛球"；压缩格式报文
    只有 ±2–5 m GPS 抖动。市区放大能看见，不影响"走过哪、在哪拐弯"的判读。

## 代码落点

| 文件 | 改动 |
|---|---|
| `AprsIsMapDisplay.java` | 常量块（`TRACK_DEDUP_M=0.5`、`TRACK_STROKE_WIDTH=3`、`TRACK_UID_PREFIX=UID_PREFIX+"TRACK-"`、`META_APRSIS_TRACK`、`TRACK_DIR_NAME="aprsfeed_tracks"`、`TRACK_FLUSH_POINTS=10`、`TRACK_FILE_MAX_BYTES=4MB`）；字段 `tracks` / `trackIo`；内部类 `TrackState`；`appendTrack()` / `renderTrack()` / `trackColorFor()` / `hsvToArgb()` / `rgbToHue()` / `flushTrackBuffer()` / `appendToTrackFile()` / `readTrackFile()` / `removeTrack()` / `clearTracks()`；`onPosition` 的 `mapView.post` 内 `upsertMarker` 之后加轨迹钩子（try/catch 隔离）；`sweepStaleStations()` 站点老化处删轨迹、开关关闭时 `clearTracks()`；`clearAll()` 与路径过滤移除同步删轨迹；`dispose()` 优雅关闭 `trackIo` |
| `AprsIsPrefs.java` | 新增 `PREF_APRSIS_SHOW_TRACK = "aprsfeed_show_track"` + `getShowTrack()`（默认 `"false"`）/ `setShowTrack()` |
| `AprsIsManager.java` | 新增 `setShowTrack(boolean)` / `isShowTrack()`（仿 `setPathLinkEnabled`；开关切换先 `display.clearTracks()` 并写一行 LOG） |
| `AprsIsDropDownReceiver.java` | 新增 `showTrackBox` 复选框 + 灰字说明，接入 `syncShowTrackBox()` 与 `dispose` 置空 |
| `build.gradle` | `ext.PLUGIN_VERSION = "1.2.5"` |

## 校验记录（本机）

- 全量源码 javac 对真实 `main.jar` + Android 框架 stub：**EXIT=0**，**80 class**
  （79 + 内部类 `TrackState`）
  - 中途两处编译错误已按真实代码修：①stub 里 `android.graphics.Color` 只有常量、没有
    `HSVToColor/colorToHSV/red/green/blue` 方法 → 改为自己实现 `hsvToArgb()` / `rgbToHue()`，
    顺带去掉对 `android.graphics.Color` 的依赖；②`distanceMeters()` 是 4 个 double 参数，
    首次调用误传了 `GeoPoint` → 改为传 `gp.getLatitude()/getLongitude()`。
- 轨迹判据脚本 `aprs_track_check.py`：**42/42 PASS**
  - 源码规则 34 项：0.5 m 去重常量存在、无 `TRACK_MIN_MOVE` / `TRACK_MIN_INTERVAL` /
    `TRACK_JUMP` / `TRACK_MAX_POINTS` / `TRACK_TTL`；落点只在 `getShowTrack()` 之后；
    UID / 实线 / 线宽 3 / 点数 ≥2 才建线；站点老化、路径过滤、`clearAll()` 三处联动删轨迹；
    落盘目录 / 后台单线程 / 攒 10 点批量写 / mtime 清残骸；开关默认 `false`；版本 1.2.5 且不再留 1.2.4；
    两段色带常量、`TRACK_PALETTE_LEN` 连续色域、45° 最小间隔、源码里已无 `boolean bandA` /
    `shiftInBand`、旧的 12° 判据已彻底移除。
  - 配色 6 项：与 Java 同构的算法跑 20 个真实呼号 —— 色相全部落在可用两段、
    与三条路径线颜色最小色相距离 ≥22°、**前 5 个站点两两色相差 ≥45°**、无完全同色、
    同呼号两次结果完全一致、与三条路径线颜色值不相撞、**`BH6IFA-14` / `BH6IDD-9` / `BH6IDD-1`
    不再同时落在绿色段**。
  - 独立 Java 复算（`java.util.Random` 真实取值）：三站 285.1° / 332.6° / 101.4°，两两最小 47.4°；
    五站 285.1° / 332.6° / 152.1° / 77.3° / 210.1°，最小 47.4°。
  - 落点去重 2 项：模拟序列「首包 → 同坐标重复包 → 0.3 m 重复副本 → 移动 6 m → 移动 2 m →
    量化抖动 18.5 m → 再报同坐标 → 转弯 4 m」，点数 = 1/1/1/2/3/4/4/5；
    **6 m 与 2 m 的位移都落点**（若按被否决的 30 m 门槛只会剩 2 点），证明确实没有距离门槛。
- 全量源码 javac `EXIT=0`（80 class）。
- 既有四条规则回归脚本同轮全过：`aprs_link_refresh_check.py`（16 用例）、
  `aprs_path_link_check.py`（11）、`aprs_self_call_color_check.py`（10）、
  `aprs_self_relay_skip_check.py`（9，用例取自真机 14:16:49 直发 / 14:16:51 经 `BH6IDD-1*` 转发）。
- 判据脚本首轮 1 项 FAIL（`STATION_TIE_STALE`）：脚本正则把"老化删站点"与"删轨迹"之间隔的
  一行注释算成不匹配；按真实代码把断言改成跨行匹配后重跑全过。**是断言写窄了，不是代码缺陷**。

## 待真机验证（明天开车）

1. 走动 100 m 以上，看 `BG6KYT-7` 的信标坐标是否真的随位置变化（室内三条信标坐标完全一致，
   只能证明手机没动，证不了轨迹跟车）。
2. 打开轨迹开关后，线是否真的跟着走、转弯是否保留（这是本次功能的核心验收点）。
3. 本机电台黄线起终点是否随电台/终端移动重画。
4. 经 `BH6IDD-1*` 转发的副本是否仍只进 LOG、不顶掉黄线。

## 云编译记录（GitHub Actions）

- 触发方式：`Build civDebug APK` 工作流只有 `workflow_dispatch`，push 不会自动跑，需在 Actions 页手动 Run
- Run **#73**，commit `970ca18`：Success 3m 12s，417,480 B —— 这一版仍是「色带内推档」配色，用户装上后
  看到三条轨迹「都差不多、像浅绿」，即已确认无效的那一版
- Run **#74**，commit `536c6e1`（main），手动触发 → **Success，总时长 3m 28s**
  - 产物 `aprsfeed-civ-debug-apk`：zip 409,350 B，SHA-256 `55690A3EA98116F13F3E4B484B0519EF63B83B8ED2E71B1050D7458C65418683`
  - 内含 `ATAK-Plugin-APRSFeed-1.2.5-536c6e1d-5.6.0-civ-debug.apk`（417,315 B，
    SHA-256 `08E2FFB957222A5532710161E89BB8381EBC651E06D96E61AAB0184076C6E568`）
  - dex 复验：`classes4.dex` 命中 `paletteHue` / `trackColorFor` / `TRACK_BAND_A_START`，
    **`shiftInBand` 已不存在** —— 确认跨色带择位的新配色确实编译进 APK（不是又发了一次旧代码）
- Run **#72**，commit `fce493a`：Success 3m 33s（已被 #73 取代）
- 注：本工作流里的 `assembleCivRelease` 冒烟步骤带 `|| true`，release 变体依赖 TPP 注入的
  `atak.proguard.mapping`，云端无 takrepo，**发行版仍需走 TPP 流水线**；这里能证明的是代码可编译 + debug APK 可产物化
- 说明：civDebug 与 TPP 签名不是同一套密钥，若平板上已装了 TPP 签名的旧版本，装这个 debug 包可能报签名冲突，
  需先卸载旧版（会丢插件里的设置项）。

## 包体

| 项 | 值 |
|---|---|
| 文件 | `APRS-IS-Feed-1.2.5-Feed-5.6.0-source-clean.zip` |
| 字节数 | **528,645 B** |
| 条目数 | **117** |
| SHA-256 | `463485FA186D3B34DC1FC1088D312EFBE5591E94992EDE97BCF54C85E4E4741F` |
| git blob | `8117e87f0ebeb1b7a00559d293a568e3b0aaa4f9` |
| 结构 | 根文件夹唯一 `APRS-IS-Feed/`（无空格）；`gradlew` 权限 `0755`（`external_attr` 直读）；无中文文件名；已剔除 `main.jar` / `android_keystore` / 整个 `gradle/takdev/` 目录 / 三份 `RELEASE-*.md`；`PLUGIN_VERSION = "1.2.5"`；takdev `'2.+'`；proguard 保留 `-keep class com.atakmap.plugins.aprsfeed`；无 `ndkVersion` |

两条独立校验路径同轮全过：
- 打包脚本自身断言 **45 项全 True、EXIT=0**（其中 1.2.5 轨迹相关 15 项 + `README_1.2.5`，含 `TRACK_HUE_SEP_45`）；
- 解压到临时目录后独立复验 **61 项全 True、EXIT=0**（其中 1.2.5 相关 18 项，含 `TRACK_NO_LIMITS`
  反向确认没有任何 `TRACK_MIN_MOVE / MIN_INTERVAL / MAX_POINTS / JUMP / TTL` 常量，以及
  `GRADLEW_EXEC` 直接读 zip 条目 `external_attr`——Windows 解压不会还原 Unix 权限位，
  用 `os.stat` 判权限会给出假结果）。


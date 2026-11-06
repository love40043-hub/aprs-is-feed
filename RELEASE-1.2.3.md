# APRS-IS Feed 1.2.3 发行包说明

- 包名：`APRS-IS-Feed-1.2.3-Feed-5.6.0-source-clean.zip`
- 大小：**503,070 字节**（117 个条目）
- SHA-256：`44A800294EA34DD2E6AFDE81739814AEEAD27290A3381E88FFDB93CC8F0340CC`
- 打包时间：2026-11-06（本机，最终版；含跟随功能与最新 README）
- 根文件夹：`APRS-IS-Feed/`（无空格，TPP 预检硬要求）
- 版本：`ext.PLUGIN_VERSION = "1.2.3"`，`ATAK_VERSION = 5.6.0`

## 本次 1.2.3 包含的改动

1. RF 路径连线老化 3 分钟 → **10 分钟**；站台老化默认 30 → **61 分钟**
2. 设置里「显示 RF 连线」默认**开启**
3. 中继缺坐标时写日志「缺少DIGI坐标」（纯日志，不改变画线：仍跳过缺坐标中继继续连线）
4. **连线终点随终端移动跟随**：直连与末端跳的终点按终端位置刷新，位移 ≥10 米才改点，
   2 秒轮询 + `MAP_MOVED` 事件，1 秒节流；只 `setPoints` 不重建、不重置 10 分钟老化

## 已剔除（TPP 规范要求）

- `app/libs/atak-civ/main.jar`
- `app/libs/atak-civ/android_keystore`
- `gradle/takdev/atak-gradle-takdev.jar`

`gradlew` 权限 0755，其余 0644；无中文文件名；无嵌套旧包。

## 校验记录

打包脚本自检：`PREFIX_BAD none` / `FORBIDDEN none` / `GRADLEW 0o755` / `MISSING none` /
`HAS_4FILES True` / `PATHLINK_UI True` / `PATHLINK_MAP True` / `SELF_TRACK True` / `OK True`

独立解压校验（另写脚本，与打包路径不同）：`BAD_CRC None` / `NESTED_ZIP []` / `STALE_61` / `PATHLINK_TRUE` /
`TTL_10MIN` / `NO_OLD_TTL_3MIN` / `MISSING_LOG_TEXT` / `MISSING_SKIP_LOG` / `BUILD_LINK_PARAM` /
`UI_CHECKBOX_TEXT` / `VERSION_123` / `NO_MAIN_JAR` / `NO_TAKDEV_JAR` 全部 True。

字节比对：包内 `AprsIsMapDisplay.java` 与工作区同文件一致（含 `SELF_MOVE_THRESHOLD_M = 10.0`、
`startSelfTracker`、`doRefreshSelfEndpoints`、`applySelfEndpoint`），确认打进去的是含跟随功能的最新代码。

## 包体存放

源码已全部在仓库内。该 zip 为二进制文件，GitHub 连接器只能写文本文件，不能直接提交二进制；
如需在仓库内归档包体，请在仓库页面 **Add file → Upload files** 上传该 zip，或建 Release 作为附件。

# 发行说明 — APRS-IS Feed 1.5.4

- 版本：1.5.4（versionCode 11504）
- 兼容：ATAK-CIV 5.6.0
- 包名：`com.atakmap.plugins.aprsfeed`
- 配套：ATAK 卫星追踪插件 1.2.15（DOPPLER 事件新增电台卫星屏字段）

## 本版主题

激活卫星模式后，守候期把目标卫星的方位/仰角/斜距/轨道高度/下次 AOS 倒计时随命令35 每秒写入电台，N76 卫星屏左列显示这些卫星参数，右列由电台自身传感器算天线对准偏差。不加独立开关。

## 改动

- `RadioChannelReader` 新增 `SatelliteInfo` 与 `buildSatelliteInfoBody()`：组 2 命令 77 `SET_SATELLITE_INFO` 30 字节大端载荷（0–19 卫星名 UTF-8/NUL 补齐、20–21 方位 deg×128、22–23 仰角 int16 deg×256、24–25 斜距 km、26–27 卫星高度 km、28–29 下次 AOS 秒）。
- 写频顺序与 HTCommander 一致：每帧先发命令77、再发命令35（进入卫星模式与每秒 Doppler 更新都执行）。命令77 超时 1.5s，失败不影响写频，连续失败 60 秒内跳过并只记一次日志。
- `SatGuardBridge` 从 `SAT_DOPPLER` 事件解析并缓存 `azDeg / elDeg / rangeKm / satAltKm / nextAosSec`，每帧写频前交给 `RadioChannelReader.setSatelliteInfo()`；ENTER 记录目标卫星名，EXIT / 清场时清空。
- `exitSatMode()` 清空卫星信息并复位命令77 退避状态；scratch 回退模式不发命令77。

## 验证

- 编译：`assembleCivDebug --offline` BUILD SUCCESSFUL。
- 实机（2026-12-31）：与 SatTracker 1.2.15 一起装机重启后激活卫星模式，N76 卫星屏已显示目标卫星名与方位/仰角/距离/轨道高度/下次 AOS 倒计时；退出卫星模式后恢复原界面。

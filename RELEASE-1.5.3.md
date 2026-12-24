# 发行说明 — APRS-IS Feed 1.5.3

- 版本：1.5.3（versionCode 11503）
- 兼容：ATAK-CIV 5.6.0
- 包名：`com.atakmap.plugins.aprsfeed`
- TPP 源码包：`release/1.5.3/APRS-IS-Feed-1.5.3-Feed-5.6.0-source-clean.zip`
- 配套：ATAK 卫星追踪插件 1.2.14（1.2.9 起事件协议兼容；1.2.12+ 改为手动激活卫星模式，两插件需同时开启联动开关）

## 本版主题

完成与卫星追踪插件的过境联动三阶段：事件桥 → Doppler 写频单守 → 卫星 APRS 档守候期定时信标。收发行为与 1.4.3 一致，未改动原有 APRS 网关/中继/语音逻辑。

## 改动

### 阶段一：事件桥与双开关

- 新增 `SatGuardBridge`，接收卫星插件的 `ENTER_SAT_GUARD_PREP` / `SAT_DOPPLER` / `EXIT_SAT_GUARD` 进程内广播。
- 新增「卫星联动」开关（`aprsfeed_sat_guard`，默认关），与卫星侧「APRS 连通」开关同时开启才生效。
- 开关与蓝牙 MAC 加入升级重置白名单，反复装机不丢配置。

### 阶段二：命令35 Doppler 写频 + TxGuard 单守

- `RadioChannelReader` 新增 `enterSatMode` / `updateSatFreq` / `exitSatMode`：命令35 `FREQ_MODE_SET_PAR` 优先，失败回退 scratch 信道；进入前保存现场，退出恢复；退出用全零 16 字节帧。
- Doppler：`RX = down×(1−vr/c)`、`TX = up×(1+vr/c)`，c=299792.458 km/s，vr 为视线径向速度（正=远离），由卫星插件每秒推来。纯下行星 tx=0 合法写入。
- TxGuard 三态 OFF / PREP / ON：ENTER 置 PREP（拦用户主动发射、停喂坐标冻结电台 SmartBeacon），发最后一条普通 APRS 信标并等 TX 结束；随后置 ON 全拦截四个上层发射入口（IS→RF 网关、RF→RF 中继、语音 PTT、离线消息），底层 `sendRawBytes()` 不拦（写频私有帧共用该口）。
- EXIT / Doppler 断流看门狗 / 关开关 / 新过境：均全零退出卫星频率模式、TxGuard 回 OFF、恢复发射。

### 阶段三：守候期卫星 APRS 定时信标

- 当前卫星档位为 APRS 模式时（上行 AFSK + label 含 APRS/DIGIPEATER，排除 SSDV/REPEATER），进场成功后排程定时器：首条进场 +5s，其后按间隔（默认 60s，设置页可设 15–300s）。
- 报文：`SRC>APRS,RS0ISS:!DDMM.mmN/DDDMM.mmE/> ATAK SAT-GUARD`（ISS 走 `RS0ISS`，其它卫星直连）。源呼号**严格只用电台 BSS 读回呼号**，读不到不发，不回退登录/ATAK 呼号；位置取 ATAK 蓝箭头；注释在设置页自定义，清洗为可打印 ASCII ≤40 字符。
- 发送走 KISS 直连底层，TxGuard ON 期间是唯一放行的发射；发前最多等 4s 电台呼号读回，TX 期间暂停写频、结束后用最新 Doppler 帧补写。
- 设置页「03 卫星联动」集中管理：卫星联动开关、守候期自动 APRS 信标开关（仅卫星选择 APRS 模式时触发）、间隔、注释。

## 验证

- 编译：`assembleCivDebug -PlocalDev=true` BUILD SUCCESSFUL。
- 实机 ISS（catnum 25544，`Mode U APRS test` 437.825/437.825）过境全程（假负载）：
  - 09:54:56 ENTER → TxGuard 0→1 → 最后普通信标 1 条。
  - 09:54:59 TxGuard 1→2 → 命令35 写频 RX=437.832204 / TX=437.817796 MHz。
  - 守候期卫星信标 35 条（15s 间隔，09:55:04–10:03:36），报文 `BG6KYT-7>APRS,RS0ISS:.../> ATAK SAT-GUARD`。
  - 10:03:38 EXIT → 10:03:39 命令35 全零退出 + TxGuard 回 OFF + 定时器停止。
  - Doppler 516 帧零丢失，无回退 / 看门狗 / 异常。
- Doppler 算法与 HTCommander 逐项对比一致（公式、光速、vr 符号、ECEF 速度投影含 ω×r 修正）。

## 已知限制

- 卫星信标间隔最小 15 秒（低于按 15 计，高于 300 按 300 计），在过境 ENTER 时锁定，中途修改下一过境生效。
- 卫星信标严格依赖电台 BSS 呼号读回；读不到则本过境不发卫星信标。
- 当前 APK 使用 ATAK SDK demo 证书，仅供开发测试。

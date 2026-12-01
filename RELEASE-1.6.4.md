# APRS-IS Feed 1.6.4 — 网络短信（APRS-IS）与电台短信共存

版本号 `1.6.4`（`versionCode 10604`），构建目标 ATAK-CIV 5.6.0。

## 需求

1.6.2/1.6.3 打通的是「ATAK 会话 → 电台发射」与「电台收到 → 注入会话」这一条 RF 链路。
本次加入第二条链路：**同一条会话消息也经 APRS-IS 发出去，源地址用 IS 登录呼号**。

用户的最终口径：**能连的都发，连上的发几条就几条** ——

- 电台连着 + 服务器连着：同一条消息两路都发；
- 只连了其中一条：只发那一条；
- 两路都断：不假装成功，日志写清哪一路失败、报文长什么样。

## 改动

### 发送（`AprsChatBridge.sendText`）

| 通道 | 报文 | 出口 |
|---|---|---|
| 电台 RF | `本机呼号>APRS::目标     :正文{seq` | `KissEncoder` → `Sender.sendKiss` |
| 网络 IS | `IS登录呼号>APRS,TCPIP*::目标     :正文{seq` | `Sender.sendIsLine` → `AprsIsClient.sendLine` |

- 源地址：RF 用 `selfStationId()`（电台 BSS 呼号，如 `BG6KYT-7`）；
  网络用 `AprsIsPrefs.getLoginCall()`（如 `BG6KYT`）。两条链路的源地址各自独立，
  回环判定（自己的帧不当成收到）同时认这两个呼号。
- 同一 `seq` 两路共用，接收端的 `呼号|序号` 去重能把两路副本合成一条，不会在会话里出现两行。
- 截断规则不变（UTF-8 67 字节），两路共用同一正文。
- 面板开关 **「网络短信（APRS-IS）」**（默认开，`aprsfeed_chat_via_is`）：关掉就只走电台。
- 中文正文按 **UTF-8 落字节**写进 IS（`AprsIsClient.sendLineUtf8`）。原来的 `sendLine` 用
  ISO-8859-1 编码，`汉字` 会被替换成 `?`，网络短信不能走它；接收端照旧按 ISO-8859-1
  收字节、`AprsText.decode` 还原 UTF-8，与 RF 链路同一口径。

### 重传

`Pending` 增加 `rf` / `net` 两个标志，记录「本条当初实际发出去了哪几路」；
20s / 40s 的重传只补这几路，日志区分 `离线 ↓ 重传` 与 `网络 ↑ 重传`。
收到任一路的 ack 即整体停止重传。

### ACK

`sendAck(toCall, id, viaIs)`：**走哪条路进来就沿哪条路回去**。

- RF 收到 → `本机>APRS::对方:ack序号` 经电台；
- IS 收到 → `IS登录呼号>APRS,TCPIP*::对方:ack序号` 经网络。

`AprsIsManager` 的两个监听器分别传 `viaIs=true`（`clientListener`，网络）与
`viaIs=false`（`tncListener`，电台）。

### 状态行 / 面板

状态行新增一段：

```
· 网络短信已开（IS 呼号 BG6KYT 已连）
```

未填登录呼号时显示 `IS 呼号 空`，未连服务器时显示 `未连`。

## 上线前要确认的两件事

1. **IS 登录呼号必须带校验码**。`AprsIsPrefs` 里的 `aprsfeed_login` / `aprsfeed_passcode`
   要填真实呼号与 APRS 校验码；未校验（-1）的连接，服务器只放行位置类报文，
   `::` 短消息会被丢弃，日志表现为「网络 ↑」打出报文但对端收不到。
2. **电台自己的 APRS 消息功能**建议关掉，否则电台固件可能自己也在同一频道发消息，
   与插件抢报文号。

## 验证记录

- `assembleCivRelease` 全量编译通过（1m 15s，无 error）。
- `zipalign -c 4` 通过（exit 0）。
- `apksigner verify` 通过，签名证书 SHA-256
  `3239fbf56a04d2f49fb8ef6d1d63bb3aeb7e15a533d773ece820f5bee8499318`（与 1.3.1 起同一把钥匙）。
- APK：`ATAK-Plugin-APRSFeed-1.6.4-1-5.6.0-civ-release.apk`，535,844 字节，
  SHA-256 `b4b8fb1f03bd4179945e43c1019573f36892170ce406b24503efcc38db8f25e3`。

## 装机验证步骤

1. 面板「设置」里的 **呼号（APRS-IS 登录 · APRS 中继呼号）** 填 `BG6KYT`，校验码填对应值；
   确认状态行出现 `IS 呼号 BG6KYT 已连`。
2. 蓝牙接上电台，状态行应同时有 `电台已连接`。
3. 打开与 `BG6KYT-1` 的会话，发一句中文。日志应出现**两行**：
   ```
   离线 ↓ BG6KYT-7>APRS::BG6KYT-1 :测试{41
   网络 ↑ BG6KYT>APRS,TCPIP*::BG6KYT-1 :测试{41
   ```
4. 对端（另一台手机）应只看到**一条**消息、并回 ack；本机日志出现
   `网络 ↑ 回 ack ...`（对端从网络来的）或 `离线 ↑ 回 ack ...`（从电台来的）。
5. 把蓝牙断开再发一句：应只有 `网络 ↑` 一行 + 电台那路的失败说明；
   反之关掉服务器应只有 `离线 ↓` 一行。
6. 若只有 `网络 ↑` 且对端收不到，按上面「上线前要确认」第 1 条查校验码。

## 已知限制

- 两路都通时，对端若既听得见电台又连在 IS 上，会收到两份同样的报文
  （靠 `呼号|序号` 去重只显示一行，但空口与网络各占一次流量）。
- IS 侧没有连接重试队列：服务器断开期间发出去的报文直接失败并记日志，不排队补发。
- 会话发送仍只走插件通道广播（`aprs-rf`），聊天室（All Chat Rooms）发送尚未接线。

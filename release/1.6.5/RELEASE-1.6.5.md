# APRS-IS Feed 1.6.5 — 网络短信被静默跳过：诊断与修复

版本号 `1.6.5`（`versionCode 10605`），构建目标 ATAK-CIV 5.6.0。

## 真机现象（1.6.4，两张 LOG 一致）

```
12:28:54 聊天库事件：会话=aprsfeed.stations 发送方=ANDROID-… 文本=测试测试1.6.4.2
12:28:54 离线消息：聊天室发送 → 广播全部台站 [BG6KYT-1]
12:28:54 离线 ↓ BG6KYT-7>APRS::BG6KYT-1 :测试测试1.6.4.2{3
12:28:57 收到消息 BG6KYT-1→BG6KYT-7: ack3
12:28:57 BG6KYT-1>APN000,WIDE1-1,WIDE2-2::BG6KYT-7 :ack3
12:28:57 离线 ✔ 已确认 BG6KYT-1 序号 3
```

- 电台这一路完全正常：发帧、收到 ack、重传项被清掉。
- 网络这一路**一行日志都没有**：没有 `网络 ↑`，也没有「写入 APRS-IS 失败」。
  说明它压根没进发送分支 —— 不是发失败，是在判定阶段就被跳过了。
- 而顶部明明是 `connected · 106.14.221.10:14580`，看起来「网络已连」。

## 根因

`AprsIsPrefs.getLoginCall()` 在用户没填呼号时会**回落成 `N0CALL`**（给 IS 登录用）。
1.6.4 里网络短信的可用判定用的是它：

```java
String isCall = AprsStationId.normalize(env.isLoginCall());   // N0CALL
boolean isUsable = getChatViaIs(context) && AprsStationId.isValid(isCall);  // false
```

`N0CALL` 不是合法呼号 → `isUsable=false` → 网络整段 `if (isUsable)` 不执行；
而这段没有 else 日志，于是「开关开没开、呼号填没填」在 LOG 里完全看不出来。

`N0CALL` 连接本身也会显示 `connected`（服务器按只读接受），所以「已连」和「能发消息」
是两件事，界面没区分开。

## 1.6.5 的改法

1. `AprsIsPrefs` 新增 `getLoginCallRaw(context)`：**不回落 N0CALL**，用户没填就是空串。
2. `AprsIsManager.Env.isLoginCall()` 改用它 —— 网络短信的源地址判定从此看「用户到底填没填」。
3. `sendText` 在网络这一路被跳过时给出明确日志（二选一）：
   - `离线消息：网络短信未发 — 面板「网络短信（APRS-IS）」未勾选`
   - `离线消息：网络短信未发 — IS 登录呼号未填或不是合法呼号（空），请在设置「呼号（APRS-IS 登录 · APRS 中继呼号）」里填 BG6KYT 这类呼号`
4. 状态行区分三种状态，且补上校验码提示：
   `网络短信已开（IS 呼号 未填 已连，校验码空）` / `网络短信已开（IS 呼号 BG6KYT 已连）` / `网络短信已关（…）`
5. 两路都不可用时的提示语同步改成「设置里填呼号」，不再指向不存在的「面板登录呼号」。

## 用户侧要做的两件事（不改这两项，网络短信永远发不出去）

1. 设置 → **呼号（APRS-IS 登录 · APRS 中继呼号）** 填 `BG6KYT`（不是留空）。
2. 设置 → **验证码** 填 `Bg6kyt` 的 APRS 校验码；留空 = 以 `pass -1` 只读登录，
   服务器照收连接但不接受 `::` 消息包。

## 验证记录

- `assembleCivRelease` 通过（1m 17s，无 error）。
- `zipalign -c 4` exit 0；`apksigner verify` exit 0，证书 SHA-256
  `3239fbf56a04d2f49fb8ef6d1d63bb3aeb7e15a533d773ece820f5bee8499318`（与 1.6.4 同一把钥匙）。
- APK 535,844 → 536,120 字节，SHA-256
  `4a38567b812d7b1250a8f27f747af94dcd03eebce57216425cfd04ca9294eaec`。
- dex 内已确认新串：`网络短信未发`（2 处）、`校验码空`、`getLoginCallRaw`。

## 装机验证

1. 先不动设置，直接发一句：日志应出现
   `网络短信未发 — IS 登录呼号未填或不是合法呼号（空）`，确认诊断生效。
2. 填好呼号与校验码后重发：出现 `网络 ↑ BG6KYT>APRS,TCPIP*::BG6KYT-1 :…{n`，
   并与 `离线 ↓` 同序号成对出现。
3. 断蓝牙再发：只剩 `网络 ↑` 一行。

## 已知限制

- 两路都通时，对端若既听得到电台又连在 IS 上会收到两份同样报文（靠 `呼号|序号` 去重只显示一行）。
- 走哪几路在发送那一刻决定，之后再连上的链路不会补发这一句。
- 聊天室（All Chat Rooms）发送仍未接线，本版沿用 `aprsfeed.stations` 广播路径。

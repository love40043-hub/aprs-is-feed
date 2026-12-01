# APRS-IS Feed 1.3.5 — 中文变问号 & 消息不进对应会话 修复

> 版本：1.3.5（`versionCode 10305`）· ATAK-CIV 5.6.0 · 与 1.3.1/1.3.2/1.3.3/1.3.4 同一份 release 签名
> 场景：1.3.4 实发「哈哈哈」，对端收到 `?????`；收到的消息只落在「所有聊天室」，不进 `BG6KYT-1` 会话

## 原因（三条）

1. **中文被编成问号**：`KissEncoder` 组 INFO 段时用 `ISO_8859_1` 编码，任何非 Latin-1 字符（中文）都会被编码器逐一替换成 `?`，空口上根本没有中文。
2. **会话 id 反查不到**：ATAK 的 `ChatMessageParser` 解析 `b-t-f` 时，是用 `__chat` 的 `chatroom` 属性去 `Contacts.getFirstContactWithCallsign(chatroom)`，再取命中联系人的 uid 当会话 id。插件 1.3.4 写的是 `chatroom="BG6KYT-1 (APRS)"`（带后缀），按名字查不到 → 会话 id 为空 → 兜底到 `All Chat Rooms`，所以消息全进公共聊天室。
3. **缺 `senderUid`**：`__chat` 里只有 `senderCallsign` 没有 `senderUid`，ATAK 无法把发送方关联到联系人，同样会往公共聊天室落。

## 改法

- `ax25/KissEncoder`：INFO 段编码 `ISO_8859_1` → **`UTF-8`**（纯 ASCII 报文行为不变，字节数不变）。
- `AprsChatBridge`：发送正文按 **UTF-8 字节**截断到 60 字节（中文约 20 字，英文仍是 60 字），避免超长帧。
- 入站解码：`AprsText.decode(body)` 先按 UTF-8 还原，失败再退回 GBK/ASCII，中文短信能正常显示。
- `injectChat()` 三处对齐 ATAK 规则：
  - `__chat@chatroom` 改成**纯呼号**（如 `BG6KYT-1`），保证 `getFirstContactWithCallsign` 能命中联系人、反查出 `APRSIS-BG6KYT-1` 作为会话 id；
  - 补上 `__chat@senderUid`（= 联系人 uid），发送方不再匿名；
  - `__chat@parent` 指向分组 `aprsfeed.stations`。
- `onChatBundle`：`destinations` 为空时用 `conversationId` 当目标（单聊有时不带 destinations）；仍未命中且会话 id 以 `APRSIS-` 开头时打一行诊断 LOG，便于继续定位。

## 装机后验证

1. 面板标题小字 `1.3.5`。
2. A 机（`BG6KYT-1`）面板手动发送「哈哈哈」→ B 机面板 LOG 应出现 `收到消息 BG6KYT-1→… :哈哈哈`，不再是 `?????`。
3. B 机 ATAK 聊天里应直接落在 `BG6KYT-1` 这一条会话里（不再进「所有聊天室」），发送人显示呼号。
4. 从「APRS 台站」分组点开 `BG6KYT-1` 会话直接打字发送 → LOG 出现 `离线 ↓ <本机>APRS::BG6KYT-1 :…{n`。
5. 若第 4 步仍发不出，LOG 会打印 `离线消息：会话未命中台站 — 会话 … 目标 […] senderUid=…`，把这行发回来即可继续定位。

## 仍然存在的限制

- 仅有 60 字节约 20 个汉字的正文，超长按 UTF-8 字节截断。
- 对端若是只认 ASCII 的老电台/老终端，中文仍可能显示成乱码或问号（这是对端字符集问题，不是编码问题）。
- 历史里已经落在「所有聊天室」的旧消息不会自动迁移到会话。
- 台站联系人无网络连接器，ATAK 仍显示“离线”，属预期。

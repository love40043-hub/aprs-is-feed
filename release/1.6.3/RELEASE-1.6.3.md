# APRS-IS Feed 1.6.3 — 修 ACK 序号被填充字节污染、LOG 原始帧中文乱码

版本号 `1.6.3`（`versionCode 10603`），构建目标 ATAK-CIV 5.6.0。

## 1.6.2 真机现象（收发已通，但两处瑕疵）

```
11:54:11 收到消息 BG6KYT-1→BG6KYT-7: 测试测试测试🖤🖤🖤
11:54:11 BG6KYT-1>APRS::BG6KYT-7 :姍姗癫姍姗癫姍姗癫懱槄懱槄懱槄懱槄{40
11:54:12 离线 ↑ 回 ack BG6KYT-1 序号 4ÿ
```

三行对应两个 bug：

1. **ACK 序号带垃圾字符**：报文号成了 `40ÿ`，回出去的 ack 是 `:ack40ÿ`，
   对端按 `:ack40` 匹配不上 → 只有它重传 3 次后才放弃。根因是 AX.25 帧尾的填充字节
   （`0xFF`）被 `KissDecoder` 以 ISO-8859-1 逐字节保留成 `\u00FF`，而
   `AprsParser.parseMessage` 取 `{` 之后的全部字符当 messageId。
2. **原始帧那行中文乱码**：`KissDecoder` 内部按 ISO-8859-1 保留字节（这是对的，
   后续 `AprsText.decode` 用 UTF-8 还原正文），但 `TncBluetoothClient.processKissLine`
   里 `fireLog(line)` 直接把这条 ISO-8859-1 串打到面板，UTF-8 的汉字就成了「姍姗癫…」。

## 1.6.3 的改法

1. `AprsParser` 新增 `sanitizeMessageId(raw)`：只保留 `[0-9A-Za-z]`，
   其余（含 `0xFF` 填充、空白、控制字符）一律剥掉。`40ÿ` → `40`，`{a1}` → `a1`。
2. `TncBluetoothClient` 新增 `displayLine(line)`：把串压回 ISO-8859-1 字节后用
   **严格模式** UTF-8 解码（`CodingErrorAction.REPORT`），成功才用新串，失败保留原串。
   纯 ASCII 帧解码后完全一致；不是 UTF-8 的帧（如 GBK 内容）不会被错改。
   `processKissLine` 的 `fireLog(line)` 改走这条。

## 已验证

用 JVM 直接跑 `AprsParser.parseMessage` 的构造用例（`D:\Doubao\tmp\T2.java`）：

```
输入: ":BG6KYT-7 :测试{40" + 0xFF + 0xFF
输出: id=[40] len=2          ← 填充字节已剥离
      text=[测试]            ← 正文不受影响
输入: ":BG6KYT-7 :hello{a1}"
输出: id2=[a1] text2=[hello] ← 正常语义未破坏
```

## 装机后看这几点

1. 对端再发一条带序号的消息，本机 LOG 应出现 `离线 ↑ 回 ack BG6KYT-1 序号 40`
   （末尾不再有 `ÿ`），对端不再出现 `重传 2/3`、`3/3`。
2. 面板里那一行原始帧应显示成 `BG6KYT-1>APRS::BG6KYT-7 :测试测试测试🖤🖤🖤{40`。
3. 会话里的正文、`聊天库事件` 行保持不变。

## 已知限制

- 聊天室（`All Chat Rooms`）发送仍走 ATAK 自己的 action，未接（下一版可做）。
- 入站去重 `seenInbound` 仍是内存集合，重启后清空。
- 正文按 UTF-8 截 60 字节；重传 20s/40s，最多 3 次。

## 构建校验（本机，2026-12-01）

- 全量 `javac`（android-36 + main.jar 5.6.0）：`EXIT=0`
- `.\gradlew.bat assembleCivRelease`：`BUILD SUCCESSFUL`
- `aapt2 dump badging`：`versionCode='10603' versionName='1.6.3 (1) - [5.6.0]'`
- `zipalign -c 4`：通过；签名证书 SHA-256 `3239fbf5…8499318`
- APK 大小 534,708 B，SHA-256 `ce2bfdcb6efd96ff57895996440c953ea677155973fcbdb779849bb2e41ad165`

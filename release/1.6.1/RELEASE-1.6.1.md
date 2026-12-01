# APRS-IS Feed 1.6.1 — 改走 ATAK 的「插件通道」广播，会话内发送真正能发射

版本号 `1.6.1`（`versionCode 10601`），构建目标 ATAK-CIV 5.6.0。

## 1.6.0 真机结果（先看证据）

装 1.6.0 后，两台手机各测两条（测试1/3 一台，测试2/4 另一台，联系人入口与面板按钮入口各一），
LOG 里第一次出现了这三行，把 1.5.0 以来一直没解释清楚的事给定死了：

```
11:21:12 离线消息：挂聊天库监听失败 — java.lang.reflect.InvocationTargetException
11:21:15 离线消息：聊天库轮询已就绪（会话 1 个，之后的新消息会自动转 APRS）
11:26:40 离线消息：已打开与 BG6KYT-7 的会话
```

发完 4 条消息后，LOG 里**没有任何** `轮询到 N 条新消息`。也就是：

- 聊天库变更回调：反射注册直接抛异常，压根没挂上（这就是 1.3.7 起「一条 `聊天库事件` 都没有」的根因）；
- 聊天库轮询：能跑、能读到会话（1 个），但**会话里发出的消息根本没写进 chat 库**，
  所以永远轮不到新消息；
- 回环 UDP：没有 CoT 到达。

结论：`ChatDatabase` 这条路在真机上不通，不能靠它。

## 真正的通道：ATAK 给插件留的 connector.plugin 广播

反编译 `ChatManagerMapComponent.sendMessageToDests(Bundle, List<Contact>)`（ATAK-CIV 5.6.0
`main.jar`，字节码偏移 588–716）得到的事实：

```
if (conversationId.equals("All Chat Rooms"))
    sendBroadcast(new Intent("com.atakmap.android.chat.SEND_MESSAGE_ALL_CHAT_ROOMS")
                    .putExtra("MESSAGE", msg));
Contact dest = Contacts.getContactByUuid(conversationId);
if (dest instanceof IndividualContact) {
    Connector c = ((IndividualContact) dest).getConnector("connector.plugin");
    if (c != null) {
        String action = c.getConnectionString();          // ← 我们传的是 "aprs-rf"
        sendBroadcast(new Intent(action).putExtra("MESSAGE", msg));
        goto done;                                        // ← 跳过后面所有网络投递
    }
    ... GeoChat 网络路径 ...
}
```

也就是说：**联系人带 `PluginConnector` 时，ATAK 会把这条聊天消息原样广播给插件，
并且根本不走网络投递**。我们的台站联系人从 1.3.3 起就带了
`new PluginConnector("aprs-rf")`，广播其实一直在发——只是插件从来没有注册接收器，
消息就这么被丢掉了。这解释了为什么 `GeoChatConnector` 能让气泡出现、会话能开，
但发送毫无动静。

## 1.6.1 的改法

1. `AprsChatBridge` 新增 **插件通道接收器**：
   `AtakBroadcast.getInstance().registerReceiver(rx, new AtakBroadcast.DocumentedIntentFilter("aprs-rf"))`，
   收到后取 `intent.getBundleExtra("MESSAGE")`（兼容 `getParcelableExtra`），
   再取 `conversationId` / `message` / `senderUid` / `messageId`，交给
   `handleOutgoing(...)` —— 和库事件、轮询共用同一套分流与去重逻辑。
   面板 LOG 会打印 `离线消息：插件发送通道已挂（Action=aprs-rf）` 与
   `离线消息：插件通道收到发送请求（会话=… 文本=…）`。
2. 状态行新增 `· 插件通道已挂/未挂`，排在「台站 N 个」之后。
3. 聊天库监听注册补 `setAccessible(true)` 并解包 `InvocationTargetException.getCause()`，
   失败时打印真实原因（原来只看到外层异常名，定位不到）。
4. 1.6.0 的 2.5 秒聊天库轮询保留作兜底（同一 `messageId` 去重，不会重复发射）；
   插件通道一旦命中，日志会明确显示，两者互不冲突。

## 装机验证步骤

1. 装 `ATAK-Plugin-APRSFeed-1.6.1-civ-release.apk`，打开面板，LOG 应有：
   ```
   离线消息：插件发送通道已挂（Action=aprs-rf）
   离线消息：聊天库轮询已就绪（会话 N 个…）
   ```
   状态行应有 `· 插件通道已挂`。
2. 点开 `BG6KYT-1` 会话（联系人入口或面板按钮都行），输入 `测试161` 发送。
   预期：**不早于 1 秒**，LOG 出现
   ```
   离线消息：插件通道收到发送请求（会话=APRSIS-BG6KYT-1 文本=测试161）
   离线消息：会话内发送 → 转 APRS（BG6KYT-1）
   离线 ↓ <本机>APRS::BG6KYT-1 :测试161{1
   ```
   电台 PTT 起跳，对端电台显示 `收到消息 BG6KYT-7→BG6KYT-1: 测试161`。
3. 若只看到 `插件通道已挂` 但发送后连「收到发送请求」都没有，说明 ATAK 没走到
   `sendMessageToDests` 的插件分支（多半是会话 id 对应的联系人不带 `aprs-rf`
   connector），这时用面板「发送 APRS 短消息」仍可直接发。

## 已知限制

- 广播里拿到的 `conversationId` 若是 `aprs:<呼号>`（旧会话），仍按 `aprs:` 前缀解析，兼容。
- 聊天室（`All Chat Rooms`）走的是另一条广播 action
  （`com.atakmap.android.chat.SEND_MESSAGE_ALL_CHAT_ROOMS`），本版未接；聊天室发送仍靠
  1.6.0 的库监听/轮询兜底（真机上大概率拿不到，需要的话下一版接这个 action）。
- 正文仍按 UTF-8 截 60 字节；重传 20s/40s，最多 3 次。

## 构建校验（本机，2026-12-01）

- 全量 `javac`（android-36 + main.jar 5.6.0）：`EXIT=0`
- `.\gradlew.bat assembleCivRelease`：`BUILD SUCCESSFUL`
- `aapt2 dump badging`：`versionCode='10601' versionName='1.6.1 (1) - [5.6.0]'`
- `zipalign -c 4`：通过；签名证书 SHA-256 `3239fbf5…8499318`（与 1.3.1 起同一份）
- APK 大小 534,188 B，SHA-256 `d2c77aa18cc060ab13c2d6ea00f375cde55d5f9e518611e7738865f88b332133`

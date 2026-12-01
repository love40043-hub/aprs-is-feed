# APRS-IS Feed 1.6.2 — 修掉反射代理的拆箱 NPE，让聊天库监听真正挂上

版本号 `1.6.2`（`versionCode 10602`），构建目标 ATAK-CIV 5.6.0。

## 1.6.1 真机日志（关键两行）

```
11:40:56 离线消息：插件发送通道已挂（Action=aprs-rf）
11:40:56 离线消息：挂聊天库监听失败 — java.lang.IllegalStateException:
         java.lang.NullPointerException: Expected to unbox a 'boolean' primitive type but was returned null
```

插件通道挂上了，这是 1.6.1 想要的结果；但聊天库监听仍然挂不上，而且这次异常原因打印出来了，
一眼能定位：

`ChatDatabase.registerChatDatabaseListener` 先做
`chatDatabaseListeners.contains(listener)`，`ConcurrentLinkedQueue.contains()` 会拿队列里已有元素
去调 `equals(listener)`。`listener` 是我们的 `java.lang.reflect.Proxy`，`equals` 走
`InvocationHandler.invoke`，而 1.6.1 的 handler 对一切非 `onConversationChanged` 的调用统一 `return null`。
`equals` 的返回类型是基本类型 `boolean`，代理把 `null` 交回去 → 调用方拆箱 → NPE。

换句话说：**监听器没挂上不是权限问题，是我自己的代理实现有 bug。**

## 1.6.2 的改法

`InvocationHandler` 改成对代理对象自身的三个方法先行拦截，其余方法按**返回类型给默认值**：

| 方法 | 返回 |
| --- | --- |
| `equals(obj)` | `proxy == obj` |
| `hashCode()` | `System.identityHashCode(proxy)` |
| `toString()` | `APRSFeedChatDbListener@<hash>` |
| `onConversationChanged(String, Bundle)` | 调 `onDbChat(...)`，返回 null（void） |
| 其他 boolean / int / long / short / byte / char / float / double | 依次 `false / 0 / 0L / 0 / 0 / 0 / 0f / 0d` |
| 其他引用类型 | `null` |

这样 `contains()` 能正常比较、队列能存住代理，`registerChatDatabaseListener` 才会成功，
之后 ATAK 每次 `persistMessage` 都会回调 `onConversationChanged`，我们就能拿到
`conversationId + message + senderUid + messageId`。

同时保留 1.6.1 的两条路：插件通道广播（主路）与 2.5 秒库轮询（兜底），三条路都用
`messageId` 去重，不会重复发射。

## 装机验证步骤

1. 装 `ATAK-Plugin-APRSFeed-1.6.2-civ-release.apk`，开面板，LOG 应该同时出现这几行（**没有失败行**）：
   ```
   离线消息：已挂聊天库监听（会话内发送将走电台）
   离线消息：插件发送通道已挂（Action=aprs-rf）
   离线消息：聊天库轮询已就绪（会话 N 个…）
   ```
   状态行应为 `· 插件通道已挂 · 聊天库监听已挂 · 库轮询已开(2.5s)`。
2. 点开 `BG6KYT-1` 会话发 `测试162`。预期优先走插件通道：
   `离线消息：插件通道收到发送请求（会话=APRSIS-BG6KYT-1 文本=测试162）`
   → `离线消息：会话内发送 → 转 APRS（BG6KYT-1）` → `离线 ↓ …::BG6KYT-1 :测试162{1`
3. 若这次看到的是 `聊天库事件：会话=… 发送方=… 文本=测试162` 先行命中，也说明监听器终于工作了
   （1.3.7 之后一直没出现过这一行），发送会照常进行。
4. 对端电台应收 `收到消息 BG6KYT-7→BG6KYT-1: 测试162`。

## 已知限制

- 若 ATAK 在真机上仍不把会话消息写进 chat 库，则只有插件通道这一路有效；
  LOG 里「插件通道收到发送请求」是否存在，可以一眼区分，不需要再猜。
- 聊天室（`All Chat Rooms`）的发送广播用的是
  `com.atakmap.android.chat.SEND_MESSAGE_ALL_CHAT_ROOMS`，本版仍未接；聊天室发消息请用
  面板「发送 APRS 短消息」，或等下一版接这个 action。
- 正文按 UTF-8 截 60 字节；重传 20s/40s，最多 3 次。

## 构建校验（本机，2026-12-01）

- 全量 `javac`（android-36 + main.jar 5.6.0）：`EXIT=0`
- `.\gradlew.bat assembleCivRelease`：`BUILD SUCCESSFUL`
- `aapt2 dump badging`：`versionCode='10602' versionName='1.6.2 (1) - [5.6.0]'`
- `zipalign -c 4`：通过；签名证书 SHA-256 `3239fbf5…8499318`（与 1.3.1 起同一份）
- APK 大小 534,489 B，SHA-256 `a767df3d396443521ade4ca1a14368f33ec8584a82160c8ddb667cc02d99ff30`

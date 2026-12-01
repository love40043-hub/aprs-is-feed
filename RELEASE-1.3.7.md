# APRS-IS Feed 1.3.7 — 「只在面板保底发，联系人会话里发不出」修复

> 版本：1.3.7（`versionCode 10307`）· ATAK-CIV 5.6.0 · 与 1.3.1…1.3.6 同一份 release 签名
> 场景：两台手机收发都通了，但只能在插件面板「发送 APRS 短消息」发；在 ATAK 里点开 `BG6KYT-1` 那个会话直接打字发送没有反应

## 原因（一条，根因很硬）

ATAK 的 `ChatManagerMapComponent.addChatMessageListener` 注册的回调，只在**收到**消息时触发 —— 反编译可见内部方法就叫 `fireChatMessageReceived`，整份 `ChatManagerMapComponent` 里只有一处在收到 CoT 后调用它。用户在会话里点 SEND，走的是 `sendMessage → sendMessageToDests`，这条路上**完全不通知**这些监听器。

也就是说 1.3.2 以来「挂聊天监听 → 从会话里发出的消息转 APRS」这条路从原理上就不成立：插件从来没拿到过你在会话里敲的字，所以只能靠面板手动发。

## 改法

改为监听 **聊天库变更**：ATAK 把用户发出的消息写进 chat DB 时一定会走 `ChatDatabase.addChat`，同时回调 `ChatDatabaseListener.onConversationChanged(conversationId, bundle)`。

- 该接口 `ChatDatabase$ChatDatabaseListener` 是包内可见的，外部插件无法直接 `implements`，因此用**反射 + 动态代理**注册：`Proxy.newProxyInstance(iface.getClassLoader(), {iface}, handler)`，再 `ChatDatabase.registerChatDatabaseListener` 反射调用；代理对象强引用保存，`uninstall()` 时注销。
- 过滤条件：`conversationId` 以 `APRSIS-` 开头、正文非空、`senderUid` 为空或等于本机 uid（对端发来的和插件兜底补写的 senderUid 都是台站 uid，一律放过），`messageId` 去重（保留最近 64 条）。
- 命中后打印 `离线消息：会话内发送 → 转 APRS（呼号）`，再走原来的 `sendText()`（含 60 字节 UTF-8 截断、ack 重传、失败原因日志）。
- `install()` 时多打一行 `已挂聊天库监听（会话内发送将走电台）`，便于确认挂载成功。

## 装机后验证

1. 面板 LOG 启动后应出现 `离线消息：已挂聊天库监听（会话内发送将走电台）`。
2. 打开 `BG6KYT-1` 会话 → 打字 → SEND：LOG 应出现 `离线消息：会话内发送 → 转 APRS（BG6KYT-1）`，紧跟一条 `离线 ↓ <本机>APRS::BG6KYT-1 :…{n`。
3. 对端 LOG `离线 ↑ 收到 …`，会话里出现这条；本机会话里也会保留你发出去的那条（ATAK 自己写的）。
4. 面板按钮照旧可用（1.3.6 起不再受「仅无网时走 APRS」限制）。

## 仍然存在的限制

- 若 LOG 里没有 `已挂聊天库监听` 那行，说明反射注册被系统拦了，请把 LOG 发回来。
- 会话内发送时 ATAK 会先按自己的规则把消息写进会话（因为它认为这个联系人可用）；若它同时尝试走网络，属 ATAK 自身行为，与本插件无关。
- 对端手台不回 ack 时仍会重传 2 次，同一句在会话里出现 3 次（可后续加开关）。

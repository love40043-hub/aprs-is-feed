package com.atakmap.plugins.aprsfeed;

import com.atakmap.plugins.aprsfeed.ax25.KissEncoder;

/**
 * 实验特性：把 CoT 直接塞进 AX.25 UI 帧发射（1.3.2 起为「测试状态」，默认关）。
 *
 * <p>背景：AX.25 没有「承载 CoT」的标准封装，能称得上每层都标准的组合是
 * {@code AX.25 → IP(RFC 1226) → UDP/TCP → CoT}。落地前有几个未知量必须先测：
 * TNC 是否支持连接模式（SABM/UA）、1200 Bd 的实际吞吐、单帧丢包率。这里先提供
 * 「精简 CoT + 单 UI 帧收发」的最小路径与自检，测完再决定是否加分片。</p>
 *
 * <p>单帧可用载荷：N1 256 字节 − KISS 头后 AX.25 地址/PID 开销，扣掉 IP(20)+UDP(8)
 * 后约 226 字节。所以这里把 CoT 压到 takPLI 级最小集，一帧装得下。</p>
 */
public final class AprsAx25Cot {

    /** 单帧可用载荷上限（保守值：256 字节 N1 减去地址/控制/PID/FCS 与 KISS 转义）。 */
    public static final int MAX_PAYLOAD = 226;

    public interface Sender {
        boolean sendKiss(byte[] frame);
    }

    public interface Logger {
        void log(String line);
    }

    private AprsAx25Cot() {
    }

    /** 判断一段载荷看起来是否是 CoT XML（用于将来的接收侧识别）。 */
    public static boolean looksLikeCot(String payload) {
        if (payload == null) {
            return false;
        }
        String t = payload.trim();
        return t.startsWith("<event") && t.endsWith("</event>");
    }

    /**
     * 构造最小 CoT（单帧可装）。
     *
     * @param uid 台站 uid
     * @param call 呼号/台站标识
     * @param lat 纬度
     * @param lon 经度
     * @param nowMillis 时间戳
     */
    public static String minimalCot(String uid, String call, double lat,
                                    double lon, long nowMillis) {
        String iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                java.util.Locale.US).format(new java.util.Date(nowMillis));
        StringBuilder sb = new StringBuilder(256);
        sb.append("<event version=\"2.0\" uid=\"").append(uid)
          .append("\" type=\"a-f-G-U-C\" time=\"").append(iso)
          .append("\" start=\"").append(iso)
          .append("\" stale=\"").append(iso)
          .append("\" how=\"m-g\">")
          .append("<point lat=\"").append(String.format(java.util.Locale.US, "%.6f", lat))
          .append("\" lon=\"").append(String.format(java.util.Locale.US, "%.6f", lon))
          .append("\" hae=\"0\" ce=\"9999999\" le=\"9999999\"/>")
          .append("<detail><contact callsign=\"").append(call).append("\"/></detail>")
          .append("</event>");
        return sb.toString();
    }

    /** 把载荷包成 KISS 帧：{@code FROM>TO:payload}。 */
    public static byte[] frame(String from, String to, String payload) {
        return KissEncoder.encode(from + ">" + to + ":" + payload);
    }

    /**
     * 链路自检：发一帧精简 CoT，再连发 3 帧测吞吐。结果全部写 LOG。
     *
     * @param sender  KISS 发射入口
     * @param selfId  本机台站标识
     * @param peerId  对端台站标识（没有对端时填本机，自环测试空口能力）
     * @param lat/lon 自身坐标（未知传 0）
     * @param logger  日志
     */
    public static void runSelfTest(Sender sender, String selfId, String peerId,
                                   double lat, double lon, Logger logger) {
        String self = AprsStationId.normalize(selfId);
        String peer = AprsStationId.normalize(peerId);
        if (!AprsStationId.isValid(self)) {
            logger.log("自检：本机台站标识不合法（" + self + "），先在设置里填呼号");
            return;
        }
        if (!AprsStationId.isValid(peer)) {
            peer = self;
            logger.log("自检：对端标识不合法，改用本机标识自环 " + peer);
        }
        if (sender == null) {
            logger.log("自检：发射通道不可用（蓝牙未连接）");
            return;
        }

        String payload = minimalCot("cot-ax25-test", self, lat, lon,
                System.currentTimeMillis());
        int payloadLen = payload.getBytes(java.nio.charset.StandardCharsets.US_ASCII).length;
        logger.log("自检：精简 CoT 载荷 " + payloadLen + " 字节（单帧上限 " + MAX_PAYLOAD
                + "）" + (payloadLen <= MAX_PAYLOAD ? " → 单帧即可" : " → 需要分片"));
        if (payloadLen > MAX_PAYLOAD) {
            logger.log("自检：载荷超限，测试终止（需要分片实现后再测）");
            return;
        }

        byte[] kiss = frame(self, peer, payload);
        if (kiss == null) {
            logger.log("自检：组帧失败（地址或载荷非法）");
            return;
        }
        long t0 = System.currentTimeMillis();
        boolean ok = sender.sendKiss(kiss);
        long dt = System.currentTimeMillis() - t0;
        logger.log("自检：第 1 帧 " + (ok ? "已写入电台" : "写入失败") + "，KISS 长度 "
                + kiss.length + "，调用耗时 " + dt + " ms");

        if (!ok) {
            return;
        }
        // 连发 3 帧，量“写入耗时”；真实空口时间由电台调制器决定（1200 Bd 约 2.2 s/帧）
        long t1 = System.currentTimeMillis();
        int sent = 0;
        for (int i = 0; i < 3; i++) {
            if (sender.sendKiss(frame(self, peer, payload))) {
                sent++;
            }
            try {
                Thread.sleep(300L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        long dt3 = System.currentTimeMillis() - t1;
        logger.log("自检：连发 " + sent + "/3 帧，写入耗时合计 " + dt3 + " ms；"
                + "按 1200 Bd 估算单帧空口约 2200 ms，请观察电台是否连续发射");
        logger.log("自检：连接模式（SABM/UA）本版本未测——需 TNC 原始帧级访问，"
                + "结论出来前 AX.25 承载 CoT 保持测试状态");
    }
}

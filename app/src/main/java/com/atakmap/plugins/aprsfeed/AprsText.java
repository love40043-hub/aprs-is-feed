package com.atakmap.plugins.aprsfeed;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * APRS 报文里的中文解码。
 *
 * <p>整条链路（Socket 读行 → 解析 → 日志/提示/消息窗口）都按 ISO-8859-1 单字节透传，
 * 这样 AX.25 负载的每个字节都能原样保留。代价是中文的 UTF-8 多字节被拆成一个个
 * 西欧字符（“中”会显示成 {@code ä¸­}）。展示之前把 Latin-1 字符串回转成原始字节，
 * 再自动判别 UTF-8 / GBK 解码即可还原。</p>
 */
public final class AprsText {

    private static final Charset GBK = Charset.forName("GBK");

    private AprsText() {
    }

    /**
     * 原文（可能含被 Latin-1 拆散的中文）→ 可正常显示的中文。
     * 已经是正常 Unicode（含 &gt; 0xFF 的字符）时将原样返回，不会破坏已有中文。
     */
    public static String decode(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        boolean high = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > 0xFF) {
                return s;
            }
            if (c >= 0x80) {
                high = true;
            }
        }
        if (!high) {
            return s;
        }
        byte[] raw = new byte[s.length()];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) s.charAt(i);
        }
        String utf8 = strictDecode(raw, StandardCharsets.UTF_8);
        if (utf8 != null) {
            return utf8;
        }
        String gbk = strictDecode(raw, GBK);
        if (gbk != null && hasCjk(gbk)) {
            return gbk;
        }
        return s;
    }

    private static String strictDecode(byte[] raw, Charset cs) {
        try {
            CharsetDecoder d = cs.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            CharBuffer cb = d.decode(ByteBuffer.wrap(raw));
            return cb.toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** GBK 单字节也能"成功"解出乱码，只有真出现汉字才认定是中文报文。 */
    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x3000 && c <= 0x9FFF) || (c >= 0xFF00 && c <= 0xFF65)) {
                return true;
            }
        }
        return false;
    }
}

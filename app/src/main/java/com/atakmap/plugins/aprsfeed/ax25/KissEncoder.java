package com.atakmap.plugins.aprsfeed.ax25;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * KISS frame encoder — the transmit counterpart of {@link KissDecoder} for
 * the VGC VR-N76 Bluetooth KISS TNC.
 *
 * <p>Encodes an APRS TNC2 line ({@code SRC>DST,digi1,digi2:payload}) into a
 * KISS data frame: {@code FEND 0x00 <AX.25 UI frame + FCS> FEND}, with the
 * AX.25 address blocks written in the <b>VGC / UV-Pro bit layout</b>
 * (SSID in bits 1-4, last-address marker in bit 0 — the layout the VR-N76
 * decodes), control {@code 0x03}, PID {@code 0xF0}, and a CCITT-X.25 FCS
 * (complemented, low byte first). {@code FEND}/{@code FESC} bytes inside the
 * frame are escaped per the KISS framing rules.</p>
 */
public final class KissEncoder {

    private static final int FEND = 0xC0;
    private static final int FESC = 0xDB;
    private static final int TFEND = 0xDC;
    private static final int TFESC = 0xDD;

    /** KISS command byte for data frames. */
    private static final int CMD_DATA = 0x00;
    /** AX.25 UI control byte. */
    private static final int AX25_UI = 0x03;
    /** AX.25 PID for APRS (no layer-3 protocol). */
    private static final int AX25_PID = 0xF0;

    /** VGC layout: last-address marker lives in bit 0. */
    private static final int VGC_LAST = 0x01;
    /** VGC layout: SSID occupies bits 1-4. */
    private static final int VGC_SSID_SHIFT = 1;

    private KissEncoder() {
    }

    /**
     * Encode a TNC2 line into a complete KISS data frame.
     *
     * @return the frame bytes (already FEND-delimited and escaped), or
     *         {@code null} when the line is malformed.
     */
    public static byte[] encode(String tnc2Line) {
        if (tnc2Line == null) {
            return null;
        }
        int colon = tnc2Line.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String header = tnc2Line.substring(0, colon);
        String info = tnc2Line.substring(colon + 1);
        int gt = header.indexOf('>');
        if (gt <= 0) {
            return null;
        }
        String src = header.substring(0, gt).trim();
        String rest = header.substring(gt + 1);
        String dst;
        String[] path;
        int comma = rest.indexOf(',');
        if (comma > 0) {
            dst = rest.substring(0, comma).trim();
            path = rest.substring(comma + 1).split(",");
        } else {
            dst = rest.trim();
            path = new String[0];
        }
        if (src.isEmpty() || dst.isEmpty()) {
            return null;
        }

        ByteArrayOutputStream ax25 = new ByteArrayOutputStream();
        // Address blocks: DST, SRC, then digis. Every block except the last
        // has no last-address marker; the final block carries VGC_LAST.
        String[] addrs = new String[path.length + 2];
        addrs[0] = dst;
        addrs[1] = src;
        System.arraycopy(path, 0, addrs, 2, path.length);
        for (int i = 0; i < addrs.length; i++) {
            byte[] block = encodeAddrBlock(addrs[i], i == addrs.length - 1);
            if (block == null) {
                return null;
            }
            ax25.write(block, 0, block.length);
        }
        ax25.write(AX25_UI);
        ax25.write(AX25_PID);
        // 信息段按 UTF-8 写：纯 ASCII 时与原 ISO-8859-1 完全一致，中文则原样送出
        // （APRS 规范只规定 ASCII，中文属于“两端都支持 UTF-8 才能看懂”的实践做法；
        //  早先用 ISO-8859-1 会把每个中文字节编成 '?'，对方只能收到 ?????）。
        byte[] infoBytes = info.getBytes(StandardCharsets.UTF_8);
        ax25.write(infoBytes, 0, infoBytes.length);

        byte[] fcs = computeFcs(ax25.toByteArray());
        ax25.write(fcs[0]);
        ax25.write(fcs[1]);

        return kissFrame(ax25.toByteArray());
    }

    /**
     * Encodes one AX.25 address block ({@code CALL} or {@code CALL-SSID}).
     * A trailing {@code *} (has-been-repeated marker) is dropped before
     * re-transmission.
     */
    private static byte[] encodeAddrBlock(String addr, boolean last) {
        String s = addr == null ? "" : addr.trim().toUpperCase(java.util.Locale.US);
        int star = s.indexOf('*');
        if (star >= 0) {
            s = s.substring(0, star);
        }
        int ssid = 0;
        int dash = s.indexOf('-');
        if (dash > 0) {
            String ss = s.substring(dash + 1).trim();
            s = s.substring(0, dash);
            if (!ss.isEmpty()) {
                try {
                    ssid = Integer.parseInt(ss);
                } catch (NumberFormatException e) {
                    ssid = 0;
                }
            }
        }
        if (ssid < 0 || ssid > 15) {
            ssid = 0;
        }
        byte[] block = new byte[7];
        for (int i = 0; i < 6; i++) {
            int c = i < s.length() ? (s.charAt(i) & 0x7F) : ' ';
            block[i] = (byte) ((c << 1) & 0xFE);
        }
        // VGC layout: SSID in bits 1-4; last-address marker in bit 0.
        block[6] = (byte) ((ssid << VGC_SSID_SHIFT) & 0x1E);
        if (last) {
            block[6] |= VGC_LAST;
        }
        return block;
    }

    /** CCITT X.25 CRC (poly 0x8408, init 0xFFFF, complemented), low byte first. */
    private static byte[] computeFcs(byte[] data) {
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= (b & 0xFF);
            for (int i = 0; i < 8; i++) {
                if ((crc & 1) != 0) {
                    crc = (crc >>> 1) ^ 0x8408;
                } else {
                    crc >>>= 1;
                }
            }
        }
        crc = ~crc & 0xFFFF;
        return new byte[]{(byte) (crc & 0xFF), (byte) ((crc >>> 8) & 0xFF)};
    }

    /** Wrap AX.25 + FCS in a KISS data frame with FEND/FESC escaping. */
    private static byte[] kissFrame(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 8);
        out.write(FEND);
        out.write(CMD_DATA);
        for (byte b : data) {
            int v = b & 0xFF;
            if (v == FEND) {
                out.write(FESC);
                out.write(TFEND);
            } else if (v == FESC) {
                out.write(FESC);
                out.write(TFESC);
            } else {
                out.write(v);
            }
        }
        out.write(FEND);
        return out.toByteArray();
    }
}

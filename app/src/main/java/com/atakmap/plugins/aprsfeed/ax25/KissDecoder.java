package com.atakmap.plugins.aprsfeed.ax25;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * KISS TNC frame decoder (used for the VGC VR-N76 Bluetooth KISS TNC).
 *
 * <p>Feeds raw bytes from the radio's Bluetooth serial stream and emits complete
 * APRS TNC2 lines ({@code SRC>DST,digi1,digi2:payload}). The decoded lines are
 * wire-compatible with the APRS-IS line format, so the rest of the plugin
 * (parser, filter, map display) can be reused unchanged.</p>
 *
 * <p>KISS framing: frames are delimited by {@code FEND (0xC0)}; within a frame
 * {@code FESC (0xDB)} escapes the next byte ({@code 0xDC} → {@code 0xC0},
 * {@code 0xDD} → {@code 0xDB}). The first byte inside a frame is the command
 * byte ({@code 0x00} = data frame). The data is a raw AX.25 frame.</p>
 */
public final class KissDecoder {

    private static final int FEND = 0xC0;
    private static final int FESC = 0xDB;
    private static final int TFEND = 0xDC;
    private static final int TFESC = 0xDD;

    /** Command byte for data frames. */
    private static final int CMD_DATA = 0x00;
    /** AX.25 UI frame control byte (0x13 = UI with poll/final — same payload). */
    private static final int AX25_UI = 0x03;
    private static final int AX25_UI_PF = 0x13;

    /** Emits one decoded TNC2 line per complete APRS UI frame. */
    public interface FrameListener {
        void onFrame(String tnc2Line);
    }

    private final ByteArrayOutputStream frame = new ByteArrayOutputStream();
    private boolean inFrame;
    private boolean escaped;

    public void feed(byte[] data, int length, FrameListener out) {
        if (out == null || data == null || length <= 0) {
            return;
        }
        for (int i = 0; i < length; i++) {
            int b = data[i] & 0xFF;
            if (escaped) {
                escaped = false;
                if (b == TFEND) {
                    frame.write(FEND);
                } else if (b == TFESC) {
                    frame.write(FESC);
                } else {
                    // Malformed escape — drop the byte.
                }
                continue;
            }
            if (b == FESC) {
                escaped = true;
                continue;
            }
            if (b == FEND) {
                finishFrame(out);
                inFrame = true;
                frame.reset();
                continue;
            }
            if (inFrame) {
                frame.write(b);
            }
        }
    }

    /** Called when a frame delimiter arrives: decode and emit if it was a data frame. */
    private void finishFrame(FrameListener out) {
        if (!inFrame || frame.size() < 2) {
            inFrame = false;
            return;
        }
        byte[] raw = frame.toByteArray();
        int cmd = raw[0] & 0xFF;
        if (cmd != CMD_DATA) {
            inFrame = false;
            return;
        }
        byte[] ax25 = new byte[raw.length - 1];
        System.arraycopy(raw, 1, ax25, 0, ax25.length);
        String line = decodeAx25(ax25);
        if (line != null) {
            out.onFrame(line);
        }
        inFrame = false;
    }

    /**
     * Decodes an AX.25 frame (address field + control + PID + info) into a TNC2
     * line. Only UI frames ({@code 0x03}/{@code 0x13}) with APRS payloads are
     * emitted.
     *
     * <p>Two address-bit layouts are supported, because real-world radios differ:
     * <ul>
     *   <li><b>Standard AX.25</b> (ax25.net): SSID in bits 0-3, "last address" in
     *   bit 6 ({@code 0x40}), has-been-repeated in bit 5 ({@code 0x20}).</li>
     *   <li><b>VGC / UV-Pro layout</b> (used by the VR-N76): reserved bits 5-6
     *   preset, SSID in bits 1-4, "last address" in bit 0 ({@code 0x01}).</li>
     * </ul>
     * The standard layout is tried first; if it cannot yield a valid UI frame,
     * the VGC layout is tried.</p>
     */
    static String decodeAx25(byte[] ax25) {
        String line = decodeAx25(ax25, 0x40, 0, true);
        if (line != null) {
            return line;
        }
        return decodeAx25(ax25, 0x01, 1, false);
    }

    /**
     * @param lastMask bit that marks the final address block
     * @param ssidShift shift applied to the SSID byte before masking the SSID
     * @param useHBit   whether bit 5 ({@code 0x20}) marks a digipeater as used (*)
     */
    private static String decodeAx25(byte[] ax25, int lastMask, int ssidShift,
                                     boolean useHBit) {
        if (ax25 == null || ax25.length < 15) {
            return null;
        }
        List<String> addrs = new ArrayList<>();
        int i = 0;
        while (i + 7 <= ax25.length) {
            byte[] block = new byte[7];
            System.arraycopy(ax25, i, block, 0, 7);
            boolean lastAddr = (block[6] & lastMask) != 0;
            addrs.add(decodeAddrBlock(block, ssidShift, useHBit));
            i += 7;
            if (lastAddr) {
                break;
            }
        }
        if (addrs.size() < 2 || i + 2 > ax25.length) {
            return null;
        }
        int control = ax25[i] & 0xFF;
        if (control != AX25_UI && control != AX25_UI_PF) {
            return null; // Only UI frames carry APRS position beacons
        }
        i++;
        // PID: APRS uses 0xF0, but some TNCs send 0x00 — don't gate on it.
        i++;
        String payload = new String(ax25, i, ax25.length - i,
                java.nio.charset.StandardCharsets.ISO_8859_1);
        if (payload.isEmpty()) {
            return null;
        }
        StringBuilder line = new StringBuilder(addrs.get(1).length() + 8
                + addrs.get(0).length() + payload.length());
        line.append(addrs.get(1)).append('>').append(addrs.get(0));
        for (int k = 2; k < addrs.size(); k++) {
            line.append(',').append(addrs.get(k));
        }
        line.append(':').append(payload);
        return line.toString();
    }

    /**
     * Decodes a 7-byte AX.25 address block ({@code 6 chars << 1} + SSID byte)
     * into {@code CALL} or {@code CALL-SSID}, with a trailing {@code *} when the
     * has-been-repeated bit is set (path marker used by APRS).
     */
    private static String decodeAddrBlock(byte[] block, int ssidShift,
                                          boolean useHBit) {
        StringBuilder call = new StringBuilder(9);
        for (int k = 0; k < 6; k++) {
            char c = (char) ((block[k] & 0xFF) >> 1);
            call.append(c);
        }
        while (call.length() > 0 && call.charAt(call.length() - 1) == ' ') {
            call.setLength(call.length() - 1);
        }
        int ssid = ((block[6] & 0xFF) >> ssidShift) & 0x0F;
        boolean used = useHBit && (block[6] & 0x20) != 0;
        if (ssid > 0) {
            call.append('-').append(ssid);
        }
        if (used) {
            call.append('*');
        }
        return call.toString();
    }

    /** Resets the decoder (drop partial frames) — call after a reconnect. */
    public void reset() {
        inFrame = false;
        escaped = false;
        frame.reset();
    }
}

import com.atakmap.plugins.aprsfeed.ax25.KissDecoder;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Standalone tests for the KISS → AX.25 → TNC2 decoder.
 * Requires the android.util.Log stub (test/aprsfeed/stub).
 */
public class KissDecoderTest {
    private static int failures = 0;

    private static final int FEND = 0xC0;
    private static final int FESC = 0xDB;
    private static final int TFEND = 0xDC;
    private static final int TFESC = 0xDD;

    private static void check(String name, boolean actual, boolean expected) {
        System.out.println((actual == expected ? "PASS " : "FAIL ") + name
                + " (got " + actual + ", want " + expected + ")");
        if (actual != expected) {
            failures++;
        }
    }

    /** 7-byte AX.25 address block. */
    private static byte[] addrBlock(String call, int ssid, boolean isLast, boolean used) {
        byte[] b = new byte[7];
        for (int i = 0; i < 6; i++) {
            char c = i < call.length() ? call.charAt(i) : ' ';
            b[i] = (byte) ((c << 1) & 0xFE);
        }
        int s = ssid & 0x0F;
        if (used) {
            s |= 0x20;
        }
        if (isLast) {
            s |= 0x40;
        }
        b[6] = (byte) s;
        return b;
    }

    /**
     * 7-byte address block using the VGC / UV-Pro bit layout used by the VR-N76:
     * reserved bits 5-6 preset, SSID in bits 1-4, "last address" in bit 0.
     */
    private static byte[] addrBlockUVPro(String call, int ssid, boolean isLast) {
        byte[] b = new byte[7];
        for (int i = 0; i < 6; i++) {
            char c = i < call.length() ? call.charAt(i) : ' ';
            b[i] = (byte) ((c << 1) & 0xFE);
        }
        int s = 0x60 | ((ssid & 0x0F) << 1);
        if (isLast) {
            s |= 0x01;
        }
        b[6] = (byte) s;
        return b;
    }

    /** Builds a raw AX.25 UI frame: dst, src, digis, control 0x03, PID 0xF0, info. */
    private static byte[] ax25Frame(String dst, int dstSsid, String src, int srcSsid,
                                    String[] digis, int[] digiSsids, byte[] info) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean hasDigis = digis != null && digis.length > 0;
        out.writeBytes(addrBlock(dst, dstSsid, false, false));
        out.writeBytes(addrBlock(src, srcSsid, !hasDigis, false));
        if (hasDigis) {
            for (int i = 0; i < digis.length; i++) {
                out.writeBytes(addrBlock(digis[i], digiSsids[i],
                        i == digis.length - 1, i == digis.length - 1));
            }
        }
        out.write(0x03); // UI
        out.write(0xF0); // no layer-3
        out.writeBytes(info);
        return out.toByteArray();
    }

    /** Wraps a data frame in KISS (FEND cmd=0x00 data FEND), escaping 0xC0/0xDB. */
    private static byte[] kissFrame(byte[] ax25) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FEND);
        out.write(0x00);
        for (byte bb : ax25) {
            int b = bb & 0xFF;
            if (b == FEND) {
                out.write(FESC);
                out.write(TFEND);
            } else if (b == FESC) {
                out.write(FESC);
                out.write(TFESC);
            } else {
                out.write(b);
            }
        }
        out.write(FEND);
        return out.toByteArray();
    }

    /** Feeds bytes in small random-ish chunks to exercise streaming. */
    private static List<String> feedChunked(KissDecoder decoder, byte[] data, int chunk) {
        List<String> out = new ArrayList<>();
        KissDecoder.FrameListener listener = line -> out.add(line);
        for (int i = 0; i < data.length; i += chunk) {
            int n = Math.min(chunk, data.length - i);
            byte[] slice = Arrays.copyOfRange(data, i, i + n);
            decoder.feed(slice, slice.length, listener);
        }
        return out;
    }

    public static void main(String[] args) {
        // 1) Basic frame: BG6ABC-9 > APRS, info = position
        byte[] ax1 = ax25Frame("APRS", 0, "BG6ABC", 9, null, null,
                "!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        List<String> lines1 = feedChunked(new KissDecoder(), kissFrame(ax1), 512);
        check("basic frame decoded", lines1.size() == 1, true);
        if (lines1.size() == 1) {
            check("basic line content",
                    lines1.get(0).equals("BG6ABC-9>APRS:!3107.65N/12131.00E-"), true);
        }

        // 2) With digipeater: WIDE1-1 (used marker *)
        byte[] ax2 = ax25Frame("APRS", 0, "BG6ABC", 0,
                new String[]{"WIDE1"}, new int[]{1},
                "!3443.50N/11824.50W#".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        List<String> lines2 = feedChunked(new KissDecoder(), kissFrame(ax2), 512);
        check("digi frame decoded", lines2.size() == 1, true);
        if (lines2.size() == 1) {
            check("digi line content",
                    lines2.get(0).equals("BG6ABC>APRS,WIDE1-1*:!3443.50N/11824.50W#"), true);
        }

        // 3) FESC escaping: payload containing 0xDB must round-trip
        byte[] info3 = new byte[]{'A', 'B', 'C', (byte) 0xDB, 'D', 'E', 'F'};
        byte[] ax3 = ax25Frame("APRS", 0, "BG6ABC", 0, null, null, info3);
        List<String> lines3 = feedChunked(new KissDecoder(), kissFrame(ax3), 512);
        check("escaped frame decoded", lines3.size() == 1, true);
        if (lines3.size() == 1) {
            boolean hasDb = lines3.get(0).indexOf(0xDB) >= 0;
            check("0xDB preserved after unescape", hasDb, true);
        }

        // 4) Streaming: split the same frame into 3-byte chunks
        byte[] ax4 = ax25Frame("APRS", 0, "BG6ABC", 9, null, null,
                "!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        List<String> lines4 = feedChunked(new KissDecoder(), kissFrame(ax4), 3);
        check("chunked feed decoded", lines4.size() == 1, true);
        if (lines4.size() == 1) {
            check("chunked line content",
                    lines4.get(0).equals("BG6ABC-9>APRS:!3107.65N/12131.00E-"), true);
        }

        // 5) Non-data KISS command frames are ignored (e.g. TXDELAY command 0x01)
        ByteArrayOutputStream cmd5 = new ByteArrayOutputStream();
        cmd5.write(FEND);
        cmd5.write(0x01);
        cmd5.write(0x10);
        cmd5.write(FEND);
        List<String> lines5 = feedChunked(new KissDecoder(), cmd5.toByteArray(), 512);
        check("command frame ignored", lines5.isEmpty(), true);

        // 6) Non-UI AX.25 control byte is ignored (I-frame 0x61)
        byte[] ax6 = ax25Frame("APRS", 0, "BG6ABC", 0, null, null,
                "!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        // Address field = dst(7) + src(7) = 14 bytes → control byte sits at index 14
        ax6[14] = (byte) 0x61; // I-frame control, not UI
        List<String> lines6 = feedChunked(new KissDecoder(), kissFrame(ax6), 512);
        check("non-UI frame ignored", lines6.isEmpty(), true);

        // 6b) UI with poll/final (0x13) must still decode — some TNCs send this
        byte[] ax6b = ax25Frame("APRS", 0, "BG6ABC", 0, null, null,
                "!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        ax6b[14] = (byte) 0x13;
        List<String> lines6b = feedChunked(new KissDecoder(), kissFrame(ax6b), 512);
        check("UI+PF frame decoded", lines6b.size() == 1, true);
        if (lines6b.size() == 1) {
            check("UI+PF line content",
                    lines6b.get(0).equals("BG6ABC>APRS:!3107.65N/12131.00E-"), true);
        }

        // 6c) PID 0x00 (no layer-3) must still decode — APRS uses 0xF0 but TNCs vary
        byte[] ax6c = ax25Frame("APRS", 0, "BG6ABC", 0, null, null,
                "!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        ax6c[15] = (byte) 0x00; // PID byte
        List<String> lines6c = feedChunked(new KissDecoder(), kissFrame(ax6c), 512);
        check("PID 0x00 frame decoded", lines6c.size() == 1, true);
        if (lines6c.size() == 1) {
            check("PID 0x00 line content",
                    lines6c.get(0).equals("BG6ABC>APRS:!3107.65N/12131.00E-"), true);
        }

        // 7) Multi-frame stream in one feed call
        byte[] ax7a = ax25Frame("APRS", 0, "BG6AAA", 0, null, null,
                "!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        byte[] ax7b = ax25Frame("APRS", 0, "BG6BBB", 1, null, null,
                "!3443.50N/11824.50W#".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        ByteArrayOutputStream multi = new ByteArrayOutputStream();
        multi.writeBytes(kissFrame(ax7a));
        multi.writeBytes(kissFrame(ax7b));
        List<String> lines7 = feedChunked(new KissDecoder(), multi.toByteArray(), 512);
        check("multi-frame decoded", lines7.size() == 2, true);
        if (lines7.size() == 2) {
            check("multi frame1", lines7.get(0).equals("BG6AAA>APRS:!3107.65N/12131.00E-"), true);
            check("multi frame2", lines7.get(1).equals("BG6BBB-1>APRS:!3443.50N/11824.50W#"), true);
        }

        // 8) VGC / UV-Pro (VR-N76) bit layout — SSID in bits 1-4, last in bit 0
        byte[] uv1 = new ByteArrayOutputStream() {{
            writeBytes(addrBlockUVPro("APRS", 0, false));
            writeBytes(addrBlockUVPro("BG6ABC", 9, true));
            write(0x03);
            write(0xF0);
            writeBytes("!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        }}.toByteArray();
        List<String> lines8 = feedChunked(new KissDecoder(), kissFrame(uv1), 512);
        check("UV-Pro layout frame decoded", lines8.size() == 1, true);
        if (lines8.size() == 1) {
            check("UV-Pro line content",
                    lines8.get(0).equals("BG6ABC-9>APRS:!3107.65N/12131.00E-"), true);
        }

        // 8b) UV-Pro layout with digipeater
        byte[] uv2 = new ByteArrayOutputStream() {{
            writeBytes(addrBlockUVPro("APRS", 0, false));
            writeBytes(addrBlockUVPro("BG6ABC", 0, false));
            writeBytes(addrBlockUVPro("WIDE1", 1, true));
            write(0x03);
            write(0xF0);
            writeBytes("!3443.50N/11824.50W#".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        }}.toByteArray();
        List<String> lines8b = feedChunked(new KissDecoder(), kissFrame(uv2), 512);
        check("UV-Pro digi frame decoded", lines8b.size() == 1, true);
        if (lines8b.size() == 1) {
            check("UV-Pro digi line content",
                    lines8b.get(0).equals("BG6ABC>APRS,WIDE1-1:!3443.50N/11824.50W#"), true);
        }

        // 8c) UV-Pro layout with odd SSID — must not be mistaken for a digi boundary
        byte[] uv3 = new ByteArrayOutputStream() {{
            writeBytes(addrBlockUVPro("APRS", 0, false));
            writeBytes(addrBlockUVPro("BG6ABC", 3, true));
            write(0x03);
            write(0xF0);
            writeBytes("!3107.65N/12131.00E-".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        }}.toByteArray();
        List<String> lines8c = feedChunked(new KissDecoder(), kissFrame(uv3), 512);
        check("UV-Pro odd-SSID frame decoded", lines8c.size() == 1, true);
        if (lines8c.size() == 1) {
            check("UV-Pro odd-SSID content",
                    lines8c.get(0).equals("BG6ABC-3>APRS:!3107.65N/12131.00E-"), true);
        }

        System.out.println("KissDecoderTest " + (failures == 0 ? "ALL PASS" : failures + " FAIL"));
        if (failures > 0) {
            System.exit(1);
        }
    }
}

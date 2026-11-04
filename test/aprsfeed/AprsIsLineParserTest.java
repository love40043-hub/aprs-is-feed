import com.atakmap.plugins.aprsfeed.AprsIsLineParser;
import com.atakmap.plugins.aprsfeed.ax25.AprsParser;

/**
 * Standalone tests for the TNC2 line parser + APRS position decoding.
 * Requires the android.util.Log stub (test/aprsis/stub).
 */
public class AprsIsLineParserTest {
    private static int failures = 0;

    private static void check(String name, boolean actual, boolean expected) {
        System.out.println((actual == expected ? "PASS " : "FAIL ") + name
                + " (got " + actual + ", want " + expected + ")");
        if (actual != expected) {
            failures++;
        }
    }

    private static AprsParser.AprsPosition parse(String line) {
        return AprsIsLineParser.parseLine(line);
    }

    public static void main(String[] args) {
        // Standard uncompressed position, no timestamp
        AprsParser.AprsPosition p1 = parse("BG6ABC-9>APRS,TCPIP*:!3107.65N/12131.00E-PHG5130");
        check("uncompressed ! parsed", p1 != null, true);
        if (p1 != null) {
            check("lat", Math.abs(p1.latitude - 31.1275) < 0.001, true);
            check("lon", Math.abs(p1.longitude - 121.5167) < 0.001, true);
            check("ssid", p1.ssid == 9, true);
            check("callsign", p1.callsign.equals("BG6ABC"), true);
            check("symbol table '/'", p1.symbolTable == '/', true);
            check("symbol code '-'", p1.symbol == '-', true);
            check("comment", p1.comment != null && p1.comment.contains("PHG5130"), true);
        }

        // With APRS-IS timestamp prefix before !
        AprsParser.AprsPosition p2 = parse("BG6ABC-9>APRS,TCPIP*:091255z!3107.65N/12131.00E-");
        check("timestamp prefix stripped", p2 != null, true);
        if (p2 != null) {
            check("ts lat", Math.abs(p2.latitude - 31.1275) < 0.001, true);
        }

        // '=' type beacon
        AprsParser.AprsPosition p3 = parse("BG6XYZ>BEACON,TCPIP*:=3443.50N/11824.50W#");
        check("= beacon parsed", p3 != null, true);
        if (p3 != null) {
            check("lon west", Math.abs(p3.longitude - (-118.4083)) < 0.001, true);
        }

        // Uncompressed position with timestamp prefix (49°03.50N / 072°01.75W)
        AprsParser.AprsPosition p4 = parse("BG6ABC-1>APRS,TCPIP*:/162640z4903.50N/07201.75W-T032/003A000090G0050");
        check("uncompressed ts parsed", p4 != null, true);

        // Real APRS compressed position (base91, aprslib-verified):
        // body = [symtable /][Y 4][X 4][symbol -][speed !!!]
        // Beijing 39.9N 116.4E: Y=19084392, X=56453233 -> both far above old bogus caps
        AprsParser.AprsPosition p4a = parse("BG6ABC-1>APRS,TCPIP*:!/:>WWkt33-!!!bj");
        check("compressed east parsed", p4a != null, true);
        if (p4a != null) {
            check("comp lat bj", Math.abs(p4a.latitude - 39.9) < 0.01, true);
            check("comp lon bj", Math.abs(p4a.longitude - 116.4) < 0.01, true);
        }
        // Southern hemisphere + east longitude: Sydney -33.87S 151.21E (Y=47185303)
        AprsParser.AprsPosition p4b = parse("BG6ABC-1>APRS,TCPIP*:!/_Y\"ktalQ-!!!sy");
        check("compressed south parsed", p4b != null, true);
        if (p4b != null) {
            check("comp lat syd", Math.abs(p4b.latitude - (-33.87)) < 0.01, true);
            check("comp lon syd", Math.abs(p4b.longitude - 151.21) < 0.01, true);
        }
        // Real captured packet: Shijiazhuang 37.97N 114.58E, extended symbol table 'L'
        AprsParser.AprsPosition p4c = parse("BH3QBH-10>APLRG1,TCPIP*,qAC,T2OREGON:!L;<KvkJFl#  G");
        check("compressed real sjz parsed", p4c != null, true);
        if (p4c != null) {
            check("comp lat sjz", Math.abs(p4c.latitude - 37.97) < 0.01, true);
            check("comp lon sjz", Math.abs(p4c.longitude - 114.58) < 0.01, true);
        }
        // Corrupt compressed coordinates (out of valid range) must be rejected
        // (8x '|' = base91 91^4 = 68574961 > 68566680 valid ceiling)
        check("compressed garbage rejected", parse("BG6ABC-1>APRS,TCPIP*:!/||||||||-!!!") == null, true);
        check("compressed too short rejected", parse("BG6ABC-1>APRS,TCPIP*:!zzzzzzzz/-!!") == null, true);

        // Server status line — must be ignored
        check("server # line null", parse("# logresp BG6ABC verified, server T2HNK2") == null, true);

        // Garbage lines
        check("empty ignored", parse("") == null, true);
        check("no colon ignored", parse("BG6ABC>APRS") == null, true);
        check("no arrow ignored", parse("BG6ABC:foo") == null, true);

        // Message line (':') → no position
        check("message line no position", parse("BG6ABC>APRS,TCPIP*::BG6XYZ-1 :hello") == null, true);

        // Third-party wrapped
        AprsParser.AprsPosition p5 = parse("BG9ZZZ>APRS,TCPIP*:}BG6ABC-9>APRS,WIDE1-1:!3107.65N/12131.00E-");
        check("third-party unwrapped", p5 != null, true);
        if (p5 != null) {
            check("tp callsign", p5.callsign.equals("BG6ABC"), true);
            check("tp ssid", p5.ssid == 9, true);
            check("tp rawCall", "BG6ABC-9".equals(p5.rawCall), true);
        }

        // Non-standard SSID suffixes must be shown verbatim on the map
        AprsParser.AprsPosition p7 = parse("BG6ABC-A>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("alpha suffix parsed", p7 != null, true);
        if (p7 != null) {
            check("alpha rawCall kept", "BG6ABC-A".equals(p7.rawCall), true);
        }
        AprsParser.AprsPosition p8 = parse("BG6ABC-77>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("77 suffix parsed", p8 != null, true);
        if (p8 != null) {
            check("77 rawCall kept", "BG6ABC-77".equals(p8.rawCall), true);
        }
        AprsParser.AprsPosition p9 = parse("BG6ABC-16>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("16 suffix parsed", p9 != null, true);
        if (p9 != null) {
            check("16 rawCall kept", "BG6ABC-16".equals(p9.rawCall), true);
        }
        // Digit+letter suffix (e.g. -1A, -12B) must also stay verbatim
        AprsParser.AprsPosition p12 = parse("BG6ABC-1A>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("1A suffix parsed", p12 != null, true);
        if (p12 != null) {
            check("1A rawCall kept", "BG6ABC-1A".equals(p12.rawCall), true);
        }
        AprsParser.AprsPosition p13 = parse("BG6ABC-12B>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("12B suffix parsed", p13 != null, true);
        if (p13 != null) {
            check("12B rawCall kept", "BG6ABC-12B".equals(p13.rawCall), true);
        }
        AprsParser.AprsPosition p14 = parse("BG6ABC-9X>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("9X suffix parsed", p14 != null, true);
        if (p14 != null) {
            check("9X rawCall kept", "BG6ABC-9X".equals(p14.rawCall), true);
        }
        // Letter+digit suffix (e.g. -A1, -B2) must also stay verbatim
        AprsParser.AprsPosition p15 = parse("BG6ABC-A1>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("A1 suffix parsed", p15 != null, true);
        if (p15 != null) {
            check("A1 rawCall kept", "BG6ABC-A1".equals(p15.rawCall), true);
        }
        AprsParser.AprsPosition p16 = parse("BG6ABC-B2>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("B2 suffix parsed", p16 != null, true);
        if (p16 != null) {
            check("B2 rawCall kept", "BG6ABC-B2".equals(p16.rawCall), true);
        }
        AprsParser.AprsPosition p10 = parse("BG6ABC-9>APRS,TCPIP*:!3107.65N/12131.00E-");
        check("std 9 suffix parsed", p10 != null, true);
        if (p10 != null) {
            check("9 rawCall kept", "BG6ABC-9".equals(p10.rawCall), true);
        }
        // Third-party wrap with a non-standard inner suffix
        AprsParser.AprsPosition p11 = parse("BG9ZZZ>APRS,TCPIP*:}BG6ABC-A>APRS,WIDE1-1:!3107.65N/12131.00E-");
        check("tp alpha suffix parsed", p11 != null, true);
        if (p11 != null) {
            check("tp alpha rawCall kept", "BG6ABC-A".equals(p11.rawCall), true);
        }

        // Mic-E position with a valid Mic-E destination (pattern [0-9A-Z]{3}[0-9L-Z]{3})
        AprsParser.AprsPosition p6 = parse("BG6ABC-9>S5R5L2,TCPIP*:`0Gv!p>OA");
        check("mic-e valid dest parsed", p6 != null, true);
        // Illegal Mic-E dest must be rejected gracefully, not crash
        check("mic-e bad dest rejected",
                parse("BG6ABC-9>S5R5K2,TCPIP*:`0Gv!p>OA") == null, true);

        System.out.println(failures == 0 ? "\nALL TESTS PASSED" : "\n" + failures + " TEST(S) FAILED");
        if (failures > 0) {
            System.exit(1);
        }
    }
}

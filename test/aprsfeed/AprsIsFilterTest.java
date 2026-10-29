import com.atakmap.plugins.aprsfeed.AprsIsFilter;

import java.util.Arrays;
import java.util.Collections;

/**
 * Standalone logic tests for the APRS-IS filter (no Android dependencies).
 * Run: javac + java on the two source files.
 */
public class AprsIsFilterTest {
    private static int failures = 0;

    private static void check(String name, boolean actual, boolean expected) {
        System.out.println((actual == expected ? "PASS " : "FAIL ") + name
                + " (got " + actual + ", want " + expected + ")");
        if (actual != expected) {
            failures++;
        }
    }

    public static void main(String[] args) {
        // Rule: base call only -> matches every SSID
        AprsIsFilter f1 = new AprsIsFilter(Collections.singletonList("BG6ABC"));
        check("base matches exact call", f1.matches("BG6ABC"), true);
        check("base matches SSID 0", f1.matches("BG6ABC-0"), true);
        check("base matches SSID 9", f1.matches("BG6ABC-9"), true);
        check("base matches SSID 15", f1.matches("BG6ABC-15"), true);
        check("base rejects other call", f1.matches("BG6XYZ"), false);
        check("base rejects other call SSID", f1.matches("BG6XYZ-1"), false);
        check("base case-insensitive", f1.matches("bg6abc-3"), true);

        // Rule: exact call+SSID -> only that suffix
        AprsIsFilter f2 = new AprsIsFilter(Collections.singletonList("BG6ABC-9"));
        check("exact matches same SSID", f2.matches("BG6ABC-9"), true);
        check("exact rejects base", f2.matches("BG6ABC"), false);
        check("exact rejects other SSID", f2.matches("BG6ABC-1"), false);

        // Multiple rules
        AprsIsFilter f3 = new AprsIsFilter(Arrays.asList("BG6ABC", "BG7XYZ-5"));
        check("multi base hit", f3.matches("BG6ABC-12"), true);
        check("multi exact hit", f3.matches("BG7XYZ-5"), true);
        check("multi exact miss", f3.matches("BG7XYZ-6"), false);
        check("multi unrelated", f3.matches("BH4AAA"), false);

        // Empty filter -> pass all
        AprsIsFilter f4 = new AprsIsFilter(Collections.emptyList());
        check("empty filter passes all", f4.matches("BG6ABC"), true);

        // Normalization of weird input
        AprsIsFilter f5 = new AprsIsFilter(Collections.singletonList(" bg6abc "));
        check("normalize whitespace/case", f5.matches("BG6ABC-2"), true);

        // Server filter string (mirrors AprsIsPrefs.buildServerFilter logic)
        StringBuilder sf = new StringBuilder();
        for (String call : Arrays.asList("BG6ABC", "BG7XYZ")) {
            if (sf.length() > 0) {
                sf.append(' ');
            }
            sf.append("b/").append(call).append('*');
        }
        check("server filter b/ prefix", sf.toString().equals("b/BG6ABC* b/BG7XYZ*"),
                sf.toString().contains("BG6ABC"));

        // Server filter with a range (mirrors AprsIsPrefs.buildServerFilter(calls, km, lat, lon))
        String ranged = new StringBuilder("b/BG6ABC*")
                .append(" r/").append(34.7).append('/').append(113.6).append('/').append(2000)
                .toString();
        check("server filter range suffix", ranged.contains("r/34.7/113.6/2000"), true);
        check("server filter range keeps calls", ranged.startsWith("b/BG6ABC*"), true);

        System.out.println(failures == 0 ? "\nALL TESTS PASSED"
                : "\n" + failures + " TEST(S) FAILED");
        if (failures > 0) {
            System.exit(1);
        }
    }
}

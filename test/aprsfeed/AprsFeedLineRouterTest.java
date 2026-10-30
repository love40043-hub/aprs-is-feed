import com.atakmap.plugins.aprsfeed.AprsFeedLineRouter;
import com.atakmap.plugins.aprsfeed.AprsIsClient;
import com.atakmap.plugins.aprsfeed.AprsIsFilter;

import java.util.Arrays;
import java.util.Collections;

/**
 * Standalone tests for the shared TNC2 line router (APRS-IS + Bluetooth TNC).
 * Requires the android.util.Log stub (test/aprsfeed/stub).
 */
public class AprsFeedLineRouterTest {
    private static int failures = 0;

    private static void check(String name, boolean actual, boolean expected) {
        System.out.println((actual == expected ? "PASS " : "FAIL ") + name
                + " (got " + actual + ", want " + expected + ")");
        if (actual != expected) {
            failures++;
        }
    }

    private static final class Rec implements AprsIsClient.Listener {
        int positions = 0;
        String lastCall = "";
        String lastPath = "";

        @Override
        public void onPosition(AprsIsClient.AprsParserPosition pos) {
            positions++;
            lastCall = pos.sourceCall;
            lastPath = pos.path;
        }

        @Override
        public void onStateChanged(boolean connected, String detail) {
        }

        @Override
        public void onLog(String message) {
        }
    }

    public static void main(String[] args) {
        // 1) Non-standard SSID suffix routed verbatim
        Rec r1 = new Rec();
        AprsFeedLineRouter.route("BG6ABC-A>APRS,TCPIP*:!3107.65N/12131.00E-",
                new AprsIsFilter(Collections.emptyList()), r1);
        check("non-standard suffix emitted", r1.positions == 1, true);
        check("raw call kept", "BG6ABC-A".equals(r1.lastCall), true);

        // 2) Base call filter matches every SSID suffix
        Rec r2 = new Rec();
        AprsFeedLineRouter.route("BG6ABC-9>APRS,TCPIP*:!3107.65N/12131.00E-",
                new AprsIsFilter(Arrays.asList("BG6ABC")), r2);
        check("base filter passes suffix -9", r2.positions == 1, true);

        // 3) Unrelated filter rejects
        Rec r3 = new Rec();
        AprsFeedLineRouter.route("BG6ABC-9>APRS,TCPIP*:!3107.65N/12131.00E-",
                new AprsIsFilter(Arrays.asList("BG6XYZ")), r3);
        check("other call rejected", r3.positions == 0, true);

        // 4) Non-position lines do not emit
        Rec r4 = new Rec();
        AprsFeedLineRouter.route("BG6ABC>APRS,TCPIP*::BG6XYZ-1 :hello",
                new AprsIsFilter(Collections.emptyList()), r4);
        check("message line rejected", r4.positions == 0, true);

        // 5) Path segment extracted (DST kept — APFMO lives there)
        Rec r5 = new Rec();
        AprsFeedLineRouter.route("BD6KMQ-15>APFM02,TCPIP*,qAC,T2NANJING:!3107.65N/12131.00E-",
                new AprsIsFilter(Collections.emptyList()), r5);
        check("path extracted", "APFM02,TCPIP*,qAC,T2NANJING".equals(r5.lastPath), true);

        System.out.println("AprsFeedLineRouterTest " + (failures == 0 ? "ALL PASS" : failures + " FAIL"));
        if (failures > 0) {
            System.exit(1);
        }
    }
}

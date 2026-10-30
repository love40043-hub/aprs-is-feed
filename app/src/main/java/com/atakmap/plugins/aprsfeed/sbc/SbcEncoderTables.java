package com.atakmap.plugins.aprsfeed.sbc;

/**
 * Windowing coefficient tables and matrices for the SBC encoder analysis
 * filter.
 *
 * <p>Direct Java port of HTCommander's {@code sbc_encoder_tables.dart}
 * (Apache-2.0, (c) Ylian Saint-Hilaire). The Dart port fixed two C# bugs
 * (missing second window table; spurious second-half term on y3/y7) and now
 * matches libsbc byte-for-byte; this port keeps those fixes.
 */
final class SbcEncoderTables {

    private SbcEncoderTables() {
    }

    /** First-half windowing coefficients for 4 subbands (fixed 2.13). */
    static final int[][] window4 = {
            {0, 358, 4443, -4443, -358, 0, 358, 4443, -4443, -358},
            {49, 946, 8082, -944, 61, 49, 946, 8082, -944, 61},
            {18, 670, 6389, -2544, -100, 18, 670, 6389, -2544, -100},
            {90, 1055, 9235, 201, 128, 90, 1055, 9235, 201, 128},
    };

    /** Second-half windowing coefficients for 4 subbands (fixed 2.13). */
    static final int[][] window4b = {
            {126, 848, 9644, 848, 126, 126, 848, 9644, 848, 126},
            {61, -944, 8082, 946, 49, 61, -944, 8082, 946, 49},
            {128, 201, 9235, 1055, 90, 128, 201, 9235, 1055, 90},
            {-100, -2544, 6389, 670, 18, -100, -2544, 6389, 670, 18},
    };

    /** First-half windowing coefficients for 8 subbands (fixed 2.13). */
    static final int[][] window8 = {
            {0, 185, 2228, -2228, -185, 0, 185, 2228, -2228, -185},
            {27, 480, 4039, -480, 30, 27, 480, 4039, -480, 30},
            {5, 263, 2719, -1743, -115, 5, 263, 2719, -1743, -115},
            {58, 502, 4764, 290, 69, 58, 502, 4764, 290, 69},
            {11, 343, 3197, -1280, -54, 11, 343, 3197, -1280, -54},
            {48, 532, 4612, 96, 65, 48, 532, 4612, 96, 65},
            {18, 418, 3644, -856, -6, 18, 418, 3644, -856, -6},
            {37, 521, 4367, -161, 53, 37, 521, 4367, -161, 53},
    };

    /** Second-half windowing coefficients for 8 subbands (fixed 2.13). */
    static final int[][] window8b = {
            {66, 424, 4815, 424, 66, 66, 424, 4815, 424, 66},
            {30, -480, 4039, 480, 27, 30, -480, 4039, 480, 27},
            {69, 290, 4764, 502, 58, 69, 290, 4764, 502, 58},
            {-115, -1743, 2719, 263, 5, -115, -1743, 2719, 263, 5},
            {65, 96, 4612, 532, 48, 65, 96, 4612, 532, 48},
            {-54, -1280, 3197, 343, 11, -54, -1280, 3197, 343, 11},
            {53, -161, 4367, 521, 37, 53, -161, 4367, 521, 37},
            {-6, -856, 3644, 418, 18, -6, -856, 3644, 418, 18},
    };

    /** Cosine matrix for 8-subband DCT (fixed-point 0.13). */
    static final int[][] cosMatrix8 = {
            {5793, 6811, 7568, 8035, 4551, 3135, 1598, 8192},
            {-5793, -1598, 3135, 6811, -8035, -7568, -4551, 8192},
            {-5793, -8035, -3135, 4551, 1598, 7568, 6811, 8192},
            {5793, -4551, -7568, 1598, 6811, -3135, -8035, 8192},
            {5793, 4551, -7568, -1598, -6811, -3135, 8035, 8192},
            {-5793, 8035, -3135, -4551, -1598, 7568, -6811, 8192},
            {-5793, 1598, 3135, -6811, 8035, -7568, 4551, 8192},
            {5793, -6811, 7568, -8035, -4551, 3135, -1598, 8192},
    };
}

import com.atakmap.plugins.aprsfeed.sbc.SbcDecoder;
import com.atakmap.plugins.aprsfeed.sbc.SbcEncoder;
import com.atakmap.plugins.aprsfeed.sbc.SbcFrame;

/**
 * Standalone round-trip tests for the SBC codec (Java port of HTCommander /
 * libsbc). Feeds 32 kHz mono sine wave through encoder+decoder and checks
 * frame sizes, header layout, CRC and reconstruction SNR.
 */
public class SbcCodecTest {
    private static int failures = 0;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name
                + (detail != null && !detail.isEmpty() ? " (" + detail + ")" : ""));
        if (!ok) {
            failures++;
        }
    }

    public static void main(String[] args) {
        // --- 1) Frame geometry: bitpool 18 -> 44 bytes, bitpool 40 -> 88 bytes
        SbcFrame f18 = SbcFrame.createVoiceFrame(18);
        check("frame18 valid", f18.isValid(), "");
        check("frame18 size 44", f18.getFrameSize() == 44, "got " + f18.getFrameSize());
        check("frame18 bitrate", f18.getBitrate() > 0, "got " + f18.getBitrate());

        SbcFrame f40 = SbcFrame.createVoiceFrame(40);
        check("frame40 valid", f40.isValid(), "");
        check("frame40 size 88", f40.getFrameSize() == 88, "got " + f40.getFrameSize());

        // --- 2) Round-trip: 1 second of 1 kHz sine @ 32 kHz mono, bitpool 40
        int frames = 64;
        int samplesPerFrame = 128; // 16 blocks * 8 subbands
        int total = frames * samplesPerFrame;
        short[] pcm = new short[total];
        for (int i = 0; i < total; i++) {
            double v = Math.sin(2.0 * Math.PI * 1000.0 * i / 32000.0) * 12000.0;
            pcm[i] = (short) v;
        }

        SbcEncoder enc = new SbcEncoder();
        SbcDecoder dec = new SbcDecoder();
        byte[] firstFrame = null;
        short[] out = new short[total];
        int outN = 0;
        boolean allCrc = true;
        for (int f = 0; f < frames; f++) {
            short[] chunk = new short[samplesPerFrame];
            System.arraycopy(pcm, f * samplesPerFrame, chunk, 0, samplesPerFrame);
            byte[] sbc = enc.encode(chunk, null, f40);
            if (sbc == null) {
                allCrc = false;
                check("encode frame " + f, false, "null");
                break;
            }
            if (f == 0) {
                firstFrame = sbc;
            }
            SbcDecoder.Result r = dec.decode(sbc);
            if (!r.success) {
                allCrc = false;
                check("decode frame " + f, false, "CRC/failed");
                break;
            }
            System.arraycopy(r.pcmLeft, 0, out, outN, r.pcmLeft.length);
            outN += r.pcmLeft.length;
        }
        check("all frames round-tripped", allCrc, "");

        // --- 3) Header layout of the first frame (0x9C sync, 32k, 16 blocks,
        //        mono, loudness, 8 subbands, bitpool 40)
        if (firstFrame != null) {
            int b0 = firstFrame[0] & 0xFF;
            int b1 = firstFrame[1] & 0xFF;
            int b2 = firstFrame[2] & 0xFF;
            check("sync byte 0x9C", b0 == 0x9C, String.format("%02X", b0));
            check("freq=32k blocks=16 mono loudness 8sub", b1 == 0x71,
                    String.format("%02X", b1));
            check("bitpool byte", b2 == 40, "got " + b2);
        }

        // --- 4) Probe decoder parses header back
        if (firstFrame != null) {
            SbcFrame probed = dec.probe(firstFrame);
            check("probe ok", probed != null, "");
            if (probed != null) {
                check("probe freq 32k", probed.getFrequency() == SbcFrame.Frequency.freq32K, "");
                check("probe blocks 16", probed.getBlocks() == 16, "got " + probed.getBlocks());
                check("probe subbands 8", probed.getSubbands() == 8, "got " + probed.getSubbands());
                check("probe mono", probed.getMode() == SbcFrame.Mode.mono, "");
                check("probe bitpool 40", probed.getBitpool() == 40, "got " + probed.getBitpool());
            }
        }

        // --- 5) Reconstruction SNR in the steady state. The codec has a small
        //        constant group delay (~9 samples for 8 subbands) and a start-up
        //        transient, so scan delays 0..48 on a late window and require a
        //        small delay plus high SNR.
        if (outN == total) {
            int from = 1024;
            int span = total - from - 48;
            double bestErr = Double.MAX_VALUE;
            int bestD = -1;
            for (int d = 0; d <= 48; d++) {
                double err = 0;
                for (int k = from; k < from + span; k++) {
                    double e = out[d + k] - pcm[k];
                    err += e * e;
                }
                if (err < bestErr) {
                    bestErr = err;
                    bestD = d;
                }
            }
            double sig = 0;
            for (int k = from; k < from + span; k++) {
                sig += (double) pcm[k] * pcm[k];
            }
            double snr = 10.0 * Math.log10(sig / bestErr);
            check("small group delay", bestD <= 16, "bestD " + bestD);
            check("SNR >= 45 dB", snr >= 45.0, String.format("%.1f dB", snr));
        }

        // --- 6) Bitpool 18 (radio default) round-trip sanity
        SbcEncoder enc18 = new SbcEncoder();
        SbcDecoder dec18 = new SbcDecoder();
        int totalErr = 0;
        for (int f = 0; f < 16; f++) {
            short[] chunk = new short[samplesPerFrame];
            System.arraycopy(pcm, f * samplesPerFrame, chunk, 0, samplesPerFrame);
            byte[] sbc = enc18.encode(chunk, null, f18);
            if (sbc == null || !dec18.decode(sbc).success) {
                totalErr++;
            }
        }
        check("bitpool18 round-trip ok", totalErr == 0, "");

        // --- 7) Silence encodes and decodes
        short[] silence = new short[samplesPerFrame];
        byte[] sil = new SbcEncoder().encode(silence, null, f18);
        check("silence encodes", sil != null, "");
        if (sil != null) {
            SbcDecoder.Result rs = new SbcDecoder().decode(sil);
            check("silence decodes", rs.success, "");
            int maxAmp = 0;
            for (short s : rs.pcmLeft) {
                maxAmp = Math.max(maxAmp, Math.abs(s));
            }
            check("silence output ~0", maxAmp <= 1, "max " + maxAmp);
        }

        System.out.println("SbcCodecTest " + (failures == 0 ? "ALL PASS" : failures + " FAIL"));
        if (failures > 0) {
            System.exit(1);
        }
    }
}

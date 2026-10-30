import com.atakmap.plugins.aprsfeed.AudioFrames;

import java.util.ArrayList;
import java.util.List;

/** Round-trip tests for the 0x7E HDLC-style audio framing (HTCommander wire format). */
public class AudioFramesTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name + (detail.isEmpty() ? "" : " (" + detail + ")"));
        }
    }

    private static final class Rec implements AudioFrames.FrameListener {
        final List<Integer> cmds = new ArrayList<>();
        final List<byte[]> payloads = new ArrayList<>();

        @Override
        public void onFrame(int cmd, byte[] payload) {
            cmds.add(cmd);
            payloads.add(payload);
        }
    }

    public static void main(String[] args) {
        // 1) END_AUDIO_FRAME constant matches HTCommander's _endAudioFrame bytes.
        byte[] end = AudioFrames.END_AUDIO_FRAME;
        check("end frame length", end.length == 11, "len " + end.length);
        StringBuilder sb = new StringBuilder();
        for (byte b : end) {
            sb.append(String.format("%02X ", b));
        }
        check("end frame bytes", sb.toString().trim().equals("7E 01 00 01 00 00 00 00 00 00 7E"),
                sb.toString().trim());

        // 2) wrap + parse round trip with escaping of 0x7E / 0x7D.
        byte[] payload = new byte[8];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i + 1);
        }
        payload[1] = 0x7E; // must be escaped
        payload[3] = 0x7D; // must be escaped
        byte[] frame = AudioFrames.wrap(AudioFrames.CMD_AUDIO, payload);
        Rec rec = new Rec();
        AudioFrames.Parser parser = new AudioFrames.Parser();
        parser.feed(frame, frame.length, rec);
        check("wrap+parse count", rec.cmds.size() == 1, "got " + rec.cmds.size());
        if (rec.cmds.size() == 1) {
            check("wrap+parse cmd", rec.cmds.get(0) == AudioFrames.CMD_AUDIO, "");
            byte[] got = rec.payloads.get(0);
            boolean same = got.length == payload.length;
            for (int i = 0; i < payload.length && same; i++) {
                same = payload[i] == got[i];
            }
            check("wrap+parse payload", same, "");
        }

        // 3) END_AUDIO_FRAME parses back as CMD_CONTROL with the exact payload.
        Rec rec2 = new Rec();
        AudioFrames.Parser p2 = new AudioFrames.Parser();
        p2.feed(end, end.length, rec2);
        check("end parse count", rec2.cmds.size() == 1, "got " + rec2.cmds.size());
        if (rec2.cmds.size() == 1) {
            check("end parse cmd", rec2.cmds.get(0) == AudioFrames.CMD_CONTROL, "");
            check("end parse payload", rec2.payloads.get(0).length == 8
                    && rec2.payloads.get(0)[0] == 0x00 && rec2.payloads.get(0)[1] == 0x01, "");
        }

        // 4) Two frames back-to-back in one feed (audio + control) parse separately.
        byte[] audioFrame = AudioFrames.wrap(AudioFrames.CMD_AUDIO, new byte[]{1, 2, 3});
        byte[] both = new byte[audioFrame.length + end.length];
        System.arraycopy(audioFrame, 0, both, 0, audioFrame.length);
        System.arraycopy(end, 0, both, audioFrame.length, end.length);
        Rec rec3 = new Rec();
        AudioFrames.Parser p3 = new AudioFrames.Parser();
        p3.feed(both, both.length, rec3);
        check("concat count", rec3.cmds.size() == 2, "got " + rec3.cmds.size());
        check("concat cmds", rec3.cmds.size() == 2 && rec3.cmds.get(0) == AudioFrames.CMD_AUDIO
                && rec3.cmds.get(1) == AudioFrames.CMD_CONTROL, "");

        // 5) Frame split across multiple feed() calls.
        Rec rec4 = new Rec();
        AudioFrames.Parser p6 = new AudioFrames.Parser();
        byte[] part1 = new byte[4];
        byte[] part2 = new byte[audioFrame.length - 4];
        System.arraycopy(audioFrame, 0, part1, 0, 4);
        System.arraycopy(audioFrame, 4, part2, 0, part2.length);
        p6.feed(part1, part1.length, rec4);
        check("split partial no frame", rec4.cmds.isEmpty(), "");
        p6.feed(part2, part2.length, rec4);
        check("split complete", rec4.cmds.size() == 1 && rec4.cmds.get(0) == AudioFrames.CMD_AUDIO
                && rec4.payloads.get(0).length == 3 && rec4.payloads.get(0)[0] == 1, "");

        // 6) Resync after garbage bytes.
        Rec rec5 = new Rec();
        AudioFrames.Parser p7 = new AudioFrames.Parser();
        byte[] garbage = new byte[]{0x00, 0x11, 0x22};
        byte[] mixed = new byte[garbage.length + audioFrame.length];
        System.arraycopy(garbage, 0, mixed, 0, garbage.length);
        System.arraycopy(audioFrame, 0, mixed, garbage.length, audioFrame.length);
        p7.feed(mixed, mixed.length, rec5);
        check("resync frame", rec5.cmds.size() == 1 && rec5.cmds.get(0) == AudioFrames.CMD_AUDIO, "");

        System.out.println("AudioFramesTest " + (failed == 0 ? "ALL PASS" : failed + " FAIL"));
        System.exit(failed == 0 ? 0 : 1);
    }
}

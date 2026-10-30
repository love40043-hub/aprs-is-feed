package com.atakmap.plugins.aprsfeed;

import java.io.ByteArrayOutputStream;

/**
 * HDLC-style framing used by the VR-N76 audio channel (mirrors HTCommander's
 * {@code _escapeBytes} / {@code _unescapeBytes}): frames are
 * {@code 0x7E <cmd> <payload> 0x7E} and every {@code 0x7D}/{@code 0x7E} inside
 * the payload is escaped as {@code 0x7D <byte ^ 0x20>}.
 *
 * <p>Cmd values observed on the radio: {@code 0x00} = audio data (one or more
 * concatenated SBC frames), {@code 0x01} = control frame (e.g. stop transmit).</p>
 */
public final class AudioFrames {

    /** Audio-data frame command. */
    public static final int CMD_AUDIO = 0x00;
    /** Control-frame command. */
    public static final int CMD_CONTROL = 0x01;

    private static final byte FLAG = 0x7E;
    private static final byte ESC = 0x7D;

    /**
     * Stop-transmit control frame, byte-for-byte identical to HTCommander's
     * {@code _endAudioFrame} (written to the audio channel to stop the TX).
     */
    public static final byte[] END_AUDIO_FRAME = {
            0x7E, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x7E};

    private AudioFrames() {
    }

    /** Wrap a payload into a framed packet (with escaping). */
    public static byte[] wrap(int cmd, byte[] payload) {
        return wrap(cmd, payload, 0, payload == null ? 0 : payload.length);
    }

    /** Wrap a slice of {@code payload} into a framed packet. */
    public static byte[] wrap(int cmd, byte[] payload, int off, int len) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + 8);
        out.write(FLAG);
        out.write(cmd);
        if (payload != null) {
            for (int i = off; i < off + len; i++) {
                byte b = payload[i];
                if (b == FLAG || b == ESC) {
                    out.write(ESC);
                    out.write(b ^ 0x20);
                } else {
                    out.write(b);
                }
            }
        }
        out.write(FLAG);
        return out.toByteArray();
    }

    /** Callback for complete frames produced by {@link Parser}. */
    public interface FrameListener {
        void onFrame(int cmd, byte[] payload);
    }

    /**
     * Incremental stream parser for the framed audio channel. Feed it raw
     * bytes from the Bluetooth socket; complete frames are delivered via
     * {@link FrameListener}.
     */
    public static final class Parser {

        private final ByteArrayOutputStream payload = new ByteArrayOutputStream(256);
        private boolean inFrame = false;
        private boolean escaped = false;
        private boolean nextIsCmd = true;
        private int cmd = -1;

        /** Reset all parser state (e.g. after a reconnect). */
        public void reset() {
            inFrame = false;
            escaped = false;
            nextIsCmd = true;
            cmd = -1;
            payload.reset();
        }

        /** Feed {@code n} bytes from {@code data}. */
        public void feed(byte[] data, int n, FrameListener listener) {
            for (int i = 0; i < n; i++) {
                byte b = data[i];
                if (escaped) {
                    payload.write(b ^ 0x20);
                    escaped = false;
                    continue;
                }
                if (b == ESC) {
                    escaped = true;
                    continue;
                }
                if (b == FLAG) {
                    if (inFrame) {
                        byte[] p = payload.toByteArray();
                        int c = cmd;
                        inFrame = false;
                        nextIsCmd = true;
                        cmd = -1;
                        payload.reset();
                        if (listener != null) {
                            listener.onFrame(c, p);
                        }
                    } else {
                        inFrame = true;
                        nextIsCmd = true;
                        cmd = -1;
                        payload.reset();
                    }
                    continue;
                }
                if (nextIsCmd) {
                    cmd = b & 0xFF;
                    nextIsCmd = false;
                } else {
                    payload.write(b);
                }
            }
        }
    }
}

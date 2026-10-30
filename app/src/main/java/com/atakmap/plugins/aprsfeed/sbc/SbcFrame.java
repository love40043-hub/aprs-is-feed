package com.atakmap.plugins.aprsfeed.sbc;

/**
 * SBC frame configuration and parameters.
 *
 * <p>Direct Java port of HTCommander's {@code sbc_frame.dart} /
 * {@code sbc_enums.dart} (Apache-2.0, (c) Ylian Saint-Hilaire).
 */
public final class SbcFrame {

    /** SBC sampling frequencies. */
    public enum Frequency {
        freq16K, freq32K, freq44K1, freq48K;

        public int getFrequencyHz() {
            switch (this) {
                case freq16K:
                    return 16000;
                case freq32K:
                    return 32000;
                case freq44K1:
                    return 44100;
                case freq48K:
                default:
                    return 48000;
            }
        }
    }

    /** SBC channel modes. */
    public enum Mode {
        mono, dualChannel, stereo, jointStereo
    }

    /** SBC bit allocation method. */
    public enum BitAllocation {
        loudness, snr
    }

    public static final int maxSubbands = 8;
    public static final int maxBlocks = 16;
    public static final int maxSamples = maxBlocks * maxSubbands;
    public static final int headerSize = 4;

    boolean isMsbc = false;
    Frequency frequency = Frequency.freq16K;
    Mode mode = Mode.mono;
    BitAllocation allocationMethod = BitAllocation.loudness;
    int blocks = 0;
    int subbands = 0;
    int bitpool = 0;

    /** Get the algorithmic codec delay in samples (encoding + decoding). */
    public int getDelay() {
        return 10 * subbands;
    }

    /** Check if the frame configuration is valid. */
    public boolean isValid() {
        if (blocks < 4 || blocks > 16 || (!isMsbc && blocks % 4 != 0)) {
            return false;
        }
        if (subbands != 4 && subbands != 8) {
            return false;
        }

        boolean twoChannels = mode != Mode.mono;
        boolean dualMode = mode == Mode.dualChannel;
        boolean jointMode = mode == Mode.jointStereo;
        boolean stereoMode = jointMode || mode == Mode.stereo;

        int maxBits = ((16 * subbands * blocks) << (twoChannels ? 1 : 0))
                - (headerSize * 8)
                - ((4 * subbands) << (twoChannels ? 1 : 0))
                - (jointMode ? subbands : 0);

        int maxBitpool = Math.min(
                maxBits / (blocks << (dualMode ? 1 : 0)),
                (16 << (stereoMode ? 1 : 0)) * subbands);

        return bitpool <= maxBitpool;
    }

    /** Get the frame size in bytes. */
    public int getFrameSize() {
        if (!isValid()) {
            return 0;
        }
        boolean twoChannels = mode != Mode.mono;
        boolean dualMode = mode == Mode.dualChannel;
        boolean jointMode = mode == Mode.jointStereo;

        int nbits = ((4 * subbands) << (twoChannels ? 1 : 0))
                + ((blocks * bitpool) << (dualMode ? 1 : 0))
                + (jointMode ? subbands : 0);

        return headerSize + ((nbits + 7) >> 3);
    }

    /** Get the bitrate in bits per second. */
    public int getBitrate() {
        if (!isValid()) {
            return 0;
        }
        int nsamples = blocks * subbands;
        int nbits = 8 * getFrameSize();
        return (nbits * frequency.getFrequencyHz()) / nsamples;
    }

    // --- Public accessors (fields stay package-private for encoder/decoder) ---

    public boolean isMsbc() {
        return isMsbc;
    }

    public Frequency getFrequency() {
        return frequency;
    }

    public Mode getMode() {
        return mode;
    }

    public BitAllocation getAllocationMethod() {
        return allocationMethod;
    }

    public int getBlocks() {
        return blocks;
    }

    public int getSubbands() {
        return subbands;
    }

    public int getBitpool() {
        return bitpool;
    }

    /** Standard frame config matching the radio's 32 kHz / mono stream. */
    public static SbcFrame createVoiceFrame(int bitpool) {
        SbcFrame f = new SbcFrame();
        f.isMsbc = false;
        f.mode = Mode.mono;
        f.frequency = Frequency.freq32K;
        f.allocationMethod = BitAllocation.loudness;
        f.subbands = 8;
        f.blocks = 16;
        f.bitpool = bitpool;
        return f;
    }
}

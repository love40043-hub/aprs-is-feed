package com.atakmap.plugins.aprsfeed.sbc;

/**
 * SBC audio decoder - converts SBC frames to PCM samples.
 *
 * <p>Direct Java port of HTCommander's {@code sbc_decoder.dart}
 * (Apache-2.0, (c) Ylian Saint-Hilaire). Dart's {@code >>} on a negative
 * shift amount means "shift left", so this port normalises the shift before
 * applying it; dequantization and the DCT sums use {@code long} to match the
 * Dart original's 64-bit arithmetic.
 */
public final class SbcDecoder {

    /** Result of an SBC decode operation. */
    public static final class Result {
        public final boolean success;
        public final short[] pcmLeft;
        public final short[] pcmRight; // null for mono
        public final SbcFrame frame;

        Result(boolean success, short[] pcmLeft, short[] pcmRight, SbcFrame frame) {
            this.success = success;
            this.pcmLeft = pcmLeft;
            this.pcmRight = pcmRight;
            this.frame = frame;
        }
    }

    private final DecoderState[] channelStates = {
            new DecoderState(), new DecoderState()
    };

    public SbcDecoder() {
        reset();
    }

    public void reset() {
        channelStates[0].reset();
        channelStates[1].reset();
    }

    /** Probe SBC data and extract frame parameters without full decoding. */
    public SbcFrame probe(byte[] data) {
        if (data == null || data.length < SbcFrame.headerSize) {
            return null;
        }
        SbcBitStream bits = new SbcBitStream(data, SbcFrame.headerSize, true);
        SbcFrame frame = new SbcFrame();
        if (decodeHeader(bits, frame) == null) {
            return null;
        }
        return bits.hasError() ? null : frame;
    }

    /** Decode an SBC frame to PCM samples. */
    public Result decode(byte[] sbcData) {
        SbcFrame frame = new SbcFrame();
        Result failure = new Result(false, new short[0], null, frame);

        if (sbcData == null || sbcData.length < SbcFrame.headerSize) {
            return failure;
        }

        SbcBitStream headerBits = new SbcBitStream(sbcData, SbcFrame.headerSize, true);
        Integer crc = decodeHeader(headerBits, frame);
        if (crc == null || headerBits.hasError()) {
            return failure;
        }

        int frameSize = frame.getFrameSize();
        if (sbcData.length < frameSize) {
            return failure;
        }

        int computedCrc = SbcTables.computeCrc(frame, sbcData, sbcData.length);
        if (computedCrc != crc) {
            return failure;
        }

        SbcBitStream dataBits = new SbcBitStream(sbcData, frameSize, true);
        dataBits.getBits(SbcFrame.headerSize * 8); // Skip header

        short[][] sbSamples = new short[2][SbcFrame.maxSamples];
        int[] sbScale = new int[2];

        decodeFrameData(dataBits, frame, sbSamples, sbScale);
        if (dataBits.hasError()) {
            return failure;
        }

        int numBlocks = frame.blocks;
        int numSubbands = frame.subbands;
        int samplesPerChannel = numBlocks * numSubbands;

        short[] pcmLeft = new short[samplesPerChannel];
        synthesize(channelStates[0], numBlocks, numSubbands,
                sbSamples[0], sbScale[0], pcmLeft, 1);

        short[] pcmRight = null;
        if (frame.mode != SbcFrame.Mode.mono) {
            pcmRight = new short[samplesPerChannel];
            synthesize(channelStates[1], numBlocks, numSubbands,
                    sbSamples[1], sbScale[1], pcmRight, 1);
        }

        return new Result(true, pcmLeft, pcmRight, frame);
    }

    /** Decode the frame header into [frame]. Returns the CRC, or null if invalid. */
    private Integer decodeHeader(SbcBitStream bits, SbcFrame frame) {
        int syncword = bits.getBits(8);
        frame.isMsbc = (syncword == 0xad);

        if (frame.isMsbc) {
            bits.getBits(16); // reserved
            SbcFrame msbc = SbcFrame.createVoiceFrame(26);
            msbc.isMsbc = true;
            msbc.blocks = 15;
            frame.frequency = msbc.frequency;
            frame.mode = msbc.mode;
            frame.allocationMethod = msbc.allocationMethod;
            frame.blocks = msbc.blocks;
            frame.subbands = msbc.subbands;
            frame.bitpool = msbc.bitpool;
        } else if (syncword == 0x9c) {
            int freq = bits.getBits(2);
            frame.frequency = SbcFrame.Frequency.values()[freq];

            int blocks = bits.getBits(2);
            frame.blocks = (1 + blocks) << 2;

            int mode = bits.getBits(2);
            frame.mode = SbcFrame.Mode.values()[mode];

            int bam = bits.getBits(1);
            frame.allocationMethod = SbcFrame.BitAllocation.values()[bam];

            int subbands = bits.getBits(1);
            frame.subbands = (1 + subbands) << 2;

            frame.bitpool = bits.getBits(8);
        } else {
            return null;
        }

        int crc = bits.getBits(8);
        return frame.isValid() ? crc : null;
    }

    private void decodeFrameData(
            SbcBitStream bits, SbcFrame frame, short[][] sbSamples, int[] sbScale) {
        int nchannels = frame.mode != SbcFrame.Mode.mono ? 2 : 1;
        int nsubbands = frame.subbands;

        // Decode joint stereo mask
        int mjoint = 0;
        if (frame.mode == SbcFrame.Mode.jointStereo) {
            int v = bits.getBits(nsubbands);
            if (nsubbands == 4) {
                mjoint = ((v & 0x02) << 1)
                        | ((v & 0x04) >> 1)
                        | ((v & 0x08) >> 3);
            } else {
                mjoint = ((v & 0x02) << 5)
                        | ((v & 0x04) << 3)
                        | ((v & 0x08) << 1)
                        | ((v & 0x10) >> 1)
                        | ((v & 0x20) >> 3)
                        | ((v & 0x40) >> 5)
                        | ((v & 0x80) >> 7);
            }
        }

        // Decode scale factors
        int[][] scaleFactors = new int[2][SbcFrame.maxSubbands];
        for (int ch = 0; ch < nchannels; ch++) {
            for (int sb = 0; sb < nsubbands; sb++) {
                scaleFactors[ch][sb] = bits.getBits(4);
            }
        }

        // Compute bit allocation
        int[][] nbits = new int[2][SbcFrame.maxSubbands];
        computeBitAllocation(frame, scaleFactors, nbits);
        if (frame.mode == SbcFrame.Mode.dualChannel) {
            computeBitAllocation(frame, scaleFactors[1], nbits[1]);
        }

        // Compute scale for output samples
        for (int ch = 0; ch < nchannels; ch++) {
            int maxScf = 0;
            for (int sb = 0; sb < nsubbands; sb++) {
                int scf = scaleFactors[ch][sb] + ((mjoint >> sb) & 1);
                if (scf > maxScf) {
                    maxScf = scf;
                }
            }
            sbScale[ch] = (15 - maxScf) - (17 - 16);
        }

        if (frame.mode == SbcFrame.Mode.jointStereo) {
            int minScale = Math.min(sbScale[0], sbScale[1]);
            sbScale[0] = sbScale[1] = minScale;
        }

        // Decode samples
        for (int blk = 0; blk < frame.blocks; blk++) {
            for (int ch = 0; ch < nchannels; ch++) {
                for (int sb = 0; sb < nsubbands; sb++) {
                    int nbit = nbits[ch][sb];
                    int scf = scaleFactors[ch][sb];
                    int idx = blk * nsubbands + sb;

                    if (nbit == 0) {
                        sbSamples[ch][idx] = 0;
                        continue;
                    }

                    int sample = bits.getBits(nbit);
                    long scaled = ((sample << 1) | 1) * (long) SbcTables.rangeScale[nbit - 1];
                    int shift = 28 - ((scf + 1) + sbScale[ch]);
                    long v = scaled - (1L << 28);
                    if (shift >= 0) {
                        v >>= shift;
                    } else {
                        v <<= -shift;
                    }
                    sbSamples[ch][idx] = SbcTables.saturate16((int) v);
                }
            }
        }

        // Uncouple joint stereo
        for (int sb = 0; sb < nsubbands; sb++) {
            if (((mjoint >> sb) & 1) == 0) {
                continue;
            }
            for (int blk = 0; blk < frame.blocks; blk++) {
                int idx = blk * nsubbands + sb;
                int s0 = sbSamples[0][idx];
                int s1 = sbSamples[1][idx];
                sbSamples[0][idx] = (short) (s0 + s1);
                sbSamples[1][idx] = (short) (s0 - s1);
            }
        }

        // Skip padding
        int paddingBits = 8 - (bits.bitPosition() % 8);
        if (paddingBits < 8) {
            bits.getBits(paddingBits);
        }
    }

    private void computeBitAllocation(
            SbcFrame frame, int[][] scaleFactors, int[][] nbits) {
        int[] loudnessOffset = frame.subbands == 4
                ? SbcTables.loudnessOffset4[frame.frequency.ordinal()]
                : SbcTables.loudnessOffset8[frame.frequency.ordinal()];

        boolean stereoMode = frame.mode == SbcFrame.Mode.stereo
                || frame.mode == SbcFrame.Mode.jointStereo;
        int nsubbands = frame.subbands;
        int nchannels = stereoMode ? 2 : 1;

        int[][] bitneeds = new int[2][SbcFrame.maxSubbands];
        int maxBitneed = 0;

        for (int ch = 0; ch < nchannels; ch++) {
            for (int sb = 0; sb < nsubbands; sb++) {
                int scf = scaleFactors[ch][sb];
                int bitneed;

                if (frame.allocationMethod == SbcFrame.BitAllocation.loudness) {
                    bitneed = scf != 0 ? scf - loudnessOffset[sb] : -5;
                    bitneed >>= (bitneed > 0) ? 1 : 0;
                } else {
                    bitneed = scf;
                }

                if (bitneed > maxBitneed) {
                    maxBitneed = bitneed;
                }
                bitneeds[ch][sb] = bitneed;
            }
        }

        // Bit distribution
        int bitpool = frame.bitpool;
        int bitcount = 0;
        int bitslice = maxBitneed + 1;

        for (int bc = 0; bc < bitpool;) {
            int bs = bitslice--;
            bitcount = bc;
            if (bitcount == bitpool) {
                break;
            }
            for (int ch = 0; ch < nchannels; ch++) {
                for (int sb = 0; sb < nsubbands; sb++) {
                    int bn = bitneeds[ch][sb];
                    bc += ((bn >= bs && bn < bs + 15) ? 1 : 0) + (bn == bs ? 1 : 0);
                }
            }
        }

        // Assign bits
        for (int ch = 0; ch < nchannels; ch++) {
            for (int sb = 0; sb < nsubbands; sb++) {
                int nbit = bitneeds[ch][sb] - bitslice;
                nbits[ch][sb] = nbit < 2 ? 0 : (nbit > 16 ? 16 : nbit);
            }
        }

        // Allocate remaining bits
        for (int sb = 0; sb < nsubbands && bitcount < bitpool; sb++) {
            for (int ch = 0; ch < nchannels && bitcount < bitpool; ch++) {
                int n = (nbits[ch][sb] > 0 && nbits[ch][sb] < 16)
                        ? 1
                        : (bitneeds[ch][sb] == bitslice + 1 && bitpool > bitcount + 1)
                        ? 2
                        : 0;
                nbits[ch][sb] += n;
                bitcount += n;
            }
        }

        for (int sb = 0; sb < nsubbands && bitcount < bitpool; sb++) {
            for (int ch = 0; ch < nchannels && bitcount < bitpool; ch++) {
                int n = nbits[ch][sb] < 16 ? 1 : 0;
                nbits[ch][sb] += n;
                bitcount += n;
            }
        }
    }

    /** Single-channel convenience wrapper for {@link #computeBitAllocation}. */
    private void computeBitAllocation(
            SbcFrame frame, int[] scaleFactors, int[] nbits) {
        int[][] wrapped = new int[2][SbcFrame.maxSubbands];
        wrapped[0] = scaleFactors;
        int[][] out = new int[2][SbcFrame.maxSubbands];
        computeBitAllocation(frame, wrapped, out);
        System.arraycopy(out[0], 0, nbits, 0, nbits.length);
    }

    private void synthesize(
            DecoderState state, int nblocks, int nsubbands,
            short[] input, int scale, short[] output, int pitch) {
        for (int blk = 0; blk < nblocks; blk++) {
            int inOffset = blk * nsubbands;
            int outOffset = blk * nsubbands * pitch;
            if (nsubbands == 4) {
                synthesize4(state, input, inOffset, scale, output, outOffset, pitch);
            } else {
                synthesize8(state, input, inOffset, scale, output, outOffset, pitch);
            }
        }
    }

    private void synthesize4(
            DecoderState state, short[] input, int inOffset, int scale,
            short[] output, int outOffset, int pitch) {
        int dctIdx = state.index != 0 ? 10 - state.index : 0;
        int odd = dctIdx & 1;

        dct4(input, inOffset, scale, state.v[odd], state.v[1 - odd], dctIdx);
        applyWindow4(state.v[odd], state.index, output, outOffset, pitch);

        state.index = state.index < 9 ? state.index + 1 : 0;
    }

    private void synthesize8(
            DecoderState state, short[] input, int inOffset, int scale,
            short[] output, int outOffset, int pitch) {
        int dctIdx = state.index != 0 ? 10 - state.index : 0;
        int odd = dctIdx & 1;

        dct8(input, inOffset, scale, state.v[odd], state.v[1 - odd], dctIdx);
        applyWindow8(state.v[odd], state.index, output, outOffset, pitch);

        state.index = state.index < 9 ? state.index + 1 : 0;
    }

    private void dct4(
            short[] input, int offset, int scale,
            short[][] out0, short[][] out1, int idx) {
        int[] cos8 = SbcTables.cos8;

        int s03 = (input[offset + 0] + input[offset + 3]) >> 1;
        int d03 = (input[offset + 0] - input[offset + 3]) >> 1;
        int s12 = (input[offset + 1] + input[offset + 2]) >> 1;
        int d12 = (input[offset + 1] - input[offset + 2]) >> 1;

        long a0 = (long) (s03 - s12) * cos8[2];
        long b1 = -(long) (s03 + s12) << 13;
        long a1 = (long) d03 * cos8[3] - (long) d12 * cos8[1];
        long b0 = -(long) d03 * cos8[1] - (long) d12 * cos8[3];

        int shr = 12 + scale;
        a0 = (a0 + (1L << (shr - 1))) >> shr;
        b0 = (b0 + (1L << (shr - 1))) >> shr;
        a1 = (a1 + (1L << (shr - 1))) >> shr;
        b1 = (b1 + (1L << (shr - 1))) >> shr;

        out0[0][idx] = SbcTables.saturate16((int) a0);
        out0[3][idx] = SbcTables.saturate16((int) -a1);
        out0[1][idx] = SbcTables.saturate16((int) a1);
        out0[2][idx] = 0;

        out1[0][idx] = SbcTables.saturate16((int) -a0);
        out1[3][idx] = SbcTables.saturate16((int) b0);
        out1[1][idx] = SbcTables.saturate16((int) b0);
        out1[2][idx] = SbcTables.saturate16((int) b1);
    }

    private void dct8(
            short[] input, int offset, int scale,
            short[][] out0, short[][] out1, int idx) {
        int[] cos16 = SbcTables.cos16;

        int s07 = (input[offset + 0] + input[offset + 7]) >> 1;
        int d07 = (input[offset + 0] - input[offset + 7]) >> 1;
        int s16 = (input[offset + 1] + input[offset + 6]) >> 1;
        int d16 = (input[offset + 1] - input[offset + 6]) >> 1;
        int s25 = (input[offset + 2] + input[offset + 5]) >> 1;
        int d25 = (input[offset + 2] - input[offset + 5]) >> 1;
        int s34 = (input[offset + 3] + input[offset + 4]) >> 1;
        int d34 = (input[offset + 3] - input[offset + 4]) >> 1;

        long a0 = (long) ((s07 + s34) - (s25 + s16)) * cos16[4];
        long b3 = (-(long) (s07 + s34) - (long) (s25 + s16)) << 13;
        long a2 = (long) (s07 - s34) * cos16[6] + (long) (s25 - s16) * cos16[2];
        long b1 = (long) (s34 - s07) * cos16[2] + (long) (s25 - s16) * cos16[6];
        long a1 = (long) d07 * cos16[5] - (long) d16 * cos16[1]
                + (long) d25 * cos16[7] + (long) d34 * cos16[3];
        long b2 = -(long) d07 * cos16[1] - (long) d16 * cos16[3]
                - (long) d25 * cos16[5] - (long) d34 * cos16[7];
        long a3 = (long) d07 * cos16[7] - (long) d16 * cos16[5]
                + (long) d25 * cos16[3] - (long) d34 * cos16[1];
        long b0 = -(long) d07 * cos16[3] + (long) d16 * cos16[7]
                + (long) d25 * cos16[1] + (long) d34 * cos16[5];

        int shr = 12 + scale;
        a0 = (a0 + (1L << (shr - 1))) >> shr;
        b0 = (b0 + (1L << (shr - 1))) >> shr;
        a1 = (a1 + (1L << (shr - 1))) >> shr;
        b1 = (b1 + (1L << (shr - 1))) >> shr;
        a2 = (a2 + (1L << (shr - 1))) >> shr;
        b2 = (b2 + (1L << (shr - 1))) >> shr;
        a3 = (a3 + (1L << (shr - 1))) >> shr;
        b3 = (b3 + (1L << (shr - 1))) >> shr;

        out0[0][idx] = SbcTables.saturate16((int) a0);
        out0[7][idx] = SbcTables.saturate16((int) -a1);
        out0[1][idx] = SbcTables.saturate16((int) a1);
        out0[6][idx] = SbcTables.saturate16((int) -a2);
        out0[2][idx] = SbcTables.saturate16((int) a2);
        out0[5][idx] = SbcTables.saturate16((int) -a3);
        out0[3][idx] = SbcTables.saturate16((int) a3);
        out0[4][idx] = 0;

        out1[0][idx] = SbcTables.saturate16((int) -a0);
        out1[7][idx] = SbcTables.saturate16((int) b0);
        out1[1][idx] = SbcTables.saturate16((int) b0);
        out1[6][idx] = SbcTables.saturate16((int) b1);
        out1[2][idx] = SbcTables.saturate16((int) b1);
        out1[5][idx] = SbcTables.saturate16((int) b2);
        out1[3][idx] = SbcTables.saturate16((int) b2);
        out1[4][idx] = SbcTables.saturate16((int) b3);
    }

    private void applyWindow4(
            short[][] input, int index, short[] output, int offset, int pitch) {
        int[][] window = SbcDecoderTables.window4;
        for (int i = 0; i < 4; i++) {
            long s = 0;
            for (int j = 0; j < 10; j++) {
                s += (long) input[i][j] * window[i][index + j];
            }
            output[offset + i * pitch] = SbcTables.saturate16((int) ((s + (1 << 12)) >> 13));
        }
    }

    private void applyWindow8(
            short[][] input, int index, short[] output, int offset, int pitch) {
        int[][] window = SbcDecoderTables.window8;
        for (int i = 0; i < 8; i++) {
            long s = 0;
            for (int j = 0; j < 10; j++) {
                s += (long) input[i][j] * window[i][index + j];
            }
            output[offset + i * pitch] = SbcTables.saturate16((int) ((s + (1 << 12)) >> 13));
        }
    }

    private static final class DecoderState {
        int index = 0;
        final short[][][] v = new short[2][SbcFrame.maxSubbands][10];

        DecoderState() {
            reset();
        }

        void reset() {
            index = 0;
            for (int odd = 0; odd < 2; odd++) {
                for (int sb = 0; sb < SbcFrame.maxSubbands; sb++) {
                    java.util.Arrays.fill(v[odd][sb], (short) 0);
                }
            }
        }
    }
}

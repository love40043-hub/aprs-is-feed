package com.atakmap.plugins.aprsfeed.sbc;

/**
 * SBC audio encoder - converts PCM samples to SBC frames.
 *
 * <p>Direct Java port of HTCommander's {@code sbc_encoder.dart}
 * (Apache-2.0, (c) Ylian Saint-Hilaire), which itself is a fixed port of
 * libsbc. Multiplications that accumulate filterbank sums use {@code long}
 * to preserve the Dart original's 64-bit arithmetic semantics.
 */
public final class SbcEncoder {

    private final EncoderState[] channelStates = {
            new EncoderState(), new EncoderState()
    };

    public SbcEncoder() {
        reset();
    }

    public void reset() {
        channelStates[0].reset();
        channelStates[1].reset();
    }

    /**
     * Encode PCM samples to an SBC frame.
     *
     * @param pcmLeft  input PCM samples (mono: all samples here)
     * @param pcmRight right-channel samples for non-mono, else null
     * @param frame    frame configuration
     * @return encoded SBC frame data, or null on error
     */
    public byte[] encode(short[] pcmLeft, short[] pcmRight, SbcFrame frame) {
        if (pcmLeft == null || frame == null) {
            return null;
        }
        if (!frame.isValid()) {
            return null;
        }

        int frameSize = frame.getFrameSize();
        int samplesPerChannel = frame.blocks * frame.subbands;
        if (pcmLeft.length < samplesPerChannel) {
            return null;
        }
        if (frame.mode != SbcFrame.Mode.mono
                && (pcmRight == null || pcmRight.length < samplesPerChannel)) {
            return null;
        }

        short[][] sbSamples = new short[2][SbcFrame.maxSamples];
        analyze(channelStates[0], frame, pcmLeft, 1, sbSamples[0]);
        if (frame.mode != SbcFrame.Mode.mono && pcmRight != null) {
            analyze(channelStates[1], frame, pcmRight, 1, sbSamples[1]);
        }

        byte[] output = new byte[frameSize];

        SbcBitStream dataBits = new SbcBitStream(output, frameSize, false);
        dataBits.putBits(0, SbcFrame.headerSize * 8); // reserve header
        encodeFrameData(dataBits, frame, sbSamples);
        dataBits.flush();
        if (dataBits.hasError()) {
            return null;
        }

        SbcBitStream headerBits = new SbcBitStream(output, SbcFrame.headerSize, false);
        encodeHeader(headerBits, frame);
        headerBits.flush();
        if (headerBits.hasError()) {
            return null;
        }

        int crc = SbcTables.computeCrc(frame, output, frameSize);
        if (crc < 0) {
            return null;
        }
        output[3] = (byte) crc;

        return output;
    }

    private void encodeHeader(SbcBitStream bits, SbcFrame frame) {
        bits.putBits(frame.isMsbc ? 0xad : 0x9c, 8);

        if (!frame.isMsbc) {
            bits.putBits(frame.frequency.ordinal(), 2);
            bits.putBits((frame.blocks >> 2) - 1, 2);
            bits.putBits(frame.mode.ordinal(), 2);
            bits.putBits(frame.allocationMethod.ordinal(), 1);
            bits.putBits((frame.subbands >> 2) - 1, 1);
            bits.putBits(frame.bitpool, 8);
        } else {
            bits.putBits(0, 16); // reserved
        }

        bits.putBits(0, 8); // CRC placeholder
    }

    private void encodeFrameData(SbcBitStream bits, SbcFrame frame, short[][] sbSamples) {
        int nchannels = frame.mode != SbcFrame.Mode.mono ? 2 : 1;
        int nsubbands = frame.subbands;

        int[][] scaleFactors = new int[2][SbcFrame.maxSubbands];
        int mjoint = 0;

        if (frame.mode == SbcFrame.Mode.jointStereo) {
            mjoint = computeScaleFactorsJointStereo(frame, sbSamples, scaleFactors);
        } else {
            computeScaleFactors(frame, sbSamples, scaleFactors);
        }

        if (frame.mode == SbcFrame.Mode.dualChannel) {
            computeScaleFactors(frame, sbSamples[1], scaleFactors[1]);
        }

        // Write joint stereo mask
        if (frame.mode == SbcFrame.Mode.jointStereo) {
            if (nsubbands == 4) {
                int v = ((mjoint & 0x01) << 3)
                        | ((mjoint & 0x02) << 1)
                        | ((mjoint & 0x04) >> 1);
                bits.putBits(v, 4);
            } else {
                int v = ((mjoint & 0x01) << 7)
                        | ((mjoint & 0x02) << 5)
                        | ((mjoint & 0x04) << 3)
                        | ((mjoint & 0x08) << 1)
                        | ((mjoint & 0x10) >> 1)
                        | ((mjoint & 0x20) >> 3)
                        | ((mjoint & 0x40) >> 5);
                bits.putBits(v, 8);
            }
        }

        // Write scale factors
        for (int ch = 0; ch < nchannels; ch++) {
            for (int sb = 0; sb < nsubbands; sb++) {
                bits.putBits(scaleFactors[ch][sb], 4);
            }
        }

        // Compute bit allocation
        int[][] nbits = new int[2][SbcFrame.maxSubbands];
        computeBitAllocation(frame, scaleFactors, nbits);
        if (frame.mode == SbcFrame.Mode.dualChannel) {
            computeBitAllocation(frame, scaleFactors[1], nbits[1]);
        }

        // Apply joint stereo coupling
        for (int sb = 0; sb < nsubbands; sb++) {
            if (((mjoint >> sb) & 1) == 0) {
                continue;
            }
            for (int blk = 0; blk < frame.blocks; blk++) {
                int idx = blk * nsubbands + sb;
                int s0 = sbSamples[0][idx];
                int s1 = sbSamples[1][idx];
                sbSamples[0][idx] = (short) ((s0 + s1) >> 1);
                sbSamples[1][idx] = (short) ((s0 - s1) >> 1);
            }
        }

        // Quantize and write samples
        for (int blk = 0; blk < frame.blocks; blk++) {
            for (int ch = 0; ch < nchannels; ch++) {
                for (int sb = 0; sb < nsubbands; sb++) {
                    int nbit = nbits[ch][sb];
                    if (nbit == 0) {
                        continue;
                    }
                    int scf = scaleFactors[ch][sb];
                    int idx = blk * nsubbands + sb;
                    int sample = sbSamples[ch][idx];
                    int range = (1 << nbit) - 1;
                    int quantized = (int) (((((long) sample * range) >> (scf + 1)) + range) >> 1);
                    bits.putBits(quantized, nbit);
                }
            }
        }

        // Write padding
        int paddingBits = 8 - (bits.bitPosition() % 8);
        if (paddingBits < 8) {
            bits.putBits(0, paddingBits);
        }
    }

    private int computeScaleFactorsJointStereo(
            SbcFrame frame, short[][] sbSamples, int[][] scaleFactors) {
        int mjoint = 0;

        for (int sb = 0; sb < frame.subbands; sb++) {
            int m0 = 0, m1 = 0, mj0 = 0, mj1 = 0;

            for (int blk = 0; blk < frame.blocks; blk++) {
                int idx = blk * frame.subbands + sb;
                int s0 = sbSamples[0][idx];
                int s1 = sbSamples[1][idx];
                m0 |= Math.abs(s0);
                m1 |= Math.abs(s1);
                int sum = s0 + s1;
                int diff = s0 - s1;
                mj0 |= Math.abs(sum);
                mj1 |= Math.abs(diff);
            }

            int scf0 = m0 != 0 ? 31 - Integer.numberOfLeadingZeros(m0) : 0;
            int scf1 = m1 != 0 ? 31 - Integer.numberOfLeadingZeros(m1) : 0;
            int js0 = mj0 != 0 ? 31 - Integer.numberOfLeadingZeros(mj0) : 0;
            int js1 = mj1 != 0 ? 31 - Integer.numberOfLeadingZeros(mj1) : 0;

            if (sb < frame.subbands - 1 && js0 + js1 < scf0 + scf1) {
                mjoint |= 1 << sb;
                scf0 = js0;
                scf1 = js1;
            }

            scaleFactors[0][sb] = scf0;
            scaleFactors[1][sb] = scf1;
        }

        return mjoint;
    }

    private void computeScaleFactors(
            SbcFrame frame, short[][] sbSamples, int[][] scaleFactors) {
        int nchannels = frame.mode != SbcFrame.Mode.mono ? 2 : 1;
        for (int ch = 0; ch < nchannels; ch++) {
            for (int sb = 0; sb < frame.subbands; sb++) {
                int m = 0;
                for (int blk = 0; blk < frame.blocks; blk++) {
                    int idx = blk * frame.subbands + sb;
                    m |= Math.abs(sbSamples[ch][idx]);
                }
                scaleFactors[ch][sb] = m != 0 ? 31 - Integer.numberOfLeadingZeros(m) : 0;
            }
        }
    }

    /** Single-channel scale factors (dual-channel mode; channel data in [in]). */
    private void computeScaleFactors(
            SbcFrame frame, short[] sbSamples, int[] scaleFactors) {
        for (int sb = 0; sb < frame.subbands; sb++) {
            int m = 0;
            for (int blk = 0; blk < frame.blocks; blk++) {
                m |= Math.abs(sbSamples[blk * frame.subbands + sb]);
            }
            scaleFactors[sb] = m != 0 ? 31 - Integer.numberOfLeadingZeros(m) : 0;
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

    private void analyze(
            EncoderState state, SbcFrame frame, short[] input, int pitch, short[] output) {
        for (int blk = 0; blk < frame.blocks; blk++) {
            int inOffset = blk * frame.subbands * pitch;
            int outOffset = blk * frame.subbands;
            if (frame.subbands == 4) {
                analyze4(state, input, inOffset, pitch, output, outOffset);
            } else {
                analyze8(state, input, inOffset, pitch, output, outOffset);
            }
        }
    }

    private void analyze4(
            EncoderState state, short[] input, int inOffset, int pitch,
            short[] output, int outOffset) {
        int[][] window = SbcEncoderTables.window4;
        int[][] window1 = SbcEncoderTables.window4b;
        int[] cos8 = SbcTables.cos8;

        int idx = state.index >> 1;
        int odd = state.index & 1;
        int inIdx = idx != 0 ? 5 - idx : 0;

        state.x[odd][0][inIdx] = inOffset + 3 * pitch < input.length ? input[inOffset + 3 * pitch] : 0;
        state.x[odd][1][inIdx] = inOffset + 1 * pitch < input.length ? input[inOffset + 1 * pitch] : 0;
        state.x[odd][2][inIdx] = inOffset + 2 * pitch < input.length ? input[inOffset + 2 * pitch] : 0;
        state.x[odd][3][inIdx] = inOffset + 0 * pitch < input.length ? input[inOffset + 0 * pitch] : 0;

        long y0 = 0, y1 = 0, y3 = 0;
        for (int j = 0; j < 5; j++) {
            y0 += (long) state.x[odd][0][j] * window[0][idx + j];
            y1 += (long) state.x[odd][2][j] * window[2][idx + j]
                    + (long) state.x[odd][3][j] * window[3][idx + j];
            y3 += (long) state.x[odd][1][j] * window[1][idx + j];
        }

        y0 += state.y[0];
        state.y[0] = 0;
        for (int j = 0; j < 5; j++) {
            state.y[0] += (long) state.x[odd][0][j] * window1[0][idx + j];
        }

        long y2 = state.y[1];
        state.y[1] = 0;
        for (int j = 0; j < 5; j++) {
            state.y[1] += (long) state.x[odd][2][j] * window1[2][idx + j]
                    - (long) state.x[odd][3][j] * window1[3][idx + j];
        }

        int y0s = SbcTables.saturate16((int) ((y0 + (1 << 14)) >> 15));
        int y1s = SbcTables.saturate16((int) ((y1 + (1 << 14)) >> 15));
        int y2s = SbcTables.saturate16((int) ((y2 + (1 << 14)) >> 15));
        int y3s = SbcTables.saturate16((int) ((y3 + (1 << 14)) >> 15));

        state.index = state.index < 9 ? state.index + 1 : 0;

        long s0 = (long) y0s * cos8[2] + (long) y1s * cos8[1] + (long) y2s * cos8[3] + (y3s << 13);
        long s1 = -(long) y0s * cos8[2] + (long) y1s * cos8[3] - (long) y2s * cos8[1] + (y3s << 13);
        long s2 = -(long) y0s * cos8[2] - (long) y1s * cos8[3] + (long) y2s * cos8[1] + (y3s << 13);
        long s3 = (long) y0s * cos8[2] - (long) y1s * cos8[1] - (long) y2s * cos8[3] + (y3s << 13);

        output[outOffset + 0] = SbcTables.saturate16((int) ((s0 + (1 << 12)) >> 13));
        output[outOffset + 1] = SbcTables.saturate16((int) ((s1 + (1 << 12)) >> 13));
        output[outOffset + 2] = SbcTables.saturate16((int) ((s2 + (1 << 12)) >> 13));
        output[outOffset + 3] = SbcTables.saturate16((int) ((s3 + (1 << 12)) >> 13));
    }

    private void analyze8(
            EncoderState state, short[] input, int inOffset, int pitch,
            short[] output, int outOffset) {
        int[][] window = SbcEncoderTables.window8;
        int[][] window1 = SbcEncoderTables.window8b;
        int[][] cosmat = SbcEncoderTables.cosMatrix8;

        int idx = state.index >> 1;
        int odd = state.index & 1;
        int inIdx = idx != 0 ? 5 - idx : 0;

        state.x[odd][0][inIdx] = inOffset + 7 * pitch < input.length ? input[inOffset + 7 * pitch] : 0;
        state.x[odd][1][inIdx] = inOffset + 3 * pitch < input.length ? input[inOffset + 3 * pitch] : 0;
        state.x[odd][2][inIdx] = inOffset + 6 * pitch < input.length ? input[inOffset + 6 * pitch] : 0;
        state.x[odd][3][inIdx] = inOffset + 0 * pitch < input.length ? input[inOffset + 0 * pitch] : 0;
        state.x[odd][4][inIdx] = inOffset + 5 * pitch < input.length ? input[inOffset + 5 * pitch] : 0;
        state.x[odd][5][inIdx] = inOffset + 1 * pitch < input.length ? input[inOffset + 1 * pitch] : 0;
        state.x[odd][6][inIdx] = inOffset + 4 * pitch < input.length ? input[inOffset + 4 * pitch] : 0;
        state.x[odd][7][inIdx] = inOffset + 2 * pitch < input.length ? input[inOffset + 2 * pitch] : 0;

        long[] yTemp = new long[8];
        for (int i = 0; i < 8; i++) {
            long t = 0;
            for (int j = 0; j < 5; j++) {
                t += (long) state.x[odd][i][j] * window[i][idx + j];
            }
            yTemp[i] = t;
        }

        long y0 = yTemp[0] + state.y[0];
        long y1 = yTemp[2] + yTemp[3];
        long y2 = yTemp[4] + yTemp[5];
        long y3 = yTemp[6] + yTemp[7];
        long y4 = state.y[1];
        long y5 = state.y[2];
        long y6 = state.y[3];
        long y7 = yTemp[1];

        state.y[0] = state.y[1] = state.y[2] = state.y[3] = 0;
        for (int j = 0; j < 5; j++) {
            state.y[0] += (long) state.x[odd][0][j] * window1[0][idx + j];
            state.y[1] += (long) state.x[odd][2][j] * window1[2][idx + j]
                    - (long) state.x[odd][3][j] * window1[3][idx + j];
            state.y[2] += (long) state.x[odd][4][j] * window1[4][idx + j]
                    - (long) state.x[odd][5][j] * window1[5][idx + j];
            state.y[3] += (long) state.x[odd][6][j] * window1[6][idx + j]
                    - (long) state.x[odd][7][j] * window1[7][idx + j];
        }

        int[] ys = new int[8];
        ys[0] = SbcTables.saturate16((int) ((y0 + (1 << 14)) >> 15));
        ys[1] = SbcTables.saturate16((int) ((y1 + (1 << 14)) >> 15));
        ys[2] = SbcTables.saturate16((int) ((y2 + (1 << 14)) >> 15));
        ys[3] = SbcTables.saturate16((int) ((y3 + (1 << 14)) >> 15));
        ys[4] = SbcTables.saturate16((int) ((y4 + (1 << 14)) >> 15));
        ys[5] = SbcTables.saturate16((int) ((y5 + (1 << 14)) >> 15));
        ys[6] = SbcTables.saturate16((int) ((y6 + (1 << 14)) >> 15));
        ys[7] = SbcTables.saturate16((int) ((y7 + (1 << 14)) >> 15));

        state.index = state.index < 9 ? state.index + 1 : 0;

        for (int i = 0; i < 8; i++) {
            long s = 0;
            for (int j = 0; j < 8; j++) {
                s += (long) ys[j] * cosmat[i][j];
            }
            output[outOffset + i] = SbcTables.saturate16((int) ((s + (1 << 12)) >> 13));
        }
    }

    private static final class EncoderState {
        int index = 0;
        final short[][][] x = new short[2][SbcFrame.maxSubbands][5];
        final long[] y = new long[4];

        EncoderState() {
            reset();
        }

        void reset() {
            index = 0;
            for (int odd = 0; odd < 2; odd++) {
                for (int sb = 0; sb < SbcFrame.maxSubbands; sb++) {
                    java.util.Arrays.fill(x[odd][sb], (short) 0);
                }
            }
            java.util.Arrays.fill(y, 0L);
        }
    }
}

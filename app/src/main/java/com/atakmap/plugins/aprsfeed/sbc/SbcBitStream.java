package com.atakmap.plugins.aprsfeed.sbc;

/**
 * Bitstream reader/writer for SBC encoding and decoding.
 *
 * <p>Direct Java port of HTCommander's {@code sbc_bit_stream.dart}
 * (Apache-2.0, (c) Ylian Saint-Hilaire). Internally uses a 32-bit window kept
 * in a {@code long} so that every shift/mask behaves exactly like the Dart
 * original (64-bit ints masked to 32 bits), avoiding Java's modulo-32 shift
 * traps for negative / 32-bit shifts.
 */
final class SbcBitStream {
    private final byte[] data;
    private final int maxBytes;
    private final boolean isReader;

    private int bytePos;
    private long acc;       // 32-bit window, always masked to 0xFFFFFFFFL
    private int bitsInAcc;
    private boolean error;

    SbcBitStream(byte[] data, int size, boolean isReader) {
        this.data = data;
        this.maxBytes = size;
        this.isReader = isReader;
        this.bytePos = 0;
        this.acc = 0;
        this.bitsInAcc = 0;
        this.error = false;
    }

    boolean hasError() {
        return error;
    }

    private static long mask(int n) {
        return n >= 32 ? 0xFFFFFFFFL : (1L << n) - 1;
    }

    /** Current logical bit position in the stream. */
    int bitPosition() {
        return isReader
                ? (bytePos * 8) - bitsInAcc
                : (bytePos * 8) + bitsInAcc;
    }

    /** Read bits from the stream (1-32 bits). */
    int getBits(int numBits) {
        if (numBits == 0) {
            return 0;
        }
        if (numBits < 0 || numBits > 32) {
            error = true;
            return 0;
        }

        // Refill accumulator if needed
        while (bitsInAcc < numBits && bytePos < maxBytes) {
            acc = ((acc << 8) | (data[bytePos++] & 0xFFL)) & 0xFFFFFFFFL;
            bitsInAcc += 8;
        }

        // Not enough data - return what we have padded with zeros
        if (bitsInAcc < numBits) {
            long result = acc << (numBits - bitsInAcc);
            bitsInAcc = 0;
            acc = 0;
            error = true;
            return (int) (result & mask(numBits));
        }

        bitsInAcc -= numBits;
        int value = (int) ((acc >> bitsInAcc) & mask(numBits));
        acc &= mask(bitsInAcc);
        return value;
    }

    /** Read bits and verify they match expected value. */
    void getFixedBits(int numBits, int expectedValue) {
        int value = getBits(numBits);
        if (value != expectedValue) {
            error = true;
        }
    }

    /** Write bits to the stream (0-32 bits). */
    void putBits(int value, int numBits) {
        if (numBits == 0) {
            return;
        }
        if (numBits < 0 || numBits > 32) {
            error = true;
            return;
        }

        long v = value & 0xFFFFFFFFL;
        v &= mask(numBits);

        acc = ((acc << numBits) | v) & 0xFFFFFFFFL;
        bitsInAcc += numBits;

        // Flush full bytes
        while (bitsInAcc >= 8) {
            if (bytePos >= maxBytes) {
                error = true;
                return;
            }
            bitsInAcc -= 8;
            data[bytePos++] = (byte) ((acc >> bitsInAcc) & 0xFFL);
            acc &= mask(bitsInAcc);
        }
    }

    /** Flush any remaining bits in the accumulator to the output. */
    void flush() {
        if (bitsInAcc > 0) {
            if (bytePos >= maxBytes) {
                error = true;
                return;
            }
            data[bytePos++] = (byte) ((acc << (8 - bitsInAcc)) & 0xFFL);
            bitsInAcc = 0;
            acc = 0;
        }
    }
}

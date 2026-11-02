package android.media;

/** Stub for compile-check only. */
public class AudioTrack {
    public static final int MODE_STREAM = 1;

    public AudioTrack(int streamType, int sampleRateInHz, int channelConfig,
                      int audioFormat, int bufferSizeInBytes, int mode) {
    }

    public static int getMinBufferSize(int sampleRateInHz, int channelConfig,
                                       int audioFormat) {
        return 8192;
    }

    public void play() {
    }

    public int write(byte[] audioData, int offsetInBytes, int sizeInBytes) {
        return sizeInBytes;
    }

    public int write(short[] audioData, int offsetInShorts, int sizeInShorts) {
        return sizeInShorts;
    }

    public void pause() {
    }

    public void flush() {
    }

    public void stop() {
    }

    public void release() {
    }
}

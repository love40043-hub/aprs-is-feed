package android.media;

/** Stub for compile-check only. */
public class AudioRecord {
    public static final int RECORDSTATE_RECORDING = 3;
    public static final int STATE_INITIALIZED = 1;

    public AudioRecord(int audioSource, int sampleRateInHz, int channelConfig,
                       int audioFormat, int bufferSizeInBytes) {
    }

    public static int getMinBufferSize(int sampleRateInHz, int channelConfig,
                                       int audioFormat) {
        return 4096;
    }

    public int getRecordingState() {
        return RECORDSTATE_RECORDING;
    }

    public int getState() {
        return STATE_INITIALIZED;
    }

    public void startRecording() {
    }

    public int read(byte[] audioData, int offsetInBytes, int sizeInBytes) {
        return sizeInBytes;
    }

    public int read(short[] audioData, int offsetInShorts, int sizeInShorts) {
        return sizeInShorts;
    }

    public void stop() {
    }

    public void release() {
    }
}

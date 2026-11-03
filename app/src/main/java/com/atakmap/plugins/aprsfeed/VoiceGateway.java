package com.atakmap.plugins.aprsfeed;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Log;

import com.atakmap.plugins.aprsfeed.sbc.SbcDecoder;
import com.atakmap.plugins.aprsfeed.sbc.SbcEncoder;
import com.atakmap.plugins.aprsfeed.sbc.SbcFrame;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Voice gateway for the VR-N76 over the Bluetooth audio channel.
 *
 * <p><b>Transmit</b> (PTT held): the phone microphone is captured at 32 kHz
 * mono 16-bit, each 128-sample block is SBC-encoded (blocks=16, subbands=8,
 * mono, loudness, bitpool=40) and written to the audio channel as an
 * {@link AudioFrames#CMD_AUDIO} frame; the radio keys up automatically while
 * audio frames arrive. Releasing PTT writes the
 * {@link AudioFrames#END_AUDIO_FRAME} stop-transmit control frame.</p>
 *
 * <p><b>Receive</b>: SBC frames inside incoming audio packets are split by
 * sync byte + header probe (same rules as HTCommander's
 * {@code _decodeSbcFrame}) and played through the phone speaker via
 * {@link AudioTrack}.</p>
 *
 * <p>If the device does not support a 32 kHz capture stream, capture falls
 * back to 44.1 kHz with a linear resampler (441→320 output samples).</p>
 */
public final class VoiceGateway {

    private static final String TAG = "APRSFeed.Voice";

    private static final int SAMPLE_RATE = 32000;
    private static final int FALLBACK_RATE = 44100;
    private static final int BLOCK = 128;               // samples per SBC frame
    private static final int BITPOOL = 40;
    /** Pacing guard: never let the encoder get more than this ahead of real time. */
    private static final long MAX_TX_LEAD_MS = 500L;

    /** Log sink; called from worker threads. */
    public interface LogSink {
        void log(String line);
    }

    private final BluetoothAudioClient client;
    private final LogSink logSink;
    private final SbcEncoder encoder = new SbcEncoder();
    private final SbcDecoder decoder = new SbcDecoder();
    private final AtomicBoolean transmitting = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile AudioRecord mic;
    private volatile int micRate = SAMPLE_RATE;
    private volatile AudioTrack speaker;
    private volatile Thread txThread;
    private volatile boolean speakerBroken;
    private volatile long txBytesSent;
    private volatile long txStartRealtimeMs;
    /** PTT 按下/松开回调：发射会触发 N76 固件刷新 HT 状态，借此立即重查信道。 */
    private volatile Runnable pttActivityListener;

    public VoiceGateway(BluetoothAudioClient client, LogSink logSink) {
        this.client = client;
        this.logSink = logSink;
    }

    /** 注册 PTT 活动回调（PTT 按下/松开后触发，供信道读取器立即重查）。 */
    public void setPttActivityListener(Runnable r) {
        this.pttActivityListener = r;
    }

    /** True while a voice PTT transmission is in progress (shared transmitter
     *  with the digipeater — the digi must not key up at the same time). */
    public boolean isTransmitting() {
        return transmitting.get();
    }

    private void firePttActivity() {
        Runnable r = pttActivityListener;
        if (r != null) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
    }

    /** Start the receive path (AudioTrack). The audio client is managed by the
     *  caller; this only prepares the phone-side playback sink. */
    public synchronized void start() {
        if (running.get()) {
            return;
        }
        running.set(true);
        speaker = createAudioTrack();
        speakerBroken = false;
    }

    /** Stop the receive path and any active transmission. */
    public synchronized void stop() {
        running.set(false);
        releaseDevices();
        AudioTrack t = speaker;
        speaker = null;
        if (t != null) {
            try {
                t.stop();
                t.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** Handle a framed packet from the audio channel. */
    public void onAudioFrame(int cmd, byte[] payload) {
        if (cmd == AudioFrames.CMD_AUDIO) {
            decodeAndPlay(payload);
        } else if (cmd == AudioFrames.CMD_CONTROL) {
            log("收到电台控制帧 (cmd 0x01)");
        }
    }

    /** PTT pressed: start transmitting (radio keys while audio flows). */
    public void press() {
        if (transmitting.getAndSet(true)) {
            return;
        }
        if (!running.get() || !client.isConnected()) {
            transmitting.set(false);
            log("PTT: 音频通道未连接，无法发射");
            return;
        }
        if (mic == null) {
            mic = createMic();
            if (mic == null) {
                transmitting.set(false);
                log("PTT: 无法打开麦克风（无录音权限？）");
                return;
            }
        }
        log("PTT 按下 · 开始发射");
        txBytesSent = 0;
        txStartRealtimeMs = System.currentTimeMillis();
        txThread = new Thread(this::txLoop, "APRSFeed-TX");
        txThread.setDaemon(true);
        txThread.start();
        firePttActivity();
    }

    /** PTT released: send the stop-transmit control frame. */
    public void release() {
        if (!transmitting.getAndSet(false)) {
            return;
        }
        log("PTT 松开 · 停止发射");
        Thread t = txThread;
        if (t != null) {
            t.interrupt();
            txThread = null;
        }
        client.send(AudioFrames.END_AUDIO_FRAME);
        AudioRecord m = mic;
        if (m != null && m.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
            m.stop();
        }
        firePttActivity();
    }

    // ------------------------------------------------------------------
    // Transmit path
    // ------------------------------------------------------------------

    private void txLoop() {
        AudioRecord m = mic;
        if (m == null) {
            return;
        }
        short[] buf = new short[BLOCK * 2];
        short[] block = new short[BLOCK];
        int fill = 0;
        short[] src441 = new short[441];
        int srcFill = 0;
        short[] res32 = new short[320];
        try {
            m.startRecording();
        } catch (Exception e) {
            log("PTT: 录音启动失败: " + e.getMessage());
            transmitting.set(false);
            return;
        }
        SbcFrame frame = SbcFrame.createVoiceFrame(BITPOOL);
        try {
            while (transmitting.get() && running.get()) {
                int n = m.read(buf, 0, buf.length);
                if (n <= 0) {
                    continue;
                }
                if (micRate == FALLBACK_RATE) {
                    for (int i = 0; i < n; i++) {
                        src441[srcFill++] = buf[i];
                        if (srcFill == 441) {
                            resample441to320(src441, res32);
                            srcFill = 0;
                            for (int j = 0; j < 320; j++) {
                                block[fill++] = res32[j];
                                if (fill == BLOCK) {
                                    sendBlock(block, frame);
                                    fill = 0;
                                }
                            }
                        }
                    }
                } else {
                    for (int i = 0; i < n; i++) {
                        block[fill++] = buf[i];
                        if (fill == BLOCK) {
                            sendBlock(block, frame);
                            fill = 0;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "tx loop error: " + e.getMessage());
        } finally {
            if (m.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                try {
                    m.stop();
                } catch (Exception ignored) {
                }
            }
            transmitting.set(false);
        }
    }

    private void sendBlock(short[] block, SbcFrame frame) {
        byte[] sbc = encoder.encode(block, null, frame);
        client.send(AudioFrames.wrap(AudioFrames.CMD_AUDIO, sbc));
        txBytesSent += sbc.length;
        pace();
    }

    /** Linear resampler 44100 → 32000 (441 input samples → 320 output). */
    private void resample441to320(short[] in, short[] out) {
        for (int o = 0; o < 320; o++) {
            double pos = o * 441.0 / 320.0;
            int i0 = (int) pos;
            int i1 = i0 + 1 < 441 ? i0 + 1 : i0;
            double frac = pos - i0;
            out[o] = (short) (in[i0] * (1.0 - frac) + in[i1] * frac);
        }
    }

    /** Keep the encoder from outrunning real time (BT buffering is finite). */
    private void pace() {
        long realMs = System.currentTimeMillis() - txStartRealtimeMs;
        // 256 PCM bytes per SBC frame @ 32 kHz mono 16-bit = 4 ms of audio per frame.
        long audioMs = txBytesSent * 4L / 88L; // rough: 88 bytes SBC ≈ 4 ms audio
        long lead = audioMs - realMs;
        if (lead > MAX_TX_LEAD_MS) {
            try {
                Thread.sleep(lead - MAX_TX_LEAD_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ------------------------------------------------------------------
    // Receive path
    // ------------------------------------------------------------------

    private void decodeAndPlay(byte[] payload) {
        AudioTrack t = speaker;
        if (t == null || payload == null || payload.length < 4) {
            return;
        }
        int offset = 0;
        int remaining = payload.length;
        while (remaining > 0) {
            int sync = payload[offset] & 0xFF;
            if (sync != 0x9C && sync != 0xAD) {
                break;
            }
            if (remaining < 4) {
                break;
            }
            byte[] header = new byte[4];
            System.arraycopy(payload, offset, header, 0, 4);
            SbcFrame probed = decoder.probe(header);
            if (probed == null) {
                break;
            }
            int frameSize = probed.getFrameSize();
            if (frameSize <= 0 || frameSize > remaining) {
                break;
            }
            byte[] sbc = new byte[frameSize];
            System.arraycopy(payload, offset, sbc, 0, frameSize);
            SbcDecoder.Result r = decoder.decode(sbc);
            if (!r.success || r.frame.getFrameSize() != frameSize) {
                break;
            }
            writePcm(r.pcmLeft);
            offset += frameSize;
            remaining -= frameSize;
        }
    }

    private void writePcm(short[] pcm) {
        AudioTrack t = speaker;
        if (t == null || speakerBroken) {
            return;
        }
        try {
            t.write(pcm, 0, pcm.length);
        } catch (Exception e) {
            Log.w(TAG, "AudioTrack write failed: " + e.getMessage());
            speakerBroken = true;
        }
    }

    // ------------------------------------------------------------------
    // Audio device setup
    // ------------------------------------------------------------------

    private AudioRecord createMic() {
        int buf = Math.max(4096, AudioRecord.getMinBufferSize(
                micRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    micRate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, buf);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec = null;
            }
        } catch (Exception e) {
            rec = null;
        }
        if (rec == null && micRate == SAMPLE_RATE) {
            // Fall back to 44.1 kHz + resampler.
            micRate = FALLBACK_RATE;
            log("32k 麦克风不可用，回退 44.1k + 重采样");
            return createMic();
        }
        return rec;
    }

    private AudioTrack createAudioTrack() {
        int buf = Math.max(8192, AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT));
        try {
            AudioTrack t = new AudioTrack(android.media.AudioManager.STREAM_MUSIC,
                    SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, buf, AudioTrack.MODE_STREAM);
            t.play();
            return t;
        } catch (Exception e) {
            Log.w(TAG, "AudioTrack init failed: " + e.getMessage());
            return null;
        }
    }

    private void log(String line) {
        if (logSink != null) {
            logSink.log(line);
        }
    }

    private void releaseDevices() {
        Thread t = txThread;
        if (t != null) {
            t.interrupt();
            txThread = null;
        }
        AudioRecord m = mic;
        mic = null;
        if (m != null) {
            try {
                m.release();
            } catch (Exception ignored) {
            }
        }
    }
}

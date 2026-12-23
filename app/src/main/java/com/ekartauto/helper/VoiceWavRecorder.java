package com.ekartauto.helper;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Lightweight 16kHz 16-bit mono PCM -> WAV recorder using Android AudioRecord.
 */
public class VoiceWavRecorder {
    public static final int SAMPLE_RATE = 16000;
    private AudioRecord recorder;
    private Thread recordThread;
    private volatile boolean recording = false;
    private ByteArrayOutputStream pcmBuffer;

    public interface LevelCallback {
        void onLevel(int peakPercent);
    }

    public boolean isRecording() {
        return recording;
    }

    public synchronized boolean start(LevelCallback levelCb) {
        if (recording) return true;
        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) minBuf = 4096;
        int bufSize = Math.max(minBuf * 2, 8192);

        try {
            recorder = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
            );
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                recorder.release();
                recorder = new AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize
                );
            }
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                recorder.release();
                recorder = null;
                return false;
            }
            pcmBuffer = new ByteArrayOutputStream();
            recording = true;
            recorder.startRecording();

            final int readBufSize = bufSize;
            recordThread = new Thread(() -> {
                byte[] buf = new byte[readBufSize];
                while (recording && recorder != null) {
                    int n = recorder.read(buf, 0, buf.length);
                    if (n > 0) {
                        pcmBuffer.write(buf, 0, n);
                        if (levelCb != null) {
                            int peak = 0;
                            for (int i = 0; i + 1 < n; i += 2) {
                                int sample = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
                                int abs = Math.abs(sample);
                                if (abs > peak) peak = abs;
                            }
                            levelCb.onLevel(Math.min(100, (peak * 100) / 18000));
                        }
                    }
                }
            });
            recordThread.start();
            return true;
        } catch (SecurityException se) {
            cleanup();
            return false;
        } catch (Exception e) {
            cleanup();
            return false;
        }
    }

    public synchronized byte[] stopAndBuildWav() {
        if (!recording) return new byte[0];
        recording = false;
        try {
            if (recorder != null) {
                recorder.stop();
            }
        } catch (Exception ignored) {}
        if (recordThread != null) {
            try {
                recordThread.join(500L);
            } catch (InterruptedException ignored) {}
        }
        byte[] pcm = pcmBuffer != null ? pcmBuffer.toByteArray() : new byte[0];
        cleanup();
        if (pcm.length < 3200) {
            return new byte[0];
        }
        return wrapWav(pcm, SAMPLE_RATE, (short) 1, (short) 16);
    }

    public synchronized void cancel() {
        recording = false;
        cleanup();
    }

    private void cleanup() {
        if (recorder != null) {
            try {
                recorder.release();
            } catch (Exception ignored) {}
            recorder = null;
        }
        recordThread = null;
    }

    private static byte[] wrapWav(byte[] pcm, int sampleRate, short channels, short bitsPerSample) {
        int byteRate = sampleRate * channels * bitsPerSample / 8;
        short blockAlign = (short) (channels * bitsPerSample / 8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(44 + pcm.length);
        try {
            out.write("RIFF".getBytes("US-ASCII"));
            out.write(intLE(36 + pcm.length));
            out.write("WAVE".getBytes("US-ASCII"));
            out.write("fmt ".getBytes("US-ASCII"));
            out.write(intLE(16));
            out.write(shortLE((short) 1));
            out.write(shortLE(channels));
            out.write(intLE(sampleRate));
            out.write(intLE(byteRate));
            out.write(shortLE(blockAlign));
            out.write(shortLE(bitsPerSample));
            out.write("data".getBytes("US-ASCII"));
            out.write(intLE(pcm.length));
            out.write(pcm);
        } catch (IOException ignored) {}
        return out.toByteArray();
    }

    private static byte[] intLE(int v) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
    }

    private static byte[] shortLE(short v) {
        return ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v).array();
    }
}

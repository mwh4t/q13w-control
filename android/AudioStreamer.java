package local.q13w.control;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Process;
import android.util.Log;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

// captures app playback pcm via AudioPlaybackCapture and streams udp to mini 3
final class AudioStreamer {
    private static final String TAG = "Q13WControlAudio";
    private static final int SAMPLE_RATE = 48000;
    private static final int HEADER_SIZE = 16;
    private static final int PCM_CHUNK = 1920; // 10 ms stereo s16_le
    private static final int SILENCE_THRESHOLD = 12;
    private static final long SILENCE_HOLD_MS = 2500L;
    private static final int FLAG_STOP = 1;

    private final ControlPrefs prefs;
    private volatile MediaProjection projection;
    private volatile Thread worker;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean capturing = new AtomicBoolean(false);
    private final AtomicBoolean streaming = new AtomicBoolean(false);
    private final AtomicLong packetsSent = new AtomicLong(0);
    private final AtomicInteger lastPeak = new AtomicInteger(0);
    private volatile String lastError = "";

    AudioStreamer(ControlPrefs prefs) {
        this.prefs = prefs;
    }

    boolean hasProjection() {
        return projection != null;
    }

    boolean isCapturing() {
        return capturing.get();
    }

    boolean isStreaming() {
        return streaming.get();
    }

    long getPacketsSent() {
        return packetsSent.get();
    }

    int getLastPeak() {
        return lastPeak.get();
    }

    String getLastError() {
        return lastError;
    }

    synchronized void start(MediaProjection mp) {
        stop();
        if (mp == null) return;
        this.projection = mp;
        running.set(true);
        lastError = "";
        Thread t = new Thread(this::loop, "q13w-audio-tx");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    synchronized void stop() {
        running.set(false);
        streaming.set(false);
        capturing.set(false);
        Thread t = worker;
        worker = null;
        if (t != null) {
            t.interrupt();
            try { t.join(500L); } catch (InterruptedException ignored) {}
        }
        MediaProjection mp = projection;
        projection = null;
        if (mp != null) {
            try { mp.stop(); } catch (Throwable ignored) {}
        }
        sendStopPacket();
    }

    private void sendStopPacket() {
        try {
            byte[] tag = authTag();
            if (tag == null) return;
            byte[] pkt = new byte[HEADER_SIZE];
            writeHeader(pkt, tag, 0, 0, FLAG_STOP);
            InetAddress dst = InetAddress.getByName(prefs.getRxHost());
            try (DatagramSocket s = new DatagramSocket()) {
                s.send(new DatagramPacket(pkt, pkt.length, dst, prefs.getRxPort()));
            }
        } catch (Throwable ignored) {}
    }

    private byte[] authTag() {
        try {
            String tok = prefs.getToken();
            if (tok == null || tok.isEmpty()) return null;
            byte[] sum = MessageDigest.getInstance("SHA-256").digest(tok.getBytes(StandardCharsets.UTF_8));
            return new byte[]{sum[0], sum[1], sum[2], sum[3]};
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeHeader(byte[] buf, byte[] tag, int seq, int gain, int flags) {
        buf[0] = 'Q'; buf[1] = '1'; buf[2] = '3'; buf[3] = 'A';
        buf[4] = tag[0]; buf[5] = tag[1]; buf[6] = tag[2]; buf[7] = tag[3];
        buf[8] = (byte) ((seq >> 24) & 0xff);
        buf[9] = (byte) ((seq >> 16) & 0xff);
        buf[10] = (byte) ((seq >> 8) & 0xff);
        buf[11] = (byte) (seq & 0xff);
        buf[12] = (byte) ((gain >> 8) & 0xff);
        buf[13] = (byte) (gain & 0xff);
        buf[14] = (byte) ((flags >> 8) & 0xff);
        buf[15] = (byte) (flags & 0xff);
    }

    private void loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioRecord record = null;
        DatagramSocket sock = null;
        try {
            byte[] tag = authTag();
            if (tag == null) {
                lastError = "empty token";
                return;
            }
            MediaProjection mp = projection;
            if (mp == null) return;

            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(mp)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build();

            AudioFormat fmt = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();

            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf, PCM_CHUNK * 4);

            record = new AudioRecord.Builder()
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(bufSize)
                .setAudioPlaybackCaptureConfig(cfg)
                .build();

            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                lastError = "AudioRecord init failed";
                Log.e(TAG, lastError);
                return;
            }

            sock = new DatagramSocket();
            sock.setTrafficClass(0xb8); // ef dscp for wifi wmm voice/video queue
            byte[] pkt = new byte[HEADER_SIZE + PCM_CHUNK];
            byte[] stopPkt = new byte[HEADER_SIZE];
            String cachedHost = "";
            InetAddress dst = null;
            int seq = 1;
            long lastSoundMs = 0L;
            boolean wasActive = false;

            record.startRecording();
            capturing.set(true);
            Log.i(TAG, "AudioPlaybackCapture started -> " + prefs.getRxHost() + ":" + prefs.getRxPort());

            while (running.get() && !Thread.currentThread().isInterrupted()) {
                int read = record.read(pkt, HEADER_SIZE, PCM_CHUNK, AudioRecord.READ_BLOCKING);
                if (read <= 0) {
                    continue;
                }
                int peak = 0;
                for (int i = HEADER_SIZE; i + 1 < HEADER_SIZE + read; i += 2) {
                    int s = (short) ((pkt[i] & 0xff) | (pkt[i + 1] << 8));
                    int a = s < 0 ? -s : s;
                    if (a > peak) peak = a;
                }
                lastPeak.set(peak);

                long now = System.currentTimeMillis();
                if (peak > SILENCE_THRESHOLD) {
                    lastSoundMs = now;
                }
                boolean active = (now - lastSoundMs) <= SILENCE_HOLD_MS;

                String h = prefs.getRxHost();
                if (dst == null || !h.equals(cachedHost)) {
                    cachedHost = h;
                    dst = InetAddress.getByName(h);
                }
                int port = prefs.getRxPort();

                if (active) {
                    streaming.set(true);
                    wasActive = true;
                    writeHeader(pkt, tag, seq++, prefs.getAliceVolume(), 0);
                    sock.send(new DatagramPacket(pkt, HEADER_SIZE + read, dst, port));
                    packetsSent.incrementAndGet();
                } else if (wasActive) {
                    wasActive = false;
                    streaming.set(false);
                    writeHeader(stopPkt, tag, seq++, 0, FLAG_STOP);
                    sock.send(new DatagramPacket(stopPkt, HEADER_SIZE, dst, port));
                }
            }
        } catch (Throwable t) {
            if (running.get()) {
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                Log.e(TAG, "AudioStreamer error: " + lastError, t);
            }
        } finally {
            capturing.set(false);
            streaming.set(false);
            lastPeak.set(0);
            if (record != null) {
                try { record.stop(); } catch (Throwable ignored) {}
                try { record.release(); } catch (Throwable ignored) {}
            }
            if (sock != null) {
                try { sock.close(); } catch (Throwable ignored) {}
            }
            Log.i(TAG, "AudioPlaybackCapture stopped");
        }
    }
}

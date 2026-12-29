package local.q13w.control;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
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
    private static final int FLAG_START = 2;

    private final AudioManager am;
    private final ControlPrefs prefs;
    private volatile MediaProjection projection;
    private volatile MediaProjection.Callback projCallback;
    private volatile Runnable onProjectionRevoked;
    private volatile Thread worker;
    private final AtomicInteger seqGen = new AtomicInteger(1);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean capturing = new AtomicBoolean(false);
    private final AtomicBoolean streaming = new AtomicBoolean(false);
    private final AtomicLong packetsSent = new AtomicLong(0);
    private final AtomicInteger lastPeak = new AtomicInteger(0);
    private volatile String lastError = "";

    AudioStreamer(Context ctx, ControlPrefs prefs) {
        this.am = (AudioManager) ctx.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
        this.prefs = prefs;
    }

    void setOnProjectionRevoked(Runnable r) {
        this.onProjectionRevoked = r;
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
        MediaProjection.Callback cb = new MediaProjection.Callback() {
            @Override
            public void onStop() {
                handleProjectionRevoked(mp);
            }
        };
        this.projCallback = cb;
        try {
            mp.registerCallback(cb, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            Log.w(TAG, "registerCallback failed", t);
        }
        running.set(true);
        lastError = "";
        Thread t = new Thread(this::loop, "q13w-audio-tx");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    private void handleProjectionRevoked(MediaProjection mp) {
        boolean revokedActive = false;
        synchronized (this) {
            if (projection == mp) {
                projection = null;
                projCallback = null;
                running.set(false);
                streaming.set(false);
                capturing.set(false);
                Thread t = worker;
                worker = null;
                if (t != null) t.interrupt();
                revokedActive = true;
            }
        }
        if (revokedActive) {
            Log.w(TAG, "MediaProjection revoked by system");
            lastError = "projection stopped";
            Runnable cb = onProjectionRevoked;
            if (cb != null) cb.run();
        }
    }

    synchronized void stop() {
        running.set(false);
        streaming.set(false);
        capturing.set(false);
        Thread t = worker;
        worker = null;
        if (t != null) {
            t.interrupt();
            try { t.join(700L); } catch (InterruptedException ignored) {}
        }
        MediaProjection mp = projection;
        MediaProjection.Callback cb = projCallback;
        projection = null;
        projCallback = null;
        if (mp != null) {
            if (cb != null) {
                try { mp.unregisterCallback(cb); } catch (Throwable ignored) {}
            }
            try { mp.stop(); } catch (Throwable ignored) {}
        }
    }

    private int nextSeq() {
        int s = seqGen.getAndIncrement();
        if (s == 0) s = seqGen.getAndIncrement();
        return s;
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
        byte[] tag = null;
        byte[] stopPkt = new byte[HEADER_SIZE];
        DatagramPacket stopDp = new DatagramPacket(stopPkt, HEADER_SIZE);
        InetAddress dst = null;
        int port = prefs.getRxPort();
        boolean wasActive = false;
        try {
            tag = authTag();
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
            DatagramPacket outDp = new DatagramPacket(pkt, pkt.length);
            String cachedHost = "";
            long lastSoundMs = 0L;
            boolean hasSound = false;
            int negReads = 0;
            int startBurstLeft = 0;
            long lastNetLogMs = 0L;

            record.startRecording();
            capturing.set(true);
            Log.i(TAG, "AudioPlaybackCapture started -> " + prefs.getRxHost() + ":" + prefs.getRxPort());

            while (running.get() && !Thread.currentThread().isInterrupted()) {
                int read = record.read(pkt, HEADER_SIZE, PCM_CHUNK, AudioRecord.READ_BLOCKING);
                if (read < 0) {
                    negReads++;
                    if (read == AudioRecord.ERROR_DEAD_OBJECT
                            || read == AudioRecord.ERROR_INVALID_OPERATION
                            || negReads >= 5) {
                        lastError = "AudioRecord read error " + read;
                        Log.e(TAG, lastError);
                        break;
                    }
                    try { Thread.sleep(10L); } catch (InterruptedException ie) { break; }
                    continue;
                }
                if (read == 0) {
                    try { Thread.sleep(10L); } catch (InterruptedException ie) { break; }
                    continue;
                }
                negReads = 0;

                int peak = 0;
                for (int i = HEADER_SIZE; i + 1 < HEADER_SIZE + read; i += 2) {
                    int s = (short) ((pkt[i] & 0xff) | (pkt[i + 1] << 8));
                    int a = s < 0 ? -s : s;
                    if (a > peak) peak = a;
                }
                lastPeak.set(peak);

                long now = SystemClock.elapsedRealtime();
                if (peak > SILENCE_THRESHOLD) {
                    lastSoundMs = now;
                    hasSound = true;
                }
                int gain = prefs.getAliceVolume();
                if (am != null) {
                    if (am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                        gain = 0;
                    } else if (ControlPrefs.MODE_BOTH.equals(prefs.getAudioMode())
                            && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                        gain = 0;
                    }
                }
                boolean active = gain > 0 && hasSound && (now - lastSoundMs) <= SILENCE_HOLD_MS;

                String h = prefs.getRxHost();
                port = prefs.getRxPort();
                if (active) {
                    if (!wasActive) startBurstLeft = 3;
                    int flags = startBurstLeft > 0 ? FLAG_START : 0;
                    if (startBurstLeft > 0) startBurstLeft--;
                    try {
                        if (dst == null || !h.equals(cachedHost)) {
                            dst = InetAddress.getByName(h);
                            cachedHost = h;
                        }
                        writeHeader(pkt, tag, nextSeq(), gain, flags);
                        outDp.setData(pkt, 0, HEADER_SIZE + read);
                        outDp.setAddress(dst);
                        outDp.setPort(port);
                        sock.send(outDp);
                        streaming.set(true);
                        wasActive = true;
                        packetsSent.incrementAndGet();
                        if (!lastError.isEmpty()) lastError = "";
                    } catch (IOException ioe) {
                        lastError = "udp: " + ioe.getMessage();
                        if (now - lastNetLogMs >= 5000L) {
                            lastNetLogMs = now;
                            Log.w(TAG, "send failed: " + ioe.getMessage());
                        }
                        cachedHost = "";
                        dst = null;
                    }
                } else if (wasActive) {
                    wasActive = false;
                    startBurstLeft = 0;
                    streaming.set(false);
                    if (dst != null) {
                        try {
                            writeHeader(stopPkt, tag, nextSeq(), 0, FLAG_STOP);
                            stopDp.setAddress(dst);
                            stopDp.setPort(port);
                            sock.send(stopDp);
                        } catch (IOException ignored) {}
                    }
                }
            }
        } catch (Throwable t) {
            if (running.get()) {
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                Log.e(TAG, "AudioStreamer error: " + lastError, t);
            }
        } finally {
            if (wasActive && sock != null && tag != null) {
                try {
                    if (dst == null) dst = InetAddress.getByName(prefs.getRxHost());
                    writeHeader(stopPkt, tag, nextSeq(), 0, FLAG_STOP);
                    stopDp.setAddress(dst);
                    stopDp.setPort(port);
                    sock.send(stopDp);
                    sock.send(stopDp);
                } catch (Throwable ignored) {}
            }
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

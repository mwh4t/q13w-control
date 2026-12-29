package local.q13w.control;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;
import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Locale;

// pure-java hidl hwbinder wrapper for vendor.huanglong.hardware.hwtvmw@1.0::IHwtvmw
final class TvAudioHal {
    private static final String TAG = "Q13WControlHAL";
    private static final String IFACE = "vendor.huanglong.hardware.hwtvmw@1.0::IHwtvmw";
    private static final int TX_HW_INVOKE = 1;

    private static final int CMD_AUDIO_SETVOLUME = 8198;
    private static final int CMD_AUDIO_GETVOLUME = 8199;
    private static final int CMD_AUDIO_SETMUTE = 8206;
    private static final int CMD_FACTORY_SETAUDIOOUTPUTDELAY = 37010;
    private static final int CMD_FACTORY_GETAUDIOOUTPUTDELAY = 37011;

    private static final int CH_SPEAKER = 0;
    private static final int MUTE_TYPE_ARC = 10;

    static final class Status {
        boolean halAvailable;
        boolean btConnected;
        boolean i2sMuted = true;
        int i2sDelayMs = -1;
        String i2sPreciDb = "?";
        String castStatus = "?";
        String castMute = "?";
        int speakerVol = -1;
        int musicVol = -1;
        int musicMax = -1;
    }

    private Object hwBinder;
    private Constructor<?> parcelCtor;
    private Constructor<?> blobCtor;
    private Method transactM;
    private Method writeTokenM;
    private Method writeBufferM;
    private Method verifySuccessM;
    private Method readBufferM;
    private Method readEmbeddedM;
    private Method releaseM;
    private Method putInt64M;
    private Method putInt32M;
    private Method putInt8M;
    private Method putBlobM;
    private Method getInt32M;
    private Method getInt8M;
    private Method handleM;
    private String lastError = "";

    TvAudioHal() {
        init();
    }

    private synchronized void init() {
        try {
            Class<?> hbCls = Class.forName("android.os.HwBinder");
            Class<?> hpCls = Class.forName("android.os.HwParcel");
            Class<?> blCls = Class.forName("android.os.HwBlob");
            Class<?> ihbCls = Class.forName("android.os.IHwBinder");

            hwBinder = hbCls.getMethod("getService", String.class, String.class)
                .invoke(null, IFACE, "default");
            if (hwBinder == null) {
                throw new IllegalStateException("IHwtvmw service returned null");
            }
            parcelCtor = hpCls.getConstructor();
            blobCtor = blCls.getConstructor(int.class);
            transactM = ihbCls.getMethod("transact", int.class, hpCls, hpCls, int.class);
            writeTokenM = hpCls.getMethod("writeInterfaceToken", String.class);
            writeBufferM = hpCls.getMethod("writeBuffer", blCls);
            verifySuccessM = hpCls.getMethod("verifySuccess");
            readBufferM = hpCls.getMethod("readBuffer", long.class);
            readEmbeddedM = hpCls.getMethod("readEmbeddedBuffer", long.class, long.class, long.class, boolean.class);
            releaseM = hpCls.getMethod("release");
            putInt64M = blCls.getMethod("putInt64", long.class, long.class);
            putInt32M = blCls.getMethod("putInt32", long.class, int.class);
            putInt8M = blCls.getMethod("putInt8", long.class, byte.class);
            putBlobM = blCls.getMethod("putBlob", long.class, blCls);
            getInt32M = blCls.getMethod("getInt32", long.class);
            getInt8M = blCls.getMethod("getInt8", long.class);
            handleM = blCls.getMethod("handle");
            lastError = "";
            Log.i(TAG, "TvAudioHal initialized via HwBinder");
        } catch (Throwable t) {
            hwBinder = null;
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            Log.e(TAG, "TvAudioHal init failed: " + lastError, t);
        }
    }

    private synchronized int hwInvoke(int... words) throws Exception {
        try {
            return hwInvokeOnce(words);
        } catch (Exception first) {
            Log.w(TAG, "hwInvoke failed, reconnecting: " + first.getMessage());
            hwBinder = null;
            return hwInvokeOnce(words);
        }
    }

    private synchronized int hwInvokeOnce(int... words) throws Exception {
        if (hwBinder == null) init();
        if (hwBinder == null) {
            throw new IllegalStateException("IHwtvmw unavailable: " + lastError);
        }
        byte[] raw = new byte[words.length * 4];
        for (int i = 0; i < words.length; i++) {
            int w = words[i];
            raw[i * 4] = (byte) (w & 0xff);
            raw[i * 4 + 1] = (byte) ((w >> 8) & 0xff);
            raw[i * 4 + 2] = (byte) ((w >> 16) & 0xff);
            raw[i * 4 + 3] = (byte) ((w >> 24) & 0xff);
        }

        Object parent = blobCtor.newInstance(16);
        putInt64M.invoke(parent, 0L, 0L);
        putInt32M.invoke(parent, 8L, raw.length);
        putInt32M.invoke(parent, 12L, 0);

        Object child = blobCtor.newInstance(raw.length + 1);
        for (int i = 0; i < raw.length; i++) {
            putInt8M.invoke(child, (long) i, raw[i]);
        }
        putInt8M.invoke(child, (long) raw.length, (byte) 0);
        putBlobM.invoke(parent, 0L, child);

        Object req = parcelCtor.newInstance();
        Object reply = parcelCtor.newInstance();
        try {
            writeTokenM.invoke(req, IFACE);
            writeBufferM.invoke(req, parent);
            transactM.invoke(hwBinder, TX_HW_INVOKE, req, reply, 0);
            verifySuccessM.invoke(reply);
            Object rParent = readBufferM.invoke(reply, 16L);
            int rSize = (Integer) getInt32M.invoke(rParent, 8L);
            if (rSize >= 4) {
                long pHandle = (Long) handleM.invoke(rParent);
                Object rChild = readEmbeddedM.invoke(reply, (long) (rSize + 1), pHandle, 0L, false);
                int b0 = ((Byte) getInt8M.invoke(rChild, 0L)) & 0xff;
                int b1 = ((Byte) getInt8M.invoke(rChild, 1L)) & 0xff;
                int b2 = ((Byte) getInt8M.invoke(rChild, 2L)) & 0xff;
                int b3 = ((Byte) getInt8M.invoke(rChild, 3L)) & 0xff;
                return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
            }
            return 0;
        } finally {
            try { releaseM.invoke(req); } catch (Throwable ignored) {}
            try { releaseM.invoke(reply); } catch (Throwable ignored) {}
        }
    }

    boolean isAvailable() {
        return hwBinder != null;
    }

    synchronized boolean setSpeakerMuted(boolean muted) {
        try {
            int rc = hwInvoke(CMD_AUDIO_SETMUTE, CH_SPEAKER, muted ? 1 : 0, MUTE_TYPE_ARC);
            return rc == 0;
        } catch (Throwable t) {
            lastError = t.toString();
            Log.e(TAG, "setSpeakerMuted err", t);
            return false;
        }
    }

    synchronized boolean setSpeakerVolume(int vol) {
        try {
            int clamped = ControlPrefs.clamp(vol, 0, 100);
            int rc = hwInvoke(CMD_AUDIO_SETVOLUME, CH_SPEAKER, clamped);
            return rc == 0;
        } catch (Throwable t) {
            lastError = t.toString();
            Log.e(TAG, "setSpeakerVolume err", t);
            return false;
        }
    }

    synchronized int getSpeakerVolume() {
        try {
            return hwInvoke(CMD_AUDIO_GETVOLUME, CH_SPEAKER);
        } catch (Throwable t) {
            return -1;
        }
    }

    synchronized boolean setSpeakerDelayMs(int ms) {
        try {
            int clamped = ControlPrefs.clamp(ms, 0, ControlPrefs.MAX_DELAY_MS);
            int rc = hwInvoke(CMD_FACTORY_SETAUDIOOUTPUTDELAY, CH_SPEAKER, clamped);
            return rc == 0;
        } catch (Throwable t) {
            lastError = t.toString();
            Log.e(TAG, "setSpeakerDelayMs err", t);
            return false;
        }
    }

    synchronized int getSpeakerDelayMs() {
        try {
            return hwInvoke(CMD_FACTORY_GETAUDIOOUTPUTDELAY, CH_SPEAKER);
        } catch (Throwable t) {
            return -1;
        }
    }

    synchronized boolean applyDualAudio(boolean enabled, int delayMs, int speakerVol) {
        boolean ok1 = setSpeakerMuted(!enabled);
        boolean ok2 = true;
        if (enabled) {
            ok2 = setSpeakerVolume(speakerVol);
        }
        boolean ok3 = setSpeakerDelayMs(enabled ? delayMs : 0);
        return ok1 && ok2 && ok3;
    }

    Status readStatus(Context ctx) {
        Status st = new Status();
        st.halAvailable = isAvailable();
        st.speakerVol = getSpeakerVolume();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            st.musicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            st.musicMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    st.btConnected = true;
                    break;
                }
            }
        }
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/msp/sound0"))) {
            String line;
            String sec = "";
            while ((line = br.readLine()) != null) {
                if (line.contains("I2S0 status")) {
                    sec = "I2S0";
                } else if (line.contains("SPDIF0 status")) {
                    sec = "SPDIF0";
                } else if (line.contains("cast0 info")) {
                    sec = "CAST0";
                } else if (line.contains("==========") && "CAST0".equals(sec)) {
                    sec = "";
                }
                if ("I2S0".equals(sec)) {
                    String m = parseField(line, "soft_mute");
                    if (m != null) st.i2sMuted = "on".equalsIgnoreCase(m);
                    String d = parseField(line, "delay_ms");
                    if (d != null) {
                        try { st.i2sDelayMs = Integer.parseInt(d); } catch (NumberFormatException ignored) {}
                    }
                    String p = parseField(line, "preci_db");
                    if (p != null) st.i2sPreciDb = p;
                } else if ("CAST0".equals(sec)) {
                    String cs = parseField(line, "status");
                    if (cs != null && "?".equals(st.castStatus)) st.castStatus = cs;
                    String cm = parseField(line, "mute");
                    if (cm != null && "?".equals(st.castMute)) st.castMute = cm;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "sound0 read failed: " + e.getMessage());
        }
        return st;
    }

    private static String parseField(String line, String key) {
        int idx = line.indexOf(key);
        if (idx < 0) return null;
        int colon = line.indexOf(':', idx + key.length());
        if (colon < 0) return null;
        int pipe = line.indexOf('|', colon + 1);
        String val = (pipe >= 0 ? line.substring(colon + 1, pipe) : line.substring(colon + 1)).trim();
        return val.isEmpty() ? null : val;
    }

    // plays 5 crisp clicks through standard USAGE_MEDIA pipeline (captured just like youtube/kinopoisk)
    boolean playSyncTest() {
        int rate = 48000;
        int click = rate * 35 / 1000;
        int gap = rate * 550 / 1000;
        int fade = rate * 3 / 1000;
        int count = 5;
        int total = count * (click + gap);
        short[] pcm = new short[total * 2];
        double hz = 900.0;
        int amp = 24000;
        for (int c = 0; c < count; c++) {
            int off = c * (click + gap);
            for (int j = 0; j < click; j++) {
                double env = 1.0;
                if (j < fade) env = 0.5 - 0.5 * Math.cos(Math.PI * j / fade);
                else if (j > click - fade) env = 0.5 - 0.5 * Math.cos(Math.PI * (click - 1 - j) / fade);
                short s = (short) Math.round(amp * env * Math.sin(2.0 * Math.PI * hz * j / rate));
                pcm[(off + j) * 2] = s;
                pcm[(off + j) * 2 + 1] = s;
            }
        }
        AudioAttributes attrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build();
        AudioFormat fmt = new AudioFormat.Builder()
            .setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build();
        int minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf > 0 ? minBuf * 2 : 16384, 16384);
        AudioTrack track = new AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(fmt)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufSize)
            .build();
        try {
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                Log.e(TAG, "playSyncTest: AudioTrack not initialized");
                return false;
            }
            track.play();
            int off = 0;
            int chunk = 4096;
            while (off < pcm.length) {
                int len = Math.min(chunk, pcm.length - off);
                int w = track.write(pcm, off, len, AudioTrack.WRITE_BLOCKING);
                if (w < 0) {
                    Log.e(TAG, "playSyncTest: write error " + w);
                    return false;
                }
                off += w;
            }
            Thread.sleep(350L);
            try { track.stop(); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "playSyncTest failed", t);
            return false;
        } finally {
            track.release();
        }
    }
}

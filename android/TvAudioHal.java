package local.q13w.control;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.SystemClock;
import android.provider.Settings;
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

    private static final int CMD_PICTURE_SETBRIGHTNESS = 4098;
    private static final int CMD_PICTURE_GETBRIGHTNESS = 4099;
    private static final int CMD_PICTURE_SETCONTRAST = 4100;
    private static final int CMD_PICTURE_GETCONTRAST = 4101;
    private static final int CMD_PICTURE_ENABLEDYNAMICBL = 4136;
    private static final int CMD_PICTURE_ISDYNAMICBL = 4137;
    private static final int CMD_PICTURE_SETHDRENABLE = 4169;
    private static final int CMD_PICTURE_GETHDRENABLE = 4170;

    private static final int CMD_AUDIO_SETVOLUME = 8198;
    private static final int CMD_AUDIO_GETVOLUME = 8199;
    private static final int CMD_AUDIO_SETMUTE = 8206;

    private static final int CMD_FACTORY_SETNLAPOINT = 36869;
    private static final int CMD_FACTORY_GETNLAPOINT = 36870;
    private static final int CMD_FACTORY_SETAUDIOOUTPUTDELAY = 37010;
    private static final int CMD_FACTORY_GETAUDIOOUTPUTDELAY = 37011;
    private static final int CMD_FACTORY_SETBACKLIGHTPWM = 37103;
    private static final int CMD_DISPLAY_GETBACKLIGHT = 45068;

    private static final int NLA_TYPE_BACKLIGHT = 5;
    private static final int FLAG_INCLUDE_STOPPED = 0x00000020;
    private static final int FLAG_RECEIVER_INCLUDE_BACKGROUND = 0x01000000;
    private static final String PKG_FACTORYMODE = "com.zvt.factorymode";

    static final int BRIGHT_MODEL_QUIET = 4;
    static final int[] STOCK_BL_NLA = {0, 64, 128, 192, 255};
    static final int QUIET_MAX_PWM = 76;
    static final int QUIET_MAX_PCT = 30;
    static final int QUIET_MIN_PWM = 3;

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

    static final class LightStatus {
        boolean halAvailable;
        int brightModel = -1;
        String noiseModeName = "неизвестно";
        boolean quietMode;
        boolean highAltitude;
        int ledPwm = -1;
        int ledPct = -1;
        int[] nlaPoints = {0, 64, 128, 192, 255};
        boolean nlaCustom;
        int pqBrightness = -1;
        int contrast = -1;
        boolean dynamicBl;
        boolean hdrEnabled;
        int fan1Pwm = -1;
        int fan2Pwm = -1;
        int temp1 = -1;
        int temp2 = -1;
        int chipTemp = -1;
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
    private long lastInitAttemptMs;
    private String lastError = "";

    TvAudioHal() {
        init();
    }

    private synchronized void init() {
        lastInitAttemptMs = SystemClock.elapsedRealtime();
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
        int[] res = hwInvokeMulti(words);
        return res.length > 0 ? res[0] : 0;
    }

    private synchronized int[] hwInvokeMulti(int... words) throws Exception {
        try {
            return hwInvokeOnce(words);
        } catch (Exception first) {
            Log.w(TAG, "hwInvoke failed, reconnecting: " + first.getMessage());
            hwBinder = null;
            return hwInvokeOnce(words);
        }
    }

    private synchronized int[] hwInvokeOnce(int... words) throws Exception {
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
            int n = rSize / 4;
            int[] out = new int[n];
            if (rSize >= 4) {
                long pHandle = (Long) handleM.invoke(rParent);
                Object rChild = readEmbeddedM.invoke(reply, (long) (rSize + 1), pHandle, 0L, false);
                for (int i = 0; i < n; i++) {
                    int b0 = ((Byte) getInt8M.invoke(rChild, (long) (i * 4))) & 0xff;
                    int b1 = ((Byte) getInt8M.invoke(rChild, (long) (i * 4 + 1))) & 0xff;
                    int b2 = ((Byte) getInt8M.invoke(rChild, (long) (i * 4 + 2))) & 0xff;
                    int b3 = ((Byte) getInt8M.invoke(rChild, (long) (i * 4 + 3))) & 0xff;
                    out[i] = b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
                }
            }
            return out;
        } finally {
            try { releaseM.invoke(req); } catch (Throwable ignored) {}
            try { releaseM.invoke(reply); } catch (Throwable ignored) {}
        }
    }

    boolean isAvailable() {
        return hwBinder != null;
    }

    synchronized boolean ensureAvailable() {
        if (hwBinder != null) return true;
        long now = SystemClock.elapsedRealtime();
        if (lastInitAttemptMs == 0L || now - lastInitAttemptMs >= 5000L) {
            init();
        }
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

    static String getSysProp(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object v = get.invoke(null, key, def);
            return v == null ? def : v.toString();
        } catch (Throwable t) {
            return def;
        }
    }

    static int getBrightModel(Context ctx) {
        String s = getSysProp("persist.zvt.kls.bright_model", "").trim();
        if (!s.isEmpty()) {
            try { return Integer.parseInt(s); } catch (NumberFormatException ignored) {}
        }
        try {
            return Settings.System.getInt(ctx.getContentResolver(), "brightMyMode", -1);
        } catch (Throwable t) {
            return -1;
        }
    }

    static String noiseModeLabel(int model) {
        switch (model) {
            case 0: return "стандарт";
            case 1: return "яркий";
            case 2: return "эко";
            case 3: return "пользовательский";
            case 4: return "тихий (quiet)";
            case 5: return "авто";
            case 6: return "динамический";
            default: return "неизвестно";
        }
    }

    static boolean isStockNla(int[] pts) {
        if (pts == null || pts.length < 5) return true;
        for (int i = 0; i < 5; i++) {
            if (pts[i] != STOCK_BL_NLA[i]) return false;
        }
        return true;
    }

    static boolean isQuietFullNla(int[] pts) {
        if (pts == null || pts.length < 5) return false;
        return pts[0] == 0
            && pts[1] == QUIET_MAX_PWM
            && pts[2] == QUIET_MAX_PWM
            && pts[3] == QUIET_MAX_PWM
            && pts[4] == QUIET_MAX_PWM;
    }

    static int pwmToPct(int pwm) {
        if (pwm < 0) return -1;
        return ControlPrefs.clamp(Math.round((pwm * 100f) / 255f), 0, 100);
    }

    synchronized int[] getBacklightNla() {
        try {
            int[] res = hwInvokeMulti(CMD_FACTORY_GETNLAPOINT, NLA_TYPE_BACKLIGHT);
            if (res.length >= 6 && res[0] == 0) {
                return new int[]{res[1], res[2], res[3], res[4], res[5]};
            }
        } catch (Throwable t) {
            Log.w(TAG, "getBacklightNla failed: " + t.getMessage());
        }
        return null;
    }

    synchronized boolean setBacklightNla(int x0, int x25, int x50, int x75, int x100) {
        try {
            int c0 = ControlPrefs.clamp(x0, 0, 255);
            int c25 = ControlPrefs.clamp(x25, 0, 255);
            int c50 = ControlPrefs.clamp(x50, 0, 255);
            int c75 = ControlPrefs.clamp(x75, 0, 255);
            int c100 = ControlPrefs.clamp(x100, 0, 255);
            int rc = hwInvoke(CMD_FACTORY_SETNLAPOINT, NLA_TYPE_BACKLIGHT, c0, c25, c50, c75, c100);
            return rc == 0;
        } catch (Throwable t) {
            lastError = t.toString();
            Log.e(TAG, "setBacklightNla err", t);
            return false;
        }
    }

    synchronized boolean restoreStockBacklightNla() {
        return setBacklightNla(STOCK_BL_NLA[0], STOCK_BL_NLA[1], STOCK_BL_NLA[2], STOCK_BL_NLA[3], STOCK_BL_NLA[4]);
    }

    static int defaultPctForModel(int model) {
        switch (model) {
            case 0: return 68;
            case 1: return 100;
            case 2: return 39;
            case BRIGHT_MODEL_QUIET: return QUIET_MAX_PCT;
            default: return 60;
        }
    }

    synchronized boolean restoreStockBacklightNlaForModel(int model) {
        boolean ok = restoreStockBacklightNla();
        if (ok) {
            try {
                hwInvoke(CMD_FACTORY_SETBACKLIGHTPWM, defaultPctForModel(model));
            } catch (Throwable ignored) {}
        }
        return ok;
    }

    synchronized boolean setQuietLedPct(int pct) {
        int safePct = ControlPrefs.clamp(pct, 1, QUIET_MAX_PCT);
        int targetHw = safePct >= QUIET_MAX_PCT
            ? QUIET_MAX_PWM
            : ControlPrefs.clamp(Math.round((safePct * (float) QUIET_MAX_PWM) / QUIET_MAX_PCT),
                QUIET_MIN_PWM, QUIET_MAX_PWM);
        // flat curve keeps SetNLAPoint2Drv(100) at targetHw with zero 255 flash
        return setBacklightNla(0, targetHw, targetHw, targetHw, targetHw);
    }

    synchronized int getDisplayBacklightPwm() {
        try {
            int[] res = hwInvokeMulti(CMD_DISPLAY_GETBACKLIGHT, 0);
            if (res.length >= 2 && res[0] == 0) {
                return res[1];
            }
        } catch (Throwable ignored) {}
        return readPanelBlLevel();
    }

    synchronized boolean setNormalLedPct(Context ctx, int pct) {
        int safePct = ControlPrefs.clamp(pct, 1, 100);
        restoreStockBacklightNla();
        if (isDynamicBlEnabled()) {
            setDynamicBlEnabled(ctx, false);
        }
        try {
            Intent i = new Intent("zvt.intent.action.SET_BACKLIGHT");
            i.setPackage(PKG_FACTORYMODE);
            i.putExtra("backlight", safePct);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | FLAG_INCLUDE_STOPPED | FLAG_RECEIVER_INCLUDE_BACKGROUND);
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            Log.w(TAG, "SET_BACKLIGHT broadcast failed: " + t.getMessage());
        }
        try {
            return hwInvoke(CMD_FACTORY_SETBACKLIGHTPWM, safePct) == 0;
        } catch (Throwable t) {
            lastError = t.toString();
            Log.e(TAG, "setBacklightPwm err", t);
            return false;
        }
    }

    synchronized int getPqBrightness() {
        try {
            int[] res = hwInvokeMulti(CMD_PICTURE_GETBRIGHTNESS);
            if (res.length >= 2 && res[0] == 0) return res[1];
        } catch (Throwable ignored) {}
        return -1;
    }

    synchronized boolean setPqBrightness(int v) {
        try {
            return hwInvoke(CMD_PICTURE_SETBRIGHTNESS, ControlPrefs.clamp(v, 0, 100)) == 0;
        } catch (Throwable t) {
            Log.e(TAG, "setPqBrightness err", t);
            return false;
        }
    }

    synchronized int getContrast() {
        try {
            int[] res = hwInvokeMulti(CMD_PICTURE_GETCONTRAST);
            if (res.length >= 2 && res[0] == 0) return res[1];
        } catch (Throwable ignored) {}
        return -1;
    }

    synchronized boolean setContrast(int v) {
        try {
            return hwInvoke(CMD_PICTURE_SETCONTRAST, ControlPrefs.clamp(v, 0, 100)) == 0;
        } catch (Throwable t) {
            Log.e(TAG, "setContrast err", t);
            return false;
        }
    }

    synchronized boolean isDynamicBlEnabled() {
        try {
            int[] res = hwInvokeMulti(CMD_PICTURE_ISDYNAMICBL);
            if (res.length >= 2 && res[0] == 0) return res[1] != 0;
        } catch (Throwable ignored) {}
        return false;
    }

    synchronized boolean setDynamicBlEnabled(Context ctx, boolean on) {
        if (on && getBrightModel(ctx) == BRIGHT_MODEL_QUIET) {
            return false;
        }
        try {
            Intent i = new Intent("zvt.intent.action.SET_DYNAMICBL_ENABLE");
            i.setPackage(PKG_FACTORYMODE);
            i.putExtra("dynamicbl_onoff", on);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | FLAG_INCLUDE_STOPPED | FLAG_RECEIVER_INCLUDE_BACKGROUND);
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            Log.w(TAG, "SET_DYNAMICBL_ENABLE broadcast failed: " + t.getMessage());
        }
        try {
            return hwInvoke(CMD_PICTURE_ENABLEDYNAMICBL, on ? 1 : 0) == 0;
        } catch (Throwable t) {
            Log.e(TAG, "setDynamicBlEnabled err", t);
            return false;
        }
    }

    synchronized boolean isHdrEnabled() {
        try {
            int[] res = hwInvokeMulti(CMD_PICTURE_GETHDRENABLE);
            if (res.length >= 2 && res[0] == 0) return res[1] != 0;
        } catch (Throwable ignored) {}
        return false;
    }

    synchronized boolean setHdrEnabled(boolean on) {
        try {
            return hwInvoke(CMD_PICTURE_SETHDRENABLE, on ? 1 : 0) == 0;
        } catch (Throwable t) {
            Log.e(TAG, "setHdrEnabled err", t);
            return false;
        }
    }

    LightStatus readLightStatus(Context ctx) {
        LightStatus ls = new LightStatus();
        ls.halAvailable = isAvailable();
        ls.brightModel = getBrightModel(ctx);
        ls.noiseModeName = noiseModeLabel(ls.brightModel);
        ls.quietMode = (ls.brightModel == BRIGHT_MODEL_QUIET);
        ls.highAltitude = "1".equals(getSysProp("persist.zvt.kls.high_altitude", "0").trim());
        ls.ledPwm = getDisplayBacklightPwm();
        if (ls.ledPwm >= 0) {
            ls.ledPct = ls.quietMode
                ? ControlPrefs.clamp(Math.round((ls.ledPwm * (float) QUIET_MAX_PCT) / QUIET_MAX_PWM), 1, QUIET_MAX_PCT)
                : pwmToPct(ls.ledPwm);
        }
        int[] nla = getBacklightNla();
        if (nla != null) {
            ls.nlaPoints = nla;
            ls.nlaCustom = ls.quietMode
                ? (!isStockNla(nla) && !isQuietFullNla(nla))
                : !isStockNla(nla);
        }
        ls.pqBrightness = getPqBrightness();
        ls.contrast = getContrast();
        ls.dynamicBl = isDynamicBlEnabled();
        ls.hdrEnabled = isHdrEnabled();

        int[] fans = readFanPwm();
        ls.fan1Pwm = fans[0];
        ls.fan2Pwm = fans[1];

        ls.temp1 = parseIntOr(getSysProp("vendor.zvt.temp1", ""), -1);
        if (ls.temp1 < 0) ls.temp1 = parseIntOr(getSysProp("vendor.zvt.temp", ""), -1);
        ls.temp2 = parseIntOr(getSysProp("vendor.zvt.temp2", ""), -1);
        ls.chipTemp = readChipTemp();
        return ls;
    }

    private static int readPanelBlLevel() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/msp/panel0"))) {
            String line;
            while ((line = br.readLine()) != null) {
                String v = parseField(line, "0d_bl_level");
                if (v != null) {
                    return parseIntOr(v, -1);
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int[] readFanPwm() {
        int f1 = -1;
        int f2 = -1;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/msp/pwm"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.contains("|")) continue;
                String[] cols = line.split("\\|");
                if (cols.length < 7) continue;
                String pwmNo = cols[4].trim();
                String duty = cols[6].trim();
                if ("2".equals(pwmNo)) {
                    f1 = parseIntOr(duty, f1);
                } else if ("21".equals(pwmNo)) {
                    f2 = parseIntOr(duty, f2);
                }
            }
        } catch (Throwable ignored) {}
        if (f1 < 0 || f2 < 0) {
            String prop = getSysProp("vendor.zvt.fanpwmdutyratio", "");
            if (!prop.isEmpty()) {
                String[] parts = prop.split(",");
                if (parts.length >= 3) {
                    if (f1 < 0) f1 = parseIntOr(parts[1].trim(), -1);
                    if (f2 < 0) f2 = parseIntOr(parts[2].trim(), -1);
                }
            }
        }
        return new int[]{f1, f2};
    }

    private static int readChipTemp() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/msp/chip_temperature"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("chip_temperature")) {
                    int colon = line.indexOf(':');
                    if (colon >= 0) {
                        String tail = line.substring(colon + 1).replace("|", "").trim();
                        int val = parseIntOr(tail, -1);
                        if (val >= 0) return val;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int parseIntOr(String s, int fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return fallback; }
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

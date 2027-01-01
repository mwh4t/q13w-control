package local.q13w.control;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

// persistent preferences for audio routing, sync delay, and mcp server
final class ControlPrefs {
    static final String PREFS = "q13w_control";
    static final String MODE_BOTH = "both";
    static final String MODE_ALICE = "alice";
    static final String MODE_PROJECTOR = "projector";

    static final int DEFAULT_DELAY_MS = 75;
    static final int DEFAULT_SPEAKER_VOL = 32;
    static final int DEFAULT_ALICE_VOL = 80;
    static final int DEFAULT_PORT = 8765;
    static final int MAX_DELAY_MS = 250;
    static final String DEFAULT_RX_HOST = "192.168.1.44";
    static final int DEFAULT_RX_PORT = 48001;
    private static final String SEED_FILE = "/data/local/tmp/q13w_mcp_seed";

    private final SharedPreferences sp;

    ControlPrefs(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        ensureToken();
    }

    private void ensureToken() {
        synchronized (ControlPrefs.class) {
            String existing = sp.getString("mcp_token", "");
            if (existing != null && !existing.isEmpty()) {
                return;
            }
            String seed = readSeedFile();
            if (seed == null || seed.length() < 16) {
                byte[] buf = new byte[16];
                new SecureRandom().nextBytes(buf);
                StringBuilder sb = new StringBuilder(32);
                for (byte b : buf) {
                    sb.append(String.format(Locale.US, "%02x", b & 0xff));
                }
                seed = sb.toString();
            }
            sp.edit().putString("mcp_token", seed).apply();
        }
    }

    private static String readSeedFile() {
        File f = new File(SEED_FILE);
        if (!f.canRead()) {
            return null;
        }
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line = br.readLine();
            return line == null ? null : line.trim();
        } catch (Exception ignored) {
            return null;
        }
    }

    String getAudioMode() {
        String m = sp.getString("audio_mode", MODE_BOTH);
        if (MODE_ALICE.equals(m) || MODE_PROJECTOR.equals(m) || MODE_BOTH.equals(m)) {
            return m;
        }
        return MODE_BOTH;
    }

    void setAudioMode(String mode) {
        String safe = MODE_BOTH;
        if (MODE_ALICE.equals(mode) || MODE_PROJECTOR.equals(mode)) {
            safe = mode;
        }
        sp.edit()
            .putString("audio_mode", safe)
            .putBoolean("dual_enabled", MODE_BOTH.equals(safe))
            .apply();
    }

    boolean isDualEnabled() {
        return MODE_BOTH.equals(getAudioMode());
    }

    boolean isStreamWanted() {
        String m = getAudioMode();
        return MODE_BOTH.equals(m) || MODE_ALICE.equals(m);
    }

    int getDelayMs() {
        return clamp(sp.getInt("delay_ms", DEFAULT_DELAY_MS), 0, MAX_DELAY_MS);
    }

    void setDelayMs(int ms) {
        sp.edit().putInt("delay_ms", clamp(ms, 0, MAX_DELAY_MS)).apply();
    }

    int getSpeakerVolume() {
        return clamp(sp.getInt("speaker_volume", DEFAULT_SPEAKER_VOL), 0, 100);
    }

    void setSpeakerVolume(int vol) {
        sp.edit().putInt("speaker_volume", clamp(vol, 0, 100)).apply();
    }

    int getAliceVolume() {
        return clamp(sp.getInt("alice_volume", DEFAULT_ALICE_VOL), 0, 100);
    }

    void setAliceVolume(int vol) {
        sp.edit().putInt("alice_volume", clamp(vol, 0, 100)).apply();
    }

    int getSavedAliceVolume() {
        return clamp(sp.getInt("alice_saved_volume", DEFAULT_ALICE_VOL), 1, 100);
    }

    void setSavedAliceVolume(int vol) {
        sp.edit().putInt("alice_saved_volume", clamp(vol, 1, 100)).apply();
    }

    void saveVolumeAnchor(int spk, int alice) {
        if (spk <= 0 || alice <= 0) {
            return;
        }
        sp.edit()
            .putInt("ref_speaker_volume", clamp(spk, 1, 100))
            .putInt("ref_alice_volume", clamp(alice, 1, 100))
            .apply();
    }

    int computeLinkedAlice(int curSpeaker) {
        if (curSpeaker <= 0) return 0;
        int refSpk = sp.getInt("ref_speaker_volume", getSpeakerVolume());
        int refAlice = sp.getInt("ref_alice_volume", getAliceVolume());
        if (refSpk > 0) {
            return clamp(Math.round((refAlice * (float) curSpeaker) / refSpk), 1, 100);
        }
        return clamp(curSpeaker, 0, 100);
    }

    String getDefaultProfile() {
        String p = sp.getString("default_profile", "");
        return p == null ? "" : p.trim();
    }

    void setDefaultProfile(String name) {
        sp.edit().putString("default_profile", name == null ? "" : name.trim()).apply();
    }

    boolean isAutoProfileEnabled() {
        return sp.getBoolean("auto_profile_enabled", true);
    }

    void setAutoProfileEnabled(boolean enabled) {
        sp.edit().putBoolean("auto_profile_enabled", enabled).apply();
    }

    boolean isAutoReturnAfterCastEnabled() {
        return sp.getBoolean("auto_return_after_cast", true);
    }

    void setAutoReturnAfterCastEnabled(boolean enabled) {
        sp.edit().putBoolean("auto_return_after_cast", enabled).apply();
    }

    String getLastCastReturn() {
        return sp.getString("last_cast_return", "");
    }

    void setLastCastReturn(String summary) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        sp.edit().putString("last_cast_return", ts + " · " + summary).apply();
    }

    String getRxHost() {
        return sp.getString("rx_host", DEFAULT_RX_HOST);
    }

    int getRxPort() {
        return sp.getInt("rx_port", DEFAULT_RX_PORT);
    }

    void setRxTarget(String host, int port) {
        if (host != null && !host.trim().isEmpty()) {
            sp.edit().putString("rx_host", host.trim()).putInt("rx_port", clamp(port, 1, 65535)).apply();
        }
    }

    int getPort() {
        return sp.getInt("mcp_port", DEFAULT_PORT);
    }

    String getToken() {
        ensureToken();
        return sp.getString("mcp_token", "");
    }

    String getLastCommand() {
        return sp.getString("last_cmd", "нет");
    }

    void setLastCommand(String summary) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        sp.edit().putString("last_cmd", ts + " · " + summary).apply();
    }

    int getQuietLedPct() {
        return clamp(sp.getInt("quiet_led_pct", TvAudioHal.QUIET_MAX_PCT), 1, TvAudioHal.QUIET_MAX_PCT);
    }

    void setQuietLedPct(int pct) {
        sp.edit().putInt("quiet_led_pct", clamp(pct, 1, TvAudioHal.QUIET_MAX_PCT)).apply();
    }

    boolean isNlaCustomActive() {
        return sp.getBoolean("nla_custom_active", false);
    }

    void setNlaCustomActive(boolean active) {
        sp.edit().putBoolean("nla_custom_active", active).apply();
    }

    int getNormalLedPct() {
        return clamp(sp.getInt("normal_led_pct", 60), 1, 100);
    }

    void setNormalLedPct(int pct) {
        sp.edit().putInt("normal_led_pct", clamp(pct, 1, 100)).apply();
    }

    int getScreenDimPct() {
        return clamp(sp.getInt("screen_dim_pct", 0), 0, 80);
    }

    void setScreenDimPct(int pct) {
        sp.edit().putInt("screen_dim_pct", clamp(pct, 0, 80)).apply();
    }

    void resetLightPrefs() {
        sp.edit()
            .putInt("quiet_led_pct", TvAudioHal.QUIET_MAX_PCT)
            .putBoolean("nla_custom_active", false)
            .putInt("screen_dim_pct", 0)
            .apply();
    }

    void resetDefaults() {
        sp.edit()
            .putString("audio_mode", MODE_BOTH)
            .putBoolean("dual_enabled", true)
            .putInt("delay_ms", DEFAULT_DELAY_MS)
            .putInt("speaker_volume", DEFAULT_SPEAKER_VOL)
            .putInt("alice_volume", DEFAULT_ALICE_VOL)
            .putInt("ref_speaker_volume", DEFAULT_SPEAKER_VOL)
            .putInt("ref_alice_volume", DEFAULT_ALICE_VOL)
            .apply();
    }

    static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}

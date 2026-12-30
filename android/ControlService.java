package local.q13w.control;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

// foreground service hosting mcp server, hardware hal, and playback capture streamer
public class ControlService extends Service {
    private static final String TAG = "Q13WControlSvc";
    static final String VERSION = "2.2.2";
    private static final String CH_ID = "q13w_control_bg";
    private static final int NOTIF_ID = 101;
    private static final long[] RETRY_DELAYS_MS = {3000L, 6000L, 12000L};
    private static final long LIGHT_SYNC_INTERVAL_MS = 3000L;
    private static volatile long lastInternalVolSyncMs;

    static void markInternalVolSync() {
        lastInternalVolSyncMs = SystemClock.elapsedRealtime();
    }

    static volatile ControlService instance;
    static volatile McpServer activeMcp;
    static volatile TvAudioHal sharedHal;
    static volatile AudioStreamer sharedStreamer;

    private ControlPrefs prefs;
    private TvAudioHal hal;
    private AudioStreamer streamer;
    private McpServer mcp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean requestingProjection;
    private int projRetries;
    private int lastBrightModel = Integer.MIN_VALUE;
    private View dimOverlay;
    private final Runnable clearReqProj = () -> requestingProjection = false;
    private final Runnable lightSyncTick = new Runnable() {
        @Override
        public void run() {
            syncLightState();
            handler.postDelayed(this, LIGHT_SYNC_INTERVAL_MS);
        }
    };
    private final Runnable retryProj = () -> {
        if (prefs != null && prefs.isStreamWanted() && streamer != null && !streamer.isCapturing()) {
            ensureCaptureRunning();
        }
    };
    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || prefs == null) return;
            int streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
            if (streamType != AudioManager.STREAM_MUSIC) return;
            if (SystemClock.elapsedRealtime() - lastInternalVolSyncMs < 400L) return;
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int pct = ControlPrefs.clamp(Math.round((cur * 100f) / max), 0, 100);
            boolean muted = am.isStreamMute(AudioManager.STREAM_MUSIC);
            String mode = prefs.getAudioMode();
            if (ControlPrefs.MODE_ALICE.equals(mode)) {
                if (!muted && pct != prefs.getAliceVolume()) {
                    prefs.setAliceVolume(pct);
                    prefs.saveVolumeAnchor(prefs.getSpeakerVolume(), pct);
                }
                hal.setSpeakerMuted(true);
            } else if (ControlPrefs.MODE_BOTH.equals(mode)) {
                if (!muted) {
                    if (pct != prefs.getSpeakerVolume()) {
                        prefs.setSpeakerVolume(pct);
                    }
                    int linked = prefs.computeLinkedAlice(pct);
                    if (linked != prefs.getAliceVolume()) {
                        prefs.setAliceVolume(linked);
                    }
                }
                hal.setSpeakerDelayMs(prefs.getDelayMs());
            } else {
                if (!muted && pct != prefs.getSpeakerVolume()) {
                    prefs.setSpeakerVolume(pct);
                }
                hal.setSpeakerDelayMs(0);
            }
        }
    };

    static TvAudioHal getHal() {
        if (sharedHal == null) {
            sharedHal = new TvAudioHal();
        }
        return sharedHal;
    }

    static AudioStreamer getStreamer(Context ctx) {
        if (sharedStreamer == null) {
            sharedStreamer = new AudioStreamer(ctx, new ControlPrefs(ctx));
        }
        return sharedStreamer;
    }

    static void applyCurrentMode(Context ctx) {
        ControlService svc = instance;
        if (svc != null) {
            svc.applyAudioMode();
        } else {
            Intent i = new Intent(ctx.getApplicationContext(), ControlService.class);
            ctx.getApplicationContext().startForegroundService(i);
        }
    }

    static void deliverProjection(Context ctx, int resultCode, Intent data) {
        ControlService svc = instance;
        if (svc == null) {
            Log.w(TAG, "deliverProjection: service null");
            return;
        }
        svc.handler.removeCallbacks(svc.clearReqProj);
        svc.requestingProjection = false;
        if (resultCode != Activity.RESULT_OK || data == null) {
            Log.w(TAG, "projection denied or cancelled: " + resultCode);
            svc.scheduleProjectionRetry();
            return;
        }
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) return;
            MediaProjection mp = mpm.getMediaProjection(resultCode, data);
            if (mp != null) {
                if (svc.prefs.isStreamWanted()) {
                    svc.projRetries = 0;
                    svc.handler.removeCallbacks(svc.retryProj);
                    svc.streamer.start(mp);
                } else {
                    try { mp.stop(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "getMediaProjection failed", t);
            svc.scheduleProjectionRetry();
        }
    }

    private void scheduleProjectionRetry() {
        if (!prefs.isStreamWanted() || streamer.isCapturing()) return;
        if (projRetries >= RETRY_DELAYS_MS.length) {
            Log.w(TAG, "projection retry limit reached");
            return;
        }
        long delay = RETRY_DELAYS_MS[projRetries++];
        handler.removeCallbacks(retryProj);
        handler.postDelayed(retryProj, delay);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = new ControlPrefs(this);
        hal = getHal();
        streamer = getStreamer(this);
        streamer.setOnProjectionRevoked(() -> handler.post(this::scheduleProjectionRetry));
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);

        mcp = new McpServer(this, prefs, hal);
        mcp.start();
        activeMcp = mcp;

        try {
            registerReceiver(volumeReceiver, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
        } catch (Throwable t) {
            Log.w(TAG, "register volumeReceiver failed", t);
        }

        handler.postDelayed(() -> {
            applyAudioMode();
            applyScreenDimMain(prefs.getScreenDimPct());
        }, 400L);
        handler.postDelayed(lightSyncTick, 800L);
    }

    static void applyScreenDim(Context ctx, int pct) {
        ControlService svc = instance;
        if (svc != null) {
            svc.handler.post(() -> svc.applyScreenDimMain(pct));
        }
    }

    private void applyScreenDimMain(int pct) {
        int safe = ControlPrefs.clamp(pct, 0, 80);
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;
        if (safe <= 0) {
            if (dimOverlay != null) {
                try { wm.removeViewImmediate(dimOverlay); } catch (Throwable ignored) {}
                dimOverlay = null;
            }
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "overlay permission not granted");
            return;
        }
        int color = Color.argb(Math.round((safe / 100f) * 255f), 0, 0, 0);
        if (dimOverlay == null) {
            View v = new View(this);
            v.setBackgroundColor(color);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.setTitle("q13w_dim_overlay");
            try {
                wm.addView(v, lp);
                dimOverlay = v;
            } catch (Throwable t) {
                Log.w(TAG, "add dimOverlay failed", t);
            }
        } else {
            dimOverlay.setBackgroundColor(color);
        }
    }

    static void syncLightNow(Context ctx) {
        ControlService svc = instance;
        if (svc != null) {
            svc.lastBrightModel = Integer.MIN_VALUE;
            svc.syncLightState();
        }
    }

    void syncLightState() {
        if (prefs == null || hal == null || !hal.ensureAvailable()) return;
        int model = TvAudioHal.getBrightModel(this);
        if (model == lastBrightModel) return;
        lastBrightModel = model;

        if (model == TvAudioHal.BRIGHT_MODEL_QUIET) {
            int want = prefs.getQuietLedPct();
            if (want < TvAudioHal.QUIET_MAX_PCT) {
                boolean ok = hal.setQuietLedPct(want);
                if (ok) {
                    prefs.setNlaCustomActive(true);
                    Log.i(TAG, "restored quiet LED pct=" + want);
                } else {
                    lastBrightModel = Integer.MIN_VALUE;
                }
            } else if (prefs.isNlaCustomActive()) {
                if (hal.setQuietLedPct(TvAudioHal.QUIET_MAX_PCT)) {
                    prefs.setNlaCustomActive(false);
                } else {
                    lastBrightModel = Integer.MIN_VALUE;
                }
            } else {
                int[] cur = hal.getBacklightNla();
                if (cur != null && !TvAudioHal.isStockNla(cur) && !TvAudioHal.isQuietFullNla(cur)) {
                    if (!hal.setQuietLedPct(TvAudioHal.QUIET_MAX_PCT)) {
                        lastBrightModel = Integer.MIN_VALUE;
                    }
                }
            }
        } else {
            boolean needRestore = prefs.isNlaCustomActive();
            if (!needRestore) {
                int[] cur = hal.getBacklightNla();
                if (cur != null && !TvAudioHal.isStockNla(cur)) {
                    needRestore = true;
                }
            }
            if (needRestore) {
                if (hal.restoreStockBacklightNlaForModel(model)) {
                    prefs.setNlaCustomActive(false);
                    Log.i(TAG, "restored stock backlight NLA for model=" + model);
                } else {
                    lastBrightModel = Integer.MIN_VALUE;
                }
            }
        }
    }

    void applyAudioMode() {
        projRetries = 0;
        handler.removeCallbacks(retryProj);
        String mode = prefs.getAudioMode();
        int delay = prefs.getDelayMs();
        int spkVol = prefs.getSpeakerVolume();
        Log.i(TAG, "applyAudioMode mode=" + mode + " delay=" + delay + " spkVol=" + spkVol);

        if (ControlPrefs.MODE_BOTH.equals(mode)) {
            syncStreamMusicVolume(spkVol);
            hal.applyDualAudio(true, delay, spkVol);
            ensureCaptureRunning();
        } else if (ControlPrefs.MODE_ALICE.equals(mode)) {
            hal.setSpeakerDelayMs(0);
            hal.setSpeakerMuted(true);
            syncStreamMusicVolume(prefs.getAliceVolume());
            hal.setSpeakerMuted(true);
            ensureCaptureRunning();
        } else {
            streamer.stop();
            syncStreamMusicVolume(spkVol);
            hal.setSpeakerMuted(false);
            hal.setSpeakerVolume(spkVol);
            hal.setSpeakerDelayMs(0);
        }
    }

    private void syncStreamMusicVolume(int pct) {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int target = Math.round((ControlPrefs.clamp(pct, 0, 100) / 100f) * max);
        markInternalVolSync();
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
    }

    private void ensureCaptureRunning() {
        if (streamer.isCapturing()) return;
        if (requestingProjection) return;
        requestingProjection = true;
        Intent i = new Intent(this, ProjectionActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            startActivity(i);
        } catch (Throwable t) {
            requestingProjection = false;
            Log.e(TAG, "cannot launch ProjectionActivity", t);
            scheduleProjectionRetry();
            return;
        }
        handler.removeCallbacks(clearReqProj);
        handler.postDelayed(clearReqProj, 5000L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        applyScreenDimMain(0);
        try { unregisterReceiver(volumeReceiver); } catch (Throwable ignored) {}
        if (streamer != null) {
            streamer.setOnProjectionRevoked(null);
            streamer.stop();
        }
        if (mcp != null) {
            mcp.stop();
        }
        activeMcp = null;
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "Q13W Control", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(this, CH_ID)
            .setSmallIcon(R.drawable.icon)
            .setContentTitle("q13w control")
            .setContentText("mcp :" + prefs.getPort() + " · звук")
            .setOngoing(true)
            .build();
    }
}

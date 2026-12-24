package local.q13w.control;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

// foreground service hosting mcp server, hardware hal, and playback capture streamer
public class ControlService extends Service {
    private static final String TAG = "Q13WControlSvc";
    private static final String CH_ID = "q13w_control_bg";
    private static final int NOTIF_ID = 101;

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

    static TvAudioHal getHal() {
        if (sharedHal == null) {
            sharedHal = new TvAudioHal();
        }
        return sharedHal;
    }

    static AudioStreamer getStreamer(Context ctx) {
        if (sharedStreamer == null) {
            sharedStreamer = new AudioStreamer(new ControlPrefs(ctx));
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
        svc.requestingProjection = false;
        if (resultCode != Activity.RESULT_OK || data == null) {
            Log.w(TAG, "projection denied or cancelled: " + resultCode);
            return;
        }
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) return;
            MediaProjection mp = mpm.getMediaProjection(resultCode, data);
            if (mp != null && svc.prefs.isStreamWanted()) {
                svc.streamer.start(mp);
            }
        } catch (Throwable t) {
            Log.e(TAG, "getMediaProjection failed", t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = new ControlPrefs(this);
        hal = getHal();
        streamer = getStreamer(this);
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);

        mcp = new McpServer(this, prefs, hal);
        mcp.start();
        activeMcp = mcp;

        handler.postDelayed(this::applyAudioMode, 400L);
    }

    void applyAudioMode() {
        String mode = prefs.getAudioMode();
        int delay = prefs.getDelayMs();
        int spkVol = prefs.getSpeakerVolume();
        Log.i(TAG, "applyAudioMode mode=" + mode + " delay=" + delay + " spkVol=" + spkVol);

        if (ControlPrefs.MODE_BOTH.equals(mode)) {
            hal.applyDualAudio(true, delay, spkVol);
            ensureCaptureRunning();
        } else if (ControlPrefs.MODE_ALICE.equals(mode)) {
            hal.setSpeakerDelayMs(0);
            hal.setSpeakerMuted(true);
            ensureCaptureRunning();
        } else {
            streamer.stop();
            hal.setSpeakerDelayMs(0);
            hal.setSpeakerVolume(spkVol);
            hal.setSpeakerMuted(false);
        }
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
        }
        handler.postDelayed(() -> requestingProjection = false, 5000L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (streamer != null) {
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

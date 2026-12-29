package local.q13w.control;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

// minimalist obsidian hardware-instrument tv ui for q13w control
public class MainActivity extends Activity {
    private static final int BG = 0xFF0B0B0C;
    private static final int PANEL = 0xFF121316;
    private static final int SURFACE = 0xFF16181C;
    private static final int SURFACE_FOCUS = 0xFF1E2026;
    private static final int BORDER = 0xFF25272C;
    private static final int TEXT = 0xFFF0F0F2;
    private static final int MUTED = 0xFF7D828C;
    private static final int DIM = 0xFF555961;
    private static final int LIVE = 0xFF34D399;
    private static final int IDLE = 0xFFE5A93B;
    private static final int ERR = 0xFFE06C75;

    private ControlPrefs prefs;
    private TvAudioHal hal;
    private AudioStreamer streamer;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private View statusDot;
    private int lastDotColor;
    private TextView modeBothBtn, modeAliceBtn, modeProjBtn;
    private SliderRow delayRow, spkVolRow, aliceVolRow;
    private TextView testBtn;
    private TextView vMode, vCapture, vStream, vI2s, vLight, vTarget, vMcp, vCmd;
    private volatile boolean testing;

    private interface StepListener {
        void onStep(int delta);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateControls();
            refreshTelemetry();
            handler.postDelayed(this, 1000L);
        }
    };

    private final class SliderRow extends LinearLayout {
        final TextView valueView;
        final TrackView track;
        int min, max, value;
        boolean focused;
        final View bar;

        SliderRow(String label, int min, int max, int step, StepListener onStep) {
            super(MainActivity.this);
            this.min = min;
            this.max = max;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setPadding(0, 0, dp(20), 0);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72));
            lp.bottomMargin = dp(10);
            setLayoutParams(lp);

            bar = new View(MainActivity.this);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(3), dp(36));
            bp.rightMargin = dp(16);
            bar.setLayoutParams(bp);
            addView(bar);

            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout top = new LinearLayout(MainActivity.this);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView lbl = makeText(label, 16, TEXT, false);
            lbl.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            valueView = makeText("", 16, TEXT, true);
            valueView.setTypeface(Typeface.MONOSPACE);
            top.addView(lbl);
            top.addView(valueView);
            col.addView(top);

            track = new TrackView();
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14));
            tp.topMargin = dp(8);
            track.setLayoutParams(tp);
            col.addView(track);

            addView(col);
            updateStyle();

            setOnFocusChangeListener((v, hasFocus) -> {
                focused = hasFocus;
                updateStyle();
            });
            setOnKeyListener((v, code, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                int mult = ev.getRepeatCount() >= 3 ? 4 : 1;
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    onStep.onStep(-step * mult);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    onStep.onStep(step * mult);
                    return true;
                }
                return false;
            });
        }

        void setValue(int v, String display) {
            this.value = v;
            valueView.setText(display);
            track.invalidate();
        }

        private void updateStyle() {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(focused ? SURFACE_FOCUS : SURFACE);
            bg.setCornerRadius(dp(10));
            bg.setStroke(dp(1), focused ? 0xFF3A3E47 : BORDER);
            setBackground(bg);
            bar.setBackgroundColor(focused ? TEXT : 0x00000000);
        }

        private final class TrackView extends View {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            TrackView() {
                super(MainActivity.this);
            }

            @Override
            protected void onDraw(Canvas c) {
                float w = getWidth();
                float pad = dp(6);
                float usable = Math.max(1f, w - 2f * pad);
                float h = dp(3);
                float cy = getHeight() / 2f;
                float r = h / 2f;
                paint.setColor(0xFF2B2E35);
                c.drawRoundRect(pad, cy - r, pad + usable, cy + r, r, r, paint);
                float frac = max > min ? (float) (value - min) / (max - min) : 0f;
                if (frac < 0f) frac = 0f;
                if (frac > 1f) frac = 1f;
                float x = pad + frac * usable;
                paint.setColor(focused ? TEXT : 0xFF8C929E);
                if (x > pad) {
                    c.drawRoundRect(pad, cy - r, x, cy + r, r, r, paint);
                }
                paint.setColor(focused ? TEXT : 0xFFC8CCD4);
                c.drawCircle(x, cy, focused ? dp(5) : dp(4), paint);
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new ControlPrefs(this);
        hal = ControlService.getHal();
        streamer = ControlService.getStreamer(this);
        startForegroundService(new Intent(this, ControlService.class));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(48), dp(34), dp(48), dp(26));

        // header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(26));

        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotLp.rightMargin = dp(12);
        statusDot.setLayoutParams(dotLp);
        setDotColor(IDLE);
        header.addView(statusDot);

        TextView title = makeText("q13w control", 24, TEXT, true);
        header.addView(title);

        TextView ver = makeText("  " + ControlService.VERSION, 14, DIM, false);
        ver.setTypeface(Typeface.MONOSPACE);
        header.addView(ver);

        root.addView(header);

        // two-column body
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // left column: controls
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1.45f);
        leftLp.rightMargin = dp(28);
        left.setLayoutParams(leftLp);

        TextView modeLabel = makeText("вывод звука", 12, MUTED, false);
        modeLabel.setPadding(dp(2), 0, 0, dp(8));
        left.addView(modeLabel);

        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        segLp.bottomMargin = dp(20);
        seg.setLayoutParams(segLp);

        modeBothBtn = makeSegBtn("оба", () -> setMode(ControlPrefs.MODE_BOTH), 0);
        modeAliceBtn = makeSegBtn("алиса", () -> setMode(ControlPrefs.MODE_ALICE), dp(8));
        modeProjBtn = makeSegBtn("проектор", () -> setMode(ControlPrefs.MODE_PROJECTOR), dp(8));
        seg.addView(modeBothBtn);
        seg.addView(modeAliceBtn);
        seg.addView(modeProjBtn);
        left.addView(seg);

        delayRow = new SliderRow("задержка проектора", 0, ControlPrefs.MAX_DELAY_MS, 5, this::stepDelay);
        spkVolRow = new SliderRow("громкость проектора", 0, 100, 2, this::stepSpkVol);
        aliceVolRow = new SliderRow("громкость алисы", 0, 100, 5, this::stepAliceVol);

        left.addView(delayRow);
        left.addView(spkVolRow);
        left.addView(aliceVolRow);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        actLp.topMargin = dp(10);
        actions.setLayoutParams(actLp);

        testBtn = makeActionBtn("тест", this::runSyncTest, 0);
        TextView lightBtn = makeActionBtn("свет и шум", () -> startActivity(new Intent(this, LightActivity.class)), dp(8));
        TextView btBtn = makeActionBtn("bluetooth", () -> AppLauncher.openApp(this, "bluetooth"), dp(8));
        TextView resetBtn = makeActionBtn("сброс", this::resetDefaults, dp(8));
        actions.addView(testBtn);
        actions.addView(lightBtn);
        actions.addView(btBtn);
        actions.addView(resetBtn);
        left.addView(actions);

        // deterministic d-pad focus graph
        modeBothBtn.setId(View.generateViewId());
        modeAliceBtn.setId(View.generateViewId());
        modeProjBtn.setId(View.generateViewId());
        delayRow.setId(View.generateViewId());
        spkVolRow.setId(View.generateViewId());
        aliceVolRow.setId(View.generateViewId());
        testBtn.setId(View.generateViewId());
        lightBtn.setId(View.generateViewId());
        btBtn.setId(View.generateViewId());
        resetBtn.setId(View.generateViewId());

        modeBothBtn.setNextFocusLeftId(modeBothBtn.getId());
        modeBothBtn.setNextFocusRightId(modeAliceBtn.getId());
        modeAliceBtn.setNextFocusLeftId(modeBothBtn.getId());
        modeAliceBtn.setNextFocusRightId(modeProjBtn.getId());
        modeProjBtn.setNextFocusLeftId(modeAliceBtn.getId());
        modeProjBtn.setNextFocusRightId(modeProjBtn.getId());

        modeBothBtn.setNextFocusUpId(modeBothBtn.getId());
        modeAliceBtn.setNextFocusUpId(modeAliceBtn.getId());
        modeProjBtn.setNextFocusUpId(modeProjBtn.getId());
        modeBothBtn.setNextFocusDownId(delayRow.getId());
        modeAliceBtn.setNextFocusDownId(delayRow.getId());
        modeProjBtn.setNextFocusDownId(delayRow.getId());

        delayRow.setNextFocusUpId(modeBothBtn.getId());
        delayRow.setNextFocusDownId(spkVolRow.getId());
        delayRow.setNextFocusLeftId(delayRow.getId());
        delayRow.setNextFocusRightId(delayRow.getId());

        spkVolRow.setNextFocusUpId(delayRow.getId());
        spkVolRow.setNextFocusDownId(aliceVolRow.getId());
        spkVolRow.setNextFocusLeftId(spkVolRow.getId());
        spkVolRow.setNextFocusRightId(spkVolRow.getId());

        aliceVolRow.setNextFocusUpId(spkVolRow.getId());
        aliceVolRow.setNextFocusDownId(testBtn.getId());
        aliceVolRow.setNextFocusLeftId(aliceVolRow.getId());
        aliceVolRow.setNextFocusRightId(aliceVolRow.getId());

        testBtn.setNextFocusUpId(aliceVolRow.getId());
        lightBtn.setNextFocusUpId(aliceVolRow.getId());
        btBtn.setNextFocusUpId(aliceVolRow.getId());
        resetBtn.setNextFocusUpId(aliceVolRow.getId());
        testBtn.setNextFocusDownId(testBtn.getId());
        lightBtn.setNextFocusDownId(lightBtn.getId());
        btBtn.setNextFocusDownId(btBtn.getId());
        resetBtn.setNextFocusDownId(resetBtn.getId());

        testBtn.setNextFocusLeftId(testBtn.getId());
        testBtn.setNextFocusRightId(lightBtn.getId());
        lightBtn.setNextFocusLeftId(testBtn.getId());
        lightBtn.setNextFocusRightId(btBtn.getId());
        btBtn.setNextFocusLeftId(lightBtn.getId());
        btBtn.setNextFocusRightId(resetBtn.getId());
        resetBtn.setNextFocusLeftId(btBtn.getId());
        resetBtn.setNextFocusRightId(resetBtn.getId());

        body.addView(left);

        // right column: telemetry card
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(22), dp(20), dp(22), dp(20));
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(PANEL);
        rbg.setCornerRadius(dp(12));
        rbg.setStroke(dp(1), BORDER);
        right.setBackground(rbg);
        right.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView teleTitle = makeText("состояние", 12, MUTED, false);
        teleTitle.setPadding(0, 0, 0, dp(12));
        right.addView(teleTitle);

        vMode = addStatRow(right, "вывод");
        vCapture = addStatRow(right, "захват");
        vStream = addStatRow(right, "поток");
        vI2s = addStatRow(right, "i2s0");
        vLight = addStatRow(right, "свет");
        vTarget = addStatRow(right, "алиса");
        vMcp = addStatRow(right, "mcp");
        vCmd = addStatRow(right, "команда");

        body.addView(right);
        root.addView(body);

        // footer
        TextView hint = makeText("стрелки - выбор и шаг   ·   ok - переключить", 12, DIM, false);
        hint.setPadding(0, dp(16), 0, 0);
        root.addView(hint);

        setContentView(root);
        updateControls();
        refreshTelemetry();
        modeBothBtn.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateControls();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    private void setMode(String mode) {
        prefs.setAudioMode(mode);
        ControlService.applyCurrentMode(this);
        updateControls();
        refreshTelemetry();
    }

    private void stepDelay(int delta) {
        if (!ControlPrefs.MODE_BOTH.equals(prefs.getAudioMode())) {
            return;
        }
        int next = ControlPrefs.clamp(prefs.getDelayMs() + delta, 0, ControlPrefs.MAX_DELAY_MS);
        prefs.setDelayMs(next);
        hal.setSpeakerDelayMs(next);
        updateControls();
        refreshTelemetry();
    }

    private void stepSpkVol(int delta) {
        int next = ControlPrefs.clamp(prefs.getSpeakerVolume() + delta, 0, 100);
        prefs.setSpeakerVolume(next);
        prefs.saveVolumeAnchor(next, prefs.getAliceVolume());
        if (!ControlPrefs.MODE_ALICE.equals(prefs.getAudioMode())) {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                int target = Math.round((next / 100f) * max);
                ControlService.markInternalVolSync();
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            }
            hal.setSpeakerVolume(next);
            if (ControlPrefs.MODE_BOTH.equals(prefs.getAudioMode())) {
                hal.setSpeakerDelayMs(prefs.getDelayMs());
            } else {
                hal.setSpeakerDelayMs(0);
            }
        }
        updateControls();
        refreshTelemetry();
    }

    private void stepAliceVol(int delta) {
        int next = ControlPrefs.clamp(prefs.getAliceVolume() + delta, 0, 100);
        prefs.setAliceVolume(next);
        prefs.saveVolumeAnchor(prefs.getSpeakerVolume(), next);
        if (ControlPrefs.MODE_ALICE.equals(prefs.getAudioMode())) {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                int target = Math.round((next / 100f) * max);
                ControlService.markInternalVolSync();
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            }
            hal.setSpeakerMuted(true);
        }
        updateControls();
        refreshTelemetry();
    }

    private void resetDefaults() {
        prefs.resetDefaults();
        ControlService.applyCurrentMode(this);
        updateControls();
        refreshTelemetry();
    }

    private void runSyncTest() {
        if (testing) return;
        testing = true;
        testBtn.setText("идёт...");
        new Thread(() -> {
            boolean ok = hal.playSyncTest();
            handler.post(() -> {
                testing = false;
                testBtn.setText(ok ? "тест" : "ошибка");
                refreshTelemetry();
            });
        }, "q13w-sync-test").start();
    }

    private void updateControls() {
        String mode = prefs.getAudioMode();
        styleSeg(modeBothBtn, ControlPrefs.MODE_BOTH.equals(mode), modeBothBtn.isFocused());
        styleSeg(modeAliceBtn, ControlPrefs.MODE_ALICE.equals(mode), modeAliceBtn.isFocused());
        styleSeg(modeProjBtn, ControlPrefs.MODE_PROJECTOR.equals(mode), modeProjBtn.isFocused());

        if (ControlPrefs.MODE_BOTH.equals(mode)) {
            delayRow.setValue(prefs.getDelayMs(), prefs.getDelayMs() + " мс");
        } else {
            delayRow.setValue(0, "0 мс · авто");
        }
        spkVolRow.setValue(prefs.getSpeakerVolume(), prefs.getSpeakerVolume() + " / 100");
        aliceVolRow.setValue(prefs.getAliceVolume(), prefs.getAliceVolume() + " / 100");
    }

    private void refreshTelemetry() {
        TvAudioHal.Status st = hal.readStatus(this);
        String mode = prefs.getAudioMode();
        boolean cap = streamer.isCapturing();
        boolean stream = streamer.isStreaming();
        String err = streamer.getLastError();
        boolean mcpUp = ControlService.activeMcp != null && ControlService.activeMcp.isRunning();

        if (!err.isEmpty() || !st.halAvailable) {
            setDotColor(ERR);
        } else if (stream) {
            setDotColor(LIVE);
        } else {
            setDotColor(IDLE);
        }

        vMode.setText(ControlPrefs.MODE_BOTH.equals(mode) ? "проектор + алиса"
            : (ControlPrefs.MODE_ALICE.equals(mode) ? "только алиса" : "только проектор"));
        vCapture.setText(!err.isEmpty() ? err : (cap ? "активен · 48 кгц" : "выключен"));
        vCapture.setTextColor(!err.isEmpty() ? ERR : (cap ? TEXT : MUTED));
        vStream.setText(stream ? ("идёт · " + streamer.getPacketsSent()) : ("тишина · " + streamer.getPacketsSent()));
        vStream.setTextColor(stream ? LIVE : MUTED);
        vI2s.setText(String.format(Locale.US, "%s · %d мс · %s дб",
            st.i2sMuted ? "mute" : "вкл", st.i2sDelayMs, st.i2sPreciDb));
        int bm = TvAudioHal.getBrightModel(this);
        int lp = hal.getDisplayBacklightPwm();
        String bName = bm == TvAudioHal.BRIGHT_MODEL_QUIET ? "тихий" : TvAudioHal.noiseModeLabel(bm);
        int lPct = (bm == TvAudioHal.BRIGHT_MODEL_QUIET && lp >= 0)
            ? ControlPrefs.clamp(Math.round((lp * (float) TvAudioHal.QUIET_MAX_PCT) / TvAudioHal.QUIET_MAX_PWM), 1, TvAudioHal.QUIET_MAX_PCT)
            : TvAudioHal.pwmToPct(lp);
        vLight.setText(lp >= 0
            ? String.format(Locale.US, "%s · %d%% (%d)", bName, lPct, lp)
            : bName);
        vTarget.setText(prefs.getRxHost() + ":" + prefs.getRxPort());
        vMcp.setText(":" + prefs.getPort() + (mcpUp ? " · " + Channels.ALL.size() + " кан." : " · off"));
        vCmd.setText(prefs.getLastCommand());
    }

    private void setDotColor(int color) {
        if (lastDotColor == color) return;
        lastDotColor = color;
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        statusDot.setBackground(d);
    }

    private TextView makeSegBtn(String label, Runnable onOk, int marginLeft) {
        TextView tv = makeText(label, 15, TEXT, true);
        tv.setGravity(Gravity.CENTER);
        tv.setFocusable(true);
        tv.setFocusableInTouchMode(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lp.leftMargin = marginLeft;
        tv.setLayoutParams(lp);
        tv.setOnFocusChangeListener((v, f) -> updateControls());
        tv.setOnClickListener(v -> onOk.run());
        tv.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN
                    && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
                onOk.run();
                return true;
            }
            return false;
        });
        return tv;
    }

    private void styleSeg(TextView tv, boolean selected, boolean focused) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(8));
        if (selected) {
            d.setColor(TEXT);
            tv.setTextColor(BG);
        } else {
            d.setColor(focused ? SURFACE_FOCUS : SURFACE);
            tv.setTextColor(focused ? TEXT : MUTED);
        }
        d.setStroke(dp(focused ? 2 : 1), focused ? TEXT : BORDER);
        tv.setBackground(d);
    }

    private TextView makeActionBtn(String label, Runnable onOk, int marginLeft) {
        TextView tv = makeText(label, 13, MUTED, false);
        tv.setGravity(Gravity.CENTER);
        tv.setFocusable(true);
        tv.setFocusableInTouchMode(true);
        tv.setPadding(dp(14), 0, dp(14), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lp.leftMargin = marginLeft;
        tv.setLayoutParams(lp);
        Runnable style = () -> {
            boolean f = tv.isFocused();
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(8));
            d.setColor(f ? SURFACE_FOCUS : PANEL);
            d.setStroke(dp(1), f ? TEXT : BORDER);
            tv.setBackground(d);
            tv.setTextColor(f ? TEXT : MUTED);
        };
        style.run();
        tv.setOnFocusChangeListener((v, f) -> style.run());
        tv.setOnClickListener(v -> onOk.run());
        tv.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN
                    && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
                onOk.run();
                return true;
            }
            return false;
        });
        return tv;
    }

    private TextView addStatRow(LinearLayout parent, String key) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(7), 0, dp(7));
        TextView k = makeText(key, 13, MUTED, false);
        k.setLayoutParams(new LinearLayout.LayoutParams(dp(92), LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView v = makeText("-", 13, TEXT, false);
        v.setTypeface(Typeface.MONOSPACE);
        v.setGravity(Gravity.END);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(k);
        row.addView(v);
        parent.addView(row);

        View sep = new View(this);
        sep.setBackgroundColor(0xFF1D1F24);
        sep.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        parent.addView(sep);
        return v;
    }

    private TextView makeText(String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}

package local.q13w.control;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

// built-in obsidian tv panel for led brightness, nla quiet dimming, picture params, and fan telemetry
public class LightActivity extends Activity {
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
    private final Handler handler = new Handler(Looper.getMainLooper());

    private View statusDot;
    private int lastDotColor;
    private TextView modeBadge;
    private TextView sectionHint;
    private SliderRow ledRow, pqBriRow, contrastRow;
    private TextView dynBtn, hdrBtn, noiseBtn, resetBtn;
    private TextView vNoise, vLed, vFans, vTemp, vNla, vDyn, vHdr;

    private boolean lastQuietMode;
    private int lastLedPct = 30;
    private int lastPqBri = 50;
    private int lastContrast = 50;
    private boolean lastDynBl;
    private boolean lastHdr;

    private interface StepListener {
        void onStep(int delta);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshState();
            handler.postDelayed(this, 1000L);
        }
    };

    private final class SliderRow extends LinearLayout {
        final TextView valueView;
        final TrackView track;
        int min, max, value, step;
        boolean focused;
        final View bar;

        SliderRow(String label, int min, int max, int step, StepListener onStep) {
            super(LightActivity.this);
            this.min = min;
            this.max = max;
            this.step = step;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setPadding(0, 0, dp(20), 0);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72));
            lp.bottomMargin = dp(10);
            setLayoutParams(lp);

            bar = new View(LightActivity.this);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(3), dp(36));
            bp.rightMargin = dp(16);
            bar.setLayoutParams(bp);
            addView(bar);

            LinearLayout col = new LinearLayout(LightActivity.this);
            col.setOrientation(VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout top = new LinearLayout(LightActivity.this);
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
                    onStep.onStep(-SliderRow.this.step * mult);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    onStep.onStep(SliderRow.this.step * mult);
                    return true;
                }
                return false;
            });
        }

        void setRange(int min, int max, int step) {
            this.min = min;
            this.max = max;
            this.step = step;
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
                super(LightActivity.this);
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

        TextView title = makeText("свет и шум", 24, TEXT, true);
        header.addView(title);

        modeBadge = makeText("", 13, MUTED, false);
        modeBadge.setTypeface(Typeface.MONOSPACE);
        modeBadge.setPadding(dp(12), dp(4), dp(12), dp(4));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = dp(16);
        modeBadge.setLayoutParams(badgeLp);
        header.addView(modeBadge);

        root.addView(header);

        // two-column body
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // left column: sliders + actions
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1.45f);
        leftLp.rightMargin = dp(28);
        left.setLayoutParams(leftLp);

        sectionHint = makeText("загрузка...", 12, MUTED, false);
        sectionHint.setPadding(dp(2), 0, 0, dp(10));
        left.addView(sectionHint);

        ledRow = new SliderRow("яркость лампы (led)", 1, 30, 1, this::stepLed);
        pqBriRow = new SliderRow("яркость картинки (pq)", 0, 100, 2, this::stepPqBri);
        contrastRow = new SliderRow("контраст", 0, 100, 2, this::stepContrast);

        left.addView(ledRow);
        left.addView(pqBriRow);
        left.addView(contrastRow);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        actLp.topMargin = dp(10);
        actions.setLayoutParams(actLp);

        dynBtn = makeActionBtn("динам.: выкл", this::toggleDynamicBl, 0);
        hdrBtn = makeActionBtn("hdr: выкл", this::toggleHdr, dp(8));
        noiseBtn = makeActionBtn("режим шума", () -> AppLauncher.openApp(this, "light_system"), dp(8));
        resetBtn = makeActionBtn("сброс", this::resetLight, dp(8));
        actions.addView(dynBtn);
        actions.addView(hdrBtn);
        actions.addView(noiseBtn);
        actions.addView(resetBtn);
        left.addView(actions);

        // deterministic d-pad focus graph
        ledRow.setId(View.generateViewId());
        pqBriRow.setId(View.generateViewId());
        contrastRow.setId(View.generateViewId());
        dynBtn.setId(View.generateViewId());
        hdrBtn.setId(View.generateViewId());
        noiseBtn.setId(View.generateViewId());
        resetBtn.setId(View.generateViewId());

        ledRow.setNextFocusUpId(ledRow.getId());
        ledRow.setNextFocusDownId(pqBriRow.getId());
        ledRow.setNextFocusLeftId(ledRow.getId());
        ledRow.setNextFocusRightId(ledRow.getId());

        pqBriRow.setNextFocusUpId(ledRow.getId());
        pqBriRow.setNextFocusDownId(contrastRow.getId());
        pqBriRow.setNextFocusLeftId(pqBriRow.getId());
        pqBriRow.setNextFocusRightId(pqBriRow.getId());

        contrastRow.setNextFocusUpId(pqBriRow.getId());
        contrastRow.setNextFocusDownId(dynBtn.getId());
        contrastRow.setNextFocusLeftId(contrastRow.getId());
        contrastRow.setNextFocusRightId(contrastRow.getId());

        dynBtn.setNextFocusUpId(contrastRow.getId());
        hdrBtn.setNextFocusUpId(contrastRow.getId());
        noiseBtn.setNextFocusUpId(contrastRow.getId());
        resetBtn.setNextFocusUpId(contrastRow.getId());
        dynBtn.setNextFocusDownId(dynBtn.getId());
        hdrBtn.setNextFocusDownId(hdrBtn.getId());
        noiseBtn.setNextFocusDownId(noiseBtn.getId());
        resetBtn.setNextFocusDownId(resetBtn.getId());

        dynBtn.setNextFocusLeftId(dynBtn.getId());
        dynBtn.setNextFocusRightId(hdrBtn.getId());
        hdrBtn.setNextFocusLeftId(dynBtn.getId());
        hdrBtn.setNextFocusRightId(noiseBtn.getId());
        noiseBtn.setNextFocusLeftId(hdrBtn.getId());
        noiseBtn.setNextFocusRightId(resetBtn.getId());
        resetBtn.setNextFocusLeftId(noiseBtn.getId());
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

        vNoise = addStatRow(right, "режим шума");
        vLed = addStatRow(right, "лампа led");
        vFans = addStatRow(right, "вентиляторы");
        vTemp = addStatRow(right, "температура");
        vNla = addStatRow(right, "кривая nla");
        vDyn = addStatRow(right, "динам. свет");
        vHdr = addStatRow(right, "hdr");

        body.addView(right);
        root.addView(body);

        // footer
        TextView hint = makeText("стрелки - выбор и шаг   ·   ok - переключить   ·   назад - звук", 12, DIM, false);
        hint.setPadding(0, dp(16), 0, 0);
        root.addView(hint);

        setContentView(root);
        refreshState();
        ledRow.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ControlService.syncLightNow(this);
        refreshState();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    private void stepLed(int delta) {
        if (lastQuietMode) {
            int next = ControlPrefs.clamp(lastLedPct + delta, 1, TvAudioHal.QUIET_MAX_PCT);
            if (hal.setQuietLedPct(next)) {
                prefs.setQuietLedPct(next);
                prefs.setNlaCustomActive(next < TvAudioHal.QUIET_MAX_PCT);
                prefs.setLastCommand("light quiet " + next + "%");
                lastLedPct = next;
            }
        } else {
            int next = ControlPrefs.clamp(lastLedPct + delta, 1, 100);
            if (hal.setNormalLedPct(this, next)) {
                prefs.setNormalLedPct(next);
                prefs.setNlaCustomActive(false);
                prefs.setLastCommand("light " + next + "%");
                lastLedPct = next;
            }
        }
        refreshState();
    }

    private void stepPqBri(int delta) {
        int next = ControlPrefs.clamp(lastPqBri + delta, 0, 100);
        if (hal.setPqBrightness(next)) {
            lastPqBri = next;
            prefs.setLastCommand("pq bri " + next);
        }
        refreshState();
    }

    private void stepContrast(int delta) {
        int next = ControlPrefs.clamp(lastContrast + delta, 0, 100);
        if (hal.setContrast(next)) {
            lastContrast = next;
            prefs.setLastCommand("contrast " + next);
        }
        refreshState();
    }

    private void toggleDynamicBl() {
        if (lastQuietMode) {
            prefs.setLastCommand("dynbl blocked in quiet");
            refreshState();
            return;
        }
        boolean next = !lastDynBl;
        if (hal.setDynamicBlEnabled(this, next)) {
            lastDynBl = next;
            prefs.setLastCommand("dynbl " + (next ? "on" : "off"));
        }
        refreshState();
    }

    private void toggleHdr() {
        boolean next = !lastHdr;
        if (hal.setHdrEnabled(next)) {
            lastHdr = next;
            prefs.setLastCommand("hdr " + (next ? "on" : "off"));
        }
        refreshState();
    }

    private void resetLight() {
        if (lastQuietMode) {
            hal.setQuietLedPct(TvAudioHal.QUIET_MAX_PCT);
        } else {
            hal.restoreStockBacklightNla();
            hal.setDynamicBlEnabled(this, false);
        }
        prefs.resetLightPrefs();
        hal.setPqBrightness(50);
        hal.setContrast(50);
        prefs.setLastCommand("light reset");
        refreshState();
    }

    private void refreshState() {
        TvAudioHal.LightStatus ls = hal.readLightStatus(this);
        lastQuietMode = ls.quietMode;
        if (ls.pqBrightness >= 0) lastPqBri = ls.pqBrightness;
        if (ls.contrast >= 0) lastContrast = ls.contrast;
        lastDynBl = ls.dynamicBl;
        lastHdr = ls.hdrEnabled;

        if (!ls.halAvailable) {
            setDotColor(ERR);
        } else if (ls.quietMode) {
            setDotColor(LIVE);
        } else {
            setDotColor(IDLE);
        }

        // header badge
        String badgeText = ls.noiseModeName + (ls.highAltitude ? " · высокогорье" : "");
        modeBadge.setText(badgeText);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(6));
        badgeBg.setColor(PANEL);
        badgeBg.setStroke(dp(1), ls.quietMode ? 0xFF1F5D47 : BORDER);
        modeBadge.setBackground(badgeBg);
        modeBadge.setTextColor(ls.quietMode ? LIVE : MUTED);

        // section hint + led slider
        if (ls.quietMode) {
            sectionHint.setText("тихий режим: шум зафиксирован (quiet), яркость 1-30%");
            ledRow.setRange(1, TvAudioHal.QUIET_MAX_PCT, 1);
            int pct = ls.ledPct >= 1 ? ls.ledPct : prefs.getQuietLedPct();
            lastLedPct = pct;
            String disp = pct >= TvAudioHal.QUIET_MAX_PCT
                ? (pct + "% · сток")
                : (pct + "% · pwm " + (ls.ledPwm >= 0 ? ls.ledPwm : Math.round(pct * 76f / 30f)));
            ledRow.setValue(pct, disp);
        } else {
            sectionHint.setText("режим " + ls.noiseModeName + ": яркость лампы 1-100%");
            ledRow.setRange(1, 100, 2);
            int pct = ls.ledPct >= 1 ? ls.ledPct : prefs.getNormalLedPct();
            lastLedPct = pct;
            String disp = ls.ledPwm >= 0 ? (pct + "% · pwm " + ls.ledPwm) : (pct + "%");
            ledRow.setValue(pct, disp);
        }

        pqBriRow.setValue(lastPqBri, lastPqBri + " / 100");
        contrastRow.setValue(lastContrast, lastContrast + " / 100");

        dynBtn.setText(ls.quietMode
            ? "динам.: нет в тихом"
            : ("динам.: " + (ls.dynamicBl ? "вкл" : "выкл")));
        hdrBtn.setText("hdr: " + (ls.hdrEnabled ? "вкл" : "выкл"));
        styleActionBtn(dynBtn, dynBtn.isFocused(), ls.quietMode);
        styleActionBtn(hdrBtn, hdrBtn.isFocused(), false);
        styleActionBtn(noiseBtn, noiseBtn.isFocused(), false);
        styleActionBtn(resetBtn, resetBtn.isFocused(), false);

        // telemetry rows
        vNoise.setText(ls.noiseModeName + (ls.highAltitude ? " · гора" : ""));
        vNoise.setTextColor(ls.quietMode ? LIVE : TEXT);
        vLed.setText(ls.ledPwm >= 0
            ? String.format(Locale.US, "%d / 255 · %d%%", ls.ledPwm, ls.ledPct)
            : "-");
        String fanTxt = (ls.fan1Pwm >= 0 || ls.fan2Pwm >= 0)
            ? String.format(Locale.US, "%d / %d%s", ls.fan1Pwm, ls.fan2Pwm, ls.quietMode ? " · тихий" : "")
            : "-";
        vFans.setText(fanTxt);
        vTemp.setText(String.format(Locale.US, "%s / %s · чип %s",
            fmtTemp(ls.temp1), fmtTemp(ls.temp2), fmtTemp(ls.chipTemp)));
        if (ls.nlaCustom) {
            vNla.setText(String.format(Locale.US, "тихий · %d%% (%d)", lastLedPct, ls.nlaPoints[1]));
            vNla.setTextColor(LIVE);
        } else {
            vNla.setText(ls.quietMode ? "сток (quiet)" : "сток");
            vNla.setTextColor(MUTED);
        }
        vDyn.setText(ls.quietMode ? "выкл (quiet)" : (ls.dynamicBl ? "вкл" : "выкл"));
        vHdr.setText(ls.hdrEnabled ? "вкл" : "выкл");
    }

    private static String fmtTemp(int t) {
        return t >= 0 ? (t + "°") : "-";
    }

    private void setDotColor(int color) {
        if (lastDotColor == color) return;
        lastDotColor = color;
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        statusDot.setBackground(d);
    }

    private TextView makeActionBtn(String label, Runnable onOk, int marginLeft) {
        TextView tv = makeText(label, 12, MUTED, false);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setFocusable(true);
        tv.setFocusableInTouchMode(true);
        tv.setPadding(dp(10), 0, dp(10), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lp.leftMargin = marginLeft;
        tv.setLayoutParams(lp);
        styleActionBtn(tv, false, false);
        tv.setOnFocusChangeListener((v, f) -> styleActionBtn(tv, f, tv == dynBtn && lastQuietMode));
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

    private void styleActionBtn(TextView tv, boolean focused, boolean dimmed) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(8));
        d.setColor(focused ? SURFACE_FOCUS : PANEL);
        d.setStroke(dp(1), focused ? TEXT : BORDER);
        tv.setBackground(d);
        tv.setTextColor(focused ? TEXT : (dimmed ? DIM : MUTED));
    }

    private TextView addStatRow(LinearLayout parent, String key) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(7), 0, dp(7));
        TextView k = makeText(key, 13, MUTED, false);
        k.setLayoutParams(new LinearLayout.LayoutParams(dp(104), LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView v = makeText("-", 13, TEXT, false);
        v.setTypeface(Typeface.MONOSPACE);
        v.setGravity(Gravity.END);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(k);
        row.addView(v);
        parent.addView(row);

        View sep = new View(this);
        sep.setBackgroundColor(0xFF1D1F24);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        sep.setLayoutParams(slp);
        parent.addView(sep);
        return v;
    }

    private TextView makeText(String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return tv;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}

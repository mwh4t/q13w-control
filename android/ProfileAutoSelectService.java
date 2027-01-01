package local.q13w.control;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// selects default profile on kinopoisk picker and restores previous app after airscreen/miracast
public class ProfileAutoSelectService extends AccessibilityService {
    private static final String TAG = "Q13WProfileAuto";
    private static final String PKG_KINOPOISK = "ru.kinopoisk.tv";
    private static final String PKG_AIRSCREEN = "com.ionitech.airscreen";
    private static final String PKG_MIRACAST = "com.huanglong.miracast";
    private static final long ARM_WINDOW_MS = 18000L;
    private static final long CAST_RETURN_DEBOUNCE_MS = 400L;
    private static final long MIRACAST_FALLBACK_DELAY_MS = 650L;
    private static final long MANUAL_CAST_GRACE_MS = 4000L;
    private static final long[] KP_RETRY_DELAYS_MS = {500L, 1300L, 2500L};
    private static final String[] KP_SKIP_WORDS = {
        "детск", "ребен", "ребён", "добав", "войти", "настрой", "управл", "сменить", "выйти", "кто смотрит"
    };

    static volatile ProfileAutoSelectService instance;

    private ControlPrefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile String armedPkg = "";
    private volatile long armedAtMs;
    private volatile long armedUntilMs;
    private volatile boolean handledThisArm;
    private volatile String pendingChannelUri;
    private volatile boolean replayedThisArm;
    private volatile String lastPkg = "";
    private volatile String lastClass = "";
    private volatile long lastActionMs;
    private volatile long lastEventMs;

    private String lastExternalPkg = "";
    private String lastExternalClass = "";
    private long lastExternalAtMs;
    private String currentWindowPkg = "";
    private boolean castActiveFromBg;
    private String castReturnPkg;
    private String castReturnClass;
    private boolean manualAirScreenOpen;
    private long manualAirScreenOpenedAtMs;
    private boolean miracastActive;
    private String miracastReturnPkg;
    private String miracastReturnClass;
    private Runnable pendingCastReturn;
    private Runnable pendingMiracastReturn;
    private Runnable pendingMiracastFallback;
    private String miracastFallbackTargetPkg;

    private final List<Runnable> pendingChecks = new ArrayList<>();

    static boolean isActive() {
        return instance != null;
    }

    static void armForKinopoisk(String channelUri) {
        ProfileAutoSelectService svc = instance;
        if (svc != null) {
            svc.main.post(() -> svc.armInternal(channelUri));
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new ControlPrefs(this);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                CharSequence pkgCs = root.getPackageName();
                String pkg = pkgCs == null ? "" : pkgCs.toString();
                root.recycle();
                if (!pkg.isEmpty() && !isIgnoredOverlayPackage(pkg, "")
                        && !PKG_AIRSCREEN.equals(pkg) && !PKG_MIRACAST.equals(pkg)) {
                    lastExternalPkg = pkg;
                    currentWindowPkg = pkg;
                    lastExternalAtMs = SystemClock.elapsedRealtime();
                }
            }
        } catch (Throwable ignored) {}
        Log.i(TAG, "ProfileAutoSelectService connected");
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        clearPendingChecks();
        cancelPendingCastReturn();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private void cancelPendingCastReturn() {
        if (pendingCastReturn != null) {
            main.removeCallbacks(pendingCastReturn);
            pendingCastReturn = null;
        }
        if (pendingMiracastReturn != null) {
            main.removeCallbacks(pendingMiracastReturn);
            pendingMiracastReturn = null;
        }
        if (pendingMiracastFallback != null) {
            main.removeCallbacks(pendingMiracastFallback);
            pendingMiracastFallback = null;
        }
        miracastFallbackTargetPkg = null;
    }

    private void clearPendingChecks() {
        for (Runnable r : pendingChecks) {
            main.removeCallbacks(r);
        }
        pendingChecks.clear();
    }

    private void armInternal(String channelUri) {
        if (prefs == null || !prefs.isAutoProfileEnabled()) return;
        long now = SystemClock.elapsedRealtime();
        clearPendingChecks();
        armedPkg = PKG_KINOPOISK;
        armedAtMs = now;
        armedUntilMs = now + ARM_WINDOW_MS;
        handledThisArm = false;
        pendingChannelUri = (channelUri == null || channelUri.isEmpty()) ? null : channelUri;
        replayedThisArm = false;
        lastPkg = PKG_KINOPOISK;

        scheduleKinopoiskCheck();
        Log.i(TAG, pendingChannelUri == null ? "armed for kinopoisk" : "armed for kinopoisk channel");
    }

    private void scheduleKinopoiskCheck() {
        tryKinopoiskSelect();
        for (long d : KP_RETRY_DELAYS_MS) {
            Runnable r = this::tryKinopoiskSelect;
            pendingChecks.add(r);
            main.postDelayed(r, d);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent ev) {
        if (ev == null || prefs == null) return;
        int evType = ev.getEventType();
        CharSequence pkgCs = ev.getPackageName();
        CharSequence clsCs = ev.getClassName();
        String pkg = pkgCs == null ? "" : pkgCs.toString();
        String cls = clsCs == null ? "" : clsCs.toString();
        long now = SystemClock.elapsedRealtime();

        if (evType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (!PKG_KINOPOISK.equals(pkg) || !prefs.isAutoProfileEnabled()) return;
        }

        if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            handleCastTransition(pkg, cls, now);
        }

        if (!prefs.isAutoProfileEnabled()) return;

        if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!pkg.isEmpty() && !pkg.equals(lastPkg)) {
                lastPkg = pkg;
                if (PKG_KINOPOISK.equals(pkg)
                        && (!PKG_KINOPOISK.equals(armedPkg) || now > armedUntilMs)) {
                    armInternal(null);
                }
            }
            if (!cls.isEmpty() && (cls.startsWith("ru.kinopoisk.") || cls.endsWith("Activity"))) {
                lastClass = cls;
            }
            if (PKG_KINOPOISK.equals(pkg) && isKinopoiskPickerClass(cls)
                    && now > armedUntilMs && (lastEventMs == 0L || now - lastEventMs > 5000L)) {
                armInternal(null);
            }
            if (PKG_KINOPOISK.equals(pkg) && handledThisArm && !replayedThisArm
                    && pendingChannelUri != null && now <= armedUntilMs) {
                if (isKinopoiskPlayerClass(lastClass)) {
                    pendingChannelUri = null;
                    clearPendingChecks();
                } else if (isKinopoiskHomeClass(lastClass)) {
                    replayPendingChannelIfHome(false);
                }
            }
        }

        if (PKG_KINOPOISK.equals(pkg) && PKG_KINOPOISK.equals(armedPkg)
                && !handledThisArm && now <= armedUntilMs && isKinopoiskPickerClass(lastClass)) {
            tryKinopoiskSelect();
        }
        lastEventMs = now;
    }

    private void handleCastTransition(String pkg, String cls, long now) {
        if (!isIgnoredOverlayPackage(pkg, cls) && !isLikelyTransientWindowClass(cls)) {
            currentWindowPkg = pkg;
        }
        if (!PKG_AIRSCREEN.equals(pkg) && !PKG_MIRACAST.equals(pkg)) {
            if (isIgnoredOverlayPackage(pkg, cls) || isLikelyTransientWindowClass(cls)) return;
            if (pendingMiracastFallback != null) {
                if (miracastFallbackTargetPkg != null && miracastFallbackTargetPkg.equals(pkg)) {
                    cancelPendingCastReturn();
                } else {
                    return;
                }
            } else {
                cancelPendingCastReturn();
            }
            castActiveFromBg = false;
            castReturnPkg = null;
            castReturnClass = null;
            manualAirScreenOpen = false;
            miracastActive = false;
            miracastReturnPkg = null;
            miracastReturnClass = null;
            if (now - lastExternalAtMs > 100L || !pkg.equals(lastExternalPkg)) {
                lastExternalPkg = pkg;
                lastExternalClass = cls;
                lastExternalAtMs = now;
            }
            return;
        }

        if (PKG_MIRACAST.equals(pkg)) {
            if (isMiracastDisplayClass(cls)) {
                if (pendingMiracastReturn != null) {
                    main.removeCallbacks(pendingMiracastReturn);
                    pendingMiracastReturn = null;
                }
                if (pendingMiracastFallback != null) {
                    main.removeCallbacks(pendingMiracastFallback);
                    pendingMiracastFallback = null;
                }
                miracastFallbackTargetPkg = null;
                if (!miracastActive) {
                    miracastActive = true;
                    miracastReturnPkg = lastExternalPkg;
                    miracastReturnClass = lastExternalClass;
                    Log.i(TAG, "Miracast cast active over "
                        + (miracastReturnPkg == null || miracastReturnPkg.isEmpty() ? "<backstack>" : miracastReturnPkg));
                }
                return;
            }
            if (isMiracastWaitingClass(cls) && miracastActive && prefs.isAutoReturnAfterCastEnabled()) {
                if (pendingMiracastReturn != null) {
                    main.removeCallbacks(pendingMiracastReturn);
                    pendingMiracastReturn = null;
                }
                if (pendingMiracastFallback != null) {
                    main.removeCallbacks(pendingMiracastFallback);
                    pendingMiracastFallback = null;
                }
                miracastFallbackTargetPkg = null;
                pendingMiracastReturn = () -> {
                    pendingMiracastReturn = null;
                    if (!miracastActive) return;
                    miracastActive = false;
                    final String targetPkg = miracastReturnPkg;
                    final String targetCls = miracastReturnClass;
                    miracastReturnPkg = null;
                    miracastReturnClass = null;
                    if (prefs == null || !prefs.isAutoReturnAfterCastEnabled()) return;
                    boolean backOk = performGlobalAction(GLOBAL_ACTION_BACK);
                    Log.i(TAG, "Miracast cast ended -> BACK ok=" + backOk + " target=" + targetPkg);
                    if (prefs != null) {
                        prefs.setLastCastReturn("miracast -> "
                            + (targetPkg != null && !targetPkg.isEmpty() ? targetPkg : "back"));
                    }
                    if (targetPkg != null && !targetPkg.isEmpty()) {
                        miracastFallbackTargetPkg = targetPkg;
                        pendingMiracastFallback = () -> {
                            pendingMiracastFallback = null;
                            miracastFallbackTargetPkg = null;
                            if (!targetPkg.equals(currentWindowPkg)) {
                                boolean ok = AppLauncher.returnToApp(this, targetPkg, targetCls);
                                Log.i(TAG, "Miracast fallback returnToApp(" + targetPkg + ") ok=" + ok);
                            }
                        };
                        main.postDelayed(pendingMiracastFallback, MIRACAST_FALLBACK_DELAY_MS);
                    }
                };
                main.postDelayed(pendingMiracastReturn, CAST_RETURN_DEBOUNCE_MS);
            }
            return;
        }

        if (isAirScreenTransientClass(cls)) {
            return;
        }
        if (isAirScreenCastClass(cls)) {
            cancelPendingCastReturn();
            if (!castActiveFromBg) {
                boolean startedFromBg = !manualAirScreenOpen
                    || (now - manualAirScreenOpenedAtMs <= MANUAL_CAST_GRACE_MS);
                if (startedFromBg) {
                    castActiveFromBg = true;
                    castReturnPkg = lastExternalPkg;
                    castReturnClass = lastExternalClass;
                    manualAirScreenOpen = false;
                    Log.i(TAG, "AirScreen cast active over "
                        + (castReturnPkg == null || castReturnPkg.isEmpty() ? "<home>" : castReturnPkg));
                }
            }
            return;
        }
        if (isAirScreenHomeClass(cls)) {
            if (castActiveFromBg && prefs.isAutoReturnAfterCastEnabled()) {
                final String targetPkg = castReturnPkg;
                final String targetCls = castReturnClass;
                cancelPendingCastReturn();
                pendingCastReturn = () -> {
                    pendingCastReturn = null;
                    if (!castActiveFromBg) return;
                    castActiveFromBg = false;
                    castReturnPkg = null;
                    castReturnClass = null;
                    if (prefs == null || !prefs.isAutoReturnAfterCastEnabled()) return;
                    if (targetPkg == null || targetPkg.isEmpty()) {
                        boolean ok = performGlobalAction(GLOBAL_ACTION_HOME);
                        Log.i(TAG, "AirScreen cast ended -> HOME ok=" + ok);
                        if (ok) prefs.setLastCastReturn("airscreen -> home");
                    } else {
                        boolean ok = AppLauncher.returnToApp(this, targetPkg, targetCls);
                        Log.i(TAG, "AirScreen cast ended -> returning to " + targetPkg + " ok=" + ok);
                        if (ok) prefs.setLastCastReturn("airscreen -> " + targetPkg);
                    }
                };
                main.postDelayed(pendingCastReturn, CAST_RETURN_DEBOUNCE_MS);
            } else {
                manualAirScreenOpen = true;
                manualAirScreenOpenedAtMs = now;
            }
        }
    }

    private static boolean isMiracastDisplayClass(String cls) {
        if (cls == null) return false;
        return cls.toLowerCase(Locale.ROOT).contains("displayactivity");
    }

    private static boolean isMiracastWaitingClass(String cls) {
        if (cls == null) return false;
        String low = cls.toLowerCase(Locale.ROOT);
        return low.contains("settingactivity") || low.contains("welcomeactivity");
    }

    private static boolean isIgnoredOverlayPackage(String pkg, String cls) {
        if (pkg == null || pkg.isEmpty()) return true;
        if ("android".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.google.android.inputmethod.latin".equals(pkg)
                || "com.zvt.zfocus".equals(pkg)
                || "com.android.permissioncontroller".equals(pkg)
                || "com.google.android.gms".equals(pkg)) {
            return true;
        }
        return "local.q13w.control".equals(pkg) && cls != null && cls.contains("ProjectionActivity");
    }

    private static boolean isLikelyTransientWindowClass(String cls) {
        if (cls == null || cls.isEmpty()) return true;
        if (cls.contains("Activity") || cls.contains("Screen")) return false;
        return cls.contains("Toast")
            || cls.contains("PopupWindow")
            || cls.contains("AlertDialog")
            || cls.contains("Dialog")
            || cls.contains("InputMethod")
            || cls.endsWith("FrameLayout")
            || cls.endsWith("LinearLayout")
            || cls.endsWith("RelativeLayout")
            || cls.endsWith(".View");
    }

    private static boolean isAirScreenCastClass(String cls) {
        if (cls == null) return false;
        String low = cls.toLowerCase(Locale.ROOT);
        return low.contains("screenmirror")
            || low.contains("videoplay")
            || low.contains("videoloading")
            || low.contains("musicplay")
            || low.contains("imagedisplay")
            || low.contains("castapp")
            || low.contains("castwebcontents")
            || low.contains("mediaactivity");
    }

    private static boolean isAirScreenHomeClass(String cls) {
        if (cls == null) return false;
        String low = cls.toLowerCase(Locale.ROOT);
        return low.contains("mainactivity")
            || low.contains("mainfocusactivity")
            || low.contains("maintouchactivity")
            || low.contains("streamassistantindex")
            || low.contains("backgroundmodeactivity");
    }

    private static boolean isAirScreenTransientClass(String cls) {
        if (cls == null) return false;
        String low = cls.toLowerCase(Locale.ROOT);
        return low.contains("dialog")
            || low.contains("adactivity")
            || low.contains("videoadactivity")
            || low.contains("popup")
            || low.contains("toast");
    }

    private static boolean isKinopoiskPickerClass(String cls) {
        if (cls == null) return false;
        String low = cls.toLowerCase(Locale.ROOT);
        return low.contains("selectfamilyaccount")
            || low.contains("selectaccount")
            || low.contains("chooseprofile");
    }

    private static boolean isKinopoiskPlayerClass(String cls) {
        if (cls == null) return false;
        String low = cls.toLowerCase(Locale.ROOT);
        return low.contains("player") || low.contains("television");
    }

    private static boolean isKinopoiskHomeClass(String cls) {
        if (cls == null) return false;
        return cls.toLowerCase(Locale.ROOT).contains("home");
    }

    private void replayPendingChannelIfHome(boolean forceIfNotPlayer) {
        if (replayedThisArm || pendingChannelUri == null || !handledThisArm) return;
        if (isKinopoiskPlayerClass(lastClass)) {
            pendingChannelUri = null;
            clearPendingChecks();
            return;
        }
        if (isKinopoiskHomeClass(lastClass)
                || (forceIfNotPlayer && !isKinopoiskPickerClass(lastClass))) {
            replayedThisArm = true;
            String uri = pendingChannelUri;
            pendingChannelUri = null;
            clearPendingChecks();
            Log.i(TAG, "Kinopoisk landed on Home after profile pick -> replaying channel uri");
            AppLauncher.reopenTvChannelUri(this, uri);
        }
    }

    private void tryKinopoiskSelect() {
        long now = SystemClock.elapsedRealtime();
        if (handledThisArm || now > armedUntilMs || !PKG_KINOPOISK.equals(armedPkg)) return;
        if (!isKinopoiskPickerClass(lastClass)) return;
        if (now - lastActionMs < 2000L) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            int dispH = getResources().getDisplayMetrics().heightPixels;
            String want = prefs.getDefaultProfile().toLowerCase(Locale.ROOT);
            AccessibilityNodeInfo target = null;

            if (!want.isEmpty()) {
                target = findNodeByText(root, want);
            }
            if (target == null && want.isEmpty()) {
                target = findFallbackProfileCard(root, dispH);
            }
            if (target == null) return;

            AccessibilityNodeInfo clickable = findClickableAncestor(target);
            Rect r = new Rect();
            (clickable != null ? clickable : target).getBoundsInScreen(r);
            boolean clicked = false;
            if (clickable != null) {
                clicked = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            if (clicked) {
                handledThisArm = true;
                lastActionMs = SystemClock.elapsedRealtime();
                clearPendingChecks();
                Log.i(TAG, "Kinopoisk profile selected at " + r.centerX() + "," + r.centerY());
                if (pendingChannelUri != null && !pendingChannelUri.isEmpty()) {
                    Runnable r1 = () -> replayPendingChannelIfHome(false);
                    Runnable r2 = () -> replayPendingChannelIfHome(true);
                    pendingChecks.add(r1);
                    pendingChecks.add(r2);
                    main.postDelayed(r1, 1500L);
                    main.postDelayed(r2, 3500L);
                }
            }
            if (clickable != null && clickable != target) {
                clickable.recycle();
            }
            target.recycle();
        } catch (Throwable t) {
            Log.w(TAG, "tryKinopoiskSelect error", t);
        } finally {
            root.recycle();
        }
    }

    private AccessibilityNodeInfo findNodeByText(AccessibilityNodeInfo node, String wantLower) {
        if (node == null) return null;
        if (matchesText(node.getText(), wantLower) || matchesText(node.getContentDescription(), wantLower)) {
            return AccessibilityNodeInfo.obtain(node);
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo ch = node.getChild(i);
            if (ch == null) continue;
            AccessibilityNodeInfo found = findNodeByText(ch, wantLower);
            ch.recycle();
            if (found != null) return found;
        }
        return null;
    }

    private static boolean matchesText(CharSequence cs, String wantLower) {
        return cs != null && cs.toString().toLowerCase(Locale.ROOT).contains(wantLower);
    }

    private AccessibilityNodeInfo findFallbackProfileCard(AccessibilityNodeInfo root, int dispH) {
        List<AccessibilityNodeInfo> cands = new ArrayList<>();
        collectCandidateCards(root, dispH, cands);
        AccessibilityNodeInfo chosen = null;
        for (AccessibilityNodeInfo c : cands) {
            if (c.isFocused()) {
                chosen = c;
                break;
            }
        }
        if (chosen == null && !cands.isEmpty()) {
            chosen = cands.get(0);
        }
        AccessibilityNodeInfo ret = chosen != null ? AccessibilityNodeInfo.obtain(chosen) : null;
        for (AccessibilityNodeInfo c : cands) {
            c.recycle();
        }
        return ret;
    }

    private void collectCandidateCards(AccessibilityNodeInfo node, int dispH, List<AccessibilityNodeInfo> out) {
        if (node == null) return;
        if (node.isClickable() || node.isFocusable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            int cy = r.centerY();
            if (!r.isEmpty() && cy >= dispH * 0.2f && cy <= dispH * 0.8f
                    && r.width() >= 120 && r.height() >= 120
                    && !subtreeHasSkipWord(node)) {
                out.add(AccessibilityNodeInfo.obtain(node));
                return;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo ch = node.getChild(i);
            if (ch == null) continue;
            collectCandidateCards(ch, dispH, out);
            ch.recycle();
        }
    }

    private boolean subtreeHasSkipWord(AccessibilityNodeInfo node) {
        if (hasSkipWord(node.getText()) || hasSkipWord(node.getContentDescription())) return true;
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo ch = node.getChild(i);
            if (ch == null) continue;
            boolean skip = subtreeHasSkipWord(ch);
            ch.recycle();
            if (skip) return true;
        }
        return false;
    }

    private static boolean hasSkipWord(CharSequence cs) {
        if (cs == null) return false;
        String low = cs.toString().toLowerCase(Locale.ROOT);
        for (String w : KP_SKIP_WORDS) {
            if (low.contains(w)) return true;
        }
        return false;
    }

    private AccessibilityNodeInfo findClickableAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = AccessibilityNodeInfo.obtain(node);
        while (cur != null) {
            if (cur.isClickable() || cur.isFocusable()) return cur;
            AccessibilityNodeInfo parent = cur.getParent();
            cur.recycle();
            cur = parent;
        }
        return null;
    }
}

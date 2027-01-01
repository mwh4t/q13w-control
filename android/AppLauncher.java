package local.q13w.control;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.util.Log;
import java.util.Locale;

// launches tv channels, media apps, and q13w system panels
final class AppLauncher {
    private static final String PKG_KINOPOISK = "ru.kinopoisk.tv";
    private static final String PKG_YOUTUBE = "com.google.android.youtube.tv";
    private static final String PKG_VLC = "org.videolan.vlc";
    private static final String PKG_AIRSCREEN = "com.ionitech.airscreen";
    private static final String PKG_MIRACAST = "com.huanglong.miracast";
    private static final String PKG_COOLUX = "com.coolux.source";
    private static final String PKG_LUCH = "com.local.tvlauncher";

    static boolean openTvChannel(Context ctx, Channels.Channel ch) {
        String uri = ch == null ? "kpatv://tv" : "kpatv://tv?channel_id=" + ch.contentId;
        ProfileAutoSelectService.armForKinopoisk(uri);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
        i.setPackage(PKG_KINOPOISK);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return startSafe(ctx, i);
    }

    static boolean reopenTvChannelUri(Context ctx, String uri) {
        if (uri == null || uri.isEmpty()) return false;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
        i.setPackage(PKG_KINOPOISK);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return startSafe(ctx, i);
    }

    static String openApp(Context ctx, String rawApp) {
        String app = rawApp == null ? "" : rawApp.trim().toLowerCase(Locale.ROOT);
        Intent i;
        switch (app) {
            case "youtube":
            case "ютуб":
            case "ютюб":
                return startPackage(ctx, PKG_YOUTUBE) ? "Открыл YouTube" : "YouTube не найден";
            case "kinopoisk":
            case "кинопоиск":
                ProfileAutoSelectService.armForKinopoisk(null);
                return startPackage(ctx, PKG_KINOPOISK) ? "Открыл Кинопоиск" : "Кинопоиск не найден";
            case "tv":
            case "эфир":
            case "тв":
            case "кинопоиск тв":
            case "телевизор":
            case "телевидение":
            case "каналы":
                return openTvChannel(ctx, null) ? "Открыл эфир Кинопоиска" : "Не удалось открыть эфир";
            case "vlc":
                return startPackage(ctx, PKG_VLC) ? "Открыл VLC" : "VLC не найден";
            case "airscreen":
                return startPackage(ctx, PKG_AIRSCREEN) ? "Открыл AirScreen" : "AirScreen не найден";
            case "miracast":
            case "миракаст":
            case "трансляция":
            case "трансляция экрана":
            case "беспроводной экран":
            case "беспроводной дисплей":
            case "cast":
            case "wfd":
                return startPackage(ctx, PKG_MIRACAST)
                    ? "Открыл Miracast для трансляции экрана"
                    : "Miracast не найден";
            case "hdmi":
                i = new Intent("com.aimov.action.HDMI_IN");
                i.setComponent(new ComponentName("com.coolux.source", "com.coolux.source.MainActivity"));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return startSafe(ctx, i) ? "Переключил на HDMI" : "Не удалось открыть HDMI";
            case "bluetooth":
            case "bt":
            case "блютуз":
            case "блютус": {
                Intent[] tries = new Intent[]{
                    new Intent("android.settings.BLUETOOTH_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    new Intent().setComponent(new ComponentName("com.zvt.settings", "com.zvt.settings.navigator.MainActivity"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    new Intent("android.settings.SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                };
                for (Intent cand : tries) {
                    if (startSafe(ctx, cand)) return "Открыл настройки Bluetooth";
                }
                return "Не удалось открыть Bluetooth";
            }
            case "light":
            case "свет":
            case "шум":
            case "свет и шум":
            case "яркость":
            case "вентилятор":
            case "вентиляторы":
                i = new Intent(ctx, LightActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                return startSafe(ctx, i) ? "Открыл меню света и шума" : "Не удалось открыть меню света";
            case "light_system":
            case "режим шума":
            case "системный свет":
                i = new Intent("android.settings.BRIGHT_SETTINGS");
                i.setComponent(new ComponentName("com.coolux.source", "com.coolux.source.activity.BrightActivity"));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return startSafe(ctx, i) ? "Открыл системное меню света и шума" : "Не удалось открыть системное меню света";
            case "keystone":
            case "трапеция":
                i = new Intent("android.settings.KEYSTONE_SETTINGS");
                i.setComponent(new ComponentName("com.coolux.source", "com.coolux.source.activity.KeystoneActivity"));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return startSafe(ctx, i) ? "Открыл коррекцию трапеции" : "Не удалось открыть трапецию";
            case "home":
            case "домой":
            case "главное меню":
            case "главный экран":
            case "меню":
            case "рабочий стол":
            case "launcher":
            case "desktop":
                i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_HOME);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return startSafe(ctx, i) ? "Вышел на главный экран" : "Не удалось открыть главный экран";
            case "control":
            case "настройки":
            case "настройки проектора":
            case "q13w":
            case "q13w control":
            case "звук":
            case "двойной звук":
                i = new Intent(ctx, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                return startSafe(ctx, i) ? "Открыл Q13W Control" : "Не удалось открыть Q13W Control";
            default:
                return null;
        }
    }

    static boolean returnToApp(Context ctx, String pkg, String cls) {
        if (pkg == null || pkg.isEmpty()) return false;
        String homePkg = resolveHomePackage(ctx);
        if (pkg.equals(homePkg) || PKG_LUCH.equals(pkg)) {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return startSafe(ctx, i);
        }
        if (PKG_COOLUX.equals(pkg)) {
            if (cls != null && cls.contains("BrightActivity")) {
                String r = openApp(ctx, "light_system");
                return r != null && !r.startsWith("Не удалось");
            }
            if (cls != null && cls.contains("KeystoneActivity")) {
                String r = openApp(ctx, "keystone");
                return r != null && !r.startsWith("Не удалось");
            }
            Intent i = new Intent("com.aimov.action.HDMI_IN");
            i.setComponent(new ComponentName(PKG_COOLUX, "com.coolux.source.MainActivity"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            return startSafe(ctx, i);
        }
        if (ctx.getPackageName().equals(pkg)) {
            Class<?> target = (cls != null && cls.contains("LightActivity")) ? LightActivity.class : MainActivity.class;
            Intent i = new Intent(ctx, target);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            return startSafe(ctx, i);
        }
        Intent i = ctx.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) {
            i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        }
        if (i == null) return false;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return startSafe(ctx, i);
    }

    private static String resolveHomePackage(Context ctx) {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = ctx.getPackageManager().resolveActivity(i, 0);
            if (ri != null && ri.activityInfo != null) {
                return ri.activityInfo.packageName;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static boolean startPackage(Context ctx, String pkg) {
        Intent i = ctx.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) {
            i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        }
        if (i == null) return false;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return startSafe(ctx, i);
    }

    @SuppressWarnings("deprecation")
    private static void wakeScreen(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            PowerManager.WakeLock wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                    | PowerManager.ACQUIRE_CAUSES_WAKEUP
                    | PowerManager.ON_AFTER_RELEASE,
                "q13w:wake");
            wl.acquire(1500L);
            wl.release();
        } catch (Throwable ignored) {}
    }

    private static boolean startSafe(Context ctx, Intent i) {
        try {
            wakeScreen(ctx);
            ctx.startActivity(i);
            return true;
        } catch (Throwable t) {
            Log.w("Q13WControlApp", "startActivity failed: " + i, t);
            return false;
        }
    }
}

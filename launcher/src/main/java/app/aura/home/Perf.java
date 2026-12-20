package app.aura.home;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ConfigurationInfo;

/**
 * Light mode, for TVs with little memory or a slow chip: the home screen keeps its look but stops
 * moving for nothing. No parallax or sway on tiles, no light following focus, no sheen, and the
 * photograph's slow drift redrawn a couple of times a second instead of fifteen. Auto turns it on
 * by itself on a low-end TV (see {@link #lowEnd}); Settings can force it either way.
 */
final class Perf {
    static final String KEY = "set_light";
    static final String[] MODES = {"auto", "on", "off"};

    private Perf() { }

    static String mode(Context c) {
        String m = Prefs.device(c).getString(KEY, "auto");
        return "on".equals(m) || "off".equals(m) ? m : "auto";
    }

    /** Light mode set to {@code mode} (one of {@link #MODES}); the screens apply it themselves. */
    static void set(Context c, String mode) {
        Prefs.device(c).edit().putString(KEY, mode).apply();
    }

    static boolean light(Context c) {
        String m = mode(c);
        return m.equals("on") || m.equals("auto") && lowEnd(c);
    }

    private static volatile Boolean low;
    private static volatile Boolean tight;

    /**
     * About 1.5 GB of memory or less, fewer than four cores, Android's own low-RAM flag, or an
     * OpenGL ES 2.0 GPU (Mali-400/450/470: the weakest fill rate on TVs, even on 2 GB boxes).
     * 1600 MiB sits above every 1.5 GB TV's report (at most 1536) and below nearly every 2 GB one.
     */
    static boolean lowEnd(Context c) {
        Boolean l = low;
        if (l == null) low = l = readLowEnd(c);
        return l;
    }

    /**
     * Tight enough on memory (low-end, or any ~2 GB TV under 2300 MiB total RAM) to prefer 16-bit
     * wallpapers and shed background bitmaps even when Light mode is switched off.
     */
    static boolean tightRam(Context c) {
        if (lowEnd(c)) return true;
        Boolean t = tight;
        if (t == null) tight = t = readTightRam(c);
        return t;
    }

    /** 1 to 1.5 GB in all, where what other apps hold in memory is felt in everything. */
    static boolean shortOfMemory(Context c) {
        ActivityManager am = Compat.svc(c, ActivityManager.class);
        if (am == null) return false;
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem > 0 && mi.totalMem < (1600L << 20);
    }

    private static boolean readTightRam(Context c) {
        ActivityManager am = Compat.svc(c, ActivityManager.class);
        if (am == null) return false;
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem > 0 && mi.totalMem < (2300L << 20);
    }

    private static boolean readLowEnd(Context c) {
        ActivityManager am = Compat.svc(c, ActivityManager.class);
        if (am == null) return false;
        if (am.isLowRamDevice()) return true;
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        if (mi.totalMem > 0 && mi.totalMem < (1600L << 20)) return true;
        ConfigurationInfo ci = am.getDeviceConfigurationInfo();
        if (ci != null && ci.reqGlEsVersion > 0 && ci.reqGlEsVersion < 0x30000) return true;
        return Runtime.getRuntime().availableProcessors() < 4;
    }

    /**
     * Whether Aura's own windows are drawn at QHD/4K. Most 4K TVs draw apps at 1080p and only video
     * reaches the panel's full size, so photographs are sized by this, not by {@link #physical4k}:
     * pixels past the window's would be scaled away and only cost memory.
     */
    static boolean uiAbove1080p(Context c) {
        if (c == null || light(c)) return false;
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        return Math.max(dm.widthPixels, dm.heightPixels) >= 2560;
    }

    /**
     * Whether this TV outputs QHD/4K physically, even when Android TV runs the UI framebuffer at 1080p.
     * Video surfaces (which reach the panel at its own size) check this rather than DisplayMetrics alone.
     */
    static boolean physical4k(Context c) {
        if (c == null || light(c)) return false;
        if (uiAbove1080p(c)) return true;
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            try {
                android.hardware.display.DisplayManager mgr = Compat.svc(c, android.hardware.display.DisplayManager.class);
                android.view.Display d = mgr != null ? mgr.getDisplay(android.view.Display.DEFAULT_DISPLAY) : null;
                if (d == null) {
                    android.view.WindowManager wm = Compat.svc(c, android.view.WindowManager.class);
                    d = wm != null ? wm.getDefaultDisplay() : null;
                }
                if (d != null) {
                    android.view.Display.Mode mode = d.getMode();
                    if (mode != null && Math.max(mode.getPhysicalWidth(), mode.getPhysicalHeight()) >= 2560) return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return false;
    }
}

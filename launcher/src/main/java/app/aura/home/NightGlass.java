package app.aura.home;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Night Glass: sub-zero screen veil (0–75% darkness below the TV's minimum backlight) combined
 * with a warm sunset amber shift (6500K down to 2700K), controlled live from Aura Companion or
 * Settings.
 *
 * When {@link HomeKeys} is running, a single zero-focus, non-touchable
 * {@link WindowManager.LayoutParams#TYPE_ACCESSIBILITY_OVERLAY} view sits over every app without
 * needing {@code SYSTEM_ALERT_WINDOW}. When {@link HomeKeys} isn't running, any attached Aura
 * window ({@link HomeActivity}, {@link LivePanel}) carries the same flat scrim view directly.
 * At rest, zero timers, zero shaders, and zero redraws run; when both sliders are at 0, the view
 * is removed completely so nothing is composited.
 */
final class NightGlass {
    static final String KEY_DIM = "night_dim";
    static final String KEY_WARM = "night_warm";
    private static final String TAG_VIEW = "aura_night_glass";

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<AccessibilityService> boundService;
    private static View serviceScrim;
    private static boolean suppressed;
    private static final List<WeakReference<FrameLayout>> hostWindows = new ArrayList<>();

    private NightGlass() { }

    /** As dark as it goes, in percent. */
    static final int MAX_DIM = 75;

    static int clampDim(int dim) {
        return Math.max(0, Math.min(MAX_DIM, dim));
    }

    static int clampWarm(int warm) {
        return Math.max(0, Math.min(100, warm));
    }

    static int dim(Context c) {
        return clampDim(Prefs.device(c).getInt(KEY_DIM, 0));
    }

    static int warm(Context c) {
        return clampWarm(Prefs.device(c).getInt(KEY_WARM, 0));
    }

    static boolean active(Context c) {
        return dim(c) > 0 || warm(c) > 0;
    }

    /** Correlated colour temperature from 6500K (0% warm) down to 2700K (100% warm). */
    static int kelvin(Context c) {
        return kelvinFor(warm(c));
    }

    static int kelvinFor(int warm) {
        return 6500 - Math.round(clampWarm(warm) * 38f);
    }

    /**
     * Single flat ARGB colour combining the sub-zero black veil and warm sunset amber tint
     * (#FF8A2B) so Android's Hardware Composer composites at most one solid layer with zero
     * per-frame work. Returns 0 when both dim and warm are 0.
     */
    static int color(int dim, int warm) {
        int d = clampDim(dim);
        int w = clampWarm(warm);
        if (d == 0 && w == 0) return 0;
        float da = d / 100f;
        float wa = (w / 100f) * 0.40f;
        // Composite warm amber (#FF8A2B) over sub-zero black (#000000):
        // outAlpha = wa + da * (1 - wa)
        float outA = wa + da * (1f - wa);
        if (outA <= 0.002f) return 0;
        int r = Math.min(255, Math.round((255f * wa) / outA));
        int g = Math.min(255, Math.round((138f * wa) / outA));
        int b = Math.min(255, Math.round((43f * wa) / outA));
        int a = Math.min(235, Math.max(1, Math.round(outA * 255f)));
        return Color.argb(a, r, g, b);
    }

    static void set(Context c, int dim, int warm) {
        final Context app = c.getApplicationContext();
        int d = clampDim(dim);
        int w = clampWarm(warm);
        Prefs.device(app).edit().putInt(KEY_DIM, d).putInt(KEY_WARM, w).apply();
        if (Looper.myLooper() == Looper.getMainLooper()) applyNow(app);
        else main.post(() -> applyNow(app));
    }

    static void attachService(AccessibilityService svc) {
        if (svc == null) return;
        Runnable work = () -> {
            WeakReference<AccessibilityService> ref = boundService;
            AccessibilityService cur = ref != null ? ref.get() : null;
            if (cur != null && cur != svc) {
                removeServiceOverlay(cur);
            }
            boundService = new WeakReference<>(svc);
            applyNow(svc);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) work.run();
        else main.post(work);
    }

    static void detachService(AccessibilityService svc) {
        WeakReference<AccessibilityService> ref = boundService;
        AccessibilityService cur = ref != null ? ref.get() : null;
        if (cur == svc || cur == null) {
            removeServiceOverlay(cur != null ? cur : svc);
            boundService = null;
            if (svc != null) {
                final Context app = svc.getApplicationContext();
                if (Looper.myLooper() == Looper.getMainLooper()) syncWindows(color(dim(app), warm(app)), false);
                else main.post(() -> syncWindows(color(dim(app), warm(app)), false));
            }
        }
    }

    /** Raises the in-window Night Glass scrim above newly added overlays in {@code root}. */
    static void raise(FrameLayout root) {
        if (root == null) return;
        View v = root.findViewWithTag(TAG_VIEW);
        if (v != null && root.indexOfChild(v) != root.getChildCount() - 1) {
            v.bringToFront();
        }
    }

    /** Registers an Aura root container so Night Glass still works when Accessibility isn't bound. */
    static void attachWindow(FrameLayout root) {
        if (root == null) return;
        synchronized (hostWindows) {
            for (Iterator<WeakReference<FrameLayout>> it = hostWindows.iterator(); it.hasNext(); ) {
                FrameLayout f = it.next().get();
                if (f == null) it.remove();
                else if (f == root) {
                    applyNow(root.getContext());
                    return;
                }
            }
            hostWindows.add(new WeakReference<>(root));
        }
        applyNow(root.getContext());
    }

    /** Temporarily hides Night Glass while pitch-black Screen Off is active; the panel's own light goes too where it can. */
    static void setSuppressed(Context c, boolean hide) {
        suppressed = hide;
        if (c == null) return;
        final Context app = c.getApplicationContext();
        MediaTek.dark(app, hide);
        if (Looper.myLooper() == Looper.getMainLooper()) applyNow(app);
        else main.post(() -> applyNow(app));
    }

    static void detachWindow(FrameLayout root) {
        if (root == null) return;
        synchronized (hostWindows) {
            for (Iterator<WeakReference<FrameLayout>> it = hostWindows.iterator(); it.hasNext(); ) {
                FrameLayout f = it.next().get();
                if (f == null || f == root) it.remove();
            }
        }
        View v = root.findViewWithTag(TAG_VIEW);
        if (v != null) root.removeView(v);
        if (root.getContext() != null) applyNow(root.getContext());
    }

    static void applyNow(Context c) {
        if (c == null) return;
        int col = suppressed ? 0 : color(dim(c), warm(c));
        WeakReference<AccessibilityService> ref = boundService;
        AccessibilityService svc = ref != null ? ref.get() : null;
        boolean overAll = false;
        if (svc != null) {
            if (col == 0) {
                removeServiceOverlay(svc);
            } else {
                overAll = ensureServiceOverlay(svc, col);
            }
        } else {
            serviceScrim = null;
        }
        syncWindows(col, overAll);
    }

    private static boolean ensureServiceOverlay(AccessibilityService svc, int color) {
        try {
            WindowManager wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return false;
            if (serviceScrim != null && serviceScrim.getContext() != svc) {
                removeServiceOverlay(serviceScrim.getContext());
            }
            // Android 12+ (API 31+) drops touches on system dialogs beneath untouchable overlays
            // whose window opacity exceeds 0.80f; cap alpha to <= 198 (0.78f) via LayoutParams.alpha.
            boolean capOpacity = Build.VERSION.SDK_INT >= 31;
            int cappedAlpha = capOpacity ? Math.min(198, Color.alpha(color)) : Color.alpha(color);
            int bgColor = capOpacity
                    ? Color.rgb(Color.red(color), Color.green(color), Color.blue(color))
                    : color;
            float winAlpha = capOpacity ? Math.min(0.78f, cappedAlpha / 255f) : 1f;
            if (serviceScrim == null) {
                View v = new View(svc);
                v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                v.setFocusable(false);
                v.setClickable(false);
                v.setBackgroundColor(bgColor);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.alpha = winAlpha;
                wm.addView(v, lp);
                serviceScrim = v;
            } else {
                serviceScrim.setBackgroundColor(bgColor);
                if (capOpacity && serviceScrim.getLayoutParams() instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams lp = (WindowManager.LayoutParams) serviceScrim.getLayoutParams();
                    if (lp.alpha != winAlpha) {
                        lp.alpha = winAlpha;
                        wm.updateViewLayout(serviceScrim, lp);
                    }
                }
            }
            return true;
        } catch (RuntimeException e) {
            removeServiceOverlay(svc);
            return false;
        }
    }

    private static void removeServiceOverlay(Context svc) {
        View v = serviceScrim;
        serviceScrim = null;
        if (v == null || svc == null) return;
        try {
            WindowManager wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) wm.removeViewImmediate(v);
        } catch (RuntimeException ignored) {
        }
    }

    private static void syncWindows(int color, boolean coveredByService) {
        synchronized (hostWindows) {
            FrameLayout topLive = null;
            for (Iterator<WeakReference<FrameLayout>> it = hostWindows.iterator(); it.hasNext(); ) {
                FrameLayout root = it.next().get();
                if (root == null) {
                    it.remove();
                    continue;
                }
                if (root.getContext() instanceof LivePanel) topLive = root;
            }
            for (Iterator<WeakReference<FrameLayout>> it = hostWindows.iterator(); it.hasNext(); ) {
                FrameLayout root = it.next().get();
                if (root == null) {
                    it.remove();
                    continue;
                }
                // Avoid stacking two translucent in-window scrims when LivePanel floats over HomeActivity.
                boolean skipUnderLive = topLive != null && root != topLive;
                View v = root.findViewWithTag(TAG_VIEW);
                if (color == 0 || coveredByService || skipUnderLive) {
                    if (v != null) root.removeView(v);
                } else {
                    if (v == null) {
                        v = new View(root.getContext());
                        v.setTag(TAG_VIEW);
                        v.setFocusable(false);
                        v.setClickable(false);
                        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                        root.addView(v, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    } else if (root.indexOfChild(v) != root.getChildCount() - 1) {
                        v.bringToFront();
                    }
                    v.setBackgroundColor(color);
                }
            }
        }
    }
}

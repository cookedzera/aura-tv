package app.aura.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseBooleanArray;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;

/**
 * The unified calm control layer drawn directly over the playing app.
 *
 * Added as a non-focusable {@link WindowManager.LayoutParams#TYPE_ACCESSIBILITY_OVERLAY} window so
 * the player underneath never loses window focus and never pauses — neither in compact Horizon mode
 * nor when unfolded into all Room & TV controls (Inputs, Wi-Fi, Bluetooth, Night Glass, Night Sound,
 * Notifications, Picture, Sound, Storage/Recents, Settings, Standby).
 *
 * Only the foot of the screen that {@link CalmHorizon} stands in is blended over the picture.
 */
final class QuickLayer {
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final long REPEAT_WAIT_MS = 380L;
    private static final long REPEAT_HORIZ_MS = 155L;
    private static final long REPEAT_VERT_MS = 190L;
    private static final long REPEAT_MAX_MS = 4500L;
    private static final long LONG_PRESS_MS = 520L;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService skipIo = Compat.background("quick-skip", android.os.Process.THREAD_PRIORITY_BACKGROUND);

    private static HomeKeys service;
    private static WindowManager wm;
    private static FrameLayout root;
    private static CalmHorizon horizon;
    private static FrameLayout quietVeil;
    private static TextView quietHint;
    private static boolean showing, quiet, volumeListening;
    private static String showingApp;

    /** Keys whose press was taken by this layer, so their release never leaks to the player behind it. */
    private static final SparseBooleanArray owed = new SparseBooleanArray();

    // Rate-limited D-pad repeat state
    private static int repeating;
    private static long repeatSince;
    private static final Runnable repeat = new Runnable() {
        @Override
        public void run() {
            if (!showing || quiet || repeating == 0 || horizon == null) {
                repeating = 0;
                return;
            }
            if (SystemClock.uptimeMillis() - repeatSince > REPEAT_MAX_MS) {
                repeating = 0;
                return;
            }
            horizon.onDpad(repeating, true);
            long step = (repeating == KeyEvent.KEYCODE_DPAD_UP || repeating == KeyEvent.KEYCODE_DPAD_DOWN)
                    ? REPEAT_VERT_MS : REPEAT_HORIZ_MS;
            main.postDelayed(this, step);
        }
    };

    // Real Hold-OK (long-press) tracking
    private static int confirmKeyDown;
    private static boolean confirmLongFired;
    private static final Runnable confirmHold = () -> {
        if (!showing || quiet || confirmKeyDown == 0 || horizon == null) {
            confirmKeyDown = 0;
            return;
        }
        confirmLongFired = true;
        horizon.onConfirmLongPress();
    };

    private static final Runnable mediaChanged = () -> main.post(() -> {
        if (showing && !quiet && horizon != null && service != null) {
            horizon.onMediaChanged(MediaWatch.now(service));
        }
    });

    private static final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (showing && !quiet && horizon != null) horizon.onVolumeBroadcast();
        }
    };

    private static final Runnable quietHold = new Runnable() {
        @Override
        public void run() {
            if (!showing || !quiet || service == null) return;
            keepAwake(playing());
            main.postDelayed(this, Power.QUIET_CHECK_MS);
        }
    };

    private QuickLayer() { }

    static boolean isShowing() {
        return showing;
    }

    static boolean isExpanded() {
        return showing && !quiet && horizon != null && horizon.isExpanded();
    }

    static CalmHorizon currentHorizon() {
        return horizon;
    }

    /** Companion phone remote check: whether this key belongs to the open layer. */
    static boolean ours(int code) {
        return showing && !passThrough(code);
    }

    /** Companion phone remote key tap: cleanly delivers press + release to CalmHorizon. */
    static void press(int code) {
        if (!showing) return;
        key(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        key(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    static void nightGlassChanged() {
        main.post(() -> {
            if (showing && !quiet && horizon != null) horizon.onExternalNightGlassChanged();
        });
    }

    /** Made ready ahead of time, so the first press has nothing to wait for. */
    static void warm(HomeKeys s) {
        if (showing || Build.VERSION.SDK_INT < 22 || !prepare(s) || horizon.drawn()) return;
        int w = s.getResources().getDisplayMetrics().widthPixels, h = stripHeight();
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        horizon.rehearse();
    }

    /** Shows or toggles the unified Calm Horizon over the app currently in front, never pausing it. */
    static boolean show(HomeKeys s, boolean toggle) {
        return showInternal(s, toggle, false, false);
    }

    /** Opens the inline Inputs drawer over the app in front without pausing playback. */
    static boolean showInputs(HomeKeys s) {
        return showInternal(s, false, true, true);
    }

    private static boolean showInternal(HomeKeys s, boolean toggle, boolean openExpanded, boolean openInputs) {
        if (s == null || Build.VERSION.SDK_INT < 22) return false;
        if (showing) {
            if (quiet) {
                hide();
                return true;
            }
            if (openInputs && horizon != null) {
                horizon.openDrawer(CalmHorizon.DRAWER_INPUTS);
                return true;
            }
            if (toggle) hide();
            return true;
        }
        if (!prepare(s)) return false;
        quiet = false;
        showingApp = s.inFront();
        if (quietVeil != null) quietVeil.setVisibility(View.GONE);
        horizon.setVisibility(View.VISIBLE);
        if (!mount(false)) return false;
        showing = true;
        horizon.begin(openExpanded, openInputs);
        listenMedia(true);
        listenVolume(s, true);
        if (!openInputs) lookForSkip(s, showingApp);
        return true;
    }

    /** Screen off with sound on: pure black veil + MediaTek backlight dark, film keeps playing. */
    static boolean quiet(HomeKeys s) {
        if (s == null || Build.VERSION.SDK_INT < 22) return false;
        if (showing && quiet) {
            hide();
            return true;
        }
        if (showing) hide();
        if (!prepare(s)) return false;
        quiet = true;
        showingApp = s.inFront();
        horizon.setVisibility(View.GONE);
        quietVeil.setVisibility(View.VISIBLE);
        quietHint.animate().cancel();
        quietHint.setAlpha(1f);
        quietHint.animate().alpha(0f).setStartDelay(2200).setDuration(400).start();
        if (!mount(true)) {
            quiet = false;
            return false;
        }
        showing = true;
        NightGlass.setSuppressed(s, true);
        MediaTek.dark(s, true);
        main.removeCallbacks(quietHold);
        main.postDelayed(quietHold, Power.QUIET_CHECK_MS);
        return true;
    }

    /** Handles a remote key while showing; returns true when consumed by this layer. */
    static boolean key(KeyEvent e) {
        if (e == null) return false;
        int code = e.getKeyCode();
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        boolean cancel = e.isCanceled();

        if (!showing) {
            if (!up) {
                owed.delete(code);
                return false;
            }
            if (!owed.get(code)) return false;
            owed.delete(code);
            return true;
        }

        // Home must always work even while QuickLayer is open: dismiss the layer and let HomeKeys handle Home.
        if (code == KeyEvent.KEYCODE_HOME || HomeKeys.isAirMouseHome(e)) {
            if (!up) {
                owed.delete(code);
                hide();
            }
            return false;
        }

        // Media transport & volume hardware keys still pass directly through to the app/system!
        if (passThrough(code)) return false;

        if (quiet) {
            if (!up && e.getRepeatCount() == 0) {
                owed.put(code, true);
                hide();
            } else if (up) {
                owed.delete(code);
            }
            return true;
        }

        if (up || cancel) {
            if (code == repeating) stopRepeat();
            if (Pad.isConfirm(code) && confirmKeyDown == code) {
                main.removeCallbacks(confirmHold);
                boolean shouldClick = !confirmLongFired && !cancel;
                confirmKeyDown = 0;
                confirmLongFired = false;
                if (shouldClick && horizon != null) horizon.onConfirmClick();
            }
            // Release of a key whose press opened this layer (e.g. MENU from HomeKeys) must reach HomeKeys, which took the press.
            if (!owed.get(code)) return false;
            owed.delete(code);
            return true;
        }

        if (e.getRepeatCount() == 0) owed.put(code, true);
        boolean again = e.getRepeatCount() > 0;

        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (!again) {
                stopRepeat();
                cancelConfirm();
                if (horizon == null || !horizon.onBack()) hide();
            }
            return true;
        }

        if (HomeKeys.isMenuKey(code) || code == KeyEvent.KEYCODE_SETTINGS
                || code == KeyEvent.KEYCODE_NOTIFICATION || code == HomeKeys.KEYCODE_MACRO_1) {
            if (!again && horizon != null) {
                stopRepeat();
                cancelConfirm();
                // Pressing the controls key twice unfolds/folds Level 2 IN-PLACE inside QuickLayer — film NEVER pauses!
                horizon.onMenu();
            }
            return true;
        }

        if (code == KeyEvent.KEYCODE_TV_INPUT || e.getScanCode() == 0xc006b) {
            if (!again && horizon != null) {
                horizon.openDrawer(CalmHorizon.DRAWER_INPUTS);
            }
            return true;
        }

        if (Pad.isConfirm(code)) {
            if (!again) {
                stopRepeat();
                confirmKeyDown = code;
                confirmLongFired = false;
                main.removeCallbacks(confirmHold);
                main.postDelayed(confirmHold, LONG_PRESS_MS);
            }
            return true;
        }

        if (isDpad(code)) {
            if (!again && horizon != null) {
                horizon.onDpad(code, false);
                startRepeat(code);
            }
            return true;
        }

        return true;
    }

    static void hide() {
        if (!showing) return;
        boolean wasQuiet = quiet;
        showing = false;
        quiet = false;
        showingApp = null;
        stopRepeat();
        cancelConfirm();
        main.removeCallbacks(quietHold);
        listenMedia(false);
        if (service != null) listenVolume(service, false);
        if (horizon != null) horizon.end();
        if (wasQuiet && service != null) {
            MediaTek.dark(service, false);
            NightGlass.setSuppressed(service, false);
        }
        unmount();
        HomeKeys s = service;
        if (s != null) s.layerGone();
    }

    /** Another app or the screensaver came in front: hide quietly. */
    static void covered() {
        if (showing) hide();
    }

    /** Service shutting down or configuration changed: release all views and references. */
    static void drop() {
        hide();
        owed.clear();
        horizon = null;
        quietVeil = null;
        quietHint = null;
        root = null;
        wm = null;
        service = null;
    }

    // ---- internal setup & helpers ------------------------------------------------------------

    private static boolean prepare(HomeKeys s) {
        if (service == s && root != null && horizon != null) return true;
        drop();
        service = s;
        Ui.init(s);
        Ui.light = Perf.light(s);
        wm = (WindowManager) s.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) {
            service = null;
            return false;
        }
        root = new FrameLayout(s);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        horizon = new CalmHorizon(s, new CalmHorizon.Host() {
            @Override
            public void close() {
                hide();
            }

            @Override
            public void screenOff() {
                HomeKeys svc = service;
                if (svc != null) quiet(svc);
            }

            @Override
            public void launch(Intent intent) {
                HomeKeys svc = service;
                if (svc == null || intent == null) return;
                HomeKeys.letTvHomePass();
                try {
                    svc.startActivity(HomeActivity.fireSettings(svc, intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    hide();
                } catch (RuntimeException e) {
                    HomeKeys.cancelTvHomePass();
                    horizon.say(R.string.couldnt_open_that);
                }
            }

            @Override
            public void openRecents() {
                aura("aura_switcher", showingApp != null ? showingApp : "");
            }

            @Override
            public void openScreensaver() {
                aura("aura_saver", null);
            }

            /** One of Aura's own screens; the extra is a flag when it has no text. */
            private void aura(String extra, String text) {
                HomeKeys svc = service;
                if (svc == null) return;
                Intent i = HomeActivity.intentFor(svc).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                if (text == null) i.putExtra(extra, true);
                else i.putExtra(extra, text);
                try {
                    svc.startActivity(i);
                    hide();
                } catch (RuntimeException e) {
                    horizon.say(R.string.couldnt_open_that);
                }
            }

            @Override
            public void raise() {
                // windows of one kind lie in the order they came: it goes and comes back within a frame
                main.post(() -> {
                    if (!showing || quiet) return;
                    unmount();
                    mount(false);
                });
            }

            @Override
            public void skip(String app, Runnable done) {
                final HomeKeys svc = service;
                if (svc == null || app == null) return;
                skipIo.execute(() -> {
                    // Verify app is still in front before clicking its accessibility skip button!
                    if (showing && app.equals(svc.inFront())) {
                        SkipButton.find(svc, app, true);
                    }
                    if (done != null) main.post(done);
                });
            }
        });
        root.addView(horizon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        quietVeil = new FrameLayout(s);
        quietVeil.setBackgroundColor(Color.BLACK);
        quietHint = Ui.text(s, 15, Ui.medium, 0xB3FFFFFF);
        quietHint.setText(R.string.screen_off_press_any_button);
        quietVeil.addView(quietHint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        quietVeil.setVisibility(View.GONE);
        root.addView(quietVeil, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return true;
    }

    private static int stripHeight() {
        return Ui.dp(CalmHorizon.EXPANDED_H_DP + CalmHorizon.HEADROOM_DP);
    }

    private static boolean mount(boolean darkScreen) {
        if (wm == null || root == null) return false;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                darkScreen ? WindowManager.LayoutParams.MATCH_PARENT : stripHeight(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                        | (darkScreen && playing() ? WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON : 0),
                darkScreen ? PixelFormat.OPAQUE : PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM | Gravity.START;
        lp.windowAnimations = 0;
        lp.setTitle("Aura quick controls");
        if (darkScreen) lp.screenBrightness = 0.01f;
        try {
            if (root.getParent() != null) wm.updateViewLayout(root, lp);
            else wm.addView(root, lp);
            return true;
        } catch (RuntimeException e) {
            Trouble.caught("quick-layer mount", e);
            return false;
        }
    }

    private static void unmount() {
        if (wm == null || root == null || root.getParent() == null) return;
        try {
            wm.removeViewImmediate(root);
        } catch (RuntimeException ignored) {
            try {
                wm.removeView(root);
            } catch (RuntimeException ignored2) {
            }
        }
    }

    private static void keepAwake(boolean on) {
        if (wm == null || root == null || root.getParent() == null) return;
        try {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) root.getLayoutParams();
            int next = on
                    ? (lp.flags | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    : (lp.flags & ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (next != lp.flags) {
                lp.flags = next;
                wm.updateViewLayout(root, lp);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private static boolean playing() {
        MediaWatch.Playing p = service != null ? MediaWatch.now(service) : null;
        return p != null && p.playing;
    }

    private static void listenMedia(boolean on) {
        if (on) MediaWatch.onChange = mediaChanged;
        else if (MediaWatch.onChange == mediaChanged) MediaWatch.onChange = null;
    }

    private static void listenVolume(Context c, boolean on) {
        if (on == volumeListening) return;
        volumeListening = on;
        try {
            if (on) c.registerReceiver(volumeReceiver, new IntentFilter(VOLUME_CHANGED));
            else c.unregisterReceiver(volumeReceiver);
        } catch (RuntimeException ignored) {
            volumeListening = false;
        }
    }

    private static void lookForSkip(final HomeKeys s, final String app) {
        if (s == null || app == null) return;
        skipIo.execute(() -> {
            final String found = SkipButton.find(s, app, false);
            if (found == null) return;
            main.post(() -> {
                if (showing && !quiet && horizon != null && app.equals(s.inFront())) {
                    horizon.offerSkip(app, found);
                }
            });
        });
    }

    private static void startRepeat(int code) {
        repeating = code;
        repeatSince = SystemClock.uptimeMillis();
        main.removeCallbacks(repeat);
        main.postDelayed(repeat, REPEAT_WAIT_MS);
    }

    private static void stopRepeat() {
        repeating = 0;
        main.removeCallbacks(repeat);
    }

    private static void cancelConfirm() {
        confirmKeyDown = 0;
        confirmLongFired = false;
        main.removeCallbacks(confirmHold);
    }

    private static boolean isDpad(int code) {
        return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    private static boolean passThrough(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_MUTE:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_SLEEP:
            case KeyEvent.KEYCODE_SOFT_SLEEP:
            case KeyEvent.KEYCODE_WAKEUP:
            case KeyEvent.KEYCODE_TV_POWER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD:
                return true;
            default:
                return false;
        }
    }
}

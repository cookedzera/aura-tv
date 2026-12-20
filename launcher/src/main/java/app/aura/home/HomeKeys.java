package app.aura.home;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Home twice from inside any app opens the switcher straight over it, as the TV button does on
 * Apple TV, instead of passing through the home screen first; Home held opens Control Center over
 * it. Android hands Home to the launcher only after it has already gone home, so this needs to see
 * the button sooner: an accessibility service, which sees nothing on screen, only which app is in
 * front and the keys. A single press still goes home, a fifth of a second later, once it's clear
 * no second press is coming.
 *
 * Android does nothing with a held Home on a TV (config_longPressOnHomeBehavior is 0), and sends a
 * remote's Apps key only to the factory launcher (MATCH_SYSTEM_ONLY) and its Recents key to the
 * system's own recents: here both open Aura's instead. Any other button can be given an app.
 *
 * Seeing keys first has a price on some TVs: Android waits for this service's answer to every key
 * (up to half a second), and some firmware then delays releases or drops a held key's repeats. So
 * keys pass through here only while another app is in front, never on Aura's own screens, and not
 * at all while a game controller or a mouse is connected, or the TV is in standby.
 *
 * Google TV and Fire TV keep Home for their own launcher even after Aura is chosen. There this
 * service is what makes Aura home: Home opens Aura instead (on Aura's own screens too, so those
 * keys pass through here as well), and should the TV's launcher come up anyway (after a restart,
 * or with a controller's Home) Aura is brought straight back over it.
 */
public class HomeKeys extends AccessibilityService {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Ui.fit(base));
    }

    private static final long TWICE_MS = 150, LATE_TWICE_MS = 340, HOLD_MS = 550, TEACH_MS = 30_000;
    /** How long the window in front must have stayed put before the key filter changes (see {@link #settleLeft}). */
    private static final long SETTLE_MS = 700;
    /** Android's own word that a volume moved, whoever moved it (sent to everyone, though not in the SDK). */
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    /** Maximum time to wait on Android 11+ for HomeActivity's window focus before releasing the key filter. */
    private static final long FOCUS_WAIT_MS = 2_000;
    /** How long after the screen comes on the filter is looked at again. */
    private static final long WAKE_MS = 800;
    /** A picture of the app in front is refreshed on a press once the last is this old. */
    private static final long REFRESH_MS = 30_000;
    /** Remote buttons given an app: "k<keycode>" (or "s<scancode>" for keys with no code) to a package. */
    static final String KEYS = "remote_keys";
    /** Built-in Aura system actions assignable to remote buttons alongside app packages. */
    static final String ACTION_NIGHT_GLASS = "action:night_glass", ACTION_SCREEN_OFF = "action:screen_off",
            ACTION_CC = "action:cc", ACTION_INPUTS = "action:inputs",
            ACTION_SWITCHER = "action:switcher", ACTION_ALL_APPS = "action:all_apps",
            ACTION_TV_SETTINGS = "action:tv_settings", ACTION_SKIP = "action:skip",
            ACTION_APP_FLIP = "action:app_flip";
    /** KeyEvent.KEYCODE_PROFILE_SWITCH, named only from Android 12: Google TV remotes send it on older TVs too. */
    static final int KEYCODE_PROFILE_SWITCH = 288;
    /** HDMI-CEC menu codes (HdmiCecKeycode.java) and Android 13-15 remote keys (Star / MACRO_1, VIDEO_APP_*, FEATURED_APP_*). */
    static final int KEYCODE_MEDIA_TOP_MENU = 226, KEYCODE_TV_CONTENTS_MENU = 256,
            KEYCODE_TV_MEDIA_CONTEXT_MENU = 257, KEYCODE_VIDEO_APP_1 = 289,
            KEYCODE_FEATURED_APP_1 = 297, KEYCODE_MACRO_1 = 313;
    /** Home goes to Aura even where Android hands it to another launcher (on unless switched off). */
    private static final String TAKEOVER = "home_takeover";
    /** The TV's list of switched-on accessibility services as Aura last wrote it, or last saw it with the service on it. */
    private static final String LIST = "keys_list";
    /** {@link #heal} switches the service off and on this many times at most per start of the process, each given this long. */
    private static final int HEALS = 3;
    private static final long HEAL_WAIT_MS = 20_000;
    /** The service gone from the list this soon after Aura switched it off is still Aura's doing (see {@link #watchList}). */
    private static final long OFF_MS = 5_000;

    /** Running in this process right now. */
    static volatile boolean live;
    /** In-process HomeActivity lifecycle/focus state so Android 11+ refilter waits for window focus. */
    static volatile boolean homeResumed;
    static volatile boolean homeWindowFocused;
    /** The app last in front (Aura's own screens aside), the one before it (for App Flip), and when. */
    static volatile String lastApp, prevApp;
    static volatile long lastAppAt;

    static void noteOpened(String pkg) {
        if (pkg == null || Habits.isSystemNoise(pkg)) return;
        if (lastApp != null && !lastApp.equals(pkg)) prevApp = lastApp;
        lastApp = pkg;
        lastAppAt = System.currentTimeMillis();
    }
    private static volatile HomeKeys running;

    static void onHomeResumed(boolean resumed) {
        homeResumed = resumed;
        if (!resumed) homeWindowFocused = false;
    }

    static void onHomeFocusChanged(boolean focused) {
        homeWindowFocused = focused;
        if (focused) {
            HomeKeys r = running;
            if (r != null) {
                r.pendingUntil = 0;
                r.handler.post(r::refilter);
            }
            passUntil = 0;
        }
    }

    /** Whether Aura steps held volume keys inside other apps (user-togglable in Settings). */
    static final String NATIVE_VOLUME = "tv_handles_keys";

    static boolean canUseNative(Context c) {
        return HomeRole.confirmed(c, HomeRole.Route.DEFAULT) && !hasMappedKeys(c)
                && HomeRole.held(c) && !HomeRole.needsRetest(c, HomeRole.Route.DEFAULT);
    }

    static void setNative(Context c, boolean enable) {
        Prefs.device(c).edit().putBoolean(NATIVE_VOLUME, enable && canUseNative(c)).apply();
        HomeKeys s = running;
        if (s != null) s.refilterSoon();
    }

    static boolean volumeFixOn(Context c) {
        return Prefs.device(c).getBoolean(Prefs.VOLUME_FIX, true);
    }

    static void setVolumeFix(Context c, boolean on) {
        Prefs.device(c).edit().putBoolean(Prefs.VOLUME_FIX, on).apply();
        HomeKeys s = running;
        if (s != null) {
            if (on) s.nativeRepeatsWork = false;
            else s.stopVolumeRepeat();
            s.volumeFreeUntil = 0;
            s.refilterSoon();
        }
    }
    /**
     * How often {@link #heal} has switched the service off and on in this process, and when it last
     * tried or the service was last switched on: Android takes a while to start a service just
     * switched on, and switched off meanwhile it starts all over.
     */
    private static int heals;
    private static volatile long healAt;
    /** When Aura last switched the service off itself; 0 when it hasn't in this process. */
    private static volatile long offAt;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String front, firstFront;
    private long firstUpAt, windowAt;
    /**
     * waiting: a first press is held back; released: it has let go; taken: this press's down was
     * kept from Android; holding: this press became a hold, and its release only needs swallowing;
     * own: a press on Aura's own screen, answered on its release.
     */
    private boolean waiting, released, taken, holding, own;
    /** The remote whose Home or mapped button is down right now; -1 when none. */
    private int pressDevice = -1;
    /** Whether keys come here at all (the XML asks for it; changed as apps come and go). */
    private boolean filtering = true, pad, mouse;
    /** A volume button held down (its key code), and since when; 0 when none. */
    private int volumeHeld;
    private long volumeSince;
    private boolean hasHardwareKeyLog;
    /** Volume key events arrived directly at onKeyEvent, so ACTION_UP is guaranteed (no 6-step cap). */
    private boolean directVolumeEvents;
    /** The firmware writes volume presses and releases to its log (ProfileButton reads them). */
    private boolean keyLog;
    private int expectedVolume = -1;
    private int lastVolumeDir;
    private long lastVolumeStepAt;
    private long lastAuraStepAt;
    private long lastClampAt;
    private long windowVolumeDownAt;
    private int ignoreShowDialogs;
    private long ignoreShowDialogUntil;
    /** Set once the TV's own firmware is seen repeating held volume natively, so Aura never double-steps. */
    private boolean nativeRepeatsWork;
    /** Number of WindowManager/SystemUI volume steps seen during the current hold. */
    private int wmStepsThisHold;
    private long lastHoldStepAt;

    /** One more step during a hold; true once three came less than 250 ms apart, 400 ms into it. */
    private boolean nativeRepeatStep(long now) {
        wmStepsThisHold = now - lastHoldStepAt < 250 ? wmStepsThisHold + 1 : 1;
        lastHoldStepAt = now;
        return wmStepsThisHold >= 3 && now - volumeSince > 400;
    }
    /**
     * Without the hardware key log there's no sure sign the button was let go. So a press is taken
     * for a tap, and steps only so far (VOLUME_TAP_STEPS), unless something says it's really held:
     * the TV's volume dialog log answering and no release having come for a while.
     */
    private static final int VOLUME_TAP_STEPS = 6;
    private int volumeSteps, volumeKeyEvents;
    private boolean holdConfirmed, hasVolEvents;
    /**
     * As Android's own repeat: a short pause after the press (380 ms from hardware key-down to
     * account for {@code KeyboardInterceptor}'s 150 ms chord delay, or 230 ms after
     * {@code WindowManager}'s first volume step), then a smooth step every 90 ms, never past 3 s.
     * The release is read from the TV's log: should it ever be missed, 3 s of steps stops well short
     * of full volume (8 s, as before, was enough to go from quiet to the loudest it goes).
     */
    private static final long VOLUME_HW_WAIT_MS = 380, VOLUME_WM_WAIT_MS = 230, VOLUME_STEP_MS = 90, VOLUME_MAX_MS = 3000;

    /**
     * Without debugging nothing tells Aura a volume button is held, and on many Google TVs the key
     * filter itself swallows its repeats: one step, however long it's held. So once the volume has moved
     * in an app and no more steps follow, the filter lets go until the remote's volume has rested this
     * long, and the TV repeats a held button by itself. Home still comes back to Aura (see {@link #bounce}).
     */
    private static final long VOLUME_FREE_MS = 8_000, VOLUME_QUIET_MS = 700, NATIVE_GAP_MS = 200;
    private static final int NATIVE_STEPS = 4;
    private long volumeFreeUntil, volumeMovedAt;
    private int volumeRun;
    private final Runnable volumeLetGo = () -> {
        if (!volumeBlind() || !inOtherApp() || QuickLayer.isShowing()) return;
        volumeFreeUntil = SystemClock.uptimeMillis() + VOLUME_FREE_MS;
        refilter();
        volumeBack();
    };
    /** The filter back on, once the volume has rested. */
    private final Runnable volumeRested = this::refilter;

    /** Nothing reports volume presses (no debugging, no readable log), and the TV isn't known to repeat them itself. */
    private boolean volumeBlind() {
        return volumeFixActive() && !keyLog && !hasVolEvents && !RawKeys.reading();
    }

    /** Held volume works from the second press on here (see {@link #VOLUME_FREE_MS}): Settings says so. */
    static boolean volumeTapFirst() {
        HomeKeys s = running;
        return s != null && s.volumeBlind() && !(Prefs.device(s).getBoolean(NATIVE_VOLUME, false) && canUseNative(s));
    }

    private void volumeBack() {
        handler.removeCallbacks(volumeRested);
        handler.postDelayed(volumeRested, Math.max(0, volumeFreeUntil - SystemClock.uptimeMillis()) + 50);
    }

    /** Android says the media volume moved from {@code from} to {@code to}. */
    void volumeMoved(int from, int to) {
        if (from == to || !volumeBlind() || !inOtherApp()) return;
        long now = SystemClock.uptimeMillis();
        if (!filtering && now < volumeFreeUntil) {
            // in use: the filter stays away until it rests
            volumeFreeUntil = now + VOLUME_FREE_MS;
            volumeBack();
            return;
        }
        if (!filtering) return;
        volumeRun = now - volumeMovedAt < NATIVE_GAP_MS ? volumeRun + 1 : 1;
        volumeMovedAt = now;
        handler.removeCallbacks(volumeLetGo);
        // a held button repeats here even with the filter on: there's nothing to mend on this TV
        if (volumeRun >= NATIVE_STEPS) {
            nativeRepeatsWork = true;
            return;
        }
        // never in the middle of a hold that does repeat: changing the filter would cut it short
        handler.postDelayed(volumeLetGo, VOLUME_QUIET_MS);
    }

    private boolean volumeFixActive() {
        return volumeFixOn(this) && !nativeRepeatsWork;
    }

    private void stopVolumeRepeat() {
        volumeHeld = 0;
        wmStepsThisHold = 0;
        handler.removeCallbacks(volumeRepeat);
    }

    private final Runnable volumeRepeat = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.uptimeMillis();
            if (volumeHeld == 0 || !filtering || !volumeFixActive() || now - volumeSince > VOLUME_MAX_MS) {
                volumeHeld = 0;
                return;
            }
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null || am.isVolumeFixed()) {
                volumeHeld = 0;
                return;
            }
            int dir = volumeHeld == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1;
            // a tap that no release signal can end: a few steps, not full volume (3 s of steps is
            // every step a 15-step TV has)
            boolean held = hasHardwareKeyLog || directVolumeEvents || holdConfirmed || hasVolEvents && now - volumeSince > 400;
            if (!held && volumeSteps >= VOLUME_TAP_STEPS) {
                volumeHeld = 0;
                return;
            }
            volumeSteps++;
            try {
                int cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
                int base = expectedVolume >= 0 && (cur - expectedVolume) * dir < 0
                        && Math.abs(cur - expectedVolume) <= 4 ? expectedVolume : cur;
                int target = Math.max(0, Math.min(max, base + dir));
                if (target == base) {
                    expectedVolume = target;
                    volumeHeld = 0;
                    return;
                }
                int flags = 0;
                if (hasHardwareKeyLog) {
                    flags = android.media.AudioManager.FLAG_SHOW_UI;
                } else if (now - windowVolumeDownAt > 1800 && now > ignoreShowDialogUntil) {
                    flags = android.media.AudioManager.FLAG_SHOW_UI;
                    ignoreShowDialogs++;
                    ignoreShowDialogUntil = now + 150;
                }
                expectedVolume = target;
                lastVolumeDir = dir;
                lastVolumeStepAt = now;
                lastAuraStepAt = now;
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, target, flags);
            } catch (RuntimeException ex) {
                volumeHeld = 0;
                return;
            }
            handler.postDelayed(this, VOLUME_STEP_MS);
        }
    };

    /**
     * Called by {@link ProfileButton} when a volume key down/up is observed in system logs
     * (necessary on Android TV because {@code KeyboardInterceptor} consumes volume keys inside
     * {@code AccessibilityInputFilter} before {@link #onKeyEvent} or {@code InputDispatcher} key
     * repeats ever run).
     */
    static void onVolumeKey(int key, boolean up) {
        HomeKeys s = running;
        if (s == null) return;
        s.keyLog = true;
        s.volumeKey(key, up, true);
    }

    // ---- buttons the TV leaves to Google TV's home ------------------------------------------------

    /** Realtek's own codes for a remote's app buttons: its key service keeps them from Android. */
    private static final int RTK_NETFLIX = 3001, RTK_NETFLIX_ON = 3002, RTK_YOUTUBE = 3003, RTK_STORE = 3004, RTK_PRIME = 3016;
    /** How long the firmware gets to open something itself before Aura does (it takes about 40 ms). */
    private static final long FIRMWARE_MS = 200;
    private static long firmwareStartAt, seenAt, refusedAt;
    private static int seenKey;
    /** A firmware button just taught: its release does nothing. */
    private static int firmwareTaught = -1;

    /** Buttons that do nothing once Google TV's home is off, as the firmware only asks that home to act. */
    static boolean leftToGoogle(int key) {
        return firmwareApp(key) != null || key == KeyEvent.KEYCODE_TV_INPUT || key == KeyEvent.KEYCODE_ALL_APPS
                || key == KeyEvent.KEYCODE_NOTIFICATION;
    }

    private static String firmwareApp(int key) {
        switch (key) {
            case RTK_NETFLIX:
            case RTK_NETFLIX_ON: return "com.netflix.ninja";
            case RTK_YOUTUBE: return "com.google.android.youtube.tv";
            case RTK_STORE: return "com.android.vending";
            case RTK_PRIME: return "com.amazon.amazonvideo.livingroom";
            default: return null;
        }
    }

    /** The app Android's own key handler would ask Google TV's home to open for this button. */
    private static String brandedApp(Context c, KeyEvent e) {
        String pkg;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_BUTTON_3: pkg = "com.google.android.youtube.tv"; break;
            case KeyEvent.KEYCODE_BUTTON_4: pkg = "com.netflix.ninja"; break;
            case KeyEvent.KEYCODE_BUTTON_6: pkg = "com.disney.disneyplus"; break;
            case KeyEvent.KEYCODE_BUTTON_8: pkg = "com.amazon.amazonvideo.livingroom"; break;
            default: return null;
        }
        // a controller without a layout of its own sends the same numbers
        if (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK)) return null;
        if (!Safety.googleHomeOff(c) || !Safety.installed(c, "com.google.android.tv.globalkeyhandler")) return null;
        return Safety.installed(c, pkg) ? forProfile(c, pkg) : null;
    }

    /** A button reached Aura (its window or its key filter): the log's account of it isn't needed. */
    static void seen(int key) {
        seenKey = key;
        seenAt = SystemClock.uptimeMillis();
    }

    /** The firmware opened a screen by itself (see {@link ProfileButton}). */
    static void onFirmwareStart() {
        firmwareStartAt = SystemClock.uptimeMillis();
    }

    /** An app button whose request nobody answered, as the key handler logged it. */
    static void onRefusedApp(String pkg) {
        HomeKeys s = running;
        long now = SystemClock.uptimeMillis();
        if (s == null || now - refusedAt < 500 || !Safety.googleHomeOff(s)) return;
        refusedAt = now;
        launch(s, forProfile(s, pkg));
    }

    /**
     * A button from Realtek's key service: {@code taken} when Android never gets it. App buttons act
     * on the press, as nothing else will; the rest on the release, unless the firmware opened
     * something or the button reached Aura after all.
     */
    static void onFirmwareKey(int key, boolean up, boolean taken) {
        HomeKeys s = running;
        if (s == null || !Safety.googleHomeOff(s)) return;
        if (taken && teaching()) {
            if (!up) {
                firmwareTaught = key;
                taught(key, 0);
            }
            return;
        }
        if (up && key == firmwareTaught) {
            firmwareTaught = -1;
            return;
        }
        if (!up) firmwareTaught = -1;
        String app = firmwareApp(key);
        if (app != null) {
            if (up || !taken) return;
            String own = mapped(s, key, 0);
            launch(s, own != null ? own : forProfile(s, app));
            return;
        }
        if (!up) return;
        final long at = SystemClock.uptimeMillis();
        s.handler.postDelayed(() -> {
            if (running != s || firmwareStartAt >= at - 50) return;
            // passed on to Android: over an app the key filter has it; on Home, Android itself eats it
            if (!taken && (!homeResumed || s.filtering || seenKey == key && seenAt >= at - 2000)) return;
            String own = mapped(s, key, 0);
            if (own != null) launch(s, own);
            else s.runSystemAction(key == KeyEvent.KEYCODE_TV_INPUT ? ACTION_INPUTS
                    : key == KeyEvent.KEYCODE_ALL_APPS ? ACTION_ALL_APPS : ACTION_CC);
        }, FIRMWARE_MS);
    }

    /**
     * A volume button pressed or let go, as the remote's receiver itself reported it ({@link RawKeys}):
     * a sure press and release, as the hardware key log gives where the firmware writes one. Where
     * it does, that log is used and this is left out, so a press isn't counted twice.
     */
    static void onRawVolumeKey(int key, boolean up) {
        HomeKeys s = running;
        if (s != null && !s.keyLog) s.volumeKey(key, up, true);
    }

    private void volumeKey(int key, boolean up, boolean fromHardwareLog) {
        if (fromHardwareLog) hasHardwareKeyLog = true;
        if (up) {
            stopVolumeRepeat();
            return;
        }
        if (!volumeFixActive()) return;
        long now = SystemClock.uptimeMillis();
        if (expectedVolume < 0 || now - lastVolumeStepAt > 600) {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) {
                try {
                    expectedVolume = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                } catch (RuntimeException ignored) {
                }
            }
        }
        lastVolumeDir = key == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1;
        lastVolumeStepAt = now;
        if (!filtering) return;
        volumeHeld = key;
        volumeSince = now;
        volumeSteps = 0;
        volumeKeyEvents = 0;
        wmStepsThisHold = 0;
        holdConfirmed = false;
        handler.removeCallbacks(volumeRepeat);
        handler.postDelayed(volumeRepeat, fromHardwareLog ? VOLUME_HW_WAIT_MS : VOLUME_WM_WAIT_MS);
    }

    /**
     * Called by {@link ProfileButton} when {@code AudioService} logs a {@code STREAM_MUSIC}
     * {@code volume_changed} event (`[3,old,new,max,caller]`). Detects when the TV firmware already
     * repeats volume natively (to prevent double-stepping/acceleration) and clamps genuine backward
     * bounces from non-system apps (e.g. Spotify TV) without fighting Volume Regulator or system audio.
     */
    static void onSystemVolumeChanged(int oldVal, int newVal, int maxVal, String caller) {
        HomeKeys s = running;
        if (s == null || caller == null) return;
        long now = SystemClock.uptimeMillis();
        boolean isWm = "WindowManager".equals(caller);
        boolean isSystemUi = !isWm && caller.toLowerCase(Locale.ROOT).contains("systemui");
        if (isWm) {
            int dir = Integer.compare(newVal, oldVal);
            int heldDir = s.volumeHeld == KeyEvent.KEYCODE_VOLUME_UP ? 1
                    : s.volumeHeld == KeyEvent.KEYCODE_VOLUME_DOWN ? -1 : 0;
            if (s.volumeHeld != 0 && dir != 0 && dir == heldDir) {
                // Three steps close together, well into one hold, prove the TV repeats held volume
                // natively: stop Aura's 90 ms loop instead of stacking on top of it. Two quick taps,
                // or firmware that repeats once or twice and stops, never get here.
                if (s.nativeRepeatStep(now)) {
                    s.nativeRepeatsWork = true;
                    s.stopVolumeRepeat();
                    s.refilterSoon();
                }
            }
            s.expectedVolume = newVal;
            if (dir != 0) s.lastVolumeDir = dir;
            s.lastVolumeStepAt = now;
            s.windowVolumeDownAt = now;
            s.ignoreShowDialogs = 1;
            s.ignoreShowDialogUntil = now + 100;
            if (s.filtering && !s.hasHardwareKeyLog && s.hasVolEvents && s.volumeHeld == 0 && dir != 0 && s.volumeFixActive()) {
                s.volumeKey(dir > 0 ? KeyEvent.KEYCODE_VOLUME_UP : KeyEvent.KEYCODE_VOLUME_DOWN, false, false);
                s.wmStepsThisHold = 1;
                s.lastHoldStepAt = SystemClock.uptimeMillis();
            }
            return;
        }
        if (isSystemUi) {
            int dir = Integer.compare(newVal, oldVal);
            int heldDir = s.volumeHeld == KeyEvent.KEYCODE_VOLUME_UP ? 1
                    : s.volumeHeld == KeyEvent.KEYCODE_VOLUME_DOWN ? -1 : 0;
            if (s.volumeHeld != 0 && dir != 0 && dir == heldDir
                    && now - s.volumeSince > 50 && now - s.lastAuraStepAt > 120) {
                if (s.nativeRepeatStep(now)) {
                    s.nativeRepeatsWork = true;
                    s.stopVolumeRepeat();
                    s.refilterSoon();
                }
            }
            s.expectedVolume = newVal;
            return;
        }
        if (caller.equals(s.getPackageName())) {
            // Never let Aura's own clamp echo refresh lastVolumeStepAt or overwrite expectedVolume.
            if (now - s.lastClampAt < 150) return;
            s.expectedVolume = newVal;
            if (s.volumeHeld != 0) s.lastVolumeStepAt = now;
            return;
        }
        if (s.isExemptVolumeCaller(caller)) {
            s.expectedVolume = newVal;
            return;
        }
        // Only clamp genuine backward regressions from non-system apps (e.g. Spotify TV) while the
        // user is actively holding volume with Aura's fix active; never clamp forward steps.
        if (!s.filtering || s.volumeHeld == 0 || !s.volumeFixActive() || s.lastVolumeDir == 0) return;
        if ((newVal - oldVal) * s.lastVolumeDir >= 0) return;
        if (s.expectedVolume >= 0 && now - s.lastVolumeStepAt < 750 && newVal != s.expectedVolume
                && (newVal - s.expectedVolume) * s.lastVolumeDir < 0) {
            android.media.AudioManager am = (android.media.AudioManager) s.getSystemService(AUDIO_SERVICE);
            if (am != null) {
                try {
                    s.lastClampAt = now;
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, s.expectedVolume, 0);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Boolean> exemptVolume = new java.util.concurrent.ConcurrentHashMap<>();

    /** System, OEM/vendor TV/audio/CEC/HDMI services, and volume regulators: never clamped. */
    private boolean isExemptVolumeCaller(String caller) {
        Boolean cached = exemptVolume.get(caller);
        if (cached != null) return cached;
        boolean exempt = computeExemptVolumeCaller(caller);
        if (exemptVolume.size() >= 64) exemptVolume.clear();
        exemptVolume.put(caller, exempt);
        return exempt;
    }

    private boolean computeExemptVolumeCaller(String caller) {
        if ("android".equals(caller) || "system".equals(caller)) return true;
        String lo = caller.toLowerCase(Locale.ROOT);
        if (lo.startsWith("com.android.") || lo.contains("systemui") || lo.contains("tv.settings")) return true;
        if (lo.contains("audio") || lo.contains("volume") || lo.contains("cec") || lo.contains("hdmi")) return true;
        if (lo.startsWith("vendor.") || lo.startsWith("com.mediatek.") || lo.startsWith("com.realtek.")
                || lo.contains("tvservice") || lo.contains("tvmanager") || lo.contains("tvinput")
                || lo.contains("tvhal") || lo.contains("dtv")) return true;
        if (lo.startsWith("com.google.android.tv") && !lo.contains("youtube")) return true;
        try {
            android.content.pm.ApplicationInfo ai = getPackageManager().getApplicationInfo(caller, 0);
            if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        return false;
    }

    /**
     * Called by {@link ProfileButton} when {@code SystemUI} logs {@code vol.Events}
     * ({@code writeEvent key STREAM_MUSIC} or {@code writeEvent show_dialog volume_changed}).
     * On {@code ACTION_UP}, {@code AudioService.handleVolumeKey} calls {@code postVolumeChanged}
     * with {@code FLAG_SHOW_UI | FLAG_FROM_KEY} without changing the volume level.
     */
    static void onSystemVolumeDialogEvent(boolean isKeyEvent) {
        HomeKeys s = running;
        if (s == null) return;
        s.hasVolEvents = true;
        if (s.volumeHeld == 0 || s.hasHardwareKeyLog) return;
        long now = SystemClock.uptimeMillis();
        if (isKeyEvent) {
            // the first key line after the press is the press's own; the next is the release, however
            // quick the tap (a release inside the 120 ms used to be missed, and the ramp ran on)
            if (++s.volumeKeyEvents >= 2 || now - s.volumeSince > 120 && now - s.windowVolumeDownAt > 120) {
                s.stopVolumeRepeat();
            }
            return;
        }
        if (s.ignoreShowDialogs > 0 && now < s.ignoreShowDialogUntil) {
            s.ignoreShowDialogs--;
            return;
        }
        if (now - s.volumeSince > 120 && now - s.windowVolumeDownAt > 120) {
            s.stopVolumeRepeat();
        }
    }
    /** A mapped remote button held down: short press opens its app, holding reassigns it. */
    private int mappedKeyDown = -1, mappedScanDown = -1, mappedDevice = -1;
    private boolean mappedHoldFired;
    /** Keys whose ACTION_DOWN was handled immediately by Aura, so their ACTION_UP is cleanly swallowed. */
    private final android.util.SparseBooleanArray takenDown = new android.util.SparseBooleanArray();
    private long takenAt;

    private void take(int key) {
        takenDown.put(key, true);
        takenAt = SystemClock.uptimeMillis();
    }
    private final Runnable mappedHold = () -> {
        if (mappedKeyDown < 0 || mappedHoldFired) return;
        mappedHoldFired = true;
        if (!Profiles.kids(this)) openKeyPicker(mappedKeyDown, mappedScanDown);
    };
    /** How late D-pad releases arrive, smoothed: the firmware's own delay, for Settings to show. */
    private long lag, lagN;
    private InputManager.InputDeviceListener devices;
    /** The screen going off and coming on, heard while the service is connected. */
    private BroadcastReceiver screen;
    /** Whether a package is an app you open (it has a launcher entry), cached: overlays and dialogs aren't. */
    private final HashMap<String, Boolean> openable = new HashMap<>();
    /** Whether a window's "package/class" is an activity, cached: an app's pop-ups and panels aren't. */
    private final HashMap<String, Boolean> activities = new HashMap<>();
    /** The TV's other home screens, as "package/class". */
    private java.util.Set<String> others = java.util.Collections.emptySet();
    /** {@link #others} has been read: a TV still starting can take seconds over it. */
    private boolean othersRead;
    /** Whether Home resolves to Aura, read at most every few seconds (it's a call into Android). */
    private boolean aurasHome;
    private long homeReadAt = -1;
    /** Bringing Aura back over the TV's own launcher, kept from ever becoming a tug of war. */
    private long bouncedAt, restUntil, pendingUntil;
    /** Until when the TV's own home may come up unanswered: Aura opened the TV's settings. */
    private static volatile long passUntil;

    /** Aura is opening the TV's settings: the TV's home showing on the way there isn't a Home press. */
    static void letTvHomePass() {
        // Fire OS opens its settings through Amazon's home, and a stick takes its time
        HomeKeys s = running;
        passUntil = SystemClock.uptimeMillis() + (s != null && Trouble.fireTv(s) ? 6_000 : 4_000);
    }

    static void cancelTvHomePass() {
        passUntil = 0;
    }
    private int bounces;
    private final Runnable goHome = () -> {
        handler.removeCallbacks(this.held);
        waiting = false;
        // from the 1 s safety post (no release ever came): the press is over, or refilter() would
        // keep waiting for a release that isn't coming
        if (!released) taken = false;
        home();
        refilterSoon();
    };
    /** Still down after a moment: Control Center, live over the app in front without stopping it. */
    private final Runnable held = () -> {
        if (!waiting || released || !taken) return;
        handler.removeCallbacks(goHome);
        waiting = false;
        holding = true;
        if (Profiles.kids(this)) {
            home();
            return;
        }
        if (!(inOtherApp() && controls(false)) && !open("aura_cc", front)) {
            home();
        }
    };
    private final Runnable refilter = this::refilter;
    /** When the last key came through the filter, so it isn't switched under a held button. */
    private long lastKeyAt;
    private final Runnable settleShot = () -> {
        if (front != null && !front.equals(getPackageName()) && !midVideo()) shoot(front);
    };
    private final Runnable settleShotLate = () -> {
        if (front != null && !front.equals(getPackageName()) && !midVideo()) shoot(front);
    };

    /** The quick controls are made ready once an app is open, where nothing of Aura's is on screen to stutter. */
    private final Runnable rehearse = () -> {
        if (running == this && inOtherApp() && filtering && !Profiles.kids(this)) QuickLayer.warm(this);
    };

    private boolean inOtherApp() {
        return front != null && !front.equals(getPackageName());
    }

    /**
     * The quick controls over the app in front: as a layer the app never hears of, so its film
     * plays on, wherever the remote's buttons come through here; as a screen over it otherwise.
     */
    private boolean controls(boolean toggle) {
        if (!LivePanel.isShowing() && filtering && inOtherApp() && !Profiles.kids(this) && QuickLayer.show(this, toggle)) return true;
        return LivePanel.show(this, false, toggle);
    }

    /** The same for the phone's remote and the TV's own panel button. Main thread. */
    static boolean controls(Context c, boolean toggle) {
        HomeKeys s = running;
        return s != null && s.inOtherApp() ? s.controls(toggle) : LivePanel.show(c, false, toggle);
    }

    /** The screen black, its sound going on; the same again brings the picture back. Main thread. */
    static void quiet(Context c) {
        HomeKeys s = running;
        if (s != null && s.filtering && s.inOtherApp() && !LivePanel.isShowing() && QuickLayer.quiet(s)) return;
        try {
            c.startActivity(new Intent(c, LivePanel.class)
                    .putExtra("quiet", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
    }

    /** The other app in front, or null on Aura's own screens. */
    String inFront() {
        return inOtherApp() ? front : null;
    }

    /** The quick controls' layer is gone: the buttons go back to whatever needs them now. */
    void layerGone() {
        refilterSoon();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration now) {
        super.onConfigurationChanged(now);
        QuickLayer.drop();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level != TRIM_MEMORY_UI_HIDDEN && level >= TRIM_MEMORY_RUNNING_CRITICAL && !QuickLayer.isShowing()) QuickLayer.drop();
    }

    /**
     * On a small TV (light mode), no picture is taken of an app while it's playing: the capture
     * is a frame the GPU has to stop for, and a protected video comes out black and is thrown
     * away anyway, so it only cost a stutter. Its picture is taken while you browse it instead;
     * the Home press still takes one.
     */
    private boolean midVideo() {
        if (!Perf.light(this)) return false;
        MediaWatch.Playing p = MediaWatch.now(this);
        return p != null && p.playing && front.equals(p.pkg);
    }

    /** Aura, with what to show; false when it couldn't be started. */
    private boolean open(String extra, String over) {
        try {
            startActivity(HomeActivity.intentFor(this)
                    .putExtra(extra, over)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Opens Aura straight to the app picker for a held remote button. */
    private void openKeyPicker(int code, int scan) {
        try {
            startActivity(HomeActivity.intentFor(this)
                    .putExtra("aura_key_code", code)
                    .putExtra("aura_key_scan", scan)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
    }

    /** Home, wherever it should lead: Aura when another launcher keeps Home, else Android's own. */
    private void home() {
        if (!takeover() || !openHome()) performGlobalAction(GLOBAL_ACTION_HOME);
    }

    /** Aura as Android opens it for Home, so the home screen answers exactly as to its own Home press. */
    private boolean openHome() {
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(this, HomeActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Home is Aura's to answer: Android gives it to another launcher, and that wasn't switched off. */
    private boolean takeover() {
        long now = SystemClock.uptimeMillis();
        if (homeReadAt < 0 || now - homeReadAt > 5000) {
            homeReadAt = now;
            aurasHome = HomeRole.held(this);
        }
        return !aurasHome && takeover(this);
    }

    static boolean takeover(Context c) {
        return Prefs.device(c).getBoolean(TAKEOVER, true);
    }

    static void setTakeover(Context c, boolean on) {
        if (takeover(c) != on) HomeRole.forgetTest(c);
        Prefs.device(c).edit().putBoolean(TAKEOVER, on).apply();
        HomeKeys s = running;
        if (s != null) {
            s.homeReadAt = -1;
            s.refilterSoon();
        }
    }

    /**
     * An app was installed, updated or removed: check packages and launchers afresh next time. Asking
     * Android for the launchers takes long while it installs, so that's done off the main thread;
     * the ones known before stand until the answer is in.
     */
    static void packagesChanged() {
        HomeKeys s = running;
        if (s == null) return;
        s.handler.post(() -> {
            s.openable.clear();
            s.activities.clear();
            s.exemptVolume.clear();
            s.homeReadAt = -1;
        });
        refreshOthers(s);
    }

    private static void refreshOthers(HomeKeys s) {
        final Context app = s.getApplicationContext();
        final int gen = OTHERS_GEN.incrementAndGet();
        new SafeThread(() -> {
            final java.util.Set<String> found = HomeRole.others(app);
            s.handler.post(() -> {
                // a later install asked again, or Android connected the service again: theirs is newer
                if (running != s || gen != OTHERS_GEN.get()) return;
                s.others = found;
                s.othersRead = true;
            });
        }, "launchers").start();
    }

    private static final java.util.concurrent.atomic.AtomicInteger OTHERS_GEN = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * The TV's own launcher came up anyway: Aura over it at once. Three times in ten seconds is a
     * tug of war (something keeps opening it on purpose), so then it's left alone for a minute.
     */
    private void bounce() {
        if (!takeover()) return;
        long now = SystemClock.uptimeMillis();
        // One stock Home transition can produce a burst of identical window events.
        // Only count a new launch once the previous one completed or timed out.
        if (now < restUntil || now < pendingUntil || homeWindowFocused) return;
        // Fire OS 8 announces Amazon's home once more when Aura is already up
        if (homeResumed && Trouble.fireTv(this)) return;
        // Aura has just opened the TV's settings: on Fire OS 8 they open through Amazon's home (the
        // settings app starts a Home intent, and the pages live inside Amazon's launcher), so keep
        // the pass window active until it expires or the user explicitly presses Home
        if (now < passUntil) {
            return;
        }
        if (now - bouncedAt > 10_000) bounces = 0;
        bouncedAt = now;
        if (++bounces > 3) {
            bounces = 0;
            restUntil = now + 60_000;
            return;
        }
        // Android 9 and older hold Aura back for up to five seconds after Home: covered meanwhile
        pendingUntil = now + 900;
        HomeCover.show(this);
        if (!openHome()) {
            pendingUntil = 0;
            HomeCover.hide(false);
        }
    }

    /** Fire OS can put Amazon's home up in standby without a word: what shows after waking is looked at once. */
    private final Runnable wokeElsewhere = () -> {
        if (homeResumed || !takeover()) return;
        new SafeThread(() -> {
            android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            final String pkg;
            try {
                CharSequence cs = root.getPackageName();
                if (cs == null) return;
                pkg = cs.toString();
            } finally {
                root.recycle();
            }
            handler.post(() -> {
                if (!homeResumed && isOther(pkg)) bounce();
            });
        }, "woke").start();
    };

    /** An activity's window, not a dialog, panel or pop-up drawn over one. */
    private boolean activity(String pkg, String cls) {
        String key = pkg + "/" + cls;
        Boolean is = activities.get(key);
        if (is == null) {
            try {
                getPackageManager().getActivityInfo(new ComponentName(pkg, cls), 0);
                is = true;
            } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
                is = false;
            }
            activities.put(key, is);
        }
        return is;
    }

    /** Whether the service is meant to be on: switched on by Aura or by hand, and not switched off since. */
    static boolean wanted(Context c) {
        return Prefs.device(c).getBoolean("keys_wanted", false);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        live = true;
        heals = 0;
        running = this;
        // the list as it stands with the service running: a change to it by anyone else is theirs (relist)
        Prefs.device(this).edit().putBoolean("keys_wanted", true).putString(LIST, list(this)).apply();
        refreshOthers(this);
        // the TV has just started and opened its own launcher before this service was up
        if (SystemClock.elapsedRealtime() < 180_000) handler.postDelayed(this::afterBoot, 1500);
        handler.removeCallbacks(rehearse);
        handler.postDelayed(rehearse, 2500);
        InputManager im = (InputManager) getSystemService(Context.INPUT_SERVICE);
        if (im != null) {
            // Android can connect the service again without unbinding; one listener is enough
            if (devices != null) im.unregisterInputDeviceListener(devices);
            devices = new InputManager.InputDeviceListener() {
                @Override
                public void onInputDeviceAdded(int id) {
                    padChanged();
                }

                @Override
                public void onInputDeviceRemoved(int id) {
                    // a Bluetooth remote dropping mid-press never sends the release: end only the press from that device
                    if (id == pressDevice && (taken || waiting || holding)) pressCutShort();
                    if (id == mappedDevice && mappedKeyDown >= 0) clearMappedDown();
                    takenDown.clear();
                    stopVolumeRepeat();
                    padChanged();
                }

                @Override
                public void onInputDeviceChanged(int id) {
                    padChanged();
                }
            };
            im.registerInputDeviceListener(devices, handler);
        }
        pad = padConnected();
        mouse = mouseConnected();
        // standby and waking: heard once, however often Android connects the service
        if (screen == null) {
            screen = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    if (VOLUME_CHANGED.equals(i.getAction())) {
                        if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) == android.media.AudioManager.STREAM_MUSIC) {
                            volumeMoved(i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1),
                                    i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1));
                        }
                    } else if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                        asleep();
                    } else {
                        windowAt = SystemClock.uptimeMillis();
                        Renderer.standby(false);
                        ProfileButton.start(HomeKeys.this);
                        handler.removeCallbacks(refilter);
                        handler.postDelayed(refilter, WAKE_MS);
                        handler.removeCallbacks(wokeElsewhere);
                        if (Trouble.fireTv(HomeKeys.this)) handler.postDelayed(wokeElsewhere, 1_000);
                    }
                }
            };
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(VOLUME_CHANGED);
            registerReceiver(screen, f);
        }
        refilter();
        if (front == null) askFront(null);
        ProfileButton.start(this);
        final Context app = getApplicationContext();
        new SafeThread(() -> DailyJob.healing(app, true), "healing").start();
        NightGlass.attachService(this);
        AuraLink.apply(this);
    }

    /**
     * Just after a restart: the launcher Android opened is the TV's own, and Aura takes its place.
     * Only when that's certain (the usage history says so), or on a box with no inputs of its own
     * (a TV may have started on its tuner or an HDMI input, and stays there), and never when an
     * external HDMI-CEC device woke the TV via One Touch Play.
     */
    private void afterBoot() {
        // not known yet which apps are launchers: the TV's own in front would be taken for any app, and left there
        if (!othersRead && running == this && SystemClock.elapsedRealtime() < 180_000) {
            handler.postDelayed(this::afterBoot, 300);
            return;
        }
        if (!takeover() || Cec.externalActiveSource(this)) return;
        if (front == null) askFront(this::takeHome);
        else takeHome();
    }

    private void takeHome() {
        if (front != null ? isOther(front) : !hasInputs()) openHome();
    }

    /**
     * Which app is in front, from the usage history, while nothing has been seen live yet; then
     * {@code then}. Asked behind the screen: just after a restart Android reads that history from
     * storage first, and home, which shares this thread, stood still for a second or more.
     */
    private void askFront(Runnable then) {
        new SafeThread(() -> {
            final String last = lastForeground();
            handler.post(() -> {
                if (!live || running != this) return;
                if (front == null && last != null) {
                    front = last;
                    refilter();
                }
                if (then != null) then.run();
            });
        }, "front").start();
    }

    private String lastForeground() {
        if (!Habits.granted(this)) return null;
        String last = lastForeground(180_000);
        // updated in the middle of a film: it came up long before the last three minutes
        return last != null ? last : lastForeground(4 * 3_600_000L);
    }

    private String lastForeground(long back) {
        try {
            android.app.usage.UsageStatsManager usm = Compat.svc(this, android.app.usage.UsageStatsManager.class);
            long now = System.currentTimeMillis();
            android.app.usage.UsageEvents ev = usm.queryEvents(now - back, now);
            android.app.usage.UsageEvents.Event e = new android.app.usage.UsageEvents.Event();
            String last = null;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) last = e.getPackageName();
            }
            return last;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private boolean isOther(String pkg) {
        for (String o : others) if (o.startsWith(pkg + "/")) return true;
        return false;
    }

    private boolean hasInputs() {
        if (Compat.noTvInputs(this)) return false;
        android.media.tv.TvInputManager tim = (android.media.tv.TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
        try {
            java.util.List<android.media.tv.TvInputInfo> list = tim != null ? tim.getTvInputList() : null;
            return list != null && !list.isEmpty();
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * This service answers Home in every app: should it ever throw, Android ends it, and Home stops
     * working on the whole TV until it's switched back on. So whatever goes wrong in one event is
     * noted and that event let go.
     */
    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        try {
            handleEvent(e);
        } catch (Throwable ex) {
            // an error here would take the process down, and on Android 11 and later a service that
            // died isn't started again until Aura is opened by hand: the Home button would be dead
            Trouble.caught("Home button service (window)", ex);
        }
    }

    private void handleEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        String pkg = e.getPackageName().toString();
        String cls = e.getClassName() != null ? e.getClassName().toString() : null;
        if ("android.service.dreams.DreamActivity".equals(cls)) QuickLayer.covered();
        // nor is a layer of Aura's own over an app (the quick controls, the cover over a slow Home). Android
        // says so a moment later, when the layer may be gone again: taken for Home, it would let go
        // of the remote's buttons with the app still in front
        if (pkg.equals(getPackageName()) && (cls == null ? QuickLayer.isShowing() : !activity(pkg, cls))) return;
        // Screensaver (DreamActivity) and LivePanel start/exit are not app changes: don't overwrite front or refilter.
        if ("android.service.dreams.DreamActivity".equals(cls) || LivePanel.class.getName().equals(cls)
                || PanelBridge.class.getName().equals(cls)) return;
        windowAt = SystemClock.uptimeMillis();
        // Aura's home is up: whatever covered the wait for it goes (the cover's own window doesn't count)
        if (pkg.equals(getPackageName()) && HomeActivity.class.getName().equals(cls)) HomeCover.hide(true);
        // a Fire TV set changing inputs passes by Amazon's home on its way to the picture
        if (cls != null && (cls.endsWith(".StartAmazonInputActivity") || cls.endsWith(".PassthroughPlayerActivity"))) letTvHomePass();
        // the TV's own launcher came up (Google TV's, say, which keeps Home): Aura goes back over it
        // Google TV's "who's watching" picker: this TV's firmware (Realtek's key service) opens it
        // straight from the remote's profile button, before any app sees the key, and Google TV
        // raises it by itself on waking. Aura's own picker takes its place
        if (cls != null && pkg.equals(Safety.GOOGLE_TV_HOME) && cls.endsWith(".ProfileChooserActivity") && takeover()) {
            front = null;
            refilter();
            open("aura_profiles", "");
            return;
        }
        if (cls != null && others.contains(pkg + "/" + cls)) {
            // no app is in front now: no picture is taken of the launcher under an app's name
            front = null;
            QuickLayer.hide();
            handler.removeCallbacks(settleShot);
            handler.removeCallbacks(settleShotLate);
            refilter();
            bounce();
            return;
        }
        // voice search, the keyboard, volume and system dialogs come and go over an app without replacing it
        Boolean ok = openable.get(pkg);
        if (ok == null) {
            ok = pkg.equals(getPackageName()) || getPackageManager().getLeanbackLaunchIntentForPackage(pkg) != null
                    || getPackageManager().getLaunchIntentForPackage(pkg) != null;
            openable.put(pkg, ok);
        }
        // An external player launched by URI may have no launcher icon. It
        // is a real foreground activity for remote routing, but cannot be
        // reopened from Recents. Never take a preview or teach Habits about it.
        if (!ok && cls != null && !Habits.isSystemNoise(pkg) && activity(pkg, cls)) {
            if (!pkg.equals(front)) QuickLayer.hide();
            front = pkg;
            handler.removeCallbacks(settleShot);
            handler.removeCallbacks(settleShotLate);
            refilter();
            return;
        }
        // nor do an app's own pop-ups: another app's dialog over the one you're in doesn't make it the app in front
        if (ok && cls != null && !pkg.equals(getPackageName()) && !activity(pkg, cls)) ok = false;
        if (ok) {
            if (!pkg.equals(front) && !pkg.equals(getPackageName()) && !Habits.isSystemNoise(pkg)) {
                // recent apps learn it here, however it was opened (a remote's own button, another app)
                noteOpened(pkg);
                Habits.noteOpened(this, pkg);
            }
            // the controls were for the app before
            if (!pkg.equals(front)) QuickLayer.hide();
            front = pkg;
            handler.removeCallbacks(rehearse);
            handler.postDelayed(rehearse, 2500);
            // A real trip to another app ends the previous return. A fight between
            // launchers alone must still trip the existing loop breaker.
            if (!pkg.equals(getPackageName()) && !Habits.isSystemNoise(pkg)) {
                bounces = 0;
                pendingUntil = 0;
                restUntil = 0;
            }
            refilter();
            // a picture once the app has drawn its first screen, and again once it has loaded (a
            // splash screen is mostly black and isn't kept): every app has one, pressed or not
            handler.removeCallbacks(settleShot);
            handler.removeCallbacks(settleShotLate);
            if (!pkg.equals(getPackageName()) && Previews.on(this)) {
                handler.postDelayed(settleShot, 4000);
                handler.postDelayed(settleShotLate, 12000);
            }
        }
    }

    // ---- when keys come here at all -------------------------------------------------------------

    /**
     * On while another app is in front (or a button is being taught), off on Aura's own screens and
     * with a controller in. On Aura's own screens too where another launcher keeps Home, or once a
     * button has an app: some buttons (Apps, Recents) never reach Aura's window. Never with a mouse
     * in that can't send Home (see {@link #mouseConnected}), teaching or not, nor in standby.
     */
    private void refilter() {
        // never between a press and its release: Android would see only half of it
        if (taken || waiting || holding) return;
        if (takenDown.size() > 0 && SystemClock.uptimeMillis() - takenAt < 3000 && interactive()) {
            refilterLater();
            return;
        }
        if (firstFront != null && released && SystemClock.uptimeMillis() - firstUpAt < LATE_TWICE_MS) {
            refilterLater();
            return;
        }
        firstFront = null;
        boolean want = wish();
        if (want != filtering) {
            long now = SystemClock.uptimeMillis();
            long settle = settleLeft(now, windowAt);
            if (settle > 0) {
                handler.removeCallbacks(refilter);
                handler.postDelayed(refilter, settle);
                return;
            }
            // Android 11+: wait for HomeActivity's window focus before dropping the key filter so
            // InputDispatcher does not flush the queued focus message, bounded by FOCUS_WAIT_MS.
            if (android.os.Build.VERSION.SDK_INT >= 30 && !want && getPackageName().equals(front)
                    && homeResumed && !homeWindowFocused && windowAt > 0) {
                long left = windowAt + FOCUS_WAIT_MS - now;
                if (left > 0) {
                    handler.removeCallbacks(refilter);
                    handler.postDelayed(refilter, left);
                    return;
                }
            }
            // changing the flag makes Android drop whatever key is held right now (and its repeats):
            // letting the filter go waits until the remote has been quiet for a moment
            if (!want && now - lastKeyAt < 300) {
                handler.removeCallbacks(refilter);
                handler.postDelayed(refilter, 300);
                return;
            }
            if (!want) {
                stopVolumeRepeat();
                takenDown.clear();
            }
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) return;
            if (want) info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            else info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            setServiceInfo(info);
            filtering = want;
        }
        // the remote's own presses, for a volume button held in an app (see RawKeys), unless the
        // TV's log already reports volume presses, the user turned the fix off, or native repeats work
        RawKeys.watch(this, filtering && !keyLog && volumeFixActive());
    }

    /**
     * Whether keys should come here now (see {@link #refilter}). The screen is asked about afresh
     * each time: a wake whose broadcast never came can't leave the filter off.
     */
    boolean wish() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        // every button is for the controls while they're up
        if (QuickLayer.isShowing()) return pm == null || pm.isInteractive();
        if (teaching == null && SystemClock.uptimeMillis() < volumeFreeUntil && inOtherApp()) return false;
        // Some TV firmware stops native repeats whenever an accessibility filter is attached.
        // Opt out before the first key, only on an owner-tested default Home with no remaps.
        if (teaching == null && inOtherApp() && Prefs.device(this).getBoolean(NATIVE_VOLUME, false)
                && canUseNative(this)) return false;
        return !mouse && (teaching != null || !(pad && isGameApp(front)) && (front == null ? takeover()
                : !front.equals(getPackageName()) || hasMappedKeys(this) || takeover()))
                && (pm == null || pm.isInteractive());
    }

    private boolean interactive() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    private void refilterLater() {
        handler.removeCallbacks(refilter);
        handler.postDelayed(refilter, 220);
    }

    /**
     * How much longer the filter must wait after the window in front last changed. From Android 11
     * a window is told it has focus by a message queued with the remote's keys, and Android empties
     * that queue whenever the filter changes: changed just as a window comes up, the message is
     * lost, and that window (Aura's home, or the app just opened) drops every key that follows.
     */
    static long settleLeft(long now, long windowAt) {
        if (android.os.Build.VERSION.SDK_INT < 30 || windowAt <= 0) return 0;
        return Math.max(0, windowAt + SETTLE_MS - now);
    }

    private void refilterSoon() {
        handler.removeCallbacks(refilter);
        handler.post(refilter);
    }

    /**
     * A game controller or a mouse plugged in or paired: games get a controller's buttons as its
     * own, not re-sent through here (and see {@link #mouseConnected}).
     */
    private void padChanged() {
        boolean p = padConnected(), m = mouseConnected();
        if (p == pad && m == mouse) return;
        pad = p;
        mouse = m;
        refilter();
    }

    private static boolean padConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            int s = d.getSources();
            if ((s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD && (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) return true;
        }
        return false;
    }

    /** Emulators and game streaming that don't call themselves games. */
    private static final String[] GAME_APPS = {"com.retroarch", "org.ppsspp.", "org.dolphinemu.", "com.limelight",
            "com.gamepass", "com.xbox.", "com.parsec", "xyz.aethersx2", "org.yuzu.", "org.citra.", "com.epsxe.",
            "com.explusalpha.", "com.reicast.", "org.flycast.", "com.nvidia.geforcenow", "com.nvidia.tegrazone", "emulator"};

    /** A game controller's buttons go straight to this app, with no filter in between. */
    boolean isGameApp(String pkg) {
        return pkg != null && !pkg.equals(getPackageName())
                && (named(pkg, GAME_APPS) || "games".equals(Categories.kind(this, pkg)));
    }

    private static boolean isGamepadButton(int key) {
        return key >= KeyEvent.KEYCODE_BUTTON_A && key <= KeyEvent.KEYCODE_BUTTON_MODE;
    }

    /** True when a non-alphabetic remote (e.g. cheap 2.4 GHz air mouse) sends MOVE_HOME as its Home key. */
    static boolean isAirMouseHome(KeyEvent e) {
        if (e == null || e.getKeyCode() != KeyEvent.KEYCODE_MOVE_HOME) return false;
        return !isAlphaKeyboard(e.getDevice());
    }

    static boolean isAlphaKeyboard(InputDevice d) {
        if (d == null) return true;
        if (d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true;
        try {
            return d.hasKeys(KeyEvent.KEYCODE_A)[0];
        } catch (RuntimeException ex) {
            return true;
        }
    }

    /** Menu key on standard remotes and HDMI-CEC TV remotes (Contents Menu, Context Menu, Top Menu). */
    static boolean isMenuKey(int key) {
        return key == KeyEvent.KEYCODE_MENU || key == KEYCODE_TV_CONTENTS_MENU
                || key == KEYCODE_TV_MEDIA_CONTEXT_MENU || key == KEYCODE_MEDIA_TOP_MENU;
    }

    /** Standard LAST_CHANNEL (229, CEC/OEM) or Linux KEY_LAST (scan 405, unmapped in AOSP Generic.kl). */
    static boolean isLastChannelKey(int key, int scan) {
        return key == KeyEvent.KEYCODE_LAST_CHANNEL || (key == KeyEvent.KEYCODE_UNKNOWN && scan == 405);
    }

    /** Target package for instant two-app App Flip, or null when no alternate app is known. */
    String appFlipTarget() {
        String cur = inFront();
        if (cur == null) return lastApp;
        if (lastApp != null && !cur.equals(lastApp)) return lastApp;
        return prevApp != null && !cur.equals(prevApp) ? prevApp : null;
    }

    private void clearMappedDown() {
        handler.removeCallbacks(mappedHold);
        mappedKeyDown = -1;
        mappedScanDown = -1;
        mappedDevice = -1;
        mappedHoldFired = false;
    }

    /**
     * A mouse plugged in or paired, or an air-mouse remote that can't send Home. With the filter on,
     * Android sends every pointer movement through it too, re-sent from system_server, and two
     * Android 11 firmwares couldn't take that: a Xiaomi froze and restarted, a TCL's system crashed
     * at the first movement. Only from Android 10, where a device can say it's external: TCL's
     * built-in pointer on Android 9 is always there. While one is in, Home twice, Home held, Apps,
     * Recents and buttons given an app don't work inside apps.
     */
    @android.annotation.TargetApi(29)
    private static boolean mouseConnected() {
        if (android.os.Build.VERSION.SDK_INT < 29) return false;
        java.util.List<InputDevice> in = new java.util.ArrayList<>();
        boolean pointer = false;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) continue;
            in.add(d);
            pointer |= d.isExternal() && !d.isVirtual() && (d.getSources() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
        }
        // each question about a key goes to Android and back: asked only with a mouse there to ask about
        if (!pointer) return false;
        java.util.List<Device> all = new java.util.ArrayList<>();
        for (InputDevice d : in) {
            all.add(new Device(d.isExternal(), d.isVirtual(), d.getSources(),
                    d.hasKeys(KeyEvent.KEYCODE_HOME)[0], d.getVendorId(), d.getProductId()));
        }
        return mouseIn(all.toArray(new Device[0]));
    }

    /** An input device as {@link #mouseIn} weighs it. */
    static final class Device {
        final boolean external, virtual, home;
        final int sources, vendor, product;

        Device(boolean external, boolean virtual, int sources, boolean home, int vendor, int product) {
            this.external = external;
            this.virtual = virtual;
            this.sources = sources;
            this.home = home;
            this.vendor = vendor;
            this.product = product;
        }
    }

    /**
     * Whether one of these is a mouse that can't send Home: external (not a pointer the TV builds
     * in), not virtual, and neither it nor a device with its vendor and product id (an air-mouse
     * dongle's keyboard half) has a Home key. Ids 0 and 1 are what built-in receivers report: two
     * devices sharing them needn't be one.
     */
    static boolean mouseIn(Device... all) {
        for (Device d : all) {
            if (!d.external || d.virtual || d.home || (d.sources & InputDevice.SOURCE_MOUSE) != InputDevice.SOURCE_MOUSE) continue;
            boolean home = false;
            if (d.vendor > 1 && d.product > 1) {
                for (Device o : all) home |= o.home && o.vendor == d.vendor && o.product == d.product;
            }
            if (!home) return true;
        }
        return false;
    }

    // ---- keys -----------------------------------------------------------------------------------

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        try {
            return handleKey(e);
        } catch (Throwable ex) {
            // the key goes on to the app as if this service weren't here (see handleEvent's catch)
            Trouble.caught("Home button service (key)", ex);
            return false;
        }
    }

    private boolean handleKey(KeyEvent e) {
        int key = e.getKeyCode();
        // standby and waking are Android's: never held back, taught or given an app here
        if (key == KeyEvent.KEYCODE_POWER || key == KeyEvent.KEYCODE_SLEEP || key == KeyEvent.KEYCODE_SOFT_SLEEP
                || key == KeyEvent.KEYCODE_WAKEUP || key == KeyEvent.KEYCODE_TV_POWER) return false;
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        lastKeyAt = SystemClock.uptimeMillis();
        seen(key);
        if (up && e.getRepeatCount() == 0 && key >= KeyEvent.KEYCODE_DPAD_UP && key <= KeyEvent.KEYCODE_DPAD_RIGHT) measure(e);
        // teaching a button: the next one that isn't for moving around is the one
        // the release of a button just taught: it did its job on the press
        if (up && key == eatUp) {
            eatUp = -1;
            return true;
        }
        if (teaching != null) {
            if (SystemClock.uptimeMillis() > teachUntil) {
                teaching = null;
                refilterSoon();
            } else if (teachable(key)) {
                // taken on the press: a slow release mustn't miss the wait
                if (!up) {
                    final Taught t = teaching;
                    final int scan = e.getScanCode();
                    teaching = null;
                    eatUp = key;
                    handler.post(() -> {
                        t.got(key, scan);
                        refilter();
                    });
                }
                return true;
            }
        }
        if (teaching == null && QuickLayer.key(e)) return true;
        // held volume on devices that do deliver volume keys to onKeyEvent (non-mUseTvRouting builds):
        // Android re-sends every key that passes through here, and a re-sent key gets no repeats of its own.
        if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN) {
            directVolumeEvents = true;
            if (!keyLog) {
                keyLog = true;
                RawKeys.watch(this, false);
            }
            if (!volumeFixActive()) {
                if (up || e.isCanceled()) stopVolumeRepeat();
                return false;
            }
            if (up || e.isCanceled()) {
                volumeKey(key, true, false);
                return false;
            }
            if (e.getRepeatCount() == 0) {
                volumeKey(key, false, false);
                return false;
            }
            holdConfirmed = true;
            return true;
        }
        String app = mapped(this, key, e.getScanCode());
        if (app == null) app = brandedApp(this, e);
        if (app == null && pad && isGamepadButton(key)) return false;
        // Don't ask the compositor for a full-screen capture while it is
        // presenting video and adding the translucent controls window.
        boolean menu = isMenuKey(key) && (up || e.getRepeatCount() > 0 ? takenDown.get(key) : app == null && menuIsOurs());
        boolean panelKey = menu || key == KeyEvent.KEYCODE_SETTINGS || key == KeyEvent.KEYCODE_NOTIFICATION
                || key == KeyEvent.KEYCODE_TV_INPUT || e.getScanCode() == 0xc006b
                || isLastChannelKey(key, e.getScanCode())
                || ACTION_CC.equals(app) || ACTION_INPUTS.equals(app) || ACTION_APP_FLIP.equals(app);
        // the switcher's picture of the app: taken as you leave it by Back as well as by Home, and
        // kept fresh while you browse it, so the card shows the screen you last saw, not its icon
        if (!panelKey && !LivePanel.isShowing() && !up && e.getRepeatCount() == 0
                && key != KeyEvent.KEYCODE_HOME && !isAirMouseHome(e) && key != KeyEvent.KEYCODE_VOLUME_MUTE
                && front != null && !front.equals(getPackageName()) && Previews.on(this)) {
            Long last = shotOf.get(front);
            if ((key == KeyEvent.KEYCODE_BACK || last == null || SystemClock.uptimeMillis() - last > REFRESH_MS) && !midVideo()) shoot(front);
        }
        // a button given an app: short press opens it, holding reassigns it
        if (app != null) {
            if (!up) {
                if (e.getRepeatCount() == 0) {
                    mappedKeyDown = key;
                    mappedScanDown = e.getScanCode();
                    mappedDevice = e.getDeviceId();
                    mappedHoldFired = false;
                    handler.removeCallbacks(mappedHold);
                    handler.postDelayed(mappedHold, HOLD_MS);
                }
            } else {
                boolean match = key == mappedKeyDown && e.getScanCode() == mappedScanDown;
                boolean wasHeld = match && mappedHoldFired;
                if (match) clearMappedDown();
                if (match && !wasHeld && !e.isCanceled()) {
                    if (!runSystemAction(app)) launch(this, app);
                }
            }
            return true;
        }
        // many remotes' only controls button is Menu (or HDMI-CEC Contents/Context/Top Menu): it opens
        // Quick Controls over an app on press, beating the ~330 ms IR/CEC release lag
        if (menu) {
            if (!up) {
                if (e.getRepeatCount() == 0) {
                    take(key);
                    if (!controls(false)) open("aura_cc", front);
                }
            } else {
                takenDown.delete(key);
            }
            return true;
        }
        if (isMenuKey(key)) {
            takenDown.delete(key);
        }
        // Google TV's profile, settings, and notification buttons: fired on ACTION_DOWN to avoid
        // ~330 ms IR/CEC release lag; ACTION_UP is swallowed only when Aura took the matching press
        if (key == KEYCODE_PROFILE_SWITCH || key == KeyEvent.KEYCODE_NOTIFICATION || key == KeyEvent.KEYCODE_SETTINGS) {
            if (!up) {
                if (e.getRepeatCount() == 0) {
                    take(key);
                    String over = front != null && !front.equals(getPackageName()) ? front : "";
                    if (key == KEYCODE_PROFILE_SWITCH) {
                        open("aura_profiles", "");
                    } else if (!Profiles.kids(this)) {
                        if (LivePanel.isShowing() || !over.isEmpty()) {
                            if (!controls(true)) open("aura_cc", over);
                        } else {
                            open("aura_cc", "");
                        }
                    }
                }
                return true;
            }
            if (!takenDown.get(key)) return false;
            takenDown.delete(key);
            return true;
        }
        // Physical INPUT/source button (Android's TV_INPUT, or Haier/MediaTek HID scan 0xc006b sent as
        // KEY_BLUE when firmware binds no panel intent to it): never catch PROG_BLUE itself, so live TV,
        // teletext and IPTV apps keep their blue button everywhere else.
        if (key == KeyEvent.KEYCODE_TV_INPUT || e.getScanCode() == 0xc006b) {
            int input = e.getScanCode() == 0xc006b ? 0xc006b : key;
            if (!up) {
                if (e.getRepeatCount() == 0) {
                    take(input);
                    if (!Profiles.kids(this)) {
                        boolean overApp = front != null && !front.equals(getPackageName());
                        if (overApp && filtering && !LivePanel.isShowing() && QuickLayer.showInputs(this)) return true;
                        if (!(LivePanel.isShowing() || overApp) || !LivePanel.show(this, true, LivePanel.isShowing())) {
                            open("aura_panel", "com.amazon.tv.action.NAVIGATE_TO_INPUTS");
                        }
                    }
                }
                return true;
            }
            if (!takenDown.get(input)) return false;
            takenDown.delete(input);
            return true;
        }
        if (key == KeyEvent.KEYCODE_APP_SWITCH || key == KeyEvent.KEYCODE_ALL_APPS) {
            if (!up) {
                if (e.getRepeatCount() == 0) {
                    take(key);
                    if (!(key == KeyEvent.KEYCODE_ALL_APPS && Profiles.kids(this))) {
                        String over = front != null && !front.equals(getPackageName()) ? front : null;
                        if (key == KeyEvent.KEYCODE_ALL_APPS) open("aura_apps", "");
                        else if (over != null) open("aura_switcher", over);
                        else open("aura_recents", "");
                    }
                }
                return true;
            }
            if (!takenDown.get(key)) return false;
            takenDown.delete(key);
            return true;
        }
        // App Flip: Recall / Last Channel inside streaming apps flips instantly between the last 2 apps
        // (left untouched in live TV / tuner apps so previous-channel zapping still works).
        if (isLastChannelKey(key, e.getScanCode()) && inOtherApp() && !(needsMenu(front) && !isPlayer(front))) {
            int flipKey = key != KeyEvent.KEYCODE_UNKNOWN ? key : KeyEvent.KEYCODE_LAST_CHANNEL;
            if (!up) {
                if (e.getRepeatCount() == 0) {
                    String target = appFlipTarget();
                    if (target != null && allowed(this, target)) {
                        take(flipKey);
                        launch(this, target);
                        return true;
                    }
                } else if (takenDown.get(flipKey)) {
                    return true;
                }
            } else if (takenDown.get(flipKey)) {
                takenDown.delete(flipKey);
                return true;
            }
        }
        if (key != KeyEvent.KEYCODE_HOME && !isAirMouseHome(e)) return false;
        passUntil = 0;
        if (e.getAction() != KeyEvent.ACTION_DOWN) {
            // a release always follows its own press, whatever is in front by now, so Android never
            // sees half a press
            if (!taken) return false;
            taken = false;
            handler.removeCallbacks(held);
            if (own) {
                own = false;
                if (!e.isCanceled()) home();
                refilterSoon();
                return true;
            }
            if (holding) {
                holding = false;
                refilterSoon();
                return true;
            }
            if (waiting) {
                // the wait for a second press starts when the first lets go
                released = true;
                firstUpAt = SystemClock.uptimeMillis();
                handler.removeCallbacks(goHome);
                handler.postDelayed(goHome, TWICE_MS);
            } else {
                refilterSoon();
            }
            return true;
        }
        if (e.getRepeatCount() > 0) return taken;
        if (firstFront != null && released && SystemClock.uptimeMillis() - firstUpAt < LATE_TWICE_MS) {
            // the second press: the switcher, over the app that was in front at the first press
            handler.removeCallbacks(goHome);
            handler.removeCallbacks(held);
            waiting = false;
            String over = firstFront;
            firstFront = null;
            firstUpAt = 0;
            taken = true;
            if (!open("aura_switcher", over)) home();
            return true;
        }
        // on Aura's own screen, Aura handles Home itself: Android hands it the press, unless Android
        // would open another launcher, in which case the press goes to Aura from here
        pressDevice = e.getDeviceId();
        if ((front == null || front.equals(getPackageName()))) {
            own = takeover();
            taken = own;
            return own;
        }
        taken = true;
        waiting = true;
        firstFront = front;
        released = false;
        holding = false;
        // the app as you're leaving it, for its card in the switcher: taken while it's still on screen
        if (Previews.on(this) && inOtherApp()) shoot(front);
        handler.removeCallbacks(goHome);
        handler.removeCallbacks(held);
        handler.postDelayed(held, HOLD_MS);
        // should the release never come (and the hold not take), go home anyway
        handler.postDelayed(goHome, 1000);
        return true;
    }

    /** Menu opens the panel here: over an app that has no use for the button itself, or a player with a film on. */
    private boolean menuIsOurs() {
        return inOtherApp() && !LivePanel.isShowing() && !Profiles.kids(this)
                && (!needsMenu(front) || isPlayer(front) && MediaWatch.filmOpen(this, front));
    }

    static boolean isPlayer(String pkg) {
        return PlayerApps.isPlayer(pkg);
    }

    private static boolean named(String pkg, String[] list) {
        String p = pkg.toLowerCase(java.util.Locale.ROOT);
        for (String s : list) if (s.indexOf('.') >= 0 ? p.startsWith(s) : p.contains(s)) return true;
        return false;
    }

    static boolean needsMenu(String pkg) {
        return PlayerApps.needsMenu(pkg);
    }

    /** How long after the remote let go the release reached Aura; kept as a smoothed figure. */
    private void measure(KeyEvent e) {
        long late = SystemClock.uptimeMillis() - e.getEventTime();
        if (late < 0 || late > 3000) return;
        lag = lagN == 0 ? late : (lag * 7 + late) / 8;
        if (++lagN % 10 == 0) Prefs.device(this).edit().putInt("keys_lag", (int) lag).apply();
    }

    private long shotAt;
    /** When each app's picture was last taken. */
    private final HashMap<String, Long> shotOf = new HashMap<>();

    /** One screenshot, handed straight to {@link Previews}; Android allows one a second. */
    @android.annotation.TargetApi(30)
    private void shoot(String pkg) {
        if (LivePanel.isShowing() || QuickLayer.isShowing() || Boolean.FALSE.equals(openable.get(pkg))) return;
        long now = SystemClock.uptimeMillis();
        if (now - shotAt < 1100) return;
        shotAt = now;
        shotOf.put(pkg, now);
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult shot) {
                    Previews.take(getApplicationContext(), pkg, shot);
                }

                @Override
                public void onFailure(int error) {
                    // no picture this time: the card keeps the last one, or what you were watching
                }
            });
        } catch (RuntimeException e) {
            // not allowed on this TV: cards stay as they are
        }
    }

    @Override
    public void onInterrupt() {
        stopVolumeRepeat();
        pressCutShort();
    }

    /** A press whose release won't come (the service interrupted, the remote gone): ended here. */
    private void pressCutShort() {
        pressDevice = -1;
        clearMappedDown();
        takenDown.clear();
        handler.removeCallbacks(settleShot);
        handler.removeCallbacks(settleShotLate);
        handler.removeCallbacks(refilter);
        handler.removeCallbacks(held);
        handler.removeCallbacks(goHome);
        // a press cut short may never send its release, and the filter mustn't keep waiting for one
        holding = own = false;
        if (waiting) {
            goHome.run();
        } else {
            taken = false;
            refilterSoon();
        }
    }

    /**
     * The TV going to standby: a press under way ends as at an interruption, but without going home
     * in the dark, and the filter is let go until the screen comes on again (see {@link #wish}).
     */
    private void asleep() {
        waiting = released = false;
        firstFront = null;
        QuickLayer.hide();
        ProfileButton.stop();
        Renderer.standby(true);
        onInterrupt();
    }

    /** Switched off or updated mid-press: a press held back still goes home. */
    @Override
    public boolean onUnbind(Intent intent) {
        HomeCover.hide(false);
        QuickLayer.drop();
        stopVolumeRepeat();
        clearMappedDown();
        takenDown.clear();
        if (waiting) {
            waiting = false;
            taken = false;
            home();
        }
        handler.removeCallbacksAndMessages(null);
        live = false;
        if (running == this) running = null;
        ProfileButton.stop();
        RawKeys.watch(this, false);
        // switched off in Android's settings (not a crash or a restart): it stays off after a restart too
        if (!on(this)) Prefs.device(this).edit().putBoolean("keys_wanted", false).apply();
        InputManager im = (InputManager) getSystemService(Context.INPUT_SERVICE);
        if (im != null && devices != null) im.unregisterInputDeviceListener(devices);
        if (screen != null) {
            try {
                unregisterReceiver(screen);
            } catch (RuntimeException ignored) {
            }
            screen = null;
        }
        handler.removeCallbacks(volumeLetGo);
        handler.removeCallbacks(volumeRested);
        NightGlass.detachService(this);
        return super.onUnbind(intent);
    }

    static boolean performBack() {
        HomeKeys s = running;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_BACK);
    }

    static boolean performHome() {
        HomeKeys s = running;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_HOME);
    }

    /** Standby, as the remote's power button gives it: the sleep timer's way where Aura has no device admin. */
    static boolean sleep() {
        HomeKeys s = running;
        return s != null && android.os.Build.VERSION.SDK_INT >= 28 && s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    // ---- remote buttons given an app ------------------------------------------------------------

    interface Taught {
        void got(int keycode, int scancode);
    }

    private static volatile Taught teaching;
    /** The key whose release is still to come after it was taught on its press. */
    private int eatUp = -1;
    private static long teachUntil;
    private static Map<String, String> keys;
    private static volatile SparseArray<String> mappedKeys;
    private static volatile SparseArray<String> mappedScans;

    /** Waits for the next button on the remote (30 seconds at most). False when the service isn't running. */
    static boolean teach(Taught t) {
        HomeKeys s = running;
        if (s == null) return false;
        teaching = t;
        teachUntil = SystemClock.uptimeMillis() + TEACH_MS;
        s.refilterSoon();
        return true;
    }

    static boolean teaching() {
        return teaching != null && SystemClock.uptimeMillis() < teachUntil;
    }

    /**
     * A button reached Aura's own window while teaching (some TVs' key services keep a few buttons
     * from the accessibility filter but still hand them to the app in front): it's the one.
     */
    static void taught(int code, int scan) {
        Taught t = teaching;
        if (t == null) return;
        teaching = null;
        t.got(code, scan);
        HomeKeys s = running;
        if (s != null) s.refilterSoon();
    }

    static void stopTeaching() {
        teaching = null;
        HomeKeys s = running;
        if (s != null) s.refilterSoon();
    }

    /**
     * Buttons that move you around, change the volume or turn the TV off stay as they are. The
     * Apps and Recents keys can be given an app: a button given one does that instead.
     */
    static boolean teachable(int k) {
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_MOVE_HOME:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_SLEEP:
            case KeyEvent.KEYCODE_SOFT_SLEEP:
            case KeyEvent.KEYCODE_WAKEUP:
            case KeyEvent.KEYCODE_TV_POWER:
                return false;
            default:
                // numbers stay for channels, play and pause for the app playing
                return !(k >= KeyEvent.KEYCODE_0 && k <= KeyEvent.KEYCODE_9) && !media(k);
        }
    }

    private static boolean media(int k) {
        switch (k) {
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MUTE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_CLOSE:
            case KeyEvent.KEYCODE_MEDIA_EJECT:
            case KeyEvent.KEYCODE_MEDIA_RECORD:
            case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK:
            case KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD:
            case KeyEvent.KEYCODE_MEDIA_STEP_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD:
                return true;
            default:
                return false;
        }
    }

    static String id(int code, int scan) {
        return code != KeyEvent.KEYCODE_UNKNOWN ? "k" + code : "s" + scan;
    }

    /** Read afresh next time (a backup was just restored). */
    static synchronized void forgetKeys() {
        keys = null;
        mappedKeys = null;
        mappedScans = null;
    }

    private static Map<String, String> loadKeysLocked(Context c) {
        if (keys == null) {
            keys = new LinkedHashMap<>();
            String s = Prefs.device(c).getString(KEYS, "");
            for (String pair : TextUtils.split(s, ";")) {
                int at = pair.indexOf('=');
                if (at > 0) keys.put(pair.substring(0, at), pair.substring(at + 1));
            }
            rebuildMappedCachesLocked();
        }
        return keys;
    }

    private static void rebuildMappedCachesLocked() {
        if (keys == null) {
            mappedKeys = null;
            mappedScans = null;
            return;
        }
        SparseArray<String> kc = new SparseArray<>();
        SparseArray<String> sc = new SparseArray<>();
        for (Map.Entry<String, String> e : keys.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || k.length() < 2 || v == null) continue;
            try {
                int num = Integer.parseInt(k.substring(1));
                if (k.charAt(0) == 'k') kc.put(num, v);
                else if (k.charAt(0) == 's') sc.put(num, v);
            } catch (NumberFormatException ignored) {
            }
        }
        mappedKeys = kc;
        mappedScans = sc;
    }

    private static boolean hasMappedKeys(Context c) {
        SparseArray<String> kc = mappedKeys;
        SparseArray<String> sc = mappedScans;
        if (kc == null || sc == null) {
            synchronized (HomeKeys.class) {
                loadKeysLocked(c);
                kc = mappedKeys;
                sc = mappedScans;
            }
        }
        return (kc != null && kc.size() > 0) || (sc != null && sc.size() > 0);
    }

    /** Every button given an app, in the order they were given (defensive copy). */
    static synchronized Map<String, String> keys(Context c) {
        return new LinkedHashMap<>(loadKeysLocked(c));
    }

    static synchronized void give(Context c, int code, int scan, String pkg) {
        loadKeysLocked(c).put(id(code, scan), pkg);
        rebuildMappedCachesLocked();
        save(c);
        HomeKeys s = running;
        if (s != null) s.refilterSoon();
    }

    static synchronized void forget(Context c, String id) {
        loadKeysLocked(c).remove(id);
        rebuildMappedCachesLocked();
        save(c);
        HomeKeys s = running;
        if (s != null) s.refilterSoon();
    }

    private static void save(Context c) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> k : keys.entrySet()) b.append(b.length() == 0 ? "" : ";").append(k.getKey()).append('=').append(k.getValue());
        Prefs.device(c).edit().putString(KEYS, b.toString()).apply();
    }

    static boolean isSystemAction(String target) {
        return target != null && target.startsWith("action:");
    }

    /** Runs a built-in Aura remote system action; returns true if {@code target} was one. */
    private boolean runSystemAction(String target) {
        if (!isSystemAction(target)) return false;
        if (ACTION_NIGHT_GLASS.equals(target)) {
            boolean on = NightGlass.active(this);
            NightGlass.set(this, on ? 0 : 35, on ? 0 : 50);
            QuickLayer.nightGlassChanged();
            return true;
        }
        if (ACTION_SCREEN_OFF.equals(target)) {
            if (!Profiles.kids(this)) quiet(this);
            return true;
        }
        if (ACTION_SKIP.equals(target)) {
            final String app = inFront();
            if (!Profiles.kids(this) && app != null) new SafeThread(() -> {
                // nothing to skip just now: quick controls have the next episode and the rest
                if (SkipButton.find(this, app, true) == null) handler.post(() -> {
                    if (app.equals(inFront())) controls(false);
                });
            }, "skip").start();
            return true;
        }
        if (ACTION_CC.equals(target)) {
            if (!Profiles.kids(this)) {
                String over = inOtherApp() ? front : "";
                if ((LivePanel.isShowing() || !over.isEmpty()) && controls(true)) return true;
                open("aura_cc", over);
            }
            return true;
        }
        if (ACTION_INPUTS.equals(target)) {
            if (!Profiles.kids(this)) {
                if (inOtherApp() && filtering && !LivePanel.isShowing() && QuickLayer.showInputs(this)) return true;
                if ((LivePanel.isShowing() || inOtherApp()) && LivePanel.show(this, true, true)) return true;
                open("aura_panel", "com.amazon.tv.action.NAVIGATE_TO_INPUTS");
            }
            return true;
        }
        if (ACTION_SWITCHER.equals(target)) {
            String over = inOtherApp() ? front : null;
            if (over != null) open("aura_switcher", over);
            else open("aura_recents", "");
            return true;
        }
        if (ACTION_ALL_APPS.equals(target)) {
            if (!Profiles.kids(this)) open("aura_apps", "");
            return true;
        }
        if (ACTION_TV_SETTINGS.equals(target)) {
            openTvSettings(this);
            return true;
        }
        if (ACTION_APP_FLIP.equals(target)) {
            String flip = appFlipTarget();
            if (flip != null && allowed(this, flip)) launch(this, flip);
            return true;
        }
        return true;
    }

    /**
     * The TV's own Settings, for a remote whose Settings button opened them before Aura took it for
     * Control Center (TCL's sends the notifications key). Not from a kids' profile, as no way into
     * settings is; needs no Home button service, so it works from home whatever is switched on.
     */
    static void openTvSettings(Context c) {
        if (Profiles.kids(c)) return;
        // Fire TV's Settings are pages of Amazon's home: without this they're taken for it and closed again
        letTvHomePass();
        try {
            c.startActivity(HomeActivity.fireSettings(c, new Intent(Settings.ACTION_SETTINGS)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            cancelTvHomePass();
        }
    }

    /** The app or built-in action a button opens, or null. Lock-free on the hot path. */
    static String mapped(Context c, int code, int scan) {
        SparseArray<String> kc = mappedKeys;
        SparseArray<String> sc = mappedScans;
        if (kc == null || sc == null) {
            synchronized (HomeKeys.class) {
                loadKeysLocked(c);
                kc = mappedKeys;
                sc = mappedScans;
            }
        }
        String pkg = code != KeyEvent.KEYCODE_UNKNOWN
                ? (kc != null ? kc.get(code) : null)
                : (sc != null ? sc.get(scan) : null);
        if (pkg == null) return null;
        if (isSystemAction(pkg)) {
            if (Profiles.kids(c) && !ACTION_NIGHT_GLASS.equals(pkg) && !ACTION_SWITCHER.equals(pkg)
                    && !ACTION_APP_FLIP.equals(pkg)) return "";
            return pkg;
        }
        return forProfile(c, pkg);
    }

    /** What a button for this app opens in the profile in use: the app, its kids' version or "" for nothing. */
    private static String forProfile(Context c, String pkg) {
        // in a kids' profile, a button given YouTube opens YouTube Kids when installed and allowed;
        // any other hidden app does nothing (and isn't passed on)
        if (!allowed(c, pkg)) {
            if (("com.google.android.youtube.tv".equals(pkg) || "com.amazon.firetv.youtube".equals(pkg))
                    && allowed(c, "com.google.android.youtube.tvkids")
                    && (c.getPackageManager().getLeanbackLaunchIntentForPackage("com.google.android.youtube.tvkids") != null
                    || c.getPackageManager().getLaunchIntentForPackage("com.google.android.youtube.tvkids") != null)) {
                return "com.google.android.youtube.tvkids";
            }
            return "";
        }
        return pkg;
    }

    /** Whether the profile in use may open {@code pkg}: a kids' profile can't open what it hides. */
    static boolean allowed(Context c, String pkg) {
        return !AppRepo.protectedPicker(pkg) && (!Profiles.kids(c) || !Prefs.hidden(c).contains(pkg));
    }

    static void launch(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        if (ACTION_TV_SETTINGS.equals(pkg)) {
            openTvSettings(c);
            return;
        }
        if (isSystemAction(pkg)) {
            HomeKeys s = running;
            if (s != null) s.runSystemAction(pkg);
            return;
        }
        if (!allowed(c, pkg)) return;
        Intent i = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = c.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return;
        try {
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ignored) {
        }
    }

    /** "Button 3", "Prog red", "Guide". */
    static String keyName(String id) {
        int n;
        try {
            n = Integer.parseInt(id.substring(1));
        } catch (RuntimeException e) {
            return id;
        }
        if (id.charAt(0) == 's') return Words.get(R.string.button_n, String.valueOf(n));
        String friendly = RemoteKeys.label(n);
        if (friendly != null) return friendly;
        String s = KeyEvent.keyCodeToString(n);
        if (s.startsWith("KEYCODE_")) s = s.substring(8);
        if (s.matches("\\d+")) return Words.get(R.string.button_n, s);
        s = s.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ---- switching it on and off from Settings (needs WRITE_SECURE_SETTINGS, granted at setup) --

    private static String me(Context c) {
        return new ComponentName(c, HomeKeys.class).flattenToString();
    }

    private static boolean isMe(Context c, String s) {
        return new ComponentName(c, HomeKeys.class).equals(ComponentName.unflattenFromString(s));
    }

    static boolean on(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (list == null) return false;
        for (String s : TextUtils.split(list, ":")) if (isMe(c, s)) return true;
        return false;
    }

    /** The shell command that switches this service on, leaving any others as they were: for setup over ADB. */
    static String enableCommand(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        java.util.List<String> keep = new java.util.ArrayList<>();
        if (list != null) for (String s : TextUtils.split(list, ":")) if (!s.isEmpty() && !isMe(c, s)) keep.add(s);
        keep.add(me(c));
        return "settings put secure enabled_accessibility_services '" + TextUtils.join(":", keep).replace("'", "")
                + "' && settings put secure accessibility_enabled 1";
    }

    /** The shell command that switches this service off, leaving any others: for handing Home back when {@link #set} can't. */
    static String disableCommand(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        java.util.List<String> keep = new java.util.ArrayList<>();
        if (list != null) for (String s : TextUtils.split(list, ":")) if (!s.isEmpty() && !isMe(c, s)) keep.add(s);
        return "settings put secure enabled_accessibility_services '" + TextUtils.join(":", keep).replace("'", "") + "'";
    }

    /** Adds or removes Aura from the TV's accessibility services, leaving any others as they were. */
    static boolean set(Context c, boolean on) {
        return set(c, on, false);
    }

    /**
     * {@code healing}: Aura's own switch-off on the way to switching straight back on ({@link #heal}),
     * and that switch back on: nobody's choice, so what was learned of Home and the volume here stands.
     * Any other switch-off is one, and outranks a heal left half done.
     */
    static boolean set(Context c, boolean on, boolean healing) {
        if (!Compat.granted(c, android.Manifest.permission.WRITE_SECURE_SETTINGS)) return false;
        String list = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        java.util.List<String> keep = new java.util.ArrayList<>();
        boolean was = false;
        if (list != null) for (String s : TextUtils.split(list, ":")) {
            if (isMe(c, s)) was = true;
            else if (!s.isEmpty()) keep.add(s);
        }
        if (on) keep.add(me(c));
        else offAt = SystemClock.uptimeMillis();
        String to = keep.isEmpty() ? null : TextUtils.join(":", keep);
        try {
            if (!Settings.Secure.putString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, to)) return false;
            if (!healing && was != on) HomeRole.forgetTest(c);
            if (on && !was) healAt = SystemClock.uptimeMillis();
            Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, keep.isEmpty() ? 0 : 1);
            android.content.SharedPreferences.Editor ed = Prefs.device(c).edit().putString(LIST, to == null ? "" : to);
            if (on || !healing) ed.putBoolean("keys_wanted", on).putBoolean("keys_healing", false);
            ed.apply();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String list(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s == null ? "" : s;
    }

    /**
     * Wanted, yet not listed. Back on when entries only went missing: Aura's own switch-off with the
     * switch back on cut short, Android dropping the services of force-stopped apps (Xiaomi stops
     * every app in standby, others' services with Aura's), or a list reset at a restart. A service
     * added meanwhile means someone edited the list by hand in Android's settings: that stands. From
     * Android 11 the list alone can't tell a force-stop from a switch-off by hand made while Aura's
     * process was dead (killed for memory, say), so Android's record of how it last ended decides too.
     */
    static void relist(Context c) {
        if (!wanted(c) || on(c)) return;
        boolean back = Prefs.device(c).getBoolean("keys_healing", false);
        if (!back) {
            String was = Prefs.device(c).getString(LIST, null);
            back = forceStopped(c) != Boolean.FALSE && (was == null || others(c, was).containsAll(others(c, list(c))));
        }
        if (back) set(c, true);
        else Prefs.device(c).edit().putBoolean("keys_wanted", false).apply();
    }

    /**
     * Whether Aura's process last ended in a force-stop, the one way Android takes a service off its
     * list without anyone choosing to (a cleaner, Xiaomi's standby, Force stop in Android's settings).
     * Null where Android can't say: before Android 11, or with no ending on record.
     */
    @android.annotation.TargetApi(30)
    private static Boolean forceStopped(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 30) return null;
        android.app.ActivityManager am = Compat.svc(c, android.app.ActivityManager.class);
        if (am == null) return null;
        try {
            java.util.List<android.app.ApplicationExitInfo> last = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 1);
            if (last == null || last.isEmpty()) return null;
            // an ending from before the TV restarted says nothing of the restart, which some firmware resets the list at
            if (last.get(0).getTimestamp() < System.currentTimeMillis() - SystemClock.elapsedRealtime()) return null;
            return last.get(0).getReason() == android.app.ApplicationExitInfo.REASON_USER_REQUESTED;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Aura's process is back after a force-stop (Xiaomi's firmware stops every app so in standby),
     * which took the service off the list: on again, where Aura may switch it (see {@link #relist}).
     */
    static void revive(Context c) {
        if (!live && wanted(c) && takeover(c) && Compat.granted(c, android.Manifest.permission.WRITE_SECURE_SETTINGS)) relist(c);
    }

    /**
     * Follows the TV's list for as long as Aura's process runs. With the service on it, the list is
     * kept as it stands, so a service switched on meanwhile isn't later taken for an edit by hand
     * ({@link #relist}). Taken off it, not by Aura: someone's choice, which stands, even with the
     * service not running to hear it (onUnbind). A force-stop ends Aura's process before Android
     * drops the service, so that's never seen here, and relist() still brings the service back.
     */
    static void watchList(Context c) {
        final Context app = c.getApplicationContext();
        app.getContentResolver().registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false,
                new ContentObserver(new Handler(Looper.getMainLooper())) {
                    private boolean listed = on(app);

                    @Override
                    public void onChange(boolean self) {
                        String list = list(app);
                        boolean was = listed;
                        listed = false;
                        for (String s : TextUtils.split(list, ":")) listed |= isMe(app, s);
                        long off = offAt;
                        if (listed) {
                            Prefs.device(app).edit().putString(LIST, list).apply();
                        } else if (was && !Prefs.device(app).getBoolean("keys_healing", false)
                                && (off == 0 || SystemClock.uptimeMillis() - off > OFF_MS)) {
                            Prefs.device(app).edit().putBoolean("keys_wanted", false).putString(LIST, list).apply();
                        }
                    }
                });
    }

    /** The other services in a list, as a set: Android writes the list back in its own order and form. */
    private static java.util.Set<ComponentName> others(Context c, String list) {
        java.util.Set<ComponentName> out = new java.util.HashSet<>();
        for (String s : TextUtils.split(list, ":")) {
            if (s.isEmpty() || isMe(c, s)) continue;
            ComponentName cn = ComponentName.unflattenFromString(s);
            if (cn != null) out.add(cn);
        }
        return out;
    }

    /**
     * Switched on, yet not running. When a service's process dies (Aura crashing, say), Android 11
     * puts it on a "crashed" list and won't connect it again until a restart, an update, or someone
     * switching it off and on (AccessibilityUserState.serviceDisconnectedLocked). So Aura does the
     * switching: a few times at most per start of its process, each given a while to bring the
     * service back, and looked at again after that.
     */
    /** Remaining milliseconds in {@link #HEAL_WAIT_MS} cooldown after a recent enable/heal, or 0 if ready. */
    static long healWaitMs() {
        long at = healAt;
        if (at <= 0) return 0L;
        long left = HEAL_WAIT_MS - (SystemClock.uptimeMillis() - at);
        return left > 0 ? left : 0L;
    }

    static void heal(Context c) {
        heal(c, null);
    }

    static void heal(Context c, Runnable done) {
        final Context app = c.getApplicationContext();
        // a switch off and on of Aura's own is under way, or the service was switched on lately: given its time
        if (healAt > 0 && SystemClock.uptimeMillis() - healAt < HEAL_WAIT_MS) {
            if (done != null) done.run();
            return;
        }
        // a restart cut short (Aura killed between off and on) left it off: on again, first thing,
        // unless it was switched off for good meanwhile
        if (Prefs.device(app).getBoolean("keys_healing", false)) {
            if (wanted(app)) set(app, true, true);
            Prefs.device(app).edit().putBoolean("keys_healing", false).apply();
            if (done != null) done.run();
            return;
        }
        if (!on(app)) {
            relist(app);
            if (done != null) done.run();
            return;
        }
        // without the secure-settings permission nothing can be switched: tried again once setup grants it
        if (live || heals >= HEALS || !Compat.granted(app, android.Manifest.permission.WRITE_SECURE_SETTINGS)) {
            if (done != null) done.run();
            return;
        }
        healAt = SystemClock.uptimeMillis();
        // written before switching off, so the switch back on survives Aura being killed in between
        // (and counts a service switched on by hand before it ever connected as wanted)
        Prefs.device(app).edit().putBoolean("keys_wanted", true).putBoolean("keys_healing", true).commit();
        if (!set(app, false, true)) {
            Prefs.device(app).edit().putBoolean("keys_healing", false).apply();
            if (done != null) done.run();
            return;
        }
        heals++;
        final Handler main = new Handler(Looper.getMainLooper());
        main.postDelayed(() -> {
            // switched off for good in the meantime (Settings, Safety): that stands
            if (wanted(app)) set(app, true, true);
            Prefs.device(app).edit().putBoolean("keys_healing", false).apply();
            if (done != null) done.run();
            main.postDelayed(() -> heal(app), HEAL_WAIT_MS + 250);
        }, 400);
    }
}

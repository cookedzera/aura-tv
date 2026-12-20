package app.aura.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.service.dreams.DreamService;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The screensaver: delegates its interactive stage (drifting photographs, Apple Aerials, famous
 * quotes, live music strip, and scene switcher HUD) to {@link AmbientStage}, while managing
 * Android's {@link DreamService} lifecycle, standby cleanup, and system screensaver settings.
 */
public class Ambient extends DreamService {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Ui.fit(base));
    }

    private static final AtomicInteger activeCount = new AtomicInteger();

    private AmbientStage stage;
    private boolean counted, offRegistered, started, madeRoom;

    /**
     * The TV going to standby: the video lets go of the decoder there and then, nothing new starts,
     * and the screensaver ends. A TCL set whose screensaver (another app's) still held the decoder
     * in standby couldn't be woken again.
     */
    private final BroadcastReceiver off = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (stage != null) stage.stop();
            finish();
        }
    };

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!Prefs.saverEnabled(this)) {
            finish();
            return;
        }
        if (Ui.heavy == null) Ui.init(this);
        setInteractive(true);
        setFullscreen(true);
        stage = new AmbientStage(this, this::finish);
        setContentView(stage);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (stage != null && stage.handleKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    // ---- the TV's own screensaver settings (WRITE_SECURE_SETTINGS, granted at setup) ---------

    /** When the screensaver starts: TV Settings keeps it as the screen-off timeout. */
    static final int[] START_MS = {5 * 60_000, 15 * 60_000, 30 * 60_000, 60 * 60_000, 120 * 60_000};
    /** When the TV turns itself off, screensaver or not; -1 is never. */
    static final int[] OFF_MS = {60 * 60_000, 2 * 60 * 60_000, 4 * 60 * 60_000, 8 * 60 * 60_000, -1};

    static boolean canSet(Context c) {
        return Compat.granted(c, android.Manifest.permission.WRITE_SECURE_SETTINGS);
    }

    static boolean canSetStart(Context c) {
        return Build.VERSION.SDK_INT < 23 || android.provider.Settings.System.canWrite(c);
    }

    private static String me(Context c) {
        return new android.content.ComponentName(c, Ambient.class).flattenToString();
    }

    /** Whether a component string names Aura's screensaver, written either way ("pkg/.Ambient" or in full). */
    private static boolean mine(Context c, String flat) {
        android.content.ComponentName n = flat == null ? null : android.content.ComponentName.unflattenFromString(flat.split(",")[0].trim());
        return n != null && n.equals(new android.content.ComponentName(c, Ambient.class));
    }

    /** Whether Aura's is the TV's screensaver, switched on, and set to activate on sleep or dock. */
    static boolean chosen(Context c) {
        android.content.ContentResolver r = c.getContentResolver();
        boolean enabled = android.provider.Settings.Secure.getInt(r, "screensaver_enabled", 1) != 0;
        boolean onSleep = android.provider.Settings.Secure.getInt(r, "screensaver_activate_on_sleep", 1) != 0;
        boolean onDock = android.provider.Settings.Secure.getInt(r, "screensaver_activate_on_dock", 0) != 0;
        return enabled && (onSleep || onDock)
                && mine(c, android.provider.Settings.Secure.getString(r, "screensaver_components"));
    }

    /**
     * Makes Aura's the screensaver, or hands over to another: the one chosen before, else any other
     * the TV has (Android's own Colors, say), else none at all. False if not allowed.
     */
    static boolean choose(Context c, boolean on) {
        android.content.ContentResolver r = c.getContentResolver();
        try {
            if (on) {
                String was = android.provider.Settings.Secure.getString(r, "screensaver_components");
                if (was != null && !was.isEmpty() && !mine(c, was)) Prefs.device(c).edit().putString("saver_prev", was).apply();
                android.provider.Settings.Secure.putString(r, "screensaver_components", me(c));
                android.provider.Settings.Secure.putInt(r, "screensaver_enabled", 1);
                android.provider.Settings.Secure.putInt(r, "screensaver_activate_on_sleep", 1);
                android.provider.Settings.Secure.putInt(r, "screensaver_activate_on_dock", 1);
            } else {
                String other = Prefs.device(c).getString("saver_prev", null);
                if (other == null || mine(c, other)) other = android.provider.Settings.Secure.getString(r, "screensaver_default_component");
                if (other == null || mine(c, other)) other = anotherDream(c);
                if (other == null) android.provider.Settings.Secure.putInt(r, "screensaver_enabled", 0);
                else android.provider.Settings.Secure.putString(r, "screensaver_components", other);
            }
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    /** Off-thread ADB fallback for {@link #choose(Context, boolean)} when WRITE_SECURE_SETTINGS is absent. */
    static boolean chooseViaAdb(Context c, boolean on) {
        if (!Adb.on(c)) return false;
        android.content.ContentResolver r = c.getContentResolver();
        if (on) {
            String was = android.provider.Settings.Secure.getString(r, "screensaver_components");
            if (was != null && !was.isEmpty() && !mine(c, was)) Prefs.device(c).edit().putString("saver_prev", was).apply();
            String comp = me(c);
            if (!comp.matches("[A-Za-z0-9_.$/]+")) return false;
            return adbOk(Adb.run(c,
                    "settings put secure screensaver_components " + comp,
                    "settings put secure screensaver_enabled 1",
                    "settings put secure screensaver_activate_on_sleep 1",
                    "settings put secure screensaver_activate_on_dock 1"));
        }
        String other = Prefs.device(c).getString("saver_prev", null);
        if (other == null || mine(c, other)) other = android.provider.Settings.Secure.getString(r, "screensaver_default_component");
        if (other == null || mine(c, other)) other = anotherDream(c);
        if (other == null || !other.matches("[A-Za-z0-9_.$/]+")) {
            return adbOk(Adb.run(c, "settings put secure screensaver_enabled 0"));
        }
        return adbOk(Adb.run(c, "settings put secure screensaver_components " + other));
    }

    /** Any screensaver on the TV other than Aura's. */
    private static String anotherDream(Context c) {
        for (android.content.pm.ResolveInfo ri : c.getPackageManager().queryIntentServices(
                new Intent(DreamService.SERVICE_INTERFACE), 0)) {
            if (ri.serviceInfo == null || ri.serviceInfo.packageName.equals(c.getPackageName())) continue;
            return new android.content.ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name).flattenToString();
        }
        return null;
    }

    static int startMs(Context c) {
        return android.provider.Settings.System.getInt(c.getContentResolver(), android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 15 * 60_000);
    }

    static int offMs(Context c) {
        int v = android.provider.Settings.Secure.getInt(c.getContentResolver(), "sleep_timeout", -1);
        return v == 0 ? -1 : v;
    }

    private static int nextStep(boolean start, int now) {
        int[] steps = start ? START_MS : OFF_MS;
        long cur = now < 0 ? Long.MAX_VALUE : now;
        int v = steps[0];
        for (int s : steps) {
            if ((s < 0 ? Long.MAX_VALUE : s) > cur) {
                v = s;
                break;
            }
        }
        return v;
    }

    private static int laterOff(int startMs) {
        for (int s : OFF_MS) {
            if (s >= startMs) return s;
        }
        return -1;
    }

    private static boolean adbOk(List<String> out) {
        if (out == null || out.isEmpty()) return false;
        for (String s : out) {
            if (s != null && (s.contains("Exception") || s.contains("Error"))) return false;
        }
        return true;
    }

    /**
     * The next of {@code steps} longer than {@code now} (a TV's own 10 minutes goes on to 15), back to
     * the first after the last; never (-1) counts as longest. Written to the TV.
     */
    static int next(Context c, boolean start, int now) {
        int v = nextStep(start, now);
        try {
            if (start) {
                android.provider.Settings.System.putInt(c.getContentResolver(), android.provider.Settings.System.SCREEN_OFF_TIMEOUT, v);
                // Android switches off at whichever comes first: a screensaver starting after the TV
                // has turned off would never show, so turning off moves to just after it
                int off = offMs(c);
                if (off >= 0 && off < v) {
                    try {
                        android.provider.Settings.Secure.putInt(c.getContentResolver(), "sleep_timeout", laterOff(v));
                    } catch (SecurityException | IllegalArgumentException ignored) {
                    }
                }
            } else {
                android.provider.Settings.Secure.putInt(c.getContentResolver(), "sleep_timeout", v);
            }
        } catch (SecurityException | IllegalArgumentException e) {
            return now;
        }
        return v;
    }

    /** Off-thread ADB fallback for {@link #next(Context, boolean, int)} when Settings write permission is absent. */
    static int nextViaAdb(Context c, boolean start, int now) {
        if (!Adb.on(c)) return now;
        int v = nextStep(start, now);
        List<String> cmds = new ArrayList<>();
        if (start) {
            cmds.add("settings put system screen_off_timeout " + v);
            int off = offMs(c);
            if (off >= 0 && off < v) cmds.add("settings put secure sleep_timeout " + laterOff(v));
        } else {
            cmds.add("settings put secure sleep_timeout " + v);
        }
        return adbOk(Adb.run(c, cmds.toArray(new String[0]))) ? v : now;
    }

    /** "15 minutes", "2 hours", "Under a minute", "Never". */
    static String span(int ms) {
        if (ms < 0 || ms >= 24 * 3_600_000) return Words.get(R.string.never);
        if (ms < 60_000) return Words.get(R.string.less_than_a_minute);
        int min = ms / 60_000;
        if (min < 60) return Words.count(R.plurals.n_minutes, min);
        int h = min / 60;
        return Words.count(R.plurals.n_hours, h);
    }

    /**
     * The home screen's way to make room while the screensaver plays, set while it exists (see
     * HomeActivity): two sets of full-screen photographs at once is more than a small TV can hold.
     */
    static volatile Runnable makeRoom;

    /** The home screen's way to take its photographs back the moment the screensaver ends (see makeRoom). */
    static volatile Runnable homeComing;

    /**
     * A TV where the screensaver's photographs and the home screen's shouldn't be held at once:
     * Android 7 and older (photographs count against Aura's own memory limit there, which is how
     * the screensaver ran out of memory on Fire OS 6), or 2 GB of memory or less.
     */
    static boolean tight(Context c) {
        if (Build.VERSION.SDK_INT < 26 || Perf.lowEnd(c)) return true;
        android.app.ActivityManager am = Compat.svc(c, android.app.ActivityManager.class);
        if (am == null) return false;
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem > 0 && mi.totalMem <= (2048L << 20);
    }

    /** A screensaver is on screen right now (any instance), for {@link Safety} to tell its crashes from the home screen's. */
    static volatile boolean showing;

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        if (stage == null) {
            // switched off in Settings (see onAttachedToWindow)
            finish();
            return;
        }
        if (!counted) {
            counted = true;
            showing = activeCount.incrementAndGet() > 0;
        }
        Runnable room = makeRoom;
        if (room != null && tight(this)) {
            madeRoom = true;
            room.run();
        }
        if (!offRegistered) {
            try {
                registerReceiver(off, new IntentFilter(Intent.ACTION_SCREEN_OFF));
                offRegistered = true;
            } catch (RuntimeException ignored) {
            }
        }
        started = true;
        if (stage != null) stage.start();
        // while the TV rests, the apps you use get compiled (set up on this TV only); not on a small
        // TV, where the compiler and the screensaver together left the picture stuttering
        if (!tight(this)) Warm.start(this);
    }

    @Override
    public void onDreamingStopped() {
        cleanup(false);
        super.onDreamingStopped();
    }

    @Override
    public void onDetachedFromWindow() {
        cleanup(true);
        super.onDetachedFromWindow();
    }

    private void cleanup(boolean detach) {
        if (counted) {
            counted = false;
            int n = activeCount.decrementAndGet();
            if (n < 0) {
                activeCount.compareAndSet(n, 0);
                n = 0;
            }
            showing = n > 0;
        }
        Warm.stop();
        if (offRegistered) {
            offRegistered = false;
            try {
                unregisterReceiver(off);
            } catch (RuntimeException ignored) {
            }
        }
        if (stage != null) {
            stage.stop();
            stage.trim();
            if (detach) {
                stage.release();
                stage = null;
            }
        }
        if (started || madeRoom) {
            started = false;
            madeRoom = false;
            // with the screensaver's photographs let go, home takes its own back now, while the
            // screensaver is still fading away
            if (activeCount.get() == 0) {
                Runnable back = homeComing;
                if (back != null) back.run();
            }
        }
    }
}

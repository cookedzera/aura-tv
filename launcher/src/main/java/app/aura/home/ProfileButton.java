package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Listens for two things Android's key filter hides from {@link HomeKeys}:
 * <ul>
 *   <li><b>The remote's profile button</b>, on TVs whose firmware takes it below Android's key
 *       handling and opens Google TV's profile picker by name: Aura opens its own picker instead.</li>
 *   <li><b>Held volume buttons and background volume bounces</b>: on Android TV
 *       ({@code mUseTvRouting}), {@code KeyboardInterceptor} intercepts {@code KEYCODE_VOLUME_UP}
 *       and {@code KEYCODE_VOLUME_DOWN} inside {@code AccessibilityInputFilter} and routes them
 *       straight to {@code AudioService.handleVolumeKey}, returning {@code -1} before
 *       {@code InputDispatcher} can synthesize key repeats or call {@code onKeyEvent}. Watching
 *       {@code KeyEventManager}, {@code volume_changed} and {@code vol.Events} lets {@link HomeKeys}
 *       step held volume buttons smoothly and clamp stale background {@code setStreamVolume} bounces
 *       (such as Spotify TV echoing old levels during a ramp).</li>
 *   <li><b>App, Input and Apps buttons left without Google TV's home</b>: the firmware only asks
 *       that home screen to act on them, so once it's switched off they do nothing. {@code RtkInput}
 *       (Realtek's key service) and {@code GlobalKeyReceiver} say so, and Aura acts instead.</li>
 * </ul>
 * Needs {@code READ_LOGS}, granted over ADB at setup. One {@code logcat} process filtered in C++
 * to those six tags only, sleeping between them; stopped with the Home button service. From
 * Android 13, where reading the log puts a question on the screen each time, the buttons left
 * without Google TV's home are read over Aura's own ADB link instead, and only where it's off.
 */
final class ProfileButton {
    private static final String PICKER = "launcherx/.profile.chooser.ProfileChooserActivity";
    private static final String REFUSED = "LauncherX cannot handle ";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Process proc;
    private static Thread runner;
    private static Runnable retry;
    private static long lastAt;
    private static boolean grantTried;
    private static volatile long retryMs = 1000;
    private static int quickFails;
    private static final int MAX_QUICK_FAILS = 5;
    /** Set once READ_LOGS is revoked on the Permissions page: from then on only setup grants it, never this class on its own. */
    static final String REVOKED = "logs_revoked";

    private ProfileButton() { }

    static boolean granted(Context c) {
        return Compat.granted(c, "android.permission.READ_LOGS");
    }

    /** Starts listening if Aura may read the log (granting {@code READ_LOGS} over local ADB if needed, unless it was revoked). */
    static synchronized void start(Context ctx) {
        if (runner != null) return;
        // from Android 13 every read of the log asks the viewer first, in a system window over
        // whatever's on screen: the profile button and held volume keep to what the TV does there
        final Context c = ctx.getApplicationContext();
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            startOverAdb(c);
            return;
        }
        if (!granted(c)) {
            if (!grantTried && !Prefs.device(c).getBoolean(REVOKED, false)) {
                grantTried = true;
                new SafeThread(() -> {
                    if (!Adb.on(c)) return;
                    Adb.run(c, "pm grant " + c.getPackageName() + " android.permission.READ_LOGS");
                    if (granted(c) && HomeKeys.live) start(c);
                }, "grant-logs").start();
            }
            return;
        }
        if (retry != null) {
            main.removeCallbacks(retry);
            retry = null;
        }
        Thread t = new SafeThread(() -> {
            final Process p;
            try {
                // -T 1: from now on only; the tag filter keeps every other line out of this process
                // "START u..." lines are in the system log, the rest in main and events
                p = new ProcessBuilder("logcat", "-b", "main", "-b", "system", "-b", "events", "-v", "brief", "-T", "1",
                        "ActivityTaskManager:I", "KeyEventManager:D", "volume_changed:I", "vol.Events:I",
                        "RtkInput:D", "GlobalKeyReceiver:E", "*:S")
                        .redirectErrorStream(true).start();
            } catch (Exception e) {
                synchronized (ProfileButton.class) {
                    if (runner == Thread.currentThread()) runner = null;
                }
                return;
            }
            synchronized (ProfileButton.class) {
                if (runner != Thread.currentThread()) {
                    closeStreams(p);
                    p.destroy();
                    return;
                }
                proc = p;
            }
            final long startedAt = SystemClock.elapsedRealtime();
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String line; (line = in.readLine()) != null; ) {
                    parseLine(c, main, line);
                }
            } catch (Exception ignored) {
                // stopped, or the log went away: the button just does what the firmware does
            } finally {
                closeStreams(p);
                p.destroy();
            }
            boolean ours;
            synchronized (ProfileButton.class) {
                ours = runner == Thread.currentThread();
                if (ours) {
                    runner = null;
                    if (proc == p) proc = null;
                }
            }
            // the log reader ended on its own (logd restarted, or killed it): it comes back while the
            // Home button service is still running, a little later each time it dies quickly, stopping
            // if logd immediately refuses access (Fire OS / hardened SELinux ROMs)
            if (ours && HomeKeys.live) {
                long lived = SystemClock.elapsedRealtime() - startedAt;
                if (lived > 60_000) {
                    retryMs = 1000;
                    quickFails = 0;
                } else if (lived < 10_000 && ++quickFails >= MAX_QUICK_FAILS) {
                    return;
                }
                final long wait = retryMs;
                retryMs = Math.min(retryMs * 2, 30_000);
                synchronized (ProfileButton.class) {
                    if (retry != null) main.removeCallbacks(retry);
                    Runnable r = () -> {
                        synchronized (ProfileButton.class) {
                            retry = null;
                        }
                        if (HomeKeys.live && granted(c)) start(c);
                    };
                    retry = r;
                    main.postDelayed(r, wait);
                }
            }
        }, "profile-btn");
        runner = t;
        t.setDaemon(true);
        t.start();
    }

    /** Only the lines about buttons left without Google TV's home: held volume stays {@link RawKeys}' here. */
    static final String OVER_ADB = "logcat -b main -b system -v brief -T 1 ActivityTaskManager:I RtkInput:D GlobalKeyReceiver:E '*:S'";
    private static final long ADB_WAIT_MS = 5_000, ADB_WAIT_MOST_MS = 5 * 60_000;
    private static Adb.Link link;

    private static void startOverAdb(Context c) {
        if (!Adb.on(c)) return;
        Thread t = new SafeThread(() -> {
            try {
                readOverAdb(c);
            } finally {
                synchronized (ProfileButton.class) {
                    if (runner == Thread.currentThread()) runner = null;
                }
            }
        }, "profile-btn-adb");
        runner = t;
        t.setDaemon(true);
        t.start();
    }

    private static synchronized boolean current() {
        return runner == Thread.currentThread();
    }

    /** One link after another, each tried a little later than the last: debugging may start long after the TV does. */
    private static void readOverAdb(Context c) {
        long wait = ADB_WAIT_MS;
        while (current() && HomeKeys.live && Adb.on(c) && Safety.googleHomeOff(c)) {
            final Adb.Link l = Adb.listenLink(c);
            if (l != null) {
                synchronized (ProfileButton.class) {
                    if (runner == Thread.currentThread()) link = l;
                }
                final long at = SystemClock.elapsedRealtime();
                try {
                    if (current()) l.stream(OVER_ADB, line -> {
                        parseLine(c, main, line);
                        return true;
                    });
                } catch (java.io.IOException | RuntimeException ignored) {
                    // closed by stop(), or adbd went away
                } finally {
                    l.close();
                    synchronized (ProfileButton.class) {
                        if (link == l) link = null;
                    }
                }
                if (SystemClock.elapsedRealtime() - at > 60_000) wait = ADB_WAIT_MS;
            }
            if (!current()) return;
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                return;
            }
            wait = Math.min(wait * 2, ADB_WAIT_MOST_MS);
        }
    }

    static void parseLine(Context c, Handler main, String line) {
        if (line == null) return;
        if (line.contains("] ap decide result is ")) {
            int key = parseKeyCode(line, "[key=");
            if (!HomeKeys.leftToGoogle(key)) return;
            boolean up = line.contains("[keyAction=0]"), taken = line.trim().endsWith("is 1");
            main.post(() -> HomeKeys.onFirmwareKey(key, up, taken));
            return;
        }
        int refused = line.indexOf(REFUSED);
        if (refused >= 0) {
            String pkg = line.substring(refused + REFUSED.length()).trim();
            main.post(() -> HomeKeys.onRefusedApp(pkg));
            return;
        }
        // the firmware opened something for the button itself (the Apps button asks a home by name:
        // anyone's but Aura's opens nothing while Aura is in front)
        if (line.contains("START u") && (!line.contains("android.intent.action.ALL_APPS") || line.contains("pkg=" + c.getPackageName()))) {
            main.post(HomeKeys::onFirmwareStart);
        }
        if (line.contains("START u") && line.contains(PICKER)) {
            long now = SystemClock.uptimeMillis();
            // one press can try twice (Google TV re-asks for the account): one picker
            if (now - lastAt < 1500) return;
            lastAt = now;
            main.post(() -> open(c));
            return;
        }
        if (line.contains("KEY_EVENT_ACTION_DOWN: key=")) {
            int key = parseKeyCode(line, "KEY_EVENT_ACTION_DOWN: key=");
            if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN) {
                main.post(() -> HomeKeys.onVolumeKey(key, false));
            }
            return;
        }
        if (line.contains("KEY_EVENT_ACTION_UP: key=")) {
            int key = parseKeyCode(line, "KEY_EVENT_ACTION_UP: key=");
            if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN) {
                main.post(() -> HomeKeys.onVolumeKey(key, true));
            }
            return;
        }
        if (line.contains("volume_changed") && line.contains("[3,")) {
            int open = line.indexOf("[3,");
            int close = line.indexOf(']', open);
            if (open >= 0 && close > open) {
                String[] parts = line.substring(open + 1, close).split(",", 5);
                if (parts.length == 5) {
                    try {
                        int oldVal = Integer.parseInt(parts[1].trim());
                        int newVal = Integer.parseInt(parts[2].trim());
                        int maxVal = Integer.parseInt(parts[3].trim());
                        String caller = parts[4].trim();
                        main.post(() -> HomeKeys.onSystemVolumeChanged(oldVal, newVal, maxVal, caller));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            return;
        }
        if (line.contains("vol.Events")) {
            if (line.contains("writeEvent key STREAM_MUSIC")) {
                main.post(() -> HomeKeys.onSystemVolumeDialogEvent(true));
            } else if (line.contains("writeEvent show_dialog volume_changed")) {
                main.post(() -> HomeKeys.onSystemVolumeDialogEvent(false));
            }
        }
    }

    private static int parseKeyCode(String line, String marker) {
        int i = line.indexOf(marker);
        if (i < 0) return -1;
        String tail = line.substring(i + marker.length()).trim();
        int end = 0;
        while (end < tail.length() && Character.isDigit(tail.charAt(end))) end++;
        if (end == 0) return -1;
        try {
            return Integer.parseInt(tail.substring(0, end));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static void closeStreams(Process p) {
        if (p == null) return;
        try { p.getOutputStream().close(); } catch (Exception ignored) { }
        try { p.getErrorStream().close(); } catch (Exception ignored) { }
    }

    static synchronized void stop() {
        if (retry != null) {
            main.removeCallbacks(retry);
            retry = null;
        }
        Thread t = runner;
        runner = null;
        Process p = proc;
        proc = null;
        final Adb.Link l = link;
        link = null;
        // closing a TLS link writes to the network: never on the main thread
        if (l != null) new SafeThread(l::close, "profile-btn-close").start();
        quickFails = 0;
        if (p != null) {
            closeStreams(p);
            p.destroy();
        }
        if (t != null) t.interrupt();
    }

    private static void open(Context c) {
        try {
            c.startActivity(HomeActivity.intentFor(c).putExtra("aura_profiles", "")
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
    }
}

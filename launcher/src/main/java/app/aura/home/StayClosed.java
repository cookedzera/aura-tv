package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * An app closed in the switcher stays closed. Some start themselves again later, with the TV or
 * when Cast looks for them, and then sit in memory for hours with nothing on (Spotify held 49 MB
 * of a 1 GB TV all morning). A moment after home comes to rest, those are stopped again, on a TV
 * where Aura may stop apps. Only one that hasn't been opened since it was closed, isn't playing or
 * paused (a phone can be casting to it), and isn't there to work unseen: a VPN, a keyboard, a
 * remote-button service, or anything that belongs to the TV itself.
 *
 * <p>On a TV short of memory the same goes for streaming and music apps left from earlier: each one
 * not stopped is started by Android at the TV's next start, all in the minute home is finding its
 * feet (Netflix, Prime Video, Spotify, YouTube and Sony LIV on a 1 GB TV). Android leaves a stopped
 * app alone until it's opened.
 */
final class StayClosed {
    /** After home comes back; after the TV starts, when apps start themselves; between two looks. */
    private static final long REST_MS = 20_000, BOOT_MS = 180_000, AGAIN_MS = 10 * 60_000L, QUIET_MS = 5_000;
    /** An app opened this lately is likely to be gone back to: it stays as it is. */
    private static final long KEEP_MS = 2 * 3600_000L;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Runnable next;
    private static long lookedAt = -AGAIN_MS;

    private StayClosed() { }

    /** Home is in front: looks once it has rested. Main thread. */
    static void soon(Context ctx) {
        cancel();
        final Context c = ctx.getApplicationContext();
        next = () -> {
            long wait = HomeActivity.lastKeyAt + QUIET_MS - SystemClock.uptimeMillis();
            if (wait > 0) {
                main.postDelayed(next, wait);
                return;
            }
            next = null;
            lookedAt = SystemClock.elapsedRealtime();
            Thread t = new SafeThread(() -> {
                if (Adb.on(c)) look(c);
            }, "stay-closed");
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        };
        long now = SystemClock.elapsedRealtime();
        main.postDelayed(next, Math.max(REST_MS, Math.max(BOOT_MS - now, lookedAt + AGAIN_MS - now)));
    }

    /** Home left: nothing is looked for while an app is in front. Main thread. */
    static void cancel() {
        if (next != null) main.removeCallbacks(next);
        next = null;
    }

    private static void look(Context c) {
        // not knowing what was opened since, or what plays, nothing is touched
        if (!Habits.granted(c) && !HomeKeys.live) return;
        List<String> closed = new ArrayList<>();
        for (String pkg : Habits.stillClosed(c)) if (mayStop(c, pkg)) closed.add(pkg);
        Set<String> left = leftOver(c);
        if (closed.isEmpty() && left.isEmpty()) return;
        List<String> back = new ArrayList<>(left);
        if (!closed.isEmpty()) {
            List<String> ps = Adb.run(c, android.os.Build.VERSION.SDK_INT >= 26 ? "ps -A -o NAME" : "ps");
            if (ps != null && !ps.isEmpty()) for (String pkg : running(ps.get(0), closed)) if (!back.contains(pkg)) back.add(pkg);
        }
        if (back.isEmpty()) return;
        Set<String> busy = MediaWatch.busy(c);
        if (busy == null) return;
        back.removeAll(busy);
        // opened while this was looking: it's the viewer's again
        Set<String> still = Habits.stillClosed(c);
        still.addAll(leftOver(c));
        back.retainAll(still);
        if (!back.isEmpty() && HomeKeys.homeResumed) Adb.forceStop(c, back.toArray(new String[0]));
    }

    /**
     * Streaming and music apps Android would start with the TV, on a TV short of memory: not yet
     * stopped, and not in use. Empty without usage access, which is what knows the apps in use.
     */
    static Set<String> leftOver(Context c) {
        Set<String> out = new HashSet<>();
        if (!Habits.granted(c) || !Perf.shortOfMemory(c)) return out;
        PackageManager pm = c.getPackageManager();
        for (String pkg : Categories.streaming()) {
            try {
                if ((pm.getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_STOPPED) == 0 && mayStop(c, pkg)) out.add(pkg);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        if (!out.isEmpty()) out.removeAll(inUse(Habits.recentList(c, Categories.streaming(), Integer.MAX_VALUE),
                System.currentTimeMillis(), SystemClock.elapsedRealtime()));
        return out;
    }

    /**
     * Of the apps last opened ({@code recent}, newest first), the newest and any opened in the last
     * two hours. None from before the TV started: nothing of those is left in memory to go back to.
     */
    static Set<String> inUse(Map<String, Long> recent, long now, long sinceStart) {
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, Long> e : recent.entrySet()) {
            long ago = now - e.getValue();
            if (ago <= sinceStart && (out.isEmpty() || ago <= KEEP_MS)) out.add(e.getKey());
        }
        return out;
    }

    /** Which of {@code pkgs} have a process in {@code ps}, the name last on each line (before Android 8 ps prints more); an app's extra processes are "package:name". */
    static List<String> running(String ps, Collection<String> pkgs) {
        Set<String> up = new HashSet<>();
        for (String line : ps.split("\n")) {
            String name = line.trim();
            name = name.substring(name.lastIndexOf(' ') + 1);
            int colon = name.indexOf(':');
            up.add(colon > 0 ? name.substring(0, colon) : name);
        }
        List<String> out = new ArrayList<>();
        for (String pkg : pkgs) if (up.contains(pkg)) out.add(pkg);
        return out;
    }

    /** An app to watch or play with, not one that belongs to the TV or is meant to work unseen. */
    static boolean mayStop(Context c, String pkg) {
        if (pkg.equals(c.getPackageName())) return false;
        if (pkg.startsWith("com.android.") || pkg.startsWith("com.google.android.") && !pkg.startsWith("com.google.android.youtube")) return false;
        PackageManager pm = c.getPackageManager();
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (ai.uid % 100_000 < android.os.Process.FIRST_APPLICATION_UID) return false;
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return false;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        if (!pm.queryIntentServices(new Intent("android.net.VpnService").setPackage(pkg), 0).isEmpty()) return false;
        for (String key : new String[]{Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, Settings.Secure.ENABLED_INPUT_METHODS,
                "enabled_notification_listeners"}) {
            String on = Settings.Secure.getString(c.getContentResolver(), key);
            if (on != null && (":" + on).contains(":" + pkg + "/")) return false;
        }
        return true;
    }
}

package app.aura.home;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.TrafficStats;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ExecutorService;

/**
 * Why a film is standing still: no network, a router with no internet behind it, a weak signal, a
 * slow line, or only the app itself. Looks while the quick controls are open and at no other time,
 * and asks the internet nothing as long as the film plays and Android is content with the network.
 */
final class Link {
    /** BACK: it was gone and has just returned. APP: the internet is fine, and the app is still loading. */
    static final int FINE = 0, BACK = 1, NONE = 2, OFFLINE = 3, WEAK = 4, SLOW = 5, APP = 6;

    static final class Now {
        final int is;
        final boolean wifi, wired;
        /** What's coming in, in megabits a second; below 0 when it wasn't measured. */
        final float mbps;

        Now(int is, boolean wifi, boolean wired, float mbps) {
            this.is = is;
            this.wifi = wifi;
            this.wired = wired;
            this.mbps = mbps;
        }
    }

    interface Told {
        void link(Now n);
    }

    /** Below this a TV's Wi-Fi loses more than it carries. */
    private static final int WEAK_DBM = -75;
    private static final long SLOW_ANSWER_MS = 1_000, SAMPLE_MS = 1_500, AGAIN_MS = 3_000, BACK_MS = 6_000, ANSWER_MS = 3_500;
    /** Two addresses known by heart, so a name that doesn't resolve isn't taken for a dead line at once. */
    private static final String[] KNOWN = {"8.8.8.8", "1.1.1.1"}, NAMES = {"www.google.com", "api.tvmaze.com"};
    private static final ExecutorService IO = Compat.background("link", android.os.Process.THREAD_PRIORITY_BACKGROUND);

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConnectivityManager cm;
    private final WifiManager wm;
    private ConnectivityManager.NetworkCallback callback;
    private Told told;
    private volatile int round;
    private boolean playing, stuck, out;
    private long backUntil;

    private final Runnable look = this::look;

    Link(Context c) {
        app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        cm = Compat.svc(app, ConnectivityManager.class);
        wm = Compat.svc(app, WifiManager.class);
    }

    /** Main thread. {@code t} is told at once what can be seen without asking, and after that what changes. */
    void start(Told t) {
        stop();
        told = t;
        boolean wifi = Compat.onWifi(cm, false), up = Compat.online(cm);
        out = !up;
        backUntil = 0;
        t.link(new Now(up ? FINE : NONE, wifi, up && !wifi && Compat.onWifi(cm, true), -1f));
        if (cm != null) {
            callback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network n) {
                    soon(400);
                }

                @Override
                public void onLost(Network n) {
                    soon(400);
                }

                @Override
                public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) {
                    // the signal's strength changes every few seconds; only whether there's internet matters here
                    if (out || Build.VERSION.SDK_INT >= 23 && !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) soon(400);
                }
            };
            try {
                cm.registerNetworkCallback(new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback);
            } catch (RuntimeException e) {
                callback = null; // too many listeners on this TV: it looks again by itself below
            }
        }
        soon(350);
    }

    void stop() {
        round++;
        told = null;
        stuck = playing = false;
        main.removeCallbacksAndMessages(null);
        if (callback == null) return;
        try {
            cm.unregisterNetworkCallback(callback);
        } catch (RuntimeException ignored) {
        }
        callback = null;
    }

    /** What the player says: whether a film is on at all, and whether it has been waiting for a while. */
    void film(boolean isPlaying, boolean isStuck) {
        playing = isPlaying;
        if (stuck == isStuck) return;
        stuck = isStuck;
        soon(0);
    }

    private void soon(long ms) {
        main.post(() -> {
            if (told == null) return;
            main.removeCallbacks(look);
            main.postDelayed(look, ms);
        });
    }

    private void look() {
        if (told == null) return;
        final int mine = ++round;
        final boolean waits = stuck, plays = playing;
        IO.execute(() -> {
            if (mine != round) return;
            final Now n = read(waits, plays);
            main.post(() -> {
                if (mine != round || told == null) return;
                say(n);
            });
        });
    }

    private void say(Now n) {
        boolean gone = n.is == NONE || n.is == OFFLINE;
        long now = SystemClock.uptimeMillis();
        if (out && !gone) backUntil = now + BACK_MS;
        out = gone;
        boolean back = !gone && now < backUntil;
        told.link(back ? new Now(BACK, n.wifi, n.wired, n.mbps) : n);
        if (back) soon(backUntil - now + 50);
        else if (n.is != FINE) soon(AGAIN_MS);
    }

    private Now read(boolean waits, boolean plays) {
        boolean wifi = Compat.onWifi(cm, false), wired = !wifi && Compat.onWifi(cm, true);
        if (!Compat.online(cm)) return new Now(NONE, wifi, wired, -1f);
        // a film that plays is proof enough, and so is Android's own check when nothing is stuck
        if (!waits && (plays || validated())) return new Now(FINE, wifi, wired, -1f);
        long from = waits ? TrafficStats.getTotalRxBytes() : -1, at = SystemClock.elapsedRealtime();
        long ms = answer();
        float mbps = from < 0 ? -1f : incoming(from, at);
        return new Now(judge(ms >= 0 || mbps >= .3f, waits, wifi ? signal() : 0, ms, mbps), wifi, wired, mbps);
    }

    /** {@code dbm} is 0 without Wi-Fi or where the TV won't say; {@code ms} is below 0 without an answer. */
    static int judge(boolean answers, boolean waits, int dbm, long ms, float mbps) {
        if (!answers) return OFFLINE;
        if (!waits) return FINE;
        if (dbm < 0 && dbm > -127 && dbm <= WEAK_DBM) return WEAK;
        // a trickle is a full, slow line; next to nothing with quick answers is an app that isn't asking
        if (ms < 0 || ms >= SLOW_ANSWER_MS || mbps >= .15f && mbps < 2.5f) return SLOW;
        return APP;
    }

    private boolean validated() {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (RuntimeException e) {
            return true;
        }
    }

    private int signal() {
        try {
            WifiInfo i = wm != null ? wm.getConnectionInfo() : null;
            return i != null ? i.getRssi() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** What the whole TV is receiving just now: counted by Android, with nothing downloaded for it. */
    private static float incoming(long from, long at) {
        SystemClock.sleep(Math.max(0, at + SAMPLE_MS - SystemClock.elapsedRealtime()));
        long got = TrafficStats.getTotalRxBytes() - from, took = Math.max(1, SystemClock.elapsedRealtime() - at);
        return got < 0 ? -1f : got * 8f / 1000f / took;
    }

    /** Asked all at once: what one address takes to fail, the others have answered in. */
    private static final class Asked {
        private long best = -1;
        private boolean named;
        private int addresses = KNOWN.length, names = NAMES.length;

        synchronized void address(long ms) {
            addresses--;
            if (ms >= 0 && (best < 0 || ms < best)) best = ms;
            notifyAll();
        }

        synchronized void name(boolean known, long ms) {
            names--;
            named |= known;
            if (ms >= 0 && best < 0) best = ms;
            notifyAll();
        }

        /** In ms, or -1 when there's no internet: nothing answers, or no name resolves, which is no use to any app. */
        synchronized long answer() {
            long until = SystemClock.elapsedRealtime() + ANSWER_MS;
            while (!(best >= 0 && named) && addresses + names > 0) {
                long left = until - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                try {
                    wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (best < 0) return -1;
            // the line is up and the names are only slow to come
            return named ? best : names > 0 ? Math.max(best, ANSWER_MS) : -1;
        }
    }

    /**
     * How long the internet takes to answer, or -1. A connection is opened and closed, nothing is sent.
     * Some networks block one address or the other, so it takes every way failing to say there's none.
     */
    private static long answer() {
        final Asked a = new Asked();
        for (String ip : KNOWN) ask(() -> a.address(connect(ip)));
        for (String name : NAMES) {
            ask(() -> {
                String ip = null;
                try {
                    ip = InetAddress.getByName(name).getHostAddress();
                } catch (IOException | RuntimeException ignored) {
                }
                // a network may let only names through
                a.name(ip != null, ip != null ? connect(ip) : -1);
            });
        }
        return a.answer();
    }

    private static void ask(Runnable r) {
        new SafeThread(r, "link-ask").start();
    }

    private static long connect(String ip) {
        long at = SystemClock.elapsedRealtime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(InetAddress.getByName(ip), 443), (int) ANSWER_MS);
            return SystemClock.elapsedRealtime() - at;
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }
}

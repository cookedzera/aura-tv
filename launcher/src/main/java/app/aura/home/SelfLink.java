package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;

/**
 * The TV reaching its own debugging where it lets only other devices in (Fire OS since 7.6.6.9 and
 * 8.1.0.3 hangs up on any caller whose address is the TV's own). For the length of setup, a VPN
 * that holds one made-up address and nothing else: what Aura sends there comes straight back with
 * its two addresses swapped, so debugging sees a caller from elsewhere, and its answers find their
 * way back the same way. Nothing leaves the TV, no other traffic enters, and it closes with setup.
 * The TV asks its owner first (Android's connection request), then "Allow USB debugging?" as ever.
 * <p>
 * That a VPN gets past this check was worked out by Mohamed Nofal for Stickman
 * (github.com/MohamedNofal/stickman); none of its code is used here.
 */
public final class SelfLink extends VpnService {
    static final int REQUEST = 0x5E1F;
    /** The TV's end, and the made-up address Aura calls. */
    static final String TV = "10.99.0.1";
    static final String HOST = "10.99.0.2";
    private static final int TV_IP = 0x0A630001, HOST_IP = 0x0A630002;
    private static final int OPEN_MS = 6000;

    private static final Object LOCK = new Object();
    private static SelfLink service;
    /** Another VPN took over, or the owner switched this one off: whatever is under way is over. */
    private static volatile boolean revoked;

    /** Android's question, when it still has to be asked; null when Aura may go ahead. */
    static Intent question(Context c) {
        return VpnService.prepare(c);
    }

    /** Whether the owner has said yes to the connection before. */
    static boolean allowed(Context c) {
        try {
            return VpnService.prepare(c) == null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Opens the way in, off the main thread; closing what it returns takes it down again. */
    static Door open(Context c) throws IOException {
        // the debugging side usually runs as the shell user, so only Aura and the shell need be in
        // it; where it doesn't, its answers only come back with every app let in (for these few
        // seconds, and still only for the one address)
        boolean all = Prefs.device(c).getBoolean("self_link_all", false);
        Intent i = new Intent(c, SelfLink.class);
        synchronized (LOCK) {
            revoked = false;
            try {
                c.startService(i);
            } catch (RuntimeException e) {
                throw new IOException("the connection didn't start", e);
            }
            long until = SystemClock.uptimeMillis() + OPEN_MS;
            while (service == null) {
                long left = until - SystemClock.uptimeMillis();
                if (left <= 0) {
                    c.stopService(i);
                    throw new IOException("the connection didn't start");
                }
                try {
                    LOCK.wait(left);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
            return new Door(c.getApplicationContext(), service, all);
        }
    }

    /** The way in, while it's open. */
    static final class Door implements Closeable {
        private final Context app;
        private final SelfLink from;
        private ParcelFileDescriptor tun;
        private Mirror mirror;

        private Door(Context app, SelfLink from, boolean all) throws IOException {
            this.app = app;
            this.from = from;
            try {
                raise(all);
            } catch (IOException | RuntimeException e) {
                close();
                throw e instanceof IOException ? (IOException) e : new IOException(e);
            }
        }

        private void raise(boolean all) throws IOException {
            lower();
            tun = from.establish(all);
            // not prepared any more: the owner, or another VPN, took the yes back
            if (tun == null) throw new IOException("the connection isn't allowed");
            mirror = new Mirror(tun.getFileDescriptor());
            mirror.start();
        }

        /**
         * A signed-in connection to the TV's debugging, as {@link Adb.Link#open}. Should nothing
         * answer, once more with every app let in, which is kept for next time.
         */
        Adb.Link link(java.security.KeyPair key, String name, boolean mayAsk) throws IOException {
            boolean all = Prefs.device(app).getBoolean("self_link_all", false);
            try {
                return soon(key, name, mayAsk);
            } catch (Adb.Denied e) {
                throw e;
            } catch (IOException e) {
                if (all || revoked) throw e;
                raise(true);
                Adb.Link l = soon(key, name, mayAsk);
                Prefs.device(app).edit().putBoolean("self_link_all", true).apply();
                return l;
            }
        }

        /** Android has a VPN's route in place only a moment after saying it's up: tried until then. */
        private Adb.Link soon(java.security.KeyPair key, String name, boolean mayAsk) throws IOException {
            long until = SystemClock.uptimeMillis() + OPEN_MS;
            while (true) {
                try {
                    return Adb.Link.open(HOST, Adb.PORT, key, name, mayAsk);
                } catch (Adb.Denied e) {
                    throw e;
                } catch (IOException e) {
                    if (revoked || SystemClock.uptimeMillis() >= until) throw e;
                    SystemClock.sleep(300);
                }
            }
        }

        private void lower() {
            if (mirror != null) mirror.end();
            mirror = null;
            if (tun != null) {
                try {
                    tun.close();
                } catch (IOException ignored) {
                }
            }
            tun = null;
        }

        @Override
        public void close() {
            lower();
            app.stopService(new Intent(app, SelfLink.class));
            synchronized (LOCK) {
                if (service == from) service = null;
            }
        }
    }

    private ParcelFileDescriptor establish(boolean all) throws IOException {
        Builder b = new Builder().setSession("Aura").addAddress(TV, 32).addRoute(HOST, 32).setMtu(1500).setBlocking(true);
        try {
            if (!all) {
                b.addAllowedApplication(getPackageName());
                b.addAllowedApplication("com.android.shell");
            }
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            all = true;
        }
        if (all) {
            b = new Builder().setSession("Aura").addAddress(TV, 32).addRoute(HOST, 32).setMtu(1500).setBlocking(true)
                    .allowFamily(OsConstants.AF_INET6).allowBypass();
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false);
        return b.establish();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        synchronized (LOCK) {
            service = this;
            LOCK.notifyAll();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onRevoke() {
        revoked = true;
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        synchronized (LOCK) {
            if (service == this) service = null;
        }
        super.onDestroy();
    }

    /** Hands every packet for the made-up address back to the TV, from that address. */
    private static final class Mirror extends Thread {
        private final FileDescriptor fd;
        private volatile boolean done;

        Mirror(FileDescriptor fd) {
            super("self-link");
            this.fd = fd;
            setDaemon(true);
        }

        @Override
        public void run() {
            byte[] p = new byte[2048];
            StructPollfd wait = new StructPollfd();
            wait.fd = fd;
            wait.events = (short) OsConstants.POLLIN;
            StructPollfd[] one = {wait};
            while (!done) {
                try {
                    wait.revents = 0;
                    // in short turns, so the end is noticed: a thread left in a read keeps the VPN up
                    if (Os.poll(one, 200) <= 0) continue;
                    if ((wait.revents & OsConstants.POLLIN) == 0) return;
                    int n = Os.read(fd, p, 0, p.length);
                    if (n > 0 && turn(p, n)) Os.write(fd, p, 0, n);
                } catch (ErrnoException e) {
                    if (e.errno != OsConstants.EINTR && e.errno != OsConstants.EAGAIN) return;
                } catch (IOException | RuntimeException e) {
                    return;
                }
            }
        }

        /** Lets go of the VPN before it's closed. */
        void end() {
            done = true;
            try {
                join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Swaps the two addresses of a TCP packet from the TV to the made-up one; false for any other,
     * which goes nowhere. Both checksums add the addresses up, so they're right as they were.
     */
    static boolean turn(byte[] p, int n) {
        if (n < 40 || (p[0] & 0xF0) != 0x40 || p[9] != 6 || ip(p, 12) != TV_IP || ip(p, 16) != HOST_IP) return false;
        for (int i = 12; i < 16; i++) {
            byte b = p[i];
            p[i] = p[i + 4];
            p[i + 4] = b;
        }
        return true;
    }

    private static int ip(byte[] p, int at) {
        return (p[at] & 0xFF) << 24 | (p[at + 1] & 0xFF) << 16 | (p[at + 2] & 0xFF) << 8 | p[at + 3] & 0xFF;
    }
}

package app.aura.home;

import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Internet speed against Cloudflare's public speed test (no account or key): latency, then
 * download, then upload, each for a few seconds. Data streams through one small buffer per
 * connection and is thrown away, so the test costs almost no memory and stores nothing.
 */
final class SpeedTest {
    interface Listener {
        /** Called from the test's threads, several times a second. */
        void onUpdate(String phase, long pingMs, double downMbps, double upMbps, boolean done);
    }

    private static final String DOWN = "https://speed.cloudflare.com/__down?bytes=", UP = "https://speed.cloudflare.com/__up";
    private static final long PHASE_MS = 7_000, WARM_MS = 1_200;
    private static final int STREAMS = 3;

    private final AtomicBoolean stop = new AtomicBoolean();
    private final Set<HttpURLConnection> active = new HashSet<>();

    void cancel() {
        stop.set(true);
        disconnectActive();
    }

    private void disconnectActive() {
        HttpURLConnection[] copy;
        synchronized (active) {
            copy = active.toArray(new HttpURLConnection[0]);
            active.clear();
        }
        for (HttpURLConnection c : copy) {
            try {
                c.disconnect();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Runs the whole test; call off the main thread. */
    void run(Listener l) {
        long ping = ping();
        if (stop.get()) return;
        if (ping < 0) {
            l.onUpdate("done", -1, 0, 0, true);
            return;
        }
        l.onUpdate("ping", ping, 0, 0, false);
        double down = transfer(false, ping, 0, l);
        double up = stop.get() ? 0 : transfer(true, ping, down, l);
        if (!stop.get()) l.onUpdate("done", ping, down, up, true);
    }

    /** The median time for an empty request over a warm connection. */
    private long ping() {
        long[] t = new long[6];
        for (int i = 0; i < t.length; i++) {
            if (stop.get()) return -1;
            long a = SystemClock.elapsedRealtime();
            HttpURLConnection c = null;
            try {
                c = openTracked(DOWN + 0);
                try (InputStream in = c.getInputStream()) {
                    while (!stop.get() && in.read() >= 0) { }
                }
                if (stop.get()) return -1;
            } catch (IOException e) {
                return -1;
            } finally {
                if (c != null) release(c);
            }
            t[i] = SystemClock.elapsedRealtime() - a;
        }
        // the first request also pays for the TLS handshake: leave it out
        long[] warm = Arrays.copyOfRange(t, 1, t.length);
        Arrays.sort(warm);
        return warm[warm.length / 2];
    }

    /**
     * A few parallel streams for {@link #PHASE_MS}; the first moments are left out while TCP
     * ramps up. Returns megabits per second.
     */
    private double transfer(boolean upload, long ping, double down, Listener l) {
        AtomicLong bytes = new AtomicLong();
        long start = SystemClock.elapsedRealtime(), end = start + PHASE_MS;
        Thread[] th = new Thread[STREAMS];
        for (int i = 0; i < STREAMS; i++) {
            th[i] = new SafeThread(() -> {
                byte[] buf = new byte[32 * 1024];
                int failures = 0;
                while (!stop.get() && SystemClock.elapsedRealtime() < end) {
                    try {
                        if (upload) {
                            if (send(buf, bytes, end)) failures = 0;
                            else if (++failures >= 3) return;
                        } else {
                            receive(buf, bytes, end);
                            failures = 0;
                        }
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "speed");
            th[i].start();
        }
        long warmBytes = -1, warmAt = 0;
        double mbps = 0;
        while (SystemClock.elapsedRealtime() < end && !stop.get()) {
            SystemClock.sleep(250);
            long now = SystemClock.elapsedRealtime();
            if (warmBytes < 0 && now - start >= WARM_MS) {
                warmBytes = bytes.get();
                warmAt = now;
            }
            if (warmBytes >= 0 && now > warmAt) mbps = (bytes.get() - warmBytes) * 8 / 1000.0 / (now - warmAt);
            else mbps = bytes.get() * 8 / 1000.0 / Math.max(1, now - start);
            if (!stop.get()) l.onUpdate(upload ? "up" : "down", ping, upload ? down : mbps, upload ? mbps : 0, false);
        }
        disconnectActive();
        for (Thread t : th) {
            if (stop.get()) break;
            try {
                t.join(2_000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return mbps;
    }

    private void receive(byte[] buf, AtomicLong bytes, long end) throws IOException {
        HttpURLConnection c = openTracked(DOWN + 50_000_000);
        try (InputStream in = c.getInputStream()) {
            for (int n; !stop.get() && SystemClock.elapsedRealtime() < end && (n = in.read(buf)) > 0; ) bytes.addAndGet(n);
        } finally {
            release(c);
        }
    }

    private boolean send(byte[] buf, AtomicLong bytes, long end) throws IOException {
        int size = 8 * 1024 * 1024;
        HttpURLConnection c = openTracked(UP);
        try {
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setFixedLengthStreamingMode(size);
            try (OutputStream out = c.getOutputStream()) {
                for (int sent = 0; sent < size && !stop.get() && SystemClock.elapsedRealtime() < end; sent += buf.length) {
                    int n = Math.min(buf.length, size - sent);
                    out.write(buf, 0, n);
                    bytes.addAndGet(n);
                }
            }
            return true;
        } catch (IOException e) {
            // cut short at the end of the phase: what was sent still counts; repeated errors stop the stream
            return false;
        } finally {
            release(c);
        }
    }

    private HttpURLConnection openTracked(String url) throws IOException {
        HttpURLConnection c = open(url);
        boolean cancelled;
        synchronized (active) {
            cancelled = stop.get();
            if (!cancelled) active.add(c);
        }
        if (cancelled) {
            c.disconnect();
            throw new IOException("cancelled");
        }
        return c;
    }

    private void release(HttpURLConnection c) {
        synchronized (active) {
            active.remove(c);
        }
        c.disconnect();
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8_000);
        c.setReadTimeout(8_000);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "AuraTV-speedtest");
        return c;
    }
}

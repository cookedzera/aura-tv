package app.aura.home;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Plain http from a phone or computer on the home network, for {@link Cast}. Android refuses Aura
 * plain http (rightly: nothing from the internet should arrive unencrypted), yet the DLNA apps on
 * phones and computers only serve plain http. So a cast from an address on the home network is
 * fetched through this relay on the TV's own loopback, the one place the network rules let plain
 * http through (res/xml/network_security_config.xml). It reaches that one address and nothing
 * else, and ends with the cast.
 */
final class LanRelay {
    private final InetSocketAddress to;
    private final String host;
    private final ServerSocket server;
    private final String url;
    private final Set<Socket> sockets = new HashSet<>();
    private volatile boolean closed;

    /** A relay for {@code url} when it's plain http to the home network, else null. Off the main thread: a name may need looking up. */
    static LanRelay of(String url) {
        try {
            URL u = new URL(url);
            if (!"http".equalsIgnoreCase(u.getProtocol())) return null;
            InetAddress at = InetAddress.getByName(u.getHost());
            return home(at) ? new LanRelay(u, at) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** 10.x, 172.16-31.x and 192.168.x, and IPv6's private range: the home network. */
    static boolean home(InetAddress at) {
        byte[] b = at.getAddress();
        return at.isSiteLocalAddress() || b.length == 16 && (b[0] & 0xFE) == 0xFC;
    }

    LanRelay(URL u, InetAddress at) throws IOException {
        to = new InetSocketAddress(at, u.getPort() > 0 ? u.getPort() : 80);
        host = u.getPort() > 0 ? u.getHost() + ":" + u.getPort() : u.getHost();
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        url = "http://127.0.0.1:" + server.getLocalPort() + (u.getFile().isEmpty() ? "/" : u.getFile());
        new SafeThread(this::accept, "cast-relay").start();
    }

    /** Where the player asks instead. */
    String url() {
        return url;
    }

    void close() {
        closed = true;
        closeQuietly(server);
        Socket[] copy;
        synchronized (sockets) {
            copy = sockets.toArray(new Socket[0]);
            sockets.clear();
        }
        for (Socket s : copy) closeQuietly(s);
    }

    private boolean track(Socket s) {
        synchronized (sockets) {
            if (closed) return false;
            sockets.add(s);
            return true;
        }
    }

    private void untrack(Socket s) {
        synchronized (sockets) {
            sockets.remove(s);
        }
        closeQuietly(s);
    }

    private static void closeQuietly(java.io.Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException ignored) {
        }
    }

    private void accept() {
        while (!closed && !server.isClosed()) {
            try {
                Socket in = server.accept();
                if (!track(in)) {
                    closeQuietly(in);
                    return;
                }
                new SafeThread(() -> relay(in), "cast-relay-one").start();
            } catch (IOException e) {
                return;
            }
        }
    }

    /**
     * One request: its head passed on as the sender's own (its Host, and one request a connection,
     * so every request is seen here), then the bytes both ways until the answer ends.
     */
    private void relay(Socket in) {
        Socket sender = new Socket();
        try {
            if (!track(sender)) return;
            byte[] head = head(in.getInputStream());
            if (head == null) return;
            String rewritten = rewrite(new String(head, StandardCharsets.ISO_8859_1));
            if (rewritten == null) return;
            sender.connect(to, 8000);
            sender.setSoTimeout(30_000);
            OutputStream o = sender.getOutputStream();
            o.write(rewritten.getBytes(StandardCharsets.ISO_8859_1));
            o.flush();
            Thread up = new SafeThread(() -> {
                try {
                    pump(in, sender);
                } finally {
                    closeQuietly(sender);
                }
            }, "cast-relay-up");
            up.start();
            boolean clean = pump(sender, in);
            closeQuietly(sender);
            if (!clean) {
                closeQuietly(in);
            } else {
                // the player reads the answer to its end and hangs up first: closing under it cut the
                // answer short ("unexpected end of stream"), a photo failing one time in two
                up.join(10_000);
                closeQuietly(in);
            }
        } catch (IOException | InterruptedException ignored) {
            // the sender gone, or the player stopped: that request ends
        } finally {
            untrack(sender);
            untrack(in);
        }
    }

    /** The request's head, up to its blank line; null when it doesn't come (or is far too long to be one). */
    private static byte[] head(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int last4 = 0;
        for (int c; b.size() < 16 * 1024 && (c = in.read()) >= 0; ) {
            b.write(c);
            last4 = last4 << 8 | c;
            if (last4 == 0x0D0A0D0A) return b.toByteArray();
        }
        return null;
    }

    private String rewrite(String head) {
        String[] lines = head.split("\r\n");
        if (lines.length == 0 || lines[0].isEmpty()) return null;
        StringBuilder out = new StringBuilder(lines[0]).append("\r\nHost: ").append(host).append("\r\nConnection: close\r\n");
        for (int i = 1; i < lines.length; i++) {
            String l = lines[i].toLowerCase(Locale.ROOT);
            if (!l.startsWith("host:") && !l.startsWith("connection:") && !l.startsWith("keep-alive:")) out.append(lines[i]).append("\r\n");
        }
        return out.append("\r\n").toString();
    }

    private static boolean pump(Socket from, Socket to) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buf = new byte[32 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            to.shutdownOutput();
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }
}

package app.aura.home;

import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.Cipher;

/**
 * Aura talking to its own TV the way a computer does. With network debugging on, Android's
 * debugging service listens on port 5555 at every address, the TV's own included, so Aura can
 * connect to itself. Android asks once ("Allow debugging?"); after Always allow, Aura can run what
 * the setup script runs from a PC: grant its own permissions, become home, compile itself ahead of
 * time, and stop an app for real. The key never leaves the app's private storage.
 *
 * It also tells when a TV answers without asking at all, which leaves it open to anything on the
 * same Wi-Fi (how the ADB.Miner botnet spread across TVs in 2018).
 */
final class Adb {
    static final int PORT = 5555;
    // the protocol: 24-byte little-endian headers, then the payload
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            CLSE = 0x45534c43, WRTE = 0x45545257, STLS = 0x534c5453, STLS_VERSION = 0x01000000;
    private static final int VERSION = 0x01000001, MAX_DATA = 256 * 1024;
    private static final int TOKEN = 1, SIGNATURE = 2, PUBLIC_KEY = 3;
    /** ASN.1 DigestInfo for SHA-1: Android checks the token as if it were a SHA-1 digest. */
    private static final byte[] SHA1_INFO = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};
    private static final Charset UTF8 = Charset.forName("UTF-8");
    // compiling a big app ahead of time can take minutes on a slow TV, printing nothing until done
    // finding the remote and reading Android's question takes a while (a minute wasn't enough on test)
    private static final int REPLY_MS = 8000, ASK_MS = 180_000, RUN_MS = 600_000;

    /** How a connection ended: in, in without being asked, debugging off, on but closed to the TV's own apps, refused, or something else. */
    static final String OK = "ok", OPEN_DOOR = "open", OFF = "off", SHUT = "shut", DENIED = "denied", FAILED = "failed";
    /** In by {@link SelfLink}, for setup only: {@link #runSetup} goes the same way. */
    static final String ONCE = "once";

    private Adb() { }

    /** Android said no, or nobody answered its question in time. */
    static final class Denied extends IOException {
        Denied(String m) {
            super(m);
        }
    }

    /**
     * Debugging answers and hangs up before a word: Fire OS does that to the TV's own apps since
     * 7.6.6.9 and 8.1.0.3. A phone or a computer is still let in.
     */
    static final class Shut extends IOException {
        Shut(String m) {
            super(m);
        }
    }

    // ---- one connection ---------------------------------------------------------------------

    static final class Link implements Closeable {
        private Socket socket;
        private DataInputStream in;
        private OutputStream out;
        private int nextId = 1;
        /** The TV let us in without asking for any key. */
        boolean unguarded;

        private Link(Socket s) throws IOException {
            socket = s;
            in = new DataInputStream(s.getInputStream());
            out = s.getOutputStream();
        }

        /**
         * Connects and signs in. With {@code mayAsk}, a key Android doesn't know yet is offered, and
         * Android puts its question on the TV; without, an unknown key just fails, quietly.
         */
        static Link open(String host, int port, KeyPair key, String name, boolean mayAsk) throws IOException {
            Socket s = new Socket();
            InetSocketAddress at = new InetSocketAddress(host, port);
            Link l;
            try {
                // from the TV's end of SelfLink only: never out to a real device at that address
                if (SelfLink.HOST.equals(host)) s.bind(new InetSocketAddress(SelfLink.TV, 0));
                s.connect(at, 3000);
                l = new Link(s);
            } catch (IOException e) {
                // a stale port is the everyday case: don't leave a half-open socket behind each try
                try { s.close(); } catch (IOException ignored) { }
                throw e;
            }
            boolean signed = false, offered = false, asked = false, heard = false;
            try {
                s.setSoTimeout(REPLY_MS);
                l.send(CNXN, VERSION, MAX_DATA, "host::\0".getBytes(UTF8));
                while (true) {
                    Msg m = l.read();
                    heard = true;
                    if (m.cmd == CNXN) {
                        l.unguarded = !asked;
                        return l;
                    }
                    // wireless debugging: the rest goes over TLS, with the key the TV knows from pairing
                    if (m.cmd == STLS && android.os.Build.VERSION.SDK_INT >= 30) {
                        l.send(STLS, STLS_VERSION, 0, null);
                        javax.net.ssl.SSLSocket t = AdbTls.wrap(l.socket, at, key);
                        l.socket = t;
                        l.in = new DataInputStream(t.getInputStream());
                        l.out = t.getOutputStream();
                        // paired by code, never an open door
                        asked = true;
                        continue;
                    }
                    if (m.cmd != AUTH || m.arg0 != TOKEN) continue;
                    asked = true;
                    if (!signed) {
                        signed = true;
                        l.send(AUTH, SIGNATURE, 0, sign(key.getPrivate(), m.data));
                    } else if (mayAsk && !offered) {
                        offered = true;
                        l.send(AUTH, PUBLIC_KEY, 0, (base64(publicKey((RSAPublicKey) key.getPublic())) + " " + name + "\0").getBytes(UTF8));
                        // the person has to find the question and answer it
                        s.setSoTimeout(ASK_MS);
                    } else {
                        throw new Denied("key not accepted");
                    }
                }
            } catch (SocketTimeoutException | EOFException e) {
                l.close();
                // only an unanswered prompt is a refusal; a non-ADB listener closing/timing out before AUTH isn't
                throw mayAsk && offered ? new Denied("no answer") : !heard && e instanceof EOFException ? new Shut("hung up") : e;
            } catch (IOException | RuntimeException e) {
                l.close();
                if (!heard && e instanceof java.net.SocketException) throw new Shut(e.getMessage());
                throw e;
            }
        }

        /** Runs one shell command and returns what it printed. */
        String run(String command) throws IOException {
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            shell(command, RUN_MS, got::write);
            return got.toString("UTF-8");
        }

        /**
         * Runs one shell command that keeps printing (getevent) and hands each line to {@code sink}
         * as it comes, for as long as the command runs or until this link is closed from another
         * thread (which is how a reader is stopped). Nothing may come for hours: no timeout.
         */
        void stream(String command, Reports.Line sink) throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            shell(command, 0, data -> {
                for (byte b : data) {
                    if (b != '\n') {
                        line.write(b);
                        continue;
                    }
                    // a line's bytes whole before they're read as text: a character is never split
                    sink.take(line.toString("UTF-8").trim());
                    line.reset();
                }
            });
        }

        /** What a shell command prints, as it comes. */
        private interface Chunk {
            void take(byte[] data) throws IOException;
        }

        /** One shell command over this link, its output handed to {@code sink} until it ends. */
        private void shell(String command, int timeoutMs, Chunk sink) throws IOException {
            int local = nextId++, remote = 0;
            socket.setSoTimeout(timeoutMs);
            send(OPEN, local, 0, ("shell:" + command + "\0").getBytes(UTF8));
            while (true) {
                Msg m = read();
                if (m.arg1 != local) continue;
                if (m.cmd == OKAY) {
                    remote = m.arg0;
                } else if (m.cmd == WRTE) {
                    send(OKAY, local, m.arg0, null);
                    sink.take(m.data);
                } else if (m.cmd == CLSE) {
                    if (remote != 0) send(CLSE, local, remote, null);
                    return;
                }
            }
        }

        private void send(int cmd, int arg0, int arg1, byte[] data) throws IOException {
            int n = data == null ? 0 : data.length, sum = 0;
            for (int i = 0; i < n; i++) sum += data[i] & 0xff;
            ByteBuffer b = ByteBuffer.allocate(24 + n).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(n).putInt(sum).putInt(~cmd);
            if (n > 0) b.put(data);
            out.write(b.array());
            out.flush();
        }

        private Msg read() throws IOException {
            byte[] h = new byte[24];
            in.readFully(h);
            ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            Msg m = new Msg();
            m.cmd = b.getInt();
            m.arg0 = b.getInt();
            m.arg1 = b.getInt();
            int n = b.getInt();
            b.getInt(); // data_check
            int magic = b.getInt();
            if (magic != ~m.cmd) throw new IOException("bad adb header");
            if (n < 0 || n > MAX_DATA * 4) throw new IOException("bad length " + n);
            m.data = new byte[n];
            in.readFully(m.data);
            return m;
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }

    // ---- the key ------------------------------------------------------------------------------

    /** PKCS#1 v1.5 over SHA-1's DigestInfo and the 20-byte token: what adbd's RSA_verify expects. */
    static byte[] sign(PrivateKey key, byte[] token) throws IOException {
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            c.init(Cipher.ENCRYPT_MODE, key);
            byte[] all = new byte[SHA1_INFO.length + token.length];
            System.arraycopy(SHA1_INFO, 0, all, 0, SHA1_INFO.length);
            System.arraycopy(token, 0, all, SHA1_INFO.length, token.length);
            return c.doFinal(all);
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    /**
     * The public key in Android's own layout (as in adbkey.pub): word count, n0inv, the modulus and
     * R² mod n little-endian, then the exponent.
     */
    static byte[] publicKey(RSAPublicKey k) {
        BigInteger n = k.getModulus();
        int bytes = (n.bitLength() + 7) / 8;
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32));
        BigInteger rr = BigInteger.ONE.shiftLeft(bytes * 16).mod(n);
        ByteBuffer b = ByteBuffer.allocate(12 + bytes * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(bytes / 4).putInt(n0inv.intValue()).put(little(n, bytes)).put(little(rr, bytes));
        b.putInt(k.getPublicExponent().intValue());
        return b.array();
    }

    private static byte[] little(BigInteger v, int size) {
        byte[] big = v.toByteArray(), out = new byte[size];
        for (int i = 0; i < size && i < big.length; i++) out[i] = big[big.length - 1 - i];
        return out;
    }

    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    /** Plain base64 with padding, one line (android.util.Base64 isn't there on a desktop test). */
    static String base64(byte[] d) {
        StringBuilder s = new StringBuilder((d.length + 2) / 3 * 4);
        for (int i = 0; i < d.length; i += 3) {
            int v = (d[i] & 0xff) << 16 | (i + 1 < d.length ? (d[i + 1] & 0xff) << 8 : 0) | (i + 2 < d.length ? d[i + 2] & 0xff : 0);
            s.append(B64[v >> 18 & 63]).append(B64[v >> 12 & 63]);
            s.append(i + 1 < d.length ? B64[v >> 6 & 63] : '=').append(i + 2 < d.length ? B64[v & 63] : '=');
        }
        return s.toString();
    }

    /** Aura's own key, made once (a second or two on a slow TV) and kept in private storage. */
    /** Aura's key, read from its files once (each connection signs with it). */
    private static KeyPair keyPair;

    static synchronized KeyPair key(File dir) throws IOException {
        if (keyPair == null) keyPair = readKey(dir);
        return keyPair;
    }

    private static KeyPair readKey(File dir) throws IOException {
        File priv = new File(dir, "key"), pub = new File(dir, "key.pub");
        try {
            KeyFactory f = KeyFactory.getInstance("RSA");
            if (priv.isFile() && pub.isFile()) {
                return new KeyPair(f.generatePublic(new X509EncodedKeySpec(readAll(pub))),
                        f.generatePrivate(new PKCS8EncodedKeySpec(readAll(priv))));
            }
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4));
            KeyPair kp = g.generateKeyPair();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no key folder");
            writeAll(priv, kp.getPrivate().getEncoded());
            writeAll(pub, kp.getPublic().getEncoded());
            return kp;
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    private static void writeAll(File f, byte[] d) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        boolean ok = false;
        try {
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(d);
                o.getFD().sync();
            }
            if (!tmp.renameTo(f) && (!f.delete() || !tmp.renameTo(f))) {
                throw new IOException("couldn't move " + f.getName());
            }
            ok = true;
        } finally {
            if (!ok) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }
    }

    // ---- for Aura -----------------------------------------------------------------------------

    private static File dir(Context c) {
        return new File(c.getFilesDir(), "adb");
    }

    private static String name() {
        return "Aura@" + Build.MODEL.replace(' ', '_');
    }

    static final int[] OEM_PORTS = {1127, 5114, 7896, 30105, 31015};

    /**
     * Probes candidate loopback ADB ports in parallel with a non-blocking NIO {@link java.nio.channels.Selector}.
     * Returns the first open port, or -1 as soon as all candidates refuse or {@code timeoutMs} elapses.
     */
    static int probeLocalPort(int timeoutMs, int... ports) {
        List<Integer> open = probeLocalPorts(timeoutMs, true, ports);
        return open.isEmpty() ? -1 : open.get(0);
    }

    /**
     * Probes candidate loopback ADB ports in parallel, returning all open ports in candidate order
     * (or just the first open port when {@code firstOnly} is true).
     */
    static List<Integer> probeLocalPorts(int timeoutMs, int... ports) {
        return probeLocalPorts(timeoutMs, false, ports);
    }

    private static List<Integer> probeLocalPorts(int timeoutMs, boolean firstOnly, int... ports) {
        List<Integer> open = new ArrayList<>();
        if (ports == null || ports.length == 0) return open;
        java.nio.channels.Selector sel = null;
        List<java.nio.channels.SocketChannel> chans = new ArrayList<>(ports.length);
        Set<Integer> found = new HashSet<>();
        int pending = 0;
        try {
            sel = java.nio.channels.Selector.open();
            for (int port : ports) {
                if (port <= 0) continue;
                java.nio.channels.SocketChannel ch = null;
                try {
                    ch = java.nio.channels.SocketChannel.open();
                    ch.configureBlocking(false);
                    if (ch.connect(new InetSocketAddress("127.0.0.1", port))) {
                        ch.close();
                        if (firstOnly) {
                            open.add(port);
                            return open;
                        }
                        found.add(port);
                        continue;
                    }
                    ch.register(sel, java.nio.channels.SelectionKey.OP_CONNECT, port);
                    chans.add(ch);
                    pending++;
                } catch (IOException | RuntimeException ignored) {
                    if (ch != null) {
                        try { ch.close(); } catch (IOException ignored2) { }
                    }
                }
            }
            long deadline = android.os.SystemClock.uptimeMillis() + Math.max(20, timeoutMs);
            while (pending > 0) {
                long wait = deadline - android.os.SystemClock.uptimeMillis();
                if (wait <= 0 || sel.select(wait) == 0) break;
                java.util.Iterator<java.nio.channels.SelectionKey> it = sel.selectedKeys().iterator();
                while (it.hasNext()) {
                    java.nio.channels.SelectionKey k = it.next();
                    it.remove();
                    if (!k.isValid() || !k.isConnectable()) continue;
                    java.nio.channels.SocketChannel ch = (java.nio.channels.SocketChannel) k.channel();
                    int p = (Integer) k.attachment();
                    try {
                        if (ch.finishConnect()) {
                            k.cancel();
                            pending--;
                            try { ch.close(); } catch (IOException ignored) { }
                            if (firstOnly) {
                                open.add(p);
                                return open;
                            }
                            found.add(p);
                        }
                    } catch (IOException refused) {
                        k.cancel();
                        pending--;
                        try { ch.close(); } catch (IOException ignored) { }
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            for (java.nio.channels.SocketChannel ch : chans) {
                try {
                    ch.close();
                } catch (IOException ignored) {
                }
            }
            if (sel != null) {
                try {
                    sel.close();
                } catch (IOException ignored) {
                }
            }
        }
        for (int port : ports) {
            if (found.remove(port)) open.add(port);
        }
        return open;
    }

    /**
     * Network debugging on port 5555 first, then OEM ADB ports where the TV offers them; else
     * wireless debugging (Android 11+), once paired, at whatever port it has now: the last one
     * tried first, then found over mDNS.
     */
    private static Link link(Context c, boolean mayAsk) throws IOException {
        Denied denied = null;
        Shut shut = null;
        int std = probeLocalPort(250, PORT);
        if (std > 0) {
            try {
                return Link.open("127.0.0.1", std, key(dir(c)), name(), mayAsk);
            } catch (Denied e) {
                denied = e;
            } catch (Shut e) {
                shut = e;
            } catch (IOException ignored) {
            }
        }
        if (denied == null) {
            for (int port : probeLocalPorts(250, OEM_PORTS)) {
                try {
                    return Link.open("127.0.0.1", port, key(dir(c)), name(), mayAsk);
                } catch (Denied e) {
                    denied = e;
                    break;
                } catch (IOException ignored) {
                }
            }
        }
        boolean canTls = Build.VERSION.SDK_INT >= 30 && Prefs.device(c).getBoolean("adb_paired", false);
        if (!canTls || (mayAsk && denied != null)) {
            throw denied != null ? denied : shut != null ? shut : new ConnectException("local adb off");
        }
        int last = Prefs.device(c).getInt("adb_tls_port", 0);
        if (last > 0) {
            try {
                return Link.open("127.0.0.1", last, key(dir(c)), name(), false);
            } catch (IOException ignored) {
            }
        }
        InetSocketAddress at = AdbTls.find(c, AdbTls.CONNECT, 4000);
        if (at == null) throw denied != null ? denied : shut != null ? shut : new ConnectException("wireless debugging is off");
        Prefs.device(c).edit().putInt("adb_tls_port", at.getPort()).apply();
        return Link.open(at.getAddress().getHostAddress(), at.getPort(), key(dir(c)), name(), false);
    }

    /**
     * Pairs with the TV's wireless debugging while its "Pair device with pairing code" dialog is
     * open, with the code it shows (typed on the phone: the dialog closes if you leave it), or
     * {@code code:port} when the user also typed the pairing port. Off the main thread. Then
     * connects, as {@link #connect} does.
     */
    static String pair(Context c, String code) {
        int colon = code.indexOf(':');
        if (colon >= 0) {
            String digits = code.substring(0, colon).trim();
            String portText = code.substring(colon + 1).trim();
            int port;
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                return FAILED;
            }
            if (port < 1 || port > 65535) return FAILED;
            return pair(c, digits, port);
        }
        return pair(c, code, 0);
    }

    /** Pairs with wireless debugging using an explicit {@code port} when {@code port > 0}, else mDNS. */
    static String pair(Context c, String code, int port) {
        if (Build.VERSION.SDK_INT < 30 || !code.matches("[0-9]{6}")) return FAILED;
        if (port < 0 || port > 65535) return FAILED;
        try {
            if (port > 0) {
                try {
                    AdbTls.pair(new InetSocketAddress("127.0.0.1", port), code, key(dir(c)), name());
                } catch (ConnectException refused) {
                    String ip = Drop.address(c);
                    if (ip == null) return OFF;
                    AdbTls.pair(new InetSocketAddress(ip, port), code, key(dir(c)), name());
                }
            } else {
                InetSocketAddress at = AdbTls.find(c, AdbTls.PAIRING, 6000);
                if (at == null) return OFF;
                AdbTls.pair(at, code, key(dir(c)), name());
            }
        } catch (ConnectException e) {
            return OFF;
        } catch (Denied e) {
            return DENIED;
        } catch (IOException | RuntimeException | LinkageError e) {
            return FAILED;
        }
        Prefs.device(c).edit().putBoolean("adb_paired", true).apply();
        // the dialog closes on its own; the connection service may take a moment to appear
        for (int i = 0; i < 5; i++) {
            String s = connect(c);
            if (!s.equals(OFF)) return s;
            android.os.SystemClock.sleep(1500);
        }
        return OFF;
    }

    /**
     * Whether this TV has wireless debugging to pair with, should network debugging be missing:
     * Android 11 has it, but pairing needs a TLS call Android 11 may keep from apps (see AdbTls).
     */
    static boolean wireless(Context c) {
        // Fire OS 8 is Android 11 without that page
        return AdbTls.canPair() && !Trouble.fireTv(c);
    }

    static boolean debugging(Context c) {
        return android.provider.Settings.Global.getInt(c.getContentResolver(), android.provider.Settings.Global.ADB_ENABLED, 0) != 0;
    }

    /** {@link #devOptionsOn}, but false where Aura can't tell: a step isn't ticked on a guess. */
    static boolean devOptionsSeen(Context c) {
        return devOptionsOn(c) && (debugging(c) || !Trouble.fireTv(c));
    }

    /**
     * Whether this TV's Developer options are on, as far as Aura can tell. Debugging that's on
     * means they're on anywhere.
     */
    static boolean devOptionsOn(Context c) {
        android.content.ContentResolver r = c.getContentResolver();
        return android.provider.Settings.Global.getInt(r, android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
                || android.provider.Settings.Global.getInt(r, android.provider.Settings.Global.ADB_ENABLED, 0) != 0
                // Fire TV: 5 and 6 always show them; 7 and 8 keep their unlocking to themselves, so
                // Aura can't tell, and sends you straight to ADB debugging (step 1 says how to unlock)
                || Trouble.fireTv(c);
    }

    /** Whether Android let Aura in last time. */
    static boolean on(Context c) {
        return Prefs.device(c).getBoolean("adb_ok", false);
    }

    /** Whether the last connection came in without Android asking for a key. */
    static boolean unguarded(Context c) {
        return Prefs.device(c).getBoolean("adb_open", false);
    }

    /**
     * Connects (off the main thread), asking Android to trust Aura's key if it doesn't yet: Android
     * shows its question on the TV and this waits up to a minute for the answer.
     */
    static String connect(Context c) {
        String state;
        try (Link l = link(c, true)) {
            state = l.unguarded ? OPEN_DOOR : OK;
        } catch (ConnectException e) {
            state = OFF;
        } catch (Denied e) {
            state = DENIED;
        } catch (Shut e) {
            // the way round, once its owner has said yes to it: for setup only, so "on" stays off and
            // nothing that runs by itself ever opens it
            if (SelfLink.allowed(c)) return connectOnce(c);
            state = SHUT;
        } catch (IOException | RuntimeException e) {
            state = FAILED;
        }
        boolean in = state.equals(OK) || state.equals(OPEN_DOOR);
        Prefs.device(c).edit().putBoolean("adb_ok", in).putBoolean("adb_open", state.equals(OPEN_DOOR)).apply();
        return state;
    }

    /** As {@link #connect} over {@link SelfLink}: {@link #ONCE} when setup can go ahead that way. */
    private static String connectOnce(Context c) {
        shutOnce(takeOnce());
        Once o = new Once();
        try {
            o.door = SelfLink.open(c);
            o.link = o.door.link(key(dir(c)), name(), true);
            note(c, "let in");
            synchronized (Adb.class) {
                once = o;
            }
            // setup follows at once; should its screen be gone by now, the way in isn't left open
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                synchronized (Adb.class) {
                    if (once != o) return;
                    once = null;
                }
                new SafeThread(() -> shutOnce(o), "self-link-end").start();
            }, 15_000);
            return ONCE;
        } catch (Denied e) {
            note(c, "debugging question not answered");
            shutOnce(o);
            return DENIED;
        } catch (IOException | RuntimeException e) {
            note(c, e.toString());
            shutOnce(o);
            return FAILED;
        }
    }

    /** The way in {@link #connectOnce} opened, kept for the setup that follows. */
    private static final class Once {
        SelfLink.Door door;
        Link link;
    }

    private static Once once;

    private static synchronized Once takeOnce() {
        Once o = once;
        once = null;
        return o;
    }

    private static void shutOnce(Once o) {
        if (o == null) return;
        if (o.link != null) o.link.close();
        if (o.door != null) o.door.close();
    }

    /** How the last try over {@link SelfLink} went, for a problem report. */
    private static void note(Context c, String what) {
        Prefs.device(c).edit().putString("self_link_last", what).apply();
        android.util.Log.i("AuraSetup", what);
    }

    /**
     * Runs commands over one connection, off the main thread, never putting a question on the
     * screen. Null when Aura isn't let in (debugging switched off, or Android forgot the key).
     */
    static List<String> run(Context c, String... commands) {
        if (!on(c)) return null;
        try (Link l = link(c, false)) {
            List<String> out = new ArrayList<>();
            for (String cmd : commands) out.add(l.run(cmd));
            failures = 0;
            return out;
        } catch (Denied e) {
            Prefs.device(c).edit().putBoolean("adb_ok", false).apply();
            return null;
        } catch (IOException | RuntimeException e) {
            // debugging switched off, or the TV's adbd gone for good: after a run of failures the
            // settings page stops saying "connected" and offers to connect again
            if (++failures >= FAILURES_BEFORE_OFF) {
                failures = 0;
                Prefs.device(c).edit().putBoolean("adb_ok", false).apply();
            }
            return null;
        }
    }

    /**
     * A connection for a long-running command (see {@link Link#stream}), never putting a question
     * on the screen. Null when Aura isn't let in. Off the main thread; the caller closes it.
     */
    static Link quietLink(Context c) {
        if (!on(c)) return null;
        try {
            Link l = link(c, false);
            failures = 0;
            return l;
        } catch (Denied e) {
            // Android forgot Aura's key: as with run(), settings offer to connect again
            failures = 0;
            Prefs.device(c).edit().putBoolean("adb_ok", false).apply();
            return null;
        } catch (IOException | RuntimeException e) {
            if (++failures >= FAILURES_BEFORE_OFF) {
                failures = 0;
                Prefs.device(c).edit().putBoolean("adb_ok", false).apply();
            }
            return null;
        }
    }

    /**
     * As {@link #quietLink}, for a listener that keeps trying on its own from the moment the TV
     * starts: one that can't connect yet says nothing about debugging being set up.
     */
    static Link listenLink(Context c) {
        if (!on(c)) return null;
        try {
            return link(c, false);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Consecutive {@link #run} connections that failed, since the last that worked. */
    private static volatile int failures;
    private static final int FAILURES_BEFORE_OFF = 5;

    /** One TV permission group checked live without needing an ADB connection. */
    static final class PermStatus {
        final String id;
        final String label;
        final boolean granted;

        PermStatus(String id, String label, boolean granted) {
            this.id = id;
            this.label = label;
            this.granted = granted;
        }
    }

    /** Short platform name for onboarding and setup instructions. */
    static String platformLabel(Context c) {
        if (Trouble.fireTv(c)) return "Fire TV";
        if ("Google TV".equals(HomeRole.other(c))) return "Google TV";
        return "Android TV";
    }

    /** Live snapshot of Aura's key ADB-unlocked TV permissions, filtered to what this TV supports. */
    static List<PermStatus> audit(Context c) {
        List<PermStatus> out = new ArrayList<>();
        out.add(new PermStatus("secure", c.getString(R.string.welcome_perm_secure),
                Compat.granted(c, android.Manifest.permission.WRITE_SECURE_SETTINGS)));
        out.add(new PermStatus("media", c.getString(R.string.welcome_perm_media),
                MediaWatch.isListed(c)));
        out.add(new PermStatus("usage", c.getString(R.string.welcome_perm_usage),
                Habits.granted(c)));
        if (Build.VERSION.SDK_INT >= 23 && hasPermissionDeclared(c, "android.permission.READ_TV_LISTINGS")) {
            out.add(new PermStatus("tv", c.getString(R.string.welcome_perm_tv),
                    Compat.granted(c, "android.permission.READ_TV_LISTINGS")));
        }
        if (Compat.hasDeviceAdmin(c)) {
            out.add(new PermStatus("standby", c.getString(R.string.welcome_perm_standby),
                    Power.canSleep(c)));
        }
        out.add(new PermStatus("logs", c.getString(R.string.welcome_perm_logs),
                Compat.granted(c, android.Manifest.permission.DUMP)
                        && (!readsLogs() || Compat.granted(c, android.Manifest.permission.READ_LOGS))));
        return out;
    }

    /** From Android 13 Aura reads the log over this link instead (see {@link ProfileButton}). */
    private static boolean readsLogs() {
        return Build.VERSION.SDK_INT < 33;
    }

    /** Returns {@code {grantedCount, totalCount}} for {@link #audit(Context)}. */
    static int[] auditCounts(Context c) {
        List<PermStatus> list = audit(c);
        int ok = 0;
        for (PermStatus ps : list) if (ps.granted) ok++;
        return new int[]{ok, list.size()};
    }

    /** True once every applicable ADB permission group in {@link #audit(Context)} is active. */
    static boolean essentialsGranted(Context c) {
        int[] counts = auditCounts(c);
        return counts[1] > 0 && counts[0] >= counts[1];
    }

    private static boolean hasPermissionDeclared(Context c, String perm) {
        try {
            return c.getPackageManager().getPermissionInfo(perm, 0) != null;
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    /** What setup-aura.ps1 does from a PC, minus installing: each step with what it switches on. */
    static String[][] setup(Context c) {
        return setup(c, true);
    }

    /**
     * {@code here}: run on the TV itself. A phone or a computer (SetupPage) leaves Home alone, which
     * the owner then takes on the TV, and the steps that restart Aura or take a minute.
     */
    static String[][] setup(Context c, boolean here) {
        String p = c.getPackageName();
        List<String[]> s = new ArrayList<>();
        // only the preferred home activity: setup leaves Home's role alone, the owner keeps that choice
        if (here && Build.VERSION.SDK_INT >= 24) s.add(new String[]{c.getString(R.string.home), "cmd package set-home-activity " + p + "/" + HomeActivity.class.getName()});
        // Android 13+ greys out the Accessibility switch of an app installed from a file ("restricted
        // setting"); lifting it first lets the Home button service turn on right after
        if (Build.VERSION.SDK_INT >= 33) s.add(new String[]{c.getString(R.string.accessibility), "appops set " + p + " ACCESS_RESTRICTED_SETTINGS allow"});
        if (Build.VERSION.SDK_INT >= 33) s.add(new String[]{c.getString(R.string.notifications), "pm grant " + p + " android.permission.POST_NOTIFICATIONS"});
        // Google TV, Fire TV and others that keep Home for their own launcher: the Home button service takes it
        if (here && HomeRole.keepsHome(c) && !HomeKeys.on(c)) s.add(new String[]{c.getString(R.string.home_button), HomeKeys.enableCommand(c)});
        s.add(new String[]{c.getString(R.string.block_ads_animations), "pm grant " + p + " android.permission.WRITE_SECURE_SETTINGS"});
        if (Build.VERSION.SDK_INT >= 23) s.add(new String[]{c.getString(R.string.settings), "appops set " + p + " WRITE_SETTINGS allow"});
        // some TVs (TCL, Sony, Hisense, Fire TV) end apps in standby and switch their services off with
        // them. AUTO_START / APP_AUTO_START are TCL's and Xiaomi's; RUN_ANY_IN_BACKGROUND keeps services alive on Android 9+
        if (Build.VERSION.SDK_INT >= 23) {
            s.add(new String[]{c.getString(R.string.stays_on_after_standby), "dumpsys deviceidle whitelist +" + p
                    + "; for o in AUTO_START APP_AUTO_START RUN_ANY_IN_BACKGROUND; do appops set " + p + " $o allow >/dev/null 2>&1; done"});
        }
        s.add(new String[]{c.getString(R.string.wi_fi_name), "pm grant " + p + " android.permission.DUMP"});
        s.add(new String[]{c.getString(R.string.memory), "pm grant " + p + " android.permission.PACKAGE_USAGE_STATS"});
        s.add(new String[]{c.getString(R.string.smart_stack_today), "appops set " + p + " GET_USAGE_STATS allow"});
        if (Build.VERSION.SDK_INT >= 23) {
            s.add(new String[]{c.getString(R.string.wi_fi_sheet), "pm grant " + p + " android.permission.ACCESS_FINE_LOCATION; pm grant " + p + " android.permission.ACCESS_COARSE_LOCATION"});
        }
        if (Build.VERSION.SDK_INT >= 23 && hasPermissionDeclared(c, "android.permission.READ_TV_LISTINGS")) {
            s.add(new String[]{c.getString(R.string.continue_watching), "pm grant " + p + " android.permission.READ_TV_LISTINGS"});
        }
        // the beat glow reads the TV's sound (Music scenes): granted here so Android needn't ask
        if (Build.VERSION.SDK_INT >= 23) s.add(new String[]{c.getString(R.string.beat_glow), "pm grant " + p + " android.permission.RECORD_AUDIO"});
        // "cmd notification allow_listener" arrived in Android 8.1: before it (Fire OS 6 is 7.1) this
        // step always failed and Now playing never came on. There, Aura joins the list itself
        if (Build.VERSION.SDK_INT >= 27) s.add(new String[]{c.getString(R.string.now_playing), "cmd notification allow_listener " + p + "/" + MediaWatch.class.getName()});
        else s.add(new String[]{c.getString(R.string.now_playing), MediaWatch.enableCommand(c)});
        if (Compat.hasDeviceAdmin(c)) {
            s.add(new String[]{c.getString(R.string.standby), "dpm set-active-admin --user 0 " + p + "/" + SleepAdmin.class.getName()});
        }
        if (Prefs.saverEnabled(c)) s.add(new String[]{c.getString(R.string.screensaver),
                "settings put secure screensaver_components " + p + "/" + Ambient.class.getName()
                        + " && settings put secure screensaver_enabled 1"
                        + " && settings put secure screensaver_activate_on_sleep 1"
                        + " && settings put secure screensaver_activate_on_dock 1"});
        // the slowest: Aura compiled ahead of time opens and scrolls quicker
        if (Build.VERSION.SDK_INT >= 31) s.add(new String[]{c.getString(R.string.bluetooth), "pm grant " + p + " android.permission.BLUETOOTH_CONNECT"});
        if (here && Build.VERSION.SDK_INT >= 24) s.add(new String[]{c.getString(R.string.adb_speed), "cmd package compile -m speed -f " + p});
        // the firmware takes the remote's profile button and accessibility key filter swallows TV volume repeats: the log is how Aura knows
        String logs = readsLogs() ? "pm grant " + p + " android.permission.READ_LOGS" : null;
        boolean restarts = logs != null && !Compat.granted(c, android.Manifest.permission.READ_LOGS);
        if (logs != null && !restarts) s.add(new String[]{c.getString(R.string.profile_button), logs});
        // very last, and only when needed: Android restarts an app whose permission to install changes, and
        // (from Android 12) one that's first let read the log. Both in one go, outliving the Aura that asked
        String updates = here && Build.VERSION.SDK_INT >= 26 && !c.getPackageManager().canRequestPackageInstalls()
                ? "appops set " + p + " REQUEST_INSTALL_PACKAGES allow" : null;
        if (restarts || updates != null) {
            s.add(new String[]{c.getString(updates != null ? R.string.updates : R.string.profile_button),
                    !restarts ? updates : updates == null ? logs : "trap '' HUP; " + logs + "; " + updates});
        }
        return s.toArray(new String[0][]);
    }

    /** Told how setup goes, on its own thread. */
    interface Progress {
        /** Step {@code i} of {@code n} (from 0) is about to run. */
        void step(int i, int n, String name);

        /** The last step makes Android restart Aura: whatever must outlive that is kept now. */
        default void restarting(int ok, int n, List<String> failed) {
        }

        /**
         * Finished: how many steps worked, and the names of those that didn't. Always comes, so a
         * caller's busy state can end here; on the main thread should setup itself break.
         */
        void done(int ok, int n, List<String> failed);
    }

    /** Runs {@link #setup}'s steps one by one, off the main thread; a step that fails is named. */
    static void runSetup(Context c, Progress p) {
        runSetup(c, true, p);
    }

    /** {@code home} false: only the permissions, the Home button stays with whoever has it. */
    static void runSetup(Context c, boolean home, Progress p) {
        final Context app = c.getApplicationContext();
        final String[][] steps = home ? setup(app) : withoutHome(app, setup(app));
        final int[] ok = {0}, at = {0};
        final List<String> failed = new ArrayList<>();
        new SafeThread(() -> {
            // a TV that only lets other devices in: one way in for all the steps, shut behind them
            final Once once = takeOnce();
            try {
                for (int i = 0; i < steps.length; i++) {
                    at[0] = i;
                    p.step(i, steps.length, steps[i][0]);
                    if (i == steps.length - 1 && restarts(app, steps[i][1])) p.restarting(ok[0] + 1, steps.length, failed);
                    List<String> out = once == null ? run(app, steps[i][1]) : runOn(once.link, steps[i][1]);
                    String o = out == null ? null : out.get(0);
                    // pm and settings say nothing when it works; the rest print Success; "already" is fine too
                    if (o != null && (!o.contains("Exception") && !o.contains("Error") || o.contains("already"))) ok[0]++;
                    else failed.add(steps[i][0]);
                    if (out == null) break;
                }
            } finally {
                shutOnce(once);
            }
            if (once != null) note(app, ok[0] + " of " + steps.length + (failed.isEmpty() ? "" : ", not " + failed));
            p.done(ok[0], steps.length, failed);
        }, "adb-setup", () -> {
            failed.add(steps[at[0]][0]);
            p.done(ok[0], steps.length, failed);
        }).start();
    }

    /** One command over a link that's already open; null when the link is gone. */
    private static List<String> runOn(Link l, String command) {
        try {
            return java.util.Collections.singletonList(l.run(command));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Whether Android ends Aura as it runs this step. */
    private static boolean restarts(Context c, String command) {
        return command.contains("REQUEST_INSTALL_PACKAGES")
                || command.contains("READ_LOGS") && !Compat.granted(c, android.Manifest.permission.READ_LOGS);
    }

    static String[][] withoutHome(Context c, String[][] steps) {
        List<String[]> out = new ArrayList<>();
        for (String[] s : steps) {
            if (!s[0].equals(c.getString(R.string.home)) && !s[0].equals(c.getString(R.string.home_button))) out.add(s);
        }
        return out.toArray(new String[0][]);
    }

    /** Types {@code text} into whatever field is focused on the TV via Android's input shell. */
    static boolean type(Context c, String text) {
        if (text == null || text.isEmpty() || !on(c)) return false;
        StringBuilder sb = new StringBuilder("input text '");
        int start = sb.length();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == ' ') sb.append("%s");
            else if (ch == '\'') sb.append("'\\''");
            // input text turns %s into a space; splitting % and s across two calls keeps a literal %s intact
            else if (ch == '%' && i + 1 < text.length() && text.charAt(i + 1) == 's') sb.append("%' && input text '");
            else if (ch >= 0x21 && ch <= 0x7e) sb.append(ch);
        }
        if (sb.length() == start) return false;
        sb.append('\'');
        return run(c, sb.toString()) != null;
    }

    /**
     * Stops one or more apps outright over a single connection, as Android's own Force stop does,
     * except an app with an accessibility service switched on. False when Aura can't.
     */
    static boolean forceStop(Context c, String... pkgs) {
        String services = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        List<String> cmds = stopCommands(c.getPackageName(), services, pkgs);
        return !cmds.isEmpty() && run(c, cmds.toArray(new String[0])) != null;
    }

    /** The shell lines {@link #forceStop} sends, given the TV's list of switched-on accessibility services. */
    static List<String> stopCommands(String self, String services, String... pkgs) {
        // Android takes a force-stopped app's accessibility services off the switched-on list for
        // good (a remote-button mapper would stay off until someone found the setting again), so
        // such an app only loses what it runs in the background
        Set<String> keepOn = new HashSet<>();
        if (services != null) {
            for (String s : TextUtils.split(services, ":")) {
                ComponentName cn = ComponentName.unflattenFromString(s);
                if (cn != null) keepOn.add(cn.getPackageName());
            }
        }
        List<String> cmds = new ArrayList<>();
        // a package name, and nothing a shell would read as more; never Aura itself, which would
        // end the very screen asking
        for (String pkg : pkgs) {
            if (pkg == null || pkg.equals(self) || !pkg.matches("[A-Za-z0-9_.]+")) continue;
            cmds.add((keepOn.contains(pkg) ? "am kill " : "am force-stop ") + pkg);
        }
        return cmds;
    }
}

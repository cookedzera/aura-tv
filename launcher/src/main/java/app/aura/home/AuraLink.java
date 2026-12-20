package app.aura.home;

import android.app.ActivityManager;
import android.app.SearchManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AuraLink: local encrypted bridge for the Aura Companion phone app.
 *
 * Advertises {@code _aura._tcp.} over mDNS on the home Wi-Fi while enabled, pairs once with a
 * 6-character code (or directly over ADB during first-time TV setup), authenticates every request
 * with {@code HMAC-SHA256}, decrypts vault passwords in memory with {@code AES-256-GCM}, filters
 * app choices strictly to packages installed on this TV, and drives Night Glass, HDMI-CEC inputs,
 * Continue Watching, Watchlist sync, and low-latency UDP night audio.
 */
final class AuraLink {
    static final int DEFAULT_PORT = 8687;
    static final String SERVICE_TYPE = "_aura._tcp.";
    private static final String PEERS_KEY = "companion_peers";
    private static final String CODE_KEY = "companion_code";
    private static final String CODE_AT_KEY = "companion_code_at";
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final long CODE_TTL_MS = 30 * 60_000L;
    private static final long AUTH_SKEW_MS = 5 * 60_000L;
    /** When the code was last on the TV's screen: pairing is taken only in the minutes after. */
    private static final String CODE_SHOWN_KEY = "companion_code_shown";
    static final long PAIR_WINDOW_MS = 10 * 60_000L;
    /** Wrong codes in a row before the code changes and pairing rests a moment. */
    static final int PAIR_TRIES = 5;
    static final long PAIR_REST_MS = 30_000L;
    /**
     * The code is stretched before it proves anything, so a pairing overheard on the Wi-Fi can't be
     * tried against every code in time to stand in for the TV. SHA-1 PBKDF2 is the one Android 5.1 has.
     */
    static final int PAIR_ROUNDS = 20_000;
    private static int pairFails;
    private static long pairRestUntil;

    /** Minimal valid 1x1 transparent PNG so phone-saved watchlist titles pass Watch's file check immediately. */
    private static final byte[] TINY_PNG = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4,
            (byte) 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, (byte) 0x9C, 0x63, 0x00, 0x01, 0x00,
            0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, (byte) 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
            (byte) 0xAE, 0x42, 0x60, (byte) 0x82
    };

    static final class Response {
        final int code;
        final String json;

        Response(int code, JSONObject body) {
            this.code = code;
            this.json = body.toString();
        }

        Response(int code, String rawJson) {
            this.code = code;
            this.json = rawJson;
        }
    }

    /** Optional hook registered by HomeActivity so Companion actions refresh UI or type into open Aura fields. */
    interface UiBridge {
        boolean dispatchKey(int keyCode, boolean longPress);
        boolean typeIntoField(String text);
        void onProfileSwitched();
        void onWatchlistChanged();
    }

    static volatile UiBridge uiBridge;
    /** Optional MediaProjection token if granted in-session for Android 10+ AudioPlaybackCapture. */
    static volatile MediaProjection mediaProjection;

    private static volatile AuraLink running;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final Object SERVER_LOCK = new Object();
    private static final Object AUDIO_LOCK = new Object();
    private static final Object PAIR_LOCK = new Object();

    private static final String[] YOUTUBE_CLIENTS = {
            "org.smarttube.stable",
            "org.smarttube.beta",
            "app.smarttube.fdroid",
            "com.liskovsoft.smarttubetv",
            "com.liskovsoft.smarttubetv.beta",
            "com.teamsmart.videomanager.tv",
            "io.gh.reisxd.tizentube.cobalt",
            "com.google.android.youtube.tv",
            "com.amazon.firetv.youtube",
            "com.google.android.youtube"
    };

    private final Context app;
    private final ExecutorService pool = Compat.pool("auralink", 4);
    private final Object nsdLock = new Object();
    private ServerSocket server;
    private int boundPort;
    private NsdManager nsd;
    private NsdManager.RegistrationListener nsdReg;
    private volatile boolean closed;

    // UDP Night Audio state
    private static volatile boolean audioActive;
    private static volatile Thread audioThread;
    private static volatile AudioRecord activeAudioRec;
    private static int savedMusicVol = -1;
    /** The TV's volume from before Night Audio muted it, kept on disk until it's given back. */
    private static final String NIGHT_VOL_KEY = "companion_night_vol";
    /** What the phone sends back every couple of seconds while it plays Night Audio (AudioReceiver.STILL_HERE). */
    static final byte[] STILL_HERE = {'A', 'U', 'R', 'A'};
    /** Nothing from the phone this long (asleep, app killed) and the stream ends, so the TV's sound comes back. */
    static final long PHONE_GONE_MS = 15000;

    private AuraLink(Context c) {
        this.app = c.getApplicationContext();
    }

    /**
     * Whether the phone app is out yet. Until it is, the link never starts and Settings shows
     * Aura Companion as "Coming soon"; the saved switch is kept, so flipping this brings it back.
     */
    static boolean available = false;

    /**
     * The phone link is one switch for the whole TV (it's one server): switched off, it stays off
     * whichever profile is in use. A link switched on in a profile before that is taken over once.
     */
    static boolean isEnabled(Context c) {
        if (!available) return false;
        Context app = c.getApplicationContext();
        android.content.SharedPreferences dev = Prefs.device(app);
        if (!dev.contains(Prefs.COMPANION)) {
            boolean any = false;
            for (Profiles.Profile p : Profiles.all(app)) {
                if (Prefs.of(app, p.id).getBoolean(Prefs.COMPANION, false)) any = true;
            }
            dev.edit().putBoolean(Prefs.COMPANION, any).apply();
            return any;
        }
        return dev.getBoolean(Prefs.COMPANION, false);
    }

    static void setEnabled(Context c, boolean on) {
        if (c == null) return;
        Context app = c.getApplicationContext();
        Prefs.device(app).edit().putBoolean(Prefs.COMPANION, on).apply();
        apply(app);
    }

    static void apply(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext();
        if (!audioActive) giveVolumeBack(app);
        boolean want = isEnabled(app);
        if (!want) {
            stop();
            return;
        }
        AuraLink old;
        synchronized (SERVER_LOCK) {
            if (running != null && !running.closed && running.server != null && !running.server.isClosed()) {
                return;
            }
            old = running;
            running = null;
        }
        if (old != null) {
            stopAudio(old.app);
            old.shutdown();
        }
        synchronized (SERVER_LOCK) {
            if (running != null && !running.closed && running.server != null && !running.server.isClosed()) {
                return;
            }
            AuraLink link = new AuraLink(app);
            if (link.startServer()) {
                running = link;
            }
        }
    }

    static void stop() {
        AuraLink r;
        synchronized (SERVER_LOCK) {
            r = running;
            running = null;
        }
        stopAudio(r != null ? r.app : null);
        if (r != null) r.shutdown();
    }

    static int port() {
        AuraLink r = running;
        return r != null && r.boundPort > 0 ? r.boundPort : DEFAULT_PORT;
    }

    private boolean startServer() {
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            try {
                ss.bind(new InetSocketAddress(DEFAULT_PORT));
            } catch (IOException busy) {
                ss.bind(new InetSocketAddress(0));
            }
            server = ss;
            boundPort = ss.getLocalPort();
        } catch (IOException e) {
            return false;
        }
        new SafeThread(this::acceptLoop, "auralink-accept").start();
        registerNsdAsync();
        return true;
    }

    private void registerNsdAsync() {
        final int port = boundPort;
        Thread t = new SafeThread(() -> {
            if (closed) return;
            try {
                NsdManager mgr = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
                if (mgr == null || closed) return;
                NsdServiceInfo info = new NsdServiceInfo();
                info.setServiceName("Aura " + tvName(app));
                info.setServiceType(SERVICE_TYPE);
                info.setPort(port);
                NsdManager.RegistrationListener reg = new NsdManager.RegistrationListener() {
                    @Override public void onRegistrationFailed(NsdServiceInfo s, int e) { }
                    @Override public void onUnregistrationFailed(NsdServiceInfo s, int e) { }
                    @Override public void onServiceRegistered(NsdServiceInfo s) { }
                    @Override public void onServiceUnregistered(NsdServiceInfo s) { }
                };
                synchronized (nsdLock) {
                    if (closed) return;
                    nsd = mgr;
                    nsdReg = reg;
                }
                mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg);
                boolean needUnreg = false;
                synchronized (nsdLock) {
                    if (closed && nsdReg == reg) {
                        nsdReg = null;
                        needUnreg = true;
                    }
                }
                if (needUnreg) {
                    try {
                        mgr.unregisterService(reg);
                    } catch (RuntimeException ignored) {
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }, "auralink-nsd");
        t.setDaemon(true);
        t.start();
    }

    private void shutdown() {
        closed = true;
        final NsdManager mgr;
        final NsdManager.RegistrationListener reg;
        synchronized (nsdLock) {
            mgr = nsd;
            reg = nsdReg;
            nsdReg = null;
        }
        if (mgr != null && reg != null) {
            Thread t = new SafeThread(() -> {
                try {
                    mgr.unregisterService(reg);
                } catch (RuntimeException ignored) {
                }
            }, "auralink-nsd-stop");
            t.setDaemon(true);
            t.start();
        }
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (!closed) {
            final Socket sock;
            try {
                sock = server.accept();
            } catch (IOException e) {
                break;
            }
            if (closed || pool.isShutdown()) {
                try {
                    sock.close();
                } catch (IOException ignored) {
                }
                break;
            }
            pool.execute(() -> serve(sock));
        }
    }

    private void serve(Socket sock) {
        try {
            sock.setSoTimeout(6000);
            InputStream in = sock.getInputStream();
            String reqLine = readLine(in);
            if (reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.ROOT);
            String rawPath = parts[1];
            int q = rawPath.indexOf('?');
            String path = q >= 0 ? rawPath.substring(0, q) : rawPath;

            Map<String, String> headers = new HashMap<>();
            for (String h = readLine(in); !h.isEmpty(); h = readLine(in)) {
                int colon = h.indexOf(':');
                if (colon > 0) {
                    headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            h.substring(colon + 1).trim());
                }
            }
            if ("OPTIONS".equals(method)) {
                writeHttp(sock, 200, "{}");
                return;
            }
            int len = 0;
            try {
                String cl = headers.get("content-length");
                if (cl != null) len = Math.max(0, Math.min(262_144, Integer.parseInt(cl)));
            } catch (NumberFormatException ignored) {
            }
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(body, off, len - off);
                if (n < 0) break;
                off += n;
            }
            if (off < len) body = java.util.Arrays.copyOf(body, off);
            InetAddress remote = sock.getInetAddress();
            String ip = remote != null ? remote.getHostAddress() : "127.0.0.1";
            Response res = handleRequest(app, method, path, headers, body, ip);
            writeHttp(sock, res.code, res.json);
        } catch (Throwable ignored) {
        } finally {
            try {
                sock.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') bo.write(c);
            if (bo.size() > 8192) throw new IOException("line too long");
        }
        return bo.toString("ISO-8859-1");
    }

    private static void writeHttp(Socket sock, int code, String json) throws IOException {
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        String status = code == 200 ? "200 OK"
                : code == 401 ? "401 Unauthorized"
                : code == 403 ? "403 Forbidden"
                : code == 404 ? "404 Not Found"
                : code == 429 ? "429 Too Many Requests"
                : "400 Bad Request";
        String head = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = sock.getOutputStream();
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(payload);
        out.flush();
    }

    // ---- pairing & cryptography -----------------------------------------------------------------

    static String pairCode(Context c) {
        synchronized (PAIR_LOCK) {
            SharedPreferences sp = Prefs.device(c);
            String code = sp.getString(CODE_KEY, null);
            long at = sp.getLong(CODE_AT_KEY, 0);
            long now = System.currentTimeMillis();
            if (code == null || code.length() != 6 || now - at > CODE_TTL_MS) {
                return resetPairCodeLocked(c);
            }
            return code;
        }
    }

    static String resetPairCode(Context c) {
        synchronized (PAIR_LOCK) {
            return resetPairCodeLocked(c);
        }
    }

    private static String resetPairCodeLocked(Context c) {
        StringBuilder sb = new StringBuilder(6);
        for (int i = 0; i < 6; i++) sb.append(ALPHABET.charAt(RNG.nextInt(ALPHABET.length())));
        String code = sb.toString();
        Prefs.device(c).edit().putString(CODE_KEY, code).putLong(CODE_AT_KEY, System.currentTimeMillis()).apply();
        return code;
    }

    /** The code as the TV shows it; showing it opens the pairing window. */
    static String formattedPairCode(Context c) {
        String raw = pairCode(c);
        Prefs.device(c).edit().putLong(CODE_SHOWN_KEY, System.currentTimeMillis()).apply();
        return raw.substring(0, 3) + " " + raw.substring(3);
    }

    static int pairedCount(Context c) {
        synchronized (PAIR_LOCK) {
            try {
                return new JSONObject(Prefs.device(c).getString(PEERS_KEY, "{}")).length();
            } catch (JSONException e) {
                return 0;
            }
        }
    }

    static void unpairAll(Context c) {
        synchronized (PAIR_LOCK) {
            Prefs.device(c).edit().remove(PEERS_KEY).apply();
            resetPairCodeLocked(c);
        }
        synchronized (PAIRING) {
            pairFails = 0;
            pairRestUntil = 0;
        }
        stopAudio(c);
    }

    /** Direct pairing over authenticated ADB setup (guarded by DUMP permission on Release receiver). */
    static boolean pairDirect(Context c, String deviceId, String deviceName, String keyHex) {
        if (deviceId == null || deviceId.isEmpty() || keyHex == null || keyHex.length() != 64) return false;
        savePeer(c, deviceId, deviceName != null ? deviceName : "Phone", keyHex);
        // set up from the phone over ADB: the person asked for the link, so it's switched on
        Prefs.device(c).edit().putBoolean(Prefs.COMPANION, true).apply();
        return true;
    }

    private static void savePeer(Context c, String deviceId, String name, String keyHex) {
        synchronized (PAIR_LOCK) {
            SharedPreferences sp = Prefs.device(c);
            JSONObject peers;
            try {
                peers = new JSONObject(sp.getString(PEERS_KEY, "{}"));
            } catch (JSONException e) {
                peers = new JSONObject();
            }
            try {
                peers.put(deviceId, new JSONObject()
                        .put("name", name)
                        .put("key", keyHex.toLowerCase(Locale.ROOT))
                        .put("at", System.currentTimeMillis()));
                sp.edit().putString(PEERS_KEY, peers.toString()).apply();
            } catch (JSONException ignored) {
            }
        }
    }

    private static byte[] peerKey(Context c, String deviceId) {
        if (deviceId == null || deviceId.isEmpty()) return null;
        synchronized (PAIR_LOCK) {
            try {
                JSONObject peers = new JSONObject(Prefs.device(c).getString(PEERS_KEY, "{}"));
                JSONObject p = peers.optJSONObject(deviceId);
                if (p == null) return null;
                return fromHex(p.optString("key", ""));
            } catch (JSONException e) {
                return null;
            }
        }
    }

    static String signRequest(byte[] key, String method, String path, long ts, byte[] body) {
        try {
            String bodyHash = toHex(MessageDigest.getInstance("SHA-256").digest(body != null ? body : new byte[0]));
            String canonical = method.toUpperCase(Locale.ROOT) + "\n" + path + "\n" + ts + "\n" + bodyHash;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return toHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            return "";
        }
    }

    static final class AuthPeer {
        final String deviceId;
        final long ts;
        final byte[] key;

        AuthPeer(String deviceId, long ts, byte[] key) {
            this.deviceId = deviceId;
            this.ts = ts;
            this.key = key;
        }
    }

    /**
     * Pairing a phone by the code on the TV's screen. Neither the code nor the key ever crosses the
     * Wi-Fi: the phone proves it read the code ({@link #proof}, over a stretched code), each side makes
     * a fresh EC key pair, and both work the shared key out from the two (ECDH) with the code mixed in.
     * Someone listening learns nothing they can use; someone guessing gets {@link #PAIR_TRIES} tries
     * per code, and only in the minutes after the code was on screen.
     */
    static Response pair(Context c, JSONObject req) throws JSONException {
        // one attempt at a time, so tries sent side by side can't get past the count; its own lock,
        // so the slow stretch never holds up the code on the TV's screen
        synchronized (PAIRING) {
            return pairOnce(c, req);
        }
    }

    private static final Object PAIRING = new Object();

    private static Response pairOnce(Context c, JSONObject req) throws JSONException {
        long now = System.currentTimeMillis();
        if (now < pairRestUntil) {
            return new Response(429, new JSONObject().put("ok", false).put("error", "wait"));
        }
        long shown = Prefs.device(c).getLong(CODE_SHOWN_KEY, 0);
        if (now - shown > PAIR_WINDOW_MS || now < shown) {
            return new Response(403, new JSONObject().put("ok", false).put("error", "show_code"));
        }
        String deviceId = req.optString("deviceId", "").trim();
        String phonePub = req.optString("pub", "").trim();
        byte[] given = fromHex(req.optString("proof", ""));
        if (deviceId.isEmpty() || deviceId.length() > 80 || phonePub.isEmpty() || given == null) {
            return new Response(400, new JSONObject().put("ok", false).put("error", "bad_request"));
        }
        String code = pairCode(c);
        try {
            byte[] secret = stretch(code, deviceId, phonePub);
            if (!MessageDigest.isEqual(given, proof(secret, "phone", deviceId, phonePub, ""))) {
                if (++pairFails >= PAIR_TRIES) {
                    // a run of wrong codes: a new code, and a short rest before the next try
                    pairFails = 0;
                    pairRestUntil = now + PAIR_REST_MS;
                    resetPairCode(c);
                }
                return new Response(403, new JSONObject().put("ok", false).put("error", "invalid_code"));
            }
            java.security.KeyPair mine = ecKeyPair();
            String tvPub = toHex(mine.getPublic().getEncoded());
            byte[] key = sharedKey(mine.getPrivate(), phonePub, secret, deviceId, tvPub);
            String name = req.optString("deviceName", "Phone").trim();
            savePeer(c, deviceId, name.isEmpty() ? "Phone" : name, toHex(key));
            // used once: a code read over someone's shoulder can't pair a second phone
            pairFails = 0;
            resetPairCode(c);
            Prefs.device(c).edit().remove(CODE_SHOWN_KEY).apply();
            return new Response(200, new JSONObject()
                    .put("ok", true)
                    .put("deviceId", deviceId)
                    .put("tvName", tvName(c))
                    .put("pub", tvPub)
                    .put("proof", toHex(proof(secret, "tv", deviceId, phonePub, tvPub)))
                    .put("port", port()));
        } catch (GeneralSecurityException e) {
            return new Response(400, new JSONObject().put("ok", false).put("error", "bad_key"));
        }
    }

    /** The code, slowed down and tied to this phone and its key, so no table of codes can be made ahead. */
    static byte[] stretch(String code, String deviceId, String pubHex) throws GeneralSecurityException {
        String norm = code.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
        byte[] salt = ("aura-pair|" + deviceId + "|" + pubHex).getBytes(StandardCharsets.UTF_8);
        javax.crypto.SecretKeyFactory f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1");
        return f.generateSecret(new javax.crypto.spec.PBEKeySpec(norm.toCharArray(), salt, PAIR_ROUNDS, 256)).getEncoded();
    }

    /** What one side shows to prove it knows the code: {@code who} is "phone" or "tv". */
    static byte[] proof(byte[] secret, String who, String deviceId, String phonePub, String tvPub) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return mac.doFinal((who + "|" + deviceId + "|" + phonePub + "|" + tvPub).getBytes(StandardCharsets.UTF_8));
    }

    static java.security.KeyPair ecKeyPair() throws GeneralSecurityException {
        java.security.KeyPairGenerator g = java.security.KeyPairGenerator.getInstance("EC");
        g.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"), RNG);
        return g.generateKeyPair();
    }

    /** The key both sides arrive at: the ECDH secret of the two key pairs, with the code mixed in. */
    static byte[] sharedKey(java.security.PrivateKey mine, String theirPubHex, byte[] secret, String deviceId, String tvPub)
            throws GeneralSecurityException {
        byte[] theirs = fromHex(theirPubHex);
        if (theirs == null) throw new GeneralSecurityException("bad key");
        java.security.PublicKey pub = java.security.KeyFactory.getInstance("EC")
                .generatePublic(new java.security.spec.X509EncodedKeySpec(theirs));
        javax.crypto.KeyAgreement ka = javax.crypto.KeyAgreement.getInstance("ECDH");
        ka.init(mine);
        ka.doPhase(pub, true);
        byte[] z = ka.generateSecret();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        mac.update(z);
        return mac.doFinal(("aura-link-key|" + deviceId + "|" + tvPub).getBytes(StandardCharsets.UTF_8));
    }

    static AuthPeer verifyAuth(Context c, String header, String method, String path, byte[] body) {
        if (header == null || header.isEmpty()) return null;
        String[] parts = header.split(":");
        if (parts.length != 3) return null;
        String deviceId = parts[0];
        long ts;
        try {
            ts = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (Math.abs(System.currentTimeMillis() - ts) > AUTH_SKEW_MS) return null;
        byte[] key = peerKey(c, deviceId);
        if (key == null || key.length != 32) return null;
        String expected = signRequest(key, method, path, ts, body);
        byte[] gotBytes = fromHex(parts[2]);
        byte[] expBytes = fromHex(expected);
        if (gotBytes == null || expBytes == null || !MessageDigest.isEqual(gotBytes, expBytes)) return null;
        return new AuthPeer(deviceId, ts, key);
    }

    static String decryptSecret(byte[] key, String deviceId, long ts, String ivHex, String ctHex) throws GeneralSecurityException {
        byte[] iv = fromHex(ivHex);
        byte[] ct = fromHex(ctHex);
        if (iv == null || iv.length != 12 || ct == null || ct.length < 16) {
            throw new GeneralSecurityException("bad iv/ct");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD((deviceId + ":" + ts).getBytes(StandardCharsets.UTF_8));
        byte[] pt = cipher.doFinal(ct);
        String out = new String(pt, StandardCharsets.UTF_8);
        java.util.Arrays.fill(pt, (byte) 0);
        return out;
    }

    static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x & 0xFF));
        return sb.toString();
    }

    static byte[] fromHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) return null;
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    // ---- request router -------------------------------------------------------------------------

    static Response handleRequest(Context c, String method, String path, Map<String, String> headers, byte[] body, String remoteIp) {
        try {
            if ("GET".equals(method) && "/v1/ping".equals(path)) {
                return new Response(200, new JSONObject()
                        .put("aura", true)
                        .put("name", tvName(c))
                        .put("version", "8.0")
                        .put("port", port()));
            }
            if ("POST".equals(method) && "/v1/pair".equals(path)) {
                return pair(c, parseJson(body));
            }

            String authHeader = headers != null ? headers.get("x-aura-auth") : null;
            AuthPeer peer = verifyAuth(c, authHeader, method, path, body);
            if (peer == null) {
                return new Response(401, new JSONObject().put("ok", false).put("error", "unauthorized"));
            }

            if ("GET".equals(method) && "/v1/state".equals(path)) {
                return new Response(200, buildState(c));
            }
            if ("GET".equals(method) && "/v1/apps".equals(path)) {
                return new Response(200, buildApps(c));
            }
            if ("GET".equals(method) && "/v1/media".equals(path)) {
                return new Response(200, buildMedia(c));
            }
            if ("POST".equals(method) && "/v1/night".equals(path)) {
                JSONObject req = parseJson(body);
                int dim = req.optInt("dim", NightGlass.dim(c));
                int warm = req.optInt("warm", NightGlass.warm(c));
                NightGlass.set(c, dim, warm);
                return new Response(200, new JSONObject()
                        .put("ok", true)
                        .put("dim", NightGlass.dim(c))
                        .put("warm", NightGlass.warm(c))
                        .put("kelvin", NightGlass.kelvin(c)));
            }
            if ("POST".equals(method) && "/v1/key".equals(path)) {
                return new Response(200, handleAction(c, parseJson(body)));
            }
            if ("POST".equals(method) && "/v1/open".equals(path)) {
                return new Response(200, openOnTv(c, parseJson(body)));
            }
            if ("POST".equals(method) && "/v1/watchlist".equals(path)) {
                return new Response(200, toggleWatchlist(c, parseJson(body)));
            }
            if ("POST".equals(method) && "/v1/autofill".equals(path)) {
                JSONObject req = parseJson(body);
                String secret = decryptSecret(peer.key, peer.deviceId, peer.ts,
                        req.optString("iv", ""), req.optString("ct", ""));
                boolean sent = deliverSecret(c, secret);
                return new Response(200, new JSONObject().put("ok", sent));
            }
            if ("POST".equals(method) && "/v1/audio".equals(path)) {
                return handleAudio(c, parseJson(body), remoteIp);
            }
            return new Response(404, new JSONObject().put("ok", false).put("error", "not_found"));
        } catch (GeneralSecurityException sec) {
            return new Response(401, "{\"ok\":false,\"error\":\"bad_cipher\"}");
        } catch (Throwable t) {
            return new Response(400, "{\"ok\":false}");
        }
    }

    private static JSONObject parseJson(byte[] body) throws JSONException {
        if (body == null || body.length == 0) return new JSONObject();
        return new JSONObject(new String(body, StandardCharsets.UTF_8));
    }

    static String tvName(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 25) {
                String n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
            String s = Settings.Secure.getString(c.getContentResolver(), "bluetooth_name");
            if (s != null && !s.trim().isEmpty()) return s.trim();
        } catch (RuntimeException ignored) {
        }
        String m = Build.MODEL;
        return m != null && !m.isEmpty() ? m : "Aura TV";
    }

    // ---- /v1/state ------------------------------------------------------------------------------

    private static JSONObject buildState(Context c) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("tvName", tvName(c));

        Profiles.Profile active = Profiles.active(c);
        out.put("profile", new JSONObject()
                .put("id", active.id)
                .put("name", active.name)
                .put("kids", active.kids));
        JSONArray profs = new JSONArray();
        for (Profiles.Profile p : Profiles.all(c)) {
            profs.put(new JSONObject().put("id", p.id).put("name", p.name).put("kids", p.kids));
        }
        out.put("profiles", profs);

        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        int vol = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 0;
        int maxVol = am != null ? am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 15;
        boolean muted = Build.VERSION.SDK_INT >= 23 && am != null && am.isStreamMute(AudioManager.STREAM_MUSIC);
        out.put("volume", vol);
        out.put("maxVolume", Math.max(1, maxVol));
        out.put("muted", muted);

        out.put("nightDim", NightGlass.dim(c));
        out.put("nightWarm", NightGlass.warm(c));
        out.put("nightKelvin", NightGlass.kelvin(c));
        out.put("audioStreaming", audioActive);
        out.put("adbReady", Adb.on(c));
        out.put("keysLive", HomeKeys.live);

        ActivityManager actMgr = Compat.svc(c, ActivityManager.class);
        if (actMgr != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            actMgr.getMemoryInfo(mi);
            out.put("freeRamMb", mi.availMem / (1024L * 1024L));
            out.put("totalRamMb", mi.totalMem / (1024L * 1024L));
        }
        long sleepMs = Power.sleepLeftMs(c);
        out.put("sleepLeftMin", sleepMs > 0 ? (int) Math.ceil(sleepMs / 60_000.0) : 0);

        MediaWatch.Playing np = MediaWatch.now(c);
        if (np != null && np.title != null) {
            out.put("nowPlaying", new JSONObject()
                    .put("title", np.title)
                    .put("by", np.by != null ? np.by : "")
                    .put("pkg", np.pkg != null ? np.pkg : "")
                    .put("appName", appLabel(c, np.pkg))
                    .put("playing", np.playing)
                    .put("progress", np.progress));
        }
        out.put("inputs", readInputsJson(c));
        return out;
    }

    private static JSONArray readInputsJson(Context c) throws JSONException {
        JSONArray arr = new JSONArray();
        arr.put(new JSONObject()
                .put("id", "aura_home")
                .put("name", "Aura Home")
                .put("port", "Launcher")
                .put("live", HomeKeys.lastApp == null || c.getPackageName().equals(HomeKeys.lastApp)));
        if (Compat.noTvInputs(c)) return arr;
        TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return arr;
        try {
            List<TvInputInfo> list = tim.getTvInputList();
            if (list == null) return arr;
            for (TvInputInfo info : list) {
                if (Build.VERSION.SDK_INT >= 24 && info.isHidden(c)) continue;
                if (!HomeKeys.allowed(c, "input:" + info.getId())) continue;
                if (!info.isPassthroughInput() && !ControlCenter.builtInTuner(info)) continue;
                String port = String.valueOf(info.loadLabel(c)).replaceAll("(?i)^hdmi\\s*(\\d)", "HDMI $1");
                CharSequence custom = Build.VERSION.SDK_INT >= 24 ? info.loadCustomLabel(c) : null;
                String name = custom != null && custom.length() > 0 ? String.valueOf(custom) : Cec.name(c, port);
                int st = tim.getInputState(info.getId());
                boolean live = info.isPassthroughInput() && st == TvInputManager.INPUT_STATE_CONNECTED;
                arr.put(new JSONObject()
                        .put("id", info.getId())
                        .put("name", name)
                        .put("port", port)
                        .put("live", live));
            }
        } catch (RuntimeException ignored) {
        }
        return arr;
    }

    // ---- /v1/apps (strictly installed apps on this TV) ------------------------------------------

    static JSONObject buildApps(Context c) throws JSONException {
        PackageManager pm = c.getPackageManager();
        Map<String, Float> habits = Habits.forNow(c);
        Map<String, JSONObject> byPkg = new HashMap<>();

        List<AppRepo.App> saved = AppRepo.saved(c);
        if (saved != null) {
            for (AppRepo.App a : saved) {
                if (a == null || a.pkg == null || !HomeKeys.allowed(c, a.pkg)) continue;
                if (!isPackageInstalled(pm, a.pkg)) continue;
                byPkg.put(a.pkg, new JSONObject()
                        .put("pkg", a.pkg)
                        .put("label", a.label != null ? a.label : appLabel(c, a.pkg))
                        .put("category", a.category != null ? a.category : "")
                        .put("score", habits.containsKey(a.pkg) ? habits.get(a.pkg) : 0f));
            }
        }

        // Also scan PackageManager directly so newly installed apps (e.g. SmartTube, Hotstar, Stremio)
        // are ALWAYS detected immediately even before AppRepo writes a new index.json!
        Intent[] probes = {
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        };
        for (Intent probe : probes) {
            List<ResolveInfo> list = pm.queryIntentActivities(probe, 0);
            if (list == null) continue;
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(c.getPackageName()) || Habits.isSystemNoise(pkg)) continue;
                if (byPkg.containsKey(pkg) || !HomeKeys.allowed(c, pkg)) continue;
                CharSequence cs = ri.loadLabel(pm);
                String label = cs != null && cs.length() > 0 ? cs.toString() : appLabel(c, pkg);
                byPkg.put(pkg, new JSONObject()
                        .put("pkg", pkg)
                        .put("label", label)
                        .put("category", "")
                        .put("score", habits.containsKey(pkg) ? habits.get(pkg) : 0f));
            }
        }

        List<JSONObject> sorted = new ArrayList<>(byPkg.values());
        Collections.sort(sorted, (a, b) -> {
            double sa = a.optDouble("score", 0), sb = b.optDouble("score", 0);
            if (Math.abs(sb - sa) > 0.001) return Double.compare(sb, sa);
            return a.optString("label", "").compareToIgnoreCase(b.optString("label", ""));
        });

        JSONArray appsArr = new JSONArray();
        Set<String> installed = new HashSet<>();
        for (JSONObject o : sorted) {
            appsArr.put(o);
            installed.add(o.optString("pkg"));
        }

        // Installed capability map so Companion offers ONLY apps present on this TV
        // (e.g. SmartTube + YouTube when both installed; only YouTube when SmartTube is absent)
        JSONObject caps = new JSONObject();
        JSONArray ytClients = new JSONArray();
        for (String y : YOUTUBE_CLIENTS) {
            if (installed.contains(y) || (HomeKeys.allowed(c, y) && isPackageInstalled(pm, y))) {
                ytClients.put(y);
            }
        }
        caps.put("youtubeClients", ytClients);
        boolean hasSmartTube = false;
        for (String p : installed) {
            if (PlayerApps.isSmartTube(p)) {
                hasSmartTube = true;
                break;
            }
        }
        caps.put("hasSmartTube", hasSmartTube);
        caps.put("hasYouTube", installed.contains("com.google.android.youtube.tv")
                || installed.contains("com.amazon.firetv.youtube")
                || installed.contains("com.google.android.youtube"));
        caps.put("hasStremio", installed.contains("com.stremio.one"));
        caps.put("hasKodi", installed.contains("org.xbmc.kodi"));
        caps.put("hasVlc", installed.contains("org.videolan.vlc"));

        return new JSONObject()
                .put("ok", true)
                .put("apps", appsArr)
                .put("capabilities", caps);
    }

    private static boolean isPackageInstalled(PackageManager pm, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    private static String appLabel(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        try {
            PackageManager pm = c.getPackageManager();
            CharSequence l = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            if (l != null && l.length() > 0) return l.toString();
        } catch (Exception ignored) {
        }
        return pkg;
    }

    // ---- /v1/media & /v1/watchlist --------------------------------------------------------------

    private static JSONObject buildMedia(Context c) throws JSONException {
        JSONArray cw = new JSONArray();
        for (Continue.Item it : Continue.all(c, 10)) {
            if (it == null || it.title == null) continue;
            cw.put(new JSONObject()
                    .put("title", it.title)
                    .put("sub", it.sub != null ? it.sub : "")
                    .put("kicker", it.kicker != null ? it.kicker : "")
                    .put("pkg", it.pkg != null ? it.pkg : "")
                    .put("appName", appLabel(c, it.pkg))
                    .put("progress", it.progress)
                    .put("leftMin", it.leftMin)
                    .put("intentUri", it.intent != null ? it.intent.toUri(Intent.URI_INTENT_SCHEME) : ""));
        }

        JSONArray wl = new JSONArray();
        for (Picks.Pick p : Watch.mine(c)) {
            wl.put(new JSONObject()
                    .put("id", Watch.id(p))
                    .put("name", p.name)
                    .put("line", p.line)
                    .put("about", p.about)
                    .put("query", p.query)
                    .put("yt", p.yt)
                    .put("src", p.src)
                    .put("tmdb", p.tmdb)
                    .put("type", p.type));
        }
        return new JSONObject()
                .put("ok", true)
                .put("continueWatching", cw)
                .put("watchlist", wl);
    }

    private static JSONObject toggleWatchlist(Context c, JSONObject req) throws JSONException {
        String name = req.optString("name", "").trim();
        if (name.isEmpty()) return new JSONObject().put("ok", false).put("error", "missing_name");
        String type = req.optString("type", "movie");
        int tmdb = req.optInt("tmdb", 0);
        String src = req.optString("src", tmdb > 0 ? "TMDB" : "Companion");
        String posterUrl = req.optString("posterUrl", "");

        File watchDir = Watch.dir(c);
        if (!watchDir.isDirectory()) //noinspection ResultOfMethodCallIgnored
            watchDir.mkdirs();
        File tempPoster = new File(watchDir, "comp-" + Math.abs((name + ":" + tmdb).hashCode()) + ".png");
        if (!tempPoster.isFile()) {
            try (FileOutputStream fo = new FileOutputStream(tempPoster)) {
                fo.write(TINY_PNG);
            } catch (IOException ignored) {
            }
        }

        JSONObject pj = new JSONObject()
                .put("name", name)
                .put("line", req.optString("line", ""))
                .put("about", req.optString("about", ""))
                .put("poster", tempPoster.getAbsolutePath())
                .put("query", req.optString("query", name + " official trailer"))
                .put("why", "")
                .put("yt", req.optString("yt", ""))
                .put("src", src)
                .put("back", "")
                .put("tmdb", tmdb)
                .put("type", type);
        Picks.Pick pick = new Picks.Pick(pj);
        boolean saved = Watch.toggle(c, pick);

        if (saved && posterUrl.startsWith("https://")) {
            final Context appCtx = c.getApplicationContext();
            final String keptId = Watch.id(pick);
            new SafeThread(() -> downloadPoster(appCtx, posterUrl, new File(new File(Watch.dir(appCtx), "mine"), keptId)),
                    "wl-poster").start();
        }
        UiBridge b = uiBridge;
        if (b != null) MAIN.post(b::onWatchlistChanged);
        return new JSONObject().put("ok", true).put("saved", saved).put("id", Watch.id(pick));
    }

    private static void downloadPoster(Context c, String url, File dest) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            if (conn.getResponseCode() != 200) return;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) {
                    bo.write(buf, 0, n);
                    if (bo.size() > 2_000_000) return;
                }
            }
            if (bo.size() > 64) Watch.keep(dest, bo.toByteArray());
        } catch (IOException ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---- /v1/open (4-Tier Universal Movie, Continue Watching & Link Opener) ---------------------

    static JSONObject openOnTv(Context c, JSONObject req) throws JSONException {
        if (Profiles.kids(c)) {
            String reqPkg = req.optString("pkg", "");
            if (!reqPkg.isEmpty() && !HomeKeys.allowed(c, reqPkg)) {
                return new JSONObject().put("ok", false).put("error", "kids_restricted");
            }
        }

        // Tier 0: Exact Continue Watching intentUri
        String intentUri = req.optString("intentUri", "").trim();
        if (!intentUri.isEmpty()) {
            try {
                Intent cwIntent = safe(c, Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME));
                if (cwIntent == null) {
                    return new JSONObject().put("ok", false).put("error", "not_allowed");
                }
                c.startActivity(cwIntent);
                return new JSONObject().put("ok", true).put("tier", "continue_uri");
            } catch (Exception ignored) {
            }
        }

        String pkg = req.optString("pkg", "").trim();
        String url = req.optString("url", "").trim();
        String title = req.optString("title", "").trim();
        String imdbId = req.optString("imdbId", "").trim();
        String mediaType = req.optString("type", "").trim();

        // Direct video/audio stream sent to Aura's built-in Cast player
        // only a stream off the network: never a file or another app's content on the TV
        if (!url.isEmpty() && isDirectMediaStream(url) && isWebUrl(url) && (pkg.isEmpty() || pkg.equals(c.getPackageName()))) {
            if (Profiles.kids(c)) {
                return new JSONObject().put("ok", false).put("error", "kids_restricted");
            }
            String seg = Uri.parse(url).getLastPathSegment();
            String resolvedTitle = !title.isEmpty() ? title : (seg != null ? seg : "");
            String resolvedMime = url.toLowerCase(Locale.ROOT).contains(".m3u8") ? "application/vnd.apple.mpegurl" : "video/*";
            Renderer.setDirectMedia(url, resolvedTitle, "Aura Companion", resolvedMime);
            Intent cast = new Intent(c, Cast.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(cast);
            return new JSONObject().put("ok", true).put("tier", "aura_cast");
        }

        Intent built = buildTitleIntent(c, pkg, title, imdbId, url, mediaType);
        if (built == null) {
            return new JSONObject().put("ok", false).put("error", "nothing_resolves");
        }
        Intent launch = safe(c, built);
        if (launch == null) {
            return new JSONObject().put("ok", false).put("error", "not_allowed");
        }
        try {
            c.startActivity(launch);
            if (!pkg.isEmpty()) HomeKeys.noteOpened(pkg);
            return new JSONObject().put("ok", true).put("pkg", launch.getPackage() != null ? launch.getPackage() : pkg);
        } catch (RuntimeException e) {
            // Fallback: open the installed app's main Leanback activity so the user is never stranded
            if (!pkg.isEmpty()) {
                Intent fb = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                if (fb == null) fb = c.getPackageManager().getLaunchIntentForPackage(pkg);
                if (fb != null) {
                    try {
                        c.startActivity(fb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        return new JSONObject().put("ok", true).put("tier", "app_fallback").put("pkg", pkg);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            return new JSONObject().put("ok", false).put("error", "launch_failed");
        }
    }

    /**
     * Resolves the deepest intent supported by {@code pkg} (or the best installed app when {@code pkg}
     * is empty) for a movie/show title, IMDb ID, or shared link. Shared by AuraLink and WatchScreen.
     */
    static Intent buildTitleIntent(Context c, String pkg, String title, String imdbId, String deepUrl) {
        return buildTitleIntent(c, pkg, title, imdbId, deepUrl, null);
    }

    /**
     * Resolves the deepest intent supported by {@code pkg} (or the best installed app when {@code pkg}
     * is empty) for a movie/show title, IMDb ID, or shared link. Shared by AuraLink and WatchScreen.
     */
    static Intent buildTitleIntent(Context c, String pkg, String title, String imdbId, String deepUrl, String mediaType) {
        PackageManager pm = c.getPackageManager();
        if (pkg != null && !pkg.isEmpty() && (!isPackageInstalled(pm, pkg) || !HomeKeys.allowed(c, pkg))) {
            return null;
        }

        // 1. Explicit URL / deep-link handling
        if (deepUrl != null && !deepUrl.isEmpty()) {
            String normalized = normalizeUrlForTv(deepUrl, pkg);
            Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(normalized));
            if ("com.netflix.ninja".equals(pkg) && normalized.toLowerCase(Locale.ROOT).contains("netflix.com/")) {
                view.putExtra("source", "30");
            }
            if (pkg != null && !pkg.isEmpty()) {
                view.setPackage(pkg);
                if (resolves(pm, view)) return view;
                // YouTube / SmartTube vnd.youtube fallback
                String ytId = extractYoutubeId(deepUrl);
                if (ytId != null) {
                    Intent vnd = new Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube://" + ytId)).setPackage(pkg);
                    if (resolves(pm, vnd)) return vnd;
                }
            } else {
                // Pick the best installed & allowed handler on this TV (preferring SmartTube over stock YouTube)
                String ytId = extractYoutubeId(deepUrl);
                if (ytId != null) {
                    for (String y : YOUTUBE_CLIENTS) {
                        if (isPackageInstalled(pm, y) && HomeKeys.allowed(c, y)) {
                            Intent yi = new Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://www.youtube.com/watch?v=" + ytId)).setPackage(y);
                            if (resolves(pm, yi)) return yi;
                        }
                    }
                }
                if (deepUrl.startsWith("magnet:") && isPackageInstalled(pm, "com.stremio.one") && HomeKeys.allowed(c, "com.stremio.one")) {
                    Intent si = new Intent(Intent.ACTION_VIEW, Uri.parse(deepUrl)).setPackage("com.stremio.one");
                    if (resolves(pm, si)) return si;
                }
                if (resolves(pm, view)) return view;
            }
        }

        // 2. Stremio direct IMDb title deep-link (stremio:///detail/movie/tt... or /series/tt...)
        if ("com.stremio.one".equals(pkg) && imdbId != null && imdbId.startsWith("tt")) {
            String stType = isSeriesType(mediaType) ? "series" : "movie";
            Intent st = new Intent(Intent.ACTION_VIEW, Uri.parse("stremio:///detail/" + stType + "/" + imdbId)).setPackage(pkg);
            if (resolves(pm, st)) return st;
        }

        // 3. Local Android TV PreviewPrograms lookup: if JioHotstar / Prime / Netflix published this
        // exact movie on the TV's channels, use its exact deep-link COLUMN_INTENT_URI!
        if (title != null && !title.isEmpty() && Build.VERSION.SDK_INT >= 26
                && Compat.granted(c, "android.permission.READ_TV_LISTINGS")) {
            Intent chIntent = findInPreviewPrograms(c, pkg, title);
            if (chIntent != null) return chIntent;
        }

        // 4. In-app search intent targeted at the chosen installed app
        if (title != null && !title.isEmpty() && pkg != null && !pkg.isEmpty()) {
            Intent search = new Intent(Intent.ACTION_SEARCH)
                    .setPackage(pkg)
                    .putExtra(SearchManager.QUERY, title)
                    .putExtra("query", title);
            if (resolves(pm, search)) return search;

            // Android TV media play-from-search intent (supported by Netflix, Prime Video, Hotstar, Spotify, YouTube)
            Intent mediaSearch = new Intent("android.media.action.MEDIA_PLAY_FROM_SEARCH")
                    .setPackage(pkg)
                    .putExtra(SearchManager.QUERY, title)
                    .putExtra("query", title);
            if (resolves(pm, mediaSearch)) return mediaSearch;
        }

        // 5. Fallback to the chosen installed app's Leanback / main launcher intent
        if (pkg != null && !pkg.isEmpty()) {
            Intent app = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (app == null) app = pm.getLaunchIntentForPackage(pkg);
            if (app != null) return app;
        }

        // 6. System-wide TV search if no specific package was requested
        if (title != null && !title.isEmpty()) {
            Intent global = new Intent("android.search.action.GLOBAL_SEARCH")
                    .putExtra(SearchManager.QUERY, title);
            if (resolves(pm, global)) return global;
        }
        return null;
    }

    private static boolean isSeriesType(String mediaType) {
        return mediaType != null && ("tv".equalsIgnoreCase(mediaType)
                || "series".equalsIgnoreCase(mediaType)
                || "show".equalsIgnoreCase(mediaType));
    }

    private static Intent findInPreviewPrograms(Context c, String pkg, String title) {
        String needle = Continue.key(title);
        if (needle.isEmpty()) return null;
        Intent hit = findInTvUri(c, TvContract.WatchNextPrograms.CONTENT_URI, pkg, needle);
        return hit != null ? hit : findInTvUri(c, TvContract.PreviewPrograms.CONTENT_URI, pkg, needle);
    }

    private static Intent findInTvUri(Context c, Uri tableUri, String pkg, String needle) {
        String[] cols = {
                TvContract.PreviewPrograms.COLUMN_TITLE,
                TvContract.PreviewPrograms.COLUMN_PACKAGE_NAME,
                TvContract.PreviewPrograms.COLUMN_INTENT_URI
        };
        try (Cursor cur = Continue.shown(c, tableUri, cols, null)) {
            if (cur == null) return null;
            Intent partial = null;
            while (cur.moveToNext()) {
                if (Continue.removed(cur, cols.length)) continue;
                String t = cur.getString(0);
                String p = cur.getString(1);
                String uri = cur.getString(2);
                if (t == null || uri == null || (pkg != null && !pkg.isEmpty() && !pkg.equals(p))) continue;
                if (p != null && !HomeKeys.allowed(c, p)) continue;
                String rowKey = Continue.key(t);
                if (rowKey.isEmpty()) continue;
                if (rowKey.equals(needle)) {
                    Intent parsed = Continue.parseTvIntent(c, uri, p);
                    if (parsed != null) return parsed;
                }
                int minLen = Math.min(rowKey.length(), needle.length());
                if (partial == null && minLen >= 4 && (rowKey.contains(needle) || needle.contains(rowKey))) {
                    partial = Continue.parseTvIntent(c, uri, p);
                }
            }
            return partial;
        } catch (Exception ignored) {
            return null;
        }
    }

    static String extractYoutubeId(String url) {
        if (url == null) return null;
        try {
            Uri u = Uri.parse(url);
            String scheme = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.ROOT) : "";
            if ("vnd.youtube".equals(scheme) || "vnd.youtube.launch".equals(scheme)) {
                String v = u.isHierarchical() ? u.getQueryParameter("v") : null;
                if (Continue.isYoutubeVideoId(v)) return v;
                String host = u.getHost();
                if (Continue.isYoutubeVideoId(host)) return host;
                String ssp = u.getSchemeSpecificPart();
                if (ssp != null) {
                    if (ssp.startsWith("//")) ssp = ssp.substring(2);
                    int q = ssp.indexOf('?');
                    if (q >= 0) ssp = ssp.substring(0, q);
                    int s = ssp.indexOf('/');
                    if (s >= 0) ssp = ssp.substring(0, s);
                    if (Continue.isYoutubeVideoId(ssp)) return ssp;
                }
                return null;
            }
            String host = u.getHost();
            if (host == null) return null;
            host = host.toLowerCase(Locale.ROOT);
            if (host.endsWith("youtu.be")) {
                String seg = u.getLastPathSegment();
                return seg != null && !seg.isEmpty() ? seg : null;
            }
            if (host.contains("youtube.com") || host.contains("youtube-nocookie.com")) {
                String v = u.getQueryParameter("v");
                if (v != null && !v.isEmpty()) return v;
                List<String> segs = u.getPathSegments();
                if (segs != null && segs.size() >= 2 && ("shorts".equals(segs.get(0)) || "embed".equals(segs.get(0)) || "live".equals(segs.get(0)))) {
                    return segs.get(1);
                }
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static String normalizeUrlForTv(String url, String pkg) {
        String ytId = extractYoutubeId(url);
        if (ytId != null) return "https://www.youtube.com/watch?v=" + ytId;
        return url;
    }

    /**
     * What a phone asks the TV to open, made safe to open as Aura: only another app's screen that's
     * open to all (never one of Aura's own, which Aura alone may reach), one the profile allows, with
     * nothing of Aura's handed over (no grants, no ClipData, no selector) and no file or content link.
     * Null when it can't be.
     */
    static Intent safe(Context c, Intent i) {
        if (i == null) return null;
        i.setSelector(null);
        i.setClipData(null);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Uri data = i.getData();
        String scheme = data != null && data.getScheme() != null ? data.getScheme().toLowerCase(Locale.ROOT) : "";
        if (scheme.equals("file") || scheme.equals("content") || scheme.equals("android.resource")) return null;
        ResolveInfo ri = c.getPackageManager().resolveActivity(i, 0);
        if (ri == null || ri.activityInfo == null) return null;
        String pkg = ri.activityInfo.packageName;
        if (pkg == null || pkg.equals(c.getPackageName()) || !ri.activityInfo.exported) return null;
        if (!HomeKeys.allowed(c, pkg)) return null;
        return i;
    }

    private static boolean isWebUrl(String url) {
        String low = url.toLowerCase(Locale.ROOT);
        return low.startsWith("http://") || low.startsWith("https://");
    }

    private static boolean isDirectMediaStream(String url) {
        String low = url.toLowerCase(Locale.ROOT);
        int q = low.indexOf('?');
        if (q >= 0) low = low.substring(0, q);
        return low.endsWith(".mp4") || low.endsWith(".m3u8") || low.endsWith(".mkv")
                || low.endsWith(".webm") || low.endsWith(".mp3") || low.endsWith(".flac");
    }

    private static boolean resolves(PackageManager pm, Intent i) {
        try {
            return pm.resolveActivity(i, 0) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---- /v1/key (Remote Surface, Click-Wheel, Volume, HDMI-CEC & Fire TV Controls) -------------

    private static JSONObject handleAction(Context c, JSONObject req) throws JSONException {
        String action = req.optString("action", "");
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        switch (action) {
            case "up": return keyResult(sendKey(c, KeyEvent.KEYCODE_DPAD_UP, false));
            case "down": return keyResult(sendKey(c, KeyEvent.KEYCODE_DPAD_DOWN, false));
            case "left": return keyResult(sendKey(c, KeyEvent.KEYCODE_DPAD_LEFT, false));
            case "right": return keyResult(sendKey(c, KeyEvent.KEYCODE_DPAD_RIGHT, false));
            case "ok": return keyResult(sendKey(c, KeyEvent.KEYCODE_DPAD_CENTER, false));
            case "hold_ok": return keyResult(sendKey(c, KeyEvent.KEYCODE_DPAD_CENTER, true));
            case "back": return keyResult(sendBack(c));
            case "home": return keyResult(sendHome(c));
            case "live_cc":
                MAIN.post(() -> HomeKeys.controls(c, true));
                return keyResult(true);
            case "inputs_sheet":
                MAIN.post(() -> LivePanel.show(c, true, true));
                return keyResult(true);
            case "recall":
                return keyResult(recallLastApp(c));
            case "play_pause":
                return keyResult(sendMediaKey(c, am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
            case "rewind":
                return keyResult(sendMediaKey(c, am, KeyEvent.KEYCODE_MEDIA_REWIND));
            case "fast_forward":
                return keyResult(sendMediaKey(c, am, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD));
            case "vol_up":
                if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                return keyResult(am != null);
            case "vol_down":
                if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                return keyResult(am != null);
            case "set_volume":
                if (am != null) {
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int v = Math.max(0, Math.min(max, req.optInt("value", 0)));
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
                }
                return keyResult(am != null);
            case "mute":
                if (am != null) {
                    if (Build.VERSION.SDK_INT >= 23) {
                        boolean m = am.isStreamMute(AudioManager.STREAM_MUSIC);
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, m ? AudioManager.ADJUST_UNMUTE : AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI);
                    } else {
                        //noinspection deprecation
                        am.setStreamMute(AudioManager.STREAM_MUSIC, am.getStreamVolume(AudioManager.STREAM_MUSIC) > 0);
                    }
                }
                return keyResult(am != null);
            case "standby":
                final boolean[] ok = {false};
                MAIN.post(() -> Power.screenOff(c));
                ok[0] = Power.canSleep(c);
                return keyResult(ok[0]);
            case "quiet_screen":
                MAIN.post(() -> HomeKeys.quiet(c));
                return keyResult(true);
            case "fire_settings":
                return keyResult(openSystemSettingsDirect(c));
            case "free_ram":
                return freeBackgroundMemory(c);
            case "sleep_timer": {
                int mins = req.optInt("minutes", -1);
                if (mins < 0) {
                    long cur = Power.sleepLeftMs(c);
                    mins = cur <= 0 ? 30 : cur <= 31 * 60_000L ? 60 : cur <= 61 * 60_000L ? 90 : 0;
                }
                Power.setSleep(c, mins);
                return new JSONObject().put("ok", true).put("sleepLeftMin", mins);
            }
            case "switch_profile": {
                String id = req.optString("profileId", "");
                if (!id.isEmpty() && !Profiles.kids(c)) {
                    Profiles.use(c, id);
                    UiBridge b = uiBridge;
                    if (b != null) MAIN.post(b::onProfileSwitched);
                    return keyResult(true);
                }
                return keyResult(false);
            }
            case "switch_input": {
                String id = req.optString("inputId", "");
                if ("aura_home".equals(id)) return keyResult(sendHome(c));
                if (!id.isEmpty() && HomeKeys.allowed(c, "input:" + id)) {
                    try {
                        Intent in = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        c.startActivity(in);
                        return keyResult(true);
                    } catch (RuntimeException ignored) {
                    }
                }
                return keyResult(false);
            }
            default:
                return new JSONObject().put("ok", false).put("error", "unknown_action");
        }
    }

    private static JSONObject keyResult(boolean ok) throws JSONException {
        return new JSONObject().put("ok", ok);
    }

    private static boolean sendKey(Context c, int keyCode, boolean longPress) {
        // the quick controls over an app have no window focus, so a sent key would go to the app
        if (QuickLayer.isShowing() && QuickLayer.ours(keyCode)) {
            MAIN.post(() -> QuickLayer.press(keyCode));
            return true;
        }
        UiBridge b = uiBridge;
        if (b != null && b.dispatchKey(keyCode, longPress)) return true;
        if (Adb.on(c)) {
            final Context app = c.getApplicationContext();
            String cmd = longPress ? "input keyevent --longpress " + keyCode : "input keyevent " + keyCode;
            new SafeThread(() -> Adb.run(app, cmd), "companion-key").start();
            return true;
        }
        return false;
    }

    private static boolean sendBack(Context c) {
        if (QuickLayer.isShowing()) return sendKey(c, KeyEvent.KEYCODE_BACK, false);
        UiBridge b = uiBridge;
        if (b != null && b.dispatchKey(KeyEvent.KEYCODE_BACK, false)) return true;
        if (HomeKeys.performBack()) return true;
        return sendKey(c, KeyEvent.KEYCODE_BACK, false);
    }

    private static boolean sendHome(Context c) {
        try {
            c.startActivity(HomeActivity.intentFor(c));
            return true;
        } catch (RuntimeException e) {
            return HomeKeys.performHome();
        }
    }

    private static boolean sendMediaKey(Context c, AudioManager am, int keyCode) {
        if (am != null) {
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
            return true;
        }
        return sendKey(c, keyCode, false);
    }

    private static boolean recallLastApp(Context c) {
        String pkg = HomeKeys.lastApp;
        if (pkg != null && !pkg.isEmpty() && !pkg.equals(c.getPackageName()) && HomeKeys.allowed(c, pkg)) {
            HomeKeys.launch(c, pkg);
            return true;
        }
        return sendKey(c, KeyEvent.KEYCODE_LAST_CHANNEL, false);
    }

    /** Opens Fire OS MainSettingsActivity directly (bypassing Amazon's Launcher) or Android TV Settings. */
    private static boolean openSystemSettingsDirect(Context c) {
        if (Profiles.kids(c)) return false;
        HomeKeys.letTvHomePass();
        Intent[] targets = {
                new Intent("amazon.intent.action.MAINSETTINGS")
                        .setClassName("com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.MainSettingsActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                new Intent("amazon.intent.action.MAINSETTINGS")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                new Intent().setClassName("com.amazon.tv.settings.v2", "com.amazon.tv.settings.v2.tv.MainSettingsActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                new Intent().setClassName("com.amazon.tv.settings", "com.amazon.tv.settings.MainSettingsActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                new Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.MainSettings")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        };
        for (Intent i : targets) {
            if (Compat.resolvesAllowed(c, i)) {
                try {
                    c.startActivity(i);
                    return true;
                } catch (RuntimeException ignored) {
                }
            }
        }
        try {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static JSONObject freeBackgroundMemory(Context c) throws JSONException {
        ActivityManager am = Compat.svc(c, ActivityManager.class);
        if (am == null) return new JSONObject().put("ok", false);
        // Android 14 limits killBackgroundProcesses to the caller's own apps.
        if (Build.VERSION.SDK_INT >= 34) return new JSONObject().put("ok", false).put("error", "unsupported");
        ActivityManager.MemoryInfo before = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(before);

        MediaWatch.Playing np = MediaWatch.now(c);
        String playingPkg = np != null && np.playing ? np.pkg : null;
        String frontPkg = HomeKeys.lastApp;
        PackageManager pm = c.getPackageManager();
        Set<String> seen = new HashSet<>();
        Intent[] probes = {
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        };
        int count = 0;
        for (Intent probe : probes) {
            List<ResolveInfo> list = pm.queryIntentActivities(probe, 0);
            if (list == null) continue;
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(c.getPackageName()) || pkg.equals(playingPkg) || pkg.equals(frontPkg)) continue;
                if (!seen.add(pkg)) continue;
                try {
                    am.killBackgroundProcesses(pkg);
                    count++;
                } catch (RuntimeException ignored) {
                }
            }
        }
        ActivityManager.MemoryInfo after = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(after);
        long freedMb = Math.max(0L, (after.availMem - before.availMem) / (1024L * 1024L));
        long availMb = after.availMem / (1024L * 1024L);
        return new JSONObject()
                .put("ok", true)
                .put("sweptApps", count)
                .put("freedMb", freedMb)
                .put("availMb", availMb);
    }

    // ---- /v1/autofill ---------------------------------------------------------------------------

    private static boolean deliverSecret(Context c, String secret) {
        if (secret == null || secret.isEmpty()) return false;
        UiBridge b = uiBridge;
        if (b != null && b.typeIntoField(secret)) return true;
        if (Adb.on(c)) {
            return Adb.type(c, secret);
        }
        return false;
    }

    // ---- /v1/audio (Low-Latency UDP Night Audio Stream) -----------------------------------------

    private static Response handleAudio(Context c, JSONObject req, String remoteIp) throws JSONException {
        boolean start = req.optBoolean("enable", false);
        if (!start) {
            stopAudio(c);
            return new Response(200, new JSONObject().put("ok", true).put("active", false));
        }
        int clientPort = req.optInt("udpPort", 8688);
        if (clientPort < 1 || clientPort > 65535) {
            return new Response(400, new JSONObject().put("ok", false).put("active", false)
                    .put("error", "invalid_port"));
        }
        if (Build.VERSION.SDK_INT < 29) {
            return new Response(200, new JSONObject().put("ok", false).put("active", false)
                    .put("reason", "android_10_required"));
        }
        MediaProjection mp = mediaProjection;
        if (mp == null) {
            // Mute TV speakers if requested or report projection status cleanly
            return new Response(200, new JSONObject().put("ok", false).put("active", false)
                    .put("reason", "projection_consent_needed"));
        }
        boolean started;
        // stop and start as one step: two quick requests on the server's threads can't both stream,
        // or the second save the first one's muted 0 as the volume to give back
        synchronized (AUDIO_LOCK) {
            stopAudio(c);
            started = startUdpAudioCapture(c, mp, remoteIp, clientPort);
        }
        return new Response(200, new JSONObject()
                .put("ok", started)
                .put("active", started)
                .put("sampleRate", 24000)
                .put("channels", 1)
                .put("udpPort", clientPort));
    }

    @android.annotation.TargetApi(29)
    private static boolean startUdpAudioCapture(Context c, MediaProjection mp, String targetIp, int targetPort) {
        AudioRecord rec = null;
        boolean muted = false;
        try {
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            int rate = 24000;
            int minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord.Builder()
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minBuf, 1920))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release();
                return false;
            }
            // Start capture BEFORE muting TV speakers so a failed/denied capture never strands the TV muted
            rec.startRecording();
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                // only the volume from before Night Audio: one already kept is the real one, not today's 0
                if (savedMusicVol < 0 && !Prefs.device(c).contains(NIGHT_VOL_KEY)) {
                    savedMusicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    // on disk first: a stream cut short by Aura being killed still gives it back on the next start
                    Prefs.device(c).edit().putInt(NIGHT_VOL_KEY, savedMusicVol).commit();
                }
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
                muted = true;
            }
            final AudioRecord startedRec = rec;
            activeAudioRec = startedRec;
            audioActive = true;
            Thread t = new SafeThread(() -> {
                try (DatagramSocket sock = new DatagramSocket()) {
                    InetAddress addr = InetAddress.getByName(targetIp);
                    AtomicLong heard = new AtomicLong(SystemClock.elapsedRealtime());
                    new SafeThread(() -> hearPhone(sock, addr, heard), "auralink-audio-alive").start();
                    // 20 ms frame @ 24kHz mono 16-bit = 960 bytes + 8-byte seq/ts header
                    byte[] pcm = new byte[960];
                    byte[] pkt = new byte[968];
                    int seq = 0;
                    int zeroReads = 0;
                    while (audioActive && !Thread.currentThread().isInterrupted()) {
                        if (SystemClock.elapsedRealtime() - heard.get() > PHONE_GONE_MS) break;
                        int n = startedRec.read(pcm, 0, pcm.length);
                        if (n < 0) break;
                        if (n == 0) {
                            if (++zeroReads > 1) {
                                try {
                                    Thread.sleep(5);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    break;
                                }
                            }
                            continue;
                        }
                        zeroReads = 0;
                        int s = seq++;
                        int ts = (int) (SystemClock.elapsedRealtime() & 0xFFFFFFFFL);
                        pkt[0] = (byte) (s >>> 24);
                        pkt[1] = (byte) (s >>> 16);
                        pkt[2] = (byte) (s >>> 8);
                        pkt[3] = (byte) s;
                        pkt[4] = (byte) (ts >>> 24);
                        pkt[5] = (byte) (ts >>> 16);
                        pkt[6] = (byte) (ts >>> 8);
                        pkt[7] = (byte) ts;
                        System.arraycopy(pcm, 0, pkt, 8, n);
                        sock.send(new DatagramPacket(pkt, n + 8, addr, targetPort));
                    }
                } catch (IOException ignored) {
                } finally {
                    synchronized (AUDIO_LOCK) {
                        if (activeAudioRec == startedRec) activeAudioRec = null;
                    }
                    try {
                        startedRec.stop();
                    } catch (RuntimeException ignored) {
                    }
                    startedRec.release();
                    // ended by itself (the phone's network went, or the phone went quiet): the TV's own sound comes back
                    endedByItself(c.getApplicationContext(), Thread.currentThread());
                }
            }, "auralink-audio");
            audioThread = t;
            t.start();
            return true;
        } catch (Throwable e) {
            audioActive = false;
            activeAudioRec = null;
            audioThread = null;
            if (rec != null) {
                try {
                    rec.stop();
                } catch (RuntimeException ignored) {
                }
                try {
                    rec.release();
                } catch (RuntimeException ignored) {
                }
            }
            if (muted) giveVolumeBack(c);
            return false;
        }
    }

    /** Notes when the phone that asked for the stream last said it's still listening; ends with the socket. */
    static void hearPhone(DatagramSocket sock, InetAddress phone, AtomicLong heard) {
        // one byte more than the word: anything longer arrives longer, and isn't it
        byte[] buf = new byte[STILL_HERE.length + 1];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (true) {
            try {
                p.setLength(buf.length);
                sock.receive(p);
            } catch (IOException closed) {
                return;
            }
            if (phone.equals(p.getAddress()) && p.getLength() == STILL_HERE.length && isStillHere(buf)) {
                heard.set(SystemClock.elapsedRealtime());
            }
        }
    }

    private static boolean isStillHere(byte[] buf) {
        for (int i = 0; i < STILL_HERE.length; i++) if (buf[i] != STILL_HERE[i]) return false;
        return true;
    }

    private static void stopAudio(Context c) {
        AudioRecord rec;
        Thread t;
        synchronized (AUDIO_LOCK) {
            audioActive = false;
            rec = activeAudioRec;
            activeAudioRec = null;
            t = audioThread;
            audioThread = null;
        }
        if (rec != null) {
            try {
                rec.stop();
            } catch (RuntimeException ignored) {
            }
        }
        if (t != null) t.interrupt();
        if (c != null) giveVolumeBack(c);
    }

    private static void endedByItself(Context c, Thread t) {
        boolean mine;
        synchronized (AUDIO_LOCK) {
            mine = audioThread == t;
        }
        if (mine) stopAudio(c);
    }

    /** The volume Night Audio took, back: from memory, or from disk after Aura was killed mid-stream. */
    static void giveVolumeBack(Context c) {
        synchronized (AUDIO_LOCK) {
            int vol = savedMusicVol >= 0 ? savedMusicVol : Prefs.device(c).getInt(NIGHT_VOL_KEY, -1);
            savedMusicVol = -1;
            if (vol < 0) return;
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            // only if it's still where Night Audio left it: a volume turned up by hand meanwhile stands
            if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0);
                } catch (RuntimeException ignored) {
                }
            }
            Prefs.device(c).edit().remove(NIGHT_VOL_KEY).apply();
        }
    }
}

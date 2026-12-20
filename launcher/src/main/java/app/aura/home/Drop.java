package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * "From your phone": a tiny web server inside Aura, open only while its page is on screen. The phone
 * scans a QR code, picks photos or GIFs in its own browser and they arrive on the TV. No app, no
 * account and no cloud: it all stays on the local network, behind a one-time code in the link,
 * and nothing but pictures is accepted.
 */
final class Drop {
    /** Called on the main thread. */
    interface Listener {
        void onProgress(String name, long done, long total, int index, int count);

        void onAdded(JSONObject entry, int index, int count);

        void onFailed(String name, String why);

        void onChanged();

        /** An app arrived and Android is asking, on the TV, whether to install it. */
        void onApk(String name);

        /** Text typed on the phone's key page (a TMDB key): the TV checks and keeps it. */
        default void onKey(String text) {
        }

        /** A saved setup was brought back from the phone: {@code count} settings. */
        default void onRestored(int count) {
        }

        /** A picture for an app's tile arrived and was kept. */
        default void onArt(String pkg) {
        }

        /** The 6-digit code from the TV's wireless debugging, typed on the phone. */
        /** Text typed on the phone's "Type on the TV" field; returns true when Aura handled it directly. */
        default boolean onType(String text) {
            return false;
        }

        default void onPairCode(String code) {
        }

        /** Too many requests came with the wrong code: the page closed, and a new code is needed. */
        default void onShut() {
        }

        /** Grid order, folders, or hidden apps were updated from the phone. */
        default void onLayoutChanged() {
        }

        /** Quick Actions or Game Mode were updated from the phone. */
        default void onActionsChanged() {
        }

        /** Bedtime / Schedule settings were updated from the phone. */
        default void onScheduleChanged() {
        }

        /** Screensaver or wallpaper preferences were updated from the phone. */
        default void onScreensaverChanged(boolean sourcesChanged, boolean blackChanged) {
        }

        /** A remote-control action was sent from the phone; returns true when handled. */
        default boolean onRemoteAction(String action, JSONObject payload) {
            return false;
        }
    }

    /** A listener for the small pages (a key, a backup, a tile's picture): the photo calls do nothing. */
    static class Quiet implements Listener {
        @Override
        public void onProgress(String name, long done, long total, int index, int count) {
        }

        @Override
        public void onAdded(JSONObject entry, int index, int count) {
        }

        @Override
        public void onFailed(String name, String why) {
        }

        @Override
        public void onChanged() {
        }

        @Override
        public void onApk(String name) {
        }
    }

    /** The app whose tile the art page is for, while it's open. */
    volatile String artFor;

    /**
     * The routes this server answers, when it was opened for one thing (a key, a pairing code, a
     * tile's picture, a backup): null for the full phone page. A code for pairing then can't also
     * fetch the backup, restore one, or send an app to install.
     */
    private volatile java.util.Set<String> only;

    Drop only(String... routes) {
        only = new java.util.HashSet<>(java.util.Arrays.asList(routes));
        return this;
    }

    private static final int PORT = 8686, MAX_MISSES = 40;
    private final java.util.concurrent.atomic.AtomicInteger misses = new java.util.concurrent.atomic.AtomicInteger();
    private static final long MAX_APK = 500L << 20;
    /** How long a request has once a thread takes it up, unless it's bringing a file. */
    private static final long REQUEST_MS = 15_000;
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Compat.pool("phone-link", 3);
    private final Object lifecycleLock = new Object();
    private final String token;
    private volatile ServerSocket server;
    private String url;

    Drop(Context c, Listener l) {
        app = c.getApplicationContext();
        listener = l;
        SecureRandom r = new SecureRandom();
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < 6; i++) t.append(ALPHABET.charAt(r.nextInt(ALPHABET.length())));
        token = t.toString();
    }

    /** The link the page is served at while the server is open, else null. */
    String url() {
        return server != null ? url : null;
    }

    /** Opens the server; returns the link to show, or null when the TV has no local address. */
    String start() {
        String ip = address(app);
        if (ip == null) return null;
        ServerSocket ss = null;
        // on the Wi-Fi or Ethernet address the QR code names, so a VPN's or a hotspot's side of the
        // TV never answers; every interface only if that address won't take it
        InetAddress[] on;
        try {
            on = new InetAddress[]{InetAddress.getByName(ip), null};
        } catch (IOException e) {
            on = new InetAddress[]{null};
        }
        bind:
        for (InetAddress at : on) {
            for (int port : new int[]{PORT, 0}) {
                try {
                    ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(at != null ? new InetSocketAddress(at, port) : new InetSocketAddress(port));
                    break bind;
                } catch (IOException e) {
                    close(ss);
                    ss = null;
                }
            }
        }
        if (ss == null) return null;
        server = ss;
        url = "http://" + ip + ":" + ss.getLocalPort() + "/" + token;
        final ServerSocket s = ss;
        Thread t = new SafeThread(() -> {
            while (server == s) {
                try {
                    Socket c = s.accept();
                    if (busy.incrementAndGet() > 6) {
                        busy.decrementAndGet();
                        close(c);
                        continue;
                    }
                    synchronized (lifecycleLock) {
                        if (server != s || pool.isShutdown()) {
                            busy.decrementAndGet();
                            close(c);
                            break;
                        }
                        pool.execute(() -> serve(c));
                    }
                } catch (IOException e) {
                    break;
                }
            }
        }, "drop");
        t.setDaemon(true);
        t.start();
        return url;
    }

    /** Stops taking new connections; an upload already under way still finishes. */
    void stop() {
        ServerSocket s;
        synchronized (lifecycleLock) {
            s = server;
            server = null;
            pool.shutdown();
        }
        close(s);
        main.removeCallbacksAndMessages(null);
    }

    // ---- requests ----------------------------------------------------------------------------

    /** Connections being served right now: a few more than the pool's threads wait, any beyond that are turned away. */
    private final java.util.concurrent.atomic.AtomicInteger busy = new java.util.concurrent.atomic.AtomicInteger();

    private void serve(Socket s) {
        try {
            // the request line and headers must arrive promptly, and a short request be whole soon
            // after (a connection that trickles it in would hold one of the few threads); a photo or
            // an app on its way in may take its time on slow Wi-Fi, so long as it keeps coming
            Timed timed = new Timed(s, 10_000, SystemClock.uptimeMillis() + REQUEST_MS);
            InputStream in = new BufferedInputStream(timed);
            String[] req = line(in).split(" ");
            Map<String, String> head = new HashMap<>();
            int headers = 0;
            for (String h; !(h = line(in)).isEmpty(); ) {
                if (++headers > 64) throw new IOException("too many headers");
                int colon = h.indexOf(':');
                if (colon > 0) head.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
            }
            timed.idle = 30_000;
            if (req.length < 2) return;
            String method = req[0], target = req[1], query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                query = target.substring(q + 1);
                target = target.substring(0, q);
            }
            String base = "/" + token;
            if (!target.equals(base) && !target.startsWith(base + "/")) {
                send(s, 404, "text/html; charset=utf-8", expired());
                // the code in the link is all that guards it: someone on the network trying codes
                // finds the door shut after a few dozen tries. What a phone's browser asks for by
                // itself doesn't count: its icons (three on an iPhone, at every load) and newer
                // Chrome's try at a secure connection first (not HTTP at all). Counted, a few scans
                // or reloads shut the page with nothing said on the TV
                if (guess(method, target) && misses.incrementAndGet() == MAX_MISSES) {
                    Trouble.note("PHONE LINK", "closed after " + MAX_MISSES + " requests with the wrong code");
                    stop();
                    main.post(listener::onShut);
                }
                return;
            }
            String rest = target.substring(base.length());
            // every change comes from Aura's own page, which sends this header; a page from anywhere
            // else can't (a custom header needs the TV's leave to cross sites, and it never gives it)
            if (method.equals("POST") && !"1".equals(head.get("x-aura"))) {
                send(s, 403, "text/plain", new byte[0]);
                return;
            }
            // In a Kids profile, no phone POST endpoint (API, APK sideloading, delete, backup restore,
            // custom tile art, typing, or photo filter) may mutate the TV.
            if (method.equals("POST") && Profiles.kids(app) && !rest.equals("/pair")) {
                sendJson(s, 403, "{\"ok\":false,\"error\":\"kids_profile\"}");
                return;
            }
            Map<String, String> args = args(query);
            java.util.Set<String> allowed = only;
            if (allowed != null && !rest.isEmpty() && !allowed.contains(rest)) {
                send(s, 404, "text/plain", new byte[0]);
                return;
            }
            if (rest.isEmpty()) {
                send(s, 302, "text/plain", new byte[0], "Location: " + base + "/\r\n");
            } else if (rest.equals("/")) {
                send(s, 200, "text/html; charset=utf-8", asset("drop.html"));
            } else if (rest.equals("/list")) {
                JSONObject o = new JSONObject()
                        .put("items", Mine.list(app))
                        .put("only", Prefs.on(app, Prefs.MINE_ONLY))
                        .put("keep", Mine.keep(app))
                        .put("black", Prefs.on(app, Prefs.BLACK))
                        .put("kids", Profiles.kids(app));
                send(s, 200, "application/json", o.toString().getBytes(StandardCharsets.UTF_8));
            } else if (rest.startsWith("/t/")) {
                File f = Mine.thumb(app, rest.substring(3));
                if (f.isFile()) send(s, 200, "image/jpeg", read(f));
                else send(s, 404, "text/plain", new byte[0]);
            } else if (method.equals("POST") && rest.equals("/up")) {
                timed.deadline = Long.MAX_VALUE;
                upload(s, in, head, args);
            } else if (method.equals("POST") && rest.startsWith("/del/")) {
                boolean ok = Mine.remove(app, rest.substring(5));
                if (ok) main.post(listener::onChanged);
                send(s, ok ? 200 : 404, "application/json", ("{\"ok\":" + ok + "}").getBytes(StandardCharsets.UTF_8));
            } else if (rest.equals("/key")) {
                if (method.equals("POST")) {
                    String text = new String(body(in, head, 4096), StandardCharsets.UTF_8).trim();
                    main.post(() -> listener.onKey(text));
                    send(s, 200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
                } else {
                    String page = fanartKey ? KEY_PAGE.replace("TMDB key", "fanart.tv key")
                            .replace("<p>On <a href=\"https://www.themoviedb.org/settings/api\"", "<p>On <a href=\"https://fanart.tv/profile/\"")
                            .replace("themoviedb.org → Settings → API</a> (a free account), copy the <b>API Key</b> or the <b>API Read Access Token</b>",
                                    "fanart.tv → your profile → API</a> (a free account), copy your <b>personal API key</b>")
                            : unsplashKey ? KEY_PAGE.replace("TMDB key", "Unsplash key")
                            .replace("<p>On <a href=\"https://www.themoviedb.org/settings/api\"", "<p>On <a href=\"https://unsplash.com/oauth/applications\"")
                            .replace("themoviedb.org → Settings → API</a> (a free account), copy the <b>API Key</b> or the <b>API Read Access Token</b>",
                                    "unsplash.com → Your apps</a> (a free account), create an app and copy its <b>Access Key</b>") : KEY_PAGE;
                    send(s, 200, "text/html; charset=utf-8", page.getBytes(StandardCharsets.UTF_8));
                }
            } else if (rest.equals("/pair")) {
                if (method.equals("POST")) {
                    String raw = new String(body(in, head, 64), StandardCharsets.UTF_8).trim();
                    int colon = raw.indexOf(':');
                    String codePart = colon >= 0 ? raw.substring(0, colon) : raw;
                    String portPart = colon >= 0 ? raw.substring(colon + 1).trim() : "";
                    String code = codePart.replaceAll("[^0-9]", "");
                    int port = 0;
                    boolean portOk = true;
                    if (!portPart.isEmpty()) {
                        String pd = portPart.replaceAll("[^0-9]", "");
                        if (pd.isEmpty() || !pd.equals(portPart)) {
                            portOk = false;
                        } else {
                            try {
                                port = Integer.parseInt(pd);
                                portOk = port >= 1 && port <= 65535;
                            } catch (NumberFormatException e) {
                                portOk = false;
                            }
                        }
                    }
                    boolean ok = code.length() == 6 && portOk;
                    if (ok) {
                        final String payload = port > 0 ? code + ":" + port : code;
                        main.post(() -> listener.onPairCode(payload));
                    }
                    send(s, 200, "application/json", ("{\"ok\":" + ok + "}").getBytes(StandardCharsets.UTF_8));
                } else {
                    send(s, 200, "text/html; charset=utf-8", page("The pairing code", "On the TV: Developer options, Wireless debugging, Pair device with pairing code. Leave that open, and type the six digits it shows here.",
                            "<input id=\"k\" inputmode=\"numeric\" autocomplete=\"one-time-code\" maxlength=\"6\" placeholder=\"123456\" style=\"width:100%;box-sizing:border-box;font:600 34px/1 ui-monospace,monospace;"
                                    + "letter-spacing:.3em;text-align:center;padding:16px;border-radius:18px;border:1px solid rgba(255,255,255,.18);background:rgba(255,255,255,.07);color:#fff\">"
                                    + "<input id=\"p\" inputmode=\"numeric\" maxlength=\"5\" placeholder=\"Port (optional, e.g. 37123)\" style=\"width:100%;box-sizing:border-box;margin-top:12px;font:500 18px/1 ui-monospace,monospace;"
                                    + "letter-spacing:.08em;text-align:center;padding:14px;border-radius:18px;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.05);color:#fff\">"
                                    + "<button class=\"b\" id=\"b\" style=\"border:0\">Pair</button>",
                            "b.onclick=async()=>{const v=k.value.replace(/[^0-9]/g,'');const pv=p.value.replace(/[^0-9]/g,'');"
                                    + "if(v.length!=6){s.textContent='Six digits, as the TV shows them.';return}"
                                    + "const pn=pv?parseInt(pv,10):0;if(pv&&(pn<1||pn>65535)){s.textContent='Port must be between 1 and 65535.';return}"
                                    + "s.textContent='Pairing… look at the TV.';try{const r=await fetch('pair',{method:'POST',headers:{'X-Aura':'1'},body:pn?v+':'+pn:v});const j=await r.json();"
                                    + "s.textContent=j.ok?'Sent. The TV takes it from here.':'Check the six digits and port.'}catch(e){s.textContent='Could not reach the TV.'}}"));
                }
            } else if (rest.equals("/backup")) {
                send(s, 200, "text/html; charset=utf-8", page("Your Aura setup", "Save a copy of your profiles, app order, folders, tiles and choices to this phone, or bring one back. Photos stay where they are.",
                        "<a class=\"b\" href=\"backup.json\" download=\"aura-setup.json\">Save a copy</a>"
                                + "<label class=\"b ghost\">Bring one back<input id=\"f\" type=\"file\" accept=\".json,application/json\" hidden></label>",
                        "f.onchange=async()=>{const x=f.files[0];if(!x)return;s.textContent='Sending…';try{const r=await fetch('restore',{method:'POST',headers:{'X-Aura':'1'},body:await x.text()});"
                                + "const j=await r.json();s.textContent=j.ok?'Back on the TV: '+j.count+' settings. Aura is starting again.':'That file is not an Aura setup.'}catch(e){s.textContent='Could not reach the TV.'}}"));
            } else if (rest.equals("/backup.json")) {
                // the parents' PIN goes only with a copy asked for on the backup page, not to whoever has the photo page's address
                send(s, 200, "application/json", Backup.export(app, only != null).getBytes(StandardCharsets.UTF_8),
                        "Content-Disposition: attachment; filename=\"aura-setup.json\"\r\n");
            } else if (method.equals("POST") && rest.equals("/restore")) {
                int n;
                try {
                    n = Backup.restore(app, new String(body(in, head, 2 << 20), StandardCharsets.UTF_8));
                } catch (JSONException e) {
                    n = -1;
                }
                send(s, 200, "application/json", ("{\"ok\":" + (n >= 0) + ",\"count\":" + Math.max(n, 0) + "}").getBytes(StandardCharsets.UTF_8));
                final int count = n;
                if (count >= 0) main.postDelayed(() -> listener.onRestored(count), 600);
            } else if (rest.equals("/report")) {
                send(s, 200, "text/html; charset=utf-8", reportPage(app));
            } else if (rest.equals("/report.txt")) {
                send(s, 200, "text/plain; charset=utf-8", Trouble.report(app).getBytes(StandardCharsets.UTF_8),
                        "Content-Disposition: attachment; filename=\"aura-report.txt\"\r\n");
            } else if (rest.equals("/setup")) {
                send(s, 200, "text/html; charset=utf-8", SetupPage.html(app, s.getLocalAddress().getHostAddress(), url + rest));
            } else if (rest.equals("/setup/state")) {
                send(s, 200, "application/json", SetupPage.state(app));
            } else if (rest.equals("/setup/details")) {
                send(s, 200, "application/json", SetupPage.details(app));
            } else if (rest.equals("/setup/aura-setup.cmd")) {
                send(s, 200, "application/octet-stream", SetupPage.windows(app, s.getLocalAddress().getHostAddress()),
                        "Content-Disposition: attachment; filename=\"aura-setup.cmd\"\r\n");
            } else if (rest.equals("/setup/aura.sh")) {
                send(s, 200, "text/plain; charset=utf-8", SetupPage.unix(app, s.getLocalAddress().getHostAddress()));
            } else if (rest.equals("/art")) {
                String pkg = artFor;
                if (pkg == null) {
                    send(s, 404, "text/plain", new byte[0]);
                } else if (method.equals("POST")) {
                    timed.deadline = Long.MAX_VALUE;
                    boolean ok = Art.save(app, pkg, body(in, head, 25 << 20));
                    if (ok) main.post(() -> listener.onArt(pkg));
                    send(s, 200, "application/json", ("{\"ok\":" + ok + "}").getBytes(StandardCharsets.UTF_8));
                } else {
                    send(s, 200, "text/html; charset=utf-8", page("A picture for its tile", "Choose a photo or a banner: it's cropped to fit the tile, wide like a TV.",
                            "<label class=\"b\">Choose a picture<input id=\"f\" type=\"file\" accept=\"image/*\" hidden></label>",
                            "f.onchange=async()=>{const x=f.files[0];if(!x)return;s.textContent='Sending…';try{const r=await fetch('art',{method:'POST',headers:{'X-Aura':'1'},body:x});"
                                    + "const j=await r.json();s.textContent=j.ok?'On the TV now.':'The TV could not read that picture.'}catch(e){s.textContent='Could not reach the TV.'}}"));
                }
            } else if (method.equals("POST") && rest.equals("/type")) {
                String text = new String(body(in, head, 4096), StandardCharsets.UTF_8).trim();
                boolean ok = !text.isEmpty() && typeToTv(text);
                send(s, 200, "application/json", ("{\"ok\":" + ok + "}").getBytes(StandardCharsets.UTF_8));
            } else if (method.equals("POST") && rest.equals("/only")) {
                boolean on = "1".equals(args.get("on"));
                Prefs.set(app, Prefs.MINE_ONLY, on);
                boolean blackCleared = on && Prefs.on(app, Prefs.BLACK);
                if (blackCleared) Prefs.set(app, Prefs.BLACK, false);
                main.post(listener::onChanged);
                send(s, 200, "application/json", new JSONObject()
                        .put("ok", true)
                        .put("blackCleared", blackCleared)
                        .toString().getBytes(StandardCharsets.UTF_8));
            } else if (method.equals("GET") && rest.equals("/layout")) {
                send(s, 200, "text/html; charset=utf-8", asset("layout.html"));
            } else if (method.equals("GET") && rest.equals("/layout/")) {
                send(s, 302, "text/plain", new byte[0], "Location: " + base + "/layout\r\n");
            } else if (method.equals("POST") && rest.startsWith("/api/") && Profiles.kids(app)) {
                // a kids' profile can look but not change: layout, actions, schedule and the remote
                sendJson(s, 403, "{\"ok\":false,\"error\":\"kids_profile\"}");
            } else if (method.equals("GET") && rest.equals("/api/info")) {
                handleApiInfo(s);
            } else if (rest.equals("/api/layout")) {
                if (method.equals("POST")) handleLayoutPost(s, in, head);
                else if (method.equals("GET")) handleLayoutGet(s);
                else sendJson(s, 405, "{\"ok\":false,\"error\":\"method_not_allowed\"}");
            } else if (rest.equals("/api/actions")) {
                if (method.equals("POST")) handleActionsPost(s, in, head);
                else if (method.equals("GET")) handleActionsGet(s);
                else sendJson(s, 405, "{\"ok\":false,\"error\":\"method_not_allowed\"}");
            } else if (method.equals("POST") && rest.equals("/api/actions/run")) {
                handleActionsRun(s, in, head);
            } else if (rest.equals("/api/schedule")) {
                if (method.equals("POST")) handleSchedulePost(s, in, head);
                else if (method.equals("GET")) handleScheduleGet(s);
                else sendJson(s, 405, "{\"ok\":false,\"error\":\"method_not_allowed\"}");
            } else if (rest.equals("/api/screensaver")) {
                if (method.equals("POST")) handleScreensaverPost(s, in, head);
                else if (method.equals("GET")) handleScreensaverGet(s);
                else sendJson(s, 405, "{\"ok\":false,\"error\":\"method_not_allowed\"}");
            } else if (method.equals("POST") && rest.equals("/api/remote")) {
                handleRemotePost(s, in, head);
            } else {
                send(s, 404, "text/plain", new byte[0]);
            }
        } catch (IOException | JSONException | RuntimeException ignored) {
        } catch (OutOfMemoryError e) {
            Trouble.caught("drop (memory)", e);
        } finally {
            busy.decrementAndGet();
            close(s);
        }
    }

    /** A short request body, up to {@code max} bytes. */
    /** Routes text typed on the phone to Aura's active field/search first, then to Android's ADB input shell. */
    private boolean typeToTv(String text) {
        final AtomicBoolean handled = new AtomicBoolean();
        final CountDownLatch latch = new CountDownLatch(1);
        main.post(() -> {
            try {
                handled.set(listener.onType(text));
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (server == null) return false;
        return handled.get() || Adb.type(app, text);
    }

    // ---- Aura Companion API v1 ---------------------------------------------------------------

    private void handleApiInfo(Socket s) throws IOException, JSONException {
        Profiles.Profile active = Profiles.active(app);
        JSONObject activeJson = new JSONObject()
                .put("id", active.id)
                .put("name", active.name)
                .put("kids", active.kids);
        JSONArray profilesJson = new JSONArray();
        for (Profiles.Profile p : Profiles.all(app)) {
            profilesJson.put(new JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("kids", p.kids));
        }
        MediaWatch.Playing playing = null;
        try {
            playing = MediaWatch.now(app);
        } catch (RuntimeException ignored) {
        }
        Object nowPlaying = JSONObject.NULL;
        if (playing != null && playing.title != null && !playing.title.isEmpty()) {
            nowPlaying = new JSONObject()
                    .put("title", playing.title)
                    .put("artist", playing.by != null ? playing.by : "")
                    .put("pkg", playing.pkg != null ? playing.pkg : "")
                    .put("playing", playing.playing);
        }
        JSONObject o = new JSONObject()
                .put("apiVersion", 1)
                .put("app", "Aura TV")
                .put("model", Build.MODEL != null ? Build.MODEL : "")
                .put("sdk", Build.VERSION.SDK_INT)
                .put("profile", activeJson)
                .put("profiles", profilesJson)
                .put("gameMode", QuickActions.gameModeOn(app))
                .put("sleepLeftMs", Power.sleepLeftMs(app))
                .put("capabilities", new JSONArray(Arrays.asList(
                        "photos", "apk", "type", "layout", "folders", "actions", "wol", "schedule", "screensaver", "remote", "backup")))
                .put("nowPlaying", nowPlaying);
        sendJson(s, 200, o.toString());
    }

    private void handleLayoutGet(Socket s) throws IOException, JSONException {
        SharedPreferences sp = Prefs.of(app);
        Set<String> hiddenSet = Prefs.hidden(app);
        List<AppRepo.App> installed = AppRepo.load(app);
        JSONArray appsJson = new JSONArray();
        for (AppRepo.App a : installed) {
            appsJson.put(new JSONObject()
                    .put("pkg", a.pkg)
                    .put("label", a.label != null ? a.label : a.pkg)
                    .put("hidden", hiddenSet.contains(a.pkg)));
        }
        JSONArray wOrder = new JSONArray();
        for (int idx : Prefs.widgetOrder(app)) {
            if (idx >= 0 && idx < HomeActivity.WIDGET_IDS.length) wOrder.put(HomeActivity.WIDGET_IDS[idx]);
        }
        JSONObject wLabels = new JSONObject();
        for (int i = 0; i < HomeActivity.WIDGET_IDS.length; i++) {
            wLabels.put(HomeActivity.WIDGET_IDS[i], app.getString(HomeActivity.WIDGET_NAMES[i]));
        }
        JSONObject widgetsJson = new JSONObject()
                .put("order", wOrder)
                .put("hidden", new JSONArray(Prefs.hiddenWidgets(app)))
                .put("labels", wLabels);
        JSONObject o = new JSONObject()
                .put("profile", Profiles.current(app))
                .put("kids", Profiles.kids(app))
                .put("apps", appsJson)
                .put("order", new JSONArray(AppRepo.order(sp)))
                .put("dock", new JSONArray(AppRepo.dock(sp, installed)))
                .put("folders", Folders.toJsonArray(app))
                .put("hidden", new JSONArray(hiddenSet))
                .put("widgets", widgetsJson)
                .put("layout", Prefs.tvos(app) ? "tvos" : "aura")
                .put("gridCols", Prefs.gridCols(app));
        sendJson(s, 200, o.toString());
    }

    private void handleLayoutPost(Socket s, InputStream in, Map<String, String> head) throws IOException {
        JSONObject obj = readJsonBody(s, in, head, 128 * 1024);
        if (obj == null) return;
        // the page sends whose layout it loaded: one loaded for another profile (the TV switched
        // since) would replace this profile's grid, folders and hidden apps with that one's
        String wantProfile = obj.optString("profile", null);
        if (wantProfile == null || !wantProfile.equals(Profiles.current(app))) {
            sendJson(s, 409, "{\"ok\":false,\"error\":\"profile_changed\"}");
            return;
        }

        Map<String, Folders.Folder> newFolders = null;
        if (obj.has("folders") && !obj.isNull("folders")) {
            JSONArray fa = obj.optJSONArray("folders");
            if (fa == null) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_folders\"}");
                return;
            }
            newFolders = new LinkedHashMap<>();
            long t = System.currentTimeMillis();
            for (int i = 0; i < fa.length(); i++) {
                JSONObject fo = fa.optJSONObject(i);
                if (fo == null) continue;
                String id = fo.optString("id", "").trim().replace(",", "");
                while (id.isEmpty() || newFolders.containsKey(id)) id = Long.toString(t++, 36);
                String name = fo.optString("name", "").trim();
                Folders.Folder f = new Folders.Folder(id, name);
                JSONArray appsArr = fo.optJSONArray("apps");
                if (appsArr != null) {
                    for (int j = 0; j < appsArr.length(); j++) {
                        String pkg = appsArr.optString(j, "").trim();
                        if (!pkg.isEmpty()) f.apps.add(pkg);
                    }
                }
                newFolders.put(id, f);
            }
        }

        List<String> newOrder = null;
        if (obj.has("order") && !obj.isNull("order")) {
            JSONArray oa = obj.optJSONArray("order");
            if (oa == null) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_order\"}");
                return;
            }
            newOrder = extractTags(oa);
        } else if (obj.has("dock") && !obj.isNull("dock")) {
            JSONArray da = obj.optJSONArray("dock");
            if (da == null) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_dock\"}");
                return;
            }
            newOrder = extractTags(da);
        }

        Set<String> newHidden = null;
        if (obj.has("hidden") && !obj.isNull("hidden")) {
            JSONArray ha = obj.optJSONArray("hidden");
            if (ha == null) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_hidden\"}");
                return;
            }
            newHidden = new HashSet<>();
            for (int i = 0; i < ha.length(); i++) {
                String pkg = ha.optString(i, "").trim();
                if (!pkg.isEmpty()) newHidden.add(pkg);
            }
        }

        List<Integer> newWidgetOrder = null;
        Set<String> newWidgetHidden = null;
        if (obj.has("widgets") && !obj.isNull("widgets")) {
            JSONObject wo = obj.optJSONObject("widgets");
            if (wo == null) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_widgets\"}");
                return;
            }
            List<String> validIds = Arrays.asList(HomeActivity.WIDGET_IDS);
            JSONArray ordArr = wo.optJSONArray("order");
            if (ordArr != null) {
                newWidgetOrder = new ArrayList<>();
                for (int i = 0; i < ordArr.length(); i++) {
                    int idx = validIds.indexOf(ordArr.optString(i, "").trim());
                    if (idx >= 0 && !newWidgetOrder.contains(idx)) newWidgetOrder.add(idx);
                }
                for (int i : new int[]{1, 3, 2, 0}) {
                    if (i < validIds.size() && !newWidgetOrder.contains(i)) newWidgetOrder.add(i);
                }
            }
            JSONArray hidArr = wo.optJSONArray("hidden");
            if (hidArr != null) {
                newWidgetHidden = new HashSet<>();
                for (int i = 0; i < hidArr.length(); i++) {
                    String id = hidArr.optString(i, "").trim();
                    if (validIds.contains(id)) newWidgetHidden.add(id);
                }
            }
        }

        synchronized (Profiles.class) {
            if (!wantProfile.equals(Profiles.current(app))) {
                sendJson(s, 409, "{\"ok\":false,\"error\":\"profile_changed\"}");
                return;
            }
            SharedPreferences sp = Prefs.of(app, wantProfile);
            if (newFolders != null) Folders.replaceAll(app, newFolders);
            if (newOrder != null) AppRepo.saveDock(sp, newOrder);
            if (newHidden != null) sp.edit().putStringSet(Prefs.HIDDEN, newHidden).apply();
            if (newWidgetOrder != null) {
                StringBuilder wb = new StringBuilder();
                for (int i : newWidgetOrder) wb.append(wb.length() > 0 ? "," : "").append(i);
                sp.edit().putString(Prefs.WIDGET_ORDER, wb.toString()).apply();
            }
            if (newWidgetHidden != null) sp.edit().putStringSet(Prefs.WIDGETS_HIDDEN, newWidgetHidden).apply();
        }
        main.post(listener::onLayoutChanged);
        sendJson(s, 200, "{\"ok\":true}");
    }

    private void handleActionsGet(Socket s) throws IOException, JSONException {
        JSONArray actions = QuickActions.exportJson(app);
        JSONObject o = new JSONObject()
                .put("gameMode", QuickActions.gameModeOn(app))
                .put("actions", actions != null ? actions : new JSONArray());
        sendJson(s, 200, o.toString());
    }

    private void handleActionsPost(Socket s, InputStream in, Map<String, String> head) throws IOException, JSONException {
        JSONObject obj = readJsonBody(s, in, head, 32 * 1024);
        if (obj == null) return;
        boolean ok = true;
        if (obj.has("actions") && !obj.isNull("actions")) {
            JSONArray arr = obj.optJSONArray("actions");
            if (arr == null) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_actions\"}");
                return;
            }
            ok = QuickActions.importJson(app, arr);
        }
        if (obj.has("gameMode") && !obj.isNull("gameMode")) {
            QuickActions.setGameMode(app, obj.optBoolean("gameMode", false));
        }
        main.post(listener::onActionsChanged);
        JSONArray exported = QuickActions.exportJson(app);
        JSONObject resp = new JSONObject()
                .put("ok", ok)
                .put("actions", exported != null ? exported : new JSONArray())
                .put("gameMode", QuickActions.gameModeOn(app));
        sendJson(s, 200, resp.toString());
    }

    private void handleActionsRun(Socket s, InputStream in, Map<String, String> head) throws IOException, JSONException {
        JSONObject obj = readJsonBody(s, in, head, 4096);
        if (obj == null) return;
        String kind = obj.optString("kind", "").trim();
        if ("gamemode".equalsIgnoreCase(kind)) {
            boolean on = obj.has("on") && !obj.isNull("on")
                    ? obj.optBoolean("on")
                    : !QuickActions.gameModeOn(app);
            QuickActions.setGameMode(app, on);
            main.post(listener::onActionsChanged);
            JSONObject resp = new JSONObject()
                    .put("ok", true)
                    .put("gameMode", QuickActions.gameModeOn(app));
            sendJson(s, 200, resp.toString());
            return;
        }
        String id = obj.optString("id", "").trim();
        QuickActions.Action action = id.isEmpty() ? null : QuickActions.find(app, id);
        if (action == null) {
            sendJson(s, 404, "{\"ok\":false}");
            return;
        }
        final AtomicBoolean ok = new AtomicBoolean(false);
        final AtomicReference<String> msg = new AtomicReference<>("");
        final CountDownLatch latch = new CountDownLatch(1);
        QuickActions.trigger(app, action, (resOk, resMsg) -> {
            ok.set(resOk);
            msg.set(resMsg != null ? resMsg : "");
            latch.countDown();
        });
        boolean done = false;
        try {
            done = latch.await(5000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (done && ok.get() && QuickActions.KIND_GAME.equals(action.kind)) {
            main.post(listener::onActionsChanged);
        }
        JSONObject resp = new JSONObject()
                .put("ok", done && ok.get())
                .put("gameMode", QuickActions.gameModeOn(app))
                .put("message", done ? msg.get() : "Timed out");
        sendJson(s, 200, resp.toString());
    }

    private void handleScheduleGet(Socket s) throws IOException {
        JSONObject sched = Bedtime.toJson(app);
        sendJson(s, 200, (sched != null ? sched : new JSONObject()).toString());
    }

    private void handleSchedulePost(Socket s, InputStream in, Map<String, String> head) throws IOException, JSONException {
        JSONObject obj = readJsonBody(s, in, head, 8192);
        if (obj == null) return;
        boolean ok = Bedtime.fromJson(app, obj);
        main.post(listener::onScheduleChanged);
        JSONObject sched = Bedtime.toJson(app);
        JSONObject resp = new JSONObject()
                .put("ok", ok)
                .put("schedule", sched != null ? sched : new JSONObject());
        sendJson(s, 200, resp.toString());
    }

    private JSONObject screensaverJson() throws JSONException {
        return new JSONObject()
                .put("saver", Prefs.saver(app))
                .put("aerialsAuto", Prefs.on(app, Prefs.AERIALS_AUTO))
                .put("sceneKind", Aerials.kind(app))
                .put("saverClock", Prefs.on(app, Prefs.SAVER_CLOCK))
                .put("musicScenes", Prefs.on(app, Prefs.SCENES))
                .put("tvosWallMode", Prefs.tvosWallMode(app))
                .put("sourcePreset", Gallery.currentPreset(app))
                .put("black", Prefs.on(app, Prefs.BLACK))
                .put("systemChosen", Ambient.chosen(app))
                .put("sdk", Build.VERSION.SDK_INT)
                .put("light", Perf.light(app))
                .put("tvos", Prefs.tvos(app));
    }

    private void handleScreensaverGet(Socket s) throws IOException, JSONException {
        sendJson(s, 200, screensaverJson().toString());
    }

    private void handleScreensaverPost(Socket s, InputStream in, Map<String, String> head) throws IOException, JSONException {
        JSONObject obj = readJsonBody(s, in, head, 8192);
        if (obj == null) return;
        boolean sourcesChanged = false;
        boolean blackChanged = false;
        if (obj.has("saver") && !obj.isNull("saver")) {
            String v = obj.optString("saver", "").trim();
            if (Arrays.asList(Prefs.SAVERS).contains(v) && (Build.VERSION.SDK_INT >= 24 || !v.startsWith("aerial"))) {
                Prefs.of(app).edit().putString(Prefs.SAVER, v).apply();
            }
        }
        if (obj.has("aerialsAuto") && !obj.isNull("aerialsAuto")) {
            Prefs.set(app, Prefs.AERIALS_AUTO, obj.optBoolean("aerialsAuto"));
        }
        if (obj.has("sceneKind") && !obj.isNull("sceneKind")) {
            String v = obj.optString("sceneKind", "").trim();
            if (Arrays.asList(Aerials.KINDS).contains(v)) {
                Prefs.of(app).edit().putString(Prefs.SCENE_KIND, v).apply();
            }
        }
        if (obj.has("saverClock") && !obj.isNull("saverClock")) {
            Prefs.set(app, Prefs.SAVER_CLOCK, obj.optBoolean("saverClock"));
        }
        if (obj.has("musicScenes") && !obj.isNull("musicScenes")) {
            Prefs.set(app, Prefs.SCENES, obj.optBoolean("musicScenes"));
        }
        if (obj.has("tvosWallMode") && !obj.isNull("tvosWallMode")) {
            String v = obj.optString("tvosWallMode", "").trim();
            if (Arrays.asList(Prefs.TVOS_WALL_MODES).contains(v)
                    && (!"aerial".equals(v) || (Build.VERSION.SDK_INT >= 24 && !Perf.light(app)))) {
                Prefs.of(app).edit().putString(Prefs.TVOS_WALL_MODE, v).apply();
            }
        }
        if (obj.has("sourcePreset") && !obj.isNull("sourcePreset")) {
            String v = obj.optString("sourcePreset", "").trim();
            if (Gallery.presets(app).contains(v)) {
                Gallery.applyPreset(app, v);
                sourcesChanged = true;
            }
        }
        if (obj.has("black") && !obj.isNull("black")) {
            boolean want = obj.optBoolean("black");
            if (want != Prefs.on(app, Prefs.BLACK)) {
                Prefs.set(app, Prefs.BLACK, want);
                blackChanged = true;
            }
        }
        final boolean sc = sourcesChanged, bc = blackChanged;
        main.post(() -> listener.onScreensaverChanged(sc, bc));
        sendJson(s, 200, screensaverJson().put("ok", true).toString());
    }

    private void handleRemotePost(Socket s, InputStream in, Map<String, String> head) throws IOException, JSONException {
        JSONObject obj = readJsonBody(s, in, head, 4096);
        if (obj == null) return;
        String action = obj.optString("action", "").trim();
        if (action.isEmpty()) {
            sendJson(s, 400, "{\"ok\":false,\"error\":\"missing_action\"}");
            return;
        }
        boolean handled = remoteToTv(action, obj);
        if (!handled && "sleep".equals(action) && obj.has("minutes") && !obj.isNull("minutes")) {
            int minutes = obj.optInt("minutes", -1);
            if (minutes >= 0 && minutes <= Power.MAX_SLEEP_MIN) {
                Power.setSleep(app, minutes);
                handled = true;
            }
        } else if (!handled && "photo".equals(action)) {
            try {
                app.startActivity(HomeActivity.intentFor(app).putExtra("aura_photo", true));
                handled = true;
            } catch (RuntimeException ignored) {
            }
        }
        sendJson(s, 200, new JSONObject().put("ok", handled).toString());
    }

    private boolean remoteToTv(String action, JSONObject payload) {
        final AtomicBoolean handled = new AtomicBoolean();
        final CountDownLatch latch = new CountDownLatch(1);
        main.post(() -> {
            try {
                handled.set(listener.onRemoteAction(action, payload));
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return handled.get();
    }

    private JSONObject readJsonBody(Socket s, InputStream in, Map<String, String> head, int max) throws IOException {
        String cl = head.get("content-length");
        if (cl != null) {
            long parsed;
            try {
                parsed = Long.parseLong(cl.trim());
            } catch (NumberFormatException e) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_length\"}");
                return null;
            }
            if (parsed < 0) {
                sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_length\"}");
                return null;
            }
            if (parsed > max) {
                sendJson(s, 413, "{\"ok\":false,\"error\":\"too_large\"}");
                return null;
            }
        }
        String raw = new String(body(in, head, max), StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) {
            sendJson(s, 400, "{\"ok\":false,\"error\":\"empty_body\"}");
            return null;
        }
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            sendJson(s, 400, "{\"ok\":false,\"error\":\"bad_json\"}");
            return null;
        }
    }

    private static List<String> extractTags(JSONArray arr) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            String tag = arr.optString(i, "").trim();
            if (!tag.isEmpty() && !tag.contains(",") && seen.add(tag)) out.add(tag);
        }
        return out;
    }

    private static void sendJson(Socket s, int code, String json) throws IOException {
        send(s, code, "application/json", json.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] body(InputStream in, Map<String, String> head, int max) throws IOException {
        int len;
        try {
            len = Integer.parseInt(head.containsKey("content-length") ? head.get("content-length") : "0");
        } catch (NumberFormatException e) {
            len = 0;
        }
        if (len <= 0) return new byte[0];
        if (len > max) throw new IOException("payload too large");
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(len, 16 * 1024));
        byte[] buf = new byte[8192];
        int rem = len;
        while (rem > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, rem));
            if (n < 0) break;
            out.write(buf, 0, n);
            rem -= n;
        }
        return out.toByteArray();
    }

    /** A small page for the phone in Aura's look: a title, a line, its buttons, a status line and a script. */
    /**
     * The problem report on the phone: the text itself, to copy (the page is plain http on the home
     * network, where browsers keep the clipboard API away, so it selects and copies the old way),
     * save, or take to a new GitHub issue.
     */
    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** One problem as a card: what it was and when, and under it, opened with a tap, the error itself. */
    private static void card(StringBuilder b, Context c, Trouble.Item i) {
        b.append("<details class=\"t").append(i.problem ? "" : " n").append("\"><summary><b>").append(esc(Trouble.title(c, i))).append("</b><i>")
                .append(esc(i.seen())).append(i.clockUnset ? " · clock not set yet" : "").append("</i></summary><pre>")
                .append(esc(i.kind + (i.where.isEmpty() ? "" : "  " + i.where) + (i.detail.isEmpty() ? "" : "\n" + i.detail))).append("</pre></details>");
    }

    /**
     * The report on the phone: how many problems and on what TV, each problem a card that opens,
     * what was only noted folded away beneath, then the whole text to copy, save or put in an issue.
     */
    private static byte[] reportPage(Context c) {
        List<Trouble.Item> items = Trouble.items(c);
        int problems = 0;
        for (Trouble.Item i : items) if (i.problem) problems++;
        String tv = android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL;
        StringBuilder b = new StringBuilder("<style>"
                + ".sum{display:flex;gap:14px;align-items:center;padding:16px 18px;border-radius:22px;background:rgba(255,255,255,.07);border:1px solid rgba(255,255,255,.14);margin-bottom:14px}"
                + ".sum b{font-size:34px;line-height:1;letter-spacing:-.03em}.sum.ok b{color:#8fe3a6}.sum span{color:rgba(255,255,255,.7);font-size:14px}"
                + ".t{border-radius:18px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.12);margin-top:8px;overflow:hidden}"
                + ".t summary{list-style:none;padding:14px 16px;cursor:pointer;display:flex;flex-direction:column;gap:2px}.t summary::-webkit-details-marker{display:none}"
                + ".t summary b{font-weight:650}.t summary i{font-style:normal;font-size:13px;color:rgba(255,255,255,.55)}.t.n summary b{font-weight:500;color:rgba(255,255,255,.8)}"
                + ".t pre{margin:0;padding:12px 16px 16px;border-top:1px solid rgba(255,255,255,.1);font:12px/1.45 ui-monospace,Menlo,monospace;white-space:pre-wrap;word-break:break-word;color:rgba(255,255,255,.8)}"
                + "h2{font-size:13px;letter-spacing:.2em;text-transform:uppercase;color:rgba(255,255,255,.5);margin:26px 0 4px}"
                + "</style>");
        b.append("<div class=\"sum").append(problems == 0 ? " ok" : "").append("\"><b>").append(problems == 0 ? "✓" : String.valueOf(problems)).append("</b><span>")
                .append(problems == 0 ? "Nothing has gone wrong lately" : problems == 1 ? "problem lately" : "problems lately")
                .append("<br>Aura ").append(esc(Updater.installed(c))).append(" · ").append(esc(tv)).append("</span></div>");
        String first = null;
        for (Trouble.Item i : items) {
            if (!i.problem) continue;
            if (first == null) first = Trouble.title(c, i);
            card(b, c, i);
        }
        if (problems < items.size()) {
            b.append("<h2>Also noted, not problems</h2>");
            for (Trouble.Item i : items) if (!i.problem) card(b, c, i);
        }
        String issue = "https://github.com/cookedzera/aura-tv/issues/new";
        if (first != null) issue += "?title=" + android.net.Uri.encode(first + " (Aura " + Updater.installed(c) + ")");
        String text = esc(Trouble.report(c, items));
        b.append("<h2>The whole report</h2>");
        return page("Problem report", "What went wrong lately on this TV, and what TV it is. Nothing is sent by itself: copy it into a GitHub issue or a message to the developer.",
                b + "<textarea id=\"r\" readonly style=\"width:100%;height:30vh;box-sizing:border-box;padding:14px;border-radius:18px;"
                        + "border:1px solid rgba(255,255,255,.18);background:rgba(255,255,255,.06);color:#fff;font:12px/1.45 ui-monospace,Menlo,monospace\">"
                        + text + "</textarea>"
                        + "<button class=\"b\" id=\"c\" style=\"border:0\">Copy</button>"
                        + "<a class=\"b ghost\" href=\"report.txt\" download=\"aura-report.txt\">Save as a file</a>"
                        + "<a class=\"b ghost\" href=\"" + issue + "\" target=\"_blank\" rel=\"noopener\">Open a GitHub issue</a>",
                "c.onclick=()=>{r.focus();r.select();r.setSelectionRange(0,r.value.length);let ok=false;try{ok=document.execCommand('copy')}catch(e){}"
                        + "s.textContent=ok?'Copied. Paste it into the issue or message.':'Select the text and copy it.'}");
    }

    static byte[] page(String title, String lede, String buttons, String script) {
        return ("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><meta name=\"theme-color\" content=\"#070a12\">"
                + "<title>Aura</title><style>"
                + "body{margin:0;min-height:100vh;padding:32px 18px;box-sizing:border-box;background:radial-gradient(120% 60% at 80% -10%,rgba(255,166,92,.22),transparent 60%),#070a12;"
                + "color:#fff;font:16px/1.45 -apple-system,BlinkMacSystemFont,Inter,'Segoe UI',Roboto,system-ui,sans-serif}"
                + "main{max-width:520px;margin:0 auto}small{color:rgba(255,255,255,.62);font-weight:700;letter-spacing:.28em;text-transform:uppercase;font-size:12px}"
                + "h1{font-size:36px;line-height:1.05;letter-spacing:-.03em;margin:16px 0 10px}p{color:rgba(255,255,255,.62);margin:0 0 22px}"
                + ".b{display:block;box-sizing:border-box;text-align:center;margin-top:12px;width:100%;padding:18px;border-radius:22px;font-weight:750;font-size:17px;"
                + "color:#1b0f05;text-decoration:none;background:linear-gradient(135deg,#ffc27a,#ff8c5a);cursor:pointer}"
                + ".ghost{color:#fff;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.18)}#s{margin-top:18px;min-height:1.4em;color:rgba(255,255,255,.75)}"
                + "</style></head><body><main><small>Aura</small><h1>" + title + "</h1><p>" + lede + "</p>" + buttons
                + "<div id=\"s\"></div></main><script>" + script + "</script></body></html>").getBytes(StandardCharsets.UTF_8);
    }

    /** The key page asks for an Unsplash key rather than a TMDB one (Settings → Wallpaper sources). */
    boolean unsplashKey;

    /** The key page asks for a fanart.tv personal key (Settings → Wallpaper sources, beside Movies & Anime). */
    boolean fanartKey;

    /** The phone's page for a TMDB key: paste it (copied from TMDB's own settings page), send it to the TV. */
    private static final String KEY_PAGE = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><meta name=\"theme-color\" content=\"#070a12\">"
            + "<title>Aura · TMDB key</title><style>"
            + "body{margin:0;min-height:100vh;padding:32px 18px;box-sizing:border-box;background:radial-gradient(120% 60% at 80% -10%,rgba(255,166,92,.22),transparent 60%),#070a12;"
            + "color:#fff;font:16px/1.45 -apple-system,BlinkMacSystemFont,Inter,'Segoe UI',Roboto,system-ui,sans-serif}"
            + "main{max-width:520px;margin:0 auto}small{color:rgba(255,255,255,.62);font-weight:700;letter-spacing:.28em;text-transform:uppercase;font-size:12px}"
            + "h1{font-size:36px;line-height:1.05;letter-spacing:-.03em;margin:16px 0 10px}p{color:rgba(255,255,255,.62);margin:0 0 20px}a{color:#ffc27a}"
            + "textarea{width:100%;box-sizing:border-box;min-height:110px;padding:14px 16px;border-radius:18px;border:1px solid rgba(255,255,255,.18);"
            + "background:rgba(255,255,255,.07);color:#fff;font:15px/1.4 ui-monospace,Menlo,Consolas,monospace;word-break:break-all;resize:vertical}"
            + "button{margin-top:14px;width:100%;padding:18px;border:0;border-radius:22px;font-weight:750;font-size:17px;color:#1b0f05;"
            + "background:linear-gradient(135deg,#ffc27a,#ff8c5a)}#s{margin-top:16px;min-height:1.4em;color:rgba(255,255,255,.75)}</style></head>"
            + "<body><main><small>Aura</small><h1>Your TMDB key</h1>"
            + "<p>On <a href=\"https://www.themoviedb.org/settings/api\" target=\"_blank\" rel=\"noopener\">themoviedb.org → Settings → API</a> "
            + "(a free account), copy the <b>API Key</b> or the <b>API Read Access Token</b> and paste it here.</p>"
            + "<textarea id=\"k\" autocomplete=\"off\" autocapitalize=\"off\" spellcheck=\"false\" placeholder=\"Paste your key\"></textarea>"
            + "<button id=\"b\">Send to the TV</button><div id=\"s\"></div></main><script>"
            + "b.onclick=async()=>{const v=k.value.trim();if(!v){s.textContent='Paste the key first.';return}"
            + "s.textContent='Sending…';try{const r=await fetch(location.pathname,{method:'POST',headers:{'X-Aura':'1'},body:v});"
            + "s.textContent=r.ok?'Sent. The TV checks it now: look at the screen.':'The TV did not take it. Try again.'}"
            + "catch(e){s.textContent='Could not reach the TV. Same Wi-Fi?'}}</script></body></html>";

    private void upload(Socket s, InputStream in, Map<String, String> head, Map<String, String> args)
            throws IOException, JSONException {
        long len;
        try {
            len = Long.parseLong(head.containsKey("content-length") ? head.get("content-length") : "-1");
        } catch (NumberFormatException e) {
            len = -1;
        }
        String name = args.containsKey("name") ? args.get("name") : "";
        int index = number(args.get("i")), count = Math.max(1, number(args.get("n")));
        if (name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
            apk(s, in, len, name, index, count);
            return;
        }
        if (len <= 0 || len > Mine.MAX_BYTES) {
            fail(s, name, 413, len <= 0 ? app.getString(R.string.nothing_arrived) : app.getString(R.string.too_big_for_the_tv));
            return;
        }
        File part = Mine.part(app);
        final long total = len;
        try (OutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[64 * 1024];
            long done = 0, shown = 0;
            while (done < len) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, len - done));
                if (n < 0) throw new IOException("cut short");
                out.write(buf, 0, n);
                done += n;
                long now = SystemClock.uptimeMillis();
                if (now - shown > 120 || done == len) {
                    shown = now;
                    final long d = done;
                    main.post(() -> listener.onProgress(name, d, total, index, count));
                }
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            main.post(() -> listener.onFailed(name, app.getString(R.string.the_upload_stopped_part_way)));
            throw e;
        }
        try {
            JSONObject e = Mine.add(app, part, name, args.containsKey("title") ? args.get("title") : "");
            boolean blackCleared = Prefs.on(app, Prefs.BLACK);
            if (blackCleared) Prefs.set(app, Prefs.BLACK, false);
            main.post(() -> {
                if (blackCleared) listener.onScreensaverChanged(false, true);
                listener.onAdded(e, index, count);
            });
            send(s, 200, "application/json", new JSONObject().put("ok", true).put("id", e.optString("id"))
                    .put("title", e.optString("place")).put("blackCleared", blackCleared).toString().getBytes(StandardCharsets.UTF_8));
        } catch (Mine.Full e) {
            // the page stops its queue on this, rather than sending on and on into a full TV
            fail(s, name, 409, e.getMessage());
        } catch (Mine.Unsupported e) {
            fail(s, name, 415, e.getMessage());
        } catch (OutOfMemoryError e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            fail(s, name, 413, app.getString(R.string.too_big_for_the_tv));
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            boolean mem = e.getCause() instanceof OutOfMemoryError || "not enough memory".equals(e.getMessage());
            fail(s, name, mem ? 413 : 500, mem ? app.getString(R.string.too_big_for_the_tv) : app.getString(R.string.the_upload_stopped_part_way));
        }
    }

    /**
     * An app sent from the phone streams straight into Android's installer, which then asks on
     * the TV whether to install it. Nothing installs without that confirmation.
     */
    private void apk(Socket s, InputStream in, long len, String name, int index, int count) throws IOException, JSONException {
        if (len <= 0 || len > MAX_APK) {
            fail(s, name, 413, len <= 0 ? app.getString(R.string.nothing_arrived) : app.getString(R.string.too_big_500_mb_at));
            return;
        }
        if (!Updater.allowed(app)) {
            fail(s, name, 403, app.getString(R.string.the_tv_doesnt_let_aura));
            return;
        }
        final long[] shown = {0};
        try {
            Updater.stream(app, new Body(in, len), len, null, (done, total) -> {
                long now = SystemClock.uptimeMillis();
                if (now - shown[0] > 120 || done == total) {
                    shown[0] = now;
                    main.post(() -> listener.onProgress(name, done, total, index, count));
                }
            });
        } catch (IOException e) {
            main.post(() -> listener.onFailed(name, app.getString(R.string.the_upload_stopped_part_way)));
            throw e;
        }
        main.post(() -> listener.onApk(name));
        send(s, 200, "application/json", new JSONObject().put("ok", true).put("apk", true).put("title", name)
                .toString().getBytes(StandardCharsets.UTF_8));
    }

    private void fail(Socket s, String name, int code, String why) throws IOException, JSONException {
        main.post(() -> listener.onFailed(name, why));
        send(s, code, "application/json", new JSONObject().put("ok", false).put("error", why).toString()
                .getBytes(StandardCharsets.UTF_8));
    }

    /** A request that could be someone trying codes, rather than a browser fetching its icons. */
    private static boolean guess(String method, String target) {
        return (method.equals("GET") || method.equals("POST") || method.equals("HEAD")) && target.startsWith("/")
                && !target.matches("/(favicon\\.ico|apple-touch-icon[-a-z0-9]*\\.png|robots\\.txt|\\.well-known/.*)");
    }

    private byte[] expired() {
        return ("<!doctype html><meta name=viewport content='width=device-width'><body style='background:#05070c;"
                + "color:#fff;font:16px -apple-system,system-ui,sans-serif;display:grid;place-items:center;height:90vh;"
                + "text-align:center;padding:24px'><div><b style='font-size:22px'>This code has expired</b><p style='opacity:.6'>"
                + "On the TV, open Settings, then From your phone, and scan the new code.</p></div>")
                .getBytes(StandardCharsets.UTF_8);
    }

    // ---- plumbing ----------------------------------------------------------------------------

    /**
     * The TV's address on the local network: that of the Wi-Fi or Ethernet network Android is
     * using. Picking by the connection's name alone ("wlan", "eth") missed TVs that name theirs
     * otherwise, and the address of a side connection (Wi-Fi Direct, a VPN, USB) went into the
     * code instead: a phone scanning it couldn't reach the TV.
     */
    static String address(Context c) {
        android.net.ConnectivityManager cm = c != null ? Compat.svc(c, android.net.ConnectivityManager.class) : null;
        if (cm != null) {
            try {
                // a VPN's network is the active one while it's up: the Wi-Fi or Ethernet under it is wanted
                android.net.Network active = android.os.Build.VERSION.SDK_INT >= 23 ? cm.getActiveNetwork() : null;
                String first = null;
                for (android.net.Network n : cm.getAllNetworks()) {
                    android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                    if (caps == null || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
                            || !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                            && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
                    String ip = ipv4(cm.getLinkProperties(n));
                    if (ip == null) continue;
                    if (n.equals(active)) return ip;
                    if (first == null) first = ip;
                }
                if (first != null) return first;
            } catch (RuntimeException ignored) {
                // Android wouldn't say: the connections are looked at one by one, as before
            }
        }
        return byName();
    }

    private static String ipv4(android.net.LinkProperties lp) {
        if (lp == null) return null;
        for (android.net.LinkAddress la : lp.getLinkAddresses()) {
            InetAddress a = la.getAddress();
            if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) return a.getHostAddress();
        }
        return null;
    }

    /** The first address on a connection named like Wi-Fi or Ethernet, else any on the local network. */
    private static String byName() {
        String any = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    String n = ni.getName();
                    if (n.startsWith("wlan") || n.startsWith("eth")) return a.getHostAddress();
                    if (any == null) any = a.getHostAddress();
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return any;
    }

    /**
     * A connection's reads: each waits at most {@code idle} ms, and none goes on past {@code deadline}
     * (uptime), however slowly the bytes keep coming.
     */
    private static final class Timed extends java.io.FilterInputStream {
        private final Socket socket;
        int idle;
        long deadline;

        Timed(Socket socket, int idle, long deadline) throws IOException {
            super(socket.getInputStream());
            this.socket = socket;
            this.idle = idle;
            this.deadline = deadline;
        }

        private void arm() throws IOException {
            long left = deadline - SystemClock.uptimeMillis();
            if (left <= 0) throw new java.net.SocketTimeoutException("request took too long");
            socket.setSoTimeout((int) Math.min(idle, left));
        }

        @Override
        public int read() throws IOException {
            arm();
            return super.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            arm();
            return super.read(b, off, len);
        }
    }

    /**
     * A request's body and nothing past it: the phone keeps the connection open for the answer,
     * so a reader looking for the end of the stream would otherwise wait out the idle limit.
     */
    private static final class Body extends java.io.FilterInputStream {
        private long left;

        Body(InputStream in, long len) {
            super(in);
            left = len;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) return -1;
            int b = super.read();
            if (b >= 0) left--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = super.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c = in.read();
        if (c == -1) throw new java.io.EOFException();
        while (c != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("header too long");
            c = in.read();
        }
        return b.toString("ISO-8859-1");
    }

    private static Map<String, String> args(String query) {
        Map<String, String> m = new HashMap<>();
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            if (eq <= 0) continue;
            try {
                m.put(kv.substring(0, eq), URLDecoder.decode(kv.substring(eq + 1), "UTF-8"));
            } catch (IOException | IllegalArgumentException ignored) {
            }
        }
        return m;
    }

    private static int number(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = app.getAssets().open(name)) {
            return readAll(in);
        }
    }

    private static byte[] read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void send(Socket s, int code, String type, byte[] body) throws IOException {
        send(s, code, type, body, "");
    }

    private static void send(Socket s, int code, String type, byte[] body, String extra) throws IOException {
        String reason = code == 200 ? "OK" : code == 302 ? "Found" : code == 400 ? "Bad Request"
                : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : code == 405 ? "Method Not Allowed"
                : code == 409 ? "Conflict" : code == 413 ? "Payload Too Large" : code == 415 ? "Unsupported Media Type" : "Error";
        String h = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n" + extra + "\r\n";
        OutputStream o = s.getOutputStream();
        o.write(h.getBytes(StandardCharsets.ISO_8859_1));
        o.write(body);
        o.flush();
    }

    private static void close(java.io.Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException ignored) {
        }
    }
}

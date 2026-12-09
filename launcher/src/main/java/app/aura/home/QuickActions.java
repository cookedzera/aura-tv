package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.MalformedURLException;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.SocketException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Smart Control Center quick actions: Wake-on-LAN magic packets, local-LAN-only webhooks,
 * pinned HDMI/passthrough inputs, and one-tap Game Mode (which snapshots and restores heavy
 * background visual effects).
 */
final class QuickActions {
    static final String KIND_WOL = "wol", KIND_WEBHOOK = "webhook", KIND_INPUT = "input", KIND_GAME = "gamemode";
    static final int MAX_ACTIONS = 8;

    private static final String KEY_ACTIONS = "quick_actions";
    private static final String KEY_GAME_MODE = "game_mode";
    private static final String KEY_GM_PREV_PERF = "gm_prev_perf";
    private static final String KEY_GM_PREV_PARALLAX = "gm_prev_parallax";
    private static final String KEY_GM_PREV_FLYOVERS = "gm_prev_flyovers";
    private static final String KEY_GM_PREV_SCENES = "gm_prev_scenes";
    /** Whose settings the three above were taken from: they go back to that profile, whoever is in use. */
    private static final String KEY_GM_PROFILE = "gm_profile";
    private static final int WEBHOOK_TIMEOUT_MS = 4000;

    private static long lastId;

    static final class Action {
        final String id, name, kind, target, detail;

        Action(String id, String name, String kind, String target, String detail) {
            this.id = id != null ? id : "";
            this.name = name != null ? name : "";
            this.kind = kind != null ? kind : "";
            this.target = target != null ? target : "";
            this.detail = detail != null ? detail : "";
        }
    }

    interface Callback {
        void onResult(boolean ok, String message);
    }

    private QuickActions() { }

    // ---- persistence -------------------------------------------------------------------------

    static synchronized List<Action> all(Context c) {
        List<Action> out = new ArrayList<>();
        String raw = Prefs.device(c).getString(KEY_ACTIONS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && out.size() < MAX_ACTIONS; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = trim(o.optString("id", ""));
                String name = trim(o.optString("name", ""));
                String kind = trim(o.optString("kind", ""));
                String target = trim(o.optString("target", ""));
                String detail = trim(o.optString("detail", ""));
                if (id.isEmpty() || name.isEmpty() || !validKind(kind)) continue;
                out.add(new Action(id, name, kind, target, detail));
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    static synchronized void save(Context c, List<Action> actions) {
        JSONArray arr = new JSONArray();
        if (actions != null) {
            int limit = Math.min(actions.size(), MAX_ACTIONS);
            for (int i = 0; i < limit; i++) {
                Action a = actions.get(i);
                if (a == null) continue;
                try {
                    arr.put(toJsonObject(a));
                } catch (JSONException ignored) {
                }
            }
        }
        Prefs.device(c).edit().putString(KEY_ACTIONS, arr.toString()).apply();
    }

    static synchronized Action add(Context c, String name, String kind, String target, String detail) {
        String n = trim(name);
        String k = trim(kind);
        String t = trim(target);
        String d = trim(detail);
        if (!validActionFields(n, k, t)) return null;
        List<Action> list = all(c);
        if (list.size() >= MAX_ACTIONS) return null;
        Action a = new Action(nextId(list), n, k, t, d);
        list.add(a);
        save(c, list);
        return a;
    }

    static synchronized boolean remove(Context c, String id) {
        String key = trim(id);
        if (key.isEmpty()) return false;
        List<Action> list = all(c);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (key.equals(list.get(i).id)) {
                list.remove(i);
                removed = true;
            }
        }
        if (removed) save(c, list);
        return removed;
    }

    static synchronized Action find(Context c, String id) {
        String key = trim(id);
        if (key.isEmpty()) return null;
        for (Action a : all(c)) {
            if (key.equals(a.id)) return a;
        }
        return null;
    }

    static synchronized JSONArray exportJson(Context c) {
        JSONArray arr = new JSONArray();
        for (Action a : all(c)) {
            try {
                arr.put(toJsonObject(a));
            } catch (JSONException ignored) {
            }
        }
        return arr;
    }

    static synchronized boolean importJson(Context c, JSONArray arr) {
        if (arr == null) return false;
        List<Action> out = new ArrayList<>();
        for (int i = 0; i < arr.length() && out.size() < MAX_ACTIONS; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = trim(o.optString("id", ""));
            String name = trim(o.optString("name", ""));
            String kind = trim(o.optString("kind", ""));
            String target = trim(o.optString("target", ""));
            String detail = trim(o.optString("detail", ""));
            if (!validActionFields(name, kind, target)) continue;
            if (id.isEmpty() || containsId(out, id)) id = nextId(out);
            out.add(new Action(id, name, kind, target, detail));
        }
        if (arr.length() > 0 && out.isEmpty()) return false;
        save(c, out);
        return true;
    }

    private static JSONObject toJsonObject(Action a) throws JSONException {
        return new JSONObject()
                .put("id", a.id)
                .put("name", a.name)
                .put("kind", a.kind)
                .put("target", a.target)
                .put("detail", a.detail);
    }

    private static boolean validKind(String kind) {
        return KIND_WOL.equals(kind) || KIND_WEBHOOK.equals(kind)
                || KIND_INPUT.equals(kind) || KIND_GAME.equals(kind);
    }

    private static boolean validActionFields(String name, String kind, String target) {
        if (name.isEmpty() || !validKind(kind)) return false;
        if (KIND_WOL.equals(kind)) return validMac(target);
        if (KIND_WEBHOOK.equals(kind)) return validWebhookUrl(target);
        if (KIND_INPUT.equals(kind)) return !target.isEmpty();
        return true;
    }

    private static boolean validWebhookUrl(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        try {
            URL u = new URL(raw);
            String proto = u.getProtocol();
            if (!"http".equalsIgnoreCase(proto) && !"https".equalsIgnoreCase(proto)) return false;
            String host = u.getHost();
            return host != null && !host.trim().isEmpty();
        } catch (MalformedURLException e) {
            return false;
        }
    }

    private static boolean containsId(List<Action> list, String id) {
        for (Action a : list) {
            if (id.equals(a.id)) return true;
        }
        return false;
    }

    private static String nextId(List<Action> existing) {
        long n = Math.max(System.currentTimeMillis(), lastId + 1);
        String id;
        while (true) {
            id = Long.toString(n, 36);
            if (!containsId(existing, id)) break;
            n++;
        }
        lastId = n;
        return id;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    // ---- Wake-on-LAN -------------------------------------------------------------------------

    static boolean validMac(String mac) {
        return parseMac(mac) != null;
    }

    static byte[] buildMagicPacket(String mac) {
        byte[] bytes = parseMac(mac);
        if (bytes == null) throw new IllegalArgumentException("Invalid MAC address");
        byte[] packet = new byte[102];
        Arrays.fill(packet, 0, 6, (byte) 0xFF);
        for (int i = 0; i < 16; i++) {
            System.arraycopy(bytes, 0, packet, 6 + i * 6, 6);
        }
        return packet;
    }

    private static byte[] parseMac(String mac) {
        if (mac == null) return null;
        String s = mac.trim();
        int len = s.length();
        byte[] out = new byte[6];
        if (len == 12) {
            for (int i = 0; i < 6; i++) {
                int hi = hex(s.charAt(i * 2));
                int lo = hex(s.charAt(i * 2 + 1));
                if (hi < 0 || lo < 0) return null;
                out[i] = (byte) ((hi << 4) | lo);
            }
            return out;
        }
        if (len == 17) {
            char sep = s.charAt(2);
            if (sep != ':' && sep != '-') return null;
            for (int i = 0; i < 6; i++) {
                int pos = i * 3;
                if (i > 0 && s.charAt(pos - 1) != sep) return null;
                int hi = hex(s.charAt(pos));
                int lo = hex(s.charAt(pos + 1));
                if (hi < 0 || lo < 0) return null;
                out[i] = (byte) ((hi << 4) | lo);
            }
            return out;
        }
        return null;
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    /** Off the main thread: sends a Wake-on-LAN magic packet over UDP to ports 9 and 7. */
    static boolean sendWol(String mac, String broadcastOverride) {
        byte[] packet;
        try {
            packet = buildMagicPacket(mac);
        } catch (IllegalArgumentException e) {
            return false;
        }
        Set<InetAddress> targets = new LinkedHashSet<>();
        InetAddress override = parseIpv4(broadcastOverride);
        if (override != null) {
            targets.add(override);
        } else {
            try {
                Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
                if (nics != null) {
                    while (nics.hasMoreElements()) {
                        NetworkInterface nif = nics.nextElement();
                        try {
                            if (!nif.isUp() || nif.isLoopback()) continue;
                            for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                                InetAddress bc = ia.getBroadcast();
                                if (bc instanceof Inet4Address) targets.add(bc);
                            }
                        } catch (SocketException | RuntimeException ignored) {
                        }
                    }
                }
            } catch (SocketException | RuntimeException ignored) {
            }
            try {
                targets.add(InetAddress.getByAddress(new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255}));
            } catch (UnknownHostException ignored) {
            }
        }
        if (targets.isEmpty()) return false;
        boolean sent = false;
        int[] ports = {9, 7};
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setBroadcast(true);
            for (InetAddress addr : targets) {
                for (int port : ports) {
                    try {
                        sock.send(new DatagramPacket(packet, packet.length, addr, port));
                        sent = true;
                    } catch (IOException | SecurityException ignored) {
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
        return sent;
    }

    private static InetAddress parseIpv4(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] b = new byte[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            int val = 0;
            for (int j = 0; j < p.length(); j++) {
                char ch = p.charAt(j);
                if (ch < '0' || ch > '9') return null;
                val = val * 10 + (ch - '0');
            }
            if (val > 255) return null;
            b[i] = (byte) val;
        }
        try {
            return InetAddress.getByAddress(b);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    // ---- local webhooks ----------------------------------------------------------------------

    /**
     * Off the main thread: invokes an HTTP or HTTPS webhook strictly on the home network
     * ({@link LanRelay#home(InetAddress)}). Plain HTTP is routed through {@link LanRelay} so
     * Android's network security policy allows it without opening cleartext to the internet.
     */
    static boolean callLocalWebhook(String rawUrl, String method) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        HttpURLConnection con = null;
        LanRelay relay = null;
        try {
            URL u = new URL(rawUrl.trim());
            String proto = u.getProtocol();
            if (!"http".equalsIgnoreCase(proto) && !"https".equalsIgnoreCase(proto)) return false;
            String host = u.getHost();
            if (host == null || host.isEmpty()) return false;
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs == null || addrs.length == 0) return false;
            for (InetAddress addr : addrs) {
                if (!LanRelay.home(addr)) return false;
            }
            String verb = method != null && "GET".equalsIgnoreCase(method.trim()) ? "GET" : "POST";
            URL targetUrl;
            if ("http".equalsIgnoreCase(proto)) {
                relay = new LanRelay(u, addrs[0]);
                targetUrl = new URL(relay.url());
            } else {
                targetUrl = u;
            }
            con = (HttpURLConnection) targetUrl.openConnection(Proxy.NO_PROXY);
            con.setRequestMethod(verb);
            con.setConnectTimeout(WEBHOOK_TIMEOUT_MS);
            con.setReadTimeout(WEBHOOK_TIMEOUT_MS);
            con.setInstanceFollowRedirects(false);
            con.setUseCaches(false);
            con.setRequestProperty("Connection", "close");
            if ("POST".equals(verb)) {
                con.setDoOutput(true);
                con.setFixedLengthStreamingMode(0);
                try (OutputStream out = con.getOutputStream()) {
                    out.flush();
                }
            }
            int code = con.getResponseCode();
            return code >= 200 && code < 400;
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            if (con != null) con.disconnect();
            if (relay != null) relay.close();
        }
    }

    // ---- Game Mode ---------------------------------------------------------------------------

    static synchronized boolean gameModeOn(Context c) {
        return Prefs.device(c).getBoolean(KEY_GAME_MODE, false);
    }

    static synchronized boolean toggleGameMode(Context c) {
        boolean next = !gameModeOn(c);
        setGameMode(c, next);
        return next;
    }

    static synchronized void setGameMode(Context c, boolean on) {
        SharedPreferences dev = Prefs.device(c);
        boolean was = dev.getBoolean(KEY_GAME_MODE, false);
        if (on == was) return;
        if (on) {
            String prevPerf = Perf.mode(c);
            boolean prevParallax = Prefs.on(c, Prefs.PARALLAX);
            boolean prevFlyovers = Prefs.on(c, Prefs.FLYOVERS);
            boolean prevScenes = Prefs.on(c, Prefs.SCENES);
            dev.edit()
                    .putString(KEY_GM_PREV_PERF, prevPerf)
                    .putBoolean(KEY_GM_PREV_PARALLAX, prevParallax)
                    .putBoolean(KEY_GM_PREV_FLYOVERS, prevFlyovers)
                    .putBoolean(KEY_GM_PREV_SCENES, prevScenes)
                    .putString(KEY_GM_PROFILE, Profiles.current(c))
                    .putString(Perf.KEY, "on")
                    .putBoolean(KEY_GAME_MODE, true)
                    .apply();
            Prefs.set(c, Prefs.PARALLAX, false);
            Prefs.set(c, Prefs.FLYOVERS, false);
            Prefs.set(c, Prefs.SCENES, false);
        } else {
            String prevPerf = dev.getString(KEY_GM_PREV_PERF, "auto");
            if (!Arrays.asList(Perf.MODES).contains(prevPerf)) prevPerf = "auto";
            boolean prevParallax = dev.getBoolean(KEY_GM_PREV_PARALLAX, true);
            boolean prevFlyovers = dev.getBoolean(KEY_GM_PREV_FLYOVERS, false);
            boolean prevScenes = dev.getBoolean(KEY_GM_PREV_SCENES, false);
            String owner = dev.getString(KEY_GM_PROFILE, Profiles.current(c));
            dev.edit()
                    .putString(Perf.KEY, prevPerf)
                    .putBoolean(KEY_GAME_MODE, false)
                    .remove(KEY_GM_PROFILE)
                    .apply();
            // Game Mode turned off in another profile mustn't hand this one's settings to it; a
            // profile deleted since has nothing to get back
            if (Profiles.exists(c, owner)) {
                Prefs.of(c, owner).edit()
                        .putBoolean(Prefs.PARALLAX, prevParallax)
                        .putBoolean(Prefs.FLYOVERS, prevFlyovers)
                        .putBoolean(Prefs.SCENES, prevScenes)
                        .apply();
            }
        }
    }

    // ---- execution ---------------------------------------------------------------------------

    static void trigger(Context c, Action a, Callback cb) {
        if (c == null || a == null) {
            if (cb != null) cb.onResult(false, "");
            return;
        }
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (KIND_WOL.equals(a.kind)) {
            new SafeThread(() -> {
                final boolean ok = sendWol(a.target, a.detail);
                if (cb != null) {
                    final String msg = ok ? app.getString(R.string.wol_sent, a.name) : app.getString(R.string.wol_failed);
                    new Handler(Looper.getMainLooper()).post(() -> cb.onResult(ok, msg));
                }
            }, "wol", cb != null ? () -> cb.onResult(false, app.getString(R.string.wol_failed)) : null).start();
        } else if (KIND_WEBHOOK.equals(a.kind)) {
            new SafeThread(() -> {
                final boolean ok = callLocalWebhook(a.target, a.detail);
                if (cb != null) {
                    final String msg = app.getString(ok ? R.string.webhook_sent : R.string.webhook_failed, a.name);
                    new Handler(Looper.getMainLooper()).post(() -> cb.onResult(ok, msg));
                }
            }, "webhook", cb != null ? () -> cb.onResult(false, app.getString(R.string.webhook_failed, a.name)) : null).start();
        } else if (KIND_GAME.equals(a.kind)) {
            boolean on = toggleGameMode(c);
            if (cb != null) cb.onResult(true, c.getString(on ? R.string.game_mode_on : R.string.game_mode_off));
        } else if (KIND_INPUT.equals(a.kind)) {
            boolean ok = false;
            if (!a.target.isEmpty()) {
                try {
                    Intent i = ControlCenter.resolveInputIntent(c, a.target);
                    if (i != null) {
                        c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        ok = true;
                    }
                } catch (RuntimeException ignored) {
                }
            }
            if (cb != null) cb.onResult(ok, a.name);
        } else if (cb != null) {
            cb.onResult(false, a.name);
        }
    }
}

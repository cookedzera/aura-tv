package app.aura.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight loopback JSON-RPC 2.0 client for stock Kodi (127.0.0.1:9090).
 *
 * Kodi binds its local TCP JSON-RPC server on loopback by default ({@code services.esenabled=true},
 * {@code services.esallinterfaces=false}) with zero user setup and zero LAN exposure. Aura calls
 * this strictly off the main thread and only while Kodi is playing and Quick Controls are open.
 */
final class KodiRpc {
    static final String DEFAULT_HOST = "127.0.0.1";
    static final int DEFAULT_PORT = 9090;
    private static final int CONNECT_TIMEOUT_MS = 80;
    private static final int READ_TIMEOUT_MS = 280;
    private static final int MAX_BYTES = 64 * 1024;

    static volatile String host = DEFAULT_HOST;
    static volatile int port = DEFAULT_PORT;

    static final class Track {
        final int index;
        final String language;
        final String name;

        Track(int index, String language, String name) {
            this.index = index;
            this.language = language != null ? language : "";
            this.name = name != null ? name : "";
        }

        String shortCode() {
            String src = !language.isEmpty() ? language : name;
            if (src.isEmpty()) return "#" + (index + 1);
            String clean = src.trim();
            return clean.length() <= 3 ? clean.toUpperCase(Locale.ROOT)
                    : clean.substring(0, 3).toUpperCase(Locale.ROOT);
        }

        String label() {
            if (!name.isEmpty() && !language.isEmpty() && !name.equalsIgnoreCase(language)) {
                return name + " (" + language + ")";
            }
            if (!name.isEmpty()) return name;
            if (!language.isEmpty()) return language.toUpperCase(Locale.ROOT);
            return "Track " + (index + 1);
        }
    }

    static final class State {
        final int playerId;
        final String showTitle;
        final int season;
        final int episode;
        final String title;
        final boolean live;
        final List<Track> subtitles;
        final boolean subtitleEnabled;
        final int currentSubtitle;
        final List<Track> audioStreams;
        final int currentAudio;

        State(int playerId, String showTitle, int season, int episode, String title, boolean live,
              List<Track> subtitles, boolean subtitleEnabled, int currentSubtitle,
              List<Track> audioStreams, int currentAudio) {
            this.playerId = playerId;
            this.showTitle = showTitle != null ? showTitle : "";
            this.season = season;
            this.episode = episode;
            this.title = title != null ? title : "";
            this.live = live;
            this.subtitles = subtitles != null ? subtitles : Collections.emptyList();
            this.subtitleEnabled = subtitleEnabled;
            this.currentSubtitle = currentSubtitle;
            this.audioStreams = audioStreams != null ? audioStreams : Collections.emptyList();
            this.currentAudio = currentAudio;
        }

        String displayTitle() {
            if (!showTitle.isEmpty() && season > 0 && episode > 0) {
                return showTitle + " · S" + pad2(season) + " E" + pad2(episode);
            }
            if (!showTitle.isEmpty() && !title.isEmpty() && !showTitle.equalsIgnoreCase(title)) {
                return showTitle + " · " + title;
            }
            return title;
        }

        String subtitleBadge() {
            if (!subtitleEnabled || subtitles.isEmpty()) return "CC";
            Track t = findByIndex(subtitles, currentSubtitle);
            return t != null ? t.shortCode() : "CC";
        }

        String subtitleSummary() {
            if (!subtitleEnabled) return "Off";
            Track t = findByIndex(subtitles, currentSubtitle);
            return t != null ? t.label() : "On";
        }

        String audioBadge() {
            Track t = findByIndex(audioStreams, currentAudio);
            return t != null ? t.shortCode() : "AUD";
        }

        String audioSummary() {
            Track t = findByIndex(audioStreams, currentAudio);
            return t != null ? t.label() : "";
        }

        private static Track findByIndex(List<Track> list, int idx) {
            for (Track t : list) if (t.index == idx) return t;
            return list.isEmpty() ? null : list.get(0);
        }

        private static String pad2(int n) {
            return n < 10 ? "0" + n : String.valueOf(n);
        }
    }

    private KodiRpc() { }

    /** Queries Kodi's active video player over loopback TCP JSON-RPC; returns null if unreachable or idle. */
    static State query() {
        return query(host, port);
    }

    static State query(String targetHost, int targetPort) {
        try (Socket s = connect(targetHost, targetPort)) {
            JSONObject activeResp = call(s, 1, "Player.GetActivePlayers", null);
            if (activeResp == null) return null;
            JSONArray players = activeResp.optJSONArray("result");
            if (players == null || players.length() == 0) return null;
            int playerId = -1;
            for (int i = 0; i < players.length(); i++) {
                JSONObject p = players.optJSONObject(i);
                if (p == null) continue;
                if ("video".equals(p.optString("type"))) {
                    playerId = p.optInt("playerid", -1);
                    break;
                }
            }
            if (playerId < 0) return null;

            JSONObject propParams = new JSONObject()
                    .put("playerid", playerId)
                    .put("properties", new JSONArray()
                            .put("audiostreams").put("currentaudiostream")
                            .put("subtitles").put("subtitleenabled").put("currentsubtitle")
                            .put("live"));
            JSONObject propsResp = call(s, 2, "Player.GetProperties", propParams);
            JSONObject props = propsResp != null ? propsResp.optJSONObject("result") : null;
            if (props == null) return null;

            JSONObject itemParams = new JSONObject()
                    .put("playerid", playerId)
                    .put("properties", new JSONArray().put("showtitle").put("season").put("episode").put("title"));
            JSONObject itemResp = call(s, 3, "Player.GetItem", itemParams);
            JSONObject item = itemResp != null && itemResp.optJSONObject("result") != null
                    ? itemResp.optJSONObject("result").optJSONObject("item") : null;

            List<Track> subs = parseTracks(props.optJSONArray("subtitles"));
            boolean subEnabled = props.optBoolean("subtitleenabled", false);
            JSONObject curSubObj = props.optJSONObject("currentsubtitle");
            int curSub = curSubObj != null ? curSubObj.optInt("index", 0) : 0;

            List<Track> audios = parseTracks(props.optJSONArray("audiostreams"));
            JSONObject curAudObj = props.optJSONObject("currentaudiostream");
            int curAud = curAudObj != null ? curAudObj.optInt("index", 0) : 0;

            String showTitle = item != null ? item.optString("showtitle", "") : "";
            int season = item != null ? item.optInt("season", -1) : -1;
            int episode = item != null ? item.optInt("episode", -1) : -1;
            String title = item != null ? item.optString("title", "") : "";
            if (title.isEmpty() && item != null) title = item.optString("label", "");

            return new State(playerId, showTitle, season, episode, title,
                    props.optBoolean("live", false), subs, subEnabled, curSub, audios, curAud);
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        }
    }

    /** Cycles Kodi subtitles Off -> Track 0 -> ... -> Off; returns new updated state or null on error. */
    static State cycleSubtitle(State cur) {
        return cycleSubtitle(host, port, cur);
    }

    static State cycleSubtitle(String targetHost, int targetPort, State cur) {
        if (cur == null || cur.subtitles.isEmpty()) return null;
        int nextPos = -1;
        boolean enable;
        if (!cur.subtitleEnabled) {
            nextPos = 0;
            enable = true;
        } else {
            int pos = indexPos(cur.subtitles, cur.currentSubtitle);
            if (pos + 1 < cur.subtitles.size()) {
                nextPos = pos + 1;
                enable = true;
            } else {
                enable = false;
            }
        }
        try (Socket s = connect(targetHost, targetPort)) {
            JSONObject params = new JSONObject().put("playerid", cur.playerId);
            if (enable) {
                int kodiIndex = cur.subtitles.get(nextPos).index;
                params.put("subtitle", kodiIndex).put("enable", true);
            } else {
                params.put("subtitle", "off").put("enable", false);
            }
            JSONObject resp = call(s, 10, "Player.SetSubtitle", params);
            if (resp == null || resp.has("error")) return null;
            int newIdx = enable ? cur.subtitles.get(nextPos).index : cur.currentSubtitle;
            return new State(cur.playerId, cur.showTitle, cur.season, cur.episode, cur.title, cur.live,
                    cur.subtitles, enable, newIdx, cur.audioStreams, cur.currentAudio);
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        }
    }

    /** Cycles Kodi audio streams to the next track; returns updated state or null on error. */
    static State cycleAudio(State cur) {
        return cycleAudio(host, port, cur);
    }

    static State cycleAudio(String targetHost, int targetPort, State cur) {
        if (cur == null || cur.audioStreams.size() < 2) return null;
        int pos = indexPos(cur.audioStreams, cur.currentAudio);
        int nextPos = (pos + 1) % cur.audioStreams.size();
        int kodiIndex = cur.audioStreams.get(nextPos).index;
        try (Socket s = connect(targetHost, targetPort)) {
            JSONObject params = new JSONObject()
                    .put("playerid", cur.playerId)
                    .put("stream", kodiIndex);
            JSONObject resp = call(s, 11, "Player.SetAudioStream", params);
            if (resp == null || resp.has("error")) return null;
            return new State(cur.playerId, cur.showTitle, cur.season, cur.episode, cur.title, cur.live,
                    cur.subtitles, cur.subtitleEnabled, cur.currentSubtitle, cur.audioStreams, kodiIndex);
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        }
    }

    private static int indexPos(List<Track> tracks, int kodiIndex) {
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).index == kodiIndex) return i;
        }
        return 0;
    }

    private static List<Track> parseTracks(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<Track> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            out.add(new Track(o.optInt("index", i), o.optString("language", ""), o.optString("name", "")));
        }
        return out;
    }

    private static Socket connect(String targetHost, int targetPort) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(targetHost, targetPort), CONNECT_TIMEOUT_MS);
        s.setSoTimeout(READ_TIMEOUT_MS);
        return s;
    }

    private static JSONObject call(Socket s, int id, String method, JSONObject params)
            throws IOException, JSONException {
        JSONObject req = new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("method", method);
        if (params != null) req.put("params", params);
        OutputStream out = s.getOutputStream();
        out.write(req.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
        // Kodi may broadcast unsolicited JSON-RPC notifications (no "id"); skip until our id arrives.
        InputStream in = s.getInputStream();
        for (int attempt = 0; attempt < 6; attempt++) {
            String raw = readJsonObject(in);
            if (raw == null) return null;
            JSONObject obj = new JSONObject(raw);
            if (obj.has("id") && obj.optInt("id", -1) == id) return obj;
        }
        return null;
    }

    /** Reads one balanced JSON object from a raw TCP stream without requiring a trailing newline. */
    static String readJsonObject(InputStream in) throws IOException {
        byte[] buf = new byte[4096];
        int len = 0;
        int depth = 0;
        boolean started = false;
        boolean inString = false;
        boolean escaped = false;
        while (len < MAX_BYTES) {
            int b = in.read();
            if (b < 0) break;
            if (!started) {
                if (b != '{') continue;
                started = true;
            }
            if (len == buf.length) {
                byte[] next = new byte[Math.min(MAX_BYTES, buf.length * 2)];
                System.arraycopy(buf, 0, next, 0, len);
                buf = next;
            }
            buf[len++] = (byte) b;
            if (inString) {
                if (escaped) escaped = false;
                else if (b == '\\') escaped = true;
                else if (b == '"') inString = false;
            } else {
                if (b == '"') inString = true;
                else if (b == '{') depth++;
                else if (b == '}' && --depth == 0) {
                    return new String(buf, 0, len, StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }
}

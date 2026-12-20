package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The episode after the one that's playing. The player says which one it is ("S21 E16 Power Tower");
 * TVmaze's free guide says what follows, when the player also names the show. The show is only
 * believed when the episode playing has the same name in the guide.
 */
final class NextUp {
    static final class Episode {
        final int season, number;
        final String show, name;
        /** False when the guide knows the show and has nothing after this episode yet. */
        boolean exists = true;
        int minutes;
        Bitmap art;
        private String picture;

        Episode(int season, int number, String show, String name) {
            this.season = season;
            this.number = number;
            this.show = show;
            this.name = name;
        }
    }

    interface Found {
        void next(Episode e);
    }

    private static final String API = "https://api.tvmaze.com/";
    private static final Pattern CODE = Pattern.compile(
            "(?:^|[\\s:|·•,(\\[-])(?:S|Season\\s*)(\\d{1,3})\\s*[:.,·•|-]?\\s*(?:E|Ep\\.?\\s*|Episode\\s*)(\\d{1,4})(?!\\d)", Pattern.CASE_INSENSITIVE);
    private static final String EDGES = "^[\\s:|·•,()\\[\\]–—-]+|[\\s:|·•,()\\[\\]–—-]+$";
    private static final ExecutorService IO = Compat.background("next-up", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Asked, and the guide had no sure answer. */
    private static final Episode NONE = new Episode(0, 0, null, null);
    /** The last few answers: opening the controls again asks nobody. */
    private static final Map<String, Episode> KNOWN = new LinkedHashMap<String, Episode>(8, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Episode> e) {
            return size() > 6;
        }
    };

    private NextUp() { }

    /** Which episode this is, from what the player says; null for a film, a song or a channel. */
    static Episode read(String title, String by, MediaMetadata md, String app) {
        if (title == null) return null;
        Matcher m = CODE.matcher(title);
        String show = null, name = title;
        int season, number;
        if (m.find()) {
            show = title.substring(0, m.start()).replaceAll(EDGES, "");
            name = title.substring(m.end()).replaceAll(EDGES, "");
            season = Integer.parseInt(m.group(1));
            number = Integer.parseInt(m.group(2));
        } else {
            // the code on the second line, and the show or the episode on the first
            if (by == null || !(m = CODE.matcher(by)).find()) return null;
            show = title;
            name = by.substring(m.end()).replaceAll(EDGES, "");
            season = Integer.parseInt(m.group(1));
            number = Integer.parseInt(m.group(2));
        }
        if (show == null || show.isEmpty()) show = showIn(title, md, app);
        return new Episode(season, number, show, name);
    }

    /** Stremio names the show and the episode apart, with no numbers: the guide has them, by the name. */
    static Episode named(String show, String name) {
        return letters(plain(name)).isEmpty() || alike(show, name) ? null : new Episode(0, 0, show, name);
    }

    private static String showIn(String title, MediaMetadata md, String app) {
        if (md == null) return null;
        for (String key : new String[]{MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_ALBUM,
                MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
                MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_AUTHOR, MediaMetadata.METADATA_KEY_WRITER}) {
            String s = md.getString(key);
            if (s == null) continue;
            s = s.trim();
            if (s.isEmpty() || s.length() > 80 || s.equals(title) || s.equalsIgnoreCase(app) || s.contains("://") || CODE.matcher(s).find()) continue;
            return s;
        }
        return null;
    }

    /** Asks the guide, off the main thread; {@code then} runs on it, and only when there's an answer. */
    static void find(Context c, Episode now, Found then) {
        if (now == null || now.show == null || now.show.isEmpty()) return;
        final String key = now.show.toLowerCase(Locale.ROOT) + "|" + now.season + "|" + (now.number > 0 ? now.number : letters(now.name));
        synchronized (KNOWN) {
            Episode e = KNOWN.get(key);
            if (e != null) {
                if (e != NONE) then.next(e);
                return;
            }
        }
        IO.execute(() -> {
            Episode e;
            synchronized (KNOWN) {
                e = KNOWN.get(key);
            }
            if (e == null) {
                try {
                    e = ask(now);
                } catch (IOException | JSONException | RuntimeException ex) {
                    return; // no connection, or a show the guide doesn't have: the row says what it can without it
                }
                if (e == null) e = NONE;
                synchronized (KNOWN) {
                    KNOWN.put(key, e);
                }
            }
            if (e == NONE) return;
            final Episode found = e;
            MAIN.post(() -> then.next(found));
        });
    }

    private static Episode ask(Episode now) throws IOException, JSONException {
        JSONObject show = json("singlesearch/shows?embed=episodes&q=" + URLEncoder.encode(now.show, "UTF-8"));
        JSONObject all = show.optJSONObject("_embedded");
        JSONArray list = all != null ? all.optJSONArray("episodes") : null;
        if (list == null) return null;
        Episode e = after(now, list, show.optString("name"), new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date()));
        if (e == null || e.picture == null) return e;
        try {
            byte[] b = Fresh.get(e.picture);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            e.art = BitmapFactory.decodeByteArray(b, 0, b.length, o);
        } catch (IOException ignored) {
        }
        return e;
    }

    /**
     * What follows {@code now} in the guide's list. Streaming apps number some seasons their own way,
     * so an episode with a name is looked for by that name, and the app's own numbers go on from it.
     */
    static Episode after(Episode now, JSONArray list, String show, String today) {
        int at = -1, best = 0;
        boolean named = !letters(plain(now.name)).isEmpty();
        for (int i = 0; i < list.length(); i++) {
            JSONObject ep = list.optJSONObject(i);
            if (ep == null) continue;
            boolean season = ep.optInt("season") == now.season, number = season && ep.optInt("number") == now.number;
            String name = ep.optString("name", "");
            boolean same = named && alike(now.name, name);
            int score = same ? number ? 4 : season ? 3 : 2 : number && (!named || letters(plain(name)).isEmpty()) ? 1 : 0;
            if (score > best) {
                best = score;
                at = i;
            }
        }
        // another show of the same name, or an episode the guide calls something else: better nothing than the wrong one
        if (at < 0) return null;
        JSONObject here = list.optJSONObject(at), ep = list.optJSONObject(at + 1);
        if (now.number == 0) now = new Episode(here.optInt("season"), here.optInt("number"), now.show, now.name);
        String aired = ep != null && !ep.isNull("airdate") ? ep.optString("airdate", "") : "";
        if (aired.isEmpty() || aired.compareTo(today) > 0) {
            Episode e = new Episode(now.season, now.number + 1, show, "");
            e.exists = false;
            return e;
        }
        int seasons = ep.optInt("season") - here.optInt("season");
        Episode e = new Episode(now.season + seasons, seasons == 0 ? now.number + 1 : ep.optInt("number", 1), show, plain(ep.optString("name", "")));
        e.minutes = ep.optInt("runtime", 0);
        JSONObject im = ep.optJSONObject("image");
        String url = im != null ? im.optString("medium", "") : "";
        if (url.startsWith("https://")) e.picture = url;
        return e;
    }

    private static JSONObject json(String path) throws IOException, JSONException {
        return new JSONObject(new String(Fresh.get(API + path), StandardCharsets.UTF_8));
    }

    private static String plain(String name) {
        return name == null || name.matches("(?i)episode \\d+|tba|tbd|to be announced|untitled") ? "" : name;
    }

    /** The same episode name, give or take punctuation and an ending cut short. */
    static boolean alike(String a, String b) {
        String x = letters(plain(a)), y = letters(plain(b));
        if (x.isEmpty() || y.isEmpty()) return false;
        return x.equals(y) || Math.min(x.length(), y.length()) >= 6 && (x.startsWith(y) || y.startsWith(x));
    }

    private static String letters(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }
}

package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;

/**
 * An endless wall of photographs, none shown twice, from sources that need no account or key:
 * Windows Spotlight's 4K lock-screen photographs (a fresh few every run), the archive of every Bing
 * photograph of the day since 2010 (thousands, kept at 4K by the open Bing Wallpaper Archive), and
 * Bing's own photograph of the day should the archive be out of reach. A handful arrive on every
 * background run and the oldest leave, so the wall keeps changing without filling the TV; every
 * photograph shown is remembered, and only once all of them have been can one come round again.
 */
final class Gallery {
    private static final String DIR = "gallery", INDEX = "index.json", ARCHIVE_LIST = "archive.tsv", EARTHVIEW_LIST = "earthview.tsv";
    private static final String UA = "AuraTV/8.0 (open-source Android TV home screen; wallpaper gallery)";
    private static final String ARCHIVE = "https://bing.npanuhin.me/US/en.json";
    private static final String EARTHVIEW = "https://raw.githubusercontent.com/limhenry/earthview/master/earthview.json";
    private static final String SPOTLIGHT = "https://fd.api.iris.microsoft.com/v4/api/selection?placement=88000820&bcnt=4&fmt=json&country=US&locale=en-US";
    private static final String[] MARKETS = {"en-US", "en-GB", "en-IN", "de-DE", "fr-FR", "ja-JP", "en-AU", "it-IT"};
    private static final String[] NASA_TOPICS = {"james%20webb%20nebula", "hubble%20galaxy", "earth%20from%20iss", "aurora%20space%20station"};
    private static final int W = 1920, H = 1080, W_HD_KB = 2304, H_HD_KB = 1296, W_4K = 2560, H_4K = 1440, KEEP = 48, KEEP_MAX = 96, PER_RUN = 6, SEEN_MAX = 9000;
    private static final long ARCHIVE_MS = 30 * 86_400_000L, GAP_MS = 1_500;
    private static final Object LOCK = new Object();
    private static final Random RND = new Random();
    private static final ExecutorService RETIRE_IO = Compat.background("gallery-retire", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private static final CopyOnWriteArrayList<WeakReference<Runnable>> LISTENERS = new CopyOnWriteArrayList<>();

    static final String[] PRESETS = {"cinema", "earth_space", "gallery", "nature", "movies", "anime"};
    static final int[] PRESET_NAMES = {R.string.wall_preset_cinema, R.string.wall_preset_earth_space,
            R.string.wall_preset_gallery, R.string.wall_preset_nature, R.string.wall_preset_movies, R.string.wall_preset_anime};
    /** TMDB's own addresses for the films' pictures: original/1280p still, small probe for quality checks, and title logo. */
    private static final String TMDB_ORIGINAL = "https://image.tmdb.org/t/p/original",
            TMDB_LIGHT = "https://image.tmdb.org/t/p/w1280",
            TMDB_PROBE = "https://image.tmdb.org/t/p/w300",
            TMDB_LOGO = "https://image.tmdb.org/t/p/w500";

    private Gallery() { }

    static void addUpdateListener(Runnable r) {
        if (r == null) return;
        for (WeakReference<Runnable> ref : LISTENERS) {
            Runnable cur = ref.get();
            if (cur == null) LISTENERS.remove(ref);
            else if (cur == r) return;
        }
        LISTENERS.add(new WeakReference<>(r));
    }

    static void removeUpdateListener(Runnable r) {
        if (r == null) return;
        for (WeakReference<Runnable> ref : LISTENERS) {
            Runnable cur = ref.get();
            if (cur == null || cur == r) LISTENERS.remove(ref);
        }
    }

    private static void notifyUpdated() {
        for (WeakReference<Runnable> ref : LISTENERS) {
            Runnable r = ref.get();
            if (r == null) {
                LISTENERS.remove(ref);
            } else {
                try {
                    r.run();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    // ---- reading (for the backdrop) ----------------------------------------------------------

    static long stamp(Context c) {
        return new File(dir(c), INDEX).lastModified();
    }

    /** Fewer than a dozen visible photographs for the active profile on the TV: worth a run soon. */
    static boolean hungry(Context c) {
        return !sources(c).isEmpty() && walls(c).size() < 12;
    }

    static List<Backdrop.Wallpaper> walls(Context c) {
        List<Backdrop.Wallpaper> out = new ArrayList<>();
        Set<String> on = new HashSet<>(sources(c));
        boolean kids = Profiles.kids(c);
        JSONArray index = readIndex(c);
        for (int i = 0; i < index.length(); i++) {
            JSONObject o = index.optJSONObject(i);
            // a kids' profile sees a film's picture only when the film is for families
            if (o != null && on.contains(sourceOf(o.optString("id"))) && !(kids && o.optBoolean("grown"))
                    && new File(o.optString("path")).isFile()) {
                out.add(new Backdrop.Wallpaper(o));
            }
        }
        return out;
    }

    /** Bitmask of enabled sources for the active profile, so profile/source switches invalidate wall stamps. */
    static int sourcesMask(Context c) {
        SharedPreferences sp = Prefs.of(c);
        int m = 0;
        if (Prefs.on(sp, Prefs.SRC_SPOTLIGHT)) m |= 1;
        if (Prefs.on(sp, Prefs.SRC_BING)) m |= 2;
        if (Prefs.on(sp, Prefs.SRC_WIKIMEDIA)) m |= 4;
        if (Prefs.on(sp, Prefs.SRC_WALLHAVEN)) m |= 8;
        if (Prefs.on(sp, Prefs.SRC_UNSPLASH) && !unsplashKey(c).isEmpty()) m |= 16;
        if (Prefs.on(sp, Prefs.SRC_MUSEUM)) m |= 32;
        if (Prefs.on(sp, Prefs.SRC_NASA)) m |= 64;
        if (Prefs.on(sp, Prefs.SRC_EARTHVIEW)) m |= 128;
        if (tmdb(c) && Prefs.on(sp, Prefs.SRC_MOVIES)) m |= 256;
        if (tmdb(c) && Prefs.on(sp, Prefs.SRC_ANIME)) m |= 512;
        if (Profiles.kids(c)) m |= 1024;
        return m;
    }

    // ---- importing (on the job's thread) -----------------------------------------------------

    /** A few new photographs; false if the network failed part-way, so the job can retry. */
    static boolean run(Context c) {
        boolean ok = true;
        int added = 0;
        int notifiedAt = 0;
        synchronized (LOCK) {
            if (!Prefs.on(c, Prefs.DAILY)) return true;
            if (DailyJob.metered(c) || DailyJob.lowStorage(c)) return true;
            File dir = dir(c);
            if (!dir.isDirectory() && !dir.mkdirs()) return true;
            Set<String> pinned = pinnedPaths(c);
            // a source switched off across every profile: what it brought leaves the wall
            JSONArray index = retire(c, readIndex(c), pinned);
            boolean wasEmpty = index.length() == 0;
            Set<String> seen = seen(c);
            List<String> sources = sources(c);
            int nSrc = sources.size();
            int want = perRun(nSrc, index.length());
            int keep = keep(allEnabledSources(c).size());
            int start = nSrc > 1 ? Compat.mod(prefs(c).getInt("gallery_rr", 0), nSrc) : 0;
            // shared out between the sources that are on, in turn, rotating the starting source so none starve
            int each = nSrc == 0 ? 0 : Math.max(1, (want + nSrc - 1) / nSrc);
            int visited = 0;
            for (int si = 0; si < nSrc; si++) {
                if (added >= want) break;
                String src = sources.get((start + si) % nSrc);
                visited++;
                int n = Math.min(each, want - added);
                try {
                    List<JSONObject> got;
                    switch (src) {
                        case "spotlight": got = spotlight(c, dir, seen, n); break;
                        case "wikimedia": got = wikimedia(c, dir, seen, n); break;
                        case "wallhaven": got = wallhaven(c, dir, seen, n); break;
                        case "unsplash": got = unsplash(c, dir, seen, n); break;
                        case "museum": got = museum(c, dir, seen, n); break;
                        case "nasa": got = nasa(c, dir, seen, n); break;
                        case "earthview": got = earthview(c, dir, seen, n); break;
                        case "movies": got = cinema(c, dir, seen, n, false); break;
                        case "anime": got = cinema(c, dir, seen, n, true); break;
                        default:
                            try {
                                got = archive(c, dir, seen, n);
                            } catch (IOException e) {
                                got = Collections.emptyList();
                            }
                            // the archive out of reach: Bing's own photograph of the day still comes
                            if (got.isEmpty()) got = bing(c, dir, seen, Math.min(2, n));
                    }
                    for (JSONObject e : got) {
                        index.put(e);
                        write(c, index = prune(index, pinned, keep));
                        added++;
                        if (wasEmpty && added == 1) {
                            notifiedAt = 1;
                            notifyUpdated();
                        }
                    }
                } catch (InterruptedException e) {
                    // Android stopped the job: say so to the caller too, and stop here
                    Thread.currentThread().interrupt();
                    ok = false;
                    break;
                } catch (IOException | JSONException | RuntimeException e) {
                    // one source down doesn't keep the others from the wall, unless the job was stopped
                    ok = false;
                    if (Thread.currentThread().isInterrupted()) break;
                }
            }
            if (nSrc > 1 && visited > 0) {
                int step = visited < nSrc ? visited : 1;
                prefs(c).edit().putInt("gallery_rr", (start + step) % nSrc).apply();
            }
            try {
                if (added == 0) write(c, index);
            } catch (IOException e) {
                ok = false;
            }
            saveSeen(c, seen);
            sweep(dir, readIndex(c));
        }
        if (added > 0 && added != notifiedAt) notifyUpdated();
        // Don't trigger JOB_NOW exponential retry storms when the quota was met (or other sources delivered enough).
        return ok || added >= PER_RUN || (added > 0 && !hungry(c));
    }

    /** Curated source pack matching the active profile's enabled sources, or "custom". */
    static String currentPreset(Context c) {
        SharedPreferences sp = Prefs.of(c);
        boolean s = Prefs.on(sp, Prefs.SRC_SPOTLIGHT);
        boolean b = Prefs.on(sp, Prefs.SRC_BING);
        boolean wi = Prefs.on(sp, Prefs.SRC_WIKIMEDIA);
        boolean wh = Prefs.on(sp, Prefs.SRC_WALLHAVEN);
        boolean m = Prefs.on(sp, Prefs.SRC_MUSEUM);
        boolean n = Prefs.on(sp, Prefs.SRC_NASA);
        boolean e = Prefs.on(sp, Prefs.SRC_EARTHVIEW);
        boolean mv = Prefs.on(sp, Prefs.SRC_MOVIES), an = Prefs.on(sp, Prefs.SRC_ANIME);
        boolean photos = s || b || wi || wh || m || n || e;
        if (mv && !an && !photos) return "movies";
        if (an && !mv && !photos) return "anime";
        if (mv || an) return "custom";
        if (s && b && e && !wi && !wh && !m && !n) return "cinema";
        if (n && e && s && !b && !wi && !wh && !m) return "earth_space";
        if (m && wi && !s && !b && !wh && !n && !e) return "gallery";
        if (wh && wi && b && !s && !m && !n && !e) return "nature";
        return "custom";
    }

    /** Applies one of {@link #PRESETS} to the active profile, leaving Unsplash untouched. */
    static void applyPreset(Context c, String preset) {
        if (preset == null) return;
        boolean s = false, b = false, wi = false, wh = false, m = false, n = false, e = false, mv = false, an = false;
        switch (preset) {
            case "cinema":
                s = true; b = true; e = true;
                break;
            case "earth_space":
                n = true; e = true; s = true;
                break;
            case "gallery":
                m = true; wi = true;
                break;
            case "nature":
                wh = true; wi = true; b = true;
                break;
            case "movies":
                mv = true;
                break;
            case "anime":
                an = true;
                break;
            default:
                return;
        }
        Prefs.of(c).edit()
                .putBoolean(Prefs.SRC_SPOTLIGHT, s)
                .putBoolean(Prefs.SRC_BING, b)
                .putBoolean(Prefs.SRC_WIKIMEDIA, wi)
                .putBoolean(Prefs.SRC_WALLHAVEN, wh)
                .putBoolean(Prefs.SRC_MUSEUM, m)
                .putBoolean(Prefs.SRC_NASA, n)
                .putBoolean(Prefs.SRC_EARTHVIEW, e)
                .putBoolean(Prefs.SRC_MOVIES, mv)
                .putBoolean(Prefs.SRC_ANIME, an)
                .apply();
    }

    /** The source packs Settings offers: the film and anime ones only while Aura can ask TMDB. */
    static List<String> presets(Context c) {
        List<String> out = new ArrayList<>(java.util.Arrays.asList(PRESETS));
        if (!tmdb(c)) {
            out.remove("movies");
            out.remove("anime");
        }
        return out;
    }

    /** A TMDB key to ask with (your own, or the one Aura was built with): films and anime can come. */
    static boolean tmdb(Context c) {
        return !Picks.anyKey(c).isEmpty();
    }

    /** The sources switched on for the active profile, in the order they take turns; Unsplash only once it has a key. */
    static List<String> sources(Context c) {
        return sources(Prefs.of(c), !unsplashKey(c).isEmpty(), tmdb(c));
    }

    private static List<String> sources(SharedPreferences sp, boolean hasUnsplashKey, boolean tmdb) {
        List<String> out = new ArrayList<>();
        if (Prefs.on(sp, Prefs.SRC_SPOTLIGHT)) out.add("spotlight");
        if (Prefs.on(sp, Prefs.SRC_BING)) out.add("bing");
        if (Prefs.on(sp, Prefs.SRC_WIKIMEDIA)) out.add("wikimedia");
        if (Prefs.on(sp, Prefs.SRC_WALLHAVEN)) out.add("wallhaven");
        if (Prefs.on(sp, Prefs.SRC_UNSPLASH) && hasUnsplashKey) out.add("unsplash");
        if (Prefs.on(sp, Prefs.SRC_MUSEUM)) out.add("museum");
        if (Prefs.on(sp, Prefs.SRC_NASA)) out.add("nasa");
        if (Prefs.on(sp, Prefs.SRC_EARTHVIEW)) out.add("earthview");
        if (tmdb && Prefs.on(sp, Prefs.SRC_MOVIES)) out.add("movies");
        if (tmdb && Prefs.on(sp, Prefs.SRC_ANIME)) out.add("anime");
        return out;
    }

    private static String sourceOf(String id) {
        if (id == null) return "bing";
        return id.startsWith("s:") ? "spotlight" : id.startsWith("c:") ? "wikimedia"
                : id.startsWith("w:") ? "wallhaven" : id.startsWith("u:") ? "unsplash"
                : id.startsWith("m:") ? "museum" : id.startsWith("n:") ? "nasa"
                : id.startsWith("e:") ? "earthview" : id.startsWith("tm:") ? "movies"
                : id.startsWith("an:") ? "anime" : "bing";
    }

    /** Union of enabled sources across every profile so switching profiles never deletes another profile's photos. */
    private static Set<String> allEnabledSources(Context c) {
        boolean hasKey = !unsplashKey(c).isEmpty(), tmdb = tmdb(c);
        Set<String> on = new HashSet<>(sources(Prefs.of(c), hasKey, tmdb));
        for (Profiles.Profile p : Profiles.all(c)) {
            on.addAll(sources(Prefs.of(c, p.id), hasKey, tmdb));
        }
        return on;
    }

    static String unsplashKey(Context c) {
        return Prefs.device(c).getString(Prefs.UNSPLASH_KEY, "");
    }

    /** Paths currently pinned across any profile so background pruning never evicts a favorite. */
    private static Set<String> pinnedPaths(Context c) {
        Set<String> out = new HashSet<>();
        String cur = Prefs.pinnedWall(c);
        if (!cur.isEmpty()) out.add(cur);
        for (Profiles.Profile p : Profiles.all(c)) {
            String pin = Prefs.of(c, p.id).getString(Prefs.WALL_PINNED, "");
            if (pin != null && !pin.isEmpty()) out.add(pin);
        }
        return out;
    }

    /** Immediately retires cached photos from sources disabled across all profiles, safely off-thread even while offline. */
    static void retireNow(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        RETIRE_IO.execute(() -> {
            synchronized (LOCK) {
                File dir = dir(app);
                if (!dir.isDirectory()) return;
                JSONArray cur = readIndex(app);
                JSONArray next = retire(app, cur, pinnedPaths(app));
                if (next.length() != cur.length()) {
                    try {
                        write(app, next);
                    } catch (IOException ignored) {
                    }
                }
                sweep(dir, readIndex(app));
            }
        });
    }

    /** The index without the photographs of sources switched off in every profile, their files deleted. */
    private static JSONArray retire(Context c, JSONArray index, Set<String> pinned) {
        Set<String> on = allEnabledSources(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < index.length(); i++) {
            JSONObject o = index.optJSONObject(i);
            if (o == null) continue;
            String src = sourceOf(o.optString("id"));
            String p = o.optString("path");
            if (!on.contains(src) && (pinned == null || !pinned.contains(p))) //noinspection ResultOfMethodCallIgnored
                new File(p).delete();
            else out.put(o);
        }
        return out;
    }

    /** Aura's windows drawn at QHD/4K (not Light mode): requests and stores higher-detail photography up to 2560x1440. */
    private static boolean is4k(Context c) {
        return Perf.uiAbove1080p(c);
    }

    private static String str(JSONObject o, String key) {
        return o == null || o.isNull(key) ? "" : o.optString(key, "").trim();
    }

    private static String cleanHtml(String s) {
        return s == null ? "" : s.replaceAll("<[^>]*>", " ").replaceAll("&[a-z]+;", " ").replaceAll("\\s+", " ").trim();
    }

    private static List<Integer> shuffledIndices(int n) {
        List<Integer> idx = new ArrayList<>(n);
        for (int i = 0; i < n; i++) idx.add(i);
        Collections.shuffle(idx, RND);
        return idx;
    }

    /** Cleveland Museum of Art Open Access (CC0 paintings, landscape-framed). */
    private static List<JSONObject> museum(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        if (max <= 0) return out;
        byte[] body = get("https://openaccess-api.clevelandart.org/api/artworks/?has_image=1&cc0=1&type=Painting&currently_on_view=1&limit=25&skip="
                + RND.nextInt(300));
        JSONArray data = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONArray("data");
        if (data == null || data.length() == 0) {
            body = get("https://openaccess-api.clevelandart.org/api/artworks/?has_image=1&cc0=1&type=Painting&limit=25&skip="
                    + RND.nextInt(1500));
            data = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONArray("data");
        }
        if (data == null || data.length() == 0) return out;
        boolean thrifty = Perf.light(c);
        for (int idx : shuffledIndices(data.length())) {
            if (out.size() >= max) break;
            JSONObject o = data.optJSONObject(idx);
            if (o == null) continue;
            String aid = str(o, "id");
            if (aid.isEmpty()) continue;
            String id = "m:" + aid;
            if (seen.contains(id)) continue;
            JSONObject images = o.optJSONObject("images");
            JSONObject printImg = images == null ? null : images.optJSONObject("print");
            JSONObject webImg = images == null ? null : images.optJSONObject("web");
            JSONObject chosen = printImg;
            if (chosen == null || thrifty || chosen.optLong("filesize", 0L) > (8 << 20)) {
                if (webImg != null) chosen = webImg;
            }
            if (chosen == null) continue;
            int iw = chosen.optInt("width", 0), ih = chosen.optInt("height", 0);
            long fsize = chosen.optLong("filesize", 0L);
            String url = str(chosen, "url");
            if (iw <= 0 || ih <= 0 || fsize > (8 << 20) || !url.startsWith("https://")) continue;
            float ratio = iw / (float) ih;
            if (ratio < 1.3f || ratio > 2.2f) continue;
            Thread.sleep(GAP_MS);
            byte[] img = get(url);
            if (img == null) continue;
            JSONArray creators = o.optJSONArray("creators");
            JSONObject creator = creators != null && creators.length() > 0 ? creators.optJSONObject(0) : null;
            String who = credit(str(creator, "description"));
            String title = cleanHtml(str(o, "title"));
            String desc = cleanHtml(str(o, "description"));
            if (desc.isEmpty()) desc = cleanHtml(str(o, "did_you_know"));
            JSONObject e = file(c, dir, id, img, cut(title.isEmpty() ? "Cleveland Museum of Art" : title, 60),
                    story(desc), who, "CC0", "Cleveland Museum of Art");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** NASA Space & Earth imagery from NASA's public Image and Video Library API. */
    private static List<JSONObject> nasa(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        if (max <= 0) return out;
        SharedPreferences p = prefs(c);
        int turn = p.getInt("gallery_nasa", 0);
        p.edit().putInt("gallery_nasa", turn + 1).apply();
        String topic = NASA_TOPICS[Compat.mod(turn, NASA_TOPICS.length)];
        int page = 1 + RND.nextInt(6);
        byte[] body = get("https://images-api.nasa.gov/search?media_type=image&q=" + topic + "&page=" + page + "&page_size=20");
        JSONObject col = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONObject("collection");
        JSONArray items = col == null ? null : col.optJSONArray("items");
        if ((items == null || items.length() == 0) && page > 1) {
            body = get("https://images-api.nasa.gov/search?media_type=image&q=" + topic + "&page=1&page_size=20");
            col = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONObject("collection");
            items = col == null ? null : col.optJSONArray("items");
        }
        if (items == null || items.length() == 0) return out;
        int tried = 0;
        for (int idx : shuffledIndices(items.length())) {
            if (out.size() >= max || tried >= max * 4) break;
            JSONObject item = items.optJSONObject(idx);
            JSONArray dArr = item == null ? null : item.optJSONArray("data");
            JSONObject meta = dArr != null && dArr.length() > 0 ? dArr.optJSONObject(0) : null;
            if (meta == null) continue;
            String nasaId = str(meta, "nasa_id");
            if (nasaId.isEmpty()) continue;
            String id = "n:" + nasaId;
            if (seen.contains(id)) continue;
            tried++;
            Thread.sleep(GAP_MS);
            String enc = android.net.Uri.encode(nasaId);
            String directLarge = "https://images-assets.nasa.gov/image/" + enc + "/" + enc + "~large.jpg";
            byte[] img = get(directLarge);
            if (img == null) {
                String colHref = str(item, "href").replace(" ", "%20");
                if (colHref.startsWith("https://images-assets.nasa.gov/")) {
                    Thread.sleep(GAP_MS);
                    byte[] colBody = get(colHref);
                    if (colBody != null) {
                        JSONArray assets = new JSONArray(new String(colBody, StandardCharsets.UTF_8));
                        String bestLarge = null, bestMed = null, bestOrig = null;
                        for (int ai = 0; ai < assets.length(); ai++) {
                            String u = assets.optString(ai, "").trim();
                            if (!u.startsWith("https://images-assets.nasa.gov/")) continue;
                            String low = u.toLowerCase(Locale.ROOT);
                            if (bestLarge == null && low.endsWith("~large.jpg")) bestLarge = u;
                            else if (bestMed == null && low.endsWith("~medium.jpg")) bestMed = u;
                            else if (bestOrig == null && low.endsWith("~orig.jpg")) bestOrig = u;
                        }
                        String[] cands = {bestLarge, bestMed, bestOrig};
                        for (String cand : cands) {
                            if (cand == null) continue;
                            String safeUrl = cand.replace(" ", "%20");
                            if (safeUrl.equals(directLarge)) continue;
                            Thread.sleep(GAP_MS);
                            img = get(safeUrl);
                            if (img != null) break;
                        }
                    }
                }
            }
            if (img == null) continue;
            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(img, 0, img.length, bo);
            if (bo.outWidth < 1200 || bo.outHeight <= 0) {
                seen.add(id);
                continue;
            }
            float ratio = bo.outWidth / (float) bo.outHeight;
            if (ratio < 1.3f || ratio > 2.2f) {
                seen.add(id);
                continue;
            }
            String who = str(meta, "photographer");
            if (who.isEmpty()) who = str(meta, "secondary_creator");
            if (who.isEmpty()) who = str(meta, "center");
            String title = cleanHtml(str(meta, "title"));
            String desc = cleanHtml(str(meta, "description"));
            JSONObject e = file(c, dir, id, img, cut(title.isEmpty() ? "NASA" : title, 60), story(desc), credit(who), "", "NASA");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** Google Earth View satellite photography from the monthly-cached open index. */
    private static List<JSONObject> earthview(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        if (max <= 0) return out;
        List<String[]> all = earthviewList(c);
        List<String[]> fresh = new ArrayList<>();
        for (String[] a : all) if (!seen.contains("e:" + a[0])) fresh.add(a);
        if (fresh.isEmpty() && !all.isEmpty()) {
            for (String[] a : all) seen.remove("e:" + a[0]);
            fresh.addAll(all);
        }
        Collections.shuffle(fresh, RND);
        for (int i = 0; i < fresh.size() && out.size() < max && i < max * 3; i++) {
            String[] a = fresh.get(i);
            String id = "e:" + a[0];
            Thread.sleep(GAP_MS);
            byte[] img = get(a[3]);
            if (img == null) continue;
            String place = a[1].isEmpty() ? a[2] : a[2].isEmpty() ? a[1] : a[1] + ", " + a[2];
            // the imagery's own copyright line (e.g. "©2014 DigitalGlobe"), shown as its licence
            JSONObject e = file(c, dir, id, img, cut(place.isEmpty() ? "Earth View" : place, 60), "", "", cut(a[4], 60), "Google Earth View");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** Monthly-cached Earth View list (id, region, country, gstatic full URL, attribution), streamed via JsonReader. */
    private static List<String[]> earthviewList(Context c) throws IOException {
        File f = new File(dir(c), EARTHVIEW_LIST);
        if (!f.isFile() || f.length() == 0 || System.currentTimeMillis() - f.lastModified() > ARCHIVE_MS) {
            File tmp = new File(dir(c), EARTHVIEW_LIST + ".tmp");
            HttpURLConnection con = (HttpURLConnection) new URL(EARTHVIEW).openConnection();
            con.setRequestProperty("User-Agent", UA);
            con.setConnectTimeout(15_000);
            con.setReadTimeout(60_000);
            try {
                if (con.getResponseCode() == 200) {
                    int written = 0;
                    try (JsonReader r = new JsonReader(new InputStreamReader(con.getInputStream(), StandardCharsets.UTF_8));
                         Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                        r.beginArray();
                        while (r.hasNext()) {
                            String[] a = {"", "", "", "", ""};
                            r.beginObject();
                            while (r.hasNext()) {
                                String k = r.nextName();
                                JsonToken tok = r.peek();
                                if (tok != JsonToken.STRING && tok != JsonToken.NUMBER) {
                                    r.skipValue();
                                    continue;
                                }
                                String v = r.nextString().replace('\t', ' ').replace('\n', ' ').trim();
                                switch (k) {
                                    case "id": a[0] = v; break;
                                    case "region": a[1] = v; break;
                                    case "country": a[2] = v; break;
                                    case "image": a[3] = v; break;
                                    case "attribution": a[4] = v; break;
                                    default: break;
                                }
                            }
                            r.endObject();
                            if (!a[0].isEmpty() && a[3].startsWith("https://www.gstatic.com/prettyearth/assets/full/")) {
                                w.write(android.text.TextUtils.join("\t", a) + "\n");
                                written++;
                            }
                        }
                        r.endArray();
                    }
                    if (written <= 0 || !tmp.renameTo(f)) //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                }
            } catch (IOException | RuntimeException e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                if (!f.isFile()) throw e instanceof IOException ? (IOException) e : new IOException(e);
            } finally {
                con.disconnect();
            }
        }
        List<String[]> out = new ArrayList<>();
        if (!f.isFile()) return out;
        boolean uncredited = false;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                String[] a = line.split("\t", -1);
                if (a.length == 5) out.add(a);
                else if (a.length == 4) {
                    // kept before credits were: used as it is, and fetched again next time
                    out.add(new String[]{a[0], a[1], a[2], a[3], ""});
                    uncredited = true;
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        if (uncredited) f.setLastModified(0);
        return out;
    }

    /** Wikimedia Commons' Featured Pictures of landscapes, mountains, lakes, forests and coasts, from a random moment in their history. */
    private static List<JSONObject> wikimedia(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        String[] cats = {"landscapes", "mountains", "lakes", "forests", "coasts"};
        // a random day since 2008: Commons orders a category by when each picture joined it
        long from = 1_199_145_600_000L + (long) (RND.nextDouble() * Math.max(0L, System.currentTimeMillis() - 1_199_145_600_000L));
        String start = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).format(new java.util.Date(from));
        int reqW = is4k(c) ? W_4K : Perf.light(c) ? W : W_HD_KB;
        byte[] body = get("https://commons.wikimedia.org/w/api.php?action=query&format=json&prop=imageinfo"
                + "&iiprop=url%7Csize%7Cmime%7Cextmetadata&iiurlwidth=" + reqW + "&generator=categorymembers&gcmtype=file&gcmlimit=40"
                + "&gcmsort=timestamp&gcmstart=" + start + "&gcmtitle=Category:Featured_pictures_of_" + cats[RND.nextInt(cats.length)]);
        JSONObject q = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONObject("query");
        JSONObject pages = q == null ? null : q.optJSONObject("pages");
        if (pages == null) return out;
        java.util.Iterator<String> keys = pages.keys();
        while (keys.hasNext() && out.size() < max) {
            JSONObject page = pages.optJSONObject(keys.next());
            JSONArray infos = page == null ? null : page.optJSONArray("imageinfo");
            JSONObject info = infos == null ? null : infos.optJSONObject(0);
            if (info == null) continue;
            String id = "c:" + page.optString("title");
            int ow = info.optInt("width"), oh = info.optInt("height");
            // TV-shaped, large photographs only (reject ultra-wide panoramas above 2.2:1)
            if (seen.contains(id) || ow < W || oh <= 0 || ow < oh * 1.3f || ow > oh * 2.2f || !"image/jpeg".equals(info.optString("mime"))) continue;
            Thread.sleep(GAP_MS);
            byte[] data = get(info.optString("thumburl", info.optString("url")));
            if (data == null) continue;
            JSONObject meta = info.optJSONObject("extmetadata");
            String who = credit(meta == null || meta.optJSONObject("Artist") == null ? ""
                    : meta.optJSONObject("Artist").optString("value").replaceAll("<[^>]*>", " "));
            String lic = meta == null || meta.optJSONObject("LicenseShortName") == null ? "" : meta.optJSONObject("LicenseShortName").optString("value");
            String title = page.optString("title");
            String about = meta == null || meta.optJSONObject("ImageDescription") == null ? ""
                    : meta.optJSONObject("ImageDescription").optString("value").replaceAll("<[^>]*>", " ").replaceAll("&[a-z]+;", " ");
            JSONObject e = file(c, dir, id, data, Daily.place(title, about), story(about), who, lic, "Wikimedia Commons");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** Wallhaven: nature and landscape wallpapers, safe for work, 16:9, 4K on 4K displays, in a random order. */
    private static List<JSONObject> wallhaven(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        boolean uhd = is4k(c);
        // a fresh random order each time: a fixed top list runs out once every photo in it is seen
        String seed = Integer.toString(RND.nextInt(Integer.MAX_VALUE), 36);
        byte[] body = get("https://wallhaven.cc/api/v1/search?q=nature%20landscape&categories=100&purity=100"
                + "&atleast=" + (uhd ? "3840x2160" : "1920x1080") + "&ratios=16x9&sorting=random&seed=" + seed);
        JSONArray data = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONArray("data");
        if (data == null || data.length() == 0) {
            body = get("https://wallhaven.cc/api/v1/search?q=nature%20landscape&categories=100&purity=100"
                    + "&atleast=1920x1080&ratios=16x9&sorting=random&seed=" + seed);
            data = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONArray("data");
        }
        if (data == null || data.length() == 0) return out;
        String caption = c.getString(R.string.wallhaven_caption);
        for (int idx : shuffledIndices(data.length())) {
            if (out.size() >= max) break;
            JSONObject o = data.optJSONObject(idx);
            if (o == null) continue;
            String id = "w:" + o.optString("id"), path = o.optString("path");
            if (seen.contains(id) || !path.startsWith("https://") || !"sfw".equals(o.optString("purity"))
                    || o.optLong("file_size") > (8 << 20)) continue;
            // Wallhaven asks for no more than 45 requests a minute
            Thread.sleep(GAP_MS);
            byte[] img = get(path);
            if (img == null) continue;
            JSONObject e = file(c, dir, id, img, caption, "", "", "", "Wallhaven");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /**
     * Unsplash, with your own free key: nature and landscape photographs, filtered strictly for
     * content, each credited to its photographer, and each download reported back as Unsplash asks.
     */
    private static List<JSONObject> unsplash(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        String key = unsplashKey(c);
        int reqW = is4k(c) ? W_4K : Perf.light(c) ? W : W_HD_KB, reqH = is4k(c) ? H_4K : Perf.light(c) ? H : H_HD_KB;
        byte[] body = get("https://api.unsplash.com/photos/random?count=10&orientation=landscape&content_filter=high&query=nature%20landscape", key);
        JSONArray a = body == null ? null : new JSONArray(new String(body, StandardCharsets.UTF_8));
        for (int i = 0; a != null && i < a.length() && out.size() < max; i++) {
            JSONObject o = a.getJSONObject(i);
            String id = "u:" + o.optString("id");
            JSONObject urls = o.optJSONObject("urls");
            String raw = urls == null ? "" : urls.optString("raw");
            if (seen.contains(id) || !raw.startsWith("https://")) continue;
            Thread.sleep(GAP_MS);
            byte[] img = get(raw + (raw.contains("?") ? "&" : "?") + "w=" + reqW + "&h=" + reqH + "&fit=crop&q=85&fm=jpg");
            if (img == null) continue;
            JSONObject links = o.optJSONObject("links");
            if (links != null && links.optString("download_location").startsWith("https://")) get(links.optString("download_location"), key);
            JSONObject loc = o.optJSONObject("location"), user = o.optJSONObject("user");
            String where = loc == null ? "" : loc.optString("name", "");
            if (where.isEmpty() || where.equals("null")) where = o.optString("alt_description", "");
            if (where.equals("null")) where = "";
            if (!where.isEmpty()) where = Character.toUpperCase(where.charAt(0)) + where.substring(1);
            String who = user == null ? "" : credit(user.optString("name"));
            String about = o.optString("description", "");
            if (about.isEmpty() || about.equals("null")) about = o.optString("alt_description", "");
            if (about.equals("null")) about = "";
            JSONObject e = file(c, dir, id, img, cut(where, 60), story(about), who, "", "Unsplash");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** Whether Unsplash takes {@code key}. Off the main thread. */
    static boolean checkUnsplash(String key) {
        try {
            return get("https://api.unsplash.com/photos/random?count=1", key) != null;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    /**
     * Films and series (or anime) from TMDB, as a cinema's lobby would hang them: a scene from the
     * film with no words on it, at its original size, and the film's own title logo for the caption.
     * Only titles enough people have rated, only pictures at least as wide as the TV, and none that
     * are near black, washed out or soft; nothing for adults, and a film not for families is kept
     * from a kids' profile.
     */
    private static List<JSONObject> cinema(Context c, File dir, Set<String> seen, int max, boolean anime)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        // a list used up (every title on its page already on the wall) gives way to another, twice
        for (int attempt = 0; attempt < 3 && out.size() < max; attempt++) {
            out.addAll(cinemaList(c, dir, seen, max - out.size(), anime));
        }
        return out;
    }

    /** How many stills of one title may come to the wall over time, each a different scene. */
    static final int STILLS_PER_TITLE = 3;

    /**
     * One list from TMDB, one page of it, deep enough that it keeps giving: the first three pages
     * of three lists were all an anime wall ever drew from, and once every title there had been
     * shown nothing new came and the same pictures went round. Each title may now bring a few of
     * its scenes over time rather than its single best one for good.
     */
    private static List<JSONObject> cinemaList(Context c, File dir, Set<String> seen, int max, boolean anime)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        int list = RND.nextInt(anime ? 5 : 6), pages;
        String path, kind = null, label;
        if (anime) {
            String base = "?with_genres=16&with_original_language=ja&include_adult=false&sort_by=";
            if (list == 0) {
                kind = "tv";
                path = "/discover/tv" + base + "popularity.desc&vote_count.gte=150";
                label = c.getString(R.string.cinema_anime_series);
                pages = 15;
            } else if (list == 1) {
                kind = "movie";
                path = "/discover/movie" + base + "popularity.desc&vote_count.gte=150";
                label = c.getString(R.string.cinema_anime_film);
                pages = 12;
            } else if (list == 2) {
                kind = "tv";
                path = "/discover/tv" + base + "vote_average.desc&vote_count.gte=400";
                label = c.getString(R.string.cinema_acclaimed);
                pages = 10;
            } else if (list == 3) {
                kind = "movie";
                path = "/discover/movie" + base + "vote_average.desc&vote_count.gte=250";
                label = c.getString(R.string.cinema_acclaimed);
                pages = 8;
            } else {
                // the series most people have rated: the classics, whatever their year
                kind = "tv";
                path = "/discover/tv" + base + "vote_count.desc";
                label = c.getString(R.string.cinema_anime_series);
                pages = 15;
            }
        } else if (list == 0) {
            path = "/trending/all/week?";
            label = c.getString(R.string.cinema_trending);
            pages = 8;
        } else if (list == 1) {
            kind = "movie";
            path = "/movie/now_playing?region=" + region();
            label = c.getString(R.string.cinema_now_playing);
            pages = 3;
        } else if (list == 2) {
            kind = "movie";
            path = "/movie/upcoming?region=" + region();
            label = c.getString(R.string.cinema_coming_soon);
            pages = 3;
        } else if (list == 3) {
            kind = "tv";
            path = "/tv/popular?";
            label = c.getString(R.string.cinema_popular_series);
            pages = 12;
        } else if (list == 4) {
            kind = "movie";
            path = "/movie/top_rated?";
            label = c.getString(R.string.cinema_acclaimed_film);
            pages = 20;
        } else {
            // the films that look best on a wall: science fiction, fantasy and adventure many have seen
            kind = "movie";
            path = "/discover/movie?with_genres=878%7C14%7C12&include_adult=false&sort_by=popularity.desc&vote_count.gte=500";
            label = c.getString(R.string.cinema_popular_film);
            pages = 20;
        }
        String join = path.endsWith("?") ? "" : "&";
        int page = 1 + RND.nextInt(pages);
        JSONObject listed = Picks.tmdbJson(c, path + join + "page=" + page);
        int total = listed.optInt("total_pages", page);
        if (page > total && total >= 1) listed = Picks.tmdbJson(c, path + join + "page=" + (1 + RND.nextInt(total)));
        JSONArray results = listed.optJSONArray("results");
        if (results == null) return out;
        boolean kids = Profiles.kids(c);
        boolean thrifty = Perf.light(c);
        int minW = is4k(c) ? W_4K : W;
        int tried = 0, maxTry = Math.max(5, max * 5);
        for (int idx : shuffledIndices(results.length())) {
            if (out.size() >= max || tried >= maxTry) break;
            JSONObject r = results.optJSONObject(idx);
            String type = kind != null ? kind : r == null ? "" : r.optString("media_type");
            if (r == null || r.optBoolean("adult") || !("movie".equals(type) || "tv".equals(type))
                    || str(r, "backdrop_path").isEmpty()) continue;
            // rated by enough people, or (a film not out yet, which nobody has rated) talked about by many
            if (r.optInt("vote_count") < (anime ? 150 : 80) && r.optDouble("popularity", 0) < 40) continue;
            // "Now in cinemas" and "Coming soon" only where they're true: TMDB's lists carry old films
            // back on a screen somewhere (Dune: Part Two, 2024, came "now in cinemas" two years on)
            if (!anime && !fitsList(list, str(r, "release_date"), System.currentTimeMillis())) continue;
            // While a kids' profile is active, don't spend bandwidth and the wall's few slots on hidden grown-up films.
            if (kids && !familyFriendly(r.optJSONArray("genre_ids"))) continue;
            String id = (anime ? "an:" : "tm:") + type + ":" + r.optLong("id");
            // a title whose scenes have all been shown (or that has none worth it) is passed over for good
            if (already(seen, id, "")) continue;
            tried++;
            Thread.sleep(250);
            JSONObject images = Picks.tmdbJson(c, "/" + type + "/" + r.optLong("id") + "/images?include_image_language=en,"
                    + str(r, "original_language") + ",null");
            String still = freshStill(images.optJSONArray("backdrops"), minW, seen, id);
            // fanart.tv's backgrounds of the same title (1920 wide, no words), with a key: now and
            // then in place of TMDB's scene, and always once TMDB has none left; never on a 4K TV,
            // which wants wider pictures than fanart.tv keeps
            JSONObject fanart = null, fa = null;
            boolean fanartAsked = false;
            if (minW <= W && !fanartKeys(c).isEmpty() && (still == null || RND.nextInt(3) == 0)) {
                fanart = fanart(c, type, r.optLong("id"));
                fanartAsked = true;
                fa = freshFanart(fanart == null ? null : fanart.optJSONArray("movie".equals(type) ? "moviebackground" : "showbackground"), seen, id);
            }
            if (still == null && fa == null) {
                seen.add(id);
                continue;
            }
            String key = fa != null ? id + "@fa" + fa.optString("id") : id + "@" + still;
            seen.add(key);
            boolean fromFanart = fa != null;
            // Probe brightness/contrast/sharpness on a small copy (TMDB's ~20 KB w300, fanart.tv's
            // preview) before pulling multi-MB stills.
            byte[] probe = fromFanart ? fanartGet(c, fanartPreview(fa.optString("url"))) : get(TMDB_PROBE + still);
            if (probe != null && !showable(probe)) continue;
            byte[] img = fromFanart ? fanartGet(c, fa.optString("url")) : get((thrifty ? TMDB_LIGHT : TMDB_ORIGINAL) + still);
            if (img == null || (probe == null && !showable(img))) continue;
            String title = str(r, "movie".equals(type) ? "title" : "name");
            String logo = bestLogo(images.optJSONArray("logos"), str(r, "original_language")), logoUrl = null;
            // TMDB has no logo for it: fanart.tv's HD clear logo, when there's one
            if (logo == null && !fanartKeys(c).isEmpty()) {
                if (!fanartAsked) fanart = fanart(c, type, r.optLong("id"));
                logoUrl = fanartLogo(fanart == null ? null : fanart.optJSONArray("movie".equals(type) ? "hdmovielogo" : "hdtvlogo"),
                        str(r, "original_language"));
            }
            JSONObject e = file(c, dir, key, img, title, cinemaLine(c, label, type, anime, r), "",
                    c.getString(fromFanart || logoUrl != null ? R.string.cinema_credit_fanart : R.string.cinema_credit), "");
            if (e == null) continue;
            // a 4K TV draws the logo large over the scene: TMDB's original, not the caption's size
            boolean uhd = is4k(c);
            byte[] png = logo != null ? get((uhd ? TMDB_ORIGINAL : TMDB_LOGO) + logo) : logoUrl != null ? fanartGet(c, logoUrl) : null;
            if (png != null && png.length < (uhd ? 3 << 20 : 1 << 20)) {
                File lf = new File(dir, e.optString("file").replace(".jpg", "_logo.png"));
                try (FileOutputStream fo = new FileOutputStream(lf)) {
                    fo.write(png);
                }
                e.put("logo", lf.getAbsolutePath());
            }
            e.put("grown", !familyFriendly(r.optJSONArray("genre_ids")));
            // enough of this title's scenes now: it rests, and others take their turn
            if (stillsShown(seen, id) >= STILLS_PER_TITLE) seen.add(id);
            out.add(e);
        }
        return out;
    }

    /**
     * A scene of this title not yet on the wall: one of its few best-liked stills with no words on
     * them (16:9-ish, at least {@code minW} wide), picked at random among them so two TVs, or two
     * visits, don't always see the same one. Null when every one worth showing has been shown.
     */
    static String freshStill(JSONArray backdrops, int minW, Set<String> seen, String id) {
        List<String> ok = new ArrayList<>();
        List<Double> score = new ArrayList<>();
        for (int i = 0; backdrops != null && i < backdrops.length(); i++) {
            JSONObject b = backdrops.optJSONObject(i);
            if (b == null || !b.isNull("iso_639_1") && !str(b, "iso_639_1").isEmpty()) continue;
            int w = b.optInt("width"), h = b.optInt("height");
            double ratio = h > 0 ? w / (double) h : 0;
            String f = str(b, "file_path");
            if (w < minW || ratio < 1.6 || ratio > 1.9 || f.isEmpty()) continue;
            double sc = b.optDouble("vote_average", 0) * 10 + Math.min(b.optInt("vote_count"), 20) + w / 4000.0;
            int at = 0;
            while (at < score.size() && score.get(at) >= sc) at++;
            ok.add(at, f);
            score.add(at, sc);
        }
        // the best few only: past them a title's stills grow soft, dark or repetitive
        List<String> fresh = new ArrayList<>();
        for (int i = 0; i < Math.min(5, ok.size()); i++) if (!already(seen, id, "@" + ok.get(i))) fresh.add(ok.get(i));
        if (fresh.isEmpty()) return null;
        return fresh.get(RND.nextInt(Math.min(3, fresh.size())));
    }

    // ---- fanart.tv ------------------------------------------------------------------------------

    private static final String FANART = "https://webservice.fanart.tv/v3/";

    /** Your own fanart.tv personal key, sent from your phone in Settings ("" when none). */
    static String fanartKey(Context c) {
        return Prefs.device(c).getString(Prefs.FANART_KEY, "");
    }

    /** The headers fanart.tv is asked with; empty when there's no key at all, and fanart.tv is skipped. */
    static List<String> fanartKeys(Context c) {
        return fanartHeaders(Keys.FANART, fanartKey(c));
    }

    /**
     * The project key Aura was built with as {@code api-key}, and your personal key beside it as
     * {@code client-key} (which brings art sooner after it's added); a personal key alone signs as
     * the {@code api-key}. Header name and value in turn.
     */
    static List<String> fanartHeaders(String project, String personal) {
        project = project == null ? "" : project.trim();
        personal = personal == null ? "" : personal.trim();
        List<String> h = new ArrayList<>();
        if (!project.isEmpty()) {
            h.add("api-key");
            h.add(project);
            if (!personal.isEmpty() && !personal.equals(project)) {
                h.add("client-key");
                h.add(personal);
            }
        } else if (!personal.isEmpty()) {
            h.add("api-key");
            h.add(personal);
        }
        return h;
    }

    /**
     * fanart.tv's art for a TMDB title: films by their TMDB id, series by their TVDB id (asked of
     * TMDB). Null when there's none, or fanart.tv can't be reached: the wall goes on with TMDB's.
     */
    private static JSONObject fanart(Context c, String type, long tmdbId) throws InterruptedException {
        try {
            String path;
            if ("movie".equals(type)) {
                path = "movies/" + tmdbId;
            } else {
                long tvdb = Picks.tmdbJson(c, "/tv/" + tmdbId + "/external_ids").optLong("tvdb_id");
                if (tvdb <= 0) return null;
                path = "tv/" + tvdb;
            }
            Thread.sleep(150);
            byte[] body = fanartGet(c, FANART + path);
            return body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    /** A fanart.tv address, asked with the key headers (its pictures take them too, and ignore them). */
    private static byte[] fanartGet(Context c, String url) throws IOException, InterruptedException {
        if (url == null || url.isEmpty()) return null;
        return get(url, fanartKeys(c).toArray(new String[0]));
    }

    /** fanart.tv's small copy of a picture (a few KB), for the quality probe. */
    static String fanartPreview(String url) {
        return url == null ? "" : url.replace("/fanart/", "/preview/");
    }

    /**
     * A fanart.tv background of this title not yet on the wall, among its few most liked, picked at
     * random among them as {@link #freshStill} does: {@code id} and {@code url}, keyed {@code id@fa<n>}
     * in {@code seen} so it counts toward {@link #STILLS_PER_TITLE} and never comes twice. Null when none.
     */
    static JSONObject freshFanart(JSONArray backgrounds, Set<String> seen, String id) {
        List<JSONObject> ok = new ArrayList<>();
        List<Integer> likes = new ArrayList<>();
        for (int i = 0; backgrounds != null && i < backgrounds.length(); i++) {
            JSONObject b = backgrounds.optJSONObject(i);
            String url = b == null ? "" : str(b, "url"), fid = b == null ? "" : str(b, "id");
            if (fid.isEmpty() || !url.startsWith("https://") || !(url.endsWith(".jpg") || url.endsWith(".png"))) continue;
            int lk = number(str(b, "likes"));
            int at = 0;
            while (at < likes.size() && likes.get(at) >= lk) at++;
            ok.add(at, b);
            likes.add(at, lk);
        }
        List<JSONObject> fresh = new ArrayList<>();
        for (int i = 0; i < Math.min(5, ok.size()); i++) if (!already(seen, id, "@fa" + str(ok.get(i), "id"))) fresh.add(ok.get(i));
        if (fresh.isEmpty()) return null;
        return fresh.get(RND.nextInt(Math.min(3, fresh.size())));
    }

    /** fanart.tv's HD clear logo in English, else in the title's own language, the most liked; a PNG. Null when none. */
    static String fanartLogo(JSONArray logos, String original) {
        String best = null;
        int bestScore = -1;
        for (int i = 0; logos != null && i < logos.length(); i++) {
            JSONObject l = logos.optJSONObject(i);
            String url = l == null ? "" : str(l, "url"), lang = l == null ? "" : str(l, "lang");
            if (!url.startsWith("https://") || !url.endsWith(".png")
                    || !("en".equals(lang) || !lang.isEmpty() && lang.equals(original))) continue;
            int score = ("en".equals(lang) ? 1_000_000 : 0) + Math.min(number(str(l, "likes")), 999_999);
            if (score > bestScore) {
                bestScore = score;
                best = url;
            }
        }
        return best;
    }

    private static int number(String s) {
        try {
            return Math.max(0, Integer.parseInt(s.trim()));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** Whether fanart.tv takes {@code personal} (with the built-in project key beside it, if any). Off the main thread. */
    static boolean checkFanart(String personal) {
        try {
            List<String> h = fanartHeaders(Keys.FANART, personal);
            // The Matrix, which fanart.tv has art for; a key it refuses answers 401
            return get(FANART + "movies/603", h.toArray(new String[0])) != null;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    static int stillsShown(Set<String> seen, String id) {
        String prefix = id + "@", other = twin(id) + "@";
        int n = 0;
        for (String k : seen) if (k.startsWith(prefix) || k.startsWith(other)) n++;
        return n;
    }

    /**
     * The same title under Anime's name ({@code an:}) or Movies' ({@code tm:}): an anime film is on
     * TMDB's acclaimed and trending lists too, and with both sources on, a scene Anime had brought
     * came again through Movies, under a name the seen list didn't know.
     */
    static String twin(String id) {
        return id.startsWith("tm:") ? "an:" + id.substring(3) : id.startsWith("an:") ? "tm:" + id.substring(3) : id;
    }

    /** {@code id + what} already shown, under either source's name for the title. */
    static boolean already(Set<String> seen, String id, String what) {
        return seen.contains(id + what) || seen.contains(twin(id) + what);
    }

    /** "Trending this week · Film · 2025 · ★ 8.1": why it's on the wall, what it is, its year and its rating. */
    private static String cinemaLine(Context c, String label, String type, boolean anime, JSONObject r) {
        StringBuilder sb = new StringBuilder(label);
        if (!anime) sb.append(" · ").append(c.getString("movie".equals(type) ? R.string.cinema_film : R.string.cinema_series));
        String date = str(r, "movie".equals(type) ? "release_date" : "first_air_date");
        if (date.length() >= 4) sb.append(" · ").append(date, 0, 4);
        double vote = r.optDouble("vote_average", 0);
        if (vote >= 1) sb.append(" · ★ ").append(String.format(Locale.ROOT, "%.1f", vote));
        return sb.toString();
    }

    /** The TV's country for TMDB's cinema lists (where "now in cinemas" means this country's cinemas). */
    private static String region() {
        String cc = Locale.getDefault().getCountry();
        return cc != null && cc.length() == 2 ? cc.toUpperCase(Locale.ROOT) : "US";
    }

    /**
     * A film fits the list it came from: in cinemas means released in the last four months, coming
     * soon means not out yet; trending and series lists take anything.
     */
    static boolean fitsList(int list, String releaseDate, long now) {
        if (list != 1 && list != 2) return true;
        long released;
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            released = f.parse(releaseDate).getTime();
        } catch (java.text.ParseException | RuntimeException e) {
            return false;
        }
        long day = 86_400_000L;
        return list == 1 ? released <= now + day && released >= now - 120 * day : released > now - day;
    }

    /** Family (10751) or Kids (10762) among a title's genres. */
    static boolean familyFriendly(JSONArray genres) {
        for (int i = 0; genres != null && i < genres.length(); i++) {
            int g = genres.optInt(i);
            if (g == 10751 || g == 10762) return true;
        }
        return false;
    }

    /**
     * The best-rated scene with no words on it (TMDB gives such a picture no language), 16:9-ish and
     * at least {@code minW} wide; the wider of two equally liked. Null when there's none.
     */
    static String bestStill(JSONArray backdrops, int minW) {
        String best = null;
        double bestScore = -1;
        for (int i = 0; backdrops != null && i < backdrops.length(); i++) {
            JSONObject b = backdrops.optJSONObject(i);
            if (b == null || !b.isNull("iso_639_1") && !str(b, "iso_639_1").isEmpty()) continue;
            int w = b.optInt("width"), h = b.optInt("height");
            double ratio = h > 0 ? w / (double) h : 0;
            if (w < minW || ratio < 1.6 || ratio > 1.9 || str(b, "file_path").isEmpty()) continue;
            double score = b.optDouble("vote_average", 0) * 10 + Math.min(b.optInt("vote_count"), 20) + w / 4000.0;
            if (score > bestScore) {
                bestScore = score;
                best = str(b, "file_path");
            }
        }
        return best;
    }

    /** The title's logo in English, else in its own language; a PNG (TMDB's SVGs won't draw here). */
    static String bestLogo(JSONArray logos, String original) {
        String best = null;
        double bestScore = -1;
        for (int i = 0; logos != null && i < logos.length(); i++) {
            JSONObject l = logos.optJSONObject(i);
            String f = l == null ? "" : str(l, "file_path"), lang = l == null ? "" : str(l, "iso_639_1");
            if (!f.endsWith(".png") || !("en".equals(lang) || !lang.isEmpty() && lang.equals(original))) continue;
            double score = ("en".equals(lang) ? 100 : 0) + l.optDouble("vote_average", 0) * 5 + Math.min(l.optInt("vote_count"), 10);
            if (score > bestScore) {
                bestScore = score;
                best = f;
            }
        }
        return best;
    }

    /** A picture worth a big screen: not near black, not washed out or flat, and not soft. */
    static boolean showable(byte[] data) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0) return false;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= 240) o.inSampleSize *= 2;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (b == null) return false;
        try {
            return showable(b);
        } finally {
            b.recycle();
        }
    }

    /** {@link #showable(byte[])}, on a picture already made small (about 240 wide). */
    static boolean showable(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        if (w < 8 || h < 8) return false;
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        float[] y = new float[px.length];
        double sum = 0, sq = 0;
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            y[i] = (0.2126f * ((p >> 16) & 0xFF) + 0.7152f * ((p >> 8) & 0xFF) + 0.0722f * (p & 0xFF)) / 255f;
            sum += y[i];
            sq += y[i] * y[i];
        }
        double mean = sum / y.length, sd = Math.sqrt(Math.max(0, sq / y.length - mean * mean));
        // the edges' strength, from neighbour to neighbour: a soft or smeared frame has little
        double edge = 0;
        int n = 0;
        for (int yy = 0; yy < h - 1; yy++) {
            for (int x = 0; x < w - 1; x++) {
                int i = yy * w + x;
                edge += Math.abs(y[i] - y[i + 1]) + Math.abs(y[i] - y[i + w]);
                n++;
            }
        }
        edge /= n;
        return mean >= 0.09 && mean <= 0.88 && sd >= 0.09 && edge >= 0.018;
    }

    /** Files an interrupted run left behind, not in the index: deleted. */
    private static void sweep(File dir, JSONArray index) {
        Set<String> keep = new HashSet<>();
        for (int i = 0; i < index.length(); i++) {
            JSONObject o = index.optJSONObject(i);
            if (o == null) continue;
            keep.add(o.optString("file"));
            // a film's title logo goes with its picture
            keep.add(new File(o.optString("logo")).getName());
        }
        File[] fs = dir.listFiles((d, n) -> n.startsWith("g") && (n.endsWith(".jpg") || n.endsWith(".png") || n.endsWith(".tmp")));
        for (int i = 0; fs != null && i < fs.length; i++) if (!keep.contains(fs[i].getName())) //noinspection ResultOfMethodCallIgnored
            fs[i].delete();
    }

    /** Windows Spotlight: a few 4K photographs, a different few on every call. */
    private static List<JSONObject> spotlight(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        Locale loc = Locale.getDefault();
        String cc = loc.getCountry();
        if (cc == null || cc.length() != 2) cc = "US";
        String tag = loc.toLanguageTag();
        if (tag == null || tag.isEmpty() || "und".equals(tag)) tag = "en-US";
        String endpoint = "https://fd.api.iris.microsoft.com/v4/api/selection?placement=88000820&bcnt=4&fmt=json&country="
                + android.net.Uri.encode(cc) + "&locale=" + android.net.Uri.encode(tag);
        byte[] body = get(endpoint);
        JSONObject rsp = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONObject("batchrsp");
        JSONArray items = rsp == null ? null : rsp.optJSONArray("items");
        if ((items == null || items.length() == 0) && (!"US".equals(cc) || !"en-US".equals(tag))) {
            body = get(SPOTLIGHT);
            rsp = body == null ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONObject("batchrsp");
            items = rsp == null ? null : rsp.optJSONArray("items");
        }
        for (int i = 0; items != null && i < items.length() && out.size() < max; i++) {
            JSONObject ad = new JSONObject(items.getJSONObject(i).optString("item", "{}")).optJSONObject("ad");
            JSONObject img = ad == null ? null : ad.optJSONObject("landscapeImage");
            String url = img == null ? "" : img.optString("asset");
            if (!url.startsWith("https://")) continue;
            // the file name without its per-request prefix names the photograph
            String id = "s:" + url.replaceAll(".*/", "").replaceAll("^[0-9a-f]{8}-[0-9a-f-]+_", "");
            if (seen.contains(id)) continue;
            Thread.sleep(GAP_MS);
            byte[] data = get(url);
            if (data == null) continue;
            String where = ad.optString("iconHoverText").split("\r?\n")[0].trim();
            JSONObject e = file(c, dir, id, data, where.isEmpty() ? ad.optString("title") : where, story(ad.optString("description")),
                    credit(ad.optString("copyright")), "", "Windows Spotlight");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** The Bing archive: photographs from any day since 2010 not shown yet, chosen at random. */
    private static List<JSONObject> archive(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        if (max <= 0) return out;
        List<String[]> all = archiveList(c);
        List<String[]> fresh = new ArrayList<>();
        for (String[] a : all) if (!seen.contains(archiveId(a))) fresh.add(a);
        // every one of them seen: the archive starts over, so it never runs dry
        if (fresh.isEmpty() && !all.isEmpty()) {
            for (String[] a : all) seen.remove(archiveId(a));
            fresh.addAll(all);
        }
        Collections.shuffle(fresh, RND);
        for (int i = 0; i < fresh.size() && out.size() < max && i < max * 3; i++) {
            String[] a = fresh.get(i);
            String id = archiveId(a);
            Thread.sleep(GAP_MS);
            byte[] data = get(a[3]);
            if (data == null) continue;
            JSONObject e = file(c, dir, id, data, placeIn(a[1]), a[1], credit(a[2]), "",
                    "Bing  ·  " + (a[0].length() >= 4 ? a[0].substring(0, 4) : ""));
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** The same photograph as Bing's own feed names it, so the two sources never show it twice. */
    private static String archiveId(String[] a) {
        String ohr = a[4].replaceAll(".*OHR\\.([^_]+)_.*", "$1");
        return a[4].contains("OHR.") ? "bing:" + ohr : "a:" + a[0];
    }

    /**
     * The archive's list (date, title, credit, picture, Bing's own address), fetched once a month and
     * kept as plain lines: the list runs to megabytes, so it's read as a stream, never held whole.
     */
    private static List<String[]> archiveList(Context c) throws IOException {
        File f = new File(dir(c), ARCHIVE_LIST);
        if (!f.isFile() || f.length() == 0 || System.currentTimeMillis() - f.lastModified() > ARCHIVE_MS) {
            File tmp = new File(dir(c), ARCHIVE_LIST + ".tmp");
            HttpURLConnection con = (HttpURLConnection) new URL(ARCHIVE).openConnection();
            con.setRequestProperty("User-Agent", UA);
            con.setConnectTimeout(15_000);
            con.setReadTimeout(60_000);
            try {
                if (con.getResponseCode() == 200) {
                    int written = 0;
                    try (JsonReader r = new JsonReader(new InputStreamReader(con.getInputStream(), StandardCharsets.UTF_8));
                         Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                        r.beginArray();
                        while (r.hasNext()) {
                            String[] a = {"", "", "", "", ""};
                            r.beginObject();
                            while (r.hasNext()) {
                                String k = r.nextName();
                                if (r.peek() != JsonToken.STRING) {
                                    r.skipValue();
                                    continue;
                                }
                                String v = r.nextString().replace('\t', ' ').replace('\n', ' ');
                                switch (k) {
                                    case "date": a[0] = v; break;
                                    case "title": a[1] = v; break;
                                    case "copyright": a[2] = v; break;
                                    case "url": a[3] = v; break;
                                    case "bing_url": a[4] = v; break;
                                    default: break;
                                }
                            }
                            r.endObject();
                            if (a[3].startsWith("https://") && !a[1].isEmpty()) {
                                w.write(android.text.TextUtils.join("\t", a) + "\n");
                                written++;
                            }
                        }
                        r.endArray();
                    }
                    if (written <= 0 || !tmp.renameTo(f)) //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                }
            } catch (IOException | RuntimeException e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                // out of reach this time: last month's list still serves
                if (!f.isFile()) throw e instanceof IOException ? (IOException) e : new IOException(e);
            } finally {
                con.disconnect();
            }
        }
        List<String[]> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                String[] a = line.split("\t", -1);
                if (a.length == 5) out.add(a);
            }
        }
        return out;
    }

    /** Bing's photograph of the day, from one market a run, in turn. */
    private static List<JSONObject> bing(Context c, File dir, Set<String> seen, int max)
            throws IOException, JSONException, InterruptedException {
        List<JSONObject> out = new ArrayList<>();
        SharedPreferences p = prefs(c);
        int turn = p.getInt("gallery_market", 0);
        p.edit().putInt("gallery_market", turn + 1).apply();
        String mkt = MARKETS[Compat.mod(turn, MARKETS.length)];
        byte[] body = get("https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=8&mkt=" + mkt);
        if (body == null) return out;
        JSONArray imgs = new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONArray("images");
        int reqW = is4k(c) ? W_4K : Perf.light(c) ? W : W_HD_KB, reqH = is4k(c) ? H_4K : Perf.light(c) ? H : H_HD_KB;
        for (int i = 0; imgs != null && i < imgs.length() && out.size() < max; i++) {
            JSONObject o = imgs.getJSONObject(i);
            String base = o.optString("urlbase");
            // the same photograph runs in many countries under different ids: its name says which
            String id = "bing:" + base.replaceAll(".*OHR\\.([^_]+)_.*", "$1");
            if (base.isEmpty() || seen.contains(id)) continue;
            Thread.sleep(1_000);
            byte[] data = get("https://www.bing.com" + base + "_UHD.jpg&w=" + reqW + "&h=" + reqH + "&rs=1&c=4");
            if (data == null) continue;
            String copy = o.optString("copyright");
            int paren = copy.lastIndexOf(" (");
            String where = paren > 0 ? copy.substring(0, paren).trim() : copy;
            String who = paren > 0 ? credit(copy.substring(paren + 2).replace(")", "")) : "";
            JSONObject e = file(c, dir, id, data, Daily.place(where, where), where, who, "", "Bing");
            if (e != null) {
                seen.add(id);
                out.add(e);
            }
        }
        return out;
    }

    /** A few whole sentences, at most about 220 characters: something to read while the picture is up. */
    private static String story(String s) {
        s = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        if (s.length() <= 220) return s;
        int end = -1;
        for (int i = s.indexOf(". "); i > 0 && i < 220; i = s.indexOf(". ", i + 1)) end = i + 1;
        return end > 40 ? s.substring(0, end) : cut(s, 220);
    }

    /** Where a Bing title says the photograph was taken ("… in the Rio Grande Valley of Texas"), else the title itself. */
    private static String placeIn(String title) {
        int comma = title.lastIndexOf(", "), in = title.lastIndexOf(" in "), prev = comma > 0 ? title.lastIndexOf(", ", comma - 1) : -1;
        String p = in > 0 ? title.substring(in + 4) : comma > 0 ? title.substring(prev < 0 ? 0 : prev + 2) : title;
        p = p.replaceFirst("^the ", "The ").trim();
        return cut(p.isEmpty() ? title : Character.toUpperCase(p.charAt(0)) + p.substring(1), 60);
    }

    /** A photographer's credit without the copyright sign. */
    private static String credit(String s) {
        return cut(s.replace("©", "").replaceAll("\\s+", " ").trim(), 40);
    }

    /** Crops the photograph to the TV, files it, and returns its index entry; null if it won't decode. */
    private static JSONObject file(Context c, File dir, String id, byte[] data, String place, String line, String author,
                                   String license, String region) throws IOException, JSONException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0) return null;
        // a small TV (light mode, or about 2 GB and less) works in 16-bit colour here, half the memory
        // while an app may be playing behind: home shows the photograph in 16-bit there anyway. In
        // light mode each is kept at its own screen's size too (never above 1080p)
        boolean light = Perf.light(c), thrifty = DailyJob.small(c);
        int fw = W, fh = H;
        if (light) {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            fw = Math.max(1, Math.min(W, Math.max(dm.widthPixels, dm.heightPixels)));
            fh = Math.max(1, Math.min(H, Math.min(dm.widthPixels, dm.heightPixels)));
        } else if (is4k(c) && o.outWidth >= W_4K && o.outHeight >= H_4K) {
            fw = W_4K;
            fh = H_4K;
        } else if (o.outWidth >= W_HD_KB && o.outHeight >= H_HD_KB) {
            fw = W_HD_KB;
            fh = H_HD_KB;
        }
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= fw && o.outHeight / (o.inSampleSize * 2) >= fh) o.inSampleSize *= 2;
        Bitmap fit = null;
        try {
            fit = Bitmap.createBitmap(fw, fh, thrifty ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
            // in 16-bit, decoded in strips at full colour and dithered in: decoded straight to 16 bits,
            // a sky's bands would be in the file for good
            if (!thrifty || !strips(data, o.inSampleSize, fit)) {
                if (thrifty) o.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (b == null) {
                    fit.recycle();
                    return null;
                }
                float s = Math.max(fw / (float) b.getWidth(), fh / (float) b.getHeight());
                Matrix m = new Matrix();
                m.setScale(s, s);
                m.postTranslate((fw - b.getWidth() * s) / 2f, (fh - b.getHeight() * s) / 2f);
                new Canvas(fit).drawBitmap(b, m, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
                b.recycle();
            }
        } catch (OutOfMemoryError e) {
            // the job shares the home screen's process: skip this one rather than take Aura down
            if (fit != null && !fit.isRecycled()) fit.recycle();
            return null;
        }
        String name = "g" + Integer.toHexString(id.hashCode()) + "_" + System.currentTimeMillis() + ".jpg";
        File out = new File(dir, name), tmp = new File(dir, name + ".tmp");
        boolean compressed;
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            compressed = fit.compress(Bitmap.CompressFormat.JPEG, 92, fo);
        }
        if (!compressed || tmp.length() == 0 || !tmp.renameTo(out)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            fit.recycle();
            throw new IOException("couldn't file " + out);
        }
        JSONObject e = new JSONObject();
        e.put("id", id);
        e.put("file", name);
        e.put("path", out.getAbsolutePath());
        e.put("day", "");
        e.put("added", System.currentTimeMillis());
        e.put("place", place);
        e.put("region", region);
        e.put("line", line);
        e.put("author", author);
        e.put("license", license);
        e.put("mood", Daily.mood(fit));
        e.put("accent", String.format(Locale.ROOT, "#%06X", AppRepo.colorOf(new BitmapDrawable(c.getResources(), fit)) & 0xFFFFFF));
        fit.recycle();
        return e;
    }

    /** The photograph cropped to fill {@code fit}, drawn in strips (see {@link Backdrop#bands}); false if it can't be read that way. */
    private static boolean strips(byte[] data, int sample, Bitmap fit) {
        BitmapRegionDecoder rd = null;
        try {
            rd = BitmapRegionDecoder.newInstance(data, 0, data.length, false);
            int iw = rd.getWidth(), ih = rd.getHeight(), fw = fit.getWidth(), fh = fit.getHeight();
            float s = Math.max(fw / (float) iw, fh / (float) ih);
            Matrix m = new Matrix();
            m.setScale(s, s);
            m.postTranslate((fw - iw * s) / 2f, (fh - ih * s) / 2f);
            return Backdrop.bands(rd, sample, m, fit);
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            if (rd != null) rd.recycle();
        }
    }

    // ---- network and text ----------------------------------------------------------------------

    private static byte[] get(String url) throws IOException, InterruptedException {
        return get(url, (String) null);
    }

    /** With {@code unsplash}, the request carries that Unsplash key, as its API asks. */
    private static byte[] get(String url, String unsplash) throws IOException, InterruptedException {
        return get(url, unsplash == null ? new String[0] : new String[]{"Authorization", "Client-ID " + unsplash, "Accept-Version", "v1"});
    }

    /** With {@code headers}, header names and values in turn. */
    private static byte[] get(String url, String[] headers) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestProperty("User-Agent", UA);
            for (int i = 0; i + 1 < headers.length; i += 2) con.setRequestProperty(headers[i], headers[i + 1]);
            con.setConnectTimeout(15_000);
            con.setReadTimeout(30_000);
            try {
                int code = con.getResponseCode();
                if (code == 429 || code == 503) {
                    if (attempt >= 2) throw new IOException("rate limited");
                    Thread.sleep(20_000L * (attempt + 1));
                    continue;
                }
                if (code == 404 || code == 400) return null;
                if (code != 200) throw new IOException("HTTP " + code);
                if (con.getContentLengthLong() > (8L << 20)) return null;
                try (InputStream in = con.getInputStream()) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[16 * 1024];
                    for (int n; (n = in.read(buf)) > 0; ) {
                        // the flag stays set so the whole import winds down, not just this download
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                        // held whole in the home screen's own memory: a picture this big (Wallhaven
                        // sends originals) is passed over like one that's gone, and the rest still come
                        if (bo.size() + n > 8 << 20) return null;
                        bo.write(buf, 0, n);
                    }
                    return bo.toByteArray();
                }
            } finally {
                con.disconnect();
            }
        }
    }

    private static String cut(String s, int max) {
        if (s.length() <= max) return s;
        int sp = s.lastIndexOf(' ', max - 1);
        return s.substring(0, sp > max / 2 ? sp : max - 1).trim() + "…";
    }

    // ---- index ---------------------------------------------------------------------------------

    private static File dir(Context c) {
        return new File(c.getFilesDir(), DIR);
    }

    /**
     * Its own file: the seen list runs to thousands of names, and the shared "aura" file is rewritten
     * whole on every write (each Home press's timing among them).
     */
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("gallery", Context.MODE_PRIVATE);
    }

    private static Set<String> seen(Context c) {
        return new HashSet<>(prefs(c).getStringSet("gallery_seen", new HashSet<>()));
    }

    private static void saveSeen(Context c, Set<String> seen) {
        if (seen.size() > SEEN_MAX) {
            List<String> l = new ArrayList<>(seen);
            Collections.shuffle(l, RND);
            seen = new HashSet<>(l.subList(0, SEEN_MAX));
        }
        prefs(c).edit().putStringSet("gallery_seen", seen).apply();
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = i.read(buf)) > 0; ) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static JSONArray readIndex(Context c) {
        File f = new File(dir(c), INDEX);
        if (!f.isFile()) return new JSONArray();
        try {
            return new JSONArray(read(new FileInputStream(f)));
        } catch (IOException | JSONException e) {
            return new JSONArray();
        }
    }

    /**
     * Photographs a run brings: at least one from every source that is on. Six a run shared out
     * between ten sources gave four of them nothing each time, and each its turn only every other run.
     */
    static int perRun(int sources, int kept) {
        return Math.max(kept < 12 ? PER_RUN * 2 : PER_RUN, sources);
    }

    /**
     * Photographs kept on the TV: {@link #KEEP}, and room for eight from each source once there are
     * more than six. Forty-eight shared between ten sources left each four or five, and the wall
     * went round the same few dozen many times a day.
     */
    static int keep(int sources) {
        return Math.min(KEEP_MAX, Math.max(KEEP, sources * 8));
    }

    /** Newest first, at most {@link #KEEP} (plus any pinned favorite); photographs that fall off the end are deleted. */
    static JSONArray prune(JSONArray index, Set<String> pinned) {
        return prune(index, pinned, KEEP);
    }

    /** Newest first, at most {@code keep} (plus any pinned favorite); photographs that fall off the end are deleted. */
    static JSONArray prune(JSONArray index, Set<String> pinned, int keep) {
        List<JSONObject> all = new ArrayList<>();
        for (int i = 0; i < index.length(); i++) if (index.optJSONObject(i) != null) all.add(index.optJSONObject(i));
        Collections.sort(all, (a, b) -> Long.compare(b.optLong("added"), a.optLong("added")));
        JSONArray out = new JSONArray();
        int keptUnpinned = 0;
        for (int i = 0; i < all.size(); i++) {
            JSONObject o = all.get(i);
            String p = o.optString("path");
            boolean isPinned = pinned != null && pinned.contains(p);
            if (isPinned || keptUnpinned < keep) {
                out.put(o);
                if (!isPinned) keptUnpinned++;
            } else {
                //noinspection ResultOfMethodCallIgnored
                new File(p).delete();
            }
        }
        return out;
    }

    private static void write(Context c, JSONArray index) throws IOException {
        File f = new File(dir(c), INDEX), tmp = new File(dir(c), INDEX + ".tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            fo.write(index.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) throw new IOException("couldn't write the index");
    }
}

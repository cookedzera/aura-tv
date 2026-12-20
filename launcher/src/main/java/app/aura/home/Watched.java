package app.aura.home;

import android.content.Context;
import android.content.Intent;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * What you watched, as the apps themselves said while they played (their media sessions, which
 * {@link MediaWatch} hears): the title, the app, how far in and how long, and a small copy of the
 * picture. Fire TV has no Watch Next list for Aura to read, older Android TVs neither, and many apps
 * never fill it: this is Continue watching from any app that plays through Android's media
 * sessions (Netflix, Prime Video and YouTube among them).
 *
 * Only what's long enough to be a programme (12 minutes or more) from apps that aren't for music or
 * books, unfinished, and from the last four days. The last twelve are kept, on the TV only.
 */
final class Watched {
    private static final String KEY = "watched", DIR = "watched";
    private static final long KEEP_MS = 4 * 86_400_000L, MIN_LENGTH = 12 * 60_000L;
    private static final int KEEP = 12;
    /** A music or spoken-word app (by {@link PlayerApps}, or as the app files itself): listened to, not watched. */
    static boolean listening(Context c, String pkg) {
        return pkg != null && (PlayerApps.isMusic(pkg) || "music".equals(Categories.kind(c, pkg)));
    }

    private static final ExecutorService IO = Compat.background("watched", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    /** The last write, so a session reporting every few seconds doesn't rewrite the list each time. */
    private static String lastKey;
    private static long lastAt;
    private static boolean lastPartway;

    private Watched() { }

    /**
     * {@link MediaWatch} heard a playback report: noted if it's a programme. Main thread; the list and
     * the picture are written behind it.
     */
    static synchronized void note(Context ctx, MediaWatch.Playing p, long length, long position) {
        if (ctx == null || p == null || p.pkg == null || PlayerApps.isPlaceholderTitle(p.pkg, p.title)) return;
        if (length < MIN_LENGTH || position <= 0 || listening(ctx, p.pkg) || p.pkg.equals(ctx.getPackageName())) return;
        String owner = Profiles.current(ctx);
        String key = owner + "|" + p.pkg + "|" + Continue.key(p.title);
        long now = System.currentTimeMillis();
        boolean partway = Continue.progressOf(position, length) > 0f;
        // a minute apart at most while it plays: enough to resume within a minute of where you were,
        // while crossing into or out of the list (past 2%, or finished past 95%) is written at once
        if (key.equals(lastKey) && partway == lastPartway && now - lastAt < 60_000) return;
        lastKey = key;
        lastAt = now;
        lastPartway = partway;
        final Context c = ctx.getApplicationContext();
        final String pkg = p.pkg, title = p.title.trim(), by = p.by;
        final String mediaId = PlayerApps.isYoutube(pkg) && Continue.isYoutubeVideoId(p.mediaId) ? p.mediaId : null;
        final Bitmap art = p.art;
        IO.execute(() -> {
            if (owner.equals(Profiles.current(c))) write(c, owner, pkg, title, by, mediaId, length, position, now, art);
        });
    }

    /**
     * The list and its pictures are written under this lock, never the class's own: {@link #note}
     * (on the main thread) used to wait behind a picture being saved.
     */
    private static final Object FILE = new Object();

    private static void write(Context c, String owner, String pkg, String title, String by, String mediaId, long length, long position,
                              long at, Bitmap art) {
        synchronized (FILE) {
            if (Profiles.exists(c, owner)) writeNow(c, owner, pkg, title, by, mediaId, length, position, at, art);
        }
    }

    private static void writeNow(Context c, String owner, String pkg, String title, String by, String mediaId, long length, long position,
                                 long at, Bitmap art) {
        try {
            JSONArray old = list(c, owner), out = new JSONArray();
            String key = pkg + "|" + Continue.key(title);
            String pic = null;
            String oldVid = null;
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.getJSONObject(i);
                if (key.equals(o.optString("pkg") + "|" + Continue.key(o.optString("title")))) {
                    pic = o.optString("art", null);
                    oldVid = o.optString("vid", null);
                }
            }
            if (art != null && pic == null) pic = savePicture(c, owner, key, art);
            String vid = mediaId != null ? mediaId : oldVid;
            JSONObject e = new JSONObject().put("pkg", pkg).put("title", title).put("by", by != null ? by : "")
                    .put("length", length).put("position", position).put("at", at);
            if (pic != null) e.put("art", pic);
            if (vid != null && !vid.isEmpty()) e.put("vid", vid);
            out.put(e);
            Set<String> kept = new HashSet<>();
            kept.add(key);
            for (int i = 0; i < old.length() && out.length() < KEEP; i++) {
                JSONObject o = old.getJSONObject(i);
                String k = o.optString("pkg") + "|" + Continue.key(o.optString("title"));
                if (kept.add(k) && at - o.optLong("at") < KEEP_MS) out.put(o);
            }
            Prefs.of(c, owner).edit().putString(KEY, out.toString()).apply();
            tidy(c, owner, out);
        } catch (JSONException e) {
            Trouble.caught("watched", e);
        }
    }

    /** A small copy of the picture: wide enough for a stack card, kept beside the list. */
    private static File pictures(Context c, String owner) {
        return new File(c.getFilesDir(), Profiles.MAIN.equals(owner) ? DIR : DIR + "_" + owner);
    }

    private static String savePicture(Context c, String owner, String key, Bitmap art) {
        if (art.isRecycled() || art.getWidth() <= 0 || art.getHeight() <= 0) return null;
        File dir = pictures(c, owner);
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        File f = new File(dir, Integer.toHexString(key.hashCode()) + ".jpg");
        File part = new File(f.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            int w = Math.min(640, art.getWidth()), h = Math.max(1, Math.round(art.getHeight() * (w / (float) art.getWidth())));
            Bitmap small = w == art.getWidth() ? art : Bitmap.createScaledBitmap(art, w, h, true);
            small.compress(Bitmap.CompressFormat.JPEG, 82, out);
            if (small != art) small.recycle();
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            return null;
        }
        if (!part.renameTo(f) && (!f.delete() || !part.renameTo(f))) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            return null;
        }
        return f.getName();
    }

    /** Pictures of titles no longer on the list go. */
    private static void tidy(Context c, String owner, JSONArray list) {
        File[] files = pictures(c, owner).listFiles();
        if (files == null) return;
        Set<String> keep = new HashSet<>();
        for (int i = 0; i < list.length(); i++) {
            String a = list.optJSONObject(i) != null ? list.optJSONObject(i).optString("art", "") : "";
            if (!a.isEmpty()) keep.add(a);
        }
        //noinspection ResultOfMethodCallIgnored
        for (File f : files) if (!keep.contains(f.getName())) f.delete();
    }

    static void dropProfile(Context c, String owner) {
        if (Profiles.MAIN.equals(owner) || !owner.matches("[a-zA-Z0-9_-]+")) return;
        Context app = c.getApplicationContext();
        IO.execute(() -> {
            synchronized (FILE) {
                if (Profiles.exists(app, owner)) return;
                Prefs.of(app, owner).edit().remove(KEY).apply();
                tidy(app, owner, new JSONArray());
            }
        });
    }

    private static JSONArray list(Context c, String owner) {
        try {
            return new JSONArray(Prefs.of(c, owner).getString(KEY, "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    /**
     * Up to {@code max} things you're partway through, newest first, as cards: what Watch Next would
     * have said, had the app told it. Leaves out titles in {@code skip} ({@link Continue#key}s), apps
     * no longer installed and anything nearly finished. Off the main thread.
     */
    static List<Continue.Item> recent(Context c, Set<String> skip, int max) {
        return recent(c, skip, max, null);
    }

    /** The same, for one app only ({@code only}), or every app (null). */
    static List<Continue.Item> recent(Context c, Set<String> skip, int max, String only) {
        return recent(c, skip, max, only, true);
    }

    static List<Continue.Item> recent(Context c, Set<String> skip, int max, String only, boolean artwork) {
        List<Continue.Item> out = new ArrayList<>();
        String owner = Profiles.current(c);
        JSONArray a = list(c, owner);
        long now = System.currentTimeMillis();
        for (int i = 0; i < a.length() && out.size() < max; i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String pkg = o.optString("pkg"), title = o.optString("title");
            if (only != null && !only.equals(pkg)) continue;
            long length = o.optLong("length"), position = o.optLong("position");
            if (now - o.optLong("at") > KEEP_MS || length <= 0 || !HomeKeys.allowed(c, pkg)
                    || skip != null && skip.contains(Continue.key(title))) continue;
            float progress = Continue.progressOf(position, length);
            // just started, or as good as watched: not something to come back to
            if (progress <= 0f) continue;
            Intent deep = PlayerApps.isYoutube(pkg) ? Continue.youtubeVideoIntent(c, pkg, o.optString("vid", null)) : null;
            Intent open = deep;
            if (open == null) open = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (open == null) open = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (open == null) continue;
            Continue.Item it = new Continue.Item();
            it.title = title;
            it.pkg = pkg;
            it.intent = open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            it.appOnly = deep == null;
            it.progress = progress;
            long left = Math.max(1, (length - position) / 60_000);
            it.leftMin = left;
            String by = Continue.cleanDesc(title, o.optString("by", ""));
            if (by != null) it.desc = by;
            it.sub = (by != null ? by + "  ·  " : "") + Continue.timeLeft(left);
            String pic = o.optString("art", "");
            if (!artwork && !pic.isEmpty() && pic.equals(new File(pic).getName()))
                it.localArt = new File(pictures(c, owner), pic).getPath();
            if (artwork && !pic.isEmpty()) {
                it.art = Continue.picture(new File(pictures(c, owner), pic).getPath(), 320);
            }
            out.add(it);
        }
        return out;
    }

    private static final java.util.regex.Pattern EPISODE =
            java.util.regex.Pattern.compile("\\bS\\s*0*(\\d+)\\W{0,5}E\\s*0*(\\d+)\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    private static String episode(String text) {
        java.util.regex.Matcher m = text == null ? null : EPISODE.matcher(text);
        return m != null && m.find() ? m.group(1) + "x" + m.group(2) : null;
    }

    /**
     * {@code heard} is an episode {@code listed} already has: some players (SonyLIV) name only the episode
     * while they play, "S21 E16 Power Tower", and list it under its show in Watch Next.
     */
    static boolean alreadyListed(Continue.Item heard, List<Continue.Item> listed) {
        String one = episode(heard.title);
        if (one == null) return false;
        for (Continue.Item it : listed) {
            if (heard.pkg == null || !heard.pkg.equals(it.pkg)) continue;
            String other = episode(it.title);
            if (other == null) other = episode(it.sub);
            if (one.equals(other)) return true;
        }
        return false;
    }

    /** Settings → forget what was watched (with the stack's other learning). */
    static void forget(Context c) {
        synchronized (Watched.class) {
            lastKey = null;
            lastAt = 0;
            lastPartway = false;
        }
        synchronized (FILE) {
            String owner = Profiles.current(c);
            Prefs.of(c, owner).edit().remove(KEY).apply();
            tidy(c, owner, new JSONArray());
        }
    }
}

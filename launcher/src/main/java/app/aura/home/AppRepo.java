package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Installed apps (TV apps first, phone-style apps as a fallback) and the user's dock order. */
final class AppRepo {
    static final class App {
        String pkg, label;
        /**
         * Its banner and icon as read. Light mode lets both go behind a video where Aura's saved copy
         * can bring them back ({@link #letGo}): what may run after that reads {@link #banner()} and
         * {@link #icon()}, which read them back.
         */
        volatile Drawable banner, icon;
        int color;
        Intent launch;
        /** Your own picture for its tile, sent from the phone (see {@link Art}); null for its own art. */
        Bitmap art;
        /** Installed since Aura was set up and not opened yet: its tile wears a small dot. */
        boolean fresh;
        /** Its category and activity, and where its package lives (a new path after each update): for the saved copy. */
        String category, cls, src;
        /** Its banner was read for Light mode: only as sharp as its tile, and 16-bit where nothing on it is transparent. */
        boolean light;
        /** The densities its saved copies were kept at (see {@link AppRepo#save}); -1 while it has none. */
        volatile int bannerAt = -1, iconAt = -1;
        /** Let go behind a video, or deferred on a large saved start until first wanted: read back from the saved copy on demand. */
        private volatile boolean bannerGone, iconGone;
        /** Bumped on {@link #letGo} so an off-lock {@link #readBack} never overwrites a concurrent letGo. */
        private int letGoEpoch;

        void deferSaved(boolean hasBanner, boolean hasIcon) {
            bannerGone = hasBanner;
            iconGone = hasIcon;
        }

        /** Its banner, null when it has none; read back from Aura's saved copy (or the app) if it was let go. */
        Drawable banner() {
            Drawable d = banner;
            if (d != null) return d;
            // read again after the word: a read-back landing in between puts the picture back before clearing it
            return bannerGone ? readBack(true) : banner;
        }

        /** Its icon, null when it has none; read back from Aura's saved copy (or the app) if it was let go. */
        Drawable icon() {
            Drawable d = icon;
            if (d != null) return d;
            return iconGone ? readBack(false) : icon;
        }

        /** Saved PNG icons lose adaptive layers. Read the original on the logo worker when needed. */
        Drawable originalIcon() {
            Context c = appContext;
            return c != null ? fromPackage(c, false) : null;
        }

        /** It has a banner, held now or let go for a while; read again after the word, as {@link #banner()} does. */
        boolean hasBanner() {
            return banner != null || bannerGone || banner != null;
        }

        /** Its banner or icon was let go and isn't back yet. */
        boolean gone() {
            return bannerGone || iconGone;
        }

        /**
         * Lets go of its banner and, unless {@code keepIcon}, its icon, where Aura's saved copy can
         * bring them back: nothing else of the app's needs them once its tiles are painted. False when
         * nothing went.
         */
        synchronized boolean letGo(boolean keepIcon) {
            Context c = appContext;
            if (c == null) return false;
            File dir = new File(c.getFilesDir(), SAVED);
            boolean went = false;
            // gone is said before the picture goes: whoever finds it missing knows to read it back
            if (banner != null && bannerAt >= 0 && new File(dir, pkg + ".b.png").isFile()) {
                bannerGone = true;
                banner = null;
                went = true;
            }
            if (!keepIcon && icon != null && iconAt >= 0 && new File(dir, pkg + ".i.png").isFile()) {
                iconGone = true;
                icon = null;
                went = true;
            }
            if (went || bannerGone || (!keepIcon && iconGone)) letGoEpoch++;
            return went;
        }

        /**
         * The banner or icon let go, read back from the saved copy, else from the app's own package.
         * Once a picture is read it stays; with no room to read it now, it's tried again when next wanted.
         */
        private Drawable readBack(boolean wantBanner) {
            int epoch;
            int at;
            synchronized (this) {
                if (wantBanner ? !bannerGone : !iconGone) return wantBanner ? banner : icon;
                epoch = letGoEpoch;
                at = wantBanner ? bannerAt : iconAt;
            }
            Context c = appContext;
            Drawable d = null;
            if (c != null) {
                try {
                    Resources res = c.getResources();
                    File f = new File(new File(c.getFilesDir(), SAVED), pkg + (wantBanner ? ".b.png" : ".i.png"));
                    d = picture(res, f, at, wantBanner && light);
                    if (d == null) d = fromPackage(c, wantBanner);
                    if (wantBanner && Perf.light(c)) d = slim(res, d);
                } catch (OutOfMemoryError e) {
                    return null;
                }
            }
            synchronized (this) {
                if (letGoEpoch != epoch) return d;
                if (wantBanner ? !bannerGone : !iconGone) return wantBanner ? banner : icon;
                // the picture before the word: whoever finds it back reads it as it is
                if (wantBanner) {
                    banner = d;
                    bannerGone = false;
                } else {
                    icon = d;
                    iconGone = false;
                }
            }
            return d;
        }

        /** Its banner or icon read from its own package, as {@link AppRepo#load} reads them; null when it can't be. */
        private Drawable fromPackage(Context c, boolean wantBanner) {
            if (cls == null) return null;
            try {
                PackageManager pm = c.getPackageManager();
                ActivityInfo ai = pm.getActivityInfo(new android.content.ComponentName(pkg, cls), 0);
                Resources res = c.getResources();
                float density = res.getDisplayMetrics().density;
                int at = bannerDensity(density, wantBanner && light);
                if (wantBanner) return fitBanner(res, loadBannerHighRes(pm, ai, at), at);
                int resId = ai.getIconResource();
                Drawable d = resId != 0 ? forDensity(pm, ai.applicationInfo, resId, at) : null;
                return fitIcon(res, d != null ? d : ai.loadIcon(pm), at);
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                return null;
            }
        }
    }

    /** Aura's own context, for reading back what apps let go behind a video. */
    private static volatile Context appContext;

    private static void remember(Context c) {
        if (c != null) appContext = c.getApplicationContext();
    }

    private static final List<String> DEFAULT_DOCK = Arrays.asList(
            "io.gh.reisxd.tizentube.cobalt", "com.netflix.ninja", "com.amazon.amazonvideo.livingroom",
            "in.startv.hotstar", "com.sonyliv", "com.google.android.youtube.tv", "app.netmirror.newtv");

    private AppRepo() { }

    /**
     * Every app with a home-screen entry (its TV entry when it has one), each with its name, its
     * banner and icon as sharp as the tiles need (see {@link #bannerDensity}), and its colour. Reading
     * an app's pictures from its own package is the slow part, worst just after the TV starts, when
     * every app's files are cold: it's done on a few threads at once, behind the screen. An app whose
     * package can't be read is left out, rather than leaving the whole grid empty. Off the main thread.
     */
    static List<App> load(Context c) {
        return load(c, null);
    }

    static List<App> load(Context c, List<App> saved) {
        remember(c);
        PackageManager pm = c.getPackageManager();
        Resources res = c.getResources();
        boolean light = Perf.light(c);
        float density = res.getDisplayMetrics().density;
        int bannerDensity = bannerDensity(density, light), iconDensity = bannerDensity(density, false);
        Map<String, ResolveInfo> found = new LinkedHashMap<>();
        Map<String, String> category = new HashMap<>();
        for (String cat : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            List<ResolveInfo> resolved;
            try {
                resolved = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0);
            } catch (RuntimeException e) {
                Trouble.caught("queryIntentActivities", e);
                continue;
            }
            if (resolved == null) continue;
            for (ResolveInfo ri : resolved) {
                if (ri == null || ri.activityInfo == null || ri.activityInfo.applicationInfo == null) continue;
                // hide OEM activities guarded by a permission Aura does not hold (e.g. Fire OS 8 profile picker)
                String perm = ri.activityInfo.permission;
                if (perm != null && !perm.isEmpty() && !Compat.granted(c, perm)) continue;
                String appPerm = ri.activityInfo.applicationInfo.permission;
                if (appPerm != null && !appPerm.isEmpty() && !Compat.granted(c, appPerm)) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(c.getPackageName()) || found.containsKey(pkg)) continue;
                if (!openable(c, pm, ri.activityInfo)) continue;
                found.put(pkg, ri);
                category.put(pkg, cat);
            }
        }
        // The saved grid already has artwork and category data. Confirm all launch
        // targets first. Avoid opening a second copy of every icon, banner and custom
        // image just to discard them once the main thread compares the two lists.
        if (matchesSaved(pm, found, category, saved, light)) return saved;
        boolean quiet = hasSaved(c);
        int threads = quiet ? 1 : Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1));
        int prio = quiet ? android.os.Process.THREAD_PRIORITY_BACKGROUND : android.os.Process.THREAD_PRIORITY_DEFAULT;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads, r -> new SafeThread(() -> {
            // Only the cold first read (no saved index yet) elevates to normal priority so the dock fills;
            // once a saved index is on disk, the background rescan yields CPU to home startup.
            android.os.Process.setThreadPriority(prio);
            r.run();
        }, "apps"));
        List<java.util.concurrent.Future<App>> made = new ArrayList<>();
        for (Map.Entry<String, ResolveInfo> e : found.entrySet()) {
            final ResolveInfo ri = e.getValue();
            final String cat = category.get(e.getKey());
            made.add(pool.submit(() -> make(pm, res, ri, cat, bannerDensity, iconDensity, light)));
        }
        List<App> list = new ArrayList<>();
        try {
            for (java.util.concurrent.Future<App> f : made) {
                try {
                    App a = f.get();
                    if (a != null) list.add(a);
                } catch (java.util.concurrent.ExecutionException e) {
                    // one app's package couldn't be read (being updated, or broken): the rest still come
                    Trouble.caught("reading an app", e.getCause());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        for (App a : list) a.art = Art.load(c, a.pkg);
        NewApps.mark(c, list);
        Categories.warm(c, list);
        Collator col = Collator.getInstance();
        java.util.Collections.sort(list, (a, b) -> col.compare(a.label, b.label));
        return list;
    }

    /**
     * The density to read banners at: the smallest whose banner (as many pixels wide as its dpi: an
     * xhdpi one is 320) covers the focused tile, 148 dp grown by a tenth. Light mode settles for 95 %
     * of that, hdpi on a 720p screen and xhdpi at 1080p: a tile is painted at its resting size, and
     * only the GPU enlarges it on focus.
     */
    static int bannerDensity(float density, boolean light) {
        float w = 148f * 1.1f * density * (light ? 0.95f : 1f);
        if (light && w <= DisplayMetrics.DENSITY_HIGH) return DisplayMetrics.DENSITY_HIGH;
        if (w <= DisplayMetrics.DENSITY_XHIGH) return DisplayMetrics.DENSITY_XHIGH;
        if (w <= DisplayMetrics.DENSITY_XXHIGH) return DisplayMetrics.DENSITY_XXHIGH;
        return DisplayMetrics.DENSITY_XXXHIGH;
    }

    static boolean matchesSaved(PackageManager pm, Map<String, ResolveInfo> found,
                                Map<String, String> categories, List<App> saved, boolean light) {
        if (saved == null || saved.isEmpty() || found.size() != saved.size()) return false;
        java.util.Set<String> checked = new java.util.HashSet<>();
        try {
            for (App a : saved) {
                ResolveInfo ri = found.get(a.pkg);
                if (ri == null || !checked.add(a.pkg) || (a.light && !light) || a.src == null || a.src.isEmpty()
                        || !a.src.equals(ri.activityInfo.applicationInfo.sourceDir)
                        || !ri.activityInfo.name.equals(a.cls) || !categories.get(a.pkg).equals(a.category)
                        || !String.valueOf(ri.loadLabel(pm)).trim().equals(a.label)) return false;
            }
        } catch (RuntimeException unreadable) {
            return false;
        }
        return true;
    }

    private static App make(PackageManager pm, Resources res, ResolveInfo ri, String category, int bannerDensity,
                            int iconDensity, boolean light) {
        ActivityInfo ai = ri.activityInfo;
        App a = new App();
        a.pkg = ai.packageName;
        a.label = String.valueOf(ri.loadLabel(pm)).trim();
        a.banner = fitBanner(res, loadBannerHighRes(pm, ai, bannerDensity), bannerDensity);
        a.icon = fitIcon(res, loadIconHighRes(pm, ri, ai, iconDensity), iconDensity);
        a.color = colorOf(res, a.banner != null ? a.banner : a.icon);
        if (light) a.banner = slim(res, a.banner);
        a.light = light;
        a.category = category;
        a.cls = ai.name;
        // never null, so a list read now and the saved one compare alike
        a.src = ai.applicationInfo.sourceDir != null ? ai.applicationInfo.sourceDir : "";
        a.launch = launchFor(a.pkg, a.cls, category);
        return a;
    }

    // Discovery, saved shortcuts and back-to-app paths can all receive this private Fire TV package.
    static boolean protectedPicker(String pkg) {
        return "com.amazon.ftv.profilepicker".equals(pkg);
    }

    static boolean targetsPicker(Intent intent) {
        return intent != null && (protectedPicker(intent.getPackage())
                || intent.getComponent() != null && protectedPicker(intent.getComponent().getPackageName()));
    }

    /**
     * Whether a third-party launcher may open {@code ai}. Fire TV's internal profile picker and any
     * OEM launcher entry guarded by a permission Aura doesn't hold throw {@link SecurityException}
     * when tapped, so they stay out of the grid from the start.
     */
    static boolean openable(Context c, PackageManager pm, ActivityInfo ai) {
        if (ai == null || ai.packageName == null) return false;
        if (protectedPicker(ai.packageName)) return false;
        return TextUtils.isEmpty(ai.permission)
                || pm.checkPermission(ai.permission, c.getPackageName()) == PackageManager.PERMISSION_GRANTED;
    }

    private static Intent launchFor(String pkg, String cls, String category) {
        return new Intent(Intent.ACTION_MAIN).addCategory(category).setClassName(pkg, cls)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    // ---- the saved copy, for the moment after the TV starts ----------------------------------

    private static final String SAVED = "apps";
    private static final Object SAVE_LOCK = new Object();
    /**
     * How many apps decode their pictures upfront in {@link #saved}: enough for the first screen of
     * home or the tvOS dock. Any past this verify their saved files in microseconds and read their
     * pictures on demand ({@link App#banner()}, {@link App#icon()}) when scrolled into view, cutting
     * cold-boot disk decoding and idle RAM by two thirds on TVs with dozens of apps.
     */
    static final int EAGER_SAVED = 12;

    /** True once a saved app index and its signature file exist on disk. */
    static boolean hasSaved(Context c) {
        File dir = new File(c.getFilesDir(), SAVED);
        return new File(dir, "index.json").isFile() && new File(dir, "sig.json").isFile();
    }

    /**
     * The app list as it was last read, with each banner and icon as a picture of its own: read
     * back in a fraction of the time it takes to open every app's package, which is slowest just
     * after the TV starts, when they're all cold. The grid is shown from it at once and the real
     * list follows. Null when there's none, or it can't be read. Off the main thread.
     */
    static List<App> saved(Context c) {
        remember(c);
        synchronized (SAVE_LOCK) {
            File dir = new File(c.getFilesDir(), SAVED);
            try {
                // a copy from before pictures were fitted may hold an 18 MB icon: the real list is read, and kept, instead
                if (!new JSONObject(read(new File(dir, "sig.json"))).optString("sig").endsWith(FITTED)) return null;
                JSONArray a = new JSONArray(read(new File(dir, "index.json")));
                android.content.res.Resources res = c.getResources();
                boolean light = Perf.light(c);
                java.util.Set<String> present = new java.util.HashSet<>();
                for (int i = 0; i < a.length(); i++) present.add(a.getJSONObject(i).optString("pkg"));
                java.util.Set<String> eager = new java.util.HashSet<>();
                if (a.length() > EAGER_SAVED) {
                    for (String tag : order(Prefs.of(c))) {
                        if (!tag.startsWith("folder:") && present.contains(tag)
                                && !protectedPicker(tag) && eager.size() < EAGER_SAVED) {
                            eager.add(tag);
                        }
                    }
                    for (int i = 0; i < a.length() && eager.size() < EAGER_SAVED; i++) {
                        String p = a.getJSONObject(i).optString("pkg");
                        if (!protectedPicker(p)) eager.add(p);
                    }
                }
                List<App> out = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    String pkg = o.getString("pkg");
                    if (protectedPicker(pkg)) continue;
                    // Light mode's banners are too soft for the full mode, and a copy from before Light mode
                    // read its own holds bigger ones than it needs: the real list is read, and kept, instead
                    boolean made = o.optBoolean("light");
                    if (made && !light || light && !o.has("light")) return null;
                    App x = new App();
                    x.pkg = pkg;
                    x.label = o.getString("label");
                    x.cls = o.getString("cls");
                    x.category = o.getString("cat");
                    x.src = o.optString("src", "");
                    x.color = o.getInt("color");
                    x.launch = launchFor(x.pkg, x.cls, x.category);
                    x.light = made;
                    int bd = o.optInt("bd", -1), id = o.optInt("id", -1);
                    File bf = new File(dir, x.pkg + ".b.png"), icf = new File(dir, x.pkg + ".i.png");
                    boolean decodeNow = a.length() <= EAGER_SAVED || eager.contains(x.pkg);
                    if (decodeNow) {
                        x.banner = picture(res, bf, Math.max(0, bd), made);
                        if (x.banner != null) x.bannerAt = Math.max(0, bd);
                        if (light) x.banner = slim(res, x.banner);
                        x.icon = picture(res, icf, Math.max(0, id), false);
                        if (x.icon != null) x.iconAt = Math.max(0, id);
                        if (x.banner == null && x.icon == null) return null;
                    } else {
                        boolean hasB = bd >= 0 && bf.isFile(), hasI = id >= 0 && icf.isFile();
                        if (!hasB && !hasI) return null;
                        if (hasB) x.bannerAt = bd;
                        if (hasI) x.iconAt = id;
                        x.deferSaved(hasB, hasI);
                    }
                    x.art = Art.load(c, x.pkg);
                    out.add(x);
                }
                if (out.isEmpty()) return null;
                NewApps.flag(c, out);
                // All Apps' tabs ask what each app is as they're laid out, on the main thread: known by then
                Categories.warm(c, out);
                return out;
            } catch (IOException | JSONException | RuntimeException | OutOfMemoryError e) {
                return null;
            }
        }
    }

    /** What the saved copy was made from: when this changes, it's made again. */
    private static String signature(List<App> list) {
        StringBuilder s = new StringBuilder();
        for (App a : list) {
            s.append(a.pkg).append('|').append(a.label).append('|').append(a.cls).append('|').append(a.src).append('|').append(a.category)
                    .append('|').append(a.hasBanner());
            // Light mode's list says so: a copy made for the other mode is made again (the full mode's is as before)
            if (a.light) s.append("|light");
            s.append('\n');
        }
        return Integer.toHexString(s.toString().hashCode()) + ":" + s.length() + FITTED;
    }

    /** Ends the signature of a copy whose pictures were kept no bigger than their tiles ({@link #fit}). */
    private static final String FITTED = ":fit";

    /** Keeps {@code list} for the next start, unless it's what's kept already. Off the main thread, at low priority. */
    static void save(Context c, List<App> list) {
        if (list == null || list.isEmpty()) return;
        remember(c);
        synchronized (SAVE_LOCK) {
            File dir = new File(c.getFilesDir(), SAVED);
            String sig = signature(list);
            File index = new File(dir, "index.json");
            try {
                if (index.isFile() && sig.equals(new JSONObject(read(new File(dir, "sig.json"))).optString("sig"))) {
                    // kept already: each app learns where its pictures can be read back from
                    noteKept(index, list);
                    return;
                }
            } catch (IOException | JSONException ignored) {
                // made again below
            }
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            try {
                JSONArray a = new JSONArray();
                java.util.Set<String> keep = new java.util.HashSet<>();
                for (App x : list) {
                    if (x.cls == null || x.category == null) continue;
                    JSONObject o = new JSONObject().put("pkg", x.pkg).put("label", x.label).put("cls", x.cls)
                            .put("cat", x.category).put("src", x.src != null ? x.src : "").put("color", x.color)
                            .put("light", x.light);
                    Drawable banner, icon;
                    boolean bannerGone, iconGone;
                    synchronized (x) {
                        banner = x.banner;
                        icon = x.icon;
                        bannerGone = banner == null && x.bannerGone;
                        iconGone = icon == null && x.iconGone;
                    }
                    // a picture let go behind a video is the very copy kept here: it stays as it is
                    Resources res = c.getResources();
                    int bd = bannerGone ? x.bannerAt : write(res, banner, new File(dir, x.pkg + ".b.png"), 640, 360);
                    int id = iconGone ? x.iconAt : write(res, icon, new File(dir, x.pkg + ".i.png"), 256, 256);
                    x.bannerAt = bd;
                    x.iconAt = id;
                    if (bd < 0 && id < 0) continue;
                    if (bd >= 0) {
                        o.put("bd", bd);
                        keep.add(x.pkg + ".b.png");
                    }
                    if (id >= 0) {
                        o.put("id", id);
                        keep.add(x.pkg + ".i.png");
                    }
                    a.put(o);
                }
                writeText(index, a.toString());
                writeText(new File(dir, "sig.json"), new JSONObject().put("sig", sig).toString());
                File[] files = dir.listFiles();
                //noinspection ResultOfMethodCallIgnored
                if (files != null) for (File f : files) if (f.getName().endsWith(".png") && !keep.contains(f.getName())) f.delete();
            } catch (IOException | JSONException | RuntimeException | OutOfMemoryError e) {
                // no copy this time: the next start reads the apps as before
                //noinspection ResultOfMethodCallIgnored
                index.delete();
            }
        }
    }

    /** The copy in {@code index} was made from {@code list}: each app learns the densities its pictures were kept at. */
    private static void noteKept(File index, List<App> list) throws IOException, JSONException {
        JSONArray a = new JSONArray(read(index));
        Map<String, JSONObject> kept = new HashMap<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            kept.put(o.optString("pkg"), o);
        }
        for (App x : list) {
            JSONObject o = kept.get(x.pkg);
            if (o == null) continue;
            x.bannerAt = o.optInt("bd", -1);
            x.iconAt = o.optInt("id", -1);
        }
    }

    /**
     * {@code d} as a picture: a bitmap's own pixels as they are (an xxxhdpi icon keeps every one),
     * anything else drawn at up to {@code maxW}×{@code maxH}. Returns the density to read it back
     * at (0 for the screen's), or -1 when there's nothing to keep.
     */
    private static int write(Resources res, Drawable d, File f, int maxW, int maxH) throws IOException {
        if (d == null) return -1;
        Bitmap b;
        int density = 0;
        boolean own = false;
        if (d instanceof android.graphics.drawable.BitmapDrawable && ((android.graphics.drawable.BitmapDrawable) d).getBitmap() != null) {
            b = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
            density = b.getDensity() > 0 ? b.getDensity() : 0;
        } else {
            int w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight();
            if (w <= 0 || h <= 0) {
                w = maxW;
                h = maxH;
            }
            // vectors and adaptive icons: drawn twice their size (capped), sharp on the tiles
            float k = Math.min(Math.min(2f, maxW / (float) w), maxH / (float) h);
            w = Math.max(1, Math.round(w * k));
            h = Math.max(1, Math.round(h * k));
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            own = true;
            Drawable copy = copyDrawable(res, d);
            android.graphics.Rect prevBounds = copy == d ? new android.graphics.Rect(d.getBounds()) : null;
            try {
                copy.setBounds(0, 0, w, h);
                copy.draw(new Canvas(b));
            } catch (RuntimeException e) {
                b.recycle();
                return -1;
            } finally {
                if (prevBounds != null) d.setBounds(prevBounds);
            }
            density = Math.round(DisplayMetrics.DENSITY_DEFAULT * k * Resources.getSystem().getDisplayMetrics().density);
        }
        if (b.isRecycled()) return -1;
        File part = new File(f.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            if (own) b.recycle();
        }
        if (!part.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            return -1;
        }
        return density;
    }

    private static Drawable picture(android.content.res.Resources res, File f, int density, boolean rgb565) {
        if (!f.isFile()) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        // kept from 16 bits, read back into 16 exactly; the decoder keeps 32 for a picture with transparency
        if (rgb565) o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) return null;
        if (density > 0) b.setDensity(density);
        return new android.graphics.drawable.BitmapDrawable(res, b);
    }

    private static String read(File f) throws IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static void writeText(File f, String s) throws IOException {
        File part = new File(f.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(s.getBytes("UTF-8"));
        }
        if (!part.renameTo(f)) throw new IOException("couldn't keep " + f.getName());
    }

    /** Loads the highest-density banner the screen needs, without enlarging lower-density assets. */
    private static Drawable loadBannerHighRes(PackageManager pm, ActivityInfo ai, int maxDensity) {
        int resId = ai.banner != 0 ? ai.banner : ai.applicationInfo.banner;
        if (resId != 0) {
            Drawable d = forDensity(pm, ai.applicationInfo, resId, maxDensity);
            if (d != null) return d;
        }
        Drawable b = ai.loadBanner(pm);
        return b != null ? b : ai.applicationInfo.loadBanner(pm);
    }

    /** Loads the highest-density icon the screen needs from the package's resources. */
    private static Drawable loadIconHighRes(PackageManager pm, ResolveInfo ri, ActivityInfo ai, int maxDensity) {
        int resId = ri.getIconResource();
        if (resId == 0) resId = ai.getIconResource();
        if (resId != 0) {
            Drawable d = forDensity(pm, ai.applicationInfo, resId, maxDensity);
            if (d != null) return d;
        }
        return ri.loadIcon(pm);
    }

    private static Drawable forDensity(PackageManager pm, android.content.pm.ApplicationInfo app, int resId, int maxDensity) {
        try {
            android.content.res.Resources r = pm.getResourcesForApplication(app);
            int[] densities = {
                    DisplayMetrics.DENSITY_XXXHIGH,
                    DisplayMetrics.DENSITY_XXHIGH,
                    DisplayMetrics.DENSITY_XHIGH,
                    DisplayMetrics.DENSITY_HIGH
            };
            TypedValue v = new TypedValue();
            for (int density : densities) {
                if (density > maxDensity) continue;
                try {
                    // ResourcesImpl scales a lower-density bitmap up to the requested density in RAM;
                    // if the package only has a lower density, ask for its own density to keep it 1:1.
                    r.getValueForDensity(resId, density, v, true);
                    int d = ownDensity(v.density, v.string != null && !v.string.toString().endsWith(".xml"), density);
                    Drawable dr = r.getDrawableForDensity(resId, d, null);
                    if (dr != null) return dr;
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * The density to ask for so a picture {@code found} at its own density comes as its own pixels,
     * never enlarged to {@code asked}. A picture file in a folder that names no density counts as
     * mdpi (Android reports 0 for it): asked for at xxhdpi, a 720-pixel icon came back 2160 wide,
     * 18 MB, and on Android 7 and older, where pictures count against the app's own memory limit, a
     * few of those left a Fire TV Stick with none. A drawing (XML) has no pixels of its own and is
     * read as asked.
     */
    static int ownDensity(int found, boolean pictureFile, int asked) {
        if (found == TypedValue.DENSITY_DEFAULT) return pictureFile ? DisplayMetrics.DENSITY_DEFAULT : asked;
        return found != TypedValue.DENSITY_NONE && found < asked ? found : asked;
    }

    /**
     * {@code d} no bigger than {@code maxW}×{@code maxH}: an app that ships one enormous picture
     * (a 1024-pixel icon is 4 MB held for a tile that shows 200 of them) is kept at what its tile
     * can show. Anything that fits, or isn't a bitmap, as it is. The original isn't recycled: the
     * app's own resources may hand it out again.
     */
    static Drawable fit(Resources res, Drawable d, int maxW, int maxH) {
        if (!(d instanceof BitmapDrawable)) return d;
        Bitmap b = ((BitmapDrawable) d).getBitmap();
        if (b == null || b.isRecycled() || b.getWidth() <= maxW && b.getHeight() <= maxH) return d;
        float k = Math.min(maxW / (float) b.getWidth(), maxH / (float) b.getHeight());
        try {
            Bitmap out = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                    Math.max(1, Math.round(b.getHeight() * k)), true);
            // as many dp across as before
            if (b.getDensity() > 0) out.setDensity(Math.max(1, Math.round(b.getDensity() * k)));
            return new BitmapDrawable(res, out);
        } catch (OutOfMemoryError e) {
            return d;
        }
    }

    /** A banner as wide in pixels as the density it was read at, which is what a banner made for it is. */
    private static Drawable fitBanner(Resources res, Drawable d, int density) {
        return fit(res, d, density, density * 9 / 16);
    }

    /** An icon at up to 256 pixels on a 1080p screen: a third more than the largest it's shown, in recent apps. */
    private static Drawable fitIcon(Resources res, Drawable d, int density) {
        return fit(res, d, density * 8 / 15, density * 8 / 15);
    }

    /**
     * Light mode: a banner with nothing transparent on it in 16-bit colour, half the memory, dithered on
     * the way so a gradient doesn't band; anything else as it is. The 32-bit original isn't recycled:
     * the app's own resources may hand it out again.
     */
    static Drawable slim(Resources res, Drawable d) {
        if (!(d instanceof BitmapDrawable)) return d;
        Bitmap b = ((BitmapDrawable) d).getBitmap();
        if (b == null || b.isRecycled() || b.getConfig() != Bitmap.Config.ARGB_8888 || !opaque(b)) return d;
        try {
            Bitmap out = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.RGB_565);
            out.setDensity(b.getDensity());
            // through a shader: a plain same-size draw into 16 bits truncates instead of dithering
            Paint p = new Paint(Paint.DITHER_FLAG);
            p.setShader(new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            new Canvas(out).drawPaint(p);
            return new BitmapDrawable(res, out);
        } catch (OutOfMemoryError e) {
            return d;
        }
    }

    /**
     * Nothing transparent on {@code b}: by its own word, or all round its edges, where rounded corners
     * or a clear margin would show (a PNG can carry an alpha channel it never uses).
     */
    private static boolean opaque(Bitmap b) {
        if (!b.hasAlpha()) return true;
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[2 * (w + h)];
        b.getPixels(px, 0, w, 0, 0, w, 1);
        b.getPixels(px, w, w, 0, h - 1, w, 1);
        b.getPixels(px, 2 * w, 1, 0, 0, 1, h);
        b.getPixels(px, 2 * w + h, 1, w - 1, 0, 1, h);
        for (int p : px) if (p >>> 24 != 0xFF) return false;
        return true;
    }

    /** Clones {@code d} via its ConstantState using {@code res} when possible, falling back cleanly. */
    private static Drawable copyDrawable(Resources res, Drawable d) {
        Drawable.ConstantState cs = d.getConstantState();
        if (cs == null) return d;
        try {
            Drawable fresh = res != null ? cs.newDrawable(res) : cs.newDrawable();
            if (fresh != null) return fresh.mutate();
        } catch (RuntimeException e) {
            if (res != null) {
                try {
                    Drawable fresh = cs.newDrawable();
                    if (fresh != null) return fresh.mutate();
                } catch (RuntimeException ignored) {
                }
            }
        }
        return d;
    }

    /** A vivid representative colour for the focus glow (saturation-weighted mean hue). */
    static int colorOf(Drawable d) {
        return colorOf(null, d);
    }

    /** As {@link #colorOf(Drawable)}, cloning {@code d} against {@code res} when available. */
    static int colorOf(Resources res, Drawable d) {
        if (d == null) return 0xFF8AA0C0;
        Bitmap b = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
        Drawable copy = copyDrawable(res, d);
        android.graphics.Rect prevBounds = copy == d ? new android.graphics.Rect(d.getBounds()) : null;
        try {
            copy.setBounds(0, 0, 32, 18);
            copy.draw(new Canvas(b));
            int[] px = new int[32 * 18];
            b.getPixels(px, 0, 32, 0, 0, 32, 18);
            float[] hsv = new float[3];
            double sx = 0, sy = 0, wsum = 0;
            for (int c : px) {
                if (Color.alpha(c) < 128) continue;
                Color.colorToHSV(c, hsv);
                double w = hsv[1] * hsv[2] * hsv[2];
                sx += Math.cos(Math.toRadians(hsv[0])) * w;
                sy += Math.sin(Math.toRadians(hsv[0])) * w;
                wsum += w;
            }
            if (wsum < 8) return 0xFFB8C4D6;
            float hue = (float) ((Math.toDegrees(Math.atan2(sy, sx)) + 360) % 360);
            return Color.HSVToColor(new float[]{hue, 0.7f, 1f});
        } catch (RuntimeException e) {
            return 0xFF8AA0C0;
        } finally {
            if (prevBounds != null) d.setBounds(prevBounds);
            b.recycle();
        }
    }

    /** The saved grid order as tags (apps, and folders as "folder:id"), or the default one. */
    static List<String> order(SharedPreferences p) {
        String saved = p.getString("dock", null);
        return saved == null ? new ArrayList<>(DEFAULT_DOCK) : new ArrayList<>(Arrays.asList(TextUtils.split(saved, ",")));
    }

    static List<String> dock(SharedPreferences p, List<App> installed) {
        String saved = p.getString("dock", null);
        List<String> order = saved == null ? new ArrayList<>(DEFAULT_DOCK)
                : new ArrayList<>(Arrays.asList(TextUtils.split(saved, ",")));
        List<String> present = new ArrayList<>();
        for (String pkg : order) {
            for (App a : installed) {
                if (a.pkg.equals(pkg)) {
                    present.add(pkg);
                    break;
                }
            }
        }
        return present;
    }

    static void saveDock(SharedPreferences p, List<String> pkgs) {
        p.edit().putString("dock", TextUtils.join(",", pkgs)).apply();
    }
}

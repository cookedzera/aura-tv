package app.aura.home;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.LightingColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;

/**
 * Living wallpaper: nature photos drifting in a slow Ken Burns move with long crossfades.
 * It also hands a blurred, identically-transformed copy to glass panels so they frost the real scene.
 */
final class Backdrop extends View implements Choreographer.FrameCallback {

    static final class Wallpaper {
        final String file, place, region, line, author, license, mood;
        /** A film's title logo (a PNG beside the picture), drawn in its caption in place of the name; "" for none. */
        final String logo;
        /** Imported photographs live on disk at {@code path} and carry their {@code day} (yyyy-MM-dd). */
        final String path, day;
        final int accent;
        /** Sent from a phone (see {@link Mine}); a GIF plays on the wall. */
        final boolean mine, gif;
        /** Pure black instead of a photograph, for OLED screens. */
        final boolean black;

        Wallpaper(JSONObject o) {
            file = o.optString("file");
            path = o.optString("path");
            day = o.optString("day");
            mine = "mine".equals(o.optString("kind"));
            gif = o.optBoolean("gif");
            black = "black".equals(o.optString("kind"));
            mood = o.optString("mood", "day");
            place = o.optString("place");
            region = o.optString("region");
            line = o.optString("line");
            author = o.optString("author");
            license = o.optString("license");
            logo = o.optString("logo");
            int a;
            try {
                a = Color.parseColor(o.optString("accent", "#8AA4C8"));
            } catch (IllegalArgumentException e) {
                a = 0xFF8AA4C8;
            }
            accent = a;
        }

        /** A Picture of the Day. */
        boolean daily() {
            return !path.isEmpty() && !mine;
        }

        /** Read from disk rather than the app's assets: imported or sent from a phone. */
        boolean onDisk() {
            return !path.isEmpty();
        }
    }

    interface Listener {
        void onWallpaperChanged(Wallpaper w, float lumaTop, float lumaBottom, boolean first);
    }

    /** Ambient motion that rides the backdrop's own frame cadence instead of forcing extra frames. */
    interface Tick {
        void onTick(long now);
    }

    /** Snapshot of the wallpaper on screen, shared across Home and Screensaver for seamless continuity. */
    static final class LiveState {
        final String key;
        final float driftT, s0, s1, x0, x1, y0, y1;
        final long at;

        LiveState(String key, float driftT, float s0, float s1, float x0, float x1, float y0, float y1, long at) {
            this.key = key;
            this.driftT = driftT;
            this.s0 = s0;
            this.s1 = s1;
            this.x0 = x0;
            this.x1 = x1;
            this.y0 = y0;
            this.y1 = y1;
            this.at = at;
        }
    }

    static volatile LiveState liveState;

    static String wallKey(Wallpaper w) {
        return w == null ? "" : w.black ? "black" : !w.path.isEmpty() ? w.path : w.file;
    }

    // a photograph stays a minute and a half, drifting slowly the whole while: calmer to rest your eyes
    // on, and fewer crossfades, which are the heaviest frames the home screen draws
    private static final long FADE_MS = 2_800, FAST_FADE_MS = 650, DRIFT_MS = 96_000;
    private static final int HISTORY_MAX = 16;
    /** How long a photograph stays: 90 seconds on the home screen; the screensaver moves on sooner. */
    private long showMs = 90_000;

    void setShowMs(long ms) {
        showMs = ms;
    }
    private static final long INTRO_MS = 1_900, PARALLAX_MS = 950;
    /** Light mode: no photograph changes within ten seconds of a press, and in photo mode each stays three minutes. */
    private static final long QUIET_MS = 10_000, PHOTO_SHOW_MS = 180_000;
    private final boolean weakGpu;
    private long scrollingUntil;

    static boolean restDrift(boolean weak, boolean photo, long quietFor, boolean scrolling) {
        return !photo && (quietFor >= (weak ? 3500 : 12000) || weak && scrolling);
    }
    /** The most a strip of a photograph may take at full colour while a 16-bit copy is made (see {@link #bands}): half a 1080p one. */
    private static final int BAND_BYTES = 4_300_000;

    private static final class Slide {
        Wallpaper wall;
        /** {@code soft} is only an ingredient of {@code steady}, and goes once that's made (see {@link #drawSlide}). */
        Bitmap sharp, soft, blur;
        /** Sharp and soft already mixed at {@code mixed}, the home screen's steady softness, screen-sized; null for GIFs. */
        Bitmap steady;
        float mixed;
        /** Light mode: {@code steady} carries the shade and its grain, baked for a {@code bakedW}x{@code bakedH} screen. */
        boolean baked;
        int bakedW, bakedH, bakedMode;
        /** Light mode 1:1 screen-sized steady copy with matrix {@code bakedM} and steady dimming {@code bakedLevel} pre-applied. */
        Bitmap bakedBitmap;
        final Matrix bakedM = new Matrix();
        int bakedLevel, relKey = -1;
        ColorFilter relDim;
        /** {@code steady} is being made again on the loader, which reads {@code sharp}: freeing waits for it. */
        boolean remaking, dropped;
        long remakeFailAt;
        /** A GIF's frames, played by the render thread; {@code sharp} keeps its first frame for the glass. */
        Drawable anim;
        ColorFilter animFilter;
        int animAlpha = -1;
        BitmapShader blurShader;
        /** Light mode: pre-tinted copies of {@code blur} keyed by each pane's glass filter, so panes draw without a per-pixel colour matrix. */
        final java.util.IdentityHashMap<ColorFilter, BitmapShader> tintedShaders = new java.util.IdentityHashMap<>();
        final List<Bitmap> tintedBlurs = new ArrayList<>();
        int sw, sh;
        float lumaTop, lumaBottom;
        long start;
        /** When its drift began, on the drift's own clock (see {@link Backdrop#driftNow}). */
        long drift0;
        float alpha;
        float s0, s1, x0, x1, y0, y1;
        float restoreDriftT = -1f;
        final Matrix m = new Matrix();

        synchronized BitmapShader tintedShader(ColorFilter cf) {
            if (blur == null || cf == null) return null;
            BitmapShader sh = tintedShaders.get(cf);
            if (sh != null) return sh;
            Bitmap b = Bitmap.createBitmap(blur.getWidth(), blur.getHeight(), Bitmap.Config.ARGB_8888);
            Paint p = new Paint();
            p.setColorFilter(cf);
            new Canvas(b).drawBitmap(blur, 0f, 0f, p);
            b.prepareToDraw();
            sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            tintedBlurs.add(b);
            tintedShaders.put(cf, sh);
            return sh;
        }

        /** Frees the large full-screen bitmaps as soon as the slide leaves the screen; {@code blur} stays for {@link #lastBlur}. */
        void recycle() {
            if (remaking) {
                dropped = true;
                return;
            }
            if (steady != null && steady != sharp && steady != soft) steady.recycle();
            if (soft != null && soft != sharp) soft.recycle();
            if (sharp != null) sharp.recycle();
            bakedBitmap = steady = soft = sharp = null;
            synchronized (this) {
                tintedShaders.clear();
                for (int i = 0; i < tintedBlurs.size(); i++) tintedBlurs.get(i).recycle();
                tintedBlurs.clear();
            }
        }
    }

    private static final class WallList {
        final long stamp;
        final List<Wallpaper> walls;

        WallList(long stamp, List<Wallpaper> walls) {
            this.stamp = stamp;
            this.walls = walls;
        }
    }

    /** Bundled wallpapers parsed once per process so recreations and Ambient don't re-read assets. */
    private static volatile List<Wallpaper> BUILT_IN;

    private final List<Wallpaper> walls = new ArrayList<>();
    private final ArrayList<String> history = new ArrayList<>();
    private int historyPos = -1;
    private boolean fastFade, manualStep;
    private LiveState pendingRestore;
    private final java.util.concurrent.CopyOnWriteArraySet<ColorFilter> glassFilters = new java.util.concurrent.CopyOnWriteArraySet<>();
    private long wallStamp = -1;
    /** A photograph just sent from a phone, to go on next. */
    private String wanted;
    /** The photo on show may have been removed or switched off: replace it as soon as possible. */
    private boolean stale;
    // just below the screen's priority: the first photograph is waited for, but never at a frame's expense
    private final ExecutorService io = Compat.background("photos", android.os.Process.THREAD_PRIORITY_DEFAULT + 4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable restFrame = this::onRestFrame;
    /** Cold-start fast upgrade: as soon as Gallery downloads its first 4K photo, replace fallback lake.webp immediately. */
    private final Runnable onGalleryUpdated = () -> main.post(this::handleGalleryUpdated);

    private void handleGalleryUpdated() {
        wallStamp = -1;
        if (!running) return;
        if (current != null && current.wall != null && !current.wall.onDisk() && !current.wall.black) {
            reload();
        } else if (current == null && loading) {
            stale = true;
        }
    }

    private void onRestFrame() {
        if (running) doFrame(0);
    }
    private final Random rnd = new Random();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint flatPaint = new Paint(Paint.DITHER_FLAG);
    /** On a TV with little memory the photograph is kept in 16-bit colour: half the room, dithered so a sky stays smooth. */
    private Boolean thrifty;
    private final Matrix tmp = new Matrix();
    private final List<View> mirrors = new ArrayList<>();
    private final SharedPreferences prefs;

    private Slide current, incoming;
    private Listener listener;
    private int index;
    private boolean running, loading, loadingForStale;
    private long nextAt, introStart = -1, parallaxStart = -10_000;
    private float intro = 1f, parallax, parallaxFrom, parallaxTo;
    private int accent = 0xFF8AA4C8, accentFrom = accent, accentTo = accent;
    private int frame;
    private volatile int generation;
    /** Photographs in a row that couldn't be read: the first few are skipped at once, then it waits. */
    private int failures;
    private final List<Tick> ticks = new ArrayList<>();
    private ColorFilter dim;
    private int dimLevel = 64;
    private float defocus, defocusFrom, defocusTo;
    private long defocusStart = -10_000, defocusMs = 1;
    /** The editorial shade above the photograph, which Light mode draws as part of it (see {@link #setShade}). */
    private Scrim shade;
    /** Light mode: a photograph decoded while the remote was in use, put on once it rests. */
    private Slide pending;
    /** Home's last key press, -1 before the first (and always in the screensaver); and photo mode. */
    private long keyAt = -1;
    private boolean photoMode, automaticPhoto;
    /** The screensaver's slideshow: home's pinned photograph neither holds it nor is unpinned by its Left/Right. */
    private boolean saver;
    /** Home's pinned photograph, read when it starts and kept as it's changed here: not asked of the settings each frame. */
    private String pinCache = "";
    /** How long the drift has stood still in all, and since when it stands still now (-1 while it moves). */
    private long stillMs, stillSince = -1;
    /** How much of the finished frame is drawn so far (see {@link #onDraw}). */
    private float drawn;

    private static List<Wallpaper> builtIn(Context c) {
        List<Wallpaper> list = BUILT_IN;
        if (list != null) return list;
        synchronized (Backdrop.class) {
            list = BUILT_IN;
            if (list != null) return list;
            List<Wallpaper> loaded = new ArrayList<>();
            try (InputStream in = c.getAssets().open("wallpapers/wallpapers.json")) {
                JSONArray arr = new JSONArray(new String(readAll(in), StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length(); i++) loaded.add(new Wallpaper(arr.getJSONObject(i)));
            } catch (Exception ignored) {
            }
            list = java.util.Collections.unmodifiableList(loaded);
            if (!loaded.isEmpty()) BUILT_IN = list;
            return list;
        }
    }

    Backdrop(Context c) {
        super(c);
        weakGpu = Perf.lowEnd(c);
        prefs = Prefs.device(c);
        walls.addAll(builtIn(c));
        // each launch continues with the next photo in the rotation
        index = prefs.getInt("wall", -1) + 1;
    }

    private static long computeWallStamp(Context c) {
        boolean daily = Prefs.on(c, Prefs.DAILY), only = Prefs.on(c, Prefs.MINE_ONLY), black = Prefs.on(c, Prefs.BLACK);
        return (((((Daily.stamp(c) * 31 + Gallery.stamp(c)) * 31 + Mine.stamp(c)) * 31 + Gallery.sourcesMask(c)) * 4
                + (daily ? 1 : 0) + (only ? 2 : 0)) * 2 + (black ? 1 : 0));
    }

    /**
     * Photos sent from a phone, then imported photographs (each newest first), then the built-in
     * set; re-read off the main thread only when something has been written or a switch has changed.
     */
    private WallList readWalls(Context c, long prevStamp, boolean empty) {
        boolean daily = Prefs.on(c, Prefs.DAILY), only = Prefs.on(c, Prefs.MINE_ONLY), black = Prefs.on(c, Prefs.BLACK);
        long stamp = computeWallStamp(c);
        if (stamp == prevStamp && !empty) return null;
        List<Wallpaper> out = new ArrayList<>();
        if (black) {
            try {
                out.add(new Wallpaper(new JSONObject().put("kind", "black").put("accent", "#5A6A8C")));
            } catch (org.json.JSONException ignored) {
            }
            return new WallList(stamp, out);
        }
        List<Wallpaper> mine = Mine.walls(c);
        out.addAll(mine);
        // "only your photos" with none left falls back to everything, never to a black screen
        if (only && !mine.isEmpty()) return new WallList(stamp, out);
        if (daily) {
            out.addAll(Daily.walls(c));
            out.addAll(Gallery.walls(c));
        }
        // The bundled northern lights is the wall only while nothing else is there: a first start, no internet
        if (out.isEmpty()) out.addAll(builtIn(c));
        return new WallList(stamp, out);
    }

    /** The newest imported photograph not yet shown: it goes on before anything else, once. */
    private int fresh() {
        String seen = prefs.getString("daily_seen", "");
        for (int i = 0; i < walls.size(); i++) {
            Wallpaper w = walls.get(i);
            // imports come newest first, so the first one is the only candidate
            if (w.daily()) return w.day.compareTo(seen) > 0 ? i : -1;
        }
        return -1;
    }

    /** Puts the photograph at {@code path} on next, straight away: a phone has just sent it. */
    void show(String path) {
        wanted = path;
        wallStamp = -1;
        stale = true;
        pendingRestore = null;
        manualStep = false;
        if (pending != null) {
            deferRecycle(pending);
            pending = null;
        }
        nextAt = 0;
        kick();
    }

    /** Captures the active wallpaper and its exact drift pose so Home and Screensaver stay continuous. */
    void saveLiveState() {
        if (current == null || current.wall == null) return;
        long now = SystemClock.uptimeMillis();
        liveState = new LiveState(wallKey(current.wall), drift(current, now),
                current.s0, current.s1, current.x0, current.x1, current.y0, current.y1, now);
    }

    /** Restores a fresh {@link #liveState} (< 20s old), keeping wallpaper and Ken Burns trajectory continuous. */
    void restoreLiveState() {
        LiveState st = liveState;
        if (st == null || st.key == null || st.key.isEmpty()) return;
        long now = SystemClock.uptimeMillis();
        long age = now - st.at;
        if (age < 0 || age >= 20_000L) return;
        if (current != null && current.wall != null && st.key.equals(wallKey(current.wall))) {
            if (!current.baked) {
                float t = Ui.clamp(st.driftT, 0f, 1f);
                if (calm || Ui.reduceMotion) {
                    current.s0 = current.s1 = st.s0 + (st.s1 - st.s0) * t;
                    current.x0 = current.x1 = st.x0 + (st.x1 - st.x0) * t;
                    current.y0 = current.y1 = st.y0 + (st.y1 - st.y0) * t;
                } else {
                    current.s0 = st.s0;
                    current.s1 = st.s1;
                    current.x0 = st.x0;
                    current.x1 = st.x1;
                    current.y0 = st.y0;
                    current.y1 = st.y1;
                }
                current.drift0 = driftNow(now) - Math.round(t * DRIFT_MS);
                place(current, now);
                invalidateMirrors();
                invalidate();
            }
            return;
        }
        wanted = st.key;
        pendingRestore = st;
        if (!loading && incoming == null && pending == null) nextAt = 0;
        if (running) kick();
    }

    /** Steps immediately to the next ({@code dir > 0}) or previous ({@code dir < 0}) wallpaper with a 650ms crossfade. */
    boolean step(int dir) {
        if (dir == 0 || io.isShutdown()) return false;
        if (current != null && current.wall != null && current.wall.black) return false;
        if (dir < 0) {
            int target = -1;
            for (int p = historyPos - 1; p >= 0; p--) {
                if (indexOfWall(history.get(p)) >= 0) {
                    target = p;
                    break;
                }
            }
            if (target < 0) return false;
            unpinOnStep();
            historyPos = target;
            wanted = history.get(target);
        } else {
            int target = -1;
            for (int p = historyPos + 1; p < history.size(); p++) {
                if (indexOfWall(history.get(p)) >= 0) {
                    target = p;
                    break;
                }
            }
            if (target >= 0) {
                unpinOnStep();
                historyPos = target;
                wanted = history.get(target);
            } else {
                // Only refuse to step when the on-disk wall stamp still matches our single-wall snapshot.
                if (walls.size() <= 1 && current != null && onWall(current.wall)
                        && wallStamp == computeWallStamp(getContext())) return false;
                unpinOnStep();
                wanted = null;
            }
        }
        pendingRestore = null;
        if (pending != null) {
            pending.recycle();
            pending = null;
        }
        if (loading) {
            generation++;
            loading = false;
        }
        fastFade = true;
        manualStep = true;
        nextAt = 0;
        load(index + (dir > 0 ? 1 : -1), current == null);
        kick();
        return true;
    }

    /** Pins the current wallpaper as favorite (returns true), or unpins if already pinned (returns false). */
    boolean togglePin(Context c) {
        if (saver || current == null || current.wall == null || current.wall.black) return false;
        String k = wallKey(current.wall);
        if (k.isEmpty()) return false;
        if (k.equals(pinCache)) {
            setPin(c, "");
            nextAt = SystemClock.uptimeMillis() + showMs;
            kick();
            return false;
        }
        setPin(c, k);
        return true;
    }

    /** Whether the wallpaper currently on screen is pinned. */
    boolean isPinned(Context c) {
        if (current == null || current.wall == null) return false;
        String pin = pinCache;
        return !pin.isEmpty() && wallKey(current.wall).equals(pin);
    }

    private int indexOfWall(String k) {
        if (k == null || k.isEmpty()) return -1;
        for (int i = 0; i < walls.size(); i++) {
            if (k.equals(wallKey(walls.get(i)))) return i;
        }
        return -1;
    }

    /**
     * The list of photographs changed (a switch, profile change, or a photo removed): discard any
     * stale pending/in-flight decode and move immediately to the new set (bypassing QUIET_MS).
     */
    void reload() {
        // Invalidate both stages. A list already in flight must not replace the new
        // selection or clear stale, and a queued slide belongs to the old set.
        generation++;
        loading = false;
        loadingForStale = false;
        if (pending != null) {
            pending.recycle();
            pending = null;
        }
        wallStamp = -1;
        stale = true;
        pinCache = saver ? "" : Prefs.pinnedWall(getContext());
        nextAt = 0;
        if (running && current == null) load(index, true);
        kick();
    }

    void setListener(Listener l) {
        listener = l;
    }

    /**
     * The shade over the photograph ({@link Scrim}). In Light mode the photograph draws it itself:
     * baked with its grain into each resting copy, so a resting frame is one opaque layer instead of
     * three, and drawn over the sharp copy while the focus racks, the resting copy laid over it,
     * which comes out exactly as the shade over the two would. The shade view then draws nothing;
     * out of Light mode it draws as before.
     */
    void setShade(Scrim s) {
        shade = s;
        invalidate();
    }

    /** A press of home's remote: Light mode changes no photograph for a while after one, and a resting drift (HIGH) moves again. */
    void keyed(long at) {
        if (weakGpu && keyAt >= 0 && at - keyAt < 350) scrollingUntil = at + 400;
        keyAt = at;
        if (stillSince >= 0 && !calm) {
            main.removeCallbacks(restFrame);
            kick();
        }
    }

    /** Photo mode keeps HIGH's drift going without presses, and in Light mode each photograph stays three minutes. */
    void setPhotoMode(boolean on) {
        setPhotoMode(on, false);
    }

    void setPhotoMode(boolean on, boolean automatic) {
        automaticPhoto = on && automatic;
        boolean was = photoMode;
        photoMode = on;
        if (was && !on) invalidateMirrors();
        if (stillSince >= 0) {
            main.removeCallbacks(restFrame);
            kick();
        }
    }

    void setIntro(boolean on) {
        if (on) intro = 0f;
    }

    void setSaver(boolean on) {
        saver = on;
        if (on) pinCache = "";
    }

    private void setPin(Context c, String k) {
        pinCache = k;
        Prefs.setPinnedWall(c, k);
    }

    /** A step by hand moves on from home's pin; the screensaver's leaves it alone. */
    private void unpinOnStep() {
        if (!saver && !pinCache.isEmpty()) setPin(getContext(), "");
    }

    /** Light mode: the drift redrawn twice a second; slow enough that its steps can't be seen. */
    static boolean calm;

    void start() {
        if (running) return;
        running = true;
        pinCache = saver ? "" : Prefs.pinnedWall(getContext());
        Gallery.addUpdateListener(onGalleryUpdated);
        main.removeCallbacks(restFrame);
        long now = SystemClock.uptimeMillis();
        if (keyAt < 0) keyAt = now;
        // a built-in photo on show and photos written to disk while home was away: one of them now, not
        // after a whole showing; a built-in chosen on purpose (nothing new written) keeps its time
        if (current != null && current.wall != null && !current.wall.onDisk() && !current.wall.black
                && wallStamp != computeWallStamp(getContext())) {
            wallStamp = -1;
            stale = true;
        }
        if (current == null && !loading) load(index, true);
        else nextAt = (wanted != null || stale) ? 0 : Math.max(nextAt, now + 6_000);
        play(current, true);
        syncAmbientTint();
        Choreographer.getInstance().postFrameCallback(this);
    }

    void stop() {
        running = false;
        Gallery.removeUpdateListener(onGalleryUpdated);
        main.removeCallbacks(restFrame);
        Choreographer.getInstance().removeFrameCallback(this);
        if (loading) {
            loading = false;
            generation++;
            if (loadingForStale) {
                stale = true;
                loadingForStale = false;
            }
        }
        if (incoming != null) {
            fastFade = false;
            play(current, false);
            Slide old = current;
            current = incoming;
            current.alpha = 1f;
            incoming = null;
            accent = accentTo;
            syncAmbientTint();
            invalidateMirrors();
            deferRecycle(old);
            nextAt = (wanted != null || stale) ? 0 : SystemClock.uptimeMillis() + showMs;
        }
        play(current, false);
    }

    /** Starts or pauses a GIF; a photograph ignores it. */
    private static void play(Slide s, boolean on) {
        if (s == null || !(s.anim instanceof Animatable)) return;
        if (on) ((Animatable) s.anim).start();
        else ((Animatable) s.anim).stop();
    }

    /** Drop the photos when the system is short on memory; they fade back in on return. */
    void trim(int level) {
        if (running) return;
        // Accessibility/notification-bound processes stay foreground-tier in AMS, so under RAM
        // pressure behind a video Android dispatches RUNNING_LOW / RUNNING_CRITICAL, never BACKGROUND.
        boolean runningLow = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                && level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN;
        boolean uiHiddenTight = level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && Perf.tightRam(getContext());
        if (level < ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !uiHiddenTight && !runningLow) return;
        keepStandIn();
        keepPlace();
        play(current, false);
        play(incoming, false);
        if (current != null) current.recycle();
        if (incoming != null) incoming.recycle();
        if (pending != null) pending.recycle();
        flushRetiring();
        current = null;
        incoming = null;
        pending = null;
        loading = false;
        loadingForStale = false;
        fastFade = false;
        manualStep = false;
        generation++;
        // with the small copy on screen there's no rise from black: the photograph fades in over it
        intro = standIn != null ? 1f : 0f;
        introStart = -1;
    }

    /**
     * What Home shows the instant it's back after Android took memory back (an HDMI input, a big
     * app): a third-size copy of the photograph on screen (0.4 MB, not 4), kept when the photograph
     * itself is let go, so Home comes back to its picture rather than black, the photograph fading
     * in over it once it's decoded again.
     */
    private Bitmap standIn;
    private long standInFadeAt = -1;
    private static final long STAND_IN_FADE_MS = 280;

    /**
     * The photograph let go comes back as itself, where its drift had got to: reloaded with nothing
     * asked for, the next card was dealt as at a cold start, so home came back from the screensaver
     * (which lets it go on a small TV) or from an app with another photograph, looking restarted.
     */
    private void keepPlace() {
        Slide s = current;
        if (s == null || s.wall == null || s.wall.black || wanted != null) return;
        String k = wallKey(s.wall);
        if (k.isEmpty()) return;
        long now = SystemClock.uptimeMillis();
        wanted = k;
        pendingRestore = new LiveState(k, drift(s, now), s.s0, s.s1, s.x0, s.x1, s.y0, s.y1, now);
    }

    private void keepStandIn() {
        if (standIn != null || current == null) return;
        // never a resting copy with the shade baked in: the shade is drawn over the small copy
        standIn = third(current.steady != null && !current.baked && !current.steady.isRecycled() ? current.steady : current.sharp);
        standInFadeAt = -1;
    }

    /** Gives {@code to} (the screensaver) a small copy of this photograph, so it opens on it rather than on black. */
    void lendStandIn(Backdrop to) {
        if (to == null || to.standIn != null) return;
        if (standIn != null && !standIn.isRecycled()) {
            try {
                to.standIn = standIn.copy(standIn.getConfig() != null ? standIn.getConfig() : Bitmap.Config.RGB_565, false);
            } catch (RuntimeException | OutOfMemoryError ignored) {
            }
        }
        if (to.standIn == null && current != null) to.standIn = third(current.sharp);
        to.standInFadeAt = -1;
        if (to.standIn != null) to.intro = 1f;
    }

    /** A third-size copy of {@code src} (0.4 MB, not 4), or null. */
    private static Bitmap third(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        try {
            return Bitmap.createScaledBitmap(src, Math.max(1, src.getWidth() / 3), Math.max(1, src.getHeight() / 3), true);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    /** A copy of the photograph on show, {@code w} pixels wide (null with none): for a card to show it. */
    Bitmap picture(int w) {
        Bitmap src = current != null ? current.sharp : null;
        if (src == null || src.isRecycled() || w <= 0) return null;
        try {
            int h = Math.max(1, Math.round(src.getHeight() * (w / (float) src.getWidth())));
            return Bitmap.createScaledBitmap(src, w, h, true);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private final List<Slide> retiring = new ArrayList<>();
    private final List<Bitmap> retiringBitmaps = new ArrayList<>();

    private void invalidateMirrors() {
        lastMirror = SystemClock.uptimeMillis();
        for (int i = 0; i < mirrors.size(); i++) {
            View v = mirrors.get(i);
            if (v.isShown() && v.getAlpha() > 0f) v.invalidate();
        }
    }

    /** Lets RenderThread finish frame N-1 before freeing a retired slide's bitmaps and tinted blurs. */
    private void deferRecycle(Slide old) {
        if (old == null) return;
        if (!isAttachedToWindow()) {
            old.recycle();
            return;
        }
        retiring.add(old);
        postOnAnimation(() -> postOnAnimation(() -> {
            if (retiring.remove(old)) old.recycle();
        }));
    }

    private void flushRetiring() {
        for (int i = 0; i < retiring.size(); i++) retiring.get(i).recycle();
        retiring.clear();
        for (int i = 0; i < retiringBitmaps.size(); i++) {
            Bitmap b = retiringBitmaps.get(i);
            if (!b.isRecycled()) b.recycle();
        }
        retiringBitmaps.clear();
    }

    private void postRecycle(Bitmap b) {
        if (b == null || b.isRecycled()) return;
        if (!isAttachedToWindow()) {
            b.recycle();
            return;
        }
        retiringBitmaps.add(b);
        postOnAnimation(() -> postOnAnimation(() -> {
            if (retiringBitmaps.remove(b) && !b.isRecycled()) b.recycle();
        }));
    }

    private void dropStandIn() {
        if (standIn != null) standIn.recycle();
        standIn = null;
        standInFadeAt = -1;
    }

    /** The small copy, filling the screen as the photograph does; how much of it still shows (1 = all). */
    private float drawStandIn(Canvas c) {
        if (standIn == null) return 0f;
        float rem = 1f;
        if (current != null) {
            long now = SystemClock.uptimeMillis();
            if (standInFadeAt < 0) standInFadeAt = now;
            float f = (now - standInFadeAt) / (float) STAND_IN_FADE_MS;
            if (f >= 1f) {
                // Never recycle a bitmap synchronously inside onDraw while RenderThread may still read it.
                Bitmap old = standIn;
                standIn = null;
                standInFadeAt = -1;
                postRecycle(old);
                return 0f;
            }
            rem = 1f - f;
        }
        float k = Math.max(getWidth() / (float) standIn.getWidth(), getHeight() / (float) standIn.getHeight()) * 1.08f;
        tmp.setScale(k, k);
        tmp.postTranslate((getWidth() - standIn.getWidth() * k) / 2f, (getHeight() - standIn.getHeight() * k) / 2f);
        paint.setAlpha(255);
        c.drawBitmap(standIn, tmp, paint);
        return rem;
    }

    /** Releases the background loader, callbacks and bitmaps when the host window is torn down. */
    void release() {
        stop();
        generation++;
        Gallery.removeUpdateListener(onGalleryUpdated);
        io.shutdownNow();
        main.removeCallbacksAndMessages(null);
        play(current, false);
        play(incoming, false);
        if (pending != null) pending.recycle();
        if (!isAttachedToWindow()) {
            if (current != null) current.recycle();
            if (incoming != null) incoming.recycle();
            flushRetiring();
            dropStandIn();
        } else {
            standIn = null;
            standInFadeAt = -1;
            retiring.clear();
            retiringBitmaps.clear();
        }
        current = null;
        incoming = null;
        pending = null;
        loading = false;
        loadingForStale = false;
        fastFade = false;
        manualStep = false;
        mirrors.clear();
        ticks.clear();
        glassFilters.clear();
        listener = null;
    }

    void skip() {
        if (incoming == null && pending == null && !loading) nextAt = 0;
        kick();
    }

    /**
     * Rack focus: 1 pulls the photograph soft and dim behind the interface, 0 brings it back sharp.
     */
    void setDefocus(float to, long ms) {
        // the same focus asked for again (home wakes it on every key): a fade on its way there carries
        // on rather than starting over, or a held D-pad kept the photograph redrawn every frame
        if (to == defocusTo && (ms > 0 || defocus == to)) return;
        defocusFrom = defocus;
        defocusTo = to;
        defocusMs = Math.max(1, ms);
        defocusStart = SystemClock.uptimeMillis();
        if (ms <= 0) {
            defocus = to;
            invalidate();
        }
        kick();
    }

    void setParallax(float px) {
        // Moving between tiles in the same column does not move the photograph.
        if (px == parallaxTo) return;
        parallaxFrom = parallax;
        parallaxTo = px;
        parallaxStart = SystemClock.uptimeMillis();
        kick();
    }

    int accent() {
        return accent;
    }

    /** Syncs the current wallpaper accent into {@link Ui#ambientTint} for adaptive glass tinting (HIGH mode). */
    void syncAmbientTint() {
        boolean adaptive = Prefs.on(getContext(), Prefs.ADAPTIVE_TINT);
        // Use the slide's existing palette on LOW too, without repainting the glass.
        Ui.horizonTint = !adaptive ? 0 : incoming != null && incoming.wall != null ? incoming.wall.accent :
                current != null ? accent : 0;
        if (calm || !adaptive) {
            Ui.ambientTint = 0;
        } else if (current != null || incoming != null) {
            Ui.ambientTint = accent;
        }
    }

    /** Avoids blowing Card/GlassFrame shader caches for imperceptible 1-2 LSB crossfade steps. */
    private static boolean tintChangedEnough(int a, int b) {
        if (a == 0 || b == 0) return a != b;
        return Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)) >= 12
                || Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)) >= 12
                || Math.abs((a & 0xFF) - (b & 0xFF)) >= 12;
    }

    /** Zero-based position of the photograph now on show, for the folio. */
    int index() {
        return index;
    }

    int count() {
        return walls.size();
    }

    boolean hasImage() {
        return current != null;
    }

    Wallpaper wallpaper() {
        return incoming != null ? incoming.wall : current != null ? current.wall : null;
    }

    void addTick(Tick t) {
        ticks.add(t);
    }

    /** Replays the fade-in from black, e.g. as the boot screen dissolves. */
    void restartIntro() {
        intro = 0f;
        introStart = current != null ? SystemClock.uptimeMillis() : -1;
        invalidate();
        kick();
    }

    void addMirror(View v) {
        if (!mirrors.contains(v)) mirrors.add(v);
    }

    void removeMirror(View v) {
        mirrors.remove(v);
    }

    /** When the drift last moved and the glass last followed: paced by the clock, not by counting frames. */
    private long lastDrift, lastMirror;

    /**
     * One frame. While something moves (a fade, the parallax, the rack focus, the intro) it asks for
     * the very next frame. Otherwise only the slow drift is left, which moves about a pixel a second:
     * it sleeps until its next step (15 a second, or 2 in Light mode) instead of waking the main
     * thread at every one of the screen's 60 refreshes to decide there was nothing to do.
     */
    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) return;
        long now = SystemClock.uptimeMillis();
        // a crossfade (or the intro) changes what the glass shows; the rack focus changes only the photograph.
        // Don't spin Choreographer while waiting for the first photo to decode (introStart < 0 or static standIn).
        boolean cross = incoming != null || (intro < 1f && introStart >= 0) || (standIn != null && current != null);
        boolean fade = cross || (now >= defocusStart && now - defocusStart < defocusMs);
        boolean parallax = now >= parallaxStart && now - parallaxStart < PARALLAX_MS;
        // Light mode: the photograph holds still (see path), so nothing is redrawn while nothing
        // changes. On a slow TV each redraw of the photograph and its glass took the GPU 15 ms, and
        // the drift's two a second landed in the middle of remote presses as stutter. HIGH: it drifts
        // while browsing or in photo mode. Protect the remote's frames even with Light off.
        boolean still = calm || Ui.reduceMotion || keyAt >= 0
                && restDrift(weakGpu, saver || photoMode && !(weakGpu && automaticPhoto),
                        now - keyAt, now < scrollingUntil);
        if (still != (stillSince >= 0)) {
            if (still) {
                stillSince = now;
            } else {
                stillMs += now - stillSince;
                stillSince = -1;
            }
        }
        long driftEvery = 66;
        boolean drift = !still && now - lastDrift >= driftEvery;
        // A frame can arrive after the animation deadline. Draw its exact endpoint once before resting.
        boolean moved = cross || parallax || drift || this.parallax != parallaxTo;
        boolean busy = moved || fade || defocus != defocusTo;

        if (busy) {
            if (drift) lastDrift = now;
            if (drift && !photoMode) Trouble.wallDrifts++;
            if (cross && !photoMode) Trouble.wallFades++;
            step(now);
            boolean redraw = moved || blursOnDefocus(current) || dimLevelFor(defocus) != dimLevel;
            if (redraw) {
                frame++;
                invalidate();
            }
            for (int i = 0; i < ticks.size(); i++) {
                Tick t = ticks.get(i);
                if (photoMode && t instanceof Bloom) continue;
                t.onTick(now);
            }
            // blur is 1/22 scale, so a 4dp parallax nudge is invisible inside glass; keep mirrors cached while focus animates
            // through a crossfade the glass follows every third frame: its blur changes too slowly for
            // the difference to show, and two dozen panes redrawn per frame is what made fades stutter.
            // Not through a rack focus: the glass's blur is the same at any focus, and every move of the
            // focus between the apps and the widgets had all of it redrawn twenty times a second
            if (!photoMode && (cross ? frame % 3 == 0 : drift && now - lastMirror >= (calm ? 500 : 200))) {
                if (incoming != null && !calm && Prefs.on(getContext(), Prefs.ADAPTIVE_TINT) && current != null
                        && tintChangedEnough(Ui.ambientTint, accent)) {
                    Ui.ambientTint = accent;
                }
                lastMirror = now;
                for (int i = 0; i < mirrors.size(); i++) {
                    View v = mirrors.get(i);
                    if (v.isShown() && v.getAlpha() > 0f) v.invalidate();
                }
            }
        }
        // a resting copy made for another softness, Light mode switched either way, or another screen
        fit(current);
        fit(incoming);
        // Light mode: no automatic decode or crossfade within ten seconds of a press;
        // explicit reloads (source/profile/Pure Black/delete) and wanted phone uploads apply right away.
        boolean urgent = stale || wanted != null || manualStep;
        boolean quiet = !calm || urgent || keyAt < 0 || now - keyAt >= QUIET_MS;
        if (pending != null && incoming == null && quiet) {
            Slide p = pending;
            pending = null;
            // it asks for the crossfade's frames itself
            begin(p);
            return;
        }
        String pin = pinCache;
        boolean heldByPin = !pin.isEmpty() && !photoMode && !manualStep && wanted == null && !stale
                && current != null && current.wall != null && pin.equals(wallKey(current.wall));
        long due = nextAt + (calm && photoMode && wanted == null && !stale ? Math.max(0, PHOTO_SHOW_MS - showMs) : 0);
        if (incoming == null && pending == null && !loading && !heldByPin && now >= due && quiet && current != null) {
            // refreshes the photograph list off the main thread before deciding whether to decode next
            load(index + 1, false);
        }
        Choreographer ch = Choreographer.getInstance();
        main.removeCallbacks(restFrame);
        if (fade || parallax || incoming != null) {
            ch.postFrameCallback(this);
        } else if (still) {
            if (!calm && !Ui.reduceMotion && weakGpu && now < scrollingUntil) {
                main.postDelayed(restFrame, scrollingUntil - now);
            } else if (!heldByPin) {
                // still, only the next photograph's time is looked out for: Choreographer stays idle
                long wake = due;
                if (!quiet && (pending != null || now >= due)) wake = Math.max(due, keyAt + QUIET_MS);
                if (current == null && !loading) wake = nextAt;
                scheduleRest(now, wake);
            }
        } else {
            ch.postFrameCallbackDelayed(this, Math.max(0, lastDrift + driftEvery - SystemClock.uptimeMillis() - 4));
        }
    }

    private void scheduleRest(long now, long wakeAt) {
        if (!running) return;
        main.removeCallbacks(restFrame);
        main.postDelayed(restFrame, Math.max(1000L, wakeAt - now));
    }

    private void scheduleRetryOrNext(long now, long wakeAt) {
        if (!running) return;
        if (stillSince >= 0 || calm || Ui.reduceMotion) scheduleRest(now, wakeAt);
        else kick();
    }

    /** Something has started to move: frames at once, not at the drift's next step. */
    void kick() {
        if (!running) return;
        main.removeCallbacks(restFrame);
        Choreographer ch = Choreographer.getInstance();
        ch.removeFrameCallback(this);
        ch.postFrameCallback(this);
    }

    private void step(long now) {
        if (introStart >= 0) {
            intro = Math.min(1f, (now - introStart) / (float) INTRO_MS);
            if (intro >= 1f) {
                introStart = -1;
                invalidateMirrors();
            }
        }
        if (incoming != null) {
            // A long crossfade is hundreds of full-screen draws on a small GPU. Leave
            // deliberate photo browsing and the separate screensaver at their chosen pace.
            long fadeDur = fastFade ? FAST_FADE_MS :
                    weakGpu && !saver && (!photoMode || automaticPhoto) ? 240 : FADE_MS;
            float f = Math.min(1f, (now - incoming.start) / (float) fadeDur);
            incoming.alpha = f * f * (3 - 2 * f);
            accent = Ui.mix(accentFrom, accentTo, incoming.alpha);
            if (f >= 1f) {
                fastFade = false;
                play(current, false);
                Slide old = current;
                current = incoming;
                incoming = null;
                current.alpha = 1f;
                accent = accentTo;
                syncAmbientTint();
                invalidateMirrors();
                deferRecycle(old);
                // a photo sent from the phone meanwhile goes straight on next
                nextAt = now + (wanted != null || stale ? 0 : showMs);
            }
        }
        float p = Math.min(1f, (now - parallaxStart) / (float) PARALLAX_MS);
        float e = 1f - (1f - p) * (1f - p) * (1f - p);
        parallax = p >= 1f ? parallaxTo : parallaxFrom + (parallaxTo - parallaxFrom) * e;
        float q = Math.min(1f, (now - defocusStart) / (float) defocusMs);
        defocus = q >= 1f ? defocusTo : defocusFrom + (defocusTo - defocusFrom) * (q * q * (3 - 2 * q));
        place(current, now);
        place(incoming, now);
    }

    private void place(Slide s, long now) {
        if (s == null) return;
        float w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        // a copy carrying the shade holds still through the intro: the shade lies on the screen, and
        // the intro's settle would carry it along with the photograph
        float settle = (s.baked || Ui.reduceMotion) ? 0f : 1f - intro;
        float px = Ui.reduceMotion ? 0f : parallax;
        position(s, w, h, drift(s, now), settle, px, s.m);
    }

    /** How far through its drift {@code s} is. */
    private float drift(Slide s, long now) {
        return Ui.clamp((driftNow(now) - s.drift0) / (float) DRIFT_MS, 0f, 1f);
    }

    /** Where {@code s} lies on a {@code w}x{@code h} screen, {@code t} of the way through its drift. */
    private static void position(Slide s, float w, float h, float t, float settle, float parallax, Matrix out) {
        float scale = s.s0 + (s.s1 - s.s0) * t;
        scale *= 1f + 0.10f * settle * settle;
        float maxX = (scale - 1f) * w / 2f, maxY = (scale - 1f) * h / 2f;
        float tx = Ui.clamp((s.x0 + (s.x1 - s.x0) * t) * maxX + parallax, -maxX, maxX);
        float ty = Ui.clamp((s.y0 + (s.y1 - s.y0) * t) * maxY, -maxY, maxY);
        float k = Math.max(w / s.sw, h / s.sh) * scale;
        out.setScale(k, k);
        out.postTranslate((w - s.sw * k) / 2f + tx, (h - s.sh * k) / 2f + ty);
    }

    /** The drift's own clock: the time it stood still left out, so it moves on from where it stopped. */
    private long driftNow(long now) {
        return now - stillMs - (stillSince >= 0 ? now - stillSince : 0);
    }

    private float introAlpha() {
        if (intro >= 1f) return 1f;
        float f = Math.min(1f, intro * 1.7f);
        return f * f * (3 - 2 * f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        long now = SystemClock.uptimeMillis();
        place(current, now);
        place(incoming, now);
        if (current != null) current.remakeFailAt = 0;
        if (incoming != null) incoming.remakeFailAt = 0;
        fit(current);
        fit(incoming);
    }

    /** Quantised rack-focus brightness (64 = full brightness, 45 = fully dimmed). */
    static int dimLevelFor(float d) {
        return Math.round(64 * (1f - 0.30f * d));
    }

    /** True when changing {@code defocus} blends between sharp and blurred layers rather than only dimming. */
    private boolean blursOnDefocus(Slide s) {
        if (s == null || s.sharp == null) return false;
        if (s.steady != null && s.anim == null && (shaded() || !s.baked)) return s.mixed > 0f;
        return s.soft != null && s.soft != s.sharp;
    }

    @Override
    protected void onDraw(Canvas c) {
        float ia = introAlpha();
        // the rack-focus dimming is a colour filter on the photo itself, not an extra full-screen fill
        int level = dimLevelFor(defocus);
        if (level != dimLevel) {
            dimLevel = level;
            int g = Math.round(255 * level / 64f);
            dim = level >= 64 ? null : new LightingColorFilter(Color.rgb(g, g, g), 0);
        }
        paint.setColorFilter(dim);
        boolean shaded = shaded();
        if (shade != null) shade.setBelow(shaded);
        float under = drawStandIn(c);
        boolean hasGif = (current != null && current.anim != null) || (incoming != null && incoming.anim != null);
        if (under == 0f && (current == null || ia < 1f || hasGif)) c.drawColor(Color.BLACK);
        // over the small copy the photograph fades in; with nothing under it, as it always did
        float over = under > 0f ? ia * (1f - under) : ia;
        // each slide's share of the finished frame (the incoming one lies over the current one),
        // and what's left of whatever lies under them both
        float in = incoming != null ? incoming.alpha * over : 0f;
        float cur = current != null ? current.alpha * over * (1f - in) : 0f;
        drawn = 1f - cur - in;
        drawSlide(c, current, cur, false, shaded);
        drawSlide(c, incoming, in, false, shaded);
        if (!shaded) return;
        // Light mode: the shade over everything live, then the resting copies that carry their own
        if (drawn > 0.002f) shade.drawOver(c);
        drawSlide(c, current, cur, true, true);
        drawSlide(c, incoming, in, true, true);
    }

    /**
     * The softness the home screen rests at. At exactly that level each photograph is drawn from
     * its pre-mixed copy: one full-screen pass instead of two, which on this GPU is the difference
     * between a frame inside 16 ms and one that misses it. Negative: no pre-mixed copies (screensaver).
     */
    private float steadyDefocus = -1f;

    void setSteadyDefocus(float d) {
        if (d == steadyDefocus) return;
        steadyDefocus = d;
        if (current != null) current.remakeFailAt = 0;
        if (incoming != null) incoming.remakeFailAt = 0;
        // the photographs on screen were pre-mixed at the old softness: mixed again on the loader,
        // so the resting picture doesn't jump when the setting changes (new ones come mixed right)
        fit(current);
        fit(incoming);
        invalidate();
    }

    /**
     * Draws {@code s}'s parts, {@code w} being its share of the finished frame: with {@code baked}
     * false the live ones (the sharp copy or a GIF, a soft copy, a resting copy without the shade),
     * with it true a resting copy that carries the shade. For a defocus d up to the softness s the
     * resting copy was mixed at, sharp·(1−d/s) + steady·(d/s) is exactly sharp·(1−d) + soft·d,
     * so no soft copy needs keeping.
     */
    private void drawSlide(Canvas c, Slide s, float w, boolean baked, boolean shaded) {
        if (s == null || s.sharp == null || w <= 0f) return;
        Bitmap st = s.steady;
        if (st != null && s.anim == null && (shaded || !s.baked) && drawable(c, st)) {
            // at exactly the resting softness (or a sharp baked copy with mixed == 0), one full-screen pass instead of two
            float t = s.mixed <= 0f || Math.abs(defocus - s.mixed) < 0.004f ? 1f : Ui.clamp(defocus / s.mixed, 0f, 1f);
            if (!baked) part(c, s, s.sharp, w * (1f - t));
            if (baked == s.baked) part(c, s, st, w * t);
            return;
        }
        if (baked) return;
        // no resting copy to use: the sharp copy (or the GIF) with the soft one over it, as far as defocused
        float d = s.soft != null && s.soft != s.sharp ? defocus : 0f;
        part(c, s, s.anim != null ? null : s.sharp, w * (1f - d));
        if (d > 0f) part(c, s, s.soft, w * d);
    }

    /**
     * One part of a slide (null: its GIF), {@code q} being its share of the finished frame. Laid at
     * that share of everything drawn so far, every part ends up with its own weight.
     */
    private void part(Canvas c, Slide s, Bitmap b, float q) {
        if (q < 0.002f) return;
        drawn += q;
        int a = Math.round(255 * q / drawn);
        if (b == null) {
            // the render thread steps the GIF's frames; this only places it
            if (a != s.animAlpha) s.anim.setAlpha(s.animAlpha = a);
            if (dim != s.animFilter) s.anim.setColorFilter(s.animFilter = dim);
            c.save();
            c.concat(s.m);
            s.anim.draw(c);
            c.restore();
            return;
        }
        if (b == s.bakedBitmap && s.bakedLevel > 0) {
            ColorFilter cf = null;
            if (dimLevel != s.bakedLevel) {
                int key = (dimLevel << 8) | s.bakedLevel;
                if (key != s.relKey) {
                    s.relKey = key;
                    float k = dimLevel / (float) s.bakedLevel;
                    android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
                    cm.setScale(k, k, k, 1f);
                    s.relDim = new android.graphics.ColorMatrixColorFilter(cm);
                }
                cf = s.relDim;
            }
            if (s.m.equals(s.bakedM) && b.getWidth() == getWidth() && b.getHeight() == getHeight()) {
                if (a >= 255 && cf == null) {
                    c.drawBitmap(b, 0f, 0f, null);
                } else {
                    flatPaint.setAlpha(a);
                    flatPaint.setColorFilter(cf);
                    c.drawBitmap(b, 0f, 0f, flatPaint);
                }
                return;
            }
            if (s.bakedM.invert(tmp)) {
                tmp.postConcat(s.m);
                flatPaint.setAlpha(a);
                flatPaint.setColorFilter(cf);
                flatPaint.setFilterBitmap(true);
                c.drawBitmap(b, tmp, flatPaint);
                flatPaint.setFilterBitmap(false);
                return;
            }
        }
        paint.setAlpha(a);
        if (b == s.sharp) {
            c.drawBitmap(b, s.m, paint);
            return;
        }
        tmp.set(s.m);
        tmp.preScale(s.sw / (float) b.getWidth(), s.sh / (float) b.getHeight());
        c.drawBitmap(b, tmp, paint);
    }

    /** A hardware bitmap can't be drawn into a software canvas (a screenshot, a test). */
    private static boolean drawable(Canvas c, Bitmap b) {
        return c.isHardwareAccelerated() || Build.VERSION.SDK_INT < 26 || b.getConfig() != Bitmap.Config.HARDWARE;
    }

    /** Light mode with the shade attached: the photograph carries it (see {@link #setShade}). */
    private boolean shaded() {
        return shade != null && calm;
    }

    /** The size the photograph fills: this view's, or before its first layout the screen's. */
    private int viewW() {
        return getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
    }

    private int viewH() {
        return getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
    }

    /** Has {@code s}'s resting copy made again when it was made for another softness, Light mode or screen. */
    private void fit(Slide s) {
        if (s == null || s.sharp == null || s.anim != null || s.remaking || s.wall != null && s.wall.black) return;
        boolean bake = shaded();
        if (steadyDefocus < 0f || steadyDefocus == 0f && !bake) return;
        if (s.remakeFailAt > 0 && SystemClock.uptimeMillis() - s.remakeFailAt < 15_000L) return;
        if (s.steady == null || s.mixed != steadyDefocus || s.baked != bake
                || bake && (s.bakedW != viewW() || s.bakedH != viewH() || s.bakedMode != shade.modeKey())) remake(s);
    }

    /**
     * Makes {@code s}'s resting copy again on the loader, the soft copy with it if it's gone; the
     * slide draws with what it has meanwhile. Its sharp copy, which the loader reads, isn't freed
     * before that's done (see {@link Slide#recycle}). No room: keeps the previous copy cleanly.
     */
    private void remake(final Slide s) {
        if (io.isShutdown()) return;
        s.remaking = true;
        final float d = steadyDefocus;
        final Scrim bake = shaded() ? shade : null;
        final int modeKey = bake != null ? bake.modeKey() : 0;
        final int vw = viewW(), vh = viewH();
        final float px = parallaxTo;
        // Light mode turned on mid-drift: the drift stands still where it was, and the shade lies there
        final float t = drift(s, SystemClock.uptimeMillis());
        final boolean lowEnd = Perf.lowEnd(getContext()), cheap = thrifty();
        // Copy immutable inputs onto a detached scratch Slide so steady() never mutates fields read by onDraw().
        final Slide scratch = new Slide();
        scratch.sharp = s.sharp;
        scratch.sw = s.sw;
        scratch.sh = s.sh;
        scratch.s0 = s.s0;
        scratch.s1 = s.s1;
        scratch.x0 = s.x0;
        scratch.x1 = s.x1;
        scratch.y0 = s.y0;
        scratch.y1 = s.y1;
        scratch.lumaTop = s.lumaTop;
        scratch.lumaBottom = s.lumaBottom;
        io.execute(() -> {
            Bitmap made = null;
            try {
                Bitmap soft = d > 0f ? (s.soft != null ? s.soft : soften(scratch.sharp, lowEnd, cheap)) : null;
                made = steady(scratch, soft, d, bake, vw, vh, px, t);
                if (soft != null && soft != s.soft) soft.recycle();
            } catch (Throwable e) {
                Trouble.caught("photo (resting copy)", e);
            }
            final Bitmap copy = made;
            if (io.isShutdown() || s.dropped) {
                if (copy != null) copy.recycle();
                return;
            }
            main.post(() -> {
                s.remaking = false;
                if (s.dropped || io.isShutdown()) {
                    if (copy != null) copy.recycle();
                    if (s.dropped) s.recycle();
                    return;
                }
                Bitmap old = s.steady;
                if (copy == null) {
                    // OOM while rebuilding: keep the previous steady copy intact and cool down before retrying fit()
                    s.remakeFailAt = SystemClock.uptimeMillis();
                    return;
                }
                s.remakeFailAt = 0;
                s.steady = copy;
                s.mixed = d;
                s.baked = bake != null;
                s.bakedW = vw;
                s.bakedH = vh;
                s.bakedMode = s.baked ? modeKey : 0;
                if (s.baked) {
                    s.bakedBitmap = scratch.bakedBitmap;
                    s.bakedM.set(scratch.bakedM);
                    s.bakedLevel = scratch.bakedLevel;
                } else {
                    s.bakedBitmap = null;
                    s.bakedLevel = 0;
                }
                s.relKey = -1;
                s.relDim = null;
                if (old != null && old != s.sharp && old != s.soft) postRecycle(old);
                if (s.soft != null && s.soft != s.sharp) {
                    Bitmap oldSoft = s.soft;
                    s.soft = null;
                    postRecycle(oldSoft);
                }
                invalidate();
            });
        });
    }

    /** The current slide's blur when the backdrop is settled (not cross-fading or fading in), else null. */
    Bitmap steadyBlur() {
        return incoming == null && introAlpha() >= 1f && current != null && current.alpha >= 1f ? current.blur : null;
    }

    /**
     * The blurred scene filling a rounded rectangle, as seen from a view whose top-left sits at
     * (ox, oy): a single draw with anti-aliased corners and no clip. The paint's colour filter
     * carries the glass tint, so a whole pane costs one pass over its pixels.
     */
    void drawBlurRound(Canvas c, RectF r, float radius, float ox, float oy, Paint p) {
        float ia = introAlpha();
        ColorFilter cf = p.getColorFilter();
        blurRound(c, current, r, radius, ox, oy, p, ia, cf);
        blurRound(c, incoming, r, radius, ox, oy, p, ia, cf);
        p.setShader(null);
        p.setColorFilter(cf);
    }

    private void blurRound(Canvas c, Slide s, RectF r, float radius, float ox, float oy, Paint p, float ia, ColorFilter cf) {
        if (s == null || s.blur == null) return;
        BitmapShader sh = null;
        if (calm && cf != null) {
            if (glassFilters.size() < 16) glassFilters.add(cf);
            sh = s.tintedShader(cf);
        }
        if (sh != null) {
            p.setColorFilter(null);
        } else {
            if (s.blurShader == null) s.blurShader = new BitmapShader(s.blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            sh = s.blurShader;
            p.setColorFilter(cf);
        }
        tmp.set(s.m);
        tmp.preScale(s.sw / (float) s.blur.getWidth(), s.sh / (float) s.blur.getHeight());
        tmp.postTranslate(-ox, -oy);
        sh.setLocalMatrix(tmp);
        p.setShader(sh);
        p.setAlpha(Math.round(255 * s.alpha * ia));
        if (calm && radius <= 0f) c.drawRect(r, p);
        else c.drawRoundRect(r, radius, radius, p);
    }

    private void load(int i, boolean first) {
        // released (the screensaver ended): a late draw asking for the next photo must not reach the closed loader
        if (io.isShutdown()) return;
        loading = true;
        final int gen = generation;
        Context c = getContext();
        final long prevStamp = wallStamp;
        final boolean empty = walls.isEmpty();
        Context app = c.getApplicationContext();
        final Context ctx = app != null ? app : c;
        io.execute(() -> {
            WallList list = null;
            try {
                list = readWalls(ctx, prevStamp, empty);
            } catch (Throwable e) {
                Trouble.caught("photo (list)", e);
            }
            final WallList refreshed = list;
            main.post(() -> {
                if (gen != generation) return;
                if (refreshed != null) {
                    wallStamp = refreshed.stamp;
                    walls.clear();
                    walls.addAll(refreshed.walls);
                }
                if (!first && current != null && (walls.isEmpty() || (walls.size() <= 1 && wanted == null && !stale && onWall(current.wall)))) {
                    loading = false;
                    loadingForStale = false;
                    manualStep = false;
                    fastFade = false;
                    long now = SystemClock.uptimeMillis();
                    nextAt = now + showMs;
                    long due = nextAt + (calm && photoMode && wanted == null && !stale ? Math.max(0, PHOTO_SHOW_MS - showMs) : 0);
                    scheduleRetryOrNext(now, due);
                    return;
                }
                if (walls.isEmpty() || io.isShutdown()) {
                    loading = false;
                    loadingForStale = false;
                    manualStep = false;
                    fastFade = false;
                    return;
                }
                decodeNext(gen, first);
            });
        });
    }

    private void decodeNext(final int gen, final boolean first) {
        // this load comes from the fresh list, so whatever made the old one stale is handled
        final boolean wasStale = stale;
        stale = false;
        loadingForStale = wasStale;
        final boolean manual = manualStep;
        manualStep = false;
        final LiveState restore = pendingRestore;
        pendingRestore = null;
        final boolean hadWanted = wanted != null;
        int want = wanted != null ? indexOfWall(wanted) : -1;
        wanted = null;
        int pinIdx = -1;
        if (want < 0 && !manual && !photoMode && (first || wasStale)) {
            String pin = pinCache;
            if (!pin.isEmpty()) {
                pinIdx = indexOfWall(pin);
                // Pinned file/source is gone after a reload: drop the stale pin so it doesn't hijack later.
                if (pinIdx < 0 && wasStale && !saver) setPin(getContext(), "");
            }
        }
        // Reload while the pinned wallpaper is still active and valid: keep it on screen without re-decoding
        if (pinIdx >= 0 && !first && current != null && current.wall != null
                && wallKey(walls.get(pinIdx)).equals(wallKey(current.wall))) {
            loading = false;
            loadingForStale = false;
            nextAt = SystemClock.uptimeMillis() + showMs;
            return;
        }
        int f = (want >= 0 || pinIdx >= 0 || manual) ? -1 : fresh();
        final int idx = want >= 0 ? want : pinIdx >= 0 ? pinIdx : f >= 0 ? f : deal();
        if (f >= 0) prefs.edit().putString("daily_seen", walls.get(f).day).apply();
        final Wallpaper w = walls.get(idx);
        final Scrim bake = shaded() ? shade : null;
        final int vw = viewW(), vh = viewH();
        final float px = parallaxTo;
        final boolean immediate = manual || wasStale || hadWanted;
        io.execute(() -> {
            if (gen != generation) return;
            Slide made;
            try {
                made = decode(w, bake, vw, vh, px, restore);
            } catch (Throwable e) {
                // whatever happened, the answer still goes back: "loading" must never stay stuck on
                Trouble.caught("photo", e);
                made = null;
            }
            final Slide s = made;
            if (gen != generation || io.isShutdown()) {
                if (s != null) s.recycle();
                return;
            }
            main.post(() -> {
                if (gen != generation || io.isShutdown()) {
                    if (s != null) s.recycle();
                    return;
                }
                loading = false;
                loadingForStale = false;
                index = idx;
                if (s == null) {
                    fastFade = false;
                    // nothing on screen yet (the boot screen is waiting for it): the next photograph
                    // at once, a few times, rather than five seconds of waiting each
                    failures++;
                    long now = SystemClock.uptimeMillis();
                    nextAt = now + (current == null && failures < Math.min(4, walls.size()) ? 0 : 5_000);
                    if (nextAt <= now && running) load(idx + 1, first);
                    else scheduleRetryOrNext(now, nextAt);
                    return;
                }
                failures = 0;
                prefs.edit().putInt("wall", idx).apply();
                // Light mode: an automatic arrival while the remote is in use waits for it to rest (doFrame);
                // an explicit manual step, reload (source/profile/Pure Black/delete), or phone upload goes on right away
                long now = SystemClock.uptimeMillis();
                if (!immediate && current != null && calm && keyAt >= 0 && now - keyAt < QUIET_MS) {
                    if (pending != null) deferRecycle(pending);
                    pending = s;
                    scheduleRest(now, keyAt + QUIET_MS);
                } else {
                    begin(s, manual);
                }
            });
        });
    }

    private static String key(Wallpaper w) {
        return wallKey(w);
    }

    /** {@code w} is still among the photographs (not removed with its source, or by hand). */
    private boolean onWall(Wallpaper w) {
        if (w == null) return true;
        String k = wallKey(w);
        for (Wallpaper x : walls) if (k.equals(wallKey(x))) return true;
        return false;
    }

    /**
     * The next photograph, from a shuffled deck the home screen and the screensaver share. Each kept
     * its own place in the rotation before, and the home screen wrote its (older) place back over
     * the screensaver's, so the screensaver kept starting from the same few photographs. Now the
     * deck lives in the settings and is read afresh every turn: nothing repeats until everything
     * has been shown, restarts included. New photographs join at random places. Sky Sync deals the
     * next card whose light suits the sky outside; the others wait their turn in the deck.
     */
    private int deal() {
        int n = walls.size();
        java.util.Map<String, Integer> at = new java.util.HashMap<>();
        for (int k = 0; k < n; k++) at.put(wallKey(walls.get(k)), k);
        String[] saved = android.text.TextUtils.split(prefs.getString("wall_deck", ""), "\n");
        java.util.Set<String> known = new java.util.HashSet<>(java.util.Arrays.asList(
                android.text.TextUtils.split(prefs.getString("wall_known", ""), "\n")));
        List<String> deck = new ArrayList<>();
        for (String k : saved) if (at.containsKey(k)) deck.add(k);
        List<String> recent = new ArrayList<>();
        for (String k : android.text.TextUtils.split(prefs.getString("wall_recent", ""), "\n")) if (at.containsKey(k)) recent.add(k);
        for (String k : at.keySet()) {
            if (!known.contains(k)) {
                deck.add(rnd.nextInt(deck.size() + 1), k);
                known.add(k);
            }
        }
        Sun.Phase phase = Sun.phase(System.currentTimeMillis());
        String curKey = current != null && current.wall != null ? wallKey(current.wall) : null;
        int pick = suiting(deck, at, phase, n > 1 ? curKey : null);
        if (pick < 0) {
            // Nothing left in the deck for this light: its next card all the same. The light's own
            // cards come first, but they never start a new round on their own: a reshuffle here put
            // the evening's dozen dark photographs on again and again while the rest of the deck,
            // never dealt, waited for morning, and the wall went round the same few all night.
            for (int k = 0; k < deck.size(); k++) {
                String cand = deck.get(k);
                if (!recent.contains(cand) && (n <= 1 || !cand.equals(curKey))) {
                    pick = k;
                    break;
                }
            }
            for (int k = 0; pick < 0 && k < deck.size(); k++) {
                if (n <= 1 || !deck.get(k).equals(curKey)) pick = k;
            }
        }
        if (pick < 0) {
            // the deck is spent: a fresh shuffle,
            // with the dozen shown most recently at the back, oldest first, so none of them comes straight back
            deck.clear();
            for (String k : at.keySet()) if (!recent.contains(k)) deck.add(k);
            java.util.Collections.shuffle(deck, rnd);
            int unseen = deck.size();
            deck.addAll(recent);
            known.clear();
            known.addAll(at.keySet());
            // the light's own cards first, but never one just shown: with a single night photograph
            // in the collection, every reshuffle dealt it again and it stayed on all evening
            pick = suiting(deck.subList(0, unseen), at, phase, n > 1 ? curKey : null);
            if (pick < 0) {
                for (int k = 0; k < deck.size(); k++) {
                    if (n <= 1 || !deck.get(k).equals(curKey)) {
                        pick = k;
                        break;
                    }
                }
                if (pick < 0) pick = 0;
            }
        }
        String k = deck.remove(pick);
        recent.remove(k);
        recent.add(k);
        int keep = Math.max(1, Math.min(12, n / 2));
        while (recent.size() > keep) recent.remove(0);
        prefs.edit().putString("wall_deck", android.text.TextUtils.join("\n", deck))
                .putString("wall_known", android.text.TextUtils.join("\n", known))
                .putString("wall_recent", android.text.TextUtils.join("\n", recent)).apply();
        return at.get(k);
    }

    /** The first card in {@code deck} whose light suits {@code phase} (your own photos always do), never repeating {@code avoid}, or -1. */
    private int suiting(List<String> deck, java.util.Map<String, Integer> at, Sun.Phase phase, String avoid) {
        for (int k = 0; k < deck.size(); k++) {
            String dk = deck.get(k);
            if (avoid != null && dk.equals(avoid)) continue;
            Wallpaper w = walls.get(at.get(dk));
            if (w.mine || w.black || Sun.suits(w.mood, phase)) return k;
        }
        return -1;
    }

    /** The photograph on show's tiny frosted copy, for the cover over a slow Home on older Fire TVs ({@link HomeCover}). */
    static volatile Bitmap lastBlur;

    private void begin(Slide s) {
        begin(s, false);
    }

    private void begin(Slide s, boolean manual) {
        lastBlur = s.blur;
        long now = SystemClock.uptimeMillis();
        s.start = now;
        s.drift0 = s.restoreDriftT >= 0f
                ? driftNow(now) - Math.round(s.restoreDriftT * DRIFT_MS)
                : driftNow(now);
        recordHistory(s.wall);
        boolean first = current == null;
        fastFade = manual && !first;
        if (first) {
            s.alpha = 1f;
            current = s;
            accent = accentFrom = accentTo = s.wall.accent;
            nextAt = now + (wanted != null || stale ? 0 : showMs);
            if (intro < 1f) introStart = now;
        } else {
            if (incoming != null) {
                play(incoming, false);
                deferRecycle(incoming);
            }
            s.alpha = 0f;
            incoming = s;
            accentFrom = accent;
            accentTo = s.wall.accent;
        }
        place(s, now);
        fit(s);
        syncAmbientTint();
        if (first) invalidateMirrors();
        if (running) play(s, true);
        // a crossfade (or the first photograph) needs every frame from now
        kick();
        if (listener != null) listener.onWallpaperChanged(s.wall, s.lumaTop, s.lumaBottom, first);
        invalidate();
    }

    private void recordHistory(Wallpaper w) {
        if (w == null || w.black) return;
        String k = wallKey(w);
        if (k.isEmpty()) return;
        if (historyPos >= 0 && historyPos < history.size() && k.equals(history.get(historyPos))) return;
        if (historyPos >= 0 && historyPos < history.size() - 1) {
            history.subList(historyPos + 1, history.size()).clear();
        }
        history.add(k);
        while (history.size() > HISTORY_MAX) history.remove(0);
        historyPos = history.size() - 1;
    }

    private void path(Slide s) {
        boolean zoomIn = rnd.nextBoolean();
        float lo = 1.05f + rnd.nextFloat() * 0.03f, hi = lo + 0.08f + rnd.nextFloat() * 0.04f;
        s.s0 = zoomIn ? lo : hi;
        s.s1 = zoomIn ? hi : lo;
        s.x0 = rnd.nextFloat() * 1.6f - 0.8f;
        s.x1 = -Math.signum(s.x0) * (0.3f + rnd.nextFloat() * 0.5f);
        s.y0 = rnd.nextFloat() - 0.5f;
        s.y1 = rnd.nextFloat() - 0.5f;
        // Light mode or Reduce motion: framed once and held, so a redraw for any other reason doesn't move it either
        if (calm || Ui.reduceMotion) {
            s.s1 = s.s0;
            s.x1 = s.x0;
            s.y1 = s.y0;
        }
    }

    private void applyPath(Slide s, LiveState restore) {
        if (restore != null) {
            float t = Ui.clamp(restore.driftT, 0f, 1f);
            s.restoreDriftT = t;
            if (calm || Ui.reduceMotion) {
                s.s0 = s.s1 = restore.s0 + (restore.s1 - restore.s0) * t;
                s.x0 = s.x1 = restore.x0 + (restore.x1 - restore.x0) * t;
                s.y0 = s.y1 = restore.y0 + (restore.y1 - restore.y0) * t;
            } else {
                s.s0 = restore.s0;
                s.s1 = restore.s1;
                s.x0 = restore.x0;
                s.x1 = restore.x1;
                s.y0 = restore.y0;
                s.y1 = restore.y1;
            }
        } else {
            path(s);
        }
    }

    /**
     * Pure black with the faintest night-blue glow from the top left, so the glass still has
     * something to frost; on an OLED screen almost every pixel stays off.
     */
    private static Bitmap blackWall() {
        int w = 640, h = 360;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.BLACK);
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new android.graphics.RadialGradient(w * 0.22f, -h * 0.1f, w * 0.85f,
                new int[]{0xFF101827, 0xFF06080E, 0xFF000000}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        return b;
    }

    /**
     * Reads {@code w} into a slide, framed (see path); given {@code bake}, its resting copy carries that
     * shade as it will lie over a {@code vw}x{@code vh} screen with the photograph {@code px} aside.
     */
    private Slide decode(Wallpaper w, Scrim bake, int vw, int vh, float px) {
        return decode(w, bake, vw, vh, px, null);
    }

    private Slide decode(Wallpaper w, Scrim bake, int vw, int vh, float px, LiveState restore) {
        LiveState matched = restore != null && restore.key != null && restore.key.equals(wallKey(w)) ? restore : null;
        if (w.black) {
            Bitmap b = blackWall();
            Slide s = new Slide();
            s.wall = w;
            s.sharp = b;
            s.sw = b.getWidth();
            s.sh = b.getHeight();
            s.blur = blur(b);
            if (calm) for (ColorFilter cf : glassFilters) s.tintedShader(cf);
            s.soft = b;
            s.lumaTop = s.lumaBottom = 0f;
            applyPath(s, matched);
            return s;
        }
        try {
            Bitmap b = read(w);
            if (b == null) return null;
            b.prepareToDraw();
            Slide s = new Slide();
            s.wall = w;
            s.sharp = b;
            s.sw = b.getWidth();
            s.sh = b.getHeight();
            if (w.gif && Build.VERSION.SDK_INT >= 28) {
                s.anim = gif(w.path, s.sw, s.sh);
                if (s.anim != null) s.anim.setBounds(0, 0, s.sw, s.sh);
            }
            applyPath(s, matched);
            s.blur = blur(b);
            if (calm) for (ColorFilter cf : glassFilters) s.tintedShader(cf);
            s.lumaTop = luma(s.blur, 0f, 0f, 0.62f, 0.66f);
            s.lumaBottom = luma(s.blur, 0f, 0.6f, 1f, 1f);
            // the soft copy is an ingredient of the resting copy (and of a GIF's defocus) and goes
            // once that's made; in Light mode a sharp (0) resting copy still bakes the shade into one pass
            float d = steadyDefocus;
            if (d > 0f || d == 0f && bake != null) {
                if (d > 0f) s.soft = soften(b, Perf.lowEnd(getContext()), thrifty());
                float initT = s.restoreDriftT >= 0f ? s.restoreDriftT : 0f;
                Bitmap st = s.anim == null ? steady(s, s.soft, d, bake, vw, vh, px, initT) : null;
                if (st != null) {
                    s.steady = st;
                    s.mixed = d;
                    s.baked = bake != null;
                    s.bakedW = vw;
                    s.bakedH = vh;
                    s.bakedMode = bake != null ? bake.modeKey() : 0;
                    if (s.soft != null) {
                        s.soft.recycle();
                        s.soft = null;
                    }
                }
            }
            return s;
        } catch (IOException | RuntimeException e) {
            return null;
        } catch (OutOfMemoryError e) {
            // a 1 GB TV short of room: this photograph is skipped, the home screen stays
            Trouble.caught("photo (memory)", e);
            return null;
        }
    }

    private java.io.InputStream open(Wallpaper w) throws IOException {
        return w.onDisk() ? new java.io.FileInputStream(w.path) : getContext().getAssets().open("wallpapers/" + w.file);
    }

    /**
     * The photograph, no larger than the screen at the drift's deepest zoom (1.2x; Light mode,
     * which holds it still, 1.1x): a 1080p photograph on a 720p TV would hold twice the memory for
     * detail no one can see. On physical 4K TVs running a 1080p UI framebuffer (non-Light, non-thrifty),
     * target decode preserves crisp 2560x1440 / 3840x2160 photography up to maxTex instead of downscaling
     * to 1080p before Ken Burns zoom.
     */
    private Bitmap read(Wallpaper w) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = open(w)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int displayW = Math.max(dm.widthPixels, dm.heightPixels);
        // sized to the window the photograph is drawn in (on a 4K TV whose apps draw at 1080p, a
        // larger decode would be scaled away and only cost memory)
        int displayH = Math.min(dm.widthPixels, dm.heightPixels);
        int iw = o.outWidth, ih = o.outHeight, tw = iw, th = ih;
        float k = (calm ? 1.1f : 1.2f) * Math.max(displayW / (float) iw, displayH / (float) ih);
        if (k < 0.95f) {
            tw = Math.max(1, Math.round(iw * k));
            th = Math.max(1, Math.round(ih * k));
        }
        int maxTex = Perf.lowEnd(getContext()) ? 2048 : 4096;
        if (tw > maxTex || th > maxTex) {
            float cap = Math.min(maxTex / (float) tw, maxTex / (float) th);
            tw = Math.max(1, Math.round(tw * cap));
            th = Math.max(1, Math.round(th * cap));
        }
        int sample = 1;
        while (iw / (sample * 2) >= tw && ih / (sample * 2) >= th) sample *= 2;
        Bitmap b = thrifty() && !w.gif ? banded(w, sample, tw, th) : null;
        if (b == null) {
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            if (tw != iw) {
                o.inScaled = true;
                o.inDensity = (iw + sample - 1) / sample;
                o.inTargetDensity = tw;
            }
            if (thrifty()) o.inPreferredConfig = Bitmap.Config.RGB_565;
            try (InputStream in = open(w)) {
                b = BitmapFactory.decodeStream(in, null, o);
            }
        }
        // drawn through matrices only: no density of its own to scale by anywhere
        if (b != null) b.setDensity(Bitmap.DENSITY_NONE);
        return b;
    }

    /** A 16-bit photograph decoded in strips (see {@link #bands}); null where this image can't be read that way. */
    private Bitmap banded(Wallpaper w, int sample, int tw, int th) {
        Bitmap out = null;
        BitmapRegionDecoder rd = null;
        try (InputStream in = open(w)) {
            rd = BitmapRegionDecoder.newInstance(in, false);
            out = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565);
            Matrix m = new Matrix();
            m.setScale(tw / (float) rd.getWidth(), th / (float) rd.getHeight());
            if (bands(rd, sample, m, out)) return out;
        } catch (IOException | RuntimeException e) {
            // a format the strips can't be read from: decoded whole instead
        } finally {
            if (rd != null) rd.recycle();
        }
        if (out != null) out.recycle();
        return null;
    }

    /**
     * Draws the image {@code rd} reads into {@code into} through {@code m} (image pixels to its
     * pixels: a scale and a shift), in as few strips as {@link #BAND_BYTES} allows, each decoded at
     * full colour (every {@code sample}th pixel) and drawn through a dithering shader. A 16-bit copy
     * made this way keeps its skies smooth: the decoder's own 16-bit output truncates, and a plain
     * same-size copy into 16 bits takes a path that doesn't dither. Few strips, because the decoder
     * reads the image again from its top for every one: in strips of 64 rows a photograph cost a weak
     * TV five to ten times its own decoding, seconds of it as home came up. False if a strip won't decode.
     */
    static boolean bands(BitmapRegionDecoder rd, int sample, Matrix m, Bitmap into) {
        int iw = rd.getWidth(), ih = rd.getHeight(), w = into.getWidth(), h = into.getHeight();
        Matrix inv = new Matrix(), local = new Matrix();
        if (!m.invert(inv)) return false;
        float[] v = new float[9];
        m.getValues(v);
        float most = Math.max(64f, BAND_BYTES / (4f * iw / sample)) * sample * v[Matrix.MSCALE_Y];
        int strips = Math.max(1, (int) Math.ceil(h / most));
        int step = Math.max(8, (h + strips - 1) / strips);
        // a few rows and columns beyond each strip, so the filter never reaches past its edge
        int pad = 2 * sample, grid = 2 * sample;
        Canvas c = new Canvas(into);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        RectF r = new RectF();
        Rect src = new Rect();
        for (int y = 0; y < h; y += step) {
            int y1 = Math.min(h, y + step);
            r.set(0, y, w, y1);
            inv.mapRect(r);
            // starting on whole steps of the sample, every strip samples the same grid of the image; on
            // even ones, because WebP starts a strip asked for at an odd row a row early and says nothing
            src.set(Math.max(0, ((int) Math.floor(r.left) - pad) / grid * grid),
                    Math.max(0, ((int) Math.floor(r.top) - pad) / grid * grid),
                    Math.min(iw, (int) Math.ceil(r.right) + pad), Math.min(ih, (int) Math.ceil(r.bottom) + pad));
            if (src.isEmpty()) continue;
            Bitmap band = rd.decodeRegion(src, o);
            if (band == null) return false;
            local.setScale(src.width() / (float) band.getWidth(), src.height() / (float) band.getHeight());
            local.postTranslate(src.left, src.top);
            local.postConcat(m);
            BitmapShader sh = new BitmapShader(band, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            sh.setLocalMatrix(local);
            p.setShader(sh);
            c.drawRect(0, y, w, y1, p);
            p.setShader(null);
            band.recycle();
        }
        return true;
    }

    private boolean thrifty() {
        if (thrifty == null) thrifty = Perf.lowEnd(getContext()) || Perf.tightRam(getContext());
        return thrifty;
    }

    /**
     * A GIF that plays on the render thread, decoded no larger than the screen it covers. Each frame
     * replaces the last in one buffer, so even a long GIF costs about one photograph's memory.
     */
    @android.annotation.TargetApi(28)
    private Drawable gif(String path, int w, int h) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int vw = getWidth() > 0 ? getWidth() : dm.widthPixels, vh = getHeight() > 0 ? getHeight() : dm.heightPixels;
        int maxTex = Perf.lowEnd(getContext()) ? 2048 : 4096;
        try {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(new File(path)), (d, info, src) -> {
                android.util.Size sz = info != null ? info.getSize() : null;
                int srcW = sz != null && sz.getWidth() > 0 ? sz.getWidth() : w;
                int srcH = sz != null && sz.getHeight() > 0 ? sz.getHeight() : h;
                int[] target = gifTargetSize(srcW, srcH, vw, vh, maxTex);
                if (target[0] != srcW || target[1] != srcH) d.setTargetSize(target[0], target[1]);
            });
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Target decode size for an animated GIF from its intrinsic size, bounded by viewport and {@code maxTex}. */
    static int[] gifTargetSize(int srcW, int srcH, int vw, int vh, int maxTex) {
        if (srcW <= 0 || srcH <= 0) return new int[]{1, 1};
        float k = Math.max(vw / (float) srcW, vh / (float) srcH);
        int gw = k < 1f ? Math.max(1, Math.round(srcW * k)) : srcW;
        int gh = k < 1f ? Math.max(1, Math.round(srcH * k)) : srcH;
        if (gw > maxTex || gh > maxTex) {
            float cap = Math.min(maxTex / (float) gw, maxTex / (float) gh);
            gw = Math.max(1, Math.round(gw * cap));
            gh = Math.max(1, Math.round(gh * cap));
        }
        return new int[]{gw, gh};
    }

    /**
     * {@code sharp} with {@code soft} laid over it at {@code k}, exactly as the two draws would
     * composite, at no more than the screen's size (it is only ever drawn filling the screen).
     */
    private Bitmap mix(Bitmap sharp, Bitmap soft, float k) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int sw = Math.max(dm.widthPixels, dm.heightPixels), sh = Math.min(dm.widthPixels, dm.heightPixels);
        float sc = Math.min(1f, Math.max(sw / (float) sharp.getWidth(), sh / (float) sharp.getHeight()));
        int w = Math.max(1, Math.round(sharp.getWidth() * sc)), h = Math.max(1, Math.round(sharp.getHeight() * sc));
        try {
            Bitmap out = Bitmap.createBitmap(w, h, thrifty() ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            android.graphics.Rect all = new android.graphics.Rect(0, 0, w, h);
            c.drawBitmap(sharp, null, all, p);
            p.setAlpha(Math.round(255 * k));
            c.drawBitmap(soft, null, all, p);
            return out;
        } catch (OutOfMemoryError e) {
            // without it, the two draws still work
            return null;
        }
    }

    /**
     * The resting copy: {@code soft} mixed over the sharp copy at {@code d} and, given {@code bake},
     * that shade and its grain over it as they'll lie on a {@code vw}x{@code vh} screen, the
     * photograph held {@code t} of the way through its drift (Light mode holds it still), {@code px}
     * aside. Baked, it's a hardware bitmap on Android 9 and later, with no copy left in the app's
     * memory. Null without room.
     */
    private Bitmap steady(Slide s, Bitmap soft, float d, Scrim bake, int vw, int vh, float px, float t) {
        if (bake != null && vw > 0 && vh > 0) {
            try {
                Bitmap out = Bitmap.createBitmap(vw, vh, thrifty() ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
                Matrix m = new Matrix();
                position(s, vw, vh, t, 0f, px, m);
                int level = dimLevelFor(d);
                ColorFilter cf = null;
                if (level < 64) {
                    int g = Math.round(255 * level / 64f);
                    cf = new LightingColorFilter(Color.rgb(g, g, g), 0);
                }
                Canvas c = new Canvas(out);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                p.setColorFilter(cf);
                c.drawBitmap(s.sharp, m, p);
                if (soft != null && soft != s.sharp && d > 0f) {
                    Matrix sm = new Matrix(m);
                    sm.preScale(s.sw / (float) soft.getWidth(), s.sh / (float) soft.getHeight());
                    p.setAlpha(Math.round(255 * d));
                    c.drawBitmap(soft, sm, p);
                }
                bake.bake(c, vw, vh, s.lumaTop, s.lumaBottom, cf);
                Bitmap ret = out;
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        Bitmap hw = out.copy(Bitmap.Config.HARDWARE, false);
                        // off a device (a test's runtime) the "copy" comes back as an empty software bitmap
                        if (hw != null && hw.getConfig() == Bitmap.Config.HARDWARE) {
                            out.recycle();
                            ret = hw;
                        } else if (hw != null) {
                            hw.recycle();
                        }
                    } catch (RuntimeException | OutOfMemoryError e) {
                        // it stays in software
                    }
                }
                if (ret == out) out.prepareToDraw();
                s.bakedBitmap = ret;
                s.bakedM.set(m);
                s.bakedLevel = level;
                return ret;
            } catch (OutOfMemoryError e) {
                return null;
            }
        }
        Bitmap out = mix(s.sharp, soft, d);
        if (out != null) out.prepareToDraw();
        return out;
    }

    static Bitmap blur(Bitmap src) {
        return blur(src, 4);
    }

    static Bitmap blur(Bitmap src, int r) {
        Bitmap quarter = Bitmap.createScaledBitmap(src, Math.max(1, src.getWidth() / 4), Math.max(1, src.getHeight() / 4), true);
        Bitmap small = Bitmap.createScaledBitmap(quarter, 128, 72, true);
        if (quarter != src && quarter != small) quarter.recycle();
        int w = small.getWidth(), h = small.getHeight();
        int[] px = new int[w * h], tmp = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != src) small.recycle();
        for (int pass = 0; pass < 3; pass++) {
            boxBlurH(px, tmp, w, h, r);
            boxBlurV(tmp, px, w, h, r);
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /**
     * A shallow depth-of-field copy: detail melts but shapes stay readable, like a lens racked to the
     * foreground. {@code thrifty}: half the memory in 16-bit colour, on a TV short of it; elsewhere full colour, no banding.
     */
    static Bitmap soften(Bitmap src, boolean lowEnd, boolean thrifty) {
        int tw = lowEnd ? 512 : 768, th = lowEnd ? 288 : 432;
        Bitmap small = Bitmap.createScaledBitmap(src, tw, th, true);
        int w = small.getWidth(), h = small.getHeight();
        int[] px = new int[w * h], tmp = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != src) small.recycle();
        for (int pass = 0; pass < 3; pass++) {
            boxBlurH(px, tmp, w, h, 1);
            boxBlurV(tmp, px, w, h, 1);
        }
        return Bitmap.createBitmap(px, w, h, thrifty ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
    }

    private static void boxBlurH(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        if (w <= div) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int sr = 0, sg = 0, sb = 0;
                for (int k = -r; k <= r; k++) {
                    int c = in[row + Math.max(0, Math.min(w - 1, k))];
                    sr += (c >> 16) & 0xFF;
                    sg += (c >> 8) & 0xFF;
                    sb += c & 0xFF;
                }
                for (int x = 0; x < w; x++) {
                    out[row + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                    int cOut = in[row + Math.max(0, x - r)];
                    int cIn = in[row + Math.min(w - 1, x + r + 1)];
                    sr += ((cIn >> 16) & 0xFF) - ((cOut >> 16) & 0xFF);
                    sg += ((cIn >> 8) & 0xFF) - ((cOut >> 8) & 0xFF);
                    sb += (cIn & 0xFF) - (cOut & 0xFF);
                }
            }
            return;
        }
        int midEnd = w - r - 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int first = in[row], last = in[row + w - 1];
            int fr = (first >> 16) & 0xFF, fg = (first >> 8) & 0xFF, fb = first & 0xFF;
            int lr = (last >> 16) & 0xFF, lg = (last >> 8) & 0xFF, lb = last & 0xFF;
            int sr = fr * (r + 1), sg = fg * (r + 1), sb = fb * (r + 1);
            for (int k = 1; k <= r; k++) {
                int c = in[row + k];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int x = 0; x < r; x++) {
                out[row + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int cIn = in[row + x + r + 1];
                sr += ((cIn >> 16) & 0xFF) - fr;
                sg += ((cIn >> 8) & 0xFF) - fg;
                sb += (cIn & 0xFF) - fb;
            }
            for (int x = r; x < midEnd; x++) {
                out[row + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int cOut = in[row + x - r];
                int cIn = in[row + x + r + 1];
                sr += ((cIn >> 16) & 0xFF) - ((cOut >> 16) & 0xFF);
                sg += ((cIn >> 8) & 0xFF) - ((cOut >> 8) & 0xFF);
                sb += (cIn & 0xFF) - (cOut & 0xFF);
            }
            for (int x = midEnd; x < w; x++) {
                out[row + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int cOut = in[row + x - r];
                sr += lr - ((cOut >> 16) & 0xFF);
                sg += lg - ((cOut >> 8) & 0xFF);
                sb += lb - (cOut & 0xFF);
            }
        }
    }

    private static void boxBlurV(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        int[] sr = new int[w], sg = new int[w], sb = new int[w];
        for (int x = 0; x < w; x++) {
            int first = in[x];
            sr[x] = ((first >> 16) & 0xFF) * (r + 1);
            sg[x] = ((first >> 8) & 0xFF) * (r + 1);
            sb[x] = (first & 0xFF) * (r + 1);
        }
        for (int k = 1; k <= r; k++) {
            int row = (k < h ? k : h - 1) * w;
            for (int x = 0; x < w; x++) {
                int c = in[row + x];
                sr[x] += (c >> 16) & 0xFF;
                sg[x] += (c >> 8) & 0xFF;
                sb[x] += c & 0xFF;
            }
        }
        for (int y = 0; y < h; y++) {
            int outRow = y * w;
            int remRow = (y > r ? y - r : 0) * w;
            int addRow = (y + r + 1 < h ? y + r + 1 : h - 1) * w;
            for (int x = 0; x < w; x++) {
                out[outRow + x] = 0xFF000000 | ((sr[x] / div) << 16) | ((sg[x] / div) << 8) | (sb[x] / div);
                int cOut = in[remRow + x];
                int cIn = in[addRow + x];
                sr[x] += ((cIn >> 16) & 0xFF) - ((cOut >> 16) & 0xFF);
                sg[x] += ((cIn >> 8) & 0xFF) - ((cOut >> 8) & 0xFF);
                sb[x] += (cIn & 0xFF) - (cOut & 0xFF);
            }
        }
    }

    private static float luma(Bitmap b, float l, float t, float r, float btm) {
        int x0 = (int) (l * b.getWidth()), x1 = (int) (r * b.getWidth());
        int y0 = (int) (t * b.getHeight()), y1 = (int) (btm * b.getHeight());
        double sum = 0;
        int n = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int c = b.getPixel(x, y);
                sum += (0.2126 * ((c >> 16) & 0xFF) + 0.7152 * ((c >> 8) & 0xFF) + 0.0722 * (c & 0xFF)) / 255.0;
                n++;
            }
        }
        return n == 0 ? 0.5f : (float) (sum / n);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}

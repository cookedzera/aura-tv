package app.aura.home;

import android.animation.ValueAnimator;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.SparseArray;
import android.view.Display;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Quick controls and the whole Control Center, over whatever plays: no panel, only the night below
 * a long horizon at the foot of the picture. The film is a day, and its sun crosses that horizon
 * from the first minute to the last; what's in focus has the moon behind it.
 *
 * Four drawings lie on one another: the ground, which hardly ever changes, the {@link Moon}, which
 * only moves, the {@link Day} with the sun's way along the horizon, and the {@link Ink}, drawn again
 * when a word or a mark changes. Unfolding lifts them
 * all as they are, so a slow TV has nothing to draw while it moves.
 */
final class CalmHorizon extends FrameLayout {

    interface Host {
        void close();
        void screenOff();
        void launch(Intent intent);
        void openRecents();
        void openScreensaver();
        void skip(String app, Runnable done);
        /** Night Glass has just come up over this: to be brought above it again. */
        void raise();
    }

    // ---- control identifiers -----------------------------------------------------------------
    static final int ID_BACK10 = 1, ID_PLAY = 2, ID_FWD10 = 3, ID_SMART = 4;
    static final int ID_MUTE = 5, ID_VOLUME = 6, ID_SLEEP = 7, ID_SPEED = 8, ID_SCREEN_OFF = 9, ID_EXPAND = 10;
    static final int ID_IDLE_NIGHT = 11, ID_IDLE_LINK = 12, ID_NET = 13, ID_SUBS = 14, ID_AUDIO = 15;

    static final int ID_NIGHT_GLASS = 20, ID_NIGHT_SOUND = 21, ID_WIFI = 22, ID_BT = 23, ID_INPUTS = 24, ID_NOTES = 25, ID_SAVER = 26;
    static final int ID_PICTURE = 30, ID_SOUND_SETTINGS = 31, ID_RECENTS = 32, ID_MORE_TOOLS = 33, ID_SETTINGS = 34, ID_STANDBY = 35;

    static final int DRAWER_NONE = 0, DRAWER_INPUTS = 1, DRAWER_NOTES = 2, DRAWER_TOOLS = 3;
    static final int DIAL_NONE = 0, DIAL_VOLUME = 1, DIAL_SLEEP = 2;

    static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    static final int[] SLEEP_MINUTES = {0, -1, 15, 30, 45, 60, 90}; // -1 = "When this ends"

    // ---- palette (Midnight Ink Glass: >14:1 contrast on pure #FFFFFF snow, zero glare in dark) ---
    private static final int GLASS_TOP_BASE = 0xF10C1427;
    private static final int GLASS_BOT_BASE = 0xF7070C17;
    private static final int GLASS_WARM_TOP = 0xF11A130E;
    private static final int GLASS_WARM_BOT = 0xF7100B08;

    private static final int PILL_COOL = 0xFFDCE6F4;
    private static final int PILL_WARM = 0xFFE4D3BC;
    private static final int PILL_INK = 0xFF0A0F1A;

    private static final int AIR_BLUE = 0xFF8CB4FF;
    private static final int INK_PRIMARY = 0xF2EEF3FA;
    private static final int INK_SECONDARY = 0xB8AEBCD4;

    private static final int ACCENT_WARM = 0xFFF2C48D;
    private static final int ACCENT_MOON = 0xFFC4B8FF;
    private static final int ACCENT_WARN = 0xFFEB9088;
    private static final int ACCENT_OK = 0xFF8CD9AD;

    // ---- sizes (dp), measured down from the horizon's highest point ----------------------------
    static final float SAFE_X_DP = 48f;
    /** How much lower the horizon lies at the sides of the screen than in its middle. */
    static final float SAG_DP = 46f;
    static final float COMPACT_H_DP = 148f, EXPANDED_H_DP = 302f;
    /** Room above the horizon for its light and the sun. */
    static final float HEADROOM_DP = 84f;
    private static final float AIR_UP_DP = 60f, AIR_DOWN_DP = 72f, SUN_DP = 78f;
    private static final float ORB_DP = 46f, PLAY_DP = 56f, DECK_ORB_DP = 36f, TILE_H_DP = 54f, TILE_ICON_DP = 24f;
    private static final float ROW_Y_DP = 101f, DECK_Y_DP = 176f, DECK_PITCH_DP = 62f, DRAWER_Y_DP = 194f;

    private static final long SEEK_SEND_MS = 260L;
    private static final long NOTE_MS = 2400L;
    private static final long SPEED_CHECK_MS = 1600L;
    private static final long GLIDE_MS = 150L;
    private static final long UNFOLD_MS = 260L, RISE_MS = 220L;
    private static final long STUCK_MS = 2500L;

    private static final ExecutorService IO = Compat.background("calm-horizon", android.os.Process.THREAD_PRIORITY_BACKGROUND);

    // ---- data structures ---------------------------------------------------------------------
    static final class Slot {
        int id;
        int icon;
        String label = "";
        String value = "";
        String hint = "";
        /** Under its name among the rest of the TV: what it's set to now, short. */
        String state = "";
        boolean active;
        int dotColor;
        boolean isVolume;
        float x, y, w, h, room;
    }

    static final class DrawerItem {
        int icon;
        String title = "";
        String sub = "";
        boolean active;
        int dotColor;
        Runnable onClick;
        Runnable onLongClick;
        float x, y, w, h, room;
    }

    // ---- state -------------------------------------------------------------------------------
    private final Context ctx;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final Link link;

    private boolean open;
    private boolean expanded;
    private float expandProgress; // 0 = compact, 1 = expanded
    private int drawer = DRAWER_NONE;
    private int drawerReturnId = ID_INPUTS;
    private int dialMode = DIAL_NONE;
    private boolean userTouched;

    // Focus tracking: row 0 = ribbon, row 1 = deck top, row 2 = deck bottom, row 3 = drawer
    private int focusRow;
    private int focusCol;
    private int focusedId = ID_PLAY;
    private boolean pillReady;
    private ValueAnimator expandAnim, riseAnim;

    // Media & episode state
    private Player player;
    private KodiRpc.State kodiState;
    private int kodiGen;
    private NextUp.Episode nextEp;
    private String skipLabel;
    private String skipApp;
    private long aim = -1L;
    /** Where the film was just sent. The app takes a moment to say it's there; until then (or for LAND_MS) this is the place. */
    private long sent = -1L, sentUntil;
    private static final long LAND_MS = 1_500L;
    private int speedIdx = 1;
    private float wantedSpeed = 1f;
    private boolean seekPreviewActive;

    // Audio & Sleep
    private int volCur = 7, volMax = 15;
    private boolean muted;
    private boolean volFixed;
    private int sleepDraftIdx = -1; // index in SLEEP_MINUTES while dialing

    // Room & TV async snapshot
    private boolean nightSoundSupported;
    private boolean nightSoundOn;
    private boolean nightGlassOn;
    private int nightGlassStep;
    private String nightGlassLabel = "";
    private String nightGlassSub = "";
    private boolean wifiUp = true, wifiWired;
    private boolean notesKnown = true;
    private String wifiName = "";
    private String wifiDetail = "";
    private Link.Now linkNow;
    private boolean btOn;
    private final List<String> btDevices = new ArrayList<>();
    private final List<InputSheet.Source> inputs = new ArrayList<>();
    private final List<MediaWatch.Note> notes = new ArrayList<>();
    private String pictureSummary = "";
    private String soundSummary = "";
    private String storageSummary = "";
    private boolean gameModeOn;
    private boolean vpnOn;
    private String vpnLabel = "";
    private String weatherLine = "";

    // Ambient tint sampled softly from media artwork or Aura wallpaper
    private int ambientTint = 0xFF1F3456;
    private Bitmap lastArtBitmap;
    private int artTint;
    private int readGen;
    /** Night Glass was on before this came up, so it lies under it and doesn't dim it. */
    private boolean glassUnder;
    private long waitingSince;
    private int sunAt;
    private int invalidateCounter;

    // Transient feedback whisper
    private String noteText;
    private int noteColor = INK_PRIMARY;
    private final Runnable clearNote = () -> {
        noteText = null;
        invalidate();
    };
    /**
     * Once a second while something plays: a film that waits is told to the connection's watch, which
     * says why. The sun is drawn again only when it has moved by a whole dot.
     */
    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            if (!open || player == null) return;
            long now = SystemClock.uptimeMillis(), waits = player.waiting();
            if (waits == 0) waitingSince = 0;
            else if (waitingSince == 0) waitingSince = now;
            link.film(player.playing && waits == 0, waits > 0 && Math.max(waits, now - waitingSince) >= STUCK_MS);
            int x = player.length > 0 ? Math.round(rimX(currentPositionMs() / (float) player.length)) : 0;
            if (x != sunAt || tellsTime()) {
                sunAt = x;
                invalidate();
            }
            main.postDelayed(this, 1000);
        }
    };
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            if (!open) return;
            invalidate();
            scheduleNextMinute();
        }
    };
    private final Runnable sendAim = () -> {
        long target = aim;
        aim = -1L;
        seekPreviewActive = false;
        if (player != null && target >= 0L) {
            player.send(t -> t.seekTo(target));
            sent = target;
            sentUntil = SystemClock.uptimeMillis() + LAND_MS;
        }
        invalidate();
    };
    private final Runnable checkSpeed = () -> {
        if (player == null || !open) return;
        float actual = player.rate();
        if (Math.abs(actual - wantedSpeed) > 0.08f) {
            showNote(getContext().getString(R.string.quick_speed_kept), INK_SECONDARY);
            speedIdx = nearestSpeed(actual);
            rebuildLayout();
            invalidate();
        }
    };

    // Layout slots (reused lists — zero per-frame allocations)
    private final List<Slot> row0 = new ArrayList<>();
    private final List<Slot> row1 = new ArrayList<>();
    private final List<Slot> row2 = new ArrayList<>();
    private final List<DrawerItem> drawerItems = new ArrayList<>();

    // Cached drawing objects (ZERO allocations in onDraw!)
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crestPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sunPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint airPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);

    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint whisperPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint metaPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint placePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint subPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint fitPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private final Path ground = new Path();
    private final Path rim = new Path();
    private final Path progressFillPath = new Path();
    private final Path markPath = new Path();
    private final Path moonPath = new Path();
    private final RectF airRect = new RectF();
    private final RectF ringRect = new RectF();
    private final RectF tmpRect = new RectF();
    private final Rect iconBounds = new Rect();
    private final SparseArray<Drawable> icons = new SparseArray<>();

    private final Moon moon;
    private final Ink ink;
    private final Day day;
    private Bitmap air;
    private int artKey;
    private long demoWallClockMs = -1L;
    private long demoPosMs = -1L;
    private long demoDurMs = -1L;
    private String demoTitle, demoApp;
    private boolean demoPlaying;

    CalmHorizon(Context c, Host host) {
        super(c);
        this.ctx = c;
        this.host = host;
        this.audio = Compat.svc(c, AudioManager.class);
        this.link = new Link(c);

        setWillNotDraw(false);
        setFocusable(false);

        setClipChildren(false);
        stroke(crestPaint, 1.4f);
        stroke(progressPaint, 3f);
        stroke(rimPaint, 1.6f);
        stroke(ringPaint, 2.2f);
        stroke(markPaint, 2f);
        fillPaint.setDither(true);

        configureText(titlePaint, 21f, Ui.semibold, INK_PRIMARY, false);
        configureText(whisperPaint, 14f, Ui.medium, INK_SECONDARY, false);
        configureText(metaPaint, 14f, Ui.medium, INK_SECONDARY, true);
        configureText(labelPaint, 13f, Ui.semibold, INK_PRIMARY, false);
        stroke(hairPaint, 0.75f);
        configureText(placePaint, 15f, Ui.semibold, 0xFFFFFFFF, true);
        placePaint.setTextAlign(Paint.Align.CENTER);
        configureText(subPaint, 12.5f, Ui.regular, INK_SECONDARY, false);

        moon = new Moon(c);
        ink = new Ink(c);
        day = new Day(c);
        addView(moon, new LayoutParams(moonSize(), moonSize()));
        addView(day, new LayoutParams(LayoutParams.MATCH_PARENT, Math.round(Ui.dpf(HEADROOM_DP + SAG_DP + SUN_DP))));
        addView(ink, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private static void stroke(Paint p, float dp) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Ui.dpf(dp));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }

    private static void configureText(TextPaint p, float sp, Typeface tf, int color, boolean tabular) {
        p.setTextSize(sp * Ui.scaled);
        p.setTypeface(tf != null ? tf : Typeface.DEFAULT);
        p.setColor(color);
        if (tabular && Build.VERSION.SDK_INT >= 21) {
            p.setFontFeatureSettings("tnum");
        }
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    /** Nearly always it's the words that changed. The ground and the moon have {@link #relight} for themselves. */
    @Override
    public void invalidate() {
        invalidateCounter++;
        if (ink != null) {
            ink.invalidate();
            day.sync();
        }
        else super.invalidate();
    }

    /** The light took another colour. */
    private void relight() {
        super.invalidate();
        moon.invalidate();
        invalidate();
    }

    int invalidateCount() {
        return invalidateCounter;
    }

    void resetInvalidateCount() {
        invalidateCounter = 0;
    }

    boolean isExpanded() {
        return expanded;
    }

    int currentDrawer() {
        return drawer;
    }

    int currentDial() {
        return dialMode;
    }

    int focusedControlId() {
        return focusedId;
    }

    /** How much of the screen it takes from the film. */
    float coverageRatio() {
        float high = Ui.dpf(COMPACT_H_DP + (EXPANDED_H_DP - COMPACT_H_DP) * expandProgress - SAG_DP / 3f);
        return getHeight() <= 0 ? 0f : high / getHeight();
    }

    // ---- lifecycle ---------------------------------------------------------------------------

    void begin(boolean openExpanded, boolean openInputsDrawer) {
        open = true;
        userTouched = false;
        drawer = DRAWER_NONE;
        dialMode = DIAL_NONE;
        sleepDraftIdx = -1;
        aim = sent = -1L;
        seekPreviewActive = false;
        noteText = null;
        skipLabel = null;
        skipApp = null;
        nextEp = null;
        expanded = openExpanded || openInputsDrawer;
        expandProgress = expanded ? 1f : 0f;
        pillReady = false;
        ambientTint = pickBaseAmbient();

        main.removeCallbacks(clearNote);
        main.removeCallbacks(sendAim);
        main.removeCallbacks(checkSpeed);
        main.removeCallbacks(minuteTick);
        if (expandAnim != null) expandAnim.cancel();
        glassUnder = NightGlass.active(ctx);

        syncNightGlass();
        syncAudio();
        updateMedia(MediaWatch.now(ctx), false);
        rebuildLayout();
        if (openInputsDrawer) {
            drawer = DRAWER_INPUTS;
            drawerReturnId = ID_INPUTS;
            rebuildDrawerItems();
            focusRow = 3;
            focusCol = 0;
        } else {
            focusDefault();
        }
        snapFocusPill();
        day.dawn();
        relight();
        rise();

        link.start(this::onLink);
        watch.run();
        refreshAsync();
        scheduleNextMinute();
    }

    boolean drawn() {
        return air != null;
    }

    /** The light is being worked out for a rehearsal: a second one isn't started meanwhile. */
    private boolean rehearsing;

    /**
     * Drawn once where nobody sees it: letters, marks and the light are ready when it's first asked
     * for. The light's picture is worked out pixel by pixel, so that part waits off the main thread.
     */
    void rehearse() {
        if (rehearsing || open) return;
        ambientTint = pickBaseAmbient();
        syncNightGlass();
        syncAudio();
        final int w = getWidth(), h = getHeight(), key = artKey(w, h);
        if (w <= 0 || h <= 0) return;
        final int a = glow(0f) & 0x00FFFFFF, b = glow(10f) & 0x00FFFFFF;
        rehearsing = true;
        IO.execute(() -> {
            final Bitmap light = air(w, a, b);
            if (Build.VERSION.SDK_INT >= 24) light.prepareToDraw();
            main.post(() -> {
                rehearsing = false;
                // opened meanwhile: it has drawn itself, light and all
                if (open || air != null) {
                    if (light != null) light.recycle();
                    return;
                }
                // another size or colour by now: drawn afresh below
                if (key == artKey(getWidth(), getHeight())) paintArt(light);
                else if (light != null) light.recycle();
                rehearseRest();
            });
        });
    }

    private void rehearseRest() {
        rebuildLayout();
        Bitmap nowhere = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        open = true;
        draw(new Canvas(nowhere));
        open = false;
        nowhere.recycle();
    }

    void end() {
        open = false;
        main.removeCallbacks(clearNote);
        main.removeCallbacks(sendAim);
        main.removeCallbacks(checkSpeed);
        main.removeCallbacks(minuteTick);
        main.removeCallbacks(watch);
        moon.animate().cancel();
        day.still();
        if (riseAnim != null) riseAnim.cancel();
        if (expandAnim != null) expandAnim.cancel();
        link.stop();
        aim = sent = -1L;
        seekPreviewActive = false;
        dialMode = DIAL_NONE;
        sleepDraftIdx = -1;
        player = null;
        kodiState = null;
        kodiGen++;
        readGen++;
    }

    void setExpanded(boolean exp) {
        if (expanded == exp) return;
        expanded = exp;
        if (!expanded) {
            drawer = DRAWER_NONE;
            if (focusRow > 0) selectId(ID_EXPAND);
        }
        rebuildLayout();
        animateExpandTo(expanded ? 1f : 0f);
        invalidate();
    }

    void openDrawer(int which) {
        if (focusRow != 3) drawerReturnId = focusedId;
        expanded = true;
        drawer = which;
        rebuildLayout();
        rebuildDrawerItems();
        focusRow = 3;
        focusCol = 0;
        glideFocusPill();
        animateExpandTo(1f);
        invalidate();
    }

    void enterSleepDial() {
        dialMode = DIAL_SLEEP;
        sleepDraftIdx = currentSleepIndex();
        selectId(ID_SLEEP);
        invalidate();
    }

    boolean selectId(int id) {
        for (int row = 0; row < 3; row++) {
            List<Slot> r = rowList(row);
            for (int i = 0; i < r.size(); i++) {
                if (r.get(i).id != id) continue;
                focusRow = row;
                focusCol = i;
                focusedId = id;
                snapFocusPill();
                invalidate();
                return true;
            }
        }
        return false;
    }

    void onMediaChanged(MediaWatch.Playing p) {
        if (!open) return;
        updateMedia(p, true);
        rebuildLayout();
        invalidate();
    }

    void onVolumeBroadcast() {
        if (!open) return;
        syncAudio();
        rebuildLayout();
        invalidate();
    }

    void offerSkip(String app, String label) {
        if (!open || app == null || label == null) return;
        if (player != null && player.pkg != null && !player.pkg.equals(app)) return;
        skipApp = app;
        skipLabel = label.isEmpty() ? ctx.getString(R.string.key_action_skip) : label;
        rebuildLayout();
        invalidate();
    }

    void onExternalNightGlassChanged() {
        if (!open) return;
        syncNightGlass();
        if (nightGlassOn && !glassUnder) host.raise();
        glassUnder = nightGlassOn;
        relight();
        rebuildLayout();
        invalidate();
    }

    private void onLink(Link.Now n) {
        if (!open) return;
        linkNow = n;
        rebuildLayout();
        invalidate();
    }

    private void updateMedia(MediaWatch.Playing p, boolean liveUpdate) {
        Player prev = player;
        if (p != null && Profiles.kids(ctx)) p = null;
        if (p == null) {
            // Bug #4 fix: cancel any pending seek/speed timers cleanly when playback ends!
            main.removeCallbacks(sendAim);
            main.removeCallbacks(checkSpeed);
            aim = sent = -1L;
            seekPreviewActive = false;
            player = null;
            // nothing is left to sleep at the end of
            if (dialMode == DIAL_SLEEP && sleepDraftIdx == 1) sleepDraftIdx = 0;
            kodiState = null;
            kodiGen++;
            nextEp = null;
            skipLabel = null;
            skipApp = null;
            link.film(false, false);
            if (!userTouched && focusRow == 0) focusedId = ID_SLEEP;
            return;
        }
        Player next = new Player(ctx, p);
        if (prev != null && TextUtils.equals(prev.pkg, next.pkg) && TextUtils.equals(prev.title, next.title)) {
            next.after(prev);
        } else {
            nextEp = null;
            main.removeCallbacks(sendAim);
            main.removeCallbacks(checkSpeed);
            aim = sent = -1L;
            seekPreviewActive = false;
            if (next.episode != null) {
                NextUp.find(ctx, next.episode, ep -> {
                    if (!open || player == null || !TextUtils.equals(player.title, next.title)) return;
                    nextEp = ep;
                    rebuildLayout();
                    invalidate();
                });
            }
        }
        player = next;
        if (next.profile.hasKodiRpc()) {
            // asked once for each thing it plays: what it said about the last one goes first, and a Kodi
            // that doesn't answer (its remote control switched off) isn't asked again
            if (prev == null || !TextUtils.equals(prev.pkg, next.pkg) || !TextUtils.equals(prev.title, next.title)) {
                kodiState = null;
                refreshKodiAsync(next.pkg);
            }
        } else {
            kodiState = null;
            kodiGen++;
        }
        speedIdx = nearestSpeed(next.rate());
        watch.run();
        if (p.art != null && p.art != lastArtBitmap) {
            lastArtBitmap = p.art;
            artTint = 0;
            sampleArtTintAsync(p.art);
        } else if (p.art != null && artTint != 0) {
            ambientTint = artTint;
        }
        if (liveUpdate && prev == null && !userTouched && focusRow == 0) focusedId = ID_PLAY;
    }

    private void scheduleNextMinute() {
        main.removeCallbacks(minuteTick);
        long now = System.currentTimeMillis();
        long delay = 60_000L - (now % 60_000L) + 120L;
        main.postDelayed(minuteTick, delay);
    }

    // ---- ambient tint sampling (16x16 off-thread, muted low-luminance — never neon!) ---------

    private int pickBaseAmbient() {
        if (Ui.horizonTint != 0) return clampQuietTint(Ui.horizonTint);
        return 0xFF1E3254;
    }

    private void sampleArtTintAsync(final Bitmap bmp) {
        IO.execute(() -> {
            int sampled = extractQuietTint(bmp);
            main.post(() -> {
                if (lastArtBitmap != bmp) return;
                artTint = sampled;
                if (!open) return;
                ambientTint = sampled;
                relight();
            });
        });
    }

    static int extractQuietTint(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return 0xFF1E3254;
        int stepX = Math.max(1, bmp.getWidth() / 12);
        int stepY = Math.max(1, bmp.getHeight() / 12);
        long rSum = 0, gSum = 0, bSum = 0, count = 0;
        for (int y = stepY / 2; y < bmp.getHeight(); y += stepY) {
            for (int x = stepX / 2; x < bmp.getWidth(); x += stepX) {
                int c = bmp.getPixel(x, y);
                int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
                int max = Math.max(r, Math.max(g, b));
                int min = Math.min(r, Math.min(g, b));
                int w = 1 + (max - min) / 24; // gently favour hue without letting neon clip
                rSum += (long) r * w;
                gSum += (long) g * w;
                bSum += (long) b * w;
                count += w;
            }
        }
        if (count == 0) return 0xFF1E3254;
        int avg = Color.rgb((int) (rSum / count), (int) (gSum / count), (int) (bSum / count));
        return clampQuietTint(avg);
    }

    static int clampQuietTint(int rgb) {
        float[] hsv = new float[3];
        Color.colorToHSV(rgb, hsv);
        hsv[1] = Math.min(0.42f, Math.max(0.14f, hsv[1] * 0.55f));
        hsv[2] = Math.min(0.32f, Math.max(0.16f, hsv[2] * 0.45f));
        return Color.HSVToColor(0xFF, hsv);
    }

    // ---- background system snapshot (zero main-thread Binder stalls on open!) ----------------

    private void refreshAsync() {
        final int gen = ++readGen;
        IO.execute(() -> {
            final boolean nsCan = MediaTek.canNightSound(ctx);
            final boolean nsOn = nsCan && MediaTek.nightSound(ctx);
            final String pic = readPictureSummary();
            final String snd = readSoundSummary();
            final String store = readStorage();
            final List<InputSheet.Source> foundInputs = readInputs();
            final List<MediaWatch.Note> foundNotes = MediaWatch.notes(ctx, 4);
            final boolean readable = MediaWatch.notesReadable();
            final Object[] net = readNetwork();
            final Object[] bt = readBluetooth();
            final boolean gm = QuickActions.gameModeOn(ctx);
            final boolean vpn = Vpn.on(ctx);
            final List<String> vpnApps = Vpn.apps(ctx);
            final String vpnName = vpnApps.isEmpty() ? "" : safeStr(Vpn.label(ctx, Vpn.chosen(ctx, vpnApps)));
            final String wx = readWeatherLine();

            main.post(() -> {
                if (!open || gen != readGen) return;
                nightSoundSupported = nsCan;
                nightSoundOn = nsOn;
                pictureSummary = pic;
                soundSummary = snd;
                storageSummary = store;
                inputs.clear();
                inputs.addAll(foundInputs);
                notes.clear();
                for (MediaWatch.Note n : foundNotes) {
                    // what's playing is on the horizon already
                    if (player == null || !TextUtils.equals(n.pkg, player.pkg) || !TextUtils.equals(n.title, player.title)) notes.add(n);
                }
                notesKnown = readable;
                wifiUp = (Boolean) net[0];
                wifiWired = (Boolean) net[2];
                wifiName = (String) net[3];
                wifiDetail = (String) net[4];
                btOn = (Boolean) bt[0];
                btDevices.clear();
                @SuppressWarnings("unchecked")
                List<String> devs = (List<String>) bt[1];
                btDevices.addAll(devs);
                gameModeOn = gm;
                vpnOn = vpn;
                vpnLabel = vpnName;
                weatherLine = wx;
                rebuildLayout();
                if (drawer != DRAWER_NONE) rebuildDrawerItems();
                invalidate();
            });
        });
    }

    private void syncNightGlass() {
        int d = NightGlass.dim(ctx), w = NightGlass.warm(ctx);
        nightGlassOn = d > 0 || w > 0;
        nightGlassStep = d <= 0 && w <= 0 ? 0 : d <= 30 && w <= 60 ? 1 : d <= 55 && w <= 85 ? 2 : 3;
        nightGlassLabel = ControlCenter.nightPresetLabel(ctx, d, w);
        nightGlassSub = nightGlassOn ? NightGlass.kelvinFor(w) + " K" : ctx.getString(R.string.night_glass_off);
    }

    private void syncAudio() {
        if (audio == null) return;
        try {
            volMax = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            volCur = Math.max(0, Math.min(volMax, audio.getStreamVolume(AudioManager.STREAM_MUSIC)));
            muted = Build.VERSION.SDK_INT >= 23 ? audio.isStreamMute(AudioManager.STREAM_MUSIC) : volCur == 0;
            volFixed = audio.isVolumeFixed();
        } catch (RuntimeException ignored) {
        }
    }

    // ---- 5-button remote navigation ----------------------------------------------------------

    /** The column of {@code to} nearest to where the focus is now. */
    private int under(int to) {
        RectF at = focusedTargetRect();
        List<Slot> r = rowList(to);
        int best = 0;
        for (int i = 1; at != null && i < r.size(); i++) {
            if (Math.abs(r.get(i).x + r.get(i).w / 2f - at.centerX()) < Math.abs(r.get(best).x + r.get(best).w / 2f - at.centerX())) best = i;
        }
        return best;
    }

    private void step(int to) {
        int col = under(to);
        focusRow = to;
        focusCol = col;
        syncFocusedId();
        glideFocusPill();
        invalidate();
    }

    boolean onDpad(int code, boolean repeat) {
        if (!open) return false;
        userTouched = true;
        if (dialMode == DIAL_VOLUME) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                stepVolume(-1, repeat);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                stepVolume(1, repeat);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                dialMode = DIAL_NONE;
                invalidate();
                return onDpad(code, false);
            }
            return true;
        }
        if (dialMode == DIAL_SLEEP) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                stepSleepDraft(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                stepSleepDraft(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                dialMode = DIAL_NONE;
                sleepDraftIdx = -1;
                invalidate();
                return onDpad(code, false);
            }
            return true;
        }

        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
            int size = currentRowSize();
            if (size <= 0) return true;
            int next = Math.max(0, Math.min(size - 1, focusCol + dir));
            if (next != focusCol) {
                focusCol = next;
                syncFocusedId();
                glideFocusPill();
                invalidate();
            }
            return true;
        }

        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (drawer != DRAWER_NONE || focusRow == 2) return true;
            step(focusRow + 1);
            if (!expanded) {
                expanded = true;
                animateExpandTo(1f);
            }
            return true;
        }

        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (drawer != DRAWER_NONE) return onBack();
            if (focusRow == 0) return true;
            step(focusRow - 1);
            if (focusRow == 0) {
                expanded = false;
                animateExpandTo(0f);
            }
            return true;
        }
        return false;
    }

    /** The same button again: all of it, and once more only the first row. */
    boolean onMenu() {
        if (!open) return false;
        userTouched = true;
        dialMode = DIAL_NONE;
        sleepDraftIdx = -1;
        if (expanded) {
            setExpanded(false);
            return true;
        }
        step(1);
        expanded = true;
        animateExpandTo(1f);
        return true;
    }

    /** Back unwinds one calm layer at a time: Dial -> Drawer -> Deck -> Close. */
    boolean onBack() {
        if (!open) return false;
        if (dialMode != DIAL_NONE) {
            dialMode = DIAL_NONE;
            sleepDraftIdx = -1;
            invalidate();
            return true;
        }
        if (drawer != DRAWER_NONE) {
            int ret = drawerReturnId;
            drawer = DRAWER_NONE;
            rebuildLayout();
            if (!selectId(ret)) selectId(ID_NIGHT_GLASS);
            invalidate();
            return true;
        }
        if (expanded) {
            setExpanded(false);
            return true;
        }
        return false;
    }

    void onConfirmClick() {
        if (!open) return;
        userTouched = true;
        if (dialMode == DIAL_VOLUME) {
            dialMode = DIAL_NONE;
            invalidate();
            return;
        }
        if (dialMode == DIAL_SLEEP) {
            commitSleepDraft();
            dialMode = DIAL_NONE;
            sleepDraftIdx = -1;
            rebuildLayout();
            invalidate();
            return;
        }
        if (focusRow == 3) {
            if (focusCol >= 0 && focusCol < drawerItems.size()) {
                Runnable r = drawerItems.get(focusCol).onClick;
                if (r != null) r.run();
            }
            return;
        }
        executeSlotClick(focusedId);
    }

    boolean onConfirmLongPress() {
        if (!open) return false;
        userTouched = true;
        if (dialMode == DIAL_VOLUME) {
            dialMode = DIAL_NONE;
            toggleMute();
            return true;
        }
        if (dialMode == DIAL_SLEEP) {
            dialMode = DIAL_NONE;
            sleepDraftIdx = -1;
            host.screenOff();
            return true;
        }
        if (focusRow == 3) {
            if (focusCol >= 0 && focusCol < drawerItems.size()) {
                Runnable r = drawerItems.get(focusCol).onLongClick;
                if (r != null) {
                    r.run();
                    return true;
                }
            }
            return false;
        }
        return executeSlotLongPress(focusedId);
    }

    private void executeSlotClick(int id) {
        switch (id) {
            case ID_BACK10:
                if (player != null) {
                    if (player.seeks()) nudgeSeek(-10_000L);
                    else if (player.can(Player.PREVIOUS)) player.send(t -> t.skipToPrevious());
                }
                break;
            case ID_PLAY:
                if (player != null) {
                    if (player.playing) player.send(t -> t.pause());
                    else player.send(t -> t.play());
                    player.playing = !player.playing;
                    rebuildLayout();
                    invalidate();
                }
                break;
            case ID_FWD10:
                if (player != null) {
                    if (player.seeks()) nudgeSeek(10_000L);
                    else if (player.can(Player.NEXT)) player.send(t -> t.skipToNext());
                }
                break;
            case ID_SMART:
                triggerSmartAction();
                break;
            case ID_MUTE:
                toggleMute();
                break;
            case ID_VOLUME:
                dialMode = DIAL_VOLUME;
                invalidate();
                break;
            case ID_SLEEP:
                dialMode = DIAL_SLEEP;
                sleepDraftIdx = currentSleepIndex();
                // Pressing OK once on Sleep enters the live Horizon dial; if already off, pre-highlight first step
                if (sleepDraftIdx == 0) sleepDraftIdx = hasFilmEnd() ? 1 : 3;
                invalidate();
                break;
            case ID_SPEED:
                cycleSpeed();
                break;
            case ID_SUBS:
                cycleKodiSubtitle();
                break;
            case ID_AUDIO:
                cycleKodiAudio();
                break;
            case ID_SCREEN_OFF:
                host.screenOff();
                break;
            case ID_EXPAND:
                setExpanded(!expanded);
                break;
            case ID_IDLE_NIGHT:
            case ID_NIGHT_GLASS:
                cycleNightGlass();
                break;
            case ID_NIGHT_SOUND:
                toggleNightSound();
                break;
            case ID_IDLE_LINK:
                openDrawer(DRAWER_INPUTS);
                break;
            case ID_WIFI:
                host.launch(new Intent(Settings.ACTION_WIFI_SETTINGS));
                break;
            case ID_BT:
                host.launch(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                break;
            case ID_INPUTS:
                openDrawer(DRAWER_INPUTS);
                break;
            case ID_NOTES:
                openDrawer(DRAWER_NOTES);
                break;
            case ID_PICTURE:
                host.launch(new Intent("android.settings.DISPLAY_SETTINGS"));
                break;
            case ID_SOUND_SETTINGS:
                host.launch(new Intent(Settings.ACTION_SOUND_SETTINGS));
                break;
            case ID_RECENTS:
                host.openRecents();
                break;
            case ID_MORE_TOOLS:
                openDrawer(DRAWER_TOOLS);
                break;
            case ID_SETTINGS:
                host.launch(new Intent(Settings.ACTION_SETTINGS));
                break;
            case ID_SAVER:
                host.openScreensaver();
                break;
            case ID_NET:
                useNet();
                break;
            case ID_STANDBY:
                if (Power.screenOff(ctx)) host.close();
                else showNote(ctx.getString(R.string.standby_needs_setup_settings_set), ACCENT_WARN);
                break;
            default:
                break;
        }
    }

    private boolean executeSlotLongPress(int id) {
        switch (id) {
            case ID_STANDBY:
            case ID_SLEEP:
                host.screenOff();
                return true;
            case ID_SCREEN_OFF:
                cycleNightGlass();
                return true;
            case ID_NIGHT_GLASS:
            case ID_IDLE_NIGHT:
                NightGlass.set(ctx, 0, 0);
                onExternalNightGlassChanged();
                return true;
            case ID_VOLUME:
                toggleMute();
                return true;
            default:
                return false;
        }
    }

    // ---- action implementations --------------------------------------------------------------

    private void nudgeSeek(long deltaMs) {
        if (player == null) return;
        long base = aim >= 0 ? aim : filmAt();
        long max = player.length > 0 ? player.length : Long.MAX_VALUE;
        aim = Math.max(0L, Math.min(max, base + deltaMs));
        seekPreviewActive = true;
        main.removeCallbacks(sendAim);
        main.postDelayed(sendAim, SEEK_SEND_MS);
        invalidate();
    }

    private void triggerSmartAction() {
        if (skipLabel != null && skipApp != null) {
            final String app = skipApp;
            skipLabel = skipApp = null;
            host.skip(app, null);
        } else if (player != null) {
            long back = wayBack();
            if (back >= 0L) {
                JumpBack.taken(SystemClock.elapsedRealtime());
                goTo(back);
            } else if (player.can(Player.NEXT)) {
                player.send(t -> t.skipToNext());
            } else if (player.canTailNext()) {
                // no such button in this app: from its last moments the app itself goes on to the next one
                goTo(Player.tail(player.pkg, player.length));
                if (!player.playing) player.send(t -> t.play());
            }
        }
        // a second OK mustn't land on what this button says next
        focusedId = ID_PLAY;
        rebuildLayout();
        invalidate();
    }

    private void goTo(long place) {
        main.removeCallbacks(sendAim);
        aim = place;
        sendAim.run();
    }

    /** Where a jump came from, unless the episode is nearly over: then the next one is more use. */
    private long wayBack() {
        if (player == null) return -1L;
        if (hasNextAction() && player.length > 0 && player.length - player.position() < 5 * 60_000L) return -1L;
        return JumpBack.place(player);
    }

    /** The connection's button: the film is asked to go on from where it stands, or Wi-Fi opens. */
    private void useNet() {
        if (linkNow == null || linkNow.is != Link.APP && linkNow.is != Link.BACK) {
            host.launch(new Intent(Settings.ACTION_WIFI_SETTINGS));
            return;
        }
        // playing again by itself: a jump now would only stop it once more
        if (player == null || player.playing && player.waiting() == 0) return;
        // a second back, so the player has to fetch afresh and not only wait for what it asked for
        final long to = Math.max(0, player.standing() - 1000);
        final boolean seeks = player.can(Player.SEEK);
        player.send(t -> {
            if (seeks) t.seekTo(to);
            t.play();
        });
        showNote(ctx.getString(R.string.link_again), INK_PRIMARY);
        invalidate();
    }

    private void toggleMute() {
        if (audio == null) return;
        if (volFixed) {
            showNote(ctx.getString(R.string.volume_fixed_hint), ACCENT_WARN);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
            } else {
                //noinspection deprecation
                audio.setStreamMute(AudioManager.STREAM_MUSIC, !muted);
            }
        } catch (RuntimeException ex) {
            showNote(ctx.getString(R.string.volume_fixed_hint), ACCENT_WARN);
            return;
        }
        syncAudio();
        rebuildLayout();
        invalidate();
    }

    private void stepVolume(int dir, boolean repeat) {
        if (audio == null) return;
        if (volFixed) {
            if (!repeat) showNote(ctx.getString(R.string.volume_fixed_hint), ACCENT_WARN);
            return;
        }
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    dir > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
        } catch (RuntimeException ex) {
            if (!repeat) showNote(ctx.getString(R.string.volume_fixed_hint), ACCENT_WARN);
            return;
        }
        syncAudio();
        rebuildLayout();
        invalidate();
    }

    private void cycleSpeed() {
        if (player == null || !player.speeds()) return;
        speedIdx = (speedIdx + 1) % SPEEDS.length;
        wantedSpeed = SPEEDS[speedIdx];
        if (Build.VERSION.SDK_INT >= 29) {
            player.send(t -> t.setPlaybackSpeed(wantedSpeed));
        }
        main.removeCallbacks(checkSpeed);
        main.postDelayed(checkSpeed, SPEED_CHECK_MS);
        rebuildLayout();
        invalidate();
    }

    private void refreshKodiAsync(final String pkg) {
        final int gen = ++kodiGen;
        IO.execute(() -> {
            final KodiRpc.State st = KodiRpc.query();
            main.post(() -> {
                if (!open || gen != kodiGen || player == null || !TextUtils.equals(player.pkg, pkg)) return;
                kodiState = st;
                rebuildLayout();
                invalidate();
            });
        });
    }

    private String subtitleWords(KodiRpc.State s) {
        return s.subtitleEnabled ? s.subtitleSummary() : ctx.getString(R.string.off);
    }

    private void cycleKodiSubtitle() {
        final KodiRpc.State cur = kodiState;
        final String pkg = player != null ? player.pkg : null;
        if (cur == null || pkg == null) return;
        final int gen = ++kodiGen;
        IO.execute(() -> {
            final KodiRpc.State next = KodiRpc.cycleSubtitle(cur);
            main.post(() -> {
                if (!open || gen != kodiGen || player == null || !TextUtils.equals(player.pkg, pkg)) return;
                if (next != null) {
                    kodiState = next;
                    showNote(ctx.getString(R.string.kodi_subtitles) + "  ·  " + subtitleWords(next), next.subtitleEnabled ? ACCENT_WARM : INK_SECONDARY);
                    rebuildLayout();
                    invalidate();
                }
            });
        });
    }

    private void cycleKodiAudio() {
        final KodiRpc.State cur = kodiState;
        final String pkg = player != null ? player.pkg : null;
        if (cur == null || pkg == null) return;
        final int gen = ++kodiGen;
        IO.execute(() -> {
            final KodiRpc.State next = KodiRpc.cycleAudio(cur);
            main.post(() -> {
                if (!open || gen != kodiGen || player == null || !TextUtils.equals(player.pkg, pkg)) return;
                if (next != null) {
                    kodiState = next;
                    showNote(ctx.getString(R.string.kodi_audio) + "  ·  " + next.audioSummary(), ACCENT_WARM);
                    rebuildLayout();
                    invalidate();
                }
            });
        });
    }

    private void cycleNightGlass() {
        ControlCenter.nextNightPreset(ctx);
        onExternalNightGlassChanged();
    }

    private void toggleNightSound() {
        final boolean next = !nightSoundOn;
        nightSoundOn = next;
        rebuildLayout();
        invalidate();
        final Context appCtx = ctx.getApplicationContext();
        IO.execute(() -> MediaTek.nightSound(appCtx, next));
    }

    private boolean hasFilmEnd() {
        long rem = remainingFilmMs();
        return rem >= 2 * 60_000L && rem <= 6 * 3_600_000L;
    }

    private long remainingFilmMs() {
        if (demoDurMs > 0 && demoPosMs >= 0) return Math.max(0L, demoDurMs - demoPosMs);
        if (player != null && player.length > 0) return Math.max(0L, player.length - currentPositionMs());
        return 0L;
    }

    private int currentSleepIndex() {
        long left = Power.sleepLeftMs(ctx);
        if (left <= 0L) return 0;
        if (Power.atEnd(ctx)) return 1;
        int min = (int) Math.ceil(left / 60_000.0);
        int best = 2;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 2; i < SLEEP_MINUTES.length; i++) {
            int diff = Math.abs(SLEEP_MINUTES[i] - min);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    private void stepSleepDraft(int dir) {
        if (sleepDraftIdx < 0) sleepDraftIdx = currentSleepIndex();
        int next = sleepDraftIdx + dir;
        if (next == 1 && !hasFilmEnd()) next += dir;
        sleepDraftIdx = Math.max(0, Math.min(SLEEP_MINUTES.length - 1, next));
        if (sleepDraftIdx == 1 && !hasFilmEnd()) sleepDraftIdx = 0;
        invalidate();
    }

    private void commitSleepDraft() {
        if (sleepDraftIdx < 0) return;
        int val = SLEEP_MINUTES[sleepDraftIdx];
        if (val == 0) {
            Power.setSleep(ctx, 0);
            showNote(ctx.getString(R.string.sleep_timer_off), INK_SECONDARY);
            return;
        }
        if (!Power.canSleep(ctx)) {
            showNote(ctx.getString(R.string.the_sleep_timer_needs_setup), ACCENT_WARN);
            return;
        }
        if (val == -1) {
            if (Power.setSleepAtEnd(ctx)) {
                showNote(ctx.getString(R.string.tv_sleeps_when_this_ends,
                        Words.minutes((int) Math.ceil(Power.sleepLeftMs(ctx) / 60_000.0))), ACCENT_MOON);
                return;
            }
            val = 30;
        }
        Power.setSleep(ctx, val);
        showNote(ctx.getString(R.string.tv_will_fade_out_and_sleep, Words.minutes(val)), ACCENT_MOON);
    }

    void say(int text) {
        showNote(ctx.getString(text), ACCENT_WARN);
        invalidate();
    }

    private void showNote(String msg, int color) {
        noteText = msg;
        noteColor = color;
        main.removeCallbacks(clearNote);
        main.postDelayed(clearNote, NOTE_MS);
    }

    // ---- the controls and where they sit ------------------------------------------------------

    private boolean isPlayingView() {
        return player != null || demoTitle != null;
    }

    private void focusDefault() {
        focusRow = 0;
        if (selectId(isPlayingView() ? ID_PLAY : ID_SLEEP)) return;
        focusCol = 0;
        syncFocusedId();
    }

    private void rebuildLayout() {
        row0.clear();
        row1.clear();
        row2.clear();
        boolean film = isPlayingView();

        // sound and pace on the left
        if (nightSoundSupported) {
            Slot ns = slot(ID_NIGHT_SOUND, R.drawable.ic_night_sound, ctx.getString(R.string.night_sound), "",
                    ctx.getString(nightSoundOn ? R.string.night_sound_on : R.string.night_sound_off));
            light(ns, nightSoundOn, ACCENT_WARM);
            row0.add(ns);
        }
        Slot mute = slot(ID_MUTE, R.drawable.ic_volume_off, "", "",
                ctx.getString(muted ? R.string.quick_unmute : R.string.quick_mute));
        light(mute, muted, ACCENT_WARN);
        row0.add(mute);
        Slot vol = slot(ID_VOLUME, 0, "", muted ? "–" : String.valueOf(volCur), ctx.getString(R.string.volume)
                + "  ·  " + (muted ? ctx.getString(R.string.focus_muted) : volCur + " / " + volMax));
        vol.isVolume = true;
        row0.add(vol);

        if (film) {
            if (demoTitle != null || player.speeds()) {
                float sp = SPEEDS[Math.max(0, Math.min(SPEEDS.length - 1, speedIdx))];
                Slot spd = slot(ID_SPEED, 0, "", fmtSpeed(sp), ctx.getString(R.string.quick_speed) + "  ·  " + fmtSpeed(sp));
                light(spd, Math.abs(sp - 1f) > 0.02f, ACCENT_WARM);
                row0.add(spd);
            }
            if (demoTitle == null && kodiState != null) {
                if (!kodiState.subtitles.isEmpty()) {
                    Slot sub = slot(ID_SUBS, 0, "", kodiState.subtitleBadge(),
                            ctx.getString(R.string.kodi_subtitles) + "  ·  " + subtitleWords(kodiState));
                    light(sub, kodiState.subtitleEnabled, ACCENT_WARM);
                    row0.add(sub);
                }
                if (kodiState.audioStreams.size() > 1) {
                    Slot aud = slot(ID_AUDIO, 0, "", kodiState.audioBadge(),
                            ctx.getString(R.string.kodi_audio) + "  ·  " + kodiState.audioSummary());
                    row0.add(aud);
                }
            }
            boolean seeks = demoTitle != null || player.seeks();
            if (seeks || player.can(Player.PREVIOUS)) {
                row0.add(slot(ID_BACK10, seeks ? R.drawable.ic_back10 : R.drawable.ic_prev, "", "",
                        seeks ? "" : ctx.getString(R.string.quick_previous)));
            }
            boolean playing = demoTitle != null ? demoPlaying : player.playing;
            row0.add(slot(ID_PLAY, playing ? R.drawable.ic_pause : R.drawable.ic_play, "", "", ""));
            if (seeks || player.can(Player.NEXT)) {
                row0.add(slot(ID_FWD10, seeks ? R.drawable.ic_forward10 : R.drawable.ic_next, "", "",
                        seeks ? "" : ctx.getString(R.string.quick_next_song)));
            }
            Slot smart = smartSlot();
            if (smart != null) row0.add(smart);
            row0.add(sleepSlot());
        } else {
            row0.add(sleepSlot());
            row0.add(nightGlassSlot(ID_IDLE_NIGHT));
            if (!inputs.isEmpty()) {
                InputSheet.Source lead = leadInput();
                row0.add(slot(ID_IDLE_LINK, lead.glyph(), "", "", ctx.getString(R.string.inputs_2) + "  ·  " + lead.name));
            }
        }
        row0.add(slot(ID_SCREEN_OFF, R.drawable.ic_screen_off, "", "", ctx.getString(R.string.screen_off_keep_sound)));
        row0.add(slot(ID_EXPAND, 0, "", "", ctx.getString(R.string.control_center_2)));

        // the rest of the TV, below the edge of the screen until it's asked for
        List<Slot> all = new ArrayList<>();
        all.add(nightGlassSlot(ID_NIGHT_GLASS));
        if (!inputs.isEmpty()) {
            InputSheet.Source lead = leadInput();
            all.add(slot(ID_INPUTS, lead.glyph(), ctx.getString(R.string.inputs_2), "", lead.name + "  ·  " + lead.state));
        }
        boolean bad = linkBroken() || !wifiUp;
        Slot wf = slot(ID_WIFI, wifiWired ? R.drawable.ic_wired : R.drawable.ic_wifi,
                wifiWired ? "Ethernet" : ctx.getString(R.string.wi_fi), "", bad ? linkLine() : wifiLine());
        light(wf, bad, ACCENT_WARN);
        all.add(wf);
        Slot bt = slot(ID_BT, R.drawable.ic_bluetooth, ctx.getString(R.string.bluetooth),
                btDevices.isEmpty() ? "" : btDevices.get(0),
                btDevices.isEmpty() ? ctx.getString(btOn ? R.string.on : R.string.off) : TextUtils.join("  ·  ", btDevices));
        light(bt, !btDevices.isEmpty(), ACCENT_OK);
        all.add(bt);
        String notesName = titleCase(ctx.getString(R.string.notifications));
        Slot nt = slot(ID_NOTES, R.drawable.ic_info, notesName, notes.isEmpty() ? "" : notesName + "  " + notes.size(),
                notes.isEmpty() ? ctx.getString(notesKnown ? R.string.nothing_arrived : R.string.focus_off_notes) : notes.get(0).title);
        light(nt, !notes.isEmpty(), ACCENT_MOON);
        all.add(nt);
        all.add(slot(ID_SAVER, R.drawable.ic_photo, ctx.getString(R.string.control_center_screensaver), "", ""));
        all.add(slot(ID_PICTURE, R.drawable.ic_picture, ctx.getString(R.string.picture), "", pictureSummary));
        all.add(slot(ID_SOUND_SETTINGS, R.drawable.ic_soundbar, ctx.getString(R.string.sound), "", soundSummary));
        all.add(slot(ID_RECENTS, R.drawable.ic_apps, ctx.getString(R.string.key_action_switcher), "", ""));
        Slot tools = slot(ID_MORE_TOOLS, R.drawable.ic_bolt, ctx.getString(R.string.quick_actions), "",
                gameModeOn ? ctx.getString(R.string.game_mode) : vpnOn ? "VPN  ·  " + vpnLabel : "");
        light(tools, gameModeOn || vpnOn, gameModeOn ? ACCENT_OK : ACCENT_MOON);
        all.add(tools);
        all.add(slot(ID_SETTINGS, R.drawable.ic_settings, ctx.getString(R.string.settings), "", ctx.getString(R.string.android_settings)));
        all.add(slot(ID_STANDBY, R.drawable.ic_power, ctx.getString(R.string.standby), "", ""));
        for (Slot s : all) {
            switch (s.id) {
                case ID_NIGHT_GLASS: s.state = nightGlassOn ? nightGlassLabel : ctx.getString(R.string.off); break;
                case ID_INPUTS: s.state = leadInput().name; break;
                case ID_WIFI: s.state = wifiShortState(); break;
                case ID_BT: s.state = btDevices.isEmpty() ? s.hint : btDevices.get(0); break;
                case ID_NOTES: s.state = notes.isEmpty() ? "" : notes.get(0).title; break;
                case ID_PICTURE: s.state = pictureSummary; break;
                case ID_SOUND_SETTINGS: s.state = soundSummary; break;
                case ID_MORE_TOOLS: s.state = s.hint; break;
                default:
            }
            if (s.state == null) s.state = "";
        }
        int half = (all.size() + 1) / 2;
        row1.addAll(all.subList(0, half));
        row2.addAll(all.subList(half, all.size()));

        layoutCoordinates();
        keepFocus();
    }

    private static void light(Slot s, boolean on, int color) {
        s.active = on;
        s.dotColor = color;
    }

    private Slot sleepSlot() {
        Slot s = slot(ID_SLEEP, R.drawable.ic_moon, "", "", ctx.getString(R.string.sleep_timer) + "  ·  " + sleepShortLabel());
        light(s, isSleepActiveOrDraft(), ACCENT_MOON);
        return s;
    }

    private Slot nightGlassSlot(int id) {
        Slot s = slot(id, R.drawable.ic_night_view, ctx.getString(R.string.night_glass), nightGlassOn ? nightGlassLabel : "",
                id == ID_NIGHT_GLASS ? nightGlassOn ? nightGlassLabel + "  ·  " + nightGlassSub : nightGlassSub : ctx.getString(R.string.night_glass) + "  ·  " + nightGlassLabel);
        light(s, nightGlassOn, ACCENT_WARM);
        return s;
    }

    /** What helps most right now: the connection, the app's own skip button, the way back, the next episode. */
    private Slot smartSlot() {
        if (linkNow != null && linkNow.is != Link.FINE) {
            Slot s = slot(ID_NET, linkNow.is == Link.BACK ? R.drawable.ic_check : linkNow.wired ? R.drawable.ic_wired : R.drawable.ic_wifi,
                    "", "", linkLine());
            light(s, true, linkNow.is == Link.BACK ? ACCENT_OK : ACCENT_WARN);
            return s;
        }
        if (skipLabel != null) {
            Slot s = slot(ID_SMART, R.drawable.ic_next, "", "", skipLabel);
            light(s, true, ACCENT_WARM);
            return s;
        }
        long back = wayBack();
        if (back >= 0L) {
            Slot s = slot(ID_SMART, R.drawable.ic_prev, "", "", ctx.getString(R.string.quick_jump_back, fmtClockDuration(back)));
            light(s, true, ACCENT_MOON);
            return s;
        }
        if (!hasNextAction()) return null;
        String says = ctx.getString(R.string.quick_next);
        if (nextEp != null && nextEp.exists && nextEp.number > 0) {
            says += "  ·  S" + nextEp.season + " E" + nextEp.number + (TextUtils.isEmpty(nextEp.name) ? "" : "  ·  " + nextEp.name);
        } else if (player != null && !player.can(Player.NEXT)) {
            says += "  ·  " + ctx.getString(R.string.quick_next_end);
        }
        return slot(ID_SMART, R.drawable.ic_next, "", "", says);
    }

    /** The control in focus stays in focus when others come and go around it. */
    private void keepFocus() {
        if (focusRow == 3 || !open) return;
        for (int step = 0; step < 3; step++) {
            int row = (focusRow + step) % 3;
            List<Slot> r = rowList(row);
            for (int i = 0; i < r.size(); i++) {
                if (r.get(i).id != focusedId) continue;
                focusRow = row;
                focusCol = i;
                snapFocusPill();
                return;
            }
        }
        if (focusRow == 0) focusCol = middle();
        syncFocusedId();
        snapFocusPill();
    }

    /** The one that matters most: it always sits in the middle of the screen. */
    private int middle() {
        for (int i = 0; i < row0.size(); i++) {
            int id = row0.get(i).id;
            if (id == ID_PLAY || id == ID_SLEEP && !isPlayingView()) return i;
        }
        return 0;
    }

    private void rebuildDrawerItems() {
        drawerItems.clear();
        if (drawer == DRAWER_INPUTS) {
            for (int i = 0; i < Math.min(5, inputs.size()); i++) {
                final InputSheet.Source s = inputs.get(i);
                drawerItems.add(item(s.glyph(), s.name, TextUtils.isEmpty(s.port) || s.port.equals(s.name) ? s.state : s.port + "  ·  " + s.state,
                        s.live ? ACCENT_OK : 0, () -> {
                            if (s.intent != null) host.launch(s.intent);
                        }));
            }
            if (drawerItems.isEmpty()) {
                drawerItems.add(item(R.drawable.ic_hdmi, ctx.getString(R.string.inputs_2), ctx.getString(R.string.not_connected_2), 0, this::onBack));
            }
        } else if (drawer == DRAWER_NOTES) {
            for (int i = 0; i < Math.min(4, notes.size()); i++) {
                final MediaWatch.Note n = notes.get(i);
                DrawerItem d = item(R.drawable.ic_info, n.title, n.text, ACCENT_MOON, () -> {
                    if (n.open == null) return;
                    try {
                        n.open.send();
                        host.close();
                    } catch (Exception gone) {
                        showNote(ctx.getString(R.string.couldnt_open_that), ACCENT_WARN);
                        invalidate();
                    }
                });
                d.onLongClick = () -> {
                    if (!n.clearable) return;
                    MediaWatch.dismiss(n.key);
                    notes.remove(n);
                    rebuildDrawerItems();
                    focusCol = Math.min(focusCol, Math.max(0, drawerItems.size() - 1));
                    snapFocusPill();
                    showNote(ctx.getString(R.string.dismissed), INK_PRIMARY);
                    invalidate();
                };
                drawerItems.add(d);
            }
            if (drawerItems.isEmpty()) {
                drawerItems.add(item(R.drawable.ic_info, ctx.getString(notesKnown ? R.string.nothing_arrived : R.string.focus_off_notes), "", 0, this::onBack));
            }
        } else if (drawer == DRAWER_TOOLS) {
            drawerItems.add(item(R.drawable.ic_bolt, ctx.getString(R.string.game_mode), ctx.getString(gameModeOn ? R.string.on : R.string.off),
                    gameModeOn ? ACCENT_OK : 0, () -> {
                        QuickActions.setGameMode(ctx, !gameModeOn);
                        gameModeOn = QuickActions.gameModeOn(ctx);
                        rebuildDrawerItems();
                        invalidate();
                    }));
            for (QuickActions.Action a : QuickActions.all(ctx)) {
                if (QuickActions.KIND_GAME.equals(a.kind) || drawerItems.size() >= 4) continue;
                drawerItems.add(item(QuickActions.KIND_WOL.equals(a.kind) ? R.drawable.ic_power : R.drawable.ic_bolt, a.name, "", 0,
                        () -> QuickActions.trigger(ctx, a, (ok, says) -> main.post(() -> {
                            showNote(says, ok ? ACCENT_OK : ACCENT_WARN);
                            invalidate();
                        }))));
            }
            drawerItems.add(item(R.drawable.ic_vpn, "VPN", vpnOn ? TextUtils.isEmpty(vpnLabel) ? ctx.getString(R.string.connected) : vpnLabel
                    : ctx.getString(R.string.off), vpnOn ? ACCENT_MOON : 0, () -> host.launch(new Intent("android.net.vpn.SETTINGS"))));
            drawerItems.add(item(R.drawable.ic_folder, ctx.getString(R.string.storage_available), storageSummary, 0,
                    () -> host.launch(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))));
        }
        layoutCoordinates();
    }

    private static DrawerItem item(int icon, String title, String sub, int color, Runnable click) {
        DrawerItem d = new DrawerItem();
        d.icon = icon;
        d.title = title == null ? "" : title;
        d.sub = sub == null ? "" : sub;
        d.active = color != 0;
        d.dotColor = color;
        d.onClick = click;
        return d;
    }

    /** The horizon's highest point, in this view: all the rest is placed from it, folded or not. */
    private float peak() {
        return getHeight() - Ui.dpf(EXPANDED_H_DP);
    }

    private void layoutCoordinates() {
        int vw = getWidth();
        if (vw <= 0 || getHeight() <= 0 || row0.isEmpty()) return;
        float top = peak(), cx = vw * 0.5f;

        int mid = middle();
        float small = Ui.dpf(ORB_DP), big = Ui.dpf(PLAY_DP), y = top + Ui.dpf(ROW_Y_DP), x = cx;
        for (int i = mid; i < row0.size(); i++) {
            if (i > mid) x += gapBefore(i, mid);
            put(row0.get(i), x, y, i == mid ? big : small);
        }
        x = cx;
        for (int i = mid - 1; i >= 0; i--) {
            x -= gapBefore(i + 1, mid);
            put(row0.get(i), x, y, small);
        }

        // both rows as wide as each other, whatever each holds
        float deck = Math.min(Ui.dpf(148f) * row1.size(), vw - Ui.dpf(2 * SAFE_X_DP - 8f));
        spread(row1, cx, top + Ui.dpf(DECK_Y_DP), deck / Math.max(1, row1.size()));
        spread(row2, cx, top + Ui.dpf(DECK_Y_DP + DECK_PITCH_DP), deck / Math.max(1, row2.size()));

        int n = drawerItems.size();
        if (n == 0) return;
        float wide = Math.min(Ui.dpf(172f), (vw - Ui.dpf(2 * SAFE_X_DP)) / n);
        for (int i = 0; i < n; i++) {
            DrawerItem d = drawerItems.get(i);
            d.w = d.h = big;
            d.x = cx + (i - (n - 1) / 2f) * wide - d.w / 2f;
            d.y = top + Ui.dpf(DRAWER_Y_DP) - d.h / 2f;
            d.room = wide - Ui.dpf(14f);
        }
    }

    /** Wider between the groups than inside them. */
    private float gapBefore(int i, int mid) {
        int a = row0.get(i - 1).id, b = row0.get(i).id;
        return Ui.dpf(opensGroup(i, mid) ? 92f : a == ID_PLAY || b == ID_PLAY ? 72f : 62f);
    }

    /** Sound and pace, the film itself, and the rest: each group lies on a glass of its own. */
    private boolean opensGroup(int i, int mid) {
        int a = row0.get(i - 1).id, b = row0.get(i).id;
        if (!isPlayingView()) return i == mid || i == mid + 1;
        // a player without jumps has Play alone in the middle
        return b == ID_BACK10 || a == ID_FWD10 || b == ID_PLAY && a != ID_BACK10 || a == ID_PLAY && b != ID_FWD10;
    }

    private static void put(Slot s, float cx, float cy, float size) {
        s.w = s.h = size;
        s.x = cx - size / 2f;
        s.y = cy - size / 2f;
    }

    private static void spread(List<Slot> row, float cx, float cy, float pitch) {
        for (int i = 0; i < row.size(); i++) {
            float left = cx + (i - row.size() / 2f) * pitch + Ui.dpf(4f);
            put(row.get(i), left + Ui.dpf(TILE_ICON_DP), cy, Ui.dpf(DECK_ORB_DP));
            row.get(i).room = pitch - Ui.dpf(8f);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        artKey = 0;
        layoutCoordinates();
        settle();
        snapFocusPill();
    }

    // ---- motion: only finished drawings move, nothing is drawn again while they do --------------

    /** How far below its full height the horizon waits. */
    private float fold() {
        return Ui.dpf(EXPANDED_H_DP - COMPACT_H_DP) * (1f - expandProgress);
    }

    private void settle() {
        setTranslationY(fold());
    }

    private void animateExpandTo(float target) {
        if (expandAnim != null) expandAnim.cancel();
        if (riseAnim != null) riseAnim.end();
        if (Ui.reduceMotion) {
            expandProgress = target;
            settle();
            return;
        }
        expandAnim = ValueAnimator.ofFloat(expandProgress, target);
        expandAnim.setDuration(UNFOLD_MS);
        expandAnim.setInterpolator(Ui.EASE_DECEL);
        expandAnim.addUpdateListener(a -> {
            expandProgress = (float) a.getAnimatedValue();
            settle();
        });
        expandAnim.start();
    }

    /** It comes up from below the screen's edge, as a horizon does. */
    private void rise() {
        if (riseAnim != null) riseAnim.cancel();
        settle();
        setAlpha(1f);
        if (Ui.reduceMotion) return;
        final float from = Ui.dpf(44f);
        riseAnim = ValueAnimator.ofFloat(1f, 0f);
        riseAnim.setDuration(RISE_MS);
        riseAnim.setInterpolator(Ui.EASE_DECEL);
        riseAnim.addUpdateListener(a -> {
            float left = (float) a.getAnimatedValue();
            setTranslationY(fold() + from * left);
            setAlpha(1f - left);
        });
        setTranslationY(fold() + from);
        setAlpha(0f);
        riseAnim.start();
    }

    private void glideFocusPill() {
        RectF to = focusedTargetRect();
        if (to == null) return;
        if (!pillReady || Ui.reduceMotion) {
            snapFocusPill();
            return;
        }
        float scale = to.width() / Ui.dpf(PLAY_DP), half = moonSize() / 2f;
        moon.animate().cancel();
        moon.animate().translationX(to.centerX() - half).translationY(to.centerY() - half)
                .scaleX(scale).scaleY(scale).setDuration(GLIDE_MS).setInterpolator(Ui.EASE_DECEL).start();
    }

    private void snapFocusPill() {
        RectF to = focusedTargetRect();
        if (to == null || getWidth() <= 0) return;
        float scale = to.width() / Ui.dpf(PLAY_DP), half = moonSize() / 2f;
        moon.animate().cancel();
        moon.setTranslationX(to.centerX() - half);
        moon.setTranslationY(to.centerY() - half);
        moon.setScaleX(scale);
        moon.setScaleY(scale);
        pillReady = true;
    }

    private static int moonSize() {
        return Math.round(Ui.dpf(PLAY_DP * 2.6f));
    }

    private RectF focusedTargetRect() {
        if (focusRow == 3) {
            if (focusCol < 0 || focusCol >= drawerItems.size()) return null;
            DrawerItem d = drawerItems.get(focusCol);
            tmpRect.set(d.x, d.y, d.x + d.w, d.y + d.h);
            return tmpRect;
        }
        List<Slot> r = rowList(focusRow);
        if (r == null || focusCol < 0 || focusCol >= r.size()) return null;
        Slot s = r.get(focusCol);
        tmpRect.set(s.x, s.y, s.x + s.w, s.y + s.h);
        return tmpRect;
    }

    // ---- the night below the horizon ----------------------------------------------------------

    /** The ground: drawn once, and again only when its colour changes. */
    @Override
    protected void onDraw(Canvas c) {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        paintArt();
        c.drawPath(ground, fillPaint);
        airRect.set(0f, peak() - Ui.dpf(AIR_UP_DP), getWidth(), peak() + Ui.dpf(SAG_DP + AIR_DOWN_DP));
        c.drawBitmap(air, null, airRect, airPaint);
        c.drawPath(rim, crestPaint);
    }

    private int artKey(int w, int h) {
        return 31 * (31 * (31 * w + h) + ambientTint) + (nightGlassOn ? 1 : 0);
    }

    private void paintArt() {
        paintArt(null);
    }

    /** {@code light}: the light's picture for this size and colour where it's ready already, else null. */
    private void paintArt(Bitmap light) {
        int w = getWidth(), h = getHeight();
        int key = artKey(w, h);
        if (key == artKey && air != null) return;
        artKey = key;
        float top = peak(), sag = Ui.dpf(SAG_DP);
        rim.reset();
        rim.moveTo(0f, top + sag);
        rim.quadTo(w * 0.5f, top - sag, w, top + sag);
        ground.reset();
        ground.addPath(rim);
        ground.lineTo(w, h);
        ground.lineTo(0f, h);
        ground.close();
        int deep = nightGlassOn ? GLASS_WARM_BOT : blendRgbKeepAlpha(GLASS_BOT_BASE, ambientTint, 0.10f);
        fillPaint.setShader(new LinearGradient(0f, top, 0f, top + Ui.dpf(COMPACT_H_DP), effectiveTopGlassArgb(), deep, Shader.TileMode.CLAMP));
        int a = glow(0f) & 0x00FFFFFF, b = glow(10f) & 0x00FFFFFF;
        int crown = blendRgbKeepAlpha(a, 0xFFFFFFFF, 0.55f);
        crestPaint.setShader(new LinearGradient(0f, 0f, w, 0f, new int[]{a | 0x14000000, crown | 0x80000000, b | 0x14000000},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        air = light != null ? light : air(w, a, b);
    }

    /** The colour of the light: Aura's blue with a touch of the film's own picture, or a candle's under Night Glass. */
    private int glow(float turn) {
        if (nightGlassOn) return Color.HSVToColor(new float[]{32f - turn * 0.35f, 0.52f, 1f});
        float[] hsv = new float[3];
        Color.colorToHSV(ambientTint, hsv);
        if (hsv[1] < 0.16f) return AIR_BLUE;
        return blendRgbKeepAlpha(Color.HSVToColor(new float[]{(hsv[0] + turn) % 360f, 0.46f, 1f}), AIR_BLUE, 0.62f);
    }

    /**
     * Light caught in the air along the horizon, thin and bright at its line and fading both ways:
     * worked out once into a small picture, with a grain too fine to see that keeps dark skies from
     * breaking into bands.
     */
    private static Bitmap air(int width, int from, int to) {
        int step = Math.max(2, Math.round(Ui.dpf(2f)));
        int w = Math.max(2, width / step), h = Math.round(Ui.dpf(AIR_UP_DP + SAG_DP + AIR_DOWN_DP) / step);
        int[] px = new int[w * h];
        float dp = (AIR_UP_DP + SAG_DP + AIR_DOWN_DP) / h;
        // how bright it is and how white, for every quarter of a dp above and below the line
        int far = (int) (4 * (SAG_DP + AIR_UP_DP + AIR_DOWN_DP)) + 2;
        float[] above = new float[far], below = new float[far], white = new float[far];
        for (int i = 0; i < far; i++) {
            float off = i / 4f;
            above[i] = (0.40f * (float) Math.exp(-off / 7f) + 0.17f * (float) Math.exp(-off / 24f)) * Ui.clamp((AIR_UP_DP - off) / AIR_UP_DP * 1.6f, 0f, 1f);
            below[i] = (0.34f * (float) Math.exp(-off / 9f) + 0.20f * (float) Math.exp(-off / 34f)) * Ui.clamp((AIR_DOWN_DP - off) / AIR_DOWN_DP * 1.6f, 0f, 1f);
            white[i] = 0.5f * (float) Math.exp(-off / 5f);
        }
        int grain = 7;
        for (int x = 0; x < w; x++) {
            float u = 2f * x / (w - 1f) - 1f, line = AIR_UP_DP + SAG_DP * u * u, reach = 255f * (1f - 0.72f * u * u);
            int tint = blendRgbKeepAlpha(from, to, (u + 1f) / 2f), r = (tint >> 16) & 255, g = (tint >> 8) & 255, b = tint & 255;
            for (int y = 0; y < h; y++) {
                float d = (y + 0.5f) * dp - line;
                int i = Math.min(far - 1, (int) (Math.abs(d) * 4f));
                float a = (d < 0 ? above[i] : below[i]) * reach;
                if (a <= 0f) continue;
                grain = grain * 1103515245 + 12345;
                int alpha = Math.min(255, (int) (a + ((grain >>> 16) & 255) / 256f));
                float l = white[i];
                px[y * w + x] = alpha << 24 | (int) (r + (255 - r) * l) << 16 | (int) (g + (255 - g) * l) << 8 | (int) (b + (255 - b) * l);
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /** The light under the control in focus. It only ever moves; its picture never changes. */
    private final class Moon extends View {
        private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG), halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lit;

        Moon(Context c) {
            super(c);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas c) {
            int color = effectiveFocusPillRgb();
            float r = getWidth() / 2f, disc = Ui.dpf(PLAY_DP) / 2f;
            if (lit != color) {
                lit = color;
                int bare = color & 0x00FFFFFF;
                halo.setShader(new RadialGradient(r, r, r, new int[]{bare | 0x4A000000, bare | 0x4A000000, bare | 0x24000000,
                        bare | 0x0D000000, bare}, new float[]{0f, disc / r, disc / r + 0.13f, disc / r + 0.32f, 1f}, Shader.TileMode.CLAMP));
                face.setShader(new LinearGradient(0f, r - disc, 0f, r + disc,
                        blendRgbKeepAlpha(color, 0xFFFFFFFF, nightGlassOn ? 0.12f : 0.55f), color, Shader.TileMode.CLAMP));
            }
            c.drawCircle(r, r, r, halo);
            c.drawCircle(r, r, disc, face);
        }
    }

    /** Words, marks and the sun: drawn again only when one of them changes. */
    private final class Ink extends View {
        Ink(Context c) {
            super(c);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!open || getWidth() <= 0) return;
            paintArt();
            drawHeader(c);
            float dim = focusRow == 0 ? 1f : 0.55f;
            drawGroups(c, dim);
            for (int i = 0; i < row0.size(); i++) drawOrb(c, row0.get(i), focusRow == 0 && focusCol == i, dim);
            if (drawer != DRAWER_NONE) {
                drawDrawer(c);
                return;
            }
            for (int i = 0; i < row1.size(); i++) drawDeckSlot(c, row1.get(i), focusRow == 1 && focusCol == i);
            for (int i = 0; i < row2.size(); i++) drawDeckSlot(c, row2.get(i), focusRow == 2 && focusCol == i);
        }
    }

    private float rimX(float t) {
        return getWidth() * (0.04f + 0.92f * Ui.clamp(t, 0f, 1f));
    }

    private float rimY(float x) {
        float u = 2f * x / getWidth() - 1f;
        return peak() + Ui.dpf(SAG_DP) * u * u;
    }

    /** The glass under each group of the first row. */
    private void drawGroups(Canvas c, float dim) {
        int mid = middle();
        float high = Ui.dpf(31f), pad = Ui.dpf(9f);
        for (int from = 0, i = 1; i <= row0.size(); i++) {
            if (i < row0.size() && !opensGroup(i, mid)) continue;
            Slot a = row0.get(from), b = row0.get(i - 1);
            float cy = a.y + a.h / 2f;
            tmpRect.set(a.x - pad, cy - high, b.x + b.w + pad, cy + high);
            glass(c, tmpRect, high, dim, 0);
            from = i;
        }
    }

    /** A quiet pane: a breath lighter than the night, with a hairline of light round it. */
    private void glass(Canvas c, RectF at, float radius, float dim, int tint) {
        dotPaint.setColor(fade(tint != 0 ? tint & 0x00FFFFFF | 0x1C000000 : 0x10FFFFFF, dim));
        c.drawRoundRect(at, radius, radius, dotPaint);
        hairPaint.setColor(fade(0x1CFFFFFF, dim));
        c.drawRoundRect(at, radius, radius, hairPaint);
    }

    /** What the light is like at this point of the film, from its dawn (0) to its dusk (1). */
    static int dayColor(float t) {
        int[] at = {0xFFFFB3A0, 0xFFFFD596, 0xFFFFF1D6, 0xFFFFC57E, 0xFFFF8E6C};
        float f = Ui.clamp(t, 0f, 1f) * (at.length - 1);
        int i = Math.min(at.length - 2, (int) f);
        return Ui.mix(at[i], at[i + 1], f - i);
    }

    /**
     * The film is a day: its sun crosses the horizon from the first minute to the last, rose at dawn,
     * white at noon, red at dusk, and the sky it has crossed keeps those colours. It's a drawing of its
     * own, so the sun can glide to where you jump without a word being drawn again.
     */
    private final class Day extends View {
        private float shown = -1f;
        private int sunLit, trailFor;
        private ValueAnimator glide;

        Day(Context c) {
            super(c);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        private float there() {
            long dur = currentDurationMs();
            return open && isPlayingView() && dur > 0L ? Ui.clamp(currentPositionMs() / (float) dur, 0f, 1f) : -1f;
        }

        /** As it all comes up, the sun comes the last stretch of its way. */
        void dawn() {
            still();
            float to = there();
            shown = to < 0f || Ui.calm() ? to : Math.max(0f, to - 0.09f);
            if (to >= 0f) glide(to, 780L);
        }

        void still() {
            if (glide != null) glide.cancel();
            glide = null;
        }

        void sync() {
            float to = there();
            // a moment of film is less than a pixel; only a jump is worth watching
            if (to < 0f || shown < 0f || Ui.calm()) {
                still();
                shown = to;
            } else if (Math.abs(to - (glide != null ? goal : shown)) * getWidth() > Ui.dpf(2f)) glide(to, 380L);
            else if (glide == null) shown = to;
            invalidate();
        }

        private float goal;

        private void glide(float to, long ms) {
            still();
            goal = to;
            if (to == shown) return;
            final ValueAnimator a = ValueAnimator.ofFloat(shown, to);
            a.setDuration(ms);
            a.setInterpolator(Ui.EASE_DECEL);
            a.addUpdateListener(v -> {
                shown = (float) v.getAnimatedValue();
                if (v.getAnimatedFraction() >= 1f) glide = null;
                invalidate();
            });
            glide = a;
            a.start();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!open || CalmHorizon.this.getWidth() <= 0) return;
            c.translate(0f, -getTop());
            float w = getWidth();
            if (shown >= 0f) {
                float x = rimX(shown), y = rimY(x), top = peak(), sag = Ui.dpf(SAG_DP), t = x / w;
                if (trailFor != artKey) {
                    trailFor = artKey;
                    int[] sky = new int[5];
                    for (int i = 0; i < sky.length; i++) sky[i] = (nightGlassOn ? 0xFFC98A : dayColor(i / 4f) & 0x00FFFFFF) | (i == 0 ? 0x66000000 : 0xE6000000);
                    progressPaint.setShader(new LinearGradient(0f, 0f, w, 0f, sky, null, Shader.TileMode.CLAMP));
                }
                progressFillPath.rewind();
                progressFillPath.moveTo(0f, top + sag);
                progressFillPath.quadTo(x * 0.5f, top + sag - 2f * sag * t, x, y);
                c.drawPath(progressFillPath, progressPaint);

                long back = wayBack(), dur = currentDurationMs();
                if (back >= 0L && dur > 0L) {
                    float bx = rimX(back / (float) dur);
                    dotPaint.setColor(ACCENT_MOON);
                    c.drawCircle(bx, rimY(bx), Ui.dpf(4f), dotPaint);
                }
                int color = nightGlassOn ? 0xFFFFC98A : dayColor(Math.round(shown * 40f) / 40f);
                if (sunLit != color) {
                    sunLit = color;
                    int bare = color & 0x00FFFFFF, core = Ui.mix(color, 0xFFFFFFFF, 0.6f) & 0x00FFFFFF;
                    sunPaint.setShader(new RadialGradient(0f, 0f, Ui.dpf(SUN_DP),
                            new int[]{core | 0xFF000000, core | 0xC4000000, bare | 0x66000000, bare | 0x2B000000, bare | 0x0E000000, bare},
                            new float[]{0f, 0.09f, 0.2f, 0.42f, 0.68f, 1f}, Shader.TileMode.CLAMP));
                }
                c.save();
                c.translate(x, y);
                c.drawCircle(0f, 0f, Ui.dpf(SUN_DP), sunPaint);
                // its light runs along the edge of the world, both ways
                c.rotate((float) Math.toDegrees(Math.atan(4f * sag * (2f * t - 1f) / w)));
                c.scale(3.2f, 0.11f);
                c.drawCircle(0f, 0f, Ui.dpf(SUN_DP), sunPaint);
                c.restore();
                dotPaint.setColor(nightGlassOn ? 0xFFFFF0DC : 0xFFFFFDF8);
                c.drawCircle(x, y, Ui.dpf(6f), dotPaint);
                if (tellsTime()) drawPlace(c, x, y);
            }
            long sleepMs = activeOrDraftSleepMs();
            if (sleepMs > 0L) {
                long dur = currentDurationMs();
                float x = rimX(Math.max(0.02f, shown >= 0f && dur > 0L ? shown + sleepMs / (float) dur : sleepMs / (90f * 60_000f)));
                drawMoonPip(c, x, rimY(x) - Ui.dpf(14f));
            }
        }

        /** While you jump about, the time stands over the sun and goes along with it. */
        private void drawPlace(Canvas c, float x, float y) {
            String says = fmtClockDuration(currentPositionMs());
            float half = placePaint.measureText(says) / 2f + Ui.dpf(13f), high = Ui.dpf(14f), edge = Ui.dpf(SAFE_X_DP) + half;
            float cx = Ui.clamp(x, edge, getWidth() - edge), cy = y - Ui.dpf(38f);
            tmpRect.set(cx - half, cy - high, cx + half, cy + high);
            dotPaint.setColor(0xE60A0F1A);
            c.drawRoundRect(tmpRect, high, high, dotPaint);
            hairPaint.setColor(0x2EFFFFFF);
            c.drawRoundRect(tmpRect, high, high, hairPaint);
            drawCenteredText(c, says, cx, cy, placePaint);
        }
    }

    /** Where the TV falls asleep: a young moon over that moment of the film. */
    private void drawMoonPip(Canvas c, float cx, float cy) {
        float r = Ui.dpf(6.5f);
        markPath.reset();
        markPath.addCircle(cx, cy, r, Path.Direction.CW);
        moonPath.reset();
        moonPath.addCircle(cx + r * 0.55f, cy - r * 0.35f, r * 0.82f, Path.Direction.CW);
        markPath.op(moonPath, Path.Op.DIFFERENCE);
        dotPaint.setColor(nightGlassOn ? ACCENT_WARM : ACCENT_MOON);
        c.drawPath(markPath, dotPaint);
    }

    private void drawHeader(Canvas c) {
        float cx = getWidth() * 0.5f, top = peak(), side = Ui.dpf(SAFE_X_DP);
        float room = getWidth() - 2f * side;
        long now = currentWallClockMs();
        String clock = clock(now);
        boolean film = isPlayingView();

        if (film) {
            float y = top + Ui.dpf(61f);
            metaPaint.setColor(INK_SECONDARY);
            metaPaint.setTextAlign(Paint.Align.LEFT);
            drawCenteredText(c, clock, side, y, metaPaint);
            long dur = currentDurationMs(), left = Math.max(0L, dur - currentPositionMs());
            if (dur > 0L && (demoTitle != null ? demoPlaying : player.playing && !player.song())) {
                float rate = player == null ? 1f : Math.max(0.25f, player.rate());
                metaPaint.setTextAlign(Paint.Align.RIGHT);
                drawCenteredText(c, endsText(now + (long) (left / rate)), getWidth() - side, y, metaPaint);
            }
            room -= Ui.dpf(220f);
        }
        titlePaint.setTextAlign(Paint.Align.CENTER);
        drawFitText(c, film ? filmTitle() : clock, cx, top + Ui.dpf(30f), room, titlePaint, 14f);

        String says;
        int color = INK_PRIMARY;
        if (dialMode == DIAL_SLEEP) {
            says = sleepDialWhisper();
            color = nightGlassOn ? ACCENT_WARM : ACCENT_MOON;
        } else if (dialMode == DIAL_VOLUME) {
            says = "◀   " + ctx.getString(R.string.volume) + "  " + (muted ? ctx.getString(R.string.focus_muted) : String.valueOf(volCur)) + "   ▶";
        } else if (noteText != null) {
            says = noteText;
            color = noteColor;
        } else {
            says = focusedWhisperHint();
            if (focusRow == 0 && focusedId == ID_NET) {
                color = linkNow != null && linkNow.is == Link.BACK ? ACCENT_OK : ACCENT_WARN;
            } else if (TextUtils.isEmpty(says)) {
                color = linkBroken() ? ACCENT_WARN : INK_SECONDARY;
                says = linkBroken() ? linkDiagShort(linkNow.is) : film ? filmLine()
                        : dateText(now) + (TextUtils.isEmpty(weatherLine) ? "" : "  ·  " + weatherLine);
            }
        }
        whisperPaint.setTextAlign(Paint.Align.CENTER);
        whisperPaint.setFontFeatureSettings(tellsTime() ? "tnum" : null);
        whisperPaint.setColor(color);
        drawFitText(c, says, cx, top + Ui.dpf(53f), room, whisperPaint, 12f);
    }

    private DateFormat clockFmt;
    private boolean clockFmt24;
    private Locale clockFmtLocale;
    private String clockFmtTz;
    private final Date clockDate = new Date();
    private long clockMin = Long.MIN_VALUE, endMin = Long.MIN_VALUE, dateDay = Long.MIN_VALUE;
    private String clockText = "", endLabel = "", dateText = "";
    private Locale dateLocale;
    private String dateTz;

    private java.util.TimeZone ensureClockFmt() {
        boolean h24 = android.text.format.DateFormat.is24HourFormat(ctx);
        Locale loc = Locale.getDefault();
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        String tzId = tz.getID();
        if (clockFmt == null || clockFmt24 != h24 || !loc.equals(clockFmtLocale) || !tzId.equals(clockFmtTz)) {
            clockFmt = android.text.format.DateFormat.getTimeFormat(ctx);
            clockFmt.setTimeZone(tz);
            clockFmt24 = h24;
            clockFmtLocale = loc;
            clockFmtTz = tzId;
            clockMin = endMin = Long.MIN_VALUE;
        }
        return tz;
    }

    private String clock(long at) {
        java.util.TimeZone tz = ensureClockFmt();
        long min = (at + tz.getOffset(at)) / 60_000L;
        if (min != clockMin) {
            clockDate.setTime(at);
            clockText = clockFmt.format(clockDate);
            clockMin = min;
        }
        return clockText;
    }

    private String endsText(long at) {
        java.util.TimeZone tz = ensureClockFmt();
        long min = (at + tz.getOffset(at)) / 60_000L;
        if (min != endMin) {
            clockDate.setTime(at);
            endLabel = ctx.getString(R.string.quick_ends, clockFmt.format(clockDate));
            endMin = min;
        }
        return endLabel;
    }

    private String dateText(long at) {
        Locale loc = Locale.getDefault();
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        String tzId = tz.getID();
        long day = (at + tz.getOffset(at)) / 86_400_000L;
        if (day != dateDay || !loc.equals(dateLocale) || !tzId.equals(dateTz)) {
            dateText = Words.date("EEE, d MMM", at);
            dateDay = day;
            dateLocale = loc;
            dateTz = tzId;
        }
        return dateText;
    }

    private void drawOrb(Canvas c, Slot s, boolean focused, float dim) {
        float cx = s.x + s.w / 2f, cy = s.y + s.h / 2f;
        int ink = focused ? PILL_INK : fade(s.active ? s.dotColor : INK_PRIMARY, dim);
        if (s.isVolume) {
            float r = Ui.dpf(17f);
            ringRect.set(cx - r, cy - r, cx + r, cy + r);
            ringPaint.setStrokeWidth(Ui.dpf(focused && dialMode == DIAL_VOLUME ? 3.4f : 2.2f));
            ringPaint.setColor(fade(ink, 0.22f));
            c.drawArc(ringRect, 135f, 270f, false, ringPaint);
            float level = muted ? 0f : Ui.clamp(volCur / (float) Math.max(1, volMax), 0f, 1f);
            if (level > 0f) {
                ringPaint.setColor(ink);
                c.drawArc(ringRect, 135f, 270f * level, false, ringPaint);
            }
        }
        if (s.id == ID_EXPAND) {
            drawExpandChevron(c, cx, cy, !expanded, ink);
        } else if (s.icon != 0) {
            drawIcon(c, s.icon, cx, cy, Ui.dpf(s.id == ID_PLAY ? 27f : 22f), ink);
        } else {
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setColor(ink);
            drawFitText(c, s.value, cx, cy, s.w - Ui.dpf(s.isVolume ? 18f : 6f), labelPaint, 10f);
        }
    }

    private static int fade(int color, float by) {
        return (Math.round((color >>> 24) * by) << 24) | (color & 0x00FFFFFF);
    }

    /** A tile for each: its mark, its name, and under that what it's set to or connected with. */
    private void drawDeckSlot(Canvas c, Slot s, boolean focused) {
        float cx = s.x + s.w / 2f, cy = s.y + s.h / 2f, left = cx - Ui.dpf(TILE_ICON_DP), half = Ui.dpf(TILE_H_DP) / 2f;
        tmpRect.set(left, cy - half, left + s.room, cy + half);
        glass(c, tmpRect, Ui.dpf(18f), 1f, s.active ? s.dotColor : 0);
        if (focused) glass(c, tmpRect, Ui.dpf(18f), 1.5f, 0);
        drawIcon(c, s.icon, cx, cy, Ui.dpf(20f), focused ? PILL_INK : s.active ? s.dotColor : INK_PRIMARY);
        float x = cx + Ui.dpf(23f), room = left + s.room - x - Ui.dpf(7f);
        boolean two = !TextUtils.isEmpty(s.state);
        labelPaint.setTextAlign(Paint.Align.LEFT);
        labelPaint.setColor(INK_PRIMARY);
        drawFitText(c, s.label, x, two ? cy - Ui.dpf(8.5f) : cy, room, labelPaint, 11f);
        if (!two) return;
        subPaint.setTextAlign(Paint.Align.LEFT);
        subPaint.setColor(s.active ? s.dotColor : INK_SECONDARY);
        drawFitText(c, s.state, x, cy + Ui.dpf(9f), room, subPaint, 11f);
    }

    private void drawDrawer(Canvas c) {
        for (int i = 0; i < drawerItems.size(); i++) {
            DrawerItem d = drawerItems.get(i);
            boolean focused = focusRow == 3 && focusCol == i;
            float cx = d.x + d.w / 2f;
            drawIcon(c, d.icon, cx, d.y + d.h / 2f, Ui.dpf(25f), focused ? PILL_INK : d.active ? d.dotColor : INK_PRIMARY);
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setColor(INK_PRIMARY);
            drawFitText(c, d.title, cx, d.y + d.h + Ui.dpf(16f), d.room, labelPaint, 12f);
            subPaint.setTextAlign(Paint.Align.CENTER);
            subPaint.setColor(d.active ? d.dotColor : INK_SECONDARY);
            drawFitText(c, d.sub, cx, d.y + d.h + Ui.dpf(35f), d.room, subPaint, 11f);
        }
    }

    private void drawExpandChevron(Canvas c, float cx, float cy, boolean up, int color) {
        float w = Ui.dpf(7.5f), h = Ui.dpf(up ? 3.8f : -3.8f);
        markPath.reset();
        markPath.moveTo(cx - w, cy + h);
        markPath.lineTo(cx, cy - h);
        markPath.lineTo(cx + w, cy + h);
        markPaint.setColor(color);
        c.drawPath(markPath, markPaint);
    }

    private void drawIcon(Canvas c, int resId, float cx, float cy, float size, int tint) {
        if (resId == 0) return;
        Drawable d = icons.get(resId);
        if (d == null) {
            try {
                Drawable raw = ctx.getDrawable(resId);
                if (raw == null) return;
                d = raw.mutate();
                icons.put(resId, d);
            } catch (RuntimeException e) {
                return;
            }
        }
        int half = Math.round(size * 0.5f);
        iconBounds.set(Math.round(cx) - half, Math.round(cy) - half, Math.round(cx) + half, Math.round(cy) + half);
        d.setBounds(iconBounds);
        d.setTint(tint);
        d.draw(c);
    }

    /** Vertically centers using exact FontMetrics (preserves tall Hindi/Devanagari ascenders & matras!). */
    private static void drawCenteredText(Canvas c, String text, float x, float cy, Paint p) {
        if (TextUtils.isEmpty(text)) return;
        Paint.FontMetrics fm = p.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(text, x, baseline, p);
    }

    private float drawFitText(Canvas c, String text, float x, float cy, float maxW, TextPaint base, float minSp) {
        if (TextUtils.isEmpty(text) || maxW <= 4f) return 0f;
        fitPaint.set(base);
        float w = fitPaint.measureText(text);
        float minPx = minSp * Ui.scaled;
        if (w > maxW && fitPaint.getTextSize() > minPx) {
            float scaled = Math.max(minPx, fitPaint.getTextSize() * (maxW / w));
            fitPaint.setTextSize(scaled);
            w = fitPaint.measureText(text);
        }
        CharSequence out = w > maxW ? TextUtils.ellipsize(text, fitPaint, maxW, TextUtils.TruncateAt.END) : text;
        Paint.FontMetrics fm = fitPaint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(out, 0, out.length(), x, baseline, fitPaint);
        return Math.min(maxW, fitPaint.measureText(out, 0, out.length()));
    }

    // ---- strings & formatting helpers --------------------------------------------------------

    private String filmTitle() {
        if (demoTitle != null) return demoTitle;
        if (kodiState != null) {
            String k = kodiState.displayTitle();
            if (!TextUtils.isEmpty(k)) return k;
        }
        return PlayerApps.isPlaceholderTitle(player.pkg, player.title) ? player.app : player.title;
    }

    /** Under the title, while nothing else needs saying there: the app, and how much is left. */
    private String filmLine() {
        String app = demoTitle != null ? demoApp
                // the title itself is the app's name then
                : PlayerApps.isPlaceholderTitle(player.pkg, player.title) ? "" : player.app;
        long dur = currentDurationMs(), pos = currentPositionMs();
        String time = "";
        if (tellsTime()) time = fmtClockDuration(pos) + (dur > 0L ? "  /  " + fmtClockDuration(dur) : "");
        else if (dur > 0L) time = ctx.getString(R.string.time_left, Words.minutes(Math.max(1L, Math.round((dur - pos) / 60_000.0))));
        return TextUtils.isEmpty(app) ? time : TextUtils.isEmpty(time) ? app : app + "  ·  " + time;
    }

    /** While you jump about in it, the film's place counts by the second. */
    private boolean tellsTime() {
        return isPlayingView() && dialMode == DIAL_NONE && noteText == null && (seekPreviewActive
                || focusRow == 0 && (focusedId == ID_BACK10 || focusedId == ID_FWD10) && (player == null || player.seeks()));
    }

    private String focusedWhisperHint() {
        if (focusRow == 3) {
            String says = drawerTitle();
            return drawer == DRAWER_NOTES && !notes.isEmpty() && notes.get(Math.min(focusCol, notes.size() - 1)).clearable
                    ? says + "  ·  " + ctx.getString(R.string.watch_hold_ok) + ": " + ctx.getString(R.string.remove) : says;
        }
        List<Slot> r = rowList(focusRow);
        if (r == null || focusCol < 0 || focusCol >= r.size()) return "";
        Slot s = r.get(focusCol);
        if (focusRow == 0) return s.hint;
        return TextUtils.isEmpty(s.hint) ? s.label : s.label + "  ·  " + s.hint;
    }

    private String sleepShortLabel() {
        long left = activeOrDraftSleepMs();
        return left <= 0L ? ctx.getString(R.string.off) : Words.minutes(Math.max(1, (long) Math.ceil(left / 60_000.0)));
    }

    private String sleepDialWhisper() {
        if (sleepDraftIdx < 0) return ctx.getString(R.string.sleep_timer);
        int v = SLEEP_MINUTES[sleepDraftIdx];
        if (v == 0) return "◀   " + ctx.getString(R.string.sleep_timer_off) + "   ▶";
        if (v == -1) {
            int mins = Math.max(1, (int) Math.ceil(remainingFilmMs() / 60_000.0));
            return "◀   " + ctx.getString(R.string.tv_sleeps_when_this_ends, Words.minutes(mins)) + "   ▶";
        }
        return "◀   " + ctx.getString(R.string.tv_will_fade_out_and_sleep, Words.minutes(v)) + "   ▶";
    }

    private boolean isSleepActiveOrDraft() {
        if (dialMode == DIAL_SLEEP && sleepDraftIdx > 0) return true;
        return Power.sleepLeftMs(ctx) > 0L;
    }

    private long activeOrDraftSleepMs() {
        if (dialMode == DIAL_SLEEP && sleepDraftIdx >= 0) {
            int v = SLEEP_MINUTES[sleepDraftIdx];
            if (v == 0) return 0L;
            if (v == -1) return remainingFilmMs();
            return v * 60_000L;
        }
        return Math.max(0L, Power.sleepLeftMs(ctx));
    }

    private String wifiShortState() {
        if (linkNow != null && linkNow.is != Link.FINE) return linkDiagShort(linkNow.is);
        if (!wifiUp) return ctx.getString(R.string.link_none);
        if (wifiWired) return "Ethernet";
        return !TextUtils.isEmpty(wifiName) ? wifiName : ctx.getString(R.string.connected);
    }

    private boolean linkBroken() {
        return linkNow != null && linkNow.is != Link.FINE && linkNow.is != Link.BACK;
    }

    private String linkDiagShort(int state) {
        switch (state) {
            case Link.NONE: return ctx.getString(R.string.link_none);
            case Link.OFFLINE: return ctx.getString(R.string.link_offline);
            case Link.WEAK: return ctx.getString(R.string.link_weak);
            case Link.SLOW: return ctx.getString(R.string.link_slow);
            case Link.APP: return ctx.getString(R.string.link_waiting);
            case Link.BACK: return ctx.getString(R.string.link_back);
            default: return ctx.getString(R.string.connected);
        }
    }

    /** What's wrong with the connection and what to do about it, in one line. */
    private String linkLine() {
        Link.Now n = linkNow;
        if (n == null || n.is == Link.FINE) return wifiUp ? wifiLine() : ctx.getString(R.string.link_none);
        String rate = n.mbps < .1f ? "" : "  ·  " + String.format(Locale.getDefault(), n.mbps < 9.95f ? "%.1f" : "%.0f", n.mbps) + " Mbps";
        switch (n.is) {
            case Link.NONE: return ctx.getString(R.string.link_none) + "  ·  " + ctx.getString(R.string.link_none_sub);
            case Link.OFFLINE: return ctx.getString(R.string.link_offline) + "  ·  "
                    + ctx.getString(n.wifi ? R.string.link_offline_wifi : R.string.link_offline_wired);
            case Link.WEAK: return ctx.getString(R.string.link_weak) + rate;
            case Link.SLOW: return ctx.getString(R.string.link_slow) + rate;
            case Link.BACK: return ctx.getString(R.string.link_back) + (player != null && (!player.playing || player.waiting() > 0)
                    ? "  ·  " + ctx.getString(R.string.link_back_film) : "");
            default: return ctx.getString(R.string.link_fine_app, player != null ? player.app : "");
        }
    }

    private String wifiLine() {
        String name = wifiShortState();
        return TextUtils.isEmpty(wifiDetail) || wifiWired ? name : name + "  ·  " + wifiDetail;
    }

    private String drawerTitle() {
        switch (drawer) {
            case DRAWER_INPUTS: return ctx.getString(R.string.inputs_2);
            case DRAWER_NOTES: return titleCase(ctx.getString(R.string.notifications));
            case DRAWER_TOOLS: return ctx.getString(R.string.quick_actions);
            default: return "";
        }
    }

    private boolean hasNextAction() {
        if (demoTitle != null) return true;
        if (player == null || player.episode == null || player.episode.number <= 0 && nextEp == null) return false;
        return player.can(Player.NEXT) || player.canTailNext() && (nextEp == null || nextEp.exists);
    }

    private InputSheet.Source leadInput() {
        for (InputSheet.Source s : inputs) if (s.live) return s;
        return inputs.isEmpty() ? null : inputs.get(0);
    }

    private long currentWallClockMs() {
        return demoWallClockMs >= 0L ? demoWallClockMs : System.currentTimeMillis();
    }

    private long currentPositionMs() {
        if (aim >= 0L) return aim;
        if (demoPosMs >= 0L) return demoPosMs;
        return player != null ? filmAt() : 0L;
    }

    private long filmAt() {
        long at = player.position();
        if (sent >= 0L && (SystemClock.uptimeMillis() >= sentUntil || Math.abs(at - sent) < 3_000L)) sent = -1L;
        return sent >= 0L ? sent : at;
    }

    private long currentDurationMs() {
        if (demoDurMs > 0L) return demoDurMs;
        return player != null ? player.length : 0L;
    }

    private int currentRowSize() {
        if (focusRow == 3) return drawerItems.size();
        List<Slot> r = rowList(focusRow);
        return r == null ? 0 : r.size();
    }

    private List<Slot> rowList(int r) {
        if (r == 0) return row0;
        if (r == 1) return row1;
        if (r == 2) return row2;
        return null;
    }

    private void syncFocusedId() {
        List<Slot> r = rowList(focusRow);
        if (r != null && !r.isEmpty()) {
            focusCol = Math.max(0, Math.min(r.size() - 1, focusCol));
            focusedId = r.get(focusCol).id;
        }
    }

    private static Slot slot(int id, int icon, String label, String value, String hint) {
        Slot s = new Slot();
        s.id = id;
        s.icon = icon;
        s.label = label != null ? label : "";
        s.value = value != null ? value : "";
        s.hint = hint != null ? hint : "";
        return s;
    }

    private static int nearestSpeed(float rate) {
        int best = 1;
        float diff = Float.MAX_VALUE;
        for (int i = 0; i < SPEEDS.length; i++) {
            float d = Math.abs(SPEEDS[i] - rate);
            if (d < diff) {
                diff = d;
                best = i;
            }
        }
        return best;
    }

    private static String fmtSpeed(float sp) {
        if (Math.abs(sp - Math.round(sp)) < 0.01f) return Math.round(sp) + "×";
        return String.format(Locale.US, "%s×", String.valueOf(sp).replaceAll("0+$", ""));
    }

    private static String fmtClockDuration(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L, m = (sec % 3600L) / 60L, s = sec % 60L;
        if (h > 0L) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private static String titleCase(String s) {
        if (TextUtils.isEmpty(s)) return "";
        if (!s.equals(s.toUpperCase(Locale.getDefault()))) return s;
        String lower = s.toLowerCase(Locale.getDefault());
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    static int blendRgbKeepAlpha(int baseArgb, int tintRgb, float amount) {
        int a = (baseArgb >>> 24) & 0xFF;
        int br = (baseArgb >>> 16) & 0xFF, bg = (baseArgb >>> 8) & 0xFF, bb = baseArgb & 0xFF;
        int tr = (tintRgb >>> 16) & 0xFF, tg = (tintRgb >>> 8) & 0xFF, tb = tintRgb & 0xFF;
        int r = Math.round(br + (tr - br) * amount);
        int g = Math.round(bg + (tg - bg) * amount);
        int b = Math.round(bb + (tb - bb) * amount);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    // ---- off-thread hardware & system readers ------------------------------------------------

    private String readPictureSummary() {
        try {
            WindowManager wm = Compat.svc(ctx, WindowManager.class);
            if (wm == null) return "";
            Display d = wm.getDefaultDisplay();
            if (d == null) return "";
            int h, hz;
            if (Build.VERSION.SDK_INT >= 23) {
                Display.Mode m = d.getMode();
                h = Math.min(m.getPhysicalWidth(), m.getPhysicalHeight());
                hz = Math.round(m.getRefreshRate());
            } else {
                android.graphics.Point pt = new android.graphics.Point();
                d.getRealSize(pt);
                h = Math.min(pt.x, pt.y);
                hz = Math.round(d.getRefreshRate());
            }
            String res = h >= 2100 ? "4K" : h >= 1400 ? "1440p" : h >= 1000 ? "1080p" : h >= 700 ? "720p" : h + "p";
            String hdr = "";
            if (Build.VERSION.SDK_INT >= 24 && d.getHdrCapabilities() != null) {
                Set<Integer> types = new HashSet<>();
                for (int t : d.getHdrCapabilities().getSupportedHdrTypes()) types.add(t);
                hdr = types.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) ? "DV"
                        : types.contains(4) ? "HDR10+"
                        : types.contains(Display.HdrCapabilities.HDR_TYPE_HDR10) ? "HDR10"
                        : types.contains(Display.HdrCapabilities.HDR_TYPE_HLG) ? "HLG" : "";
            }
            return res + " · " + hz + "Hz" + (hdr.isEmpty() ? "" : " · " + hdr);
        } catch (RuntimeException e) {
            return "";
        }
    }

    private String readSoundSummary() {
        if (Build.VERSION.SDK_INT < 23 || audio == null) return "";
        try {
            AudioDeviceInfo best = null;
            int rank = -1;
            for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType(), r;
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) r = 6;
                else if (t == 29 || t == AudioDeviceInfo.TYPE_HDMI_ARC) r = 5;
                else if (t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE) r = 4;
                else if (t == AudioDeviceInfo.TYPE_LINE_DIGITAL) r = 3;
                else if (t == AudioDeviceInfo.TYPE_HDMI) r = 2;
                else if (t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) r = 1;
                else continue;
                if (r > rank) {
                    rank = r;
                    best = d;
                }
            }
            if (best == null) return "";
            int t = best.getType();
            String where = t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ? ctx.getString(R.string.bluetooth)
                    : t == 29 ? ctx.getString(R.string.soundbar_earc)
                    : t == AudioDeviceInfo.TYPE_HDMI_ARC ? ctx.getString(R.string.soundbar_arc)
                    : t == AudioDeviceInfo.TYPE_LINE_DIGITAL ? ctx.getString(R.string.optical)
                    : t == AudioDeviceInfo.TYPE_HDMI ? "HDMI"
                    : t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ? ctx.getString(R.string.tv_speakers)
                    : ctx.getString(R.string.usb_audio);
            Set<Integer> enc = new HashSet<>();
            for (int e : best.getEncodings()) enc.add(e);
            String fmt = enc.contains(18) ? "Atmos"
                    : enc.contains(14) ? "TrueHD"
                    : enc.contains(AudioFormat.ENCODING_E_AC3) || enc.contains(AudioFormat.ENCODING_AC3) ? "Dolby"
                    : enc.contains(AudioFormat.ENCODING_DTS) ? "DTS" : "";
            return fmt.isEmpty() ? where : where + " · " + fmt;
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String readStorage() {
        try {
            return String.format(Locale.getDefault(), "%.1f GB", new StatFs(Environment.getDataDirectory().getPath()).getAvailableBytes() / 1e9);
        } catch (RuntimeException e) {
            return "";
        }
    }

    private List<InputSheet.Source> readInputs() {
        List<InputSheet.Source> out = new ArrayList<>();
        if (Compat.noTvInputs(ctx)) return out;
        try {
            TvInputManager tim = Compat.svc(ctx, TvInputManager.class);
            if (tim == null) return out;
            List<TvInputInfo> all = tim.getTvInputList();
            if (all == null) return out;
            for (TvInputInfo info : all) {
                boolean tuner = ControlCenter.builtInTuner(info);
                if (!info.isPassthroughInput() && !tuner) continue;
                int st = tim.getInputState(info.getId());
                String port = String.valueOf(info.loadLabel(ctx)).replaceAll("(?i)^hdmi\\s*(\\d)", "HDMI $1");
                CharSequence custom = Build.VERSION.SDK_INT >= 24 ? info.loadCustomLabel(ctx) : null;
                String name = custom != null && custom.length() > 0 ? String.valueOf(custom) : Cec.name(ctx, port);
                boolean live = st == TvInputManager.INPUT_STATE_CONNECTED;
                boolean standby = st == TvInputManager.INPUT_STATE_CONNECTED_STANDBY;
                String state = live ? ctx.getString(R.string.connected) : ctx.getString(R.string.off);
                int kind = InputSheet.kindOf(name, Cec.type(ctx, port), info.getType() == TvInputInfo.TYPE_HDMI, tuner);
                Intent launch = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(info.getId()));
                out.add(new InputSheet.Source(info.getId(), name, port, state, kind, live, standby, launch));
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private Object[] readNetwork() {
        ConnectivityManager cm = Compat.svc(ctx, ConnectivityManager.class);
        WifiManager wm = Compat.svc(ctx, WifiManager.class);
        boolean up = Compat.online(cm);
        boolean wifi = Compat.onWifi(cm, false);
        boolean wired = up && !wifi && Compat.onWifi(cm, true);
        String name = "";
        String detail = wired ? "Ethernet" : "";
        int rssi = 0;
        if (wifi && wm != null) {
            try {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null) {
                    String ssid = wi.getSSID();
                    if (ssid != null && !ssid.equals("<unknown ssid>")) {
                        name = ssid.replaceAll("^\"|\"$", "");
                    }
                    rssi = wi.getRssi();
                    int freq = Build.VERSION.SDK_INT >= 21 ? wi.getFrequency() : 0;
                    String band = freq >= 4900 ? "5 GHz" : freq >= 2400 ? "2.4 GHz" : "";
                    detail = band + (rssi < 0 && rssi > -127 ? (band.isEmpty() ? "" : " · ") + rssi + " dBm" : "");
                }
            } catch (RuntimeException ignored) {
            }
        }
        return new Object[]{up, wifi, wired, name, detail, rssi};
    }

    /** Whether Bluetooth is on, and what's connected now (not everything it was ever paired with). */
    private static Object[] readBluetooth() {
        List<String> names = new ArrayList<>();
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null || !a.isEnabled()) return new Object[]{false, names};
            Set<BluetoothDevice> bonded = a.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d != null && !TextUtils.isEmpty(d.getName()) && BtSheet.isConnected(d)) names.add(d.getName());
                }
            }
            return new Object[]{true, names};
        } catch (RuntimeException e) {
            return new Object[]{false, names};
        }
    }

    private String readWeatherLine() {
        try {
            Weather.Now w = Weather.visible(ctx);
            if (w == null) return "";
            return w.temp + "°";
        } catch (RuntimeException e) {
            return "";
        }
    }

    // ---- deterministic demo / test state injection for visual & automated verification -------

    void setDemoState(String app, String title, boolean playing, long posMs, long durMs,
                      long wallClockMs, String nextEpisodeName, int nextSeason, int nextNumber,
                      String skipBtnText, int vol, int maxVol, boolean isMuted,
                      int ambientColor, boolean nightGlassActive, int nightStep,
                      boolean nightSoundAvail, boolean nightSoundActive,
                      String wifiSsid, String wifiSub, Link.Now linkState,
                      String btDevice, List<InputSheet.Source> demoInputs,
                      List<MediaWatch.Note> demoNotes,
                      String picLine, String sndLine, String storeShort, String storeDetail) {
        this.demoApp = app;
        this.demoTitle = title;
        this.demoPlaying = playing;
        this.demoPosMs = posMs;
        this.demoDurMs = durMs;
        this.demoWallClockMs = wallClockMs;
        this.nextEp = nextEpisodeName != null ? new NextUp.Episode(nextSeason, nextNumber, "", nextEpisodeName) : null;
        this.skipLabel = skipBtnText;
        this.skipApp = skipBtnText != null ? "in.startv.hotstar" : null;
        this.volCur = vol;
        this.volMax = Math.max(1, maxVol);
        this.muted = isMuted;
        this.ambientTint = clampQuietTint(ambientColor);
        this.nightGlassOn = nightGlassActive;
        this.nightGlassStep = nightStep;
        this.nightGlassLabel = nightGlassActive
                ? (nightStep == 1 ? ctx.getString(R.string.night_glass_evening)
                : nightStep == 2 ? ctx.getString(R.string.night_glass_cinema)
                : ctx.getString(R.string.night_glass_late))
                : ctx.getString(R.string.night_glass_off);
        this.nightGlassSub = nightGlassActive ? (nightStep == 1 ? "4600 K" : nightStep == 2 ? "3650 K" : "2890 K") : ctx.getString(R.string.night_glass_off);
        this.nightSoundSupported = nightSoundAvail;
        this.nightSoundOn = nightSoundActive;
        this.wifiUp = linkState == null || (linkState.is != Link.NONE && linkState.is != Link.OFFLINE);
        this.wifiWired = false;
        this.wifiName = wifiSsid != null ? wifiSsid : "";
        this.wifiDetail = wifiSub != null ? wifiSub : "";
        this.linkNow = linkState;
        this.btOn = btDevice != null && !btDevice.isEmpty();
        this.btDevices.clear();
        if (btOn) this.btDevices.add(btDevice);
        this.inputs.clear();
        if (demoInputs != null) this.inputs.addAll(demoInputs);
        this.notes.clear();
        if (demoNotes != null) this.notes.addAll(demoNotes);
        this.pictureSummary = picLine != null ? picLine : "";
        this.soundSummary = sndLine != null ? sndLine : "";
        this.storageSummary = storeShort != null ? storeShort : "";
        this.open = true;
        rebuildLayout();
        if (drawer != DRAWER_NONE) rebuildDrawerItems();
        focusDefault();
        snapFocusPill();
        relight();
    }

    /** Exact measured WCAG contrast ratio between two opaque RGB colours (for automated verification). */
    static double contrastRatio(int fgRgb, int bgRgb) {
        double l1 = relativeLuminance(fgRgb);
        double l2 = relativeLuminance(bgRgb);
        double hi = Math.max(l1, l2), lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** Composites a translucent ARGB foreground over an opaque RGB background. */
    static int compositeOver(int fgArgb, int bgRgb) {
        float a = ((fgArgb >>> 24) & 0xFF) / 255f;
        int r = Math.round(((fgArgb >>> 16) & 0xFF) * a + ((bgRgb >>> 16) & 0xFF) * (1f - a));
        int g = Math.round(((fgArgb >>> 8) & 0xFF) * a + ((bgRgb >>> 8) & 0xFF) * (1f - a));
        int b = Math.round((fgArgb & 0xFF) * a + (bgRgb & 0xFF) * (1f - a));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static double relativeLuminance(int rgb) {
        double r = linearize(((rgb >>> 16) & 0xFF) / 255.0);
        double g = linearize(((rgb >>> 8) & 0xFF) / 255.0);
        double b = linearize((rgb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    int effectiveTopGlassArgb() {
        return nightGlassOn ? GLASS_WARM_TOP : blendRgbKeepAlpha(GLASS_TOP_BASE, ambientTint, 0.14f);
    }

    int effectiveFocusPillRgb() {
        if (!nightGlassOn) return PILL_COOL;
        return glassUnder && nightGlassStep > 1 ? blendRgbKeepAlpha(PILL_WARM, 0xFF000000, nightGlassStep == 2 ? 0.10f : 0.22f) : PILL_WARM;
    }
}

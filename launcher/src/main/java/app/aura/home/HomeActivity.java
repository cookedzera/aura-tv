package app.aura.home;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Aura home: a floating glass sidebar, a status pill, three glass widgets (the sky outside, what
 * you'll probably watch next, your day) over every app in a tvOS-style grid. A coloured light
 * follows focus. Leave it alone and the photograph sharpens; leave it longer and it becomes a
 * title card.
 */
public class HomeActivity extends Activity implements Backdrop.Listener, ControlCenter.Host {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long RACK_MS = 12_000, PHOTO_MS = 45_000;
    /** Metrics in dp, for the TV's 960 x 540 dp screen. */
    private static final int GAP = 19;
    /** LOW's shared baked shadow under the focused tile. */
    private FocusLayer focusLayer;
    /** The app grid: columns, then the tile and row measures that follow from them (see {@link #sizeGrid}). */
    private int COLS = 5, TILE_W = 148, TILE_H = 84, ROW_H = 122;
    private static final int PAGE_X = 104, WIDGET_Y = 88, WIDGET_H = 146, GRID_Y = 310, FOCUS_LINE = 210;
    /** Each widget's natural width; the ones you keep share the row in these proportions. */
    private static final int[] WIDGET_W = {240, 460, 200, 230};
    private static final int WIDGET_ROW = 816, WIDGET_GAP = 18;
    static final String[] WIDGET_IDS = {"sky", "stack", "today", "hub"};
    static final int[] WIDGET_NAMES = {R.string.widget_sky, R.string.smart_stack, R.string.today, R.string.widget_hub};
    private static final int SIDE = 0, WIDGETS = 1, GRID = 2, SHELF = 3, TOP = 4, TABS = 5;
    private static final int SIDE_GLOW = 0xFF9FB2D6, DAY_GLOW = 0xFF7FB2FF;
    /** The lengths of Spring.row() and Spring.smooth() (ms): a move whose distance floor (Ui.scrollFloorMs) is longer gets a slower spring. */
    private static final long ROW_MS = 350, SMOOTH_MS = 450;
    /** How far Spring.row() trails a target moving at a steady speed (2ζ/ω, in ms of that travel). */
    private static final float ROW_TRAIL_MS = 95f;
    private static List<AppRepo.App> cache;
    /** False until the first launch of this process has shown the boot screen. */
    private static boolean warm;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Compat.background("home", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    /** Recent apps read on their own thread: never queued behind the widgets' work or an app being stopped. */
    private final ExecutorService recentWorker = Compat.pool("recents", 1);
    /** Top Shelf's cards, found as focus settles on an app: never queued behind the rest of home's work. */
    private final ExecutorService shelfWorker = Compat.background("shelf", android.os.Process.THREAD_PRIORITY_DEFAULT);
    /** The tiles' pictures, painted one at a time, nearest first: just below the screen's priority, as the logos are. */
    private final ExecutorService tilePainter = Compat.background("tiles", android.os.Process.THREAD_PRIORITY_DEFAULT + 4);
    /** Weather & IP geolocation runs off its own thread so slow networks never stall habits or widgets. */
    private final ExecutorService weatherWorker = Compat.pool("weather", 1);
    private final java.util.concurrent.atomic.AtomicInteger widgetGen = new java.util.concurrent.atomic.AtomicInteger();
    private final int[] loc = new int[2];

    private SharedPreferences prefs;
    private FrameLayout root, home, page;
    private Backdrop backdrop;
    private Bloom bloom;
    private Scrim scrim;
    private Splash splash;
    private GlassFrame sidebar, status, hud;
    private boolean batchMode;
    private final java.util.LinkedHashSet<String> batchSelected = new java.util.LinkedHashSet<>();
    private BatchBar homeBatchBar;
    private volatile List<Continue.Item> cachedContinue = Collections.emptyList();
    private volatile List<Picks.Pick> cachedWatchMine = Collections.emptyList();
    private volatile List<String[]> cachedInputs = Collections.emptyList();
    private final Bedtime.Listener bedtimeListener = new Bedtime.Listener() {
        @Override
        public void onWarnFiveMinutes() {
            if (isDestroyed()) return;
            hud(R.drawable.ic_moon, getString(R.string.bedtime_warn_5m));
        }

        @Override
        public void onSwitchedProfile(String profileId) {
            if (isDestroyed()) return;
            applySetting("profile");
            if (Profiles.kids(HomeActivity.this)) {
                hud(R.drawable.ic_person, getString(R.string.bedtime_switched_kids));
            }
        }
    };
    private View stickyTopScrim, bottomFeather;
    private FrameLayout homeTabBar;
    private TextView stProfile;
    private GradientDrawable stProfileBg;
    private View stProfileRule;
    private Widget skyW, fyW, tdW, hubW;
    private final Cell[] inlineWidgets = new Cell[4];
    private final Cell[] dailyWidgets = new Cell[HomeArrangement.DAILY_TAG.length];
    private String btDeviceName = "";
    private int btDeviceBattery = -1;
    private long btPolledAt;
    private boolean compactHeader;
    private HomeArrangement.Undo layoutUndo;
    private Cell swapFrom;
    private boolean stackReady;
    private boolean todayReady, todayKnown;
    private int sunProgress = -1;
    private int profileGeneration;
    /** The tvOS style: apps alone on a frosted dock low on the screen; the sidebar hidden, or sliding in when wanted. */
    private boolean dock, sideHidden, sideIn = true;
    private boolean lightHomeGlass;
    private DockGlass dockGlass;
    private View tvosHint;
    private boolean dockHintShown;
    private final Runnable hideDockHint = () -> fadeDockHint(false);
    private final Runnable dockHintGone = () -> tvosHint.setVisibility(View.GONE);
    /** The hint is on its way out: focus moving on meanwhile doesn't start its fade again. */
    private boolean dockHintLeaving;
    private final Runnable showDockHint = this::showDockHint;
    private boolean topIn = true;
    /** Find, All Apps, Settings and Control Center, round buttons top right beside the clock, in the tvOS style. */
    private Pad topCc, topFind, topApps, topSettings;
    /** The round buttons top right in the tvOS style, left to right: Find, All Apps, Settings, Control Center. */
    private final List<Pad> tops = new ArrayList<>();
    private WeatherSheet weatherSheet;
    /** The News widget: its stories, and the page it opens. */
    private NewsDesk headlines;
    private NewsSheet newsSheet;
    private WatchScreen watch;
    /** Who's watching: the remote's profile button, and Settings' Profile row. */
    private ProfilePicker who;
    private View beforeWho;
    private ImageView skyWx;
    private TextView skyTemp;
    private SkyArc skyArc;
    private Meter memory;
    private LinearLayout greeting;
    private Story story;
    private TextView hello, dateLine, stTime, hudText;
    private TextView skyKicker, skyTitle, skyRise, skySet, tdValue, tdSub, tdMem, tdData;
    private LinearLayout tdDataRow;
    private ImageView stWifi, stBt, stVpn, stWx, hudIcon;
    private TextView stTemp;
    private SmartStack stack;
    private ControlCenter cc;

    private final List<Pad> side = new ArrayList<>();
    /** The widgets on show, left to right; {@code allWidgets} keeps them in their natural order. */
    private final List<Widget> widgets = new ArrayList<>();
    private final Widget[] allWidgets = new Widget[4];
    private final float[] widgetX = new float[5], widgetW = new float[5];
    private boolean auroraTiles;
    private final List<Cell> cells = new ArrayList<>();
    private final int[] widgetGlow = {0xFFFFC98A, 0xFF8AA0C0, DAY_GLOW, 0xFFFFC98A};
    private List<AppRepo.App> apps = new ArrayList<>();
    private final Map<String, AppRepo.App> appsByPkg = new HashMap<>();
    private List<AppRepo.App> appsIndexed;
    private int appsIndexedSize = -1;
    private TextView tdKicker;
    private int zone = GRID, contentZone = GRID, sideAt, widgetAt, gridAt, lastCol = -1, lastHour = -1;
    private float scrollTarget;
    private ValueAnimator wiggle;
    private boolean ccOpen, racked, photo, introPending, editing, held, dashboard = true, greetingShown = true;
    private volatile boolean resumed;
    private boolean wallReady, appsReady, splashFinishing, revealQueued, openAppsWhenReady;
    /** An app changed while home was behind another (light mode): the list is read again on return. */
    private boolean appsDirty;
    /** The stack's cards on show since home was last opened, for {@link Taste}. */
    private final Set<String> shownThisVisit = new HashSet<>();
    /** A start's milestones, for the problem report: when Aura began, its apps and its photograph were ready. */
    private long createdAt, appsAt, wallAt, appsLoadMs;
    /** The last key pressed, and when home was first on show (the boot screen gone). */
    private long keyAt, homeAt;
    /** The last key pressed, for what waits outside home for the remote to rest: Warm (on its own thread), Trouble. */
    static volatile long lastKeyAt;
    private int appsCount;
    private long splashAt, lastStep;
    /** A held key's last repeat (uptime), and how far ahead of focus its row aims meanwhile (columns). */
    private long lastRepeat;
    private float holdLead;
    private View beforeCc;
    private int swallowUp = -1, heldConfirm = KeyEvent.KEYCODE_DPAD_CENTER;
    /** Live Inputs: HDMI sources that are switched on right now, as {id, label}. */
    private final List<String[]> live = new ArrayList<>();
    private TvInputManager tim;
    private final TvInputManager.TvInputCallback inputWatch = new TvInputManager.TvInputCallback() {
        @Override
        public void onInputStateChanged(String inputId, int state) {
            refreshLive(true);
        }

        @Override
        public void onInputAdded(String inputId) {
            refreshLive(false);
        }

        @Override
        public void onInputRemoved(String inputId) {
            refreshLive(false);
        }
    };

    private final Runnable rack = () -> setRacked(true);
    private final Runnable goPhoto = () -> {
        if (Prefs.saverEnabled(this)) setPhoto(true, true);
    };
    private final Runnable hideHud = this::hideHud;
    private final Runnable warmCc = new Runnable() {
        @Override
        public void run() {
            if (!resumed || ccOpen || isDestroyed()) return;
            long now = SystemClock.uptimeMillis();
            if (splash != null || now - keyAt < 2500 || now - homeAt < 1500) {
                handler.postDelayed(this, 1500);
                return;
            }
            if (held || overlayOpen() || photo || quietScreen) return;
            // A freshly booted TV can be slow to answer service queries for several
            // seconds. Prepare the controls separately, so Menu needn't build them
            // during that interval. Actual readings can wait until boot settles.
            ControlCenter board = controlCenter();
            if (Compat.justBooted() && now - homeAt < 8000) {
                handler.postDelayed(this, 8000 - (now - homeAt));
            } else board.refresh();
        }
    };
    /** Only full-screen surfaces can stop drawing Home. Horizon leaves it visible and still. */
    private final Runnable hideHome = this::hideHomeViews;

    private void hideHomeViews() {
        if (settings.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
    }

    private boolean tvosCinema() {
        return dock && !"classic".equals(Prefs.tvosWallMode(this));
    }

    private boolean hideBloom() {
        return Ui.light || tvosCinema();
    }

    private void syncBloomVisibility() {
        if (bloom != null) bloom.setVisibility(hideBloom() ? View.GONE : View.VISIBLE);
    }

    private View[] behindCc() {
        // Light mode and tvOS cinema modes keep bloom gone: a panel closing mustn't bring it back.
        // tvosAerial is intentionally excluded: hiding its SurfaceView destroys the Surface/MediaPlayer
        // and causes a black punch-hole + 0:00 re-buffer when overlays close (it is paused instead, or
        // released outright for full-screen modes in syncTvosAerial()).
        if (hideBloom()) {
            return new View[]{home, backdrop, scrim};
        }
        return new View[]{home, backdrop, bloom, scrim};
    }
    /** Sheens across the tile in focus since it took focus: two at most, so a home left alone stops drawing them. */
    private int glints;
    private final Runnable glintTick = new Runnable() {
        @Override
        public void run() {
            View f = getWindow().getCurrentFocus();
            // not on the switcher's cards: a sheen across one that size repaints most of the screen for a second
            if (glints < 2 && !held && !photo && !ccOpen && !editing && !Backdrop.calm && !switcher.isOpen() && f instanceof Card) {
                ((Card) f).glint();
                glints++;
            }
            if (resumed && !Backdrop.calm && glints < 2) handler.postDelayed(this, 6500);
        }
    };
    private final BroadcastReceiver clockReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String act = i != null ? i.getAction() : null;
            if (Intent.ACTION_TIMEZONE_CHANGED.equals(act)) {
                Sun.timeZoneChanged();
                clockFmt = null;
            }
            if (Intent.ACTION_TIME_CHANGED.equals(act) || Intent.ACTION_TIMEZONE_CHANGED.equals(act)) {
                final Context app = c.getApplicationContext();
                worker.execute(() -> Bedtime.reschedule(app));
            }
            tick();
        }
    };
    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Power.onScreenOff(HomeActivity.this);
            if (quietScreen) wakeQuietScreen();
            if (saverPreview != null) closeSaverPreview();
            photoMusic(false);
            releaseTvosAerial();
            closeOverlays();
            if (ccOpen) closeCc(false);
            if (settings != null && settings.isOpen()) closeSettings();
            if (switcher != null && switcher.isOpen()) closeSwitcher();
        }
    };
    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Vpn.forget();
            HomeKeys.packagesChanged();
            // on a small TV an app updating itself behind a video (the store does it in the
            // evening) no longer rebuilds the whole app list under the video: it waits for home
            handler.removeCallbacks(packageRefresh);
            if (Perf.light(c) && !resumed) appsDirty = true;
            else handler.postDelayed(packageRefresh, 300);
            // an app installed or updated: asked for its home-screen rows, as Google TV's home would
            String act = i.getAction();
            String pkg = i.getData() != null ? i.getData().getSchemeSpecificPart() : null;
            if (pkg != null && (Intent.ACTION_PACKAGE_ADDED.equals(act) || Intent.ACTION_PACKAGE_REPLACED.equals(act))) {
                final Context app = getApplicationContext();
                worker.execute(() -> Continue.askToPublish(app, pkg));
            }
        }
    };

    // ---- lifecycle ---------------------------------------------------------------------------

    /** The TV's language when home was built: Aura keeps itself through most changes, but not this one. */
    private Locale builtIn;

    @SuppressWarnings("deprecation")
    private static Locale configLocale(android.content.res.Configuration c) {
        if (c == null) return null;
        if (Build.VERSION.SDK_INT >= 24) {
            android.os.LocaleList list = c.getLocales();
            if (list != null && !list.isEmpty()) return list.get(0);
        }
        return c.locale;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        // the one change that can't be handled in place: Aura's own density no longer fits this screen
        if (Ui.fitDpi(getApplicationContext()) != fitted) {
            recreate();
            return;
        }
        Ui.init(this);
        wxIcon = skyIcon = 0;
        // the TV's language changed: home is built again, every word in the new one (and laid
        // out the new way round). Size and density are handled in place, as the manifest asks:
        // rebuilding home for those threw away every card and painted them all again
        Locale now = configLocale(c);
        if (builtIn != null && now != null && !builtIn.equals(now)) recreate();
    }

    @Override
    protected void attachBaseContext(Context base) {
        fitted = Ui.fitDpi(base);
        super.attachBaseContext(Ui.fit(base));
    }

    private int fitted;

    /** The single live HomeActivity instance in this process, to prevent Android 10+ duplicate Home tasks. */
    private static java.lang.ref.WeakReference<HomeActivity> liveHome;
    private boolean forwarded;

    private static boolean isHomeIntent(Intent i) {
        if (i == null || !Intent.ACTION_MAIN.equals(i.getAction())) return false;
        return i.hasCategory(Intent.CATEGORY_HOME)
                || i.hasCategory("android.intent.category.COMMON_HOME")
                || i.hasCategory("com.heytap.tv.launcher.category.MODERN_HOME")
                || i.hasCategory(HomeRole.FIRE_HOME);
    }

    @Override
    protected void onCreate(Bundle state) {
        createdAt = SystemClock.uptimeMillis();
        android.content.res.Configuration cfg = getResources().getConfiguration();
        builtIn = configLocale(cfg);
        super.onCreate(state);
        HomeActivity prev = liveHome != null ? liveHome.get() : null;
        if (prev != null && prev != this && !prev.isFinishing() && !prev.isDestroyed()) {
            Intent in = getIntent();
            if (!isHomeIntent(in) && !fromSaverSettings(in) && HomeRole.held(this)) {
                Intent fwd = intentFor(this);
                if (in != null && in.getExtras() != null) fwd.putExtras(in.getExtras());
                forwarded = true;
                try {
                    startActivity(fwd);
                } catch (RuntimeException ignored) {
                }
                finish();
                return;
            }
            prev.finish();
        }
        liveHome = new java.lang.ref.WeakReference<>(this);
        if (Build.VERSION.SDK_INT >= 29) registerActivityLifecycleCallbacks(beforeStop);
        // crashing again and again: back quieter, or Home handed back to the TV's own home screen
        Safety.watch(this);
        Safety.tidy(this);
        Prefs.keepWidgetsOnUpgrade(this);
        final String safe = Safety.check(this);
        Ui.light = Perf.light(this);
        Ui.init(this);
        prefs = Prefs.of(this);
        Card.parallax = !Ui.light && !Ui.reduceMotion && Prefs.on(this, Prefs.PARALLAX);
        Backdrop.calm = Ui.light || Ui.reduceMotion;
        // the TV's own city, if known, before anything asks the sun where it is
        Weather.placeSun(this);
        tim = Compat.noTvInputs(this) ? null : Compat.svc(this, TvInputManager.class);
        buildUi();
        NightGlass.attachWindow(root);
        AuraLink.uiBridge = companionBridge;
        setContentView(root);
        Compat.keyboardForText(getWindow(), root);
        applyLightViews();
        if (safe != null) {
            handler.postDelayed(() -> {
                // "Home opens the TV's own home screen" only once the commands really ran
                if (safe.equals("home") && !Boolean.TRUE.equals(Safety.handedBack)) return;
                hud(R.drawable.ic_info, safe.equals("safe")
                        ? getString(R.string.aura_kept_stopping_so_some) : getString(R.string.aura_kept_stopping_home_opens));
            }, 6000);
        }
        getWindow().setBackgroundDrawable(null);
        occlude();
        // same-PID recreation (e.g. a system config change): snap straight back without replaying the cold-boot intro
        introPending = state == null && !warm;
        backdrop.setIntro(introPending);
        if (!warm) {
            // Cover startup until the first app layout. Photos can arrive independently.
            warm = true;
            splash = new Splash(this);
            // long after the TV started, this is Aura back after Android closed it for memory
            // (common on 1 to 1.5 GB TVs while an app plays): home as soon as it's ready
            splash.quick = !Compat.justBooted();
            root.addView(splash, match());
            NightGlass.raise(root);
            splashAt = SystemClock.uptimeMillis();
            hideForIntro();
            // the longest it may hold, should the photograph or the apps be slow to come (a busy boot)
            handler.postDelayed(this::finishSplash, 5000);
        } else if (introPending) {
            playIntro();
        } else {
            backdrop.setDefocus(homeDefocus(), 0);
        }
        // Let the main thread construct the window before disk reads compete
        // for its CPU on two-core TVs. Cached artwork is validated after reveal.
        reloadApps();
        restoreFocus(state);
        if (cache != null) {
            apps = cache;
            rebuildAppsIndex();
            populate();
        }
        Intent launch = getIntent();
        if (splash == null && launch != null && (launch.hasExtra("aura_settings")
                || fromSaverSettings(launch) || launch.getBooleanExtra("aura_photo", false)
                || launch.getBooleanExtra("aura_saver", false)
                || launch.hasExtra("aura_switcher") || launch.hasExtra("aura_recents"))) {
            handler.post(() -> {
                if (!isDestroyed()) onNewIntent(launch);
            });
        }
        // a fresh Picture of the Day every day, and Android's own record of how Aura's last runs ended
        // (Android 11+, for Problem reports): neither is waited for, so never ahead of the widgets
        handler.postDelayed(() -> {
            if (isDestroyed()) return;
            worker.execute(() -> Daily.schedule(getApplicationContext()));
            worker.execute(() -> Trouble.exits(getApplicationContext()));
        }, 12_000);
        // Pre-warm Apple Aerials list & MediaCodecList HEVC probe off-thread only when an Aerial mode is active.
        handler.postDelayed(() -> {
            if (!isDestroyed() && (Prefs.tvosLiveAerial(this)
                    || Prefs.aerialSaver(this, Prefs.saver(this))
                    || Prefs.on(this, Prefs.SCENES))) {
                worker.execute(() -> Aerials.warm(getApplicationContext()));
            }
        }, 3000);
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        registerReceiver(packageReceiver, pf);
        registerReceiver(screenOffReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        Previews.listener = shotTaken;
        Ambient.makeRoom = makeRoom;
        Ambient.homeComing = homeComing;
        Bedtime.listener = bedtimeListener;
        worker.execute(() -> Bedtime.reschedule(getApplicationContext()));
    }

    /**
     * The screensaver is starting on a small TV: the home screen, out of sight, lets go of its
     * photographs and kept pictures, so the screensaver's have room. They come back on return.
     */
    private final Runnable makeRoom = () -> runOnUiThread(this::onMakeRoom);

    private void onMakeRoom() {
        // only ever run by the screensaver as it starts, so home is out of sight whatever Android
        // says: on older Android the screensaver is a window over home, and word of the lost focus
        // often arrives after this does (the guard on it skipped exactly the small TVs it was for)
        if (isDestroyed()) return;
        photoMusic(false);
        releaseTvosAerial();
        if (photo) setPhoto(false);
        if (saverPreview != null) closeSaverPreview();
        backdrop.stop();
        backdrop.trim(android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE);
        roomMade = true;
        Previews.trim();
        dropExtras();
        Continue.trim();
    }

    /** The photographs were let go for the screensaver: they come back with home. */
    private boolean roomMade;

    /** Aura's screensaver is what covers home now, not an app. */
    private boolean underSaver() {
        return Ambient.showing || roomMade;
    }

    /** The screensaver is ending: the photograph starts loading now, so home isn't dark when it's back. */
    private final Runnable homeComing = () -> runOnUiThread(this::onHomeComing);

    /** Ensures home's backdrop is running whenever home is resumed and not covered by an overlay or live video. */
    private void syncBackdrop() {
        if (isDestroyed() || !resumed || backdrop == null) return;
        boolean swBusy = switcher != null && (switcher.isOpen() || switcher.isClosing() || switcher.isLaunching());
        boolean covered = allApps.isOpen() || watchOpen() || quietScreen || saverPreview != null
                || swBusy || scene != null || (tvosAerial != null && tvosAerial.showing())
                || ccOpen || (settings != null && settings.isOpen())
                || (Perf.light(this) && findPanel != null && findPanel.isOpen());
        if (!covered) backdrop.start();
    }

    private void onHomeComing() {
        if (isDestroyed() || !roomMade || !started || allApps.isOpen() || quietScreen || saverPreview != null) return;
        roomMade = false;
        if (!ccOpen && (settings == null || !settings.isOpen())) backdrop.start();
        syncTvosAerial();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        HomeKeys.onHomeFocusChanged(focus);
        if (focus) {
            handler.removeCallbacks(focusCheck);
            if (focusAsks > 0) {
                Trouble.note("FOCUS", "home was on screen without the remote; it answered again once asked");
                focusAsks = 0;
            }
        }
        // back from a screensaver that only covered home (older Android): no onStart to restart it
        if (focus && roomMade && resumed) {
            roomMade = false;
            syncBackdrop();
        }
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        // home's frames, for Problem reports: a draw listener added before the window is up can be lost
        Trouble.watchFrames(getWindow());
    }

    /** A picture of an app just taken (on the capture thread): an open switcher shows it at once. */
    private final Previews.Listener shotTaken = (pkg, shot) -> runOnUiThread(() -> shotArrived(pkg, shot));

    private final AuraLink.UiBridge companionBridge = new AuraLink.UiBridge() {
        @Override
        public boolean dispatchKey(int keyCode, boolean longPress) {
            if (!resumed || isDestroyed()) return false;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                long now = SystemClock.uptimeMillis();
                if (longPress) {
                    HomeActivity.this.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                    HomeActivity.this.dispatchKeyEvent(new KeyEvent(now, now + 10, KeyEvent.ACTION_DOWN, keyCode, 1, 0, -1, 0, KeyEvent.FLAG_LONG_PRESS));
                    HomeActivity.this.dispatchKeyEvent(new KeyEvent(now, now + 20, KeyEvent.ACTION_UP, keyCode, 0));
                } else {
                    HomeActivity.this.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                    HomeActivity.this.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                }
            });
            return true;
        }

        @Override
        public boolean typeIntoField(String text) {
            if (!resumed || isDestroyed()) return false;
            final boolean[] ok = {false};
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            runOnUiThread(() -> {
                try {
                    if (isDestroyed()) return;
                    View f = getCurrentFocus();
                    if (f instanceof android.widget.EditText) {
                        android.widget.EditText et = (android.widget.EditText) f;
                        et.setText(text);
                        et.setSelection(et.getText().length());
                        ok[0] = true;
                    }
                } finally {
                    latch.countDown();
                }
            });
            try {
                latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
            }
            return ok[0];
        }

        @Override
        public void onProfileSwitched() {
            if (!isDestroyed()) applySetting("profile");
        }

        @Override
        public void onWatchlistChanged() {
            if (!isDestroyed() && watch != null) {
                TopShelf.clearCache();
            }
        }
    };

    private void shotArrived(String pkg, android.graphics.Bitmap shot) {
        if (isDestroyed() || !switcher.isOpen() || !pkg.equals(switcherOver)) return;
        Tiles.Painter face = Previews.painter(shot);
        faces.put(pkg, face);
        switcher.face(pkg, SystemClock.uptimeMillis());
        switcher.repaint(pkg, face);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (forwarded) return;
        handler.removeCallbacks(bgShed);
        handler.removeCallbacks(collect);
        roomMade = false;
        shedDone = false;
        // what was let go behind the app comes back behind the screen: Top Shelf's cards and the
        // tiles on screen at once, the rows and columns past them once the remote rests
        started = true;
        speedWatch = watchSpeed();
        filledAt = SystemClock.uptimeMillis();
        paintNext();
        watchVpn(true);
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(clockReceiver, f);
        tick();
        if (tim != null) {
            try {
                tim.registerCallback(inputWatch, handler);
            } catch (RuntimeException e) {
                if (!Compat.noTvInputs(this)) Trouble.caught("TV inputs", e);
            }
            refreshLive(false);
        }
    }

    private static boolean fromSaverSettings(Intent i) {
        return i != null && i.getComponent() != null && i.getComponent().getClassName().endsWith(".SaverSettings");
    }

    private void openSaverSettings() {
        if (isDestroyed() || welcome != null) return;
        if (saverPreview != null) closeSaverPreview();
        if (switcher.isOpen()) closeSwitcher();
        if (ccOpen) closeCc(false);
        closeOverlays();
        // a kids' profile is asked for the parents' PIN first, as any way into Settings is; opened
        // straight on "screensaver" so Back exits cleanly back to Android's Dream settings
        guarded(() -> openSettingsNow("screensaver"));
    }

    /**
     * The home screen, to bring forward with something to show (put in its extras). Where Aura is
     * the TV's home app it's asked for as Home itself: named directly, Android 10 and later doesn't
     * count it as the home screen and builds a whole second copy in a task of its own, and those
     * piled up, a hundred and more after a day of the switcher and Control Center over apps, holding
     * memory a 1.5 GB TV can't spare. Where another launcher keeps Home, it's named directly, which
     * brings back the one copy there is.
     */
    static Intent intentFor(Context c) {
        Intent i = HomeRole.held(c)
                ? new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(c.getPackageName())
                : new Intent(c, HomeActivity.class);
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** Android's answer to "Make Aura your home". */
    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == WifiApproval.REQUEST) {
            if (cc != null) cc.wifiResult(result, data);
            return;
        }
        if (request == SelfLink.REQUEST) {
            boolean yes = result == RESULT_OK;
            if (welcome != null) welcome.selfLinkAnswered(yes);
            else if (settings != null) settings.selfLinkAnswered(yes);
            return;
        }
        if (request != HomeRole.REQUEST) return;
        if (HomeRole.held(this)) {
            hud(R.drawable.ic_check, getString(R.string.home_now_opens_aura));
        } else if (result == RESULT_OK) {
            // Android said yes, yet Home still opens another launcher: the Home button service takes it
            // from here. Noted first, or make() would ask again, get another yes, and go round forever.
            HomeRole.choiceIgnored(this);
            if (!Compat.granted(this, android.Manifest.permission.WRITE_SECURE_SETTINGS) && !(HomeKeys.on(this) && HomeKeys.live)) {
                // Aura can't switch its Home button on by itself yet: the welcome's ways to hand Home
                // over (on this TV, from a computer, by hand), rather than a hint and Android's settings
                openWelcome(4);
            } else {
                String m = HomeRole.make(this);
                if (m != null) hud(R.drawable.ic_info, m);
            }
        } else {
            homeHint(getString(R.string.press_home_on_the_remote));
        }
        if (settings.isOpen()) settings.refresh();
    }

    void homeHint(String text) {
        hud(R.drawable.ic_info, text);
    }

    private final Runnable homeCheck = this::checkHome;

    /** How often home has asked again for focus since it last came up, and whether its window is stepped out of focus right now. */
    private int focusAsks;
    private boolean focusStepped;
    private final Runnable focusBack = () -> {
        if (!focusStepped) return;
        focusStepped = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
    };

    /**
     * From Android 11 a window is told it has focus by a message queued with the remote's keys, and
     * Android empties that queue whenever an accessibility service changes its key filter. Lost, the
     * message never comes again: home stays on screen and drops every press. So home in front
     * without focus steps its window out of focus for a moment and back, and Android sends it again.
     */
    private final Runnable focusCheck = new Runnable() {
        @Override
        public void run() {
            if (!resumed || isFinishing()) return;
            if (hasWindowFocus()) {
                if (focusAsks > 0) Trouble.note("FOCUS", "home was on screen without the remote; it answered again once asked");
                focusAsks = 0;
                return;
            }
            // twice at most: a system panel over home has the focus by right, and keeps it
            if (focusAsks >= 2) return;
            focusAsks++;
            focusStepped = true;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            // a frame apart, or Android sees no change and sends nothing
            handler.postDelayed(focusBack, 50);
            handler.postDelayed(this, 1000);
        }
    };

    private void checkFocusSoon(long delay) {
        handler.removeCallbacks(focusCheck);
        focusAsks = 0;
        handler.postDelayed(focusCheck, delay);
    }

    /** Back from Android's Accessibility page: whether the Home button service came on there. */
    private void checkHome() {
        if (!HomeRole.waiting || !resumed) return;
        HomeRole.waiting = false;
        if (HomeKeys.live) hud(R.drawable.ic_check, getString(R.string.home_now_opens_aura));
        else hud(R.drawable.ic_info, getString(R.string.auras_home_button_is_still));
        if (settings.isOpen()) settings.refresh();
    }

    /** The app list read again on return (see appsDirty) at home's first idle moment, never in the way of resuming. */
    private final android.os.MessageQueue.IdleHandler reloadWhenIdle = () -> {
        if (resumed && appsDirty) {
            appsDirty = false;
            reloadApps();
        }
        return false;
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (forwarded) return;
        resumed = true;
        inFront = true;
        flushGridChanges();
        handler.removeCallbacks(bgShed);
        HomeKeys.onHomeResumed(true);
        // still stepped back for an app that never hid home (one drawn over it, or one that didn't come)
        comeForward(true);
        // home is up: the cover over a slow Home on older Fire TVs goes (see HomeCover)
        HomeCover.hide(true);
        // ensure home layers aren't left invisible if a full-screen overlay was cancelled mid-flight
        if (!ccOpen && !overlayOpen() && (switcher == null || !switcher.isClosing())) {
            for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        }
        // while home is on show, a freeze is caught in the act (see Problem reports)
        Trouble.watchMain(true);
        if (Ui.light != Perf.light(this)) {
            applyLight();
            invalidateGlass(root);
        }
        // the profile button's listener, once setup has allowed it (it costs nothing when already on)
        Renderer.standby(false);
        ProfileButton.start(this);
        MediaWatch.ensureWatching(this);
        MediaWatch.onChange = listen;
        updateListening();
        StayClosed.soon(this);
        // a sleep timer that couldn't switch the TV off left the sound faded: it comes back now
        Power.recover(this);
        // an app's "Install?" from Android that couldn't come up while Aura was behind another app
        Updater.confirmPending(this);
        // back from switching the Home button service on in Android's settings
        if (HomeRole.waiting) handler.postDelayed(homeCheck, 800);
        if (welcome != null) welcome.resumeSetup();
        // the photograph moves only while home is in front (it stops in onPause), and not under All Apps;
        // returning from an app, defer by one frame so RenderThread finishes resuming its surface first
        boolean switcherBusy = switcher != null && (switcher.isOpen() || switcher.isClosing() || switcher.isLaunching());
        boolean covered = allApps.isOpen() || watchOpen() || quietScreen || saverPreview != null || switcherBusy || ccOpen || (settings != null && settings.isOpen());
        if (!covered) {
            if (leftApp && root != null) {
                root.postOnAnimation(() -> {
                    boolean swBusy = switcher != null && (switcher.isOpen() || switcher.isClosing() || switcher.isLaunching());
                    if (resumed && !allApps.isOpen() && !watchOpen() && !quietScreen && saverPreview == null
                            && !swBusy && !ccOpen && (settings == null || !settings.isOpen())) {
                        backdrop.start();
                        syncTvosAerial();
                    }
                });
            } else {
                backdrop.start();
                syncTvosAerial();
            }
        }
        if (watchOpen()) watch.refreshHeroIfNeeded();
        String safeSaverMsg = Prefs.device(this).getString("saver_safe_msg", null);
        if (safeSaverMsg != null) {
            Prefs.device(this).edit().remove("saver_safe_msg").apply();
            hud(R.drawable.ic_info, getString("off".equals(safeSaverMsg) || "disabled".equals(safeSaverMsg)
                    ? R.string.saver_disabled_safe : R.string.saver_safe_fallback));
        }
        // home resumes while the app it replaces is still pausing (resumeWhilePausing): the list waits for a quiet moment
        if (appsDirty) Looper.myQueue().addIdleHandler(reloadWhenIdle);
        wake();
        // back from an app: what apps put in the TV's listings is read afresh, so "jump back in" knows
        // what you just watched. On a small TV the widgets look a moment later: the app just left
        // is still letting go of its memory then, and home's first frames are worth more than a
        // card a second sooner
        handler.removeCallbacks(afterApp);
        if (leftApp) {
            TopShelf.clearCache();
            Continue.clearCache();
        }
        if (leftApp && (Perf.light(this) || Perf.tightRam(this))) handler.postDelayed(afterApp, 1200);
        else if (appsReady && awayAt > 0) refreshWidgets(true);
        // On initial launch populate() already refreshes the widgets with the app list.
        leftApp = false;
        refreshStatus();
        refreshDaily(HomeArrangement.DAILY_DATE);
        pollBluetooth();
        checkNews();
        handler.removeCallbacks(glintTick);
        glints = 0;
        if (!Backdrop.calm) handler.postDelayed(glintTick, 4000);
        if (ccOpen) cc.refresh();
        else if (switcherBusy) {
            // Switcher owns focus and cards: do not mutate SHELF/GRID focus or restart widgets behind it.
        } else if (getCurrentFocus() == null && !cells.isEmpty()) focusGrid(gridAt);
        else if (awayAt > 0 && zone == SHELF && !cells.isEmpty()) focusGrid(gridAt);
        else if (awayAt > 0 && zone == GRID && rowOf(gridAt) == 0 && !cells.isEmpty()) refreshShelf();
        // have Control Center's toggles and readings current before it's next opened, so opening
        // it does no system lookups on its first frame
        handler.removeCallbacks(warmCc);
        if (!ccOpen) handler.postDelayed(warmCc, 1500);
        // Home button in apps switched on but not running (Aura crashed since): bring it back
        handler.removeCallbacks(healKeys);
        handler.postDelayed(healKeys, 4000);
        // after the Home button service has let its key filter go (it waits for home to settle)
        checkFocusSoon(1500);
        // what's new, once, to someone who has just updated: when home itself is up and at rest
        handler.removeCallbacks(showNews);
        if (welcome == null && WhatsNew.due(this)) handler.postDelayed(showNews, 1800);
        if (Prefs.on(this, Prefs.STACK_AUTO) && stackOnHome()) stack.start();
        askForListings();
        showUpdate();
        // a picture held in memory for a switcher that didn't open is let go
        handler.removeCallbacks(dropFreshSoon);
        handler.postDelayed(dropFreshSoon, 5000);
        // the switcher opens from this the moment Home is pressed again; back from an app, the list
        // is read straight away, since the app just left goes first and Home twice comes quickly
        handler.removeCallbacks(warmRecentsSoon);
        if (!switcherBusy) handler.postDelayed(warmRecentsSoon, awayAt > recentAt ? 350 : 700);
    }

    /**
     * Continue Watching needs the TV listings permission. Setup grants it over ADB, but it can be
     * lost (a reinstall, a reset), so Aura asks on screen when it's missing, at most once a week.
     */
    private void askForListings() {
        String perm = "android.permission.READ_TV_LISTINGS";
        // Continue Watching needs Android 8; the on-screen question, Android 6
        if (Build.VERSION.SDK_INT < 26 || splash != null || welcome != null || Compat.granted(this, perm)) return;
        long asked = prefs.getLong("listings_asked", 0), now = System.currentTimeMillis();
        if (now - asked < 7L * 86_400_000) return;
        try {
            getPackageManager().getPermissionInfo(perm, 0);
        } catch (Exception e) {
            return;
        }
        prefs.edit().putLong("listings_asked", now).apply();
        handler.postDelayed(() -> {
            if (resumed && welcome == null && !ccOpen && !settings.isOpen()) requestPermissions(new String[]{perm}, 41);
        }, 1500);
    }

    // no @Override: the callback only exists from Android 6, and older TVs never call it
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        // Continue Watching appears as soon as it's allowed
        if (code == 41 && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) refreshWidgets(true);
        // the beat glow, allowed just now from Settings: it comes on
        if (code == SettingsPanel.BEAT_ASK && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Prefs.set(this, Prefs.BEAT, true);
            if (settings.isOpen()) settings.refresh();
        }
        // Wi-Fi or Bluetooth allowed from Control Center: its pills and status follow at once
        if ((code == 7 || code == 8) && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            refreshStatus();
            if (ccOpen) cc.refresh();
            if (ccOpen && code == 7) cc.wifiGranted();
            if (ccOpen && code == 8) cc.btGranted();
        }
    }

    /** True while HomeActivity itself is resumed on screen (false while another app or LivePanel is in front). */
    static volatile boolean inFront;

    @Override
    protected void onPause() {
        super.onPause();
        if (forwarded) return;
        resumed = false;
        updateDockHint();
        inFront = false;
        HomeKeys.onHomeResumed(false);
        StayClosed.cancel();
        handler.removeCallbacks(focusCheck);
        handler.removeCallbacks(focusBack);
        handler.removeCallbacks(showNews);
        handler.removeCallbacks(newsTurn);
        newsTurning = false;
        handler.removeCallbacks(warmCc);
        focusBack.run();
        if (quietScreen) wakeQuietScreen();
        if (saverPreview != null) closeSaverPreview();
        Trouble.watchMain(false);
        if (!shownThisVisit.isEmpty()) {
            final Set<String> seenNow = new HashSet<>(shownThisVisit);
            final Context app = getApplicationContext();
            shownThisVisit.clear();
            worker.execute(() -> Taste.shown(app, seenNow));
        }
        if (MediaWatch.onChange == listen) MediaWatch.onChange = null;
        if (welcome != null) welcome.pauseSetup();
        photoMusic(false);
        awayAt = SystemClock.uptimeMillis();
        cancelRecents();
        stack.stop();
        stopPreview();
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        handler.removeCallbacks(glintTick);
        // an app is opening: the photograph's drift, the glass following it and Top Shelf's lookups
        // wait until home is back, rather than drawing beneath the app (until onStop) as it starts
        backdrop.stop();
        releaseTvosAerial();
        handler.removeCallbacks(shelfLoad);
        shelfWanted = null;
        if (editing) cancelEdit();
        if (batchMode) endHomeBatch();
        if (menu.isOpen()) closeMenu(null);
    }

    private boolean leftApp;

    /** The widgets looked at again, a moment after coming back from an app on a small TV (see onResume). */
    private final Runnable afterApp = this::widgetsAfterApp;

    private void widgetsAfterApp() {
        if (!started || isDestroyed()) return;
        if (waitForRest(afterApp, filledAt)) return;
        refreshWidgets(true);
    }

    private static final long REST_MS = 700, REST_MOST_MS = 6_000;

    /**
     * Background reading just after home comes up waits while the remote is in use, {@link #REST_MOST_MS}
     * from {@code since} at most: it took the first presses' frames on a small TV. True when put off.
     */
    private boolean waitForRest(Runnable again, long since) {
        long now = SystemClock.uptimeMillis(), wait = lastKeyAt + REST_MS - now;
        if (lastKeyAt == 0 || wait <= 0 || wait > REST_MS || now - since > REST_MOST_MS) return false;
        handler.removeCallbacks(again);
        handler.postDelayed(again, wait);
        return true;
    }

    /**
     * While another app plays for more than a few seconds (e.g. a video on Android 14, where
     * TRIM_MEMORY_MODERATE/COMPLETE are never dispatched), shed background caches so native heap
     * stays lean without slowing quick app switches.
     */
    private final Runnable bgShed = this::bgShedNow;

    private void bgShedNow() {
        if (started || isDestroyed()) return;
        backdrop.trim(TRIM_MEMORY_BACKGROUND);
        if (allApps != null) allApps.trim();
        trimWatch(TRIM_MEMORY_BACKGROUND);
        Continue.trim();
        MediaWatch.trimArt();
        Ui.trim();
        for (int i = 0; i < cells.size(); i++) cells.get(i).card.dropRestBaked();
        shed();
    }

    /**
     * Android 10 and up tell home just before its window is stopped (in onStop it already is):
     * home, out of sight by then, lets go of the full-screen layer it steps back on, so the TV's
     * render thread has no offscreen copy of the whole screen to tear down as it stops the window.
     */
    private final android.app.Application.ActivityLifecycleCallbacks beforeStop = new android.app.Application.ActivityLifecycleCallbacks() {
        @Override
        public void onActivityPreStopped(Activity a) {
            if (a == HomeActivity.this) comeForward(false);
        }

        @Override
        public void onActivityCreated(Activity a, Bundle s) {
        }

        @Override
        public void onActivityStarted(Activity a) {
        }

        @Override
        public void onActivityResumed(Activity a) {
        }

        @Override
        public void onActivityPaused(Activity a) {
        }

        @Override
        public void onActivityStopped(Activity a) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity a, Bundle s) {
        }

        @Override
        public void onActivityDestroyed(Activity a) {
        }
    };

    @Override
    protected void onStop() {
        super.onStop();
        if (forwarded) return;
        leftApp = true;
        started = false;
        openWhenWarm = false;
        releaseTvosAerial();
        // a grown-up's errand in the TV's own settings, or anywhere else, locks a kids' profile behind it
        unlockedUntil = 0;
        handler.removeCallbacks(paintNext);
        handler.removeCallbacks(tidyTiles);
        handler.removeCallbacks(bgShed);
        if (underSaver()) {
            // Aura's own screensaver over home (Android 11 and later stop home for it): it already
            // let home's photographs go (makeRoom), and the tiles and Top Shelf stay as they were,
            // so home is back the moment it ends rather than painting itself again from the start
        } else if (Perf.light(this)) {
            shed();
            handler.postDelayed(bgShed, 8_000L);
        } else if (Perf.tightRam(this)) {
            // a TV short of memory lets go of home's caches a few seconds into the app; one with room
            // keeps them, so home comes back at once
            handler.postDelayed(bgShed, 8_000L);
        }
        // out of sight: full size again, so home never comes back with a snap
        comeForward(false);
        keepFocus();
        watchVpn(false);
        endLaunch();
        try {
            unregisterReceiver(clockReceiver);
        } catch (RuntimeException ignored) {
        }
        if (tim != null) {
            liveGen++;
            try {
                tim.unregisterCallback(inputWatch);
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (forwarded) return;
        if (gridAt < cells.size()) {
            out.putString("aura_focus_key", cells.get(gridAt).key());
            out.putInt("aura_focus_at", gridAt);
        }
    }

    /** The tile the first fill comes back to (see populate): by its key, else by its place. */
    private String focusKey;
    private int focusIndex = -1;
    /** The tile last written by keepFocus in this process. */
    private static String keptFocus;
    // Device preferences can be queued behind unrelated settings writes. They must
    // never hold up the recent-app history or a double press of Home.
    private static final ExecutorService focusWrites =
            Compat.background("focus-save", android.os.Process.THREAD_PRIORITY_BACKGROUND);

    /**
     * Back on the tile you left after Android built home again: from the saved state, else (home
     * opts out of saved state, stateNotNeeded) from where it last went behind an app since the TV
     * started, as when it was closed for memory while a film played.
     */
    private void restoreFocus(Bundle state) {
        if (state != null) {
            focusKey = state.getString("aura_focus_key");
            focusIndex = state.getInt("aura_focus_at", -1);
            return;
        }
        SharedPreferences d = Prefs.device(this);
        if (d.getLong("focus_time", 0) < System.currentTimeMillis() - SystemClock.elapsedRealtime()) return;
        focusKey = d.getString("focus_key", null);
        focusIndex = d.getInt("focus_at", -1);
    }

    /** The tile in focus as home goes behind an app, written only when it's another one. */
    private void keepFocus() {
        if (gridAt < 0 || gridAt >= cells.size()) return;
        String key = cells.get(gridAt).key();
        if ((gridAt + "|" + key).equals(keptFocus)) return;
        keptFocus = gridAt + "|" + key;
        final int at = gridAt;
        final Context app = getApplicationContext();
        focusWrites.execute(() -> Prefs.device(app).edit().putString("focus_key", key).putInt("focus_at", at)
                .putLong("focus_time", System.currentTimeMillis()).commit());
    }

    @Override
    protected void onDestroy() {
        // an older copy going as a newer one is on screen says nothing for it
        boolean theHome = liveHome == null || liveHome.get() == this;
        if (theHome) liveHome = null;
        if (forwarded) {
            super.onDestroy();
            return;
        }
        // nothing posted earlier runs on a torn-down home: several hand work to the workers below,
        // which refuse it once shut (a crash), and the rest touch views that are gone
        if (headlines != null) headlines.close();
        handler.removeCallbacksAndMessages(null);
        if (theHome) HomeKeys.onHomeResumed(false);
        try {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (RuntimeException ignored) {
        }
        if (saverPreview != null) {
            saverPreview.stop();
            root.removeView(saverPreview);
            saverPreview.release();
            saverPreview = null;
        }
        releaseTvosAerial();
        if (nowPlaying != null) nowPlaying.close();
        settings.shutDrop();
        try {
            unregisterReceiver(packageReceiver);
        } catch (RuntimeException ignored) {
        }
        try {
            unregisterReceiver(screenOffReceiver);
        } catch (RuntimeException ignored) {
        }
        if (Previews.listener == shotTaken) Previews.listener = null;
        if (AuraLink.uiBridge == companionBridge) AuraLink.uiBridge = null;
        if (Ambient.makeRoom == makeRoom) Ambient.makeRoom = null;
        if (Ambient.homeComing == homeComing) Ambient.homeComing = null;
        if (Bedtime.listener == bedtimeListener) Bedtime.listener = null;
        if (cc != null) cc.release();
        backdrop.release();
        worker.shutdown();
        cancelRecents();
        recentWorker.shutdown();
        shelfWorker.shutdown();
        tilePainter.shutdown();
        weatherWorker.shutdown();
        if (allApps != null) allApps.release();
        handler.removeCallbacks(dropWatch);
        if (watch != null) watch.release();
        super.onDestroy();
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        onTrimMemory(started ? TRIM_MEMORY_RUNNING_CRITICAL : TRIM_MEMORY_COMPLETE);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (forwarded || backdrop == null) return;
        // Home on screen keeps its photograph, also while a panel over it has it standing still
        if (!started || level >= TRIM_MEMORY_UI_HIDDEN) backdrop.trim(level);
        // UI_HIDDEN only says an app is now in front, which is every app opened: dropping the kept
        // pictures and the ready-made recent-app cards there meant Home twice inside that app built
        // eight cards at the press (the stutter they're made ahead of time to avoid), and home
        // fetched its pictures again on return. They go when Android is actually short of memory:
        // while Aura is on screen (RUNNING_LOW, CRITICAL) or behind an app (BACKGROUND and up).
        // The last screen taken (0.9 MB) stays too: it's how an app that hasn't drawn yet, still
        // showing the previous app's screen, is told apart, and dropping it each time an app opened
        // let that previous screen be kept as the new app's picture.
        if (level == TRIM_MEMORY_UI_HIDDEN) {
            // On a small TV (or Android 14 where MODERATE/COMPLETE no longer arrive), shed heavy
            // photographs and off-screen category grids here while keeping switcher cards ready.
            if (Perf.light(this) || Perf.tightRam(this)) {
                backdrop.trim(TRIM_MEMORY_MODERATE);
                Previews.dropFresh();
                Continue.trim();
                MediaWatch.trimArt();
                Ui.trim();
                if (allApps != null) allApps.trim();
                shed();
                trimWatch(level);
            }
            return;
        }
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            handler.removeCallbacks(warmCc);
            trimWatch(level);
            Previews.trim();
            Tiles.trim();
            dropExtras();
            Continue.trim();
            MediaWatch.trimArt();
            Ui.trim();
            for (int i = 0; i < cells.size(); i++) cells.get(i).card.dropRestBaked();
            clearCellPool();
            if (allApps != null) allApps.trim();
            if (!switcher.isOpen()) {
                if (!openWhenWarm) cancelRecents();
                faces.clear();
                keptFaces = Collections.emptyMap();
                keptStamps = Collections.emptyMap();
                recentCache = null;
                recentAt = 0;
                switcher.trim();
                switcher.forget();
            }
            if ((level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL) && !started) shed();
        }
    }

    /** Short on memory: a Watch screen that's closed goes now; one still up trims shelves, mirrors, and off-screen/background hero bitmaps. */
    private void trimWatch(int level) {
        if (watch == null) return;
        if (watch.isOpen()) watch.trim(!started || level >= TRIM_MEMORY_UI_HIDDEN);
        else {
            watch.trim(true);
            dropWatchNow();
        }
    }

    /**
     * Tells Android that Aura covers the whole screen. Some TVs (this Realtek one) read the home
     * screen as translucent; Android then never hides the app you pressed Home from, and its last
     * frame stays drawn over Aura: a frozen picture that looks like a hang.
     */
    private void occlude() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                setTranslucent(false);
            } else {
                // the same call before Android 11, where it isn't public yet
                Activity.class.getMethod("convertFromTranslucent").invoke(this);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        HomeCover.hide(true);
        // Home pressed on home: a remote that seemed dead gets its answer here
        if (resumed) checkFocusSoon(600);
        if (quietScreen) {
            wakeQuietScreen();
            return;
        }
        if (saverPreview != null) {
            closeSaverPreview();
        }
        // see What's new again: am start -n app.aura.home/.HomeActivity --es aura_news show
        if (intent.hasExtra("aura_news")) {
            handler.postDelayed(this::openNews, 500);
            return;
        }
        // preview a sky moment: am start -n app.aura.home/.HomeActivity --es aura_moment golden
        String preview = intent.getStringExtra("aura_moment");
        if (preview != null) {
            try {
                // a new intent arrives while the activity is paused; show it once it's resumed
                Moment m = Moment.valueOf(preview.toUpperCase(Locale.ROOT));
                handler.postDelayed(() -> moment(m), 500);
            } catch (IllegalArgumentException ignored) {
            }
            return;
        }
        // Aura picked in Android's screensaver settings (res/xml/dream.xml): its screensaver page
        if (fromSaverSettings(intent)) {
            lastHomeAt = 0;
            handler.postDelayed(() -> {
                if (!isDestroyed()) openSaverSettings();
            }, 300);
            return;
        }
        // Home twice inside an app (HomeKeys): the switcher over it, the home screen never showing
        String over = intent.getStringExtra("aura_switcher");
        if (over != null) {
            lastHomeAt = 0;
            if (welcome == null && !switcher.isOpen()) openSwitcher(over);
            return;
        }
        // Home held inside an app (HomeKeys): Control Center over it, Back returns to the app
        String ccFor = intent.getStringExtra("aura_cc");
        // the TV's own panel and inputs buttons arrive through PanelBridge, their action carried along
        String act = intent.hasExtra("aura_panel") ? intent.getStringExtra("aura_panel") : intent.getAction();
        if ("android.app.action.TOGGLE_NOTIFICATION_HANDLER_PANEL".equals(act)
                || "android.app.action.OPEN_NOTIFICATION_HANDLER_PANEL".equals(act)
                || "com.amazon.tv.action.NAVIGATE_TO_INPUTS".equals(act)) {
            lastHomeAt = 0;
            if (welcome != null || switcher.isOpen() || Profiles.kids(this)) return;
            boolean inputs = "com.amazon.tv.action.NAVIGATE_TO_INPUTS".equals(act);
            if (ccOpen && "android.app.action.TOGGLE_NOTIFICATION_HANDLER_PANEL".equals(act)) closeCcBack();
            else if (!ccOpen && !resumed && HomeKeys.lastApp != null) openCcOver(HomeKeys.lastApp, inputs);
            else if (!ccOpen) openCc(inputs);
            return;
        }
        if (intent.hasExtra("aura_now_playing")) {
            lastHomeAt = 0;
            if (welcome != null) return;
            openNowPlaying();
            return;
        }
        if (intent.getBooleanExtra("aura_photo", false)) {
            lastHomeAt = 0;
            if (welcome != null) return;
            handler.postDelayed(() -> {
                if (!isDestroyed()) setPhoto(true);
            }, 250);
            return;
        }
        // Control Center's Screensaver, pressed over an app: the same screensaver it starts on home
        if (intent.getBooleanExtra("aura_saver", false)) {
            lastHomeAt = 0;
            if (welcome != null) return;
            handler.postDelayed(() -> {
                if (!isDestroyed() && saverPreview == null) photoMode();
            }, 250);
            return;
        }
        if (intent.hasExtra("aura_key_code")) {
            lastHomeAt = 0;
            if (welcome != null || Profiles.kids(this)) return;
            int kCode = intent.getIntExtra("aura_key_code", KeyEvent.KEYCODE_UNKNOWN);
            int kScan = intent.getIntExtra("aura_key_scan", 0);
            if (switcher.isOpen()) closeSwitcher();
            if (ccOpen) closeCc(false);
            closeOverlays();
            if (!settings.isOpen()) openSettingsNow("keys");
            settings.openKeyPicker(kCode, kScan);
            return;
        }
        String settingsPage = intent.getStringExtra("aura_settings");
        if (settingsPage != null) {
            lastHomeAt = 0;
            if (welcome != null) return;
            if (switcher.isOpen()) closeSwitcher();
            if (ccOpen) closeCc(false);
            closeOverlays();
            String target = settingsPage.trim();
            openSettings(target.isEmpty() || "main".equals(target) ? null : target);
            return;
        }
        if (ccFor != null) {
            lastHomeAt = 0;
            if (welcome != null || switcher.isOpen() || Profiles.kids(this)) return;
            // the remote's notification button on the home screen (HomeKeys): Control Center, or shut again
            if (ccFor.isEmpty()) {
                if (ccOpen) closeCcBack();
                else if (settings.isOpen()) {
                    if (!settings.back()) closeSettings();
                } else openCc(false);
            } else if (!ccOpen) {
                openCcOver(ccFor);
            }
            return;
        }
        // the remote's profile button (HomeKeys): Aura's profiles, never Google TV's picker
        if (intent.hasExtra("aura_profiles")) {
            lastHomeAt = 0;
            if (welcome != null || switcher.isLaunching()) return;
            if (switcher.isOpen()) closeSwitcher();
            if (ccOpen) closeCc(false);
            if (settings.isOpen()) closeSettings();
            handler.postDelayed(this::openWho, 120);
            return;
        }
        // the remote's Recents key on the home screen, and its Apps key anywhere (HomeKeys)
        if (intent.hasExtra("aura_recents") || intent.hasExtra("aura_apps")) {
            lastHomeAt = 0;
            if (welcome != null || switcher.isLaunching()) return;
            if (intent.hasExtra("aura_recents")) {
                if (switcher.isOpen()) closeSwitcher();
                else openSwitcher();
                return;
            }
            appsButton();
            return;
        }
        // see the first-run welcome again: am start -n app.aura.home/.HomeActivity --ez aura_welcome true
        if (intent.getBooleanExtra("aura_welcome", false)) {
            // not in a kids' profile: the welcome changes the whole TV, and any app can send this
            if (!Profiles.kids(this)) handler.postDelayed(this::openWelcome, 500);
            return;
        }
        if (welcome != null) {
            welcome.homePressed();
            return;
        }
        // the launch screen is already handing over to an app: let it arrive
        if (switcher.isLaunching()) return;
        // Home twice in quick succession opens the app switcher, as the TV button does on Apple TV
        long now = SystemClock.uptimeMillis();
        boolean twice = now - lastHomeAt < 1300;
        lastHomeAt = twice ? 0 : now;
        // a switcher still waiting for its list stays shut after a third press
        if (!twice) openWhenWarm = false;
        if (switcher.isOpen()) {
            closeSwitcher();
            return;
        }
        if (twice) {
            openSwitcher();
            return;
        }
        flushGridChanges();
        if (!hasWindowFocus()) {
            // Only a deliberate Home gets the pinned action. Ordinary Back keeps the tile.
            if (!overlayOpen() && !ccOpen) focusShortcut();
            // back from an app with Home: keep your place on the tile you left from
            if (ccOpen) closeCc(false);
            return;
        }
        if (editing) cancelEdit();
        if (batchMode) endHomeBatch();
        // Home means home: whatever is open closes (Settings, a folder, the hold-OK menu, Now
        // Playing, finding an app, a name or PIN being typed, Who's watching)
        closeOverlays();
        if (settings.isOpen()) closeSettings();
        if (ccOpen) closeCc(true);
        else if (!focusShortcut()) focusGrid(0);
        wake();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBack();
    }

    /**
     * Unified Back handling for D-pad Back, keyboard Esc, gamepad B, and system/gesture Back.
     * Closes the topmost open sheet or overlay first; at root Home it does nothing.
     */
    private boolean handleBack() {
        if (speedSheet != null && speedSheet.isOpen()) {
            speedSheet.key(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            return true;
        }
        if (splash != null && !splash.exiting()) {
            if (SystemClock.uptimeMillis() - splashAt > 9000) dropSplash.run();
            return true;
        }
        if (quietScreen) {
            wakeQuietScreen();
            return true;
        }
        if (saverPreview != null) {
            closeSaverPreview();
            return true;
        }
        if (welcome != null && welcome.isOpen()) {
            welcome.key(KeyEvent.KEYCODE_BACK);
            return true;
        }
        if (menu != null && menu.isOpen() && findPanel != null && findPanel.isOpen()) {
            menu.hide();
            if (menuBack != null && menuBack.isShown()) menuBack.requestFocus();
            return true;
        }
        if (findPanel != null && findPanel.isOpen()) {
            closeFind();
            return true;
        }
        if (ask != null && ask.isOpen()) {
            closeAsk();
            return true;
        }
        if (photo && scene != null && scene.key(KeyEvent.KEYCODE_BACK)) {
            return true;
        }
        if (photo) {
            wake();
            return true;
        }
        wake();
        if (nowPlaying != null && nowPlaying.isOpen()) {
            closeNowPlaying();
            return true;
        }
        if (who != null && who.isOpen()) {
            who.key(KeyEvent.KEYCODE_BACK);
            return true;
        }
        if (weatherSheet != null && weatherSheet.isOpen()) {
            closeWeather();
            return true;
        }
        if (newsSheet != null && newsSheet.isOpen()) {
            newsSheet.back();
            return true;
        }
        if (gallery != null && gallery.isOpen()) {
            closeGallery();
            return true;
        }
        if (switcher != null && (switcher.isClosing() || switcher.isLaunching())) {
            return true;
        }
        if (switcher != null && switcher.isOpen()) {
            closeSwitcher(true);
            return true;
        }
        if (menu != null && menu.isOpen() && menu.back()) return true;
        if (menu != null && menu.isOpen() && folderPanel != null && folderPanel.isOpen()) {
            menu.hide();
            return true;
        }
        if (menu != null && menu.isOpen()) {
            View back = menuBack != null ? menuBack : (cells.isEmpty() ? null : cells.get(Math.min(gridAt, cells.size() - 1)).card);
            menuBack = null;
            closeMenu(back);
            return true;
        }
        if (folderPanel != null && folderPanel.isOpen()) {
            closeFolder();
            return true;
        }
        if (watchOpen()) {
            if (!watch.back()) closeWatch();
            return true;
        }
        if (allApps != null && allApps.isOpen()) {
            if (allApps.isBatchMode() && allApps.back()) return true;
            closeAllApps();
            return true;
        }
        if (editing) {
            backFromEdit();
            return true;
        }
        if (ccOpen) {
            if (!cc.back()) closeCcBack();
            return true;
        }
        if (settings != null && settings.isOpen()) {
            if (!settings.back()) closeSettings();
            return true;
        }
        if (batchMode) {
            endHomeBatch();
            return true;
        }
        if (zone == SIDE) {
            returnToContent();
            return true;
        }
        if (zone == GRID && (mixed != null ? rowOf(gridAt) > 0 : gridAt >= COLS)) {
            focusGrid(mixed == null ? gridAt % COLS : firstRow(mixed.lane(gridAt)));
            return true;
        }
        if (dock && zone == GRID && rowOf(gridAt) == 0) {
            setPhoto(true);
            return true;
        }
        if (zone == TOP || zone == SHELF || dock && zone == WIDGETS) {
            // the top buttons, Top Shelf, and the dock's widgets: Back returns to the first row
            focusGrid(mixed != null ? firstRow(mixed.lane(gridAt)) : gridAt % COLS);
            return true;
        }
        // at the root Back does nothing: where the TV keeps the Home role and Aura is held on top
        // by the Home button service, sending the task back would drop the viewer into the stock home
        return false;
    }

    // ---- layout ------------------------------------------------------------------------------

    private void buildUi() {
        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (insets != null) {
                int l, t, r, b;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sys = insets.getInsets(
                            android.view.WindowInsets.Type.systemBars()
                                    | android.view.WindowInsets.Type.displayCutout());
                    l = sys.left;
                    t = sys.top;
                    r = sys.right;
                    b = sys.bottom;
                } else {
                    @SuppressWarnings("deprecation")
                    int sl = insets.getSystemWindowInsetLeft();
                    @SuppressWarnings("deprecation")
                    int st = insets.getSystemWindowInsetTop();
                    @SuppressWarnings("deprecation")
                    int sr = insets.getSystemWindowInsetRight();
                    @SuppressWarnings("deprecation")
                    int sb = insets.getSystemWindowInsetBottom();
                    l = sl;
                    t = st;
                    r = sr;
                    b = sb;
                    if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                        android.view.DisplayCutout dc = insets.getDisplayCutout();
                        l = Math.max(l, dc.getSafeInsetLeft());
                        t = Math.max(t, dc.getSafeInsetTop());
                        r = Math.max(r, dc.getSafeInsetRight());
                        b = Math.max(b, dc.getSafeInsetBottom());
                    }
                }
                float d = Math.max(0.5f, Ui.density);
                Ui.insetLeft = Math.round(l / d);
                Ui.insetTop = Math.round(t / d);
                Ui.insetRight = Math.round(r / d);
                Ui.insetBottom = Math.round(b / d);
            }
            return insets;
        });
        backdrop = new Backdrop(this);
        // the photograph rests at this softness: drawn from one pre-mixed copy, not two layers
        backdrop.setSteadyDefocus(steadyHomeDefocus());
        backdrop.setListener(this);
        root.addView(backdrop, match());
        bloom = new Bloom(this);
        backdrop.addTick(bloom);
        root.addView(bloom, match());
        scrim = new Scrim(this, false);
        root.addView(scrim, match());
        backdrop.setShade(scrim);

        home = flat(this);
        home.setClipChildren(false);
        root.addView(home, match());
        // everything right of the sidebar scrolls as one page; the grid is positioned by hand
        page = flat(this);
        page.setClipChildren(false);
        home.addView(page, new FrameLayout.LayoutParams(MATCH, Ui.dp(GRID_Y + 2 * ROW_H)));
        // where focus waits while tiles are rebuilt (see park): it draws nothing, and only takes focus then
        parking = new View(this);
        parking.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (Build.VERSION.SDK_INT >= 26) parking.setDefaultFocusHighlightEnabled(false);
        page.addView(parking, new FrameLayout.LayoutParams(1, 1));
        buildGreeting();
        buildSky();
        buildForYou();
        buildToday();
        buildHub();
        layoutWidgets(false);
        // Top Shelf sits exactly where the widgets are, and takes their place while it shows
        shelf = new TopShelf(this);
        page.addView(shelf, frame(Ui.dp(WIDGET_ROW), Ui.dp(WIDGET_H), Gravity.TOP | Gravity.START, Ui.dp(PAGE_X), Ui.dp(WIDGET_Y), 0, 0));
        // Aura's sticky header scrim & soft bottom horizon feather (tiles scroll beneath the docked categories)
        stickyTopScrim = new Shade(this, new int[]{0xCC07090E, 0x8007090E, 0x0007090E});
        stickyTopScrim.setAlpha(0f);
        if (Ui.light) stickyTopScrim.setVisibility(View.INVISIBLE);
        home.addView(stickyTopScrim, frame(MATCH, Ui.dp(92), Gravity.TOP, 0, 0, 0, 0));
        bottomFeather = new Shade(this, new int[]{0x0007090E, 0x8C07090E});
        home.addView(bottomFeather, frame(MATCH, Ui.dp(44), Gravity.BOTTOM, 0, 0, 0, 0));
        // the Aura style's centered categories: inside a stage-wide sticky container that docks to the top on scroll
        homeTabBar = flat(this);
        homeTabBar.setClipChildren(false);
        homeTabBar.setClipToPadding(false);
        homeTabs = new TabStrip(this, 11.5f, 14, 6, true, new TabStrip.Listener() {
            @Override
            public void pick(int k) {
                pickHomeTab(k);
            }

            @Override
            public void hold(int k, View tab) {
                swallow(heldConfirm);
                categoryMenu(homeTabIds.get(k), tab);
            }
        });
        homeTabs.setVisibility(View.GONE);
        homeTabBar.addView(homeTabs, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_HORIZONTAL | Gravity.TOP));
        homeTabBar.setVisibility(View.GONE);
        homeTabBar.setTranslationY(Ui.dpf(TABS_REST_Y));
        home.addView(homeTabBar, frame(Ui.dp(WIDGET_ROW), WRAP, Gravity.TOP | Gravity.START, Ui.dp(PAGE_X), 0, 0, 0));
        // the tvOS style's frosted shelf, edge to edge behind the first row (added before the tiles: beneath them)
        dockGlass = new DockGlass(this, backdrop);
        dockGlass.setVisibility(View.GONE);
        page.addView(dockGlass, frame(MATCH, Ui.dp(ROW_H), Gravity.TOP | Gravity.START, 0, 0, 0, 0));
        focusLayer = FocusLayer.attach(page, dockGlass);
        // the page dots sit at the foot of the screen, under the dock, centred on it
        pageDots = new PageDots(this);
        pageDots.setVisibility(View.GONE);
        home.addView(pageDots, frame(Ui.dp(WIDGET_ROW), Ui.dp(10), Gravity.BOTTOM | Gravity.START, Ui.dp(PAGE_X), 0, 0, Ui.dp(1)));
        buildSidebar();
        buildStatus();

        // photo mode: the photograph's story and the time, as in the screensaver
        story = new Story(this, backdrop);
        story.setClockAllowed(Prefs.on(this, Prefs.SAVER_CLOCK));
        story.setAlpha(0f);
        if (Ui.light) story.setVisibility(View.INVISIBLE);
        root.addView(story, match());

        buildTopCc();
        applyLayout();
        settings = new SettingsPanel(this, new SettingsPanel.Host() {
            @Override public List<String[]> inputs() { return cachedInputs; }

            @Override
            public Backdrop backdrop() {
                return backdrop;
            }

            @Override
            public List<AppRepo.App> apps() {
                return apps;
            }

            @Override
            public void applied(String what) {
                applySetting(what);
            }

            @Override
            public void layoutChanged(HomeArrangement.Undo change) {
                rememberLayout(change);
            }

            @Override
            public void whatsNew() {
                openNews();
            }

            @Override
            public void openGallery() {
                closeSettings();
                HomeActivity.this.openGallery(null);
            }

            @Override
            public void warnLightOff(Runnable turnOff) {
                speedSheet().warn(turnOff);
            }

            @Override
            public void open(Intent intent, View from) {
                closeSettings();
                HomeActivity.this.open(intent, from);
            }

            @Override
            public boolean type(String text) {
                if (!resumed) return false;
                wake();
                if (settings.typeIntoField(text)) return true;
                if (ask.isOpen()) {
                    ask.type(text);
                    return true;
                }
                if (findPanel.isOpen()) {
                    findPanel.type(text);
                    return true;
                }
                if (settings.isOpen()) closeSettings();
                if (ccOpen) closeCc(false);
                if (switcher.isOpen()) closeSwitcher();
                if (nowPlaying.isOpen()) closeNowPlaying();
                if (weatherSheet.isOpen()) closeWeather();
                closeHeadlines();
                closeGallery();
                if (folderPanel.isOpen()) closeFolder();
                if (allApps.isOpen()) closeAllApps();
                closeWatch();
                if (who.isOpen()) closeWho(true);
                openFind(text);
                return true;
            }

            @Override
            public void hud(int icon, String text) {
                HomeActivity.this.hud(icon, text);
            }

            @Override
            public void whoIsWatching() {
                closeSettings();
                openWho();
            }

            @Override
            public void startScreensaver() {
                openSaverPreview();
            }

            @Override
            public boolean remoteAction(String action, org.json.JSONObject payload) {
                if (isDestroyed() || action == null) return false;
                org.json.JSONObject data = payload != null ? payload : new org.json.JSONObject();
                switch (action) {
                    case "home":
                        if (switcher.isOpen()) closeSwitcher();
                        if (ccOpen) closeCc(false);
                        if (settings.isOpen()) closeSettings();
                        closeOverlays();
                        if (editing) cancelEdit();
                        if (batchMode) endHomeBatch();
                        wake();
                        return true;
                    case "cc":
                        if (settings.isOpen()) closeSettings();
                        if (switcher.isOpen()) closeSwitcher();
                        closeOverlays();
                        openCc(false);
                        return true;
                    case "all_apps":
                        if (settings.isOpen()) closeSettings();
                        if (switcher.isOpen()) closeSwitcher();
                        if (ccOpen) closeCc(false);
                        closeOverlays();
                        if (!apps.isEmpty()) openAllApps();
                        return true;
                    case "find":
                        if (settings.isOpen()) closeSettings();
                        if (switcher.isOpen()) closeSwitcher();
                        if (ccOpen) closeCc(false);
                        closeOverlays();
                        openFind(data.optString("query", ""));
                        return true;
                    case "play_pause":
                    case "next":
                    case "prev": {
                        MediaWatch.Playing p = MediaWatch.now(HomeActivity.this);
                        if (p != null && p.controller != null) {
                            try {
                                if ("play_pause".equals(action)) {
                                    if (p.playing) {
                                        p.controller.getTransportControls().pause();
                                        hud(R.drawable.ic_pause, getString(R.string.paused_value, p.title));
                                    } else {
                                        p.controller.getTransportControls().play();
                                        hud(R.drawable.ic_play, getString(R.string.playing_value, p.title));
                                    }
                                } else if ("next".equals(action)) {
                                    p.controller.getTransportControls().skipToNext();
                                    hud(R.drawable.ic_check, getString(R.string.next_song));
                                } else {
                                    p.controller.getTransportControls().skipToPrevious();
                                    hud(R.drawable.ic_check, getString(R.string.previous_song));
                                }
                                handler.postDelayed(HomeActivity.this::updateListening, 250);
                                return true;
                            } catch (RuntimeException ignored) {
                            }
                        }
                        int kc = "next".equals(action) ? KeyEvent.KEYCODE_MEDIA_NEXT
                                : "prev".equals(action) ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                                : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
                        MediaWatch.dispatchKey(HomeActivity.this, kc);
                        return true;
                    }
                    case "sleep": {
                        int minutes = Math.max(0, Math.min(Power.MAX_SLEEP_MIN, data.optInt("minutes", 30)));
                        Power.setSleep(HomeActivity.this, minutes);
                        if (cc != null && ccOpen) cc.refresh();
                        hud(R.drawable.ic_moon, minutes == 0
                                ? getString(R.string.sleep_timer_off)
                                : getString(R.string.tv_will_fade_out_and_sleep, Words.minutes(minutes)));
                        return true;
                    }
                    case "screensaver":
                        openSaverPreview();
                        return true;
                    case "photo":
                        if (saverPreview != null) closeSaverPreview();
                        if (switcher.isOpen()) closeSwitcher();
                        if (ccOpen) closeCc(false);
                        if (settings.isOpen()) closeSettings();
                        closeOverlays();
                        setPhoto(true);
                        return true;
                    case "next_wall":
                        if (tvosAerial != null && tvosAerial.showing()) {
                            tvosAerial.next(Aerials.kind(HomeActivity.this));
                            hud(R.drawable.ic_photo, getString(R.string.wall_skipped));
                        } else {
                            syncBackdrop();
                            if (backdrop.step(1)) {
                                if (photo) story.revealCaption();
                                hud(R.drawable.ic_photo, getString(R.string.wall_skipped));
                            }
                        }
                        return true;
                    case "pin_wall": {
                        boolean pinned = backdrop.togglePin(HomeActivity.this);
                        hud(R.drawable.ic_check, getString(pinned ? R.string.wall_pinned : R.string.wall_unpinned));
                        return true;
                    }
                    case "quiet_screen":
                        if (settings.isOpen()) closeSettings();
                        if (switcher.isOpen()) closeSwitcher();
                        closeOverlays();
                        quietScreen();
                        return true;
                    default:
                        return false;
                }
            }
        });
        root.addView(settings.panel, match());
        folderPanel = new FolderPanel(this, new FolderPanel.Host() {
            @Override
            public Tiles.Painter art(AppRepo.App a) {
                return artFor(a);
            }

            @Override
            public boolean glass() {
                return Prefs.tileStyle(HomeActivity.this).equals("glass");
            }

            @Override
            public Backdrop backdrop() {
                return backdrop;
            }

            @Override
            public void launch(AppRepo.App a, View from) {
                closeFolder();
                HomeActivity.this.launch(a.launch, from, a.label);
            }

            @Override
            public void hold(AppRepo.App a, Card from) {
                swallow(heldConfirm);
                List<AppMenu.Item> items = new ArrayList<>();
                items.add(new AppMenu.Item(R.drawable.ic_folder, getString(R.string.take_out_of_folder), () -> {
                    menu.hide();
                    Folders.remove(HomeActivity.this, a.pkg);
                    String id = folderPanel.openId;
                    closeFolder();
                    populate();
                    Folders.Folder left = id == null ? null : Folders.all(HomeActivity.this).get(id);
                    if (left != null) openFolder(id);
                    hud(R.drawable.ic_check, getString(R.string.name_is_back_on_the_grid, a.label));
                }));
                // a kids' profile can move apps and make folders, nothing more (as on the grid)
                if (!Profiles.kids(HomeActivity.this)) items.add(new AppMenu.Item(R.drawable.ic_info, getString(R.string.app_info), () -> {
                    menu.hide();
                    closeFolder();
                    open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + a.pkg)), from);
                }));
                items.add(new AppMenu.Item(R.drawable.ic_settings, getString(R.string.rename_folder), () -> {
                    menu.hide();
                    String id = folderPanel.openId;
                    closeFolder();
                    if (id != null) nameFolder(id, false);
                }));
                menuBack = from;
                menu.show(from, a.label, items);
            }
        });
        root.addView(folderPanel, match());
        allApps = new AllApps(this, new AllApps.Host() {
            @Override
            public Backdrop backdrop() {
                return backdrop;
            }

            @Override
            public void launch(AppRepo.App a, View from) {
                closeAllApps();
                HomeActivity.this.launch(a.launch, from, a.label);
            }

            @Override
            public void hold(AppRepo.App a, Card from) {
                allAppsMenu(a, from);
            }

            @Override
            public void edit(AllApps.Tab tab, View from) {
                categoryMenu(tab.id, from);
            }

            @Override
            public void close() {
                closeAllApps();
            }

            @Override
            public void depth(float p) {
                // only home's position moves, a property of its own drawing: nothing painted again, no layer
                home.setTranslationY(Ui.dpf(RECEDE) * p);
            }

            @Override
            public void search(String typed) {
                closeAllApps();
                openFind(typed);
            }

            @Override
            public void batchFolder(List<String> pkgs) {
                batchAddToFolder(pkgs, true);
            }

            @Override
            public void batchDock(List<String> pkgs) {
                batchPinToDock(pkgs, true);
            }

            @Override
            public void batchHide(List<String> pkgs) {
                batchHideApps(pkgs, true);
            }

            @Override
            public void batchEnded() {
            }
        });
        root.addView(allApps, match());
        switcher = new Switcher(this, backdrop, new Switcher.Host() {
            @Override
            public AppRepo.App find(String pkg) {
                return HomeActivity.this.find(pkg);
            }

            @Override
            public Card card(AppRepo.App a) {
                // the screen as you left it, or what you were watching in it
                Tiles.Painter face = faces.get(a.pkg);
                // no picture yet: its launch screen, the icon large on near-black
                Card card = new Card(HomeActivity.this, face != null ? face : Tiles.launch(a), a.color, 22);
                // every face fills its card edge to edge: 16 bits on LOW, half the memory, as home's tiles
                card.opaque = true;
                return card;
            }

            @Override
            public void launch(AppRepo.App a, View from) {
                switcherOver = null;
                // measured now: the card leaves the deck as the switcher's own zoom begins
                final Bundle zoom = zoomFrom(from);
                switcher.launchInto(a, () -> openFromSwitcher(a.launch, a.label, zoom));
            }

            @Override
            public void close(AppRepo.App a) {
                if (a.pkg.equals(switcherOver)) switcherOver = null;
                // closed: not brought back to the front as the app last seen
                if (a.pkg.equals(HomeKeys.lastApp)) HomeKeys.lastApp = null;
                faces.remove(a.pkg);
                if (!keptFaces.isEmpty() && keptFaces.containsKey(a.pkg)) {
                    Map<String, Tiles.Painter> kf = new HashMap<>(keptFaces);
                    kf.remove(a.pkg);
                    keptFaces = Collections.unmodifiableMap(kf);
                }
                if (!keptStamps.isEmpty() && keptStamps.containsKey(a.pkg)) {
                    Map<String, Long> ks = new HashMap<>(keptStamps);
                    ks.remove(a.pkg);
                    keptStamps = Collections.unmodifiableMap(ks);
                }
                Previews.forget(getApplicationContext(), a.pkg);
                if (recentCache != null) recentCache.remove(a.pkg);
                final Context app = getApplicationContext();
                // on a thread of its own, as Close all is: a TV debugging link slow to answer held
                // home's one worker (widgets, the stack, artwork) for as long as it took
                cancelRecents();
                Habits.noteClosed(app, a.pkg);
                new SafeThread(() -> {
                    // set up on this TV: a real Force stop. Otherwise Android stops it only if it counts
                    // it as in the background, and one playing music carries on
                    if (Adb.forceStop(app, a.pkg) || Build.VERSION.SDK_INT >= 34) return;
                    ActivityManager am = Compat.svc(app, ActivityManager.class);
                    if (am != null) am.killBackgroundProcesses(a.pkg);
                }, "close-app").start();
            }

            @Override
            public android.graphics.Bitmap shot(String pkg) {
                return Previews.fresh(pkg);
            }

            @Override
            public void closeAll(List<AppRepo.App> all) {
                String[] pkgs = new String[all.size()];
                final Context app = getApplicationContext();
                for (int i = 0; i < all.size(); i++) {
                    String pkg = all.get(i).pkg;
                    pkgs[i] = pkg;
                    if (pkg.equals(switcherOver)) switcherOver = null;
                    if (pkg.equals(HomeKeys.lastApp)) HomeKeys.lastApp = null;
                    faces.remove(pkg);
                    Previews.forget(app, pkg);
                    if (recentCache != null) recentCache.remove(pkg);
                }
                cancelRecents();
                Habits.noteClosed(app, pkgs);
                new SafeThread(() -> {
                    if (Adb.forceStop(app, pkgs) || Build.VERSION.SDK_INT >= 34) return;
                    ActivityManager am = Compat.svc(app, ActivityManager.class);
                    if (am != null) for (String pkg : pkgs) am.killBackgroundProcesses(pkg);
                }, "close-all").start();
            }

            @Override
            public void cleared(int count) {
                closeSwitcher();
                hud(R.drawable.ic_check, Build.VERSION.SDK_INT >= 34 ? getString(R.string.removed_recents)
                        : count == 1 ? getString(R.string.closed) : getString(R.string.closed_n_apps, count));
            }
        });
        root.addView(switcher, match());
        nowPlaying = new NowPlaying(this, backdrop);
        nowPlaying.onQuiet = this::quietScreen;
        root.addView(nowPlaying, match());
        weatherSheet = new WeatherSheet(this, backdrop);
        weatherSheet.onEnableWeather = () -> {
            Prefs.set(this, Prefs.WEATHER, true);
            weatherSheet.show(true);
            applySetting("weather");
            hud(R.drawable.ic_w_sun, getString(R.string.weather));
        };
        root.addView(weatherSheet, match());
        newsSheet = new NewsSheet(this, this::closeHeadlines);
        root.addView(newsSheet, match());
        who = new ProfilePicker(this, backdrop, new ProfilePicker.Host() {
            @Override
            public void guarded(Runnable then) {
                // the PIN pad has the screen to itself
                if (Profiles.kids(HomeActivity.this) && Profiles.hasPin(HomeActivity.this)) closeWho(false);
                HomeActivity.this.guarded(then);
            }

            @Override
            public void switched(Profiles.Profile p) {
                // the picker fades as the new person's home screen is built beneath it
                closeWho(false);
                Profiles.use(HomeActivity.this, p.id);
                applySetting("profile");
                hud(R.drawable.ic_check, getString(R.string.hello_name, p.name));
            }

            @Override
            public void manage() {
                closeWho(false);
                openSettings("profiles");
            }

            @Override
            public void close() {
                closeWho(true);
            }
        });
        root.addView(who, match());
        findPanel = new Find(this, new Find.Host() {
            @Override
            public void dismiss() {
                closeFind();
            }

            @Override
            public List<AppRepo.App> apps() {
                if (!Profiles.kids(HomeActivity.this)) return apps;
                // a kids' profile doesn't find what's hidden from it
                List<AppRepo.App> out = new ArrayList<>();
                Set<String> hidden = Prefs.hidden(HomeActivity.this);
                for (AppRepo.App a : apps) if (!hidden.contains(a.pkg)) out.add(a);
                return out;
            }

            @Override
            public List<AppRepo.App> suggested() {
                List<AppRepo.App> out = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                for (Cell c : cells) {
                    AppRepo.App a = find(c.tag);
                    if (a != null && seen.add(a.pkg)) out.add(a);
                }
                return out;
            }

            @Override
            public Tiles.Painter art(AppRepo.App a) {
                return artFor(a);
            }

            @Override
            public boolean glass() {
                return Prefs.tileStyle(HomeActivity.this).equals("glass");
            }

            @Override
            public Backdrop backdrop() {
                return backdrop;
            }

            @Override
            public void open(AppRepo.App a, View from) {
                closeFind();
                launch(a.launch, from, a.label);
            }

            @Override
            public void hold(AppRepo.App a, Card from) {
                swallow(heldConfirm);
                List<AppMenu.Item> items = new ArrayList<>();
                items.add(new AppMenu.Item(R.drawable.ic_play, getString(R.string.open), () -> {
                    menu.hide();
                    closeFind();
                    launch(a.launch, from, a.label);
                }));
                items.add(new AppMenu.Item(R.drawable.ic_folder, getString(R.string.add_to_folder), () -> {
                    menu.hide();
                    closeFind();
                    chooseFolder(a.pkg, a.label, from);
                }));
                if (!Profiles.kids(HomeActivity.this)) {
                    items.add(new AppMenu.Item(R.drawable.ic_info, getString(R.string.app_info), () -> {
                        menu.hide();
                        closeFind();
                        HomeActivity.this.open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + a.pkg)), from);
                    }));
                }
                menuBack = from;
                menu.show(from, a.label, items);
            }

            @Override
            public void everywhere(String text) {
                closeFind();
                Intent i = new Intent("android.search.action.GLOBAL_SEARCH").putExtra(android.app.SearchManager.QUERY, text)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    startActivity(i);
                } catch (RuntimeException e) {
                    voiceSearch();
                }
            }

            @Override
            public List<Continue.Item> continueItems() {
                return Profiles.kids(HomeActivity.this) ? Collections.emptyList() : cachedContinue;
            }

            @Override
            public List<Picks.Pick> savedWatch() {
                return Profiles.kids(HomeActivity.this) ? Collections.emptyList() : cachedWatchMine;
            }

            @Override
            public List<Find.QuickItem> quickItems() {
                List<Find.QuickItem> out = new ArrayList<>();
                boolean kids = Profiles.kids(HomeActivity.this);
                String inputTag = getString(R.string.find_tag_input);
                Set<String> seenInputs = new HashSet<>();
                for (String[] in : live) {
                    if (in == null || in.length < 2 || !seenInputs.add(in[0])) continue;
                    if (!HomeKeys.allowed(HomeActivity.this, "input:" + in[0])) continue;
                    final String id = in[0];
                    out.add(new Find.QuickItem(R.drawable.ic_hdmi, in[1], inputTag, "hdmi input tv source live", () -> {
                        closeFind();
                        HomeActivity.this.open(ControlCenter.passthroughIntent(HomeActivity.this, id), findPanel);
                    }));
                }
                for (String[] in : cachedInputs) {
                    if (in == null || in.length < 2 || !seenInputs.add(in[0])) continue;
                    if (!HomeKeys.allowed(HomeActivity.this, "input:" + in[0])) continue;
                    final String id = in[0];
                    String port = in.length > 2 ? in[2] : "";
                    out.add(new Find.QuickItem(R.drawable.ic_hdmi, in[1], inputTag, "hdmi input tv source " + port, () -> {
                        closeFind();
                        HomeActivity.this.open(ControlCenter.passthroughIntent(HomeActivity.this, id), findPanel);
                    }));
                }
                if (!kids) {
                    String actionTag = getString(R.string.find_tag_action);
                    for (QuickActions.Action qa : QuickActions.all(HomeActivity.this)) {
                        int icon = QuickActions.KIND_WOL.equals(qa.kind) ? R.drawable.ic_power
                                : QuickActions.KIND_INPUT.equals(qa.kind) ? R.drawable.ic_hdmi
                                : QuickActions.KIND_GAME.equals(qa.kind) ? R.drawable.ic_console
                                : R.drawable.ic_bolt;
                        final QuickActions.Action act = qa;
                        String kw = QuickActions.KIND_WOL.equals(qa.kind) ? "wake on lan wol pc computer power"
                                : QuickActions.KIND_WEBHOOK.equals(qa.kind) ? "webhook smart home scene trigger"
                                : QuickActions.KIND_INPUT.equals(qa.kind) ? "hdmi input switch source"
                                : "game mode latency";
                        out.add(new Find.QuickItem(icon, qa.name, actionTag, kw, () -> {
                            closeFind();
                            if (QuickActions.KIND_WOL.equals(act.kind)) {
                                hud(R.drawable.ic_power, getString(R.string.wol_waking, act.name));
                            }
                            QuickActions.trigger(HomeActivity.this, act, (ok, msg) -> {
                                if (QuickActions.KIND_GAME.equals(act.kind)) applySetting("actions");
                                if (msg != null && !msg.isEmpty()) {
                                    hud(ok ? R.drawable.ic_check : R.drawable.ic_info, msg);
                                }
                            });
                        }));
                    }
                    out.add(new Find.QuickItem(R.drawable.ic_console, getString(R.string.game_mode), actionTag,
                            "game latency allm low lag", () -> {
                        closeFind();
                        boolean on = QuickActions.toggleGameMode(HomeActivity.this);
                        applySetting("actions");
                        hud(R.drawable.ic_console, getString(on ? R.string.game_mode_on : R.string.game_mode_off));
                    }));
                    String settingTag = getString(R.string.find_tag_setting);
                    out.add(new Find.QuickItem(R.drawable.ic_wifi, getString(R.string.wi_fi), settingTag,
                            "wifi wireless internet network", () -> {
                        closeFind();
                        openCc(false);
                        cc.showWifiSoon();
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_bluetooth, getString(R.string.bluetooth), settingTag,
                            "bluetooth headphones speaker remote pair", () -> {
                        closeFind();
                        openBluetooth();
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_bolt, getString(R.string.quick_actions), settingTag,
                            "quick actions wol wake webhook shortcuts", () -> {
                        closeFind();
                        openQuickActionsSheet();
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_bolt, getString(R.string.light_mode), settingTag,
                            "light mode speed performance fast smooth", () -> {
                        closeFind();
                        openSettings("home");
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_moon, getString(R.string.bedtime_schedule), settingTag,
                            "bedtime kids schedule sleep night", () -> {
                        closeFind();
                        openSettings("bedtime");
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_tune, getString(R.string.accessibility_section), settingTag,
                            "accessibility large text big font high contrast reduce motion", () -> {
                        closeFind();
                        openSettings("a11y");
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_phone, getString(R.string.open_companion_web), settingTag,
                            "phone companion qr organize web drop remote", () -> {
                        closeFind();
                        openSettings("drop");
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_moon, getString(R.string.sleep_timer), settingTag,
                            "sleep timer standby off", () -> {
                        closeFind();
                        openCc(false);
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_hide, getString(R.string.hidden_apps), settingTag,
                            "hidden apps hide unhide show", () -> {
                        closeFind();
                        openSettings("apps");
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_person, getString(R.string.profiles), settingTag,
                            "profiles who watching kids switch account", () -> {
                        closeFind();
                        openWho();
                    }));
                    out.add(new Find.QuickItem(R.drawable.ic_settings, getString(R.string.settings), settingTag,
                            "settings preferences configure aura", () -> {
                        closeFind();
                        openSettings();
                    }));
                }
                return out;
            }

            @Override
            public void openContinue(Continue.Item item, View from) {
                closeFind();
                if (item == null) return;
                View anchor = from != null ? from : findPanel;
                if (item.intent != null) {
                    launch(new Intent(item.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), anchor, item.title, null, item.pkg);
                } else if (item.pkg != null) {
                    AppRepo.App owner = find(item.pkg);
                    if (owner != null && owner.launch != null) launch(owner.launch, anchor, owner.label);
                }
            }

            @Override
            public void openWatch(Picks.Pick pick, View from) {
                closeFind();
                if (Prefs.watch(HomeActivity.this)) {
                    HomeActivity.this.openWatch();
                } else if (pick != null) {
                    Intent i = Picks.watch(HomeActivity.this, pick);
                    if (i != null) HomeActivity.this.open(i, from != null ? from : findPanel);
                }
            }
        });
        root.addView(findPanel, match());
        menu = new AppMenu(this, backdrop);
        // LOW draws no dim layer behind a menu: the tiles step back instead, all but the one it's for
        menu.behind = on -> {
            for (int k = 0; k < cells.size(); k++) {
                cells.get(k).setAlpha(on && k != gridAt ? Ui.LOW_MENU_ROWS : 1f);
            }
        };
        root.addView(menu, match());
        ask = new Ask(this, backdrop);
        root.addView(ask, match());
        quietVeil = new View(this) {
            // one flat colour: its fade needs no offscreen layer
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        quietVeil.setBackgroundColor(0xFF000000);
        quietVeil.setAlpha(0f);
        quietVeil.setVisibility(View.GONE);
        root.addView(quietVeil, match());
        buildHud();
        buildMoment();

        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> {
            onFocusMoved(newFocus);
            updateDockHint();
        });
    }

    private void buildGreeting() {
        greeting = new LinearLayout(this) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        greeting.setOrientation(LinearLayout.HORIZONTAL);
        greeting.setGravity(Gravity.CENTER_VERTICAL);
        hello = Ui.text(this, 21, Ui.semibold, 0xFFF7F4EE);
        hello.setMaxWidth(Ui.dp(Ui.isCompact() ? 202 : 390));
        hello.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hello.setIncludeFontPadding(true);
        hello.setLetterSpacing(-0.025f);
        Ui.lift(hello, 10);
        greeting.addView(hello, lp(WRAP, WRAP, 0, 0));
        page.addView(greeting, frame(WRAP, Ui.dp(40), Gravity.TOP | Gravity.START, Ui.dp(PAGE_X), Ui.dp(28), 0, 0));
    }

    /** The sky outside: the light now, the next sunrise or sunset, and the sun on its arc. */
    private void buildSky() {
        skyW = new Widget(this, backdrop);
        LinearLayout s = column(18, 15, 18, 12);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        skyKicker = Ui.caps(this, 7.5f, widgetGlow[0], 0.24f);
        head.addView(skyKicker, new LinearLayout.LayoutParams(0, WRAP, 1f));
        // the weather outside, once Open-Meteo has answered
        skyWx = ControlCenter.icon(this, R.drawable.ic_w_sun);
        skyWx.setColorFilter(0xFFFFFFFF);
        skyWx.setVisibility(View.GONE);
        head.addView(skyWx, new LinearLayout.LayoutParams(Ui.dp(14), Ui.dp(14)));
        skyTemp = Ui.text(this, 12, Ui.semibold, 0xF2FFFFFF);
        Ui.tabular(skyTemp);
        skyTemp.setVisibility(View.GONE);
        head.addView(skyTemp, lp(WRAP, WRAP, 5, 0));
        s.addView(head, lp(MATCH, WRAP, 0, 0));
        skyTitle = Ui.text(this, 20.5f, Ui.semibold, 0xFFF7F4EE);
        skyTitle.setIncludeFontPadding(true);
        skyTitle.setLetterSpacing(-0.02f);
        s.addView(skyTitle, lp(WRAP, WRAP, 0, 4));
        skyArc = new SkyArc(this);
        skyArc.setMinimumHeight(Ui.dp(24));
        LinearLayout.LayoutParams arcLp = new LinearLayout.LayoutParams(MATCH, 0, 1f);
        arcLp.topMargin = Ui.dp(6);
        s.addView(skyArc, arcLp);
        LinearLayout feet = new LinearLayout(this);
        skyRise = Ui.text(this, 9.5f, Ui.medium, 0x99FFFFFF);
        skySet = Ui.text(this, 9.5f, Ui.medium, 0x99FFFFFF);
        Ui.tabular(skyRise);
        Ui.tabular(skySet);
        Ui.shrinkToWidth(skyRise, 7.5f);
        Ui.shrinkToWidth(skySet, 7.5f);
        skySet.setGravity(Gravity.END);
        feet.addView(skyRise, new LinearLayout.LayoutParams(0, WRAP, 1f));
        feet.addView(skySet, new LinearLayout.LayoutParams(0, WRAP, 1f));
        s.addView(feet, lp(MATCH, WRAP, 0, 3));
        skyW.addView(s, match());
        skyW.onClick = this::openWeather;
        placeWidget(skyW, 0);
    }

    /** What you'll probably watch: your usual for this hour, else the last thing you opened. */
    private void buildForYou() {
        fyW = new Widget(this, backdrop);
        stack = new SmartStack(this, 26);
        stack.inlineVisible = () -> {
            Cell tile = inlineWidgets[1];
            if (tile == null || !resumed || !stackReady || editing || batchMode || ccOpen || overlayOpen()
                    || tile.card.isFocused() || !tile.isShown()) return false;
            int at = cells.indexOf(tile);
            return at >= 0 && rowsAway(at) == 0;
        };
        stack.listener = s -> {
            widgetGlow[1] = s.color;
            if (auroraTiles) fyW.aurora(s.color);
            if (getCurrentFocus() == fyW) bloom.setColor(s.color, 700);
            // on show during this visit: counted once, when you leave (see Taste)
            if (resumed && s.key != null && fyW.isShown()) shownThisVisit.add(s.key);
            if (stackReady) refreshInline(1);
        };
        fyW.addView(stack, match());
        fyW.onClick = () -> {
            SmartStack.Slide s = stack.current();
            if (s != null) openSlide(s, inlineWidgets[1] != null ? inlineWidgets[1].card : fyW);
        };
        placeWidget(fyW, 1);
    }

    /** Your day: time spent in apps, the one you spent it in, and how much memory is free. */
    private void buildToday() {
        tdW = new Widget(this, backdrop);
        LinearLayout d = column(18, 18, 18, 14);
        tdKicker = Ui.caps(this, 7.5f, 0xB3FFFFFF, 0.24f);
        tdKicker.setText(getString(R.string.today_2));
        tdKicker.setEllipsize(android.text.TextUtils.TruncateAt.END);
        d.addView(tdKicker, lp(MATCH, WRAP, 0, 0));
        tdValue = Ui.text(this, 30, Ui.semibold, 0xFFF7F4EE);
        Ui.tabular(tdValue);
        tdValue.setIncludeFontPadding(true);
        tdValue.setLetterSpacing(-0.03f);
        d.addView(tdValue, lp(WRAP, WRAP, 0, 0));
        tdSub = Ui.text(this, 10.5f, Ui.regular, 0xB3FFFFFF);
        tdSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Ui.shrinkToWidth(tdSub, 8.5f);
        d.addView(tdSub, lp(MATCH, WRAP, 0, 1));
        d.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));
        // internet used today, over Wi-Fi and Ethernet: worth watching on a phone's hotspot
        tdDataRow = new LinearLayout(this);
        tdDataRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView dl = Ui.caps(this, 6.5f, 0x8CFFFFFF, 0.24f);
        dl.setText(getString(R.string.data));
        tdDataRow.addView(dl, new LinearLayout.LayoutParams(0, WRAP, 1f));
        tdData = Ui.text(this, 9.5f, Ui.medium, 0xCCFFFFFF);
        Ui.tabular(tdData);
        Ui.shrinkToWidth(tdData, 8f);
        tdDataRow.addView(tdData);
        tdDataRow.setVisibility(View.GONE);
        d.addView(tdDataRow, lp(MATCH, WRAP, 0, 0));
        LinearLayout m = new LinearLayout(this);
        m.setGravity(Gravity.CENTER_VERTICAL);
        TextView ml = Ui.caps(this, 6.5f, 0x8CFFFFFF, 0.24f);
        ml.setText(getString(R.string.memory_2));
        m.addView(ml, new LinearLayout.LayoutParams(0, WRAP, 1f));
        tdMem = Ui.text(this, 9.5f, Ui.medium, 0xCCFFFFFF);
        Ui.tabular(tdMem);
        Ui.shrinkToWidth(tdMem, 8f);
        m.addView(tdMem);
        d.addView(m, lp(MATCH, WRAP, 0, 6));
        memory = new Meter(this);
        d.addView(memory, lp(MATCH, Ui.dp(4), 0, 6));
        tdW.addView(d, match());
        tdW.onClick = () -> openCc(false);
        placeWidget(tdW, 2);
    }

    // ---- quick hub (living room companion) -----------------------------------------------------

    /** The two cards beside the stack: the second is the first's companion, on show whenever both have something to say. */
    private Widget moreW;
    private final SmartStack[] beside = new SmartStack[2];
    private final int[] besideGlow = {DAY_GLOW, DAY_GLOW};
    /** How many of them have a card: both have a place until Home's first answer is in. */
    private int besideOn = 2;
    /** Apps in the order they were last open, with when: they fill a place nothing to watch has taken. */
    private volatile java.util.LinkedHashMap<String, Long> lately;

    /**
     * Recent: what comes after the stack's own card, each on a card of its own, so what you're partway
     * through or last opened is one press away instead of waiting its turn in the stack.
     */
    private void buildHub() {
        hubW = new Widget(this, backdrop);
        moreW = new Widget(this, backdrop);
        for (int i = 0; i < 2; i++) {
            final Widget w = i == 0 ? hubW : moreW;
            final int at = i;
            SmartStack s = beside[i] = new SmartStack(this, 26, true);
            s.listener = c -> {
                besideGlow[at] = c.color;
                if (at == 0) widgetGlow[3] = c.color;
                if (auroraTiles) w.aurora(c.color);
                if (resumed && c.key != null && w.isShown()) shownThisVisit.add(c.key);
            };
            w.addView(s, match());
            w.onClick = () -> {
                SmartStack.Slide c = s.current();
                if (c == null) {
                    // a kids' profile has no All Apps, here as elsewhere
                    if (!Profiles.kids(this)) openAllApps();
                } else openSlide(c, at == 0 && inlineWidgets[3] != null ? inlineWidgets[3].card : w);
            };
        }
        placeWidget(hubW, 3);
        page.addView(moreW, frame(Ui.dp(WIDGET_W[3]), Ui.dp(WIDGET_H), Gravity.TOP | Gravity.START,
                Ui.dp(PAGE_X), Ui.dp(WIDGET_Y), 0, 0));
        moreW.setVisibility(View.GONE);
        moreW.onLongClick = () -> openWidgetMenu(moreW);
    }

    /** Which of the widgets this is; the companion card belongs to Recent. */
    private int idOf(Widget w) {
        if (w == moreW) return 3;
        for (int i = 0; i < allWidgets.length; i++) if (allWidgets[i] == w) return i;
        return -1;
    }

    /** The card on show on a widget that shows cards, or null. */
    private SmartStack.Slide cardOn(Widget w) {
        SmartStack s = w == fyW ? stack : w == hubW ? beside[0] : w == moreW ? beside[1] : null;
        return s == null ? null : s.current();
    }

    private void openSlide(SmartStack.Slide s, View from) {
        if (s.action != null) {
            s.action.run();
            return;
        }
        if (s.intent == null) return;
        launch(s.intent, from, s.label, null, s.programmePackage);
        final String key = s.key;
        final Context app = getApplicationContext();
        worker.execute(() -> Taste.opened(app, key));
        shownThisVisit.remove(key);
    }

    /** Deals the cards out: the first to the stack, the next two beside it, and the rest wait in the stack. */
    private List<SmartStack.Slide> deal(List<SmartStack.Slide> all, long now) {
        List<SmartStack.Slide> rest = new ArrayList<>(all), side = new ArrayList<>();
        Set<String> hidden = Prefs.hiddenWidgets(this);
        boolean led = !hidden.contains(WIDGET_IDS[1]) || !HomeShortcut.id(this).isEmpty();
        int want = hidden.contains(WIDGET_IDS[3]) ? 0 : amongApps(3) ? 1 : 2;
        while (side.size() < want && rest.size() > (led ? 1 : 0)) side.add(rest.remove(led ? 1 : 0));
        java.util.LinkedHashMap<String, Long> apps = lately;
        if (side.size() < want && apps != null && Prefs.on(this, Prefs.STACK_APPS)) {
            Set<String> dealt = new HashSet<>();
            for (SmartStack.Slide s : all) if (s.key != null) dealt.add(s.key);
            for (Map.Entry<String, Long> e : apps.entrySet()) {
                if (side.size() >= want) break;
                AppRepo.App a = watchable(e.getKey()) && HomeKeys.allowed(this, e.getKey()) ? find(e.getKey()) : null;
                if (a != null && dealt.add(Taste.app(a.pkg))) {
                    side.add(appSlide(a, getString(R.string.jump_back_in), getString(R.string.opened_ago, Habits.ago(now - e.getValue()))));
                }
            }
        }
        for (int i = 0; i < 2; i++) {
            beside[i].setSlides(i < side.size() ? Collections.singletonList(side.get(i)) : Collections.emptyList());
        }
        // a card keeps its place while it has the focus, whatever came in meanwhile
        int on = side.size();
        if (zone == WIDGETS && moreW.isFocused()) on = 2;
        else if (zone == WIDGETS && hubW.isFocused()) on = Math.max(1, on);
        if (on != besideOn) {
            besideOn = on;
            layoutWidgets(true);
            if (zone == WIDGETS) widgetAt = Math.max(0, widgets.indexOf(getCurrentFocus()));
        }
        refreshInline(3);
        return rest;
    }

    // ---- listening -----------------------------------------------------------------------------

    /** What is playing now, for photo mode's own quiet bar. Home itself shows no player. */
    private MediaWatch.Playing listening;

    private final Runnable listen = this::updateListening;

    /**
     * Something started, changed or stopped playing. Home stays as it is: a film just left still
     * says it is playing for a few seconds, and a card for it took the widgets' place meanwhile.
     * Quick controls and photo mode have the player.
     */
    private void updateListening() {
        if (isDestroyed()) return;
        MediaWatch.Playing p = MediaWatch.now(this);
        boolean live = p != null && p.controller != null;
        listening = live && p.playing ? p : null;
        // in photo mode: a song that starts brings its bar; one that stops takes it away
        if (photo) {
            if (listening != null) photoMusic(true);
            else if (photoMusic != null || scene != null) photoMusic(false);
        }
        if (cc != null) cc.music(live ? p : null);
        refreshDaily(HomeArrangement.DAILY_AUDIO);
        // the song changed (or paused, or its cover came) while the app previews show it: they were
        // only made again when focus moved, so the last song stayed on its card. Made again in place
        String song = live && Watched.listening(this, p.pkg) ? p.pkg + "|" + p.title + "|" + p.playing + "|" + (p.art != null) : null;
        if (!java.util.Objects.equals(song, shelfSong)) {
            shelfSong = song;
            String on = shelf.shownFor();
            if (on != null && zone == GRID) {
                shelfWanted = on;
                handler.removeCallbacks(shelfLoad);
                handler.post(shelfLoad);
            }
        }
    }

    private void placeWidget(Widget w, int i) {
        page.addView(w, frame(Ui.dp(WIDGET_W[i]), Ui.dp(WIDGET_H), Gravity.TOP | Gravity.START,
                Ui.dp(PAGE_X), Ui.dp(WIDGET_Y), 0, 0));
        allWidgets[i] = w;
        w.onLongClick = () -> openWidgetMenu(w);
    }

    private int widgetRowWidth() {
        return Ui.isCompact() ? Math.min(WIDGET_ROW, Ui.clampW(WIDGET_ROW)) : WIDGET_ROW;
    }

    /** Planned width in px for widget {@code w} (LayoutParams reflects post-layoutWidgets width immediately). */
    private int widgetPx(Widget w, int idx) {
        if (w != null && w.getLayoutParams() != null && w.getLayoutParams().width > 0) return w.getLayoutParams().width;
        if (w != null && w.getWidth() > 0) return w.getWidth();
        return Ui.dp(WIDGET_W[idx]);
    }

    /**
     * The widgets you keep, in your order, sharing the row in proportion to their natural widths:
     * hide one and the others widen to fill its place. With {@code animate}, they glide there.
     */
    /** The widget stands among the apps, not above them: on Home now, or behind a clean category tab. */
    private boolean amongApps(int id) {
        return inlineWidgets[id] != null || cleanTab() && !paged && supportsSizes() && !Profiles.kids(this)
                && prefs.contains(HomeArrangement.POSITION[id]);
    }

    private void layoutWidgets(boolean animate) {
        int rowW = widgetRowWidth();
        List<Integer> shown = new ArrayList<>();
        Set<String> hidden = Prefs.hiddenWidgets(this);
        List<Integer> order = Prefs.widgetOrder(this);
        if (widgetsOnHome()) {
            for (int i : order) if (!amongApps(i) && !hidden.contains(WIDGET_IDS[i])) shown.add(i);
        }
        if (!amongApps(1) && !HomeShortcut.id(this).isEmpty()) {
            shown.remove(Integer.valueOf(1));
            shown.add(0, 1);
        }
        List<Widget> row = new ArrayList<>();
        for (int i : shown) {
            // nothing for Recent to show: the others have the row, unless it's all there is
            if (i != 3) row.add(allWidgets[i]);
            else if (besideOn > 0 || shown.size() == 1) row.add(hubW);
            if (i == 3 && besideOn > 1) row.add(moreW);
        }
        float natural = 0;
        for (Widget w : row) natural += WIDGET_W[idOf(w)];
        float k = (rowW - WIDGET_GAP * Math.max(0, row.size() - 1)) / Math.max(1f, natural), x = 0;
        Set<Widget> was = new HashSet<>();
        for (Widget w : widgets) if (w.getVisibility() == View.VISIBLE) was.add(w);
        for (Widget w : allWidgets) if (!row.contains(w)) w.setVisibility(View.GONE);
        if (!row.contains(moreW)) moreW.setVisibility(View.GONE);
        widgets.clear();
        for (int n = 0; n < row.size(); n++) {
            Widget w = row.get(n);
            int i = idOf(w);
            FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) w.getLayoutParams();
            int before = l.leftMargin;
            widgetX[n] = x;
            widgetW[n] = WIDGET_W[i] * k;
            l.leftMargin = Ui.dp(pageX() + x);
            l.topMargin = Ui.dp(dock ? gridY() - 18 - 22 - WIDGET_H : WIDGET_Y);
            l.width = Ui.dp(widgetW[n]);
            w.setLayoutParams(l);
            w.setVisibility(View.VISIBLE);
            if (animate && was.contains(w) && before != l.leftMargin) {
                w.setTranslationX(before - l.leftMargin);
                w.animate().translationX(0f).setDuration(520).setStartDelay(0).setInterpolator(Ui.EMPHASIZED).start();
            }
            widgets.add(w);
            x += widgetW[n] + WIDGET_GAP;
        }
        widgetAt = widgets.isEmpty() ? 0 : Math.max(0, Math.min(widgets.size() - 1, widgetAt));
        // a hidden Smart Stack stops turning its pages
        if (stack != null && !stackOnHome()) stack.stop();
        else if (stack != null && resumed && Prefs.on(this, Prefs.STACK_AUTO)) stack.start();
        handler.removeCallbacks(catchUp);
        handler.post(catchUp);
    }

    /** The Smart Stack is on show, above the apps or among them. */
    private boolean stackOnHome() {
        return fyW.getVisibility() == View.VISIBLE || inlineWidgets[1] != null;
    }

    /** Widgets above the apps: always in the Aura style, in the tvOS style only when asked for. */
    private boolean widgetsOnHome() {
        return !dock || Prefs.dockWidgets(this) || !HomeShortcut.id(this).isEmpty();
    }

    /** Where the grid starts from the left: beside the sidebar, or centred on the screen in the tvOS style. */
    private int pageX() {
        if (Ui.isCompact()) return Math.max(16, Ui.insetLeft + 16);
        return dock ? (960 - WIDGET_ROW) / 2 : PAGE_X;
    }

    /** Where the first row of apps sits: under the widgets, or low on the screen on the dock with the second row peeking below. */
    private int gridY() {
        return dock ? 514 - ROW_H : GRID_Y - headerSpace() - gridLift() - tabLift();
    }

    /** With no category tabs between the widgets and the apps, the apps come up to where the tabs would be. */
    private int tabLift() {
        return !dock && homeTab == null ? 38 : 0;
    }

    /**
     * Paged home never scrolls: on a 540 dp screen (most 1080p TVs) its two rows move up by what the second
     * row's name needs, or the screen's edge cuts the name off. Taller screens need nothing.
     */
    private int gridLift() {
        if (dock || !paged || compactHeader) return 0;
        float screen = root.getHeight() > 0 ? root.getHeight() / Ui.density : Ui.screenHdp;
        return Math.round(Ui.clamp(GRID_Y - tabLift() + ROW_H + TILE_H + 34 - (screen - 6), 0f, 14f));
    }


    /**
     * The home screen's style, from Settings: the Aura style (sidebar, widgets, then apps), or the
     * tvOS style, apps alone on a frosted dock with the photograph filling the screen above them,
     * the clock and Control Center's button top right, the sidebar hidden unless wanted.
     */
    private void applyLayout() {
        dock = Prefs.tvos(this);
        applyHomeGlass();
        sideHidden = dock && !Prefs.dockSidebar(this);
        int aura = dock ? View.GONE : View.VISIBLE;
        greeting.setVisibility(aura);
        if (stickyTopScrim != null) {
            if (dock) stickyTopScrim.setAlpha(0f);
            stickyTopScrim.setVisibility(dock ? View.GONE : Ui.light && stickyTopScrim.getAlpha() == 0f ? View.INVISIBLE : View.VISIBLE);
        }
        feather();
        if (dock) {
            homeTabs.setVisibility(View.GONE);
            if (homeTabBar != null) homeTabBar.setVisibility(View.GONE);
        }
        layoutWidgets(false);
        dockGlass.setVisibility(dock ? View.VISIBLE : View.GONE);
        dockGlass.setAlpha(1f);
        syncWallLogo();
        updateDockHint();
        for (Pad b : tops) {
            b.setVisibility(dock ? View.VISIBLE : View.GONE);
            b.setAlpha(1f);
        }
        FrameLayout.LayoutParams sl = (FrameLayout.LayoutParams) status.getLayoutParams();
        sl.rightMargin = Ui.dp(dock ? 40 + tops.size() * (40 + 10) : 40);
        status.setLayoutParams(sl);
        sidebar.setVisibility(sideHidden ? View.GONE : View.VISIBLE);
        sideShown(!dock, false);
        topShown(!dock, false);
        refreshProfileIdentity();
        if (zone == WIDGETS || zone == TOP && !dock || zone == SIDE && sideHidden) zone = contentZone = GRID;
        placeDock();
        positionHomeTabs(scrollY + giveY);
        if (cc != null) cc.top(dock);
        if (scrim != null) {
            scrim.setCinemaMode(tvosCinema());
            scrim.setPureBlack(Prefs.on(this, Prefs.BLACK));
        }
        syncBloomVisibility();
        if (backdrop != null) {
            backdrop.setSteadyDefocus(steadyHomeDefocus());
            if (!racked && !introPending && splash == null) backdrop.setDefocus(homeDefocus(), 400);
        }
        syncTvosAerial();
    }

    private void applyHomeGlass() {
        lightHomeGlass = Prefs.lightHomeGlass(this);
        if (dockGlass != null) dockGlass.setLightSurface(lightHomeGlass);
        if (sidebar != null) sidebar.setLightSurface(lightHomeGlass);
        if (status != null) status.setLightSurface(lightHomeGlass);
        if (homeTabs != null) homeTabs.setLightSurface(lightHomeGlass);
        for (Pad b : tops) if (b != null) b.setLightSurface(lightHomeGlass);
        for (Widget w : allWidgets) if (w != null) w.setLightSurface(lightHomeGlass);
        if (moreW != null) moreW.setLightSurface(lightHomeGlass);
        for (Cell cell : cells) cell.card.setLightHomeGlass(lightHomeGlass);
    }

    /** The dock's glass and the Top Shelf's place follow the first row (its height changes with the app size). */
    private void placeDock() {
        int px = pageX(), y = gridY();
        FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) dockGlass.getLayoutParams();
        l.leftMargin = Ui.dp(px - 18);
        l.topMargin = Ui.dp(y - 18);
        String nm = Prefs.nameMode(this);
        l.width = Ui.dp(COLS * TILE_W + (COLS - 1) * GAP + 36);
        l.height = Ui.dp(TILE_H + ("focus".equals(nm) || "always".equals(nm) ? 58 : 36));
        dockGlass.setLayoutParams(l);
        FrameLayout.LayoutParams s = (FrameLayout.LayoutParams) shelf.getLayoutParams();
        s.leftMargin = Ui.dp(px);
        s.topMargin = Ui.dp(dock ? y - 18 - 22 - WIDGET_H : WIDGET_Y);
        shelf.setLayoutParams(s);
        if (pageDots != null) {
            FrameLayout.LayoutParams dl = (FrameLayout.LayoutParams) pageDots.getLayoutParams();
            dl.leftMargin = Ui.dp(px);
            pageDots.setLayoutParams(dl);
        }

    }

    /** The tvOS style's sidebar: out of sight to the left until it has focus. */
    private void sideShown(boolean in, boolean animate) {
        if (in == sideIn && animate) return;
        sideIn = in;
        sidebar.animate().cancel();
        float a = in ? 1f : 0f, x = in ? 0f : -Ui.dpf(30);
        if (!animate) {
            sidebar.setAlpha(a);
            sidebar.setTranslationX(x);
            return;
        }
        sidebar.animate().alpha(a).translationX(x).setStartDelay(0)
                .setDuration(Perf.light(this) ? (in ? Ui.LOW_FOCUS_IN : Ui.CLOSE) : (in ? 340 : 260))
                .setInterpolator(Ui.EMPHASIZED).start();
    }

    /** Find, All Apps, Settings and Control Center as round glass buttons, top right beside the clock, as on Apple TV. */
    private void buildTopCc() {
        // Settings has its own button: with the sidebar hidden, Control Center's Settings is Android's
        topCc = topButton(R.drawable.ic_tune, R.string.control_center_2, 40, () -> openCc(false));
        topSettings = topButton(R.drawable.ic_settings, R.string.settings, 40 + 50, this::openSettings);
        topApps = topButton(R.drawable.ic_apps, R.string.cat_all_apps, 40 + 2 * 50, () -> {
            if (!Profiles.kids(this)) openAllApps();
        });
        topFind = topButton(R.drawable.ic_search, R.string.find_an_app, 40 + 3 * 50, () -> openFind(""));
        tops.add(topFind);
        tops.add(topApps);
        tops.add(topSettings);
        tops.add(topCc);
        TextView hint = Ui.text(this, 11, Ui.medium, 0xFFFFFFFF);
        hint.setText(R.string.back_to_view_wallpaper);
        hint.setGravity(Gravity.CENTER);
        hint.setSingleLine(false);
        hint.setPadding(Ui.dp(14), Ui.dp(5), Ui.dp(14), Ui.dp(5));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0xE60C0E12);
        pill.setCornerRadius(Ui.dpf(18));
        hint.setBackground(pill);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setVisibility(View.GONE);
        tvosHint = hint;
        home.addView(hint, frame(WRAP, WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Ui.dp(24), 0, 0));
    }

    private boolean canShowDockHint() {
        return dock && resumed && !photo && !quietScreen && !ccOpen && !editing && !batchMode
                && home.getVisibility() == View.VISIBLE && splash == null && !overlayOpen()
                && (speedSheet == null || !speedSheet.isOpen())
                && zone == GRID && scrollTarget == 0f && gridAt >= 0 && gridAt < cells.size()
                && getCurrentFocus() == cells.get(gridAt).card && rowOf(gridAt) == 0;
    }

    private void updateDockHint() {
        if (tvosHint == null) return;
        handler.removeCallbacks(showDockHint);
        if (!canShowDockHint()) {
            handler.removeCallbacks(hideDockHint);
            if (tvosHint.getVisibility() == View.VISIBLE && !dockHintLeaving) fadeDockHint(false);
        } else if (!dockHintShown) {
            handler.postDelayed(showDockHint, Math.max(400L, introUntil - SystemClock.uptimeMillis()));
        }
    }

    private void showDockHint() {
        if (dockHintShown || !canShowDockHint()) return;
        dockHintShown = true;
        fadeDockHint(true);
        int duration = 4500;
        if (Build.VERSION.SDK_INT >= 29) {
            AccessibilityManager a11y = getSystemService(AccessibilityManager.class);
            if (a11y != null) duration = a11y.getRecommendedTimeoutMillis(duration, AccessibilityManager.FLAG_CONTENT_TEXT);
        }
        handler.postDelayed(hideDockHint, duration);
    }

    /** The wallpaper hint drifts in from above and fades away, as the rest of home does. */
    private void fadeDockHint(boolean in) {
        tvosHint.animate().cancel();
        dockHintLeaving = !in;
        if (in) {
            tvosHint.setAlpha(0f);
            tvosHint.setTranslationY(Ui.calm() ? 0f : -Ui.dpf(6));
            tvosHint.setVisibility(View.VISIBLE);
            tvosHint.animate().alpha(1f).translationY(0f).setStartDelay(0)
                    .setDuration(Ui.light ? Ui.LOW_FOCUS_IN : 320).setInterpolator(Ui.SOFT).start();
        } else {
            tvosHint.animate().alpha(0f).setStartDelay(0).setDuration(Ui.light ? Ui.CLOSE : 240).setInterpolator(Ui.SOFT)
                    .withEndAction(dockHintGone).start();
        }
    }

    /** In the tvOS style, the top-right status pill and buttons stay out of sight until focus moves up to them. */
    private void topShown(boolean in, boolean animate) {
        if (in == topIn && animate) return;
        topIn = in;
        float a = in ? 1f : 0f;
        for (View v : new View[]{status, topFind, topApps, topSettings, topCc}) {
            if (v == null) continue;
            v.animate().cancel();
            if (!animate) v.setAlpha(a);
            else v.animate().alpha(a).setStartDelay(0)
                    .setDuration(Perf.light(this) ? (in ? Ui.LOW_FOCUS_IN : Ui.CLOSE) : (in ? 280 : 220))
                    .setInterpolator(Ui.SOFT).start();
        }
    }

    /** A round button of the tvOS top bar: an icon alone, so its name is what TalkBack says. */
    private Pad topButton(int icon, int name, int right, Runnable run) {
        Pad b = new Pad(this, backdrop, 20, 0.26f);
        b.setContentDescription(getString(name));
        b.frost = 0.06f;
        b.focusScale = Ui.FOCUS_SCALE_CONTROL;
        ImageView iv = b.tint(ControlCenter.icon(this, icon), 1f);
        b.addView(iv, frame(Ui.dp(17), Ui.dp(17), Gravity.CENTER, 0, 0, 0, 0));
        b.onClick = run;
        b.setVisibility(View.GONE);
        home.addView(b, frame(Ui.dp(40), Ui.dp(40), Gravity.TOP | Gravity.END, 0, Ui.dp(26), Ui.dp(right), 0));
        return b;
    }

    /**
     * Who's watching, over the home screen. Anything else open closes first: left beneath, it kept
     * the remote's keys. Back returns to where you were.
     */
    private void openWho() {
        if (who.isOpen() || welcome != null) return;
        if (switcher.isOpen()) closeSwitcher();
        if (ccOpen) closeCc(false);
        if (settings.isOpen()) closeSettings();
        closeOverlays();
        if (editing) cancelEdit();
        stopPreview();
        beforeWho = getCurrentFocus();
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        who.open();
        syncTvosAerial();
        handler.postDelayed(() -> {
            if (who.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
        }, 340);
    }

    /** {@code back}: nothing chosen, so focus returns to where it was. */
    private void closeWho(boolean back) {
        if (!who.isOpen()) return;
        who.close();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        View before = beforeWho;
        beforeWho = null;
        if (back && before != null && before.isShown()) before.requestFocus();
        else if (back) focusGrid(gridAt);
        wake();
        syncBackdrop();
    }

    /** The Sky widget, opened: the weather now, today's sun, the next hours and the week. */
    private void openWeather() {
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        boolean on = Prefs.on(this, Prefs.WEATHER);
        weatherSheet.open(on);
        syncTvosAerial();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        handler.postDelayed(() -> {
            if (weatherSheet.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
        }, 300);
        // a reading over the hour old (or the week not fetched yet) comes now, and the card follows
        if (on) {
            final Context app = getApplicationContext();
            weatherWorker.execute(() -> {
                if (Weather.refresh(app)) runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    showWeather();
                    refreshWidgets(false);
                });
            });
        }
    }

    // ---- the News widget ---------------------------------------------------------------------

    private static final int NEWS_MS = 9_000, NEWS_READING_MS = 15_000, NEWS_LIGHT_MS = 16_000;

    private Cell newsCell() {
        return dailyWidgets[HomeArrangement.DAILY_NEWS - HomeArrangement.HEADER_COUNT];
    }

    private NewsDesk headlines() {
        if (headlines == null) headlines = new NewsDesk(this, () -> {
            if (isDestroyed()) return;
            refreshDaily(HomeArrangement.DAILY_NEWS);
            if (gallery != null) gallery.refresh(HomeArrangement.DAILY_NEWS);
            turnNews();
        });
        return headlines;
    }

    /** The next story comes by itself: sooner when you're elsewhere on Home, later while it's the tile in focus. */
    private void turnNews() {
        handler.removeCallbacks(newsTurn);
        newsTurning = false;
        Cell cell = newsCell();
        if (cell == null || !resumed || !Prefs.on(this, News.AUTO)) return;
        newsTurning = true;
        handler.postDelayed(newsTurn, cell.card.isFocused() ? NEWS_READING_MS : Ui.light ? NEWS_LIGHT_MS : NEWS_MS);
    }

    private boolean newsTurning;
    private final android.graphics.Rect newsVisRect = new android.graphics.Rect();
    private final Runnable newsTurn = () -> {
        newsTurning = false;
        Cell cell = newsCell();
        if (cell == null || !resumed) return;
        boolean seen = !photo && !editing && !batchMode && !ccOpen && !overlayOpen()
                && cell.card.isShown() && cell.card.getGlobalVisibleRect(newsVisRect);
        if (seen) headlines().move(1);
        turnNews();
    };

    /** Newer stories when those on show are old, and the tile turning. */
    private void checkNews() {
        if (newsCell() == null || Profiles.kids(this)) return;
        headlines().check();
        if (!newsTurning) turnNews();
    }

    private void openHeadlines() {
        NewsDesk d = headlines();
        if (d.stories().isEmpty()) {
            d.check();
            hud(R.drawable.ic_news, getString(d.none() ? R.string.news_offline : R.string.news_loading));
            return;
        }
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        newsSheet.open(d.place(), d.stories(), d.at());
        syncTvosAerial();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        handler.postDelayed(() -> {
            if (newsSheet.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
        }, 300);
    }

    private void closeHeadlines() {
        if (newsSheet == null || !newsSheet.isOpen()) return;
        // the tile goes on from the story just read
        NewsDesk d = headlines();
        if (newsSheet.shown() < d.stories().size()) d.move(newsSheet.shown() - d.at());
        newsSheet.close();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        focusGrid(gridAt);
        wake();
        syncBackdrop();
        turnNews();
    }

    private void closeWeather() {
        if (!weatherSheet.isOpen()) return;
        weatherSheet.close();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        if (skyW.getVisibility() == View.VISIBLE) skyW.requestFocus();
        else focusGrid(gridAt);
        wake();
        syncBackdrop();
    }

    private int glowOf(Widget w) {
        if (w == moreW) return besideGlow[1];
        int id = idOf(w);
        return id < 0 ? DAY_GLOW : widgetGlow[id];
    }

    /** Recomputes whether SmartStack should pause auto-flipping (focus, overlays, photo mode, or Light rest). */
    private void syncStackHold() {
        if (stack == null) return;
        stack.hold(getCurrentFocus() == fyW || inlineWidgets[1] != null && inlineWidgets[1].card.hasFocus()
                || overlayOpen() || ccOpen || photo
                || racked || !dashboard);
    }

    /** The hairline between the bar's two pairs of icons. */
    private View sideRule;

    /**
     * The bar is made of what the app tiles are made of: a glass rail beside glass tiles, and beside
     * solid ones no pane at all, its icons standing on the photograph as the clock does. In the tvOS
     * style it slides in over the apps, so it keeps its pane.
     */
    private void dressSidebar(String style) {
        boolean bare = !dock && !style.equals("glass");
        if (sidebar.bare == bare) return;
        sidebar.bare = bare;
        sideRule.setVisibility(bare ? View.GONE : View.VISIBLE);
        for (Pad p : side) {
            android.graphics.drawable.GradientDrawable shade = null;
            if (bare) {
                // a breath of dark under each, for white icons over a bright sky
                shade = new android.graphics.drawable.GradientDrawable();
                shade.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
                shade.setGradientRadius(Ui.dpf(21));
                shade.setColors(new int[]{0x59000000, 0x2E000000, 0x00000000});
            }
            p.setBackground(shade);
        }
        sidebar.invalidate();
    }

    /** The bar of four icons on the left; see {@link #dressSidebar}. */
    private void buildSidebar() {
        sidebar = new GlassFrame(this, backdrop, 19, 0.3f);
        sidebar.frost = 0.06f;
        sidebar.setClipContent(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(0, Ui.dp(8), 0, Ui.dp(8));
        col.setClipChildren(false);
        col.setClipToPadding(false);
        // four things, each said by its icon alone: the apps are a press to the right, the photograph
        // has the screen with Up past the top of the page, and Watch is a tile among the apps
        addSide(col, R.drawable.ic_search, getString(R.string.find_an_app), () -> openFind(""));
        addSide(col, R.drawable.ic_hdmi, getString(R.string.inputs_2), () -> openCc(true));
        LinearLayout.LayoutParams rl = lp(Ui.dp(22), Ui.hair(), 0, 10);
        rl.bottomMargin = Ui.dp(4);
        sideRule = Ui.rule(this, 0x33FFFFFF);
        col.addView(sideRule, rl);
        addSide(col, R.drawable.ic_tune, getString(R.string.control_center_2), () -> openCc(false));
        addSide(col, R.drawable.ic_settings, getString(R.string.settings), this::openSettings);
        // a small red dot on Settings while a new version of Aura waits, as on iOS
        updateDot = redDot(this);
        ((FrameLayout) side.get(side.size() - 1)).addView(updateDot, frame(Ui.dp(8), Ui.dp(8), Gravity.TOP | Gravity.END, 0, Ui.dp(6), Ui.dp(6), 0));
        sidebar.addView(col, new FrameLayout.LayoutParams(MATCH, WRAP));
        home.addView(sidebar, frame(Ui.dp(58), WRAP, Gravity.START | Gravity.CENTER_VERTICAL, Ui.dp(22), 0, 0, 0));
    }

    private View updateDot;

    /** The small red notification dot, with a hairline ring so it reads on any colour. */
    static View redDot(Context c) {
        View d = new View(c);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(0xFFFF453A);
        g.setStroke(Math.max(1, Ui.hair()), 0x66000000);
        d.setBackground(g);
        d.setVisibility(View.GONE);
        return d;
    }

    /** The dot follows whether a new version is waiting and unseen; the message comes once per version. */
    private void showUpdate() {
        handler.removeCallbacks(tellUpdate);
        updateDot.setVisibility(Updater.unseen(this) ? View.VISIBLE : View.GONE);
        if (Updater.pending(this) != null) handler.postDelayed(tellUpdate, 2500);
    }

    /**
     * The one-time message, shown only when it can really be seen: after the boot screen, on the
     * home screen itself. Until then it waits, and only a message actually shown counts as told.
     */
    private final Runnable tellUpdate = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            if (splash != null || ccOpen || settings.isOpen() || photo) {
                handler.postDelayed(this, 2000);
                return;
            }
            String v = Updater.pending(HomeActivity.this);
            if (v != null && Updater.tellOnce(HomeActivity.this)) {
                showHud(R.drawable.ic_bolt, getString(R.string.aura_version_is_out_settings, v), 5000);
            }
        }
    };

    /** One of the rail's icons; {@code label} is what TalkBack says for it. */
    private void addSide(LinearLayout col, int iconRes, String label, Runnable action) {
        Pad p = new Pad(this, null, 21, 0f);
        p.plainColor = 0x00FFFFFF;
        p.edgeLight = false;
        p.focusScale = Ui.FOCUS_SCALE_CONTROL;
        p.setContentDescription(label);
        p.addView(p.tint(ControlCenter.icon(this, iconRes), 1f), frame(Ui.dp(19), Ui.dp(19), Gravity.CENTER, 0, 0, 0, 0));
        p.onClick = action;
        col.addView(p, lp(Ui.dp(42), Ui.dp(42), 0, side.isEmpty() ? 0 : 6));
        side.add(p);
    }

    /** Updates the status-pill profile avatar badge and personalized greeting. */
    private void refreshProfileIdentity() {
        Profiles.Profile p = Profiles.active(this);
        String name = p.name != null ? p.name.trim() : "";
        String initial = name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(Locale.getDefault());
        if (stProfile != null && stProfileBg != null) {
            setIfChanged(stProfile, initial);
            stProfileBg.setColor(Ui.mix(p.color, 0xFF141820, 0.18f));
            boolean showBadge = !dock || Profiles.count(this) > 1;
            int vis = showBadge ? View.VISIBLE : View.GONE;
            stProfile.setVisibility(vis);
            if (stProfileRule != null) stProfileRule.setVisibility(vis);
        }
    }

    private void buildStatus() {
        status = new GlassFrame(this, backdrop, 20, 0.26f);
        status.bare = true;
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, 0, 0, 0);
        stProfile = Ui.text(this, 10f, Ui.bold, 0xFFFFFFFF);
        stProfile.setIncludeFontPadding(false);
        stProfile.setGravity(Gravity.CENTER);
        stProfileBg = new GradientDrawable();
        stProfileBg.setShape(GradientDrawable.OVAL);
        stProfileBg.setColor(0xFF6E8BFF);
        stProfileBg.setStroke(Math.max(1, Ui.dp(0.75f)), 0x4DFFFFFF);
        stProfile.setBackground(stProfileBg);
        LinearLayout.LayoutParams pfl = new LinearLayout.LayoutParams(Ui.dp(22), Ui.dp(22));
        r.addView(stProfile, pfl);
        stProfileRule = new View(this);
        r.addView(stProfileRule, new LinearLayout.LayoutParams(Ui.dp(14), 1));
        stWifi = ControlCenter.icon(this, R.drawable.ic_wifi);
        stWifi.setColorFilter(0xFFFFFFFF);
        r.addView(stWifi, new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15)));
        stBt = ControlCenter.icon(this, R.drawable.ic_bluetooth);
        stBt.setColorFilter(0xFFFFFFFF);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15));
        bl.leftMargin = Ui.dp(10);
        r.addView(stBt, bl);
        // a VPN carrying the TV's traffic: a small shield beside them, only while it's on
        stVpn = ControlCenter.icon(this, R.drawable.ic_vpn);
        stVpn.setColorFilter(0xFFFFFFFF);
        stVpn.setVisibility(View.GONE);
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15));
        vl.leftMargin = Ui.dp(10);
        r.addView(stVpn, vl);
        r.addView(new View(this), new LinearLayout.LayoutParams(Ui.dp(14), 1));
        // the weather outside, once Open-Meteo has answered
        stWx = ControlCenter.icon(this, R.drawable.ic_w_sun);
        stWx.setColorFilter(0xFFFFFFFF);
        stWx.setVisibility(View.GONE);
        r.addView(stWx, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
        stTemp = Ui.text(this, 14, Ui.medium, 0xE6FFFFFF);
        Ui.lift(stTemp, 6);
        Ui.tabular(stTemp);
        stTemp.setVisibility(View.GONE);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(WRAP, WRAP);
        tl.leftMargin = Ui.dp(7);
        tl.rightMargin = Ui.dp(14);
        r.addView(stTemp, tl);
        dateLine = Ui.text(this, 14, Ui.medium, 0xE6FFFFFF);
        Ui.lift(dateLine, 6);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(WRAP, WRAP);
        dl.rightMargin = Ui.dp(14);
        r.addView(dateLine, dl);
        stTime = Ui.text(this, 18, Ui.semibold, 0xFFFFFFFF);
        Ui.lift(stTime, 8);
        Ui.tabular(stTime);
        r.addView(stTime);
        status.addView(r, new FrameLayout.LayoutParams(WRAP, MATCH));
        home.addView(status, frame(WRAP, Ui.dp(40), Gravity.TOP | Gravity.END, 0, Ui.dp(28), Ui.dp(40), 0));

        buildWallLogo();
    }

    // ---- the film's title over its picture ---------------------------------------------------

    private FrameLayout wallLogo;
    private ImageView wallLogoArt;
    private String wallLogoPath = "";
    private android.graphics.Bitmap wallLogoBmp, wallLogoPending;
    private boolean wallLogoHasPending;

    /**
     * A film or series on the wall (Movies & Shows, Anime) has its own title logo, set top left over
     * the scene as tvOS sets a show's title on its Top Shelf art; a soft shade behind it keeps a
     * white logo legible over a bright sky. Read at the size it's drawn (full size on a 4K TV),
     * a quarter of a megabyte or so; changed only with the picture, so it costs no frames.
     */
    private void buildWallLogo() {
        wallLogo = new FrameLayout(this);
        // an oval the frame's own size, darkest behind the logo and gone before every edge: a circle
        // wider than the frame was cut off at its foot and right side, a straight dark line across the photo
        android.graphics.drawable.Drawable shade = new android.graphics.drawable.Drawable() {
            private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.DITHER_FLAG);

            @Override
            protected void onBoundsChange(android.graphics.Rect b) {
                android.graphics.RadialGradient g = new android.graphics.RadialGradient(0f, 0f, 1f,
                        new int[]{0x66000000, 0x4D000000, 0x1A000000, 0x00000000}, new float[]{0f, 0.5f, 0.82f, 1f},
                        android.graphics.Shader.TileMode.CLAMP);
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(Math.max(1, b.width()) / 2f, Math.max(1, b.height()) / 2f);
                m.postTranslate(b.exactCenterX(), b.exactCenterY());
                g.setLocalMatrix(m);
                p.setShader(g);
            }

            @Override
            public void draw(android.graphics.Canvas c) {
                c.drawRect(getBounds(), p);
            }

            @Override
            public void setAlpha(int a) {
                p.setAlpha(a);
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter f) {
                p.setColorFilter(f);
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
        // the shade is the frame's own background, so the frame stays the logo's size (a filling child
        // stretched it to the screen's height and set the logo halfway down)
        wallLogo.setBackground(shade);
        wallLogoArt = new ImageView(this);
        wallLogoArt.setAdjustViewBounds(true);
        wallLogoArt.setScaleType(ImageView.ScaleType.FIT_START);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int sw = Math.max(dm.widthPixels, dm.heightPixels), sh = Math.min(dm.widthPixels, dm.heightPixels);
        // as tvOS sets a show's title: up to a third of the screen wide, a fifth high
        wallLogoArt.setMaxWidth(Math.round(sw * 0.34f));
        wallLogoArt.setMaxHeight(Math.round(sh * 0.21f));
        FrameLayout.LayoutParams al = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.START);
        // its left edge on the dock's first tile, high in the picture, room around it for the shade
        al.setMargins(Ui.dp(64), Ui.dp(60), Ui.dp(96), Ui.dp(44));
        wallLogo.addView(wallLogoArt, al);
        wallLogo.setAlpha(0f);
        wallLogo.setVisibility(View.INVISIBLE);
        home.addView(wallLogo, 0, frame(WRAP, WRAP, Gravity.TOP | Gravity.START, 0, 0, 0, 0));
    }

    /** A new picture on the wall: its title logo (if it has one) is read off the UI thread, then crossfaded in. */
    private void wallLogoFor(Backdrop.Wallpaper w) {
        if (wallLogo == null) return;
        final String path = w == null ? "" : w.logo;
        if (path.equals(wallLogoPath)) return;
        wallLogoPath = path;
        if (path.isEmpty()) {
            setWallLogo(null);
            return;
        }
        final int maxW = wallLogoArt.getMaxWidth(), maxH = wallLogoArt.getMaxHeight();
        worker.execute(() -> {
            android.graphics.Bitmap b = Story.readLogo(path, maxW, maxH);
            runOnUiThread(() -> {
                if (!isDestroyed() && path.equals(wallLogoPath)) {
                    setWallLogo(b);
                } else if (b != null && !b.isRecycled()) {
                    b.recycle();
                }
            });
        });
    }

    private void swapWallLogoBitmap(android.graphics.Bitmap next) {
        android.graphics.Bitmap prev = wallLogoBmp;
        wallLogoBmp = next;
        if (next != null) wallLogoArt.setImageBitmap(next);
        else wallLogoArt.setImageDrawable(null);
        if (prev != null && prev != next && !prev.isRecycled()) {
            if (wallLogo != null && wallLogo.isAttachedToWindow()) {
                wallLogo.postOnAnimation(() -> wallLogo.postOnAnimation(() -> {
                    if (!prev.isRecycled()) prev.recycle();
                }));
            } else {
                prev.recycle();
            }
        }
    }

    private void commitPendingWallLogo() {
        if (!wallLogoHasPending) return;
        wallLogoHasPending = false;
        android.graphics.Bitmap next = wallLogoPending;
        wallLogoPending = null;
        swapWallLogoBitmap(next);
    }

    private void setWallLogo(android.graphics.Bitmap b) {
        wallLogo.animate().cancel();
        if (wallLogoHasPending && wallLogoPending != null && wallLogoPending != b && wallLogoPending != wallLogoBmp && !wallLogoPending.isRecycled()) {
            wallLogoPending.recycle();
        }
        wallLogoPending = null;
        wallLogoHasPending = false;
        if (wallLogo.getAlpha() > 0.01f) {
            wallLogoPending = b;
            wallLogoHasPending = true;
            wallLogo.animate().alpha(0f).setDuration(Ui.light ? Ui.CLOSE : 420).setStartDelay(0).setInterpolator(Ui.SOFT)
                    .withEndAction(() -> {
                        commitPendingWallLogo();
                        syncWallLogo();
                    }).start();
        } else {
            swapWallLogoBitmap(b);
            syncWallLogo();
        }
    }

    /** Shown in the tvOS layout while the picture is the thing on show: not under Top Shelf, Live Aerials, or Pure Black. */
    private void syncWallLogo() {
        if (wallLogo == null) return;
        if (wallLogoHasPending && wallLogoPath.isEmpty()) commitPendingWallLogo();
        boolean aerialUp = tvosAerial != null && tvosAerial.showing();
        boolean shelfUp = shelf != null && shelf.active();
        boolean on = dock && !wallLogoPath.isEmpty() && wallLogoArt.getDrawable() != null
                && !shelfUp && !aerialUp && !Prefs.on(this, Prefs.BLACK);
        float to = on ? 1f : 0f;
        wallLogo.animate().cancel();
        if (wallLogoHasPending) {
            // Pending new logo arrived while fading out: swap before starting the target animation.
            commitPendingWallLogo();
            on = dock && !wallLogoPath.isEmpty() && wallLogoArt.getDrawable() != null
                    && !shelfUp && !aerialUp && !Prefs.on(this, Prefs.BLACK);
            to = on ? 1f : 0f;
        }
        if (!on && wallLogo.getAlpha() == 0f) {
            wallLogo.setVisibility(View.INVISIBLE);
            if (wallLogoPath.isEmpty() && wallLogoBmp != null) swapWallLogoBitmap(null);
            return;
        }
        wallLogo.setVisibility(View.VISIBLE);
        final boolean show = on;
        wallLogo.animate().alpha(to).setDuration(show ? (Ui.light ? Ui.LOW_FOCUS_IN : 900) : (Ui.light ? Ui.CLOSE : 320))
                .setStartDelay(show && !Ui.light ? 150 : 0).setInterpolator(show ? Ui.EMPHASIZED : Ui.SOFT)
                .withEndAction(show ? null : () -> {
                    if (wallLogo.getAlpha() == 0f) {
                        wallLogo.setVisibility(View.INVISIBLE);
                        if (wallLogoPath.isEmpty() && wallLogoBmp != null) swapWallLogoBitmap(null);
                    }
                }).start();
    }

    // ---- sky moments -------------------------------------------------------------------------

    private enum Moment { FIRST_LIGHT, SUNRISE, GOLDEN, SUNSET }

    private GlassFrame momentCard;
    private SkyArc momentArc;
    private TextView momentKicker, momentTitle, momentSub;
    private Sun.Phase lastPhase;
    private boolean lastUp;
    private final Runnable hideMoment = () -> momentCard.animate().alpha(0f).translationY(-Ui.dp(10)).setStartDelay(0)
            .setDuration(420).setInterpolator(Ui.SOFT).withEndAction(() -> momentCard.setVisibility(View.INVISIBLE)).start();

    /** A small glass card for the turns of the day: the sun on its arc, what just changed, what's next. */
    private void buildMoment() {
        momentCard = new GlassFrame(this, backdrop, 22, 0.55f);
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(22), Ui.dp(10));
        momentArc = new SkyArc(this);
        r.addView(momentArc, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(34)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        momentKicker = Ui.caps(this, 6.5f, 0xFFFFC98A, 0.26f);
        momentKicker.setShadowLayer(0, 0, 0, 0);
        col.addView(momentKicker, lp(WRAP, WRAP, 0, 0));
        momentTitle = Ui.text(this, 16, Ui.heavy, 0xFFFFFFFF);
        momentTitle.setIncludeFontPadding(true);
        col.addView(momentTitle, lp(WRAP, WRAP, 0, 1));
        momentSub = Ui.text(this, 11, Ui.regular, 0xB3FFFFFF);
        col.addView(momentSub, lp(WRAP, WRAP, 0, 0));
        LinearLayout.LayoutParams cl = lp(WRAP, WRAP, 0, 0);
        cl.leftMargin = Ui.dp(14);
        r.addView(col, cl);
        momentCard.addView(r, new FrameLayout.LayoutParams(WRAP, WRAP));
        momentCard.setAlpha(0f);
        momentCard.setVisibility(View.INVISIBLE);
        root.addView(momentCard, frame(WRAP, WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Ui.dp(26), 0, 0));
    }

    /** Called on the minute: notices the sun crossing the horizon or the light changing phase. */
    private void watchSky() {
        long t = System.currentTimeMillis();
        Sun.Phase ph = Sun.phase(t);
        boolean up = Sun.isUp(t);
        if (lastPhase != null) {
            if (up != lastUp) moment(up ? Moment.SUNRISE : Moment.SUNSET);
            else if (ph != lastPhase && ph == Sun.Phase.GOLDEN) moment(Moment.GOLDEN);
            else if (ph != lastPhase && ph == Sun.Phase.DAWN) moment(Moment.FIRST_LIGHT);
        }
        lastPhase = ph;
        lastUp = up;
    }

    private void moment(Moment m) {
        if (!resumed || ccOpen || editing || !Prefs.on(this, Prefs.MOMENTS)) return;
        long now = System.currentTimeMillis();
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        long rise = Sun.next(c.getTimeInMillis(), true), set = rise > 0 ? Sun.next(rise, false) : -1;
        java.text.DateFormat tf = DateFormat.getTimeFormat(this);
        // today's sunrise once it's past means tomorrow's, which may not come (polar edge cases)
        long riseShown = rise > now ? rise : Sun.next(now, true);
        String riseAt = riseShown > 0 ? tf.format(new Date(riseShown)).toUpperCase(Locale.getDefault()) : "";
        String setAt = set > 0 ? tf.format(new Date(set)).toUpperCase(Locale.getDefault()) : "";
        switch (m) {
            case FIRST_LIGHT:
                show(m, getString(R.string.sky_dawn), getString(R.string.dawn_is_breaking), getString(R.string.sunrise_at, riseAt));
                break;
            case SUNRISE:
                show(m, getString(R.string.sunrise), getString(R.string.the_sun_is_up), getString(R.string.sunset_at_day, setAt));
                break;
            case GOLDEN:
                show(m, getString(R.string.sky_golden), getString(R.string.the_light_turns_gold), getString(R.string.sunset_at_golden, setAt));
                break;
            default:
                show(m, getString(R.string.sunset), getString(R.string.the_sun_has_set), getString(R.string.sunrise_at_night, riseAt));
        }
        momentArc.set(rise, set, now);
        // and the photograph moves on to one that matches the new light
        if (!photo) backdrop.skip();
    }

    private void show(Moment m, String kicker, String title, String sub) {
        momentKicker.setTextColor(m == Moment.SUNSET ? 0xFFB9C6FF : m == Moment.FIRST_LIGHT ? 0xFFFFB8C8 : 0xFFFFC98A);
        momentKicker.setText(kicker);
        momentTitle.setText(title);
        momentSub.setText(sub);
        handler.removeCallbacks(hideMoment);
        hideHud();
        momentCard.setVisibility(View.VISIBLE);
        momentCard.setAlpha(0f);
        momentCard.setTranslationY(-Ui.dp(18));
        momentCard.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(700).setInterpolator(Ui.EMPHASIZED).start();
        handler.postDelayed(hideMoment, 8000);
    }

    private void buildHud() {
        hud = new GlassFrame(this, backdrop, 21, 0.6f);
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(15), 0, Ui.dp(19), 0);
        hudIcon = ControlCenter.icon(this, R.drawable.ic_check);
        r.addView(hudIcon, new LinearLayout.LayoutParams(Ui.dp(17), Ui.dp(17)));
        hudText = Ui.text(this, 14, Ui.medium, 0xFFFFFFFF);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(WRAP, WRAP);
        tl.leftMargin = Ui.dp(10);
        r.addView(hudText, tl);
        hud.addView(r, new FrameLayout.LayoutParams(WRAP, MATCH));
        // TalkBack reads each new message as it comes, without moving focus
        hud.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hud.setAlpha(0f);
        hud.setVisibility(View.INVISIBLE);
        root.addView(hud, frame(WRAP, Ui.dp(42), Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Ui.dp(28), 0, 0));
    }

    // ---- apps --------------------------------------------------------------------------------

    // An update can generate REMOVED, ADDED, CHANGED and REPLACED for the same package.
    private final Runnable packageRefresh = () -> {
        if (!resumed && Perf.light(this)) appsDirty = true;
        else reloadApps();
    };

    private int appScan;
    private boolean forceRepaint;
    private final Runnable saveApps = () -> {
        final List<AppRepo.App> snapshot = cache;
        final Context app = getApplicationContext();
        worker.execute(() -> AppRepo.save(app, snapshot));
    };

    private void reloadApps() {
        reloadApps(false);
    }

    /** The real list has been read at least once since Aura started: a saved one is no longer wanted. */
    private volatile boolean appsRead;
    /** The saved list home is showing until the real one is read. */
    private List<AppRepo.App> savedApps;

    /** The saved list is exactly what's installed (same apps, names, screens and package versions). */
    private static boolean sameApps(List<AppRepo.App> real, List<AppRepo.App> saved) {
        if (saved == null || real.size() != saved.size()) return false;
        for (int i = 0; i < real.size(); i++) {
            AppRepo.App a = real.get(i), b = saved.get(i);
            if (!a.pkg.equals(b.pkg) || !a.label.equals(b.label) || !java.util.Objects.equals(a.cls, b.cls)
                    || !java.util.Objects.equals(a.src, b.src) || !java.util.Objects.equals(a.category, b.category)
                    || (!a.light && b.light) || a.hasBanner() != b.hasBanner()
                    || (a.art != null) != (b.art != null)) return false;
        }
        return true;
    }

    private final Runnable validateApps = () -> {
        if (savedApps == null || appsRead || isDestroyed()) return;
        if (waitForRest(this.validateApps, homeAt)) return;
        if (!resumed && Perf.light(this)) appsDirty = true;
        else reloadApps();
    };

    private void reloadApps(boolean force) {
        final Context app = getApplicationContext();
        final int scan = ++appScan;
        handler.removeCallbacks(validateApps);
        forceRepaint |= force;
        final boolean cold = scan == 1 && cache == null;
        final List<AppRepo.App> check = !forceRepaint && savedApps == apps ? savedApps : null;
        Runnable read = () -> {
            if (cold) {
                final List<AppRepo.App> saved = AppRepo.saved(app);
                if (saved != null) {
                    final String prof = Profiles.current(app);
                    final KeptCard card = Profiles.kids(app) ? null : KeptCard.load(app, prof, localDay());
                    runOnUiThread(() -> {
                        if (isDestroyed() || scan != appScan) return;
                        apps = savedApps = saved;
                        rebuildAppsIndex();
                        if (card != null && prof.equals(Profiles.current(this))) showKept(card);
                        populate();
                        if (splash == null) handler.postDelayed(validateApps, 350);
                    });
                    return;
                }
            }
            long t0 = SystemClock.uptimeMillis();
            final List<AppRepo.App> read0 = AppRepo.load(app, check);
            final long elapsed = SystemClock.uptimeMillis() - t0;
            runOnUiThread(() -> {
                if (isDestroyed() || scan != appScan) return;
                appsLoadMs = elapsed;
                appsCount = read0.size();
                boolean first = !appsRead;
                appsRead = true;
                List<AppRepo.App> list = read0;
                // Some TVs omit sourceDir. If the fast check could not certify the
                // index, still keep one set of pictures after a matching full scan.
                if (check != null && check != read0 && sameApps(read0, check)) {
                    for (int i = 0; i < check.size(); i++) check.get(i).fresh = read0.get(i).fresh;
                    list = check;
                }
                boolean changed = forceRepaint || cells.isEmpty()
                        || (list != apps && (savedApps != null || !sameApps(list, apps)));
                savedApps = null;
                forceRepaint = false;
                apps = list;
                cache = list;
                rebuildAppsIndex();
                // kept for the next start, once the TV has settled (it's only written when something changed):
                // a minute in, so encoding every picture isn't on the cores the first minute's frames need.
                // A delayed first save must never overwrite a newer install/uninstall snapshot.
                handler.removeCallbacks(saveApps);
                handler.postDelayed(saveApps, first ? 60_000 : 2_000);
                if (!changed) return;
                if (!force && !cells.isEmpty() && resumed && (editing || batchMode || overlayOpen()
                        || ccOpen || getCurrentFocus() != null && !introPending && splash == null)) {
                    gridChanges = true;
                    handler.removeCallbacks(settleGrid);
                    handler.postDelayed(settleGrid, GRID_REST_MS);
                    // an open folder, All Apps, Find and Settings follow at once, as they always have
                    refreshOverlays();
                    return;
                }
                if (editing) {
                    endMove();
                    hideHud();
                }
                populate();
                refreshOverlays();
            });
        };
        if (cold || cells.isEmpty() && !appsRead) {
            // the first read, with the grid waiting on it: its own thread at normal priority, not
            // behind whatever home's background worker has queued
            new SafeThread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT);
                read.run();
            }, "apps-first").start();
        } else {
            worker.execute(read);
        }
    }

    /** The open folder, find and Settings, made again from the new list of apps (one may have gone). */
    private void refreshOverlays() {
        if (folderPanel.isOpen()) {
            String id = folderPanel.openId;
            Folders.Folder f = id == null ? null : Folders.all(this).get(id);
            if (f == null || folderApps(f).isEmpty()) closeFolder();
            else folderPanel.open(f, folderApps(f));
        }
        if (allApps.isOpen()) {
            List<AllApps.Tab> tabs = allAppsTabs();
            if (tabs.isEmpty()) closeAllApps();
            else allApps.open(tabs);
        }
        if (findPanel.isOpen()) findPanel.refresh();
        if (settings.isOpen()) settings.refresh();
    }

    private void rebuildAppsIndex() {
        appsByPkg.clear();
        if (apps != null) {
            for (int i = 0; i < apps.size(); i++) {
                AppRepo.App a = apps.get(i);
                if (a != null && a.pkg != null) appsByPkg.put(a.pkg, a);
            }
            appsIndexed = apps;
            appsIndexedSize = apps.size();
        } else {
            appsIndexed = null;
            appsIndexedSize = -1;
        }
    }

    private AppRepo.App find(String pkg) {
        if (pkg == null) return null;
        if (appsIndexed != apps || appsIndexedSize != (apps != null ? apps.size() : -1)) rebuildAppsIndex();
        return appsByPkg.get(pkg);
    }

    private static final int MAX_CELL_POOL = 24;
    private static final int MAX_CELL_POOL_BYTES_LOW = 1_200_000;
    private static final int MAX_CELL_POOL_BYTES_HIGH = 3_000_000;
    private final Map<String, Cell> cellPool = new java.util.LinkedHashMap<>(32, 0.75f, true);

    int cellPoolBytes() {
        int sum = 0;
        for (Cell c : cellPool.values()) sum += c.card.pooledBytes();
        return sum;
    }

    private void clearCellPool() {
        for (Cell c : cellPool.values()) c.card.release();
        cellPool.clear();
    }

    private void trimCellPool(boolean calm) {
        while (cellPool.size() > MAX_CELL_POOL) {
            java.util.Iterator<Cell> it = cellPool.values().iterator();
            if (!it.hasNext()) break;
            Cell evict = it.next();
            evict.card.release();
            it.remove();
        }
        int limit = calm ? MAX_CELL_POOL_BYTES_LOW : MAX_CELL_POOL_BYTES_HIGH;
        int bytes = 0;
        java.util.List<Cell> list = new java.util.ArrayList<>(cellPool.values());
        for (int i = list.size() - 1; i >= 0; i--) {
            Cell c = list.get(i);
            int b = c.card.pooledBytes();
            if (bytes + b > limit) {
                c.card.release();
            } else {
                bytes += b;
            }
        }
    }

    /**
     * Live inputs first, then your apps in your order, then anything new, alphabetically. A tile
     * painted from exactly the same things as before (app, look, picture, name) is kept as it is
     * and only moved: hiding one app or renaming a folder no longer repaints every tile.
     */
    private void populate() {
        populate(true);
    }

    // While browsing, source changes are reflected in Inputs and the app index immediately.
    // Commit the new geometry on the next deliberate Home, return or explicit layout edit.
    private boolean gridChanges;
    /** No press for this long and nobody is on the way to a tile: an installed or removed app's change is safe to show. */
    private static final long GRID_REST_MS = 2_000;
    private final Runnable settleGrid = new Runnable() {
        @Override
        public void run() {
            if (!gridChanges || !resumed || isDestroyed()) return;
            long wait = lastKeyAt + GRID_REST_MS - SystemClock.uptimeMillis();
            if (wait <= 0) flushGridChanges();
            // still browsing, or something is open over the grid: looked at again when that's had time to end
            if (gridChanges) handler.postDelayed(this, Math.max(wait, GRID_REST_MS));
        }
    };

    private void flushGridChanges() {
        if (gridChanges && !editing && !batchMode && !overlayOpen() && !ccOpen) populate();
    }

    private void populate(boolean withWidgets) {
        gridChanges = false;
        rebuildAppsIndex();
        String keep = gridAt < cells.size() ? cells.get(gridAt).key() : null;
        // on the first fill the window may already have parked focus on the rail; the grid takes it
        boolean firstFill = cells.isEmpty(), hadFocus = zone == GRID && getCurrentFocus() instanceof Card;
        int place = gridAt;
        // the first fill after Android built home again: the tile you left (restoreFocus)
        if (firstFill && focusKey != null) {
            keep = focusKey;
            place = Math.max(0, focusIndex);
        }
        View had = getWindow().getCurrentFocus();
        stopPreview();
        // the tiles on screen are painted at once; the rest wait for the first frames and a quiet remote
        filledAt = SystemClock.uptimeMillis();
        Map<String, Cell> old = new java.util.HashMap<>(cellPool);
        cellPool.clear();
        for (Cell c : cells) old.put(c.key(), c);
        // a new app size: every tile is painted again at its new size, none kept
        if (sizeGrid(Prefs.gridCols(this))) for (Cell c : old.values()) c.sig = null;
        paged = !dock && Prefs.on(this, Prefs.GRID_PAGES);
        if (!paged && pageShift != 0f) {
            // pages switched off: the grid lies flat again, from the first column
            if (pageGlide != null) pageGlide.stop();
            pageGlide = null;
            gridPage = 0;
            pageShift = 0f;
        }
        mixed = null;
        cells.clear();
        // the Aura style's tabs, made again from the categories; a tab other than All apps shows its apps alone
        AllApps.Tab tab = refreshHomeTabs();
        boolean calm = Perf.light(this);
        String style = Prefs.tileStyle(this);
        auroraTiles = style.equals("aurora");
        for (int i = 0; i < allWidgets.length; i++) {
            if (allWidgets[i] != null) allWidgets[i].aurora(auroraTiles ? widgetGlow[i] : 0);
        }
        if (moreW != null) moreW.aurora(auroraTiles ? besideGlow[1] : 0);
        dressSidebar(style);
        boolean glassTiles = style.equals("glass"), tvosTiles = style.equals("tvos") || dock;
        String nameMode = Prefs.nameMode(this);
        for (String[] in : tab != null ? java.util.Collections.<String[]>emptyList() : live) {
            final String id = in[0], label = in[1];
            final int glyph = InputSheet.glyphOf(in.length > 2 ? Integer.parseInt(in[2]) : InputSheet.HDMI);
            final String sig = "input2|" + style + "|" + dock + "|" + label + "|" + glyph;
            Cell kept = reuse(old, "input:" + id, sig);
            if (kept != null) {
                kept.setNameMode(nameMode, false);
                kept.card.sway = !calm && !Ui.reduceMotion;
                cells.add(kept);
                continue;
            }
            // a solid tile in its kind's colour, like Watch: as glass it sank into the dock's own glass
            final Cell cell = new Cell(this, Tiles.input(this, label, glyph), Tiles.inputTone(glyph), label, "input:" + id, TILE_W, TILE_H);
            cell.card.setGrowRoom(GAP / 2f);
            cell.sig = sig;
            behindScreen(old, "input:" + id, cell);
            cell.card.tvos = tvosTiles;
            cell.setNameMode(nameMode, false);
            cell.card.sway = !calm && !Ui.reduceMotion;
            cell.card.onClick = () -> {
                if (!batchMode) open(ControlCenter.passthroughIntent(this, id), cell.card);
            };
            cell.card.onLongClick = () -> {
                if (!batchMode) openMenu();
            };
            // resting on a live source shows its picture, muted, inside the tile (when switched on in
            // Settings: some TVs draw it over the whole screen)
            cell.card.focusListener = chain(cell.card.focusListener, (card, gained) -> {
                handler.removeCallbacks(startPreview);
                if (gained && Prefs.on(this, Prefs.INPUT_PREVIEW)) {
                    previewId = id;
                    previewCell = cell;
                    handler.postDelayed(startPreview, 550);
                } else {
                    stopPreview();
                }
            });
            cells.add(cell);
        }
        // Watch, once it's switched on: Aura's own tile, after the live inputs and before your apps
        if (tab == null && Prefs.watch(this)) cells.add(watchCell(old, tvosTiles, nameMode, calm));
        // the saved order holds apps and folders; apps inside a folder leave the grid
        Map<String, Folders.Folder> folders = Folders.all(this);
        Set<String> foldered = new HashSet<>();
        for (Folders.Folder f : folders.values()) foldered.addAll(f.apps);
        Set<String> hidden = Prefs.hidden(this);
        List<Object> entries = new ArrayList<>();
        if (tab != null) {
            entries.addAll(tab.apps);
        } else {
            Set<String> placed = new HashSet<>();
            for (String tag : AppRepo.order(prefs)) {
                if (tag.startsWith("folder:")) {
                    Folders.Folder f = folders.get(tag.substring(7));
                    if (f != null && !folderApps(f).isEmpty() && placed.add(tag)) entries.add(f);
                } else {
                    AppRepo.App a = find(tag);
                    if (a != null && !foldered.contains(tag) && !hidden.contains(tag) && placed.add(tag)) entries.add(a);
                }
            }
            for (AppRepo.App a : apps) if (!foldered.contains(a.pkg) && !hidden.contains(a.pkg) && placed.add(a.pkg)) entries.add(a);
            for (Folders.Folder f : folders.values()) if (!folderApps(f).isEmpty() && placed.add(f.tag())) entries.add(f);
        }
        List<AppRepo.App> sorted = new ArrayList<>();
        int inputs = cells.size();
        // Keep normal Home small. During a move, expose the full order as a scrolling grid.
        int room = dock && !editing ? Math.max(0, perPage() - inputs) : Integer.MAX_VALUE;
        for (Object entry : entries) {
            if (room-- <= 0) break;
            if (entry instanceof Folders.Folder) {
                cells.add(folderCell(old, (Folders.Folder) entry, null, style, nameMode, calm));
            } else {
                sorted.add((AppRepo.App) entry);
                cells.add(appCell(old, (AppRepo.App) entry, null, style, nameMode, calm));
            }
        }
        allAppsCount = 0;
        for (Object e : entries) allAppsCount += e instanceof Folders.Folder ? folderApps((Folders.Folder) e).size() : 1;
        int previousInline = inlineMask();
        java.util.Arrays.fill(inlineWidgets, null);
        java.util.Arrays.fill(dailyWidgets, null);
        boolean cleanTab = tab != null && cleanTab();
        if (!paged && supportsSizes() && HomeArrangement.any(prefs) && !Profiles.kids(this)) {
            // a category tab keeps header widgets unless Clean tabs is enabled; daily Bento widgets stay on Home
            String at = tab == null ? null : tab.id;
            int last = inputs - 1;
            for (int id : HomeArrangement.visible(prefs, Prefs.hiddenWidgets(this), at, cleanTab)) {
                int offset = Math.min(cells.size() - inputs, HomeArrangement.position(prefs, id, at));
                last = Math.max(last + 1, inputs + offset);
                Cell wc;
                if (HomeArrangement.isDaily(id)) {
                    wc = dailyWidgetCell(id, old);
                    dailyWidgets[id - HomeArrangement.HEADER_COUNT] = wc;
                    if (id == HomeArrangement.DAILY_NEWS) handler.post(this::checkNews);
                } else {
                    wc = widgetCell(id, old);
                    inlineWidgets[id] = wc;
                }
                cells.add(last, wc);
            }
        }
        pollBluetooth();
        if (previousInline != inlineMask() || inlineMask() != 0) layoutWidgets(false);
        // a clean tab's apps stay where Home's are: widgets moved among the apps don't come back above them
        compactHeader = widgets.isEmpty() && (inlineMask() != 0 || cleanTab && !paged && supportsSizes()
                && !HomeArrangement.visible(prefs, Prefs.hiddenWidgets(this), tab.id).isEmpty());
        positionHomeTabs(scrollY + giveY);
        refreshLargeApps();
        packGrid();
        // the tile in focus is going: focus waits on the page meanwhile, as in leanback's grid, rather
        // than Android handing it to the first view it finds (the sidebar sliding in, the zone changing)
        boolean parked = false;
        if (had != null) for (Cell c : old.values()) if (c.card == had) parked = park();
        // tiles nothing kept: gone from the page, pooled for category tab switches
        for (Cell c : old.values()) {
            page.removeView(c);
            if (c.sig != null && (find(c.tag) != null || c.tag.startsWith("folder:") || c.tag.startsWith("input:") || WATCH_TAG.equals(c.tag))) {
                cellPool.put(c.key(), c);
            } else {
                c.card.release();
            }
        }
        trimCellPool(calm);
        int at = -1;
        for (int i = 0; i < cells.size(); i++) {
            Cell c = cells.get(i);
            c.setNameMode(nameMode, dock && rowOf(i) == 0);
            c.card.setLightHomeGlass(lightHomeGlass);
            c.setSelectedBadge(batchMode && !fixedTile(c.tag) && !c.tag.startsWith("folder:") && batchSelected.contains(c.tag));
            // only the focused tile casts a shadow: two dozen resting shadows cost frames for nothing
            if (!c.card.isFocused()) c.card.setElevation(0f);
            c.setTranslationX(cellX(i));
            c.setTranslationY(cellY(i));
            c.setAlpha(1f);
            if (c.getParent() == null) page.addView(c, new FrameLayout.LayoutParams(Ui.dp(tileWidth(c.span)), WRAP));
            if (c.key().equals(keep)) at = i;
        }
        // that app has gone: the tile now in its place
        if (at < 0) at = Math.max(0, Math.min(place, cells.size() - 1));
        gridAt = at;
        int lines = gridLines();
        page.getLayoutParams().height = Ui.dp(gridY() + (paged ? Math.min(2, lines) * ROW_H : lines * ROW_H) + 40);
        placeDock();
        int pages = paged ? (cells.size() + perPage() - 1) / perPage() : 1;
        pageDots.setCount(dock ? 0 : pages);
        pageDots.setPosition(gridPage);
        // apps removed from the last page: back to the last there is
        if (paged && gridPage > pages - 1) slideTo(Math.max(0, pages - 1));
        page.requestLayout();
        if (firstFill && !ccOpen && !overlayOpen() && focusShortcut()) {
            // Pinned action already has focus.
        } else if (!ccOpen && (firstFill || hadFocus || parked || getCurrentFocus() == null)) focusGrid(at);
        else if (!cells.isEmpty()) reveal(contentZone == WIDGETS ? 0 : at);
        if (parked) {
            // the grid took no focus back (its last tile went with focus on it): never left on the holder
            if (parking.isFocused()) landEmpty();
            unpark();
        }
        if (firstFill && !cells.isEmpty()) {
            focusKey = null;
            focusIndex = -1;
            // home arrives showing the tile it comes back to, rather than sliding over to it
            settleNow();
        }
        if (introPending && splash == null) cascade();
        if (!appsReady) {
            appsReady = true;
            appsAt = SystemClock.uptimeMillis();
            progressSplash();
        }
        if (openAppsWhenReady && !apps.isEmpty()) {
            openAppsWhenReady = false;
            handler.post(this::openAllApps);
        }
        if (withWidgets) {
            // refreshed here, so not again as a tab slide ends (which must still end it, or the grid
            // would count as moving and Light mode bake no resting tiles until the next tab)
            handler.removeCallbacks(tabWidgets);
            refreshWidgets(true);
        }
        windowMoved();
    }

    /**
     * A new tile's picture is painted behind the screen ({@link #paintNext}); until it lands it shows
     * the picture of the tile it replaces under {@code key}, if there was one, so nothing goes blank.
     */
    private static void behindScreen(Map<String, Cell> old, String key, Cell cell) {
        cell.card.deferred = true;
        Cell was = old.get(key);
        if (was != null) cell.card.standIn(was.card.art());
    }

    /** A folder's tile; {@code row} its category row, or null on the grid. */
    private Cell folderCell(Map<String, Cell> old, Folders.Folder f, String row, String style, String nameMode, boolean calm) {
        boolean glassTiles = style.equals("glass");
        List<AppRepo.App> inside = folderApps(f);
        StringBuilder sig = new StringBuilder("folder|").append(style).append('|').append(dock).append('|').append(f.name);
        for (AppRepo.App a : inside) sig.append('|').append(System.identityHashCode(a));
        String key = row == null ? f.tag() : row + "|" + f.tag();
        Cell cell = reuse(old, key, sig.toString());
        if (cell == null) {
            cell = new Cell(this, Tiles.folder(inside, !glassTiles), 0xFF9AA6BA, f.name, f.tag(), TILE_W, TILE_H);
            cell.card.setGrowRoom(GAP / 2f);
            cell.sig = sig.toString();
            if (glassTiles) cell.card.glass = backdrop;
            // a pane under the icons: nothing transparent
            cell.card.opaque = !glassTiles;
            behindScreen(old, key, cell);
            cell.card.tvos = style.equals("tvos") || dock;
        }
        cell.row = row;
        cell.setNameMode(nameMode, false);
        cell.card.sway = !calm && !Ui.reduceMotion;
        cell.card.onClick = () -> {
            if (!batchMode) openFolder(f.id);
        };
        cell.card.onLongClick = () -> {
            if (!batchMode) openMenu();
        };
        return cell;
    }

    /** An app's tile; {@code row} its category row, or null on the grid. */
    private Cell appCell(Map<String, Cell> old, AppRepo.App a, String row, String style, String nameMode, boolean calm) {
        // A custom picture takes priority in every tile style. Clean category tabs stay uniform SMALL.
        int span = !paged && supportsSizes() && !(row == null && cleanTab()) ? Prefs.tileSpan(prefs, a.pkg) : HomeGrid.SMALL;
        // Include the baked caption choice so toggling App names cannot reuse the previous artwork.
        int logoSpan = "hidden".equals(nameMode) || "always".equals(nameMode) ? HomeGrid.SMALL : span;
        String sig = "app|" + style + "|" + dock + "|" + span + "|" + logoSpan + "|" + System.identityHashCode(a) + "|" + a.label;
        String key = row == null ? a.pkg : row + "|" + a.pkg;
        Cell cell = reuse(old, key, sig);
        if (cell == null) {
            cell = new Cell(this, Tiles.forStyle(a, style, logoSpan), a.color, a.label, a.pkg, tileWidth(span), tileHeight(span));
            cell.span = span;
            cell.card.setGrowRoom(GAP / 2f);
            cell.sig = sig;
            if (style.equals("glass") && a.art == null) cell.card.glass = backdrop;
            cell.card.auroraRim = style.equals("aurora");
            // Opaque cards can use RGB_565 on low-memory devices.
            cell.card.opaque = cell.card.glass == null && (a.art == null || !a.art.hasAlpha());
            behindScreen(old, key, cell);
            cell.card.tvos = style.equals("tvos") || dock;
        }
        cell.row = row;
        cell.setNameMode(nameMode, false);
        cell.card.sway = !calm && !Ui.reduceMotion;
        // installed since Aura came and not opened yet: a small dot
        cell.card.badge = a.fresh;
        final Card card = cell.card;
        cell.card.onClick = () -> {
            if (batchMode) toggleHomeBatch(a.pkg);
            else launch(a.launch, card, a.label);
        };
        cell.card.onLongClick = () -> {
            if (batchMode) toggleHomeBatch(a.pkg);
            else openMenu();
        };
        return cell;
    }

    /** Watch's tile: Aura's own, painted in its own light; OK opens the Watch screen, hold OK offers to turn Watch off. */
    private Cell watchCell(Map<String, Cell> old, boolean tvosTiles, String nameMode, boolean calm) {
        String label = getString(R.string.watch), beta = getString(R.string.beta_caps);
        String sig = "watch|" + tvosTiles + "|" + label + "|" + beta;
        Cell cell = reuse(old, WATCH_TAG, sig);
        if (cell == null) {
            cell = new Cell(this, Tiles.watch(label, beta), Tiles.WATCH, label, WATCH_TAG, TILE_W, TILE_H);
            cell.card.setGrowRoom(GAP / 2f);
            cell.sig = sig;
            cell.card.opaque = true;
            behindScreen(old, WATCH_TAG, cell);
            cell.card.tvos = tvosTiles;
            cell.card.onClick = () -> {
                if (!batchMode) openWatch();
            };
            cell.card.onLongClick = () -> {
                if (!batchMode) openMenu();
            };
        }
        cell.setNameMode(nameMode, false);
        cell.card.sway = !calm && !Ui.reduceMotion;
        return cell;
    }

    private int inlineMask() {
        int mask = 0;
        for (int i = 0; i < inlineWidgets.length; i++) if (inlineWidgets[i] != null) mask |= 1 << i;
        return mask;
    }

    private boolean hasDailyWidget() {
        for (Cell c : dailyWidgets) if (c != null) return true;
        return false;
    }

    private int headerSpace() {
        return !dock && compactHeader ? WIDGET_H + 16 : 0;
    }

    private Cell widgetCell(int id, Map<String, Cell> old) {
        String tag = HomeArrangement.TAG[id];
        int span = Prefs.tileSpan(prefs, tag) == HomeGrid.LARGE ? HomeGrid.LARGE : HomeGrid.WIDE;
        String sig = tag + span;
        Cell cell = reuse(old, tag, sig);
        if (cell != null) return cell;
        Tiles.Painter face = inlineSnapshot(id);
        cell = new Cell(this, face, 0xff253452, getString(WIDGET_NAMES[id]), tag,
                tileWidth(span), tileHeight(span));
        cell.span = span;
        cell.sig = sig;
        cell.card.setGrowRoom(GAP / 2f);
        cell.card.auroraRim = auroraTiles;
        cell.card.opaque = true;
        behindScreen(old, tag, cell);
        if (face instanceof LiveTile) cell.card.setContentDescription(((LiveTile) face).spoken());
        cell.card.onClick = () -> {
            if (batchMode || Profiles.kids(this)) return;
            if (id == 1 && (!stackReady || stack.current() == null)) openSettings("widgets");
            else if (id == 2 && !todayReady) openCc(false);
            else allWidgets[id].onClick.run();
        };
        cell.card.onLongClick = () -> { if (!batchMode) openMenu(); };
        return cell;
    }

    private Tiles.Painter inlineSnapshot(int id) {
        if (id == 0) return skySnapshot();
        if (id == 1 || id == 3) {
            SmartStack.Slide s = id == 3 ? beside[0].current() : stackReady ? stack.current() : null;
            return s == null ? new LiveTile(null, getString(WIDGET_NAMES[id]), getString(id == 1 ? R.string.choose_cards : R.string.widget_apps),
                    "", 0xff7297bd, 0) : new LiveTile(null, s.mark, s.lead ? s.kicker : "", s.title, s.sub, s.color, s.progress,
                    s.mark == null ? s.art : null);
        }
        // without usage access there is no day to tell: it names what OK opens
        return new LiveTile(null, getString(R.string.today_2),
                todayKnown ? tdValue.getText().toString() : getString(R.string.control_center_2),
                todayKnown ? tdSub.getText().toString() : todayReady ? tdMem.getText().toString() : "", DAY_GLOW, 0);
    }

    private void refreshInline(int id) {
        Cell cell = inlineWidgets[id];
        if (cell == null) return;
        Tiles.Painter next = inlineSnapshot(id), old = cell.card.painter();
        if (next instanceof LiveTile) {
            LiveTile live = (LiveTile) next;
            if (live.sameAs(old)) return;
            cell.card.setContentDescription(live.spoken());
        } else if (((SkyTile) next).sameAs((SkyTile) old)) return;
        cell.card.refreshDeferred(next);
        paintNext();
    }

    /** Daily Bento widget tile placed directly on the Home canvas (All Apps, Date & Calendar, Audio & Vinyl). */
    private Cell dailyWidgetCell(int id, Map<String, Cell> old) {
        String tag = HomeArrangement.tagOf(id);
        int span = HomeArrangement.spanOf(prefs, id);
        int dailyIdx = id - HomeArrangement.HEADER_COUNT;
        String label = getString(HomeArrangement.DAILY_NAMES[dailyIdx]);
        String sig = tag + "|" + span + "|" + auroraTiles;
        Cell cell = reuse(old, tag, sig);
        Tiles.Painter face = dailySnapshot(id, span);
        if (cell == null) {
            cell = new Cell(this, face, 0xff253452, label, tag, tileWidth(span), tileHeight(span));
            cell.span = span;
            cell.sig = sig;
            cell.card.setGrowRoom(GAP / 2f);
            cell.card.auroraRim = auroraTiles;
            cell.card.opaque = true;
            behindScreen(old, tag, cell);
        } else {
            applyDailyFace(cell, face);
        }
        cell.card.setContentDescription(dailySpoken(face, label));
        cell.card.onClick = () -> {
            if (batchMode || Profiles.kids(this)) return;
            if (id == HomeArrangement.DAILY_APPS) {
                openAllApps();
            } else if (id == HomeArrangement.DAILY_DATE) {
                openCc(false);
            } else if (id == HomeArrangement.DAILY_NEWS) {
                openHeadlines();
            } else if (id == HomeArrangement.DAILY_AUDIO) {
                MediaWatch.Playing p = song();
                if (p != null) {
                    try {
                        if (p.playing) {
                            p.controller.getTransportControls().pause();
                            hud(R.drawable.ic_pause, getString(R.string.paused_2));
                        } else {
                            p.controller.getTransportControls().play();
                            hud(R.drawable.ic_play, getString(R.string.playing_now));
                        }
                    } catch (RuntimeException ignored) {
                        openNowPlaying();
                    }
                    handler.postDelayed(() -> refreshDaily(HomeArrangement.DAILY_AUDIO), 220);
                } else {
                    openBluetooth();
                }
            }
        };
        cell.card.onLongClick = () -> { if (!batchMode) openMenu(); };
        return cell;
    }

    private Tiles.Painter dailySnapshot(int id, int span) {
        if (id == HomeArrangement.DAILY_APPS) {
            int n = Math.min(4, apps.size());
            int[] cols = new int[n];
            String[] lets = new String[n];
            Tiles.Painter[] marks = new Tiles.Painter[n];
            for (int i = 0; i < n; i++) {
                AppRepo.App a = apps.get(i);
                cols[i] = auroraTiles ? AuroraTiles.accent(a) : a.color;
                String lbl = a.label != null ? a.label.trim() : "";
                lets[i] = lbl.isEmpty() ? "" : lbl.substring(0, lbl.offsetByCodePoints(0, 1)).toUpperCase(Locale.getDefault());
                marks[i] = GlassAppMark.forPackage(a.pkg);
            }
            int total = allAppsCount;
            // "All apps" is a tab, not a category
            int cats = (homeTabIds.isEmpty() ? allAppsTabs().size() : homeTabIds.size()) - 1;
            String sub = cats > 1 ? getString(R.string.widget_apps_sub, total, cats)
                    : getString(R.string.widget_apps_sub_one, total);
            return new DailyTiles.AppsTile(getString(R.string.widget_apps_kicker),
                    getString(R.string.widget_apps), sub, total, span, cols, lets, marks);
        }
        if (id == HomeArrangement.DAILY_DATE) {
            return DailyTiles.DateTile.now(this, span);
        }
        if (id == HomeArrangement.DAILY_NEWS) return headlines().face(span);
        // the song on now; without one, the headphones or remote connected and their battery
        MediaWatch.Playing p = song();
        if (p != null && !android.text.TextUtils.isEmpty(p.title)) {
            AppRepo.App app = p.pkg != null ? find(p.pkg) : null;
            int accent = app != null ? (auroraTiles ? AuroraTiles.accent(app) : app.color) : 0xFF7B6EF6;
            String by = !android.text.TextUtils.isEmpty(p.by) ? p.by : app != null ? app.label : "";
            return new DailyTiles.AudioTile(
                    getString(p.playing ? R.string.now_playing_caps : R.string.paused_2),
                    p.title, by, true, p.playing, accent, p.progress, -1, span, p.art);
        }
        String bt = btDeviceName;
        int bat = btDeviceBattery;
        if (bt != null && !bt.isEmpty()) {
            String sub = bat >= 0 ? getString(R.string.widget_audio_battery, bat) : getString(R.string.connected);
            return new DailyTiles.AudioTile(getString(R.string.widget_audio_bt), bt, sub,
                    false, false, 0xFF4C8DFF, 0f, bat, span, null);
        }
        return new DailyTiles.AudioTile(getString(R.string.widget_audio_bt),
                getString(R.string.widget_audio_idle), getString(R.string.widget_audio_tap),
                false, false, 0xFF5D78B5, 0f, -1, span, null);
    }

    private static String dailySpoken(Tiles.Painter p, String fallback) {
        if (p instanceof DailyTiles.AppsTile) return ((DailyTiles.AppsTile) p).spoken();
        if (p instanceof DailyTiles.DateTile) return ((DailyTiles.DateTile) p).spoken();
        if (p instanceof DailyTiles.AudioTile) return ((DailyTiles.AudioTile) p).spoken();
        if (p instanceof NewsTile) return ((NewsTile) p).spoken();
        return fallback;
    }

    private void applyDailyFace(Cell cell, Tiles.Painter next) {
        Tiles.Painter old = cell.card.painter();
        if (next instanceof DailyTiles.AppsTile && ((DailyTiles.AppsTile) next).sameAs(old)) return;
        if (next instanceof DailyTiles.DateTile && ((DailyTiles.DateTile) next).sameAs(old)) return;
        if (next instanceof DailyTiles.AudioTile && ((DailyTiles.AudioTile) next).sameAs(old)) return;
        if (next instanceof NewsTile) {
            if (((NewsTile) next).sameAs(old)) return;
            cell.card.melts = !((NewsTile) next).sameStory(old);
        }
        cell.card.setContentDescription(dailySpoken(next, cell.label.getText().toString()));
        cell.card.refreshDeferred(next);
        paintNext();
    }

    private void refreshDaily(int id) {
        if (!HomeArrangement.isDaily(id)) return;
        Cell cell = dailyWidgets[id - HomeArrangement.HEADER_COUNT];
        if (cell == null) return;
        applyDailyFace(cell, dailySnapshot(id, cell.span));
    }

    /** What the audio tile names when no song plays: read off the main thread, once every 20 seconds at most. */
    private void pollBluetooth() {
        if (dailyWidgets[HomeArrangement.DAILY_AUDIO - HomeArrangement.HEADER_COUNT] == null) return;
        long now = SystemClock.uptimeMillis();
        if (btPolledAt != 0 && now - btPolledAt < 20_000) return;
        btPolledAt = now;
        final Context app = getApplicationContext();
        worker.execute(() -> {
            BtSheet.Reading r = BtSheet.connectedReading(app);
            handler.post(() -> {
                if (isDestroyed() || r.name.equals(btDeviceName) && r.battery == btDeviceBattery) return;
                btDeviceName = r.name;
                btDeviceBattery = r.battery;
                refreshDaily(HomeArrangement.DAILY_AUDIO);
            });
        });
    }

    /** The song on now, for the audio tile: a film just left still says it's playing, and is no record. */
    private MediaWatch.Playing song() {
        MediaWatch.Playing p = MediaWatch.now(this);
        return p != null && p.controller != null && Watched.listening(this, p.pkg) ? p : null;
    }

    /** A category tab showing its apps alone (see {@link Prefs#HOME_TABS}). */
    private boolean cleanTab() {
        return categoryTab() && "clean".equals(Prefs.homeTabs(this));
    }

    private boolean categoryTab() {
        return homeTab != null && !Categories.ALL.equals(homeTab);
    }

    /** An app's tile with room to say what it was left at: a large one, and in Aurora a wide one. */
    private boolean livesOn(Cell cell) {
        return (cell.span == HomeGrid.LARGE || auroraTiles && cell.span == HomeGrid.WIDE) && HomeArrangement.widget(cell.tag) < 0;
    }

    private boolean hasLargeApp() {
        for (Cell cell : cells) {
            if (livesOn(cell) && find(cell.tag) != null) return true;
        }
        return false;
    }

    private void refreshLargeApps() {
        boolean changed = false;
        boolean personal = !Profiles.kids(this);
        for (Cell cell : cells) {
            if (!livesOn(cell)) continue;
            AppRepo.App app = find(cell.tag);
            if (app == null || app.art != null) continue;
            Tiles.Painter old = cell.card.painter();
            Tiles.Painter base = old instanceof LiveTile ? ((LiveTile) old).base : old;
            LiveTile live = null;
            if (personal) {
                for (Continue.Item item : cachedContinue) {
                    if (!app.pkg.equals(item.pkg) || android.text.TextUtils.isEmpty(item.title)) continue;
                    live = new LiveTile(base, auroraTiles ? AuroraTiles.floatingMark(app) : null, getString(R.string.continue_watching),
                            item.title, item.sub, auroraTiles ? AuroraTiles.accent(app) : app.color, item.progress,
                            cell.span == HomeGrid.LARGE ? item.art : null);
                    break;
                }
            }
            if (live == null ? old == base : live.sameAs(old)) continue;
            cell.card.setContentDescription(live == null ? app.label : app.label + "  " + live.spoken());
            cell.card.refreshDeferred(live == null ? base : live);
            changed = true;
        }
        if (changed) paintNext();
    }

    private SkyTile skySnapshot() {
        return new SkyTile(skyKicker.getText().toString(), skyTitle.getText().toString(),
                skyRise.getText().toString(), skySet.getText().toString(),
                skyTemp.getVisibility() == View.VISIBLE ? skyTemp.getText().toString() : "",
                widgetGlow[0], sunProgress);
    }

    private void refreshGridSky() {
        refreshInline(0);
    }

    /** How many tiles at the head of the grid keep their place: the live inputs, then Watch. */
    private int fixedTiles() {
        int n = 0;
        while (n < cells.size() && fixedTile(cells.get(n).tag)) n++;
        return n;
    }

    // ---- tile pictures: painted behind the screen, nearest first, kept near what's on screen ----

    /** Home in sight, onStart to onStop: nothing is painted behind a video. Read on the painter thread too. */
    private volatile boolean started;
    /** The painter thread is at work: one picture at a time, so each next pick follows focus. */
    private boolean painterBusy;
    /** When home was last filled or came back: what isn't on screen waits 300 ms past this and past the last key. */
    private long filledAt;
    /** Apps before this in {@code apps} have had their pictures read back since home last went behind an app. */
    private int readBackFrom;
    private final Runnable paintNext = this::paintNext;
    private final Runnable tidyTiles = this::tidyTiles;

    /** What's on screen moved (a row, the page or its pages): tiles coming into view are painted now, far ones let go once the remote rests. */
    private void windowMoved() {
        paintNext();
        handler.removeCallbacks(tidyTiles);
        handler.postDelayed(tidyTiles, 300);
    }

    /**
     * Hands the painter thread the next picture wanted, nearest first: Top Shelf's cards and the
     * tiles on screen at once; the rows and columns just past them (one on LOW, two on HIGH) after the
     * first frames, once the remote has rested for 300 ms; then the banners and icons let go behind a
     * video, so Find, folders and the switcher don't read them back on the main thread.
     */
    private void paintNext() {
        handler.removeCallbacks(paintNext);
        if (painterBusy || !started || isDestroyed()) return;
        Card next = null;
        int best = Integer.MAX_VALUE;
        for (Card c : shelf.cards) {
            if (c.wantsArt()) {
                next = c;
                best = 0;
                break;
            }
        }
        int keep = Ui.light ? 1 : 2;
        for (int i = 0; best > 0 && i < cells.size(); i++) {
            Card c = cells.get(i).card;
            if (!c.wantsArt()) continue;
            int dr = rowsAway(i), dc = colsAway(i);
            // the nearest row first, then the nearest column; the first on screen ends the search
            if (dr > keep || dc > keep || dr * 8 + dc >= best) continue;
            best = dr * 8 + dc;
            next = c;
        }
        int back = -1;
        for (int j = readBackFrom; next == null && j < apps.size(); j++) {
            if (apps.get(j).gone()) {
                back = j;
                break;
            }
        }
        if (next == null && back < 0) return;
        long wait = Math.max(keyAt, filledAt) + 300 - SystemClock.uptimeMillis();
        if (best > 0 && wait > 0) {
            handler.postDelayed(paintNext, wait);
            return;
        }
        if (next != null) paint(next);
        else readBack(back);
    }

    /** {@code card}'s picture painted on the painter thread at the size it has (or will have), then handed over here. */
    private void paint(final Card card) {
        int[] size = card.size();
        if (size == null) return;
        final Tiles.Painter p = card.painter();
        final int w = size[0], h = size[1];
        final float res = card.res;
        final boolean opaque = card.opaque;
        painterBusy = true;
        tilePainter.execute(() -> {
            android.graphics.Bitmap b = null;
            try {
                b = Card.paintBehind(p, w, h, res, opaque);
            } catch (RuntimeException e) {
                Trouble.caught("painting a tile", e);
            } finally {
                final android.graphics.Bitmap out = b;
                handler.post(() -> {
                    painterBusy = false;
                    // home went behind an app meanwhile: what it keeps there was decided without this one
                    if (isDestroyed() || !started) {
                        if (out != null) out.recycle();
                        return;
                    }
                    if (card.painter() == p && card.wantsArt()) {
                        if (out != null) card.take(out);
                        else card.starve();
                    } else if (out != null) {
                        out.recycle();
                    }
                    paintNext();
                });
            }
        });
    }

    /** The banner and icon of {@code apps[at]}, let go behind a video, read back on the painter thread. */
    private void readBack(int at) {
        final AppRepo.App a = apps.get(at);
        readBackFrom = at + 1;
        painterBusy = true;
        tilePainter.execute(() -> {
            try {
                a.banner();
                a.icon();
            } finally {
                handler.post(() -> {
                    painterBusy = false;
                    paintNext();
                });
            }
        });
    }

    /**
     * Pictures kept only near what's on screen: tiles more than a row or column past it (two on HIGH;
     * pages on the paged grid) let theirs go, and are painted again on the way back. Once the remote rests.
     */
    private void tidyTiles() {
        if (!started) return;
        int keep = Ui.light ? 1 : 2;
        View f = getCurrentFocus();
        for (int i = 0; i < cells.size(); i++) {
            Card c = cells.get(i).card;
            if (c != f && (rowsAway(i) > keep || colsAway(i) > keep)) c.release();
        }
        paintNext();
    }

    /**
     * Light mode, home behind an app (a video, most often): the tiles keep only what home's first screen
     * shows, the rows and columns on screen where it was left, and Top Shelf's cards let theirs go. After
     * the picture the painter may be at, banners and icons go too where Aura's saved copy can bring them
     * back (the switcher's apps keep their icons), and the lifted logos come down to 16. Home's return
     * paints what's missing behind the screen, nearest first.
     */
    private boolean shedDone;

    private void shed() {
        if (shedDone) return;
        shedDone = true;
        handler.removeCallbacks(paintNext);
        handler.removeCallbacks(tidyTiles);
        for (int i = 0; i < cells.size(); i++) {
            if (rowsAway(i) > 0 || colsAway(i) > 0) cells.get(i).card.release();
        }
        clearCellPool();
        if (allApps != null) allApps.trim();
        shelf.release();
        Tiles.cap(16);
        final Set<String> icons = new HashSet<>();
        if (recentCache != null) icons.addAll(recentCache.keySet());
        String last = HomeKeys.lastApp;
        if (last != null) icons.add(last);
        final List<AppRepo.App> all = new ArrayList<>(apps);
        readBackFrom = 0;
        tilePainter.execute(() -> {
            for (AppRepo.App a : all) {
                if (started) return;
                a.letGo(icons.contains(a.pkg));
            }
        });
        handler.removeCallbacks(collect);
        // after a quick hop to an app and back there's nothing to gain: only a stay of a few seconds
        // is worth a collection, which then can't land on the frames of home coming back
        handler.postDelayed(collect, 5000);
    }

    /**
     * What home let go behind an app given back for real: with its services bound, Aura idles there at
     * a priority Android doesn't collect for, so nothing else would.
     */
    private final Runnable collect = () -> {
        if (!started) worker.execute(() -> {
            if (!started) Runtime.getRuntime().gc();
        });
    };

    /** Rows between tile {@code i}'s and the nearest row on screen, where the page is heading: 0 when its row shows. */
    private int rowsAway(int i) {
        // a page of the paged grid shows both its rows
        if (paged) return 0;
        float screen = root.getHeight() > 0 ? root.getHeight() / Ui.density : 540f;
        float pitch = ROW_H, top = gridY() + rowOf(i) * pitch - scrollTarget;
        int height = tileHeight(cells.get(i).span);
        if (top + height <= 0) return (int) ((-height - top) / pitch) + 1;
        if (top >= screen) return (int) ((top - screen) / pitch) + 1;
        return 0;
    }

    /** How far tile {@code i} lies outside what's shown across: pages on the paged grid; 0 on screen. */
    private int colsAway(int i) {
        return paged ? Math.abs(pageOf(i) - gridPage) : 0;
    }

    /** Home keeps no category rows (categories are All Apps' tabs); kept empty for existing checks. */
    @SuppressWarnings("unused")
    private final List<?> rowInfo = Collections.emptyList();
    /** All apps' count, the apps inside folders included. */
    private int allAppsCount;

    /** The page and its pages straight to where they're heading. */
    private void settleNow() {
        tabSliding = false;
        handler.removeCallbacks(endTabSlide);
        if (scroll != null) scroll.finish();
        if (pageGlide != null) pageGlide.finish();
        syncGridMoving();
    }

    /** The tile for {@code tag} from before, taken out of {@code old}, if it was painted from {@code sig}. */
    private static Cell reuse(Map<String, Cell> old, String tag, String sig) {
        Cell c = old.get(tag);
        if (c == null || !sig.equals(c.sig)) return null;
        old.remove(tag);
        return c;
    }

    /** An app's art in the look chosen, or your own picture for it. */
    private Tiles.Painter artFor(AppRepo.App a) {
        return Tiles.forStyle(a, Prefs.tileStyle(this));
    }

    /**
     * Sizes the grid for {@code cols} apps a row across the widgets' width: five large tiles, or six
     * or seven smaller ones so more of your apps are on screen at once, as on tvOS. Adapts to
     * compact phone/tablet widths while preserving 5/6/7 columns on TVs. False if unchanged.
     */
    private boolean sizeGrid(int cols) {
        int targetCols = cols;
        int rowWidth = WIDGET_ROW;
        if (Ui.isCompact()) {
            boolean portrait = Ui.screenHdp > Ui.screenWdp;
            targetCols = portrait ? (Ui.screenWdp < 420 ? 2 : 3) : 4;
            rowWidth = Math.max(260, Ui.screenWdp - Ui.insetLeft - Ui.insetRight - 32);
        }
        int targetTileW = Math.max(72, Math.round((rowWidth - (targetCols - 1) * GAP) / (float) targetCols));
        if (targetCols == COLS && targetTileW == TILE_W) return false;
        COLS = targetCols;
        TILE_W = targetTileW;
        TILE_H = Math.round(TILE_W * 84 / 148f);
        // room beneath each row for the focused tile's name
        ROW_H = TILE_H + 38;
        return true;
    }

    /**
     * Two rows of apps, the rest on pages to the side (Settings → Home screen), so the widgets never
     * leave: Right past the last column slides the next page in, dots beneath say where you are.
     * Off, the grid grows downwards and the page scrolls, as before.
     */
    private boolean paged;
    private HomeGrid mixed;

    private boolean supportsSizes() {
        return !dock && !Ui.isCompact();
    }

    private void packGrid() {
        mixed = null;
        for (Cell c : cells) {
            if (c.span == HomeGrid.SMALL) continue;
            int[] sizes = new int[cells.size()];
            for (int i = 0; i < sizes.length; i++) sizes[i] = cells.get(i).span;
            mixed = new HomeGrid(COLS, sizes);
            break;
        }
    }

    private int gridLines() {
        if (mixed != null) return mixed.rows();
        return (cells.size() + COLS - 1) / COLS;
    }

    private int firstRow(int col) {
        if (mixed != null) return mixed.inRow(0, col);
        return Math.min(cells.size() - 1, Math.max(0, col));
    }

    private int columnOf(int i) {
        return mixed == null ? i % COLS : mixed.column(i);
    }

    private int tileWidth(int span) {
        return span == HomeGrid.SMALL ? TILE_W : TILE_W * 2 + GAP;
    }

    private int tileHeight(int span) {
        return span == HomeGrid.LARGE ? TILE_H + ROW_H : TILE_H;
    }
    private int gridPage;
    /** How far the dock has slid to the left, in dp: a page is a screen's width. */
    private float pageShift, pageGlassAt;
    /** The slide between pages, on the page spring (made the first time it moves). */
    private Spring.Glide pageGlide;
    private PageDots pageDots;

    private int perPage() {
        return 2 * COLS;
    }

    private int rowOf(int i) {
        if (mixed != null) return mixed.row(i);
        return paged ? (i % perPage()) / COLS : i / COLS;
    }

    private int pageOf(int i) {
        return paged ? i / perPage() : 0;
    }

    private float pageW() {
        return root.getWidth() > 0 ? root.getWidth() / Ui.density : 960f;
    }

    private float cellX(int i) {
        return Ui.dpf(pageX() + pageOf(i) * pageW() + columnOf(i) * (TILE_W + GAP) - pageShift);
    }

    private float cellY(int i) {
        return Ui.dpf(gridY() + rowOf(i) * ROW_H);
    }

    /** Brings tile {@code i} into view: its page slides in, or the page scrolls to its row. */
    private void reveal(int i) {
        if (!paged) {
            float to = scrollFor(rowOf(i));
            if (mixed != null) {
                float screen = root.getHeight() > 0 ? root.getHeight() / Ui.density : Ui.screenHdp;
                int span = cells.get(i).span;
                float foot = gridY() + rowOf(i) * ROW_H + tileHeight(span) + 36;
                // With the widgets in the grid, up to three rows already fit below the header.
                // Keep the wallpaper, tabs and page still while focus moves inside that space.
                if (compactHeader && foot <= screen) to = 0;
                else if (span == HomeGrid.LARGE) to = Math.max(to, foot - screen);
            }
            scrollTo(to);
        } else {
            // the tvOS style's dock sits low: its second row lifts the page just enough to be seen whole
            int page = pageOf(i);
            boolean shifted = page != gridPage;
            slideTo(page);
            // the second row's middle tile drops its name where the page dots are: they step aside for it
            boolean over = !dock && rowOf(i) > 0 && Math.abs(i % COLS - (COLS - 1) / 2f) < 1f
                    && !"hidden".equals(Prefs.nameMode(this));
            pageDots.setAlpha(over ? 0f : 1f);
            scrollTo(dock && rowOf(i) > 0 ? Math.max(0, gridY() + ROW_H + TILE_H + 44 - 540) : 0, shifted);
        }
    }

    /** Slides the dock to page {@code p}: every page moves together, the glass following the photo. */
    private void slideTo(int p) {
        float to = p * pageW();
        if (p == gridPage && (pageGlide == null || !pageGlide.moving()) && pageShift == to) return;
        gridPage = p;
        if (pageGlide == null) pageGlide = new Spring.Glide(Spring.smooth(), SMOOTH_MS, 1f / Ui.density, pageShift, v -> {
            pageShift = v;
            for (int i = 0; i < cells.size(); i++) cells.get(i).setTranslationX(placeX(i, cells.get(i)));
            if (pageDots != null) pageDots.setPosition(v / pageW());
            // like the vertical scroll: panes on screen repaint every 6dp (24dp on LOW) and where they stop
            syncGridMoving();
            if (pageGlide.moving() && Math.abs(v - pageGlassAt) < (Ui.light ? 24 : 6)) return;
            pageGlassAt = v;
            float w = root.getWidth();
            for (int i = 0; i < cells.size(); i++) {
                Cell c = cells.get(i);
                float x = c.getTranslationX();
                boolean onScreen = x + c.getWidth() >= -Ui.dp(32) && x <= w + Ui.dp(32);
                if (!onScreen) {
                    c.card.dropRestBaked();
                } else if (c.card.glass != null) {
                    c.card.invalidate();
                }
            }
        });
        pageGlide.to(to, Ui.scrollFloorMs(root, Math.abs(to - pageGlide.value()) * Ui.density, false));
        syncGridMoving();
    }

    /** The dots beneath the dock, one a page, the current one a pill that glides along with the slide. */
    static final class PageDots extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();
        private int count;
        private float pos;

        PageDots(Context c) {
            super(c);
        }

        void setCount(int n) {
            count = n;
            setVisibility(n > 1 ? VISIBLE : GONE);
            invalidate();
        }

        void setPosition(float page) {
            if (Math.abs(page - pos) < 0.001f) return;
            pos = page;
            // also while they stand aside (alpha 0): coming back, they show what was last drawn
            if (count >= 2) invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            if (count < 2) return;
            float dot = Ui.dpf(5), gap = Ui.dpf(7), pill = Ui.dpf(16);
            float total = (count - 1) * (dot + gap) + pill, x = (getWidth() - total) / 2f, cy = getHeight() / 2f;
            for (int i = 0; i < count; i++) {
                // how much of the pill sits on this dot right now, 0 to 1
                float k = Math.max(0f, 1f - Math.abs(pos - i));
                float w = dot + (pill - dot) * k;
                p.setColor(Ui.withAlpha(0xFFFFFFFF, Math.round(90 + 150 * k)));
                r.set(x, cy - dot / 2f, x + w, cy + dot / 2f);
                c.drawRoundRect(r, dot / 2f, dot / 2f, p);
                x += w + gap;
            }
        }
    }

    /**
     * From the switcher's launch screen: the app fades in over it, which holds still beneath, so the
     * wait for the app is never a black screen or a frozen switcher.
     */
    private void openFromSwitcher(Intent intent, String label, Bundle zoom) {
        if (intent == null || AppRepo.targetsPicker(intent)) {
            endLaunch();
            hud(R.drawable.ic_info, getString(R.string.couldnt_open_that));
            return;
        }
        try {
            Bundle opts = zoom != null ? zoom : ActivityOptions.makeCustomAnimation(this, R.anim.app_in, R.anim.hold).toBundle();
            startActivity(intent, opts);
            String pkg = intent.getPackage() != null ? intent.getPackage()
                    : intent.getComponent() != null ? intent.getComponent().getPackageName() : null;
            // Most used counts a launch from the switcher as it does one from a tile
            Habits.noteOpened(this, pkg);
            // should the app never come up, the switcher puts itself away
            handler.removeCallbacks(launchGaveUp);
            handler.postDelayed(launchGaveUp, 12_000);
        } catch (RuntimeException e) {
            // not on this TV (a settings page Fire OS doesn't have), or locked to system apps (Fire OS profile picker)
            if (!(e instanceof ActivityNotFoundException) && !(e instanceof SecurityException)) Trouble.caught("opening " + label, e);
            hud(R.drawable.ic_info, getString(R.string.couldnt_open, label));
            endLaunch();
        }
    }

    /**
     * Android 12 and later ignore a custom animation into another app's task and fade instead: there
     * the system zooms the app out of the card it was picked from. Null below 12 or for no card.
     */
    private Bundle zoomFrom(View card) {
        if (Build.VERSION.SDK_INT < 31 || card == null) return null;
        android.graphics.Rect r = new android.graphics.Rect();
        if (!card.getGlobalVisibleRect(r) || r.isEmpty()) return null;
        card.getLocationInWindow(loc);
        return ActivityOptions.makeScaleUpAnimation(card, r.left - loc[0], r.top - loc[1], r.width(), r.height()).toBundle();
    }

    private final Runnable launchGaveUp = this::endLaunch;

    /** The launched app is in front (or never came): the switcher's launch screen is put away unseen. */
    private void endLaunch() {
        handler.removeCallbacks(launchGaveUp);
        Previews.dropFresh();
        if (!switcher.isLaunching()) return;
        switcher.reset();
        switcherOver = null;
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        if (beforeSwitcher == null || !beforeSwitcher.isShown() || !beforeSwitcher.requestFocus()) focusGrid(gridAt);
    }

    /** {@code label}: what's opened, for "Couldn't open ..."; null for something with no name of its own. */
    private void launch(Intent intent, View from, String label) {
        launch(intent, from, label, null, null);
    }

    private void launch(Intent intent, View from, String label, Runnable failed) {
        launch(intent, from, label, failed, null);
    }

    private void launch(Intent intent, View from, String label, Runnable failed, String fallbackPkg) {
        if (intent == null || AppRepo.targetsPicker(intent)) {
            hud(R.drawable.ic_info, getString(R.string.couldnt_open_that));
            return;
        }
        // the TV's own settings (Wi-Fi, Bluetooth, display, the whole Settings app): on Fire OS 8 they
        // pass through Amazon's home on the way, which the Home button service mustn't answer
        String action = intent.getAction();
        if (action != null && action.startsWith("android.settings.")) {
            HomeKeys.letTvHomePass();
            intent = fireSettings(this, intent);
        }
        String resolvedFallback = fallbackPkg != null && !fallbackPkg.isEmpty() ? fallbackPkg
                : intent.getPackage() != null ? intent.getPackage()
                : intent.getComponent() != null ? intent.getComponent().getPackageName() : null;
        try {
            Bundle opts = from != null ? ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.getWidth(), from.getHeight()).toBundle() : null;
            if (opts != null) startActivity(intent, opts);
            else startActivity(intent);
            noteLaunchSucceeded(intent, resolvedFallback);
        } catch (RuntimeException e) {
            if (action != null && action.startsWith("android.settings.")) HomeKeys.cancelTvHomePass();
            // Stale Watch Next / Preview Channel deep link (renamed or unexported activity): fall back to
            // opening the owning app's Leanback launcher so the user is never stranded.
            if (failed == null && (e instanceof ActivityNotFoundException || e instanceof SecurityException)
                    && resolvedFallback != null && !resolvedFallback.equals(getPackageName())
                    && HomeKeys.allowed(this, resolvedFallback)) {
                AppRepo.App owner = find(resolvedFallback);
                Intent fb = owner != null && owner.launch != null ? new Intent(owner.launch) : null;
                if (fb == null) fb = getPackageManager().getLeanbackLaunchIntentForPackage(resolvedFallback);
                if (fb == null) fb = getPackageManager().getLaunchIntentForPackage(resolvedFallback);
                if (fb != null && !fb.filterEquals(intent)) {
                    try {
                        fb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        Bundle opts = from != null ? ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.getWidth(), from.getHeight()).toBundle() : null;
                        if (opts != null) startActivity(fb, opts);
                        else startActivity(fb);
                        noteLaunchSucceeded(fb, resolvedFallback);
                        return;
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            // not on this TV (a settings page Fire OS doesn't have), or locked to system apps (Fire OS profile picker)
            if (!(e instanceof ActivityNotFoundException) && !(e instanceof SecurityException)) {
                Trouble.caught("opening " + (label != null ? label : intent.getAction()), e);
            }
            if (failed != null) failed.run();
            else hud(R.drawable.ic_info, label != null ? getString(R.string.couldnt_open, label) : getString(R.string.couldnt_open_that));
        }
    }

    private void noteLaunchSucceeded(Intent intent, String fallbackPkg) {
        recede();
        String pkg = intent.getPackage() != null ? intent.getPackage()
                : intent.getComponent() != null ? intent.getComponent().getPackageName() : null;
        if (pkg == null) {
            try {
                android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(intent, 0);
                if (ri != null && ri.activityInfo != null && !"android".equals(ri.activityInfo.packageName)) {
                    pkg = ri.activityInfo.packageName;
                }
            } catch (RuntimeException ignored) {
            }
            if (pkg == null) pkg = fallbackPkg;
        }
        if (pkg != null && !pkg.equals(getPackageName())) HomeKeys.noteOpened(pkg);
        Habits.noteOpened(this, pkg);
        seen(pkg);
        if (pkg != null && recentCache != null) {
            // first in the switcher at once, before the history catches up
            java.util.LinkedHashMap<String, Long> r = new java.util.LinkedHashMap<>();
            r.put(pkg, System.currentTimeMillis());
            for (Map.Entry<String, Long> e : recentCache.entrySet()) if (!e.getKey().equals(pkg)) r.put(e.getKey(), e.getValue());
            recentCache = r;
        }
    }

    private static final android.view.animation.LinearInterpolator LINEAR = new android.view.animation.LinearInterpolator();
    /** The black veil home recedes under (see recede), made the first time; and whether home is stepped back now. */
    private View launchVeil;
    private boolean receded;
    private final Runnable comeBack = () -> {
        if (resumed) comeForward(true);
    };

    /**
     * Strong TVs: home steps back 3 % under a dark veil while the system zooms the app in, as
     * Launcher3 does (0.97 over 350 ms, the veil over 217 ms), on one hardware layer only while it
     * moves. Light mode adds nothing: the TV's attention goes to the app that's starting.
     */
    private void recede() {
        if (Ui.light || !resumed || photo || ccOpen || home.getVisibility() != View.VISIBLE) return;
        // a live input's picture is a surface: it can't be drawn into the layer home recedes on
        stopPreview();
        if (launchVeil == null) {
            launchVeil = new View(this);
            launchVeil.setBackgroundColor(0xFF000000);
            launchVeil.setAlpha(0f);
            launchVeil.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.addView(launchVeil, root.indexOfChild(home) + 1, match());
        }
        receded = true;
        android.view.ViewPropertyAnimator back = home.animate().scaleX(0.97f).scaleY(0.97f).setStartDelay(0).setDuration(350).setInterpolator(Ui.EMPHASIZED);
        if (Ui.canLayer(home)) back.withLayer();
        back.start();
        launchVeil.setVisibility(View.VISIBLE);
        launchVeil.animate().alpha(0.35f).setStartDelay(0).setDuration(217).setInterpolator(LINEAR).start();
        // an app that never comes up leaves home as it was
        handler.removeCallbacks(comeBack);
        handler.postDelayed(comeBack, 1500);
    }

    /** Home back to its full size: gently while it's on screen, at once out of sight. */
    private void comeForward(boolean gently) {
        handler.removeCallbacks(comeBack);
        if (!receded) return;
        receded = false;
        if (gently) {
            android.view.ViewPropertyAnimator fwd = home.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(250).setInterpolator(Ui.EMPHASIZED);
            if (Ui.canLayer(home)) fwd.withLayer();
            fwd.start();
            launchVeil.animate().alpha(0f).setStartDelay(0).setDuration(250).setInterpolator(Ui.EMPHASIZED)
                    .withEndAction(() -> launchVeil.setVisibility(View.GONE)).start();
            return;
        }
        // a scale animation of its own replaces the receding one; whatever else home is doing carries on
        home.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(0).start();
        home.setScaleX(1f);
        home.setScaleY(1f);
        launchVeil.animate().cancel();
        launchVeil.setAlpha(0f);
        launchVeil.setVisibility(View.GONE);
    }

    /** Opened at last: a new app's dot goes. */
    private void seen(String pkg) {
        AppRepo.App a = pkg == null ? null : find(pkg);
        if (a == null || !a.fresh) return;
        a.fresh = false;
        NewApps.opened(getApplicationContext(), pkg);
        for (Cell c : cells) {
            if (c.tag.equals(pkg)) {
                c.card.badge = false;
                c.card.invalidate();
            }
        }
    }

    // ---- widgets -----------------------------------------------------------------------------

    /** Reads the sky, your day, Quick Hub and (with {@code habits}) your viewing history off-thread, then fills the widgets. */
    private void refreshWidgets(boolean habits) {
        final Context app = getApplicationContext();
        // the first time, with home on show and its widgets still empty: each is filled as soon as its own
        // answer is there (after a restart the TV takes many seconds over the history), and not at the
        // lowest priority, which a TV busy starting everything else hardly ever gets round to
        final boolean first = !widgetsFilled;
        final List<AppRepo.App> list = apps;
        final int gen = widgetGen.incrementAndGet();
        final String prof = Profiles.current(app);
        // the Smart Stack isn't on the home screen (the tvOS style's dock alone, or hidden): its
        // round of history, artwork and the TV's own readings would only compete with an app starting
        final boolean stackOn = widgetsOnHome();
        final boolean needToday = widgetOnHome(2);
        final boolean hasLarge = habits && mixed != null && !Profiles.kids(this) && hasLargeApp();
        final Runnable round = () -> {
            if (gen != widgetGen.get()) return;
            long now = System.currentTimeMillis();
            Calendar c = Calendar.getInstance();
            c.set(Calendar.HOUR_OF_DAY, 0);
            c.set(Calendar.MINUTE, 0);
            // exactly midnight, so every screen's 2-minute sun search lands on the same minute
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            final long rise = Sun.next(c.getTimeInMillis(), true), set = rise > 0 ? Sun.next(rise, false) : -1;
            final boolean up = Sun.isUp(now);
            // by day the countdown and the arc's right foot are the same sunset, to the minute
            final long next = up && set > now ? set : Sun.next(now, !up);
            final Sun.Phase phase = Sun.phase(now);
            if (first) runOnUiThread(() -> {
                if (!isDestroyed() && gen == widgetGen.get()) applySky(now, rise, set, up, next, phase);
            });
            final long today = Habits.todayMs(app);
            final String top = Habits.topToday(app);
            final ActivityManager.MemoryInfo memInfo = new ActivityManager.MemoryInfo();
            try {
                ActivityManager am = Compat.svc(app, ActivityManager.class);
                if (am != null) am.getMemoryInfo(memInfo);
            } catch (RuntimeException ignored) {
            }
            if (first) runOnUiThread(() -> {
                if (isDestroyed() || gen != widgetGen.get() || !prof.equals(Profiles.current(this))) return;
                applyToday(today, top, memInfo);
            });
            Map<String, Float> score = null;
            Object[] recent = null;
            List<String> ranked = null;
            boolean full = habits && stackOn && !list.isEmpty() && (!Prefs.hiddenWidgets(app).contains(WIDGET_IDS[1]) || !Prefs.hiddenWidgets(app).contains(WIDGET_IDS[3])
                    || !HomeShortcut.id(app).isEmpty());
            // every app opened in the last four weeks: "apps you use", as against apps you merely have
            final Set<String> used = new HashSet<>();
            if (full) {
                score = Habits.forNow(app, used);
                Set<String> installed = new HashSet<>();
                for (AppRepo.App a : list) if (watchable(a.pkg)) installed.add(a.pkg);
                java.util.LinkedHashMap<String, Long> latest = Habits.recentList(app, installed, 6);
                lately = latest;
                if (Habits.granted(app) && !latest.isEmpty()) {
                    Map.Entry<String, Long> firstRecent = latest.entrySet().iterator().next();
                    recent = new Object[]{firstRecent.getKey(), firstRecent.getValue()};
                }
                ranked = ranked(installed, score, top, recent);
            }
            final Map<String, Float> s = score;
            final Object[] r = recent;
            // what you're partway through outranks habits
            final List<Continue.Item> cw = full || hasLarge ? Continue.all(app, 4) : null;
            // then your own rows from apps that skip Watch Next (Netflix): never the same title twice
            Set<String> seen = new HashSet<>();
            for (int i = 0; cw != null && i < cw.size(); i++) seen.add(Continue.key(cw.get(i).title));
            // what video apps said they were playing (their media sessions): Continue watching where
            // the app never filled Watch Next, and on Fire TV, which has none at all
            if (cw != null) {
                for (Continue.Item it : Watched.recent(app, seen, 4)) {
                    if (cw.size() >= 4) break;
                    if (Watched.alreadyListed(it, cw)) continue;
                    cw.add(it);
                    seen.add(Continue.key(it.title));
                }
            }
            final List<Continue.Item> mine = full ? Continue.channels(app, ranked, seen, 3) : null;
            final Extras x = full ? extras(app, list.size()) : null;
            // what the stack has learned from you, read once for this round
            final Taste.View taste = full ? Taste.view(app) : null;
            // things worth knowing about the TV itself: a remote running flat, storage running out
            final List<String[]> remotes = full ? BtSheet.lowBatteries(app) : null;
            final long freeBytes = full ? freeStorage() : -1;
            final long midnightMs = c.getTimeInMillis();
            final long data = needToday ? dataToday(app, midnightMs) : -2L;
            final List<Intent> pickIntents;
            if (x != null && !x.picks.isEmpty()) {
                pickIntents = new ArrayList<>(x.picks.size());
                for (int i = 0; i < x.picks.size(); i++) pickIntents.add(Picks.watch(app, x.picks.get(i)));
            } else {
                pickIntents = null;
            }
            final boolean showHomeSetup = full && !Profiles.kids(app) && !HomeRole.held(app) && HomeRole.keepsHome(app);
            final String otherHome = showHomeSetup ? HomeRole.otherAtStart(app) : null;
            runOnUiThread(() -> {
                if (isDestroyed() || gen != widgetGen.get() || !prof.equals(Profiles.current(this))) return;
                if (cw != null) cachedContinue = new ArrayList<>(cw);
                if (!first) {
                    applySky(now, rise, set, up, next, phase);
                    applyToday(today, top, memInfo);
                }
                if (needToday) {
                    showData(data);
                } else {
                    late[3] = () -> worker.execute(() -> {
                        final long lateBytes = dataToday(app, midnightMs);
                        runOnUiThread(() -> {
                            if (!isDestroyed() && gen == widgetGen.get() && prof.equals(Profiles.current(this))) showData(lateBytes);
                        });
                    });
                }
                if (s != null) applyStackResolved(cw, mine, s, r, top, now, x, pickIntents, used, taste, remotes, freeBytes, showHomeSetup, otherHome);
                if (first && !widgetsFilled) {
                    widgetsFilled = true;
                    android.util.Log.i("Aura", "start: widgets filled " + (SystemClock.uptimeMillis() - createdAt) + " ms after Aura opened");
                }
            });
        };
        if (!first) {
            worker.execute(round);
            return;
        }
        worker.execute(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 4);
            try {
                round.run();
            } finally {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            }
        });
    }

    /** Every widget has had its first real answer since Aura opened. */
    private boolean widgetsFilled;

    /** The stack's leading card from before the restart, until this start's own are known. */
    private void showKept(KeptCard k) {
        if (stackReady || !HomeShortcut.id(this).isEmpty()) return;
        AppRepo.App owner = k.pkg == null ? null : find(k.pkg);
        if (k.pkg != null && (owner == null || !HomeKeys.allowed(this, k.pkg) || Shows.gone(this).contains(Shows.key(k.pkg, k.title)))) return;
        SmartStack.Slide s = k.slide();
        if (owner != null) {
            s.icon = owner.icon();
            if (s.art == null) s.mark = new AppLogo(owner, HomeGrid.SMALL, false, true);
        }
        stackReady = true;
        stack.setSlides(Collections.singletonList(s));
        refreshInline(1);
    }

    /** The first card that will still mean something after a restart (an app suggestion or a warning won't). */
    private void keepCard(List<SmartStack.Slide> out) {
        if (Profiles.kids(this)) return;
        KeptCard k = null;
        for (int i = 0; i < out.size() && k == null; i++) {
            SmartStack.Slide s = out.get(i);
            boolean watching = getString(R.string.hide_from_the_stack).equals(s.decline);
            k = KeptCard.of(s, Profiles.current(this), watching ? 0 : localDay());
        }
        // nothing but suggested apps: the first of them, without the hour or the "2 hours ago" it was chosen for
        for (int i = 0; i < out.size() && k == null; i++) {
            k = KeptCard.ofApp(out.get(i), Profiles.current(this), getString(R.string.jump_back_in));
        }
        final KeptCard keep = k;
        final Context app = getApplicationContext();
        worker.execute(() -> KeptCard.save(app, keep));
    }

    /**
     * Bytes over Wi-Fi and Ethernet (plus cellular when active) since {@code since}, or -1 when Android won't say. Network
     * statistics come in two-hour buckets, so "today" starts at the bucket holding midnight.
     */
    @SuppressWarnings("deprecation")
    static long dataToday(Context c, long since) {
        // per-network totals arrived in Android 6
        if (Build.VERSION.SDK_INT < 23) return -1;
        android.app.usage.NetworkStatsManager nsm = c.getSystemService(android.app.usage.NetworkStatsManager.class);
        if (nsm == null) return -1;
        ConnectivityManager cm = Compat.svc(c, ConnectivityManager.class);
        int[] types = Compat.onCellular(cm)
                ? new int[]{ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_ETHERNET, ConnectivityManager.TYPE_MOBILE}
                : new int[]{ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_ETHERNET};
        long sum = -1;
        for (int type : types) {
            try {
                android.app.usage.NetworkStats.Bucket b = nsm.querySummaryForDevice(type, null, since, System.currentTimeMillis());
                if (b != null) sum = Math.max(sum, 0) + b.getRxBytes() + b.getTxBytes();
            } catch (Exception ignored) {
                // no usage access, or no such network on this TV
            }
        }
        return sum;
    }

    /**
     * What a hidden sky or Today widget was last told, kept for when it's shown: its words change
     * every minute, and each change laid the whole screen out for something nobody sees. By what
     * it's for: the sky, its weather, Today, Today's data.
     */
    private final Runnable[] late = new Runnable[4];

    /** Widget {@code id} is on show: above the apps, among them, or in the widgets' page. */
    private boolean widgetOnHome(int id) {
        return galleryOn || allWidgets[id].getVisibility() == View.VISIBLE || inlineWidgets[id] != null;
    }

    private final Runnable catchUp = () -> {
        if (isDestroyed()) return;
        for (int i = 0; i < late.length; i++) {
            Runnable r = late[i];
            if (r == null || !widgetOnHome(i < 2 ? 0 : 2)) continue;
            late[i] = null;
            r.run();
        }
    };

    private void showData(long bytes) {
        late[3] = widgetOnHome(2) ? null : () -> showData(bytes);
        if (late[3] != null) return;
        tdDataRow.setVisibility(bytes >= 0 ? View.VISIBLE : View.GONE);
        if (bytes < 0) return;
        double mb = bytes / 1048576.0;
        setIfChanged(tdData, getString(R.string.data_today, mb < 1000 ? Math.round(mb) + " MB" : String.format(Locale.getDefault(), "%.2f GB", mb / 1024)));
    }

    private void applySky(long now, long rise, long set, boolean up, long next, Sun.Phase phase) {
        int color;
        switch (phase) {
            case NIGHT:
                color = 0xFFB9C6FF;
                break;
            case DAWN:
                color = 0xFFFFB8C8;
                break;
            case GOLDEN:
                color = 0xFFFFC98A;
                break;
            default:
                color = 0xFFFFE29A;
        }
        widgetGlow[0] = color;
        late[0] = widgetOnHome(0) ? null : () -> applySky(now, rise, set, up, next, phase);
        if (late[0] != null) return;
        if (auroraTiles) skyW.aurora(color);
        skyKicker.setTextColor(color);
        setIfChanged(skyKicker, "●  " + Sun.label(phase));
        java.text.DateFormat tf = DateFormat.getTimeFormat(this);
        String title = "";
        if (next > 0) {
            long min = (next - now) / 60_000;
            // a whole sentence for each language, not English words strung together
            title = min < 180 ? getString(up ? R.string.sunset_in : R.string.sunrise_in, Words.minutes(min))
                    : getString(up ? R.string.sunset_at : R.string.sunrise_at, tf.format(new Date(next)).toUpperCase(Locale.getDefault()));
        }
        int skyRoom = widgetPx(skyW, 0) - Ui.dp(36);
        Ui.fit(skyTitle, title, Math.max(Ui.dp(100), skyRoom), 20.5f, 13.5f);
        skyArc.set(rise, set, now);
        sunProgress = set > rise && now >= rise && now <= set ? Math.round(100f * (now - rise) / (set - rise)) : -1;
        setIfChanged(skyRise, rise > 0 ? "↑ " + tf.format(new Date(rise)).toUpperCase(Locale.getDefault()) : "");
        setIfChanged(skySet, set > 0 ? tf.format(new Date(set)).toUpperCase(Locale.getDefault()) + " ↓" : "");
        refreshGridSky();
    }

    private void applyToday(long today, String top, ActivityManager.MemoryInfo mi) {
        todayReady = true;
        todayKnown = today >= 0;
        late[2] = widgetOnHome(2) ? null : () -> applyToday(today, top, mi);
        if (late[2] != null) {
            if (mixed != null) refreshLargeApps();
            return;
        }
        int tdRoom = widgetPx(tdW, 2) - Ui.dp(36);
        if (today < 0) {
            Ui.fit(tdValue, getString(R.string.today_screen_time_idle), Math.max(Ui.dp(96), tdRoom), 20f, 13f);
            setIfChanged(tdSub, getString(R.string.hub_controls_hint));
        } else {
            long min = today / 60_000;
            String val = min < 60 ? min + "m" : (min / 60) + "h " + (min % 60) + "m";
            Ui.fit(tdValue, val, Math.max(Ui.dp(96), tdRoom), 30f, 18f);
            AppRepo.App a = top == null ? null : find(top);
            setIfChanged(tdSub, a != null ? getString(R.string.in_apps_mostly, a.label) : getString(R.string.in_apps_so_far));
        }
        long total = mi != null ? mi.totalMem : 0;
        long avail = mi != null ? mi.availMem : 0;
        memory.set(total > 0 ? avail / (float) total : 0f);
        setIfChanged(tdMem, getString(R.string.mb_free, avail / (1024 * 1024)));
        refreshInline(2);
        if (mixed != null) refreshLargeApps();
    }

    /** What the stack shows beyond your own history: new releases on your apps and tonight's pick, art decoded. */
    private static final class Extras {
        final List<Fresh.Show> shows = new ArrayList<>();
        final List<android.graphics.Bitmap> art = new ArrayList<>();
        /** Tonight's picks, two a day, with their posters. */
        final List<Picks.Pick> picks = new ArrayList<>();
        final List<android.graphics.Bitmap> pickArt = new ArrayList<>();
    }

    /** The last extras made, and what they were made from: they're kept until any of it changes. */
    private static Extras extrasKept;
    private static String extrasKey;

    /**
     * Off the main thread: up to four new releases and one pick, with their pictures. They change
     * at most once a day, so they're made once and kept: every press of Home used to read and
     * decode all five pictures again (and the stack then worked out each one's blur again).
     */
    private static Extras extras(Context c, int apps) {
        String key = localDay() + "|" + Fresh.stamp(c) + "|" + Picks.stamp(c)
                + "|" + Prefs.picks(c) + "|" + apps + "|" + Taste.changes + "|" + Profiles.current(c)
                + "|" + SmartStack.artW + "x" + SmartStack.artH;
        synchronized (HomeActivity.class) {
            if (key.equals(extrasKey) && extrasKept != null) return extrasKept;
        }
        Extras x = makeExtras(c);
        synchronized (HomeActivity.class) {
            extrasKept = x;
            extrasKey = key;
        }
        return x;
    }

    /** Short on memory: the kept extras go (the cards on show keep their own pictures). */
    private static synchronized void dropExtras() {
        extrasKept = null;
        extrasKey = null;
    }

    private static Extras makeExtras(Context c) {
        Extras x = new Extras();
        for (Fresh.Show s : Fresh.load(c)) {
            if (x.shows.size() >= 4) break;
            android.graphics.Bitmap b = SmartStack.picture(s.art, 640);
            if (b == null) continue;
            x.shows.add(s);
            x.art.add(b);
        }
        if (Prefs.picks(c)) {
            List<Picks.Pick> pool = new ArrayList<>();
            Taste.View t = Taste.view(c);
            // what you turned down, or passed over day after day, is left out of the pool
            for (Picks.Pick p : Picks.load(c)) if (!t.skip(Continue.key(p.name))) pool.add(p);
            if (!pool.isEmpty()) {
                // two a day, the same two all evening and new ones tomorrow (at your midnight), walking
                // the pool in order: thirty picks last a fortnight, and the pool is renewed weekly
                int n = pool.size(), first = (int) ((localDay() * 2) % n);
                for (int i = 0; i < Math.min(2, n); i++) {
                    Picks.Pick p = pool.get((first + i) % n);
                    android.graphics.Bitmap b = SmartStack.picture(p.poster, 600);
                    if (b == null) continue;
                    x.picks.add(p);
                    x.pickArt.add(b);
                }
            }
        }
        return x;
    }

    /** Days since 1970 on this TV's own calendar: "tomorrow" starts at your midnight, not at UTC's. */
    private static long localDay() {
        long now = System.currentTimeMillis();
        return (now + java.util.TimeZone.getDefault().getOffset(now)) / 86_400_000L;
    }

    /**
     * Your watchable apps, the ones you use (at this hour, today, last) first: the order the stack
     * asks apps for your own rows in. Apps you don't use come only when none are used yet.
     */
    private static List<String> ranked(Set<String> installed, Map<String, Float> score, String top, Object[] recent) {
        final Map<String, Float> weight = new HashMap<>();
        for (String pkg : installed) {
            Float s = score.get(pkg);
            float w = (s != null ? s : 0f) + (pkg.equals(top) ? 2f : 0f) + (recent != null && pkg.equals(recent[0]) ? 1f : 0f);
            if (w > 0f) weight.put(pkg, w);
        }
        List<String> out = new ArrayList<>(weight.isEmpty() ? installed : weight.keySet());
        Collections.sort(out, (a, b) -> {
            Float wa = weight.get(a), wb = weight.get(b);
            return Float.compare(wb != null ? wb : 0f, wa != null ? wa : 0f);
        });
        return out;
    }

    /**
     * The smart stack's cards, most useful first: a new episode of something you're watching (or
     * have opened from the stack before), everything you're partway through (from Watch Next, then
     * from the rows of apps that keep it there instead, such as Netflix), your own picks from those
     * rows, your usual app for this hour, what's new today on the apps you use, what you opened
     * last, what you've watched most today, and tonight's two picks.
     *
     * It learns ({@link Taste}): a card you turn down (hold OK) isn't dealt again, and a suggestion
     * shown on visit after visit that you never opened rests for a while. New releases come from
     * the country's schedule, not your account, so only a show you've opened before, or one release
     * from an app you actually use, makes it. New releases and suggested apps can each be switched off.
     */
    private void applyStack(List<Continue.Item> cw, List<Continue.Item> mine, Map<String, Float> score, Object[] recent,
                            String top, long now, Extras x, Set<String> used, Taste.View taste,
                            List<String[]> remotes, long freeBytes) {
        boolean showHomeSetup = !HomeRole.held(this) && HomeRole.keepsHome(this) && !HomeKeys.live;
        String otherHome = showHomeSetup ? HomeRole.otherAtStart(this) : null;
        applyStackResolved(cw, mine, score, recent, top, now, x, null, used, taste, remotes, freeBytes, showHomeSetup, otherHome);
    }

    private void applyStackResolved(List<Continue.Item> cw, List<Continue.Item> mine, Map<String, Float> score, Object[] recent,
                                    String top, long now, Extras x, List<Intent> pickIntents, Set<String> used, Taste.View taste,
                                    List<String[]> remotes, long freeBytes, boolean showHomeSetup, String otherHome) {
        List<SmartStack.Slide> out = new ArrayList<>();
        Set<String> titles = new HashSet<>();
        Set<String> suggested = new HashSet<>();
        Set<Fresh.Show> following = new HashSet<>();
        boolean suggest = Prefs.on(this, Prefs.STACK_APPS);
        List<String> yourTitles = taste.openedTitles();
        List<Continue.Item> yours = new ArrayList<>(cw);
        if (mine != null) yours.addAll(mine);
        Set<String> gone = Shows.gone(this);
        for (Continue.Item it : yours) {
            if (it.pkg != null && !HomeKeys.allowed(this, it.pkg) || gone.contains(Shows.key(it.pkg, it.title))) continue;
            String key = Continue.key(it.title);
            boolean watching = cw.contains(it) || it.progress > 0f;
            // what you're partway through only goes when you say so; an app's suggestion can also wear out
            if (taste.declined(key) || !watching && taste.tired(key)) continue;
            if (!titles.add(key)) continue;
            SmartStack.Slide s = new SmartStack.Slide();
            AppRepo.App owner = it.pkg == null ? null : find(it.pkg);
            String app = owner != null ? "  ·  " + owner.label : "";
            // A calendar entry never supplies an episode label for someone else's playback URI.
            Fresh.Show fresh = x == null ? null : sameShow(it.title, it.pkg, x.shows);
            s.kicker = it.appOnly && owner != null ? getString(R.string.shows_open_app, owner.label)
                    : (watching ? getString(R.string.continue_watching_caps)
                    : it.kicker != null ? it.kicker : getString(R.string.for_you)) + app;
            s.lead = !watching && it.kicker != null;
            s.title = it.title;
            s.sub = it.sub;
            s.art = it.art;
            s.progress = it.progress;
            s.intent = it.intent;
            s.programmePackage = it.pkg;
            s.label = it.title;
            s.fresh = false;
            s.key = key;
            s.note = itemNote(it);
            s.decline = watching ? getString(R.string.hide_from_the_stack) : getString(R.string.not_interested);
            // what you're watching stays a little longer than a suggestion
            s.dwellMs = watching ? 9_000 : 7_000;
            if (owner != null) {
                s.color = owner.color;
                s.icon = owner.icon();
                if (s.art == null) s.mark = new AppLogo(owner, HomeGrid.SMALL, false, true);
            }
            if (fresh != null) following.add(fresh);
            out.add(s);
        }
        AppRepo.App usual = null;
        float best = 1.2f; // about two recent visits at this hour before it counts as a habit
        for (Map.Entry<String, Float> e : score.entrySet()) {
            AppRepo.App a = watchable(e.getKey()) && HomeKeys.allowed(this, e.getKey()) && !taste.declined(Taste.app(e.getKey()))
                    ? find(e.getKey()) : null;
            if (a != null && e.getValue() > best) {
                best = e.getValue();
                usual = a;
            }
        }
        if (usual != null && suggest) {
            Calendar c = Calendar.getInstance();
            String hour = DateFormat.is24HourFormat(this) ? c.get(Calendar.HOUR_OF_DAY) + ":00"
                    : (c.get(Calendar.HOUR) == 0 ? 12 : c.get(Calendar.HOUR)) + " " + new java.text.DateFormatSymbols().getAmPmStrings()[c.get(Calendar.AM_PM)];
            out.add(appSlide(usual, getString(R.string.your_hour_usual, hour.toUpperCase(Locale.getDefault())), getString(R.string.you_tend_to_open_it)));
            suggested.add(usual.pkg);
        }
        // new today on your streaming apps, with the show's own artwork. A show you've opened from the
        // stack before is yours: its new episode leads, like one you're partway through. Anything
        // else is the country's schedule, not your account: one at most, and only from an app you
        // actually use (when Android says which; usage access off, the most popular one)
        int others = 0;
        for (int i = 0; x != null && Prefs.on(this, Prefs.STACK_NEW) && i < x.shows.size(); i++) {
            Fresh.Show f = x.shows.get(i);
            AppRepo.App owner = find(f.pkg);
            String key = Continue.key(f.name);
            if (owner == null || !HomeKeys.allowed(this, f.pkg) || taste.skip(key) || gone.contains(Shows.key(f.pkg, f.name))) continue;
            // the show you're partway through has its own card, which resumes your episode; the new
            // one is told on a card beside it that only promises to open the app
            boolean yoursNow = following.contains(f), known = yoursNow || Taste.matches(f.name, yourTitles);
            if (!known && (others >= 1 || !used.isEmpty() && !used.contains(f.pkg))) continue;
            if (!titles.add(key) && !yoursNow) continue;
            SmartStack.Slide s = new SmartStack.Slide();
            String label = owner.label;
            s.lead = true;
            s.kicker = known ? getString(R.string.new_episode_out_on, label) : getString(R.string.new_today_on, label);
            s.title = f.name;
            s.sub = f.episode.isEmpty() ? getString(R.string.out_now_on, owner.label) : f.episode;
            s.art = x.art.get(i);
            s.color = owner.color;
            s.icon = owner.icon();
            s.fresh = true;
            s.intent = owner.launch;
            s.programmePackage = owner.pkg;
            s.label = owner.label;
            s.key = key;
            s.decline = getString(R.string.not_interested);
            if (known) {
                out.add(0, s);
            } else {
                others++;
                out.add(s);
            }
        }
        AppRepo.App last = suggest && recent != null && HomeKeys.allowed(this, (String) recent[0])
                && !taste.declined(Taste.app((String) recent[0])) ? find((String) recent[0]) : null;
        if (last != null && suggested.add(last.pkg)) out.add(appSlide(last, getString(R.string.jump_back_in), getString(R.string.opened_ago, Habits.ago(now - (Long) recent[1]))));
        AppRepo.App most = suggest && top != null && watchable(top) && HomeKeys.allowed(this, top)
                && !taste.declined(Taste.app(top)) ? find(top) : null;
        if (most != null && suggested.add(most.pkg)) out.add(appSlide(most, getString(R.string.most_watched_today), getString(R.string.where_most_of_todays_screen)));
        List<SmartStack.Slide> picks = new ArrayList<>();
        for (int i = 0; x != null && i < x.picks.size(); i++) {
            Picks.Pick p = x.picks.get(i);
            String pkey = Continue.key(p.name);
            if (!titles.add(pkey)) continue;
            SmartStack.Slide s = new SmartStack.Slide();
            s.lead = true;
            s.kicker = (i == 0 ? getString(R.string.tonights_pick_caps) : getString(R.string.also_tonight)) + "  ·  " + Picks.why(this, p.why);
            s.title = p.name;
            s.sub = p.line;
            s.art = x.pickArt.get(i);
            s.color = 0xFFE8B04A;
            s.intent = pickIntents != null && i < pickIntents.size() ? pickIntents.get(i) : null;
            s.label = p.name;
            s.dwellMs = 6_000;
            s.key = pkey;
            s.note = p.about != null && !p.about.isEmpty()
                    ? (p.line != null && !p.line.isEmpty() ? p.line + "\n" + p.about : p.about) : p.line;
            s.decline = getString(R.string.not_interested);
            picks.add(s);
        }
        // the TV itself, before anything to watch: a remote about to go flat, and storage running out
        // (a full TV slows down). Each can be put off with hold OK until its reading changes
        for (int i = 0; remotes != null && i < remotes.size(); i++) {
            String[] d = remotes.get(i);
            SmartStack.Slide s = new SmartStack.Slide();
            s.lead = true;
            s.kicker = getString(R.string.battery_low);
            s.title = d[0];
            s.sub = getString(R.string.battery_left, d[1]);
            s.color = 0xFFE8A33A;
            s.icon = getDrawable(R.drawable.ic_bluetooth);
            int pct = 0;
            try {
                pct = Integer.parseInt(d[1]);
                s.progress = Math.max(0.03f, Math.min(1f, pct / 100f));
            } catch (NumberFormatException ignored) {
            }
            s.key = "battery:" + d[2] + ":" + (pct / 5);
            s.decline = getString(R.string.not_now);
            s.action = () -> guarded(this::openBluetooth);
            s.label = d[0];
            s.dwellMs = 8_000;
            out.add(0, s);
        }
        if (freeBytes >= 0 && freeBytes < 600L * 1024 * 1024) {
            SmartStack.Slide s = new SmartStack.Slide();
            s.lead = true;
            s.kicker = getString(R.string.storage_almost_full);
            s.title = getString(R.string.mb_free, freeBytes >> 20);
            s.sub = getString(R.string.a_full_tv_slows_down);
            s.color = 0xFFE06A4A;
            s.icon = getDrawable(R.drawable.ic_info);
            s.progress = Math.max(0.65f, Math.min(0.98f, 1f - freeBytes / (2.5f * 600f * 1024f * 1024f)));
            s.key = "storage:" + (freeBytes >> 20) / 100;
            s.decline = getString(R.string.not_now);
            s.intent = new Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // Android's storage page uninstalls and clears apps: a kids' profile asks for the PIN first
            final Intent room = s.intent;
            s.action = () -> guarded(() -> launch(room, fyW, null));
            out.add(Math.min(out.size(), remotes != null ? remotes.size() : 0), s);
        }
        // Google TV / Fire TV / Shield keeping the Home button: one calm card leads straight to Home setup,
        // and holding OK puts it away with "Not now" if the user prefers opening Aura as an app
        if (showHomeSetup && !Profiles.kids(this) && !(HomeKeys.on(this) && HomeKeys.live)) {
            SmartStack.Slide s = new SmartStack.Slide();
            s.lead = true;
            s.kicker = getString(R.string.home_button);
            s.title = getString(R.string.make_aura_your_home);
            s.sub = getString(R.string.keeps_the_home_button, otherHome);
            s.color = 0xFF4A8FE8;
            s.icon = getDrawable(R.drawable.ic_home);
            s.key = "setup:home";
            s.decline = getString(R.string.not_now);
            s.action = () -> openSettings("home");
            s.label = s.title;
            s.dwellMs = 8_000;
            int sysCount = (remotes != null ? remotes.size() : 0) + (freeBytes >= 0 && freeBytes < 600L * 1024 * 1024 ? 1 : 0);
            out.add(Math.min(out.size(), sysCount), s);
        }
        for (int i = out.size() - 1; i >= 0; i--) if (out.get(i).decline != null && getString(R.string.not_now).equals(out.get(i).decline) && taste.declined(out.get(i).key)) out.remove(i);
        // nine cards at most, so the dots stay a glance: the last suggestions go first, and
        // tonight's picks (dealt last) always keep their places
        while (out.size() + picks.size() > 9 && !out.isEmpty()) out.remove(out.size() - 1);
        out.addAll(picks);
        SmartStack.Slide pin = shortcutCard();
        stack.pinned = pin != null;
        if (pin != null) out.add(0, pin);
        if (out.isEmpty()) {
            // With no recommendations, give the card a job distinct from the first app tile.
            SmartStack.Slide findApps = new SmartStack.Slide();
            findApps.title = getString(R.string.find_an_app);
            findApps.kicker = getString(R.string.apps);
            findApps.sub = getString(R.string.find_placeholder);
            findApps.icon = getDrawable(R.drawable.ic_search);
            findApps.color = 0xff204e69;
            findApps.action = () -> openFind("");
            out.add(findApps);
        }
        stackReady = true;
        stack.setSlides(deal(out, now));
        refreshInline(1);
        keepCard(out);
    }

    /**
     * Fire TV answers most of Android's settings links with a stand-in that only bounces through
     * Amazon's home (or with nothing at all), and keeps its real pages behind a permission only its
     * own apps hold. Its launcher does open Settings itself to any app, by name: there it goes.
     */
    static Intent fireSettings(Context c, Intent wanted) {
        if (!Trouble.fireTv(c)) return wanted;
        android.content.pm.ResolveInfo ri = c.getPackageManager().resolveActivity(wanted, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        String name = ri != null && ri.activityInfo != null ? ri.activityInfo.name : null;
        boolean standIn = name == null
                // Amazon's stand-ins bounce through its home; but its Accessibility one does open the page
                || (name.contains("Dummy") || name.contains("CTS")) && !Settings.ACTION_ACCESSIBILITY_SETTINGS.equals(wanted.getAction())
                // the launcher's own Settings shortcut goes back to Amazon's home
                || "com.amazon.tv.launcher.ui.SettingsActivity".equals(name)
                // Fire TV lacks Android's stock VPN settings activity
                || "android.net.vpn.SETTINGS".equals(wanted.getAction())
                // pages guarded by an activity or application permission Aura doesn't hold would throw
                || !Compat.resolvesAllowed(c, wanted);
        if (!standIn) return wanted;
        Intent fire = new Intent("amazon.intent.action.MAINSETTINGS")
                .setClassName("com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.MainSettingsActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return Compat.resolvesAllowed(c, fire) ? fire : wanted;
    }

    /** Free space where apps keep their data, or -1 when the TV won't say. Off the main thread. */
    private static long freeStorage() {
        try {
            return new android.os.StatFs(android.os.Environment.getDataDirectory().getPath()).getAvailableBytes();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** Control Center, straight to its Bluetooth sheet. */
    private void openBluetooth() {
        openCc(false);
        // a kids' profile is asked for the PIN first
        if (ccOpen) cc.showBluetoothSoon();
    }

    /** Control Center, straight to its Quick Actions sheet. */
    private void openQuickActionsSheet() {
        openCc(false);
        if (ccOpen) cc.openQuickActions();
    }

    /** A few lines about a show or episode for its hold-OK menu: time left, episode line, and synopsis. */
    private String itemNote(Continue.Item it) {
        if (it == null) return null;
        StringBuilder sb = new StringBuilder();
        if (it.leftMin > 0) sb.append(getString(R.string.time_left, Words.minutes(it.leftMin)));
        if (it.sub != null && !it.sub.isEmpty() && (sb.length() == 0 || !it.sub.contains("left"))) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(it.sub);
        }
        if (it.desc != null && !it.desc.isEmpty() && !it.desc.equals(it.sub) && !it.desc.equals(it.title)) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(it.desc);
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    static Fresh.Show sameShow(String title, String pkg, List<Fresh.Show> shows) {
        String t = Continue.key(title);
        for (Fresh.Show s : shows) {
            if (s.pkg.equals(pkg) && Continue.sameSeries(t, Continue.key(s.name))) return s;
        }
        return null;
    }

    private SmartStack.Slide appSlide(AppRepo.App a, String kicker, String sub) {
        SmartStack.Slide s = new SmartStack.Slide();
        s.key = Taste.app(a.pkg);
        s.decline = getString(R.string.dont_suggest, a.label);
        s.kicker = kicker;
        s.title = a.label;
        s.sub = sub;
        s.mark = new AppLogo(a, HomeGrid.SMALL, false, true);
        s.color = a.color;
        s.icon = a.icon();
        s.intent = a.launch;
        s.label = a.label;
        s.dwellMs = 6_000;
        return s;
    }

    /** Settings and the like are tools, not something to suggest watching. */
    private static boolean watchable(String pkg) {
        return !pkg.contains("settings") && !fixedTile(pkg) && HomeArrangement.widget(pkg) < 0 && !pkg.equals("com.android.vending");
    }

    // ---- focus -------------------------------------------------------------------------------

    private void focusSide(int i) {
        if (side.isEmpty()) return;
        sideAt = Math.max(0, Math.min(side.size() - 1, i));
        // the zone is set here as well as on the focus change: in touch mode no focus change
        // comes, and the next key would have moved from wherever the zone last was
        zone = SIDE;
        side.get(sideAt).requestFocus();
    }

    private SmartStack.Slide shortcutCard() {
        String id = HomeShortcut.id(this);
        if (id.isEmpty()) return null;
        SmartStack.Slide s = new SmartStack.Slide();
        s.lead = true;
        s.kicker = getString(R.string.home_ok);
        s.title = "shows:mine".equals(id) ? getString(R.string.shows_name) : getString(R.string.watch_tv_now);
        s.sub = "shows:mine".equals(id) ? getString(R.string.shows_continue) : HomeShortcut.label(this);
        s.icon = getDrawable(R.drawable.ic_home);
        s.color = 0xff107974;
        s.action = () -> openShortcut(id, false);
        // SmartStack supplies a 16:9 drawing area already on the right.
        // Keep the artwork clear of the page dots and the Next prompt.
        int symbol = "shows:mine".equals(id) ? R.drawable.ic_library_stack : R.drawable.ic_tv_source;
        s.mark = (canvas, w, h) -> {
            android.graphics.drawable.Drawable mark = getDrawable(symbol);
            int x = Math.round(w * .60f), y = h / 2;
            int half = Math.round(h * .42f);
            mark.setBounds(x - half, y - half, x + half, y + half);
            mark.draw(canvas);
        };
        return s;
    }

    private boolean focusShortcut() {
        if (stack == null || HomeShortcut.id(this).isEmpty()) return false;
        int i = widgets.indexOf(fyW);
        int tile = inlineWidgets[1] == null ? -1 : cells.indexOf(inlineWidgets[1]);
        if (i < 0 && tile < 0) return false;
        if (!stack.pinned || stack.current() == null) {
            stackReady = stack.pinned = true;
            stack.setSlides(Collections.singletonList(shortcutCard()));
        }
        stack.first();
        hideShelf();
        if (i >= 0) focusWidget(i);
        else focusGrid(tile);
        return true;
    }

    private int shortcutRequest;
    private void openShortcut(String id, boolean force) {
        int request = ++shortcutRequest;
        String owner = Profiles.current(this);
        View anchor = inlineWidgets[1] == null ? fyW : inlineWidgets[1].card;
        worker.execute(() -> {
            HomeShortcut.Target target = HomeShortcut.resolve(getApplicationContext(), id);
            runOnUiThread(() -> {
                if (request != shortcutRequest || !resumed || isDestroyed() || overlayOpen() || ccOpen
                        || !owner.equals(Profiles.current(this)) || !id.equals(HomeShortcut.id(this))
                        || !anchor.hasFocus()) return;
                if (target.intent == null || target.standby && !force) {
                    shortcutHelp(id, anchor, target.standby);
                } else if ("shows:mine".equals(id)) {
                    // Same in-process route as Settings. Do not animate a full
                    // Home layer or write app history beneath our own library.
                    try {
                        startActivity(target.intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
                    } catch (RuntimeException unavailable) {
                        shortcutHelp(id, anchor, false);
                    }
                } else launch(target.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), anchor, HomeShortcut.label(this),
                        () -> shortcutHelp(id, anchor, false));
            });
        });
    }

    private void shortcutHelp(String id, View anchor, boolean standby) {
        boolean input = id.startsWith("input:");
        List<AppMenu.Item> options = new ArrayList<>();
        options.add(new AppMenu.Item(R.drawable.ic_play, getString(standby ? R.string.home_ok_switch : R.string.home_ok_retry),
                () -> { closeMenu(anchor); openShortcut(id, true); }));
        if (input) options.add(new AppMenu.Item(R.drawable.ic_hdmi, getString(R.string.home_ok_choose),
                () -> { closeMenu(anchor); openCc(true); }));
        options.add(new AppMenu.Item(R.drawable.ic_settings, getString(R.string.home_ok_other),
                () -> { closeMenu(anchor); openSettings(HomeShortcut.KEY); }));
        options.add(new AppMenu.Item(R.drawable.ic_home, getString(R.string.home_ok_back), () -> closeMenu(anchor)));
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuBack = anchor;
        menu.recover(anchor, HomeShortcut.label(this), getString(standby ? R.string.home_ok_standby
                : input ? R.string.home_ok_missing : R.string.home_ok_app_missing, HomeShortcut.label(this)), options);
    }

    private void focusWidget(int i) {
        if (widgets.isEmpty()) {
            focusGrid(gridAt);
            return;
        }
        widgetAt = Math.max(0, Math.min(widgets.size() - 1, i));
        zone = contentZone = WIDGETS;
        scrollTo(0);
        widgets.get(widgetAt).requestFocus();
    }

    private void focusGrid(int i) {
        if (cells.isEmpty() || ccOpen) return;
        gridAt = Math.max(0, Math.min(cells.size() - 1, i));
        reveal(gridAt);
        cells.get(gridAt).card.requestFocus();
    }

    private float maxScroll() {
        if (paged || cells.isEmpty()) return 0f;
        int lines = gridLines();
        float screen = root.getHeight() > 0 ? root.getHeight() / Ui.density : 540f;
        float end = gridY() + (lines - 1) * ROW_H + TILE_H + 44 - screen; // last row and its name in view
        // when everything fits, the last row's name (30 of those 44 dp) with it, stay put
        return end < 14 ? 0f : end;
    }

    /**
     * The first row shares the screen with the widgets; deeper rows settle on one steady line,
     * but never past the point where the last row sits at the bottom: no empty screen below it.
     */
    private float scrollFor(int row) {
        if (row == 0 || paged) return 0;
        float end = maxScroll();
        if (end <= 0f) return 0;
        return Math.max(0, Math.min(gridY() + row * ROW_H - FOCUS_LINE, end));
    }

    /**
     * The page's travel up and down (px): its scroll on the page spring, plus the give at the end of
     * the apps on a springier one of its own; each made the first time it moves.
     */
    private Spring.Glide scroll;
    private Spring.Mover give, giveX;
    private float scrollY, giveY, giveOut, giveOutX;
    /** The tile giving at the end of its row, and its place among the cells then. */
    private Cell giveCell;
    private int giveAt;
    private float scrollBlurY;

    /** Where cell {@code k} sits across: its column, plus the give if it's the tile giving at its row's end. */
    private float placeX(int k, Cell c) {
        return cellX(k) + (c == giveCell && giveX != null ? giveX.value() : 0f);
    }

    /** The page still well on its way up or down: sideways presses stay among the tiles, as in Android TV's own rows. */
    private boolean scrollingV() {
        return scroll != null && scroll.moving() && Math.abs(scroll.target() - scroll.value()) > Ui.dpf(24);
    }

    private void placePage() {
        float ty = scrollY + giveY;
        page.setTranslationY(ty);
        positionHomeTabs(ty);
        // the glass samples the photo at its own position, so visible panes repaint as they travel
        repaintScrollGlass(ty, (scroll == null || !scroll.moving()) && (give == null || !give.moving()));
    }

    /** Moves the centered category bar smoothly upward with scroll until it docks cleanly at the header. */
    private void positionHomeTabs(float ty) {
        if (homeTabBar == null || dock) return;
        float rest = Ui.dpf(TABS_REST_Y - headerSpace() - gridLift() / 2f), dockY = Ui.dpf(TABS_DOCK_Y);
        float raw = rest + ty;
        float y = Math.max(dockY, raw);
        if (homeTabBar.getTranslationY() != y) homeTabBar.setTranslationY(y);
        float dockFrac = Ui.clamp((rest - raw) / Math.max(1f, rest - dockY), 0f, 1f);
        if (homeTabs != null) homeTabs.setDocked(dockFrac);
        if (stickyTopScrim != null) {
            // Even without category tabs, a soft top scrim cushions scrolling tiles below the edge.
            float a = homeTabs != null && homeTabs.getVisibility() == View.VISIBLE ? dockFrac : dockFrac * 0.72f;
            if (stickyTopScrim.getAlpha() != a) stickyTopScrim.setAlpha(a);
            if (Ui.light) {
                int vis = a > 0f ? View.VISIBLE : View.INVISIBLE;
                if (stickyTopScrim.getVisibility() != vis) stickyTopScrim.setVisibility(vis);
            }
        }
    }

    /**
     * The glass samples the photo at its own place, so panes repaint as the page travels: every 6dp
     * (under one texel of the blur, so no step shows) and once more where it stops, and only the
     * panes on screen.
     */
    private void repaintScrollGlass(float ty, boolean done) {
        syncGridMoving();
        if (!done && Math.abs(ty - scrollBlurY) < Ui.dpf(Ui.light ? 24 : 6)) return;
        scrollBlurY = ty;
        int w = root.getWidth() > 0 ? root.getWidth() : Ui.dp(960);
        int h = root.getHeight() > 0 ? root.getHeight() : Ui.dp(540);
        for (int i = 0; i < widgets.size(); i++) {
            Widget wv = widgets.get(i);
            if (wv.followsWallpaper() && wv.getAlpha() > 0f && !(Ui.light && cardOn(wv) != null)) wv.invalidate();
        }
        if (dock) dockGlass.invalidate();
        for (int i = 0; i < cells.size(); i++) {
            Cell c = cells.get(i);
            float x = c.getX();
            // cells are placed by translation: getY() is where one sits on the page
            float top = c.getY() + c.card.getTop() + ty;
            boolean onScreen = c.getAlpha() > 0f
                    && x + Ui.dp(tileWidth(c.span)) >= -Ui.dp(32) && x <= w + Ui.dp(32)
                    && top + c.card.getHeight() >= -Ui.dp(32) && top <= h + Ui.dp(32);
            if (!onScreen) {
                c.card.dropRestBaked();
            } else if (c.card.glass != null) {
                c.card.invalidate();
            }
        }
    }

    /**
     * Down past the last row: in the tvOS style All Apps rises from below; in the Aura style the
     * page gives a little. A held key stops at the last row, so scrolling down fast never opens it.
     */
    private void downPastEnd() {
        if (held) return;
        if (dock && !Profiles.kids(this)) openAllApps();
        else bounce(true);
    }

    /**
     * The end of the apps: the page (or the tile at a row's end) gives a little, then springs back,
     * so the edge is felt rather than met with nothing. The page's give rides on its scroll.
     */
    private void bounce(boolean vertical) {
        if (vertical) {
            if (give != null && give.moving()) return;
            if (give == null) give = new Spring.Mover(new Spring(0.30, 0.45), 1f, 0f, v -> {
                giveY = v;
                // pushed out far enough: back it springs, carrying on a touch first
                if (giveOut != 0f && Math.abs(v) >= Math.abs(giveOut) * 0.85f) {
                    giveOut = 0f;
                    give.to(0f);
                }
                placePage();
            });
            giveOut = Ui.dpf(-16);
            give.to(giveOut);
            return;
        }
        // the whole tile gives, on top of its place in the row: the card's own moves are its focus
        if (giveX != null && giveX.moving()) return;
        giveAt = gridAt;
        giveCell = cells.get(gridAt);
        if (giveX == null) giveX = new Spring.Mover(new Spring(0.30, 0.45), 1f, 0f, v -> {
            if (giveOutX != 0f && Math.abs(v) >= Math.abs(giveOutX) * 0.85f) {
                giveOutX = 0f;
                giveX.to(0f);
            }
            if (giveAt < cells.size() && cells.get(giveAt) == giveCell) giveCell.setTranslationX(placeX(giveAt, giveCell));
        });
        giveOutX = Ui.dpf(10);
        giveX.to(giveOutX);
    }

    private void scrollTo(float target) {
        scrollTo(target, false);
    }

    /** Scan for artwork only once, after both the page and its row have their final targets. */
    private void scrollTo(float target, boolean shifted) {
        if (target == scrollTarget) {
            if (shifted) windowMoved();
            return;
        }
        scrollTarget = target;
        float to = -Ui.dpf(target);
        if (scroll == null) scroll = new Spring.Glide(Spring.smooth(), SMOOTH_MS, 1f, scrollY, v -> {
            scrollY = v;
            placePage();
        });
        scroll.to(to, Ui.scrollFloorMs(root, Math.abs(to - scroll.value()), true));
        syncScrollChrome(target);
        windowMoved();
    }

    private void dragScrollTo(float target) {
        float to = -Ui.dpf(target);
        if (target == scrollTarget && Math.abs(scrollY - to) < 0.5f) return;
        scrollTarget = target;
        if (scroll != null) {
            scroll.jump(to);
        } else {
            scrollY = to;
            placePage();
        }
        syncScrollChrome(target);
        windowMoved();
    }

    private void syncScrollChrome(float target) {
        // the greeting and the status pill leave on any scroll (the apps pass beneath them); the
        // widgets only once they're half off screen, so a short scroll never empties the top
        boolean top = target == 0, shown = dock ? top : target < WIDGET_Y + WIDGET_H / 2f;
        if (top != greetingShown) {
            greetingShown = top;
            fade(greeting, top);
            if (!dock) fade(status, top);
            else updateDockHint();
        }
        if (shown != dashboard) {
            dashboard = shown;
            syncStackHold();
            for (View v : new View[]{skyW, fyW, tdW, hubW, moreW}) if (v != null) sink(v, shown);
        }
    }

    /**
     * The dashboard doesn't vanish as the apps scroll over it: it sinks into the photograph, a
     * little smaller, falling behind the page as it goes, and rises back into place on the way up.
     */
    private static void sink(View v, boolean in) {
        v.animate().alpha(in ? 1f : 0f).scaleX(in ? 1f : 0.9f).scaleY(in ? 1f : 0.9f).translationY(in ? 0f : Ui.dpf(28))
                .setDuration(Ui.light ? (in ? Ui.LOW_FOCUS_IN : Ui.CLOSE) : (in ? 560 : 420))
                .setStartDelay(Ui.light ? 0 : (in ? 80 : 0)).setInterpolator(Ui.EMPHASIZED).start();
    }

    private static void fade(View v, boolean in) {
        v.animate().alpha(in ? 1f : 0f).setDuration(Ui.light ? (in ? Ui.LOW_FOCUS_IN : Ui.CLOSE) : (in ? 420 : 240))
                .setStartDelay(Ui.light ? 0 : (in ? 120 : 0)).setInterpolator(Ui.SOFT).start();
    }

    private void returnToContent() {
        if (contentZone == WIDGETS || cells.isEmpty()) focusWidget(widgetAt);
        else focusGrid(gridAt);
    }

    /**
     * Nothing on home at all (every app hidden, an empty kids' profile): the remote must still
     * reach somewhere, or it's stuck with nowhere to go.
     */
    private void landEmpty() {
        if (!widgets.isEmpty()) focusWidget(widgetAt);
        else if (dock) topCc.requestFocus();
        else enterSide();
    }

    private void enterSide() {
        if (sideHidden) return;
        View s = Nav.next(side, getCurrentFocus(), View.FOCUS_LEFT);
        if (s != null) s.requestFocus();
        else focusSide(sideAt);
    }

    /** The widget above a column of apps: the one spanning its centre, else the nearest. */
    private int widgetForCol(int col) {
        float cx = col * (TILE_W + GAP) + TILE_W / 2f, best = Float.MAX_VALUE;
        int at = 0;
        for (int n = 0; n < widgets.size(); n++) {
            float d = cx >= widgetX[n] && cx <= widgetX[n] + widgetW[n] ? 0 : Math.abs(cx - (widgetX[n] + widgetW[n] / 2f));
            if (d < best) {
                best = d;
                at = n;
            }
        }
        return at;
    }

    /** Down from a widget: back to the column you came up from, else the one under its centre. */
    private int colForWidget(int w) {
        if (lastCol >= 0 && widgetForCol(lastCol) == w) return lastCol;
        float c = widgetX[w] + widgetW[w] / 2f;
        return Math.max(0, Math.min(COLS - 1, Math.round((c - TILE_W / 2f) / (TILE_W + GAP))));
    }

    // ---- live preview of a connected source ------------------------------------------------

    private android.media.tv.TvView preview;
    private String previewId;
    private Cell previewCell;
    private final Runnable startPreview = this::startPreview;

    private static Card.FocusListener chain(Card.FocusListener a, Card.FocusListener b) {
        return (card, gained) -> {
            if (a != null) a.onFocus(card, gained);
            b.onFocus(card, gained);
        };
    }

    /**
     * A TvView tuned to the input's passthrough channel, muted, laid over the focused tile a few
     * dp inside its glass. It exists only while the tile has focus, so it costs nothing otherwise.
     */
    private void startPreview() {
        if (!resumed || ccOpen || photo || previewCell == null || !previewCell.card.isFocused()) return;
        stopPreview();
        int i = cells.indexOf(previewCell);
        if (i < 0) return;
        float inset = Ui.dpf(6);
        try {
            preview = new android.media.tv.TvView(this);
            if (Build.VERSION.SDK_INT >= 24) preview.setZOrderMediaOverlay(true);
            preview.setStreamVolume(0f);
            preview.setAlpha(0f);
            preview.setCallback(new android.media.tv.TvView.TvInputCallback() {
                @Override
                public void onVideoAvailable(String inputId) {
                    if (preview != null) preview.animate().alpha(1f).setStartDelay(0).setDuration(380).setInterpolator(Ui.SOFT).start();
                }

                @Override
                public void onVideoUnavailable(String inputId, int reason) {
                    if (preview != null) preview.animate().alpha(0f).setStartDelay(0).setDuration(200).start();
                }
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(Ui.dpf(TILE_W) - 2 * inset), Math.round(Ui.dpf(TILE_H) - 2 * inset));
            preview.setTranslationX(cellX(i) + inset);
            preview.setTranslationY(cellY(i) + inset);
            // match the focused tile's lift
            preview.setScaleX(1.1f);
            preview.setScaleY(1.1f);
            page.addView(preview, lp);
            preview.tune(previewId, TvContract.buildChannelUriForPassthroughInput(previewId));
        } catch (RuntimeException e) {
            stopPreview();
        }
    }

    private void stopPreview() {
        handler.removeCallbacks(startPreview);
        if (preview == null) return;
        try {
            preview.reset();
        } catch (RuntimeException ignored) {
        }
        page.removeView(preview);
        preview = null;
    }

    /** Where focus waits while the tile that had it is rebuilt (made in buildUi, focusable only then). */
    private View parking;

    /** Focus onto the page's holder, which draws nothing, as leanback's grid parks it on itself. */
    private boolean park() {
        parking.setFocusable(true);
        parking.setFocusableInTouchMode(true);
        if (parking.requestFocus()) return true;
        unpark();
        return false;
    }

    /** The holder takes focus no more, once focus has left it: taken from it, Android would hand focus to the first view it finds. */
    private void unpark() {
        if (parking.isFocused()) return;
        parking.setFocusableInTouchMode(false);
        parking.setFocusable(false);
    }

    private void onFocusMoved(View n) {
        if (n == null || ccOpen || settings.isOpen() || switcher.isOpen()) return;
        // waiting on the page while tiles are rebuilt: as far as home goes, nothing has moved
        if (n == parking) return;
        if (parking.isFocusable()) unpark();
        glints = 0;
        if (resumed && !Backdrop.calm) {
            handler.removeCallbacks(glintTick);
            handler.postDelayed(glintTick, 6500);
        }
        // the card you're looking at stays put; in light mode, so does the stack of a home left alone
        stack.setFocused(n == fyW || inlineWidgets[1] != null && n == inlineWidgets[1].card);
        beside[0].setFocused(n == hubW || inlineWidgets[3] != null && n == inlineWidgets[3].card);
        beside[1].setFocused(n == moreW);
        syncStackHold();
        int i = side.indexOf(n);
        // the tvOS style's sidebar slides in only while it has focus
        if (dock && !sideHidden) sideShown(i >= 0, true);
        if (dock) topShown(tops.contains(n), true);
        if (homeBatchBar != null && homeBatchBar.isOpen() && (n == homeBatchBar || isDescendantOf(n, homeBatchBar))) {
            return;
        }
        if (tops.contains(n)) {
            zone = TOP;
            n.getLocationInWindow(loc);
            glide(loc[0] + n.getWidth() / 2f, loc[1] + n.getHeight() / 2f, SIDE_GLOW);
            return;
        }
        if (i >= 0) {
            zone = SIDE;
            sideAt = i;
            n.getLocationInWindow(loc);
            glide(loc[0] + n.getWidth() / 2f, loc[1] + n.getHeight() / 2f, SIDE_GLOW);
            return;
        }
        if (n.getParent() == homeTabs) {
            zone = TABS;
            // the cards of the app the focus came up from stay while it passes through the categories:
            // Up again reaches them. Taking them down here put the widgets back, and the cards out of reach
            if (!shelfOfFocusedApp()) hideShelf();
            scrollTo(0);
            n.getLocationInWindow(loc);
            glide(loc[0] + n.getWidth() / 2f, loc[1] + n.getHeight() / 2f, SIDE_GLOW);
            return;
        }
        i = shelf.cards.indexOf(n);
        if (i >= 0) {
            zone = SHELF;
            shelfAt = i;
            n.getLocationInWindow(loc);
            glide(loc[0] + n.getWidth() / 2f, loc[1] + n.getHeight() / 2f, ((Card) n).color);
            return;
        }
        i = widgets.indexOf(n);
        if (i >= 0) {
            hideShelf();
            zone = contentZone = WIDGETS;
            widgetAt = i;
            float cy = (dock ? gridY() - 18 - 22 - WIDGET_H : WIDGET_Y) + WIDGET_H / 2f;
            glide(Ui.dpf(pageX() + widgetX[i] + widgetW[i] / 2f), Ui.dpf(cy), glowOf(widgets.get(i)));
            return;
        }
        // The remote sets gridAt before it asks for focus. Search only on touch or restored focus.
        if (!(n.getParent() instanceof Cell)) return;
        i = gridAt >= 0 && gridAt < cells.size() && cells.get(gridAt).card == n
                ? gridAt : cells.indexOf(n.getParent());
        if (i < 0 || cells.get(i).card != n) return;
        zone = contentZone = GRID;
        gridAt = i;
        glideToCell();
        shelfFor(i);
    }

    private void glideToCell() {
        Cell c = cells.get(gridAt);
        glide(cellX(gridAt) + Ui.dpf(tileWidth(c.span) / 2f),
                cellY(gridAt) + Ui.dpf(tileHeight(c.span) / 2f - scrollTarget), c.card.color);
    }

    /** The coloured light glides to where focus is heading (not where the scrolling page is now) and takes its colour. */
    private void glide(float cx, float cy, int color) {
        float w = Math.max(1, root.getWidth()), h = Math.max(1, root.getHeight());
        bloom.moveTo(cx / w, cy / h, 900);
        bloom.setColor(color, 700);
        // while a key is held the parallax waits: restarting it every hop would keep the GPU at full rate
        if (!held && !Backdrop.calm && !Perf.lowEnd(this)) backdrop.setParallax(-(cx / w - 0.5f) * Ui.dpf(24));
    }

    // ---- attention: soft while you browse, sharp when you rest, a title card when you leave ----

    private void wake() {
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        if (photo) setPhoto(false);
        if (racked) setRacked(false);
        updateDockHint();
        // nothing drifts into photo mode under an open panel: the next press would only wake it
        if (resumed && !ccOpen && !editing && !batchMode && !overlayOpen()) {
            handler.postDelayed(rack, RACK_MS);
            // a song playing: the photograph and the song's quiet bar come sooner, as a screensaver
            // of Aura's own (the full-screen player no longer takes over by itself)
            if (Prefs.saverEnabled(this)) handler.postDelayed(goPhoto, listening != null ? MUSIC_PHOTO_MS : PHOTO_MS);
        }
        syncTvosAerial();
    }

    /** With music on, how long home idles before the photograph and the song take the screen. */
    private static final long MUSIC_PHOTO_MS = 20_000;

    /** The song's small bar over the photograph in photo mode, while music plays; null otherwise. */
    private MusicStrip photoMusic;

    /** Music scenes, when switched on: an aerial video behind a fuller player, in place of the small bar. */
    private MusicScene scene;

    private void photoMusic(boolean on) {
        if (!on) {
            story.setNewsAllowed(true);
            MusicStrip m = photoMusic;
            photoMusic = null;
            if (m != null) m.stop();
            MusicScene sc = scene;
            scene = null;
            if (sc != null) {
                sc.stop();
                // a video stopped mid-change never says it's gone: what it covered comes back regardless
                underVideo(false);
                syncTvosAerial();
                // the music ended on its own: the clock and the caption it covered come back
                if (photo && resumed && !quietScreen) story.reveal(0);
            }
            return;
        }
        MediaWatch.Playing p = listening != null ? listening : MediaWatch.now(this);
        if (photoMusic != null || scene != null || p == null || p.controller == null || !p.playing) return;
        story.setNewsAllowed(false);
        // the video's safe connection to Apple's server needs Android 7's network rules
        if (Prefs.on(this, Prefs.SCENES) && Build.VERSION.SDK_INT >= 24) {
            startScene(p.controller);
            return;
        }
        final MusicStrip m = new MusicStrip(this);
        FrameLayout.LayoutParams ml = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.START);
        // bottom left, across from the caption (the clock is up top)
        ml.leftMargin = Ui.dp(64);
        ml.bottomMargin = Ui.dp(56);
        root.addView(m, root.indexOfChild(story) + 1, ml);
        NightGlass.raise(root);
        photoMusic = m;
        try {
            m.start(p.controller, () -> {
                root.removeView(m);
                if (photoMusic == m) photoMusic = null;
                newsAfterMusic();
            });
        } catch (RuntimeException e) {
            // the player went as it was asked for
            root.removeView(m);
            photoMusic = null;
            newsAfterMusic();
        }
    }

    private void newsAfterMusic() {
        // the next song began while the last one's bar was fading
        if (photoMusic != null || scene != null) return;
        story.setNewsAllowed(true);
        if (photo) story.startNews();
    }

    private void startScene(android.media.session.MediaController c) {
        releaseTvosAerial();
        final MusicScene[] made = new MusicScene[1];
        made[0] = new MusicScene(this, () -> {
            root.removeView(made[0]);
            if (scene != made[0]) return;
            scene = null;
            underVideo(false);
            // the music's player went (its app closed): the photograph's own clock and story come back
            story.setNewsAllowed(true);
            if (photo) story.reveal(0);
            syncTvosAerial();
        });
        scene = made[0];
        scene.onQuiet = this::quietScreen;
        // under an opaque video the photograph's drift (a new one decoded every minute and a half) was all for nothing
        scene.onShown = () -> {
            backdrop.stop();
            underVideo(true);
        };
        scene.onLost = () -> {
            underVideo(false);
            if (resumed) backdrop.start();
        };
        // above the photograph and its story, which it covers
        root.addView(scene, root.indexOfChild(story) + 1, match());
        NightGlass.raise(root);
        story.hide(400);
        try {
            scene.start(c);
        } catch (RuntimeException e) {
            Trouble.caught("music scene", e);
            MusicScene sc = scene;
            scene = null;
            if (sc != null) sc.stop();
            underVideo(false);
            story.setNewsAllowed(true);
            if (photo) story.reveal(0);
            if (resumed) backdrop.start();
        }
    }

    /**
     * A scene's video fills the screen: the photograph, its light and its shading stop drawing
     * beneath it, as under Control Center (the video's surface only clears what they drew).
     */
    private void underVideo(boolean on) {
        int v = on ? View.INVISIBLE : View.VISIBLE;
        backdrop.setVisibility(v);
        scrim.setVisibility(v);
        // light mode has no light at all (see applyLight)
        if (bloom.getVisibility() != View.GONE) bloom.setVisibility(v);
    }

    private boolean overlayOpen() {
        return welcome != null || saverPreview != null || settings != null && settings.isOpen() || folderPanel != null && folderPanel.isOpen()
                || switcher != null && switcher.isOpen() || nowPlaying != null && nowPlaying.isOpen()
                || menu != null && menu.isOpen() || ask != null && ask.isOpen() || findPanel != null && findPanel.isOpen()
                || weatherSheet != null && weatherSheet.isOpen() || newsSheet != null && newsSheet.isOpen() || gallery != null && gallery.isOpen() || who != null && who.isOpen() || allApps != null && allApps.isOpen()
                || speedSheet != null && speedSheet.isOpen() || watchOpen();
    }

    private void setRacked(boolean on) {
        racked = on;
        // light mode: nothing turns over on a home left alone (the card in focus holds anyway)
        syncStackHold();
        long ms = Ui.reduceMotion ? 0 : Ui.light || Perf.lowEnd(this) ? 160 : on ? 2600 : 520;
        backdrop.setDefocus(on ? 0f : homeDefocus(), ms);
        bloom.setStrength(on ? 0.35f * glow() : glow(), ms);
    }

    /** After dark the coloured light is softer, so the room isn't lit up by the menu. */
    private static float glow() {
        return Sun.phase(System.currentTimeMillis()) == Sun.Phase.NIGHT ? 0.7f : 1f;
    }

    private boolean photoHintShown, photoConfirmHeld, photoPinFired;
    private final Runnable photoLongPin = () -> {
        if (!photo || scene != null || !photoConfirmHeld || isDestroyed()) return;
        photoPinFired = true;
        boolean pinned = backdrop.togglePin(this);
        hud(R.drawable.ic_check, getString(pinned ? R.string.wall_pinned : R.string.wall_unpinned));
    };

    private void setPhoto(boolean on) {
        setPhoto(on, false);
    }

    private void setPhoto(boolean on, boolean automatic) {
        if (photo == on) return;
        photoHintShown = false;
        photoConfirmHeld = false;
        photoPinFired = false;
        handler.removeCallbacks(photoLongPin);
        stack.hold(on || getCurrentFocus() == fyW); // nothing changes behind the title card
        photo = on;
        updateDockHint();
        backdrop.setPhotoMode(on, automatic);
        boolean quick = Ui.light || Ui.reduceMotion || Perf.lowEnd(this);
        if (on) {
            stopPreview();
            racked = true;
            backdrop.setDefocus(0f, quick ? 160 : 2000);
            bloom.setStrength(0f, quick ? 160 : 2000);
            story.setClockAllowed(Prefs.on(this, Prefs.SAVER_CLOCK));
            story.tick(Calendar.getInstance());
            // the news isn't begun just to be put away for a song
            photoMusic(true);
            if (scene == null) story.reveal(900);
            // nothing playing: a quiet moment to compile a new version of Aura, for TVs that never start its screensaver
            MediaWatch.Playing p = MediaWatch.now(this);
            if (p == null || !p.playing) Warm.self(this);
        } else {
            Warm.stop();
            photoMusic(false);
            racked = false;
            backdrop.setDefocus(homeDefocus(), 520);
            bloom.setStrength(glow(), 520);
            story.hide(300);
            home.setVisibility(View.VISIBLE);
            if (tickMissed && resumed && saverPreview == null && !quietScreen) tick();
            if (!ccOpen && !overlayOpen()) returnToContent();
        }
        home.animate().alpha(on ? 0f : 1f).translationY(on && dock && !Ui.reduceMotion ? Ui.dpf(140) : 0f)
                .setDuration(Ui.reduceMotion ? 0 : quick ? 160 : on ? (dock ? 680 : 1600) : 420)
                .setStartDelay(0).setInterpolator(dock ? Ui.EMPHASIZED : Ui.SOFT)
                .withEndAction(on ? () -> {
                    if (photo) home.setVisibility(View.INVISIBLE);
                } : null).start();
    }

    // ---- touch, pointer & gamepad ------------------------------------------------------------

    private boolean touchWoke, touchDragging;
    private float touchDownX, touchDownY, touchLastY;
    private int touchSlop;
    private long lastStickAt;
    private int lastStickDir;

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e == null) return super.dispatchTouchEvent(e);
        keyAt = SystemClock.uptimeMillis();
        lastKeyAt = keyAt;
        if (backdrop != null) backdrop.keyed(keyAt);
        int act = e.getActionMasked();
        if (quietScreen || saverPreview != null || photo || touchWoke) {
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                touchWoke = true;
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                touchWoke = false;
                if (quietScreen) wakeQuietScreen();
                else if (saverPreview != null) closeSaverPreview();
                else if (photo) wake();
                return true;
            }
            if (act == MotionEvent.ACTION_CANCEL) {
                touchWoke = false;
                return true;
            }
            return true;
        }
        if (act == MotionEvent.ACTION_DOWN) wake();
        boolean canScrollPage = !overlayOpen() && !ccOpen && !editing
                && splash == null && (speedSheet == null || !speedSheet.isOpen());
        if (canScrollPage) {
            if (touchSlop == 0) touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
            if (act == MotionEvent.ACTION_DOWN) {
                touchDragging = false;
                touchDownX = e.getX();
                touchDownY = e.getY();
                touchLastY = touchDownY;
            } else if (act == MotionEvent.ACTION_MOVE) {
                if (!touchDragging) {
                    float dx = Math.abs(e.getX() - touchDownX);
                    float dy = Math.abs(e.getY() - touchDownY);
                    if (dy > touchSlop && dy > dx && maxScroll() > 0f) {
                        touchDragging = true;
                        touchLastY = e.getY();
                        MotionEvent cancel = MotionEvent.obtain(e);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                    }
                }
                if (touchDragging) {
                    float deltaDp = (touchLastY - e.getY()) / Math.max(0.5f, Ui.density);
                    touchLastY = e.getY();
                    float max = maxScroll();
                    if (max > 0f) dragScrollTo(Ui.clamp(scrollTarget + deltaDp, 0f, max));
                    return true;
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (touchDragging) {
                    touchDragging = false;
                    repaintScrollGlass(scrollY + giveY, true);
                    return true;
                }
            }
        } else if (touchDragging && (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL)) {
            touchDragging = false;
        }
        return super.dispatchTouchEvent(e);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if (e == null) return super.onGenericMotionEvent(e);
        int src = e.getSource();
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_SCROLL
                && (src & InputDevice.SOURCE_CLASS_POINTER) != 0) {
            float vScroll = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (vScroll != 0f) {
                keyAt = SystemClock.uptimeMillis();
                lastKeyAt = keyAt;
                if (backdrop != null) backdrop.keyed(keyAt);
                if (quietScreen) {
                    wakeQuietScreen();
                    return true;
                }
                if (photo) {
                    wake();
                    return true;
                }
                if (!overlayOpen() && !ccOpen && !editing
                        && splash == null && (speedSheet == null || !speedSheet.isOpen())) {
                    float max = maxScroll();
                    if (max > 0f) {
                        float step = Math.max(ROW_H * 0.65f, 80f);
                        scrollTo(Ui.clamp(scrollTarget - vScroll * step, 0f, max));
                        return true;
                    }
                }
            }
        }
        if (act == MotionEvent.ACTION_MOVE
                && ((src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD)) {
            float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
            float sx = e.getAxisValue(MotionEvent.AXIS_X);
            float sy = e.getAxisValue(MotionEvent.AXIS_Y);
            float x = Math.abs(hx) >= Math.abs(sx) ? hx : sx;
            float y = Math.abs(hy) >= Math.abs(sy) ? hy : sy;
            int dir = 0;
            if (Math.abs(x) >= 0.55f || Math.abs(y) >= 0.55f) {
                if (Math.abs(x) >= Math.abs(y)) {
                    dir = x < 0f ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
                } else {
                    dir = y < 0f ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN;
                }
            }
            if (dir == 0) {
                lastStickDir = 0;
            } else {
                long now = SystemClock.uptimeMillis();
                if (dir != lastStickDir || now - lastStickAt >= 160L) {
                    lastStickDir = dir;
                    lastStickAt = now;
                    dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, dir, 0));
                    dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, dir, 0));
                }
                return true;
            }
        }
        return super.onGenericMotionEvent(e);
    }

    // ---- keys --------------------------------------------------------------------------------

    /**
     * Every press of the remote, with a net under it: a bug in what one key does is noted (Problem
     * reports) and that press is let go, rather than the home screen closing in the viewer's hands.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        keyAt = SystemClock.uptimeMillis();
        lastKeyAt = keyAt;
        HomeKeys.seen(e.getKeyCode());
        backdrop.keyed(keyAt);
        if (e.getAction() == KeyEvent.ACTION_DOWN && Pad.isArrow(e.getKeyCode())) {
            Trouble.arrow(keyAt);
            // Light mode off: once the arrows stop, how their frames went is looked at
            if (speedWatch && !speedPending) {
                speedPending = true;
                handler.postDelayed(speedCheck, Trouble.BURST_DONE_MS);
            }
        }
        try {
            return handleKey(e);
        } catch (RuntimeException ex) {
            Trouble.caught("key " + KeyEvent.keyCodeToString(e.getKeyCode()), ex);
            return true;
        }
    }

    private boolean handleKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        // the Light mode card is over everything, Settings included: its two buttons have the keys
        if (speedSheet != null && speedSheet.isOpen() && !isVolumeKey(code)) {
            if (Pad.isBack(code)) {
                if (!down) {
                    if (code == swallowUp) swallowUp = -1;
                    return true;
                }
                if (e.getRepeatCount() == 0) handleBack();
                return swallow(code);
            }
            return speedSheet.key(e) || super.dispatchKeyEvent(e);
        }
        // once it's dissolving, home is there and answers at once (it used to wait out the fade)
        if (splash != null && !splash.exiting() && !isVolumeKey(code)) {
            // never more than a moment: a press after 9 s takes it away
            if (SystemClock.uptimeMillis() - splashAt > 9000) dropSplash.run();
            return true;
        }
        // screen off with the sound kept on: volume and media keys work in the dark; any other press wakes the screen
        if (quietScreen) {
            if (isVolumeKey(code)) return super.dispatchKeyEvent(e);
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY
                    || code == KeyEvent.KEYCODE_MEDIA_PAUSE || code == KeyEvent.KEYCODE_MEDIA_NEXT
                    || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                    || code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                if (down && e.getRepeatCount() == 0) {
                    MediaWatch.Playing p = MediaWatch.now(this);
                    if (p != null && p.controller != null) {
                        if (code == KeyEvent.KEYCODE_MEDIA_PLAY) {
                            p.controller.getTransportControls().play();
                        } else if (code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                            p.controller.getTransportControls().pause();
                        } else if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                            if (p.playing) p.controller.getTransportControls().pause();
                            else p.controller.getTransportControls().play();
                        } else if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                            p.controller.getTransportControls().skipToNext();
                        } else {
                            p.controller.getTransportControls().skipToPrevious();
                        }
                    } else MediaWatch.dispatchKey(this, code);
                }
                return true;
            }
            if (!down) {
                if (code == swallowUp) swallowUp = -1;
                return true;
            }
            wakeQuietScreen();
            return swallow(code);
        }
        if (saverPreview != null) {
            boolean handled = saverPreview.handleKey(e);
            if (saverPreview != null && down) armSaverStandby();
            if (handled) return down && saverPreview == null ? swallow(code) : true;
            return super.dispatchKeyEvent(e);
        }
        if (isVolumeKey(code)) return super.dispatchKeyEvent(e);
        // teaching a remote button (Settings, Remote buttons): it may reach this window and not the service
        if (HomeKeys.teaching() && HomeKeys.teachable(code)) {
            if (down && e.getRepeatCount() == 0) HomeKeys.taught(code, e.getScanCode());
            return true;
        }
        // a remote button given an app (Settings, Remote buttons), where Android lets it reach here
        String given = settings.isOpen() || welcome != null ? null : HomeKeys.mapped(this, code, e.getScanCode());
        if (given != null) {
            if (!down && !e.isCanceled()) {
                if (HomeKeys.isSystemAction(given)) runKeyAction(given);
                else HomeKeys.launch(this, given);
            }
            return true;
        }
        if (Pad.isBack(code)) {
            if (!down) {
                if (code == swallowUp) swallowUp = -1;
                return true;
            }
            if (e.getRepeatCount() == 0) handleBack();
            return swallow(code);
        }
        if (welcome != null && welcome.isOpen() && !isVolumeKey(code)) {
            if (!down) return true;
            welcome.key(code);
            return swallow(code);
        }
        if (menu.isOpen() && findPanel.isOpen()) {
            if (down && (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU)) {
                if (menu.back()) return swallow(code);
                menu.hide();
                if (menuBack != null && menuBack.isShown()) menuBack.requestFocus();
                return swallow(code);
            }
            if (down && Pad.isConfirm(code) && e.getRepeatCount() > 0) return true;
            return super.dispatchKeyEvent(e);
        }
        // finding an app: the field, the keyboard and the results have the keys; Back leaves it
        if (findPanel.isOpen()) {
            if (down && code == KeyEvent.KEYCODE_BACK) {
                closeFind();
                return swallow(code);
            }
            return super.dispatchKeyEvent(e);
        }
        // the name card: the field and the keyboard have the keys; Back leaves it
        if (ask.isOpen()) {
            if (down && code == KeyEvent.KEYCODE_BACK) {
                closeAsk();
                return swallow(code);
            }
            return super.dispatchKeyEvent(e);
        }
        // interactive photo mode: Left/Right browse, Up/Info shows caption & hint, Hold OK pins, Back/Down/short OK wakes
        if (photo && scene == null && !isVolumeKey(code)) {
            if (photoMusic != null && isMediaKey(code)) {
                if (down && e.getRepeatCount() == 0) {
                    MediaWatch.Playing p = MediaWatch.now(this);
                    if (p != null && p.controller != null) {
                        if (code == KeyEvent.KEYCODE_MEDIA_PLAY) {
                            p.controller.getTransportControls().play();
                        } else if (code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                            p.controller.getTransportControls().pause();
                        } else if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                            if (p.playing) p.controller.getTransportControls().pause();
                            else p.controller.getTransportControls().play();
                        } else if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                            p.controller.getTransportControls().skipToNext();
                        } else {
                            p.controller.getTransportControls().skipToPrevious();
                        }
                    } else MediaWatch.dispatchKey(this, code);
                }
                return down ? swallow(code) : true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && e.getRepeatCount() == 0) {
                    if (tvosAerial != null && tvosAerial.showing()) {
                        tvosAerial.next(Aerials.kind(this));
                        story.revealCaption();
                        if (!photoHintShown) {
                            photoHintShown = true;
                            showHud(R.drawable.ic_photo, getString(R.string.photo_mode_hint), 3200);
                        }
                    } else {
                        syncBackdrop();
                        if (backdrop.step(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1)) {
                            story.revealCaption();
                            if (!photoHintShown) {
                                photoHintShown = true;
                                showHud(R.drawable.ic_photo, getString(R.string.photo_mode_hint), 3200);
                            }
                        }
                    }
                }
                return down ? swallow(code) : true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_INFO) {
                if (down && e.getRepeatCount() == 0) {
                    story.revealCaption();
                    showHud(R.drawable.ic_photo, getString(R.string.photo_mode_hint), 3200);
                }
                return down ? swallow(code) : true;
            }
            if (Pad.isConfirm(code)) {
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        photoConfirmHeld = true;
                        photoPinFired = false;
                        handler.removeCallbacks(photoLongPin);
                        handler.postDelayed(photoLongPin, ViewConfiguration.getLongPressTimeout());
                    } else if (photoConfirmHeld && !photoPinFired && (e.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0) {
                        handler.removeCallbacks(photoLongPin);
                        photoLongPin.run();
                    }
                    return true;
                }
                handler.removeCallbacks(photoLongPin);
                if (photoConfirmHeld) {
                    photoConfirmHeld = false;
                    boolean pinned = photoPinFired;
                    photoPinFired = false;
                    if (!pinned && !e.isCanceled()) wake();
                }
                return true;
            }
            if (!down) {
                if (code == swallowUp) swallowUp = -1;
                return true;
            }
            wake();
            return swallow(code);
        }
        if (!down) {
            if (held && Pad.isArrow(code)) settle();
            if (code == swallowUp) {
                swallowUp = -1;
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        // a music scene: the remote works its player; Back with the controls away goes home
        if (photo && scene != null && !isVolumeKey(code) && scene.key(code)) return swallow(code);
        boolean wasResting = photo;
        wake();
        if (wasResting && !isVolumeKey(code)) return swallow(code);
        boolean first = e.getRepeatCount() == 0;
        if (first && Pad.isConfirm(code)) heldConfirm = code;
        if (nowPlaying.isOpen()) {
            nowPlaying.poke();
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                closeNowPlaying();
                return swallow(code);
            }
            if (first && nowPlaying.key(code)) return swallow(code);
            // only the four buttons take focus; up and down have nowhere to go
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            return super.dispatchKeyEvent(e);
        }
        if (who.isOpen()) {
            if (first || Pad.isArrow(code)) who.key(code);
            return swallow(code);
        }
        if (gallery != null && gallery.isOpen()) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                if (first) closeGallery();
                return swallow(code);
            }
            if (Pad.isArrow(code)) {
                // a held key goes along the widgets, but a size is one press
                if (first || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) gallery.arrow(code);
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (newsSheet.isOpen()) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                if (first) newsSheet.back();
                return swallow(code);
            }
            if (Pad.isArrow(code)) {
                newsSheet.arrow(code);
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (weatherSheet.isOpen()) {
            // Back or Menu always dismisses; OK triggers "Turn on weather" when Weather is off, else dismisses.
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                if (first) closeWeather();
                return swallow(code);
            }
            if (Pad.isConfirm(code)) {
                if (first) {
                    if (weatherSheet.hasEnableAction()) weatherSheet.triggerEnable();
                    else closeWeather();
                }
                return swallow(code);
            }
            if (Pad.isArrow(code)) return true;
            return super.dispatchKeyEvent(e);
        }
        if ((switcher.isClosing() || switcher.isLaunching()) && !isVolumeKey(code)) return swallow(code);
        if (switcher.isOpen()) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                closeSwitcher(code == KeyEvent.KEYCODE_BACK);
                return swallow(code);
            }
            if (Pad.isArrow(code) || Pad.isConfirm(code)) {
                // Only browsing repeats. Holding Up must never remove the next app as well.
                boolean browse = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
                if (browse ? arrowDue(code, e) : first) switcher.key(code);
                return swallow(code);
            }
            return super.dispatchKeyEvent(e);
        }
        if (menu.isOpen() && folderPanel.isOpen()) {
            // a menu over an open folder: Back closes the menu, and the folder's tile keeps focus
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                if (down && menu.back()) return swallow(code);
                menu.hide();
                return swallow(code);
            }
            if (Pad.isConfirm(code) && e.getRepeatCount() > 0) return true;
            return super.dispatchKeyEvent(e);
        }
        if (menu.isOpen()) return menuKey(code, e);
        if (folderPanel.isOpen()) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS
                    || code == KeyEvent.KEYCODE_INFO) {
                closeFolder();
                return swallow(code);
            }
            return super.dispatchKeyEvent(e);
        }
        // Watch: its genres and posters have the arrows and OK; Back closes an open title first, then (or Menu) goes home
        if (watchOpen()) {
            if (code == KeyEvent.KEYCODE_BACK && watch.back()) return swallow(code);
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS
                    || code == KeyEvent.KEYCODE_INFO) {
                closeWatch();
                return swallow(code);
            }
            return super.dispatchKeyEvent(e);
        }
        // All Apps: its tabs and tiles have the arrows and OK; Back, Menu or Apps again goes home
        if (allApps.isOpen()) {
            if (code == KeyEvent.KEYCODE_BACK && allApps.isBatchMode()) {
                if (allApps.back()) return swallow(code);
            }
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS
                    || code == KeyEvent.KEYCODE_INFO || first && code == KeyEvent.KEYCODE_ALL_APPS) {
                closeAllApps();
                return swallow(code);
            }
            if (allApps.handleKey(e)) return swallow(code);
            return super.dispatchKeyEvent(e);
        }
        // Remote Apps button on Home: open All Apps directly
        if (first && code == KeyEvent.KEYCODE_ALL_APPS && !Profiles.kids(this)) {
            if (ccOpen) closeCc(false);
            if (settings.isOpen()) closeSettings();
            if (editing) cancelEdit();
            if (batchMode) endHomeBatch();
            openAllApps();
            return swallow(code);
        }
        // Haier MatrixTV EE physical INPUT button when HomeKeys is not filtering on Home
        if (first && e.getScanCode() == 0xc006b && !Profiles.kids(this)) {
            if (ccOpen) closeCcBack();
            else openCc(true);
            return swallow(code);
        }
        // Menu over Settings closes Settings, rather than stacking Control Center on top of it
        if (first && settings.isOpen() && (HomeKeys.isMenuKey(code) || code == KeyEvent.KEYCODE_SETTINGS || code == KeyEvent.KEYCODE_INFO)) {
            if (!settings.back()) closeSettings();
            return swallow(code);
        }
        if (ccOpen && HomeKeys.isMenuKey(code) && (!first || cc.expandQuickControls())) return swallow(code);
        if (first && (HomeKeys.isMenuKey(code) || code == KeyEvent.KEYCODE_SETTINGS || code == KeyEvent.KEYCODE_INFO
                || code == KeyEvent.KEYCODE_NOTIFICATION || code == KeyEvent.KEYCODE_TV_INPUT || e.getScanCode() == 0xc006b)) {
            if (Profiles.kids(this) && !Profiles.hasPin(this)) return swallow(code);
            boolean inputs = code == KeyEvent.KEYCODE_TV_INPUT || e.getScanCode() == 0xc006b;
            if (ccOpen) closeCcBack();
            else openCc(inputs);
            return swallow(code);
        }
        // Google TV remotes' profile button: Aura's profiles (288 is KEYCODE_PROFILE_SWITCH, named from Android 12)
        if (first && code == HomeKeys.KEYCODE_PROFILE_SWITCH) {
            if (ccOpen) closeCc(false);
            openWho();
            return swallow(code);
        }
        if (editing) return editKey(code, e);
        if (ccOpen) return cc.handleKey(code, getCurrentFocus(), !first) ? swallow(code) : super.dispatchKeyEvent(e);
        // the settings list focuses and scrolls itself
        if (settings.isOpen()) return super.dispatchKeyEvent(e);
        if (batchMode) {
            if (code == KeyEvent.KEYCODE_BACK) {
                if (first) endHomeBatch();
                return swallow(code);
            }
            if (homeBatchBar != null && homeBatchBar.hasFocus()) {
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (!cells.isEmpty()) focusGrid(gridAt);
                    return swallow(code);
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP) return true;
                return super.dispatchKeyEvent(e);
            }
        }
        if (first && (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            MediaWatch.Playing p = MediaWatch.now(this);
            if (p != null && p.controller != null) {
                boolean toPause = code == KeyEvent.KEYCODE_MEDIA_PAUSE || (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && p.playing);
                if (toPause) p.controller.getTransportControls().pause();
                else p.controller.getTransportControls().play();
                hud(R.drawable.ic_check, getString(toPause ? R.string.paused_value : R.string.playing_value, p.title));
                handler.postDelayed(() -> {
                    refreshWidgets(false);
                    if (zone == GRID && rowOf(gridAt) == 0 && !cells.isEmpty()) {
                        shelf.clearShown();
                        shelfFor(gridAt);
                    }
                }, 250);
                return swallow(code);
            }
        }
        // a Fire TV remote has no next or previous: with music playing, its rewind and fast-forward skip
        if (first && (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND
                || code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
            MediaWatch.Playing p = MediaWatch.now(this);
            if (p != null && p.controller != null && p.playing) {
                boolean next = code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_NEXT;
                if (next) p.controller.getTransportControls().skipToNext();
                else p.controller.getTransportControls().skipToPrevious();
                hud(R.drawable.ic_check, next ? getString(R.string.next_song) : getString(R.string.previous_song));
                handler.postDelayed(() -> refreshWidgets(false), 600);
                return swallow(code);
            }
        }
        // shoulder buttons (L1/R1) hop directly across categories in the Aura style
        if (first && (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1)
                && !dock && homeTab != null && homeTabs.size() > 1 && !folderPanel.isOpen()
                && (zone == GRID || zone == TABS || zone == WIDGETS)) {
            int cur = Math.max(0, homeTabIds.indexOf(homeTab));
            int to = Math.max(0, Math.min(homeTabIds.size() - 1, cur + (code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1)));
            if (to != cur) {
                boolean onTabs = zone == TABS;
                pickHomeTab(to);
                if (onTabs) homeTabs.tab(to).requestFocus();
                navTick(code == KeyEvent.KEYCODE_BUTTON_L1 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
            } else {
                bounce(false);
            }
            return swallow(code);
        }
        // channel up and down (and page keys): a page of apps at a time, or a couple of rows
        if (first && (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN
                || code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_PAGE_DOWN) && !cells.isEmpty() && !folderPanel.isOpen()) {
            boolean back = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP;
            if (mixed != null) {
                int row = Math.max(0, Math.min(mixed.rows() - 1, rowOf(gridAt) + (back ? -2 : 2)));
                focusGrid(mixed.inRow(row, mixed.lane(gridAt)));
                return swallow(code);
            }
            int step = paged ? perPage() : COLS * 2;
            focusGrid(Math.max(0, Math.min(cells.size() - 1, gridAt + (back ? -step : step))));
            return swallow(code);
        }
        // Recall / Last Channel on a TV remote: jump straight back to the app you were just in
        if (first && code == KeyEvent.KEYCODE_LAST_CHANNEL && !folderPanel.isOpen()) {
            AppRepo.App back = HomeKeys.lastApp != null ? find(HomeKeys.lastApp) : null;
            if (back == null && recentCache != null) {
                for (String pkg : recentCache.keySet()) {
                    if (!getPackageName().equals(pkg) && (back = find(pkg)) != null) break;
                }
            }
            if (back != null && (!Profiles.kids(this) || !Prefs.hidden(this).contains(back.pkg))) {
                launch(back.launch, getCurrentFocus(), back.label);
                return swallow(code);
            }
        }
        // a letter on a keyboard remote: straight into finding an app, the letter typed
        if (first && code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z
                && !e.isCtrlPressed() && !e.isAltPressed() && !e.isMetaPressed()
                && !folderPanel.isOpen()) {
            int ch = e.getUnicodeChar();
            openFind(ch > 0 ? String.valueOf((char) ch) : "");
            return swallow(code);
        }
        return homeKey(code, e) ? swallow(code) : super.dispatchKeyEvent(e);
    }

    /** Every arrow is routed by hand: rows, columns and zones move exactly where you expect, held or tapped. */
    private boolean homeKey(int code, KeyEvent e) {
        if (!Pad.isArrow(code)) return false;
        if (!arrowDue(code, e)) return true;
        held = e.getRepeatCount() > 0;
        View before = getWindow().getCurrentFocus();
        route(code);
        // the TV's own tick, once for each move focus really made
        if (getWindow().getCurrentFocus() != before) navTick(code);
        return true;
    }

    /** Pace repeats without queuing a move that could land after the user lets go. */
    private boolean arrowDue(int code, KeyEvent e) {
        long now = keyAt;
        if (e.getRepeatCount() > 0) {
            // a held key repeats ~20 times a second: it steps on Ui.holdStep's ladder instead, quicker
            // the longer it's held sideways, and the repeats between go, so focus stops where it's let go
            boolean vertical = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
            long step = Ui.holdStep(now - e.getDownTime(), vertical), gap = now - lastRepeat;
            lastRepeat = now;
            if (now - lastStep < step) return false;
            // on the ladder's beat whatever the remote's repeat rate: a step that came late is made up once
            lastStep = now - lastStep < 2 * step ? lastStep + step : now;
            holdLead = 0.5f + ROW_TRAIL_MS / Math.max(step, gap);
        } else {
            // a press of its own is never held back: each one is a step, however quickly they come
            lastStep = now;
            lastRepeat = now;
        }
        return true;
    }

    /** The TV's navigation tick for a move by the remote: silent when its system sounds are switched off. */
    private void navTick(int code) {
        int way = code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : code == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                : code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
        try {
            View v = getWindow().getDecorView();
            // Android 13 has a softer tick for a held key's steps
            if (Build.VERSION.SDK_INT >= 33) v.playSoundEffect(SoundEffectConstants.getConstantForFocusDirection(way, held));
            else v.playSoundEffect(SoundEffectConstants.getContantForFocusDirection(way));
        } catch (RuntimeException ignored) {
            // the TV's sound service refused: the move stays silent
        }
    }

    private void route(int code) {
        View f = getCurrentFocus();
        if (zone == SIDE && side.indexOf(f) < 0 || zone == WIDGETS && widgets.indexOf(f) < 0
                || zone == SHELF && shelf.cards.indexOf(f) < 0 || zone == TOP && !tops.contains(f)
                || zone == TABS && homeTabs.focused() < 0) zone = contentZone;
        switch (zone) {
            case TABS: {
                int k = homeTabs.focused();
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (k > 0) homeTabs.tab(k - 1).requestFocus();
                    else if (!held) enterSide();
                } else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (k < homeTabs.size() - 1) homeTabs.tab(k + 1).requestFocus();
                    else if (!held) bounce(false);
                } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    // a tab picked a moment ago: its apps come in now, focus on them where it came up from
                    homeTabs.pickNow();
                    if (cells.isEmpty()) landEmpty();
                    else focusGrid(firstRow(lastCol));
                } else if (code == KeyEvent.KEYCODE_DPAD_UP && !held) {
                    // the app's cards kept above the categories, onto the one nearest above; else the widgets
                    if (shelfOfFocusedApp()) shelf.cards.get(Math.min(shelf.cards.size() - 1, Math.max(0, lastCol) * shelf.cards.size() / COLS)).requestFocus();
                    else if (!widgets.isEmpty()) focusWidget(widgetForCol(Math.max(0, lastCol)));
                    else setPhoto(true);
                }
                return;
            }
            case TOP:
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (shelf.shownFor() != null && !shelf.cards.isEmpty()) shelf.cards.get(Math.min(shelfAt, shelf.cards.size() - 1)).requestFocus();
                    else if (!widgets.isEmpty()) focusWidget(widgets.size() - 1);
                    else returnToContent();
                } else if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int at = tops.indexOf(f) + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                    if (at >= 0 && at < tops.size()) tops.get(at).requestFocus();
                    else if (at < 0 && !held && !scrollingV()) enterSide();
                } else if (code == KeyEvent.KEYCODE_DPAD_UP && !held) {
                    setPhoto(true);
                }
                return;
            case SHELF:
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (shelfAt > 0) shelf.cards.get(shelfAt - 1).requestFocus();
                    else if (!sideHidden && !scrollingV()) enterSide();
                } else if (code == KeyEvent.KEYCODE_DPAD_RIGHT && shelfAt < shelf.cards.size() - 1) shelf.cards.get(shelfAt + 1).requestFocus();
                else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (!dock && homeTabs.getVisibility() == View.VISIBLE && homeTabs.size() > 1) {
                        homeTabs.tab(Math.max(0, homeTabIds.indexOf(homeTab))).requestFocus();
                    } else {
                        focusGrid(gridAt);
                    }
                } else if (code == KeyEvent.KEYCODE_DPAD_UP && dock && !held) topCc.requestFocus();
                return;
            case SIDE:
                if (code == KeyEvent.KEYCODE_DPAD_UP) focusSide(sideAt - 1);
                else if (code == KeyEvent.KEYCODE_DPAD_DOWN) focusSide(sideAt + 1);
                else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) returnToContent();
                return;
            case WIDGETS:
                if (widgets.isEmpty()) {
                    returnToContent();
                    return;
                }
                widgetAt = Math.max(0, Math.min(widgets.size() - 1, widgetAt));
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (widgetAt > 0) focusWidget(widgetAt - 1);
                    else if (!scrollingV()) enterSide();
                } else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (widgetAt < widgets.size() - 1) focusWidget(widgetAt + 1);
                } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (!dock && homeTabs.getVisibility() == View.VISIBLE && homeTabs.size() > 1) {
                        homeTabs.tab(Math.max(0, homeTabIds.indexOf(homeTab))).requestFocus();
                    } else if (!cells.isEmpty()) {
                        int slot = colForWidget(widgetAt);
                        focusGrid(firstRow(slot));
                    }
                } else if (code == KeyEvent.KEYCODE_DPAD_UP && !held) {
                    if (widgets.get(widgetAt) == fyW && stack.hasMultiple()) stack.flip();
                    else if (dock) topCc.requestFocus();
                }
                return;
            default: {
                if (cells.isEmpty()) {
                    landEmpty();
                    return;
                }
                int col = mixed == null ? gridAt % COLS : mixed.lane(gridAt);
                int row = rowOf(gridAt), page = pageOf(gridAt), n = cells.size();
                if (mixed != null && !(row == 0 && code == KeyEvent.KEYCODE_DPAD_UP)) {
                    int next = adjacent(code);
                    if (next >= 0) focusGrid(next);
                    else if (code == KeyEvent.KEYCODE_DPAD_LEFT && !held && !scrollingV()) enterSide();
                    else if (code == KeyEvent.KEYCODE_DPAD_DOWN) downPastEnd();
                    else if (!held) bounce(false);
                    return;
                }
                switch (code) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        if (col > 0) focusGrid(gridAt - 1);
                        // past the first column: the previous page, same row, its last column
                        else if (page > 0) focusGrid(gridAt - perPage() + COLS - 1);
                        else if (!held && !scrollingV()) enterSide();
                        break;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        if (col < COLS - 1 && gridAt + 1 < n && pageOf(gridAt + 1) == page && rowOf(gridAt + 1) == row) {
                            focusGrid(gridAt + 1);
                        } else if (paged && (page + 1) * perPage() < n) {
                            // the next page slides in: same row, first column (or its last app, if shorter)
                            focusGrid(Math.min(n - 1, (page + 1) * perPage() + row * COLS));
                        } else if (!held) {
                            bounce(false);
                        }
                        break;
                    case KeyEvent.KEYCODE_DPAD_UP:
                        if (row > 0) focusGrid(gridAt - COLS);
                        else if (!held && batchMode && homeBatchBar != null && homeBatchBar.isOpen()) {
                            homeBatchBar.focusFirst();
                        } else if (!held && homeTab != null) {
                            // up into the categories, onto the one on show
                            lastCol = col;
                            homeTabs.tab(Math.max(0, homeTabIds.indexOf(homeTab))).requestFocus();
                        } else if (!held && shelfOfFocusedApp()) {
                            // up into this app's Top Shelf, onto the card nearest above
                            shelf.cards.get(Math.min(shelf.cards.size() - 1, col * shelf.cards.size() / COLS)).requestFocus();
                        } else if (!held && !widgets.isEmpty()) {
                            lastCol = col;
                            focusWidget(widgetForCol(col));
                        } else if (!held && dock) {
                            // nothing above the dock but the photograph: up to Control Center, top right
                            topCc.requestFocus();
                        } else if (!held) {
                            setPhoto(true);
                        }
                        break;
                    default:
                        if (paged) {
                            // two rows a page: down to the second, or to its last app if it's shorter
                            int below = Math.min(n - 1, gridAt + COLS);
                            if (row == 0 && pageOf(below) == page && rowOf(below) == 1) focusGrid(below);
                            else downPastEnd();
                        } else if (gridAt + COLS < n) {
                            focusGrid(gridAt + COLS);
                        } else if (row < (n - 1) / COLS) {
                            focusGrid(n - 1);
                        } else {
                            downPastEnd();
                        }
                        break;
                }
            }
        }
    }

    /** A held key was released: the tile you landed on catches the light. */
    private void settle() {
        held = false;
        View f = getCurrentFocus();
        if (f instanceof Card) ((Card) f).glint();
        if (f != null) onFocusMoved(f);
    }

    private int adjacent(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return mixed.horizontal(gridAt, -1);
            case KeyEvent.KEYCODE_DPAD_RIGHT: return mixed.horizontal(gridAt, 1);
            case KeyEvent.KEYCODE_DPAD_UP: return mixed.vertical(gridAt, -1);
            case KeyEvent.KEYCODE_DPAD_DOWN: return mixed.vertical(gridAt, 1);
            default: return -1;
        }
    }

    private boolean editKey(int code, KeyEvent e) {
        if (Pad.isArrow(code)) {
            if (!arrowDue(code, e)) return swallow(code);
            held = e.getRepeatCount() > 0;
        }
        if (swapFrom != null) {
            swapKey(code, e);
            return swallow(code);
        }
        if (mixed != null && code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_RIGHT) {
            int to = adjacent(code);
            if (to < 0 && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN))
                return swallow(code);
            int step = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
            // A tall neighbor can start on the preceding row. In edit mode keep the
            // direction of the intended change in reading order, including at row ends.
            if (to < 0 || (to - gridAt) * step <= 0) to = gridAt + step;
            moveEditing(Math.max(fixedTiles(), to) - gridAt);
            return swallow(code);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                moveEditing(-1);
                return swallow(code);
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                moveEditing(1);
                return swallow(code);
            case KeyEvent.KEYCODE_DPAD_UP:
                if (gridAt >= COLS) moveEditing(Math.max(fixedTiles(), gridAt - COLS) - gridAt);
                return swallow(code);
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (gridAt / COLS < (cells.size() - 1) / COLS)
                    moveEditing(Math.min(COLS, cells.size() - 1 - gridAt));
                return swallow(code);
            case KeyEvent.KEYCODE_BACK:
                if (e.getRepeatCount() == 0) backFromEdit();
                return swallow(code);
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // the OK that started rearranging is usually still held: its repeats mustn't end it.
                // Only a fresh press does.
                if (e.getRepeatCount() > 0) return true;
                stopEdit();
                return swallow(code);
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    // ---- Light mode, offered --------------------------------------------------------------------

    private SpeedSheet speedSheet;
    /** Light mode could be offered in this run (see {@link #watchSpeed}), and a look at the frames is due. */
    private boolean speedWatch, speedPending;
    /** When Light mode was last offered (or answered), on the TV's own settings. */
    static final String SPEED_ASKED = "speed_asked";

    /**
     * The Light mode card, on top of everything while it's open: added each time it's wanted (so
     * it's the last of the screen's layers), and it takes itself off again once it has closed.
     */
    private SpeedSheet speedSheet() {
        if (speedSheet == null) speedSheet = new SpeedSheet(this, backdrop);
        if (speedSheet.getParent() == null) {
            root.addView(speedSheet, match());
            NightGlass.raise(root);
        }
        return speedSheet;
    }

    /**
     * Whether home's frames are worth watching for Light mode: it's off, Android times frames
     * (7 and later), it isn't a kids' profile (the settings are the grown-ups'), and it wasn't
     * offered in the last month.
     */
    private boolean watchSpeed() {
        return !Ui.light && Build.VERSION.SDK_INT >= 24 && !Profiles.kids(this)
                && System.currentTimeMillis() - Prefs.device(this).getLong(SPEED_ASKED, 0) >= 30L * 86_400_000L;
    }

    private final Runnable speedCheck = this::checkSpeed;

    /** The remote at rest after D-pad presses: three slow bursts in this run and Light mode is offered, home at rest. */
    private void checkSpeed() {
        speedPending = false;
        long wait = lastKeyAt + Trouble.BURST_DONE_MS - SystemClock.uptimeMillis();
        if (wait > 0) {
            // still pressing: looked at once they stop, not once for every press
            speedPending = true;
            handler.postDelayed(speedCheck, wait);
            return;
        }
        if (!speedWatch || Ui.light || Trouble.slowBursts() < 3 || !started || overlayOpen() || ccOpen || editing || batchMode) return;
        speedWatch = false;
        Prefs.device(this).edit().putLong(SPEED_ASKED, System.currentTimeMillis()).apply();
        speedSheet().offer(() -> {
            Perf.set(this, "on");
            applySetting("light");
            // the grid is made again in Light mode's own sizes: home takes the keys back, on the same tile
            unblockHome();
            if (!cells.isEmpty()) focusGrid(Math.min(gridAt, cells.size() - 1));
        });
    }

    private boolean swallow(int code) {
        swallowUp = code;
        return true;
    }

    private static boolean isVolumeKey(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE;
    }

    private static boolean isMediaKey(int code) {
        return code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY
                || code == KeyEvent.KEYCODE_MEDIA_PAUSE || code == KeyEvent.KEYCODE_MEDIA_NEXT
                || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || code == KeyEvent.KEYCODE_MEDIA_REWIND;
    }

    // ---- top shelf ---------------------------------------------------------------------------

    private TopShelf shelf;
    private int shelfAt;
    private volatile String shelfWanted;
    /** The song the app previews last saw ({@code pkg|title|playing|has cover}): a change draws them again. */
    private String shelfSong;

    /**
     * Resting on an app in the top row brings up its Top Shelf a moment later; anywhere else the
     * widgets come back. Content is looked up off the main thread and cached per app.
     */
    private void shelfFor(int i) {
        handler.removeCallbacks(shelfLoad);
        Cell c = cells.get(i);
        boolean top = rowOf(i) == 0 && !compactHeader && HomeArrangement.widget(c.tag) < 0 && !c.tag.startsWith("input:") && Prefs.on(this, Prefs.TOP_SHELF) && !editing;
        if (!top) {
            hideShelf();
            return;
        }
        if (c.tag.equals(shelf.shownFor())) return;
        shelfWanted = c.tag;
        // the last app's cards don't stay over this one while its own are found
        shelf.fade();
        // while the home screen is still arriving (the TV just started or woke), an app's cards
        // wait for its tile: nothing appears above the dock before the dock itself. Cards found a
        // moment ago come almost at once; others wait until focus has settled on the app
        long settle = TopShelf.cached(c.tag) ? 150 : 650;
        handler.postDelayed(shelfLoad, Math.max(settle, introUntil - SystemClock.uptimeMillis()));
    }

    /** When the intro's last tile has settled: Top Shelf waits for it. */
    private long introUntil;

    private final Runnable shelfLoad = () -> {
        final String pkg = shelfWanted;
        if (pkg == null) return;
        // the loading screen is still up, or the home screen is still arriving: ask again once it has
        long wait = introUntil - SystemClock.uptimeMillis();
        if (splash != null || introPending || wait > 0) {
            handler.postDelayed(this.shelfLoad, Math.max(300, wait));
            return;
        }
        final Context app = getApplicationContext();
        final AppRepo.App a = find(pkg);
        // Watch's own tile: the first titles of what its screen last fetched, read from the TV
        final boolean ofWatch = WATCH_TAG.equals(pkg);
        final int color = ofWatch ? Tiles.WATCH : a != null ? a.color : DAY_GLOW, rowH = shelf.getLayoutParams().height;
        // on a thread of its own: behind home's worker (the widgets, artwork, the stack) the cards
        // were sometimes quick and sometimes seconds late. Their pictures are painted there too
        shelfWorker.execute(() -> {
            // focus moved on while this waited (or an app is opening): the app it's on now has its own turn
            if (!pkg.equals(shelfWanted)) return;
            final List<Continue.Item> items = ofWatch ? Watch.cards(app, 3) : TopShelf.items(app, pkg);
            if (!pkg.equals(shelfWanted)) return;
            final TopShelf.Ready ready = shelf.paintAll(items, color, a != null ? a.icon() : null, rowH);
            runOnUiThread(() -> {
                if (isDestroyed() || !pkg.equals(shelfWanted)) return;
                if (zone != GRID || rowOf(gridAt) > 0) {
                    if (shelf.shownFor() == null) hideShelf();
                    return;
                }
                if (items.isEmpty()) {
                    hideShelf();
                    return;
                }
                shelf.show(pkg, ready, it -> {
                    if (ofWatch) {
                        openWatch();
                        return;
                    }
                    if (it.nowPlaying) {
                        MediaWatch.Playing p = MediaWatch.now(HomeActivity.this);
                        if (p != null && p.controller != null && MediaWatch.matchesApp(it.pkg, p.pkg)
                                && Watched.listening(HomeActivity.this, p.pkg)) {
                            if (!p.playing) {
                                try {
                                    p.controller.getTransportControls().play();
                                } catch (RuntimeException ignored) {
                                }
                            }
                            openNowPlaying();
                            return;
                        }
                    }
                    Intent go = TopShelf.launchFor(it, it.pkg != null ? find(it.pkg) : a);
                    int sIdx = Math.max(0, Math.min(shelf.cards.size() - 1, shelfAt));
                    if (go != null) launch(go, shelf.cards.isEmpty() ? cells.get(gridAt).card : shelf.cards.get(sIdx), it.title,
                            null, it.pkg != null ? it.pkg : pkg);
                }, ofWatch ? null : this::openShelfMenu);
                if (dashboard) {
                    for (Widget w : widgets) {
                        android.view.ViewPropertyAnimator wa = w.animate().alpha(0f)
                                .setDuration(Ui.light ? Ui.CLOSE : 260).setStartDelay(0).setInterpolator(Ui.EASE_STANDARD);
                        if (!Ui.light) wa.scaleX(0.95f).scaleY(0.95f);
                        wa.start();
                    }
                }
                if (tvosCinema() && !racked) backdrop.setDefocus(homeDefocus(), 320);
                syncWallLogo();
            });
        });
    };

    /**
     * Back from an app: the cards on show stay, and are looked up again once home has settled (you
     * may have just watched something); they're only made again if something changed. Taking them
     * down and building them again on every return was what made coming home lag in the tvOS
     * style, where focus is always on the dock and every app has cards.
     */
    private void refreshShelf() {
        String on = shelf.upFor();
        if (on == null || !on.equals(cells.get(gridAt).tag)) {
            shelf.clearShown();
            shelfFor(gridAt);
            return;
        }
        shelfWanted = on;
        handler.removeCallbacks(shelfLoad);
        handler.postDelayed(shelfLoad, 1200);
    }

    /** The Top Shelf on show is the one of the app the grid's focus is (or was last) on, with cards to go to. */
    private boolean shelfOfFocusedApp() {
        return gridAt < cells.size() && cells.get(gridAt).tag.equals(shelf.shownFor()) && !shelf.cards.isEmpty();
    }

    private void hideShelf() {
        handler.removeCallbacks(shelfLoad);
        shelfWanted = null;
        if (!shelf.up()) return;
        shelf.hide();
        syncWallLogo();
        if (tvosCinema() && !racked) backdrop.setDefocus(homeDefocus(), 320);
        if (dashboard) {
            for (Widget w : widgets) {
                android.view.ViewPropertyAnimator wa = w.animate().alpha(1f)
                        .setDuration(Ui.light ? Ui.LOW_FOCUS_IN : 400)
                        .setStartDelay(Ui.light ? 0 : 90)
                        .setInterpolator(Ui.light ? Ui.EASE_DECEL : Ui.EMPHASIZED);
                if (!Ui.light) wa.scaleX(1f).scaleY(1f);
                wa.start();
            }
        }
    }

    // ---- now playing -------------------------------------------------------------------------

    private NowPlaying nowPlaying;

    private void openNowPlaying() {
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        MediaWatch.Playing p = MediaWatch.now(this);
        if (p == null || !nowPlaying.open(p.controller)) {
            refreshWidgets(false);
            return;
        }
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        syncTvosAerial();
        // the card sits over home, which stays in view behind its shade
    }

    private void closeNowPlaying() {
        if (!nowPlaying.isOpen()) return;
        nowPlaying.close();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        if (inlineWidgets[2] != null) focusTag(HomeArrangement.TAG[2]);
        else if (dashboard && tdW.isShown()) tdW.requestFocus();
        else focusGrid(gridAt);
        refreshWidgets(false);
        wake();
        syncBackdrop();
    }

    // ---- app switcher ------------------------------------------------------------------------

    private Switcher switcher;
    private long lastHomeAt;
    private View beforeSwitcher;

    /** The app the switcher was opened over (Home twice inside it), to go back to with Back. */
    private String switcherOver;
    private final Runnable delayedCloseSwitcher = () -> closeSwitcher(false);

    private void openSwitcher() {
        openSwitcher(null);
    }

    /** With {@code over}: opened from inside that app, so nothing of the home screen shows. */
    private void openSwitcher(String over) {
        handler.removeCallbacks(delayedCloseSwitcher);
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        if (switcher.isOpen() || apps.isEmpty()) return;
        if (ccOpen) closeCc(false);
        if (settings.isOpen()) closeSettings();
        // recent apps covers the whole screen: nothing stays open beneath it to come back to
        closeOverlays();
        if (editing) cancelEdit();
        stopPreview();
        switcherOver = over;
        // the app just left always goes first: the one opened over, else the last one the Home
        // button service saw. Without either, a list read before Aura last went to an app can't
        // know it, so the deck waits the moment it takes to read it afresh
        String newest = newest(over, recentCache);
        if (recentCache != null && (recentAt >= awayAt || newest != null)) {
            recentCache = withNewest(recentCache, newest);
            showSwitcher(recentCache);
            // the list refreshes behind it for next time
            warmRecents(false);
        } else {
            warmRecents(true);
        }
    }

    /** The app the switcher should put first: the one it opens over, else the newest the Home button service saw. */
    private static String newest(String over, Map<String, Long> recent) {
        if (over != null) return over;
        String last = HomeKeys.lastApp;
        if (last == null || !HomeKeys.live) return null;
        Long head = recent == null || recent.isEmpty() ? null : recent.values().iterator().next();
        return head == null || HomeKeys.lastAppAt > head ? last : null;
    }

    /** {@code recent} with {@code pkg} moved (or added) to the front. */
    private java.util.LinkedHashMap<String, Long> withNewest(java.util.LinkedHashMap<String, Long> recent, String pkg) {
        if (pkg == null || find(pkg) == null || !HomeKeys.allowed(this, pkg)) return recent;
        if (!recent.isEmpty() && recent.keySet().iterator().next().equals(pkg)) return recent;
        java.util.LinkedHashMap<String, Long> r = new java.util.LinkedHashMap<>();
        r.put(pkg, pkg.equals(HomeKeys.lastApp) ? HomeKeys.lastAppAt : System.currentTimeMillis());
        for (Map.Entry<String, Long> e : recent.entrySet()) if (!e.getKey().equals(pkg)) r.put(e.getKey(), e.getValue());
        return r;
    }

    private final Runnable dropFreshSoon = () -> {
        if (!switcher.isOpen() && !switcher.isLaunching()) Previews.dropFresh();
    };

    private final Runnable healKeys = new Runnable() {
        @Override
        public void run() {
            Context app = getApplicationContext();
            if (HomeKeys.live) return;
            long wait = HomeKeys.healWaitMs();
            if (wait > 0) {
                handler.removeCallbacks(this);
                handler.postDelayed(this, wait + 250);
            } else {
                HomeKeys.heal(app);
            }
        }
    };

    private final Runnable warmRecentsSoon = () -> {
        if (resumed && !apps.isEmpty()) warmRecents(false);
    };

    /** The switcher's list, newest first, read off the main thread and kept for an instant open. */
    private java.util.LinkedHashMap<String, Long> recentCache;
    /** When that list was read, and when Aura last went behind an app (uptime): older than that, it may miss the app just left. */
    private long recentAt, awayAt;
    /** Home twice came while the list was being read: the switcher opens as soon as it's in. */
    private boolean openWhenWarm;
    private volatile int recentGeneration;
    private boolean warming;

    private void cancelRecents() {
        handler.removeCallbacks(warmRecentsSoon);
        recentGeneration++;
        warming = openWhenWarm = false;
    }

    private void warmRecents(boolean thenOpen) {
        if (isDestroyed() || recentWorker.isShutdown()) return;
        handler.removeCallbacks(warmRecentsSoon);
        openWhenWarm |= thenOpen;
        // Double Home can join a pending read. A pause, close, trim or profile change
        // invalidates the whole result, including any bitmaps still being decoded.
        if (warming) return;
        warming = true;
        final int gen = ++recentGeneration;
        final Context app = getApplicationContext();
        final String profile = Profiles.current(app);
        final long readAt = SystemClock.uptimeMillis();
        final Set<String> launchable = new HashSet<>();
        for (AppRepo.App a : apps) if (watchable(a.pkg) && HomeKeys.allowed(this, a.pkg)) launchable.add(a.pkg);
        final Map<String, Tiles.Painter> previous = keptFaces;
        final Map<String, Long> previousStamps = keptStamps;
        // Queue behind launch/close notes, without letting image work block the writer.
        Habits.NOTES.execute(() -> recentWorker.execute(() -> {
            if (gen != recentGeneration) return;
            final java.util.LinkedHashMap<String, Long> recent = new java.util.LinkedHashMap<>();
            final Map<String, Tiles.Painter> f = new HashMap<>();
            final Map<String, Long> stamps = new HashMap<>();
            // Fast local-only face lookup: never block Switcher opening on Continue.all()'s 12 s network timeout.
            final List<String> missingRemote = new ArrayList<>();
            try {
                recent.putAll(Habits.recentList(app, launchable, 8));
                if (gen != recentGeneration) return;
                faces(app, recent.keySet(), f, stamps, previous, previousStamps, missingRemote, gen);
            } catch (RuntimeException e) {
                Trouble.caught("recent apps", e);
            }
            runOnUiThread(() -> {
                if (gen != recentGeneration || isDestroyed()) return;
                warming = false;
                boolean requested = openWhenWarm;
                openWhenWarm = false;
                if (!profile.equals(Profiles.current(app))) return;
                recentAt = readAt;
                recentCache = withNewest(recent, newest(switcherOver, recent));
                faces = f;
                keptFaces = Collections.unmodifiableMap(new HashMap<>(f));
                keptStamps = Collections.unmodifiableMap(stamps);
                if (resumed || requested) switcher.prepare(recentCache, stamps);
                if (requested && !overlayOpen() && !ccOpen && (resumed || switcherOver != null)) {
                    showSwitcher(recentCache);
                }
                if (!missingRemote.isEmpty()) enrichRecentFaces(app, missingRemote, profile, gen);
            });
        }));
    }

    /** Off recentWorker: fetches remote Watch Next / MediaWatch art for cards lacking local screenshots and repaints them live. */
    private void enrichRecentFaces(Context app, List<String> pkgs, String profile, int gen) {
        worker.execute(() -> {
            final Map<String, Tiles.Painter> extra = new java.util.HashMap<>();
            final Map<String, Long> extraStamps = new java.util.HashMap<>();
            List<Continue.Item> watching = null;
            for (String pkg : pkgs) {
                MediaWatch.Playing playing = MediaWatch.forApp(app, pkg);
                android.graphics.Bitmap pArt = MediaWatch.resolveArt(app, playing);
                if (playing != null && pArt != null) {
                    extra.put(pkg, Tiles.screen(pArt, playing.title, playing.by, playing.progress));
                    extraStamps.put(pkg, -2L - Math.abs((long) String.valueOf(playing.title).hashCode()));
                    continue;
                }
                if (watching == null) watching = Continue.all(app, 8);
                for (Continue.Item it : watching) {
                    if (pkg.equals(it.pkg) && it.art != null) {
                        extra.put(pkg, Tiles.screen(it.art, it.title, it.sub, it.progress));
                        extraStamps.put(pkg, -1L - Math.abs((long) String.valueOf(it.title).hashCode()));
                        break;
                    }
                }
            }
            if (extra.isEmpty()) return;
            runOnUiThread(() -> {
                if (isDestroyed() || !profile.equals(Profiles.current(app))) return;
                // let go of since (an app opened, memory short): only a deck on show still wants them
                if (gen != recentGeneration && !switcher.isOpen()) return;
                Map<String, Tiles.Painter> mergedFaces = new HashMap<>(keptFaces);
                Map<String, Long> mergedStamps = new HashMap<>(keptStamps);
                boolean updated = false;
                for (Map.Entry<String, Tiles.Painter> e : extra.entrySet()) {
                    String pkg = e.getKey();
                    if (recentCache == null || !recentCache.containsKey(pkg)) continue;
                    // Never overwrite a real screenshot (positive stamp) with slower fallback artwork.
                    Long curStamp = mergedStamps.get(pkg);
                    if (curStamp != null && curStamp > 0) continue;
                    long st = extraStamps.get(pkg);
                    faces.put(pkg, e.getValue());
                    mergedFaces.put(pkg, e.getValue());
                    mergedStamps.put(pkg, st);
                    switcher.face(pkg, st);
                    if (switcher.isOpen()) switcher.repaint(pkg, e.getValue());
                    updated = true;
                }
                if (updated) {
                    keptFaces = Collections.unmodifiableMap(mergedFaces);
                    keptStamps = Collections.unmodifiableMap(mergedStamps);
                }
            });
        });
    }

    /** Each switcher card's picture: the screen as you left the app, then what you were watching in it. */
    private Map<String, Tiles.Painter> faces = new java.util.HashMap<>();

    /** The last faces made, reused while their picture hasn't changed: decoding is skipped. */
    private volatile Map<String, Tiles.Painter> keptFaces = Collections.emptyMap();
    private volatile Map<String, Long> keptStamps = Collections.emptyMap();

    /** Off the main thread (local/in-memory only): faces for {@code pkgs}; any needing network go into {@code missingRemote}. */
    private void faces(Context c, Set<String> pkgs, Map<String, Tiles.Painter> out, Map<String, Long> stamps,
                       Map<String, Tiles.Painter> kept, Map<String, Long> keptStamp, List<String> missingRemote, int gen) {
        boolean shots = Previews.on(c);
        // pictures are 640x360; the card paints at 0.6 of its size, which is about that
        int w = 640, h = 360;
        List<Continue.Item> cachedWatch = null;
        boolean checkedCache = false;
        for (String pkg : pkgs) {
            if (gen != recentGeneration) return;
            long when = shots ? Previews.stamp(c, pkg) : 0;
            if (when > 0 && Long.valueOf(when).equals(keptStamp.get(pkg)) && kept.get(pkg) != null) {
                out.put(pkg, kept.get(pkg));
                stamps.put(pkg, when);
                continue;
            }
            android.graphics.Bitmap shot = shots ? Previews.load(c, pkg, w, h) : null;
            if (shot != null) {
                out.put(pkg, Previews.painter(shot));
                stamps.put(pkg, Previews.stamp(c, pkg));
                continue;
            }
            // no picture of its screen (left before one was taken, or a protected video filled it):
            // check already-cached MediaWatch art and already-cached Continue items without network I/O
            MediaWatch.Playing playing = MediaWatch.forApp(c, pkg);
            android.graphics.Bitmap pArt = MediaWatch.cachedArtFor(playing);
            if (playing != null && pArt != null) {
                out.put(pkg, Tiles.screen(pArt, playing.title, playing.by, playing.progress));
                stamps.put(pkg, -2L - Math.abs((long) String.valueOf(playing.title).hashCode()));
                continue;
            }
            boolean needsMediaFetch = playing != null && playing.artUri != null && !playing.artUri.isEmpty();
            if (!checkedCache) {
                cachedWatch = Continue.cached(c, 8);
                checkedCache = true;
            }
            boolean matchedCached = false;
            if (cachedWatch != null) {
                for (Continue.Item it : cachedWatch) {
                    if (pkg.equals(it.pkg) && it.art != null) {
                        out.put(pkg, Tiles.screen(it.art, it.title, it.sub, it.progress));
                        stamps.put(pkg, -1L - Math.abs((long) String.valueOf(it.title).hashCode()));
                        matchedCached = true;
                        break;
                    }
                }
            }
            if (!matchedCached && missingRemote != null && (cachedWatch == null || needsMediaFetch)) {
                missingRemote.add(pkg);
            }
        }
        // pictures of apps no longer in the list (or uninstalled) go
        if (shots && gen == recentGeneration) Previews.prune(c, pkgs);
    }

    private void showSwitcher(Map<String, Long> recent) {
        // opened over an app: its picture, taken a moment ago, is the freshest face it has
        android.graphics.Bitmap fresh = Previews.fresh(switcherOver);
        if (fresh != null) {
            faces.put(switcherOver, Previews.painter(fresh));
            switcher.face(switcherOver, android.os.SystemClock.uptimeMillis());
        }
        // checked again as it opens: a list read before a switch to a kids' profile (or before an
        // app was hidden from it) mustn't offer what that profile hides
        java.util.LinkedHashMap<String, Long> shown = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Long> e : recent.entrySet()) if (HomeKeys.allowed(this, e.getKey())) shown.put(e.getKey(), e.getValue());
        // opened again while still closing, the focus is on the switcher itself: keep the place it came from
        if (!switcher.isClosing()) beforeSwitcher = getCurrentFocus();
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        // the photograph beneath the frost stops drifting: otherwise the whole screen redraws every 80 ms
        backdrop.stop();
        switcher.open(shown, switcherOver);
        syncTvosAerial();
        // the frost is opaque from the first frame, so nothing beneath it needs to draw at all
        for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
    }

    private void closeSwitcher() {
        closeSwitcher(false);
    }

    /** With {@code back}, opened over an app: that app comes straight back, as on tvOS. */
    private void closeSwitcher(boolean back) {
        String over = switcherOver;
        switcherOver = null;
        if (back && over != null && HomeKeys.allowed(this, over)) {
            Intent again = getPackageManager().getLeanbackLaunchIntentForPackage(over);
            if (again == null) again = getPackageManager().getLaunchIntentForPackage(over);
            AppRepo.App app = find(over);
            if (again != null && app != null && switcher.isOpen()) {
                final Intent back2 = again;
                switcher.launchInto(app, () -> openFromSwitcher(back2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), app.label, null));
                return;
            }
            if (again != null) {
                try {
                    startActivity(again.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    overridePendingTransition(0, 0);
                    // the home screen is put back once the app covers it
                    handler.removeCallbacks(delayedCloseSwitcher);
                    handler.postDelayed(delayedCloseSwitcher, 400);
                    return;
                } catch (ActivityNotFoundException | SecurityException ignored) {
                }
            }
        }
        handler.removeCallbacks(delayedCloseSwitcher);
        // the photograph drifts again (it stopped while the switcher was up)
        if (resumed) backdrop.start();
        if (!switcher.isOpen()) {
            if (!switcher.isClosing()) for (View v : behindCc()) v.setVisibility(View.VISIBLE);
            syncTvosAerial();
            return;
        }
        switcher.close(() -> {
            Previews.dropFresh();
            syncTvosAerial();
            // something opened meanwhile (Who's watching, Find): it holds home and the focus, and gives them back as it closes
            if (overlayOpen()) return;
            for (View v : behindCc()) v.setVisibility(View.VISIBLE);
            home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            syncStackHold();
            if (beforeSwitcher == null || !beforeSwitcher.isShown() || !beforeSwitcher.requestFocus()) focusGrid(gridAt);
            wake();
        });
    }

    // ---- app menu ----------------------------------------------------------------------------

    private AppMenu menu;
    private View menuBack;

    /** Hold OK on a Top Shelf card: its synopsis and remaining time, with Play and Hide / Not interested. */
    private void openShelfMenu(Continue.Item it, Card card) {
        if (editing || ccOpen || menu.isOpen() || it == null || card == null) return;
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        swallow(heldConfirm);
        final AppRepo.App a = it.pkg != null ? find(it.pkg) : (gridAt >= 0 && gridAt < cells.size() ? find(cells.get(gridAt).tag) : null);
        List<AppMenu.Item> items = new ArrayList<>();
        items.add(new AppMenu.Item(R.drawable.ic_play, getString(it.nowPlaying || it.progress > 0f ? R.string.resume : R.string.open), () -> {
            closeMenu(card);
            if (it.nowPlaying) {
                MediaWatch.Playing p = MediaWatch.now(HomeActivity.this);
                if (p != null && p.controller != null && MediaWatch.matchesApp(it.pkg, p.pkg)
                        && Watched.listening(HomeActivity.this, p.pkg)) {
                    if (!p.playing) {
                        try {
                            p.controller.getTransportControls().play();
                        } catch (RuntimeException ignored) {
                        }
                    }
                    openNowPlaying();
                    return;
                }
            }
            Intent go = TopShelf.launchFor(it, a);
            if (go != null) launch(go, card, it.title, null, it.pkg != null ? it.pkg : (a != null ? a.pkg : null));
        }));
        if (it.nowPlaying) {
            items.add(new AppMenu.Item(R.drawable.ic_moon, getString(R.string.screen_off_keep_sound), () -> {
                closeMenu(card);
                quietScreen();
            }));
            if (Power.canSleep(this)) {
                items.add(new AppMenu.Item(R.drawable.ic_moon, sleepMenuLabel(), () -> {
                    closeMenu(card);
                    controlCenter().cycleSleep();
                }));
            }
        } else if (it.title != null && !it.title.isEmpty()) {
            final String key = Continue.key(it.title);
            boolean watching = it.progress > 0f;
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(watching ? R.string.hide_from_the_stack : R.string.not_interested), () -> {
                closeMenu(card);
                Taste.decline(getApplicationContext(), key);
                TopShelf.clearCache();
                hud(R.drawable.ic_hide, getString(R.string.it_wont_come_back_settings));
                refreshWidgets(true);
                if (zone == SHELF || zone == GRID && rowOf(gridAt) == 0 && !cells.isEmpty()) {
                    shelf.clearShown();
                    shelfFor(gridAt);
                }
            }));
        }
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuBack = card;
        menu.show(card, it.title != null ? it.title : "", itemNote(it), items);
    }

    /** The sizes this tile can take. */
    private static int[] spansFor(Cell cell) {
        int wid = HomeArrangement.widget(cell.tag), n = 0;
        int[] out = new int[3];
        for (int span : new int[]{HomeGrid.SMALL, HomeGrid.WIDE, HomeGrid.LARGE}) {
            if (wid >= 0 && span == HomeGrid.SMALL && !HomeArrangement.allowsSmall(wid)) continue;
            if (wid >= 0 && span == HomeGrid.LARGE && !HomeArrangement.allowsLarge(wid)) continue;
            out[n++] = span;
        }
        return java.util.Arrays.copyOf(out, n);
    }

    private void resize(Cell cell, int span) {
        closeMenu(cell.card);
        if (!supportsSizes() || Profiles.kids(this) || !cells.contains(cell)) return;
        if (span == cell.span && !paged) return;
        HomeArrangement.Undo undo = new HomeArrangement.Undo(prefs, cell.tag,
                Prefs.TILE_SPAN + cell.tag, Prefs.GRID_PAGES);
        SharedPreferences.Editor change = prefs.edit();
        if (HomeArrangement.widget(cell.tag) >= 0) {
            change.putInt(Prefs.TILE_SPAN + cell.tag, span).putBoolean(Prefs.GRID_PAGES, false);
        } else if (span == HomeGrid.SMALL) {
            change.remove(Prefs.TILE_SPAN + cell.tag);
        } else {
            change.putInt(Prefs.TILE_SPAN + cell.tag, span).putBoolean(Prefs.GRID_PAGES, false);
        }
        change.apply();
        rememberLayout(undo);
        populate(false);
        focusTag(cell.tag);
    }

    private void tileSizes(Cell cell) {
        List<AppMenu.Item> choices = new ArrayList<>();
        for (int span : spansFor(cell)) {
            int name = span == HomeGrid.SMALL ? R.string.tile_small
                    : span == HomeGrid.WIDE ? R.string.tile_wide : R.string.tile_large;
            choices.add(new AppMenu.Item(span == cell.span ? R.drawable.ic_check : R.drawable.ic_widgets,
                    getString(name), () -> resize(cell, span)));
        }
        menu.show(cell.card, getString(R.string.tile_size), paged ? getString(R.string.tile_scroll_note) : null, choices);
    }

    // ---- the widgets' page ---------------------------------------------------------------------

    private WidgetGallery gallery;
    /** Where in the grid a widget picked on the page goes: after the tile it was opened from; -1 after the other widgets. */
    private int galleryAt = -1;
    private boolean galleryOn;
    /** Widgets came off Home while the page covered it. */
    private boolean galleryTook;
    /** Undoes the widget just put on Home, while it's still being placed and after. */
    private HomeArrangement.Undo added;

    @Override
    public boolean canAddWidgets() {
        return supportsSizes() && !Profiles.kids(this);
    }

    @Override
    public void addWidgets() {
        if (ccOpen) closeCc(false);
        openGallery(null);
    }

    private WidgetGallery gallery() {
        if (gallery != null) return gallery;
        gallery = new WidgetGallery(this, backdrop, new WidgetGallery.Host() {
            @Override
            public boolean onHome(int id) {
                return HomeArrangement.isDaily(id) ? prefs.contains(HomeArrangement.posKeyOf(id))
                        : !Prefs.hiddenWidgets(HomeActivity.this).contains(WIDGET_IDS[id]);
            }

            @Override
            public Tiles.Painter face(int id, int span) {
                return HomeArrangement.isDaily(id) ? dailySnapshot(id, span) : inlineSnapshot(id);
            }

            @Override
            public void add(int id, int span) {
                addWidget(id, span);
            }

            @Override
            public void remove(int id) {
                String tag = HomeArrangement.tagOf(id);
                HomeArrangement.Undo undo = HomeArrangement.undo(prefs, tag, Prefs.WIDGETS_HIDDEN);
                prefs.edit().remove(HomeArrangement.posKeyOf(id)).apply();
                if (!HomeArrangement.isDaily(id)) Prefs.hideWidget(HomeActivity.this, WIDGET_IDS[id], true);
                rememberLayout(undo);
                galleryTook = true;
            }

            @Override
            public void close() {
                closeGallery();
            }
        });
        root.addView(gallery, root.indexOfChild(newsSheet) + 1, match());
        return gallery;
    }

    /** {@code from}: the tile it was asked for at, which the new widget goes beside; null for none. */
    private void openGallery(String from) {
        if (Profiles.kids(this) || ccOpen) return;
        if (!supportsSizes()) {
            openSettings("widgets");
            return;
        }
        if (editing) cancelEdit();
        // these stand on Home alone
        if (categoryTab()) pickHomeTab(0);
        galleryAt = -1;
        for (int i = fixedTiles(); from != null && i < cells.size(); i++) if (cells.get(i).tag.equals(from)) galleryAt = i + 1 - fixedTiles();
        galleryTook = false;
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        // what the widgets off Home had put off filling in
        galleryOn = true;
        catchUp.run();
        gallery().open();
        headlines().check();
        syncTvosAerial();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        handler.postDelayed(() -> {
            if (gallery.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
        }, 300);
    }

    private void closeGallery() {
        if (!leaveGallery()) return;
        if (galleryTook) {
            layoutWidgets(true);
            populate(false);
        }
        focusGrid(Math.max(0, Math.min(gridAt, cells.size() - 1)));
        wake();
        syncBackdrop();
    }

    private boolean leaveGallery() {
        if (gallery == null || !gallery.isOpen()) return false;
        galleryOn = false;
        gallery.close();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        turnNews();
        return true;
    }

    /** On Home at the size picked, beside the tile it was asked for at, and in hand: the arrows move it, OK leaves it there, Back takes it off again. */
    private void addWidget(int id, int span) {
        if (!supportsSizes() || Profiles.kids(this)) return;
        String tag = HomeArrangement.tagOf(id), pos = HomeArrangement.posKeyOf(id);
        HomeArrangement.Undo undo = HomeArrangement.undo(prefs, tag, "dock", Prefs.TILE_SPAN + tag, Prefs.GRID_PAGES, Prefs.WIDGETS_HIDDEN);
        boolean daily = HomeArrangement.isDaily(id);
        if (!daily) Prefs.hideWidget(this, WIDGET_IDS[id], false);
        SharedPreferences.Editor edit = prefs.edit();
        if (span == WidgetGallery.TOP) {
            edit.remove(pos).apply();
        } else {
            int index = galleryAt;
            if (index < 0) {
                index = 0;
                for (int i = fixedTiles(); i < cells.size(); i++) if (HomeArrangement.widget(cells.get(i).tag) >= 0) index = i + 1 - fixedTiles();
            }
            // the widgets after it make room, so each stays by the apps it's among
            for (int other = 0; other < HomeArrangement.TOTAL_WIDGETS; other++) {
                if (other == id || !prefs.contains(HomeArrangement.posKeyOf(other))) continue;
                int at = HomeArrangement.position(prefs, other);
                if (at >= index) edit.putInt(HomeArrangement.posKeyOf(other), at + 1);
            }
            edit.putInt(pos, index).putInt(Prefs.TILE_SPAN + tag, span).putBoolean(Prefs.GRID_PAGES, false).apply();
        }
        rememberLayout(undo);
        leaveGallery();
        if (!daily || galleryTook) layoutWidgets(true);
        populate(false);
        if (!daily) refreshWidgets(true);
        wake();
        syncBackdrop();
        String name = getString(daily ? HomeArrangement.DAILY_NAMES[id - HomeArrangement.HEADER_COUNT] : WIDGET_NAMES[id]);
        if (span == WidgetGallery.TOP) {
            if (widgets.contains(allWidgets[id])) focusWidget(widgets.indexOf(allWidgets[id]));
            hud(R.drawable.ic_check, getString(R.string.widget_added_home, name));
            return;
        }
        focusTag(tag);
        if (gridAt < cells.size() && cells.get(gridAt).tag.equals(tag)) {
            startEdit(tag);
            added = undo;
        }
        checkNews();
        if (id == HomeArrangement.DAILY_AUDIO) pollBluetooth();
    }

    /** Back while a tile is in hand: it goes back where it was; a widget only just added goes altogether. */
    private void backFromEdit() {
        HomeArrangement.Undo undo = added;
        if (undo == null || !undo.valid(prefs)) {
            cancelEdit();
            return;
        }
        int at = gridAt;
        cancelEdit();
        undo.restore();
        layoutUndo = null;
        layoutWidgets(true);
        populate(false);
        focusGrid(Math.max(0, Math.min(at - 1, cells.size() - 1)));
    }

    /** Hold OK on an app: move it, hide it, see its details in Android's settings, or uninstall it. */
    private void openMenu() {
        if (editing || ccOpen || menu.isOpen() || zone != GRID || cells.isEmpty()) return;
        Cell c = cells.get(gridAt);
        if (c.tag.startsWith("input:")) {
            // an input: it can't move (switched-on sources stand first) but it can leave the home screen;
            // not from a kids' profile, where hiding is a grown-up's to do: its one choice gone, no menu opens
            if (Profiles.kids(this)) return;
            final String tag = c.tag, name = c.label.getText().toString();
            final Card card = c.card;
            stopPreview();
            swallow(heldConfirm);
            List<AppMenu.Item> items = new ArrayList<>();
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.hide_from_home), () -> {
                closeMenu(card);
                Prefs.hide(this, tag, true);
                liveGen++;
                for (int k = live.size() - 1; k >= 0; k--) {
                    if (tag.equals("input:" + live.get(k)[0])) live.remove(k);
                }
                refreshLive(false);
                populate();
                focusGrid(0);
                hud(R.drawable.ic_hide, getString(R.string.name_is_hidden_hidden_apps, name));
            }));
            home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            menuBack = card;
            menu.show(card, name, items);
            return;
        }
        if (c.tag.equals(WATCH_TAG)) {
            // Watch: it keeps its place; its one choice switches it off altogether, tile, screen and what it fetched
            final String name = c.label.getText().toString();
            final Card card = c.card;
            swallow(heldConfirm);
            List<AppMenu.Item> items = new ArrayList<>();
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.watch_turn_off), () -> {
                closeMenu(card);
                Prefs.set(this, Prefs.WATCH, false);
                watchOff();
                populate();
                focusGrid(gridAt);
                hud(R.drawable.ic_hide, getString(R.string.watch_is_off));
            }));
            home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            menuBack = card;
            menu.show(card, name, items);
            return;
        }
        final String pkg = c.tag, label = c.label.getText().toString();
        final Card card = c.card;
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        // the OK that opened the menu is still held: its release mustn't press the first row
        swallow(heldConfirm);
        List<AppMenu.Item> items = new ArrayList<>();
        items.add(new AppMenu.Item(R.drawable.ic_move, getString(R.string.move), () -> {
            closeMenu(card);
            startEdit();
        }));
        // a clean category tab keeps its apps one size: a size picked there would seem to do nothing
        if (supportsSizes() && !pkg.startsWith("folder:") && !Profiles.kids(this) && !cleanTab()) {
            AppMenu.Item size = new AppMenu.Item(R.drawable.ic_size, getString(R.string.tile_size), () -> tileSizes(c));
            items.add(size.shapes(spansFor(c), c.span, span -> {
                // a paged Home becomes a scrolling one for this, and says so
                boolean pages = paged;
                resize(c, span);
                if (pages && !paged) hud(R.drawable.ic_check, getString(R.string.tile_scroll_note));
            }));
        }
        // these stand on Home alone, so a category tab doesn't offer them
        if (canAddWidgets() && !categoryTab()) {
            items.add(new AppMenu.Item(R.drawable.ic_add, getString(R.string.gallery_open), () -> {
                closeMenu(card);
                openGallery(pkg);
            }));
        }
        if (supportsSizes() && !Profiles.kids(this)) {
            if (cells.size() - fixedTiles() > 1) {
                items.add(new AppMenu.Item(R.drawable.ic_move, getString(R.string.swap_tiles), () -> {
                    closeMenu(card);
                    if (cells.contains(c)) startSwap(c);
                }).later());
            }
            addUndo(items, card);
        }
        final int inlineId = HomeArrangement.widget(pkg);
        if (inlineId >= 0) {
            if (HomeArrangement.isDaily(inlineId)) {
                if (inlineId == HomeArrangement.DAILY_AUDIO) {
                    MediaWatch.Playing mp = song();
                    if (mp != null) {
                        items.add(new AppMenu.Item(R.drawable.ic_play, getString(R.string.now_playing), () -> {
                            closeMenu(card);
                            openNowPlaying();
                        }));
                        items.add(new AppMenu.Item(R.drawable.ic_chevron, getString(R.string.quick_next_song), () -> {
                            closeMenu(card);
                            try { mp.controller.getTransportControls().skipToNext(); } catch (RuntimeException ignored) { }
                            handler.postDelayed(() -> refreshDaily(HomeArrangement.DAILY_AUDIO), 300);
                        }));
                        items.add(new AppMenu.Item(R.drawable.ic_moon, getString(R.string.screen_off_keep_sound), () -> {
                            closeMenu(card);
                            quietScreen();
                        }));
                    }
                    items.add(new AppMenu.Item(R.drawable.ic_bluetooth, getString(R.string.widget_audio_idle), () -> {
                        closeMenu(card);
                        openBluetooth();
                    }));
                }
                if (inlineId == HomeArrangement.DAILY_NEWS) {
                    if (headlines().stories().size() > 1) {
                        items.add(new AppMenu.Item(R.drawable.ic_chevron, getString(R.string.news_next), () -> {
                            closeMenu(card);
                            headlines().move(1);
                        }));
                    }
                    items.add(new AppMenu.Item(R.drawable.ic_place, getString(R.string.news_region), () -> {
                        closeMenu(card);
                        openSettings("news");
                    }));
                }
                items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.remove_widget), () -> {
                    closeMenu(card);
                    if (Profiles.kids(this)) return;
                    String pos = HomeArrangement.posKeyOf(inlineId);
                    HomeArrangement.Undo undo = new HomeArrangement.Undo(prefs, pkg, pos);
                    prefs.edit().remove(pos).apply();
                    rememberLayout(undo);
                    populate(false);
                    focusGrid(Math.max(0, Math.min(gridAt, cells.size() - 1)));
                    hud(R.drawable.ic_hide, getString(R.string.widget_removed_home, label));
                }));
                home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                menuBack = card;
                menu.show(card, label, items);
                return;
            }
            if (inlineId == 1 && stackReady && stack.canFlip()) {
                items.add(new AppMenu.Item(R.drawable.ic_chevron, getString(R.string.inline_next), () -> {
                    closeMenu(card);
                    stack.flip();
                }));
            }
            if (inlineId == 1) items.add(new AppMenu.Item(R.drawable.ic_tune, getString(R.string.choose_cards), () -> {
                closeMenu(card);
                openSettings("widgets");
            }));
            items.add(new AppMenu.Item(R.drawable.ic_widgets, getString(R.string.sky_to_header), () -> {
                closeMenu(card);
                if (Profiles.kids(this)) return;
                String position = HomeArrangement.POSITION[inlineId];
                HomeArrangement.Undo undo = new HomeArrangement.Undo(prefs, pkg, position);
                prefs.edit().remove(position).apply();
                rememberLayout(undo);
                populate(false);
                Widget restored = allWidgets[inlineId];
                if (widgets.contains(restored)) focusWidget(widgets.indexOf(restored));
            }));
            home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            menuBack = card;
            menu.show(card, label, items);
            return;
        }
        if (pkg.startsWith("folder:")) {
            final String id = pkg.substring(7);
            items.add(new AppMenu.Item(R.drawable.ic_settings, getString(R.string.rename), () -> {
                closeMenu(card);
                nameFolder(id, false);
            }));
            items.add(new AppMenu.Item(R.drawable.ic_folder, getString(R.string.remove_folder), () -> {
                closeMenu(card);
                // its apps return to where the folder stood, in the folder's order
                Folders.Folder gone = Folders.all(this).get(id);
                List<String> order = AppRepo.order(prefs);
                int at = order.indexOf(pkg);
                if (gone != null && at >= 0) {
                    order.remove(at);
                    order.removeAll(gone.apps);
                    order.addAll(Math.min(at, order.size()), gone.apps);
                    AppRepo.saveDock(prefs, order);
                }
                Folders.dissolve(this, id);
                populate();
                hud(R.drawable.ic_folder, getString(R.string.folder_removed, label));
            }));
            home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            menuBack = card;
            menu.show(card, label, items);
            return;
        }
        items.add(new AppMenu.Item(R.drawable.ic_folder, getString(R.string.add_to_folder), () -> {
            closeMenu(card);
            chooseFolder(pkg, label, card);
        }));
        items.add(new AppMenu.Item(R.drawable.ic_add, getString(R.string.add_to_category), () -> {
            closeMenu(card);
            chooseCategory(pkg, label, card);
        }).later());
        // a kids' profile can move apps and make folders, nothing more
        if (!Profiles.kids(this)) {
            items.add(new AppMenu.Item(R.drawable.ic_check, getString(R.string.organize_multiple), () -> {
                closeMenu(card);
                startHomeBatch(pkg);
            }).later());
            items.add(new AppMenu.Item(R.drawable.ic_picture, getString(R.string.change_its_picture), () -> {
                closeMenu(card);
                openSettings();
                if (settings.isOpen()) settings.art(pkg, label);
            }).later());
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.hide_from_home), () -> {
                closeMenu(card);
                Prefs.hide(this, pkg, true);
                populate();
                hud(R.drawable.ic_hide, getString(R.string.name_is_hidden_settings, label));
            }));
            items.add(new AppMenu.Item(R.drawable.ic_info, getString(R.string.app_info), () -> {
                closeMenu(card);
                open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + pkg)), card);
            }).later());
            if (removable(this, pkg)) items.add(new AppMenu.Item(R.drawable.ic_trash, getString(R.string.uninstall), () -> {
                closeMenu(card);
                // Android asks to confirm; the grid updates itself once the app is gone
                open(new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg)), card);
            }).later());
            if (Power.canSleep(this)) {
                items.add(new AppMenu.Item(R.drawable.ic_moon, sleepMenuLabel(), () -> {
                    closeMenu(card);
                    controlCenter().cycleSleep();
                }).later());
            }
        }
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuBack = card;
        menu.show(card, label, items);
    }

    private String sleepMenuLabel() {
        long left = Power.sleepLeftMs(this);
        if (left <= 0) return getString(R.string.sleep_timer);
        int min = (int) Math.ceil(left / 60_000.0);
        return getString(R.string.sleep_in_value, Words.minutes(min));
    }

    /** Hold OK on a widget: move it along the row, customize cards, or hide it (the others widen to fill its place). */
    private void openWidgetMenu(Widget w) {
        int n = widgets.indexOf(w), id = idOf(w);
        if (editing || ccOpen || menu.isOpen() || n < 0 || id < 0) return;
        final String name = getString(WIDGET_NAMES[id]), key = WIDGET_IDS[id];
        swallow(heldConfirm);
        List<AppMenu.Item> items = new ArrayList<>();
        // the card on show first: leave it out of the stack from now on
        final SmartStack.Slide card = cardOn(w);
        final boolean cards = w == fyW || id == 3;
        if (cards && !Profiles.kids(this)) {
            items.add(new AppMenu.Item(R.drawable.ic_play, getString(R.string.shows_name), () -> {
                closeMenu(w);
                startActivity(new Intent(this, MyShows.class));
            }).later());
            if (card != null && card.title != null && Continue.key(card.title).equals(card.key)) {
                items.add(new AppMenu.Item(R.drawable.ic_star, getString(R.string.shows_save), () -> {
                    closeMenu(w);
                    Shows.save(this, card.title, card.programmePackage);
                    hud(R.drawable.ic_star, getString(R.string.shows_saved));
                }));
            }
        }
        if (card != null && card.key != null && card.decline != null) {
            items.add(new AppMenu.Item(R.drawable.ic_hide, card.decline, () -> {
                closeMenu(w);
                Taste.decline(getApplicationContext(), card.key);
                hud(R.drawable.ic_hide, getString(R.string.it_wont_come_back_settings));
                refreshWidgets(true);
            }));
        }
        if (supportsSizes() && !Profiles.kids(this) && !cleanTab()) {
            final int moving = id;
            items.add(new AppMenu.Item(R.drawable.ic_widgets,
                    getString(paged ? R.string.sky_to_scroll : R.string.sky_to_grid), () -> {
                closeMenu(w);
                if (!supportsSizes() || Profiles.kids(this)) return;
                String pos = HomeArrangement.POSITION[moving];
                HomeArrangement.Undo undo = new HomeArrangement.Undo(prefs, HomeArrangement.TAG[moving],
                        pos, Prefs.GRID_PAGES);
                int index = prefs.contains(pos) ? HomeArrangement.position(prefs, moving) : 0;
                if (!prefs.contains(pos)) {
                    for (int i = fixedTiles(); i < cells.size(); i++)
                        if (HomeArrangement.widget(cells.get(i).tag) >= 0) index = i + 1 - fixedTiles();
                }
                prefs.edit().putInt(pos, index).putBoolean(Prefs.GRID_PAGES, false).apply();
                rememberLayout(undo);
                populate(false);
                focusTag(HomeArrangement.TAG[moving]);
            }));
            addUndo(items, w);
        }
        if (besideOf(w, -1) >= 0) items.add(new AppMenu.Item(R.drawable.ic_move, getString(R.string.move_left), () -> moveWidget(w, -1)));
        if (besideOf(w, 1) >= 0) items.add(new AppMenu.Item(R.drawable.ic_move, getString(R.string.move_right), () -> moveWidget(w, 1)));
        boolean kids = Profiles.kids(this);
        if (canAddWidgets() && !categoryTab()) {
            items.add(new AppMenu.Item(R.drawable.ic_add, getString(R.string.gallery_open), () -> {
                closeMenu(w);
                openGallery(null);
            }));
        }
        // Any non-kids widget offers 1-click access to swap/add hidden widgets or choose Smart Stack cards
        if (!kids) {
            items.add(new AppMenu.Item(R.drawable.ic_tune, getString(cards ? R.string.choose_cards : R.string.widgets), () -> {
                closeMenu(w);
                openSettings("widgets");
            }).later());
        }
        // a kids' profile can move its widgets, nothing more (as with its apps): hiding one, or all of
        // them for the tvOS style, is undone in Settings, behind the parents' PIN
        if (!kids && (widgets.size() > 1 || inlineMask() != 0)) items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.hide), () -> {
            closeMenu(w);
            Prefs.hideWidget(this, key, true);
            layoutWidgets(true);
            if (inlineMask() != 0) populate(false);
            focusWidget(Math.min(n, widgets.size() - 1));
            hud(R.drawable.ic_hide, getString(R.string.name_is_hidden_settings, name));
        }));
        else if (!kids) items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.only_apps_tvos_style), () -> {
            closeMenu(w);
            Prefs.of(this).edit().putBoolean(Prefs.DOCK_WIDGETS, false).apply();
            Prefs.setLayout(this, "tvos");
            applySetting("layout");
            hud(R.drawable.ic_check, getString(R.string.tvos_style_settings_home_screen));
        }));
        // (a kids' profile's only widget, with nowhere to move to: nothing to offer)
        if (items.isEmpty()) return;
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuBack = w;
        String head = card != null && card.title != null && !card.title.isEmpty() ? card.title : name;
        menu.show(w, head, card != null ? card.note : null, items);
    }

    /** Swaps a widget with its neighbour on screen; hidden widgets keep their place in the order. */
    private void moveWidget(Widget w, int d) {
        closeMenu(w);
        List<Integer> order = Prefs.widgetOrder(this);
        int a = idOf(w), b = besideOf(w, d);
        if (a < 0 || b < 0) return;
        int pa = order.indexOf(a), pb = order.indexOf(b);
        if (pa < 0 || pb < 0) return;
        order.set(pa, b);
        order.set(pb, a);
        Prefs.setWidgetOrder(this, order);
        layoutWidgets(true);
        focusWidget(widgets.indexOf(w));
    }

    /** The widget to the left ({@code d} -1) or right of this one, Recent's two cards being one; -1 at the end of the row. */
    private int besideOf(Widget w, int d) {
        int id = idOf(w);
        for (int i = widgets.indexOf(w); i >= 0 && i < widgets.size(); i += d) {
            int other = idOf(widgets.get(i));
            if (other != id) return other;
        }
        return -1;
    }

    private void closeMenu(View back) {
        if (!menu.isOpen()) return;
        menu.hide();
        // over All Apps, home stays out of reach and the focus stays in All Apps
        boolean over = allApps.isOpen() || watchOpen();
        home.setDescendantFocusability(over ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (back != null && back.isShown() && back.requestFocus()) return;
        if (!over) focusGrid(gridAt);
    }

    // ---- folders -----------------------------------------------------------------------------

    private FolderPanel folderPanel;

    /** A folder's apps that are still installed and not hidden, in the folder's order. */
    private List<AppRepo.App> folderApps(Folders.Folder f) {
        List<AppRepo.App> out = new ArrayList<>();
        Set<String> hidden = Prefs.hidden(this);
        for (String pkg : f.apps) {
            AppRepo.App a = find(pkg);
            if (a != null && !hidden.contains(pkg)) out.add(a);
        }
        return out;
    }

    /** Which folder the app joins: one of yours, or a new one. */
    /** Which category row an app goes in, or a new one, named straight away. */
    private void chooseCategory(String pkg, String label, Card card) {
        List<AppMenu.Item> items = new ArrayList<>();
        for (Categories.Cat k : Categories.all(this)) {
            if (k.id.equals(Categories.ALL)) continue;
            final String id = k.id, name = Categories.name(this, k);
            items.add(new AppMenu.Item(R.drawable.ic_apps, name, () -> {
                closeMenu(card);
                Categories.addTo(this, id, pkg);
                populate();
                // from All Apps: its tabs follow (the row may be new to them)
                refreshOverlays();
                hud(R.drawable.ic_check, getString(R.string.name_is_in_row, label, name));
            }));
        }
        items.add(new AppMenu.Item(R.drawable.ic_add, getString(R.string.cat_new), () -> {
            closeMenu(card);
            // the name card hands the focus back to home's tiles: from All Apps, home comes back first
            closeAllApps();
            askTag = pkg;
            home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            ask.onCancel = this::onAskCancelled;
            ask.show(getString(R.string.name_your_new_category), "", getString(R.string.type_a_name_then_ok), Folders.suggestions(this), name -> {
                ask.onCancel = null;
                String id = Categories.create(this, name);
                Categories.addTo(this, id, pkg);
                afterAsk();
                hud(R.drawable.ic_check, getString(R.string.name_is_in_row, label, name));
            });
        }));
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuBack = card;
        menu.show(card, getString(R.string.add_name_to, label), items);
    }

    private void chooseFolder(String pkg, String label, Card card) {
        List<AppMenu.Item> items = new ArrayList<>();
        for (Folders.Folder f : Folders.all(this).values()) {
            items.add(new AppMenu.Item(R.drawable.ic_folder, f.name, () -> {
                closeMenu(card);
                Folders.add(this, f.id, pkg);
                populate();
                focusTag(f.tag());
                hud(R.drawable.ic_check, getString(R.string.name_is_in_folder, label, f.name));
            }));
        }
        items.add(new AppMenu.Item(R.drawable.ic_add, getString(R.string.new_folder), () -> {
            closeMenu(card);
            Folders.Folder f = Folders.create(this, pkg);
            // the new folder takes the app's place in the grid
            List<String> order = AppRepo.order(prefs);
            int at = order.indexOf(pkg);
            if (at >= 0) order.set(at, f.tag());
            else order.add(f.tag());
            AppRepo.saveDock(prefs, order);
            populate();
            focusTag(f.tag());
            // named straight away, the suggestion already typed in: OK keeps it, or type your own
            nameFolder(f.id, true);
        }));
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuBack = card;
        menu.show(card, getString(R.string.add_name_to, label), items);
    }

    private void openFolder(String id) {
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        Folders.Folder f = Folders.all(this).get(id);
        if (f == null) return;
        stopPreview();
        hideShelf();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        folderPanel.open(f, folderApps(f));
        syncTvosAerial();
        handler.postDelayed(() -> {
            if (folderPanel.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
        }, 300);
    }

    private void closeFolder() {
        if (!folderPanel.isOpen()) return;
        String tag = "folder:" + folderPanel.openId;
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        folderPanel.close();
        syncStackHold();
        syncTvosAerial();
        focusTag(tag);
    }

    private AllApps allApps;

    /**
     * All Apps' tabs: every app first, then each category home shows, in home's order, with only
     * the apps that aren't hidden. A category with nothing in it isn't a tab.
     */
    private List<AllApps.Tab> allAppsTabs() {
        Set<String> hidden = Prefs.hidden(this);
        List<String> order = AppRepo.order(prefs), installed = new ArrayList<>();
        for (AppRepo.App a : apps) if (!hidden.contains(a.pkg)) installed.add(a.pkg);
        Map<String, AppRepo.App> byPkg = new java.util.HashMap<>();
        for (AppRepo.App a : apps) byPkg.put(a.pkg, a);
        List<AllApps.Tab> out = new ArrayList<>();
        for (Categories.Cat k : Categories.all(this)) {
            boolean all = k.id.equals(Categories.ALL);
            if (k.hidden && !all) continue;
            List<AppRepo.App> in = new ArrayList<>();
            for (String pkg : Categories.members(this, k, order, installed)) {
                AppRepo.App a = byPkg.get(pkg);
                if (a != null) in.add(a);
            }
            if (in.isEmpty()) continue;
            AllApps.Tab t = new AllApps.Tab(k.id, Categories.name(this, k), in);
            if (all) out.add(0, t);
            else out.add(t);
        }
        return out;
    }

    /**
     * What's new waits its turn: not over the boot screen, the welcome, a panel or the photograph on
     * its own. It counts as seen the moment it's on screen, however it's then left.
     */
    private final Runnable showNews = new Runnable() {
        @Override
        public void run() {
            if (!resumed || welcome != null) return;
            if (splash != null || introPending || ccOpen || photo || overlayOpen()) {
                handler.postDelayed(this, 2000);
                return;
            }
            if (WhatsNew.due(HomeActivity.this)) openNews();
        }
    };

    private void openNews() {
        if (!resumed || welcome != null || Profiles.kids(this)) return;
        hideShelf();
        WhatsNew.seen(this);
        openWelcome(WhatsNew.PAGE);
    }

    /** The Watch tile's tag among the home screen's tiles: not an app, as an input's ("input:…") isn't. */
    static final String WATCH_TAG = "watch:";
    /** HIGH: how long a closed Watch screen is kept, so going straight back in is instant. LOW lets it go at once. */
    static final long WATCH_KEPT_MS = 20_000;

    /** A tile that isn't an app or a folder: a live input, or Watch. It keeps its place and has no app's menu. */
    private static boolean fixedTile(String tag) {
        return tag.startsWith("input:") || tag.equals(WATCH_TAG);
    }

    private boolean watchOpen() {
        return watch != null && watch.isOpen();
    }

    /**
     * Watch: the whole screen given to something to watch, by genre, opened from its tile. Home
     * beneath it stops drawing once it covers the screen. The screen is only made here, the first
     * time it's opened: switched off in Settings, or never opened, none of it exists.
     */
    private void openWatch() {
        if (watchOpen() || ccOpen || settings.isOpen() || welcome != null || !Prefs.watch(this)) return;
        handler.removeCallbacks(dropWatch);
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        hideShelf();
        if (watch == null) {
            watch = new WatchScreen(this, (intent, from) -> {
                try {
                    open(intent, from);
                } catch (ActivityNotFoundException | SecurityException e) {
                    hud(R.drawable.ic_info, getString(R.string.watch_nothing_opens_it));
                }
            });
            // over All Apps, under everything that opens over home (the switcher, Control Center, Settings)
            root.addView(watch, root.indexOfChild(allApps) + 1, match());
            NightGlass.raise(root);
        }
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        watch.open();
        syncTvosAerial();
        // HIGH fades in over home; LOW is there whole on its first frame, and home drawn under it
        // for longer is a second screen a small GPU paints for nothing
        handler.postDelayed(() -> {
            if (!watchOpen()) return;
            for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
            backdrop.stop();
        }, Perf.light(this) ? 32 : 300);
    }

    private void closeWatch() {
        if (!watchOpen()) return;
        if (resumed) backdrop.start();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        watch.close();
        syncStackHold();
        focusGrid(gridAt);
        wake();
        // closed, it holds nothing for long: its posters and pictures are a few MB a small TV needs
        handler.removeCallbacks(dropWatch);
        handler.postDelayed(dropWatch, Perf.light(this) ? Ui.CLOSE : WATCH_KEPT_MS);
    }

    /** A closed Watch screen leaves the window and is forgotten, its threads ended and its pictures let go. */
    private final Runnable dropWatch = () -> {
        if (watch == null || watch.isOpen()) return;
        root.removeView(watch);
        watch.release();
        watch = null;
        Continue.forget(Watch.dir(this));
    };

    /** Not after its wait: now. */
    private void dropWatchNow() {
        handler.removeCallbacks(dropWatch);
        dropWatch.run();
    }

    /** Watch switched off (Settings, or its tile's menu): closed and let go now, and what it fetched leaves the TV. */
    private void watchOff() {
        closeWatch();
        dropWatchNow();
        if (WATCH_TAG.equals(shelf.upFor())) hideShelf();
        final Context app = getApplicationContext();
        worker.execute(() -> Watch.clear(app));
    }

    /** The apps in category {@code k} that are still here, in its order ({@code installed}: those not hidden). */
    private List<AppRepo.App> categoryApps(Categories.Cat k, List<String> order, List<String> installed) {
        List<AppRepo.App> out = new ArrayList<>();
        for (String pkg : Categories.members(this, k, order, installed)) {
            AppRepo.App a = find(pkg);
            if (a != null) out.add(a);
        }
        return out;
    }

    /**
     * OK held on an app in All Apps: home's own menu for it, less what only home's grid can do (move
     * it, folders). What needs home itself (Settings, the name card) puts All Apps away first.
     */
    private void allAppsMenu(AppRepo.App a, Card card) {
        if (menu.isOpen()) return;
        final String pkg = a.pkg, label = a.label;
        swallow(heldConfirm);
        List<AppMenu.Item> items = new ArrayList<>();
        if (dock && !Profiles.kids(this) && Folders.of(this, pkg) == null && !Prefs.hidden(this).contains(pkg)) {
            items.add(new AppMenu.Item(R.drawable.ic_move, getString(R.string.move), () -> {
                closeMenu(card);
                closeAllApps();
                startEdit(pkg);
            }));
        }
        items.add(new AppMenu.Item(R.drawable.ic_add, getString(R.string.add_to_category), () -> {
            closeMenu(card);
            chooseCategory(pkg, label, card);
        }));
        // out of the category on show (All apps holds every app, so not out of that)
        final String tab = allApps.currentId();
        final Categories.Cat in = tab == null || tab.equals(Categories.ALL) ? null : Categories.find(Categories.all(this), tab);
        if (in != null) {
            final String catName = Categories.name(this, in);
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.remove_from_row, catName), () -> {
                closeMenu(card);
                Categories.removeFrom(this, tab, pkg);
                categoryChanged(tab);
                hud(R.drawable.ic_check, getString(R.string.name_left_row, label, catName));
            }));
        }
        // a kids' profile can sort apps into rows, nothing more (as on home)
        if (!Profiles.kids(this)) {
            items.add(new AppMenu.Item(R.drawable.ic_check, getString(R.string.organize_multiple), () -> {
                closeMenu(card);
                allApps.startBatch(pkg);
            }).later());
            items.add(new AppMenu.Item(R.drawable.ic_picture, getString(R.string.change_its_picture), () -> {
                closeMenu(card);
                closeAllApps();
                openSettings();
                if (settings.isOpen()) settings.art(pkg, label);
            }).later());
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.hide_from_home), () -> {
                closeMenu(card);
                Prefs.hide(this, pkg, true);
                populate();
                refreshOverlays();
                hud(R.drawable.ic_hide, getString(R.string.name_is_hidden_settings, label));
            }));
            items.add(new AppMenu.Item(R.drawable.ic_info, getString(R.string.app_info), () -> {
                closeMenu(card);
                open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + pkg)), card);
            }).later());
            if (removable(this, pkg)) items.add(new AppMenu.Item(R.drawable.ic_trash, getString(R.string.uninstall), () -> {
                closeMenu(card);
                open(new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg)), card);
            }).later());
        }
        menuBack = card;
        menu.show(card, label, items);
    }

    /** Delete chosen once on this category: the next OK on it really deletes it. */
    private String deleting;
    /** The All Apps tab a rename was asked from, for the focus to go back to. */
    private String askTab;

    /**
     * OK held on an All Apps tab: rename the category, move it along the tabs, hide a built-in one
     * (Settings brings it back) or delete one of your own, the first OK asking for a second.
     */
    private void categoryMenu(String id, View anchor) {
        Categories.Cat k = Categories.find(Categories.all(this), id);
        if (k == null || anchor == null || menu.isOpen() && !id.equals(deleting)) return;
        // a menu opened afresh asks for Delete's second OK again
        if (!menu.isOpen()) deleting = null;
        List<String> ids = new ArrayList<>();
        for (AllApps.Tab t : allAppsTabs()) ids.add(t.id);
        int at = ids.indexOf(id);
        final String name = Categories.name(this, k);
        boolean kids = Profiles.kids(this);
        List<AppMenu.Item> items = new ArrayList<>();
        items.add(new AppMenu.Item(R.drawable.ic_settings, getString(R.string.rename), () -> {
            closeMenu(anchor);
            askTab = id;
            ask.onCancel = this::onAskCancelled;
            ask.show(getString(R.string.rename_name, name), name,
                    getString(R.string.type_a_name_then_ok), Folders.suggestions(this), typed -> {
                        ask.onCancel = null;
                        Categories.rename(this, id, typed);
                        afterAsk();
                        hud(R.drawable.ic_check, getString(R.string.renamed_to, typed));
                    });
        }));
        // All apps always leads: the others move among themselves, after it
        for (int d = -1; d <= 1; d += 2) {
            final int to = at + d, dir = d;
            if (at < 1 || to < 1 || to >= ids.size()) continue;
            items.add(new AppMenu.Item(R.drawable.ic_move, getString(d < 0 ? R.string.move_left : R.string.move_right), () -> {
                Categories.moveBeside(this, id, ids.get(to), dir);
                closeMenu(anchor);
                categoryChanged(id);
            }));
        }
        if (!kids && Categories.builtIn(k) && !id.equals(Categories.ALL)) {
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.hide), () -> {
                Categories.setHidden(this, id, true);
                closeMenu(anchor);
                categoryChanged(id);
                hud(R.drawable.ic_hide, getString(R.string.category_hidden, name));
            }));
        }
        if (!kids && !Categories.builtIn(k)) {
            final boolean sure = id.equals(deleting);
            items.add(new AppMenu.Item(R.drawable.ic_trash, getString(sure ? R.string.press_ok_again : R.string.delete_category), () -> {
                if (!sure) {
                    deleting = id;
                    categoryMenu(id, anchor);
                    return;
                }
                Categories.delete(this, id);
                closeMenu(anchor);
                categoryChanged(id);
                hud(R.drawable.ic_trash, getString(R.string.category_deleted, name));
            }));
        }
        if (!kids && !allApps.isOpen()) {
            boolean clean = "clean".equals(Prefs.homeTabs(this));
            items.add(new AppMenu.Item(R.drawable.ic_widgets,
                    getString(clean ? R.string.home_tabs_toggle_with_widgets : R.string.home_tabs_toggle_clean), () -> {
                Prefs.setHomeTabs(this, clean ? "tabs" : "clean");
                closeMenu(anchor);
                populate();
                if (!clean) hud(R.drawable.ic_check, getString(R.string.home_tabs_clean_hud));
            }));
            items.add(new AppMenu.Item(R.drawable.ic_hide, getString(R.string.home_tabs_hide_on_home), () -> {
                Prefs.setHomeTabs(this, "off");
                closeMenu(anchor);
                populate();
                focusGrid(0);
                hud(R.drawable.ic_check, getString(R.string.home_tabs_off_hud));
            }));
        }
        if (!id.equals(deleting)) swallow(heldConfirm);
        menuBack = anchor;
        menu.show(anchor, name, items);
    }

    /** A category changed: All Apps' tabs, or the Aura home's, made again, the focus back on its tab (or the one on show). */
    private void categoryChanged(String id) {
        if (allApps.isOpen()) {
            refreshOverlays();
            allApps.focusTab(id);
            return;
        }
        populate();
        int k = homeTabIds.indexOf(id);
        if (homeTab == null) returnToContent();
        else homeTabs.tab(k >= 0 ? k : Math.max(0, homeTabIds.indexOf(homeTab))).requestFocus();
    }

    /** dp: the Aura home's centered category capsule height, its rest row above the grid, and its sticky scrolled dock Y. */
    private static final int TABS_REST_Y = 252, TABS_DOCK_Y = 26;
    private TabStrip homeTabs;
    /** The Aura home's tabs (category ids, in order), and the one whose apps the grid shows: null with no tabs up. */
    private final List<String> homeTabIds = new ArrayList<>();
    private String homeTab;

    /**
     * The Aura style's category tabs over the grid, made again (only when they changed) from the
     * categories with something in them; none in the tvOS style, or with a single category. Returns
     * the tab the grid should show alone, or null for every app (All apps).
     */
    private AllApps.Tab refreshHomeTabs() {
        boolean off = "off".equals(Prefs.homeTabs(this));
        List<AllApps.Tab> list = dock || off ? java.util.Collections.<AllApps.Tab>emptyList() : allAppsTabs();
        if (list.size() < 2) {
            homeTabs.setVisibility(View.GONE);
            if (homeTabBar != null) homeTabBar.setVisibility(View.GONE);
            homeTabIds.clear();
            homeTab = null;
            return null;
        }
        List<String> ids = new ArrayList<>(), titles = new ArrayList<>();
        for (AllApps.Tab t : list) {
            ids.add(t.id);
            titles.add(t.title);
        }
        boolean changed = !ids.equals(homeTabIds) || homeTabs.size() != titles.size();
        for (int i = 0; !changed && i < titles.size(); i++) changed = !titles.get(i).contentEquals(homeTabs.tab(i).getText());
        int at = homeTab == null ? -1 : ids.indexOf(homeTab);
        // none chosen yet, or its category gone (deleted, hidden, emptied): every app
        if (at < 0) {
            at = 0;
            homeTab = ids.get(0);
        }
        if (changed) {
            boolean had = homeTabs.focused() >= 0;
            homeTabIds.clear();
            homeTabIds.addAll(ids);
            homeTabs.set(titles);
            homeTabs.choose(at, false);
            if (had) homeTabs.tab(at).requestFocus();
        }
        homeTabs.setVisibility(View.VISIBLE);
        if (homeTabBar != null) homeTabBar.setVisibility(View.VISIBLE);
        positionHomeTabs(scrollY + giveY);
        return homeTab.equals(Categories.ALL) ? null : list.get(at);
    }

    private boolean tabSliding;
    private final Runnable endTabSlide = () -> {
        tabSliding = false;
        syncGridMoving();
        repaintScrollGlass(scrollY + giveY, true);
    };
    /** The picked tab's widgets, once its slide is over. */
    private final Runnable tabWidgets = () -> refreshWidgets(true);

    private void syncGridMoving() {
        Card.gridMoving = (scroll != null && scroll.moving())
                || (give != null && give.moving())
                || (pageGlide != null && pageGlide.moving())
                || tabSliding;
    }

    /**
     * An Aura home tab picked: the grid shows its apps, sliding in from the side the tab lies on as
     * All Apps' do (HIGH fades and settles them cleanly); focus stays on the tab unless invoked from grid.
     */
    private void pickHomeTab(int k) {
        if (k < 0 || k >= homeTabIds.size()) return;
        int was = homeTabIds.indexOf(homeTab);
        if (k == was) return;
        homeTab = homeTabIds.get(k);
        homeTabs.choose(k, true);
        if (scrollTarget != 0f) scrollTo(0);
        // other apps are coming: the cards kept for the one the focus left go
        hideShelf();
        boolean light = Ui.light;
        tabSliding = light;
        syncGridMoving();
        populate(!light);
        if (light) {
            handler.removeCallbacks(endTabSlide);
            handler.removeCallbacks(tabWidgets);
            handler.postDelayed(endTabSlide, 170L);
            handler.postDelayed(tabWidgets, 170L);
        }
        float dx = Ui.dpf(28) * Integer.signum(k - was);
        boolean rich = AllApps.rich(this);
        // the rows on screen (the first few: the page sits at its top on a tab); those below are simply there
        int animRows = light ? Math.min(2, AllApps.STAGGERED_ROWS) : AllApps.STAGGERED_ROWS;
        for (int i = 0; i < cells.size(); i++) {
            // a later small tile can fill a gap in an earlier row, so every tile is asked
            if (rowOf(i) >= animRows) continue;
            Cell c = cells.get(i);
            float x = cellX(i), y = cellY(i);
            int row = rowOf(i), col = columnOf(i);
            c.animate().cancel();
            c.setTranslationX(x + dx);
            c.setTranslationY(y + (rich ? Ui.dpf(5) : 0f));
            long delay = rich ? col * 14L + row * 28L : 0L;
            long dur = light ? 160L : (rich ? 240L : AllApps.IN_MS) + (long) AllApps.ROW_TRAIL_MS * row;
            android.view.ViewPropertyAnimator in = c.animate().translationX(x).translationY(y)
                    .setStartDelay(delay).setDuration(dur).setInterpolator(rich ? Ui.EMPHASIZED : Ui.EASE_DECEL);
            if (rich) {
                // Cell hasOverlappingRendering() is false: alpha and scale go straight onto the GPU card and
                // text without allocating 15+ FBO layers on unlaid-out cells during a tab switch
                c.setAlpha(0f);
                c.setScaleX(0.96f);
                c.setScaleY(0.96f);
                in.alpha(1f).scaleX(1f).scaleY(1f);
            } else {
                c.setScaleX(1f);
                c.setScaleY(1f);
            }
            in.start();
        }
    }

    /**
     * The remote's Apps button, however it got here (HomeKeys, Android's own ALL_APPS through
     * PanelBridge, a button given All Apps): whatever is open closes and All Apps comes up. A kids'
     * profile, or All Apps already open, just goes home.
     */
    private void appsButton() {
        boolean wasAllApps = allApps.isOpen();
        if (switcher.isOpen()) closeSwitcher();
        if (ccOpen) closeCc(false);
        if (settings.isOpen()) closeSettings();
        closeOverlays();
        if (editing) cancelEdit();
        if (batchMode) endHomeBatch();
        wake();
        if (Profiles.kids(this) || wasAllApps) {
            focusGrid(0);
        } else if (apps.isEmpty()) {
            openAppsWhenReady = true;
        } else {
            openAllApps();
        }
    }

    /**
     * A remote button given one of Aura's own actions (Settings, Remote buttons), pressed on home:
     * run here, so it works whether or not the Home button service is running. Over an app the
     * service runs them (HomeKeys.runSystemAction).
     */
    private void runKeyAction(String action) {
        boolean kids = Profiles.kids(this);
        if (HomeKeys.ACTION_NIGHT_GLASS.equals(action)) {
            boolean on = NightGlass.active(this);
            NightGlass.set(this, on ? 0 : 35, on ? 0 : 50);
        } else if (HomeKeys.ACTION_SCREEN_OFF.equals(action)) {
            if (kids) return;
            if (switcher.isOpen()) closeSwitcher();
            if (settings.isOpen()) closeSettings();
            closeOverlays();
            quietScreen();
        } else if (HomeKeys.ACTION_CC.equals(action) || HomeKeys.ACTION_INPUTS.equals(action)) {
            if (kids || switcher.isOpen()) return;
            if (ccOpen) closeCcBack();
            else openCc(HomeKeys.ACTION_INPUTS.equals(action));
        } else if (HomeKeys.ACTION_SWITCHER.equals(action)) {
            if (switcher.isLaunching()) return;
            if (switcher.isOpen()) closeSwitcher();
            else openSwitcher();
        } else if (HomeKeys.ACTION_ALL_APPS.equals(action)) {
            if (kids || switcher.isLaunching()) return;
            appsButton();
        } else {
            HomeKeys.launch(this, action);
        }
    }

    private void openAllApps() {
        if (allApps.isOpen() || apps.isEmpty()) return;
        List<AllApps.Tab> tabs = allAppsTabs();
        if (tabs.isEmpty()) {
            showHud(R.drawable.ic_apps, getString(R.string.all_apps_hidden), 2600);
            return;
        }
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        hideShelf();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        allApps.open(tabs);
        syncTvosAerial();
        // home sinks a little as the glass rises over it, by its position alone (AllApps.Host.depth):
        // fading or scaling the whole home put it on a layer the size of the screen, which a 1 GB TV paid for
        handler.postDelayed(() -> {
            if (!allApps.isOpen()) return;
            for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
            // the photograph rests while the glass covers it: its drift re-blurred the glass five
            // times a second for nothing to see, and on HIGH kept a weak GPU busy as the apps moved
            backdrop.stop();
        }, Perf.light(this) ? Ui.LOW_SHEET_IN : 300);
    }

    /** dp home sinks while All Apps covers it, falling back as the glass rises and coming up again as it goes. */
    private static final float RECEDE = 14;

    private void closeAllApps() {
        if (!allApps.isOpen()) return;
        if (resumed) backdrop.start();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        allApps.close();
        syncStackHold();
        focusGrid(gridAt);
        wake();
    }

    private Find findPanel;
    private View beforeFind;

    private void openFind(String typed) {
        if (findPanel.isOpen() || ccOpen || settings.isOpen() || welcome != null) return;
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        beforeFind = getCurrentFocus();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        findPanel.open(typed);
        syncTvosAerial();
        final boolean kids = Profiles.kids(this);
        final Context app = getApplicationContext();
        final int generation = profileGeneration;
        worker.execute(() -> {
            List<String[]> inputs = allKnownInputs();
            List<Continue.Item> cont = kids ? null : Continue.all(app, 6);
            List<Picks.Pick> saved = kids ? null : Watch.mine(app);
            runOnUiThread(() -> {
                if (isDestroyed() || generation != profileGeneration) return;
                cachedInputs = inputs;
                cachedContinue = cont != null ? new ArrayList<>(cont) : Collections.emptyList();
                cachedWatchMine = saved != null ? new ArrayList<>(saved) : Collections.emptyList();
                if (findPanel.isOpen()) findPanel.refresh();
            });
        });
        handler.postDelayed(() -> {
            if (findPanel.isOpen()) {
                for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
                if (Perf.light(this)) backdrop.stop();
            }
        }, Perf.light(this) ? Ui.LOW_FOCUS_IN : 300);
    }

    private void closeFind() {
        if (!findPanel.isOpen()) return;
        findPanel.close();
        if (Perf.light(this) && resumed) backdrop.start();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        if (beforeFind == null || !beforeFind.isShown() || !beforeFind.requestFocus()) focusGrid(gridAt);
        wake();
        syncBackdrop();
    }

    private Ask ask;
    /** The tile focus returns to once the name card closes. */
    private String askTag;

    /** A folder's name, typed with the TV's keyboard or picked from the suggestions. */
    private void nameFolder(String id, boolean fresh) {
        Folders.Folder f = Folders.all(this).get(id);
        if (f == null) return;
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        askTag = f.tag();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        List<String> names = Folders.suggestions(this);
        names.remove(f.name);
        ask.onCancel = this::onAskCancelled;
        ask.show(fresh ? getString(R.string.name_your_new_folder) : getString(R.string.rename_name, f.name), f.name,
                getString(R.string.type_a_name_then_ok), names, name -> {
                    ask.onCancel = null;
                    Folders.rename(this, id, name);
                    afterAsk();
                    hud(R.drawable.ic_check, fresh ? getString(R.string.new_folder_name, name) : getString(R.string.renamed_to, name));
                });
    }

    /** Every small overlay closed: the hold-OK menu, a folder, Now Playing, finding an app, the name or PIN card, Who's watching. */
    private void closeOverlays() {
        if (speedSheet != null) speedSheet.dismiss();
        if (batchMode) endHomeBatch();
        if (menu.isOpen()) closeMenu(null);
        if (folderPanel.isOpen()) closeFolder();
        if (allApps.isOpen()) closeAllApps();
        closeWatch();
        if (nowPlaying.isOpen()) closeNowPlaying();
        if (weatherSheet.isOpen()) closeWeather();
        closeHeadlines();
        closeGallery();
        if (findPanel.isOpen()) closeFind();
        if (ask.isOpen()) closeAsk();
        if (who.isOpen()) closeWho(true);
    }

    /** Back or empty submit on the name/PIN card: restore focus cleanly and keep state unchanged. */
    private void onAskCancelled() {
        ask.onCancel = null;
        if (pinFrom != null) {
            // the PIN card, put away: back to where it was asked from (Control Center's Settings, say)
            View before = pinFrom;
            pinFrom = null;
            unblockHome();
            if (before.isShown() && before.requestFocus()) return;
            if (!ccOpen) focusGrid(gridAt);
            return;
        }
        afterAsk();
    }

    /** Back on the name card: the name stays as it was. */
    private void closeAsk() {
        ask.onCancel = null;
        ask.cancel();
        onAskCancelled();
    }

    /** What had focus when the PIN was asked for; null while no PIN is being asked. */
    private View pinFrom;

    /** The home screen takes focus again, unless something still covers it. */
    private void unblockHome() {
        if (!ccOpen && !settings.isOpen() && !switcher.isOpen()) home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
    }

    private void afterAsk() {
        if (askTab != null) {
            // a category renamed from All Apps: back to its tab, home still out of reach under it
            String id = askTab;
            askTab = null;
            categoryChanged(id);
            return;
        }
        if (allApps.isOpen()) {
            populate();
            refreshOverlays();
            return;
        }
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        populate();
        if (askTag != null) focusTag(askTag);
        askTag = null;
        wake();
    }

    /** Focus the grid tile with this tag, if it's there. */
    private void focusTag(String tag) {
        if (tag == null) return;
        // a category row's tile by its key ("video|com.netflix.ninja"), else the app's first tile:
        // the last match was All apps at the very bottom
        for (int i = 0; i < cells.size(); i++) {
            if (cells.get(i).key().equals(tag)) {
                focusGrid(i);
                return;
            }
        }
        for (int i = 0; i < cells.size(); i++) {
            if (cells.get(i).tag.equals(tag)) {
                focusGrid(i);
                return;
            }
        }
    }

    private boolean menuKey(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
            if (menu.back()) return swallow(code);
            View back = menuBack != null ? menuBack : (cells.isEmpty() ? null : cells.get(Math.min(gridAt, cells.size() - 1)).card);
            menuBack = null;
            closeMenu(back);
            return swallow(code);
        }
        // the opening press repeating, or a sideways step out of the list: nothing to do
        if (Pad.isConfirm(code) && e.getRepeatCount() > 0) return true;
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) menu.sideways(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** Apps that came with the TV can't be uninstalled, only hidden. */
    static boolean removable(Context c, String pkg) {
        try {
            return (c.getPackageManager().getApplicationInfo(pkg, 0).flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    // ---- multi-select batch organize ---------------------------------------------------------

    private void startHomeBatch(String initialPkg) {
        if (Profiles.kids(this)) return;
        if (editing) cancelEdit();
        batchMode = true;
        batchSelected.clear();
        if (initialPkg != null && !initialPkg.isEmpty()) batchSelected.add(initialPkg);
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        if (homeBatchBar == null) {
            homeBatchBar = new BatchBar(this, backdrop, new BatchBar.Listener() {
                @Override
                public void toFolder() {
                    if (!batchSelected.isEmpty()) batchAddToFolder(new ArrayList<>(batchSelected), false);
                }

                @Override
                public void pinDock() {
                    if (!batchSelected.isEmpty()) batchPinToDock(new ArrayList<>(batchSelected), false);
                }

                @Override
                public void hideSelected() {
                    if (!batchSelected.isEmpty()) batchHideApps(new ArrayList<>(batchSelected), false);
                }

                @Override
                public void done() {
                    endHomeBatch();
                }
            });
            int insertAt = Math.max(0, root.indexOfChild(home) + 1);
            root.addView(homeBatchBar, insertAt, BatchBar.barParams());
        }
        homeBatchBar.show(batchSelected.size());
        syncHomeBatchBadges();
        if (!cells.isEmpty() && gridAt >= 0 && gridAt < cells.size()) {
            Card card = cells.get(gridAt).card;
            if (card.getId() == View.NO_ID) card.setId(View.generateViewId());
            homeBatchBar.setNextFocusDownId(card.getId());
        } else {
            homeBatchBar.setNextFocusDownId(View.NO_ID);
        }
    }

    private void toggleHomeBatch(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        boolean on;
        if (batchSelected.contains(pkg)) {
            batchSelected.remove(pkg);
            on = false;
        } else {
            batchSelected.add(pkg);
            on = true;
        }
        if (homeBatchBar != null) homeBatchBar.setCount(batchSelected.size());
        for (Cell c : cells) {
            if (pkg.equals(c.tag)) c.setSelectedBadge(on);
        }
    }

    private void endHomeBatch() {
        if (!batchMode) return;
        boolean barFocused = homeBatchBar != null && homeBatchBar.hasFocus();
        batchMode = false;
        batchSelected.clear();
        if (homeBatchBar != null) homeBatchBar.hide();
        syncHomeBatchBadges();
        if (barFocused && !cells.isEmpty() && !ccOpen && !overlayOpen()) focusGrid(gridAt);
        wake();
    }

    private void syncHomeBatchBadges() {
        for (Cell c : cells) {
            c.setSelectedBadge(batchMode && !fixedTile(c.tag) && !c.tag.startsWith("folder:") && batchSelected.contains(c.tag));
        }
    }

    private static boolean isDescendantOf(View child, ViewGroup parent) {
        for (android.view.ViewParent p = child != null ? child.getParent() : null; p != null; p = p.getParent()) {
            if (p == parent) return true;
        }
        return false;
    }

    private void batchAddToFolder(List<String> pkgs, boolean fromAllApps) {
        if (pkgs == null || pkgs.isEmpty()) return;
        final List<String> chosen = new ArrayList<>(pkgs);
        Map<String, Folders.Folder> existing = Folders.all(this);
        View anchor = fromAllApps ? getCurrentFocus()
                : (homeBatchBar != null ? homeBatchBar.folderBtn : (cells.isEmpty() ? page : cells.get(gridAt).card));
        if (anchor == null) anchor = fromAllApps ? allApps : page;
        if (existing.isEmpty()) {
            promptBatchNewFolder(chosen, fromAllApps);
            return;
        }
        List<AppMenu.Item> items = new ArrayList<>();
        for (Folders.Folder f : existing.values()) {
            final Folders.Folder target = f;
            items.add(new AppMenu.Item(R.drawable.ic_folder, target.name, () -> {
                closeMenu(null);
                Folders.addAll(this, target.id, chosen);
                ensureFolderInOrder(target.tag(), chosen);
                finishBatch(fromAllApps);
                populate();
                refreshOverlays();
                if (!fromAllApps) focusTag(target.tag());
                hud(R.drawable.ic_check, getString(R.string.batch_added_folder, chosen.size(), target.name));
            }));
        }
        items.add(new AppMenu.Item(R.drawable.ic_add, getString(R.string.new_folder), () -> {
            menu.hide();
            promptBatchNewFolder(chosen, fromAllApps);
        }));
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuBack = anchor;
        menu.show(anchor, getString(R.string.batch_folder), items);
    }

    private void promptBatchNewFolder(List<String> chosen, boolean fromAllApps) {
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        askTag = null;
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        ask.onCancel = this::onAskCancelled;
        ask.show(getString(R.string.name_your_new_folder), "", getString(R.string.type_a_name_then_ok),
                Folders.suggestions(this), name -> {
                    ask.onCancel = null;
                    Folders.Folder f = Folders.createWith(this, name, chosen);
                    finishBatch(fromAllApps);
                    if (f != null) {
                        ensureFolderInOrder(f.tag(), chosen);
                        askTag = f.tag();
                    }
                    afterAsk();
                    if (f != null) {
                        hud(R.drawable.ic_check, getString(R.string.batch_added_folder, chosen.size(), f.name));
                    }
                });
    }

    private void ensureFolderInOrder(String folderTag, List<String> pkgs) {
        List<String> order = AppRepo.order(prefs);
        int firstPos = -1;
        for (String p : pkgs) {
            int idx = order.indexOf(p);
            if (idx >= 0 && (firstPos < 0 || idx < firstPos)) firstPos = idx;
        }
        if (!order.contains(folderTag)) {
            if (firstPos >= 0) order.add(firstPos, folderTag);
            else order.add(folderTag);
        }
        order.removeAll(pkgs);
        AppRepo.saveDock(prefs, order);
    }

    private void batchPinToDock(List<String> pkgs, boolean fromAllApps) {
        if (pkgs == null || pkgs.isEmpty()) return;
        for (String p : pkgs) {
            Folders.remove(this, p);
        }
        List<String> order = AppRepo.order(prefs);
        order.removeAll(pkgs);
        order.addAll(0, pkgs);
        AppRepo.saveDock(prefs, order);
        finishBatch(fromAllApps);
        populate();
        refreshOverlays();
        if (!fromAllApps && !pkgs.isEmpty()) focusTag(pkgs.get(0));
        hud(R.drawable.ic_star, getString(R.string.batch_pinned_dock, pkgs.size()));
    }

    private void batchHideApps(List<String> pkgs, boolean fromAllApps) {
        if (pkgs == null || pkgs.isEmpty()) return;
        for (String p : pkgs) {
            Prefs.hide(this, p, true);
        }
        finishBatch(fromAllApps);
        populate();
        refreshOverlays();
        hud(R.drawable.ic_hide, getString(R.string.batch_hidden_n, pkgs.size()));
    }

    private void finishBatch(boolean fromAllApps) {
        if (fromAllApps) allApps.endBatch();
        else endHomeBatch();
    }

    // ---- rearranging -------------------------------------------------------------------------

    private void rememberLayout(HomeArrangement.Undo next) {
        if (next.changed()) layoutUndo = next;
    }

    private void addUndo(List<AppMenu.Item> items, View from) {
        HomeArrangement.Undo undo = layoutUndo;
        if (undo == null || !undo.valid(prefs)) return;
        items.add(new AppMenu.Item(R.drawable.ic_move, getString(R.string.undo_layout), () -> {
            closeMenu(from);
            if (Profiles.kids(this) || undo != layoutUndo || !undo.valid(prefs)) return;
            layoutUndo = null;
            undo.restore();
            populate(false);
            int id = HomeArrangement.widget(undo.focus);
            if (id >= 0 && !HomeArrangement.isDaily(id) && widgets.contains(allWidgets[id])) focusWidget(widgets.indexOf(allWidgets[id]));
            else focusTag(undo.focus);
            hud(R.drawable.ic_check, getString(R.string.layout_restored));
        }));
    }

    private void startSwap(Cell from) {
        if (editing || !supportsSizes() || Profiles.kids(this) || fixedTile(from.tag)) return;
        editing = true;
        swapFrom = from;
        from.setSelectedBadge(true);
        hideShelf();
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        showHud(R.drawable.ic_move, getString(R.string.swap_hint), 0);
    }

    private void swapKey(int code, KeyEvent e) {
        int source = cells.indexOf(swapFrom);
        if (source < 0 || code == KeyEvent.KEYCODE_BACK) {
            endMove();
            hideHud();
            if (source >= 0) focusGrid(source);
            wake();
            return;
        }
        if (Pad.isConfirm(code)) {
            if (e.getRepeatCount() != 0 || gridAt == source) return;
            if (gridAt < fixedTiles() || gridAt >= cells.size()) return;
            java.util.Collections.swap(cells, source, gridAt);
            packGrid();
            stopEdit();
            populate(false);
            focusGrid(gridAt);
            return;
        }
        if (code < KeyEvent.KEYCODE_DPAD_UP || code > KeyEvent.KEYCODE_DPAD_RIGHT) return;
        int step = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1
                : code == KeyEvent.KEYCODE_DPAD_UP ? -COLS : COLS;
        int target = mixed == null ? gridAt + step : adjacent(code);
        if (mixed == null && step == COLS && target >= cells.size()
                && gridAt / COLS < (cells.size() - 1) / COLS) target = cells.size() - 1;
        if (target >= fixedTiles() && target < cells.size()) focusGrid(target);
    }

    private void startEdit() {
        if (zone == GRID && gridAt >= 0 && gridAt < cells.size()) startEdit(cells.get(gridAt).tag);
    }

    private void startEdit(String tag) {
        if (editing || ccOpen || fixedTile(tag)) return;
        editing = true;
        if (dock) {
            hideShelf();
            populate(false);
            focusTag(tag);
            // The app may have disappeared while its menu was open.
            if (cells.isEmpty() || !tag.equals(cells.get(gridAt).tag)) {
                editing = false;
                populate(false);
                return;
            }
        }
        Cell c = cells.get(gridAt);
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        focusLayer.hide();
        if (!Ui.calm()) {
            final Card card = c.card;
            wiggle = ValueAnimator.ofFloat(-1f, 1f);
            wiggle.setDuration(150);
            wiggle.setRepeatCount(ValueAnimator.INFINITE);
            wiggle.setRepeatMode(ValueAnimator.REVERSE);
            wiggle.addUpdateListener(a -> card.setRotation(1.4f * (float) a.getAnimatedValue()));
            wiggle.start();
        }
        showHud(R.drawable.ic_move, getString(R.string.move_with_the_arrows, c.label.getText()), 0);
    }

    private void cancelEdit() {
        // Back may come through Android's back dispatcher before editKey.
        if (swapFrom != null && cells.contains(swapFrom)) gridAt = cells.indexOf(swapFrom);
        endMove();
        hideHud();
        populate(false);
        if (resumed) {
            focusGrid(gridAt);
            wake();
        }
    }

    private void endMove() {
        if (swapFrom != null) swapFrom.setSelectedBadge(false);
        swapFrom = null;
        added = null;
        editing = false;
        if (wiggle != null) wiggle.cancel();
        wiggle = null;
        for (Cell c : cells) {
            c.animate().cancel();
            c.card.setRotation(0f);
        }
    }

    private void stopEdit() {
        if (!editing) return;
        HomeArrangement.Undo fresh = added;
        endMove();
        List<String> order = new ArrayList<>();
        for (Cell c : cells) {
            if (HomeArrangement.widget(c.tag) < 0 && !fixedTile(c.tag)) order.add(c.tag);
        }
        // what's on show: an Aura home tab, or every app (null, or All apps)
        String scope = homeTab;
        boolean main = scope == null || scope.equals(Categories.ALL);
        // A fresh profile has suggested packages, including apps never installed.
        // Reserve missing slots only in an order the owner actually saved.
        HomeArrangement.Undo undo = main && supportsSizes() && !Profiles.kids(this) && gridAt < cells.size()
                ? HomeArrangement.undo(prefs, cells.get(gridAt).tag, "dock") : null;
        if (main && !prefs.contains("dock")) {
            HomeArrangement.save(prefs, order, cells, fixedTiles());
        } else if (main) {
            Set<String> shown = new HashSet<>(order);
            List<String> merged = new ArrayList<>();
            int slot = 0;
            Set<String> seen = new HashSet<>();
            for (String tag : AppRepo.order(prefs)) {
                if (!seen.add(tag)) continue;
                merged.add(shown.contains(tag) ? order.get(slot++) : tag);
            }
            merged.addAll(order.subList(slot, order.size()));
            HomeArrangement.save(prefs, merged, cells, fixedTiles());
        } else {
            Categories.reorder(this, scope, order);
            if (inlineMask() != 0) HomeArrangement.saveTab(prefs, cells, fixedTiles(), scope);
            // an older change isn't what Undo would be taken to mean now
            layoutUndo = null;
        }
        // a widget just added: undoing takes it off again, not only back to where it first stood
        if (fresh != null) rememberLayout(fresh);
        else if (undo != null) rememberLayout(undo);
        if (dock) {
            populate(false);
            focusGrid(gridAt);
        } else {
            for (int k = 0; k < cells.size(); k++) {
                cells.get(k).setTranslationX(cellX(k));
                cells.get(k).setTranslationY(cellY(k));
            }
        }
        hud(R.drawable.ic_check, getString(fresh != null || undo != null && undo == layoutUndo
                ? R.string.layout_action_done : R.string.your_apps_are_arranged));
        wake();
    }

    private void moveEditing(int d) {
        int i = gridAt, j = i + d;
        // the live inputs and Watch always open the grid
        if (d == 0 || j < fixedTiles() || j >= cells.size()) return;
        cells.add(j, cells.remove(i));
        if (mixed != null) {
            int x = mixed.column(i), y = mixed.row(i), step = d > 0 ? 1 : -1;
            packGrid();
            // it fills the same gap from here too: on until the press shows
            while (mixed.column(j) == x && mixed.row(j) == y && j + step >= fixedTiles() && j + step < cells.size()) {
                cells.add(j + step, cells.remove(j));
                j += step;
                packGrid();
            }
            page.getLayoutParams().height = Ui.dp(gridY() + gridLines() * ROW_H + 40);
            page.requestLayout();
            for (int k = Math.min(i, j); k < cells.size(); k++) {
                Cell moved = cells.get(k);
                moved.animate().cancel();
                if (Ui.calm() || held) {
                    moved.setTranslationX(cellX(k));
                    moved.setTranslationY(cellY(k));
                } else if (moved.getTranslationX() != cellX(k) || moved.getTranslationY() != cellY(k)) {
                    moved.animate().translationX(cellX(k)).translationY(cellY(k))
                            .setDuration(k == j ? 160 : 210).setStartDelay(0).setInterpolator(Ui.EMPHASIZED).start();
                }
            }
            gridAt = j;
            reveal(j);
            glideToCell();
            return;
        }
        boolean cross = paged && pageOf(j) != gridPage;
        for (int k = Math.min(i, j); k <= Math.max(i, j); k++) {
            cells.get(k).setNameMode(Prefs.nameMode(this), dock && rowOf(k) == 0);
            if (cross) {
                cells.get(k).animate().cancel();
                cells.get(k).setTranslationX(cellX(k));
                cells.get(k).setTranslationY(cellY(k));
            } else cells.get(k).animate().translationX(cellX(k)).translationY(cellY(k)).setDuration(k == j ? 420 : 360)
                    .setStartDelay(0).setInterpolator(k == j ? Ui.SPRING : Ui.EMPHASIZED).start();
        }
        gridAt = j;
        reveal(j);
        glideToCell();
    }

    // ---- Live Inputs -------------------------------------------------------------------------

    /** HDMI sources that are actually switched on (not just plugged in and asleep). */
    private List<String[]> liveInputs() {
        List<String[]> out = new ArrayList<>();
        if (tim == null) return out;
        try {
            readInputs(out);
        } catch (RuntimeException e) {
            // the TV's input service not ready yet (just after a restart) or missing on this box:
            // no input tiles this time, rather than a home screen that stops as the TV starts
            out.clear();
        }
        return out;
    }

    private void readInputs(List<String[]> out) {
        readInputsFrom(tim.getTvInputList(), out);
    }

    private void readInputsFrom(List<TvInputInfo> list, List<String[]> out) {
        if (list == null) return;
        Set<String> hidden = Prefs.hidden(this);
        for (TvInputInfo info : list) {
            // digital sources only: composite (AV) ports report "connected" even with nothing playing
            int type = info.getType();
            boolean digital = type == TvInputInfo.TYPE_HDMI || type == TvInputInfo.TYPE_DVI
                    || type == TvInputInfo.TYPE_DISPLAY_PORT || type == TvInputInfo.TYPE_COMPONENT;
            if (!digital || Build.VERSION.SDK_INT >= 24 && info.isHidden(this)) continue;
            // hidden from home (hold OK on its tile); Settings, Hidden apps brings it back
            if (hidden.contains("input:" + info.getId())) continue;
            if (tim.getInputState(info.getId()) != TvInputManager.INPUT_STATE_CONNECTED) continue;
            CharSequence custom = Build.VERSION.SDK_INT >= 24 ? info.loadCustomLabel(this) : null;
            String port = String.valueOf(info.loadLabel(this)).replaceAll("(?i)^hdmi\\s*(\\d)", "HDMI $1");
            String label = custom != null && custom.length() > 0 ? String.valueOf(custom) : Cec.name(this, port);
            // the tile's glyph: what's plugged in (a console, a box), as Control Center's deck shows it
            int kind = InputSheet.kindOf(label, type == TvInputInfo.TYPE_HDMI ? Cec.type(this, port) : Cec.UNKNOWN, type == TvInputInfo.TYPE_HDMI, false);
            out.add(new String[]{info.getId(), label, String.valueOf(kind)});
        }
    }

    /** Moved on when {@link #live} is read again in place (a setting changed it) or home stops: an answer still on its way is dropped. */
    private int liveGen;

    /**
     * The inputs read again on home's worker: each one's state and name is a call into the TV's
     * input service, slow on a busy TV, and a box waking up sends several changes in a row.
     */
    private List<String[]> allKnownInputs() {
        List<String[]> out = new ArrayList<>();
        if (tim == null) return out;
        try {
            collectKnownInputs(tim.getTvInputList(), out);
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private void collectKnownInputs(List<TvInputInfo> list, List<String[]> out) {
        if (list == null) return;
        for (TvInputInfo info : list) {
            if (Build.VERSION.SDK_INT >= 24 && info.isHidden(this)) continue;
            if (!HomeKeys.allowed(this, "input:" + info.getId())) continue;
            if (!info.isPassthroughInput()) {
                if (ControlCenter.builtInTuner(info))
                    out.add(new String[]{info.getId(), getString(R.string.input_channels), String.valueOf(info.loadLabel(this))});
                continue;
            }
            CharSequence custom = Build.VERSION.SDK_INT >= 24 ? info.loadCustomLabel(this) : null;
            String port = String.valueOf(info.loadLabel(this)).replaceAll("(?i)^hdmi\\s*(\\d)", "HDMI $1");
            String label = custom != null && custom.length() > 0 ? String.valueOf(custom) : Cec.name(this, port);
            out.add(new String[]{info.getId(), label, port});
        }
    }

    private void refreshLive(boolean announce) {
        final int gen = liveGen;
        worker.execute(() -> {
            final List<String[]> now = new ArrayList<>();
            final List<String[]> inputs = new ArrayList<>();
            if (tim != null) {
                try {
                    List<TvInputInfo> list = tim.getTvInputList();
                    readInputsFrom(list, now);
                    collectKnownInputs(list, inputs);
                } catch (RuntimeException ignored) {
                    now.clear();
                }
            }
            runOnUiThread(() -> {
                if (gen != liveGen || isDestroyed()) return;
                cachedInputs = inputs;
                applyLive(now, announce);
            });
        });
    }

    /** Never redirect a pending OK when a source appears. */
    private void applyLive(List<String[]> now, boolean announce) {
        StringBuilder a = new StringBuilder(), b = new StringBuilder();
        for (String[] x : live) a.append(x[0]).append('|');
        for (String[] x : now) b.append(x[0]).append('|');
        if (a.toString().equals(b.toString())) return;
        String fresh = null;
        for (String[] x : now) if (a.indexOf(x[0] + "|") < 0) fresh = x[1];
        live.clear();
        live.addAll(now);
        if (apps.isEmpty()) return;
        if (editing || batchMode || resumed && !cells.isEmpty() && !introPending && splash == null) {
            gridChanges = true;
        } else {
            populate();
        }
        if (announce && fresh != null && !ccOpen && !overlayOpen())
            hud(R.drawable.ic_hdmi, getString(R.string.input_ready_now, fresh));
    }

    // ---- Control Center ----------------------------------------------------------------------

    private final Runnable delayedCloseCc = () -> closeCc(false);

    /** Keep the board and its sheets off the cold path. Insert at the original layer,
     * below Settings and dialogs, even if another overlay was added since startup. */
    ControlCenter controlCenter() {
        if (cc == null) {
            cc = new ControlCenter(this, this);
            root.addView(cc.panel, root.indexOfChild(settings.panel), match());
            cc.top(dock);
            MediaWatch.Playing current = MediaWatch.now(this);
            if (current != null && current.controller != null) cc.music(current);
        }
        return cc;
    }

    private void openCc(boolean inputs) {
        handler.removeCallbacks(delayedCloseCc);
        handler.removeCallbacks(warmCc);
        if (ccOpen) return;
        if (Profiles.kids(this)) {
            if (Profiles.hasPin(this)) guarded(() -> openCcNow(inputs));
            return;
        }
        openCcNow(inputs);
    }

    private void openCcNow(boolean inputs) {
        handler.removeCallbacks(delayedCloseCc);
        handler.removeCallbacks(warmCc);
        if (ccOpen) return;
        // close any open overlays/settings so Control Center never opens behind them
        if (settings.isOpen()) closeSettings();
        closeOverlays();
        if (editing) cancelEdit();
        stopPreview();
        beforeCc = getCurrentFocus();
        ccOpen = true;
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        backdrop.stop();
        stack.hold(true);
        // the short card is for over an app: on Home it's the whole Control Center at once
        if (inputs || ccOver != null) controlCenter().open(inputs);
        else controlCenter().openFull();
        syncTvosAerial();
    }

    @Override
    public void controlsExpanded(boolean full) {
        handler.removeCallbacks(hideHome);
        // Control Center is a pane at the side: Home stays in sight beside it, still, whichever is open
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
    }

    /** Fallback when the translucent LivePanel could not open: return to the app on Back. */
    private String ccOver;

    private void openCcOver(String pkg) {
        openCcOver(pkg, false);
    }

    private void openCcOver(String pkg, boolean inputs) {
        ccOver = pkg;
        openCc(inputs);
    }

    /** Control Center put away as Back does it: opened over an app, that app comes straight back. */
    private void closeCcBack() {
        if (ccOver != null) backToCcApp();
        else closeCc(true);
    }

    /** Back from Control Center opened over an app: the app again, the home screen never showing. */
    private void backToCcApp() {
        String over = ccOver;
        ccOver = null;
        if (over == null || !HomeKeys.allowed(this, over)) {
            closeCc(true);
            return;
        }
        Intent again = getPackageManager().getLeanbackLaunchIntentForPackage(over);
        if (again == null) again = getPackageManager().getLaunchIntentForPackage(over);
        if (again != null) {
            try {
                startActivity(again.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                overridePendingTransition(0, 0);
                // the home screen is put back once the app covers it
                handler.removeCallbacks(delayedCloseCc);
                handler.postDelayed(delayedCloseCc, 400);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
            }
        }
        closeCc(true);
    }

    @Override
    public void closeCc(boolean animate) {
        handler.removeCallbacks(delayedCloseCc);
        if (!ccOpen) return;
        ccOpen = false;
        ccOver = null;
        unlockedUntil = 0;
        handler.removeCallbacks(hideHome);
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        cc.close(animate, null);
        syncStackHold();
        if (beforeCc == null || !beforeCc.isShown() || !beforeCc.requestFocus()) focusGrid(gridAt);
        beforeCc = null;
        wake();
        syncBackdrop();
    }

    @Override
    public void recents() {
        closeCc(false);
        openSwitcher();
    }

    @Override
    public void nowPlaying() {
        closeCc(false);
        openNowPlaying();
    }

    @Override
    public void photoMode() {
        closeCc(false);
        openSaverPreview();
    }

    private AmbientStage saverPreview;
    private View beforeSaver;
    private AerialView tvosAerial;
    private boolean tvosAerialPaused;
    private String tvosAerialKind;

    static final long DEFAULT_SAVER_STANDBY_MS = 2L * 60 * 60_000L;
    private final Runnable saverStandby = () -> {
        if (saverPreview == null || isDestroyed()) return;
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    };

    /** How long a manual screensaver keeps the panel awake before yielding to TV standby. */
    static long saverStandbyMs(Context c) {
        int off = Ambient.offMs(c);
        return off > 0 ? Math.max(60_000L, off) : DEFAULT_SAVER_STANDBY_MS;
    }

    private void armSaverStandby() {
        if (saverPreview == null || isDestroyed()) return;
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeCallbacks(saverStandby);
        handler.postDelayed(saverStandby, saverStandbyMs(this));
    }

    private void openSaverPreview() {
        if (isDestroyed() || welcome != null || splash != null || saverPreview != null) return;
        if (settings != null && settings.isOpen()) closeSettings();
        if (ccOpen) closeCc(false);
        if (switcher != null && switcher.isOpen()) closeSwitcher();
        closeOverlays();
        if (editing) cancelEdit();
        if (batchMode) endHomeBatch();
        if (quietScreen) wakeQuietScreen();
        if (photo) setPhoto(false);
        photoMusic(false);
        beforeSaver = getCurrentFocus();
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        handler.removeCallbacks(hideHome);
        stack.hold(true);
        stopPreview();
        releaseTvosAerial();
        backdrop.saveLiveState();
        saverPreview = new AmbientStage(this, this::closeSaverPreview);
        backdrop.stop();
        // On tight-RAM TVs trim home's backdrop FIRST (creating its tiny third-size standIn once),
        // then lend a cheap copy of that standIn to AmbientStage — avoids two full-screen scales on UI thread.
        if (Ambient.tight(this)) backdrop.trim(android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE);
        saverPreview.openFrom(backdrop);
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
        root.addView(saverPreview, match());
        NightGlass.raise(root);
        saverPreview.start();
        // Keep the TV's short screensaver idle trigger from hijacking manual preview, but release
        // FLAG_KEEP_SCREEN_ON after the TV's sleep timeout (or 2 h cap) so the panel can still sleep.
        armSaverStandby();
    }

    private void closeSaverPreview() {
        AmbientStage st = saverPreview;
        if (st == null) return;
        saverPreview = null;
        handler.removeCallbacks(saverStandby);
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        st.stop();
        root.removeView(st);
        st.release();
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        backdrop.restoreLiveState();
        if (resumed && !allApps.isOpen() && !watchOpen() && !quietScreen) {
            backdrop.start();
            syncTvosAerial();
        }
        syncStackHold();
        View ret = beforeSaver;
        beforeSaver = null;
        if (ret == null || !ret.isShown() || !ret.requestFocus()) focusGrid(gridAt);
        if (tickMissed && resumed && !photo && !quietScreen) tick();
        wake();
    }

    private void releaseTvosAerial() {
        AerialView av = tvosAerial;
        if (av == null) return;
        tvosAerial = null;
        tvosAerialPaused = false;
        tvosAerialKind = null;
        av.release();
        root.removeView(av);
        syncWallLogo();
        if (story != null) story.overVideo(false);
        if (story != null && backdrop != null && backdrop.wallpaper() != null) story.set(backdrop.wallpaper(), false);
    }

    private void syncTvosAerial() {
        if (isDestroyed() || root == null || backdrop == null) return;
        if (tvosAerial == null && !Prefs.tvosLiveAerial(this)) return;
        boolean switcherBusy = switcher != null && (switcher.isOpen() || switcher.isClosing() || switcher.isLaunching());
        boolean want = Prefs.tvosLiveAerial(this) && resumed
                && (allApps == null || !allApps.isOpen()) && !watchOpen()
                && !quietScreen && scene == null && saverPreview == null && splash == null
                && !switcherBusy;
        if (!want) {
            if (tvosAerial != null) {
                boolean wasShowing = tvosAerial.showing();
                releaseTvosAerial();
                if (wasShowing && resumed && (allApps == null || !allApps.isOpen()) && !watchOpen()
                        && !quietScreen && scene == null && saverPreview == null && !switcherBusy) {
                    backdrop.start();
                }
            }
            return;
        }
        // Do not create a brand-new video player behind an already-open overlay (Control Center / Settings).
        if (tvosAerial == null && (ccOpen || overlayOpen())) return;
        String kind = Aerials.kind(this);
        float rest = Sun.phase(System.currentTimeMillis()) == Sun.Phase.NIGHT ? 0.18f : 0f;
        if (tvosAerial == null) {
            final AerialView[] ref = new AerialView[1];
            ref[0] = new AerialView(this, false, new AerialView.Listener() {
                @Override
                public void shown(Aerials.Video v) {
                    if (tvosAerial != ref[0]) return;
                    backdrop.stop();
                    syncWallLogo();
                    if (story != null && v != null) {
                        story.set(getString(R.string.aerial_by_apple), v.label, "", "", 0, photo);
                    }
                    if (story != null) story.overVideo(true);
                }

                @Override
                public void lost() {
                    if (tvosAerial != ref[0]) return;
                    syncWallLogo();
                    if (story != null) story.overVideo(false);
                    if (story != null && backdrop != null && backdrop.wallpaper() != null) {
                        story.set(backdrop.wallpaper(), photo);
                    }
                    boolean swBusy = switcher != null && (switcher.isOpen() || switcher.isClosing() || switcher.isLaunching());
                    if (resumed && (allApps == null || !allApps.isOpen()) && !watchOpen()
                            && !quietScreen && scene == null && saverPreview == null && !swBusy) {
                        backdrop.start();
                    }
                }
            });
            tvosAerial = ref[0];
            tvosAerialPaused = false;
            tvosAerialKind = kind;
            tvosAerial.setRest(rest);
            int idx = root.indexOfChild(backdrop);
            root.addView(tvosAerial, idx >= 0 ? idx + 1 : 1, match());
            tvosAerial.next(kind);
        } else {
            tvosAerial.setRest(rest);
            if (!kind.equals(tvosAerialKind)) {
                tvosAerialKind = kind;
                tvosAerial.next(kind);
            }
        }
        boolean pause = ccOpen || overlayOpen();
        if (pause != tvosAerialPaused) {
            tvosAerialPaused = pause;
            tvosAerial.setPaused(pause);
        }
    }

    private View quietVeil;
    private boolean quietScreen;
    /** While the screen is off: awake only while the sound plays, so the TV still sleeps after it. */
    private final Runnable quietHold = new Runnable() {
        @Override
        public void run() {
            if (!quietScreen || isDestroyed()) return;
            Power.holdWhilePlaying(HomeActivity.this);
            handler.postDelayed(this, Power.QUIET_CHECK_MS);
        }
    };

    /**
     * Screen off while music or a podcast keeps playing: a pitch-black curtain covers the screen,
     * the backlight drops to its lowest step, and everything moving behind it rests until any
     * non-volume/media key is pressed.
     */
    @Override
    public void quietScreen() {
        if (quietScreen) return;
        if (ccOpen) closeCc(false);
        if (saverPreview != null) closeSaverPreview();
        quietScreen = true;
        photoMusic(false);
        releaseTvosAerial();
        NightGlass.setSuppressed(this, true);
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        backdrop.stop();
        stack.stop();
        stopPreview();
        handler.removeCallbacks(quietHold);
        quietHold.run();
        try {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = 0.01f;
            getWindow().setAttributes(lp);
        } catch (RuntimeException ignored) {
        }
        if (quietVeil != null) {
            quietVeil.animate().cancel();
            quietVeil.setVisibility(View.VISIBLE);
            quietVeil.animate().alpha(1f).setDuration(380).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(null).start();
        }
        showHud(R.drawable.ic_moon, getString(R.string.screen_off_press_any_button), 2200);
    }

    private void wakeQuietScreen() {
        if (!quietScreen) return;
        quietScreen = false;
        handler.removeCallbacks(quietHold);
        NightGlass.setSuppressed(this, false);
        try {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            getWindow().setAttributes(lp);
        } catch (RuntimeException ignored) {
        }
        if (quietVeil != null) {
            quietVeil.animate().cancel();
            quietVeil.animate().alpha(0f).setDuration(260).setStartDelay(0).setInterpolator(Ui.SOFT)
                    .withEndAction(() -> {
                        if (!quietScreen) quietVeil.setVisibility(View.GONE);
                    }).start();
        }
        if (resumed) {
            backdrop.start();
            syncTvosAerial();
            if (Prefs.on(this, Prefs.STACK_AUTO) && stackOnHome()) stack.start();
            if (tickMissed && !photo && saverPreview == null) tick();
            wake();
        }
    }

    @Override
    public Backdrop backdrop() {
        return backdrop;
    }

    @Override
    public void requestPermission(String permission, int code) {
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(WifiApproval.permissions(permission), code);
    }

    @Override
    public void openCompanion() {
        closeCc(false);
        openSettings("drop");
    }

    @Override
    public void gameModeChanged(boolean on) {
        applySetting("actions");
    }

    @Override
    public void open(Intent intent, View from) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        launch(intent, from, null);
    }

    // ---- clock, status, caption, hud ---------------------------------------------------------

    private static void setIfChanged(TextView v, CharSequence text) {
        if (v != null && !android.text.TextUtils.equals(v.getText(), text)) v.setText(text);
    }

    private SimpleDateFormat clockFmt;
    private boolean clockFmt24;
    private Locale clockFmtLocale;
    private String[] clockAmPm;
    private boolean tickMissed;

    private void tick() {
        // while the full-screen screensaver preview or screen-off curtain covers Home, leave hidden Home widgets quiet
        if (saverPreview != null || quietScreen) {
            tickMissed = true;
            return;
        }
        Calendar now = Calendar.getInstance();
        if (photo) {
            tickMissed = true;
            story.tick(now);
            if (tvosAerial != null) tvosAerial.setRest(Sun.phase(System.currentTimeMillis()) == Sun.Phase.NIGHT ? 0.18f : 0f);
            watchSky();
            if (resumed && Prefs.on(this, Prefs.WEATHER) && Weather.due(this)) {
                final Context app = getApplicationContext();
                weatherWorker.execute(() -> {
                    if (Weather.refresh(app)) runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        showWeather();
                    });
                });
            }
            return;
        }
        tickMissed = false;
        boolean h24 = DateFormat.is24HourFormat(this);
        Locale curLocale = Locale.getDefault();
        if (clockFmt == null || clockFmt24 != h24 || !curLocale.equals(clockFmtLocale)) {
            clockFmt24 = h24;
            clockFmtLocale = curLocale;
            clockFmt = new SimpleDateFormat(h24 ? "H:mm" : "h:mm", curLocale);
            clockAmPm = new java.text.DateFormatSymbols(curLocale).getAmPmStrings();
        }
        clockFmt.setTimeZone(now.getTimeZone());
        String t = clockFmt.format(now.getTime());
        setIfChanged(stTime, h24 ? t : t + " " + clockAmPm[now.get(Calendar.AM_PM)]);
        int hour = now.get(Calendar.HOUR_OF_DAY);
        String greet = hour >= 5 && hour < 12 ? getString(R.string.good_morning)
                : hour >= 12 && hour < 17 ? getString(R.string.good_afternoon)
                : getString(R.string.good_evening);
        Profiles.Profile prof = Profiles.active(this);
        String pname = prof.name != null ? prof.name.trim() : "";
        boolean showName = !pname.isEmpty() && !getString(R.string.me).equalsIgnoreCase(pname);
        setIfChanged(hello, showName ? greet + ", " + pname : greet);
        refreshProfileIdentity();
        setIfChanged(dateLine, Words.date("EEE d MMM", now.getTimeInMillis()));
        if (ccOpen) cc.tick(now);
        if (tvosAerial != null) tvosAerial.setRest(Sun.phase(System.currentTimeMillis()) == Sun.Phase.NIGHT ? 0.18f : 0f);
        // the sky and your day every minute; habits only when the hour turns. Not while home is
        // behind something: coming back, onResume reads them all (it used to be done twice in a row)
        if (resumed) {
            refreshStatus();
            refreshWidgets(lastHour != -1 && hour != lastHour);
            refreshDaily(HomeArrangement.DAILY_DATE);
            refreshDaily(HomeArrangement.DAILY_AUDIO);
            refreshDaily(HomeArrangement.DAILY_NEWS);
            checkNews();
            pollBluetooth();
        }
        watchSky();
        showWeather();
        if (resumed && Prefs.on(this, Prefs.WEATHER) && Weather.due(this)) {
            final Context app = getApplicationContext();
            weatherWorker.execute(() -> {
                if (Weather.refresh(app)) runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    showWeather();
                    refreshWidgets(false);
                });
            });
        }
        lastHour = hour;
    }

    // ---- settings ----------------------------------------------------------------------------

    private SettingsPanel settings;
    private View beforeSettings;

    /**
     * Until when the PIN just typed keeps a kids' profile unlocked: ten minutes at most, and locked
     * again as soon as Settings closes or Aura leaves the screen, so a remote handed back is locked.
     */
    private long unlockedUntil;

    /** {@code then}, after the parents' PIN when this is a kids' profile (see {@link #unlockedUntil}). */
    @Override
    public void guarded(Runnable then) {
        if (!Profiles.kids(this) || !Profiles.hasPin(this) || SystemClock.uptimeMillis() < unlockedUntil) {
            then.run();
            return;
        }
        askTag = null;
        pinFrom = getCurrentFocus();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        ask.onCancel = this::onAskCancelled;
        ask.showPin(getString(R.string.for_grown_ups), pin -> {
            ask.onCancel = null;
            View before = pinFrom;
            pinFrom = null;
            unblockHome();
            if (!Profiles.pinOk(this, pin)) {
                hud(R.drawable.ic_info, getString(R.string.thats_not_the_pin));
                if (before == null || !before.isShown() || !before.requestFocus()) {
                    if (!ccOpen) focusGrid(gridAt);
                }
                return;
            }
            unlockedUntil = SystemClock.uptimeMillis() + 10 * 60_000L;
            then.run();
        });
    }

    private void openSettings() {
        openSettings(null);
    }

    /** Settings, on {@code page} when given (Back from it leads up through Settings as usual). */
    private void openSettings(String page) {
        if (!Profiles.kids(this) || SystemClock.uptimeMillis() < unlockedUntil || !Profiles.hasPin(this)) {
            openSettingsNow(page);
            return;
        }
        guarded(() -> openSettingsNow(page));
    }

    private void openSettingsNow(String page) {
        if (ccOpen) return;
        if (settings.isOpen()) {
            settings.go(page != null ? page : "");
            return;
        }
        if (editing) cancelEdit();
        if (batchMode) endHomeBatch();
        stopPreview();
        beforeSettings = getCurrentFocus();
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        backdrop.stop();
        if (page != null) settings.open(page);
        else settings.open();
        syncTvosAerial();
        if (Ui.calm()) hideHome.run();
        else handler.postDelayed(hideHome, 180);
    }

    private void closeSettings() {
        if (!settings.isOpen()) return;
        unlockedUntil = 0;
        handler.removeCallbacks(hideHome);
        settings.close();
        if (tvosCinema() && !racked && !photo && !introPending && splash == null) {
            backdrop.setDefocus(homeDefocus(), 360);
        }
        for (View v : behindCc()) v.setVisibility(View.VISIBLE);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        syncStackHold();
        if (!(shortcutChosen && focusShortcut()) &&
                (beforeSettings == null || !beforeSettings.isShown() || !beforeSettings.requestFocus())) focusGrid(gridAt);
        shortcutChosen = false;
        wake();
        syncBackdrop();
    }

    /**
     * The photograph's steady softness for its pre-mixed resting copy: sharp (0) in tvOS Ultra 4K
     * so Top Shelf dimming never remakes the bitmap on every dock hop.
     */
    private float steadyHomeDefocus() {
        if (tvosCinema()) return 0f;
        return Prefs.on(this, Prefs.PHOTO_SHARP) ? 0.12f : 0.38f;
    }

    /**
     * Browsing, the photograph sits half-soft behind the glass (or nearly sharp, if asked under
     * Settings > Wallpaper); resting, it comes back sharp.
     */
    private float homeDefocus() {
        if (tvosCinema() && !overlayOpen() && (shelf == null || shelf.getVisibility() != View.VISIBLE || shelf.shownFor() == null)) {
            return 0f;
        }
        return Prefs.on(this, Prefs.PHOTO_SHARP) ? 0.12f : 0.38f;
    }

    /** The shading, glow and softness that go with the wallpaper chosen. */
    private void syncWallLook() {
        if (scrim != null) {
            scrim.setCinemaMode(tvosCinema());
            scrim.setPureBlack(Prefs.on(this, Prefs.BLACK));
        }
        syncBloomVisibility();
        backdrop.setSteadyDefocus(steadyHomeDefocus());
        if (!racked) backdrop.setDefocus(homeDefocus(), 400);
    }

    /** A setting just changed: put it into effect straight away. */
    private boolean shortcutChosen;

    private void applySetting(String what) {
        switch (what) {
            case "home_appearance":
                applyHomeGlass();
                if (allApps != null) allApps.trim();
                break;
            case "sharp":
                // the pre-mixed resting copy and the live blend both follow the new softness
                backdrop.setSteadyDefocus(steadyHomeDefocus());
                if (!racked) backdrop.setDefocus(homeDefocus(), 400);
                break;
            case "tiles":
            case "inputs":
            case "names":
            case "apps":
                if ("tiles".equals(what)) {
                    switcher.forget();
                    if (allApps != null) allApps.trim();
                }
                if ("inputs".equals(what)) {
                    stopPreview();
                    liveGen++;
                    refreshLive(false);
                }
                populate();
                // populate() refocuses the grid; settings and welcome keep focus while open
                if (settings.isOpen() || (welcome != null && welcome.isOpen())) home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                break;
            case "tint":
                backdrop.syncAmbientTint();
                invalidateGlass(home);
                if (status != null) status.invalidate();
                if (cc != null && cc.panel != null) invalidateGlass(cc.panel);
                if (settings != null && settings.panel != null) invalidateGlass(settings.panel);
                break;
            case "a11y":
                applyLight();
                for (Cell c : cells) c.sig = null;
                clearCellPool();
                if (allApps != null) allApps.trim();
                populate();
                // The row that changed the preset rebuilds Settings and restores its own focus.
                if (settings.isOpen()) home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                invalidateGlass(root);
                break;
            case "actions":
                boolean wasLight = Ui.light;
                applyLight();
                if (wasLight != Ui.light) invalidateGlass(root);
                if (cc != null) cc.refresh();
                refreshWidgets(false);
                break;
            case "schedule":
                if (settings.isOpen()) settings.refresh();
                break;
            case "watch":
                // its tile comes or goes; switched off, the screen and everything it fetched go with it
                if (!Prefs.watch(this)) watchOff();
                populate();
                if (settings.isOpen() || (welcome != null && welcome.isOpen())) home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                break;
            case "news":
                if (newsCell() != null) headlines().check();
                turnNews();
                break;
            case "stack":
                if (Prefs.on(this, Prefs.STACK_AUTO) && stackOnHome()) stack.start();
                else stack.stop();
                break;
            case HomeShortcut.KEY:
                shortcutChosen = true;
                stack.pinned = false;
                stackReady = false;
                stack.setSlides(Collections.emptyList());
                applyLayout();
                populate();
                if (!HomeShortcut.id(this).isEmpty()) {
                    stackReady = stack.pinned = true;
                    stack.setSlides(Collections.singletonList(shortcutCard()));
                }
                refreshWidgets(true);
                break;
            case "home_tabs":
                populate();
                if (settings.isOpen() || (welcome != null && welcome.isOpen())) home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                break;
            case "widgets":
                TopShelf.clearCache();
                hideShelf();
                if (inlineMask() != 0 || hasDailyWidget() || HomeArrangement.any(prefs)) populate(false);
                layoutWidgets(true);
                for (Widget w : widgets) w.setAlpha(dashboard ? 1f : 0f);
                if (!widgets.isEmpty()) refreshWidgets(true);
                else if (Prefs.on(this, Prefs.TOP_SHELF) && zone == GRID && rowOf(gridAt) == 0 && !cells.isEmpty()) shelfFor(gridAt);
                break;
            case "layout":
                beforeSettings = null;
                switcher.forget();
                if (allApps != null) allApps.trim();
                gridAt = 0;
                applyLayout();
                scrollTo(0);
                populate();
                // widgets back: the stack is dealt again, now that its pages have a size to draw at
                if (!widgets.isEmpty()) refreshWidgets(true);
                if (settings.isOpen() || (welcome != null && welcome.isOpen())) home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                break;
            case "sources":
                // Keep Pure Black / aerial / logo state in sync when sources and black change together (e.g. Drop)
                // without triggering a second backdrop.reload().
                if (scrim != null) scrim.setPureBlack(Prefs.on(this, Prefs.BLACK));
                syncTvosAerial();
                syncWallLogo();
                // retire photographs from disabled sources off-thread, then refresh wall & fetch
                worker.execute(() -> {
                    Gallery.retireNow(getApplicationContext());
                    runOnUiThread(() -> {
                        if (!isDestroyed()) {
                            syncWallLogo();
                            backdrop.reload();
                            Daily.soon(HomeActivity.this);
                        }
                    });
                });
                break;
            case "saver":
                if (story != null) story.setClockAllowed(Prefs.on(this, Prefs.SAVER_CLOCK));
                syncTvosAerial();
                break;
            case "tvos_wall":
                syncWallLook();
                syncTvosAerial();
                break;
            case "dlna":
                Renderer.apply(this);
                break;
            case "companion":
                AuraLink.apply(this);
                break;
            case "cards":
                // the Smart Stack's choice of cards changed: deal them again
                refreshWidgets(true);
                break;
            case "update":
                updateDot.setVisibility(Updater.unseen(this) ? View.VISIBLE : View.GONE);
                break;
            case "profile":
                // another person's home screen: rebuilt from their own settings
                profileGeneration++;
                layoutUndo = null;
                stackReady = todayReady = todayKnown = false;
                // the other profile's day isn't this one's
                late[2] = late[3] = null;
                lately = null;
                for (SmartStack s : beside) s.setSlides(Collections.emptyList());
                stack.setSlides(Collections.emptyList());
                for (Cell cell : cells) if (cell.span != HomeGrid.SMALL) {
                    cell.sig = null;
                    cell.card.release();
                }
                clearCellPool();
                prefs = Prefs.of(this);
                unlockedUntil = 0;
                beforeSettings = null;
                cachedContinue = Collections.emptyList();
                cachedWatchMine = Collections.emptyList();
                cachedInputs = Collections.emptyList();
                if (batchMode) endHomeBatch();
                if (settings != null) settings.shutDrop();
                if (ccOpen) closeCc(false);
                if (switcher != null && switcher.isOpen()) closeSwitcher();
                switcherOver = null;
                closeOverlays();
                if (allApps != null) allApps.trim();
                if (Profiles.kids(this)) watchOff();
                switcher.forget();
                wallLogoFor(null);
                stopPreview();
                liveGen++;
                live.clear();
                refreshLive(false);
                if (!Prefs.on(this, Prefs.TOP_SHELF)) hideShelf();
                applyLight();
                if (story != null) story.setClockAllowed(Prefs.on(this, Prefs.SAVER_CLOCK));
                backdrop.setSteadyDefocus(steadyHomeDefocus());
                Bedtime.reschedule(this);
                NightGlass.applyNow(this);
                Renderer.apply(this);
                AuraLink.apply(this);
                applyLayout();
                tick();
                gridAt = 0;
                scrollTo(0);
                for (Cell c : cells) c.sig = null;
                clearCellPool();
                populate();
                invalidateGlass(root);
                if (settings.isOpen()) {
                    if (Profiles.kids(this) && Profiles.hasPin(this)) closeSettings();
                    else {
                        settings.refresh();
                        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    }
                }
                backdrop.reload();
                if (cc != null) {
                    cc.picksChanged();
                    cc.refresh();
                }
                showWeather();
                // their own Smart Stack (what they watch, what they turned down) and Top Shelf, not
                // the last person's until the next press of Home
                TopShelf.clearCache();
                hideShelf();
                if (!widgets.isEmpty()) refreshWidgets(true);
                // what plays, read again for this person: a kids' profile doesn't see what it hides
                updateListening();
                // and their own recent apps, read afresh (a kids' profile without what it hides)
                recentCache = null;
                recentAt = 0;
                cancelRecents();
                faces.clear();
                keptFaces = Collections.emptyMap();
                keptStamps = Collections.emptyMap();
                switcher.forget();
                if (!apps.isEmpty()) warmRecents(false);
                break;
            case "shelf":
                TopShelf.clearCache();
                hideShelf();
                if (Prefs.on(this, Prefs.TOP_SHELF) && zone == GRID && rowOf(gridAt) == 0 && !cells.isEmpty()) shelfFor(gridAt);
                break;
            case "parallax":
                Card.parallax = !Ui.calm() && Prefs.on(this, Prefs.PARALLAX);
                break;
            case "light":
                applyLight();
                if (allApps != null) allApps.trim();
                // Banners are read again at the size this mode keeps.
                populate();
                reloadApps(true);
                invalidateGlass(root);
                if (settings.isOpen()) home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                break;
            case "art":
                // a tile's own picture came or went: the list read again, the grid repainted
                reloadApps(true);
                break;
            case "photos":
            case "daily":
                // pure black, your own photos only, Picture of the Day, or one removed: the wall moves on to the new set
                syncWallLook();
                syncTvosAerial();
                syncWallLogo();
                backdrop.reload();
                break;
            case "moments":
                // switched off while one was up: it goes now, not eight seconds later
                if (!Prefs.on(this, Prefs.MOMENTS) && momentCard.getVisibility() == View.VISIBLE) {
                    handler.removeCallbacks(hideMoment);
                    hideMoment.run();
                }
                break;
            case "picks":
                // a new taste (or Tonight's pick switched on or off): the Top Shelf, stack and Control Center follow
                TopShelf.clearCache();
                hideShelf();
                if (Prefs.on(this, Prefs.TOP_SHELF) && zone == GRID && rowOf(gridAt) == 0 && !cells.isEmpty()) shelfFor(gridAt);
                if (cc != null) cc.picksChanged();
                refreshWidgets(true);
                break;
            case "weather":
                showWeather();
                if (Prefs.on(this, Prefs.WEATHER)) {
                    weatherWorker.execute(() -> {
                        if (Weather.refresh(getApplicationContext())) runOnUiThread(() -> {
                            if (isDestroyed()) return;
                            showWeather();
                            refreshWidgets(false);
                        });
                    });
                }
                break;
            default:
                break;
        }
    }

    /** Light mode (see {@link Perf}): stillness wherever movement costs frames. */
    private void applyLight() {
        boolean light = Perf.light(this);
        boolean wasCalm = Backdrop.calm;
        Ui.light = light;
        Ui.syncPrefs(this);
        Card.parallax = !light && !Ui.reduceMotion && Prefs.on(this, Prefs.PARALLAX);
        Backdrop.calm = light || Ui.reduceMotion;
        applyLightViews();
        if (wasCalm && !Backdrop.calm && backdrop != null) {
            backdrop.kick();
            backdrop.invalidate();
        }
        syncTvosAerial();
    }

    private void applyLightViews() {
        boolean light = Ui.light;
        if (backdrop != null) backdrop.syncAmbientTint();
        syncBloomVisibility();
        if (story != null && !photo) story.setVisibility(light ? View.INVISIBLE : View.VISIBLE);
        feather();
        speedWatch = watchSpeed();
    }

    private static void invalidateGlass(View v) {
        if (v == null) return;
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) invalidateGlass(g.getChildAt(i));
        }
    }

    /**
     * The soft shade along the foot of the Aura style's page. LOW goes without: a whole screen's
     * width painted again on every frame for a shade you'd hardly miss; the page runs to the edge.
     */
    private void feather() {
        if (bottomFeather != null) bottomFeather.setVisibility(dock || Ui.light ? View.GONE : View.VISIBLE);
    }

    /**
     * A flat colour, or a band shading top to bottom ({@code colors}), that fades by drawing its
     * alpha straight onto the screen: no layer of its own to paint into first, which is a View's
     * default for any alpha below one (a screen-wide buffer every frame of the fade).
     */
    static final class Shade extends View {
        Shade(Context c, int... colors) {
            super(c);
            if (colors.length == 1) setBackgroundColor(colors[0]);
            else setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors));
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }
    }

    /** The weather pictures now in the status bar and in the sky widget. */
    private int wxIcon, skyIcon;

    private void showWeather() {
        if (isDestroyed()) return;
        Weather.Now w = Weather.visible(this);
        if (w == null) {
            stWx.setVisibility(View.GONE);
            stTemp.setVisibility(View.GONE);
            showSkyWeather(null);
            story.weather(null);
            return;
        }
        // the same picture set again would be read again and laid out again
        if (wxIcon != w.icon()) stWx.setImageResource(wxIcon = w.icon());
        setIfChanged(stTemp, w.temp + "°");
        stWx.setVisibility(View.VISIBLE);
        stTemp.setVisibility(View.VISIBLE);
        showSkyWeather(w);
        if (weatherSheet.isOpen()) weatherSheet.show(true);
        story.weather(w);
    }

    private void showSkyWeather(Weather.Now w) {
        late[1] = widgetOnHome(0) ? null : () -> showSkyWeather(w);
        if (late[1] != null) return;
        if (w != null) {
            if (skyIcon != w.icon()) skyWx.setImageResource(skyIcon = w.icon());
            setIfChanged(skyTemp, w.temp + "°");
        }
        skyWx.setVisibility(w != null ? View.VISIBLE : View.GONE);
        skyTemp.setVisibility(w != null ? View.VISIBLE : View.GONE);
        refreshGridSky();
    }

    private int statusGen;

    private void refreshStatus() {
        final int gen = ++statusGen;
        final Context app = getApplicationContext();
        worker.execute(() -> {
            boolean online = false, btOn = false, vpnOn = false;
            try {
                ConnectivityManager cm = Compat.svc(app, ConnectivityManager.class);
                online = Compat.online(cm);
            } catch (RuntimeException ignored) {
            }
            try {
                BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
                btOn = ba != null && ba.isEnabled();
            } catch (RuntimeException ignored) {
            }
            try {
                vpnOn = Vpn.on(app);
            } catch (RuntimeException ignored) {
            }
            final boolean fOnline = online, fBt = btOn, fVpn = vpnOn;
            runOnUiThread(() -> {
                if (gen != statusGen || isDestroyed()) return;
                int wa = fOnline ? 255 : 80, ba = fBt ? 255 : 80, vv = fVpn ? View.VISIBLE : View.GONE;
                if (stWifi.getImageAlpha() != wa) stWifi.setImageAlpha(wa);
                if (stBt.getImageAlpha() != ba) stBt.setImageAlpha(ba);
                if (stVpn.getVisibility() != vv) stVpn.setVisibility(vv);
            });
        });
    }

    /** A VPN coming up or going down: the status bar (and Control Center, if open) follow at once. */
    private android.net.ConnectivityManager.NetworkCallback vpnWatch;

    private void watchVpn(boolean on) {
        ConnectivityManager cm = Compat.svc(this, ConnectivityManager.class);
        if (cm == null) return;
        try {
            if (on && vpnWatch == null) {
                vpnWatch = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(android.net.Network n) {
                        changed();
                    }

                    @Override
                    public void onLost(android.net.Network n) {
                        changed();
                    }

                    private void changed() {
                        handler.post(() -> {
                            if (isDestroyed()) return;
                            refreshStatus();
                            if (ccOpen) cc.refresh();
                        });
                    }
                };
                cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                        .addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN)
                        .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), vpnWatch);
            } else if (!on && vpnWatch != null) {
                cm.unregisterNetworkCallback(vpnWatch);
                vpnWatch = null;
            }
        } catch (RuntimeException e) {
            vpnWatch = null;
        }
    }

    @Override
    public void onWallpaperChanged(Backdrop.Wallpaper w, float lumaTop, float lumaBottom, boolean first) {
        scrim.adapt(lumaTop, lumaBottom, first ? 0 : 2800);
        // in photo mode the story turns over with the photograph; otherwise it's simply kept current
        story.set(w, photo);
        wallLogoFor(w);
        if (first && !wallReady) {
            wallReady = true;
            wallAt = SystemClock.uptimeMillis();
            progressSplash();
        }
    }

    @Override
    public void hud(int icon, String text) {
        showHud(icon, text, 2600);
    }

    private void showHud(int icon, String text, long ms) {
        // with Settings open the list fills the top right: speak under the title instead
        FrameLayout.LayoutParams hl = (FrameLayout.LayoutParams) hud.getLayoutParams();
        boolean side = settings != null && settings.isOpen();
        int g = side ? Gravity.BOTTOM | Gravity.START : Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        if (hl.gravity != g) {
            hl.gravity = g;
            hl.leftMargin = side ? Ui.dp(106) : 0;
            hl.topMargin = side ? 0 : Ui.dp(28);
            hl.bottomMargin = side ? Ui.dp(96) : 0;
            hud.setLayoutParams(hl);
        }
        handler.removeCallbacks(hideHud);
        boolean calm = Ui.calm();
        if (hud.getVisibility() != View.VISIBLE || hud.getAlpha() < 0.5f) {
            hud.setVisibility(View.VISIBLE);
            hud.setTranslationY(Ui.reduceMotion ? 0f : -Ui.dp(12));
            float startScale = calm ? 1f : 0.94f;
            hud.setScaleX(startScale);
            hud.setScaleY(startScale);
        }
        // written once it's on show: a live region only speaks for what changes while it's visible
        hudIcon.setImageResource(icon);
        hudText.setText(text);
        hud.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setInterpolator(calm ? Ui.EASE_DECEL : Ui.SPRING)
                .setDuration(calm ? 220 : 520)
                .setStartDelay(0)
                .setUpdateListener(Ui.light ? null : a -> hud.invalidate())
                .start();
        if (ms > 0) handler.postDelayed(hideHud, ms);
    }

    private void hideHud() {
        boolean calm = Ui.calm();
        hud.animate().alpha(0f).translationY(Ui.reduceMotion ? 0f : -Ui.dp(8))
                .setInterpolator(Ui.SOFT)
                .setDuration(calm ? 180 : 340)
                .setStartDelay(0)
                .setUpdateListener(Ui.light ? null : a -> hud.invalidate())
                .withEndAction(() -> hud.setVisibility(View.INVISIBLE))
                .start();
    }

    // ---- boot screen and intro ---------------------------------------------------------------

    /** Moves the boot bar on real milestones: photograph decoded, apps and artwork built, first frame drawn. */
    private void progressSplash() {
        if (splash == null || splashFinishing || revealQueued) return;
        if (!wallReady && !appsReady) {
            splash.setProgress(0.2f, getString(R.string.waking_up));
        } else if (!appsReady) {
            splash.setProgress(0.48f, getString(R.string.arranging_your_apps));
        } else {
            revealQueued = true;
            splash.setProgress(0.8f, getString(R.string.polishing_the_glass));
            // On the fast path draw Home in the first laid-out frame. Painting
            // a full-screen splash over it would cost another traversal and a
            // second frame before the viewer can see the focused tile.
            if (quickReveal(splash)) {
                introPending = false;
                backdrop.setDefocus(homeDefocus(), 0);
                restoreChrome();
                splash.setVisibility(View.INVISIBLE);
            }
            // Keep completion, launch intents and the timing report after layout.
            page.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    page.getViewTreeObserver().removeOnPreDrawListener(this);
                    handler.post(HomeActivity.this::finishSplash);
                    return true;
                }
            });
            page.invalidate();
        }
    }

    private boolean quickReveal(Splash s) {
        return appsReady && !cells.isEmpty() && (s.quick || Ui.reduceMotion || Ui.light) && !Welcome.due(this);
    }

    private void restoreChrome() {
        // the landing never played (no frames came): the home screen its intro would fade in, shown now
        if ((dock ? dockGlass : status).getAlpha() == 0f) {
            for (View v : new View[]{sidebar, status, greeting, skyW, fyW, tdW, hubW, moreW, homeTabs, topCc, topFind, topApps, topSettings, dockGlass}) if (v != null) v.setAlpha(1f);
            if (dock) {
                sideShown(false, false);
                topShown(false, false);
            }
            bloom.setStrength(glow(), 0);
        }
    }

    private void finishSplash() {
        if (isDestroyed() || splash == null || splashFinishing) return;
        splashFinishing = true;
        final Splash s = splash;
        // Replaying the landing after process reclamation hides usable tiles and eats the first press.
        if (s.getVisibility() == View.INVISIBLE || quickReveal(s)) {
            if (introPending) {
                introPending = false;
                backdrop.setDefocus(homeDefocus(), 0);
            }
            splashGone(s);
            return;
        }
        s.finish(getString(R.string.welcome_home_2), this::startIntro, () -> splashGone(s));
        // its landing animation needs frames; should none come (Aura started under an app, a busy
        // TV), the loading screen still goes, so it can never hold the remote
        handler.postDelayed(dropSplash, 4000);
    }

    private final Runnable dropSplash = () -> {
        if (splash != null) splashGone(splash);
    };

    private void splashGone(Splash s) {
        handler.removeCallbacks(dropSplash);
        if (splash != s) return;
        root.removeView(s);
        splash = null;
        long now = SystemClock.uptimeMillis();
        homeAt = now;
        if (savedApps != null) handler.postDelayed(validateApps, 350);
        // Android's own "Fully drawn" line in its log, for the same moment
        reportFullyDrawn();
        Trouble.started(this, now - createdAt, appsAt > 0 ? appsAt - createdAt : -1, appsLoadMs, appsCount,
                wallAt > 0 ? wallAt - createdAt : -1);
        restoreChrome();
        if (Welcome.due(this) || Welcome.resuming(this)) openWelcome();
        else {
            wake();
            // started with a specific action while Aura wasn't running (screensaver settings, Apps key, Control Center over an app)
            Intent launch = getIntent();
            if (fromSaverSettings(launch)) openSaverSettings();
            else if (launch != null && (launch.hasExtra("aura_apps") || launch.hasExtra("aura_cc")
                    || launch.hasExtra("aura_switcher") || launch.hasExtra("aura_recents") || launch.hasExtra("aura_panel")
                    || launch.hasExtra("aura_now_playing") || launch.hasExtra("aura_settings")
                    || launch.getBooleanExtra("aura_photo", false) || launch.getBooleanExtra("aura_saver", false))) {
                onNewIntent(launch);
            }
        }
    }

    // ---- first run ---------------------------------------------------------------------------

    private Welcome welcome;

    /** The one-time welcome; built now, dropped when done. */
    private void openWelcome() {
        openWelcome(0);
    }

    void openComputerSetup() {
        if (!Profiles.kids(this)) openWelcome(6);
    }

    private void openWelcome(int start) {
        if (welcome != null || isDestroyed()) return;
        if (settings.isOpen()) closeSettings();
        if (switcher.isOpen()) closeSwitcher();
        if (ccOpen) closeCc(false);
        closeOverlays();
        handler.removeCallbacks(rack);
        handler.removeCallbacks(goPhoto);
        stopPreview();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stack.hold(true);
        welcome = new Welcome(this, backdrop, new Welcome.Host() {
            @Override
            public List<AppRepo.App> sample(int n) {
                List<AppRepo.App> out = new ArrayList<>();
                // apps nearly everyone knows show the looks best, then whatever is first on this TV
                for (String pkg : new String[]{"com.netflix.ninja", "com.google.android.youtube.tv", "com.amazon.firetv.youtube",
                        "com.amazon.amazonvideo.livingroom", "com.amazon.avod.thirdpartyclient", "com.amazon.avod", "in.startv.hotstar"}) {
                    AppRepo.App a = find(pkg);
                    if (a != null && out.size() < n && !out.contains(a)) out.add(a);
                }
                for (String tag : AppRepo.order(prefs)) {
                    AppRepo.App a = find(tag);
                    if (a != null && out.size() < n && !out.contains(a)) out.add(a);
                }
                for (AppRepo.App a : apps) if (out.size() < n && !out.contains(a)) out.add(a);
                return out;
            }

            @Override
            public void applied(String what) {
                applySetting(what);
                // a new layout shows Home's background again: not while the welcome covers it
                if (welcome != null && welcome.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
            }

            @Override
            public void leaving() {
                for (View v : behindCc()) v.setVisibility(View.VISIBLE);
            }

            @Override
            public void done() {
                root.removeView(welcome);
                welcome = null;
                for (View v : behindCc()) v.setVisibility(View.VISIBLE);
                home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                syncStackHold();
                focusGrid(start == WhatsNew.PAGE ? gridAt : 0);
                wake();
            }

            @Override
            public void homeHint(String text) {
                HomeActivity.this.homeHint(text);
            }
        });
        root.addView(welcome, match());
        NightGlass.raise(root);
        welcome.open(start);
        syncTvosAerial();
        handler.postDelayed(() -> {
            if (welcome != null && welcome.isOpen()) for (View v : behindCc()) v.setVisibility(View.INVISIBLE);
        }, 800);
    }

    /** Keeps the interface invisible under the boot screen so nothing pops as it dissolves. */
    private void hideForIntro() {
        for (View v : new View[]{sidebar, status, greeting, skyW, fyW, tdW, hubW, moreW, homeTabs, topCc, topFind, topApps, topSettings, dockGlass}) if (v != null) v.setAlpha(0f);
        bloom.setStrength(0f, 0);
    }

    private void startIntro() {
        backdrop.restartIntro();
        playIntro();
        if (!cells.isEmpty()) cascade();
    }

    /**
     * Just after the TV started, or in Light mode: the home screen arrives in one soft fade instead
     * of a choreography of a dozen moving parts, while Android is still busy starting everything else.
     */
    private boolean quietIntro() {
        return Compat.justBooted() || Perf.light(this);
    }

    /** The photograph arrives sharp, then softens as the glass slides in around it. */
    private void playIntro() {
        boolean quiet = quietIntro() || Ui.reduceMotion;
        introUntil = SystemClock.uptimeMillis() + (quiet ? 1000 : 1200);
        // cards left up from before (the TV slept on them) go, and come back after the tiles do
        if (shelf.shownFor() != null) {
            hideShelf();
            shelf.clearShown();
            if (zone == GRID && !cells.isEmpty()) shelfFor(gridAt);
        }
        if (quiet) {
            for (View v : new View[]{greeting, homeTabs, dockGlass}) if (v != null) enter(v, 0, 0, 200, 540);
            if (!dock) {
                enter(sidebar, 0, 0, 200, 540);
                enter(status, 0, 0, 200, 540);
            }
            for (Widget w : widgets) enter(w, 0, 0, 200, 540);
            backdrop.setDefocus(homeDefocus(), 700);
            bloom.setStrength(glow(), 700);
            return;
        }
        if (!dock) {
            enter(sidebar, -Ui.dp(24), 0, 180, 620);
            enter(status, 0, -Ui.dp(10), 220, 580);
        } else {
            enter(dockGlass, 0, Ui.dp(16), 200, 600);
        }
        enter(greeting, 0, Ui.dp(14), 200, 640);
        for (int i = 0; i < widgets.size(); i++) enter(widgets.get(i), 0, Ui.dp(18), 260 + i * 65L, 640);
        // the categories stand centered over the grid: they rise smoothly into place
        enter(homeTabs, 0, Ui.dp(8), 360, 540);
        handler.postDelayed(() -> {
            backdrop.setDefocus(homeDefocus(), 1000);
            bloom.setStrength(glow(), 1000);
        }, 240);
        bloom.setStrength(0f, 0);
    }

    private static void enter(View v, float dx, float dy, long delay, long dur) {
        v.setAlpha(0f);
        v.setTranslationX(dx);
        v.setTranslationY(dy);
        v.animate().alpha(1f).translationX(0f).translationY(0f).setStartDelay(delay).setDuration(dur)
                .setInterpolator(Ui.EMPHASIZED).start();
    }

    /**
     * The intro's rise, one animator for every tile: each frame reads its row's light then, as focus
     * moving to another row meanwhile dims and lights the rows through the same alpha.
     */
    private ValueAnimator rise;

    /** The tiles rise into place one after another, row by row. */
    private void cascade() {
        introPending = false;
        if (rise != null) rise.cancel();
        float screen = root.getHeight() > 0 ? root.getHeight() : Ui.dp(540);
        final boolean quiet = quietIntro() || Ui.reduceMotion;
        final int nCells = cells.size();
        final Cell[] going = new Cell[nCells];
        final int[] goingIdx = new int[nCells];
        final int[] order = new int[nCells];
        int count = 0;
        for (int i = 0; i < nCells; i++) {
            Cell c = cells.get(i);
            c.animate().cancel();
            c.setScaleX(1f);
            c.setScaleY(1f);
            // tiles below the screen are simply there: animating what can't be seen only costs frames
            if (cellY(i) > screen) {
                c.setAlpha(1f);
                continue;
            }
            c.setAlpha(0f);
            going[count] = c;
            goingIdx[count] = i;
            order[count] = quiet ? 0 : Math.min(i, 14);
            count++;
        }
        if (count == 0) return;
        final int goingCount = count;
        final long wait = quiet ? 240 : 320, step = quiet ? 0 : 28, dur = quiet ? 480 : 520;
        final TimeInterpolator ease = quiet ? Ui.SOFT : Ui.EMPHASIZED;
        final long total = wait + order[goingCount - 1] * step + dur;
        rise = ValueAnimator.ofFloat(0f, 1f);
        rise.setDuration(total);
        rise.setInterpolator(null);
        rise.addUpdateListener(a -> {
            // by fraction, not play time: with animations off it jumps straight to the end
            float t = a.getAnimatedFraction() * total;
            for (int n = 0; n < goingCount; n++) {
                Cell c = going[n];
                float f = ease.getInterpolation(Math.max(0f, Math.min(1f, (t - wait - order[n] * step) / dur)));
                c.setAlpha(f);
                if (quiet) continue;
                float s = 0.94f + 0.06f * f;
                c.setScaleX(s);
                c.setScaleY(s);
            }
        });
        rise.start();
    }

    // ---- misc --------------------------------------------------------------------------------

    private void voiceSearch() {
        Intent[] tries = {
                new Intent("android.search.action.GLOBAL_SEARCH"),
                new Intent(Intent.ACTION_ASSIST),
                new Intent(RecognizerIntent.ACTION_WEB_SEARCH)};
        for (Intent i : tries) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(getPackageManager()) == null) continue;
            try {
                startActivity(i);
                return;
            } catch (RuntimeException ignored) {
            }
        }
        hud(R.drawable.ic_info, getString(R.string.voice_search_isnt_available));
    }

    private LinearLayout column(int l, int t, int r, int b) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(Ui.dp(l), Ui.dp(t), Ui.dp(r), Ui.dp(b));
        return c;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, int left, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.leftMargin = Ui.dp(left);
        p.topMargin = Ui.dp(top);
        return p;
    }

    /**
     * A container whose fades go straight onto its children's draws. A plain FrameLayout fading over
     * the photograph is first painted whole into an offscreen layer, every frame of the fade.
     */
    static FrameLayout flat(Context c) {
        return new FrameLayout(c) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(MATCH, MATCH);
    }

    private static FrameLayout.LayoutParams frame(int w, int h, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, gravity);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    /** A slim rounded bar: how much memory is free. */
    static final class Meter extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float value;

        Meter(Context c) {
            super(c);
        }

        void set(float v) {
            float clamped = Ui.clamp(v, 0f, 1f);
            if (Math.abs(clamped - value) < 0.0005f) return;
            value = clamped;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float h = getHeight(), r = h / 2f;
            p.setColor(0x2EFFFFFF);
            c.drawRoundRect(0, 0, getWidth(), h, r, r, p);
            if (value > 0f) {
                p.setColor(0xE6FFFFFF);
                c.drawRoundRect(0, 0, Math.max(h, getWidth() * value), h, r, r, p);
            }
        }
    }
}

package app.aura.home;

import android.content.ComponentCallbacks2;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Regression tests for the 4 HIGH and 4 MEDIUM post-audit fixes:
 * tvosAerial SurfaceView retention behind frosted overlays, non-blocking warmRecents(true),
 * manual screensaver standby timeout, WatchScreen.trim() wired to onTrimMemory(),
 * debounced source pack cycler, single reload on Drop onScreensaverChanged,
 * Drop Gallery.presets(app) validation, and TMDB key clear notifying sources.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class HighsAndMediums80Test {
    private Context c;
    private ActivityController<HomeActivity> ac;

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Ui.init(c);
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    @After
    public void tearDown() throws Exception {
        if (ac != null) {
            ac.pause().stop().destroy();
            ac = null;
        }
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Continue.clearCache();
        TopShelf.clearCache();
        Picks.setKey(c, "");
    }

    private static void run(long ms) {
        long step = ms > 60_000L ? 60_000L : 50L;
        for (long t = 0; t < ms; t += step) {
            ShadowLooper.idleMainLooper(Math.min(step, ms - t), TimeUnit.MILLISECONDS);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Class<?> cls = o.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return (T) f.get(o);
            } catch (NoSuchFieldException e) {
                cls = cls.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static void set(Object o, String name, Object v) throws Exception {
        Class<?> cls = o.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                f.set(o, v);
                return;
            } catch (NoSuchFieldException e) {
                cls = cls.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Class<?> cls = o.getClass();
        while (cls != null) {
            try {
                Method m = cls.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m.invoke(o, args);
            } catch (NoSuchMethodException e) {
                cls = cls.getSuperclass();
            }
        }
        throw new NoSuchMethodException(name);
    }

    private HomeActivity startHome() {
        ac = Robolectric.buildActivity(HomeActivity.class).setup();
        ac.windowFocusChanged(true);
        run(2000);
        return ac.get();
    }

    private void registerTvApp(String pkg, String label) {
        ShadowPackageManager spm = Shadows.shadowOf(c.getPackageManager());
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = new ActivityInfo();
        ri.activityInfo.packageName = pkg;
        ri.activityInfo.name = pkg + ".Main";
        ri.activityInfo.applicationInfo = new android.content.pm.ApplicationInfo();
        ri.activityInfo.applicationInfo.packageName = pkg;
        ri.nonLocalizedLabel = label;
        spm.addResolveInfoForIntent(i, ri);
    }

    // ---- HIGH #1: tvosAerial black punch-hole when overlays open --------------------------------

    @Test
    public void tvosAerialStaysVisibleAndPausedBehindOverlaysWithoutDestroyingSurface() throws Exception {
        // Live Aerial requires HIGH (non-Light) mode and tvOS layout.
        Prefs.device(c).edit().putString("set_light", "off").commit();
        Prefs.of(c).edit()
                .putString(Prefs.LAYOUT, "tvos")
                .putString(Prefs.TVOS_WALL_MODE, "aerial")
                .putBoolean(Prefs.BLACK, false)
                .commit();
        HomeActivity a = startHome();
        run(300);

        AerialView aerial = field(a, "tvosAerial");
        Assert.assertNotNull("tvosAerial is active in tvOS Live Aerial mode", aerial);
        Assert.assertEquals(View.VISIBLE, aerial.getVisibility());

        // behindCc() must NOT contain tvosAerial (hiding a SurfaceView destroys its Surface & MediaPlayer).
        View[] behind = (View[]) call(a, "behindCc", new Class<?>[0]);
        for (View v : behind) {
            Assert.assertNotSame("behindCc() must never hide tvosAerial SurfaceView", aerial, v);
        }

        // Open Control Center and wait past hideHomeViews (FROST_MS + 30): home hides, tvosAerial stays VISIBLE & paused.
        call(a, "openCc", new Class<?>[]{boolean.class}, false);
        run(600);
        View home = field(a, "home");
        Assert.assertEquals("home hidden behind opaque Control Center frost", View.INVISIBLE, home.getVisibility());
        Assert.assertEquals("tvosAerial remains VISIBLE so Surface is not destroyed", View.VISIBLE, aerial.getVisibility());
        Assert.assertEquals("tvosAerial paused while Control Center is open", true, field(a, "tvosAerialPaused"));

        // Close Control Center: tvosAerial stays VISIBLE and resumes immediately without recreating the player.
        a.closeCc(false);
        run(200);
        Assert.assertSame("same AerialView instance kept across overlay cycle", aerial, field(a, "tvosAerial"));
        Assert.assertEquals(View.VISIBLE, aerial.getVisibility());
        Assert.assertEquals("tvosAerial resumed after closing Control Center", false, field(a, "tvosAerialPaused"));

        // Defense-in-depth: if Android destroys a Slot surface externally, prepared resets cleanly.
        Aerials.Video v = new Aerials.Video("Test Aerial", "landscape", "day", "https://example.invalid/a.mov", null);
        call(aerial, "startComing", new Class<?>[]{Aerials.Video.class, boolean.class, boolean.class}, v, false, true);
        Object coming = field(aerial, "coming");
        Assert.assertNotNull("AerialView created a coming Slot", coming);
        set(coming, "prepared", true);
        call(coming, "surfaceDestroyed", new Class<?>[]{android.view.SurfaceHolder.class}, (Object) null);
        Assert.assertEquals("surfaceDestroyed resets prepared flag", false, field(coming, "prepared"));
    }

    // ---- HIGH #2: warmRecents(true) must not block Switcher open on Continue.all() 12 s timeout --

    @Test
    public void warmRecentsOpensSwitcherWithoutBlockingOnContinueReadingLockAndClearsOnStop() throws Exception {
        registerTvApp("com.example.stream", "StreamTV");
        HomeActivity a = startHome();
        AppRepo.App streamApp = new AppRepo.App();
        streamApp.pkg = "com.example.stream";
        streamApp.label = "StreamTV";
        streamApp.color = 0xFF335577;
        streamApp.launch = new Intent(Intent.ACTION_MAIN).setPackage("com.example.stream");
        set(a, "apps", Collections.singletonList(streamApp));
        Habits.opened(c, "com.example.stream");
        Continue.clearCache();

        // Confirm Continue.cached() returns null immediately when uncached without acquiring READING.
        Assert.assertNull("cold Continue.cached() returns null without blocking", Continue.cached(c, 8));

        // Hold Continue.READING on another thread to simulate a slow 12-second Watch Next network fetch.
        Field readingLockField = Continue.class.getDeclaredField("READING");
        readingLockField.setAccessible(true);
        final Object readingLock = readingLockField.get(null);
        final CountDownLatch locked = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Thread blocker = new Thread(() -> {
            synchronized (readingLock) {
                locked.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            }
        }, "continue-blocker");
        blocker.start();
        Assert.assertTrue("blocker acquired Continue.READING", locked.await(2, TimeUnit.SECONDS));

        try {
            // Force cold recentCache so openSwitcher() takes the warmRecents(true) path.
            set(a, "recentCache", null);
            set(a, "recentAt", 0L);
            call(a, "openSwitcher", new Class<?>[0]);

            Switcher switcher = field(a, "switcher");
            long deadline = System.currentTimeMillis() + 2_000L;
            while (!switcher.isOpen() && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
                run(50);
            }
            Assert.assertTrue("Switcher opened quickly even while Continue.READING was blocked", switcher.isOpen());
            call(a, "closeSwitcher", new Class<?>[0]);
            run(300);
        } finally {
            release.countDown();
            blocker.join(2_000L);
        }

        // Verify onStop() clears openWhenWarm so a late read cannot pop Switcher after leaving Home.
        set(a, "openWhenWarm", true);
        ac.pause().stop();
        Assert.assertEquals("onStop clears openWhenWarm", false, field(a, "openWhenWarm"));
        ac.destroy();
        ac = null;
    }

    // ---- HIGH #3: Manual screensaver releases FLAG_KEEP_SCREEN_ON after standby timeout ----------

    @Test
    public void manualScreensaverReleasesKeepScreenOnAfterStandbyTimeoutAndResetsOnKey() throws Exception {
        // Default fallback when sleep_timeout is unset (-1): 2 hours.
        Settings.Secure.putInt(c.getContentResolver(), "sleep_timeout", -1);
        Assert.assertEquals(HomeActivity.DEFAULT_SAVER_STANDBY_MS, HomeActivity.saverStandbyMs(c));

        // Explicit TV sleep_timeout (10 minutes) is honored directly.
        Settings.Secure.putInt(c.getContentResolver(), "sleep_timeout", 10 * 60_000);
        Assert.assertEquals(10 * 60_000L, HomeActivity.saverStandbyMs(c));

        HomeActivity a = startHome();
        call(a, "openSaverPreview", new Class<?>[0]);
        run(100);
        Assert.assertNotNull("manual screensaver preview is active", field(a, "saverPreview"));
        Assert.assertTrue("FLAG_KEEP_SCREEN_ON set while manual screensaver is active",
                (a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);

        // User presses Right after 6 minutes -> standby timer resets cleanly.
        run(6 * 60_000L);
        Assert.assertTrue("still keeping screen on before timeout",
                (a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
        run(6 * 60_000L);
        Assert.assertTrue("key interaction reset the 10-minute standby countdown",
                (a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);

        // Another 5 minutes idle (11 min since last key) -> FLAG_KEEP_SCREEN_ON is cleared for TV standby.
        run(5 * 60_000L);
        Assert.assertEquals("FLAG_KEEP_SCREEN_ON cleared once standby timeout elapses", 0,
                a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        call(a, "closeSaverPreview", new Class<?>[0]);
        Assert.assertNull(field(a, "saverPreview"));
    }

    // ---- HIGH #4: WatchScreen.trim() wired to HomeActivity.onTrimMemory() ------------------------

    @Test
    public void watchScreenTrimWiredToOnTrimMemoryReleasesShelvesAndHeroBitmaps() throws Exception {
        Prefs.set(c, Prefs.WATCH, true);
        HomeActivity a = startHome();
        call(a, "openWatch", new Class<?>[0]);
        run(200);

        WatchScreen watch = field(a, "watch");
        Assert.assertNotNull("WatchScreen created", watch);
        Assert.assertTrue("WatchScreen is open", watch.isOpen());

        // Seed Hero with wide, open, and next bitmaps, plus a cached inactive shelf in shelves map.
        View hero = field(watch, "hero");
        Bitmap wideBmp = Bitmap.createBitmap(64, 36, Bitmap.Config.RGB_565);
        Bitmap openBmp = Bitmap.createBitmap(64, 36, Bitmap.Config.RGB_565);
        Bitmap nextBmp = Bitmap.createBitmap(64, 36, Bitmap.Config.RGB_565);
        set(hero, "wide", wideBmp);
        set(hero, "open", openBmp);
        set(hero, "next", nextBmp);
        set(watch, "heroShown", new Picks.Pick(new org.json.JSONObject()));

        @SuppressWarnings("unchecked")
        Map<String, Object> shelves = field(watch, "shelves");
        Class<?> shelfCls = Class.forName("app.aura.home.WatchScreen$Shelf");
        java.lang.reflect.Constructor<?> ctor = shelfCls.getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        Object dummyShelf = ctor.newInstance(new android.widget.LinearLayout(c),
                java.lang.reflect.Array.newInstance(Class.forName("app.aura.home.WatchScreen$Poster"), 0));
        shelves.put("action", dummyShelf);
        Assert.assertEquals(1, shelves.size());

        // Foreground RUNNING_LOW: clears cached shelves + resting/transition hero bitmaps, keeps active hero.wide.
        a.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
        Assert.assertTrue("cached shelves cleared on RUNNING_LOW", shelves.isEmpty());
        Assert.assertNull("hero.open dropped on RUNNING_LOW", field(hero, "open"));
        Assert.assertNull("hero.next dropped on RUNNING_LOW", field(hero, "next"));
        Assert.assertSame("foreground hero.wide retained on RUNNING_LOW", wideBmp, field(hero, "wide"));

        // Background UI_HIDDEN (on Light/tight RAM): drops hero.wide and resets heroShown too.
        a.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
        Assert.assertNull("hero.wide dropped on UI_HIDDEN", field(hero, "wide"));
        Assert.assertNull("heroShown cleared so returning re-bakes hero", field(watch, "heroShown"));

        // Closed Watch + RUNNING_LOW: trims and drops WatchScreen immediately.
        call(a, "closeWatch", new Class<?>[0]);
        Assert.assertFalse(watch.isOpen());
        a.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
        Assert.assertNull("closed WatchScreen dropped immediately on trim", field(a, "watch"));
    }

    // ---- MEDIUM #1: Debounce source pack cycler in SettingsPanel ---------------------------------

    @Test
    public void sourcePackCyclerDebouncesRetireUntilSettledAndFlushesOnClose() throws Exception {
        Prefs.of(c).edit().putBoolean(Prefs.BLACK, false).putBoolean(Prefs.DAILY, true).commit();
        Gallery.applyPreset(c, "cinema");

        HomeActivity a = startHome();
        List<String> applied = new ArrayList<>();
        SettingsPanel sp = new SettingsPanel(a, recordingHost(field(a, "backdrop"), applied));
        ((FrameLayout) a.findViewById(android.R.id.content)).addView(sp.panel);
        sp.open("wallpaper");
        run(100);

        // Rapidly cycle source pack 3 times (e.g. Cinema -> Earth & Space -> Gallery -> Nature):
        // must NOT trigger immediate 3x Gallery.retireNow() wipe!
        for (int i = 0; i < 3; i++) {
            @SuppressWarnings("unchecked")
            Map<String, Object> steppers = field(sp, "steppers");
            Object stepper = steppers.get("wall:preset");
            Assert.assertNotNull("wall:preset stepper exists on wallpaper page", stepper);
            call(stepper, "step", new Class<?>[]{int.class}, 1);
            run(150);
        }
        Assert.assertEquals("no immediate sources wipe during rapid cycling", 0, count(applied, "sources"));

        // Wait past 900 ms debounce -> fires exactly ONCE for the final selected pack.
        run(950);
        Assert.assertEquals("debounced cycler fires sources exactly once", 1, count(applied, "sources"));

        // Cycle once more and close Settings immediately -> flushes pending sources before closing.
        @SuppressWarnings("unchecked")
        Map<String, Object> steppers = field(sp, "steppers");
        call(steppers.get("wall:preset"), "step", new Class<?>[]{int.class}, 1);
        run(100);
        Assert.assertEquals("still pending before close", 1, count(applied, "sources"));
        sp.close();
        Assert.assertEquals("closing Settings flushes pending source pack change", 2, count(applied, "sources"));
    }

    // ---- MEDIUM #2: No double backdrop.reload() in Drop.onScreensaverChanged() -------------------

    @Test
    public void dropOnScreensaverChangedAvoidsDoubleReloadWhenSourcesAndBlackBothChange() throws Exception {
        HomeActivity a = startHome();
        List<String> applied = new ArrayList<>();
        SettingsPanel sp = new SettingsPanel(a, recordingHost(field(a, "backdrop"), applied));
        ((FrameLayout) a.findViewById(android.R.id.content)).addView(sp.panel);
        sp.open("wallpaper");
        run(100);

        // Open Drop so SettingsPanel installs its real Drop.Listener, then shut down the socket server cleanly.
        call(sp, "openDrop", new Class<?>[]{String.class}, (Object) null);
        Drop drop = field(sp, "drop");
        Assert.assertNotNull("Drop created by SettingsPanel", drop);
        Drop.Listener listener = field(drop, "listener");
        sp.shutDrop();

        // Both sourcesChanged and blackChanged -> only "sources" (which handles Pure Black too), NOT "photos" + "sources".
        applied.clear();
        listener.onScreensaverChanged(true, true);
        Assert.assertEquals("sources notified once", 1, count(applied, "sources"));
        Assert.assertEquals("photos skipped to prevent double backdrop.reload()", 0, count(applied, "photos"));

        // Only blackChanged -> "photos" fires once.
        applied.clear();
        listener.onScreensaverChanged(false, true);
        Assert.assertEquals("photos notified once when only Pure Black changes", 1, count(applied, "photos"));
        Assert.assertEquals("sources not notified when unchanged", 0, count(applied, "sources"));
    }

    // ---- MEDIUM #3: Drop validates sourcePreset against Gallery.presets(app) ---------------------

    @Test
    public void dropScreensaverPostValidatesPresetAgainstGalleryPresets() throws Exception {
        Gallery.applyPreset(c, "cinema");
        AtomicBoolean notifiedSources = new AtomicBoolean();
        Drop drop = new Drop(c, new Drop.Quiet() {
            @Override
            public void onScreensaverChanged(boolean sourcesChanged, boolean blackChanged) {
                notifiedSources.set(sourcesChanged);
            }
        });

        // Valid preset in Gallery.presets(c) is accepted.
        String okResp = postScreensaver(drop, "{\"sourcePreset\":\"earth_space\"}");
        run(100);
        Assert.assertTrue("200 OK response", okResp.contains("200 OK"));
        Assert.assertEquals("earth_space", Gallery.currentPreset(c));
        Assert.assertTrue("sourcesChanged reported for valid preset", notifiedSources.get());

        // Invalid/custom preset is rejected and leaves current preset intact.
        notifiedSources.set(false);
        postScreensaver(drop, "{\"sourcePreset\":\"custom\"}");
        run(100);
        Assert.assertEquals("earth_space", Gallery.currentPreset(c));
        Assert.assertFalse("sourcesChanged false for rejected preset", notifiedSources.get());

        // Movies preset acceptance matches Gallery.presets(c) (omitted on builds without TMDB key).
        notifiedSources.set(false);
        boolean tmdbAvailable = Gallery.presets(c).contains("movies");
        postScreensaver(drop, "{\"sourcePreset\":\"movies\"}");
        run(100);
        Assert.assertEquals("movies acceptance matches Gallery.presets(app)", tmdbAvailable, notifiedSources.get());
        Assert.assertEquals(tmdbAvailable ? "movies" : "earth_space", Gallery.currentPreset(c));
    }

    // ---- MEDIUM #4: Clearing TMDB key notifies "sources" ----------------------------------------

    @Test
    public void clearingTmdbKeyNotifiesSources() throws Exception {
        Picks.setKey(c, "user_custom_tmdb_key_12345");
        Assert.assertTrue("precondition: user TMDB key is set", Picks.tmdb(c));

        HomeActivity a = startHome();
        List<String> applied = new ArrayList<>();
        SettingsPanel sp = new SettingsPanel(a, recordingHost(field(a, "backdrop"), applied));
        ((FrameLayout) a.findViewById(android.R.id.content)).addView(sp.panel);
        sp.open("picks");
        run(100);
        applied.clear();

        call(sp, "setTmdbKey", new Class<?>[]{String.class}, "");
        Assert.assertEquals("user TMDB key cleared", "", Picks.key(c));
        Assert.assertEquals("clearing TMDB key notifies sources", 1, count(applied, "sources"));
        sp.close();
    }

    // ---- helpers --------------------------------------------------------------------------------

    private static SettingsPanel.Host recordingHost(Backdrop backdrop, List<String> applied) {
        return new SettingsPanel.Host() {
            @Override public Backdrop backdrop() { return backdrop; }
            @Override public List<AppRepo.App> apps() { return Collections.emptyList(); }
            @Override public void applied(String what) { applied.add(what); }
            @Override public void warnLightOff(Runnable turnOff) { turnOff.run(); }
            @Override public void open(Intent intent, View from) { }
            @Override public boolean type(String text) { return false; }
            @Override public void hud(int icon, String text) { }
            @Override public void whoIsWatching() { }
        };
    }

    private static int count(List<String> items, String target) {
        int n = 0;
        for (String s : items) if (target.equals(s)) n++;
        return n;
    }

    private static String postScreensaver(Drop drop, String jsonBody) throws Exception {
        byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Socket fakeSocket = new Socket() {
            @Override
            public OutputStream getOutputStream() {
                return out;
            }
        };
        Map<String, String> headers = new HashMap<>();
        headers.put("content-length", String.valueOf(bytes.length));
        call(drop, "handleScreensaverPost",
                new Class<?>[]{Socket.class, java.io.InputStream.class, Map.class},
                fakeSocket, new ByteArrayInputStream(bytes), headers);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}

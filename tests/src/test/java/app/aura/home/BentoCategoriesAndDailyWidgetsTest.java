package app.aura.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.robolectric.Shadows.shadowOf;

/** Verifies category-tab isolation on Bento Home and the three daily Bento widgets (All Apps, Date & Calendar, Audio & Vinyl). */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class BentoCategoriesAndDailyWidgetsTest {
    private Context c;
    private final List<ActivityController<HomeActivity>> controllers = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Prefs.of(c).edit().clear().putString(Prefs.LAYOUT, "aura").putBoolean(Prefs.GRID_PAGES, false).commit();
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
        Field cache = HomeActivity.class.getDeclaredField("cache");
        cache.setAccessible(true);
        cache.set(null, null);
    }

    @After
    public void tearDown() {
        for (ActivityController<HomeActivity> ac : controllers) {
            try { ac.pause().stop().destroy(); } catch (RuntimeException ignored) { }
        }
        controllers.clear();
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 50) ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    private HomeActivity launchAuraWithApps() throws Exception {
        ShadowPackageManager pm = shadowOf(c.getPackageManager());
        String[] pkgs = {
                "com.netflix.ninja", "com.google.android.youtube.tv", "com.disney.disneyplus",
                "com.spotify.tv.android", "com.example.tool1", "com.example.tool2", "com.example.tool3"
        };
        for (String p : pkgs) {
            ComponentName cn = new ComponentName(p, p + ".Main");
            pm.addActivityIfNotPresent(cn);
            IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
            f.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
            pm.addIntentFilterForActivity(cn, f);
        }
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        for (int i = 0; i < 40; i++) {
            run(50);
            Thread.sleep(5);
        }
        return a;
    }

    @Test
    public void cleanCategoryTabsKeepBentoHomeUntouched() throws Exception {
        SharedPreferences sp = Prefs.of(c);
        Prefs.setHomeTabs(c, "clean");
        Prefs.hideWidget(c, "sky", false);
        sp.edit()
                .putInt(Prefs.SKY_AT, 0)
                .putInt(HomeArrangement.DAILY_POS[0], 1) // widget:apps (1x1)
                .putInt(HomeArrangement.DAILY_POS[1], 2) // widget:date (1x1)
                .putInt(HomeArrangement.DAILY_POS[2], 3) // widget:audio (2x1)
                .putInt(Prefs.TILE_SPAN + "com.netflix.ninja", HomeGrid.LARGE)
                .commit();

        HomeActivity a = launchAuraWithApps();
        List<Cell> cells = field(a, "cells");

        // On Home (All apps tab), all 4 bento widgets + LARGE Netflix tile are active
        Assert.assertNotNull(field(a, "mixed"));
        boolean hasApps = false, hasDate = false, hasAudio = false, hasSky = false, hasLargeNetflix = false;
        for (Cell cell : cells) {
            if ("widget:apps".equals(cell.tag)) { hasApps = true; Assert.assertEquals(HomeGrid.SMALL, cell.span); }
            if ("widget:date".equals(cell.tag)) { hasDate = true; Assert.assertEquals(HomeGrid.SMALL, cell.span); }
            if ("widget:audio".equals(cell.tag)) { hasAudio = true; Assert.assertEquals(HomeGrid.WIDE, cell.span); }
            if ("widget:sky".equals(cell.tag)) hasSky = true;
            if ("com.netflix.ninja".equals(cell.tag)) hasLargeNetflix = cell.span == HomeGrid.LARGE;
        }
        Assert.assertTrue(hasApps && hasDate && hasAudio && hasSky && hasLargeNetflix);

        // Switch to Movies & TV category tab: Clean mode keeps it pure uniform SMALL apps with zero widgets!
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        run(500);
        Assert.assertNull("clean category tab stays uniform SMALL", field(a, "mixed"));
        for (Cell cell : cells) {
            Assert.assertEquals("no widget leaked into clean category tab: " + cell.tag, -1, HomeArrangement.widget(cell.tag));
            Assert.assertEquals(HomeGrid.SMALL, cell.span);
        }

        // Switch back to All apps (Home): full Bento layout + widgets return untouched
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 0);
        run(500);
        Assert.assertNotNull(field(a, "mixed"));
        int widgetCount = 0;
        for (Cell cell : cells) if (HomeArrangement.widget(cell.tag) >= 0) widgetCount++;
        Assert.assertEquals(4, widgetCount);
    }

    /** Widgets moved among the apps stay behind on a clean tab: they came back above it and pushed the apps down. */
    @Test
    public void cleanTabDoesNotBringMovedWidgetsBackAboveTheApps() throws Exception {
        Prefs.setHomeTabs(c, "clean");
        SharedPreferences.Editor e = Prefs.of(c).edit();
        for (int i = 0; i < HomeArrangement.POSITION.length; i++) e.putInt(HomeArrangement.POSITION[i], i);
        e.commit();
        HomeActivity a = launchAuraWithApps();
        List<Object> header = field(a, "widgets");
        Assert.assertTrue(header.isEmpty());
        Object top = call(a, "gridY", new Class<?>[]{});

        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        run(500);
        Assert.assertTrue("a moved widget came back above the clean tab", header.isEmpty());
        Assert.assertEquals("the apps moved down", top, call(a, "gridY", new Class<?>[]{}));

        call(a, "pickHomeTab", new Class<?>[]{int.class}, 0);
        run(500);
        Assert.assertTrue(header.isEmpty());
        Assert.assertEquals(top, call(a, "gridY", new Class<?>[]{}));
    }

    @Test
    public void dailyWidgetsNeverLeakIntoClassicCategoryTabs() throws Exception {
        SharedPreferences sp = Prefs.of(c);
        Prefs.setHomeTabs(c, "tabs");
        sp.edit()
                .putInt(HomeArrangement.DAILY_POS[0], 0)
                .putInt(HomeArrangement.DAILY_POS[1], 1)
                .putInt(HomeArrangement.DAILY_POS[2], 2)
                .commit();

        HomeActivity a = launchAuraWithApps();
        List<Cell> cells = field(a, "cells");
        int onHome = 0;
        for (Cell cell : cells) if (HomeArrangement.isDaily(HomeArrangement.widget(cell.tag))) onHome++;
        Assert.assertEquals(3, onHome);

        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        run(500);
        for (Cell cell : cells) {
            Assert.assertFalse("daily widget must never crowd a category tab: " + cell.tag,
                    HomeArrangement.isDaily(HomeArrangement.widget(cell.tag)));
        }
    }

    @Test
    public void offCategoryTabsHidesBarLiftsGridAndKeepsAllAppsTabs() throws Exception {
        Prefs.setHomeTabs(c, "tabs");
        HomeActivity a = launchAuraWithApps();
        int yWithTabs = (Integer) call(a, "gridY", new Class<?>[]{});
        Assert.assertEquals(View.VISIBLE, ((View) field(a, "homeTabs")).getVisibility());

        Prefs.setHomeTabs(c, "off");
        call(a, "applySetting", new Class<?>[]{String.class}, "home_tabs");
        run(300);
        Assert.assertEquals(View.GONE, ((View) field(a, "homeTabs")).getVisibility());
        Assert.assertNull(field(a, "homeTab"));
        int yWithoutTabs = (Integer) call(a, "gridY", new Class<?>[]{});
        Assert.assertEquals("pure Bento mode lifts the grid to where the tabs were", yWithTabs - 38, yWithoutTabs);

        @SuppressWarnings("unchecked")
        List<AllApps.Tab> drawerTabs = (List<AllApps.Tab>) call(a, "allAppsTabs", new Class<?>[]{});
        Assert.assertTrue("categories stay intact in AllApps drawer", drawerTabs.size() >= 2);
    }

    @Test
    public void dailyWidgetSpanRulesAndPersistence() {
        SharedPreferences sp = Prefs.of(c);
        Assert.assertEquals(HomeGrid.SMALL, HomeArrangement.spanOf(sp, HomeArrangement.DAILY_APPS));
        Assert.assertEquals(HomeGrid.SMALL, HomeArrangement.spanOf(sp, HomeArrangement.DAILY_DATE));
        Assert.assertEquals(HomeGrid.WIDE, HomeArrangement.spanOf(sp, HomeArrangement.DAILY_AUDIO));

        // Audio defaults to WIDE, explicitly resizing to SMALL must stick
        sp.edit().putInt(Prefs.TILE_SPAN + "widget:audio", HomeGrid.SMALL).commit();
        Assert.assertEquals(HomeGrid.SMALL, HomeArrangement.spanOf(sp, HomeArrangement.DAILY_AUDIO));
        sp.edit().putInt(Prefs.TILE_SPAN + "widget:audio", HomeGrid.LARGE).commit();
        Assert.assertEquals(HomeGrid.LARGE, HomeArrangement.spanOf(sp, HomeArrangement.DAILY_AUDIO));

        // Apps & Date clamp LARGE back to WIDE
        sp.edit().putInt(Prefs.TILE_SPAN + "widget:apps", HomeGrid.LARGE).commit();
        Assert.assertEquals(HomeGrid.WIDE, HomeArrangement.spanOf(sp, HomeArrangement.DAILY_APPS));
        sp.edit().putInt(Prefs.TILE_SPAN + "widget:date", HomeGrid.WIDE).commit();
        Assert.assertEquals(HomeGrid.WIDE, HomeArrangement.spanOf(sp, HomeArrangement.DAILY_DATE));
    }

    @Test
    public void dailyTilePaintersRenderAllSizesWithoutCrash() {
        DailyTiles.AppsTile appsSmall = new DailyTiles.AppsTile("APP LIBRARY", "All apps", "18 apps · 4 categories",
                18, HomeGrid.SMALL, new int[]{0xFFE50914, 0xFF1E88E5, 0xFF1DB954, 0xFFF2A63B}, new String[]{"N", "Y", "S", "P"});
        DailyTiles.AppsTile appsWide = new DailyTiles.AppsTile("APP LIBRARY", "All apps", "18 apps · 4 categories",
                18, HomeGrid.WIDE, new int[]{0xFFE50914, 0xFF1E88E5, 0xFF1DB954, 0xFFF2A63B}, new String[]{"N", "Y", "S", "P"});
        DailyTiles.DateTile dateSmall = DailyTiles.DateTile.now(c, HomeGrid.SMALL);
        DailyTiles.DateTile dateWide = DailyTiles.DateTile.now(c, HomeGrid.WIDE);
        Bitmap cover = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        cover.eraseColor(0xFF8E24AA);
        DailyTiles.AudioTile playingSmall = new DailyTiles.AudioTile("NOW PLAYING", "Midnight City", "M83",
                true, true, 0xFF8E24AA, 0.42f, -1, HomeGrid.SMALL, cover);
        DailyTiles.AudioTile playingWide = new DailyTiles.AudioTile("NOW PLAYING", "Midnight City", "M83",
                true, true, 0xFF8E24AA, 0.42f, -1, HomeGrid.WIDE, cover);
        DailyTiles.AudioTile playingLarge = new DailyTiles.AudioTile("NOW PLAYING", "Midnight City", "M83",
                true, true, 0xFF8E24AA, 0.42f, -1, HomeGrid.LARGE, cover);
        DailyTiles.AudioTile btIdle = new DailyTiles.AudioTile("BLUETOOTH", "Sony XM5", "82% battery",
                false, false, 0xFF4C8DFF, 0f, 82, HomeGrid.SMALL, null);

        Assert.assertTrue(appsSmall.sameAs(appsSmall));
        Assert.assertFalse(appsSmall.sameAs(appsWide));
        Assert.assertTrue(dateSmall.sameAs(DailyTiles.DateTile.now(c, HomeGrid.SMALL)));
        Assert.assertFalse(dateSmall.sameAs(dateWide));
        Assert.assertTrue(playingSmall.sameAs(playingSmall));
        Assert.assertFalse(playingSmall.sameAs(playingWide));
        Assert.assertFalse(playingWide.sameAs(playingLarge));
        Assert.assertFalse(playingSmall.sameAs(btIdle));

        int[][] sizes = {{296, 168}, {630, 168}, {630, 412}}; // 1x1, 2x1, 2x2 at xhdpi
        Tiles.Painter[] painters = {appsSmall, appsWide, dateSmall, dateWide, playingSmall, playingWide, playingLarge, btIdle};
        for (int i = 0; i < sizes.length; i++) {
            int[] sz = sizes[i];
            Bitmap b = Bitmap.createBitmap(sz[0], sz[1], Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            for (Tiles.Painter p : painters) p.paint(cv, sz[0], sz[1]);
        }
    }
}

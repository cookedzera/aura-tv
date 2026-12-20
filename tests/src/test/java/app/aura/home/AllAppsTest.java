package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.robolectric.Shadows.shadowOf;

/**
 * All Apps, the tvOS style's screen past home's last row: a fresh Down there opens it (a held one
 * doesn't, nor does the Aura style); its tabs are every app first, then each category with
 * something in it; the tiles' arrows stay inside it and lead up to their own tab; Back puts home
 * back as it was.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AllAppsTest {
    private Context c;
    private final List<org.robolectric.android.controller.ActivityController<HomeActivity>> controllers = new ArrayList<>();

    @org.junit.After
    public void tearDown() {
        for (org.robolectric.android.controller.ActivityController<HomeActivity> ac : controllers) {
            HomeTestSupport.destroyQuietly(ac);
        }
        controllers.clear();
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static void set(Object o, String name, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    private void install(String pkg, String label, int category) {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = pkg;
        ai.name = label;
        ai.nonLocalizedLabel = label;
        ai.category = category;
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        pi.applicationInfo = ai;
        shadowOf(c.getPackageManager()).installPackage(pi);
    }

    private static AppRepo.App app(String pkg, String label) {
        AppRepo.App x = new AppRepo.App();
        x.pkg = pkg;
        x.label = label;
        x.icon = new ColorDrawable(0xFF335577);
        x.color = 0xFF335577;
        return x;
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        // the profile's settings first: on this TV they share a file with the device's, and clearing
        // them after would take LOW away again (each test runs on LOW, as a 1 GB TV does, unless it says)
        // these are about the apps' own tiles: Watch's tile, there by default, is switched off
        Prefs.of(c).edit().clear().putString(Prefs.LAYOUT, "tvos").putBoolean(Prefs.WATCH, false).commit();
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
        HomeTestSupport.resetHomeCache();
    }

    /** Home with {@code video} video apps and {@code tools} apps that say nothing of what they are. */
    private HomeActivity home(int video, int tools) throws Exception {
        List<AppRepo.App> fake = new ArrayList<>();
        for (int i = 0; i < video; i++) {
            install("com.example.video" + i, "Video " + i, ApplicationInfo.CATEGORY_VIDEO);
            fake.add(app("com.example.video" + i, "Video " + i));
        }
        for (int i = 0; i < tools; i++) {
            install("com.example.tool" + i, "Tool " + i, ApplicationInfo.CATEGORY_UNDEFINED);
            fake.add(app("com.example.tool" + i, "Tool " + i));
        }
        org.robolectric.android.controller.ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class,
                // as Android opens it: a second copy asked for by name is sent back to the one there is
                new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        HomeTestSupport.awaitAppsRead(a);
        List<AppRepo.App> apps = field(a, "apps");
        apps.clear();
        apps.addAll(fake);
        call(a, "populate", new Class<?>[]{});
        run(500);
        return a;
    }

    /** Focus on home's last tile, then Down. */
    private static void downFromLastRow(HomeActivity a) throws Exception {
        List<?> cells = field(a, "cells");
        call(a, "focusGrid", new Class<?>[]{int.class}, cells.size() - 1);
        run(100);
        set(a, "held", false);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN));
    }

    private static boolean hasText(ViewGroup g, String text) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View v = g.getChildAt(i);
            if (v instanceof TextView && text.contentEquals(((TextView) v).getText())) return true;
            if (v instanceof ViewGroup && hasText((ViewGroup) v, text)) return true;
        }
        return false;
    }

    private static List<String> ids(AllApps all) throws Exception {
        List<AllApps.Tab> tabs = field(all, "tabs");
        List<String> out = new ArrayList<>();
        for (AllApps.Tab t : tabs) out.add(t.id);
        return out;
    }

    @Test
    public void downPastTheLastRowOpensAllAppsWithEveryAppFirst() throws Exception {
        HomeActivity a = home(2, 3);
        AllApps all = field(a, "allApps");
        Assert.assertFalse(all.isOpen());
        downFromLastRow(a);
        run(400);
        Assert.assertTrue("Down past the last row opens All Apps in the tvOS style", all.isOpen());
        Assert.assertEquals(View.VISIBLE, all.getVisibility());
        List<AllApps.Tab> tabs = field(all, "tabs");
        // every app first, then the categories with something in them: no Favorites, Music, Games or News here
        Assert.assertEquals(Categories.ALL, tabs.get(0).id);
        Assert.assertEquals(5, tabs.get(0).apps.size());
        Assert.assertEquals(Arrays.asList(Categories.ALL, "video"), ids(all));
        Assert.assertEquals(2, tabs.get(1).apps.size());
        Assert.assertEquals("opens on every app", 0, all.current);
        // home is out of reach of the arrows while it's open
        View home = field(a, "home");
        Assert.assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, ((ViewGroup) home).getDescendantFocusability());
    }

    @Test
    public void aHeldDownStopsAtTheLastRow() throws Exception {
        HomeActivity a = home(2, 3);
        set(a, "held", true);
        call(a, "downPastEnd", new Class<?>[]{});
        run(300);
        Assert.assertFalse("a held Down never carries into All Apps", ((AllApps) field(a, "allApps")).isOpen());
    }

    @Test
    public void theAuraStyleKeepsItsBounce() throws Exception {
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "aura").commit();
        HomeActivity a = home(2, 3);
        downFromLastRow(a);
        run(300);
        Assert.assertFalse(((AllApps) field(a, "allApps")).isOpen());
    }

    @Test
    public void hiddenAppsStayOutOfIt() throws Exception {
        Prefs.hide(c, "com.example.tool0", true);
        HomeActivity a = home(2, 3);
        call(a, "openAllApps", new Class<?>[]{});
        run(300);
        List<AllApps.Tab> tabs = field((AllApps) field(a, "allApps"), "tabs");
        for (AllApps.Tab t : tabs) for (AppRepo.App x : t.apps) Assert.assertNotEquals("com.example.tool0", x.pkg);
        Assert.assertEquals(4, tabs.get(0).apps.size());
    }

    @Test
    public void hidingTheLastAppLeavesHomeNavigable() throws Exception {
        HomeActivity a = home(0, 1);
        AllApps all = field(a, "allApps");
        call(a, "openAllApps", new Class<?>[]{});
        run(400);
        Assert.assertTrue(all.isOpen());
        Prefs.hide(c, "com.example.tool0", true);
        call(a, "refreshOverlays", new Class<?>[]{});
        run(400);
        Assert.assertFalse(all.isOpen());
        call(a, "openAllApps", new Class<?>[]{});
        Assert.assertFalse(all.isOpen());
        ViewGroup home = field(a, "home");
        Assert.assertNotEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, home.getDescendantFocusability());
    }

    @Test
    public void tilesLeadUpToTheirTabAndStayInsideTheGrid() throws Exception {
        HomeActivity a = home(2, 10);
        call(a, "openAllApps", new Class<?>[]{});
        run(400);
        AllApps all = field(a, "allApps");
        List<TextView> tabViews = tabViews(all);
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        Assert.assertEquals(12, cards.length);
        // the top row leads up to its tab, the rows below to the tile above
        for (int i = 0; i < AllApps.COLS; i++) Assert.assertEquals(tabViews.get(0).getId(), cards[i].getNextFocusUpId());
        Assert.assertEquals(cards[0].getId(), cards[AllApps.COLS].getNextFocusUpId());
        // the edges hold: no arrow leaves the grid for home beneath
        Assert.assertEquals(cards[0].getId(), cards[0].getNextFocusLeftId());
        Assert.assertEquals(cards[AllApps.COLS - 1].getId(), cards[AllApps.COLS - 1].getNextFocusRightId());
        Assert.assertEquals(cards[11].getId(), cards[11].getNextFocusDownId());
        Assert.assertEquals(tabViews.get(0).getId(), tabViews.get(0).getNextFocusLeftId());
    }

    @Test
    public void anotherTabShowsItsOwnApps() throws Exception {
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(400);
        AllApps all = field(a, "allApps");
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 1, true);
        run(300);
        Assert.assertEquals(1, all.current);
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get("video"), "cards");
        Assert.assertEquals(2, cards.length);
        FrameLayout viewport = field(all, "viewport");
        Assert.assertSame(field(grids.get("video"), "view"), viewport.getChildAt(0));
        run(100);
        // a short tab starts at the same left edge as All apps: nothing jumps sideways between tabs
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 0, false);
        run(100);
        Card[] every = field(grids.get(Categories.ALL), "cards");
        int[] x0 = new int[2];
        every[0].getLocationInWindow(x0);
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 1, false);
        run(100);
        int[] x1 = new int[2];
        // the Movies & TV grid as it is now
        ((Card[]) field(grids.get("video"), "cards"))[0].getLocationInWindow(x1);
        Assert.assertEquals(x0[0], x1[0]);
    }

    @Test
    public void backPutsHomeBackAsItWas() throws Exception {
        HomeActivity a = home(2, 3);
        downFromLastRow(a);
        run(400);
        AllApps all = field(a, "allApps");
        Assert.assertTrue(all.isOpen());
        int before = field(a, "gridAt");
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
        run(600);
        Assert.assertFalse(all.isOpen());
        Assert.assertEquals(View.GONE, all.getVisibility());
        View home = field(a, "home");
        Assert.assertEquals(View.VISIBLE, home.getVisibility());
        Assert.assertEquals(1f, home.getAlpha(), 0.01f);
        Assert.assertEquals(0f, home.getTranslationY(), 0.01f);
        Assert.assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, ((ViewGroup) home).getDescendantFocusability());
        Assert.assertEquals("back on the tile it left from", before, (int) (Integer) field(a, "gridAt"));
    }

    @Test
    public void homeOnlySinksUnderAllAppsOnHigh() throws Exception {
        Prefs.device(c).edit().putString("set_light", "off").commit();
        HomeActivity a = home(2, 3);
        Assert.assertFalse("HIGH for this test", Perf.light(a));
        call(a, "openAllApps", new Class<?>[]{});
        run(200);
        View home = field(a, "home");
        // only its position moves: no layer of the whole home, nothing fading or scaling it
        Assert.assertTrue("it sinks", home.getTranslationY() > 0f);
        Assert.assertEquals(View.LAYER_TYPE_NONE, home.getLayerType());
        Assert.assertEquals(1f, home.getScaleX(), 0.001f);
        Assert.assertEquals(1f, home.getAlpha(), 0.001f);
        run(400);
        call(a, "closeAllApps", new Class<?>[]{});
        Assert.assertEquals(View.VISIBLE, home.getVisibility());
    }

    @Test
    public void reopeningKeepsEachTabsTilesWhileTheAppsAreTheSame() throws Exception {
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        Map<String, Object> grids = field(all, "grids");
        Object first = grids.get(Categories.ALL);
        call(a, "closeAllApps", new Class<?>[]{});
        run(600);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        Map<String, Object> again = field(all, "grids");
        Assert.assertSame("the same tiles, nothing built or painted again", first, again.get(Categories.ALL));
        // their tabs too: the top row still leads up to a tab that's on screen
        Card[] cards = field(first, "cards");
        List<TextView> tabViews = tabViews(all);
        Assert.assertEquals(tabViews.get(0).getId(), cards[0].getNextFocusUpId());
        Assert.assertSame(tabViews.get(0).getParent(), field(all, "tabRow"));
    }

    @Test
    public void auroraKeepsItsArtworkDuringRapidFocusChanges() throws Exception {
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "aurora").commit();
        HomeActivity a = home(2, 3);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        Map<String, Object> grids = field((AllApps) field(a, "allApps"), "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        android.graphics.Bitmap[] before = new android.graphics.Bitmap[cards.length];
        int[] generations = new int[cards.length];
        for (int i = 0; i < cards.length; i++) {
            for (int wait = 0; wait < 40 && cards[i].art() == null; wait++) {
                Thread.sleep(25);
                run(32);
            }
            Assert.assertTrue(cards[i].deferred);
            before[i] = cards[i].art();
            Assert.assertNotNull(before[i]);
            Assert.assertEquals(android.graphics.Bitmap.Config.RGB_565, before[i].getConfig());
            generations[i] = before[i].getGenerationId();
        }
        // Robolectric starts in touch mode. Enter remote focus before cycling the visible row.
        Assert.assertTrue(cards[cards.length - 1].requestFocusFromTouch());
        for (int i = 0; i < 40; i++) {
            Assert.assertTrue(cards[i % cards.length].requestFocus());
            run(50);
        }
        run(500);
        for (int i = 0; i < cards.length; i++) {
            Assert.assertSame(before[i], cards[i].art());
            Assert.assertEquals(generations[i], before[i].getGenerationId());
        }
    }

    @Test
    public void tilesArePaintedBehindTheScreen() throws Exception {
        HomeActivity a = home(2, 3);
        call(a, "openAllApps", new Class<?>[]{});
        Map<String, Object> grids = field((AllApps) field(a, "allApps"), "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        // nothing painted on the main thread as it opens: each picture lands from the painter
        Assert.assertTrue(cards[0].deferred);
        for (int i = 0; i < 40 && cards[cards.length - 1].art() == null; i++) {
            Thread.sleep(25);
            run(32);
        }
        for (Card k : cards) Assert.assertNotNull("every tile gets its picture", k.art());
    }

    @Test
    public void theGridSitsOnScreenUnderCentredTabs() throws Exception {
        HomeActivity a = home(2, 10);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        FrameLayout scroll = field(all, "viewport");
        View bar = field(all, "tabRow");
        int h = all.getHeight(), w = all.getWidth();
        Assert.assertTrue("laid out", h > 0 && w > 0);
        // the bar is the tabs' height, not the screen's: the grid sits right under it, on screen
        Assert.assertTrue("tab bar " + bar.getHeight() + " px tall", bar.getHeight() < h / 6);
        Assert.assertTrue("grid starts at " + scroll.getTop() + " of " + h, scroll.getTop() < h / 4);
        Assert.assertTrue("grid has room", scroll.getHeight() > h / 2);
        // the tabs are centred across the screen, not against its left edge
        int mid = bar.getLeft() + bar.getWidth() / 2;
        Assert.assertEquals(w / 2f, mid, w * 0.02f);
        // the pill lies under the first tab, the tab on show, even with the focus down in the apps
        Spring.Mover l = field(bar, "left"), r = field(bar, "right");
        View tab0 = ((ViewGroup) bar).getChildAt(0);
        Assert.assertEquals(tab0.getLeft(), l.value(), 1f);
        Assert.assertEquals(tab0.getRight(), r.value(), 1f);
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        int[] at = new int[2];
        cards[0].getLocationInWindow(at);
        Assert.assertTrue("first app on screen at y=" + at[1], at[1] > 0 && at[1] < h / 2);
    }

    @Test
    public void theGridGlidesToKeepTheRowInFocusInView() throws Exception {
        HomeActivity a = home(2, 28);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        // six rows of five: down to the fourth row, the grid glides up and the row stays in the window
        call(all, "requestChildFocus", new Class<?>[]{View.class, View.class}, cards[15], cards[15]);
        run(900);
        float scrolled = ((Spring.Glide) field(all, "glide")).value();
        Assert.assertTrue("glided up by " + scrolled, scrolled > 0f);
        // nothing in the window clips the grid to its own bounds (a tile in focus at its edge was cut
        // there); the column around the window clips it, at the window's edges
        FrameLayout vp = field(all, "viewport");
        Assert.assertFalse(vp.getClipChildren());
        Assert.assertTrue(((ViewGroup) vp.getParent()).getClipChildren());
        View grid0 = (View) ((View) cards[0].getParent()).getParent().getParent();
        Assert.assertFalse(((ViewGroup) grid0).getClipChildren());
        Assert.assertFalse(((ViewGroup) cards[0].getParent().getParent()).getClipChildren());
        FrameLayout viewport = field(all, "viewport");
        int[] v = new int[2], c4 = new int[2];
        viewport.getLocationInWindow(v);
        cards[15].getLocationInWindow(c4);
        Assert.assertTrue("the fourth row inside the window", c4[1] >= v[1] && c4[1] + cards[15].getHeight() <= v[1] + viewport.getHeight());
        // the last row: second from the top like every row, whole inside the window (not cut at the grid's
        // first height), and nothing of the rows above it showing but the one right above
        Card last = cards[cards.length - 1];
        call(all, "requestChildFocus", new Class<?>[]{View.class, View.class}, last, last);
        run(900);
        int[] cl = new int[2];
        last.getLocationInWindow(cl);
        Assert.assertTrue("the last row's tiles end at " + (cl[1] + last.getHeight()) + ", the window at " + (v[1] + viewport.getHeight()),
                cl[1] + last.getHeight() <= v[1] + viewport.getHeight());
        int[] above = new int[2];
        cards[cards.length - 1 - AllApps.COLS * 2].getLocationInWindow(above);
        Assert.assertTrue("two rows up is out of the window", above[1] + cards[0].getHeight() <= v[1]);
        View grid = (View) ((View) last.getParent()).getParent().getParent();
        Assert.assertTrue("the grid laid out at its whole height", grid.getHeight() > viewport.getHeight());
        // back to the first row: the grid glides back to its top
        call(all, "requestChildFocus", new Class<?>[]{View.class, View.class}, cards[0], cards[0]);
        run(900);
        Assert.assertEquals(0f, ((Spring.Glide) field(all, "glide")).value(), 0.5f);
    }

    @Test
    public void aTabSwitchSlidesTheAppsOutThenTheNextIn() throws Exception {
        Prefs.device(c).edit().putString("set_light", "off").commit();
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        Map<String, Object> grids = field(all, "grids");
        Object every = grids.get(Categories.ALL);
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 1, true);
        FrameLayout viewport = field(all, "viewport");
        // the apps on show stay while they slide out; the next tab's come in after
        Assert.assertSame(field(every, "view"), viewport.getChildAt(0));
        run(AllApps.OUT_MS + 40);
        Assert.assertSame(field(grids.get("video"), "view"), viewport.getChildAt(0));
        run(AllApps.IN_MS + 100);
        Assert.assertEquals(1f, viewport.getAlpha(), 0.01f);
        Assert.assertEquals(0f, viewport.getTranslationX(), 0.5f);
    }

    @Test
    public void downOnATabMidSlideLandsOnItsApps() throws Exception {
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 1, true);
        // Down before the slide-out ends: the next tab's apps are put in place at once, focus on them
        call(all, "focusApps", new Class<?>[]{});
        Map<String, Object> grids = field(all, "grids");
        FrameLayout viewport = field(all, "viewport");
        Assert.assertSame(field(grids.get("video"), "view"), viewport.getChildAt(0));
        Assert.assertNull(field(all, "incoming"));
    }

    @Test
    public void highLightsTheGlassInTheColourOfTheAppInFocus() throws Exception {
        Prefs.device(c).edit().putString("set_light", "off").commit();
        HomeActivity a = home(2, 6);
        Assert.assertFalse("HIGH for this test", Perf.light(a));
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        call(all, "requestChildFocus", new Class<?>[]{View.class, View.class}, cards[1], cards[1]);
        run(800);
        View glow = field(all, "glow");
        Assert.assertNotNull("HIGH has the light once an app has the focus", glow);
        // centred on the second tile, as laid out (the light is a view its own size, moved by its translation)
        int[] g = new int[2], t = new int[2];
        glow.getLocationInWindow(g);
        cards[1].getLocationInWindow(t);
        Assert.assertEquals(t[0] + cards[1].getWidth() / 2f, g[0] + glow.getWidth() / 2f, 3f);
        Assert.assertEquals(((AppRepo.App) cards[1].getTag()).color, (int) (Integer) field(glow, "color"));
        Assert.assertTrue("it shows", glow.getAlpha() > 0.9f);
        // closing: the light goes with the screen
        call(a, "closeAllApps", new Class<?>[]{});
        run(600);
        Assert.assertEquals(0f, glow.getAlpha(), 0.01f);
    }

    @Test
    public void lowHasNoLightBehindTheApps() throws Exception {
        HomeActivity a = home(2, 3);
        Assert.assertNull(field((AllApps) field(a, "allApps"), "glow"));
    }

    @Test
    public void appsWithoutABannerAreGivenOneWithTheirName() throws Exception {
        AppRepo.App x = app("com.example.plain", "Plain App");
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(296, 168, android.graphics.Bitmap.Config.ARGB_8888);
        Tiles.tvos(x).paint(new android.graphics.Canvas(b), 296, 168);
        // a deep pane in the app's colour, not its vivid colour: darker than the colour itself
        int px = b.getPixel(280, 150);
        Assert.assertTrue("deep ground", android.graphics.Color.red(px) + android.graphics.Color.green(px) + android.graphics.Color.blue(px)
                < android.graphics.Color.red(0xFF335577) + android.graphics.Color.green(0xFF335577) + android.graphics.Color.blue(0xFF335577));
        // the name set to the right of the icon: white pixels there
        boolean text = false;
        for (int xx = 150; xx < 280 && !text; xx++) for (int yy = 60; yy < 110 && !text; yy++) text = b.getPixel(xx, yy) == 0xFFFFFFFF
                || android.graphics.Color.red(b.getPixel(xx, yy)) > 230 && android.graphics.Color.blue(b.getPixel(xx, yy)) > 230;
        Assert.assertTrue("its name beside the icon", text);
    }

    @Test
    public void lowSwapsTabsAtOnceAndSlidesThemInByPositionOnly() throws Exception {
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 1, true);
        Map<String, Object> grids = field(all, "grids");
        FrameLayout viewport = field(all, "viewport");
        // no slide-out on LOW: the next tab's apps are there at once, sliding the last bit of the way
        Assert.assertSame(field(grids.get("video"), "view"), viewport.getChildAt(0));
        Assert.assertEquals("no fade (no layer the size of the window)", 1f, viewport.getAlpha(), 0.001f);
        Assert.assertTrue(viewport.getTranslationX() > 0f);
        run(AllApps.IN_MS + 100);
        Assert.assertEquals(0f, viewport.getTranslationX(), 0.5f);
    }

    @Test
    public void thePhotographRestsWhileAllAppsCoversIt() throws Exception {
        HomeActivity a = home(2, 3);
        Backdrop backdrop = field(a, "backdrop");
        Assert.assertTrue("drifting on home", (boolean) (Boolean) field(backdrop, "running"));
        call(a, "openAllApps", new Class<?>[]{});
        run(500);
        Assert.assertFalse("at rest under the glass", (boolean) (Boolean) field(backdrop, "running"));
        call(a, "closeAllApps", new Class<?>[]{});
        Assert.assertTrue("back as All Apps goes", (boolean) (Boolean) field(backdrop, "running"));
    }

    @Test
    public void badgeGroundsAreRichNotMuddy() {
        float[] hsv = new float[3];
        // an olive Android placeholder green: calmed toward graphite, not a muddy olive
        android.graphics.Color.colorToHSV(Tiles.ground(0xFF8BC34A)[0], hsv);
        Assert.assertTrue("olive calmed: saturation " + hsv[1], hsv[1] < 0.35f);
        // a grey icon: clean graphite
        Assert.assertEquals(0xFF3C4048, Tiles.ground(0xFF9E9E9E)[0]);
        // a blue icon: a rich blue, light at the top to deep at the foot
        int[] blue = Tiles.ground(0xFF2196F3);
        android.graphics.Color.colorToHSV(blue[0], hsv);
        Assert.assertTrue(hsv[1] >= 0.42f && hsv[0] > 190f && hsv[0] < 220f);
        float top = hsv[2];
        android.graphics.Color.colorToHSV(blue[1], hsv);
        Assert.assertTrue("deeper at the foot", hsv[2] < top);
    }

    @Test
    public void holdingOkOnAnAppOpensItsMenuOverAllApps() throws Exception {
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        cards[2].onLongClick.run();
        run(300);
        AppMenu menu = field(a, "menu");
        Assert.assertTrue("the app's menu", menu.isOpen());
        Assert.assertTrue("All Apps stays under it", all.isOpen());
        // Back closes the menu only: All Apps stays, home stays out of reach
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
        run(300);
        Assert.assertFalse(menu.isOpen());
        Assert.assertTrue(all.isOpen());
        View home = field(a, "home");
        Assert.assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, ((ViewGroup) home).getDescendantFocusability());
    }

    @Test
    public void hidingAnAppFromItsMenuTakesItOutOfAllApps() throws Exception {
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        AllApps all = field(a, "allApps");
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        String pkg = ((AppRepo.App) cards[3].getTag()).pkg;
        call(a, "allAppsMenu", new Class<?>[]{AppRepo.App.class, Card.class}, cards[3].getTag(), cards[3]);
        Runnable hide = menuRow(a, c.getString(R.string.hide_from_home));
        Assert.assertNotNull("Hide from home is offered", hide);
        hide.run();
        run(600);
        Assert.assertTrue(all.isOpen());
        List<AllApps.Tab> tabs = field(all, "tabs");
        for (AppRepo.App x : tabs.get(0).apps) Assert.assertNotEquals(pkg, x.pkg);
    }

    private static Runnable menuRow(HomeActivity a, String label) throws Exception {
        AppMenu menu = field(a, "menu");
        ViewGroup list = field(menu, "list");
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (row instanceof Pad && hasText((ViewGroup) row, label)) return ((Pad) row).onClick;
        }
        return null;
    }

    private static AllApps openedAllApps(HomeActivity a) throws Exception {
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        return field(a, "allApps");
    }

    private static TextView tabFor(AllApps all, String id) throws Exception {
        List<AllApps.Tab> tabs = field(all, "tabs");
        List<TextView> views = tabViews(all);
        for (int i = 0; i < tabs.size(); i++) if (tabs.get(i).id.equals(id)) return views.get(i);
        return null;
    }

    /** All Apps' tab views, in order. */
    private static List<TextView> tabViews(AllApps all) throws Exception {
        TabStrip strip = field(all, "tabRow");
        List<TextView> out = new ArrayList<>();
        for (int i = 0; i < strip.size(); i++) out.add(strip.tab(i));
        return out;
    }

    /** Where one edge of the tab pill is now. */
    private static float edge(TabStrip tabs, String name) throws Exception {
        return ((Spring.Mover) field(tabs, name)).value();
    }

    private static List<String> catIds() {
        List<String> out = new ArrayList<>();
        for (Categories.Cat k : Categories.all(RuntimeEnvironment.getApplication())) out.add(k.id);
        return out;
    }

    @Test
    public void homeIsTwoRowsWithNoCategoriesAndAllAppsHoldsTheRest() throws Exception {
        HomeActivity a = home(6, 14);
        List<?> cells = field(a, "cells");
        int cols = field(a, "COLS");
        Assert.assertEquals("the dock and one row under it", 2 * cols, cells.size());
        Assert.assertTrue("no category rows on home", ((List<?>) field(a, "rowInfo")).isEmpty());
        // Down from the second row: All Apps, with every app
        set(a, "held", false);
        call(a, "focusGrid", new Class<?>[]{int.class}, cols + 1);
        run(100);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN));
        run(500);
        AllApps all = field(a, "allApps");
        Assert.assertTrue("Down past the second row opens All Apps", all.isOpen());
        List<AllApps.Tab> tabs = field(all, "tabs");
        Assert.assertEquals(20, tabs.get(0).apps.size());
        Assert.assertTrue("the categories are its tabs", ids(all).contains("video"));
    }

    @Test
    public void auroraAppliesToBothLayoutsAndRestoresLiveGlass() throws Exception {
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "aura").putString(Prefs.TILE_STYLE, "aurora").commit();
        HomeActivity a = home(5, 7);
        Widget[] widgets = field(a, "allWidgets");
        for (Widget widget : widgets) Assert.assertFalse(widget.followsWallpaper());
        List<Cell> cells = field(a, "cells");
        Assert.assertTrue(cells.get(0).card.opaque);
        Assert.assertNull(cells.get(0).card.glass);
        Widget sky = widgets[0];
        android.graphics.Paint background = field(sky, "aurora");
        Assert.assertNotNull(background);
        android.graphics.Shader shader = background.getShader();
        call(a, "populate", new Class<?>[]{});
        Assert.assertSame(shader, background.getShader());
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "glass").commit();
        call(a, "populate", new Class<?>[]{});
        for (Widget widget : widgets) Assert.assertTrue(widget.followsWallpaper());
        Assert.assertNull(field(sky, "aurora"));
        Assert.assertNotNull(cells.get(0).card.glass);
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").putString(Prefs.TILE_STYLE, "aurora").commit();
        HomeActivity dock = home(5, 7);
        for (Widget widget : (Widget[]) field(dock, "allWidgets")) Assert.assertFalse(widget.followsWallpaper());
    }

    @Test
    public void theAuraStyleGridKeepsEveryApp() throws Exception {
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "aura").commit();
        HomeActivity a = home(6, 14);
        Assert.assertEquals(20, ((List<?>) field(a, "cells")).size());
        Assert.assertTrue(((List<?>) field(a, "rowInfo")).isEmpty());
    }

    private void chooseSize(HomeActivity a, int index, int label) throws Exception {
        List<Cell> cells = field(a, "cells");
        cells.get(index).card.setFocusableInTouchMode(true);
        call(a, "focusGrid", new Class<?>[]{int.class}, index);
        call(a, "openMenu", new Class<?>[]{});
        Runnable size = menuRow(a, c.getString(R.string.tile_size));
        Assert.assertNotNull(size);
        size.run();
        Runnable choose = menuRow(a, c.getString(label));
        Assert.assertNotNull(choose);
        choose.run();
        run(400);
    }

    @Test
    public void lightModeSkipsPerHopLabelAnimators() throws Exception {
        HomeActivity a = auraHome(4, 4);
        List<Cell> cells = field(a, "cells");
        Assert.assertTrue(Ui.light);
        for (Cell cell : cells) cell.card.setFocusableInTouchMode(true);
        for (int i : new int[]{0, 1, 0, 1}) call(a, "focusGrid", new Class<?>[]{int.class}, i);
        run(350);
        Assert.assertNull(field(cells.get(0), "fade"));
        Assert.assertNull(field(cells.get(1), "fade"));
        Assert.assertEquals(0f, cells.get(0).label.getAlpha(), 0.01f);
        Assert.assertEquals(1f, cells.get(1).label.getAlpha(), 0.01f);
    }

    private void tileAction(HomeActivity a, int index, int action) throws Exception {
        List<Cell> cells = field(a, "cells");
        for (Cell cell : cells) cell.card.setFocusableInTouchMode(true);
        call(a, "focusGrid", new Class<?>[]{int.class}, index);
        call(a, "openMenu", new Class<?>[]{});
        Runnable option = menuRow(a, c.getString(action));
        Assert.assertNotNull(c.getString(action), option);
        option.run();
        run(350);
    }

    @Test
    public void allThreeWidgetsShareTheGridAndReflowWhenHidden() throws Exception {
        Prefs.of(c).edit().putBoolean(Prefs.GRID_PAGES, false).commit();
        HomeActivity a = auraHome(12, 13);
        List<Cell> cells = field(a, "cells");
        int apps = cells.size();
        for (Widget widget : (Widget[]) field(a, "allWidgets")) {
            call(a, "openWidgetMenu", new Class<?>[]{Widget.class}, widget);
            menuRow(a, c.getString(R.string.sky_to_grid)).run();
            run(380);
        }
        Assert.assertEquals(apps + 3, cells.size());
        Assert.assertTrue((boolean) field(a, "compactHeader"));
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(HomeArrangement.TAG[i], cells.get(i).tag);
            Assert.assertEquals(HomeGrid.WIDE, cells.get(i).span);
        }
        call(a, "focusGrid", new Class<?>[]{int.class}, 2);
        run(350);
        Assert.assertEquals("a visible second row keeps the compact header still",
                0f, (float) field(a, "scrollTarget"), .01f);
        call(a, "focusGrid", new Class<?>[]{int.class}, cells.size() - 1);
        run(350);
        Assert.assertTrue("the final row still scrolls into view", (float) field(a, "scrollTarget") > 0f);
        chooseSize(a, 2, R.string.tile_large);
        Assert.assertEquals(HomeGrid.LARGE, cells.get(2).span);
        tileAction(a, 2, R.string.undo_layout);
        Assert.assertEquals(HomeGrid.WIDE, cells.get(2).span);
        Prefs.hideWidget(c, "sky", true);
        call(a, "populate", new Class<?>[]{});
        Assert.assertEquals(apps + 2, cells.size());
        for (Cell cell : cells) Assert.assertNotEquals("widget:sky", cell.tag);
        Prefs.hideWidget(c, "sky", false);
        call(a, "populate", new Class<?>[]{});
        run(350);
        tileAction(a, 1, R.string.sky_to_header);
        Assert.assertFalse((boolean) field(a, "compactHeader"));
        Assert.assertEquals(View.VISIBLE, ((Widget) field(a, "fyW")).getVisibility());
        Assert.assertEquals(apps + 2, cells.size());
    }

    @Test
    public void swapUsesTwoEndpointsAndUndoLeavesOtherSettingsIntact() throws Exception {
        Prefs.of(c).edit().putBoolean(Prefs.GRID_PAGES, false).putInt(Prefs.SKY_AT, 0).commit();
        HomeActivity a = auraHome(4, 12);
        List<Cell> cells = field(a, "cells");
        List<String> before = new ArrayList<>();
        for (Cell cell : cells) before.add(cell.tag);
        tileAction(a, 0, R.string.swap_tiles);
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        editPress(a, KeyEvent.KEYCODE_BACK);
        Assert.assertNull(field(a, "swapFrom"));
        Assert.assertFalse(cells.get(0).isSelectedBadge());
        Assert.assertEquals(0, (int) field(a, "gridAt"));
        tileAction(a, 0, R.string.swap_tiles);
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        int at = field(a, "gridAt");
        Assert.assertTrue(at >= 2);
        editPress(a, KeyEvent.KEYCODE_DPAD_CENTER);
        run(400);
        Assert.assertEquals(before.get(at), cells.get(0).tag);
        Assert.assertEquals(before.get(1), cells.get(1).tag);
        Assert.assertEquals(before.get(0), cells.get(at).tag);
        Assert.assertEquals(at, Prefs.of(c).getInt(Prefs.SKY_AT, -1));
        Assert.assertFalse(Prefs.of(c).getString("dock", "").contains("widget:"));
        Prefs.set(c, Prefs.HIGH_CONTRAST, true);
        tileAction(a, at, R.string.undo_layout);
        for (int i = 0; i < before.size(); i++) Assert.assertEquals(before.get(i), cells.get(i).tag);
        Assert.assertTrue(Prefs.on(c, Prefs.HIGH_CONTRAST));
        Assert.assertNull(field(a, "layoutUndo"));
    }

    @Test
    public void skyMovesWithAppsAndKeepsItsOwnPosition() throws Exception {
        Prefs.of(c).edit().putBoolean(Prefs.GRID_PAGES, true).commit();
        HomeActivity a = auraHome(6, 14);
        List<Cell> cells = field(a, "cells");
        int count = cells.size();
        Widget sky = field(a, "skyW");
        call(a, "openWidgetMenu", new Class<?>[]{Widget.class}, sky);
        menuRow(a, c.getString(R.string.sky_to_scroll)).run();
        run(400);
        Assert.assertFalse(Prefs.on(c, Prefs.GRID_PAGES));
        Assert.assertEquals(count + 1, cells.size());
        Assert.assertEquals(View.GONE, sky.getVisibility());
        Assert.assertEquals("widget:sky", cells.get(0).tag);
        Assert.assertEquals(HomeGrid.WIDE, cells.get(0).span);
        chooseSize(a, 0, R.string.tile_large);
        Assert.assertEquals(HomeGrid.LARGE, cells.get(0).span);
        for (Cell cell : cells) cell.card.setFocusableInTouchMode(true);
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        call(a, "openMenu", new Class<?>[]{});
        Assert.assertNull(menuRow(a, c.getString(R.string.app_info)));
        menuRow(a, c.getString(R.string.move)).run();
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        int at = field(a, "gridAt");
        Assert.assertTrue(at > 0);
        editPress(a, KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(at, Prefs.of(c).getInt(Prefs.SKY_AT, -1));
        Assert.assertFalse(AppRepo.order(Prefs.of(c)).contains("widget:sky"));
        call(a, "startEdit", new Class<?>[]{});
        editPress(a, KeyEvent.KEYCODE_DPAD_DOWN);
        editPress(a, KeyEvent.KEYCODE_BACK);
        Assert.assertEquals("widget:sky", cells.get(at).tag);
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        run(450);
        Cell inTab = ((Cell[]) field(a, "inlineWidgets"))[0];
        Assert.assertNotNull("a category keeps the widget among its apps", inTab);
        Assert.assertEquals(Math.min(at, cells.size() - 1), cells.indexOf(inTab));
        Assert.assertEquals(HomeGrid.LARGE, inTab.span);
        Assert.assertEquals("and it doesn't jump back over the apps", View.GONE, sky.getVisibility());
        // moved in the category, it keeps that place there and All apps keeps its own
        for (Cell cell : cells) cell.card.setFocusableInTouchMode(true);
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        String first = cells.get(0).tag, second = cells.get(1).tag;
        call(a, "startEdit", new Class<?>[]{});
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        editPress(a, KeyEvent.KEYCODE_DPAD_CENTER);
        List<String> moved = new ArrayList<>();
        for (Cell cell : cells) moved.add(cell.tag);
        Assert.assertNotEquals(first, moved.get(0));
        call(a, "populate", new Class<?>[]{});
        List<String> again = new ArrayList<>();
        for (Cell cell : cells) again.add(cell.tag);
        Assert.assertEquals(moved, again);
        Assert.assertEquals(at, Prefs.of(c).getInt(Prefs.SKY_AT, -1));
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 0);
        run(450);
        Assert.assertEquals(HomeGrid.LARGE, cells.get(at).span);
        Prefs.set(c, Prefs.GRID_PAGES, true);
        call(a, "populate", new Class<?>[]{});
        Assert.assertEquals(count, cells.size());
        Assert.assertEquals(View.VISIBLE, sky.getVisibility());
        Prefs.set(c, Prefs.GRID_PAGES, false);
        call(a, "populate", new Class<?>[]{});
        run(400);
        cells.get(at).card.setFocusableInTouchMode(true);
        call(a, "focusGrid", new Class<?>[]{int.class}, at);
        call(a, "openMenu", new Class<?>[]{});
        menuRow(a, c.getString(R.string.sky_to_header)).run();
        Assert.assertFalse(Prefs.of(c).contains(Prefs.SKY_AT));
        Assert.assertEquals(count, cells.size());
        Assert.assertEquals(View.VISIBLE, sky.getVisibility());
    }

    @Test
    public void resizeAndReorderAreIndependentAndCategoriesKeepTheSizes() throws Exception {
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "aurora").commit();
        HomeActivity a = auraHome(6, 14);
        List<Cell> cells = field(a, "cells");
        Cell normal = cells.get(4);
        String pkg = cells.get(0).tag;
        int w = normal.card.getWidth(), h = normal.card.getHeight();
        Assert.assertTrue(w > 0 && h > 0);
        Assert.assertNull(field(a, "mixed"));
        chooseSize(a, 0, R.string.tile_large);
        Assert.assertFalse(Prefs.on(c, Prefs.GRID_PAGES));
        Assert.assertEquals(HomeGrid.LARGE, Prefs.tileSpan(Prefs.of(c), pkg));
        Assert.assertEquals(pkg, cells.get((int) field(a, "gridAt")).tag);
        Assert.assertSame(normal, cells.get(4));
        Assert.assertTrue(cells.get(0).card.getWidth() > 2*w);
        Assert.assertTrue(cells.get(0).card.getHeight() > 2*h);
        chooseSize(a, 1, R.string.tile_wide);
        Assert.assertEquals(h, cells.get(1).card.getHeight());
        Assert.assertTrue(cells.get(1).card.getWidth() > 2*w);
        call(a, "populate", new Class<?>[]{});
        run(400);
        for (Cell cell : cells) cell.card.setFocusableInTouchMode(true);
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        call(a, "route", new Class<?>[]{int.class}, KeyEvent.KEYCODE_DPAD_RIGHT);
        Assert.assertEquals(1, (int) field(a, "gridAt"));
        call(a, "route", new Class<?>[]{int.class}, KeyEvent.KEYCODE_DPAD_LEFT);
        Assert.assertEquals(0, (int) field(a, "gridAt"));
        call(a, "startEdit", new Class<?>[]{});
        editPress(a, KeyEvent.KEYCODE_DPAD_DOWN);
        int moved = field(a, "gridAt");
        Assert.assertTrue(moved > 0);
        Assert.assertEquals(pkg, cells.get(moved).tag);
        editPress(a, KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(pkg, cells.get(0).tag);
        Assert.assertEquals(HomeGrid.LARGE, cells.get(0).span);
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        run(450);
        Assert.assertNotNull(field(a, "mixed"));
        for (Cell cell : cells) Assert.assertEquals(cell.tag, Prefs.tileSpan(Prefs.of(c), cell.tag), cell.span);
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 0);
        run(450);
        Assert.assertEquals(HomeGrid.LARGE, cells.get(0).span);
        chooseSize(a, 1, R.string.tile_small);
        chooseSize(a, 0, R.string.tile_small);
        Assert.assertNull(field(a, "mixed"));
        Assert.assertFalse(Prefs.of(c).contains(Prefs.TILE_SPAN + pkg));
    }

    @Test
    public void usableGridRevealsWithoutWallpaperOnLightMode() throws Exception {
        HomeActivity a = home(3, 2);
        Splash cover = new Splash(a);
        cover.quick = true;
        set(a, "splash", cover);
        set(a, "wallReady", false);
        set(a, "introPending", true);
        set(a, "splashFinishing", false);
        set(a, "revealQueued", false);
        call(a, "progressSplash", new Class<?>[]{});
        Assert.assertTrue((boolean) field(a, "revealQueued"));
        ((View) field(a, "page")).getViewTreeObserver().dispatchOnPreDraw();
        run(80);
        Assert.assertNull(field(a, "splash"));
        Assert.assertFalse((boolean) field(a, "introPending"));
    }

    @Test
    public void lowerRowCanMoveIntoDockAndBackDiscardsTheNextMove() throws Exception {
        HomeActivity a = home(6, 14);
        int compact = ((List<?>) field(a, "cells")).size();
        AllApps all = openedAllApps(a);
        Map<String, Object> grids = field(all, "grids");
        Card[] cards = field(grids.get(Categories.ALL), "cards");
        Card last = cards[cards.length - 1];
        String pkg = ((AppRepo.App) last.getTag()).pkg;
        call(a, "allAppsMenu", new Class<?>[]{AppRepo.App.class, Card.class}, last.getTag(), last);
        run(400);
        Runnable move = menuRow(a, c.getString(R.string.move));
        Assert.assertNotNull(move);
        move.run();
        run(400);
        List<Cell> cells = field(a, "cells");
        Assert.assertEquals(20, cells.size());
        Assert.assertTrue((int) field(a, "gridAt") >= compact);
        Assert.assertEquals(pkg, cells.get((int) field(a, "gridAt")).tag);
        for (int n = 0; n < 5; n++) editPress(a, KeyEvent.KEYCODE_DPAD_UP);
        editPress(a, KeyEvent.KEYCODE_DPAD_CENTER);
        List<String> saved = AppRepo.order(Prefs.of(c));
        Assert.assertEquals("no suggested packages ahead of the first edit", 20, saved.size());
        Assert.assertTrue(saved.indexOf(pkg) >= 0 && saved.indexOf(pkg) < compact / 2);
        Assert.assertEquals(compact, cells.size());
        call(a, "startEdit", new Class<?>[]{String.class}, pkg);
        editPress(a, KeyEvent.KEYCODE_DPAD_DOWN);
        editPress(a, KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(saved, AppRepo.order(Prefs.of(c)));
        Assert.assertEquals(compact, cells.size());
        Assert.assertEquals(pkg, cells.get(saved.indexOf(pkg)).tag);
    }

    private static void editPress(HomeActivity a, int key) {
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
        run(50);
    }

    @Test
    public void editingPacesHeldArrowsButNeverDropsASeparatePress() throws Exception {
        HomeActivity a = auraHome(6, 6);
        List<Cell> cells = field(a, "cells");
        String first = cells.get(0).tag;
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        call(a, "startEdit", new Class<?>[]{String.class}, first);
        KeyEvent right = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT);
        a.dispatchKeyEvent(right);
        Assert.assertEquals(first, cells.get(1).tag);
        run(40);
        a.dispatchKeyEvent(KeyEvent.changeTimeRepeat(right, right.getEventTime() + 40, 1));
        Assert.assertEquals(first, cells.get(1).tag);
        run(80);
        a.dispatchKeyEvent(KeyEvent.changeTimeRepeat(right, right.getEventTime() + 120, 2));
        Assert.assertEquals(first, cells.get(2).tag);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        Assert.assertEquals(first, cells.get(3).tag);
        editPress(a, KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(first, cells.get(0).tag);
    }

    @Test
    public void onlyOkCommitsAnEditAndKeepsMissingAppSlots() throws Exception {
        HomeActivity a = auraHome(4, 4);
        List<Cell> cells = field(a, "cells");
        List<String> saved = new ArrayList<>();
        for (Cell cell : cells) saved.add(cell.tag);
        saved.add(1, "com.example.disconnected");
        AppRepo.saveDock(Prefs.of(c), saved);
        call(a, "populate", new Class<?>[]{});
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        call(a, "startEdit", new Class<?>[]{String.class}, saved.get(0));
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        Assert.assertEquals(saved.get(0), cells.get(1).tag);
        controllers.get(0).pause();
        Assert.assertEquals(saved, AppRepo.order(Prefs.of(c)));
        controllers.get(0).resume();
        run(300);
        Assert.assertEquals(saved.get(0), cells.get(0).tag);
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        call(a, "startEdit", new Class<?>[]{String.class}, saved.get(0));
        editPress(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        editPress(a, KeyEvent.KEYCODE_DPAD_CENTER);
        java.util.Collections.swap(saved, 0, 2);
        Assert.assertEquals(saved, AppRepo.order(Prefs.of(c)));
    }

    @Test
    public void arrangingTheTwoRowsKeepsTheOrderOfTheAppsAfterThem() throws Exception {
        HomeActivity a = home(6, 14);
        List<String> before = new ArrayList<>();
        List<AppRepo.App> apps = field(a, "apps");
        for (AppRepo.App x : apps) before.add(x.pkg);
        AppRepo.saveDock(Prefs.of(c), before);
        call(a, "populate", new Class<?>[]{});
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        set(a, "editing", true);
        call(a, "stopEdit", new Class<?>[]{});
        Assert.assertEquals("nothing past the second row lost its place", before, AppRepo.order(Prefs.of(c)));
    }

    @Test
    public void holdingOkOnATabOpensItsCategory() throws Exception {
        HomeActivity a = home(2, 3);
        AllApps all = openedAllApps(a);
        TextView tab = tabFor(all, "video");
        // the test starts in touch mode, where a D-pad focus only lands after a key; a remote is never in it
        tab.setFocusableInTouchMode(true);
        Assert.assertTrue(tab.requestFocus());
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        run(android.view.ViewConfiguration.getLongPressTimeout() + 80);
        AppMenu menu = field(a, "menu");
        Assert.assertTrue("Hold OK on a tab opens its category", menu.isOpen());
        Assert.assertNotNull(menuRow(a, c.getString(R.string.rename)));
        Assert.assertNotNull("a built-in category can be hidden", menuRow(a, c.getString(R.string.hide)));
        Assert.assertNull("All apps always leads: nothing moves before it", menuRow(a, c.getString(R.string.move_left)));
        Assert.assertNull("a built-in category can't be deleted", menuRow(a, c.getString(R.string.delete_category)));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        run(100);
        Assert.assertTrue("letting go of the hold presses nothing in the menu", menu.isOpen());
    }

    @Test
    public void aShortOkOnATabOpensNoMenu() throws Exception {
        HomeActivity a = home(2, 3);
        AllApps all = openedAllApps(a);
        TextView tab = tabFor(all, "video");
        tab.setFocusableInTouchMode(true);
        Assert.assertTrue(tab.requestFocus());
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        run(80);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        run(android.view.ViewConfiguration.getLongPressTimeout() + 80);
        Assert.assertFalse(((AppMenu) field(a, "menu")).isOpen());
        Assert.assertEquals("its apps come in", "video", all.currentId());
    }

    @Test
    public void hidingABuiltInCategoryTakesItsTabAway() throws Exception {
        HomeActivity a = home(2, 3);
        AllApps all = openedAllApps(a);
        call(a, "categoryMenu", new Class<?>[]{String.class, View.class}, "video", tabFor(all, "video"));
        menuRow(a, c.getString(R.string.hide)).run();
        run(400);
        Assert.assertTrue(all.isOpen());
        Assert.assertFalse(ids(all).contains("video"));
        Assert.assertTrue(Categories.find(Categories.all(c), "video").hidden);
    }

    @Test
    public void movingAndDeletingACategoryOfYourOwn() throws Exception {
        String id = Categories.create(c, "Mine");
        Categories.addTo(c, id, "com.example.tool0");
        HomeActivity a = home(2, 3);
        AllApps all = openedAllApps(a);
        Assert.assertEquals(Arrays.asList(Categories.ALL, "video", id), ids(all));
        call(a, "categoryMenu", new Class<?>[]{String.class, View.class}, id, tabFor(all, id));
        Assert.assertNull("the last tab moves no further right", menuRow(a, c.getString(R.string.move_right)));
        menuRow(a, c.getString(R.string.move_left)).run();
        run(400);
        Assert.assertEquals("one tab along, past nothing unseen", Arrays.asList(Categories.ALL, id, "video"), ids(all));
        call(a, "categoryMenu", new Class<?>[]{String.class, View.class}, id, tabFor(all, id));
        menuRow(a, c.getString(R.string.delete_category)).run();
        run(200);
        Assert.assertNotNull("the first OK asks again", menuRow(a, c.getString(R.string.press_ok_again)));
        Assert.assertTrue(catIds().contains(id));
        menuRow(a, c.getString(R.string.press_ok_again)).run();
        run(400);
        Assert.assertFalse(catIds().contains(id));
        Assert.assertFalse(ids(all).contains(id));
        Assert.assertTrue(all.isOpen());
    }

    @Test
    public void anAppComesOutOfTheCategoryOnShow() throws Exception {
        HomeActivity a = home(2, 3);
        AllApps all = openedAllApps(a);
        Map<String, Object> grids = field(all, "grids");
        // on All apps there's nothing to come out of
        Card[] every = field(grids.get(Categories.ALL), "cards");
        call(a, "allAppsMenu", new Class<?>[]{AppRepo.App.class, Card.class}, every[0].getTag(), every[0]);
        String allName = Categories.name(c, Categories.find(Categories.all(c), Categories.ALL));
        Assert.assertNull(menuRow(a, c.getString(R.string.remove_from_row, allName)));
        call(a, "closeMenu", new Class<?>[]{View.class}, every[0]);
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 1, false);
        Card[] video = field(grids.get("video"), "cards");
        String pkg = ((AppRepo.App) video[0].getTag()).pkg;
        call(a, "allAppsMenu", new Class<?>[]{AppRepo.App.class, Card.class}, video[0].getTag(), video[0]);
        String name = Categories.name(c, Categories.find(Categories.all(c), "video"));
        menuRow(a, c.getString(R.string.remove_from_row, name)).run();
        run(400);
        List<AllApps.Tab> tabs = field(all, "tabs");
        for (AllApps.Tab t : tabs) {
            if (!t.id.equals("video")) continue;
            for (AppRepo.App x : t.apps) Assert.assertNotEquals(pkg, x.pkg);
        }
        Assert.assertEquals("still in All apps", 5, tabs.get(0).apps.size());
    }

    @Test
    public void homeSinksAsAllAppsRisesAndComesBackAsItFalls() throws Exception {
        HomeActivity a = home(2, 4);
        View home = field(a, "home");
        call(a, "openAllApps", new Class<?>[]{});
        run(600);
        Assert.assertEquals("home falls back under the glass", Ui.dpf(14), home.getTranslationY(), 1f);
        AllApps all = field(a, "allApps");
        call(a, "closeAllApps", new Class<?>[]{});
        run(AllApps.CLOSE_MS / 2);
        float mid = home.getTranslationY();
        Assert.assertTrue("and rises as All Apps falls away: " + mid, mid > 0.5f && mid < Ui.dpf(14));
        Assert.assertTrue("the screen is still on its way out", all.getAlpha() > 0f && all.getVisibility() == View.VISIBLE);
        run(900);
        Assert.assertEquals(0f, home.getTranslationY(), 0.5f);
        Assert.assertEquals(View.GONE, all.getVisibility());
    }

    @Test
    public void closingFallsQuickestAsItGoes() throws Exception {
        Prefs.device(c).edit().putString("set_light", "off").commit();
        HomeActivity a = home(2, 4);
        call(a, "openAllApps", new Class<?>[]{});
        run(800);
        AllApps all = field(a, "allApps");
        call(a, "closeAllApps", new Class<?>[]{});
        run(AllApps.CLOSE_MS / 3);
        float early = 1f - all.getAlpha();
        run(AllApps.CLOSE_MS / 3);
        float later = 1f - all.getAlpha() - early;
        Assert.assertTrue("slow to leave, quicker as it goes: " + early + " then " + later, later > early);
    }

    @Test
    public void thePillStretchesTowardTheNextTabAndGathersThere() throws Exception {
        String id = Categories.create(c, "Mine");
        Categories.addTo(c, id, "com.example.tool0");
        HomeActivity a = home(2, 3);
        AllApps all = openedAllApps(a);
        TabStrip tabs = field(all, "tabRow");
        TextView from = tabFor(all, Categories.ALL), to = tabFor(all, id);
        float l0 = edge(tabs, "left"), r0 = edge(tabs, "right");
        tabs.choose(tabViews(all).indexOf(to), true);
        run(64);
        float l = edge(tabs, "left"), r = edge(tabs, "right");
        float lead = (r - r0) / (to.getRight() - r0), trail = (l - l0) / (to.getLeft() - l0);
        Assert.assertTrue("heading right, the right edge leads: " + lead + " vs " + trail, lead > trail + 0.05f);
        Assert.assertTrue("so the pill is wider than either tab on the way", r - l > Math.max(from.getWidth(), to.getWidth()));
        run(900);
        Assert.assertEquals(to.getLeft(), edge(tabs, "left"), 0.5f);
        Assert.assertEquals(to.getRight(), edge(tabs, "right"), 0.5f);
        // and back the other way: now the left edge leads
        tabs.choose(tabViews(all).indexOf(from), true);
        run(64);
        l = edge(tabs, "left");
        r = edge(tabs, "right");
        lead = (to.getLeft() - l) / (float) (to.getLeft() - from.getLeft());
        trail = (to.getRight() - r) / (float) (to.getRight() - from.getRight());
        Assert.assertTrue("heading left, the left edge leads: " + lead + " vs " + trail, lead > trail + 0.05f);
    }

    @Test
    public void aTabInFocusGrowsAndSettlesBackOnceFocusGoesToTheApps() throws Exception {
        HomeActivity a = home(2, 3);
        AllApps all = openedAllApps(a);
        TextView tab = tabFor(all, "video");
        tab.setFocusableInTouchMode(true);
        Assert.assertTrue(tab.requestFocus());
        run(600);
        Assert.assertEquals(TabStrip.GROW, tab.getScaleX(), 0.005f);
        Map<String, Object> grids = field(all, "grids");
        Card first = ((Card[]) field(grids.get("video"), "cards"))[0];
        first.setFocusableInTouchMode(true);
        Assert.assertTrue(first.requestFocus());
        run(600);
        Assert.assertEquals(1f, tab.getScaleX(), 0.005f);
    }

    @Test
    public void highATabsFirstRowLeadsTheRowsUnderIt() throws Exception {
        Prefs.device(c).edit().putString("set_light", "off").commit();
        HomeActivity a = home(2, 16);
        AllApps all = openedAllApps(a);
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 1, true);
        call(all, "show", new Class<?>[]{int.class, boolean.class}, 0, true);
        run(AllApps.OUT_MS + 20 + 60);
        Map<String, Object> grids = field(all, "grids");
        LinearLayout grid = field(grids.get(Categories.ALL), "view");
        Assert.assertTrue("several rows", grid.getChildCount() >= 3);
        float r0 = Math.abs(grid.getChildAt(0).getTranslationX()), r1 = Math.abs(grid.getChildAt(1).getTranslationX()),
                r2 = Math.abs(grid.getChildAt(2).getTranslationX());
        Assert.assertTrue("each row trails the one above: " + r0 + ", " + r1 + ", " + r2, r0 < r1 && r1 < r2);
        run(900);
        for (int i = 0; i < grid.getChildCount(); i++) Assert.assertEquals(0f, grid.getChildAt(i).getTranslationX(), 0.5f);
    }

    private HomeActivity auraHome(int video, int tools) throws Exception {
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "aura").commit();
        return home(video, tools);
    }

    private static TabStrip homeTabs(HomeActivity a) throws Exception {
        TabStrip s = field(a, "homeTabs");
        // the test starts in touch mode, where a D-pad focus only lands after a key; a remote is never in it
        for (int i = 0; i < s.size(); i++) s.tab(i).setFocusableInTouchMode(true);
        return s;
    }

    @Test
    public void theAuraHomeShowsItsCategoriesAsTabsOverTheGrid() throws Exception {
        HomeActivity a = auraHome(2, 3);
        TabStrip tabs = homeTabs(a);
        Assert.assertEquals(View.VISIBLE, tabs.getVisibility());
        Assert.assertEquals(Arrays.asList(Categories.ALL, "video"), field(a, "homeTabIds"));
        Assert.assertEquals(5, ((List<?>) field(a, "cells")).size());
        // a picture of it, for the eye (tests/target/aura-tabs.png)
        View root = a.getWindow().getDecorView();
        android.graphics.Bitmap shot = android.graphics.Bitmap.createBitmap(root.getWidth(), root.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        root.draw(new android.graphics.Canvas(shot));
        try (java.io.FileOutputStream f = new java.io.FileOutputStream("target/aura-tabs.png")) {
            shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, f);
        }
    }

    @Test
    public void anAppsCardsStayWhileTheFocusPassesTheAuraTabsAndUpAgainReachesThem() throws Exception {
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "aura").commit();
        HomeActivity a = home(2, 3);
        List<Cell> cells = field(a, "cells");
        TopShelf shelf = field(a, "shelf");
        TabStrip tabs = homeTabs(a);
        for (int i = 0; i < tabs.size(); i++) tabs.tab(i).setFocusableInTouchMode(true);
        Card app = cells.get(0).card;
        app.setFocusableInTouchMode(true);
        Assert.assertTrue(app.requestFocus());
        // its own look for cards finds none here and settles
        for (int i = 0; i < 40; i++) {
            Thread.sleep(20);
            run(64);
        }
        // the first app's cards are up, as its Top Shelf puts them
        Continue.Item it = new Continue.Item();
        it.title = "An episode";
        it.sub = "S1 · E2";
        List<Continue.Item> items = new ArrayList<>();
        items.add(it);
        shelf.show(cells.get(0).tag, shelf.paintAll(items, 0xFF336699, null, shelf.getLayoutParams().height), x -> { });
        run(500);
        Assert.assertEquals(cells.get(0).tag, shelf.shownFor());
        Assert.assertEquals(1, shelf.cards.size());
        shelf.cards.get(0).setFocusableInTouchMode(true);

        // Up: onto the categories, and the cards stay where they are
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));
        run(300);
        Assert.assertTrue("Up from the top row is on the categories", tabs.focused() >= 0);
        Assert.assertEquals("the app's cards stay up while the focus passes the categories", cells.get(0).tag, shelf.shownFor());

        // Up again: onto its card
        HomeActivity.lastKeyAt = 0;
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));
        run(300);
        Assert.assertTrue("Up again reaches the card", shelf.cards.get(0).isFocused());

        // another category picked: other apps are coming, and the cards go
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        run(400);
        Assert.assertNull(shelf.shownFor());
    }

    @Test
    public void theTvosHomeHasNoTabs() throws Exception {
        HomeActivity a = home(2, 3);
        Assert.assertEquals(View.GONE, ((View) field(a, "homeTabs")).getVisibility());
    }

    @Test
    public void pickingAnAuraTabShowsItsAppsAloneSlidingIn() throws Exception {
        HomeActivity a = auraHome(2, 3);
        List<Cell> cells = field(a, "cells");
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        Assert.assertEquals("Movies & TV alone", 2, cells.size());
        float x = (Float) call(a, "cellX", new Class<?>[]{int.class}, 0);
        Assert.assertTrue("its apps slide in from the side", Math.abs(cells.get(0).getTranslationX() - x) > 1f);
        run(800);
        Assert.assertEquals(x, cells.get(0).getTranslationX(), 0.5f);
        Assert.assertEquals(1f, cells.get(0).getAlpha(), 0.01f);
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 0);
        run(800);
        Assert.assertEquals("every app again", 5, cells.size());
    }

    @Test
    public void upFromTheFirstRowReachesTheTabsAndDownComesBack() throws Exception {
        HomeActivity a = auraHome(2, 3);
        TabStrip tabs = homeTabs(a);
        List<Cell> cells = field(a, "cells");
        // out of touch mode, as a remote is: tiles built later take focus too
        cells.get(2).card.requestFocusFromTouch();
        org.junit.Assume.assumeFalse(cells.get(2).card.isInTouchMode());
        call(a, "focusGrid", new Class<?>[]{int.class}, 2);
        run(100);
        set(a, "held", false);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));
        run(100);
        Assert.assertEquals("onto the tab on show", 0, tabs.focused());
        // Right to Movies & TV, then Down: its apps, focus on them
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
        run(50);
        Assert.assertEquals(1, tabs.focused());
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN));
        run(100);
        Assert.assertEquals("video", field(a, "homeTab"));
        Assert.assertEquals(2, cells.size());
        // the test window never has window focus, so the tile is asked, not the window
        Assert.assertTrue("focus on its apps", cells.get(1).card.isFocused());
        Assert.assertEquals(-1, tabs.focused());
    }

    @Test
    public void holdingOkOnAnAuraTabOpensItsCategory() throws Exception {
        HomeActivity a = auraHome(2, 3);
        TabStrip tabs = homeTabs(a);
        Assert.assertTrue(tabs.tab(1).requestFocus());
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        run(android.view.ViewConfiguration.getLongPressTimeout() + 80);
        Assert.assertTrue(((AppMenu) field(a, "menu")).isOpen());
        Assert.assertNotNull(menuRow(a, c.getString(R.string.hide)));
        menuRow(a, c.getString(R.string.hide)).run();
        run(400);
        Assert.assertEquals("its tab is gone with it, and so are the tabs (one category left)", View.GONE, tabs.getVisibility());
        Assert.assertEquals(5, ((List<?>) field(a, "cells")).size());
    }

    @Test
    public void arrangingAppsInAnAuraTabKeepsTheMainOrder() throws Exception {
        HomeActivity a = auraHome(3, 3);
        List<String> before = new ArrayList<>();
        List<AppRepo.App> apps = field(a, "apps");
        for (AppRepo.App x : apps) before.add(x.pkg);
        AppRepo.saveDock(Prefs.of(c), before);
        call(a, "pickHomeTab", new Class<?>[]{int.class}, 1);
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        set(a, "editing", true);
        call(a, "moveEditing", new Class<?>[]{int.class}, 1);
        call(a, "stopEdit", new Class<?>[]{});
        Assert.assertEquals("the main order is untouched", before, AppRepo.order(Prefs.of(c)));
        List<String> video = new ArrayList<>();
        for (Cell x : (List<Cell>) field(a, "cells")) video.add(x.tag);
        Assert.assertEquals("the category keeps its new order", Arrays.asList("com.example.video1", "com.example.video0", "com.example.video2"), video);
    }

    /** The Apps button as Android 9 and later send it on a TV: ACTION_ALL_APPS, through PanelBridge. */
    private static Intent appsButtonFromAndroid() {
        PanelBridge b = Robolectric.buildActivity(PanelBridge.class, new Intent(Intent.ACTION_ALL_APPS)).create().get();
        Assert.assertTrue("the bridge is gone at once", b.isFinishing());
        return shadowOf(b).getNextStartedActivity();
    }

    @Test
    public void androidsAllAppsIntentOpensAllApps() throws Exception {
        HomeActivity a = home(2, 3);
        Assert.assertTrue("Android's ALL_APPS reaches Aura's bridge",
                c.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_ALL_APPS), 0).stream()
                        .anyMatch(r -> PanelBridge.class.getName().equals(r.activityInfo.name)));
        Intent sent = appsButtonFromAndroid();
        Assert.assertNotNull("handed on to the one home screen", sent);
        Assert.assertTrue(sent.hasExtra("aura_apps"));
        controllers.get(0).newIntent(sent);
        run(600);
        Assert.assertTrue("the Apps button opens All Apps, not just home", ((AllApps) field(a, "allApps")).isOpen());
    }

    @Test
    public void androidsAllAppsIntentClosesSettingsFirst() throws Exception {
        HomeActivity a = home(2, 3);
        call(a, "openSettings", new Class<?>[]{String.class}, (Object) null);
        run(600);
        Assert.assertTrue(((SettingsPanel) field(a, "settings")).isOpen());
        controllers.get(0).newIntent(appsButtonFromAndroid());
        run(800);
        Assert.assertFalse(((SettingsPanel) field(a, "settings")).isOpen());
        Assert.assertTrue(((AllApps) field(a, "allApps")).isOpen());
    }

    @Test
    public void androidsAllAppsIntentDoesNothingInAKidsProfile() throws Exception {
        Profiles.Profile p = Profiles.add(c, "Kid");
        Profiles.setKids(c, p.id, true);
        Profiles.forget();
        Profiles.use(c, p.id);
        try {
            Assert.assertNull("a kids' profile has no All Apps", appsButtonFromAndroid());
        } finally {
            Profiles.forget();
            Profiles.use(c, Profiles.MAIN);
        }
    }

    /** A press of {@code code} on home, given {@code action} in Settings, Remote buttons. */
    private static void pressGiven(HomeActivity a, int code, String action) {
        HomeKeys.give(a, code, 0, action);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        run(600);
    }

    @Test
    public void buttonsGivenAurasActionsWorkOnHomeWithoutTheService() throws Exception {
        HomeActivity a = home(2, 3);
        Field running = HomeKeys.class.getDeclaredField("running");
        running.setAccessible(true);
        Assert.assertNull("no Home button service running", running.get(null));
        int red = KeyEvent.KEYCODE_PROG_RED;
        try {
            pressGiven(a, red, HomeKeys.ACTION_ALL_APPS);
            Assert.assertTrue("All Apps", ((AllApps) field(a, "allApps")).isOpen());
            call(a, "closeAllApps", new Class<?>[]{});
            run(600);

            pressGiven(a, red, HomeKeys.ACTION_CC);
            Assert.assertTrue("Control Center", (Boolean) field(a, "ccOpen"));
            pressGiven(a, red, HomeKeys.ACTION_CC);
            Assert.assertFalse("and shut again", (Boolean) field(a, "ccOpen"));

            pressGiven(a, red, HomeKeys.ACTION_INPUTS);
            Assert.assertTrue("Inputs, in Control Center", (Boolean) field(a, "ccOpen"));
            pressGiven(a, red, HomeKeys.ACTION_INPUTS);
            Assert.assertFalse((Boolean) field(a, "ccOpen"));

            // two apps used lately, as the TV would have said
            java.util.LinkedHashMap<String, Long> recent = new java.util.LinkedHashMap<>();
            recent.put("com.example.video0", 2000L);
            recent.put("com.example.tool0", 1000L);
            set(a, "recentCache", recent);
            set(a, "recentAt", Long.MAX_VALUE);
            pressGiven(a, red, HomeKeys.ACTION_SWITCHER);
            run(900);
            Assert.assertTrue("the switcher", ((Switcher) field(a, "switcher")).isOpen());
            pressGiven(a, red, HomeKeys.ACTION_SWITCHER);
            run(600);
            Assert.assertFalse(((Switcher) field(a, "switcher")).isOpen());

            boolean glass = NightGlass.active(a);
            pressGiven(a, red, HomeKeys.ACTION_NIGHT_GLASS);
            Assert.assertNotEquals("Night Glass turns over", glass, NightGlass.active(a));
            pressGiven(a, red, HomeKeys.ACTION_NIGHT_GLASS);
            Assert.assertEquals(glass, NightGlass.active(a));

            pressGiven(a, red, HomeKeys.ACTION_SCREEN_OFF);
            Assert.assertTrue("the screen goes dark", (Boolean) field(a, "quietScreen"));
        } finally {
            HomeKeys.forget(a, "k" + red);
        }
    }
}

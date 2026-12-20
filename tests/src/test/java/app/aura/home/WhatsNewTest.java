package app.aura.home;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.view.KeyEvent;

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
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

/**
 * What's new comes once, to someone who has just updated: never on a fresh install (the welcome is
 * its introduction), never a second time, and not in a kids' profile.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WhatsNewTest {
    private Context c;
    private final java.util.List<ActivityController<HomeActivity>> started = new java.util.ArrayList<>();

    private HomeActivity startHome() {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        started.add(ac);
        return ac.get();
    }

    @After
    public void tearDown() {
        for (ActivityController<HomeActivity> ac : started) {
            try {
                ac.pause().stop().destroy();
            } catch (Throwable ignored) {
            }
        }
        started.clear();
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    /** Aura as Android has it: first installed at {@code first}, last installed (or updated) at {@code last}. */
    private void installed(long first, long last) {
        PackageInfo p = Shadows.shadowOf(c.getPackageManager()).getInternalMutablePackageInfo(c.getPackageName());
        p.firstInstallTime = first;
        p.lastUpdateTime = last;
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.of(c).edit().clear().putBoolean(Prefs.WATCH, true).commit();
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    @Test
    public void aFreshInstallIsNeverShownIt() {
        installed(1_000, 1_000);
        Assert.assertFalse(WhatsNew.due(c));
        Assert.assertEquals("and it counts as seen from there", WhatsNew.EDITION, Prefs.device(c).getInt(WhatsNew.SEEN, 0));
        // updated later with nothing new to show: still nothing
        installed(1_000, 9_000);
        Assert.assertFalse(WhatsNew.due(c));
    }

    private static void press(HomeActivity a, int key) {
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
        run(900);
    }

    private static int page(Welcome w) throws Exception {
        return WhatsNewTest.<Integer>field(w, "page");
    }

    @Test
    public void anUpdateShowsItOnceThenNeverAgain() throws Exception {
        installed(1_000, 9_000);
        Assert.assertTrue(WhatsNew.due(c));
        HomeActivity a = startHome();
        run(4_500);
        Welcome news = field(a, "welcome");
        Assert.assertNotNull("home at rest after an update: What's new is up", news);
        Assert.assertEquals(WhatsNew.PAGE, page(news));
        Assert.assertFalse("seen the moment it's on screen, however it's left", WhatsNew.due(c));
        press(a, KeyEvent.KEYCODE_BACK);
        Assert.assertNull("Back puts it away", WhatsNewTest.<Object>field(a, "welcome"));
        Assert.assertNull(news.getParent());

        // home started again: it doesn't come back
        HomeActivity b = startHome();
        run(4_500);
        Assert.assertNull(WhatsNewTest.<Object>field(b, "welcome"));
    }

    @Test
    public void continueGoesHomeAndChangesNothing() throws Exception {
        installed(1_000, 9_000);
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "original").commit();
        HomeActivity a = startHome();
        run(4_500);
        press(a, KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertNull(WhatsNewTest.<Object>field(a, "welcome"));
        Assert.assertEquals("original", Prefs.tileStyle(c));
    }

    @Test
    public void theHomeButtonGoesHomeToo() throws Exception {
        installed(1_000, 9_000);
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "original").commit();
        HomeActivity b = startHome();
        run(4_500);
        Welcome news = field(b, "welcome");
        news.homePressed();
        run(900);
        Assert.assertNull(WhatsNewTest.<Object>field(b, "welcome"));
        Assert.assertEquals("original", Prefs.tileStyle(c));
    }

    @Test
    public void aNewStyleIsTriedAndKeptOrLeft() throws Exception {
        installed(1_000, 9_000);
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "original").commit();
        HomeActivity a = startHome();
        run(4_500);
        Welcome news = field(a, "welcome");
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        press(a, KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals("the same page the welcome has", 1, page(news));
        press(a, KeyEvent.KEYCODE_DPAD_LEFT);
        press(a, KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(WhatsNew.PAGE, page(news));
        Assert.assertEquals("left: nothing changed", "original", Prefs.tileStyle(c));
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        press(a, KeyEvent.KEYCODE_DPAD_CENTER);
        press(a, KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals("aurora", Prefs.tileStyle(c));
        Assert.assertNull("taken: straight home, nothing set up again", WhatsNewTest.<Object>field(a, "welcome"));
    }

    /** Whatever goes wrong with setting Home up, a button on every page leads to the home screen. */
    @Test
    public void everySetupPageCanWait() throws Exception {
        installed(1_000, 9_000);
        WhatsNew.seen(c);
        HomeActivity a = startHome();
        run(4_500);
        for (int p : new int[]{3, 4, 5, 6, 7}) {
            Prefs.device(c).edit().remove("welcomed").commit();
            java.lang.reflect.Method open = HomeActivity.class.getDeclaredMethod("openWelcome", int.class);
            open.setAccessible(true);
            open.invoke(a, p);
            run(900);
            Welcome w = field(a, "welcome");
            java.util.List<android.widget.TextView> targets = field(w, "targets");
            String all = "", later = c.getString(p != 3 ? R.string.later : HomeRole.held(c) ? R.string.start_watching : R.string.not_now);
            boolean found = false;
            for (android.view.View v : targets) {
                String s = String.valueOf(((android.widget.TextView) v).getText());
                all += s + " | ";
                if (found || !s.equals(later)) continue;
                found = true;
                v.performClick();
            }
            run(900);
            Assert.assertTrue("page " + p + ": " + all, found);
            Assert.assertNull("page " + p, WhatsNewTest.<Object>field(a, "welcome"));
            Assert.assertTrue(Prefs.device(c).getBoolean("welcomed", false));
        }
    }

    private File made(File f, int bytes, long at) throws Exception {
        f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(new byte[bytes]);
        }
        Assert.assertTrue(f.setLastModified(at));
        return f;
    }

    /** What earlier versions left goes, down to the last file; everything still in use stays. */
    @Test
    public void anUpdateClearsWhatOldVersionsLeft() throws Exception {
        long now = System.currentTimeMillis(), old = now - 5 * 3_600_000L, updated = now - 60_000L;
        installed(1_000, updated);
        File d = c.getFilesDir(), cache = c.getCacheDir();
        File[] dead = {made(new File(d, "flyovers/a/1.webm"), 4000, old), made(new File(d, "museum/2.jpg"), 300, old),
                made(new File(d, "sayings/q.json"), 20, old), made(new File(d, "picks/picks.json"), 50, old),
                made(new File(d, "fresh/fresh2.json"), 60, old), made(new File(d, "gallery/g1.jpg.part"), 700, old),
                made(new File(d, "watch/index.tmp"), 70, old), made(new File(cache, "art/ab_12"), 800, old)};
        File[] kept = {made(new File(d, "fresh/fresh3.json"), 10, old), made(new File(d, "picks/picks2.json"), 10, old),
                made(new File(d, "gallery/g1.jpg"), 10, old), made(new File(d, "art/com.app.png"), 10, old),
                made(new File(d, "watch/mine.json"), 10, old), made(new File(d, "apps/com.app.b.png"), 10, old),
                made(new File(d, "adb/key"), 10, old), made(new File(d, "gallery/g2.jpg.part"), 10, now),
                made(new File(cache, "art/cd_34"), 10, now)};
        Prefs.device(c).edit().putString("wind_field", "x").putInt("fly_at", 3).putBoolean("tidied_76", true).putString("kept", "y").commit();
        Assert.assertEquals(6000, Safety.tidyNow(c));
        for (File f : dead) Assert.assertFalse(f.getPath(), f.exists());
        Assert.assertFalse(new File(d, "flyovers").exists());
        for (File f : kept) Assert.assertTrue(f.getPath(), f.exists());
        for (String k : new String[]{"wind_field", "fly_at", "tidied_76"}) Assert.assertFalse(k, Prefs.device(c).contains(k));
        Assert.assertEquals("y", Prefs.device(c).getString("kept", ""));
        Assert.assertEquals("a second time finds nothing", 0, Safety.tidyNow(c));
    }

    @Test
    public void whoeverKeptTheOldPictureOnGetsTheNewOne() {
        Prefs.setPinnedWall(c, "aurora.webp");
        Assert.assertEquals("lake.webp", Prefs.pinnedWall(c));
        Prefs.setPinnedWall(c, "/a/photo.jpg");
        Assert.assertEquals("/a/photo.jpg", Prefs.pinnedWall(c));
    }

    /** Once for each version, not at every start. */
    @Test
    public void itTidiesOnceForEachVersion() throws Exception {
        installed(1_000, 9_000);
        Prefs.device(c).edit().putInt(Safety.TIDIED, Warm.version(c)).commit();
        File f = made(new File(c.getFilesDir(), "museum/3.jpg"), 10, 1_000);
        Safety.tidy(c);
        Thread.sleep(200);
        Assert.assertTrue(f.exists());
        Prefs.device(c).edit().putInt(Safety.TIDIED, Warm.version(c) - 1).commit();
        Safety.tidy(c);
        for (int i = 0; i < 100 && Prefs.device(c).getInt(Safety.TIDIED, 0) != Warm.version(c); i++) Thread.sleep(50);
        Assert.assertFalse(f.exists());
        Assert.assertEquals(10, Prefs.device(c).getLong(Safety.FREED, 0));
    }

    @Test
    public void aKidsProfileWaitsForTheGrownUps() {
        installed(1_000, 9_000);
        Profiles.Profile kids = Profiles.add(c, "Kids");
        Profiles.setKids(c, kids.id, true);
        Profiles.use(c, kids.id);
        Assert.assertFalse(WhatsNew.due(c));
        Assert.assertEquals("it isn't counted as seen there", 0, Prefs.device(c).getInt(WhatsNew.SEEN, 0));
        Profiles.use(c, Profiles.MAIN);
        Assert.assertTrue(WhatsNew.due(c));
    }
}

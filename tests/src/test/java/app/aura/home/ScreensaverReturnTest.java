package app.aura.home;

import android.content.ComponentCallbacks2;
import android.content.Context;

import org.json.JSONObject;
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
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Home back from Aura's screensaver as it was (issue 19): the photograph let go for the screensaver
 * comes back as itself rather than a new one dealt as at a cold start, and home stopped under the
 * screensaver keeps its tiles and Top Shelf instead of shedding them as it does behind an app.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ScreensaverReturnTest {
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
        Ambient.showing = false;
    }

    @After
    public void tearDown() {
        Ambient.showing = false;
        if (ac != null) {
            try {
                ac.pause().stop().destroy();
            } catch (RuntimeException ignored) {
            }
            ac = null;
        }
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 50) ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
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

    private static Object newSlide(Backdrop.Wallpaper w) throws Exception {
        Class<?> slideCls = Class.forName("app.aura.home.Backdrop$Slide");
        Constructor<?> ctor = slideCls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object s = ctor.newInstance();
        set(s, "wall", w);
        set(s, "s0", 1.1f);
        set(s, "s1", 1.2f);
        set(s, "x0", 0.25f);
        set(s, "x1", 0.75f);
        return s;
    }

    @Test
    public void photographLetGoComesBackAsItself() throws Exception {
        Backdrop b = new Backdrop(c);
        Backdrop.Wallpaper w0 = new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/lake.jpg"));
        Backdrop.Wallpaper w1 = new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/crowd.jpg"));
        Backdrop.Wallpaper w2 = new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/hills.jpg"));
        List<Backdrop.Wallpaper> walls = field(b, "walls");
        walls.clear();
        walls.addAll(Arrays.asList(w0, w1, w2));
        set(b, "current", newSlide(w1));

        // the screensaver starting on a small TV (makeRoom), or Android short of memory behind an app
        b.trim(ComponentCallbacks2.TRIM_MEMORY_MODERATE);

        Assert.assertNull("the photograph is let go", field(b, "current"));
        Assert.assertEquals("the same photograph is asked for when home is back, not a new one dealt",
                "/tmp/crowd.jpg", field(b, "wanted"));
        Object restore = field(b, "pendingRestore");
        Assert.assertNotNull("and where its drift had got to", restore);
        Assert.assertEquals("/tmp/crowd.jpg", field(restore, "key"));
        Assert.assertEquals(0.25f, (Float) field(restore, "x0"), 0.0001f);
        Method idx = Backdrop.class.getDeclaredMethod("indexOfWall", String.class);
        idx.setAccessible(true);
        Assert.assertEquals(1, idx.invoke(b, (String) field(b, "wanted")));
        b.release();
    }

    @Test
    public void homeUnderTheScreensaverKeepsItsTiles() throws Exception {
        ac = Robolectric.buildActivity(HomeActivity.class).setup();
        run(1500);
        HomeActivity a = ac.get();

        // behind an app, Light mode sheds the tiles (readBackFrom goes back to 0)
        set(a, "readBackFrom", 5);
        ac.pause().stop();
        run(100);
        Assert.assertEquals("behind an app home sheds as before", 0, (int) (Integer) field(a, "readBackFrom"));
        ac.restart().start().resume();
        run(500);

        // stopped under Aura's own screensaver: nothing is shed
        set(a, "readBackFrom", 5);
        ac.pause();
        Ambient.showing = true;
        ac.stop();
        run(100);
        Assert.assertEquals("under the screensaver home keeps its tiles and Top Shelf", 5, (int) (Integer) field(a, "readBackFrom"));
        Ambient.showing = false;
        ac.restart().start().resume();
        run(300);
    }
}

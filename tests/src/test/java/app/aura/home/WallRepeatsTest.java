package app.aura.home;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The wall going round the same few photographs: Sky Sync reshuffling the deck whenever it held
 * nothing for the light outside, and every source's share of the photographs shrinking as more
 * sources were switched on.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class WallRepeatsTest {
    private Context c;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        Ui.init(c);
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
    }

    @After
    public void tearDown() {
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        for (Class<?> cls = o.getClass(); cls != null; cls = cls.getSuperclass()) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return (T) f.get(o);
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static void set(Object o, String name, Object v) throws Exception {
        for (Class<?> cls = o.getClass(); cls != null; cls = cls.getSuperclass()) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                f.set(o, v);
                return;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object newSlide(Backdrop.Wallpaper w) throws Exception {
        Constructor<?> ctor = Class.forName("app.aura.home.Backdrop$Slide").getDeclaredConstructor();
        ctor.setAccessible(true);
        Object s = ctor.newInstance();
        set(s, "wall", w);
        return s;
    }

    @Test
    public void skySyncDealsEveryPhotographOnceBeforeAnyComesBack() throws Exception {
        Sun.Phase now = Sun.phase(System.currentTimeMillis());
        String match = now == Sun.Phase.NIGHT ? "night" : now == Sun.Phase.DAY ? "day" : "golden";
        String other = now == Sun.Phase.NIGHT ? "day" : "night";
        Assert.assertTrue(Sun.suits(match, now));
        Assert.assertFalse(Sun.suits(other, now));

        Backdrop b = new Backdrop(c);
        List<Backdrop.Wallpaper> walls = field(b, "walls");
        walls.clear();
        // fifteen photographs for the light outside, thirty-three for another
        for (int i = 0; i < 48; i++) {
            walls.add(new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/wall_" + i + ".jpg")
                    .put("mood", i < 15 ? match : other)));
        }
        c.getSharedPreferences("aura", Context.MODE_PRIVATE).edit()
                .remove("wall_deck").remove("wall_known").remove("wall_recent").commit();
        Method deal = Backdrop.class.getDeclaredMethod("deal");
        deal.setAccessible(true);

        Set<Integer> shown = new HashSet<>();
        for (int turn = 0; turn < 48; turn++) {
            int k = (Integer) deal.invoke(b);
            Assert.assertTrue("photograph " + k + " came back on turn " + turn + " before all 48 were shown", shown.add(k));
            if (turn < 15) Assert.assertTrue("the light's own photographs come first", k < 15);
            set(b, "current", newSlide(walls.get(k)));
        }
        Assert.assertEquals(48, shown.size());
    }

    @Test
    public void everySourceGetsOnePhotographEveryRun() {
        Assert.assertEquals("ten sources: one each, none waiting for another run", 10, Gallery.perRun(10, 48));
        Assert.assertEquals("a few sources keep the usual six", 6, Gallery.perRun(2, 48));
        Assert.assertEquals("an empty wall fills quicker", 12, Gallery.perRun(3, 0));
    }

    @Test
    public void wallKeepsRoomForEverySourceItHas() {
        Assert.assertEquals(48, Gallery.keep(1));
        Assert.assertEquals(48, Gallery.keep(6));
        Assert.assertEquals("ten sources: eight photographs each", 80, Gallery.keep(10));
        Assert.assertEquals("never past the ceiling", 96, Gallery.keep(20));
    }

    @Test
    public void aSceneAnimeBroughtNeverComesAgainThroughMovies() throws Exception {
        Assert.assertEquals("an:movie:129", Gallery.twin("tm:movie:129"));
        Assert.assertEquals("tm:tv:31910", Gallery.twin("an:tv:31910"));
        Assert.assertEquals("s:abc", Gallery.twin("s:abc"));

        Set<String> seen = new HashSet<>();
        seen.add("an:movie:129@/scene_a.jpg");
        seen.add("an:movie:129@fa77");
        JSONArray backdrops = new JSONArray()
                .put(new JSONObject().put("iso_639_1", JSONObject.NULL).put("width", 1920).put("height", 1080)
                        .put("file_path", "/scene_a.jpg").put("vote_average", 9.0).put("vote_count", 20));
        Assert.assertNull("Movies passes over the scene Anime already showed",
                Gallery.freshStill(backdrops, 1920, seen, "tm:movie:129"));
        JSONArray fanart = new JSONArray()
                .put(new JSONObject().put("id", "77").put("url", "https://assets.fanart.tv/fanart/a.jpg").put("likes", "3"));
        Assert.assertNull(Gallery.freshFanart(fanart, seen, "tm:movie:129"));
        Assert.assertEquals("both names count toward the title's scenes", 2, Gallery.stillsShown(seen, "tm:movie:129"));
        seen.add("an:movie:129");
        Assert.assertTrue("a title resting under one name rests under the other", Gallery.already(seen, "tm:movie:129", ""));
    }

    @Test
    public void pruneKeepsAsManyAsItIsAsked() throws Exception {
        File dir = new File(c.getCacheDir(), "wall_repeats_prune");
        Assert.assertTrue(dir.isDirectory() || dir.mkdirs());
        JSONArray index = new JSONArray();
        for (int i = 0; i < 90; i++) {
            File f = new File(dir, "g_" + i + ".jpg");
            Assert.assertTrue(f.isFile() || f.createNewFile());
            index.put(new JSONObject().put("id", "s:" + i).put("added", (long) i).put("path", f.getAbsolutePath()));
        }
        JSONArray kept = Gallery.prune(index, Collections.<String>emptySet(), Gallery.keep(10));
        Assert.assertEquals(80, kept.length());
        Assert.assertEquals("newest first", 89L, kept.getJSONObject(0).optLong("added"));
        Assert.assertFalse("the oldest leave the TV", new File(dir, "g_0.jpg").isFile());
        Assert.assertTrue(new File(dir, "g_10.jpg").isFile());
    }
}

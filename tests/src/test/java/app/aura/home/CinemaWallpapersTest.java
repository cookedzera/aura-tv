package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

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
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Movies & Shows and Anime on the wall: a scene with no words on it, wide enough for the TV, never
 * a dark, flat or soft frame; the film's own title logo in its caption; a kids' profile sees only
 * family films.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CinemaWallpapersTest {
    private Context c;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        Ui.init(c);
    }

    /** The profile in use is held statically: a kids' one left on would follow into the next test class. */
    @After
    public void tearDown() {
        Profiles.forget();
    }

    private static JSONObject still(String lang, int w, int h, double vote, String path) throws Exception {
        return new JSONObject().put("iso_639_1", lang == null ? JSONObject.NULL : lang)
                .put("width", w).put("height", h).put("vote_average", vote).put("vote_count", 10).put("file_path", path);
    }

    @Test
    public void onlyAWordlessSceneWideEnoughIsChosen() throws Exception {
        JSONArray b = new JSONArray()
                .put(still("en", 3840, 2160, 9.0, "/titled.jpg"))
                .put(still(null, 1280, 720, 8.0, "/small.jpg"))
                .put(still(null, 3000, 3000, 8.0, "/square.jpg"))
                .put(still(null, 1920, 1080, 5.2, "/ok.jpg"))
                .put(still(null, 3840, 2160, 6.0, "/best.jpg"));
        Assert.assertEquals("/best.jpg", Gallery.bestStill(b, 1920));
        Assert.assertNull("a TV wanting 2560 gets nothing narrower",
                Gallery.bestStill(new JSONArray().put(still(null, 1920, 1080, 9, "/ok.jpg")), 2560));
        Assert.assertNull("every picture with words on it is passed over",
                Gallery.bestStill(new JSONArray().put(still("en", 3840, 2160, 9, "/t.jpg")), 1920));
    }

    @Test
    public void theLogoIsAnEnglishPngElseTheTitlesOwnLanguage() throws Exception {
        JSONArray logos = new JSONArray()
                .put(new JSONObject().put("iso_639_1", "en").put("file_path", "/vector.svg").put("vote_average", 9))
                .put(new JSONObject().put("iso_639_1", "ja").put("file_path", "/ja.png").put("vote_average", 9))
                .put(new JSONObject().put("iso_639_1", "en").put("file_path", "/en.png").put("vote_average", 4));
        Assert.assertEquals("/en.png", Gallery.bestLogo(logos, "ja"));
        logos.remove(2);
        Assert.assertEquals("/ja.png", Gallery.bestLogo(logos, "ja"));
        Assert.assertNull("no logo in a language nobody here reads", Gallery.bestLogo(logos, "ko"));
    }

    private static Bitmap fill(int w, int h, PixelFn f) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) b.setPixel(x, y, f.at(x, y));
        return b;
    }

    private interface PixelFn {
        int at(int x, int y);
    }

    private static int grey(int v) {
        v = Math.max(0, Math.min(255, v));
        return 0xFF000000 | v << 16 | v << 8 | v;
    }

    @Test
    public void darkFlatOrSoftFramesAreTurnedAway() {
        Random r = new Random(7);
        // a lit, detailed scene: shapes and texture across the frame
        Bitmap good = fill(240, 135, (x, y) -> grey(40 + (x / 30 + y / 30) % 2 * 150 + r.nextInt(30)));
        Assert.assertTrue(Gallery.showable(good));
        Assert.assertFalse("near black", Gallery.showable(fill(240, 135, (x, y) -> grey(8 + r.nextInt(6)))));
        Assert.assertFalse("washed out", Gallery.showable(fill(240, 135, (x, y) -> grey(240 + r.nextInt(10)))));
        Assert.assertFalse("flat", Gallery.showable(fill(240, 135, (x, y) -> grey(128))));
        Assert.assertFalse("soft: a smooth ramp with no edges", Gallery.showable(fill(240, 135, (x, y) -> grey(20 + x * 200 / 240))));
    }

    @Test
    public void familyGenresAreKnown() throws Exception {
        Assert.assertTrue(Gallery.familyFriendly(new JSONArray("[16,10751]")));
        Assert.assertTrue(Gallery.familyFriendly(new JSONArray("[10762]")));
        Assert.assertFalse(Gallery.familyFriendly(new JSONArray("[28,53]")));
        Assert.assertFalse(Gallery.familyFriendly(null));
    }

    @Test
    public void theCaptionShowsTheFilmsLogoInPlaceOfItsName() throws Exception {
        File png = new File(c.getCacheDir(), "logo.png");
        Bitmap art = Bitmap.createBitmap(400, 120, Bitmap.Config.ARGB_8888);
        art.eraseColor(0xFFFFFFFF);
        try (FileOutputStream fo = new FileOutputStream(png)) {
            art.compress(Bitmap.CompressFormat.PNG, 100, fo);
        }
        Story story = new Story(c, new Backdrop(c));
        story.set(new Backdrop.Wallpaper(new JSONObject().put("place", "Dune: Part Two").put("line", "Trending this week")
                .put("license", "Images: TMDB").put("logo", png.getAbsolutePath())), false);
        Assert.assertEquals(View.VISIBLE, find(story, ImageView.class).getVisibility());
        Assert.assertEquals(View.GONE, text(story, "Dune: Part Two").getVisibility());

        story.set(new Backdrop.Wallpaper(new JSONObject().put("place", "Lake Bled")), false);
        Assert.assertEquals(View.GONE, find(story, ImageView.class).getVisibility());
        Assert.assertEquals(View.VISIBLE, text(story, "Lake Bled").getVisibility());
    }

    @Test
    public void aKidsProfileSeesOnlyFamilyFilms() throws Exception {
        Prefs.device(c).edit().putString("tmdb_key", "test").commit();
        Profiles.Profile kid = Profiles.add(c, "Kid");
        Profiles.setKids(c, kid.id, true);
        Profiles.use(c, kid.id);
        Gallery.applyPreset(c, "movies");
        File dir = new File(c.getFilesDir(), "gallery");
        Assert.assertTrue(dir.isDirectory() || dir.mkdirs());
        JSONArray index = new JSONArray();
        for (String name : new String[]{"family", "grown"}) {
            File f = new File(dir, "g" + name + ".jpg");
            Assert.assertTrue(f.isFile() || f.createNewFile());
            index.put(new JSONObject().put("id", "tm:movie:" + name).put("file", f.getName()).put("path", f.getAbsolutePath())
                    .put("place", name).put("grown", name.equals("grown")));
        }
        try (FileOutputStream fo = new FileOutputStream(new File(dir, "index.json"))) {
            fo.write(index.toString().getBytes("UTF-8"));
        }
        List<String> seen = new ArrayList<>();
        for (Backdrop.Wallpaper w : Gallery.walls(c)) seen.add(w.place);
        Assert.assertEquals(java.util.Collections.singletonList("family"), seen);
        Profiles.use(c, Profiles.MAIN);
    }

    @Test
    public void everySourceStartsOn() {
        for (String k : new String[]{Prefs.SRC_SPOTLIGHT, Prefs.SRC_BING, Prefs.SRC_WIKIMEDIA, Prefs.SRC_WALLHAVEN,
                Prefs.SRC_MUSEUM, Prefs.SRC_NASA, Prefs.SRC_EARTHVIEW, Prefs.SRC_MOVIES, Prefs.SRC_ANIME, Prefs.SRC_UNSPLASH}) {
            Assert.assertTrue(k, Prefs.on(c, k));
        }
        Assert.assertFalse("flyover speed stays as it was", Prefs.on(c, Prefs.AERIAL_SLOW));
    }

    @Test
    public void aLogoIsReadNoBiggerThanItsDrawn() throws Exception {
        File png = new File(c.getCacheDir(), "big_logo.png");
        Bitmap art = Bitmap.createBitmap(2400, 700, Bitmap.Config.ARGB_8888);
        art.eraseColor(0xFFFFFFFF);
        try (FileOutputStream fo = new FileOutputStream(png)) {
            art.compress(Bitmap.CompressFormat.PNG, 100, fo);
        }
        Bitmap small = Story.readLogo(png.getAbsolutePath(), 400, 300);
        Assert.assertEquals("exactly as wide as it's drawn", 400, small.getWidth());
        Assert.assertEquals(117, small.getHeight(), 1);
        // a square logo is held by the height
        Bitmap tall = Story.readLogo(png.getAbsolutePath(), 2000, 100);
        Assert.assertEquals(100, tall.getHeight());
        // a 4K TV's width is read close to whole, and nothing is enlarged
        Assert.assertEquals(1150, Story.readLogo(png.getAbsolutePath(), 1150, 900).getWidth());
        Assert.assertEquals(2400, Story.readLogo(png.getAbsolutePath(), 5000, 5000).getWidth());
        Assert.assertNull(Story.readLogo(new File(c.getCacheDir(), "none.png").getAbsolutePath(), 400, 300));
    }

    @Test
    public void cinemaLabelsAreOnlyWhereTrue() {
        long now = 1_765_200_000_000L; // 2025-12-08
        Assert.assertFalse("a 2024 film isn't now in cinemas", Gallery.fitsList(1, "2024-02-27", now));
        Assert.assertTrue(Gallery.fitsList(1, "2025-11-20", now));
        Assert.assertFalse("not out yet isn't in cinemas", Gallery.fitsList(1, "2026-03-01", now));
        Assert.assertTrue(Gallery.fitsList(2, "2026-03-01", now));
        Assert.assertFalse("already out isn't coming soon", Gallery.fitsList(2, "2025-10-01", now));
        Assert.assertFalse("no date, no claim", Gallery.fitsList(1, "", now));
        Assert.assertTrue("trending takes anything", Gallery.fitsList(0, "", now));
    }

    @Test
    public void theCaptionShadeFadesToNothingAtItsEdges() {
        // the top-right box on a 720p TV: 620 x 240 dp at 213 dpi
        View v = Story.corner(c, 1f, 0f);
        int w = 827, h = 320;
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, w, h);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        v.draw(new android.graphics.Canvas(out));
        Assert.assertTrue("darkest in its corner", android.graphics.Color.alpha(out.getPixel(w - 2, 1)) > 0x50);
        // at its foot under the clock, nothing left to end in a hard edge
        Assert.assertTrue("foot: " + Integer.toHexString(out.getPixel(w - 2, h - 1)), android.graphics.Color.alpha(out.getPixel(w - 2, h - 1)) < 6);
        Assert.assertTrue("far side", android.graphics.Color.alpha(out.getPixel(1, 1)) < 6);
    }

    private static <T extends View> T find(View v, Class<T> type) {
        if (type.isInstance(v)) return type.cast(v);
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                T t = find(((ViewGroup) v).getChildAt(i), type);
                if (t != null) return t;
            }
        }
        return null;
    }

    private static TextView text(View v, String s) {
        if (v instanceof TextView && s.contentEquals(((TextView) v).getText())) return (TextView) v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                TextView t = text(((ViewGroup) v).getChildAt(i), s);
                if (t != null) return t;
            }
        }
        return null;
    }

    /** A TV that updated keeps the job its old version made: one with older rules is made again. */
    @Test
    public void anOldWallpaperJobIsMadeAgainWithTodaysRules() {
        Context c = RuntimeEnvironment.getApplication();
        android.app.job.JobScheduler js = c.getSystemService(android.app.job.JobScheduler.class);
        js.cancelAll();
        js.schedule(new android.app.job.JobInfo.Builder(Daily.JOB_DAILY, new android.content.ComponentName(c, DailyJob.class))
                .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * 3_600_000L)
                .build());
        Assert.assertFalse(Daily.upToDate(Daily.waiting(js, Daily.JOB_DAILY)));
        Daily.schedule(c);
        android.app.job.JobInfo j = Daily.waiting(js, Daily.JOB_DAILY);
        Assert.assertNotNull(j);
        Assert.assertTrue("the job now waits for Wi-Fi and free storage", Daily.upToDate(j));
        Assert.assertEquals(6 * 3_600_000L, j.getIntervalMillis());
        // and one already up to date is left alone
        Daily.schedule(c);
        Assert.assertTrue(Daily.upToDate(Daily.waiting(js, Daily.JOB_DAILY)));
        js.cancelAll();
    }

    @Test
    public void aTitleBringsSeveralDifferentScenesThenRests() throws Exception {
        JSONArray b = new JSONArray()
                .put(still("en", 3840, 2160, 9.9, "/words.jpg"))
                .put(still(null, 1920, 1080, 9.0, "/a.jpg"))
                .put(still(null, 1920, 1080, 8.5, "/b.jpg"))
                .put(still(null, 1920, 1080, 8.0, "/c.jpg"))
                .put(still(null, 1920, 1080, 7.5, "/d.jpg"))
                .put(still(null, 1920, 1080, 7.0, "/e.jpg"))
                .put(still(null, 1920, 1080, 1.0, "/poor.jpg"));
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.Set<String> got = new java.util.HashSet<>();
        String id = "an:tv:42";
        for (int i = 0; i < 5; i++) {
            String s = Gallery.freshStill(b, 1920, seen, id);
            Assert.assertNotNull("a fresh scene while the best five aren't all shown", s);
            Assert.assertNotEquals("never a still with words on it", "/words.jpg", s);
            Assert.assertNotEquals("past the best five, none", "/poor.jpg", s);
            Assert.assertTrue("never the same scene twice", got.add(s));
            seen.add(id + "@" + s);
        }
        Assert.assertNull("every scene worth showing shown: the title rests", Gallery.freshStill(b, 1920, seen, id));
        Assert.assertNull("nothing wide enough on a 4K TV", Gallery.freshStill(b, 2560, new java.util.HashSet<>(), id));
    }

    /** fanart.tv's answer for a film, as its v3 API gives it (likes and ids as strings). */
    private static final String FANART_MOVIE = "{\"name\":\"Dune\",\"tmdb_id\":\"438631\","
            + "\"moviebackground\":["
            + "{\"id\":\"101\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/moviebackground/dune-a.jpg\",\"lang\":\"\",\"likes\":\"9\"},"
            + "{\"id\":\"102\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/moviebackground/dune-b.jpg\",\"lang\":\"\",\"likes\":\"7\"},"
            + "{\"id\":\"103\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/moviebackground/dune-c.jpg\",\"lang\":\"00\",\"likes\":\"5\"},"
            + "{\"id\":\"104\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/moviebackground/dune-d.jpg\",\"lang\":\"\",\"likes\":\"3\"},"
            + "{\"id\":\"105\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/moviebackground/dune-e.jpg\",\"lang\":\"\",\"likes\":\"2\"},"
            + "{\"id\":\"106\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/moviebackground/dune-f.jpg\",\"lang\":\"\",\"likes\":\"0\"},"
            + "{\"id\":\"\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/moviebackground/no-id.jpg\",\"likes\":\"99\"},"
            + "{\"id\":\"107\",\"url\":\"http://assets.fanart.tv/fanart/movies/438631/moviebackground/plain-http.jpg\",\"likes\":\"99\"}],"
            + "\"hdmovielogo\":["
            + "{\"id\":\"201\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/hdmovielogo/dune-fr.png\",\"lang\":\"fr\",\"likes\":\"40\"},"
            + "{\"id\":\"202\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/hdmovielogo/dune-en-low.png\",\"lang\":\"en\",\"likes\":\"1\"},"
            + "{\"id\":\"203\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/hdmovielogo/dune-en.png\",\"lang\":\"en\",\"likes\":\"12\"},"
            + "{\"id\":\"204\",\"url\":\"https://assets.fanart.tv/fanart/movies/438631/hdmovielogo/dune-en.jpg\",\"lang\":\"en\",\"likes\":\"80\"}]}";

    @Test
    public void fanartBackgroundsComeAmongTheMostLikedAndNeverTwice() throws Exception {
        JSONArray b = new JSONObject(FANART_MOVIE).getJSONArray("moviebackground");
        java.util.Set<String> seen = new java.util.HashSet<>();
        String id = "tm:movie:438631";
        java.util.Set<String> got = new java.util.HashSet<>();
        for (int i = 0; i < 5; i++) {
            JSONObject f = Gallery.freshFanart(b, seen, id);
            Assert.assertNotNull("a background not yet shown", f);
            String fid = f.getString("id");
            Assert.assertTrue("only the five most liked, with an id and an https address: " + fid,
                    java.util.Arrays.asList("101", "102", "103", "104", "105").contains(fid));
            Assert.assertTrue("never the same background twice", got.add(fid));
            Assert.assertTrue(f.getString("url").startsWith("https://assets.fanart.tv/fanart/"));
            seen.add(id + "@fa" + fid);
        }
        Assert.assertNull("every background worth showing shown: none left", Gallery.freshFanart(b, seen, id));
        Assert.assertNull("no backgrounds, nothing", Gallery.freshFanart(null, new java.util.HashSet<>(), id));
        // fanart's keys look like a still's, so a title's fanart and TMDB scenes count together
        Assert.assertTrue((id + "@fa101").startsWith(id + "@"));
    }

    @Test
    public void fanartLogoIsTheMostLikedEnglishPng() throws Exception {
        JSONArray l = new JSONObject(FANART_MOVIE).getJSONArray("hdmovielogo");
        Assert.assertEquals("https://assets.fanart.tv/fanart/movies/438631/hdmovielogo/dune-en.png", Gallery.fanartLogo(l, "en"));
        JSONArray fr = new JSONArray().put(l.getJSONObject(0));
        Assert.assertEquals("the title's own language when there's no English one",
                "https://assets.fanart.tv/fanart/movies/438631/hdmovielogo/dune-fr.png", Gallery.fanartLogo(fr, "fr"));
        Assert.assertNull("not some other language", Gallery.fanartLogo(fr, "ja"));
        Assert.assertNull(Gallery.fanartLogo(null, "en"));
    }

    @Test
    public void fanartIsAskedOnlyWithAKeyAndPersonalKeysRideBesideTheProjectOne() {
        Assert.assertTrue("no key at all: fanart.tv is skipped", Gallery.fanartHeaders("", "").isEmpty());
        Assert.assertTrue(Gallery.fanartHeaders(null, " ").isEmpty());
        Assert.assertEquals(java.util.Arrays.asList("api-key", "proj"), Gallery.fanartHeaders("proj", ""));
        Assert.assertEquals(java.util.Arrays.asList("api-key", "proj", "client-key", "mine"), Gallery.fanartHeaders("proj", " mine "));
        Assert.assertEquals("a personal key alone signs as the api-key", java.util.Arrays.asList("api-key", "mine"), Gallery.fanartHeaders("", "mine"));
        Assert.assertEquals("https://assets.fanart.tv/preview/movies/1/moviebackground/a.jpg",
                Gallery.fanartPreview("https://assets.fanart.tv/fanart/movies/1/moviebackground/a.jpg"));
    }
}

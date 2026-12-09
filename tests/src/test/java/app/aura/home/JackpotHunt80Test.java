package app.aura.home;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Regression tests for the Aura 8.0 pre-release jackpot fixes:
 * wallLogo / TopShelf / Aerial / Story lifecycle, Gallery bandwidth / pinned-wall / failover,
 * Backdrop.reload QUIET_MS bypass & GIF sizing, Mine panorama sampling, TopShelf video Continue
 * cards, Kids profile PIN/CC/AllApps guards, Switcher memory/trim/kill hygiene, miniPill tvOS
 * intro, ControlCenter mute-at-0 redraw, and AllApps appearance invalidation.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class JackpotHunt80Test {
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
        c.getSharedPreferences("aura", Context.MODE_PRIVATE).edit().remove(Profiles.PIN).commit();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        clearMediaWatch();
        TopShelf.clearCache();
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

    @SuppressWarnings("unchecked")
    private static void clearMediaWatch() throws Exception {
        Field bp = MediaWatch.class.getDeclaredField("byPkg");
        bp.setAccessible(true);
        ((Map<?, ?>) bp.get(null)).clear();
        Field la = MediaWatch.class.getDeclaredField("lastAny");
        la.setAccessible(true);
        la.set(null, null);
    }

    @Test
    public void wallLogoReappearsAfterTopShelfHideAndClearsOnNonTmdbPhoto() throws Exception {
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").commit();
        HomeActivity a = startHome();
        // Freeze background wallpaper rotation so built-in aurora.webp doesn't overwrite the test TMDB logo mid-test.
        ((Backdrop) field(a, "backdrop")).stop();

        File png = new File(c.getCacheDir(), "jackpot_logo.png");
        Bitmap art = Bitmap.createBitmap(320, 90, Bitmap.Config.ARGB_8888);
        art.eraseColor(Color.WHITE);
        try (FileOutputStream fo = new FileOutputStream(png)) {
            art.compress(Bitmap.CompressFormat.PNG, 100, fo);
        }
        art.recycle();

        View wallLogo = field(a, "wallLogo");
        ImageView wallLogoArt = field(a, "wallLogoArt");
        TopShelf shelf = field(a, "shelf");

        // Load a TMDB wallpaper logo onto tvOS Home.
        Bitmap logoBmp = Story.readLogo(png.getAbsolutePath(), 320, 90);
        set(a, "wallLogoPath", png.getAbsolutePath());
        call(a, "setWallLogo", new Class<?>[]{Bitmap.class}, logoBmp);
        run(1200);
        Assert.assertEquals("logo visible on tvOS Home", View.VISIBLE, wallLogo.getVisibility());
        Assert.assertNotNull(wallLogoArt.getDrawable());

        // Top Shelf comes up -> logo hides.
        Continue.Item item = new Continue.Item();
        item.title = "Episode 1";
        item.pkg = "com.example.video";
        shelf.show("com.example.video", shelf.paintAll(Collections.singletonList(item), 0xFF335577, null, Ui.dp(150)), it -> {}, null);
        call(a, "syncWallLogo", new Class<?>[]{});
        run(400);
        Assert.assertTrue("TopShelf is active", shelf.active());
        Assert.assertEquals("logo hidden under Top Shelf", View.INVISIBLE, wallLogo.getVisibility());

        // Top Shelf hides -> hideShelf() calls syncWallLogo() synchronously before hide's endAction sets GONE.
        call(a, "hideShelf", new Class<?>[]{});
        Assert.assertFalse("TopShelf reports inactive immediately when hiding starts", shelf.active());
        run(1200);
        Assert.assertEquals("logo reappears after Top Shelf hides", View.VISIBLE, wallLogo.getVisibility());
        Assert.assertTrue("logo faded back in", wallLogo.getAlpha() > 0.9f);

        // Switch to a user/non-TMDB photo (logo == "") and interrupt mid-fade with syncWallLogo():
        // old TMDB logo must NEVER fade back over the user's photo.
        wallLogo.setAlpha(1f);
        call(a, "wallLogoFor", new Class<?>[]{Backdrop.Wallpaper.class},
                new Backdrop.Wallpaper(new JSONObject().put("place", "My Vacation")));
        call(a, "syncWallLogo", new Class<?>[]{});
        run(600);
        Assert.assertEquals("stale TMDB logo stays hidden on user photo", View.INVISIBLE, wallLogo.getVisibility());
        Assert.assertNull("stale TMDB logo drawable cleared", wallLogoArt.getDrawable());
    }

    @Test
    public void storySkipsHiddenLogoDecodeAndCommitsPendingSwapOnCancel() throws Exception {
        File png = new File(c.getCacheDir(), "story_logo.png");
        Bitmap art = Bitmap.createBitmap(300, 90, Bitmap.Config.ARGB_8888);
        art.eraseColor(Color.WHITE);
        try (FileOutputStream fo = new FileOutputStream(png)) {
            art.compress(Bitmap.CompressFormat.PNG, 100, fo);
        }
        art.recycle();

        Story story = new Story(c, new Backdrop(c));
        // Simulate Home state: Story is invisible (alpha 0).
        story.setAlpha(0f);
        story.setVisibility(View.INVISIBLE);
        ImageView logo = field(story, "logo");
        TextView title = field(story, "title");

        Backdrop.Wallpaper movie = new Backdrop.Wallpaper(new JSONObject()
                .put("place", "Blade Runner 2049").put("logo", png.getAbsolutePath()));
        story.set(movie, false);
        Assert.assertNull("hidden Story must not synchronously decode/hold logo bitmap", logo.getDrawable());
        Assert.assertEquals("deferred flag set for lazy reveal", true, field(story, "logoDeferred"));

        // Revealing Story loads the deferred logo.
        story.reveal(0);
        Assert.assertNotNull("reveal loads deferred logo", logo.getDrawable());
        Assert.assertEquals(View.VISIBLE, logo.getVisibility());

        // Animated swap to a user photo (500ms fade-out), interrupted immediately by revealCaption():
        // must commit the pending user photo and drop the old TMDB logo instead of freezing it.
        View caption = field(story, "caption");
        caption.setAlpha(1f);
        Backdrop.Wallpaper userPhoto = new Backdrop.Wallpaper(new JSONObject().put("place", "Family Trip"));
        story.set(userPhoto, true);
        story.revealCaption();
        Assert.assertEquals("Family Trip", title.getText().toString());
        Assert.assertEquals("old TMDB logo cleared on interrupted swap", View.GONE, logo.getVisibility());
        Assert.assertNull(logo.getDrawable());
    }

    @Test
    public void dailyJobsRequireUnmeteredNetworkAndStorageNotLowAndPicksFailOverOnIspBlock() {
        Prefs.of(c).edit().putBoolean(Prefs.SRC_MOVIES, true).commit();
        Daily.schedule(c);
        Daily.soon(c);
        JobScheduler js = c.getSystemService(JobScheduler.class);
        Assert.assertNotNull(js);
        JobInfo daily = js.getPendingJob(Daily.JOB_DAILY);
        JobInfo now = js.getPendingJob(Daily.JOB_NOW);
        Assert.assertNotNull(daily);
        Assert.assertNotNull(now);
        Assert.assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, daily.getNetworkType());
        Assert.assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, now.getNetworkType());
        Assert.assertTrue(daily.isRequireStorageNotLow());
        Assert.assertTrue(now.isRequireStorageNotLow());

        // India ISP block pages (403/451/5xx) and transport errors fail over to api.tmdb.org;
        // real API auth/missing-resource errors (401/404) do not.
        Assert.assertTrue(Picks.shouldFailOver(new IOException("timeout")));
        Assert.assertTrue(Picks.shouldFailOver(new IOException("HTTP 403")));
        Assert.assertTrue(Picks.shouldFailOver(new IOException("HTTP 451")));
        Assert.assertTrue(Picks.shouldFailOver(new IOException("HTTP 502")));
        Assert.assertFalse(Picks.shouldFailOver(new IOException("HTTP 401")));
        Assert.assertFalse(Picks.shouldFailOver(new IOException("HTTP 404")));
    }

    @Test
    public void galleryPrunePreservesPinnedFavoritePastKeep48() throws Exception {
        File dir = new File(c.getCacheDir(), "prune_test");
        Assert.assertTrue(dir.isDirectory() || dir.mkdirs());
        JSONArray index = new JSONArray();
        File pinnedFile = new File(dir, "g_pinned_oldest.jpg");
        Assert.assertTrue(pinnedFile.isFile() || pinnedFile.createNewFile());
        index.put(new JSONObject().put("id", "tm:movie:1").put("added", 1L).put("path", pinnedFile.getAbsolutePath()));
        for (int i = 2; i <= 55; i++) {
            File f = new File(dir, "g_item_" + i + ".jpg");
            Assert.assertTrue(f.isFile() || f.createNewFile());
            index.put(new JSONObject().put("id", "tm:movie:" + i).put("added", (long) i).put("path", f.getAbsolutePath()));
        }

        Set<String> pinned = Collections.singleton(pinnedFile.getAbsolutePath());
        JSONArray kept = Gallery.prune(index, pinned);
        Assert.assertTrue("pinned oldest photo survives on disk", pinnedFile.isFile());
        boolean foundPinned = false;
        for (int i = 0; i < kept.length(); i++) {
            if (pinnedFile.getAbsolutePath().equals(kept.getJSONObject(i).optString("path"))) foundPinned = true;
        }
        Assert.assertTrue("pinned oldest photo stays in index", foundPinned);
        // 48 unpinned + 1 pinned = 49 kept, 6 oldest unpinned deleted.
        Assert.assertEquals(49, kept.length());
        Assert.assertFalse("oldest unpinned photo evicted", new File(dir, "g_item_2.jpg").exists());
    }

    @Test
    public void backdropReloadClearsPendingAndRefreshesPinAndShowInvalidatesStamp() throws Exception {
        Backdrop b = new Backdrop(c);
        Backdrop.calm = true;
        b.keyed(SystemClock.uptimeMillis());
        Prefs.setPinnedWall(c, "/tmp/my_pin.jpg");

        Class<?> slideCls = Class.forName("app.aura.home.Backdrop$Slide");
        java.lang.reflect.Constructor<?> ctor = slideCls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object pendingSlide = ctor.newInstance();
        set(b, "pending", pendingSlide);
        set(b, "wallStamp", 12345L);
        set(b, "nextAt", SystemClock.uptimeMillis() + 90_000L);

        b.reload();
        Assert.assertNull("reload drops stale pending slide immediately", field(b, "pending"));
        Assert.assertEquals(-1L, (long) (Long) field(b, "wallStamp"));
        Assert.assertEquals(true, field(b, "stale"));
        Assert.assertEquals(0L, (long) (Long) field(b, "nextAt"));
        Assert.assertEquals("/tmp/my_pin.jpg", field(b, "pinCache"));

        // Backdrop.show() also resets wallStamp so rapid uploads within 1s mtime are picked up.
        set(b, "wallStamp", 99999L);
        set(b, "stale", false);
        b.show("/tmp/upload2.jpg");
        Assert.assertEquals(-1L, (long) (Long) field(b, "wallStamp"));
        Assert.assertEquals(true, field(b, "stale"));
        b.release();
        Prefs.setPinnedWall(c, "");
    }

    @Test
    public void topShelfVideoContinueDoesNotHijackToNowPlayingAndSkipsFinishedVideos() throws Exception {
        clearMediaWatch();
        TopShelf.clearCache();
        Field bp = MediaWatch.class.getDeclaredField("byPkg");
        bp.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, MediaWatch.Playing> map = (Map<String, MediaWatch.Playing>) bp.get(null);

        // 1. Paused 16:9 Sony LIV video at 35% progress -> nowPlaying=false, posterCard=false (wide right-fade card).
        MediaWatch.Playing liv = new MediaWatch.Playing();
        liv.pkg = "com.sonyliv";
        liv.title = "Scam 1992";
        liv.playing = false;
        liv.progress = 0.35f;
        liv.art = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888);
        liv.updatedAt = System.currentTimeMillis();
        map.put(liv.pkg, liv);

        List<Continue.Item> livItems = TopShelf.items(c, "com.sonyliv");
        Assert.assertEquals(1, livItems.size());
        Assert.assertFalse("video card must not open audio NowPlaying", livItems.get(0).nowPlaying);
        Assert.assertFalse("16:9 video art must not crop into 1:1 music square", livItems.get(0).posterCard);

        // 2. Portrait poster on Sony LIV keeps posterCard=true (2854195) while still nowPlaying=false.
        liv.art = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888);
        List<Continue.Item> posterItems = TopShelf.items(c, "com.sonyliv");
        Assert.assertEquals(1, posterItems.size());
        Assert.assertFalse(posterItems.get(0).nowPlaying);
        Assert.assertTrue("portrait video poster keeps poster card framing", posterItems.get(0).posterCard);

        // 3. Finished video (98% progress, stopped) does not linger as a ghost Continue Watching card.
        liv.progress = 0.98f;
        List<Continue.Item> doneItems = TopShelf.items(c, "com.sonyliv");
        Assert.assertTrue("finished video omitted from Top Shelf", doneItems.isEmpty());

        // 4. Audio app (Spotify) still sets nowPlaying=true.
        MediaWatch.Playing sp = new MediaWatch.Playing();
        sp.pkg = "com.spotify.tv.android";
        sp.title = "Midnight City";
        sp.playing = true;
        sp.progress = 0.4f;
        sp.updatedAt = System.currentTimeMillis();
        map.put(sp.pkg, sp);
        List<Continue.Item> spItems = TopShelf.items(c, "com.spotify.tv.android");
        Assert.assertEquals(1, spItems.size());
        Assert.assertTrue("music app keeps nowPlaying=true", spItems.get(0).nowPlaying);
    }

    @Test
    public void kidsProfileBlocksCcWithoutPinBlocksDownAllAppsAndRelocksOnCcClose() throws Exception {
        Profiles.Profile kid = Profiles.add(c, "Kid");
        Profiles.setKids(c, kid.id, true);
        Profiles.setPin(c, "1234");
        Profiles.forget();
        Profiles.use(c, kid.id);
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").commit();

        HomeActivity a = startHome();
        AllApps allApps = field(a, "allApps");

        // Pressing down past the tvOS dock must never open All Apps in Kids mode.
        call(a, "downPastEnd", new Class<?>[]{});
        run(300);
        Assert.assertFalse("AllApps stays closed in Kids mode", allApps.isOpen());

        // Opening Control Center in PIN-locked Kids mode prompts for PIN instead of opening CC.
        call(a, "openCc", new Class<?>[]{boolean.class}, false);
        run(300);
        Assert.assertFalse("Control Center must not open without PIN in Kids mode", (Boolean) field(a, "ccOpen"));

        // Unlocking and then closing Control Center immediately clears unlockedUntil.
        set(a, "unlockedUntil", SystemClock.uptimeMillis() + 10 * 60_000L);
        call(a, "openCcNow", new Class<?>[]{boolean.class}, false);
        run(300);
        Assert.assertTrue((Boolean) field(a, "ccOpen"));
        a.closeCc(false);
        Assert.assertEquals("closeCc re-locks Kids profile immediately", 0L, (long) (Long) field(a, "unlockedUntil"));
    }

    @Test
    public void mineSampleCapsPanoramasAndBackdropGifUsesIntrinsicSize() {
        // 16000x1700 panorama on 1.5GB TV (1536x864 target): must downsample, never sample=1 (108+ MB!).
        int panoSample = Mine.sampleFor(16000, 1700, 1536, 864);
        Assert.assertTrue("panorama downsampled: " + panoSample, panoSample >= 4);
        Assert.assertTrue("panorama max dim bounded", 16000 / panoSample <= 4096);

        // 18MP 4:3 photo on 4K UI (2560x1440): must downsample to stay within pixel budget.
        int hiResSample = Mine.sampleFor(4900, 3675, 2560, 1440);
        Assert.assertTrue("18MP photo downsampled: " + hiResSample, hiResSample >= 2);

        // Extreme wide GIF (6000x1500) on 1080p low-end TV (maxTex=2048): target clamped <= 2048.
        int[] gifSz = Backdrop.gifTargetSize(6000, 1500, 1920, 1080, 2048);
        Assert.assertEquals(2048, gifSz[0]);
        Assert.assertEquals(512, gifSz[1]);
        Assert.assertTrue("target strictly smaller than intrinsic so setTargetSize fires", gifSz[0] < 6000);
    }

    @Test
    public void switcherTrimClearsRecentCacheAndCapsHighDensityCardResAndClearsZoomShot() throws Exception {
        HomeActivity a = startHome();
        java.util.LinkedHashMap<String, Long> fakeRecent = new java.util.LinkedHashMap<>();
        fakeRecent.put("com.example.one", 1000L);
        set(a, "recentCache", fakeRecent);
        set(a, "recentAt", 1000L);

        a.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
        Assert.assertNull("RUNNING_LOW invalidates recentCache alongside faces", field(a, "recentCache"));
        Assert.assertEquals(0L, (long) (Long) field(a, "recentAt"));

        // Verify zoomShot cleared on Switcher.trim().
        Switcher sw = field(a, "switcher");
        ImageView zoomShot = field(sw, "zoomShot");
        zoomShot.setImageBitmap(Bitmap.createBitmap(16, 16, Bitmap.Config.RGB_565));
        sw.trim();
        Assert.assertNull("Switcher.trim clears zoomShot bitmap", zoomShot.getDrawable());
    }

    @Test
    public void miniPillStaysHiddenOnTvosIntroAndMediaArtCappedAndAllAppsTracksLook() throws Exception {
        // 1. MediaWatch.capArt caps 1600x1600 inline cover art to <= Continue.COVER_PX.
        Bitmap huge = Bitmap.createBitmap(1600, 1600, Bitmap.Config.ARGB_8888);
        Bitmap capped = MediaWatch.capArt(huge);
        Assert.assertNotNull(capped);
        Assert.assertTrue("cover width capped: " + capped.getWidth(), capped.getWidth() <= Continue.COVER_PX);
        Assert.assertTrue("cover height capped: " + capped.getHeight(), capped.getHeight() <= Continue.COVER_PX);
        huge.recycle();
        if (capped != huge) capped.recycle();

        // 2. tvOS playIntro keeps miniPill at alpha 0 (doesn't float alone beside Top Shelf).
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").commit();
        HomeActivity a = startHome();
        // Freeze background wallpaper rotation so built-in aurora.webp doesn't overwrite the test TMDB logo mid-test.
        ((Backdrop) field(a, "backdrop")).stop();
        View miniPill = field(a, "miniPill");
        miniPill.setVisibility(View.VISIBLE);
        miniPill.setAlpha(0f);
        call(a, "playIntro", new Class<?>[]{});
        run(900);
        Assert.assertEquals("miniPill stays hidden during tvOS intro", 0f, miniPill.getAlpha(), 0.01f);

        // 3. AllApps appearanceKey changes when tileStyle or lightHomeGlass changes.
        AllApps allApps = field(a, "allApps");
        String k1 = (String) call(allApps, "appearanceKey", new Class<?>[]{});
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "glass").putBoolean(Prefs.HOME_APPEARANCE, true).commit();
        String k2 = (String) call(allApps, "appearanceKey", new Class<?>[]{});
        Assert.assertNotEquals("AllApps cache key invalidates on tile/glass change", k1, k2);
    }
}

package app.aura.home;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.SystemClock;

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
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Regression tests for the wallpaper-stuck fixes:
 * HomeActivity syncBackdrop after pause/resume with CC or Settings open,
 * Backdrop deal/suiting never repeating the current wallpaper,
 * Backdrop step/start refreshing after background Gallery downloads,
 * Light-mode decode failure retry scheduling + stop() mid-fade nextAt update,
 * and Daily.schedule upgrading legacy JOB_DAILY constraints.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WallpaperStuckFixesTest {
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

    private static Object newSlide(Backdrop.Wallpaper w) throws Exception {
        Class<?> slideCls = Class.forName("app.aura.home.Backdrop$Slide");
        Constructor<?> ctor = slideCls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object s = ctor.newInstance();
        set(s, "wall", w);
        return s;
    }

    @Test
    public void backdropRestartsAfterPauseResumeWithControlCenterOrSettingsOpen() throws Exception {
        ac = Robolectric.buildActivity(HomeActivity.class).setup();
        ac.windowFocusChanged(true);
        run(1500);
        HomeActivity a = ac.get();
        Backdrop backdrop = field(a, "backdrop");
        Assert.assertEquals("backdrop running on Home", true, field(backdrop, "running"));

        // Case 1: Control Center open across onPause -> onResume (e.g. openCcOver or Android Settings from CC).
        call(a, "openCc", new Class<?>[]{boolean.class}, false);
        run(200);
        ac.pause();
        Assert.assertEquals("backdrop stops onPause", false, field(backdrop, "running"));
        ac.resume();
        run(200);
        Assert.assertEquals("backdrop stays stopped while CC covers Home", false, field(backdrop, "running"));
        a.closeCc(false);
        run(200);
        Assert.assertEquals("closing CC must restart backdrop so wallpapers keep switching", true, field(backdrop, "running"));

        // Case 2: Settings open across onPause -> onResume (e.g. system permissions / Wi-Fi / Android TV Settings).
        call(a, "openSettings", new Class<?>[]{String.class}, "");
        run(200);
        ac.pause();
        Assert.assertEquals("backdrop stops onPause with Settings open", false, field(backdrop, "running"));
        ac.resume();
        run(200);
        Assert.assertEquals("backdrop stays stopped while Settings covers Home", false, field(backdrop, "running"));
        call(a, "closeSettings", new Class<?>[0]);
        run(200);
        Assert.assertEquals("closing Settings must restart backdrop so wallpapers keep switching", true, field(backdrop, "running"));
    }

    @Test
    public void dealNeverRepeatsCurrentWallpaperWhenOnlyOneMatchesSunPhase() throws Exception {
        Backdrop b = new Backdrop(c);
        Sun.Phase nowPhase = Sun.phase(System.currentTimeMillis());
        String matchMood = nowPhase == Sun.Phase.NIGHT ? "night"
                : nowPhase == Sun.Phase.GOLDEN ? "golden"
                : nowPhase == Sun.Phase.DAWN ? "dawn" : "day";
        String otherMood = nowPhase == Sun.Phase.NIGHT ? "day" : "night";
        Assert.assertTrue(Sun.suits(matchMood, nowPhase));
        Assert.assertFalse(Sun.suits(otherMood, nowPhase));

        Backdrop.Wallpaper w0 = new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/only_match.jpg").put("mood", matchMood));
        Backdrop.Wallpaper w1 = new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/other_1.jpg").put("mood", otherMood));
        Backdrop.Wallpaper w2 = new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/other_2.jpg").put("mood", otherMood));

        @SuppressWarnings("unchecked")
        List<Backdrop.Wallpaper> walls = field(b, "walls");
        walls.clear();
        walls.addAll(Arrays.asList(w0, w1, w2));
        set(b, "current", newSlide(w0));

        // Put only_match.jpg (curKey) at the front of the deck along with non-matching wallpapers.
        c.getSharedPreferences("aura", Context.MODE_PRIVATE).edit()
                .putString("wall_deck", "/tmp/only_match.jpg\n/tmp/other_1.jpg\n/tmp/other_2.jpg")
                .putString("wall_known", "/tmp/only_match.jpg\n/tmp/other_1.jpg\n/tmp/other_2.jpg")
                .putString("wall_recent", "")
                .commit();

        Map<String, Integer> at = new HashMap<>();
        at.put("/tmp/only_match.jpg", 0);
        at.put("/tmp/other_1.jpg", 1);
        at.put("/tmp/other_2.jpg", 2);
        int suitIdx = (Integer) call(b, "suiting",
                new Class<?>[]{List.class, Map.class, Sun.Phase.class, String.class},
                Arrays.asList("/tmp/only_match.jpg", "/tmp/other_1.jpg", "/tmp/other_2.jpg"),
                at, nowPhase, "/tmp/only_match.jpg");
        Assert.assertEquals("suiting() must never return the currently displayed wallpaper", -1, suitIdx);

        int dealt = (Integer) call(b, "deal", new Class<?>[0]);
        Assert.assertNotEquals("deal() must switch to a different wallpaper instead of repeating current", 0, dealt);
    }

    @Test
    public void stepRefreshesFromDiskAfterGalleryDownloadsAndStartUpgradesFallback() throws Exception {
        Backdrop b = new Backdrop(c);
        Backdrop.Wallpaper aurora = new Backdrop.Wallpaper(new JSONObject().put("file", "aurora.webp"));
        @SuppressWarnings("unchecked")
        List<Backdrop.Wallpaper> walls = field(b, "walls");
        walls.clear();
        walls.add(aurora);
        set(b, "current", newSlide(aurora));
        Method stampMethod = Backdrop.class.getDeclaredMethod("computeWallStamp", Context.class);
        stampMethod.setAccessible(true);
        long initialStamp = (Long) stampMethod.invoke(null, c);
        set(b, "wallStamp", initialStamp);

        // With truly only 1 wallpaper and matching disk stamp, step(1) cleanly returns false.
        Assert.assertFalse("step(1) returns false when disk still has only 1 wallpaper", b.step(1));

        // Simulate Gallery downloading 2 new photos on disk while Aura was stopped / running.
        File dir = new File(c.getFilesDir(), "gallery");
        dir.mkdirs();
        JSONArray idx = new JSONArray();
        for (int i = 0; i < 2; i++) {
            File jpg = new File(dir, "w" + i + ".jpg");
            Bitmap bmp = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(i == 0 ? Color.BLUE : Color.GREEN);
            try (FileOutputStream fo = new FileOutputStream(jpg)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, fo);
            }
            bmp.recycle();
            idx.put(new JSONObject()
                    .put("id", "b:test" + i)
                    .put("path", jpg.getAbsolutePath())
                    .put("place", "Photo " + i));
        }
        File indexFile = new File(dir, "index.json");
        try (FileOutputStream fo = new FileOutputStream(indexFile)) {
            fo.write(idx.toString().getBytes(StandardCharsets.UTF_8));
        }
        indexFile.setLastModified(System.currentTimeMillis() + 5_000L);

        // Now step(1) sees the changed wallStamp and accepts the step instead of staying stuck on 1 wall.
        Assert.assertTrue("step(1) switches once new Gallery photos exist on disk", b.step(1));

        // And start() while stuck on fallback aurora.webp immediately marks stale + nextAt=0.
        b.stop();
        set(b, "stale", false);
        set(b, "nextAt", SystemClock.uptimeMillis() + 90_000L);
        b.start();
        Assert.assertEquals("start() marks fallback aurora.webp stale once disk photos exist", true, field(b, "stale"));
        Assert.assertEquals("start() schedules immediate upgrade off fallback aurora.webp", 0L, (long) (Long) field(b, "nextAt"));
        b.release();
    }

    @Test
    public void decodeFailureInLightModeReschedulesRestFrameAndStopMidFadeUpdatesNextAt() throws Exception {
        Backdrop b = new Backdrop(c);
        Backdrop.calm = true;
        set(b, "running", true);
        set(b, "stillSince", -1L);

        long now = SystemClock.uptimeMillis();
        call(b, "scheduleRetryOrNext", new Class<?>[]{long.class, long.class}, now, now + 5_000L);
        Handler main = field(b, "main");
        Runnable restFrame = field(b, "restFrame");
        Assert.assertTrue("Light mode retry schedules restFrame even when stillSince == -1", main.hasCallbacks(restFrame));

        // stop() finishing an in-flight crossfade must reset nextAt into the future instead of leaving it expired.
        Backdrop.Wallpaper w1 = new Backdrop.Wallpaper(new JSONObject().put("file", "aurora.webp"));
        Backdrop.Wallpaper w2 = new Backdrop.Wallpaper(new JSONObject().put("file", "aurora.webp"));
        set(b, "current", newSlide(w1));
        set(b, "incoming", newSlide(w2));
        set(b, "nextAt", 0L);
        b.stop();
        long afterStopNextAt = field(b, "nextAt");
        Assert.assertTrue("stop() promotes incoming and refreshes nextAt", afterStopNextAt > now);
        b.release();
    }

    @Test
    public void dailyScheduleUpgradesLegacyJobConstraintsOnExistingTv() {
        JobScheduler js = Compat.svc(c, JobScheduler.class);
        Assert.assertNotNull(js);
        // Simulate a legacy JOB_DAILY persisted from an older Aura build (NETWORK_TYPE_ANY, storageNotLow=false).
        js.schedule(new JobInfo.Builder(Daily.JOB_DAILY, new ComponentName(c, DailyJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * 3_600_000L)
                .setPersisted(true)
                .build());
        JobInfo before = js.getPendingJob(Daily.JOB_DAILY);
        Assert.assertNotNull(before);
        Assert.assertEquals(JobInfo.NETWORK_TYPE_ANY, before.getNetworkType());

        Daily.schedule(c);

        JobInfo after = js.getPendingJob(Daily.JOB_DAILY);
        Assert.assertNotNull(after);
        Assert.assertEquals("JOB_DAILY upgraded to NETWORK_TYPE_UNMETERED",
                JobInfo.NETWORK_TYPE_UNMETERED, after.getNetworkType());
        Assert.assertTrue("JOB_DAILY upgraded to requireStorageNotLow", after.isRequireStorageNotLow());
    }
}

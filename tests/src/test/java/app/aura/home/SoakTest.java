package app.aura.home;

import android.app.AlarmManager;
import android.app.Application;
import android.app.job.JobScheduler;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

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
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.robolectric.Shadows.shadowOf;

/**
 * Standby, cold-boot, OOM recovery, memory trim, and soak stability tests.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SoakTest {
    private Application app;
    private Context c;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        c = app;
        ReflectionHelpers.setStaticField(HomeKeys.class, "running", null);
        ReflectionHelpers.setStaticField(HomeKeys.class, "heals", 0);
        ReflectionHelpers.setStaticField(HomeKeys.class, "healAt", 0L);
        ReflectionHelpers.setStaticField(HomeKeys.class, "offAt", 0L);
        ReflectionHelpers.setStaticField(HomeActivity.class, "liveHome", null);
        HomeKeys.live = false;
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putString("set_light", "on").commit();
    }

    @After
    public void tearDown() {
        ReflectionHelpers.setStaticField(HomeKeys.class, "running", null);
        ReflectionHelpers.setStaticField(HomeKeys.class, "heals", 0);
        ReflectionHelpers.setStaticField(HomeKeys.class, "healAt", 0L);
        ReflectionHelpers.setStaticField(HomeActivity.class, "liveHome", null);
        HomeKeys.live = false;
        ProfileButton.stop();
        MediaWatch.trimArt();
        Ui.trim();
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 50) ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }

    private static boolean hasAlarmFor(AlarmManager am, Class<?> receiver) {
        for (ShadowAlarmManager.ScheduledAlarm a : shadowOf(am).getScheduledAlarms()) {
            Intent saved = a.operation != null ? shadowOf(a.operation).getSavedIntent() : null;
            if (saved != null && saved.getComponent() != null
                    && receiver.getName().equals(saved.getComponent().getClassName())) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void bootReceiverImmediatelyArmsHealAlarmAndBackupJob() throws InterruptedException {
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        Prefs.device(c).edit().putBoolean("keys_wanted", true).commit();
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        DailyJob.healing(c, false);
        Assert.assertFalse(hasAlarmFor(am, DailyJob.Look.class));
        Assert.assertNull(js.getPendingJob(DailyJob.HEAL_JOB));

        // Reboot wipes AlarmManager: Boot.onReceive must re-arm immediately before returning.
        new Boot().onReceive(c, new Intent(Intent.ACTION_BOOT_COMPLETED));
        for (int i = 0; i < 200 && js.getPendingJob(DailyJob.HEAL_JOB) == null; i++) Thread.sleep(10);
        Assert.assertTrue("15-min DailyJob.Look alarm armed on boot", hasAlarmFor(am, DailyJob.Look.class));
        Assert.assertNotNull("6h HEAL_JOB backup armed on boot", js.getPendingJob(DailyJob.HEAL_JOB));
    }

    @Test
    public void mediaTekLightOnCancelsStrayLookAlarm() throws InterruptedException {
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        Settings.Global.putInt(c.getContentResolver(), MediaTek.PICTURE, 1);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);

        MediaTek.dark(c, true);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3000));
        for (int i = 0; i < 200 && Settings.Global.getInt(c.getContentResolver(), MediaTek.PICTURE, -1) != 0; i++) {
            Thread.sleep(10);
        }
        Assert.assertEquals(0, Settings.Global.getInt(c.getContentResolver(), MediaTek.PICTURE, -1));
        Assert.assertTrue("Look alarm armed while screen off", hasAlarmFor(am, MediaTek.Look.class));

        MediaTek.dark(c, false);
        for (int i = 0; i < 200 && Settings.Global.getInt(c.getContentResolver(), MediaTek.PICTURE, -1) != 1; i++) {
            Thread.sleep(10);
        }
        Assert.assertEquals(1, Settings.Global.getInt(c.getContentResolver(), MediaTek.PICTURE, -1));
        for (int i = 0; i < 200 && hasAlarmFor(am, MediaTek.Look.class); i++) Thread.sleep(10);
        Assert.assertFalse("Stray Look alarm cancelled once panel is back on", hasAlarmFor(am, MediaTek.Look.class));
    }

    @Test
    public void homeKeysResetsHealBudgetOnServiceConnected() {
        ReflectionHelpers.setStaticField(HomeKeys.class, "heals", 3);
        HomeKeys hk = Robolectric.buildService(HomeKeys.class).create().get();
        hk.onServiceConnected();
        Assert.assertTrue(HomeKeys.live);
        int heals = ReflectionHelpers.getStaticField(HomeKeys.class, "heals");
        Assert.assertEquals("successful reconnect resets multi-day heal counter", 0, heals);
        hk.onUnbind(new Intent());
    }

    @Test
    public void auraAppSchedulesDeferredHealWhenCooldownBlocksAt6s() {
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        Assert.assertTrue(HomeKeys.set(c, true));
        // Simulate MediaWatch relisting at t=0 -> sets healAt = now, while Android 11 keeps HomeKeys crashed (live=false).
        Assert.assertTrue("cooldown active right after enable", HomeKeys.healWaitMs() > 0);
        AuraApp fresh = new AuraApp();
        ReflectionHelpers.callInstanceMethod(fresh, "attachBaseContext",
                ReflectionHelpers.ClassParameter.from(Context.class, c));
        fresh.onCreate();

        // At t=6s AuraApp's timer fires, sees cooldown still active, and schedules deferred heal at ~20.25s.
        run(6_500);
        Assert.assertEquals("still respecting initial 20s startup window at t=6.5s", 0,
                (int) ReflectionHelpers.getStaticField(HomeKeys.class, "heals"));
        Assert.assertTrue(HomeKeys.on(c));

        // Once the remaining cooldown elapses (~20.5s total), deferred heal toggles off then back on.
        run(14_000);
        Assert.assertTrue("deferred heal ran automatically without opening HomeActivity",
                (int) ReflectionHelpers.getStaticField(HomeKeys.class, "heals") >= 1);
        run(600);
        Assert.assertTrue("re-enabled after toggle", HomeKeys.on(c));
    }

    @Test
    public void backdropTrimsOnRunningLowAndRunningCriticalWhenNotRunning() throws Exception {
        Backdrop b = new Backdrop(c);
        Backdrop.Wallpaper w = new Backdrop.Wallpaper(new JSONObject().put("path", "/tmp/soak_wall.jpg"));
        List<Backdrop.Wallpaper> walls = ReflectionHelpers.getField(b, "walls");
        walls.clear();
        walls.add(w);

        Class<?> slideCls = Class.forName("app.aura.home.Backdrop$Slide");
        Constructor<?> ctor = slideCls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object slide = ctor.newInstance();
        ReflectionHelpers.setField(slide, "wall", w);
        ReflectionHelpers.setField(b, "current", slide);

        // RUNNING_MODERATE should not drop backdrop.
        b.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE);
        Assert.assertNotNull("RUNNING_MODERATE keeps slide", ReflectionHelpers.getField(b, "current"));

        // RUNNING_LOW (dispatched to AccessibilityService-bound foreground processes) must drop slide when !running.
        b.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
        Assert.assertNull("RUNNING_LOW drops wallpaper behind video", ReflectionHelpers.getField(b, "current"));
        Assert.assertEquals("/tmp/soak_wall.jpg", ReflectionHelpers.getField(b, "wanted"));

        // RUNNING_CRITICAL must also drop slide when !running.
        Object slide2 = ctor.newInstance();
        ReflectionHelpers.setField(slide2, "wall", w);
        ReflectionHelpers.setField(b, "current", slide2);
        b.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
        Assert.assertNull("RUNNING_CRITICAL drops wallpaper behind video", ReflectionHelpers.getField(b, "current"));
        b.release();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void mediaWatchTrimArtAndUiTrimReleaseBitmapsSafely() throws Exception {
        Ui.init(c);
        Bitmap shadow = Ui.shadow(160, 90, 12f);
        Assert.assertNotNull(shadow);
        Field shadowsField = Ui.class.getDeclaredField("SHADOWS");
        shadowsField.setAccessible(true);
        Map<String, Bitmap> shadows = (Map<String, Bitmap>) shadowsField.get(null);
        Assert.assertFalse(shadows.isEmpty());

        Bitmap bmpPaused = Bitmap.createBitmap(64, 64, Bitmap.Config.RGB_565);
        Bitmap bmpUriLive = Bitmap.createBitmap(64, 64, Bitmap.Config.RGB_565);
        Bitmap bmpInlineLive = Bitmap.createBitmap(64, 64, Bitmap.Config.RGB_565);

        MediaWatch.Playing paused = new MediaWatch.Playing();
        paused.pkg = "com.test.paused";
        paused.title = "Paused Movie";
        paused.playing = false;
        paused.art = bmpPaused;
        paused.progress = 0.42f;

        MediaWatch.Playing uriLive = new MediaWatch.Playing();
        uriLive.pkg = "com.test.uri";
        uriLive.title = "Live Track";
        uriLive.playing = true;
        uriLive.artUri = "https://example.test/cover.jpg";
        uriLive.art = bmpUriLive;

        MediaWatch.Playing inlineLive = new MediaWatch.Playing();
        inlineLive.pkg = "com.test.inline";
        inlineLive.title = "Inline Track";
        inlineLive.playing = true;
        inlineLive.art = bmpInlineLive;

        Map<String, MediaWatch.Playing> byPkg = ReflectionHelpers.getStaticField(MediaWatch.class, "byPkg");
        synchronized (byPkg) {
            byPkg.clear();
            byPkg.put(paused.pkg, paused);
            byPkg.put(uriLive.pkg, uriLive);
            byPkg.put(inlineLive.pkg, inlineLive);
        }
        ReflectionHelpers.setStaticField(MediaWatch.class, "lastAny", paused);
        Class<?> cachedArtCls = Class.forName("app.aura.home.MediaWatch$CachedArt");
        Constructor<?> caCtor = cachedArtCls.getDeclaredConstructor(String.class, Bitmap.class);
        caCtor.setAccessible(true);
        ReflectionHelpers.setStaticField(MediaWatch.class, "cachedArt", caCtor.newInstance("https://example.test/cover.jpg", bmpUriLive));

        MediaWatch.trimArt();
        Ui.trim();

        Assert.assertNull("cachedArt cleared", ReflectionHelpers.getStaticField(MediaWatch.class, "cachedArt"));
        Assert.assertSame("the cover Home shows stays: it can't be fetched again", bmpPaused, paused.art);
        Assert.assertEquals("paused metadata kept", "Paused Movie", paused.title);
        Assert.assertEquals(0.42f, paused.progress, 0.001f);
        Assert.assertNull("URI-backed live art dropped (reloadable)", uriLive.art);
        Assert.assertEquals("https://example.test/cover.jpg", uriLive.artUri);
        Assert.assertSame("inline-only live art preserved while playing", bmpInlineLive, inlineLive.art);
        Assert.assertTrue("Ui.SHADOWS cleared", shadows.isEmpty());
    }

    @Test
    public void profileButtonStopCancelsPendingRetryAndCompatPoolsAllowCoreTimeout() {
        final int[] fired = {0};
        Handler main = ReflectionHelpers.getStaticField(ProfileButton.class, "main");
        Runnable fakeRetry = () -> fired[0]++;
        ReflectionHelpers.setStaticField(ProfileButton.class, "retry", fakeRetry);
        main.postDelayed(fakeRetry, 5_000);

        ProfileButton.stop();
        Assert.assertNull("retry cleared on stop", ReflectionHelpers.getStaticField(ProfileButton.class, "retry"));
        run(10_000);
        Assert.assertEquals("cancelled retry never fires", 0, fired[0]);

        ExecutorService bg = Compat.background("r11-bg", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        ExecutorService pool = Compat.pool("r11-pool", 2);
        try {
            Assert.assertTrue(bg instanceof ThreadPoolExecutor);
            Assert.assertTrue(((ThreadPoolExecutor) bg).allowsCoreThreadTimeOut());
            Assert.assertEquals(60L, ((ThreadPoolExecutor) bg).getKeepAliveTime(TimeUnit.SECONDS));
            Assert.assertTrue(pool instanceof ThreadPoolExecutor);
            Assert.assertTrue(((ThreadPoolExecutor) pool).allowsCoreThreadTimeOut());
        } finally {
            bg.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    public void rendererStandbyReleasesMulticastLock() throws Exception {
        Constructor<Renderer> ctor = Renderer.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        Renderer r = ctor.newInstance(c);
        WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock ml = wm.createMulticastLock("aura-dlna");
        ml.setReferenceCounted(false);
        ml.acquire();
        Assert.assertTrue(ml.isHeld());

        ReflectionHelpers.setField(r, "on", true);
        ReflectionHelpers.setField(r, "lock", ml);
        ReflectionHelpers.setStaticField(Renderer.class, "running", r);
        try {
            Renderer.standby(true);
            Assert.assertFalse("MulticastLock released in standby", ml.isHeld());
            Assert.assertNull(ReflectionHelpers.getField(r, "lock"));
            Assert.assertTrue((Boolean) ReflectionHelpers.getField(r, "asleep"));
        } finally {
            ReflectionHelpers.setStaticField(Renderer.class, "running", null);
            ExecutorService pool = ReflectionHelpers.getField(r, "pool");
            ExecutorService events = ReflectionHelpers.getField(r, "events");
            pool.shutdownNow();
            events.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void homeActivityOnLowMemoryScreenOffAndDuplicateFinishGuard() throws Exception {
        ReflectionHelpers.setStaticField(HomeActivity.class, "warm", true);
        ActivityController<HomeActivity> ac1 = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a1 = ac1.get();
        run(300);

        Ui.shadow(120, 80, 10f);
        Field shadowsField = Ui.class.getDeclaredField("SHADOWS");
        shadowsField.setAccessible(true);
        Map<String, Bitmap> shadows = (Map<String, Bitmap>) shadowsField.get(null);
        Assert.assertFalse(shadows.isEmpty());

        // onLowMemory delegates to full trim without crashing.
        a1.onLowMemory();
        Assert.assertTrue("onLowMemory trims Ui.SHADOWS", shadows.isEmpty());

        // 1. Non-Home launch while HomeActivity is live & Aura holds Home role: forwards to CATEGORY_HOME and finishes without inflating.
        ActivityController<HomeActivity> acFwd = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity aFwd = acFwd.get();
        run(100);
        if (HomeRole.held(c)) {
            Assert.assertTrue("non-Home duplicate forwards & finishes cleanly", aFwd.isFinishing());
            Assert.assertFalse("existing HomeActivity stays live", a1.isFinishing());
        } else {
            Assert.assertTrue("previous duplicate HomeActivity finished", a1.isFinishing());
            Assert.assertFalse("new HomeActivity stays active", aFwd.isFinishing());
        }
        acFwd.pause().stop().destroy();

        // 2. Real CATEGORY_HOME launch while a stale non-Home copy is alive: finishes the stale copy so two 435-view trees never coexist.
        Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ActivityController<HomeActivity> acHome = Robolectric.buildActivity(HomeActivity.class, homeIntent).setup();
        HomeActivity aHome = acHome.get();
        run(200);
        Assert.assertTrue("stale duplicate HomeActivity finished", a1.isFinishing());
        Assert.assertFalse("CATEGORY_HOME HomeActivity stays active", aHome.isFinishing());

        ac1.pause().stop().destroy();
        acHome.pause().stop().destroy();
    }
}

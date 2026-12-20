package app.aura.home;

import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;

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
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * End-to-end regression and UX verification for the 7.9 update:
 * non-blocking Continue.trim() (#10), permission-locked OEM tile filtering and lazy saved-app
 * bitmaps (#13, #12, #10), LivePanel translucent Control Center / Inputs / Quiet Screen overlay
 * (#8), All Apps remote & top-bar entry + L1/R1 + Channel jumps + search handoff (#8), Find
 * shorthand scoring, HomeKeys physical Input vs Blue key separation (#6, #7), Smart Stack Home
 * setup card (#11), and KEYCODE_LAST_CHANNEL quick-swap.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 31, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WorldClassUpdateTest {
    private Context c;
    private final List<ActivityController<?>> controllers = new ArrayList<>();

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 20) ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static void setField(Object o, String name, Object val) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, val);
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.of(c).edit().clear().commit();
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putString("set_light", "on").commit();
        HomeKeys.live = false;
        HomeKeys.lastApp = null;
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
        HomeTestSupport.resetHomeCache();
    }

    @After
    public void tearDown() {
        for (ActivityController<?> ac : controllers) HomeTestSupport.destroyQuietly(ac);
        controllers.clear();
        HomeKeys.live = false;
        HomeKeys.lastApp = null;
        Continue.clearCache();
    }

    private void installTvApp(String pkg, String label, String permission, int category) throws Exception {
        ShadowPackageManager spm = Shadows.shadowOf(c.getPackageManager());
        ComponentName cn = new ComponentName(pkg, pkg + ".MainActivity");
        ActivityInfo act = spm.addActivityIfNotPresent(cn);
        act.exported = true;
        act.permission = permission;
        act.nonLocalizedLabel = label;
        if (act.applicationInfo != null) {
            act.applicationInfo.nonLocalizedLabel = label;
            act.applicationInfo.category = category;
            act.applicationInfo.enabled = true;
            act.applicationInfo.sourceDir = "/data/app/" + pkg + "/base.apk";
        }
        IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
        f.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        spm.addIntentFilterForActivity(cn, f);
    }

    @Test
    public void continueTrimNeverBlocksMainThreadDuringSlowTvProviderRead() throws Exception {
        CountDownLatch inQuery = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ContentProvider slow = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
                inQuery.countDown();
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return new MatrixCursor(new String[0]);
            }
            @Override public String getType(Uri u) { return null; }
            @Override public Uri insert(Uri u, ContentValues v) { return null; }
            @Override public int delete(Uri u, String s, String[] a) { return 0; }
            @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
        };
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions("android.permission.READ_TV_LISTINGS");
        ShadowContentResolver.registerProviderInternal(TvContract.AUTHORITY, slow);
        Continue.clearCache();

        Thread bg = new Thread(() -> Continue.all(c, 4), "slow-watch-next");
        bg.start();
        Assert.assertTrue("background Watch Next query started", inQuery.await(2, TimeUnit.SECONDS));

        long t0 = System.nanoTime();
        Continue.trim();
        Continue.clearCache();
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        release.countDown();
        bg.join(2_000);

        Assert.assertTrue("Continue.trim() must never wait on slow TV provider query, took " + elapsedMs + " ms",
                elapsedMs < 50);
    }

    @Test
    public void appRepoExcludesLockedTilesAndDefersOffscreenSavedBitmaps() throws Exception {
        installTvApp("com.amazon.ftv.profilepicker", "Profile Picker", null, ApplicationInfo.CATEGORY_UNDEFINED);
        installTvApp("com.oem.secret", "OEM Locked", "com.oem.permission.INTERNAL_ONLY", ApplicationInfo.CATEGORY_UNDEFINED);
        for (int i = 0; i < 16; i++) {
            installTvApp(String.format("com.test.app%02d", i), String.format("App %02d", i), null, ApplicationInfo.CATEGORY_VIDEO);
        }

        List<AppRepo.App> loaded = AppRepo.load(c);
        for (AppRepo.App a : loaded) {
            Assert.assertNotEquals("Fire OS profile picker must be filtered", "com.amazon.ftv.profilepicker", a.pkg);
            Assert.assertNotEquals("Permission-locked OEM activity must be filtered", "com.oem.secret", a.pkg);
            Bitmap b = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
            b.eraseColor(0xFF3366CC);
            b.setDensity(320);
            a.banner = new BitmapDrawable(c.getResources(), b);
        }
        Assert.assertTrue("All 16 normal TV apps loaded", loaded.size() >= 16);

        AppRepo.save(c, loaded);
        List<AppRepo.App> saved = AppRepo.saved(c);
        Assert.assertNotNull("Saved app list restored", saved);
        Assert.assertEquals(loaded.size(), saved.size());

        for (int i = 0; i < AppRepo.EAGER_SAVED; i++) {
            Assert.assertNotNull("Visible dock/home app " + i + " decoded eagerly", saved.get(i).banner);
            Assert.assertFalse(saved.get(i).gone());
        }
        AppRepo.App deferred = saved.get(saved.size() - 1);
        Assert.assertNull("Off-screen app past EAGER_SAVED skips eager bitmap decode on cold boot", deferred.banner);
        Assert.assertTrue("Off-screen app knows its saved picture is on disk", deferred.hasBanner());
        Assert.assertTrue(deferred.gone());
        Assert.assertNotNull("Lazy banner() transparently reads back saved PNG", deferred.banner());
        Assert.assertNotNull("Lazy icon() transparently reads back saved PNG", deferred.icon());
        Assert.assertFalse("Once both banner and icon are read back, deferred flag clears", deferred.gone());
    }

    @Test
    public void livePanelOpensTranslucentOverlayInputsAndQuietScreen() throws Exception {
        Intent in = new Intent(c, LivePanel.class)
                .putExtra("inputs", true)
                .putExtra("over", "com.netflix.ninja");
        ActivityController<LivePanel> ac = Robolectric.buildActivity(LivePanel.class, in).setup();
        controllers.add(ac);
        LivePanel panel = ac.get();
        run(500);

        Assert.assertTrue("LivePanel is active over playing app", LivePanel.isShowing());
        ControlCenter cc = field(panel, "cc");
        Assert.assertEquals("Control Center opened inside LivePanel", View.VISIBLE, cc.panel.getVisibility());
        Assert.assertTrue((Boolean) field(cc, "isOpen"));
        call(cc, "showWifi", new Class<?>[]{});
        run(200);
        Assert.assertTrue("Wi-Fi sub-sheet closes cleanly on Back inside LivePanel", cc.back());
        run(300);

        panel.quietScreen();
        run(400);
        View quietVeil = field(panel, "quietVeil");
        Assert.assertEquals("Quiet Screen covers room in pitch black", View.VISIBLE, quietVeil.getVisibility());
        Assert.assertTrue((Boolean) field(panel, "quietScreen"));

        panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        run(400);
        Assert.assertFalse("Any key wakes Quiet Screen", (Boolean) field(panel, "quietScreen"));
        ac.pause().stop().destroy();

        ActivityController<LivePanel> ac2 = Robolectric.buildActivity(LivePanel.class,
                new Intent(c, LivePanel.class).putExtra("over", "com.netflix.ninja")).setup();
        controllers.add(ac2);
        LivePanel panel2 = ac2.get();
        run(400);
        Assert.assertTrue(LivePanel.isShowing());
        long seen = field(panel2, "seenAt");
        Assert.assertTrue("the panel knows when it could first be seen", seen > 0);
        panel2.onNewIntent(new Intent(c, LivePanel.class).putExtra("toggle", true).putExtra("pressed", seen - 40));
        run(400);
        Assert.assertTrue("pressed again before anything showed: it stays", LivePanel.isShowing());
        panel2.onNewIntent(new Intent(c, LivePanel.class).putExtra("toggle", true));
        run(400);
        Assert.assertFalse("Toggle intent dismisses LivePanel cleanly", LivePanel.isShowing());
        ac2.pause().stop().destroy();
    }

    @Test
    public void appsKeyAndTvOsTopButtonOpenAllAppsWithShoulderRowAndSearchShortcuts() throws Exception {
        for (int i = 0; i < 14; i++) {
            String pkg = i % 2 == 0 ? "com.video.stream" + i : "com.music.play" + i;
            installTvApp(pkg, (i % 2 == 0 ? "Stream " : "Music ") + i, null,
                    i % 2 == 0 ? ApplicationInfo.CATEGORY_VIDEO : ApplicationInfo.CATEGORY_AUDIO);
        }
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").commit();

        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1_500);
        HomeTestSupport.awaitAppsRead(a);
        List<AppRepo.App> apps = field(a, "apps");
        apps.clear();
        apps.addAll(AppRepo.load(c));
        call(a, "populate", new Class<?>[]{});
        run(500);

        List<Pad> tops = field(a, "tops");
        Assert.assertEquals("tvOS top bar includes Find, All Apps, Settings, Control Center", 4, tops.size());
        Pad topApps = field(a, "topApps");
        Assert.assertNotNull(topApps);

        topApps.onClick.run();
        run(500);
        AllApps allApps = field(a, "allApps");
        Assert.assertTrue("tvOS top-bar Apps button opens AllApps", allApps.isOpen());

        // Second aura_apps intent toggles AllApps closed; first aura_apps intent opens AllApps (Issue #8)
        call(a, "onNewIntent", new Class<?>[]{Intent.class}, new Intent().putExtra("aura_apps", ""));
        run(400);
        Assert.assertFalse("aura_apps while open toggles AllApps closed", allApps.isOpen());

        call(a, "onNewIntent", new Class<?>[]{Intent.class}, new Intent().putExtra("aura_apps", ""));
        run(500);
        Assert.assertTrue("aura_apps opens AllApps instead of focusing dock", allApps.isOpen());
        Assert.assertEquals(0, allApps.current);

        // Channel Down jumps two rows in large app grids
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_DOWN));
        run(200);

        // R1 hops directly to the next category tab
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_R1));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_R1));
        run(400);
        Assert.assertEquals("R1 switches AllApps to the next category tab", 1, allApps.current);

        // Pressing a keyboard letter inside AllApps hands off straight to Find with that letter typed
        KeyEvent letterY = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Y, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        a.dispatchKeyEvent(letterY);
        run(400);
        Find findPanel = field(a, "findPanel");
        Assert.assertFalse("AllApps closes when handing off to Find", allApps.isOpen());
        Assert.assertTrue("Find opens directly from AllApps letter press", findPanel.isOpen());

        ac.pause().stop().destroy();
    }

    @Test
    public void findShorthandMatchesPopularAbbreviationsWithoutFalsePositives() {
        Assert.assertEquals(4, Find.score("youtube", "yt"));
        Assert.assertEquals(4, Find.score("netflix", "nf"));
        Assert.assertEquals(4, Find.score("apple tv", "atv"));
        Assert.assertEquals(4, Find.score("disney+", "d+"));
        Assert.assertEquals(4, Find.score("hbo max", "hmax"));
        Assert.assertEquals(4, Find.score("plex", "plx"));
        Assert.assertEquals(-1, Find.score("spotify", "yt"));
        Assert.assertEquals(-1, Find.score("prime video", "yt"));
    }

    @Test
    public void homeKeysHandlesTvInputAndHaierScanCodeWithoutCatchingPlainBlueKey() throws Exception {
        HomeKeys hk = Robolectric.setupService(HomeKeys.class);
        setField(hk, "front", "org.videolan.vlc");
        Method handleKey = HomeKeys.class.getDeclaredMethod("handleKey", KeyEvent.class);
        handleKey.setAccessible(true);

        KeyEvent plainBlueDown = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_BLUE, 0, 0, 1, 0x191);
        Assert.assertFalse("Plain PROG_BLUE passes through to IPTV/teletext apps",
                (Boolean) handleKey.invoke(hk, plainBlueDown));

        KeyEvent haierInputDown = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_BLUE, 0, 0, 1, 0xc006b);
        KeyEvent haierInputUp = new KeyEvent(0, 10, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PROG_BLUE, 0, 0, 1, 0xc006b);
        Assert.assertTrue("Haier 0xc006b physical input scan code is caught",
                (Boolean) handleKey.invoke(hk, haierInputDown));
        Assert.assertTrue((Boolean) handleKey.invoke(hk, haierInputUp));
        Assert.assertTrue("the inputs come up over the app", QuickLayer.isShowing());
        Assert.assertEquals(CalmHorizon.DRAWER_INPUTS, QuickLayer.currentHorizon().currentDrawer());
        Assert.assertNull("and nothing starts that would pause it",
                Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity());
        QuickLayer.drop();
    }

    @Test
    public void smartStackShowsHomeSetupCardForStubbornLauncherAndRecallJumpsToLastApp() throws Exception {
        installTvApp("com.test.app01", "SmartTube", null, ApplicationInfo.CATEGORY_VIDEO);
        ShadowPackageManager spm = Shadows.shadowOf(c.getPackageManager());
        ComponentName gtvHome = new ComponentName("com.google.android.apps.tv.launcherx",
                "com.google.android.apps.tv.launcherx.home.HomeActivity");
        ActivityInfo gtvAct = spm.addActivityIfNotPresent(gtvHome);
        gtvAct.exported = true;
        gtvAct.applicationInfo.enabled = true;
        gtvAct.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM;
        ResolveInfo other = new ResolveInfo();
        other.activityInfo = gtvAct;
        spm.addResolveInfoForIntent(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), other);
        Assert.assertFalse("Google TV launcherx holds HOME resolution", HomeRole.held(c));

        HomeKeys.live = false;
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1_500);
        HomeTestSupport.awaitAppsRead(a);
        List<AppRepo.App> apps = field(a, "apps");
        apps.clear();
        apps.addAll(AppRepo.load(c));
        call(a, "populate", new Class<?>[]{});
        for (int wait = 0; wait < 25; wait++) {
            Thread.sleep(40);
            run(200);
            SmartStack st = field(a, "stack");
            List<SmartStack.Slide> cur = field(st, "slides");
            boolean has = false;
            for (SmartStack.Slide s : cur) if ("setup:home".equals(s.key)) has = true;
            if (has) break;
        }

        SmartStack stack = field(a, "stack");
        List<SmartStack.Slide> slides = field(stack, "slides");
        boolean foundSetup = false;
        for (SmartStack.Slide s : slides) {
            if ("setup:home".equals(s.key)) {
                foundSetup = true;
                break;
            }
        }
        Assert.assertTrue("Smart Stack offers calm Home setup card when Google TV keeps Home (#11)", foundSetup);

        HomeKeys.noteOpened("com.test.app01");
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).clearNextStartedActivities();
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_LAST_CHANNEL));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_LAST_CHANNEL));
        Intent recalled = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity();
        Assert.assertNotNull("KEYCODE_LAST_CHANNEL jumps back to the last foreground app", recalled);
        Assert.assertEquals("com.test.app01",
                recalled.getPackage() != null ? recalled.getPackage() : recalled.getComponent().getPackageName());

        ac.pause().stop().destroy();
    }
}

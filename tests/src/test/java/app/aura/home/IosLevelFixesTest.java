package app.aura.home;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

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

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.robolectric.Shadows.shadowOf;

/**
 * End-to-end regression suite covering GitHub issues #6/#7, #8, #9/#14, #10/#15, #11, #13, #16,
 * #17, #18, #19, #20 and core stability/performance fixes.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class IosLevelFixesTest {
    private Context c;
    private boolean prevLight;
    private final List<ActivityController<?>> controllers = new ArrayList<>();

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 32) ShadowLooper.idleMainLooper(Math.min(32, ms - t), TimeUnit.MILLISECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    @SuppressWarnings("unchecked")
    private static <T> T staticField(Class<?> k, String name) throws Exception {
        Field f = k.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(null);
    }

    private static void setStatic(Class<?> k, String name, Object v) throws Exception {
        Field f = k.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, v);
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        prevLight = Ui.light;
        Ui.init(c);
        RawKeys.resetParseState();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        HomeTestSupport.resetHomeCache();
    }

    @After
    public void tearDown() throws Exception {
        for (ActivityController<?> ac : controllers) HomeTestSupport.destroyQuietly(ac);
        controllers.clear();
        Ui.light = prevLight;
        RawKeys.resetParseState();
        setStatic(HomeKeys.class, "running", null);
        HomeKeys.onHomeResumed(false);
    }

    /** #7 & PR #6: MediaTek KEY_UNKNOWN volume scan codes (0xc0080/0xc0081) + scan-state isolation. */
    @Test
    public void mediaTekUnknownVolumeScanCodesAndIsolation() {
        List<String> out = new ArrayList<>();
        RawKeys.Learner learner = new RawKeys.Learner(c,
                (code, up) -> out.add((code == KeyEvent.KEYCODE_VOLUME_UP ? "up" : "down") + (up ? " up" : " down")));

        // Exact Haier MatrixTV EE lines (including uppercase hex variant and missing MSC_SCAN on UP)
        Assert.assertNull(RawKeys.parse("/dev/input/event4: EV_MSC       MSC_SCAN             000c0080"));
        RawKeys.Key volUpDown = RawKeys.parse("/dev/input/event4: EV_KEY       KEY_UNKNOWN          DOWN");
        Assert.assertNotNull(volUpDown);
        Assert.assertTrue(volUpDown.down);
        Assert.assertTrue(volUpDown.name.endsWith("KEY_UNKNOWN#000c0080"));

        // Release without preceding MSC_SCAN still matches heldUnknownScan
        RawKeys.Key volUpUp = RawKeys.parse("/dev/input/event4: EV_KEY       KEY_UNKNOWN          UP");
        Assert.assertNotNull(volUpUp);
        Assert.assertFalse(volUpUp.down);
        Assert.assertEquals(volUpDown.name, volUpUp.name);

        learner.key(volUpDown.name, true);
        learner.key(volUpUp.name, false);

        // Uppercase hex for Volume Down
        Assert.assertNull(RawKeys.parse("/dev/input/event4: EV_MSC       MSC_SCAN             000C0081"));
        RawKeys.Key volDnDown = RawKeys.parse("/dev/input/event4: EV_KEY       KEY_UNKNOWN          DOWN");
        Assert.assertNotNull(volDnDown);
        learner.key(volDnDown.name, true);
        Assert.assertNull(RawKeys.parse("/dev/input/event4: EV_MSC       MSC_SCAN             000C0081"));
        RawKeys.Key volDnUp = RawKeys.parse("/dev/input/event4: EV_KEY       KEY_UNKNOWN          UP");
        learner.key(volDnUp.name, false);

        Assert.assertEquals(Arrays.asList("up down", "up up", "down down", "down up"), out);

        // EV_SYN clears pendingScan so a later scanless KEY_UNKNOWN does not inherit 0xc0081
        out.clear();
        Assert.assertNull(RawKeys.parse("/dev/input/event4: EV_MSC       MSC_SCAN             000c0080"));
        Assert.assertNull(RawKeys.parse("/dev/input/event4: EV_SYN       SYN_REPORT           00000000"));
        RawKeys.Key orphan = RawKeys.parse("/dev/input/event4: EV_KEY       KEY_UNKNOWN          DOWN");
        Assert.assertNotNull(orphan);
        Assert.assertEquals("/dev/input/event4:KEY_UNKNOWN", orphan.name);

        // Suffix false-positive check: 0x1c0080 must NOT be treated as volume up
        learner.key("/dev/input/event4:KEY_UNKNOWN#001c0080", true);
        learner.key("/dev/input/event4:KEY_UNKNOWN#001c0080", false);
        Assert.assertTrue("0x1c0080 must not match 0xc0080", out.isEmpty());
    }

    /** #17: BtSheet 3-tier settings fallback (ACTION_BLUETOOTH_SETTINGS -> AddAccessoryActivity -> ACTION_SETTINGS). */
    @Test
    public void bluetoothSettingsIntentFallsBackCleanly() {
        ShadowPackageManager pm = shadowOf(c.getPackageManager());
        Intent i3 = BtSheet.settingsIntent(c);
        Assert.assertEquals("no BT or TV accessory activity: falls back to main Settings",
                Settings.ACTION_SETTINGS, i3.getAction());

        ComponentName addAcc = new ComponentName("com.android.tv.settings", "com.android.tv.settings.accessories.AddAccessoryActivity");
        pm.addActivityIfNotPresent(addAcc);
        Intent i2 = BtSheet.settingsIntent(c);
        Assert.assertEquals("Xiaomi Mi TV fallback: AddAccessoryActivity", addAcc, i2.getComponent());

        ComponentName btAct = new ComponentName("com.android.settings", "com.android.settings.BluetoothSettings");
        pm.addActivityIfNotPresent(btAct);
        IntentFilter btFilter = new IntentFilter(Settings.ACTION_BLUETOOTH_SETTINGS);
        btFilter.addCategory(Intent.CATEGORY_DEFAULT);
        pm.addIntentFilterForActivity(btAct, btFilter);
        Intent i1 = BtSheet.settingsIntent(c);
        Assert.assertEquals("when ACTION_BLUETOOTH_SETTINGS resolves, prefer it",
                Settings.ACTION_BLUETOOTH_SETTINGS, i1.getAction());
    }

    /** PR #16: Inputs passthrough intent uses CONTENT_ITEM_TYPE when resolved, else falls back to untyped. */
    @Test
    public void inputPassthroughIntentUsesMimeTypeWithSafeFallback() {
        ShadowPackageManager pm = shadowOf(c.getPackageManager());
        Intent fallback = ControlCenter.passthroughIntent(c, "hdmi1");
        Assert.assertEquals(Intent.ACTION_VIEW, fallback.getAction());
        Assert.assertNull("untyped fallback when no typed handler resolves", fallback.getType());

        ComponentName player = new ComponentName("com.google.android.tv.inputplayer", "com.google.android.tv.inputplayer.player.PassthroughPlayerActivity");
        pm.addActivityIfNotPresent(player);
        IntentFilter f = new IntentFilter(Intent.ACTION_VIEW);
        f.addCategory(Intent.CATEGORY_DEFAULT);
        f.addDataScheme("content");
        f.addDataAuthority("android.media.tv", null);
        try {
            f.addDataType(TvContract.Channels.CONTENT_ITEM_TYPE);
        } catch (IntentFilter.MalformedMimeTypeException e) {
            throw new RuntimeException(e);
        }
        pm.addIntentFilterForActivity(player, f);

        Intent typed = ControlCenter.passthroughIntent(c, "hdmi1");
        Assert.assertEquals(TvContract.Channels.CONTENT_ITEM_TYPE, typed.getType());
        Assert.assertEquals(TvContract.buildChannelUriForPassthroughInput("hdmi1"), typed.getData());
    }

    /** #13: AppRepo.load filters launcher activities requiring permissions Aura does not hold (Fire TV profile picker). */
    @Test
    public void permissionGatedLauncherActivitiesAreExcluded() {
        ShadowPackageManager pm = shadowOf(c.getPackageManager());

        // Locked Fire TV profile picker activity
        ComponentName lockedCn = new ComponentName("com.amazon.ftv.profilepicker", "com.amazon.ftv.profilepicker.ui.PickerActivity");
        pm.addActivityIfNotPresent(lockedCn);
        PackageInfo lockedPi = pm.getInternalMutablePackageInfo(lockedCn.getPackageName());
        lockedPi.applicationInfo.nonLocalizedLabel = "Fire TV Profile";
        for (ActivityInfo ai : lockedPi.activities) {
            if (lockedCn.getClassName().equals(ai.name)) ai.permission = "com.amazon.profilepicker.permission.LAUNCH";
        }
        IntentFilter f1 = new IntentFilter(Intent.ACTION_MAIN);
        f1.addCategory(Intent.CATEGORY_LAUNCHER);
        pm.addIntentFilterForActivity(lockedCn, f1);

        // Normal unlocked app
        ComponentName okCn = new ComponentName("com.example.videoapp", "com.example.videoapp.MainActivity");
        pm.addActivityIfNotPresent(okCn);
        PackageInfo okPi = pm.getInternalMutablePackageInfo(okCn.getPackageName());
        okPi.applicationInfo.nonLocalizedLabel = "Video App";
        IntentFilter f2 = new IntentFilter(Intent.ACTION_MAIN);
        f2.addCategory(Intent.CATEGORY_LAUNCHER);
        pm.addIntentFilterForActivity(okCn, f2);

        List<AppRepo.App> loaded = AppRepo.load(c);
        boolean sawLocked = false, sawOk = false;
        for (AppRepo.App a : loaded) {
            if ("com.amazon.ftv.profilepicker".equals(a.pkg)) sawLocked = true;
            if ("com.example.videoapp".equals(a.pkg)) sawOk = true;
        }
        Assert.assertFalse("permission-gated Fire TV profile picker must not appear", sawLocked);
        Assert.assertTrue("normal launchable app still appears", sawOk);
    }

    /** #11: Adb.setup lifts ACCESS_RESTRICTED_SETTINGS before enabling HomeKeys on Android 13+. */
    @Test
    public void adbSetupLiftsRestrictedSettingsBeforeAccessibility() {
        int prevSdk = Build.VERSION.SDK_INT;
        org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 34);
        try {
            String[][] steps = Adb.setup(c);
            int restrictIdx = -1, accIdx = -1;
            for (int i = 0; i < steps.length; i++) {
                if (steps[i][1].contains("ACCESS_RESTRICTED_SETTINGS")) restrictIdx = i;
                if (steps[i][1].contains("enabled_accessibility_services")) accIdx = i;
            }
            Assert.assertTrue("ACCESS_RESTRICTED_SETTINGS step present", restrictIdx >= 0);
            if (accIdx >= 0) {
                Assert.assertTrue("ACCESS_RESTRICTED_SETTINGS must run before enabling accessibility", restrictIdx < accIdx);
            }
        } finally {
            org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", prevSdk);
        }
    }

    /** #26: with no debugging, a held volume button repeats by itself once Aura has stepped aside. */
    @Test
    public void withoutDebuggingTheFilterMakesRoomForHeldVolume() throws Exception {
        HomeKeys service = Robolectric.buildService(HomeKeys.class).create().get();
        setStatic(HomeKeys.class, "running", service);
        Field front = HomeKeys.class.getDeclaredField("front"), log = HomeKeys.class.getDeclaredField("keyLog"),
                repeats = HomeKeys.class.getDeclaredField("nativeRepeatsWork");
        front.setAccessible(true);
        log.setAccessible(true);
        repeats.setAccessible(true);
        front.set(service, "com.netflix.ninja");
        Assert.assertTrue("Aura answers Home in an app", service.wish());

        service.volumeMoved(5, 6);
        run(300);
        Assert.assertTrue("not while steps may still be coming", service.wish());
        run(600);
        Assert.assertFalse("one step and no more: the TV gets its buttons back", service.wish());
        run(9000);
        Assert.assertTrue("and Aura answers Home again once the volume rests", service.wish());

        // in Aura's own screens, or where the presses can be read, nothing changes
        log.setBoolean(service, true);
        service.volumeMoved(6, 7);
        run(900);
        Assert.assertTrue(service.wish());
        log.setBoolean(service, false);

        // a TV whose held button repeats with the filter on is left alone for good
        for (int v = 1; v < 6; v++) {
            service.volumeMoved(v, v + 1);
            run(60);
        }
        Assert.assertTrue(repeats.getBoolean(service));
        run(900);
        Assert.assertTrue(service.wish());
    }

    /** #18: Volume Regulator forward changes are not clamped, and native repeats trigger auto-backoff. */
    @Test
    public void volumeRegulatorIsNotClampedAndNativeRepeatsBackOff() throws Exception {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0);

        HomeKeys service = Robolectric.buildService(HomeKeys.class).create().get();
        setStatic(HomeKeys.class, "running", service);
        Field filtering = HomeKeys.class.getDeclaredField("filtering");
        filtering.setAccessible(true);
        filtering.setBoolean(service, true);

        // Start a volume-up hold (from hardware/raw key)
        Method volumeKey = HomeKeys.class.getDeclaredMethod("volumeKey", int.class, boolean.class, boolean.class);
        volumeKey.setAccessible(true);
        volumeKey.invoke(service, KeyEvent.KEYCODE_VOLUME_UP, false, true);

        // OEM Volume Regulator steps volume forward 5 -> 6: Aura must NOT clamp it back to 5!
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0);
        HomeKeys.onSystemVolumeChanged(5, 6, 15, "com.vendor.volumeregulator");
        Assert.assertEquals("forward move by Volume Regulator must not be clamped back",
                6, am.getStreamVolume(AudioManager.STREAM_MUSIC));

        Field nativeRepeats = HomeKeys.class.getDeclaredField("nativeRepeatsWork");
        nativeRepeats.setAccessible(true);
        // Two quick steps (a double tap, or firmware that repeats once and stops) aren't proof
        run(80);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 7, 0);
        HomeKeys.onSystemVolumeChanged(6, 7, 15, "WindowManager");
        run(80);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 8, 0);
        HomeKeys.onSystemVolumeChanged(7, 8, 15, "WindowManager");
        Assert.assertFalse("two quick steps must not switch Aura's held volume off",
                nativeRepeats.getBoolean(service));

        // Steps keep coming close together well into the hold: the TV repeats natively, Aura backs off
        run(300);
        for (int v = 8; v < 11; v++) {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, v + 1, 0);
            HomeKeys.onSystemVolumeChanged(v, v + 1, 15, "WindowManager");
            run(80);
        }
        Assert.assertTrue("three quick native steps well into a hold detect working native repeats",
                nativeRepeats.getBoolean(service));

        // User toggle works cleanly
        HomeKeys.setVolumeFix(c, false);
        Assert.assertFalse(HomeKeys.volumeFixOn(c));
        HomeKeys.setVolumeFix(c, true);
        Assert.assertTrue(HomeKeys.volumeFixOn(c));
    }

    /** #19: HomeActivity manifest covers colorMode|touchscreen|mcc|mnc and warm recreation skips intro. */
    @Test
    public void manifestConfigChangesAndWarmRecreationSkipIntro() throws Exception {
        ActivityInfo info = c.getPackageManager().getActivityInfo(new ComponentName(c, HomeActivity.class), 0);
        int need = ActivityInfo.CONFIG_COLOR_MODE | ActivityInfo.CONFIG_TOUCHSCREEN
                | ActivityInfo.CONFIG_MCC | ActivityInfo.CONFIG_MNC;
        Assert.assertEquals("HomeActivity handles colorMode, touchscreen, mcc, mnc without relaunch",
                need, info.configChanges & need);

        setStatic(HomeActivity.class, "warm", true);
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).create();
        controllers.add(ac);
        HomeActivity a = ac.get();
        Assert.assertFalse("same-PID recreation skips cold-boot introPending", (Boolean) field(a, "introPending"));
        ac.destroy();
    }

    /** #8 Part A: APPS key intent ("aura_apps") opens All Apps and toggles closed cleanly. */
    @Test
    public void appsKeyOpensAllAppsInsteadOfDock() throws Exception {
        setStatic(HomeActivity.class, "warm", true);
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").commit();
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        ac.windowFocusChanged(true);
        run(500);
        HomeTestSupport.awaitAppsRead(a);
        List<AppRepo.App> apps = field(a, "apps");
        if (apps.isEmpty()) {
            AppRepo.App app = new AppRepo.App();
            app.pkg = "com.example.demo";
            app.label = "Demo";
            app.icon = new ColorDrawable(0xFF336699);
            app.color = 0xFF336699;
            apps.add(app);
            Method pop = HomeActivity.class.getDeclaredMethod("populate");
            pop.setAccessible(true);
            pop.invoke(a);
            run(200);
        }
        AllApps allApps = field(a, "allApps");
        Assert.assertFalse(allApps.isOpen());

        ac.newIntent(new Intent(a, HomeActivity.class).putExtra("aura_apps", ""));
        run(300);
        Assert.assertTrue("aura_apps intent opens All Apps", allApps.isOpen());

        ac.newIntent(new Intent(a, HomeActivity.class).putExtra("aura_apps", ""));
        run(300);
        Assert.assertFalse("pressing Apps again closes All Apps", allApps.isOpen());

        ac.pause().stop().destroy();
    }

    /** #8 Part B & Audit #11/#29: ControlCenter works with backdrop==null (live overlay) and blocks header focus in sheets; GlassFrame shine never draws black after Light->HIGH toggle. */
    @Test
    public void controlCenterOverlayModeAndGlassFrameLightToHighSwitch() throws Exception {
        // GlassFrame created in Light mode, then switched to HIGH mode: shine shader must be initialized (never null -> solid black)
        Ui.light = true;
        GlassFrame gf = new GlassFrame(c, null, 20, 0.4f);
        gf.sheen = true;
        gf.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY));
        gf.layout(0, 0, 300, 120);
        Ui.light = false;
        Bitmap out = Bitmap.createBitmap(300, 120, Bitmap.Config.ARGB_8888);
        gf.draw(new Canvas(out));
        Paint shine = field(gf, "shine");
        Assert.assertNotNull("GlassFrame shine shader initialized after Light -> HIGH toggle", shine.getShader());

        // ControlCenter with backdrop == null (LivePanel, over another app)
        ControlCenter cc = new ControlCenter(c, null, new ControlCenter.Host() {
            @Override public void closeCc(boolean animate) {}
            @Override public void open(Intent intent, View from) {}
            @Override public void recents() {}
            @Override public void nowPlaying() {}
            @Override public void photoMode() {}
            @Override public void quietScreen() {}
            @Override public void guarded(Runnable then) { then.run(); }
            @Override public void hud(int icon, String text) {}
            @Override public Backdrop backdrop() { return null; }
        });
        cc.top(true);
        cc.open(false);
        cc.allControls();
        run(400);
        ViewGroup header = field(cc, "board");
        Assert.assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, header.getDescendantFocusability());
        Method boardAway = ControlCenter.class.getDeclaredMethod("boardAway");
        boardAway.setAccessible(true);
        boardAway.invoke(cc);
        Assert.assertEquals("the board takes no focus under an open sheet",
                ViewGroup.FOCUS_BLOCK_DESCENDANTS, header.getDescendantFocusability());
        cc.release();
    }

    /** #20 & Audit #2/#12/#14/#18/#27/#40/#41: Story silent snap, Card pressedDown & non-recycled restBaked, FocusLayer release, TopShelf hide->show, Cast scheme block, Backup LOCAL, Profiles Watch cleanup. */
    @Test
    public void coreStabilityAndMemoryFixes() throws Exception {
        // Story with alpha == 0 in HIGH mode snaps without starting animators
        Ui.light = false;
        Backdrop storyBg = new Backdrop(c);
        Story story = new Story(c, storyBg);
        story.setAlpha(0f);
        Method change = Story.class.getDeclaredMethod("change", String.class, String.class, String.class, String.class, boolean.class);
        change.setAccessible(true);
        change.invoke(story, "Alpine Dawn", "Switzerland", "Photo", "", false);
        Assert.assertEquals(0f, story.getAlpha(), 1e-4f);
        storyBg.release();

        // Card pressedDown prevents stray ACTION_UP ghost clicks, and dropRestBaked never recycles bitmap
        AtomicInteger clicks = new AtomicInteger();
        Card card = new Card(c, (cv, w, h) -> cv.drawColor(0xFF334455), 0xFF334455, 14);
        card.onClick = clicks::incrementAndGet;
        card.onKeyUp(KeyEvent.KEYCODE_DPAD_CENTER, new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        Assert.assertEquals("orphan ACTION_UP without ACTION_DOWN must not click", 0, clicks.get());
        card.onKeyDown(KeyEvent.KEYCODE_DPAD_CENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        card.onKeyUp(KeyEvent.KEYCODE_DPAD_CENTER, new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        Assert.assertEquals("paired DOWN+UP clicks once", 1, clicks.get());

        Bitmap fakeBaked = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        Field rb = Card.class.getDeclaredField("restBaked");
        rb.setAccessible(true);
        rb.set(card, fakeBaked);
        card.dropRestBaked();
        Assert.assertFalse("dropRestBaked must not synchronously recycle hardware Canvas bitmap", fakeBaked.isRecycled());
        Assert.assertNull(rb.get(card));

        // FocusLayer Shade.release() clears card.layered
        card.layered = true;
        FocusLayer fl = FocusLayer.attach(new android.widget.FrameLayout(c), null);
        Object[] shades = field(fl, "shades");
        Object shade = shades[0];
        Field sc = shade.getClass().getDeclaredField("card");
        sc.setAccessible(true);
        sc.set(shade, card);
        Method rel = shade.getClass().getDeclaredMethod("release");
        rel.setAccessible(true);
        rel.invoke(shade);
        Assert.assertFalse("Shade.release() restores card.layered = false", card.layered);

        // Cast.pointsAtTv blocks non-http/https schemes
        Method pointsAtTv = Cast.class.getDeclaredMethod("pointsAtTv", String.class);
        pointsAtTv.setAccessible(true);
        Assert.assertTrue((Boolean) pointsAtTv.invoke(null, "file:///etc/hosts"));
        Assert.assertTrue((Boolean) pointsAtTv.invoke(null, "content://app.aura.home/secret"));

        // Backup.LOCAL excludes transient media_* keys
        Set<String> local = staticField(Backup.class, "LOCAL");
        Assert.assertTrue(local.contains("media_pkg"));
        Assert.assertTrue(local.contains("media_title"));

        // Profiles.remove cleans Watch mine-<id>.json
        File watchDir = new File(c.getFilesDir(), "watch");
        watchDir.mkdirs();
        Profiles.Profile p = Profiles.add(c, "Temp");
        File mineFile = new File(watchDir, "mine-" + p.id + ".json");
        mineFile.createNewFile();
        Assert.assertTrue(mineFile.isFile());
        Profiles.remove(c, p.id);
        Assert.assertFalse("Profiles.remove() deletes orphaned watch/mine-<id>.json", mineFile.isFile());

        // Compat API 22 service map includes NotificationManager and WindowManager
        Assert.assertNotNull(Compat.svc(c, NotificationManager.class));
        Assert.assertNotNull(Compat.svc(c, WindowManager.class));
    }

    /** #10 & #15: Continue.clearCache() and Continue.trim() clear cached Watch Next and stay O(1) non-blocking. */
    @Test
    public void continueClearCacheAndTrimClearCachedNonBlocking() throws Exception {
        Field cached = Continue.class.getDeclaredField("cached");
        cached.setAccessible(true);
        cached.set(null, Collections.emptyList());
        Continue.trim();
        Assert.assertNull("Continue.trim() also clears cached Watch Next list", cached.get(null));
        Continue.clearCache();
        Assert.assertNull(cached.get(null));
    }
}

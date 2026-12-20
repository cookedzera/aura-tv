package app.aura.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.hardware.input.InputManager;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

/** Remotes of every make: Home over the controls, answers on the press, CEC Menu keys, controllers, the Last button. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class)
public class RemoteControlHardeningTest {
    private Context c;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.device(c).edit().clear().commit();
        HomeKeys.forgetKeys();
        HomeKeys.lastApp = null;
        HomeKeys.prevApp = null;
        HomeKeys.live = false;
        ReflectionHelpers.setStaticField(HomeKeys.class, "running", null);
        Ui.init(c);
        Words.init(c);
        QuickLayer.drop();
    }

    @After
    public void tearDown() {
        QuickLayer.drop();
        HomeKeys.forgetKeys();
        HomeKeys.lastApp = null;
        HomeKeys.prevApp = null;
        HomeKeys.live = false;
        ReflectionHelpers.setStaticField(HomeKeys.class, "running", null);
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 50) ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }

    private static void installApp(Context c, String pkg, int flags, int category) {
        ShadowPackageManager spm = shadowOf(c.getPackageManager());
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = pkg;
        ai.flags = flags;
        ai.category = category;
        pi.applicationInfo = ai;
        spm.installPackage(pi);
        ComponentName cn = new ComponentName(pkg, pkg + ".Main");
        ActivityInfo act = spm.addActivityIfNotPresent(cn);
        act.applicationInfo = ai;
        Intent launch = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setComponent(cn);
        spm.addIntentFilterForActivity(cn, new android.content.IntentFilter(Intent.ACTION_MAIN));
        android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
        ri.activityInfo = act;
        spm.addResolveInfoForIntent(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setPackage(pkg), ri);
        spm.addResolveInfoForIntent(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), ri);
        assertNotNull(launch);
    }

    private static void front(HomeKeys keys, String pkg) {
        ComponentName at = new ComponentName(pkg, pkg + ".Main");
        shadowOf(keys.getPackageManager()).addActivityIfNotPresent(at);
        AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        e.setClassName(at.getClassName());
        e.setPackageName(pkg);
        keys.onAccessibilityEvent(e);
    }

    private static boolean press(HomeKeys keys, int action, int code) {
        long now = SystemClock.uptimeMillis();
        return keys.onKeyEvent(new KeyEvent(now, now, action, code, 0, 0, 5, 0));
    }

    @Test
    public void homeEscapesQuickLayerAndStillGoesHome() {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            Previews.set(c, false);
            front(keys, "in.startv.hotstar");

            // Open QuickLayer via Menu
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU));
            assertTrue(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));
            assertTrue("QuickLayer opened", QuickLayer.isShowing());

            // Pressing Home while QuickLayer is open must dismiss QuickLayer AND reach HomeKeys Home handler
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HOME));
            assertFalse("QuickLayer dismissed immediately on Home press", QuickLayer.isShowing());
            assertTrue("HomeKeys took the Home press", (boolean) ReflectionHelpers.getField(keys, "taken"));
            assertTrue(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HOME));
            run(300);
            assertFalse("Home press completed cleanly", (boolean) ReflectionHelpers.getField(keys, "waiting"));
        } finally {
            QuickLayer.drop();
            life.destroy();
        }
    }

    @Test
    public void settingsNotificationProfileAndInputFireOnDownNotUpAndUnfoldLevel2() {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            front(keys, "com.netflix.ninja");

            // 1. Settings opens QuickLayer immediately on ACTION_DOWN (beats 330 ms IR release lag)
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SETTINGS));
            assertTrue("Settings opened QuickLayer on ACTION_DOWN", QuickLayer.isShowing());
            assertFalse("Starts compact (Level 1)", QuickLayer.isExpanded());
            assertTrue("Matching ACTION_UP is swallowed cleanly", press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SETTINGS));
            assertTrue("QuickLayer stays open after initial release", QuickLayer.isShowing());

            // 2. Pressing Settings a second time unfolds Level 2 in-place (consistent with Menu!)
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SETTINGS));
            assertTrue("Second Settings press unfolds Level 2", QuickLayer.isExpanded());
            assertTrue(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SETTINGS));

            // Back folds Level 2, Back again closes
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            assertTrue(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertFalse(QuickLayer.isExpanded());
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            assertTrue(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertFalse(QuickLayer.isShowing());

            // 3. Stray ACTION_UP without matching DOWN is NOT swallowed
            assertFalse("Stray SETTINGS UP passes through", press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SETTINGS));

            // 4. KEYCODE_PROFILE_SWITCH fires on ACTION_DOWN
            shadowOf(keys).clearNextStartedActivities();
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, HomeKeys.KEYCODE_PROFILE_SWITCH));
            Intent profIntent = shadowOf(keys).getNextStartedActivity();
            assertNotNull("Profile picker opened on ACTION_DOWN", profIntent);
            assertTrue(profIntent.hasExtra("aura_profiles"));
            assertTrue(press(keys, KeyEvent.ACTION_UP, HomeKeys.KEYCODE_PROFILE_SWITCH));
        } finally {
            QuickLayer.drop();
            life.destroy();
        }
    }

    @Test
    public void hdmiCecMenuKeysOpenAndUnfoldQuickLayer() {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            front(keys, "in.startv.hotstar");

            for (int cecMenu : new int[]{HomeKeys.KEYCODE_TV_CONTENTS_MENU,
                    HomeKeys.KEYCODE_TV_MEDIA_CONTEXT_MENU, HomeKeys.KEYCODE_MEDIA_TOP_MENU}) {
                assertTrue("CEC key " + cecMenu + " recognized as menu", HomeKeys.isMenuKey(cecMenu));
                assertTrue(press(keys, KeyEvent.ACTION_DOWN, cecMenu));
                assertTrue("CEC key " + cecMenu + " opens QuickLayer on press", QuickLayer.isShowing());
                assertTrue(press(keys, KeyEvent.ACTION_UP, cecMenu));
                assertTrue(press(keys, KeyEvent.ACTION_DOWN, cecMenu));
                assertTrue("Second CEC menu press unfolds Level 2", QuickLayer.isExpanded());
                assertTrue(press(keys, KeyEvent.ACTION_UP, cecMenu));
                QuickLayer.hide();
            }
        } finally {
            QuickLayer.drop();
            life.destroy();
        }
    }

    @Test
    public void directVolumeEventsHoldPastSixStepsWithoutCapping() {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        shadowOf(am).setStreamMaxVolume(15);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0);

        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys hk = life.get();
            front(hk, "com.netflix.ninja");

            // ACTION_DOWN arrives directly at onKeyEvent (with NO synthetic repeats, just like real Android filter)
            assertFalse(press(hk, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP));
            // Hold for 1200 ms: at 230ms + 90ms/step, should step ~11 times (well past the old 6-step cap!)
            run(1250);
            int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            assertTrue("Direct held volume stepped well past 6 steps (reached " + vol + ")", vol >= 10);

            // ACTION_UP stops stepping immediately
            assertFalse(press(hk, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP));
            int afterUp = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            run(400);
            assertEquals("No extra steps after release", afterUp, am.getStreamVolume(AudioManager.STREAM_MUSIC));
        } finally {
            life.destroy();
        }
    }

    @Test
    public void overlappingMappedKeysAndTwoRemotesDoNotClobberEachOther() {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys hk = life.get();
            hk.onServiceConnected();
            Previews.set(c, false);
            installApp(c, "com.netflix.ninja", 0, ApplicationInfo.CATEGORY_VIDEO);
            installApp(c, "com.google.android.youtube.tv", 0, ApplicationInfo.CATEGORY_VIDEO);
            HomeKeys.give(c, KeyEvent.KEYCODE_PROG_RED, 0, "com.netflix.ninja");
            HomeKeys.give(c, KeyEvent.KEYCODE_PROG_GREEN, 0, "com.google.android.youtube.tv");
            front(hk, "in.startv.hotstar");

            // Remote 5 presses RED, then Remote 6 presses GREEN before RED releases
            long t = SystemClock.uptimeMillis();
            assertTrue(hk.onKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_RED, 0, 0, 5, 0)));
            assertTrue(hk.onKeyEvent(new KeyEvent(t, t + 10, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_GREEN, 0, 0, 6, 0)));

            // Releasing stale RED must NOT fire GREEN's launch!
            shadowOf(hk).clearNextStartedActivities();
            assertTrue(hk.onKeyEvent(new KeyEvent(t, t + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PROG_RED, 0, 0, 5, 0)));
            assertNull("Stale key release did not trigger active mapped key", shadowOf(hk).getNextStartedActivity());

            // Remote 6 disconnecting cancels GREEN hold without affecting Home
            InputManager.InputDeviceListener devices = ReflectionHelpers.getField(hk, "devices");
            devices.onInputDeviceRemoved(6);
            assertEquals(-1, (int) ReflectionHelpers.<Integer>getField(hk, "mappedKeyDown"));
            run(700);
            assertNull("Disconnected mapped remote opened no key picker", shadowOf(hk).getNextStartedActivity());
        } finally {
            life.destroy();
        }
    }

    @Test
    public void wallOneSafetyBlocksEscapeMoveHomeAndGamepadConfirmBackFromTeaching() {
        assertFalse("ESCAPE must never be teachable (air-mouse Back)", HomeKeys.teachable(KeyEvent.KEYCODE_ESCAPE));
        assertFalse("MOVE_HOME must never be teachable (air-mouse Home)", HomeKeys.teachable(KeyEvent.KEYCODE_MOVE_HOME));
        assertFalse("BUTTON_A must never be teachable (gamepad Confirm)", HomeKeys.teachable(KeyEvent.KEYCODE_BUTTON_A));
        assertFalse("BUTTON_B must never be teachable (gamepad Back)", HomeKeys.teachable(KeyEvent.KEYCODE_BUTTON_B));

        // Star button (MACRO_1) and color keys remain teachable!
        assertTrue("Google TV Streamer Star button is teachable", HomeKeys.teachable(HomeKeys.KEYCODE_MACRO_1));
        assertTrue("Color keys remain teachable", HomeKeys.teachable(KeyEvent.KEYCODE_PROG_RED));
    }

    @Test
    public void gamepadDisablesFilterOnlyInGamesNotInStreamingApps() throws Exception {
        installApp(c, "com.netflix.ninja", 0, ApplicationInfo.CATEGORY_VIDEO);
        installApp(c, "com.example.racer", ApplicationInfo.FLAG_IS_GAME, ApplicationInfo.CATEGORY_GAME);

        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys hk = life.get();
            Field pad = HomeKeys.class.getDeclaredField("pad");
            pad.setAccessible(true);
            pad.setBoolean(hk, true);

            // In Netflix with a gamepad paired, Aura's filter STAYS ON for the TV remote!
            front(hk, "com.netflix.ninja");
            assertFalse(hk.isGameApp("com.netflix.ninja"));
            assertTrue("TV remote keeps working in Netflix even with gamepad paired", hk.wish());
            assertFalse("Gamepad face buttons still pass straight through untouched",
                    press(hk, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A));

            // In an actual game or RetroArch, filter turns OFF for raw gamepad input!
            front(hk, "com.example.racer");
            assertTrue(hk.isGameApp("com.example.racer"));
            assertFalse("Filter turns off in flagged game", hk.wish());

            assertTrue("RetroArch recognized as game app", hk.isGameApp("com.retroarch.aarch64"));
            assertTrue("Moonlight recognized as game app", hk.isGameApp("com.limelight"));
        } finally {
            life.destroy();
        }
    }

    @Test
    public void appFlipOnLastChannelAlternatesBetweenLastTwoStreamingAppsAndSkipsLiveTv() {
        installApp(c, "in.startv.hotstar", 0, ApplicationInfo.CATEGORY_VIDEO);
        installApp(c, "com.google.android.youtube.tv", 0, ApplicationInfo.CATEGORY_VIDEO);

        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys hk = life.get();
            front(hk, "in.startv.hotstar");
            front(hk, "com.google.android.youtube.tv");

            assertEquals("in.startv.hotstar", hk.appFlipTarget());

            // Pressing LAST_CHANNEL inside YouTube flips straight back to Hotstar!
            shadowOf(hk).clearNextStartedActivities();
            assertTrue(press(hk, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_LAST_CHANNEL));
            Intent launched = shadowOf(hk).getNextStartedActivity();
            assertNotNull("LAST_CHANNEL flipped to previous app", launched);
            assertEquals("in.startv.hotstar", launched.getComponent().getPackageName());
            assertTrue(press(hk, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_LAST_CHANNEL));

            // Now Hotstar comes to front -> generic HID KEY_LAST (scan 405, KEYCODE_UNKNOWN in Generic.kl) flips back to YouTube!
            front(hk, "in.startv.hotstar");
            assertEquals("com.google.android.youtube.tv", hk.appFlipTarget());
            shadowOf(hk).clearNextStartedActivities();
            long t = SystemClock.uptimeMillis();
            assertTrue(hk.onKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN, 0, 0, 5, 405)));
            Intent flippedBack = shadowOf(hk).getNextStartedActivity();
            assertNotNull("Generic HID scan 405 (KEY_LAST) also triggers App Flip", flippedBack);
            assertEquals("com.google.android.youtube.tv", flippedBack.getComponent().getPackageName());
            assertTrue(hk.onKeyEvent(new KeyEvent(t, t + 10, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_UNKNOWN, 0, 0, 5, 405)));

            // In Live TV tuner app, LAST_CHANNEL stays untouched for previous-channel zapping!
            front(hk, "com.mediatek.wwtv.tvcenter");
            shadowOf(hk).clearNextStartedActivities();
            assertFalse("Live TV keeps LAST_CHANNEL for previous channel",
                    press(hk, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_LAST_CHANNEL));
            assertNull(shadowOf(hk).getNextStartedActivity());
        } finally {
            life.destroy();
        }
    }

    @Test
    public void buttonsWithoutAnAndroidNameHaveOne() {
        assertEquals("Star / Custom 1", HomeKeys.keyName("k" + HomeKeys.KEYCODE_MACRO_1));
        assertEquals("Profile", HomeKeys.keyName("k" + HomeKeys.KEYCODE_PROFILE_SWITCH));
        assertEquals("TV Menu", HomeKeys.keyName("k" + HomeKeys.KEYCODE_TV_CONTENTS_MENU));
        assertEquals("Hotkey 1", HomeKeys.keyName("k" + KeyEvent.KEYCODE_KATAKANA_HIRAGANA));
        assertEquals("Video app 1", HomeKeys.keyName("k" + HomeKeys.KEYCODE_VIDEO_APP_1));
    }

    @Test
    public void shieldRemoteFinderIntentResolvesOnlyWhenInstalled() {
        assertNull("Non-Shield TV returns null finder intent", RemoteKeys.finder(c));

        ShadowPackageManager spm = shadowOf(c.getPackageManager());
        ComponentName cn = new ComponentName("com.nvidia.remotelocator",
                "com.nvidia.remotelocator.ShieldRemoteLocatorActivity");
        ActivityInfo ai = spm.addActivityIfNotPresent(cn);
        android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
        ri.activityInfo = ai;
        spm.addResolveInfoForIntent(new Intent(Intent.ACTION_MAIN).setComponent(cn), ri);

        Intent finder = RemoteKeys.finder(c);
        assertNotNull("Shield Remote Locator resolves when installed", finder);
        assertEquals("com.nvidia.remotelocator", finder.getComponent().getPackageName());
    }
}

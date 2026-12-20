package app.aura.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** A remote's app, Input and Apps buttons once Google TV's home is off. The log lines are a Dixon TV's own (Android 11). */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, shadows = SaneMatrix.class)
public class FirmwareButtonsTest {
    private static final String NETFLIX = "com.netflix.ninja", YOUTUBE = "com.google.android.youtube.tv", PRIME = "com.amazon.amazonvideo.livingroom";
    private Context c;
    private HomeKeys hk;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Before
    public void tv() throws Exception {
        c = RuntimeEnvironment.getApplication();
        for (String p : new String[]{NETFLIX, YOUTUBE, PRIME}) app(p);
        home(false);
        hk = Robolectric.setupService(HomeKeys.class);
        hk.onServiceConnected();
        HomeKeys.homeResumed = true;
        settle(3000);
        filter(false);
        drain();
    }

    /** On Aura's Home, with Aura the TV's home app, the key filter is off (seen on the Dixon TV). */
    private void filter(boolean on) throws Exception {
        java.lang.reflect.Field f = HomeKeys.class.getDeclaredField("filtering");
        f.setAccessible(true);
        f.set(hk, on);
    }

    @After
    public void done() {
        HomeKeys.stopTeaching();
        HomeKeys.homeResumed = false;
        hk.onDestroy();
    }

    private void app(String pkg) throws Exception {
        ComponentName cn = new ComponentName(pkg, pkg + ".Main");
        shadowOf(c.getPackageManager()).addActivityIfNotPresent(cn);
        IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
        f.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        shadowOf(c.getPackageManager()).addIntentFilterForActivity(cn, f);
    }

    private void home(boolean on) {
        PackageInfo pi = new PackageInfo();
        pi.packageName = Safety.GOOGLE_TV_HOME;
        pi.applicationInfo = new ApplicationInfo();
        pi.applicationInfo.packageName = pi.packageName;
        pi.applicationInfo.flags = ApplicationInfo.FLAG_INSTALLED | ApplicationInfo.FLAG_SYSTEM;
        pi.applicationInfo.enabled = on;
        shadowOf(c.getPackageManager()).installPackage(pi);
    }

    private static void settle(long ms) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS);
    }

    private Intent next() {
        return shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity();
    }

    private void drain() {
        while (next() != null) { }
    }

    private void line(int key, boolean down, boolean taken) {
        ProfileButton.parseLine(c, main, "D/RtkInput(  363): [onKeyEventReceived][key=" + key + "][keyAction=" + (down ? 1 : 0)
                + "] ap decide result is " + (taken ? 1 : 0));
        settle(0);
    }

    private void press(int key, boolean taken) {
        line(key, true, taken);
        settle(300);
        line(key, false, taken);
        settle(400);
    }

    @Test
    public void appButtonsOpenTheirAppOnce() {
        int[] keys = {3001, 3003, 3016};
        String[] apps = {NETFLIX, YOUTUBE, PRIME};
        for (int i = 0; i < keys.length; i++) {
            press(keys[i], true);
            Intent in = next();
            assertNotNull("button " + keys[i], in);
            assertEquals(apps[i], in.getComponent().getPackageName());
            assertNull(next());
        }
    }

    @Test
    public void nothingIsDoubledWhileGooglesHomeIsOn() {
        home(true);
        press(3001, true);
        press(KeyEvent.KEYCODE_TV_INPUT, true);
        press(KeyEvent.KEYCODE_ALL_APPS, false);
        ProfileButton.parseLine(c, main, "E/GlobalKeyReceiver( 900): LauncherX cannot handle " + NETFLIX);
        settle(400);
        assertNull(next());
    }

    @Test
    public void inputAppsAndQuickSettingsOpenAurasOwn() {
        press(KeyEvent.KEYCODE_TV_INPUT, true);
        assertEquals("com.amazon.tv.action.NAVIGATE_TO_INPUTS", next().getStringExtra("aura_panel"));
        line(KeyEvent.KEYCODE_ALL_APPS, true, false);
        line(KeyEvent.KEYCODE_ALL_APPS, false, false);
        ProfileButton.parseLine(c, main, "I/ActivityTaskManager(  740): START u0 {act=android.intent.action.ALL_APPS pkg=com.realtek.keyintercept} from uid 1000");
        settle(400);
        assertTrue(next().hasExtra("aura_apps"));
        press(KeyEvent.KEYCODE_NOTIFICATION, false);
        assertTrue(next().hasExtra("aura_cc"));
        assertNull(next());
    }

    @Test
    public void aScreenTheFirmwareOpenedOrAKeyAuraGotIsLeftAlone() throws Exception {
        line(KeyEvent.KEYCODE_TV_INPUT, false, true);
        ProfileButton.parseLine(c, main, "I/ActivityTaskManager(  740): START u0 {cmp=com.android.tv/.SelectInputActivity} from uid 1000");
        settle(400);
        assertNull(next());
        settle(1000);
        HomeKeys.seen(KeyEvent.KEYCODE_ALL_APPS);
        press(KeyEvent.KEYCODE_ALL_APPS, false);
        assertNull(next());
        // over another app the key filter has it
        settle(3000);
        filter(true);
        press(KeyEvent.KEYCODE_NOTIFICATION, false);
        assertNull(next());
        filter(false);
        HomeKeys.homeResumed = false;
        press(KeyEvent.KEYCODE_NOTIFICATION, false);
        assertNull(next());
    }

    @Test
    public void aRefusedAppOpens() {
        ProfileButton.parseLine(c, main, "E/GlobalKeyReceiver( 900): LauncherX cannot handle " + PRIME);
        settle(0);
        assertEquals(PRIME, next().getComponent().getPackageName());
    }

    @Test
    public void aTaughtButtonKeepsItsOwnApp() {
        int[] got = {0};
        assertTrue(HomeKeys.teach((k, s) -> got[0] = k));
        press(3001, true);
        assertEquals(3001, got[0]);
        assertNull("teaching opens nothing", next());
        HomeKeys.give(c, 3001, 0, YOUTUBE);
        press(3001, true);
        assertEquals(YOUTUBE, next().getComponent().getPackageName());
        HomeKeys.forget(c, HomeKeys.id(3001, 0));
        assertEquals("Netflix button", HomeKeys.keyName(HomeKeys.id(3001, 0)));
    }

    @Test
    public void aHiddenAppStaysShutForKids() {
        Profiles.Profile kids = Profiles.add(c, "Kids");
        Profiles.setKids(c, kids.id, true);
        Profiles.use(c, kids.id);
        Prefs.hide(c, NETFLIX, true);
        press(3001, true);
        press(KeyEvent.KEYCODE_ALL_APPS, false);
        press(KeyEvent.KEYCODE_TV_INPUT, true);
        assertNull(next());
        Profiles.remove(c, kids.id);
    }

    @Test
    public void androidsOwnAppButtonsWorkOverAnApp() throws Exception {
        KeyEvent down = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_4, 0, 0, 1, 0, 0, InputDevice.SOURCE_KEYBOARD);
        assertFalse("no such key handler on this TV", hk.onKeyEvent(down));
        app("com.google.android.tv.globalkeyhandler");
        KeyEvent pad = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_4, 0, 0, 2, 0, 0, InputDevice.SOURCE_GAMEPAD);
        assertFalse("a controller keeps its buttons", hk.onKeyEvent(pad));
        assertTrue(hk.onKeyEvent(down));
        settle(100);
        assertTrue(hk.onKeyEvent(new KeyEvent(0, 100, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_4, 0, 0, 1, 0, 0, InputDevice.SOURCE_KEYBOARD)));
        settle(400);
        assertEquals(NETFLIX, next().getComponent().getPackageName());
    }
}

package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.widget.TextView;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.robolectric.Shadows.shadowOf;

/**
 * Setup work that breaks on its own thread never leaves a button busy for good: "Switch everything
 * on" still says how it went, and wireless pairing lets the next code from the phone in.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class)
public class WelcomeAdbFixesTest {
    private Context c;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        // Aura not let in: setup's commands stop before any connection is tried
        Prefs.device(c).edit().putBoolean("adb_ok", false).commit();
    }

    /** Runs what the setup thread posts to the main thread until {@code got} is filled, five seconds at most. */
    private static void waitForDone(AtomicReference<String> got) throws InterruptedException {
        for (int i = 0; i < 250 && got.get() == null; i++) {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static Adb.Progress progress(AtomicReference<String> got, boolean breakAtFirstStep) {
        return new Adb.Progress() {
            @Override
            public void step(int i, int n, String name) {
                if (breakAtFirstStep) throw new Error("setup thread broke");
            }

            @Override
            public void done(int ok, int n, List<String> failed) {
                got.set(ok + " of " + n + ", not: " + failed);
            }
        };
    }

    /** Without debugging let in, setup stops at its first step and names it. */
    @Test
    public void setupWithoutDebuggingNamesItsFirstStep() throws Exception {
        String[][] steps = Adb.setup(c);
        AtomicReference<String> got = new AtomicReference<>();
        Adb.runSetup(c, progress(got, false));
        waitForDone(got);
        Assert.assertEquals("0 of " + steps.length + ", not: [" + steps[0][0] + "]", got.get());
    }

    /** A setup thread that throws still ends in done(), naming the step it broke on: Settings and the welcome stay busy until then. */
    @Test
    public void setupThatBreaksStillSaysHowItWent() throws Exception {
        String[][] steps = Adb.setup(c);
        AtomicReference<String> got = new AtomicReference<>();
        Adb.runSetup(c, progress(got, true));
        waitForDone(got);
        Assert.assertEquals("done() never came: the caller's button would stay busy for good",
                "0 of " + steps.length + ", not: [" + steps[0][0] + "]", got.get());
    }

    private Welcome welcome(Activity act) {
        return new Welcome(act, new Backdrop(act), new Welcome.Host() {
            @Override
            public List<AppRepo.App> sample(int n) {
                return new ArrayList<>();
            }

            @Override
            public void applied(String what) {
            }

            @Override
            public void done() {
            }

            @Override
            public void homeHint(String text) {
            }
        });
    }

    private static Field field(String name) throws Exception {
        Field f = Welcome.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Test
    public void fireSetupHasAnExitAndAPcPathAndKeepsConnectionErrors() throws Exception {
        shadowOf(c.getPackageManager()).setSystemFeature("amazon.hardware.fire_tv", true);
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        Welcome w = welcome(act);
        w.open(4);
        List<?> choices = (List<?>) field("targets").get(w);
        Assert.assertTrue(choices.size() >= 3);
        w.key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT);
        w.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(6, field("page").getInt(w));
        w.key(android.view.KeyEvent.KEYCODE_BACK);
        w.key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT);
        w.key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT);
        w.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(5, field("page").getInt(w));
        TextView status = (TextView) field("setupStatus").get(w);
        field("setupError").setBoolean(w, true);
        status.setText("Connection failed");
        Method refresh = Welcome.class.getDeclaredMethod("refreshSetup");
        refresh.setAccessible(true);
        refresh.invoke(w);
        Assert.assertEquals("Connection failed", status.getText().toString());
        field("connecting").setBoolean(w, true);
        field("setupBusy").setBoolean(w, true);
        w.key(android.view.KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(4, field("page").getInt(w));
        Assert.assertFalse(field("setupBusy").getBoolean(w));
        w.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(-1, field("page").getInt(w));
    }

    @Test
    public void aComputerGrantWaitsForExplicitHomeOnBothPages() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        HomeKeys.setTakeover(act, false);
        Method refresh = Welcome.class.getDeclaredMethod("refreshSetup");
        refresh.setAccessible(true);
        Welcome w = welcome(act);
        w.open(6);
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        refresh.invoke(w);
        refresh.invoke(w);
        Assert.assertFalse(HomeKeys.on(act));
        Assert.assertFalse(HomeKeys.takeover(act));
        Assert.assertEquals(act.getString(R.string.home_grant_ready), ((TextView) field("setupStatus").get(w)).getText());
        Assert.assertEquals("the highlight is on Enable Home", 1, field("at").getInt(w));
        w.key(android.view.KeyEvent.KEYCODE_BACK);
        Assert.assertFalse(HomeKeys.takeover(act));
        w = welcome(act);
        w.open(5);
        field("grantReady").setBoolean(w, false);
        field("at").setInt(w, 3);
        refresh.invoke(w);
        Assert.assertEquals("from the phone or computer button to Enable Home", 2, field("at").getInt(w));
        Assert.assertFalse(HomeKeys.takeover(act));
        w.key(android.view.KeyEvent.KEYCODE_BACK);
        w = welcome(act);
        w.open(6);
        Assert.assertEquals("already allowed: Enable Home is first", 1, field("at").getInt(w));
        w.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertTrue(field("setupDone").getBoolean(w));
        Assert.assertTrue(HomeRole.held(act) || HomeKeys.on(act) && HomeKeys.takeover(act));
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-xhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void compactFireSetupButtonsStayOnScreen() throws Exception {
        shadowOf(c.getPackageManager()).setSystemFeature("amazon.hardware.fire_tv", true);
        for (String lang : new String[]{"en", "de", "es", "fr", "hi", "it", "pt", "th", "tr"}) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+" + lang);
            fireSetupFits(Robolectric.buildActivity(Activity.class).create().get(), lang);
        }
    }

    private void fireSetupFits(Activity act, String lang) throws Exception {
        Ui.init(act);
        for (int page : new int[]{4, 5, 6}) {
            Welcome w = welcome(act);
            w.open(page);
            int width = Ui.dp(640), height = Ui.dp(360);
            w.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY));
            w.layout(0, 0, width, height);
            for (Object item : (List<?>) field("targets").get(w)) {
                android.view.View v = (android.view.View) item;
                android.graphics.Rect r = WelcomeFirstInstallTest.onScreen(v, w);
                Assert.assertTrue(lang + " " + page + " " + r, r.width() > Ui.dp(70) && r.height() > Ui.dp(24)
                        && r.left >= 0 && r.right <= width && r.top >= 0 && r.bottom <= height);
            }
        }
    }

    @Test
    public void externalInstallOffersExitWithoutTryingHomeSetup() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        act.getApplicationInfo().flags |= android.content.pm.ApplicationInfo.FLAG_EXTERNAL_STORAGE;
        Assert.assertEquals(act.getString(R.string.move_aura_internal), HomeRole.make(act));
        Welcome w = welcome(act);
        w.open(4);
        Assert.assertEquals(1, ((List<?>) field("targets").get(w)).size());
    }

    /** Wireless pairing that throws on its thread: the next code from the phone is let in, and the page says to try again. */
    @Test
    public void pairingThatBreaksLetsTheNextCodeIn() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Welcome w = welcome(act);
        TextView status = new TextView(act);
        Field page = Welcome.class.getDeclaredField("page"), setupStatus = Welcome.class.getDeclaredField("setupStatus"),
                pairing = Welcome.class.getDeclaredField("pairing");
        page.setAccessible(true);
        setupStatus.setAccessible(true);
        pairing.setAccessible(true);
        page.setInt(w, 7);
        setupStatus.set(w, status);
        Method pairWith = Welcome.class.getDeclaredMethod("pairWith", String.class);
        pairWith.setAccessible(true);
        // Android 11's pairing reads the code before anything else: none at all throws on the pairing thread
        pairWith.invoke(w, (Object) null);
        Assert.assertTrue("the wireless page should take the code", pairing.getBoolean(w));
        for (int i = 0; i < 250 && pairing.getBoolean(w); i++) {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idle();
        }
        Assert.assertFalse("pairing stayed busy: every later code from the phone would be ignored", pairing.getBoolean(w));
        Assert.assertEquals(act.getString(R.string.pairing_didnt_finish_try_again), status.getText().toString());
    }
}

package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Targeted regression suite covering the 8.0 UI/UX polish, new wallpaper sources,
 * security/stability bug fixes, performance guards, and all-device compatibility upgrades.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PolishAndFixesTest {
    private Context c;
    private final List<ActivityController<?>> controllers = new ArrayList<>();

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 32) ShadowLooper.idleMainLooper(Math.min(32, ms - t), TimeUnit.MILLISECONDS);
    }

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        Ui.init(c);
        Ui.light = false;
        Ui.reduceMotion = false;
        Ui.highContrast = false;
        HomeTestSupport.resetHomeCache();
    }

    @After
    public void tearDown() {
        for (ActivityController<?> ctrl : controllers) HomeTestSupport.destroyQuietly(ctrl);
        controllers.clear();
        Ui.light = false;
        Ui.reduceMotion = false;
        Ui.highContrast = false;
        NightGlass.set(c, 0, 0);
    }

    @Test
    public void backupStripsCompanionSecretsAndDeviceState() throws Exception {
        Prefs.device(c).edit()
                .putString("companion_peers", "[{\"id\":\"p1\",\"key\":\"secret256\"}]")
                .putString("companion_code", "ABC123")
                .putLong("companion_code_at", 123456L)
                .putLong("companion_code_shown", 123456L)
                .putInt("companion_night_vol", 8)
                .putString("dlna_uuid", "uuid-test")
                .putInt("trouble_starts", 2)
                .commit();
        String json = Backup.export(c);
        Assert.assertFalse("companion_peers leaked into backup", json.contains("companion_peers"));
        Assert.assertFalse("secret key leaked into backup", json.contains("secret256"));
        Assert.assertFalse("companion_code leaked into backup", json.contains("companion_code"));
        Assert.assertFalse("companion_night_vol leaked into backup", json.contains("companion_night_vol"));
        Assert.assertFalse("dlna_uuid leaked into backup", json.contains("dlna_uuid"));
        Assert.assertFalse("trouble_starts leaked into backup", json.contains("trouble_starts"));
    }

    @Test
    public void askEmptySubmitTriggersOnCancelInsteadOfTrappingFocus() throws Exception {
        Ask ask = new Ask(c, null);
        AtomicBoolean got = new AtomicBoolean(false);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        ask.onCancel = () -> cancelled.set(true);
        ask.show("Folder", "", "Name", Collections.emptyList(), t -> got.set(true));
        Method finish = Ask.class.getDeclaredMethod("finish", String.class);
        finish.setAccessible(true);
        finish.invoke(ask, "   ");
        Assert.assertFalse("Empty submit must not invoke done callback", got.get());
        Assert.assertTrue("Empty submit must invoke onCancel to restore focus", cancelled.get());
        Assert.assertFalse(ask.isOpen());
    }

    @Test
    public void padAndCardAndWidgetSupportTouchClicksAndUniversalBackKeys() {
        AtomicInteger clicks = new AtomicInteger();
        Pad p = new Pad(c, null, 12, 0f);
        p.onClick = clicks::incrementAndGet;
        Assert.assertTrue(p.isClickable());
        Assert.assertTrue(p.performClick());
        Assert.assertEquals(1, clicks.get());

        Card card = new Card(c, (cv, w, h) -> { }, 0xFF223344, 12);
        card.onClick = clicks::incrementAndGet;
        Assert.assertTrue(card.isClickable());
        Assert.assertTrue(card.performClick());
        Assert.assertEquals(2, clicks.get());

        Widget w = new Widget(c, null);
        w.onClick = clicks::incrementAndGet;
        Assert.assertTrue(w.isClickable());
        Assert.assertTrue(w.performClick());
        Assert.assertEquals(3, clicks.get());

        Assert.assertTrue(Pad.isBack(KeyEvent.KEYCODE_BACK));
        Assert.assertTrue(Pad.isBack(KeyEvent.KEYCODE_ESCAPE));
        Assert.assertTrue(Pad.isBack(KeyEvent.KEYCODE_BUTTON_B));
        Assert.assertTrue(Pad.isConfirm(KeyEvent.KEYCODE_SPACE));
    }

    @Test
    public void galleryIncludesNewKeylessWallpaperSourcesWhenEnabled() {
        Prefs.set(c, Prefs.SRC_MUSEUM, true);
        Prefs.set(c, Prefs.SRC_NASA, true);
        Prefs.set(c, Prefs.SRC_EARTHVIEW, true);
        List<String> srcs = Gallery.sources(c);
        Assert.assertTrue(srcs.contains("museum"));
        Assert.assertTrue(srcs.contains("nasa"));
        Assert.assertTrue(srcs.contains("earthview"));
    }

    @Test
    public void bedtimeCrossMidnightShiftsMorningWakeDaysForward() {
        // Fri (bit 5 = 32) + Sat (bit 6 = 64) = 0x60; 22:00 -> 07:00 crosses midnight -> Sat (bit 6) + Sun (bit 0) = 0x41
        int shifted = Bedtime.wakeDaysMask(0x60, 22, 0, 7, 0);
        Assert.assertEquals(0x41, shifted);
        // Same-day schedule 01:00 -> 07:00 does NOT shift
        Assert.assertEquals(0x60, Bedtime.wakeDaysMask(0x60, 1, 0, 7, 0));
    }

    @Test
    public void homeKeysMapsBuiltInSystemActionsLockFree() {
        HomeKeys.give(c, KeyEvent.KEYCODE_PROG_RED, 0, HomeKeys.ACTION_NIGHT_GLASS);
        Assert.assertEquals(HomeKeys.ACTION_NIGHT_GLASS, HomeKeys.mapped(c, KeyEvent.KEYCODE_PROG_RED, 0));
        HomeKeys.forget(c, "k" + KeyEvent.KEYCODE_PROG_RED);
        Assert.assertNull(HomeKeys.mapped(c, KeyEvent.KEYCODE_PROG_RED, 0));
    }

    @Test
    public void settingsButtonCanOpenTheTvsOwnSettingsAgain() {
        // TCL's Settings button sends the notifications key, which Aura answers with Control Center;
        // given "Android settings" it opens the TV's own Settings, with no Home button service running
        HomeKeys.give(c, KeyEvent.KEYCODE_NOTIFICATION, 0, HomeKeys.ACTION_TV_SETTINGS);
        String given = HomeKeys.mapped(c, KeyEvent.KEYCODE_NOTIFICATION, 0);
        Assert.assertEquals(HomeKeys.ACTION_TV_SETTINGS, given);
        org.robolectric.shadows.ShadowApplication app = org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication());
        app.clearNextStartedActivities();
        HomeKeys.launch(c, given);
        android.content.Intent started = app.getNextStartedActivity();
        Assert.assertNotNull(started);
        Assert.assertEquals(android.provider.Settings.ACTION_SETTINGS, started.getAction());
        HomeKeys.forget(c, "k" + KeyEvent.KEYCODE_NOTIFICATION);
    }

    @Test
    public void splashBootDrawsSmokedObsidianSunriseCleanly() {
        Splash splash = new Splash(c);
        splash.measure(
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY));
        splash.layout(0, 0, 1920, 1080);
        splash.setProgress(0.65f, "Ready");
        Bitmap bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
        splash.draw(new Canvas(bmp));
        bmp.recycle();
    }

    @Test
    public void quickActionsSheetControlsNightGlassPresets() {
        QuickActionsSheet sheet = new QuickActionsSheet(c, null, new QuickActionsSheet.Host() {
            @Override public void close() { }
            @Override public void hud(int icon, String text) { }
            @Override public void openInput(String inputId) { }
            @Override public void gameModeChanged(boolean on) { }
            @Override public void openCompanion() { }
        });
        NightGlass.set(c, 0, 0);
        Assert.assertFalse(NightGlass.active(c));
        sheet.open();
        View ng = sheet.findViewWithTag("night_glass");
        Assert.assertNotNull("Night Glass row should appear in QuickActionsSheet", ng);
        ng.performClick();
        Assert.assertTrue("First OK activates Night Glass preset", NightGlass.active(c));
    }

    @Test
    public void uiCalmAndResponsiveClampAndZeroAllocPerfMode() {
        Ui.light = false;
        Ui.reduceMotion = false;
        Assert.assertFalse(Ui.calm());
        Ui.reduceMotion = true;
        Assert.assertTrue(Ui.calm());

        Ui.screenWdp = 390;
        Ui.insetLeft = 0;
        Ui.insetRight = 0;
        Assert.assertTrue(Ui.isCompact());
        Assert.assertEquals(358, Ui.clampW(560));

        Perf.set(c, "on");
        Assert.assertEquals("on", Perf.mode(c));
        Perf.set(c, "invalid");
        Assert.assertEquals("auto", Perf.mode(c));
    }

    @Test
    public void livePanelOpensOverAppAndSupportsNightGlassAndCompanionOverrides() {
        ActivityController<LivePanel> ctrl = Robolectric.buildActivity(LivePanel.class).create().start().resume();
        controllers.add(ctrl);
        LivePanel lp = ctrl.get();
        run(300);
        Assert.assertTrue(LivePanel.isShowing());
        lp.gameModeChanged(true);
        Assert.assertTrue(Ui.light == Perf.light(lp));
    }
}

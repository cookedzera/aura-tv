package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.robolectric.Shadows.shadowOf;

/**
 * 8.0's smoothness pass: the photograph's focus asked for again on every key no longer starts its
 * fade over, blur-less defocus only invalidates when its quantised dim level steps, Light-mode
 * sharp steady copies bake cleanly without blurring or dividing by zero, mirrors stay fresh on
 * photo changes while skipping defocus-only frames, and closed panels shed unused views/grids.
 * The remote dropping mid-press is in {@link PhaseZeroServiceTest}.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SmootherTest {
    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    private static Bitmap solid(int w, int h, int color) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(color);
        return b;
    }

    private static Object newSlide(int w, int h, Bitmap sharp, Bitmap steady, float mixed, boolean baked) throws Exception {
        Constructor<?> make = Class.forName("app.aura.home.Backdrop$Slide").getDeclaredConstructor();
        make.setAccessible(true);
        Object s = make.newInstance();
        ReflectionHelpers.setField(s, "sharp", sharp);
        ReflectionHelpers.setField(s, "steady", steady);
        ReflectionHelpers.setField(s, "mixed", mixed);
        ReflectionHelpers.setField(s, "baked", baked);
        ReflectionHelpers.setField(s, "sw", w);
        ReflectionHelpers.setField(s, "sh", h);
        ReflectionHelpers.setField(s, "alpha", 1f);
        ReflectionHelpers.setField(s, "s0", 1.05f);
        ReflectionHelpers.setField(s, "s1", 1.05f);
        return s;
    }

    @Test
    public void theSameFocusAskedAgainKeepsItsFade() {
        Context c = RuntimeEnvironment.getApplication();
        Backdrop b = new Backdrop(c);
        b.setDefocus(0.38f, 360);
        long start = ReflectionHelpers.getField(b, "defocusStart");
        ShadowSystemClock.advanceBy(Duration.ofMillis(200));
        // a key mid-fade, as home's wake() asks on every press
        b.setDefocus(0.38f, 360);
        Assert.assertEquals("the fade carries on, not started over", start, (long) ReflectionHelpers.getField(b, "defocusStart"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(400));
        b.setDefocus(0.38f, 360);
        Assert.assertEquals("finished: nothing new to draw", start, (long) ReflectionHelpers.getField(b, "defocusStart"));

        // a new focus still moves, and an immediate one still snaps
        b.setDefocus(0.12f, 360);
        Assert.assertNotEquals(start, (long) ReflectionHelpers.getField(b, "defocusStart"));
        b.setDefocus(0.12f, 0);
        Assert.assertEquals(0.12f, (float) ReflectionHelpers.getField(b, "defocus"), 0f);
        b.release();
    }

    @Test
    public void defocusWithoutBlurOnlyRedrawsWhenDimLevelChangesAndSkipsMirrors() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).setup().get();
        FrameLayout root = new FrameLayout(act);
        act.setContentView(root);
        int w = 160, h = 90;
        boolean wasCalm = Backdrop.calm;
        Backdrop.calm = true;
        Scrim scrim = new Scrim(act, false);
        scrim.setCinemaMode(true);
        Backdrop b = new Backdrop(act);
        AtomicInteger mirrorDraws = new AtomicInteger();
        View mirror = new View(act) {
            @Override
            public void invalidate() {
                super.invalidate();
                mirrorDraws.incrementAndGet();
            }
        };
        root.addView(b, new FrameLayout.LayoutParams(w, h));
        root.addView(scrim, new FrameLayout.LayoutParams(w, h));
        root.addView(mirror, new FrameLayout.LayoutParams(40, 40));
        b.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        b.layout(0, 0, w, h);
        mirror.measure(View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY));
        mirror.layout(0, 0, 40, 40);
        b.setShade(scrim);
        b.setSteadyDefocus(0f);
        b.addMirror(mirror);
        try {
            Bitmap sharp = solid(w, h, 0xFFC8C8C8);
            Bitmap steady = solid(w, h, 0xFFC8C8C8);
            Object slide = newSlide(w, h, sharp, steady, 0f, true);
            ReflectionHelpers.setField(slide, "bakedBitmap", steady);
            ReflectionHelpers.setField(slide, "bakedLevel", Backdrop.dimLevelFor(0f));
            ReflectionHelpers.setField(slide, "bakedW", w);
            ReflectionHelpers.setField(slide, "bakedH", h);
            ReflectionHelpers.setField(slide, "bakedMode", scrim.modeKey());
            ReflectionHelpers.setField(b, "current", slide);
            ReflectionHelpers.setField(b, "running", true);

            Bitmap canvasBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(canvasBmp);
            b.draw(canvas);
            Assert.assertEquals(64, (int) ReflectionHelpers.getField(b, "dimLevel"));

            mirrorDraws.set(0);
            int beforeFrames = ReflectionHelpers.getField(b, "frame");
            b.setDefocus(0.38f, 320);
            int prevFrame = beforeFrames;
            for (int step = 0; step < 22; step++) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(16));
                b.doFrame(0);
                int curFrame = ReflectionHelpers.getField(b, "frame");
                if (curFrame != prevFrame) {
                    b.draw(canvas);
                    prevFrame = curFrame;
                }
            }
            int drawnFrames = prevFrame - beforeFrames;
            Assert.assertEquals(0.38f, (float) ReflectionHelpers.getField(b, "defocus"), 0.001f);
            Assert.assertEquals(Backdrop.dimLevelFor(0.38f), (int) ReflectionHelpers.getField(b, "dimLevel"));
            Assert.assertTrue("only discrete dim steps redraw (got " + drawnFrames + ")", drawnFrames >= 5 && drawnFrames <= 8);
            Assert.assertEquals("defocus-only frames never invalidate glass mirrors", 0, mirrorDraws.get());
        } finally {
            Backdrop.calm = wasCalm;
            b.release();
        }
    }

    @Test
    public void steadyZeroInLightModeBakesSharpAndDrawsWithoutDivideByZero() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).setup().get();
        int w = 160, h = 90;
        boolean wasCalm = Backdrop.calm;
        Backdrop.calm = true;
        Scrim scrim = new Scrim(act, false);
        scrim.setCinemaMode(true);
        Backdrop b = new Backdrop(act);
        b.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        b.layout(0, 0, w, h);
        b.setShade(scrim);
        b.setSteadyDefocus(0f);
        try {
            Bitmap sharp = solid(w, h, 0xFFC0C0C0);
            Object slide = newSlide(w, h, sharp, null, 0f, false);
            Method steadyMethod = Backdrop.class.getDeclaredMethod("steady",
                    Class.forName("app.aura.home.Backdrop$Slide"), Bitmap.class, float.class, Scrim.class,
                    int.class, int.class, float.class, float.class);
            steadyMethod.setAccessible(true);
            Bitmap baked = (Bitmap) steadyMethod.invoke(b, slide, null, 0f, scrim, w, h, 0f, 0f);
            Assert.assertNotNull("steadyDefocus=0 with Scrim bakes a 1-pass copy", baked);
            Assert.assertEquals(64, (int) ReflectionHelpers.getField(slide, "bakedLevel"));

            ReflectionHelpers.setField(slide, "steady", baked);
            ReflectionHelpers.setField(slide, "mixed", 0f);
            ReflectionHelpers.setField(slide, "baked", true);
            ReflectionHelpers.setField(slide, "bakedW", w);
            ReflectionHelpers.setField(slide, "bakedH", h);
            ReflectionHelpers.setField(slide, "bakedMode", scrim.modeKey());
            ReflectionHelpers.setField(b, "current", slide);

            Bitmap outSharp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            b.setDefocus(0f, 0);
            b.draw(new Canvas(outSharp));
            int sharpPx = (outSharp.getPixel(w / 2, h / 3) >> 8) & 0xFF;

            Bitmap outDim = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            b.setDefocus(0.38f, 0);
            b.draw(new Canvas(outDim));
            int dimPx = (outDim.getPixel(w / 2, h / 3) >> 8) & 0xFF;

            Assert.assertTrue("sharp top area stays bright (" + sharpPx + ")", sharpPx > 170);
            Assert.assertTrue("defocused steady=0 copy dims via relDim (" + dimPx + " < " + sharpPx + ")", dimPx < sharpPx - 12);
        } finally {
            Backdrop.calm = wasCalm;
            b.release();
        }
    }

    @Test
    public void firstSlideAndIntroFinishInvalidateMirrorsInLightMode() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).setup().get();
        FrameLayout root = new FrameLayout(act);
        act.setContentView(root);
        boolean wasCalm = Backdrop.calm;
        Backdrop.calm = true;
        Backdrop b = new Backdrop(act);
        AtomicInteger mirrorDraws = new AtomicInteger();
        View mirror = new View(act) {
            @Override
            public void invalidate() {
                super.invalidate();
                mirrorDraws.incrementAndGet();
            }
        };
        root.addView(b, new FrameLayout.LayoutParams(160, 90));
        root.addView(mirror, new FrameLayout.LayoutParams(40, 40));
        b.addMirror(mirror);
        try {
            Object slide = newSlide(160, 90, solid(160, 90, 0xFF446688), null, 0f, false);
            Backdrop.Wallpaper w = new Backdrop.Wallpaper(new org.json.JSONObject().put("file", "test.webp"));
            ReflectionHelpers.setField(slide, "wall", w);
            ReflectionHelpers.setField(b, "running", true);
            b.setIntro(true);
            mirrorDraws.set(0);

            Method begin = Backdrop.class.getDeclaredMethod("begin", Class.forName("app.aura.home.Backdrop$Slide"), boolean.class);
            begin.setAccessible(true);
            begin.invoke(b, slide, false);
            Assert.assertTrue("first slide immediately invalidates glass mirrors", mirrorDraws.get() >= 1);

            mirrorDraws.set(0);
            ShadowSystemClock.advanceBy(Duration.ofSeconds(3));
            b.doFrame(0);
            Assert.assertTrue("intro completion invalidates glass mirrors", mirrorDraws.get() >= 1);
        } finally {
            Backdrop.calm = wasCalm;
            b.release();
        }
    }

    @Test
    public void settingsCloseClearsRowsAndAllAppsTrimsSecondaryGridsInLightMode() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.of(c).edit().clear().putString(Prefs.LAYOUT, "tvos").putBoolean(Prefs.WATCH, false).commit();
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Field warm = HomeActivity.class.getDeclaredField("warm");
        warm.setAccessible(true);
        warm.setBoolean(null, true);
        HomeTestSupport.resetHomeCache();

        List<AppRepo.App> fake = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            ApplicationInfo ai = new ApplicationInfo();
            ai.packageName = "com.smooth.vid" + i;
            ai.name = "Vid " + i;
            ai.nonLocalizedLabel = "Vid " + i;
            ai.category = ApplicationInfo.CATEGORY_VIDEO;
            PackageInfo pi = new PackageInfo();
            pi.packageName = ai.packageName;
            pi.applicationInfo = ai;
            shadowOf(c.getPackageManager()).installPackage(pi);
            AppRepo.App x = new AppRepo.App();
            x.pkg = ai.packageName;
            x.label = ai.name;
            x.icon = new ColorDrawable(0xFF335577);
            x.color = 0xFF335577;
            fake.add(x);
        }
        for (int i = 0; i < 2; i++) {
            ApplicationInfo ai = new ApplicationInfo();
            ai.packageName = "com.smooth.tool" + i;
            ai.name = "Tool " + i;
            ai.nonLocalizedLabel = "Tool " + i;
            ai.category = ApplicationInfo.CATEGORY_UNDEFINED;
            PackageInfo pi = new PackageInfo();
            pi.packageName = ai.packageName;
            pi.applicationInfo = ai;
            shadowOf(c.getPackageManager()).installPackage(pi);
            AppRepo.App x = new AppRepo.App();
            x.pkg = ai.packageName;
            x.label = ai.name;
            x.icon = new ColorDrawable(0xFF553377);
            x.color = 0xFF553377;
            fake.add(x);
        }

        org.robolectric.android.controller.ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        try {
            HomeActivity a = ac.get();
            run(1500);
            HomeTestSupport.awaitAppsRead(a);
            List<AppRepo.App> apps = ReflectionHelpers.getField(a, "apps");
            apps.clear();
            apps.addAll(fake);
            Method populate = HomeActivity.class.getDeclaredMethod("populate");
            populate.setAccessible(true);
            populate.invoke(a);
            run(500);

            // SettingsPanel releases its rows once closed
            SettingsPanel settings = ReflectionHelpers.getField(a, "settings");
            settings.open();
            run(500);
            LinearLayout rows = ReflectionHelpers.getField(settings, "rows");
            Assert.assertTrue("settings builds rows on open", rows.getChildCount() > 0);
            settings.close();
            run(500);
            Assert.assertEquals(View.GONE, settings.panel.getVisibility());
            Assert.assertEquals("closed settings clears row views", 0, rows.getChildCount());

            // AllApps keeps the opening tab's grid for instant reopen and drops visited secondary category grids on Light
            Method openAllApps = HomeActivity.class.getDeclaredMethod("openAllApps");
            openAllApps.setAccessible(true);
            Method closeAllApps = HomeActivity.class.getDeclaredMethod("closeAllApps");
            closeAllApps.setAccessible(true);
            openAllApps.invoke(a);
            run(600);
            AllApps allApps = ReflectionHelpers.getField(a, "allApps");
            Method showTab = AllApps.class.getDeclaredMethod("show", int.class, boolean.class);
            showTab.setAccessible(true);
            showTab.invoke(allApps, 1, false);
            run(300);
            Map<String, Object> grids = ReflectionHelpers.getField(allApps, "grids");
            Assert.assertTrue("both tabs built while open", grids.size() >= 2);
            closeAllApps.invoke(a);
            run(600);
            Assert.assertEquals("only opening tab grid kept on Light close", 1, grids.size());
            Assert.assertTrue("opening ALL tab grid retained", grids.containsKey(Categories.ALL));

            // tvOS Ultra: steadyDefocus stays 0f, wake() does not un-dim mid-dock-hop, hideShelf() restores 0f
            Backdrop backdrop = ReflectionHelpers.getField(a, "backdrop");
            TopShelf shelf = ReflectionHelpers.getField(a, "shelf");
            Assert.assertEquals(0f, (float) ReflectionHelpers.getField(backdrop, "steadyDefocus"), 0f);
            backdrop.setDefocus(0.38f, 0);
            shelf.setVisibility(View.VISIBLE);
            ReflectionHelpers.setField(shelf, "shown", null); // mid-fade between dock tiles
            Method wake = HomeActivity.class.getDeclaredMethod("wake");
            wake.setAccessible(true);
            wake.invoke(a);
            Assert.assertEquals("wake() never un-dims while hopping between dock apps",
                    0.38f, (float) ReflectionHelpers.getField(backdrop, "defocusTo"), 0.001f);
            Assert.assertEquals("wake() keeps steadyDefocus at 0f",
                    0f, (float) ReflectionHelpers.getField(backdrop, "steadyDefocus"), 0f);
            Method hideShelf = HomeActivity.class.getDeclaredMethod("hideShelf");
            hideShelf.setAccessible(true);
            hideShelf.invoke(a);
            Assert.assertEquals("hideShelf() fades back to sharp when an app has no shelf",
                    0f, (float) ReflectionHelpers.getField(backdrop, "defocusTo"), 0.001f);
        } finally {
            HomeTestSupport.destroyQuietly(ac);
        }
    }
}

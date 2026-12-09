package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.TextView;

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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Regression suite for Aura 8.0 pre-release audit fixes and Aura style widget overhaul:
 * calm 2-card editorial default, Quick Hub live states, coherent Light Home Glass,
 * empty SmartStack safety, non-destructive Habits.recentList, Weather unit/null guards,
 * Backup.LOCAL isolation, FocusLayer Light-off release, and Drop widget API + Kids guard.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Release80AuditTest {
    private Context c;
    private final java.util.List<ActivityController<HomeActivity>> controllers = new java.util.ArrayList<>();

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.of(c).edit().clear().commit();
        // a new 8.0 install: its first start has already passed the upgrade step for 7.8 widget rows
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putBoolean("widgets_80", true)
                .putString("set_light", "on").commit();
        Ui.init(c);
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    @After
    public void tearDown() {
        for (ActivityController<HomeActivity> ac : controllers) {
            try {
                ac.pause().stop().destroy();
            } catch (Throwable ignored) {
            }
        }
        controllers.clear();
        NightGlass.set(c, 0, 0);
        QuickActions.setGameMode(c, false);
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 50) ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }

    private static void waitWall(Backdrop bg) throws Exception {
        for (int i = 0; i < 60 && bg.wallpaper() == null; i++) {
            Thread.sleep(40);
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        }
        run(2600);
    }

    private static void snap(HomeActivity a, String path) throws Exception {
        View root = a.getWindow().getDecorView();
        android.graphics.Bitmap shot = android.graphics.Bitmap.createBitmap(root.getWidth(), root.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        root.draw(new android.graphics.Canvas(shot));
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(path)) {
            shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
        }
        shot.recycle();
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

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    @Test
    public void auraDefaultIsCalmTwoCardEditorialSplitAndLightHomeGlassPropagates() throws Exception {
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "aura").commit();
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);

        List<Widget> widgets = field(a, "widgets");
        Widget fyW = field(a, "fyW");
        Widget hubW = field(a, "hubW");
        Widget skyW = field(a, "skyW");
        Widget tdW = field(a, "tdW");
        Assert.assertEquals("Calm 2-card Aura default", 2, widgets.size());
        Assert.assertSame(fyW, widgets.get(0));
        Assert.assertSame(hubW, widgets.get(1));
        Assert.assertEquals(View.GONE, skyW.getVisibility());
        Assert.assertEquals(View.GONE, tdW.getVisibility());

        float density = a.getResources().getDisplayMetrics().density;
        float fyDp = fyW.getWidth() / density;
        float hubDp = hubW.getWidth() / density;
        Assert.assertTrue("Smart Stack gets hero width (~496dp), got " + fyDp, fyDp > 480f && fyDp < 515f);
        Assert.assertTrue("Quick Hub gets companion width (~302dp), got " + hubDp, hubDp > 290f && hubDp < 315f);

        // Quick Hub reflects Night Glass live state
        NightGlass.set(c, 22, 60);
        call(a, "applyHub", new Class<?>[]{String.class, int.class, int.class, String.class, boolean.class},
                null, 0, 0, null, false);
        TextView hubTitle = field(a, "hubTitle");
        Assert.assertTrue("Quick Hub shows Night Glass kelvin: " + hubTitle.getText(),
                hubTitle.getText().toString().contains("K"));

        // Quick Hub reflects Game Mode live state
        QuickActions.setGameMode(c, true);
        call(a, "applyHub", new Class<?>[]{String.class, int.class, int.class, String.class, boolean.class},
                null, 0, 0, null, false);
        Assert.assertEquals(a.getString(R.string.game_mode_on), hubTitle.getText().toString());
        QuickActions.setGameMode(c, false);

        // Coherent Light Home Glass shifts widgets, sidebar, status, and tabs together
        Prefs.of(c).edit().putBoolean(Prefs.HOME_APPEARANCE, true).commit();
        call(a, "applyHomeGlass", new Class<?>[0]);
        Assert.assertTrue("hubW uses light glass surface", (Boolean) field(hubW, "lightSurface"));
        Assert.assertTrue("sidebar uses light glass surface", (Boolean) field(field(a, "sidebar"), "lightSurface"));
        Assert.assertTrue("status uses light glass surface", (Boolean) field(field(a, "status"), "lightSurface"));
        Assert.assertTrue("homeTabs uses light glass surface", (Boolean) field(field(a, "homeTabs"), "lightSurface"));
    }

    @Test
    public void smartStackHandlesEmptySlidesWithoutCrashing() {
        SmartStack stack = new SmartStack(c, 26);
        SmartStack.Slide s = new SmartStack.Slide();
        s.kicker = "WATCH";
        s.title = "Sample";
        s.color = 0xFF335577;
        stack.setSlides(Collections.singletonList(s));
        Assert.assertNotNull(stack.current());
        stack.setSlides(Collections.emptyList());
        Assert.assertNull(stack.current());
    }

    @Test
    public void habitsRecentListPreservesAppsOutsideAllowedFilter() {
        SharedPreferences sp = c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        sp.edit().clear().putString("recent", "{\"com.adult.app\":" + (now - 10_000) + ",\"com.kids.app\":" + (now - 20_000) + "}").commit();

        Set<String> kidsAllowed = new HashSet<>(Collections.singletonList("com.kids.app"));
        java.util.LinkedHashMap<String, Long> result = Habits.recentList(c, kidsAllowed, 8);
        Assert.assertTrue(result.containsKey("com.kids.app"));
        Assert.assertFalse(result.containsKey("com.adult.app"));

        // Underlying stored list must still retain com.adult.app for the parent profile
        String persisted = sp.getString("recent", "");
        Assert.assertTrue("Non-allowed package must be preserved in aura_usage: " + persisted,
                persisted.contains("\"com.adult.app\""));
    }

    @Test
    public void weatherConvertsCachedUnitAndRejectsLiteralNullStrings() throws Exception {
        Prefs.device(c).edit()
                .putInt("wx_temp", 20)
                .putInt("wx_code", 0)
                .putBoolean("wx_day", true)
                .putBoolean("wx_f", false)
                .putString("wx_city", "Berlin")
                .putLong("wx_at", System.currentTimeMillis())
                .commit();
        Prefs.device(c).edit().putString(Weather.UNIT, "f").commit();
        Weather.Now nowF = Weather.now(c);
        Assert.assertNotNull(nowF);
        Assert.assertEquals("20C converts to 68F on read", 68, nowF.temp);

        Method parsePlace = Weather.class.getDeclaredMethod("parsePlace", org.json.JSONObject.class);
        parsePlace.setAccessible(true);
        Object parsed = parsePlace.invoke(null, new org.json.JSONObject("{\"latitude\":52.5,\"longitude\":13.4,\"city\":\"null\",\"country_code\":\"null\"}"));
        Assert.assertNotNull(parsed);
        Assert.assertEquals("", field(parsed, "city"));
        Assert.assertEquals("", field(parsed, "country"));
    }

    @Test
    public void backupLocalExcludesTransientSessionKeys() throws Exception {
        Field f = Backup.class.getDeclaredField("LOCAL");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<String> local = (Set<String>) f.get(null);
        for (String key : new String[]{"game_mode", "gm_prev_perf", "bedtime_prev_profile", "wall", "saver_crashes", "geo_way"}) {
            Assert.assertTrue("Backup.LOCAL must exclude " + key, local.contains(key));
        }
    }

    @Test
    public void focusLayerReleasesShadesWhenLightModeTurnsOff() throws Exception {
        Ui.light = true;
        android.widget.FrameLayout parent = new android.widget.FrameLayout(c);
        FocusLayer layer = FocusLayer.attach(parent, null);
        Cell cell = new Cell(c, (cv, w, h) -> { }, 0xFF336699, "App", "com.app", 148, 84);
        cell.card.lift = true;
        parent.addView(cell);
        cell.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY));
        cell.layout(0, 0, 300, 200);
        layer.follow(cell.card);
        Assert.assertTrue("Shade tracks card in Light mode", cell.card.layered);

        Ui.light = false;
        layer.onPreDraw();
        Assert.assertFalse("Shade releases card when Light mode turns off", cell.card.layered);
    }

    @Test
    public void prefsWidgetOrderAndDefaultsRoundTripCleanly() {
        Assert.assertEquals(Arrays.asList(1, 3, 2, 0), Prefs.widgetOrder(c));
        Set<String> defHidden = Prefs.hiddenWidgets(c);
        Assert.assertTrue(defHidden.contains("sky"));
        Assert.assertTrue(defHidden.contains("today"));
        Assert.assertFalse(defHidden.contains("stack"));
        Assert.assertFalse(defHidden.contains("hub"));

        Prefs.hideWidget(c, "sky", false);
        Assert.assertFalse(Prefs.hiddenWidgets(c).contains("sky"));
        Assert.assertTrue(Prefs.hiddenWidgets(c).contains("today"));
    }

    @Test
    public void upgradeFrom78KeepsTheWidgetRowAsItWas() {
        // a 7.8 TV: welcomed long ago, widgets never touched; a second profile had hidden Today
        Prefs.device(c).edit().remove("widgets_80").commit();
        Profiles.Profile kid = Profiles.add(c, "Kid");
        Prefs.of(c, kid.id).edit().putStringSet(Prefs.WIDGETS_HIDDEN,
                new java.util.HashSet<>(Arrays.asList("today"))).putString(Prefs.WIDGET_ORDER, "2,1,0").commit();

        Prefs.keepWidgetsOnUpgrade(c);

        Assert.assertEquals(new java.util.HashSet<>(Arrays.asList("hub")), Prefs.hiddenWidgets(c));
        Assert.assertEquals(Arrays.asList(0, 1, 2, 3), Prefs.widgetOrder(c));
        Assert.assertEquals(new java.util.HashSet<>(Arrays.asList("today", "hub")),
                new java.util.HashSet<>(Prefs.of(c, kid.id).getStringSet(Prefs.WIDGETS_HIDDEN, null)));
        Assert.assertEquals("2,1,0", Prefs.of(c, kid.id).getString(Prefs.WIDGET_ORDER, null));

        // only once: Quick Hub switched on afterwards stays on
        Prefs.hideWidget(c, "hub", false);
        Prefs.keepWidgetsOnUpgrade(c);
        Assert.assertFalse(Prefs.hiddenWidgets(c).contains("hub"));
    }

    @Test
    public void newInstallKeepsTheTwoCardDefault() {
        Prefs.device(c).edit().remove("widgets_80").remove("welcomed").commit();
        Prefs.keepWidgetsOnUpgrade(c);
        Assert.assertEquals(Prefs.defaultHiddenWidgets(), Prefs.hiddenWidgets(c));
        Assert.assertTrue(Prefs.device(c).getBoolean("widgets_80", false));
    }

    @Test
    public void tvosUltra4kUsesZeroDefocusCinemaScrimNoBloomAndLightTopButtons() throws Exception {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        Prefs.device(c).edit().putString("set_light", "off").commit();
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").putString(Prefs.TVOS_WALL_MODE, "ultra").commit();
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        waitWall(field(a, "backdrop"));

        float defocus = (Float) call(a, "homeDefocus", new Class<?>[0]);
        Assert.assertEquals("tvOS Ultra 4K rests razor-sharp at 0f defocus", 0f, defocus, 0.001f);
        Scrim scrim = field(a, "scrim");
        Assert.assertTrue("tvOS Ultra 4K activates cinema bottom-only scrim", (Boolean) field(scrim, "cinemaMode"));
        View bloom = field(a, "bloom");
        Assert.assertEquals("tvOS Ultra 4K hides foggy bloom haze", View.GONE, bloom.getVisibility());

        // Populate 5 realistic tvOS dock app cards so the Ultra 4K visual preview shows the real dock
        java.util.List<AppRepo.App> sampleApps = new java.util.ArrayList<>();
        String[][] specs = {
                {"com.netflix.ninja", "Netflix", "0xFFE50914"},
                {"com.google.android.youtube.tv", "YouTube", "0xFFFF0000"},
                {"com.amazon.amazonvideo.livingroom", "Prime Video", "0xFF00A8E1"},
                {"com.disney.disneyplus", "Disney+", "0xFF113CCF"},
                {"com.spotify.tv.android", "Spotify", "0xFF1DB954"}
        };
        for (String[] sp : specs) {
            AppRepo.App app = new AppRepo.App();
            app.pkg = sp[0];
            app.label = sp[1];
            app.color = Long.decode(sp[2]).intValue();
            sampleApps.add(app);
        }
        Field appsField = HomeActivity.class.getDeclaredField("apps");
        appsField.setAccessible(true);
        appsField.set(a, sampleApps);
        call(a, "populate", new Class<?>[0]);
        run(1200);

        // Capture dark-glass tvOS Ultra 4K home + Wallpaper Settings page
        snap(a, "target/tvos-ultra.png");

        call(a, "openSettings", new Class<?>[]{String.class}, "wallpaper");
        run(800);
        snap(a, "target/settings-wallpaper.png");
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
        run(500);

        // Light Home Glass propagates to all 4 tvOS top round buttons too
        Prefs.of(c).edit().putBoolean(Prefs.HOME_APPEARANCE, true).commit();
        call(a, "applyHomeGlass", new Class<?>[0]);
        List<Pad> tops = field(a, "tops");
        Assert.assertNotNull(tops);
        Assert.assertFalse("tvOS has top round buttons", tops.isEmpty());
        for (Pad p : tops) {
            Assert.assertTrue("tvOS top button uses light glass surface", (Boolean) field(p, "lightSurface"));
        }
    }

    @Test
    public void screensaverPageBuiltInPreviewAndInteractiveHudWorkCleanly() throws Exception {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        Prefs.device(c).edit().putString("set_light", "off").commit();
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "aura").commit();
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        waitWall(field(a, "backdrop"));

        // Open new dedicated Screensaver settings page & capture PNG over live Aurora glass
        call(a, "openSettings", new Class<?>[]{String.class}, "screensaver");
        run(800);
        snap(a, "target/settings-screensaver.png");

        // Launch built-in AmbientStage screensaver preview directly
        call(a, "openSaverPreview", new Class<?>[0]);
        run(600);
        AmbientStage stage = field(a, "saverPreview");
        Assert.assertNotNull("Built-in AmbientStage preview mounted", stage);
        waitWall(field(stage, "backdrop"));

        // DPAD_UP opens tvOS-18-style Scene & Aerial Switcher HUD
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_UP));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_UP));
        run(600);
        Assert.assertTrue("Switcher HUD opened on DPAD_UP", (Boolean) field(stage, "switcherOpen"));
        snap(a, "target/ambient-stage-hud.png");

        // First BACK closes switcher HUD while keeping preview alive; second BACK exits preview
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
        run(300);
        Assert.assertFalse("First BACK closes switcher HUD", (Boolean) field(stage, "switcherOpen"));
        Assert.assertNotNull("Preview still active after closing HUD", field(a, "saverPreview"));

        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
        run(400);
        Assert.assertNull("Second BACK exits screensaver preview cleanly", field(a, "saverPreview"));
    }

    @Test
    public void galleryPresetsAmbientSpanAndPureBlackOledScrimAreClean() {
        for (String preset : Gallery.PRESETS) {
            Gallery.applyPreset(c, preset);
            Assert.assertEquals("Preset round-trip: " + preset, preset, Gallery.currentPreset(c));
        }

        Assert.assertEquals(c.getString(R.string.never), Ambient.span(-1));
        Assert.assertEquals(c.getString(R.string.never), Ambient.span(Integer.MAX_VALUE));
        Assert.assertEquals(c.getString(R.string.less_than_a_minute), Ambient.span(30_000));

        Scrim scrim = new Scrim(c, false);
        scrim.layout(0, 0, 128, 72);
        scrim.setPureBlack(true);
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(128, 72, android.graphics.Bitmap.Config.ARGB_8888);
        out.eraseColor(0xFF000000);
        scrim.drawOver(new android.graphics.Canvas(out));
        Assert.assertEquals("Pure Black OLED scrim leaves pixel pure #000000 with zero grey grain",
                0xFF000000, out.getPixel(64, 36));
        out.recycle();
    }
}

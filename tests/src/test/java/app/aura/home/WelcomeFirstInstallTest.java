package app.aura.home;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowPackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.robolectric.Shadows.shadowOf;

/** The first-install welcome from its first page to its last, and the Fire TV / universal TV ADB setup in it. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WelcomeFirstInstallTest {
    private Context c;
    private Drop drop;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        Prefs.device(c).edit().clear().commit();
        Prefs.of(c).edit().clear().commit();
    }

    @After
    public void tearDown() {
        if (drop != null) drop.stop();
        Profiles.use(c, Profiles.MAIN);
    }

    private Welcome makeWelcome(Activity act, List<String> appliedOut) {
        return new Welcome(act, new Backdrop(act), new Welcome.Host() {
            @Override
            public List<AppRepo.App> sample(int n) {
                return new ArrayList<>();
            }

            @Override
            public void applied(String what) {
                if (appliedOut != null) appliedOut.add(what);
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

    /** Where {@code v} is drawn in {@code root}, every scale on the way counted. */
    static android.graphics.Rect onScreen(View v, View root) {
        android.graphics.RectF r = new android.graphics.RectF(0, 0, v.getWidth(), v.getHeight());
        for (View p = v; p != root; p = (View) p.getParent()) {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(p.getScaleX(), p.getScaleY(), p.getPivotX(), p.getPivotY());
            m.mapRect(r);
            r.offset(p.getLeft(), p.getTop());
        }
        android.graphics.Rect out = new android.graphics.Rect();
        r.round(out);
        return out;
    }

    private static Welcome laidOut(Welcome w, int width, int height) {
        w.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        w.layout(0, 0, width, height);
        return w;
    }

    private static String shown(Welcome w) throws Exception {
        return field("layout").get(w) + " " + field("style").get(w);
    }

    /** The greeting, the layout, the look, then Home: chosen by remote, and Back the same way. */
    @Test
    public void everyChoiceInOrderAndBack() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        List<String> applied = new ArrayList<>();
        Welcome w = makeWelcome(act, applied);
        w.open(0);
        Assert.assertEquals("Get started and Keep defaults", 2, ((List<?>) field("targets").get(w)).size());
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(8, field("page").getInt(w));
        Assert.assertEquals("aura glass", shown(w));
        w.key(KeyEvent.KEYCODE_DPAD_RIGHT);
        Assert.assertEquals("moving along tries it", "tvos glass", shown(w));
        Assert.assertFalse("nothing is set until it's taken", Prefs.tvos(act));
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertTrue(Prefs.tvos(act));
        Assert.assertEquals(1, field("page").getInt(w));
        ((Runnable) field("applying").get(w)).run();
        Assert.assertEquals(java.util.Collections.singletonList("layout"), applied);
        w.key(KeyEvent.KEYCODE_DPAD_RIGHT);
        Assert.assertEquals("tvos aurora", shown(w));
        // down goes on to Continue, with the choice kept
        w.key(KeyEvent.KEYCODE_DPAD_DOWN);
        Assert.assertEquals(3, field("at").getInt(w));
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals("aurora", Prefs.tileStyle(act));
        int last = field("page").getInt(w);
        Assert.assertTrue("to " + last, last == 3 || last == 4);
        w.key(KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(1, field("page").getInt(w));
        Assert.assertEquals("back on the one chosen", 1, field("at").getInt(w));
        w.key(KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(8, field("page").getInt(w));
        Assert.assertEquals(1, field("at").getInt(w));
        // Back on the screen itself, up from the choices
        w.key(KeyEvent.KEYCODE_DPAD_UP);
        Assert.assertTrue(field("onBack").getBoolean(w));
        w.key(KeyEvent.KEYCODE_DPAD_DOWN);
        Assert.assertFalse(field("onBack").getBoolean(w));
        w.key(KeyEvent.KEYCODE_DPAD_UP);
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(0, field("page").getInt(w));
    }

    /** An air mouse: nothing takes focus while it's in use, so the click itself has to choose. */
    @Test
    public void aPointerChoosesToo() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).setup().get();
        Ui.init(act);
        Welcome w = makeWelcome(act, null);
        act.setContentView(w);
        w.open(8);
        laidOut(w, Ui.dp(960), Ui.dp(540));
        View dock = (View) ((List<?>) field("targets").get(w)).get(1);
        Assert.assertTrue(dock.isInTouchMode());
        dock.performClick();
        Assert.assertFalse(dock.hasFocus());
        Assert.assertEquals("tvos glass", shown(w));
    }

    /** "Keep defaults" changes nothing, and puts back what was chosen before it. */
    @Test
    public void keepDefaultsLeavesAuraAsItComes() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        String before = Prefs.tileStyle(act);
        Welcome w = makeWelcome(act, new ArrayList<>());
        w.open(0);
        for (int k : new int[]{KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER}) w.key(k);
        Assert.assertTrue(Prefs.tvos(act));
        for (int i = 0; i < 4 && field("page").getInt(w) != 0; i++) w.key(KeyEvent.KEYCODE_BACK);
        w.key(KeyEvent.KEYCODE_DPAD_RIGHT);
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertFalse(Prefs.tvos(act));
        Assert.assertEquals(before, Prefs.tileStyle(act));
        w.key(KeyEvent.KEYCODE_BACK);
        Assert.assertEquals("straight back to the greeting", 0, field("page").getInt(w));
    }

    /** The welcome and Home's own wallpaper are one picture, and it's there to read. */
    @Test
    public void theLakeIsAurasWallpaper() throws Exception {
        try (InputStream list = c.getAssets().open("wallpapers/wallpapers.json"); InputStream in = c.getAssets().open(WelcomeLake.PHOTO)) {
            byte[] b = new byte[8192];
            String json = new String(b, 0, list.read(b), StandardCharsets.UTF_8);
            Assert.assertTrue(json, json.contains("\"" + WelcomeLake.PHOTO.substring("wallpapers/".length()) + "\""));
            Bitmap lake = android.graphics.BitmapFactory.decodeStream(in);
            Assert.assertTrue(lake.getWidth() >= 1600);
        }
    }

    /** Fire TV never lets Home be taken without setup: from the home screen straight to the ways, and Back returns there. */
    @Test
    public void fireTvGoesStraightToTheWays() throws Exception {
        shadowOf(c.getPackageManager()).setSystemFeature("amazon.hardware.fire_tv", true);
        android.content.pm.PackageInfo fireHome = new android.content.pm.PackageInfo();
        fireHome.packageName = "com.amazon.tv.launcher";
        fireHome.applicationInfo = new android.content.pm.ApplicationInfo();
        fireHome.applicationInfo.packageName = fireHome.packageName;
        fireHome.applicationInfo.enabled = true;
        shadowOf(c.getPackageManager()).installPackage(fireHome);
        // and Home is its own, not Aura's
        c.getPackageManager().setComponentEnabledSetting(new ComponentName(c, HomeActivity.class),
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, android.content.pm.PackageManager.DONT_KILL_APP);
        Assert.assertFalse(HomeRole.held(c));
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        Welcome w = makeWelcome(act, null);
        w.open(1);
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(4, field("page").getInt(w));
        w.key(KeyEvent.KEYCODE_DPAD_RIGHT);
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(6, field("page").getInt(w));
        w.key(KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(4, field("page").getInt(w));
        w.key(KeyEvent.KEYCODE_BACK);
        Assert.assertEquals(1, field("page").getInt(w));
    }

    /** Every language, on a small TV and a tall-ish one: nothing leaves the screen, nothing gets too small to read. */
    @Test
    public void everyLanguageFitsAndDraws() throws Exception {
        java.io.File out = new java.io.File("target/welcome");
        out.mkdirs();
        for (String lang : new String[]{"en", "de", "es", "fr", "hi", "it", "pt", "th", "tr"}) {
            RuntimeEnvironment.setQualifiers("+" + lang);
            Activity act = Robolectric.buildActivity(Activity.class).setup().get();
            Ui.init(act);
            int width = Ui.dp(960), height = Ui.dp(540);
            for (int p : new int[]{0, 8, 1, 9, 3, 4, 5, 6, 7}) {
                Welcome w = makeWelcome(act, null);
                act.setContentView(w);
                w.open(p);
                laidOut(w, width, height);
                android.view.ViewGroup plane = (android.view.ViewGroup) ((android.view.ViewGroup) field("pageView").get(w)).getChildAt(0);
                for (int i = 0; i < plane.getChildCount(); i++) {
                    if (!(plane.getChildAt(i) instanceof android.widget.FrameLayout)) continue;
                    View words = ((android.view.ViewGroup) plane.getChildAt(i)).getChildAt(0);
                    Assert.assertTrue(lang + " page " + p + " shrunk to " + words.getScaleX(), words.getScaleX() >= .74f);
                    android.graphics.Rect r = onScreen(words, w);
                    Assert.assertTrue(lang + " page " + p + " " + r, r.left >= 0 && r.top >= 0 && r.right <= width && r.bottom <= height);
                }
                if (!lang.equals("de") && !lang.equals("th") && !lang.equals("hi")) continue;
                ((View) field("pageView").get(w)).animate().cancel();
                ((View) field("pageView").get(w)).setAlpha(1f);
                ((View) field("pageView").get(w)).setTranslationY(0f);
                // centred words find their middle just before a draw
                w.getViewTreeObserver().dispatchOnPreDraw();
                Bitmap b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                w.draw(new Canvas(b));
                try (java.io.FileOutputStream f = new java.io.FileOutputStream(new java.io.File(out, lang + p + ".png"))) {
                    b.compress(Bitmap.CompressFormat.PNG, 100, f);
                }
            }
        }
    }

    @Test
    public void homeAlreadyHeldStillOffersAdbPermissionUnlock() throws Exception {
        // Make Aura the resolved HOME activity (standard Android TV / generic TV box)
        ShadowPackageManager pm = shadowOf(c.getPackageManager());
        ComponentName homeCn = new ComponentName(c.getPackageName(), HomeActivity.class.getName());
        pm.addActivityIfNotPresent(homeCn);
        IntentFilter filter = new IntentFilter(Intent.ACTION_MAIN);
        filter.addCategory(Intent.CATEGORY_HOME);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        pm.addIntentFilterForActivity(homeCn, filter);
        Assert.assertTrue(HomeRole.held(c));
        Assert.assertFalse(Adb.essentialsGranted(c));

        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        Welcome w = makeWelcome(act, null);
        w.open(3);
        List<?> buttons = (List<?>) field("targets").get(w);
        Assert.assertEquals("Unlock TV permissions + Start watching", 2, buttons.size());
        // Pressing OK on primary button enters page 4 (Unlock TV features)
        w.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals(4, field("page").getInt(w));
    }

    /** One permission already there isn't all of them: Unlock still connects and grants the rest. */
    @Test
    public void unlockIsNotDoneWhileAPermissionIsMissing() throws Exception {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        Assert.assertFalse(Adb.essentialsGranted(c));
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        Method show = Welcome.class.getDeclaredMethod("show", int.class, int.class);
        show.setAccessible(true);
        for (int page : new int[]{5, 6}) {
            Welcome w = makeWelcome(act, null);
            w.open(3);
            field("permsOnly").setBoolean(w, true);
            show.invoke(w, page, 1);
            Assert.assertFalse("page " + page, field("grantReady").getBoolean(w));
            Assert.assertEquals(act.getString(page == 5 ? R.string.connect : R.string.home_recheck),
                    ((TextView) field("setupButton").get(w)).getText().toString());
            // the Home setup needs only that one
            field("permsOnly").setBoolean(w, false);
            show.invoke(w, page, 1);
            Assert.assertTrue("page " + page, field("grantReady").getBoolean(w));
        }
    }

    /** Android ends Aura as it is first let read the log: nothing may come after that step. */
    @Test
    @Config(sdk = {30, 31})
    public void theLogPermissionComesLast() {
        for (boolean here : new boolean[]{true, false}) {
            String[][] s = Adb.setup(c, here);
            for (int i = 0; i < s.length - 1; i++) Assert.assertFalse(s[i][1], s[i][1].contains("READ_LOGS"));
            Assert.assertTrue(s[s.length - 1][1].contains("pm grant " + c.getPackageName() + " android.permission.READ_LOGS"));
        }
    }

    /** From Android 13 Aura reads the log over its own link: the permission isn't asked for, or counted as missing. */
    @Test
    @Config(sdk = 34)
    public void newerAndroidSkipsTheLogPermission() {
        for (String[] s : Adb.setup(c)) Assert.assertFalse(s[1], s[1].contains("READ_LOGS"));
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.DUMP);
        for (Adb.PermStatus ps : Adb.audit(c)) if (ps.id.equals("logs")) Assert.assertTrue(ps.granted);
    }

    /** Restarted while the phone or computer grants: the welcome comes back on that page, and not once it was left. */
    @Test
    public void aRestartReturnsToThePhonePage() throws Exception {
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        Assert.assertFalse(Welcome.resuming(c));
        Welcome w = makeWelcome(act, null);
        w.open(6);
        field("permsOnly").setBoolean(w, true);
        Method show = Welcome.class.getDeclaredMethod("show", int.class, int.class);
        show.setAccessible(true);
        show.invoke(w, 6, 0);
        Assert.assertTrue(Welcome.resuming(c));
        Welcome again = makeWelcome(act, null);
        again.open();
        Assert.assertEquals(6, field("page").getInt(again));
        Assert.assertTrue(field("permsOnly").getBoolean(again));
        show.invoke(again, 4, -1);
        Assert.assertFalse(Welcome.resuming(c));
    }

    /** Asked only for permissions, setup leaves the Home button with whoever has it. */
    @Test
    public void unlockLeavesHomeAlone() throws Exception {
        String[][] all = Adb.setup(c), perms = Adb.withoutHome(c, all);
        Assert.assertTrue(perms.length > 0 && perms.length < all.length);
        for (String[] s : perms) {
            Assert.assertFalse(s[1], s[1].contains("set-home-activity"));
            Assert.assertFalse(s[1], s[1].contains("enabled_accessibility_services"));
        }
        HomeKeys.setTakeover(c, false);
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        Welcome w = makeWelcome(act, null);
        w.open(5);
        field("permsOnly").setBoolean(w, true);
        Method finish = Welcome.class.getDeclaredMethod("finishSetup", List.class);
        finish.setAccessible(true);
        finish.invoke(w, new Object[]{null});
        Assert.assertTrue(field("setupDone").getBoolean(w));
        Assert.assertFalse(HomeKeys.takeover(act));
        Assert.assertFalse(HomeKeys.on(act));
    }

    @Test
    public void fireTvAuditUpdatesLiveAndSetupPageServesDetails() throws Exception {
        shadowOf(c.getPackageManager()).setSystemFeature("amazon.hardware.fire_tv", true);
        Assert.assertEquals("Fire TV", Adb.platformLabel(c));
        Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 1);

        int[] before = Adb.auditCounts(c);
        Assert.assertTrue(before[1] >= 4);

        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                Manifest.permission.WRITE_SECURE_SETTINGS,
                Manifest.permission.DUMP,
                Manifest.permission.READ_LOGS);
        Settings.Secure.putString(c.getContentResolver(), "enabled_notification_listeners",
                new ComponentName(c, MediaWatch.class).flattenToString());

        int[] after = Adb.auditCounts(c);
        Assert.assertEquals("live audit reflects WRITE_SECURE_SETTINGS + MediaWatch + DUMP/READ_LOGS",
                before[0] + 3, after[0]);

        // Verify SetupPage scripts, Fire TV HTML, and live /setup/details route
        String cmd = new String(SetupPage.windows(c, "192.168.1.40"), StandardCharsets.UTF_8);
        Assert.assertTrue(cmd.contains("5555 1127 5114 7896 30105 31015"));
        Assert.assertTrue(cmd.contains("aura-ready"));
        Assert.assertFalse("windows script must use pure CRLF", cmd.replace("\r\n", "").contains("\n"));

        String sh = new String(SetupPage.unix(c, "192.168.1.40"), StandardCharsets.UTF_8);
        Assert.assertTrue(sh.contains("5555 1127 5114 7896 30105 31015"));
        Assert.assertTrue(sh.contains("aura-ready"));

        String html = new String(SetupPage.html(c, "192.168.1.40", "http://192.168.1.40:8080/k/setup"), StandardCharsets.UTF_8);
        Assert.assertTrue(html.contains("ON YOUR FIRE TV FIRST"));
        Assert.assertTrue(html.contains("atvTools"));
        Assert.assertTrue(html.contains("Bugjaeger"));
        Assert.assertTrue(html.contains("setup/details"));

        JSONObject details = new JSONObject(new String(SetupPage.details(c), StandardCharsets.UTF_8));
        Assert.assertTrue(details.getBoolean("ready"));
        Assert.assertTrue(details.getBoolean("fire"));
        Assert.assertTrue(details.getBoolean("adbOn"));
        Assert.assertEquals("Fire TV", details.getString("platform"));
        Assert.assertEquals(after[0], details.getInt("granted"));
        Assert.assertEquals(after[1], details.getInt("total"));

        Drop d = drop = new Drop(c, new Drop.Quiet()).only(SetupPage.ROUTES);
        String url = d.start();
        if (url != null) {
            HttpURLConnection h = (HttpURLConnection) new URL(url + "/setup/details").openConnection();
            Assert.assertEquals(200, h.getResponseCode());
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = h.getInputStream()) {
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            }
            JSONObject served = new JSONObject(b.toString("UTF-8"));
            Assert.assertEquals("Fire TV", served.getString("platform"));
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-xhdpi")
    public void allWelcomePagesFitCompactTv() throws Exception {
        shadowOf(c.getPackageManager()).setSystemFeature("amazon.hardware.fire_tv", true);
        Activity act = Robolectric.buildActivity(Activity.class).create().get();
        Ui.init(act);
        int width = Ui.dp(640), height = Ui.dp(360);
        for (int p : new int[]{0, 8, 1, 9, 3, 4, 5, 6, 7}) {
            Welcome w = makeWelcome(act, null);
            w.open(p);
            w.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            w.layout(0, 0, width, height);
            List<?> targets = (List<?>) field("targets").get(w);
            Assert.assertFalse("page " + p + " must expose focus targets", targets.isEmpty());
            for (Object item : targets) {
                View v = (View) item;
                Assert.assertTrue("page " + p + " target measured", v.getWidth() > 0 && v.getHeight() > 0);
            }
            // Also verify refreshSetup runs cleanly on pages 5 & 6
            if (p == 5 || p == 6) {
                Method refresh = Welcome.class.getDeclaredMethod("refreshSetup");
                refresh.setAccessible(true);
                refresh.invoke(w);
                TextView status = (TextView) field("setupStatus").get(w);
                Assert.assertNotNull(status);
                Assert.assertTrue(status.getText().length() > 0);
            }
        }
    }
}

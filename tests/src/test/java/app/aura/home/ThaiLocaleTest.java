package app.aura.home;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.KeyEvent;
import android.view.View;

import org.junit.Assert;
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

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies Thai (values-th) resources:
 * Thai strings load, every placeholder and plural matches English, and Home, Settings,
 * and Control Center render cleanly in Thai.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ThaiLocaleTest {
    private static final Pattern BLANK = Pattern.compile("%(\\d+)\\$[-#+ 0,(]*\\d*(?:\\.\\d+)?([a-zA-Z])");

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 100) ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
    }

    private static void call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        m.invoke(o, args);
    }

    private static String blanks(CharSequence s) {
        TreeMap<Integer, String> m = new TreeMap<>();
        Matcher x = BLANK.matcher(s);
        while (x.find()) m.put(Integer.parseInt(x.group(1)), x.group(2));
        return m.toString();
    }

    private static Resources in(Context c, String lang) {
        Configuration conf = new Configuration(c.getResources().getConfiguration());
        conf.setLocale(new Locale(lang));
        return c.createConfigurationContext(conf).getResources();
    }

    private static void maybeSnap(HomeActivity a, String name) throws Exception {
        String dir = System.getProperty("thai.shots.dir");
        if (dir == null || dir.isEmpty()) return;
        File out = new File(dir);
        if (!out.exists()) out.mkdirs();
        View root = a.getWindow().getDecorView();
        Bitmap shot = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(shot));
        try (FileOutputStream f = new FileOutputStream(new File(out, name + ".png"))) {
            shot.compress(Bitmap.CompressFormat.PNG, 100, f);
        }
    }

    @Test
    public void thaiPlaceholdersAndPluralsMatchEnglish() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Resources en = in(c, "en");
        Resources th = in(c, "th");

        Assert.assertEquals("การตั้งค่า", th.getString(R.string.settings));
        Assert.assertEquals("ศูนย์ควบคุม", th.getString(R.string.control_center_2));
        Assert.assertEquals("ภาพพักหน้าจอ", th.getString(R.string.screensaver));

        List<String> wrong = new ArrayList<>();
        for (Field f : R.string.class.getFields()) {
            int id = f.getInt(null);
            String want = blanks(en.getText(id)), got = blanks(th.getText(id));
            if (!want.equals(got)) wrong.add("th " + f.getName() + ": " + got + " instead of " + want);
        }
        for (Field f : R.plurals.class.getFields()) {
            int id = f.getInt(null);
            String want = blanks(en.getQuantityText(id, 5));
            for (int n : new int[]{0, 1, 2, 5}) {
                String got = blanks(th.getQuantityText(id, n));
                if (!want.equals(got) && !(n == 1 && got.equals("{}"))) {
                    wrong.add("th plural " + f.getName() + " (" + n + "): " + got + " instead of " + want);
                }
            }
        }
        Assert.assertTrue(String.join("\n", wrong), wrong.isEmpty());
    }

    @Test
    public void homeControlCenterAndSettingsOpenInThai() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);

        RuntimeEnvironment.setQualifiers("th-w960dp-h540dp-land-television-xhdpi");
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a = ac.get();
        run(2500);
        maybeSnap(a, "thai-home");
        Assert.assertEquals("การตั้งค่า", a.getString(R.string.settings));
        Assert.assertNotEquals("Never", Ambient.span(-1));

        call(a, "openCc", new Class<?>[]{boolean.class}, false);
        run(1200);
        maybeSnap(a, "thai-cc");
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
        run(600);

        call(a, "openSettings", new Class<?>[]{String.class}, "");
        run(1200);
        maybeSnap(a, "thai-settings");
        ac.pause().stop().destroy();
    }
}

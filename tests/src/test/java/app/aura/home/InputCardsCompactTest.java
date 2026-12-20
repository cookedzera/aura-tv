package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
import org.robolectric.shadows.ShadowBluetoothAdapter;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Verifies compact input cards, 9.5 sp state text, clean bottom clipping on overflow,
 * and unclipped focus growth across 2, 6, and 12 input sources.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class InputCardsCompactTest {
    private Context c;
    private ActivityController<HomeActivity> ac;
    private HomeActivity a;
    private ControlCenter cc;

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    private static void settle() throws Exception {
        for (int i = 0; i < 10; i++) {
            Thread.sleep(25);
            run(48);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static void call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        m.invoke(o, args);
    }

    private static List<InputSheet.Source> makeSources(int count) {
        String[][] catalog = {
                {"PlayStation 5", "HDMI 1", "Live", String.valueOf(InputSheet.CONSOLE), "1", "0"},
                {"Apple TV 4K", "HDMI 2", "Standby", String.valueOf(InputSheet.BOX), "0", "1"},
                {"Sonos Arc", "HDMI 3", "Connected", String.valueOf(InputSheet.AUDIO), "0", "1"},
                {"Nintendo Switch", "HDMI 4", "Off", String.valueOf(InputSheet.CONSOLE), "0", "0"},
                {"MacBook Pro", "HDMI 5", "Off", String.valueOf(InputSheet.COMPUTER), "0", "0"},
                {"Live TV", "Antenna", "Ready", String.valueOf(InputSheet.TUNER), "0", "0"},
                {"Fire TV Stick", "HDMI 6", "Standby", String.valueOf(InputSheet.BOX), "0", "1"},
                {"Xbox Series X", "HDMI 7", "Off", String.valueOf(InputSheet.CONSOLE), "0", "0"},
                {"Blu-ray Player", "HDMI 8", "Off", String.valueOf(InputSheet.BOX), "0", "0"},
                {"Satellite", "SAT", "Ready", String.valueOf(InputSheet.TUNER), "0", "0"},
                {"Composite", "AV 1", "Off", String.valueOf(InputSheet.AV), "0", "0"},
                {"Component", "AV 2", "Off", String.valueOf(InputSheet.AV), "0", "0"}
        };
        List<InputSheet.Source> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String[] row = catalog[i % catalog.length];
            out.add(new InputSheet.Source("src_" + i, row[0], row[1], row[2],
                    Integer.parseInt(row[3]), "1".equals(row[4]), "1".equals(row[5]),
                    new Intent(Intent.ACTION_VIEW)));
        }
        return out;
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        ShadowBluetoothAdapter.setIsBluetoothSupported(true);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    @After
    public void tearDown() {
        if (ac != null) ac.pause().stop().destroy();
    }

    private InputSheet openInputs(List<InputSheet.Source> sources) throws Exception {
        InputSheet.Source lead = sources.get(0);
        for (InputSheet.Source s : sources) if (s.live) { lead = s; break; }
        if (ac == null) {
            ac = Robolectric.buildActivity(HomeActivity.class).setup();
            a = ac.get();
            run(50);
            ac.windowFocusChanged(true);
            run(2000);
            cc = a.controlCenter();
            call(cc, "applyInputs", new Class<?>[]{Object[].class}, (Object) new Object[]{"init", sources, lead});
            call(a, "openCc", new Class<?>[]{boolean.class}, false);
            run(800);
            settle();
            call(cc, "applyInputs", new Class<?>[]{Object[].class}, (Object) new Object[]{"open-" + sources.size(), sources, lead});
            call(cc, "showInputs", new Class<?>[]{});
            run(600);
            InputSheet sheet = field(cc, "inputSheet");
            focusable(sheet);
            return sheet;
        }
        InputSheet sheet = field(cc, "inputSheet");
        sheet.open(sources);
        run(600);
        focusable(sheet);
        return sheet;
    }

    private void focusable(InputSheet sheet) throws Exception {
        List<Pad> cards = field(sheet, "cards");
        for (Pad p : cards) p.setFocusableInTouchMode(true);
        if (!cards.isEmpty()) {
            cards.get(0).requestFocus();
            run(300);
        }
    }

    private void maybeSnap(String name) throws Exception {
        String dir = System.getProperty("input.shots.dir");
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

    private static List<TextView> textsOf(View v) {
        List<TextView> out = new ArrayList<>();
        if (v instanceof TextView) out.add((TextView) v);
        else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) out.addAll(textsOf(g.getChildAt(i)));
        }
        return out;
    }

    @Test
    public void compactCardsClipCleanlyAndScrollAcross2_6_And12Inputs() throws Exception {
        // 2 inputs
        InputSheet sheet = openInputs(makeSources(2));
        List<Pad> cards2 = field(sheet, "cards");
        Assert.assertEquals(2, cards2.size());
        maybeSnap("inputs-2");

        // 6 inputs
        sheet = openInputs(makeSources(6));
        List<Pad> cards6 = field(sheet, "cards");
        Assert.assertEquals(6, cards6.size());
        float density = c.getResources().getDisplayMetrics().density;
        float scaledDensity = c.getResources().getDisplayMetrics().scaledDensity;
        float cardHeightDp = cards6.get(0).getHeight() / density;
        List<TextView> tvs = textsOf(cards6.get(0));
        float stateSp = tvs.size() >= 2 ? tvs.get(0).getTextSize() / scaledDensity : 0f;
        ScrollView scroll = field(sheet, "scroll");
        ViewGroup col = (ViewGroup) scroll.getParent();
        float sidePadDp = scroll.getPaddingLeft() / density;
        float focusGrowSideDp = (cards6.get(0).getWidth() / density) * (cards6.get(0).focusScale - 1f) * 0.5f;
        maybeSnap("inputs-6");

        // 12 inputs (top focus + bottom focus scrolled)
        sheet = openInputs(makeSources(12));
        List<Pad> cards12 = field(sheet, "cards");
        Assert.assertEquals(12, cards12.size());
        LinearLayout list = field(sheet, "list");
        maybeSnap("inputs-12-top");

        // Focus 12th card (the last row) so ScrollView scrolls down and keeps the focused card in bounds
        Pad last = cards12.get(11);
        last.requestFocus();
        run(400);
        int scrolledY = scroll.getScrollY();
        boolean lastFocused = last.isFocused();
        float roomBelow = scroll.getHeight() + scrolledY - (list.getBottom() - list.getPaddingBottom());
        maybeSnap("inputs-12-bottom");

        // Assertions (compact cards, clipped at the foot, with room at the sides)
        Assert.assertTrue("card height should be compact (<= 60 dp), was " + cardHeightDp, cardHeightDp <= 60f);
        Assert.assertTrue("a row reads from the sofa: " + stateSp + " sp", stateSp >= 9.5f);
        Assert.assertTrue("column must clip scroll at its bounds", col.getClipChildren());
        Assert.assertFalse("scroll padding must stay unclipped so focused card grows freely", scroll.getClipToPadding());
        Assert.assertTrue("scroll horizontal padding (" + sidePadDp + "dp) must exceed focus growth (" + focusGrowSideDp + "dp)",
                sidePadDp >= focusGrowSideDp);
        Assert.assertTrue("12 inputs should overflow scroll height (" + list.getHeight() + " > " + scroll.getHeight() + ")",
                list.getHeight() > scroll.getHeight());
        Assert.assertTrue("the last card needs room to grow below it, had " + roomBelow, roomBelow >= last.getHeight() * (cards6.get(0).focusScale - 1f) * 0.5f);
        Assert.assertTrue("12th input card should take focus (current=" + a.getWindow().getCurrentFocus() + ")", lastFocused);
        Assert.assertTrue("scroll should advance to reveal 12th input (scrollY=" + scrolledY
                + ", scrollH=" + scroll.getHeight() + ", listH=" + list.getHeight() + ")", scrolledY > 0);
    }
}

package app.aura.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.util.concurrent.TimeUnit;

/** Less work on the screen's own thread: what moved off it, and what must still be right. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30)
public class LighterScreenTest {
    private Context c;
    private ActivityController<HomeActivity> ac;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        Ui.init(c);
        HomeTestSupport.resetHomeCache();
        Prefs.device(c).edit().putBoolean("welcomed", true).commit();
    }

    @After
    public void tearDown() throws Exception {
        HomeTestSupport.destroyQuietly(ac);
        ReflectionHelpers.setStaticField(MediaWatch.class, "deniedUntil", 0L);
        HomeTestSupport.freeNotes();
    }

    /** Counts what reaches the text: each time lays the screen out. */
    private static final class Counted extends TextView {
        int sets;

        Counted(Context c) {
            super(c);
        }

        @Override
        public void setText(CharSequence t, BufferType b) {
            sets++;
            super.setText(t, b);
        }
    }

    @Test
    public void theSameWordsAreSetOnceButANewSizeStillTakes() {
        Counted t = new Counted(c);
        Ui.fit(t, "Sunset in 42 min", 240f, 20.5f, 13.5f);
        int once = t.sets;
        Ui.fit(t, "Sunset in 42 min", 240f, 20.5f, 13.5f);
        assertEquals(once, t.sets);
        // someone else changed the size meanwhile: fitted again all the same
        float size = t.getTextSize();
        t.setTextSize(40);
        Ui.fit(t, "Sunset in 42 min", 240f, 20.5f, 13.5f);
        assertEquals(size, t.getTextSize(), 0.01f);
        Ui.fit(t, "Sunset in 41 min", 240f, 20.5f, 13.5f);
        assertEquals("Sunset in 41 min", t.getText().toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void controlCentersSheetsComeInWhenAskedFor() throws Exception {
        ac = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a = ac.get();
        HomeTestSupport.awaitAppsRead(a);
        java.lang.reflect.Method m = HomeActivity.class.getDeclaredMethod("controlCenter");
        m.setAccessible(true);
        ControlCenter cc = (ControlCenter) m.invoke(a);
        String[] names = {"wifiSheet", "btSheet", "inputSheet", "actionsSheet"};
        for (String n : names) assertNull(n, ((View) ReflectionHelpers.getField(cc, n)).getParent());
        cc.openFull();
        java.util.Set<String> came = new java.util.TreeSet<>();
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        ((java.util.List<InputSheet.Source>) ReflectionHelpers.getField(cc, "sources")).add(
                new InputSheet.Source("x", "HDMI 2", "HDMI 2", "", 0, true, false, new Intent("x")));
        String[] opens = {"showWifi", "showBt", "showInputs", "openQuickActions"};
        for (int i = 0; i < 8; i++) {
            String n = names[i % 4];
            java.lang.reflect.Method open = ControlCenter.class.getDeclaredMethod(opens[i % 4]);
            open.setAccessible(true);
            open.invoke(cc);
            ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS);
            android.view.ViewGroup s = ReflectionHelpers.getField(cc, n);
            if (s.getParent() == null) continue; // no such radio here: Android's own settings instead
            came.add(n);
            assertSame(cc.panel, s.getParent());
            assertEquals(View.VISIBLE, s.getVisibility());
            assertTrue("the focus is in " + n, s.hasFocus());
            assertTrue(cc.back());
            ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS);
            assertFalse("the focus is back on the board after " + n, s.hasFocus());
            assertEquals(View.VISIBLE, ((View) ReflectionHelpers.getField(cc, "board")).getVisibility());
        }
        assertTrue(came.toString(), came.contains("inputSheet") && came.contains("actionsSheet"));
        System.out.println("sheets tried: " + came);
    }

    @Test
    public void musicIsAskedForAgainOnceAccessIsGiven() {
        ReflectionHelpers.setStaticField(MediaWatch.class, "deniedUntil", android.os.SystemClock.uptimeMillis() + 10_000L);
        assertNull(MediaWatch.now(c));
        Robolectric.buildService(MediaWatch.class).create().get().onListenerConnected();
        assertEquals(0L, (long) (Long) ReflectionHelpers.getStaticField(MediaWatch.class, "deniedUntil"));
    }

    private CalmHorizon horizon() {
        CalmHorizon h = new CalmHorizon(c, new CalmHorizon.Host() {
            @Override public void close() {}
            @Override public void screenOff() {}
            @Override public void launch(Intent intent) {}
            @Override public void openRecents() {}
            @Override public void openScreensaver() {}
            @Override public void raise() {}
            @Override public void skip(String app, Runnable done) { done.run(); }
        });
        h.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY));
        h.layout(0, 0, 1280, 240);
        return h;
    }

    private static void settle(CalmHorizon h) throws Exception {
        for (int i = 0; i < 200 && (Boolean) ReflectionHelpers.getField(h, "rehearsing"); i++) {
            Thread.sleep(10);
            ShadowLooper.idleMainLooper();
        }
    }

    @Test
    public void quickControlsAreRehearsedWithTheirLightMadeElsewhere() throws Exception {
        CalmHorizon h = horizon();
        h.rehearse();
        assertFalse("the light isn't made on the caller's thread", h.drawn());
        settle(h);
        assertTrue(h.drawn());
        assertFalse((Boolean) ReflectionHelpers.getField(h, "open"));
    }

    @Test
    public void openedWhileRehearsingTheyStayOpen() throws Exception {
        CalmHorizon h = horizon();
        h.rehearse();
        ReflectionHelpers.setField(h, "open", true);
        settle(h);
        assertTrue("a late rehearsal closed them", (Boolean) ReflectionHelpers.getField(h, "open"));
        assertNull("and it left their drawing alone", ReflectionHelpers.getField(h, "air"));
        ReflectionHelpers.setField(h, "open", false);
        h.rehearse();
        settle(h);
        assertNotNull(ReflectionHelpers.getField(h, "air"));
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        java.lang.reflect.Method m = HomeActivity.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    @Test
    public void aHiddenWidgetWaitsAndIsRightOnceShown() throws Exception {
        Prefs.of(c).edit().putStringSet(Prefs.WIDGETS_HIDDEN, new java.util.HashSet<>(java.util.Arrays.asList("sky", "today"))).commit();
        ac = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a = ac.get();
        HomeTestSupport.awaitAppsRead(a);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        TextView sub = ReflectionHelpers.getField(a, "tdSub"), value = ReflectionHelpers.getField(a, "tdValue"),
                temp = ReflectionHelpers.getField(a, "skyTemp"), title = ReflectionHelpers.getField(a, "skyTitle");
        View today = ReflectionHelpers.getField(a, "tdW"), sky = ReflectionHelpers.getField(a, "skyW");
        assertEquals(View.GONE, today.getVisibility());
        assertEquals(View.GONE, sky.getVisibility());
        Class<?>[] day = {long.class, String.class, android.app.ActivityManager.MemoryInfo.class};
        Class<?>[] sun = {long.class, long.class, long.class, boolean.class, long.class, Sun.Phase.class};
        CharSequence before = value.getText(), was = title.getText();
        call(a, "applyToday", day, 65 * 60_000L, null, new android.app.ActivityManager.MemoryInfo());
        call(a, "showSkyWeather", new Class<?>[]{Weather.Now.class}, new Weather.Now(31, 0, true, "Here"));
        long now = 1_765_800_000_000L;
        call(a, "applySky", sun, now, now - 3_600_000L, now + 42 * 60_000L, true, now + 42 * 60_000L, Sun.Phase.DAY);
        assertEquals("nothing laid out for a widget nobody sees", before.toString(), value.getText().toString());
        assertEquals(was.toString(), title.getText().toString());

        Prefs.of(c).edit().putStringSet(Prefs.WIDGETS_HIDDEN, new java.util.HashSet<>()).commit();
        // the latest round from the worker would set the same views: only what waited is looked at here
        ((java.util.concurrent.atomic.AtomicInteger) ReflectionHelpers.getField(a, "widgetGen")).incrementAndGet();
        call(a, "layoutWidgets", new Class<?>[]{boolean.class}, false);
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, today.getVisibility());
        assertEquals("1h 5m", value.getText().toString());
        assertEquals(a.getString(R.string.in_apps_so_far), sub.getText().toString());
        assertEquals("31\u00b0", temp.getText().toString());
        assertEquals(View.VISIBLE, temp.getVisibility());
        assertTrue(title.getText().toString(), title.getText().toString().contains("42"));
    }
}

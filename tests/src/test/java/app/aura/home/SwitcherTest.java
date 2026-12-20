package app.aura.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Remote and pointer navigation, compact TVs, cached previews and interrupted transitions. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SwitcherTest {
    private ActivityController<Activity> controller;
    private FrameLayout root;
    private Host h;

    @Before public void setUp() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        controller = Robolectric.buildActivity(Activity.class).setup();
        Activity act = controller.get();
        Ui.init(act);
        Ui.light = Ui.reduceMotion = Ui.highContrast = false;
        Ui.insetLeft = Ui.insetTop = Ui.insetRight = Ui.insetBottom = 0;
        root = new FrameLayout(act);
        act.setContentView(root);
        h = new Host(act);
        run(100);
        controller.windowFocusChanged(true);
        root.requestFocusFromTouch();
    }

    @After public void tearDown() {
        controller.pause().stop().destroy();
        Ui.light = Ui.reduceMotion = Ui.highContrast = false;
        Ui.insetLeft = Ui.insetTop = Ui.insetRight = Ui.insetBottom = 0;
        Ui.textScale = 1f;
        ShadowChoreographer.setPaused(false);
    }

    private Switcher attach() {
        Switcher s = new Switcher(h.act, null, h);
        root.addView(s);
        return s;
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static final class Host implements Switcher.Host {
        final Map<String, AppRepo.App> apps = new HashMap<>();
        final Activity act;
        int cleared, removedCount, bulkCalls;
        String launched, closed;
        List<AppRepo.App> bulk;

        Host(Activity a) {
            act = a;
            for (String p : new String[]{"com.a", "com.b", "com.c"}) {
                AppRepo.App x = new AppRepo.App();
                x.pkg = p;
                x.label = p;
                x.icon = new ColorDrawable(0xFF336699);
                x.color = 0xFF336699;
                apps.put(p, x);
            }
        }

        @Override public AppRepo.App find(String pkg) { return apps.get(pkg); }
        @Override public Card card(AppRepo.App a) { return new Card(act, Tiles.launch(a), a.color, 22); }
        @Override public void launch(AppRepo.App a, View from) { launched = a.pkg; }
        @Override public void close(AppRepo.App a) { closed = a.pkg; }
        @Override public void closeAll(List<AppRepo.App> all) { bulkCalls++; bulk = all; }
        @Override public void cleared(int count) { cleared++; removedCount = count; }
        @Override public Bitmap shot(String pkg) { return null; }
    }

    private static LinkedHashMap<String, Long> recent() {
        LinkedHashMap<String, Long> r = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        r.put("com.a", now);
        r.put("com.b", now - 60_000);
        r.put("com.c", now - 120_000);
        return r;
    }

    @Test
    public void reopenedWhileClosing() throws Exception {
        Switcher s = attach();
        // opened over com.a: it folds into its card; shut before the fold ends, opened again at once
        s.open(recent(), "com.a");
        run(120);
        boolean[] after = {false};
        s.close(() -> after[0] = true);
        run(60);
        Assert.assertTrue(s.isClosing());
        s.open(recent(), "com.b");
        run(1500);
        Assert.assertTrue("the second deck stays open", s.isOpen());
        Assert.assertEquals(View.VISIBLE, s.getVisibility());
        List<ViewGroup> items = field(s, "items");
        Assert.assertEquals("its cards weren't torn down by the first close", 3, items.size());
        Assert.assertFalse("the first close's tidy-up never ran over it", after[0]);
        Assert.assertEquals(View.GONE, ((View) field(s, "zoom")).getVisibility());
        for (ViewGroup it : items) {
            Assert.assertEquals(View.VISIBLE, it.getChildAt(1).getVisibility());
            Assert.assertNotNull(((Card) it.getChildAt(1)).art());
        }

        // Reopen within the shorter clear transition, before its completion can close the new deck.
        s.key(KeyEvent.KEYCODE_DPAD_DOWN);
        s.key(KeyEvent.KEYCODE_DPAD_CENTER);
        run(48);
        s.close(null);
        run(32);
        Assert.assertFalse(s.isOpen());
        Assert.assertNotNull(field(s, "clearedLater"));
        s.open(recent(), null);
        run(1500);
        Assert.assertEquals("Clear all's word was dropped with the deck it belonged to", 0, h.cleared);
        Assert.assertTrue(s.isOpen());
    }

    @Test public void heldArrowsStayOnAppsAndDownTransfersTheOnlyFocus() throws Exception {
        Switcher s = attach();
        s.open(recent(), "com.b");
        run(64);
        List<ViewGroup> items = field(s, "items");
        View clear = field(s, "closeAll");
        TextView hint = field(s, "hint");
        Assert.assertTrue(hint.getText().toString().contains(h.act.getString(R.string.recents_close)));
        Assert.assertFalse("Back belongs to the host", s.key(KeyEvent.KEYCODE_BACK));
        for (int i = 0; i < 6; i++) s.key(KeyEvent.KEYCODE_DPAD_RIGHT);
        s.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals("com.a", h.launched);
        for (int i = 0; i < 6; i++) s.key(KeyEvent.KEYCODE_DPAD_LEFT);
        run(300);
        Assert.assertTrue(items.get(2).isSelected());
        Assert.assertFalse(clear.isSelected());
        Assert.assertEquals(0, h.bulkCalls);
        s.key(KeyEvent.KEYCODE_DPAD_DOWN);
        Assert.assertTrue(clear.isSelected());
        if (!s.isInTouchMode()) Assert.assertSame(clear, s.findFocus());
        for (View item : items) Assert.assertFalse(item.isSelected());
        Assert.assertEquals(h.act.getString(R.string.recents_clear_hint), hint.getText().toString());
        s.key(KeyEvent.KEYCODE_DPAD_UP);
        Assert.assertTrue(items.get(2).isSelected());
        Assert.assertFalse(clear.isSelected());
        Assert.assertNull(h.closed);
        s.key(KeyEvent.KEYCODE_DPAD_UP);
        run(480);
        Assert.assertEquals("com.c", h.closed);
        Assert.assertEquals(2, items.size());
        s.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals("com.b", h.launched);
    }

    private static RectF bounds(View v, View root) {
        int[] p = new int[2], base = new int[2];
        v.getLocationInWindow(p);
        root.getLocationInWindow(base);
        float scale = 1f;
        for (View child = v; child != root; child = (View) child.getParent()) scale *= child.getScaleX();
        int x = p[0] - base[0], y = p[1] - base[1];
        return new RectF(x, y, x + v.getWidth() * scale, y + v.getHeight() * scale);
    }

    @Test public void compactLightDeckFitsBothAxesAndLabelsBothNeighbors() throws Exception {
        Ui.light = Ui.reduceMotion = Ui.highContrast = true;
        Ui.textScale = 1.2f;
        Ui.insetLeft = 24;
        Ui.insetRight = 8;
        Ui.insetTop = 12;
        Ui.insetBottom = 20;
        Switcher s = attach();
        s.setLayoutParams(new FrameLayout.LayoutParams(Ui.dp(640), Ui.dp(360)));
        s.open(recent(), "com.b");
        run(64);
        List<ViewGroup> items = field(s, "items");
        View preview = items.get(1).getChildAt(1);
        RectF focus = bounds(preview, s);
        Assert.assertEquals(Ui.dp(328), focus.centerX(), 1f);
        Assert.assertEquals(Ui.dp(176), focus.centerY(), 1f);
        Assert.assertEquals(focus.width() * 9f / 16f, focus.height(), 1f);
        Assert.assertTrue(focus.width() > Ui.dp(120));
        View clear = field(s, "closeAll");
        View hint = field(s, "hint");
        Assert.assertTrue(focus.bottom < clear.getTop());
        Assert.assertTrue(clear.getBottom() < hint.getTop());
        Assert.assertTrue(hint.getBottom() <= s.getHeight() - Ui.dp(Ui.insetBottom));
        for (int i : new int[]{0, 2}) {
            ViewGroup head = (ViewGroup) items.get(i).getChildAt(0);
            RectF header = bounds(head, s);
            Assert.assertTrue(head.isShown());
            Assert.assertTrue(header.left >= Ui.dp(Ui.insetLeft));
            Assert.assertTrue(header.right <= s.getWidth() - Ui.dp(Ui.insetRight));
            Assert.assertTrue(i == 0 ? header.left > focus.right : header.right < focus.left);
            Assert.assertEquals(1f, head.getChildAt(0).getAlpha(), 0f);
            Assert.assertEquals(1f, head.getChildAt(1).getAlpha(), 0f);
            Assert.assertTrue(head.getChildAt(1).getWidth() > Ui.dp(48));
        }
        s.setLayoutParams(new FrameLayout.LayoutParams(Ui.dp(640), Ui.dp(520)));
        run(64);
        int taller = preview.getWidth();
        Assert.assertTrue("height was limiting the short screen", taller > focus.width());
        s.setLayoutParams(new FrameLayout.LayoutParams(Ui.dp(960), Ui.dp(520)));
        run(64);
        Assert.assertTrue("width was limiting the narrow screen", preview.getWidth() > taller);
    }

    @Test @Config(sdk = 34)
    public void android14DescribesRemovalAndDoesNotWaitForMemory() throws Exception {
        Switcher s = attach();
        s.open(recent(), null);
        TextView hint = field(s, "hint");
        Assert.assertTrue(hint.getText().toString().contains(h.act.getString(R.string.recents_remove)));
        Assert.assertFalse(hint.getText().toString().contains(h.act.getString(R.string.recents_close)));
        Assert.assertEquals(View.INVISIBLE, ((View) field(s, "meter")).getVisibility());
        s.key(KeyEvent.KEYCODE_DPAD_CENTER);
        Assert.assertEquals("com.a", h.launched);
    }

    @Test public void reducedMotionDoesNotTravelOrDelayDismissClearAndClose() throws Exception {
        Ui.reduceMotion = true;
        Switcher s = attach();
        s.open(recent(), "com.b");
        run(48);
        List<ViewGroup> items = field(s, "items");
        View deck = field(s, "deck");
        View clear = field(s, "closeAll");
        Assert.assertEquals(View.GONE, ((View) field(s, "zoom")).getVisibility());
        s.key(KeyEvent.KEYCODE_DPAD_LEFT);
        View removed = items.get(2);
        Assert.assertEquals(0f, removed.getTranslationX(), 0f);
        s.key(KeyEvent.KEYCODE_DPAD_UP);
        Assert.assertEquals("com.c", h.closed);
        Assert.assertEquals(2, items.size());
        Assert.assertEquals(0f, removed.getTranslationY(), 0f);
        Assert.assertFalse(((Map<?, ?>) field(s, "made")).containsKey("com.c"));
        s.key(KeyEvent.KEYCODE_DPAD_DOWN);
        Assert.assertEquals(1f, clear.getScaleX(), 0f);
        s.key(KeyEvent.KEYCODE_ENTER);
        Assert.assertEquals(1, h.bulkCalls);
        Assert.assertEquals(2, h.bulk.size());
        Assert.assertEquals(2, h.removedCount);
        Assert.assertEquals(0f, deck.getTranslationY(), 0f);
        s.close(null);
        s.open(recent(), null);
        boolean[] restored = {false};
        s.close(() -> restored[0] = true);
        Assert.assertTrue(restored[0]);
        Assert.assertEquals(View.GONE, s.getVisibility());
        Assert.assertEquals(0f, deck.getTranslationY(), 0f);
    }

    @Test public void warmPreviewSurvivesAnInterruptedLaunchAndPendingRemoval() throws Exception {
        Switcher s = attach();
        s.prepare(recent(), Collections.emptyMap());
        run(144);
        Map<String, ViewGroup> made = field(s, "made");
        Card warmed = (Card) made.get("com.a").getChildAt(1);
        Bitmap art = warmed.art();
        Assert.assertNotNull(art);
        s.open(recent(), "com.a");
        run(64);
        Assert.assertSame("opening uses the warmed resolution", art, warmed.art());
        int[] starts = {0};
        s.launchInto(h.find("com.a"), () -> starts[0]++);
        Assert.assertTrue(s.isLaunching());
        s.open(recent(), "com.b");
        s.key(KeyEvent.KEYCODE_DPAD_UP);
        s.open(recent(), "com.a");
        s.key(KeyEvent.KEYCODE_DPAD_LEFT);
        run(500);
        Assert.assertEquals("the previous launch never starts", 0, starts[0]);
        Assert.assertFalse(s.isLaunching());
        Assert.assertEquals(View.GONE, ((View) field(s, "zoom")).getVisibility());
        List<ViewGroup> items = field(s, "items");
        Assert.assertEquals(3, items.size());
        Assert.assertTrue(items.get(1).isSelected());
        Assert.assertSame(art, ((Card) items.get(0).getChildAt(1)).art());
        s.launchInto(h.find("com.a"), () -> starts[0]++);
        run(80);
        Assert.assertEquals(1, starts[0]);
        s.reset();
        Assert.assertFalse(s.isLaunching());
    }

    @Test public void pointerSelectsThenOpensAndAnUpwardSwipeDismisses() throws Exception {
        Ui.reduceMotion = true;
        Switcher s = attach();
        s.open(recent(), null);
        run(48);
        List<ViewGroup> items = field(s, "items");
        View neighbor = items.get(1).getChildAt(1);
        neighbor.performClick();
        Assert.assertTrue(items.get(1).isSelected());
        Assert.assertNull(h.launched);
        neighbor.performClick();
        Assert.assertEquals("com.b", h.launched);
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP}) {
            float y = Ui.dp(action == MotionEvent.ACTION_DOWN ? 100 : 10);
            MotionEvent e = MotionEvent.obtain(0, 0, action, 20, y, 0);
            neighbor.dispatchTouchEvent(e);
            e.recycle();
        }
        Assert.assertEquals("com.b", h.closed);
        Assert.assertEquals(2, items.size());
        ((View) field(s, "closeAll")).performClick();
        Assert.assertEquals(2, h.removedCount);
    }
}

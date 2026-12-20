package app.aura.home;

import android.app.Activity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

/** Control Center's list glides after the focus: quick presses carry it on, and at both ends it goes all the way. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-xhdpi")
public class PaneScrollTest {
    @Test
    public void quickPressesNeverJumpAndTheEndsAreReached() throws Exception {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        Ui.init(a);
        Ui.light = Ui.reduceMotion = false;
        // the simulated TV has its animations switched off, where the list goes straight there
        android.animation.ValueAnimator.class.getMethod("setDurationScale", float.class).invoke(null, 1f);
        // frame by frame, as on a TV
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        SidePane.Scroller s = new SidePane.Scroller(a);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 24; i++) {
            View v = new View(a);
            v.setFocusable(true);
            v.setFocusableInTouchMode(true);
            col.addView(v, new LinearLayout.LayoutParams(300, 90));
        }
        s.addView(col, new FrameLayout.LayoutParams(300, -2));
        a.setContentView(s, new FrameLayout.LayoutParams(300, 700));
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS);
        int rows = col.getChildCount(), row = 0, was = s.getScrollY(), most = 0;
        // a held Down: a press every 80 ms, the list read every frame
        for (int f = 0; f < 200; f++) {
            if (f % 5 == 0 && row < rows) col.getChildAt(row++).requestFocus();
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
            int now = s.getScrollY();
            Assert.assertTrue("goes back at frame " + f + ": " + was + " to " + now, now >= was);
            most = Math.max(most, now - was);
            was = now;
        }
        Assert.assertEquals("the last row brings the very end", col.getHeight() - s.getHeight(), was);
        Assert.assertTrue("jumped " + most + " px in a frame", most < 45);
        col.getChildAt(0).requestFocus();
        ShadowLooper.idleMainLooper(1500, TimeUnit.MILLISECONDS);
        Assert.assertEquals(0, s.getScrollY());
        // put back at the top by hand mid-glide: it stays there
        col.getChildAt(rows - 1).requestFocus();
        ShadowLooper.idleMainLooper(60, TimeUnit.MILLISECONDS);
        s.scrollTo(0, 0);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        Assert.assertEquals(0, s.getScrollY());
    }
}

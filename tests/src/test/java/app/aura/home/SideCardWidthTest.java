package app.aura.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * A small card grows to twice its width when another widget leaves the row: its words take the new
 * room, and a poster stands at its side instead of being blown up over all of it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SideCardWidthTest {
    private static Object get(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    @Test
    public void aWidenedCardUsesItsRoom() throws Exception {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        Ui.init(a);
        SmartStack stack = new SmartStack(a, 26, true);
        FrameLayout box = new FrameLayout(a);
        a.setContentView(box);
        int h = Ui.dp(145);
        box.addView(stack, new FrameLayout.LayoutParams(Ui.dp(195), h));
        ShadowLooper.idleMainLooper();
        Object page = ((Object[]) get(stack, "pages"))[0];
        SmartStack.Slide s = new SmartStack.Slide();
        s.title = "Long Way Down";
        s.sub = "A line of words about as long as the widest card has the room for";
        s.art = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888);
        Method bind = page.getClass().getDeclaredMethod("bind", SmartStack.Slide.class, boolean.class);
        bind.setAccessible(true);
        bind.invoke(page, s, true);
        ShadowLooper.idleMainLooper();
        Assert.assertNull("a poster fills a card of the usual size", get(get(page, "art"), "fillArt"));

        ViewGroup.LayoutParams lp = stack.getLayoutParams();
        lp.width = Ui.dp(400);
        stack.setLayoutParams(lp);
        ShadowLooper.idleMainLooper();
        TextView sub = (TextView) get(page, "sub");
        Assert.assertEquals("words cut though there is room", 0, sub.getLayout().getEllipsisCount(0));
        Assert.assertNotNull("a poster blown up over a wide card", get(get(page, "art"), "fillArt"));
    }
}

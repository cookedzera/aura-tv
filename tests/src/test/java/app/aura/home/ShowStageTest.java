package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.Collections;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class ShowStageTest {
    @Test
    public void browsingThirtyTitlesDoesNotBuildThirtyViewsOrMoveTheAction() throws Exception {
        ActivityController<MyShows> controller = Robolectric.buildActivity(MyShows.class).create();
        MyShows a = controller.get();
        try {
            Shows data = new Shows(a);
            Field library = MyShows.class.getDeclaredField("library");
            library.setAccessible(true);
            library.set(a, data);
            assertNull(a.current());
            assertEquals(a.getString(R.string.home_ok_back), a.emptyAction());
            data.sections.get(Shows.NEXT).add(new Shows.Entry("First", ""));
            a.move(1);
            assertEquals(0, a.at);
            for (int i = 1; i < 30; i++)
                data.sections.get(Shows.NEXT).add(new Shows.Entry("Programme " + i, ""));
            a.move(-1);
            assertEquals("Programme 29", a.current().title);
            a.move(1);
            assertEquals("First", a.current().title);
            for (int i = 0; i < 23; i++) a.move(1);
            Shows.Entry focused = a.current();
            a.section(Shows.SAVED);
            assertNull(a.current());
            a.section(Shows.NEXT);
            assertSame(focused, a.current());
            assertTrue(a.pictures.isEmpty());
            a.options();
            assertTrue(a.details);
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            assertFalse(a.details);
            assertSame(focused, a.current());
            android.view.ViewGroup content = a.findViewById(android.R.id.content);
            FrameLayout stage = (FrameLayout) content.getChildAt(0);
            assertEquals("one shelf and one logo", 2, stage.getChildCount());
        } finally {
            controller.destroy();
        }
    }

    @Test
    public void aPosterIsBoundedOnBothAxesAndMayBeMissing() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        File file = new File(c.getCacheDir(), "portrait-test.png");
        Bitmap picture = Bitmap.createBitmap(400, 1400, Bitmap.Config.RGB_565);
        try (FileOutputStream stream = new FileOutputStream(file)) {
            assertTrue(picture.compress(Bitmap.CompressFormat.PNG, 100, stream));
        }
        Bitmap result = Continue.shelfPicture(c, null, file.getPath(), 172);
        assertNotNull(result);
        assertTrue(result.getWidth() <= 172 && result.getHeight() <= 172);
        assertNull(Continue.shelfPicture(c, null, null, 512));
        assertNull(Continue.shelfPicture(c, "file:///unknown/path", null, 512));
    }

    @Test
    public void recoveryIsTemporaryAndDoesNotReplaceTheRegularMenu() {
        ActivityController<Activity> ac = Robolectric.buildActivity(Activity.class).setup();
        Activity a = ac.get();
        Ui.init(a);
        Backdrop b = new Backdrop(a);
        try {
            FrameLayout root = new FrameLayout(a);
            View anchor = new View(a);
            AppMenu menu = new AppMenu(a,b);
            root.addView(anchor);
            root.addView(menu);
            a.setContentView(root);
            int initial = menu.getChildCount();
            AppMenu.Item item = new AppMenu.Item(R.drawable.ic_play, "Retry", () -> {});
            menu.recover(anchor, "HDMI 1", "Standby", Collections.singletonList(item));
            assertTrue(menu.isOpen());
            assertEquals(initial + 1, menu.getChildCount());
            menu.hide();
            assertFalse(menu.isOpen());
            assertEquals(initial, menu.getChildCount());
            assertEquals(View.VISIBLE, menu.getChildAt(0).getVisibility());
        } finally {
            b.release();
            ac.pause().stop().destroy();
        }
    }
}

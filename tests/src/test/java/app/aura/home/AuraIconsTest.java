package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.VectorDrawable;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.lang.reflect.Field;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AuraIconsTest {
    private static Bitmap draw(Drawable icon, int size) {
        Bitmap image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, size, size);
        icon.draw(new Canvas(image));
        return image;
    }

    @Test public void controlsStayVisibleAndKeepTheirTintWhenResized() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        int count = 0;
        for (Field field : R.drawable.class.getFields()) {
            String name = field.getName();
            if (!name.startsWith("ic_") || name.startsWith("ic_aura_")) continue;
            int id = field.getInt(null);
            Drawable icon = c.getDrawable(id).mutate();
            assertTrue(name, icon instanceof VectorDrawable);
            assertEquals(name, icon.getIntrinsicWidth(), icon.getIntrinsicHeight());
            icon.setTint(0xFFFFB060);
            for (int size : new int[]{16, 24, 48, 96, 16}) {
                Bitmap image = draw(icon, size);
                int ink = 0;
                for (int y = 0; y < size; y++) {
                    for (int x = 0; x < size; x++) {
                        int pixel = image.getPixel(x, y);
                        if (Color.alpha(pixel) > 128) {
                            assertTrue(name, Color.red(pixel) > Color.blue(pixel));
                            ink++;
                        }
                        if (size == 96 && (x == 0 || y == 0 || x == 95 || y == 95))
                            assertEquals(name, 0, Color.alpha(pixel));
                    }
                }
                assertTrue(name + " at " + size, ink > size * size / 25 && ink < size * size * 0.7);
            }
            count++;
        }
        assertTrue(count >= 53);
    }

    @Test public void transparentCutoutsAndIndependentInstancesSurviveFocusTint() {
        Context c = RuntimeEnvironment.getApplication();
        for (int id : new int[]{R.drawable.ic_settings, R.drawable.ic_picture, R.drawable.ic_av}) {
            Drawable focused = c.getDrawable(id).mutate();
            Drawable idle = c.getDrawable(id).mutate();
            focused.setTint(Color.BLACK);
            Bitmap dark = draw(focused, 48), light = draw(idle, 48);
            assertEquals(0, Color.alpha(dark.getPixel(24, 24)));
            int changed = 0;
            for (int y = 0; y < 48; y++) {
                for (int x = 0; x < 48; x++) {
                    if (dark.getPixel(x, y) == Color.BLACK && light.getPixel(x, y) == Color.WHITE)
                        changed++;
                }
            }
            assertTrue(changed > 48);
        }
    }
}

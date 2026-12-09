package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AdaptiveGlassMarkTest {
    @Test
    public void wrappedAdaptiveIconUsesItsIvoryLayerOnlyOnGlass() {
        AppRepo.App withLayer = app("test.glass.adaptive", new InsetDrawable(new ColorDrawable(Color.RED), 16));
        AppRepo.App withoutLayer = app("test.glass.original", null);

        Bitmap glass = draw(Tiles.forStyle(withLayer, "glass"));
        assertEquals(0xFFFCFBF8, glass.getPixel(96, 54));
        assertEquals(Color.TRANSPARENT, glass.getPixel(0, 0));

        Bitmap vivid = draw(Tiles.forStyle(withLayer, "vivid"));
        assertTrue(vivid.sameAs(draw(Tiles.forStyle(withoutLayer, "vivid"))));
    }

    @Test
    public void directGlassPaintKeepsItsMarkUntilTheAppSourceChanges() {
        AppRepo.App app = app("test.glass.cache", new InsetDrawable(new ColorDrawable(Color.RED), 16));
        Bitmap first = draw(Tiles.glass(app));
        app.icon = new ColorDrawable(Color.GREEN);
        assertTrue(first.sameAs(draw(Tiles.glass(app))));

        app.src = "updated.apk";
        Bitmap updated = draw(Tiles.glass(app));
        assertEquals(Color.GREEN, updated.getPixel(96, 54));
    }

    private static AppRepo.App app(String pkg, Drawable monochrome) {
        AppRepo.App app = new AppRepo.App();
        app.pkg = pkg;
        app.src = "original.apk";
        app.color = 0xFF336699;
        app.icon = icon(monochrome);
        return app;
    }

    private static Drawable icon(Drawable monochrome) {
        Drawable adaptive = new AdaptiveIconDrawable(new ColorDrawable(Color.BLUE), null, monochrome);
        return new InsetDrawable(new LayerDrawable(new Drawable[]{adaptive, new ColorDrawable(Color.TRANSPARENT)}), 0);
    }

    private static Bitmap draw(Tiles.Painter painter) {
        Bitmap bitmap = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888);
        painter.paint(new Canvas(bitmap), 192, 108);
        return bitmap;
    }
}

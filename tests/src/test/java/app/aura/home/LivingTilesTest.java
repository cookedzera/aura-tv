package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

import static org.junit.Assert.*;

/** Tiles that say what an app was left at, and wordmarks in two inks. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LivingTilesTest {
    private static AppRepo.App app(String pkg, String label, int color) {
        AppRepo.App a = new AppRepo.App();
        a.pkg = pkg;
        a.label = label;
        a.color = color;
        return a;
    }

    private static Bitmap paint(Tiles.Painter p, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        p.paint(new Canvas(b), w, h);
        return b;
    }

    private static void save(Bitmap b, String name) throws Exception {
        File dir = new File("target/living");
        dir.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(dir, name))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
    }

    private static boolean blue(int c) {
        return Color.blue(c) - Color.red(c) > 90;
    }

    private static boolean pale(int c) {
        return Color.red(c) > 215 && Color.blue(c) > 205;
    }

    @Test
    public void theSameShowIsNotPaintedTwice() {
        Ui.init(RuntimeEnvironment.getApplication());
        AppRepo.App netflix = app("com.netflix.ninja", "Netflix", 0xFFE50914);
        Tiles.Painter base = AuroraTiles.forApp(netflix);
        LiveTile a = new LiveTile(base, AuroraTiles.floatingMark(netflix), "k", "t", "s", 1, .5f, null);
        LiveTile b = new LiveTile(base, AuroraTiles.floatingMark(netflix), "k", "t", "s", 1, .5f, null);
        assertTrue(b.sameAs(a));
        assertFalse(new LiveTile(base, null, "k", "t", "s", 1, .5f, null).sameAs(a));
        assertFalse(new LiveTile(base, AuroraTiles.floatingMark(netflix), "k", "t", "s", 1, .6f, null).sameAs(a));
    }

    @Test
    public void primesSmileIsBlueToTheTipAndItsWordsAreNot() throws Exception {
        Ui.init(RuntimeEnvironment.getApplication());
        Ui.highContrast = false;
        int n = 600;
        GlassAppMark.Symbol s = (GlassAppMark.Symbol) GlassAppMark.forPackage("com.amazon.amazonvideo.livingroom");
        Bitmap plain = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(Color.WHITE);
        s.draw(new Canvas(plain), n, n, ink);
        save(plain, "prime-mark.png");
        Bitmap b = paint(AuroraTiles.floatingMark(app("com.amazon.amazonvideo.livingroom", "Prime Video", 0xFF00A8E1)), n, n);
        save(b, "prime-two.png");
        int below = 0, above = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int c = b.getPixel(x, y);
                if (Color.alpha(c) < 250) continue;
                if (y < n * .52f && blue(c)) above++;
                if (y > n * .54f && pale(c)) below++;
            }
        }
        assertEquals("no blue among the letters", 0, above);
        assertEquals("no white on the smile", 0, below);
    }

    @Test
    public void everyTileCoversItsWholeCard() throws Exception {
        Ui.init(RuntimeEnvironment.getApplication());
        AppRepo.App hotstar = app("in.startv.hotstar", "JioHotstar", 0xFF1E6CF6), netflix = app("com.netflix.ninja", "Netflix", 0xFFE50914),
                prime = app("com.amazon.amazonvideo.livingroom", "Prime Video", 0xFF00A8E1), other = app("a.b", "Some Player", 0xFF33AA77);
        Bitmap art = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        Canvas ac = new Canvas(art);
        Paint p = new Paint();
        p.setShader(new android.graphics.LinearGradient(0, 0, 640, 360, 0xFF2E8C86, 0xFFD88A5A, android.graphics.Shader.TileMode.CLAMP));
        ac.drawRect(0, 0, 640, 360, p);
        String k = "Continue watching", t = "The Night Manager", sub = "S2 E4 · 22 min left";
        Tiles.Painter[] wide = {
                new LiveTile(AuroraTiles.forApp(hotstar), AuroraTiles.floatingMark(hotstar), k, t, sub, AuroraTiles.accent(hotstar), .6f, null),
                new LiveTile(AuroraTiles.forApp(prime), AuroraTiles.floatingMark(prime), k, t, sub, AuroraTiles.accent(prime), .6f, null),
                new LiveTile(AuroraTiles.forApp(other), AuroraTiles.floatingMark(other), k, t, sub, AuroraTiles.accent(other), .6f, null),
                AuroraTiles.forApp(hotstar), AuroraTiles.forApp(prime),
                new LiveTile(null, k, t, sub, 0xFF7297BD, .7f, art),
                new SkyTile("●  Golden hour", "Sunset in 42 min", "↑ 6:32 AM", "6:42 PM ↓", "24°", 0xFFFFC98A, 92),
                new SkyTile("●  Night", "Sunrise at 6:33 AM", "↑ 6:32 AM", "6:42 PM ↓", "", 0xFFB7C6FF, -1),
                new LiveTile(null, "Today", "1h 42m", "Mostly in YouTube", 0xFFB7A6FF, 0)};
        Tiles.Painter[] large = {
                new LiveTile(AuroraTiles.forApp(netflix), AuroraTiles.floatingMark(netflix), k, t, sub, AuroraTiles.accent(netflix), .6f, art),
                new LiveTile(AuroraTiles.forApp(netflix), AuroraTiles.floatingMark(netflix), k, t, sub, AuroraTiles.accent(netflix), .6f, null),
                new LiveTile(null, k, t, sub, 0xFF7297BD, .7f, art),
                new SkyTile("●  Golden hour", "Sunset in 42 min", "↑ 6:32 AM", "6:42 PM ↓", "24°", 0xFFFFC98A, 92)};
        int w = 558, h = 204, hh = 430, g = 20;
        Bitmap sheet = Bitmap.createBitmap(3 * w + 4 * g, 3 * h + 2 * hh + 6 * g, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(sheet);
        c.drawColor(0xFF0B0D14);
        for (int i = 0; i < wide.length; i++) {
            Bitmap b = paint(wide[i], w, h);
            assertEquals("wide " + i, 255, Color.alpha(b.getPixel(0, 0)) & Color.alpha(b.getPixel(w - 1, h - 1)) & Color.alpha(b.getPixel(w / 2, h / 2)));
            c.drawBitmap(b, g + i % 3 * (w + g), g + i / 3 * (h + g), null);
        }
        for (int i = 0; i < large.length; i++) {
            Bitmap b = paint(large[i], w, hh);
            assertEquals("large " + i, 255, Color.alpha(b.getPixel(0, 0)) & Color.alpha(b.getPixel(w - 1, hh - 1)) & Color.alpha(b.getPixel(w / 2, hh / 2)));
            c.drawBitmap(b, g + i % 3 * (w + g), 3 * (h + g) + g + i / 3 * (hh + g), null);
        }
        save(sheet, "tiles.png");
    }
}

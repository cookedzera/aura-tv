package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GlassAppMarkTest {
    private static final String CX = "com.cxinventor.file.explorer";
    private static final String SPOTIFY = "com.spotify.tv.android";
    private static final String UNKNOWN = "app.aura.test.unknown.glass";
    private static final int WIDTH = 192;
    private static final int HEIGHT = 108;
    private static final int IVORY = 0xFFFCFBF8;

    @Test
    public void cxFolderCutsOutTheLettersIncludingTheCrossing() {
        Bitmap tile = drawMark(CX);

        assertEquals(Color.TRANSPARENT, tile.getPixel(0, 0));
        assertEquals(IVORY, sampleMark(tile, .66f, 52, 75));
        assertEquals(Color.TRANSPARENT, sampleMark(tile, .66f, 23, 55));
        assertEquals(Color.TRANSPARENT, sampleMark(tile, .66f, 67, 56.5f));
    }

    @Test
    public void spotifyDiscKeepsItsThreeWavesTransparent() {
        Bitmap tile = drawMark(SPOTIFY);

        assertEquals(Color.TRANSPARENT, tile.getPixel(WIDTH - 1, HEIGHT - 1));
        assertEquals(IVORY, sampleMark(tile, .60f, 50, 21));
        assertEquals(Color.TRANSPARENT, sampleMark(tile, .60f, 40, 35));
        assertEquals(Color.TRANSPARENT, sampleMark(tile, .60f, 41, 51));
        assertEquals(Color.TRANSPARENT, sampleMark(tile, .60f, 41, 65));
    }

    @Test
    public void unknownAppStillUsesItsOriginalIconWhenNoMarkCanBeLifted() {
        assertNull(GlassAppMark.forPackage(UNKNOWN));
        int iconColor = 0xFF336699;
        AppRepo.App app = app(UNKNOWN);
        app.icon = new ColorDrawable(iconColor);

        Bitmap tile = draw(Tiles.forStyle(app, "glass"));

        assertEquals(iconColor, tile.getPixel(WIDTH / 2, HEIGHT / 2));
        assertEquals(Color.TRANSPARENT, tile.getPixel(0, 0));
    }

    @Test
    public void customPicturesTakePrecedenceOverBothGlassMarks() {
        int pictureColor = 0xFFBE4C83;
        Bitmap picture = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
        picture.eraseColor(pictureColor);
        for (String pkg : new String[]{CX, SPOTIFY}) {
            AppRepo.App app = app(pkg);
            app.art = picture;

            Bitmap tile = draw(Tiles.forStyle(app, "glass"));

            assertEquals(pkg, pictureColor, tile.getPixel(WIDTH / 2, HEIGHT / 2));
            assertEquals(pkg, pictureColor, tile.getPixel(5, 5));
        }
    }

    @Test
    public void renderGlassAppIconContactSheet() throws IOException {
        String[][] apps = {
                {"CX File Explorer", CX},
                {"Spotify", SPOTIFY},
                {"VLC", "org.videolan.vlc"},
                {"Kodi", "org.xbmc.kodi"},
                {"Plex", "com.plexapp.android"},
                {"Play Store", "com.android.vending"},
                {"Sony LIV", "com.sonyliv"},
                {"ZEE5", "com.graymatrix.did"}
        };
        int gutter = 24;
        int cellHeight = HEIGHT + 30 + gutter;
        int columns = 4;
        Bitmap sheet = Bitmap.createBitmap(columns * (WIDTH + gutter) + gutter, 2 * cellHeight + gutter,
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(sheet);
        canvas.drawColor(0xFF1D252D);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(16);
        paint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < apps.length; i++) {
            int x = gutter + i % columns * (WIDTH + gutter);
            int y = gutter + i / columns * cellHeight;
            paint.setColor(0xFF45515D);
            canvas.drawRoundRect(x, y, x + WIDTH, y + HEIGHT, 14, 14, paint);
            canvas.drawBitmap(drawMark(apps[i][1]), x, y, null);
            paint.setColor(IVORY);
            canvas.drawText(apps[i][0], x + WIDTH / 2f, y + HEIGHT + 24, paint);
        }
        File target = new File("target");
        assertTrue(target.isDirectory() || target.mkdirs());
        try (FileOutputStream output = new FileOutputStream(new File(target, "glass-app-icons.png"))) {
            assertTrue(sheet.compress(Bitmap.CompressFormat.PNG, 100, output));
        }
    }

    private static AppRepo.App app(String pkg) {
        AppRepo.App app = new AppRepo.App();
        app.pkg = pkg;
        app.label = pkg;
        return app;
    }

    private static Bitmap draw(Tiles.Painter painter) {
        Bitmap tile = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        painter.paint(new Canvas(tile), WIDTH, HEIGHT);
        return tile;
    }

    private static Bitmap drawMark(String pkg) {
        Tiles.Painter mark = GlassAppMark.forPackage(pkg);
        assertNotNull(pkg, mark);
        return draw(mark);
    }

    /** Sample the centered artwork using coordinates in its 100-unit square. */
    private static int sampleMark(Bitmap tile, float fraction, float x, float y) {
        float size = HEIGHT * fraction;
        int pixelX = (int) ((WIDTH - size) / 2f + size * x / 100f);
        int pixelY = (int) ((HEIGHT - size) / 2f + size * y / 100f);
        return tile.getPixel(pixelX, pixelY);
    }
}

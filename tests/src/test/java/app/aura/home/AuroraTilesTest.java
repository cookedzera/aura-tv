package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.FileOutputStream;
import java.util.Arrays;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AuroraTilesTest {
    private static AppRepo.App app(String pkg, int color) {
        AppRepo.App app = new AppRepo.App();
        app.pkg = pkg;
        app.label = "Cinema";
        app.color = color;
        return app;
    }

    private static Bitmap draw(AppRepo.App app, int w, int h) {
        Bitmap result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(result);
        int count = c.getSaveCount();
        Tiles.forStyle(app, "aurora").paint(c, w, h);
        assertEquals(count, c.getSaveCount());
        return result;
    }

    @Test public void stableOpaqueArtAtWidgetAndTileSizes() {
        AppRepo.App app = app("com.netflix.ninja", Color.GRAY);
        for (int[] size : new int[][]{{96,54},{96,96},{120,240},{512,248},{540,540}}) {
            int w = size[0], h = size[1];
            Bitmap a = draw(app, w, h);
            assertTrue(a.sameAs(draw(app, w, h)));
            int ink = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int pixel = a.getPixel(x, y);
                    assertEquals(255, Color.alpha(pixel));
                    if (pixel == 0xFFFF5362) {
                        assertTrue(x > w * .08 && x < w * .92 && y > h * .08 && y < h * .92);
                        ink++;
                    }
                }
            }
            assertTrue(ink > w * h / 30);
        }
    }

    @Test public void auroraInkDoesNotLeakIntoGlassOrHighContrast() {
        AppRepo.App app = app("com.netflix.ninja", Color.GRAY);
        boolean previous = Ui.highContrast;
        try {
            Ui.highContrast = false;
            Bitmap normal = draw(app, 192, 108);
            assertEquals(0xFFFF5362, normal.getPixel(96, 54));
            Bitmap glass = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888);
            Tiles.glass(app).paint(new Canvas(glass), 192, 108);
            assertEquals(0xFFFCFBF8, glass.getPixel(96, 54));
            Ui.highContrast = true;
            Bitmap accessible = draw(app, 192, 108);
            assertEquals(0xFFFCFBF8, accessible.getPixel(96, 54));
            Ui.highContrast = false;
            assertTrue(normal.sameAs(draw(app, 192, 108)));
        } finally {
            Ui.highContrast = previous;
        }
    }

    @Test public void customArtAndLowMemoryCards() {
        AppRepo.App app = app("com.spotify.tv.android", Color.GREEN);
        boolean wasLight = Ui.light;
        try {
            Ui.light = true;
            Bitmap low = Card.paintBehind(Tiles.forStyle(app, "aurora"), 160, 90, 1, true);
            assertEquals(Bitmap.Config.RGB_565, low.getConfig());
            app.art = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
            app.art.eraseColor(Color.CYAN);
            Bitmap custom = draw(app, 160, 90);
            assertEquals(Color.CYAN, custom.getPixel(80, 45));
            assertEquals(Color.CYAN, custom.getPixel(2, 2));
        } finally {
            Ui.light = wasLight;
        }
    }

    @Test public void missingArtGetsNameAndUnrecognizedAppKeepsItsIcon() {
        AppRepo.App missing = app("example.missing", Color.GRAY);
        Bitmap name = draw(missing, 240, 120);
        missing.label = "Other";
        assertFalse(name.sameAs(draw(missing, 240, 120)));
        AppRepo.App unknown = app("example.unknown", Color.GREEN);
        unknown.icon = new ColorDrawable(Color.YELLOW);
        assertEquals(Color.YELLOW, draw(unknown, 240, 120).getPixel(120, 60));
    }

    @Test public void layoutChoiceIsOptionalAndRemembered() {
        Context c = RuntimeEnvironment.getApplication();
        assertNotEquals("aurora", Prefs.tileStyle(c));
        int i = Arrays.asList(Prefs.TILE_STYLES).indexOf("aurora");
        assertEquals("Aurora", c.getString(Prefs.TILE_NAMES[i]));
        assertEquals("Aurora", c.getString(Prefs.TILE_SHORT_NAMES[i]));
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "aurora").apply();
        Prefs.switchLayout(c);
        assertNotEquals("aurora", Prefs.tileStyle(c));
        Prefs.switchLayout(c);
        assertEquals("aurora", Prefs.tileStyle(c));
    }

    /** A contact sheet of the Android painter. The frame and labels stay in the test output. */
    @Test public void gallery() throws Exception {
        Ui.init(RuntimeEnvironment.getApplication());
        Bitmap sheet = Bitmap.createBitmap(1440, 1000, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(sheet);
        c.drawColor(0xFF11121A);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFF6EC);
        p.setTextSize(56);
        p.setTypeface(Ui.semibold);
        c.drawText("Aurora", 60, 96, p);
        p.setTextSize(22);
        p.setTypeface(Ui.medium);
        p.setTextAlign(Paint.Align.RIGHT);
        p.setColor(0xFFE3C9B7);
        c.drawText("Aura   /   App tiles", 1380, 89, p);
        tile(c, "com.netflix.ninja", 0, 60, 158, 260, 260);
        tile(c, "com.amazon.amazonvideo.livingroom", 0, 340, 158, 480, 260);
        tile(c, "com.spotify.tv.android", 0, 840, 158, 260, 260);
        tile(c, "org.jellyfin.androidtv", 0, 1120, 158, 260, 260);
        String[] apps = {"com.google.android.youtube.tv", "com.disney.disneyplus", "com.plexapp.android", "com.apple.atve.androidtv.appletv",
                "com.hulu.livingroomplus", "org.videolan.vlc", "com.wbd.stream", "com.google.android.youtube.tvmusic"};
        int[] colors = {0,0,0xFFFFAB00,0,0xFF35EA69,0xFFFF7700,0xFF6332EA,0xFFFF1650};
        for (int i = 0; i < apps.length; i++)
            tile(c, apps[i], colors[i], 60 + i % 4 * 335, 438 + i / 4 * 198, 315, 178);
        String[] small = {"org.xbmc.kodi", "com.esaba.downloader", "org.smarttube.stable",
                "com.android.vending", "com.cbs.ott", "com.nvidia.geforcenow", "com.crunchyroll.crunchyroid", "com.amazon.music.tv"};
        int[] accent = {0xFF389CF4,0xFFFF6840,0xFFC941AA,0xFF06A597,0xFF427EFF,0xFF8AC621,0xFFFF8230,0xFF20D8FB};
        for (int i = 0; i < small.length; i++)
            tile(c, small[i], accent[i], 60 + i * 167, 834, 151, 106);
        try (FileOutputStream file = new FileOutputStream("target/aurora-tiles.png")) {
            assertTrue(sheet.compress(Bitmap.CompressFormat.PNG, 100, file));
        }
    }

    /** Proposed mixed layout. Real Android backgrounds and marks with illustrative content. */
    @Test public void mixedHomeStudy() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Ui.init(context);
        Bitmap sheet = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(sheet);
        landscape(c);
        int milk = 0xFFFFFAF5, peach = 0xFFFFCE99;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(milk);
        p.setTypeface(Ui.lightFace);
        p.setTextSize(98);
        p.setLetterSpacing(-0.022f);
        c.drawText("5:48", 85, 152, p);
        text(c, "Saturday, 12 December", 93, 200, 26, milk);
        int[] controls = {R.drawable.ic_search, R.drawable.ic_apps, R.drawable.ic_tune, R.drawable.ic_settings};
        for (int i = 0; i < controls.length; i++) {
            p.setColor(0x450F101A);
            c.drawCircle(1243 + 78*i, 93, 31, p);
            icon(c, controls[i], 1243 + 78*i, 93, 33, milk);
        }

        // The large slot earns its space by showing a title, progress and one resume action.
        int y = 284;
        p.setColor(milk);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4);
        c.drawRoundRect(83, y-7, 557, y+355, 36, 36, p);
        p.setStyle(Paint.Style.FILL);
        Bitmap wall;
        try (java.io.InputStream in = context.getAssets().open("wallpapers/lake.webp")) {
            wall = android.graphics.BitmapFactory.decodeStream(in);
        }
        assertNotNull(wall);
        c.save();
        c.translate(90, y);
        Path card = new Path();
        card.addRoundRect(0, 0, 460, 348, 29, 29, Path.Direction.CW);
        c.clipPath(card);
        Tiles.picture(wall).paint(c, 460, 348);
        p.setShader(new android.graphics.LinearGradient(0, 0, 0, 348,
                new int[]{0xB30B121A,0x000B121A,0xA50B121A,0xF40B121A}, new float[]{0,0.36f,0.7f,1}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 460, 348, p);
        p.setShader(null);
        text(c, "Continue watching", 30, 47, 22, milk);
        p.setColor(milk);
        c.drawCircle(59, 258, 30, p);
        icon(c, R.drawable.ic_play, 59, 258, 30, 0xFF142128);
        text(c, "Northern Lights", 111, 256, 34, milk);
        text(c, "18 min left", 112, 288, 21, 0xFFCBD6D9);
        p.setColor(0x60FFFFFF);
        c.drawRoundRect(31, 314, 429, 320, 3, 3, p);
        p.setColor(milk);
        c.drawRoundRect(31, 314, 310, 320, 3, 3, p);
        c.restore();

        pane(c, context, 570, y, 0xFFFFAB78);
        icon(c, R.drawable.ic_w_partly, 620, y+48, 43, peach);
        text(c, "24°", 653, y+62, 40, milk);
        text(c, "Golden hour", 841, y+54, 25, peach);
        SkyArc sun = new SkyArc(context);
        sun.layout(0, 0, 426, 41);
        sun.set(392, 1122, 1068);
        c.save();
        c.translate(587, y+68);
        sun.draw(c);
        c.restore();
        text(c, "6:32 am", 605, y+139, 20, 0xFFE0D8D4);
        text(c, "6:42 pm", 918, y+139, 20, 0xFFE0D8D4);

        pane(c, context, 1050, y, 0xFFD597F4);
        c.save();
        c.translate(1076, y+26);
        Path cover = new Path();
        cover.addRoundRect(0, 0, 112, 112, 18, 18, Path.Direction.CW);
        c.clipPath(cover);
        p.setShader(new android.graphics.LinearGradient(0, 0, 82, 120,
                new int[]{0xFF543169,0xFFE77978,0xFFFFE49A}, null, android.graphics.Shader.TileMode.CLAMP));
        c.drawPaint(p);
        p.setShader(null);
        p.setColor(0xFFFFEDBC);
        c.drawCircle(69, 53, 23, p);
        p.setColor(0xFF9F4166);
        c.drawCircle(16, 151, 91, p);
        p.setColor(0xFF342947);
        c.drawCircle(120, 174, 106, p);
        c.restore();
        text(c, "Soft Light", 1212, y+63, 31, milk);
        text(c, "Evening mix", 1213, y+95, 22, 0xFFDBD1E0);
        icon(c, R.drawable.ic_pause, 1457, y+70, 39, milk);
        p.setColor(0x40FFFFFF);
        c.drawRoundRect(1213, y+120, 1475, y+126, 3, 3, p);
        p.setColor(0xFFFFC3B3);
        c.drawRoundRect(1213, y+120, 1309, y+126, 3, 3, p);

        String[] apps = {"com.netflix.ninja", "com.amazon.avod", "com.google.android.youtube.tv",
                "com.spotify.tv.android", "com.disney.disneyplus", "com.apple.atve.androidtv.appletv",
                "com.plexapp.android", "org.jellyfin.androidtv", "com.hulu.livingroomplus", "org.videolan.vlc"};
        for (int i = 0; i < apps.length; i++) {
            int col = (i+2) % 6, row = 1 + (i+2) / 6;
            tile(c, apps[i], 0xFF32EF81, 90 + 240*col, y + 184*row, 220, 164);
        }
        try (FileOutputStream file = new FileOutputStream("target/aurora-home.png")) {
            assertTrue(sheet.compress(Bitmap.CompressFormat.PNG, 100, file));
        }
    }

    /** Static test art only. Distant ridges fade into sunset, leaving the apps on quiet ground. */
    private static void landscape(Canvas c) {
        Paint p = new Paint(Paint.DITHER_FLAG | Paint.ANTI_ALIAS_FLAG);
        android.graphics.Shader.TileMode edge = android.graphics.Shader.TileMode.CLAMP;
        p.setShader(new android.graphics.LinearGradient(0, 0, 0, 430,
                new int[]{0xFF38354F,0xFF9C6873,0xFFF39B73,0xFFFEC088}, null, edge));
        c.drawPaint(p);
        p.setShader(new android.graphics.RadialGradient(970, 214, 610,
                new int[]{0xFFFFDB90,0xF7FEA071,0x77EC8177,0x00CF7A86},
                new float[]{0,0.24f,0.62f,1}, edge));
        c.drawPaint(p);
        p.setShader(null);
        p.setColor(0xFFFFE8B8);
        c.drawCircle(970, 191, 46, p);
        java.util.Random rand = new java.util.Random(516);
        for (int k = 0; k < 6; k++) {
            Path path = new Path();
            path.moveTo(0, 900);
            float jag = 0;
            for (int x = 0; x <= 1600; x+=2) {
                float yt = 207 + 33*k - Math.abs(x-925)*0.14f
                        + (float) (27*Math.sin(x*0.008 + k*3) + 13*Math.cos(x*0.015+k)
                        + 6*Math.sin(x*0.033+3*k) + 3*Math.cos(x*0.12 + k));
                jag = jag*0.93f + (rand.nextFloat()-0.5f)*3;
                path.lineTo(x, yt + jag - (k>=4 ? rand.nextFloat()*9 : 0));
            }
            path.lineTo(1600, 900);
            path.close();
            int[] tones = {0xFFCD7F71,0xFFA75C61,0xFF854E5C,0xFF553C51,0xFF342C41,0xFF1B1B2A};
            int base = tones[k];
            p.setShader(new android.graphics.RadialGradient(970, 222, 765,
                    Ui.mix(base,0xFFFFBB77,0.58f-k*0.104f), Ui.mix(base,0xFF121B30,0.47f),edge));
            c.drawPath(path, p);
        }
        p.setShader(new android.graphics.LinearGradient(0, 188, 0, 800,
                new int[]{0x00131923,0xAE121622,0xFF0E1018}, new float[]{0,.35f,1},edge));
        c.drawPaint(p);
        p.setShader(new android.graphics.LinearGradient(0, 0, 620, 0, 0x78171728, 0x00171728,edge));
        c.drawPaint(p);
        p.setShader(null);
        p.setColor(0x99432D42);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f);
        for (int[] b : new int[][]{{713,119,9},{741,104,12},{777,109,8},{694,136,6}}) {
            int x=b[0], y=b[1], d=b[2];
            Path wings = new Path();
            wings.moveTo(x-d, y-d*.42f);
            wings.quadTo(x-3, y-d*.42f, x, y);
            wings.quadTo(x+3, y-d*.5f, x+d, y-d*.65f);
            c.drawPath(wings, p);
        }
    }

    private static void text(Canvas c, String s, int x, int y, int size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setTextSize(size);
        p.setTypeface(size >= 30 ? Ui.semibold : Ui.medium);
        c.drawText(s, x, y, p);
    }

    private static void icon(Canvas c, int id, int x, int y, int size, int color) {
        android.graphics.drawable.Drawable d = RuntimeEnvironment.getApplication().getDrawable(id).mutate();
        d.setBounds(x - size / 2, y - size / 2, x + size / 2, y + size / 2);
        d.setTint(color);
        d.draw(c);
    }

    private static void pane(Canvas c, Context context, int x, int y, int color) {
        Widget widget = new Widget(context, null);
        widget.aurora(color);
        // The study uses one pixel per dp while the fixture loads xhdpi resources.
        widget.layout(0, 0, 920, 328);
        assertFalse(widget.followsWallpaper());
        c.save();
        c.translate(x, y);
        c.scale(.5f, .5f);
        widget.draw(c);
        c.restore();
        widget.aurora(0);
        assertTrue(widget.followsWallpaper());
    }

    private static void tile(Canvas c, String pkg, int color, int x, int y, int w, int h) {
        Bitmap image = draw(app(pkg, color), w, h);
        float r = Math.min(w, h) * .15f;
        Path clip = new Path();
        clip.addRoundRect(new RectF(x, y, x + w, y + h), r, r, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        c.drawBitmap(image, x, y, null);
        c.restore();
    }
}

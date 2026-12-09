package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CommonGlassMarksTest {
    private static final int WIDTH = 192;
    private static final int HEIGHT = 108;
    private static final int IVORY = 0xFFFCFBF8;
    private static final int ORIGINAL_ICON = 0xFF336699;
    private static final String[][] APPS = {
            {"Netflix", "com.netflix.ninja", "com.netflix.mediaclient"},
            {"Prime Video", "com.amazon.amazonvideo.livingroom", "com.amazon.avod", "com.amazon.avod.thirdpartyclient"},
            {"YouTube", "com.google.android.youtube.tv", "com.amazon.firetv.youtube", "com.google.android.youtube"},
            {"YouTube Music", "com.google.android.youtube.tvmusic"},
            {"Disney+", "com.disney.disneyplus"},
            {"Hulu", "com.hulu.livingroomplus"},
            {"HBO Max", "com.wbd.stream", "com.hbo.hbonow"},
            {"Apple TV", "com.apple.atve.androidtv.appletv"},
            {"Crunchyroll", "com.crunchyroll.crunchyroid"},
            {"Tubi", "com.tubitv"},
            {"Pluto TV", "tv.pluto.android"},
            {"Jellyfin", "org.jellyfin.androidtv"},
            {"Downloader", "com.esaba.downloader"},
            {"Silk", "com.amazon.cloud9"},
            {"Amazon Music", "com.amazon.music.tv", "com.amazon.mp3", "com.amazon.bueller.music"},
            {"TiviMate", "ar.tvplayer.tv"},
            {"SmartTube", "com.liskovsoft.smarttubetv", "com.liskovsoft.smarttubetv.beta",
                    "org.smarttube.stable", "org.smarttube.beta", "app.smarttube.fdroid"},
            {"GeForce NOW", "com.nvidia.geforcenow", "com.nvidia.tegrazone3"},
            {"Steam Link", "com.valvesoftware.steamlink"}
    };
    private static final String[][] STREAMING_APPS = {
            {"NetMirrorTV", "app.netmirror.newtv"},
            {"TizenTube", "io.gh.reisxd.tizentube.cobalt"},
            {"JioHotstar", "in.startv.hotstar", "in.startv.hotstartvonly"},
            {"Peacock", "com.peacocktv.peacockandroid", "com.peacock.peacockfiretv"},
            {"Paramount+", "com.cbs.ott", "com.cbs.ca"},
            {"The Roku Channel", "com.roku.web.trc"},
            {"MX Player TV", "com.mxtech.videoplayer.television"},
            {"YouTube Kids", "com.google.android.youtube.tvkids", "com.google.android.apps.youtube.kids"},
            {"YouTube TV", "com.google.android.youtube.tvunplugged", "com.google.android.apps.youtube.unplugged"}
    };
    private static final String[][] REDESIGNED_APPS = {
            {"Amazon Music", "com.amazon.music.tv"},
            {"SmartTube", "org.smarttube.stable"},
            {"GeForce NOW", "com.nvidia.geforcenow"},
            {"TiviMate", "ar.tvplayer.tv"}
    };

    @Test
    public void recognizedAppsUseDistinctIvoryMarksAndAliasesMatch() {
        String[][] apps = allApps();
        Bitmap[] marks = new Bitmap[apps.length];
        for (int i = 0; i < apps.length; i++) {
            String[] app = apps[i];
            Bitmap mark = renderGlass(app[1]);
            marks[i] = mark;
            int[] pixels = new int[WIDTH * HEIGHT];
            mark.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
            int ivoryArea = 0;
            int originalArea = 0;
            for (int pixel : pixels) {
                if (pixel == IVORY) ivoryArea++;
                if (pixel == ORIGINAL_ICON) originalArea++;
            }
            assertEquals(app[0] + " uses its Glass mark instead of the supplied icon", 0, originalArea);
            assertTrue(app[0] + " has a legible solid mark", ivoryArea > 40);
            assertEquals(app[0], Color.TRANSPARENT, mark.getPixel(0, 0));
            assertEquals(app[0], Color.TRANSPARENT, mark.getPixel(WIDTH - 1, HEIGHT - 1));
            for (int j = 0; j < i; j++) {
                assertFalse(app[0] + " differs from " + apps[j][0], mark.sameAs(marks[j]));
            }
            for (int alias = 2; alias < app.length; alias++) {
                assertTrue(app[alias] + " matches " + app[1], renderGlass(app[alias]).sameAs(mark));
            }
        }
    }

    @Test
    public void nearbyPackageIdsRetainTheirOwnIcons() {
        String[] nearby = {
                "com.netflix.ninja.preview",
                "com.amazon.avod.thirdpartyclient.beta",
                "com.amazon.firetv.youtube.lite",
                "com.google.android.youtube.tvkids.preview",
                "app.netmirror.newtv.beta",
                "io.gh.reisxd.tizentube.cobalt.preview",
                "in.startv.hotstar.preview",
                "com.jio.media.ondemand",
                "com.roku.remote",
                "com.mxtech.videoplayer.ad",
                "com.amazon.cloud9.preview",
                "com.nvidia.geforcenow.preview",
                "com.valvesoftware.steamlink.beta",
                "org.smarttube.preview"
        };
        for (String pkg : nearby) {
            Bitmap mark = renderGlass(pkg);
            assertEquals(pkg, ORIGINAL_ICON, mark.getPixel(WIDTH / 2, HEIGHT / 2));
            assertEquals(pkg, Color.TRANSPARENT, mark.getPixel(0, 0));
        }
    }

    @Test
    @Config(sdk = 25)
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    public void fireOs6LoadsAndDrawsGlassMarks() {
        // Android 7.1, the base of Fire OS 6, can load and draw the paths without newer APIs.
        for (String[] app : allApps()) {
            for (int id = 1; id < app.length; id++) {
                assertNotNull(app[id], GlassAppMark.forPackage(app[id]));
                Bitmap tile = renderGlass(app[id]);
                assertEquals(WIDTH, tile.getWidth());
                assertEquals(HEIGHT, tile.getHeight());
            }
        }
    }

    @Test
    public void renderContactSheet() throws IOException {
        renderSheet(APPS, 5, "Common TV apps in Glass", "common-tv-glass-icons.png");
    }

    @Test
    public void renderStreamingContactSheet() throws IOException {
        renderSheet(STREAMING_APPS, 3, "Streaming apps in Glass", "streaming-glass-icons.png");
    }

    @Test
    public void redesignedMarksStayCompactOnSmallTiles() {
        int width = 96;
        int height = 54;
        for (String[] app : REDESIGNED_APPS) {
            Bitmap bitmap = renderGlass(app[1], width, height);
            int left = width;
            int top = height;
            int right = -1;
            int bottom = -1;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    if (Color.alpha(bitmap.getPixel(x, y)) < 128) continue;
                    left = Math.min(left, x);
                    top = Math.min(top, y);
                    right = Math.max(right, x);
                    bottom = Math.max(bottom, y);
                }
            }
            // A short wordmark can pass the full-size coverage test. These symbols should remain
            // tall enough to recognize and keep clear space on either side at the smaller size.
            assertTrue(app[0] + " fills the tile vertically", bottom - top + 1 > height * .35f);
            assertTrue(app[0] + " leaves room at both sides", left >= width / 10 && right < width * .9f);
        }
    }

    @Test
    public void renderRedesignedMarksContactSheet() throws IOException {
        renderSheet(REDESIGNED_APPS, 4, "Updated Glass icons", "redesigned-glass-icons.png");
    }

    private static void renderSheet(String[][] apps, int columns, String heading, String filename) throws IOException {
        int margin = 36;
        int gap = 16;
        int cellHeight = HEIGHT + 42;
        int rowCount = (apps.length + columns - 1) / columns;
        int sheetWidth = 2 * margin + columns * WIDTH + (columns - 1) * gap;
        int sheetHeight = 100 + rowCount * cellHeight + margin;
        Bitmap sheet = Bitmap.createBitmap(sheetWidth, sheetHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(sheet);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(0, 0, sheetWidth, sheetHeight, 0xFF15252F, 0xFF242F36, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, sheetWidth, sheetHeight, paint);
        paint.setShader(null);
        paint.setColor(IVORY);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextSize(32);
        canvas.drawText(heading, margin, 60, paint);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(17);

        for (int i = 0; i < apps.length; i++) {
            int row = i / columns;
            int inRow = Math.min(columns, apps.length - row * columns);
            int rowWidth = inRow * WIDTH + (inRow - 1) * gap;
            int x = (sheetWidth - rowWidth) / 2 + i % columns * (WIDTH + gap);
            int y = 100 + row * cellHeight;
            paint.setColor(0xFF40535E);
            canvas.drawRoundRect(x, y, x + WIDTH, y + HEIGHT, 15, 15, paint);
            canvas.drawBitmap(renderGlass(apps[i][1]), x, y, null);
            paint.setColor(IVORY);
            canvas.drawText(apps[i][0], x + WIDTH / 2f, y + HEIGHT + 25, paint);
        }

        File target = new File("target");
        assertTrue(target.isDirectory() || target.mkdirs());
        try (FileOutputStream output = new FileOutputStream(new File(target, filename))) {
            assertTrue(sheet.compress(Bitmap.CompressFormat.PNG, 100, output));
        }
    }

    private static String[][] allApps() {
        String[][] apps = Arrays.copyOf(APPS, APPS.length + STREAMING_APPS.length);
        System.arraycopy(STREAMING_APPS, 0, apps, APPS.length, STREAMING_APPS.length);
        return apps;
    }

    private static Bitmap renderGlass(String pkg) {
        return renderGlass(pkg, WIDTH, HEIGHT);
    }

    private static Bitmap renderGlass(String pkg, int width, int height) {
        AppRepo.App app = new AppRepo.App();
        app.pkg = pkg;
        app.label = pkg;
        app.icon = new ColorDrawable(ORIGINAL_ICON);
        Bitmap tile = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Tiles.forStyle(app, "glass").paint(new Canvas(tile), width, height);
        return tile;
    }
}

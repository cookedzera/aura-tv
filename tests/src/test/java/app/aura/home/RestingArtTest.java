package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Pictures held while home rests are no larger than what shows them: Control Center's pick poster
 * (a 64 x 92 dp view) is read at about twice that, not as the 680 x 1000 poster, and a Continue
 * card's art at what Top Shelf draws, sharp at the card's height on a 4K window and smaller on 720p.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RestingArtTest {
    private static final int TOP = 0xFFD03020, BOTTOM = 0xFF2050C0;

    /** A picture {@code w} x {@code h}, its top half one colour and its bottom half another, saved as a JPEG. */
    private static File jpeg(String name, int w, int h) throws Exception {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setColor(TOP);
        c.drawRect(0, 0, w, h / 2f, p);
        p.setColor(BOTTOM);
        c.drawRect(0, h / 2f, w, h, p);
        Context ctx = RuntimeEnvironment.getApplication();
        File f = new File(ctx.getCacheDir(), name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.JPEG, 95, out);
        }
        return f;
    }

    private static void near(String what, int expected, int actual) {
        Assert.assertTrue(what + ": " + Integer.toHexString(expected) + " against " + Integer.toHexString(actual),
                Math.abs(Color.red(expected) - Color.red(actual)) <= 12
                        && Math.abs(Color.green(expected) - Color.green(actual)) <= 12
                        && Math.abs(Color.blue(expected) - Color.blue(actual)) <= 12);
    }

    /** Its two halves still where they were: shrunk, not cropped or smeared. */
    private static void halves(Bitmap b) {
        near("top", TOP, b.getPixel(b.getWidth() / 2, b.getHeight() / 4));
        near("bottom", BOTTOM, b.getPixel(b.getWidth() / 2, b.getHeight() * 3 / 4));
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-tvdpi")
    public void controlCentersPickPosterIsReadAtTwiceItsViewNotWhole() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Ui.init(c);
        File f = jpeg("pick.jpg", 680, 1000);
        Picks.Pick pick = new Picks.Pick(new JSONObject().put("name", "A show").put("poster", f.getPath()));
        int vw = Ui.dp(ControlCenter.POSTER_W), vh = Ui.dp(ControlCenter.POSTER_H);
        Bitmap b = Picks.poster(pick, vw * 2, vh * 2);
        Assert.assertNotNull(b);
        // it covers the view twice over (the view crops it to fill), and no more than about that
        Assert.assertTrue("wide enough: " + b.getWidth(), b.getWidth() >= vw * 2);
        Assert.assertTrue("tall enough: " + b.getHeight(), b.getHeight() >= vh * 2);
        Assert.assertTrue("not much wider: " + b.getWidth(), b.getWidth() <= vw * 2 * 1.12f);
        Assert.assertTrue("not much taller: " + b.getHeight(), b.getHeight() <= vh * 2 * 1.12f);
        // a few tens of kilobytes against the 680 x 1000 poster's 2.6 MB
        Assert.assertTrue("bytes: " + b.getByteCount(), b.getByteCount() < 120_000);
        Assert.assertEquals(Bitmap.Config.RGB_565, b.getConfig());
        halves(b);
        // the home screen's and Watch's own posters are untouched
        Bitmap full = Picks.poster(pick);
        Assert.assertEquals(680, full.getWidth());
    }

    /**
     * A Continue card's art read as Top Shelf's cards are, from the copy a web picture leaves on the
     * TV (so no network is asked), {@code w} x {@code h} as the app gave it.
     */
    private static Bitmap art(String name, int w, int h) throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Ui.init(c);
        String uri = "https://art.example/" + name;
        File saved = Continue.artOnDisk(c, uri);
        Assert.assertTrue(saved.getParentFile().isDirectory() || saved.getParentFile().mkdirs());
        Assert.assertTrue(jpeg(name, w, h).renameTo(saved));
        return Continue.load(c, uri);
    }

    /** Sharp at the card's full height (142 dp), as Top Shelf now draws wide art, and wide enough to fill two cards across. */
    private static void sharpOnTheShelf(Bitmap b) {
        Assert.assertNotNull(b);
        Assert.assertTrue("card height: " + b.getHeight() + " < " + Ui.dp(142), b.getHeight() >= Ui.dp(142));
        int twoCards = (Ui.dp(816) - Ui.dp(18)) / 2;
        Assert.assertTrue("two cards' width: " + b.getWidth() + " < " + twoCards, b.getWidth() >= twoCards);
        halves(b);
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-tvdpi")
    public void continueArtOnA720pTvIsTheCardsSizeNotHalfAFullHdPicture() throws Exception {
        Bitmap b = art("wide720.jpg", 1920, 1080);
        sharpOnTheShelf(b);
        // was 960 x 540 (halving stopped at the window's half): now what its card shows
        Assert.assertTrue("width: " + b.getWidth(), b.getWidth() <= 560);
        Assert.assertEquals(b.getWidth() * 9 / 16f, b.getHeight(), 1.5f);
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xhdpi")
    public void continueArtOnA1080pWindowStaysSharpForTheCard() throws Exception {
        Bitmap b = art("wide1080.jpg", 1920, 1080);
        sharpOnTheShelf(b);
        Assert.assertTrue("width: " + b.getWidth(), b.getWidth() < 960);
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xxxhdpi")
    public void continueArtOnA4kWindowKeeps4ksShare() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Assert.assertTrue(Perf.uiAbove1080p(c));
        Bitmap b = art("wide4k.jpg", 3840, 2160);
        sharpOnTheShelf(b);
        Assert.assertTrue("4K card height: " + b.getHeight(), b.getHeight() >= 142 * 4);
    }
}

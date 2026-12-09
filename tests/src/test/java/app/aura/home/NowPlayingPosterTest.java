package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/**
 * A film playing in its app (Sony LIV hands over the film's portrait poster) sits in Top Shelf in a
 * poster's shape, so the title lettering at the poster's foot isn't cut away; a song's square cover
 * keeps its square.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class NowPlayingPosterTest {
    private static final int W = 800, H = 200;

    private static Bitmap card(int artW, int artH) {
        Bitmap art = Bitmap.createBitmap(artW, artH, Bitmap.Config.ARGB_8888);
        art.eraseColor(0xFFFF0000);
        Continue.Item it = new Continue.Item();
        it.title = "Parasite (Hindi)";
        it.sub = "Paused";
        it.nowPlaying = true;
        it.progress = 0.1f;
        it.art = art;
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        TopShelf.paint(it, 0xFF7B2C8F, null).paint(new Canvas(out), W, H);
        return out;
    }

    @Test
    public void aPortraitPosterKeepsItsShape() {
        Bitmap poster = card(300, 450);
        Assert.assertTrue("the poster is drawn", Color.red(poster.getPixel(90, 100)) > 230);
        // a square cover would reach x = 166; a poster's frame ends near x = 140
        Assert.assertTrue("not stretched into a square: " + Integer.toHexString(poster.getPixel(155, 100)),
                Color.red(poster.getPixel(155, 100)) < 200);
        // the whole height shows: the foot of the poster (its title) is inside the frame
        Assert.assertTrue(Color.red(poster.getPixel(90, 165)) > 230);

        Bitmap square = card(300, 300);
        Assert.assertTrue("a square cover stays square", Color.red(square.getPixel(155, 100)) > 230);
    }

    /** Continue watching with Sony LIV's 16:9 art (a green band where its title is lettered, red below). */
    private static Bitmap wide(int cardW, int cardH) {
        Bitmap art = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888);
        art.eraseColor(0xFFFF0000);
        for (int y = 0; y < 18; y++) for (int x = 0; x < 320; x++) art.setPixel(x, y, 0xFF00FF00);
        Continue.Item it = new Continue.Item();
        it.title = "Parasite (Hindi)";
        it.sub = "1 h 57 min left";
        it.progress = 0.1f;
        it.art = art;
        Bitmap out = Bitmap.createBitmap(cardW, cardH, Bitmap.Config.ARGB_8888);
        TopShelf.paint(it, 0xFF7B2C8F, null).paint(new Canvas(out), cardW, cardH);
        return out;
    }

    @Test
    public void wideArtOnAWiderCardStandsWholeOnTheRight() {
        Bitmap out = wide(1100, 190);
        // the art's top (where its title is lettered) is on the card, not cropped away
        int top = out.getPixel(1100 - 20, 3);
        Assert.assertTrue("title band kept: " + Integer.toHexString(top), Color.green(top) > 180 && Color.red(top) < 80);
        // the words' side is the dark wash, not the picture
        int left = out.getPixel(110, 60);
        Assert.assertTrue("no art under the words: " + Integer.toHexString(left), Color.red(left) < 120);
    }

    @Test
    public void artAlreadyTheCardsShapeStillFillsIt() {
        Continue.Item it = new Continue.Item();
        it.title = "Wide";
        it.art = Bitmap.createBitmap(1100, 250, Bitmap.Config.ARGB_8888);
        it.art.eraseColor(0xFFFF0000);
        Bitmap out = Bitmap.createBitmap(1100, 190, Bitmap.Config.ARGB_8888);
        TopShelf.paint(it, 0xFF7B2C8F, null).paint(new Canvas(out), 1100, 190);
        Assert.assertTrue(Color.red(out.getPixel(110, 20)) > 200);
    }
}

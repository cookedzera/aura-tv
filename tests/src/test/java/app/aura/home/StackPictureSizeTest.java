package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Smart Stack pictures read at the size they're drawn (issue 23, out of memory on a 2 GB TV): a
 * film's poster stands full height on the card's right, so it's read at the card's height rather
 * than 600 pixels wide; a wide picture covers the card; before the stack is laid out, as before.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class StackPictureSizeTest {
    private Context c;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        SmartStack.artW = 0;
        SmartStack.artH = 0;
    }

    @After
    public void tearDown() {
        SmartStack.artW = 0;
        SmartStack.artH = 0;
    }

    private String jpeg(String name, int w, int h) throws Exception {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.rgb(120, 60, 30));
        File f = new File(c.getCacheDir(), name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.JPEG, 80, out);
        }
        return f.getAbsolutePath();
    }

    @Test
    public void posterIsReadAtTheSizeOfItsSide() throws Exception {
        String poster = jpeg("poster.jpg", 1000, 1500);
        Bitmap before = SmartStack.picture(poster, 600);
        Assert.assertNotNull(before);
        Assert.assertTrue("before layout, as wide as asked: " + before.getWidth(), before.getWidth() >= 600);

        SmartStack.artW = 992;
        SmartStack.artH = 284;
        Bitmap b = SmartStack.picture(poster, 600);
        Assert.assertNotNull(b);
        Assert.assertFalse(SmartStack.wide(b.getWidth(), b.getHeight(), 992, 284));
        // it covers the card's right side, cropped top and bottom: about that wide, not the 1000 it came as
        Assert.assertTrue("poster " + b.getWidth(), b.getWidth() >= 992 * SmartStack.SIDE - 1 && b.getWidth() <= 620);
        Assert.assertTrue("a fraction of the memory: " + b.getByteCount() + " vs " + before.getByteCount(),
                b.getByteCount() <= before.getByteCount());
    }

    @Test
    public void widePictureStillCoversTheCard() throws Exception {
        SmartStack.artW = 992;
        SmartStack.artH = 284;
        // a banner as wide as the card: it fills it, so it's read to cover it
        Bitmap b = SmartStack.picture(jpeg("wide.jpg", 3000, 900), 640);
        Assert.assertNotNull(b);
        Assert.assertTrue(b.getWidth() + "x" + b.getHeight(), SmartStack.wide(b.getWidth(), b.getHeight(), 992, 284));
        Assert.assertTrue("covers the card across: " + b.getWidth(), b.getWidth() >= 992);
        Assert.assertTrue("and down: " + b.getHeight(), b.getHeight() >= 284);
        Assert.assertTrue("no larger than it needs: " + b.getWidth(), b.getWidth() < 3000);
        // a 16:9 still stands full height on the card's right, as a poster does: read at that height
        Bitmap still = SmartStack.picture(jpeg("still.jpg", 1920, 1080), 640);
        Assert.assertNotNull(still);
        Assert.assertFalse(SmartStack.wide(still.getWidth(), still.getHeight(), 992, 284));
        Assert.assertTrue("still height " + still.getHeight(), still.getHeight() >= 284 && still.getHeight() <= 340);
    }

    @Test
    public void missingPictureIsNull() {
        SmartStack.artW = 992;
        SmartStack.artH = 284;
        Assert.assertNull(SmartStack.picture(new File(c.getCacheDir(), "none.jpg").getAbsolutePath(), 600));
        Assert.assertNull(SmartStack.picture(null, 600));
    }
}

package app.aura.home;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The stack's leading card comes back after a restart exactly as it was, and only where it still holds. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, manifest = Config.NONE)
public class KeptCardTest {
    private Context c;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        KeptCard.save(c, null);
    }

    private static SmartStack.Slide show() {
        SmartStack.Slide s = new SmartStack.Slide();
        s.kicker = "CONTINUE WATCHING";
        s.title = "Power Tower";
        s.sub = null;
        s.key = "power tower";
        s.label = "Power Tower";
        s.programmePackage = "tv.app";
        s.progress = 0.4f;
        s.color = 0xFF112233;
        s.dwellMs = 9_000;
        s.intent = new Intent(Intent.ACTION_VIEW, Uri.parse("app://show/1")).setPackage("tv.app")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("at", 12);
        s.art = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
        return s;
    }

    @Test
    public void comesBackAsItWas() {
        KeptCard.save(c, KeptCard.of(show(), "main", 0));
        KeptCard k = KeptCard.load(c, "main", 7);
        assertNotNull(k);
        SmartStack.Slide s = k.slide(), was = show();
        assertEquals(was.title, s.title);
        assertEquals(was.kicker, s.kicker);
        assertNull(s.sub);
        assertEquals(was.progress, s.progress, 0.001f);
        assertEquals(was.color, s.color);
        assertEquals("tv.app", s.programmePackage);
        assertTrue(was.intent.filterEquals(s.intent));
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, s.intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
        assertEquals(12, s.intent.getIntExtra("at", 0));
        assertNotNull(s.art);
    }

    @Test
    public void notForSomeoneElseNorAnotherDay() {
        KeptCard.save(c, KeptCard.of(show(), "main", 5));
        assertNull(KeptCard.load(c, "guest", 5));
        assertNull(KeptCard.load(c, "main", 6));
        assertNotNull(KeptCard.load(c, "main", 5));
        KeptCard.save(c, null);
        assertNull(KeptCard.load(c, "main", 5));
    }

    @Test
    public void warningsAreNotKeptAndAnAppLosesItsHour() {
        SmartStack.Slide low = show();
        low.action = () -> { };
        assertNull(KeptCard.of(low, "main", 0));
        SmartStack.Slide app = new SmartStack.Slide();
        app.key = Taste.app("tv.app");
        app.title = "Hotstar";
        app.kicker = "YOUR 9 PM USUAL";
        app.sub = "You tend to open it now";
        app.intent = new Intent(Intent.ACTION_MAIN).setPackage("tv.app");
        assertNull(KeptCard.of(app, "main", 1));
        KeptCard.save(c, KeptCard.ofApp(app, "main", "JUMP BACK IN"));
        KeptCard k = KeptCard.load(c, "main", 99);
        assertNotNull(k);
        assertEquals("tv.app", k.pkg);
        assertEquals("JUMP BACK IN", k.slide().kicker);
        assertEquals("", k.slide().sub);
        assertNull(k.slide().programmePackage);
        assertNull(KeptCard.ofApp(show(), "main", "x"));
    }
}

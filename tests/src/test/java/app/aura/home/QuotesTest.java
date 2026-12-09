package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.StaticLayout;
import android.text.TextPaint;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * The screensaver's quotes: kept in the app and signed, set within four lines on the caption, and
 * never shown twice before every one has been, nor straight again when a new round begins.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class QuotesTest {
    @Test
    public void everyQuoteIsSignedShortAndOnlyOnce() {
        assertTrue("a collection worth a long evening: " + Quotes.ALL.length, Quotes.ALL.length >= 150);
        Set<String> keys = new HashSet<>();
        for (String[] q : Quotes.ALL) {
            assertEquals(q[0], 3, q.length);
            assertFalse("words", q[0].trim().isEmpty());
            assertFalse("an author for " + q[0], q[1].trim().isEmpty());
            assertNotNull(q[2]);
            assertEquals("no stray spaces: " + q[0], q[0].trim(), q[0]);
            assertFalse("no straight quotes inside: " + q[0], q[0].contains("\"") || q[0].contains("'"));
            assertTrue("short enough for a caption: " + q[0], q[0].length() <= 145);
            assertTrue("each said once: " + q[0], keys.add(Quotes.key(q[0])));
        }
    }

    @Test
    public void noneComesTwiceInARoundNorStraightBackAfterIt() {
        Random rnd = new Random(11);
        Set<String> shown = new HashSet<>();
        List<String> recent = new ArrayList<>();
        int n = Quotes.ALL.length;
        int[] lastAt = new int[n];
        java.util.Arrays.fill(lastAt, -1);
        int at = 0;
        for (int round = 0; round < 4; round++) {
            Set<Integer> seen = new HashSet<>();
            for (int i = 0; i < n; i++, at++) {
                int q = Quotes.next(shown, recent, rnd);
                assertTrue("round " + round + " repeats " + Quotes.ALL[q][0], seen.add(q));
                // across the turn of a round too, a quote waits more than RECENT others before it's back
                if (lastAt[q] >= 0) assertTrue("back too soon: " + Quotes.ALL[q][0], at - lastAt[q] > Quotes.RECENT);
                lastAt[q] = at;
                assertTrue(recent.size() <= Quotes.RECENT);
            }
            assertEquals("every quote once a round", n, seen.size());
        }
    }

    @Test
    public void pickRemembersAcrossScreensaversAndLetsTheOldDownloadsGo() {
        Context c = RuntimeEnvironment.getApplication();
        SharedPreferences p = c.getSharedPreferences("sayings", Context.MODE_PRIVATE);
        // what an earlier Aura left: ZenQuotes' pool on disk and what it had shown
        File dir = new File(c.getFilesDir(), "sayings");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File pool = new File(dir, "pool.json");
        try {
            assertTrue(pool.createNewFile() || pool.isFile());
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        Set<String> old = new HashSet<>();
        old.add("abc");
        p.edit().putStringSet("seen", old).commit();

        Set<String> words = new HashSet<>();
        for (int i = 0; i < Quotes.ALL.length; i++) {
            String[] q = Sayings.pick(c);
            assertEquals(3, q.length);
            assertTrue("never twice across screensavers: " + q[0], words.add(q[0]));
        }
        assertFalse("the old record is let go", p.contains("seen"));
        assertFalse("the old download is let go", pool.exists());
        assertEquals(Quotes.ALL.length, p.getStringSet("shown", new HashSet<>()).size());
        // the next one begins a new round
        Sayings.pick(c);
        assertEquals(1, p.getStringSet("shown", new HashSet<>()).size());
    }

    @Test
    public void everyQuoteFitsTheCaptionWithoutALoneLastWord() {
        int[][] screens = {{1920, 1080}, {1280, 720}, {960, 540}};
        for (int[] screen : screens) {
            for (String[] q : Quotes.ALL) {
                TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
                paint.setTypeface(Typeface.create(Typeface.SERIF, Typeface.NORMAL));
                StaticLayout l = Sayings.fit(q[0], paint, screen[0], screen[1]);
                assertTrue(screen[1] + "p, " + l.getLineCount() + " lines: " + q[0], l.getLineCount() <= 4);
                if (l.getLineCount() > 1) {
                    assertTrue(screen[1] + "p, a lone last word: " + q[0], Sayings.lastWords(l) > 1);
                }
            }
        }
    }
}

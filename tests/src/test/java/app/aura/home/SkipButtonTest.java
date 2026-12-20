package app.aura.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = android.app.Application.class)
public class SkipButtonTest {
    private int pressed;

    private AccessibilityNodeInfo node(String words, String id, boolean click) {
        AccessibilityNodeInfo n = AccessibilityNodeInfo.obtain();
        n.setText(words);
        n.setClickable(click);
        n.setEnabled(true);
        n.setVisibleToUser(true);
        if (id != null) n.setViewIdResourceName(id);
        Shadows.shadowOf(n).setOnPerformActionListener((a, b) -> {
            pressed++;
            return true;
        });
        return n;
    }

    private static void into(AccessibilityNodeInfo parent, AccessibilityNodeInfo kid) {
        Shadows.shadowOf(parent).addChild(kid);
    }

    @Test
    public void onlyWhatSkipsIsTaken() {
        for (String yes : new String[]{"Skip Intro", "SKIP RECAP", "Next Episode in 5", "Passer l’intro", "İntroyu atla", "Nächste Folge", "Skip", "इंट्रो छोड़ें"}) {
            assertTrue(yes, SkipButton.skips(yes));
        }
        for (String no : new String[]{"", "Skip back 10 seconds", "Skip forward", "Skip 30", "Skip sign in", "Next", "Subscribe",
                "Skip intro and every recap of this season, always"}) {
            assertFalse(no, SkipButton.skips(no));
        }
    }

    @Test
    public void foundByItsWordsAndPressedOnWhatHoldsThem() {
        AccessibilityNodeInfo root = node("", null, false), button = node("", null, true);
        into(root, node("Skip back 10 seconds", null, true));
        into(button, node("Skip Intro", null, false));
        into(root, button);
        assertEquals("Skip Intro", SkipButton.find(root, "some.app", false));
        assertEquals("only looked", 0, pressed);
    }

    @Test
    public void wordsThatCantBePressedAndHiddenOnesAreNotOffered() {
        AccessibilityNodeInfo root = node("", null, false);
        into(root, node("Skip Intro", null, false));
        AccessibilityNodeInfo hidden = node("Skip Intro", null, true);
        hidden.setVisibleToUser(false);
        into(root, hidden);
        assertNull(SkipButton.find(root, "some.app", true));
        assertEquals(0, pressed);
    }

    @Test
    public void pressedOnceOnly() {
        AccessibilityNodeInfo root = node("", null, false);
        into(root, node("Skip Intro", null, true));
        into(root, node("Next Episode", null, true));
        assertEquals("Skip Intro", SkipButton.find(root, "some.app", true));
        assertEquals(1, pressed);
    }
}

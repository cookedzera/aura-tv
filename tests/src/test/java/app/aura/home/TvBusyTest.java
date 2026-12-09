package app.aura.home;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;

import static org.junit.Assert.*;

/**
 * A home screen that didn't answer only because the TV itself was busy (a system service, its
 * render thread) is noted, not a problem; anything with Aura's own code on the stack still is.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class TvBusyTest {
    private static StackTraceElement at(String cls, String method) {
        return new StackTraceElement(cls, method, null, -2);
    }

    /** #20, a TCL on Android 14: the window stopped as home went behind something. */
    static StackTraceElement[] renderStop() {
        return new StackTraceElement[]{
                at("android.graphics.HardwareRenderer", "nSetStopped"),
                at("android.graphics.HardwareRenderer", "setStopped"),
                at("android.view.ViewRootImpl", "performDraw"),
                at("android.view.ViewRootImpl", "performTraversals"),
                at("android.view.ViewRootImpl", "doTraversal"),
                at("android.view.ViewRootImpl$TraversalRunnable", "run"),
                at("android.view.Choreographer$CallbackRecord", "run"),
                at("android.view.Choreographer", "doCallbacks"),
                at("android.view.Choreographer", "doFrame"),
                at("android.view.Choreographer$FrameDisplayEventReceiver", "run"),
                at("android.os.Handler", "handleCallback"),
                at("android.os.Handler", "dispatchMessage"),
                at("android.os.Looper", "loopOnce"),
                at("android.os.Looper", "loop"),
                at("android.app.ActivityThread", "main"),
        };
    }

    /** #21, a Vestel on Android 14 soon after boot: the keyboard service slow to take the window's focus. */
    static StackTraceElement[] imeFocus() {
        return new StackTraceElement[]{
                at("android.os.BinderProxy", "transactNative"),
                at("android.os.BinderProxy", "transact"),
                at("com.android.internal.view.IInputMethodManager$Stub$Proxy", "startInputOrWindowGainedFocus"),
                at("android.view.inputmethod.IInputMethodManagerGlobalInvoker", "startInputOrWindowGainedFocus"),
                at("android.view.inputmethod.InputMethodManager", "startInputOnWindowFocusGainInternal"),
                at("android.view.inputmethod.InputMethodManager", "-$$Nest$mstartInputOnWindowFocusGainInternal"),
                at("android.view.inputmethod.InputMethodManager$1", "startInputOnWindowFocusGain"),
                at("android.view.ImeFocusController", "handleImeFocusController"),
                at("android.view.ImeFocusController", "onTraversal"),
                at("android.view.ViewRootImpl", "performTraversals"),
                at("android.view.ViewRootImpl", "doTraversal"),
                at("android.os.Looper", "loop"),
                at("android.app.ActivityThread", "main"),
        };
    }

    /** The same wait on a system service, but asked for by Aura's own code: still a freeze. */
    static StackTraceElement[] auraWaits() {
        return new StackTraceElement[]{
                at("android.os.BinderProxy", "transactNative"),
                at("android.os.BinderProxy", "transact"),
                at("android.content.pm.IPackageManager$Stub$Proxy", "getPackageInfo"),
                at("app.aura.home.Continue", "clearCache"),
                at("app.aura.home.HomeActivity", "onResume"),
                at("android.os.Looper", "loop"),
                at("android.app.ActivityThread", "main"),
        };
    }

    @Test
    public void systemWaitsAreTheTvBeingBusy() {
        assertTrue(Trouble.tvBusy(renderStop()));
        assertTrue(Trouble.tvBusy(imeFocus()));
        assertFalse(Trouble.tvBusy(auraWaits()));
        // a stuck main thread elsewhere in Android, waiting on nothing known, is still a freeze
        assertFalse(Trouble.tvBusy(new StackTraceElement[]{at("android.view.View", "draw"), at("android.os.Looper", "loop")}));
        assertFalse(Trouble.tvBusy(new StackTraceElement[0]));
        assertFalse(Trouble.tvBusy(null));
    }

    @Test
    public void busyIsNotedAndFreezesStayProblems() {
        Context c = RuntimeEnvironment.getApplication();
        Trouble.clear(c);
        Trouble.stuck(renderStop(), "6193 ms");
        Trouble.stuck(imeFocus(), "3450 ms");
        assertEquals(0, Trouble.count(c));
        String told = Trouble.report(c);
        assertTrue(told, told.contains("Nothing has gone wrong lately."));
        int noted = told.indexOf("Also noted (not problems):");
        assertTrue(told, noted >= 0);
        String after = told.substring(noted);
        assertTrue(after, after.contains(Trouble.TV_BUSY));
        assertTrue(after, after.contains("6193 ms"));
        assertTrue(after, after.contains("3450 ms"));
        assertTrue(after, after.contains("at android.graphics.HardwareRenderer.nSetStopped"));
        assertTrue(after, after.contains("at android.view.inputmethod.InputMethodManager.startInputOnWindowFocusGainInternal"));
        assertFalse(told, told.contains("FREEZE"));
        for (Trouble.Item i : Trouble.items(c)) assertFalse(i.problem);

        Trouble.stuck(auraWaits(), "4000 ms");
        assertEquals(1, Trouble.count(c));
        List<Trouble.Item> items = Trouble.items(c);
        assertTrue(items.get(0).problem);
        assertEquals("FREEZE", items.get(0).kind);
        assertEquals(c.getString(R.string.trouble_froze), Trouble.title(c, items.get(0)));
        assertTrue(Trouble.report(c).contains("at app.aura.home.Continue.clearCache"));
        Trouble.clear(c);
    }
}

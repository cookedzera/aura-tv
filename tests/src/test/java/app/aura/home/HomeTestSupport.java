package app.aura.home;

import org.junit.Assert;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

/** Shared lifecycle and background-read helpers for Robolectric {@link HomeActivity} tests. */
final class HomeTestSupport {
    private HomeTestSupport() {
    }

    /**
     * Waits until {@link HomeActivity}'s background app-list read lands on the main looper so
     * tests injecting fake apps into {@code HomeActivity.apps} are never overwritten by a late read.
     */
    static void awaitAppsRead(HomeActivity a) {
        try {
            Field f = HomeActivity.class.getDeclaredField("appsRead");
            f.setAccessible(true);
            for (int i = 0; i < 200 && !f.getBoolean(a); i++) {
                Thread.sleep(25);
                ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
            }
            Assert.assertTrue("the real app list was read", f.getBoolean(a));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for HomeActivity.appsRead", e);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to read HomeActivity.appsRead", e);
        }
    }

    /** Clears {@code HomeActivity.cache} so tests start without another test's cached app list. */
    static void resetHomeCache() {
        try {
            Field cache = HomeActivity.class.getDeclaredField("cache");
            cache.setAccessible(true);
            cache.set(null, null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to reset HomeActivity.cache", e);
        }
    }

    /**
     * Frees {@link Habits#NOTES} from an earlier test's write. Robolectric drops the writes still queued
     * as a test ends, and a commit waiting behind one of those (Android always finishes them) would
     * wait for good, with every later note behind it. Interrupted, it gives up and the rest go on.
     */
    static void freeNotes() throws InterruptedException {
        java.util.concurrent.Future<?> clear = Habits.NOTES.submit(() -> {});
        for (int i = 0; i < 200 && !clear.isDone(); i++) {
            Thread.sleep(25);
            if (i < 4) continue; // a note still being written normally
            for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals("notes")) t.interrupt();
        }
        Assert.assertTrue("the notes writer is free", clear.isDone());
    }

    /** Tears down an {@link ActivityController} safely regardless of its current lifecycle state. */
    static void destroyQuietly(ActivityController<?> c) {
        if (c == null) return;
        try { c.pause(); } catch (Throwable ignored) {}
        try { c.stop(); } catch (Throwable ignored) {}
        try { c.destroy(); } catch (Throwable ignored) {}
    }
}

package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.view.View;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Music playing and home left alone: the photograph comes sooner, with the song's small bar over
 * it (never the full-screen player by itself), and the bar goes when home wakes.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PhotoMusicTest {
    private static void run(long ms) {
        for (long t = 0; t < ms; t += 50) ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static void set(Object o, String name, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    private static void call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        m.invoke(o, args);
    }

    @Test
    public void songBarInPhotoMode() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Prefs.of(c).edit().putString(Prefs.LAYOUT, "tvos").commit();
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a = ac.get();
        run(2500);

        // a song, from a real media session
        MediaSession session = new MediaSession(c, "test");
        Bitmap art = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888);
        art.eraseColor(0xFFC0392B);
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Blinding Lights")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "The Weeknd").putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art).build());
        session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 80_000, 1f).build());
        session.setActive(true);
        MediaWatch.Playing p = new MediaWatch.Playing();
        p.title = "Blinding Lights";
        p.by = "The Weeknd";
        p.pkg = c.getPackageName();
        p.playing = true;
        p.controller = session.getController();
        org.robolectric.shadows.ShadowMediaController sc = org.robolectric.Shadows.shadowOf(p.controller);
        sc.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Blinding Lights")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "The Weeknd").putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art).build());
        sc.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 80_000, 1f).build());
        set(a, "listening", p);

        // left alone: no full-screen player by itself, and the photograph in 20 s, not 45
        call(a, "wake", new Class<?>[]{});
        run(19_000);
        Assert.assertFalse("not yet", (Boolean) field(a, "photo"));
        run(2_000);
        Assert.assertTrue("photo mode after 20 s with music on", (Boolean) field(a, "photo"));
        Object np = field(a, "nowPlaying");
        Method isOpen = np.getClass().getDeclaredMethod("isOpen");
        isOpen.setAccessible(true);
        Assert.assertFalse("the full-screen player doesn't take over by itself", (Boolean) isOpen.invoke(np));
        run(2500);
        View bar = field(a, "photoMusic");
        Assert.assertNotNull("the song's bar is over the photograph", bar);
        Assert.assertTrue(bar.isShown());
        View root = a.getWindow().getDecorView();
        Bitmap shot = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(shot));
        try (FileOutputStream f = new FileOutputStream("target/photo-music.png")) {
            shot.compress(Bitmap.CompressFormat.PNG, 100, f);
        }

        // a press wakes home: the bar fades and goes
        call(a, "wake", new Class<?>[]{});
        run(1500);
        Assert.assertNull(field(a, "photoMusic"));
        Assert.assertNull("removed from the screen", bar.getParent());

        // photo mode by hand, then home goes behind an app: nothing left ticking
        call(a, "setPhoto", new Class<?>[]{boolean.class}, true);
        run(500);
        Assert.assertNotNull(field(a, "photoMusic"));
        ac.pause();
        run(1500);
        Assert.assertNull(field(a, "photoMusic"));

        // screen off (keep sound): dims the screen to black while volume/media keys work in the dark,
        // and any other press wakes it back up
        ac.resume();
        run(300);
        a.quietScreen();
        run(500);
        Assert.assertTrue("screen is off", (Boolean) field(a, "quietScreen"));
        View veil = field(a, "quietVeil");
        Assert.assertEquals(View.VISIBLE, veil.getVisibility());
        Assert.assertEquals(0.01f, a.getWindow().getAttributes().screenBrightness, 0.001f);
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_UP));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_VOLUME_UP));
        Assert.assertTrue("volume keys keep the screen off", (Boolean) field(a, "quietScreen"));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        Assert.assertTrue("media keys keep the screen off", (Boolean) field(a, "quietScreen"));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER));
        a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER));
        run(400);
        Assert.assertFalse("another button wakes the screen", (Boolean) field(a, "quietScreen"));
        Assert.assertEquals(android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, a.getWindow().getAttributes().screenBrightness, 0.001f);

        // episode synopsis and time left in the hold-OK note
        Continue.Item ep = new Continue.Item();
        ep.title = "Severance";
        ep.sub = "S2 · E4";
        ep.leftMin = 28;
        ep.desc = "The team ventures out into the snow.";
        Method itemNote = HomeActivity.class.getDeclaredMethod("itemNote", Continue.Item.class);
        itemNote.setAccessible(true);
        String note = (String) itemNote.invoke(a, ep);
        Assert.assertTrue(note, note.contains("28 min left"));
        Assert.assertTrue(note, note.contains("S2 · E4"));
        Assert.assertTrue(note, note.contains("The team ventures out into the snow."));

        ac.stop().destroy();
        session.release();
    }

    /** Back from a film whose app still says it is playing: home's own cards stay, with no player among them. */
    @Test
    public void aFilmJustLeftPutsNoPlayerOnHome() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a = ac.get();
        run(2500);
        java.util.List<?> before = new java.util.ArrayList<>((java.util.List<?>) field(a, "widgets"));
        Assert.assertFalse(before.isEmpty());
        ac.pause().stop();
        android.media.session.MediaController m = new MediaSession(c, "film").getController();
        org.robolectric.shadows.ShadowMediaController sc = org.robolectric.Shadows.shadowOf(m);
        sc.setPackageName("in.startv.hotstar");
        sc.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "The long film")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 9_000_000).build());
        sc.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 80_000, 1f).build());
        org.robolectric.Shadows.shadowOf((android.media.session.MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE)).addController(m);
        Method bind = MediaWatch.class.getDeclaredMethod("bindControllers", Context.class, java.util.List.class);
        bind.setAccessible(true);
        bind.invoke(null, c, java.util.Collections.singletonList(m));
        ac.restart().start().resume();
        Assert.assertNotNull("the film is still said to play", MediaWatch.now(a));
        for (int ms : new int[]{50, 500, 3000}) {
            run(ms);
            Assert.assertEquals(before, field(a, "widgets"));
            for (Object w : before) Assert.assertFalse("no film on home", words((View) w).contains("The long film"));
        }
        bind.invoke(null, c, null);
        ac.pause().stop().destroy();
    }

    private static String words(View v) {
        if (v instanceof android.widget.TextView) return ((android.widget.TextView) v).getText() + " ";
        StringBuilder b = new StringBuilder();
        if (v instanceof android.view.ViewGroup) for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) b.append(words(((android.view.ViewGroup) v).getChildAt(i)));
        return b.toString();
    }
}

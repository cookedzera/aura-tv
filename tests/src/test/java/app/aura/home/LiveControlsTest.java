package app.aura.home;

import android.content.ComponentName;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.lang.reflect.Field;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class LiveControlsTest {
    private static Object field(Object object, String key) throws Exception {
        Field f = object.getClass().getDeclaredField(key);
        f.setAccessible(true);
        return f.get(object);
    }

    @Test public void quickControlsStaySmallUntilExplicitExpansion() throws Exception {
        ActivityController<LivePanel> life = Robolectric.buildActivity(LivePanel.class).setup();
        try {
            LivePanel a = life.get();
            ControlCenter cc = (ControlCenter) field(a, "cc");
            HorizonPanel quick = (HorizonPanel) field(cc, "quick");
            assertEquals(View.VISIBLE, quick.getVisibility());
            assertNull(field(cc, "board"));
            assertNull(field(cc, "wifiSheet"));
            assertTrue(cc.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT, quick.timer, false));
            assertTrue(cc.back());
            assertFalse(cc.back());
            assertNull(field(cc, "board"));
            assertTrue(cc.expandQuickControls());
            Object board = field(cc, "board");
            assertNotNull(board);
            assertTrue(cc.back());
            assertEquals(View.VISIBLE, quick.getVisibility());
            assertTrue(cc.expandQuickControls());
            assertSame(board, field(cc, "board"));
        } finally {
            life.pause().stop().destroy();
        }
    }

    @Test public void aPlayerWithoutAnAppIconStillReceivesTheOverlay() throws Exception {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            ComponentName player = new ComponentName("local.video", "local.video.Player");
            shadowOf(keys.getPackageManager()).addActivityIfNotPresent(player);
            AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
            e.setClassName(player.getClassName());
            e.setPackageName(player.getPackageName());
            keys.onAccessibilityEvent(e);
            assertEquals(player.getPackageName(), field(keys, "front"));
            assertTrue(keys.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SETTINGS)));
            assertTrue(keys.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SETTINGS)));
            assertTrue("over the player, without a screen of its own", QuickLayer.isShowing());
            assertNull("the player isn't told, so it isn't paused", shadowOf(keys).getNextStartedActivity());
            assertEquals(0L, ((Number) field(keys, "shotAt")).longValue());
        } finally {
            QuickLayer.drop();
            life.destroy();
        }
    }

    private static boolean press(HomeKeys keys, int action, int code) {
        return keys.onKeyEvent(new KeyEvent(action, code));
    }

    private static void front(HomeKeys keys, String pkg) {
        ComponentName at = new ComponentName(pkg, pkg + ".Main");
        shadowOf(keys.getPackageManager()).addActivityIfNotPresent(at);
        AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        e.setClassName(at.getClassName());
        e.setPackageName(pkg);
        keys.onAccessibilityEvent(e);
    }

    @Test public void menuInKodiIsOursOnlyOverAFilm() throws Exception {
        assertFalse(MediaWatch.filmOn(null, null));
        assertTrue(MediaWatch.filmOn(state(PlaybackState.STATE_PLAYING), about(null)));
        assertTrue(MediaWatch.filmOn(state(PlaybackState.STATE_BUFFERING), about(null)));
        assertTrue(MediaWatch.filmOn(state(PlaybackState.STATE_PAUSED), about(null)));
        assertFalse("stopped: its lists are on show", MediaWatch.filmOn(state(PlaybackState.STATE_STOPPED), about(null)));
        assertFalse("music goes on behind the lists", MediaWatch.filmOn(state(PlaybackState.STATE_PLAYING), about("An album")));
    }

    private static PlaybackState state(int s) {
        return new PlaybackState.Builder().setState(s, 1000, 1f).build();
    }

    private static MediaMetadata about(String album) {
        MediaMetadata.Builder b = new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "A title");
        if (album != null) b.putString(MediaMetadata.METADATA_KEY_ALBUM, album);
        return b.build();
    }

    /** A remote whose one controls button is Menu: it did nothing over an app. */
    @Test public void menuOpensTheControlsOverAnApp() throws Exception {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            front(keys, "in.startv.hotstar");
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU));
            assertTrue("on the press, not the release", QuickLayer.isShowing());
            assertNull("the film isn't left", shadowOf(keys).getNextStartedActivity());
            assertTrue("the app sees no half press", press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));
            assertTrue(QuickLayer.isShowing());

            // every button is the panel's; the volume's and the player's own stay theirs
            for (int key : new int[]{KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP}) {
                assertTrue(press(keys, KeyEvent.ACTION_DOWN, key));
                assertTrue(press(keys, KeyEvent.ACTION_UP, key));
            }
            assertFalse(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
            assertFalse(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
            assertTrue(keys.wish());

            // Back closes it, and its release doesn't reach the app and leave the film
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            assertFalse(QuickLayer.isShowing());
            assertTrue(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertFalse("then Back is the app's again", press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            assertFalse(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertFalse("a release on its own isn't ours", press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));

            // Android tells of the layer's window late, when it's closed already: the app is still in front
            AccessibilityEvent late = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
            late.setPackageName(keys.getPackageName());
            late.setClassName("android.widget.FrameLayout");
            keys.onAccessibilityEvent(late);
            assertEquals("in.startv.hotstar", field(keys, "front"));
            assertTrue(keys.wish());

            // Menu again in it: unfolds the full Horizon Deck IN-PLACE without launching an Activity or pausing the film!
            press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU);
            press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU);
            press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU);
            assertTrue("expanded in-place inside QuickLayer", QuickLayer.isExpanded());
            assertNull("film never pauses on expansion", shadowOf(keys).getNextStartedActivity());
            assertTrue(press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));

            // another app in front: the controls were for the one before
            front(keys, "com.sonyliv");
            assertFalse(QuickLayer.isShowing());
        } finally {
            QuickLayer.drop();
            life.destroy();
        }
    }

    @Test public void theBlackScreenStaysOverTheAppUntilAButton() throws Exception {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            front(keys, "in.startv.hotstar");
            assertTrue(QuickLayer.quiet(keys));
            assertNull(shadowOf(keys).getNextStartedActivity());
            assertFalse("pausing needs no light", press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE));
            assertTrue(QuickLayer.isShowing());
            assertTrue(press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            assertFalse(QuickLayer.isShowing());
            assertTrue("the press that woke it did only that", press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        } finally {
            QuickLayer.drop();
            life.destroy();
        }
    }

    /** Where the buttons don't come through the service, the controls need a screen to hear them. */
    @Test public void withoutTheKeyFilterTheControlsAreAScreen() throws Exception {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            front(keys, "in.startv.hotstar");
            Field f = HomeKeys.class.getDeclaredField("filtering");
            f.setAccessible(true);
            f.setBoolean(keys, false);
            press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU);
            assertFalse(QuickLayer.isShowing());
            assertEquals(LivePanel.class.getName(), shadowOf(keys).getNextStartedActivity().getComponent().getClassName());
        } finally {
            QuickLayer.drop();
            life.destroy();
        }
    }

    @Test public void readsTheEpisodeFromWhatPlayersSay() {
        NextUp.Episode e = NextUp.read("S21 E16 Power Tower", null, null, "Hotstar");
        assertEquals(21, e.season);
        assertEquals(16, e.number);
        assertEquals("Power Tower", e.name);
        assertNull("the player didn't name the show", e.show);
        e = NextUp.read("Dark - S2:E3 - Ghosts", null, null, "Netflix");
        assertEquals("Dark", e.show);
        assertEquals("Ghosts", e.name);
        e = NextUp.read("The Family Man", "Season 1 Episode 4", null, "Prime Video");
        assertEquals("The Family Man", e.show);
        assertEquals(4, e.number);
        for (String not : new String[]{"Golden Hour", "Ocean's 11", "S Club 7", "Apollo 13", "PS5 E3 2024"}) assertNull(not, NextUp.read(not, null, null, ""));
    }

    @Test public void theNextEpisodeIsFoundByNameOrNotAtAll() throws Exception {
        org.json.JSONArray list = new org.json.JSONArray("[{'season':1,'number':1,'name':'One','airdate':'2020-01-01'},"
                + "{'season':1,'number':2,'name':'The Long Way, Home','airdate':'2020-01-08'},"
                + "{'season':2,'number':1,'name':'Back Again','airdate':'2021-01-01','runtime':43},"
                + "{'season':2,'number':2,'name':'Later','airdate':'2999-01-01'}]");
        String today = "2026-12-14";
        NextUp.Episode n = NextUp.after(new NextUp.Episode(1, 2, "X", "The Long Way Home"), list, "X", today);
        assertEquals(2, n.season);
        assertEquals(1, n.number);
        assertEquals("Back Again", n.name);
        assertEquals(43, n.minutes);
        // numbered otherwise by the app: found by its name, and its own numbers go on
        n = NextUp.after(new NextUp.Episode(5, 10, "X", "One"), list, "X", today);
        assertEquals("The Long Way, Home", n.name);
        assertEquals(5, n.season);
        assertEquals(11, n.number);
        assertNull("another show of that name", NextUp.after(new NextUp.Episode(1, 1, "X", "Power Tower"), list, "X", today));
        assertFalse("not out yet", NextUp.after(new NextUp.Episode(2, 1, "X", "Back Again"), list, "X", today).exists);
        assertEquals("Back Again", NextUp.after(new NextUp.Episode(1, 2, "X", ""), list, "X", today).name);
        // Stremio gives the show and the episode's name, and no numbers
        n = NextUp.after(NextUp.named("X", "One"), list, "X", today);
        assertEquals(1, n.season);
        assertEquals(2, n.number);
        assertNull("a film", NextUp.named("Heat", "Heat"));
        assertNull("a film", NextUp.named("Heat", null));
    }

    @Test public void readsBothKindsOfProcessList() {
        java.util.List<String> apps = java.util.Arrays.asList("com.spotify.tv.android", "in.startv.hotstar", "com.sonyliv");
        assertEquals(java.util.Arrays.asList("com.spotify.tv.android", "in.startv.hotstar"),
                StayClosed.running("NAME\ncom.spotify.tv.android\nin.startv.hotstar:push\nsurfaceflinger\n", apps));
        assertEquals("Android 7 and before", java.util.Collections.singletonList("com.sonyliv"),
                StayClosed.running("USER PID PPID VSIZE RSS WCHAN PC NAME\nu0_a54    1873  1290  881212 54464 ffffffff 00000000 S com.sonyliv\n", apps));
    }

    @Test public void aReleaseThatNeverCameIsNotOwedForEver() throws Exception {
        Field f = QuickLayer.class.getDeclaredField("owed");
        f.setAccessible(true);
        ((android.util.SparseBooleanArray) f.get(null)).put(KeyEvent.KEYCODE_DPAD_DOWN, true);
        assertFalse(QuickLayer.key(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
        assertFalse("the app gets both halves", QuickLayer.key(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN)));
    }

    @Test public void saysWhyTheFilmWaits() {
        assertEquals("no answer", Link.OFFLINE, Link.judge(false, true, -50, -1, 0f));
        assertEquals("no film, all well", Link.FINE, Link.judge(true, false, -80, 60, -1f));
        assertEquals(Link.WEAK, Link.judge(true, true, -78, 60, 1f));
        assertEquals("answers late", Link.SLOW, Link.judge(true, true, -50, 1_400, 0f));
        assertEquals("a full, slow line", Link.SLOW, Link.judge(true, true, -50, 60, 1.2f));
        assertEquals("the app isn't asking", Link.APP, Link.judge(true, true, -50, 60, 0.01f));
        assertEquals("plenty comes in", Link.APP, Link.judge(true, true, -50, 60, 30f));
        assertEquals("a cable has no signal", Link.APP, Link.judge(true, true, 0, 60, -1f));
        assertEquals("the TV won't say", Link.APP, Link.judge(true, true, -127, 60, -1f));
    }

    @Test public void theJumpToTheEndSuitsTheApp() {
        long film = 43 * 60_000L;
        for (String app : new String[]{"in.startv.hotstar", "com.stremio.one", "com.sonyliv"}) assertEquals(app, film - 1_500, Player.tail(app, film));
        assertEquals("its own count still runs", film - 25_000, Player.tail("some.other.app", film));
        assertEquals(0, Player.tail("some.other.app", 9_000));
    }

    /** Apps worked with Menu keep it. */
    @Test public void menuStaysWithAppsThatUseIt() throws Exception {
        ServiceController<HomeKeys> life = Robolectric.buildService(HomeKeys.class).create();
        try {
            HomeKeys keys = life.get();
            for (String pkg : new String[]{"org.xbmc.kodi", "ar.tvplayer.tv", "com.mediatek.wwtv.tvcenter", "com.liskovsoft.smarttubetv.beta"}) {
                front(keys, pkg);
                assertEquals(pkg, field(keys, "front"));
                assertFalse(pkg, press(keys, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU));
                assertFalse(pkg, press(keys, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));
                assertNull(pkg, shadowOf(keys).getNextStartedActivity());
            }
            for (String pkg : new String[]{"com.netflix.ninja", "com.stremio.one", "com.apple.atve.androidtv.appletv",
                    "com.amazon.amazonvideo.livingroom", "com.disney.disneyplus", "in.startv.hotstar", "com.sonyliv", "com.plexapp.android"}) {
                assertFalse(pkg, HomeKeys.needsMenu(pkg));
            }
            assertTrue(HomeKeys.isPlayer("org.xbmc.kodi"));
            assertTrue(HomeKeys.isPlayer("com.liskovsoft.smarttubetv.beta"));
            assertFalse("a channel list needs Menu while it plays", HomeKeys.isPlayer("ar.tvplayer.tv"));
            assertFalse(HomeKeys.isPlayer("com.mediatek.wwtv.tvcenter"));
            assertFalse(HomeKeys.needsMenu("com.google.android.youtube.tv"));
        } finally {
            life.destroy();
        }
    }
}

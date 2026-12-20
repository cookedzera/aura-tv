package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.SystemClock;
import android.view.View;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;

import java.io.FileDescriptor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Calendar;
import java.util.Collections;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/** What the review before 8.0.1 found, outside the Wi-Fi sheet. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ReviewFixesTest {
    private Context c;

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    private static Field at(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        return (T) at(o, name).get(o);
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Ui.init(c);
        Words.init(c);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    private MediaWatch.Playing film(String pkg, String title, long at) {
        MediaWatch.Playing p = new MediaWatch.Playing();
        p.title = title;
        p.by = "";
        p.pkg = pkg;
        p.playing = true;
        p.controller = new MediaSession(c, "test").getController();
        Shadows.shadowOf(p.controller).setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 3_600_000L).build());
        Shadows.shadowOf(p.controller).setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_PLAY_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, at, 1f, SystemClock.elapsedRealtime()).build());
        return p;
    }

    private CalmHorizon horizon() {
        return new CalmHorizon(c, new CalmHorizon.Host() {
            @Override public void close() { }
            @Override public void screenOff() { }
            @Override public void launch(Intent i) { }
            @Override public void openRecents() { }
            @Override public void openScreensaver() { }
            @Override public void raise() { }
            @Override public void skip(String app, Runnable done) { }
        });
    }

    /** The player answers a jump late: the place doesn't go back meanwhile, and more jumps add up. */
    @Test
    public void aJumpStaysWhereItWentUntilThePlayerGetsThere() throws Exception {
        CalmHorizon h = horizon();
        at(h, "open").set(h, true);
        MediaWatch.Playing p = film("com.example.player", "A film", 600_000L);
        call(h, "updateMedia", new Class<?>[]{MediaWatch.Playing.class, boolean.class}, p, true);
        for (int i = 0; i < 3; i++) call(h, "nudgeSeek", new Class<?>[]{long.class}, 10_000L);
        run(400);
        Assert.assertEquals("sent", -1L, (long) (Long) field(h, "aim"));
        long where = (Long) call(h, "currentPositionMs", new Class<?>[]{});
        Assert.assertTrue("still where it was sent: " + where, Math.abs(where - 630_000L) < 1_500L);
        call(h, "nudgeSeek", new Class<?>[]{long.class}, 10_000L);
        long aim = field(h, "aim");
        Assert.assertTrue("the next jump goes on from there: " + aim, Math.abs(aim - 640_000L) < 1_500L);
        // a player that never goes there isn't waited for
        run(3_000);
        where = (Long) call(h, "currentPositionMs", new Class<?>[]{});
        Assert.assertTrue("where it really is: " + where, where < 610_000L);
    }

    @Test
    public void aFilmWithoutANameDoesntSayTheAppTwice() throws Exception {
        CalmHorizon h = horizon();
        at(h, "open").set(h, true);
        MediaWatch.Playing p = film(c.getPackageName(), " ", 600_000L);
        call(h, "updateMedia", new Class<?>[]{MediaWatch.Playing.class, boolean.class}, p, true);
        String title = (String) call(h, "filmTitle", new Class<?>[]{}), line = (String) call(h, "filmLine", new Class<?>[]{});
        Assert.assertFalse(title.trim().isEmpty());
        Assert.assertFalse(title + " / " + line, line.contains(title));
    }

    @Test
    public void theSleepDialLetsGoOfTheEndWhenTheFilmGoes() throws Exception {
        CalmHorizon h = horizon();
        at(h, "open").set(h, true);
        call(h, "updateMedia", new Class<?>[]{MediaWatch.Playing.class, boolean.class}, film("com.example.player", "A film", 0L), true);
        Field sleep = CalmHorizon.class.getDeclaredField("DIAL_SLEEP");
        sleep.setAccessible(true);
        at(h, "dialMode").set(h, sleep.get(null));
        at(h, "sleepDraftIdx").set(h, 1);
        call(h, "updateMedia", new Class<?>[]{MediaWatch.Playing.class, boolean.class}, null, true);
        Assert.assertEquals(0, (int) (Integer) field(h, "sleepDraftIdx"));
    }

    /** A service that won't give its report leaves nothing open, however often it's asked. */
    @Test
    public void aRefusedReportClosesItsPipe() throws Exception {
        FileDescriptor[] end = {null};
        Binder no = new Binder() {
            @Override
            public void dumpAsync(FileDescriptor fd, String[] args) {
                end[0] = fd;
                throw new SecurityException("no");
            }
        };
        try {
            Reports.read(no, new String[0], line -> true);
            Assert.fail();
        } catch (SecurityException expected) {
            Assert.assertNotNull(end[0]);
            Assert.assertFalse("its end is closed", end[0].valid());
        }
    }

    @Test
    public void aClockSetBackDoesntStopTheWeather() {
        long now = 1_800_000_000_000L;
        Assert.assertFalse(Weather.older(now, now - 1_000L, 60_000L));
        Assert.assertTrue(Weather.older(now, now - 61_000L, 60_000L));
        Assert.assertTrue("saved in a year still to come", Weather.older(now, now + 86_400_000L, 60_000L));
    }

    @Test
    public void thePhotoPagesCopyLeavesThePinOut() {
        Profiles.setPin(c, "4821");
        Assert.assertTrue(Backup.export(c).contains(Profiles.PIN));
        Assert.assertFalse(Backup.export(c, false).contains(Profiles.PIN));
    }

    @Test
    public void aPictureThatComesLateIsShownOnTheSameStory() throws Exception {
        Prefs.of(c).edit().putString(News.COUNTRY, "IN").putString(LockNews.MODE, LockNews.COUNTRY).commit();
        Backdrop b = new Backdrop(c);
        LockNews n = new LockNews(c, b);
        Assert.assertTrue(n.start());
        NewsDesk d = field(n, "desk");
        at(d, "stories").set(d, Collections.singletonList(new News.Story("Snow falls in Shimla again", "", "The Tribune", "https://example.com/a", 0, "")));
        call(n, "changed", new Class<?>[]{});
        Object[] faces = field(n, "faces");
        Object face = faces[(Integer) field(n, "on")];
        View photo = field(face, "photo");
        Assert.assertEquals(View.GONE, photo.getVisibility());
        at(d, "photo").set(d, Bitmap.createBitmap(160, 126, Bitmap.Config.ARGB_8888));
        call(n, "changed", new Class<?>[]{});
        Assert.assertSame(face, faces[(Integer) field(n, "on")]);
        Assert.assertEquals(View.VISIBLE, photo.getVisibility());
        n.stop();
    }

    @Test
    public void anEmptyRecentOpensNoAllAppsForKidsAndTheClockFollowsTheZone() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a = ac.get();
        run(1500);
        ControlCenter cc = a.controlCenter();
        TimeZone was = TimeZone.getDefault();
        try {
            Calendar kolkata = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata"));
            kolkata.set(2026, Calendar.DECEMBER, 17, 15, 30, 0);
            cc.tick(kolkata);
            Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            utc.setTimeInMillis(kolkata.getTimeInMillis());
            cc.tick(utc);
            android.widget.TextView time = field(cc, "time");
            String says = time.getText().toString();
            Assert.assertTrue(says, says.startsWith("10:00"));
        } finally {
            TimeZone.setDefault(was);
        }
        Object hub = field(a, "hubW");
        SmartStack s = ((SmartStack[]) field(a, "beside"))[0];
        AllApps all = field(a, "allApps");
        Profiles.setPin(c, "4821");
        Profiles.Profile kid = Profiles.add(c, "Kid");
        Profiles.setKids(c, kid.id, true);
        Profiles.use(c, kid.id);
        Assert.assertTrue(Profiles.kids(c));
        Assert.assertNull("nothing recent", s.current());
        ((Widget) hub).onClick.run();
        Assert.assertFalse(all.isOpen());
        Profiles.use(c, Profiles.MAIN);
        ac.pause().stop().destroy();
    }

    /** The dots step aside (alpha 0) for a tile's name: a page turned meanwhile still shows when they come back. */
    @Test
    public void pageDotsKeepUpWhileTheyStandAside() {
        HomeActivity.PageDots d = new HomeActivity.PageDots(RuntimeEnvironment.getApplication());
        d.setCount(3);
        d.setAlpha(0f);
        org.robolectric.shadows.ShadowView seen = Shadows.shadowOf((View) d);
        seen.clearWasInvalidated();
        d.setPosition(1f);
        Assert.assertTrue(seen.wasInvalidated());
        seen.clearWasInvalidated();
        d.setPosition(1f);
        Assert.assertFalse(seen.wasInvalidated());
    }
}

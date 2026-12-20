package app.aura.home;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class LogicTest {
    @Test
    public void exactShowsAndUnicodeHides() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        for (String title : new String[]{"दिल", "दाल", "القمر", "夜", "🌙"}) assertFalse(Continue.key(title).isEmpty());
        assertFalse(Continue.key("दिल").equals(Continue.key("दाल")));
        assertTrue(Continue.key("Dune: Part Two").equals("duneparttwo"));
        Taste.decline(c, Continue.key("दिल"));
        assertTrue(Taste.view(c).declined(Continue.key("दिल")));
        assertFalse(Taste.view(c).declined(Continue.key("दाल")));
        assertFalse(Taste.matches("Dark Matter", Collections.singletonList("dark")));
        assertTrue(Taste.matches("Dark S2E1", Collections.singletonList("dark")));
        Fresh.Show release = new Fresh.Show(new org.json.JSONObject().put("name", "Dark").put("pkg", "stream"));
        assertTrue(HomeActivity.sameShow("Dark Matter", "stream", Collections.singletonList(release)) == null);
        assertTrue(HomeActivity.sameShow("Dark", "another", Collections.singletonList(release)) == null);
        assertTrue(HomeActivity.sameShow("Dark", "stream", Collections.singletonList(release)) == release);
    }

    /** "Not interested" said before titles kept their accents still counts. */
    @Test
    public void oldChoicesOnAccentedTitlesAreKept() {
        Context c = RuntimeEnvironment.getApplication();
        Taste.decline(c, "mllersbro");
        assertTrue(Taste.view(c).declined(Continue.key("Müllers Büro")));
        assertFalse(Taste.view(c).declined(Continue.key("Millers Biro")));
        Taste.decline(c, "lite");
        assertFalse("too little was left of it to tell", Taste.view(c).declined(Continue.key("Жлите Ива")));
    }

    @Test
    public void sharingDoesNotPublishHistory() {
        Context c = RuntimeEnvironment.getApplication();
        Shows.save(c, "Dark", "provider");
        Shows.Entry e = new Shows.Entry("Dark", "provider");
        Shows lib = new Shows(c);
        assertTrue(lib.saved.containsKey(e.key));
        assertTrue(lib.together.isEmpty());
        Shows.change(c, Shows.SHARE, e, true);
        Shows.change(c, Shows.FINISH, e, true);
        lib = new Shows(c);
        assertTrue(lib.together.containsKey(e.key));
        assertTrue(lib.sections.get(Shows.SAVED).isEmpty());
        assertTrue(lib.finished.containsKey(e.key));
        Shows.change(c, Shows.FINISH, e, false);
        assertTrue(new Shows(c).sections.get(Shows.SAVED).size() == 1);
    }

    @Test
    public void pinAndHistoryBelongToTheViewer() {
        Context c = RuntimeEnvironment.getApplication();
        String owner = Profiles.current(c);
        String second = Profiles.add(c, "Second").id;
        assertEquals("", HomeShortcut.id(c));
        HomeShortcut.set(c, "shows:mine", "My Shows");
        assertEquals(MyShows.class.getName(),
                HomeShortcut.resolve(c, "shows:mine").intent.getComponent().getClassName());
        Shows.Entry item = new Shows.Entry("夜", "app.example");
        Shows.change(c, Shows.SAVE, item, true);
        Shows.change(c, Shows.SHARE, item, true);
        try {
            Profiles.use(c, second);
            assertEquals("", HomeShortcut.id(c));
            assertNull(HomeShortcut.resolve(c, "shows:mine").intent);
            Shows other = new Shows(c);
            assertFalse(other.saved.containsKey(item.key));
            assertTrue(other.together.containsKey(item.key));
            Shows.change(c, Shows.HIDE, item, true);
            assertTrue(new Shows(c).sections.get(Shows.TOGETHER).isEmpty());
            Profiles.setKids(c, second, true);
            HomeShortcut.set(c, "shows:mine", "My Shows");
            assertEquals("", HomeShortcut.id(c));
            assertTrue(new Shows(c).sections.get(Shows.TOGETHER).isEmpty());
        } finally {
            Profiles.use(c, owner);
        }
        assertEquals("shows:mine", HomeShortcut.id(c));
        assertTrue(new Shows(c).sections.get(Shows.TOGETHER).size() == 1);
    }

    @Test
    public void tasteLearns() {
        Context c = RuntimeEnvironment.getApplication();
        String kapil = Continue.key("The Great Indian Kapil Show");
        Taste.View v = Taste.view(c);
        assertFalse(v.skip(kapil));
        // shown on 13 visits: not tired yet; the 14th rests it
        for (int i = 0; i < 13; i++) Taste.shown(c, Collections.singleton(kapil));
        assertFalse(Taste.view(c).tired(kapil));
        Taste.shown(c, Collections.singleton(kapil));
        assertTrue(Taste.view(c).tired(kapil));
        // opening it makes it yours and lifts the tiredness
        Taste.opened(c, kapil);
        v = Taste.view(c);
        assertFalse(v.tired(kapil));
        assertTrue(v.yours(kapil));
        assertTrue(Taste.matches("The Great Indian Kapil Show: Season 3", v.openedTitles()));
        assertFalse(Taste.matches("Squid Game", v.openedTitles()));
        // turned down: skipped until forgiven
        int before = Taste.changes;
        Taste.decline(c, Continue.key("Squid Game"));
        assertTrue(Taste.changes > before);
        assertTrue(Taste.view(c).skip(Continue.key("Squid Game")));
        assertEquals(1, Taste.declinedCount(c));
        Taste.forgive(c);
        assertFalse(Taste.view(c).skip(Continue.key("Squid Game")));
        assertEquals(0, Taste.declinedCount(c));
        // apps are kept apart from titles
        Taste.opened(c, Taste.app("com.netflix.ninja"));
        assertFalse(Taste.view(c).openedTitles().contains("app:com.netflix.ninja"));
    }

    /** Issue #25: an error from before an update stays in the report, but isn't this version's problem. */
    @Test
    public void troubleFromAnEarlierVersionIsHistory() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Trouble.clear(c);
        // Android didn't say which version this is the first time (a TV busy starting): asked again
        java.lang.reflect.Field installed = Trouble.class.getDeclaredField("installed");
        installed.setAccessible(true);
        installed.set(null, "?");
        java.lang.reflect.Method write = Trouble.class.getDeclaredMethod("write", String.class, String.class, String.class, String.class);
        write.setAccessible(true);
        write.invoke(null, "CAUGHT", "in opening Fire TV profiles", "java.lang.SecurityException: no", "7.8");
        assertEquals("an old version's error isn't counted: " + Trouble.report(c), 0, Trouble.count(c));
        String told = Trouble.report(c);
        assertTrue(told, told.contains("Nothing has gone wrong lately") && told.contains("before the update, in Aura 7.8"));
        // the same error again, in this version, is
        Trouble.caught("opening Fire TV profiles", new SecurityException("no"));
        assertEquals(1, Trouble.count(c));
        assertTrue(Trouble.items(c).get(0).problem);
        Trouble.clear(c);
    }

    @Test
    public void troubleKeepsAndLimits() {
        Context c = RuntimeEnvironment.getApplication();
        Trouble.clear(c);
        assertEquals(0, Trouble.count(c));
        // the same error from the same place within the hour: kept once
        for (int i = 0; i < 2; i++) Trouble.caught("test", new IllegalStateException("one"));
        assertEquals(1, Trouble.count(c));
        // what was only noted isn't a problem: kept for the report, told once with how often, not counted
        Trouble.note("INSTALLER", "status 3 (cancelled)");
        Trouble.note("INSTALLER", "status 0 (installed): INSTALL_SUCCEEDED for some.app");
        for (int i = 0; i < 3; i++) Trouble.note("FOCUS", "home was on screen without the remote; it answered again once asked");
        assertEquals(1, Trouble.count(c));
        java.util.List<Trouble.Item> items = Trouble.items(c);
        assertEquals(4, items.size());
        assertTrue("the problem first", items.get(0).problem && items.get(0).kind.equals("CAUGHT") && items.get(0).where.equals("in test"));
        assertEquals("An error: test", Trouble.title(c, items.get(0)));
        assertTrue(items.get(0).first().contains("IllegalStateException: one"));
        assertFalse(items.get(1).problem);
        assertEquals("the newest note first, its three as one", 3, items.get(1).times);
        assertTrue(items.get(1).seen().startsWith("3× · "));
        String told = Trouble.report(c);
        assertTrue(told, told.contains("1 problem, newest first:") && told.contains("Also noted (not problems):") && told.contains("(3 times, this the last)"));
        assertTrue(told.indexOf("CAUGHT") < told.indexOf("Also noted"));
        // an install that failed is one
        Trouble.note("INSTALLER", "status 6 (no space)");
        assertEquals(2, Trouble.count(c));
        for (int i = 0; i < 40; i++) Trouble.note("N", "note " + i);
        assertEquals(30, Trouble.count(c));
        String r = Trouble.report(c);
        assertTrue(r.contains("Aura problem report"));
        assertTrue(r.contains("note 39"));
        assertFalse(r.contains("note 9\n"));
        Trouble.started(c, 2100, 800, 650, 42, 1200);
        assertTrue(Trouble.report(c).contains("home in 2100 ms"));
        Trouble.clear(c);
        assertEquals(0, Trouble.count(c));
    }

    @Test
    public void updaterVersions() {
        assertTrue(Updater.newer("7.6.1", "7.6"));
        assertTrue(Updater.newer("7.10", "7.9"));
        assertFalse(Updater.newer("7.6", "7.6.1"));
        assertFalse(Updater.newer("7.6.1", "7.6.1"));
    }

    @Test
    public void hevcFallbackAndProfileCache() {
        Context c = RuntimeEnvironment.getApplication();
        Aerials.Video v = Aerials.all(c).get(0);
        Aerials.disableHevc();
        assertFalse("once a 2K HEVC stream fails on a budget decoder, H.264 is used", v.usesHevc());
        assertEquals(v.url, v.stream());
        int before = Profiles.all(c).size();
        Profiles.Profile added = Profiles.add(c, "Test Room");
        assertEquals(before + 1, Profiles.all(c).size());
        Profiles.remove(c, added.id);
        assertEquals(before, Profiles.all(c).size());
    }

    @Test
    public void systemNoiseFilteredAndSleepCancelledOnManualScreenOff() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        assertTrue(Habits.isSystemNoise("com.amazon.venezia"));
        assertTrue(Habits.isSystemNoise("com.amazon.vizzini"));
        assertTrue(Habits.isSystemNoise("com.google.android.apps.tv.launcherx"));
        assertTrue(Habits.isSystemNoise("com.realtek.keyintercept"));
        assertFalse(Habits.isSystemNoise("com.netflix.ninja"));

        Habits.opened(c, "com.amazon.venezia");
        assertFalse("Fire OS background noise is excluded from recent apps",
                Habits.recentList(c, Collections.singleton("com.amazon.venezia"), 10).containsKey("com.amazon.venezia"));

        Power.setSleep(c, 30);
        assertTrue(Power.sleepLeftMs(c) >= 29 * 60_000L);
        Power.onScreenOff(c);
        assertEquals("manual screen-off cancels pending sleep timer", 0L, Power.sleepLeftMs(c));

        try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            int openPort = ss.getLocalPort();
            assertEquals(openPort, Adb.probeLocalPort(200, 1, openPort));
        }
        assertEquals(-1, Adb.probeLocalPort(80, 1));
    }
}

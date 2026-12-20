package app.aura.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.widget.TextView;

import org.junit.Assert;
import org.junit.Before;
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
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.robolectric.Shadows.shadowOf;

/**
 * Panels over home: Who's watching closes with Home and makes way for whatever opens next, and
 * home never drifts into photo mode beneath it; Control Center over an app goes back to the app
 * whichever key puts it away; the TV's inputs are read off the main thread; "Couldn't open" in the
 * TV's language; the saved app list arrives with each app's kind known.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class HomeOverlayFixesTest {
    private Context c;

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

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    private static void key(HomeActivity a, int code) {
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Before
    public void setUp() throws Exception {
        HomeTestSupport.freeNotes();
        c = RuntimeEnvironment.getApplication();
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putString("set_light", "on").commit();
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    /** Home up with the remote's focus, and the real list of apps in: nothing replaces what a test puts on home. */
    private ActivityController<HomeActivity> start() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        // with frames paused, the window attaches on the first frame: focus can only be given after it
        run(50);
        ac.windowFocusChanged(true);
        HomeActivity a = ac.get();
        for (int i = 0; i < 300 && !(Boolean) field(a, "appsRead"); i++) {
            run(50);
            Thread.sleep(20);
        }
        Assert.assertTrue("the real list of apps was read", (Boolean) field(a, "appsRead"));
        run(1_000);
        return ac;
    }

    @Test
    public void coldPathSkipsHiddenPanelsAndFirstMenuKeepsLayerOrder() throws Exception {
        ActivityController<HomeActivity> ac = start();
        try {
            HomeActivity a = ac.get();
            SettingsPanel settings = field(a, "settings");
            Find search = field(a, "findPanel");
            Ask ask = field(a, "ask");
            Assert.assertNull(field(a, "cc"));
            Assert.assertEquals(0, settings.panel.getChildCount());
            Assert.assertEquals(0, search.getChildCount());
            Assert.assertEquals(0, ask.getChildCount());
            key(a, KeyEvent.KEYCODE_MENU);
            run(400);
            ControlCenter board = field(a, "cc");
            Assert.assertNotNull(board);
            Assert.assertTrue(board.panel.isShown());
            android.view.ViewGroup root = field(a, "root");
            Assert.assertEquals(root.indexOfChild(settings.panel) - 1, root.indexOfChild(board.panel));
            Assert.assertSame(board, a.controlCenter());
            Assert.assertEquals(0, settings.panel.getChildCount());
        } finally {
            HomeTestSupport.destroyQuietly(ac);
        }
    }

    private static void awaitHistory() throws Exception {
        java.util.concurrent.Future<?> barrier = Habits.NOTES.submit(() -> {});
        // Android's preferences can post work to the main looper. Don't block it in a test.
        for (int i = 0; i < 500 && !barrier.isDone(); i++) {
            run(16);
            Thread.sleep(10);
        }
        Assert.assertTrue("history worker drained", barrier.isDone());
        barrier.get();
    }

    @Test
    public void pendingRecentReadJoinsAndCannotRepopulateAfterTrim() throws Exception {
        ActivityController<HomeActivity> ac = start();
        java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
        try {
            HomeActivity a = ac.get();
            ExecutorService reader = field(a, "recentWorker");
            reader.execute(() -> {
                try { gate.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            call(a, "cancelRecents", new Class<?>[0]);
            set(a, "recentCache", null);
            call(a, "warmRecents", new Class<?>[]{boolean.class}, false);
            int generation = field(a, "recentGeneration");
            call(a, "warmRecents", new Class<?>[]{boolean.class}, false);
            Assert.assertEquals(generation, (int) field(a, "recentGeneration"));
            a.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
            gate.countDown();
            awaitHistory();
            reader.submit(() -> {}).get(10, TimeUnit.SECONDS);
            run(50);
            Assert.assertNull(field(a, "recentCache"));
            Assert.assertFalse((boolean) field(a, "warming"));
        } finally {
            gate.countDown();
            HomeTestSupport.destroyQuietly(ac);
        }
    }

    @Test
    public void filteredReadPreservesOtherHistoryAndQueuedCloseWins() throws Exception {
        String first = "com.example.movie", second = "com.example.music";
        c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE).edit().clear().commit();
        Habits.noteOpened(c, first);
        Habits.noteOpened(c, second);
        awaitHistory();
        Assert.assertTrue(Habits.recentList(c, java.util.Collections.singleton(first), 8).containsKey(first));
        Assert.assertTrue(Habits.lastOpened(c).containsKey(second));
        Habits.noteOpened(c, first);
        Habits.noteClosed(c, first, second);
        awaitHistory();
        Assert.assertTrue(Habits.lastOpened(c).isEmpty());
        Habits.noteOpened(c, first);
        awaitHistory();
        Assert.assertTrue(Habits.recentList(c, java.util.Collections.singleton(first), 8).containsKey(first));
    }

    @Test
    public void savedIndexMustMatchEveryLaunchTargetBeforeReusingArtwork() {
        AppRepo.App a = new AppRepo.App();
        a.pkg = "tv.example";
        a.src = "/data/app/old/base.apk";
        a.cls = "tv.example.Player";
        a.category = Intent.CATEGORY_LEANBACK_LAUNCHER;
        a.label = "Films";
        android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
        ri.nonLocalizedLabel = a.label;
        ri.activityInfo = new android.content.pm.ActivityInfo();
        ri.activityInfo.name = a.cls;
        ri.activityInfo.applicationInfo = new android.content.pm.ApplicationInfo();
        ri.activityInfo.applicationInfo.sourceDir = a.src;
        Map<String, android.content.pm.ResolveInfo> results = java.util.Collections.singletonMap(a.pkg, ri);
        Map<String, String> categories = java.util.Collections.singletonMap(a.pkg, a.category);
        List<AppRepo.App> saved = java.util.Collections.singletonList(a);
        android.content.pm.PackageManager pm = c.getPackageManager();
        Assert.assertTrue(AppRepo.matchesSaved(pm, results, categories, saved, false));
        Assert.assertTrue("full quality can be reduced", AppRepo.matchesSaved(pm, results, categories, saved, true));
        a.light = true;
        Assert.assertFalse("never stretch a light banner", AppRepo.matchesSaved(pm, results, categories, saved, false));
        a.light = false;
        Assert.assertFalse(AppRepo.matchesSaved(pm, results, java.util.Collections.singletonMap(
                a.pkg, Intent.CATEGORY_LAUNCHER), saved, false));
        ri.nonLocalizedLabel = "Renamed";
        Assert.assertFalse(AppRepo.matchesSaved(pm, results, categories, saved, false));
        ri.nonLocalizedLabel = a.label;
        ri.activityInfo.applicationInfo.sourceDir = "/data/app/replaced/base.apk";
        Assert.assertFalse(AppRepo.matchesSaved(pm, results, categories, saved, false));
    }

    @Test
    public void returningViewerSeesTheGridOnItsFirstFrame() throws Exception {
        ActivityController<HomeActivity> ac = start();
        try {
            HomeActivity a = ac.get();
            AppRepo.App item = new AppRepo.App();
            item.pkg = "com.example.player";
            item.label = "Player";
            item.icon = new ColorDrawable(0xFF446688);
            set(a, "apps", new ArrayList<>(java.util.Collections.singletonList(item)));
            call(a, "populate", new Class<?>[0]);
            Assert.assertFalse(((List<?>) field(a, "cells")).isEmpty());
            Splash cover = new Splash(a);
            cover.quick = true;
            android.view.ViewGroup root = field(a, "root");
            root.addView(cover);
            set(a, "splash", cover);
            set(a, "revealQueued", false);
            set(a, "introPending", true);
            call(a, "hideForIntro", new Class<?>[0]);
            call(a, "progressSplash", new Class<?>[0]);
            Assert.assertEquals(android.view.View.INVISIBLE, cover.getVisibility());
            Assert.assertFalse((boolean) field(a, "introPending"));
            Assert.assertSame("completion still waits for layout", cover, field(a, "splash"));
            run(300);
            Assert.assertNull(field(a, "splash"));
        } finally {
            HomeTestSupport.destroyQuietly(ac);
        }
    }

    @Test
    public void wallpaperCallbackCannotUndoReloadOrTrim() throws Exception {
        Backdrop b = new Backdrop(c);
        try {
            List<?> original = new ArrayList<>((List<?>) field(b, "walls"));
            ExecutorService loader = field(b, "io");
            call(b, "load", new Class<?>[]{int.class, boolean.class}, 0, true);
            loader.submit(() -> {}).get(10, TimeUnit.SECONDS);
            // The old list was read, but its UI callback has not run yet.
            b.reload();
            b.trim(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
            run(32);
            Assert.assertEquals(original, field(b, "walls"));
            Assert.assertEquals(-1L, (long) field(b, "wallStamp"));
            Assert.assertFalse((boolean) field(b, "loading"));
        } finally {
            b.release();
        }
    }

    @Test
    public void whosWatchingKeepsHomeAwakeAndHomeClosesIt() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        ProfilePicker who = field(a, "who");
        call(a, "openWho", new Class<?>[]{});
        run(500);
        Assert.assertTrue(who.isOpen());
        Assert.assertTrue("Who's watching counts as a panel over home", (Boolean) call(a, "overlayOpen", new Class<?>[]{}));
        // a press over it, then the remote left alone past the photograph's 45 s
        key(a, KeyEvent.KEYCODE_DPAD_RIGHT);
        run(46_000);
        Assert.assertFalse("no photo mode beneath it: the next press would only wake the photograph", (Boolean) field(a, "photo"));
        Assert.assertTrue(who.isOpen());
        // Home means home
        a.onNewIntent(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME));
        run(500);
        Assert.assertFalse("Home closes it", who.isOpen());
        ac.pause().stop().destroy();
    }

    @Test
    public void recentsClosesWhosWatchingFirst() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        ProfilePicker who = field(a, "who");
        call(a, "openWho", new Class<?>[]{});
        run(500);
        Assert.assertTrue(who.isOpen());
        // an app, and the recent apps already read: the switcher opens at once
        AppRepo.App x = new AppRepo.App();
        x.pkg = "com.example.player";
        x.label = "Player";
        x.icon = new ColorDrawable(0xFF446688);
        x.color = 0xFF446688;
        List<AppRepo.App> apps = new ArrayList<>();
        apps.add(x);
        set(a, "apps", apps);
        LinkedHashMap<String, Long> recent = new LinkedHashMap<>();
        recent.put(x.pkg, System.currentTimeMillis());
        set(a, "recentCache", recent);
        // the remote's Recents key, as the Home button service sends it
        a.onNewIntent(new Intent(Intent.ACTION_MAIN).putExtra("aura_recents", ""));
        Switcher s = field(a, "switcher");
        Assert.assertTrue(s.isOpen());
        Assert.assertFalse("the switcher doesn't open beneath it: it closes first", who.isOpen());
        run(800);
        ac.pause().stop().destroy();
    }

    @Test
    public void oneHeldUpRemovesOnlyOneRecentEvenAfterTheAnimationEnds() throws Exception {
        ActivityController<HomeActivity> ac = start();
        try {
            HomeActivity a = ac.get();
            List<AppRepo.App> apps = new ArrayList<>();
            LinkedHashMap<String, Long> recent = new LinkedHashMap<>();
            for (int i = 0; i < 3; i++) {
                AppRepo.App app = new AppRepo.App();
                app.pkg = "com.example.recent" + i;
                app.label = "Player " + i;
                app.icon = new ColorDrawable(0xff446688);
                apps.add(app);
                recent.put(app.pkg, System.currentTimeMillis() - i * 1000L);
            }
            set(a, "apps", apps);
            call(a, "showSwitcher", new Class<?>[]{Map.class}, recent);
            run(500);
            Switcher s = field(a, "switcher");
            List<AppRepo.App> deck = field(s, "apps");
            Assert.assertEquals(3, deck.size());
            KeyEvent up = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP);
            a.dispatchKeyEvent(up);
            run(400);
            Assert.assertEquals(2, deck.size());
            a.dispatchKeyEvent(KeyEvent.changeTimeRepeat(up, up.getEventTime() + 400, 3));
            run(400);
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));
            Assert.assertEquals(2, deck.size());
            Assert.assertSame(apps.get(1), deck.get(0));
            key(a, KeyEvent.KEYCODE_BACK);
            run(400);
            Assert.assertFalse(s.isOpen());
        } finally {
            HomeTestSupport.destroyQuietly(ac);
        }
    }

    @Test
    public void theProfileButtonClosesWhatIsOpenFirst() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        ProfilePicker who = field(a, "who");
        Find find = field(a, "findPanel");
        SettingsPanel settings = field(a, "settings");

        // finding an app, then the profile button as the Home button service sends it
        call(a, "openFind", new Class<?>[]{String.class}, "");
        run(500);
        Assert.assertTrue(find.isOpen());
        a.onNewIntent(new Intent(Intent.ACTION_MAIN).putExtra("aura_profiles", ""));
        run(500);
        Assert.assertTrue(who.isOpen());
        Assert.assertFalse("Find doesn't stay open beneath it, taking the keys", find.isOpen());
        key(a, KeyEvent.KEYCODE_BACK);
        run(500);
        Assert.assertFalse("Back closes it", who.isOpen());
        Assert.assertFalse(find.isOpen());

        // Settings open, and the remote's own profile key reaching home
        call(a, "openSettings", new Class<?>[]{});
        run(500);
        Assert.assertTrue(settings.isOpen());
        key(a, HomeKeys.KEYCODE_PROFILE_SWITCH);
        run(500);
        Assert.assertTrue(who.isOpen());
        Assert.assertFalse("Settings closes beneath it", settings.isOpen());

        // typing from the phone opens Find: Who's watching makes way
        SettingsPanel.Host host = field(settings, "host");
        Assert.assertTrue(host.type("n"));
        run(500);
        Assert.assertTrue(find.isOpen());
        Assert.assertFalse(who.isOpen());
        ac.pause().stop().destroy();
    }

    @Test
    public void controlCenterOverAnAppGoesBackToItWithMenu() throws Exception {
        ShadowPackageManager pm = shadowOf(c.getPackageManager());
        ComponentName cn = new ComponentName("com.example.player", "com.example.player.Main");
        pm.addActivityIfNotPresent(cn);
        IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
        f.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        f.addCategory(Intent.CATEGORY_LAUNCHER);
        pm.addIntentFilterForActivity(cn, f);
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        // Home held inside the app: Control Center over it
        a.onNewIntent(new Intent(Intent.ACTION_MAIN).putExtra("aura_cc", "com.example.player"));
        run(500);
        Assert.assertTrue((Boolean) field(a, "ccOpen"));
        Assert.assertEquals("com.example.player", field(a, "ccOver"));
        while (shadowOf(a).getNextStartedActivity() != null) {
            // whatever home started before this
        }
        key(a, KeyEvent.KEYCODE_MENU);
        run(400);
        ControlCenter cc = field(a, "cc");
        Assert.assertTrue("Menu expands Quick controls over the player", ((android.view.View) field(cc, "board")).isShown());
        Assert.assertNull("the shortcut keeps the current activity", shadowOf(a).getNextStartedActivity());
        Assert.assertEquals("com.example.player", field(a, "ccOver"));
        key(a, KeyEvent.KEYCODE_MENU);
        Intent back = shadowOf(a).getNextStartedActivity();
        Assert.assertNotNull("Menu on the board returns to the player", back);
        Assert.assertEquals("com.example.player", back.getComponent().getPackageName());
        run(600);
        Assert.assertFalse((Boolean) field(a, "ccOpen"));
        ac.pause().stop().destroy();
    }

    private static AppRepo.App app(String pkg, String label) {
        AppRepo.App a = new AppRepo.App();
        a.pkg = pkg;
        a.label = label;
        a.icon = new ColorDrawable(0xFF446688);
        a.launch = new android.content.Intent(android.content.Intent.ACTION_MAIN).setPackage(pkg);
        return a;
    }

    /** An app installed or removed while home is on show: the grid follows once the remote rests, without a Home press. */
    @Test
    public void theGridFollowsAppsOnceTheRemoteRests() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        set(a, "apps", new ArrayList<>(java.util.Arrays.asList(app("one.tv", "One"), app("two.tv", "Two"))));
        call(a, "populate", new Class<?>[0]);
        run(600);
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        set(a, "introPending", false);
        set(a, "splash", null);
        int before = ((List<?>) field(a, "cells")).size();
        set(a, "apps", new ArrayList<>(java.util.Collections.singletonList(app("one.tv", "One"))));
        set(a, "gridChanges", true);
        HomeActivity.lastKeyAt = android.os.SystemClock.uptimeMillis();
        Runnable settle = field(a, "settleGrid");
        settle.run();
        Assert.assertEquals("a press just now: nothing moves", before, ((List<?>) field(a, "cells")).size());
        run(5_000);
        Assert.assertEquals(before - 1, ((List<?>) field(a, "cells")).size());
        Assert.assertFalse((Boolean) field(a, "gridChanges"));
        ac.pause().stop().destroy();
    }

    /** The episode you're on and the new one are two cards: each says what its own OK does. */
    @Test
    public void aNewEpisodeKeepsItsOwnCardAndHiddenShowsStayAway() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        set(a, "apps", new ArrayList<>(java.util.Collections.singletonList(app("stream.tv", "Stream"))));
        call(a, "populate", new Class<?>[0]);
        Continue.Item mine = new Continue.Item();
        mine.title = "Dark";
        mine.pkg = "stream.tv";
        mine.sub = "S1 E6";
        mine.progress = .4f;
        mine.intent = new android.content.Intent("resume.six");
        Class<?> type = Class.forName("app.aura.home.HomeActivity$Extras");
        java.lang.reflect.Constructor<?> make = type.getDeclaredConstructor();
        make.setAccessible(true);
        Object extras = make.newInstance();
        ((List<Object>) field(extras, "shows")).add(new Fresh.Show(new org.json.JSONObject()
                .put("name", "Dark").put("pkg", "stream.tv").put("episode", "S1 E7")));
        ((List<Object>) field(extras, "art")).add(null);
        Method apply = null;
        for (Method m : HomeActivity.class.getDeclaredMethods()) if (m.getName().equals("applyStack")) apply = m;
        apply.setAccessible(true);
        for (int round = 0; round < 2; round++) {
            apply.invoke(a, new ArrayList<>(java.util.Collections.singletonList(mine)), null, new java.util.HashMap<String, Float>(),
                    null, null, System.currentTimeMillis(), extras, new java.util.HashSet<String>(), Taste.view(a), new ArrayList<String[]>(), 1L << 40);
            int resume = 0, fresh = 0;
            for (SmartStack.Slide s : (List<SmartStack.Slide>) field(field(a, "stack"), "slides")) {
                if (!"Dark".equals(s.title)) continue;
                if ("S1 E7".equals(s.sub)) {
                    fresh++;
                    Assert.assertEquals("it only opens the app", "stream.tv", s.intent.getPackage());
                } else {
                    resume++;
                    Assert.assertEquals("S1 E6", s.sub);
                    Assert.assertEquals("resume.six", s.intent.getAction());
                }
            }
            Assert.assertEquals(round == 0 ? 1 : 0, resume);
            Assert.assertEquals(round == 0 ? 1 : 0, fresh);
            Shows.change(a, Shows.FINISH, new Shows.Entry("Dark", "stream.tv"), true);
        }
        Shows.change(a, Shows.FINISH, new Shows.Entry("Dark", "stream.tv"), false);
        ac.pause().stop().destroy();
    }

    @Test
    public void anEpisodeHeardWhilePlayingIsNotListedTwice() {
        Continue.Item listed = new Continue.Item(), heard = new Continue.Item();
        listed.title = "Roadies - Rebirth";
        listed.pkg = heard.pkg = "com.sonyliv";
        listed.sub = "S21  ·  E16  ·  12 min left";
        heard.title = "S21 E16 Power Tower";
        List<Continue.Item> list = java.util.Collections.singletonList(listed);
        Assert.assertTrue(Watched.alreadyListed(heard, list));
        heard.title = "S21 E17 Next One";
        Assert.assertFalse("another episode", Watched.alreadyListed(heard, list));
        heard.title = "Power Tower";
        Assert.assertFalse(Watched.alreadyListed(heard, list));
        heard.title = "S21 E16 Power Tower";
        heard.pkg = "other.app";
        Assert.assertFalse("another app's", Watched.alreadyListed(heard, list));
    }

    @Test
    public void onlyATextFieldBringsTheKeyboardIn() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        int apart = android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        Assert.assertNotEquals("the remote's presses skip the keyboard app", 0, a.getWindow().getAttributes().flags & apart);
        android.widget.FrameLayout root = field(a, "root");
        android.widget.EditText text = new android.widget.EditText(a);
        TextView plain = new TextView(a);
        for (android.view.View v : new android.view.View[]{text, plain}) {
            v.setFocusable(true);
            v.setFocusableInTouchMode(true);
            root.addView(v, 200, 60);
        }
        run(100);
        Assert.assertTrue(text.requestFocus());
        Assert.assertEquals(0, a.getWindow().getAttributes().flags & apart);
        Assert.assertTrue(plain.requestFocus());
        Assert.assertNotEquals(0, a.getWindow().getAttributes().flags & apart);
        ac.pause().stop().destroy();
    }

    @Test
    public void hdmiDoesNotStealTheCurrentAction() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        AppRepo.App item = new AppRepo.App();
        item.pkg = "com.example.player";
        item.label = "Player";
        item.icon = new ColorDrawable(0xFF446688);
        set(a, "apps", new ArrayList<>(java.util.Collections.singletonList(item)));
        call(a, "populate", new Class<?>[0]);
        run(600);
        call(a, "focusGrid", new Class<?>[]{int.class}, 0);
        set(a, "introPending", false);
        set(a, "splash", null);
        List<Cell> grid = field(a, "cells");
        Cell before = grid.get(0);
        call(a, "applyLive", new Class<?>[]{List.class, boolean.class},
                java.util.Collections.singletonList(new String[]{"hdmi2", "Console", "1"}), true);
        Assert.assertSame(before, grid.get(0));
        Assert.assertTrue((Boolean) field(a, "gridChanges"));
        Assert.assertEquals("", HomeShortcut.id(a));
        HomeShortcut.set(a, "missing.app", "Films");
        Assert.assertNull(HomeShortcut.resolve(a, "missing.app").intent);
        HomeShortcut.set(a, "", "");
        ac.pause().stop().destroy();
    }

    @Test
    public void inputsAreReadOffTheMainThreadAndALateAnswerIsDropped() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        ExecutorService worker = field(a, "worker");
        List<String[]> live = field(a, "live");
        // a source on show that the input service no longer reports
        live.add(new String[]{"hdmi1", "HDMI 1"});
        call(a, "refreshLive", new Class<?>[]{boolean.class}, false);
        Assert.assertEquals("nothing read or changed on the main thread", 1, live.size());
        // the inputs read again in place (a setting changed them) before that answer arrives: it's dropped
        set(a, "liveGen", (Integer) field(a, "liveGen") + 1);
        worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
        run(100);
        Assert.assertEquals(1, live.size());
        // otherwise the answer is applied on the main thread, and the source goes
        call(a, "refreshLive", new Class<?>[]{boolean.class}, false);
        worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
        run(100);
        Assert.assertEquals(0, live.size());
        ac.pause().stop().destroy();
    }

    @Test
    public void somethingWithNoNameThatWontOpenIsSaidInTheTvsLanguage() throws Exception {
        ActivityController<HomeActivity> ac = start();
        HomeActivity a = ac.get();
        // Control Center's and Settings' links (a settings page this TV doesn't have, say)
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true);
        try {
            a.open(new Intent("app.aura.test.NOWHERE"), a.getWindow().getDecorView());
        } finally {
            shadowOf(RuntimeEnvironment.getApplication()).checkActivities(false);
        }
        TextView hud = field(a, "hudText");
        Assert.assertEquals(a.getString(R.string.couldnt_open_that), hud.getText().toString());
        ac.pause().stop().destroy();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theSavedListKnowsWhatEachAppIsBeforeHomeLaysItOut() throws Exception {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.example.film";
        ai.category = ApplicationInfo.CATEGORY_VIDEO;
        PackageInfo pi = new PackageInfo();
        pi.packageName = ai.packageName;
        pi.applicationInfo = ai;
        shadowOf(c.getPackageManager()).installPackage(pi);
        AppRepo.App x = new AppRepo.App();
        x.pkg = ai.packageName;
        x.label = "Film";
        x.cls = x.pkg + ".Main";
        x.category = Intent.CATEGORY_LEANBACK_LAUNCHER;
        x.src = "/data/app/" + x.pkg + "-1/base.apk";
        x.color = 0xFF3366CC;
        x.icon = new ColorDrawable(0xFF22AA66);
        List<AppRepo.App> list = new ArrayList<>();
        list.add(x);
        AppRepo.save(c, list);
        Field k = Categories.class.getDeclaredField("kinds");
        k.setAccessible(true);
        Map<String, String> kinds = (Map<String, String>) k.get(null);
        synchronized (Categories.class) {
            kinds.remove(x.pkg);
        }
        // read back on its own thread at a start; the rows laid out from it (on the main thread)
        // then never ask Android what each app is
        Assert.assertNotNull(AppRepo.saved(c));
        synchronized (Categories.class) {
            Assert.assertEquals("video", kinds.get(x.pkg));
        }
    }
}

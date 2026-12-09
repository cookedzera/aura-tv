package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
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
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * End-to-end verification for all 8 iOS/tvOS roadmap features and the Aura Companion v1 local API:
 * 1. Universal Spotlight ("Find v2") with fuzzy subsequence matching & recents
 * 2. Dynamic wallpaper-adaptive glass tint
 * 3. Phone Drop Live Grid/Folder Organizer & Companion REST API v1
 * 4. Live floating Mini-Player pill in the status bar
 * 5. Multi-select Batch Organize in Home & All Apps
 * 6. Smart Control Center tiles (Wake-on-LAN, LAN-only webhooks, Game Mode) & QuickActionsSheet
 * 7. Bedtime & Kids profile auto-schedule with 5-minute warning & morning restore
 * 8. TV Accessibility & viewing-distance preset (Large text, High contrast, Reduce motion)
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RoadmapFeaturesTest {
    private Context c;
    private boolean prevLight, prevCalm;
    private final List<ActivityController<HomeActivity>> started = new ArrayList<>();

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static void setField(Object o, String name, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    private HomeActivity startHome() {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        started.add(ac);
        return ac.get();
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        prevLight = Ui.light;
        prevCalm = Backdrop.calm;
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Prefs.of(c).edit().clear().putString(Prefs.LAYOUT, "tvos").commit();
        Ui.ambientTint = 0;
        Ui.init(c);
        Ui.syncPrefs(c);
        Bedtime.listener = null;
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    @After
    public void tearDown() {
        for (ActivityController<HomeActivity> ac : started) {
            try {
                ac.pause().stop().destroy();
            } catch (Throwable ignored) {
            }
        }
        started.clear();
        Bedtime.listener = null;
        Ui.light = prevLight;
        Backdrop.calm = prevCalm;
        Ui.ambientTint = 0;
        Ui.textScale = 1f;
        Ui.highContrast = false;
        Ui.reduceMotion = false;
    }

    /** Feature #1: Spotlight v2 fuzzy subsequence scoring, recent query pills, and unified QuickItem/Continue/Watch matches. */
    @Test
    public void spotlightFuzzyMatchingRecentsAndUnifiedResults() throws Exception {
        Assert.assertEquals(0, Find.score("netflix", "net"));
        Assert.assertEquals(1, Find.score("amazon prime video", "pri"));
        Assert.assertEquals(2, Find.score("youtube kids", "yk"));
        Assert.assertEquals(3, Find.score("disney plus", "ney"));
        Assert.assertEquals("fuzzy subsequence matches ntfx -> netflix", 4, Find.score("netflix", "ntfx"));
        Assert.assertEquals("fuzzy subsequence matches hm1 -> hdmi 1", 4, Find.score("hdmi 1", "hm1"));
        Assert.assertEquals("short unrelated string rejected", -1, Find.score("settings", "zz"));

        Find.clearRecents(c);
        Assert.assertTrue(Find.recents(c).isEmpty());
        Find.recordRecent(c, "hdmi");
        Find.recordRecent(c, "netflix");
        Find.recordRecent(c, "hdmi");
        List<String> rec = Find.recents(c);
        Assert.assertEquals("most recent first without duplicates", Arrays.asList("hdmi", "netflix"), rec);

        AtomicBoolean quickRan = new AtomicBoolean();
        Find find = new Find(c, new Find.Host() {
            @Override public void dismiss() { }
            @Override public List<AppRepo.App> apps() { return Collections.emptyList(); }
            @Override public List<AppRepo.App> suggested() { return Collections.emptyList(); }
            @Override public Tiles.Painter art(AppRepo.App a) { return Tiles.launch(a); }
            @Override public boolean glass() { return false; }
            @Override public Backdrop backdrop() { return null; }
            @Override public void open(AppRepo.App a, View from) { }
            @Override public void everywhere(String text) { }
            @Override public List<Find.QuickItem> quickItems() {
                return Collections.singletonList(new Find.QuickItem(
                        R.drawable.ic_hdmi, "HDMI 1 · PS5", "Input", "gaming console hdmi", () -> quickRan.set(true)));
            }
        });
        find.open("");
        run(100);
        View recentRow = field(find, "recentRow");
        Assert.assertEquals("recents shown when query empty", View.VISIBLE, recentRow.getVisibility());

        find.type("ps5");
        run(100);
        View moreRow = field(find, "moreRow");
        Assert.assertEquals("Spotlight secondary results shown for HDMI match", View.VISIBLE, moreRow.getVisibility());
        Runnable firstAction = field(find, "firstAction");
        Assert.assertNotNull(firstAction);
        firstAction.run();
        Assert.assertTrue("clicking/GO on quick item runs action", quickRan.get());
        find.close();
        Find.clearRecents(c);
    }

    /** Feature #2: Dynamic wallpaper-adaptive glass tint populates Ui.ambientTint in HIGH mode and clears in Light mode / off. */
    @Test
    public void wallpaperAdaptiveTintRespectsHighLightAndToggle() throws Exception {
        Backdrop.calm = false;
        Ui.light = false;
        Prefs.set(c, Prefs.ADAPTIVE_TINT, true);
        Backdrop bg = new Backdrop(c);
        try {
            setField(bg, "accent", 0xFF3A86FF);
            // Attach a dummy current slide so syncAmbientTint knows a photo is present
            Class<?> slideCls = Class.forName("app.aura.home.Backdrop$Slide");
            java.lang.reflect.Constructor<?> ctor = slideCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            setField(bg, "current", ctor.newInstance());

            bg.syncAmbientTint();
            Assert.assertEquals("HIGH mode publishes wallpaper accent", 0xFF3A86FF, Ui.ambientTint);
            int tintedSmoke = Ui.glassSmoke(0.4f);
            int plainSmoke = Ui.withAlpha(Ui.SMOKE, Math.round(255 * 0.4f));
            Assert.assertNotEquals("glassSmoke blends accent tint in HIGH mode", plainSmoke, tintedSmoke);
            Assert.assertNotEquals("ringTop reflects subtle accent tint", Ui.RING_TOP, Ui.ringTop());

            // Light mode clears ambient tint immediately
            Backdrop.calm = true;
            Ui.light = true;
            bg.syncAmbientTint();
            Assert.assertEquals("Light mode clears ambientTint", 0, Ui.ambientTint);

            // Disabling pref also clears ambient tint in HIGH mode
            Backdrop.calm = false;
            Ui.light = false;
            Prefs.set(c, Prefs.ADAPTIVE_TINT, false);
            bg.syncAmbientTint();
            Assert.assertEquals("disabling ADAPTIVE_TINT clears ambientTint", 0, Ui.ambientTint);
        } finally {
            bg.release();
        }
    }

    /** Feature #6: Wake-on-LAN magic packet, LAN-only webhook enforcement, Game Mode snapshot/restore, and QuickActions CRUD. */
    @Test
    public void quickActionsWolWebhookAndGameModeSnapshot() {
        Assert.assertTrue(QuickActions.validMac("AA:BB:CC:DD:EE:FF"));
        Assert.assertTrue(QuickActions.validMac("aa-bb-cc-dd-ee-ff"));
        Assert.assertTrue(QuickActions.validMac("0123456789ab"));
        Assert.assertFalse(QuickActions.validMac("AA:BB-CC:DD:EE:FF"));
        Assert.assertFalse(QuickActions.validMac("not-a-mac"));

        byte[] pkt = QuickActions.buildMagicPacket("01:23:45:67:89:AB");
        Assert.assertEquals("WoL magic packet is 102 bytes", 102, pkt.length);
        for (int i = 0; i < 6; i++) Assert.assertEquals((byte) 0xFF, pkt[i]);
        for (int rep = 0; rep < 16; rep++) {
            int off = 6 + rep * 6;
            Assert.assertEquals((byte) 0x01, pkt[off]);
            Assert.assertEquals((byte) 0x23, pkt[off + 1]);
            Assert.assertEquals((byte) 0xAB, pkt[off + 5]);
        }

        // Security check: local webhook rejects public internet, loopback, and non-HTTP schemes
        Assert.assertFalse("public IP rejected", QuickActions.callLocalWebhook("http://8.8.8.8/hook", "POST"));
        Assert.assertFalse("loopback rejected", QuickActions.callLocalWebhook("http://127.0.0.1:8080/hook", "POST"));
        Assert.assertFalse("file scheme rejected", QuickActions.callLocalWebhook("file:///etc/hosts", "GET"));

        // CRUD persistence
        QuickActions.save(c, Collections.emptyList());
        QuickActions.Action pc = QuickActions.add(c, "Gaming PC", QuickActions.KIND_WOL, "AA:BB:CC:DD:EE:FF", "");
        Assert.assertNotNull(pc);
        Assert.assertNull("invalid MAC rejected", QuickActions.add(c, "Bad", QuickActions.KIND_WOL, "zzz", ""));
        Assert.assertEquals(1, QuickActions.all(c).size());
        Assert.assertEquals("Gaming PC", QuickActions.find(c, pc.id).name);

        // Game Mode snapshots and restores Light mode, parallax, flyovers, and scenes
        Perf.set(c, "off");
        Prefs.set(c, Prefs.PARALLAX, true);
        Prefs.set(c, Prefs.FLYOVERS, true);
        Prefs.set(c, Prefs.SCENES, true);
        Assert.assertFalse(QuickActions.gameModeOn(c));

        Assert.assertTrue(QuickActions.toggleGameMode(c));
        Assert.assertTrue(QuickActions.gameModeOn(c));
        Assert.assertEquals("on", Perf.mode(c));
        Assert.assertFalse(Prefs.on(c, Prefs.PARALLAX));
        Assert.assertFalse(Prefs.on(c, Prefs.FLYOVERS));
        Assert.assertFalse(Prefs.on(c, Prefs.SCENES));

        Assert.assertFalse(QuickActions.toggleGameMode(c));
        Assert.assertFalse(QuickActions.gameModeOn(c));
        Assert.assertEquals("off", Perf.mode(c));
        Assert.assertTrue(Prefs.on(c, Prefs.PARALLAX));
        Assert.assertTrue(Prefs.on(c, Prefs.FLYOVERS));
        Assert.assertTrue(Prefs.on(c, Prefs.SCENES));

        Assert.assertTrue(QuickActions.remove(c, pc.id));
        Assert.assertTrue(QuickActions.all(c).isEmpty());
    }

    /** Feature #7: Bedtime & Kids profile auto-schedule timing, 5-minute warning, Kids switch, and morning restore. */
    @Test
    public void bedtimeScheduleTimingKidsSwitchAndMorningRestore() throws Exception {
        Calendar now = Calendar.getInstance();
        now.set(2026, Calendar.MAY, 10, 20, 30, 0); // Sunday 20:30
        now.set(Calendar.MILLISECOND, 0);

        // Same day 21:00 on every day
        long sameDay = Bedtime.nextTriggerMs(now, 21, 0, 0x7F);
        Assert.assertEquals(30 * 60_000L, sameDay - now.getTimeInMillis());

        // Past time (20:00) rolls forward to next day
        long nextDay = Bedtime.nextTriggerMs(now, 20, 0, 0x7F);
        Assert.assertEquals((23 * 60 + 30) * 60_000L, nextDay - now.getTimeInMillis());

        // Empty days mask disables schedule
        Assert.assertEquals(-1L, Bedtime.nextTriggerMs(now, 21, 0, 0));

        // Create a Kids profile and configure auto-switch + wake
        Profiles.Profile kid = Profiles.add(c, "Kids");
        Profiles.setKids(c, kid.id, true);
        Profiles.use(c, Profiles.MAIN);

        Bedtime.Config cfg = new Bedtime.Config();
        cfg.enabled = true;
        cfg.hour = 21;
        cfg.minute = 15;
        cfg.action = Bedtime.ACT_KIDS;
        cfg.kidsProfileId = kid.id;
        cfg.daysMask = 0x7F;
        cfg.wakeEnabled = true;
        cfg.wakeHour = 7;
        cfg.wakeMinute = 30;
        Bedtime.save(c, cfg);

        JSONObject exported = Bedtime.toJson(c);
        Assert.assertTrue(exported.getBoolean("enabled"));
        Assert.assertEquals(21, exported.getInt("hour"));
        Assert.assertEquals(15, exported.getInt("minute"));
        Assert.assertEquals(Bedtime.ACT_KIDS, exported.getString("action"));

        AtomicBoolean warned = new AtomicBoolean();
        AtomicReference<String> switchedTo = new AtomicReference<>();
        Bedtime.listener = new Bedtime.Listener() {
            @Override public void onWarnFiveMinutes() { warned.set(true); }
            @Override public void onSwitchedProfile(String profileId) { switchedTo.set(profileId); }
        };

        Bedtime.onWarn5m(c);
        run(50);
        Assert.assertTrue("5-minute warning notifies listener", warned.get());

        Bedtime.onTrigger(c);
        run(50);
        Assert.assertEquals("bedtime switches active profile to Kids", kid.id, Profiles.current(c));
        Assert.assertEquals(kid.id, switchedTo.get());

        Bedtime.onWake(c);
        run(50);
        Assert.assertEquals("morning wake restores previous grown-up profile", Profiles.MAIN, Profiles.current(c));
        Assert.assertEquals(Profiles.MAIN, switchedTo.get());
    }

    private static Bedtime.Config kidsBedtime(String kidsId, boolean wake) {
        Bedtime.Config cfg = new Bedtime.Config();
        cfg.enabled = true;
        cfg.hour = 21;
        cfg.action = Bedtime.ACT_KIDS;
        cfg.kidsProfileId = kidsId;
        cfg.daysMask = 0x7F;
        cfg.wakeEnabled = wake;
        cfg.wakeHour = 7;
        return cfg;
    }

    /** Bedtime never hands the TV to a profile that stopped being a kids' profile. */
    @Test
    public void bedtimeSwitchesOnlyToAProfileThatIsStillForKids() {
        Profiles.Profile chosen = Profiles.add(c, "Kids");
        Profiles.setKids(c, chosen.id, true);
        Profiles.Profile other = Profiles.add(c, "Little one");
        Profiles.setKids(c, other.id, true);
        Profiles.Profile guest = Profiles.add(c, "Guest");
        Profiles.use(c, Profiles.MAIN);
        Bedtime.save(c, kidsBedtime(chosen.id, false));

        Profiles.add(c, "renamed later"); // unrelated change: the chosen one, still for kids, is used
        Bedtime.onTrigger(c);
        Assert.assertEquals("the chosen kids' profile", chosen.id, Profiles.current(c));

        // the chosen profile grew up: another kids' profile is used instead
        Profiles.use(c, Profiles.MAIN);
        Profiles.setKids(c, chosen.id, false);
        Bedtime.onTrigger(c);
        Assert.assertEquals("another kids' profile, never the converted one", other.id, Profiles.current(c));

        // no kids' profile left: the profile in use stays
        Profiles.use(c, guest.id);
        Profiles.setKids(c, other.id, false);
        Bedtime.onTrigger(c);
        Assert.assertEquals("with no kids' profile left nothing switches", guest.id, Profiles.current(c));
    }

    /** Morning restore undoes bedtime's own switch, back to the grown-up it came from, and nothing else. */
    @Test
    public void morningRestoreUndoesOnlyBedtimesOwnSwitch() {
        Profiles.Profile kid = Profiles.add(c, "Kids");
        Profiles.setKids(c, kid.id, true);
        Profiles.Profile kid2 = Profiles.add(c, "Little one");
        Profiles.setKids(c, kid2.id, true);
        Profiles.Profile dad = Profiles.add(c, "Dad");
        Bedtime.save(c, kidsBedtime(kid.id, true));

        // a kids' profile picked by hand, no bedtime switch: the morning leaves it
        Profiles.use(c, kid.id);
        Bedtime.onWake(c);
        Assert.assertEquals("a hand-picked kids' profile stays", kid.id, Profiles.current(c));

        // bedtime from Dad: the morning goes back to Dad, not Main
        Profiles.use(c, dad.id);
        Bedtime.onTrigger(c);
        Assert.assertEquals(kid.id, Profiles.current(c));
        Bedtime.onWake(c);
        Assert.assertEquals("back to the grown-up bedtime came from", dad.id, Profiles.current(c));
        Bedtime.onWake(c); // used once: a second morning changes nothing
        Assert.assertEquals(dad.id, Profiles.current(c));

        // another kids' profile chosen during the night: the morning leaves it
        Bedtime.onTrigger(c);
        Profiles.use(c, kid2.id);
        Bedtime.onWake(c);
        Assert.assertEquals("a different kids' profile chosen since stays", kid2.id, Profiles.current(c));

        // the grown-up was removed overnight: Main
        Profiles.use(c, dad.id);
        Bedtime.onTrigger(c);
        Profiles.remove(c, dad.id);
        Profiles.use(c, kid.id);
        Bedtime.onWake(c);
        Assert.assertEquals("a removed grown-up falls back to Main", Profiles.MAIN, Profiles.current(c));

        // a night with morning restore off leaves its record; a later night with no switch spends it
        Bedtime.save(c, kidsBedtime(kid.id, false));
        Profiles.use(c, Profiles.MAIN);
        Bedtime.onTrigger(c);
        Bedtime.onWake(c); // restore off: nothing happens, the record stays
        Assert.assertEquals(kid.id, Profiles.current(c));
        Bedtime.onTrigger(c); // already on the kids' profile: no switch tonight
        Bedtime.save(c, kidsBedtime(kid.id, true));
        Bedtime.onWake(c);
        Assert.assertEquals("an old night's record never moves the TV", kid.id, Profiles.current(c));
    }

    /** Game Mode turned off in another profile gives each profile its own settings back. */
    @Test
    public void gameModeOffInAnotherProfileKeepsEachProfilesSettings() {
        Profiles.Profile guest = Profiles.add(c, "Guest");
        String[] keys = {Prefs.PARALLAX, Prefs.FLYOVERS, Prefs.SCENES};
        Profiles.use(c, guest.id);
        for (String k : keys) Prefs.set(c, k, false);
        Profiles.use(c, Profiles.MAIN);
        for (String k : keys) Prefs.set(c, k, true);

        QuickActions.setGameMode(c, true);
        Profiles.use(c, guest.id);
        QuickActions.setGameMode(c, false);

        for (String k : keys) Assert.assertFalse("Guest keeps its own " + k, Prefs.on(c, k));
        Profiles.use(c, Profiles.MAIN);
        for (String k : keys) Assert.assertTrue("Main gets its own " + k + " back", Prefs.on(c, k));

        // its profile removed while Game Mode was on: nothing is written for it, and the TV's mode ends
        Profiles.Profile gone = Profiles.add(c, "Gone");
        Profiles.use(c, gone.id);
        QuickActions.setGameMode(c, true);
        Profiles.use(c, Profiles.MAIN);
        Profiles.remove(c, gone.id);
        QuickActions.setGameMode(c, false);
        for (String k : keys) Assert.assertTrue("Main back as it was: " + k, Prefs.on(c, k));
        Assert.assertFalse(QuickActions.gameModeOn(c));
    }

    /** Feature #3: Aura Companion v1 REST API (/layout, /api/info, /api/layout, /api/actions, /api/schedule, /api/remote) + CSRF & Kids guards. */
    @Test
    public void companionApiRoutesCsrfAndKidsGuards() throws Exception {
        AtomicBoolean layoutChanged = new AtomicBoolean();
        AtomicBoolean actionsChanged = new AtomicBoolean();
        AtomicBoolean scheduleChanged = new AtomicBoolean();
        AtomicReference<String> remoteAct = new AtomicReference<>();

        Drop d = new Drop(c, new Drop.Quiet() {
            @Override public void onLayoutChanged() { layoutChanged.set(true); }
            @Override public void onActionsChanged() { actionsChanged.set(true); }
            @Override public void onScheduleChanged() { scheduleChanged.set(true); }
            @Override public boolean onRemoteAction(String action, JSONObject payload) {
                remoteAct.set(action);
                return true;
            }
        });
        String base = "/" + field(d, "token");

        int[] code = new int[1];
        String html = httpReq(d, "GET", base + "/layout", false, null, code);
        Assert.assertEquals(200, code[0]);
        Assert.assertTrue("serves layout.html companion UI", html.contains("Apply to TV"));

        String info = httpBody(httpReq(d, "GET", base + "/api/info", false, null, code));
        Assert.assertEquals(200, code[0]);
        JSONObject infoJson = new JSONObject(info);
        Assert.assertEquals(1, infoJson.getInt("apiVersion"));
        Assert.assertTrue(infoJson.getJSONArray("capabilities").toString().contains("wol"));

        // POST without X-Aura: 1 must be rejected with 403
        httpReq(d, "POST", base + "/api/actions", false, "{\"gameMode\":true}", code);
        Assert.assertEquals("CSRF guard rejects POST without X-Aura header", 403, code[0]);

        // POST /api/layout updates folders, order, and hidden apps
        String layoutPayload = "{\"order\":[\"folder:fav\",\"com.app.c\"],"
                + "\"folders\":[{\"id\":\"fav\",\"name\":\"Streaming\",\"apps\":[\"com.app.a\",\"com.app.b\"]}],"
                + "\"hidden\":[\"com.app.hidden\"],\"profile\":" + JSONObject.quote(Profiles.current(c)) + "}";
        String layResp = httpBody(httpReq(d, "POST", base + "/api/layout", true, layoutPayload, code));
        Assert.assertEquals(200, code[0]);
        Assert.assertTrue(new JSONObject(layResp).getBoolean("ok"));
        run(50);
        Assert.assertTrue("onLayoutChanged notified", layoutChanged.get());
        Map<String, Folders.Folder> folders = Folders.all(c);
        Assert.assertTrue(folders.containsKey("fav"));
        Assert.assertEquals("Streaming", folders.get("fav").name);
        Assert.assertEquals(Arrays.asList("com.app.a", "com.app.b"), folders.get("fav").apps);
        Assert.assertTrue(Prefs.hidden(c).contains("com.app.hidden"));

        // a page that never loaded (no profile) or loaded another profile's layout must not replace this one
        httpReq(d, "POST", base + "/api/layout", true, "{\"order\":[],\"folders\":[],\"hidden\":[]}", code);
        Assert.assertEquals("a write without the loaded profile is refused", 409, code[0]);
        httpReq(d, "POST", base + "/api/layout", true, "{\"order\":[],\"folders\":[],\"hidden\":[],\"profile\":\"someone-else\"}", code);
        Assert.assertEquals("a write for another profile is refused", 409, code[0]);
        Assert.assertTrue("the saved folders survive", Folders.all(c).containsKey("fav"));
        Assert.assertTrue("the hidden apps survive", Prefs.hidden(c).contains("com.app.hidden"));

        // POST /api/actions + POST /api/actions/run
        String actPayload = "{\"gameMode\":true,\"actions\":[{\"id\":\"pc1\",\"name\":\"NAS\",\"kind\":\"wol\",\"target\":\"11:22:33:44:55:66\",\"detail\":\"\"}]}";
        httpReq(d, "POST", base + "/api/actions", true, actPayload, code);
        Assert.assertEquals(200, code[0]);
        run(50);
        Assert.assertTrue(actionsChanged.get());
        Assert.assertTrue(QuickActions.gameModeOn(c));
        Assert.assertEquals(1, QuickActions.all(c).size());

        String runResp = httpBody(httpReq(d, "POST", base + "/api/actions/run", true, "{\"kind\":\"gamemode\",\"on\":false}", code));
        Assert.assertEquals(200, code[0]);
        Assert.assertFalse(new JSONObject(runResp).getBoolean("gameMode"));

        // POST /api/schedule
        httpReq(d, "POST", base + "/api/schedule", true, "{\"enabled\":true,\"hour\":22,\"minute\":0,\"action\":\"sleep\",\"daysMask\":127}", code);
        Assert.assertEquals(200, code[0]);
        run(50);
        Assert.assertTrue(scheduleChanged.get());
        Assert.assertTrue(Bedtime.load(c).enabled);

        // POST /api/remote
        String remResp = httpBody(httpReq(d, "POST", base + "/api/remote", true, "{\"action\":\"play_pause\"}", code));
        Assert.assertEquals(200, code[0]);
        Assert.assertTrue(new JSONObject(remResp).getBoolean("ok"));
        Assert.assertEquals("play_pause", remoteAct.get());

        // Kids profile guard blocks mutating layout/actions/schedule
        Profiles.Profile kid = Profiles.add(c, "Kids");
        Profiles.setKids(c, kid.id, true);
        Profiles.use(c, kid.id);
        httpReq(d, "POST", base + "/api/layout", true, "{\"hidden\":[]}", code);
        Assert.assertEquals("Kids profile cannot mutate layout via Companion API", 403, code[0]);
        Profiles.use(c, Profiles.MAIN);
    }

    /** Feature #5: Folders batch ops, Cell selection badge, BatchBar, and AllApps batch multi-select mode. */
    @Test
    public void batchOrganizeFoldersCellBadgeBatchBarAndAllApps() throws Exception {
        Folders.Folder created = Folders.createWith(c, "Watch Party", Arrays.asList("com.one", "com.two"));
        Assert.assertNotNull(created);
        Folders.addAll(c, created.id, Collections.singletonList("com.three"));
        Assert.assertEquals(Arrays.asList("com.one", "com.two", "com.three"), Folders.all(c).get(created.id).apps);

        Cell cell = new Cell(c, (cv, w, h) -> cv.drawColor(0xFF224466), 0xFF224466, "Demo", "com.one", 148, 84);
        Assert.assertFalse(cell.isSelectedBadge());
        cell.setSelectedBadge(true);
        Assert.assertTrue(cell.isSelectedBadge());
        cell.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY));
        cell.layout(0, 0, 300, 220);
        cell.draw(new Canvas(Bitmap.createBitmap(300, 220, Bitmap.Config.ARGB_8888)));

        HomeActivity a = startHome();
        run(500);
        AllApps allApps = field(a, "allApps");
        allApps.open(Collections.singletonList(new AllApps.Tab("all", "All", fakeApps("com.a", "com.b", "com.c"))));
        run(400);
        allApps.startBatch("com.a");
        run(300);
        Assert.assertTrue(allApps.isBatchMode());
        Assert.assertEquals(Collections.singletonList("com.a"), allApps.batchSelected());
        allApps.toggleBatch("com.b");
        Assert.assertEquals(Arrays.asList("com.a", "com.b"), allApps.batchSelected());
        allApps.toggleBatch("com.a");
        Assert.assertEquals(Collections.singletonList("com.b"), allApps.batchSelected());
        Assert.assertTrue("Back exits batch mode first before closing AllApps", allApps.back());
        Assert.assertFalse(allApps.isBatchMode());
        Assert.assertTrue("AllApps stays open after cancelling batch mode", allApps.isOpen());
        allApps.close();
    }

    /** Feature #8 & #4: Accessibility preset scaling/contrast/motion, Settings pages (a11y/actions/bedtime), and Mini-Player pill visibility. */
    @Test
    public void accessibilityPresetSettingsPagesAndMiniPlayerPill() throws Exception {
        Assert.assertFalse(Prefs.accessibilityPresetOn(c));
        Prefs.setAccessibilityPreset(c, true);
        Assert.assertTrue(Prefs.accessibilityPresetOn(c));
        Assert.assertEquals(1.2f, Ui.textScale, 0.001f);
        Assert.assertTrue(Ui.highContrast);
        Assert.assertTrue(Ui.reduceMotion);
        Assert.assertEquals("high contrast ring is pure white", 0xFFFFFFFF, Ui.ringTop());

        TextView scaledTv = Ui.text(c, 15f, Ui.medium, 0xFFFFFFFF);
        Assert.assertEquals(18f * c.getResources().getDisplayMetrics().scaledDensity, scaledTv.getTextSize(), 0.5f);

        Prefs.setAccessibilityPreset(c, false);
        Assert.assertFalse(Prefs.accessibilityPresetOn(c));
        Assert.assertEquals(1f, Ui.textScale, 0.001f);

        // HomeActivity: Settings subpages (a11y, actions, bedtime) open cleanly and Mini-Player pill starts hidden
        HomeActivity a = startHome();
        run(800);
        View miniPill = field(a, "miniPill");
        Assert.assertNotNull(miniPill);
        Assert.assertEquals("Mini-Player pill is hidden when nothing plays", View.GONE, miniPill.getVisibility());

        SettingsPanel settings = field(a, "settings");
        for (String pg : new String[]{"a11y", "actions", "bedtime"}) {
            settings.open(pg);
            run(200);
            Assert.assertTrue("Settings page " + pg + " opens", settings.isOpen());
            Assert.assertEquals(pg, field(settings, "page"));
            settings.close();
            run(200);
        }

        // ControlCenter QuickActionsSheet opens and closes cleanly
        ControlCenter cc = field(a, "cc");
        cc.open(false);
        run(300);
        cc.openQuickActions();
        run(300);
        QuickActionsSheet qas = field(cc, "actionsSheet");
        Assert.assertTrue("QuickActionsSheet opens from ControlCenter", qas.isOpen());
        Assert.assertTrue("Back closes QuickActionsSheet", cc.back());
        Assert.assertFalse(qas.isOpen());
        cc.close(false, null);
    }

    private static List<AppRepo.App> fakeApps(String... pkgs) {
        List<AppRepo.App> out = new ArrayList<>();
        for (String p : pkgs) {
            AppRepo.App app = new AppRepo.App();
            app.pkg = p;
            app.label = p;
            app.icon = new ColorDrawable(0xFF335577);
            app.color = 0xFF335577;
            out.add(app);
        }
        return out;
    }

    private static String httpReq(Drop d, String method, String path, boolean xAura, String body, int[] code) throws Exception {
        ServerSocket ss = new ServerSocket(0);
        Socket client = new Socket("127.0.0.1", ss.getLocalPort());
        Socket server = ss.accept();
        Method serve = Drop.class.getDeclaredMethod("serve", Socket.class);
        serve.setAccessible(true);
        Thread t = new Thread(() -> {
            try { serve.invoke(d, server); } catch (ReflectiveOperationException ignored) { }
        });
        t.start();
        byte[] payload = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
        StringBuilder req = new StringBuilder();
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: tv\r\n");
        if (xAura) req.append("X-Aura: 1\r\n");
        if (body != null) req.append("Content-Length: ").append(payload.length).append("\r\n");
        req.append("\r\n");
        client.getOutputStream().write(req.toString().getBytes(StandardCharsets.UTF_8));
        if (payload.length > 0) client.getOutputStream().write(payload);
        client.getOutputStream().flush();
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        final Thread reader = new Thread(() -> {
            try {
                InputStream in = client.getInputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            } catch (Exception ignored) {
            }
        });
        reader.start();
        for (int i = 0; i < 200 && (t.isAlive() || reader.isAlive()); i++) {
            ShadowLooper.idleMainLooper();
            Thread.sleep(10);
        }
        t.join(2000);
        reader.join(2000);
        client.close();
        ss.close();
        String all = b.toString("UTF-8");
        code[0] = Integer.parseInt(all.substring(9, 12));
        return all;
    }

    private static String httpBody(String rawHttp) {
        int sep = rawHttp.indexOf("\r\n\r\n");
        return sep >= 0 ? rawHttp.substring(sep + 4) : rawHttp;
    }
}

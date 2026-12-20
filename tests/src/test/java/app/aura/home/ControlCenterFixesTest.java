package app.aura.home;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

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
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBluetoothAdapter;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import static org.robolectric.Shadows.shadowOf;

/**
 * Control Center's sheets one at a time, the latest asked for winning (a sheet still on its way
 * never slides in over it, nor into a later opening); a sheet closing reads only the toggles again;
 * notifications that can't be read said so, and those past the three rows counted; the playing
 * app's icon looked up once, not per report.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
public class ControlCenterFixesTest {
    private Context c;
    private ActivityController<HomeActivity> ac;
    private HomeActivity a;
    private ControlCenter cc;

    @Test
    public void horizonOrdersRealDeadlinesAndHidesUnknownOnes() {
        Horizon h = new Horizon(c);
        long now = 1700000000000L;
        h.bind(now, 0, 0, false);
        Assert.assertEquals(View.GONE, h.getVisibility());
        h.bind(now, -1, 0, false);
        Assert.assertEquals("no decorative timeline without a deadline", View.GONE, h.getVisibility());
        Assert.assertFalse(h.getContentDescription().toString().contains(c.getString(R.string.horizon_end)));
        h.bind(now, now + 1200000, now + 600000, false);
        String line = h.getContentDescription().toString();
        Assert.assertTrue(line.indexOf(c.getString(R.string.horizon_sleep)) < line.indexOf(c.getString(R.string.horizon_end)));
        h.bind(now, now + 1200000, now + 1800000, false);
        line = h.getContentDescription().toString();
        Assert.assertTrue(line.indexOf(c.getString(R.string.horizon_end)) < line.indexOf(c.getString(R.string.horizon_sleep)));
        Assert.assertEquals(View.VISIBLE, h.getVisibility());
    }

    @Test
    public void undoIsInvalidatedByExternalChangesOrSwitchingOwners() {
        android.content.SharedPreferences prefs = Prefs.of(c);
        HomeArrangement.Undo undo = new HomeArrangement.Undo(prefs, "one", "dock");
        prefs.edit().putString("dock", "two,one").commit();
        Assert.assertTrue(undo.changed());
        Assert.assertTrue(undo.valid(prefs));
        Assert.assertFalse(undo.valid(Prefs.of(c, "different")));
        prefs.edit().putString("dock", "another").commit();
        Assert.assertFalse(undo.valid(prefs));
    }

    @Test
    public void networkApprovalRequiresExplicitSuccessAndDoesNotPromiseConnection() {
        android.content.pm.ApplicationInfo info = c.getApplicationInfo();
        int target = info.targetSdkVersion;
        try {
            info.targetSdkVersion = 28;
            Assert.assertFalse(WifiApproval.required(c));
            info.targetSdkVersion = 34;
            Assert.assertTrue(WifiApproval.required(c));
            Assert.assertNull(WifiApproval.destination(c));
        } finally {
            info.targetSdkVersion = target;
        }
        Intent reply = new Intent();
        int ok = android.app.Activity.RESULT_OK;
        Assert.assertFalse(WifiApproval.saved(ok, null));
        Assert.assertFalse(WifiApproval.saved(ok, reply));
        for (int code : new int[]{android.provider.Settings.ADD_WIFI_RESULT_SUCCESS,
                android.provider.Settings.ADD_WIFI_RESULT_ALREADY_EXISTS,
                android.provider.Settings.ADD_WIFI_RESULT_ADD_OR_UPDATE_FAILED}) {
            java.util.ArrayList<Integer> codes = new java.util.ArrayList<>();
            codes.add(code);
            reply.putIntegerArrayListExtra(android.provider.Settings.EXTRA_WIFI_NETWORK_RESULT_LIST, codes);
            Assert.assertEquals(code != android.provider.Settings.ADD_WIFI_RESULT_ADD_OR_UPDATE_FAILED,
                    WifiApproval.saved(ok, reply));
            Assert.assertFalse(WifiApproval.saved(android.app.Activity.RESULT_CANCELED, reply));
        }
    }

    @Test
    public void cancelledWifiPasswordIsClearedAndNotSavedInViewState() throws Exception {
        start();
        WifiSheet sheet = field(cc, "wifiSheet");
        call(sheet, "openPasswordPrompt", new Class<?>[]{String.class}, "Lab");
        android.widget.EditText pass = field(sheet, "password");
        Assert.assertFalse(pass.isSaveEnabled());
        pass.setText("dummy input");
        Assert.assertTrue(sheet.back());
        Assert.assertEquals(0, pass.length());
        pass.setText("dummy input");
        sheet.close();
        Assert.assertEquals(0, pass.length());
    }

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 50) ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }

    /** Control Center reads on its own threads: waits (up to three seconds) for what they bring. */
    private static void until(Callable<Boolean> done) throws Exception {
        for (int i = 0; i < 60 && !done.call(); i++) {
            Thread.sleep(50);
            run(50);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static void call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        m.invoke(o, args);
    }

    private static boolean inside(View v, View parent) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) if (p == parent) return true;
        return false;
    }

    private static void listener(MediaWatch w) throws Exception {
        Field f = MediaWatch.class.getDeclaredField("connected");
        f.setAccessible(true);
        f.set(null, w);
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        // other tests can leave a kids' profile, a connected listener or a box without Bluetooth behind in static state
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        listener(null);
        ShadowBluetoothAdapter.setIsBluetoothSupported(true);
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
    }

    @After
    public void tearDown() throws Exception {
        if (ac != null) ac.pause().stop().destroy();
        listener(null);
    }

    private void start() throws Exception {
        ac = Robolectric.buildActivity(HomeActivity.class).setup();
        a = ac.get();
        ac.windowFocusChanged(true);
        run(2500);
        cc = a.controlCenter();
    }

    private void openCc(boolean inputs) throws Exception {
        call(a, "openCc", new Class<?>[]{boolean.class}, inputs);
    }

    /** The short card, which only a screen over a film shows now. */
    private void openShort() throws Exception {
        openCc(false);
        cc.close(false, null);
        cc.open(false);
    }

    @Test
    public void homeOpensTheWholeControlCenterAndMenuShutsIt() throws Exception {
        start();
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));
        run(400);
        Assert.assertTrue(((View) field(cc, "board")).isShown());
        Assert.assertNull("no short card on the way", field(cc, "quick"));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));
        run(600);
        Assert.assertFalse(cc.panel.isShown());
    }

    @Test
    public void fourStopsStayInPlaceAndBackRestoresEachLevel() throws Exception {
        start();
        View home = field(a, "home");
        View before = a.getWindow().getCurrentFocus();
        openShort();
        HorizonPanel quick = field(cc, "quick");
        Assert.assertTrue("no timer or animation before focus", quick.timer.isFocused());
        Assert.assertEquals("Light mode paints focus in its very first frame", 1f, quick.timer.highlight, 0f);
        Assert.assertFalse(((View) field(cc, "board")).isShown());
        run(300);
        Assert.assertTrue("the side panel leaves most of the image visible", quick.getWidth() < cc.panel.getWidth() / 2);
        Assert.assertEquals(View.VISIBLE, home.getVisibility());
        int y = quick.device.getTop();
        boolean wasInputs = quick.showsInputs();
        // the three buttons side by side, above the two that slide
        cc.handleKey(KeyEvent.KEYCODE_DPAD_UP, quick.timer);
        Assert.assertTrue(quick.off.isFocused());
        cc.handleKey(KeyEvent.KEYCODE_DPAD_LEFT, quick.off);
        Assert.assertTrue(quick.mute.isFocused());
        cc.handleKey(KeyEvent.KEYCODE_DPAD_LEFT, quick.mute);
        Assert.assertTrue(quick.mute.isFocused());
        for (int i = 0; i < 2; i++) cc.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT, a.getWindow().getCurrentFocus());
        Assert.assertTrue(quick.device.isFocused());
        cc.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, quick.device);
        Assert.assertTrue(quick.timer.isFocused());
        Pad[] stops = wasInputs ? new Pad[]{quick.sound, quick.night, quick.all, quick.all} : new Pad[]{quick.sound, quick.all, quick.all};
        for (Pad stop : stops) {
            cc.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, a.getWindow().getCurrentFocus());
            Assert.assertTrue(stop.isFocused());
            Assert.assertEquals(1f, stop.highlight, 0f);
        }
        Assert.assertTrue(quick.device.requestFocus());
        call(cc, "showInputsTile", new Class<?>[]{boolean.class}, !wasInputs);
        run(300);
        Assert.assertEquals(wasInputs, quick.showsInputs());
        Assert.assertEquals(y, quick.device.getTop());
        Assert.assertTrue(quick.device.isFocused());
        Assert.assertTrue(quick.all.requestFocus());
        Assert.assertTrue(quick.all.performClick());
        Assert.assertTrue(((View) field(cc, "wifi")).isFocused());
        Assert.assertFalse(quick.isShown());
        Assert.assertTrue(cc.back());
        Assert.assertTrue(quick.all.isFocused());
        run(500);
        Assert.assertEquals(View.VISIBLE, home.getVisibility());
        a.onBackPressed();
        run(300);
        Assert.assertEquals(View.GONE, cc.panel.getVisibility());
        if (before != null) Assert.assertSame(before, a.getWindow().getCurrentFocus());
    }

    @Test
    public void menuOpensTheBoardOnceAndReturnsToTheSameQuickControl() throws Exception {
        start();
        openShort();
        HorizonPanel quick = field(cc, "quick");
        Assert.assertTrue(Pad.spoken(quick.all).toString().contains(c.getString(R.string.control_center_2)));
        cc.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT, quick.timer);
        int menu = KeyEvent.KEYCODE_MENU;
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, menu));
        a.dispatchKeyEvent(new KeyEvent(1, 10, KeyEvent.ACTION_DOWN, menu, 1));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, menu));
        run(400);
        Assert.assertTrue(((View) field(cc, "board")).isShown());
        Assert.assertTrue(cc.back());
        Assert.assertTrue(quick.timer.isFocused());
        Assert.assertEquals(View.GONE, quick.timeline.getVisibility());
        Assert.assertEquals(0, Power.sleepLeftMs(a));
        cc.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, quick.timer);
        Assert.assertTrue(cc.expandQuickControls());
        Assert.assertTrue(cc.back());
        Assert.assertTrue(quick.sound.isFocused());
    }

    @Test
    public void timerArrowsPreviewAndBackDiscardsWithoutArmingAnything() throws Exception {
        start();
        openShort();
        HorizonPanel quick = field(cc, "quick");
        Assert.assertEquals("idle controls have no daylight timeline", View.GONE, quick.timeline.getVisibility());
        CharSequence initial = Pad.spoken(quick.timer);
        cc.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT, quick.timer);
        CharSequence changed = Pad.spoken(quick.timer);
        Assert.assertNotEquals(initial, changed);
        Assert.assertTrue(quick.timeline.getContentDescription().toString().contains(c.getString(R.string.horizon_if_set)));
        Assert.assertEquals(0, Power.sleepLeftMs(a));
        cc.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT, quick.timer, true);
        Assert.assertEquals(changed, Pad.spoken(quick.timer));
        Assert.assertTrue(cc.back());
        Assert.assertEquals(initial, Pad.spoken(quick.timer));
        Assert.assertFalse(quick.timeline.getContentDescription().toString().contains(c.getString(R.string.horizon_if_set)));
        Assert.assertEquals(0, Power.sleepLeftMs(a));
        Assert.assertFalse(cc.back());
    }

    @Test
    public void oneSheetAtATimeTheLatestWins() throws Exception {
        start();
        WifiSheet wifiSheet = field(cc, "wifiSheet");
        BtSheet btSheet = field(cc, "btSheet");
        View board = field(cc, "board"), wifi = field(cc, "wifi");
        openCc(false);
        run(1000);

        // Bluetooth's sheet open, then Wi-Fi's asked for: Bluetooth's goes, the focus is in Wi-Fi's
        call(cc, "showBt", new Class<?>[]{});
        run(500);
        Assert.assertTrue(btSheet.isOpen());
        call(cc, "showWifi", new Class<?>[]{});
        run(500);
        Assert.assertTrue(wifiSheet.isOpen());
        Assert.assertFalse("never two sheets in the same place", btSheet.isOpen());
        // the window's own answer: Robolectric's Activity.getCurrentFocus() only returns what was last set on it
        Assert.assertTrue("the focus is on the sheet in front", inside(a.getWindow().getCurrentFocus(), wifiSheet));
        a.onBackPressed();
        run(300);
        Assert.assertFalse(wifiSheet.isOpen() || btSheet.isOpen());
        Assert.assertEquals(View.VISIBLE, board.getVisibility());
        Assert.assertTrue("Back leaves the focus on the board, nothing over it", wifi.isFocused());

        // the low-battery card's Bluetooth sheet still on its way when Wi-Fi is picked: it stays away
        cc.showBluetoothSoon();
        run(100);
        call(cc, "showWifi", new Class<?>[]{});
        run(800);
        Assert.assertTrue(wifiSheet.isOpen());
        Assert.assertFalse("the Bluetooth sheet no longer slides in over Wi-Fi's", btSheet.isOpen());
        a.onBackPressed();
        run(300);
        Assert.assertFalse(wifiSheet.isOpen() || btSheet.isOpen());
        Assert.assertEquals(View.VISIBLE, board.getVisibility());
        Assert.assertTrue(wifi.isFocused());
    }

    /** Closing the Wi-Fi or Bluetooth sheet reads the toggles again, never the inputs, the day and every notification with them. */
    @Test
    public void focusTracksModeChangesWhileQuickActionsIsOpen() throws Exception {
        start();
        openCc(false);
        cc.allControls();
        run(1000);
        View actions = field(cc, "actionsBtn");
        Assert.assertTrue(actions.requestFocus());
        Assert.assertTrue(actions.performClick());
        QuickActionsSheet sheet = field(cc, "actionsSheet");
        for (int i = 0; i < 2; i++) {
            boolean before = QuickActions.gameModeOn(c);
            call(sheet, "toggleGameMode", new Class<?>[]{});
            Assert.assertEquals(!before, QuickActions.gameModeOn(c));
        }
    }

    @Test
    public void focusShowsExistingReadingsAndGivesWayToPlayback() throws Exception {
        start();
        openShort();
        HorizonPanel quick = field(cc, "quick");
        MediaWatch.Playing song = new MediaWatch.Playing();
        song.pkg = c.getPackageName();
        song.title = "Night train";
        song.playing = true;
        cc.music(song);
        TextView title = field(quick, "cardTitle");
        Assert.assertEquals(song.title, title.getText().toString());
        Assert.assertTrue(title.isShown());
        Assert.assertTrue("nothing pressed yet: the first stop is the player's own button", quick.pause.isFocused());
        cc.music(null);
        Assert.assertFalse(title.isShown());
        Assert.assertTrue(quick.timer.isFocused());
        // once a button is pressed nothing moves under the remote
        cc.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, quick.timer);
        cc.music(song);
        Assert.assertFalse(title.isShown());
        Assert.assertTrue(quick.sound.isFocused());
        cc.music(null);
        cc.allControls();
        run(1000);
        int reads = field(cc, "readGen");
        View volume = field(cc, "volume");
        Assert.assertTrue(volume.requestFocus());
        SidePane.Toggle wifi = field(cc, "wifi");
        Assert.assertTrue(wifi.requestFocus());
        String[] says = {"TV network", c.getString(R.string.offline), c.getString(R.string.connected), c.getString(R.string.connected)};
        int[] icons = {R.drawable.ic_wifi, R.drawable.ic_wifi, R.drawable.ic_wired, R.drawable.ic_cellular};
        Object[][] nets = {{true, true, false, "TV network", false, "Off"}, {false, false, false, null, false, "Off"},
                {true, false, false, null, false, "Off"}, {true, false, true, null, false, "Off"}};
        for (int n = 0; n < nets.length; n++) {
            call(cc, "showNetwork", new Class<?>[]{Object[].class}, (Object) nets[n]);
            Assert.assertEquals(says[n], ((TextView) field(wifi, "state")).getText().toString());
            Assert.assertEquals((Integer) icons[n], field(wifi, "res"));
        }
        Assert.assertEquals("navigation reuses the board reading", (Integer) reads, field(cc, "readGen"));
        cc.music(song);
        run(100);
        Assert.assertTrue(((View) field(cc, "nowCard")).isShown());
    }

    @Test
    public void closingASheetReadsOnlyTheNetworkAgain() throws Exception {
        start();
        openCc(false);
        cc.allControls();
        run(1500);
        int reads = field(cc, "readGen"), inputReads = field(cc, "inputsGen"), noteReads = field(cc, "notesGen");
        for (String sheet : new String[]{"showWifi", "showBt"}) {
            call(cc, sheet, new Class<?>[]{});
            run(500);
            a.onBackPressed();
            run(500);
            Assert.assertEquals(sheet + ": no full reading on the way back", (Integer) reads, field(cc, "readGen"));
            Assert.assertEquals(sheet + ": the inputs aren't asked again", (Integer) inputReads, field(cc, "inputsGen"));
            Assert.assertEquals(sheet + ": nor the notifications", (Integer) noteReads, field(cc, "notesGen"));
        }
    }

    @Test
    public void theInputsSheetComesOnlyToTheOpeningThatAskedForIt() throws Exception {
        start();
        // a TV with one HDMI input (the simulated TV has none); the same readings keep it there
        Field sig = ControlCenter.class.getDeclaredField("inputsSig");
        sig.setAccessible(true);
        sig.set(cc, "");
        List<InputSheet.Source> sources = field(cc, "sources");
        sources.add(new InputSheet.Source("hdmi1", "HDMI 1", "HDMI 1", "Live", InputSheet.HDMI, true, false, new Intent(Intent.ACTION_VIEW)));
        InputSheet inputSheet = field(cc, "inputSheet");

        // the TV's Inputs button: the sheet of sources slides in once the board has settled
        openCc(true);
        run(600);
        Assert.assertTrue(inputSheet.isOpen());
        a.closeCc(false);
        run(300);

        // opened with Inputs, shut at once, opened again plainly: no sheet of sources this time
        openCc(true);
        run(100);
        a.closeCc(true);
        run(50);
        openCc(false);
        run(800);
        Assert.assertFalse("the first opening's Inputs sheet stays away", inputSheet.isOpen());
    }

    @Test
    public void notificationsThatCantBeReadSaySo() throws Exception {
        start();
        View card = field(cc, "noteCard"), off = field(cc, "notesOff");
        openCc(false);
        cc.allControls();
        run(800);
        Assert.assertFalse("nothing OK could do here without the TV's debugging link: no line", off.isShown());

        // Aura let in over the TV's debugging: OK can switch the access on
        Prefs.device(c).edit().putBoolean("adb_ok", true).commit();
        cc.refresh();
        until(() -> off.getVisibility() == View.VISIBLE);
        Assert.assertTrue("no access reads as no access, not as no notifications", off.isShown() && off.isFocusable());

        // Android connects the listener: the line goes, and with no notifications so does the list
        MediaWatch ws = Robolectric.buildService(MediaWatch.class).create().get();
        ws.onListenerConnected();
        try {
            until(() -> off.getVisibility() != View.VISIBLE);
            Assert.assertEquals(View.GONE, off.getVisibility());
            Assert.assertEquals(View.GONE, card.getVisibility());
        } finally {
            ws.onListenerDisconnected();
            run(100);
        }
    }

    @Test
    public void notificationsBehindTheNewestAreCounted() throws Exception {
        MediaWatch ws = Robolectric.buildService(MediaWatch.class).create().get();
        ws.onListenerConnected();
        try {
            for (int i = 1; i <= 5; i++) {
                Notification n = new Notification.Builder(c, "x").setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("Episode " + i + " is ready").setContentText("Season 2").build();
                shadowOf(ws).addActiveNotification("com.netflix.ninja", i, n);
            }
            start();
            View card = field(cc, "noteCard");
            List<MediaWatch.Note> kept = field(cc, "notesShown");
            openCc(false);
            cc.allControls();
            until(card::isShown);
            Assert.assertTrue("the newest on a card of its own", card.isShown() && card.isFocusable());
            Assert.assertEquals(5, kept.size());
            Assert.assertTrue("the rest are counted", Pad.spoken(card).toString().contains("+4"));
        } finally {
            ws.onListenerDisconnected();
            run(100);
        }
    }

    @Test
    public void weatherOffHidesCachedCityEvenOnReopeningTheBoard() throws Exception {
        c.getSharedPreferences("aura", Context.MODE_PRIVATE).edit()
                .putInt("wx_temp", 20).putString("wx_city", "Exampletown").commit();
        Prefs.set(c, Prefs.WEATHER, true);
        Assert.assertNotNull(Weather.visible(c));
        start();
        TextView summary = field(cc, "info");
        summary.setText("Exampletown");
        Prefs.set(c, Prefs.WEATHER, false);
        Assert.assertNull(Weather.visible(c));
        openCc(false);
        cc.allControls();
        Assert.assertFalse(summary.getText().toString().contains("Exampletown"));
        run(1200);
        Assert.assertFalse(summary.getText().toString().contains("Exampletown"));
        Assert.assertNotNull(Weather.now(c));
    }

    @Test
    public void skyAndTimelineAgreeWhenTheirReadTimesDiffer() {
        long start = 1718884800000L;
        for (boolean rise : new boolean[]{true, false}) {
            long event = Sun.next(start, rise);
            Assert.assertTrue(event > start);
            Assert.assertEquals(0, event % 60000L);
            Assert.assertEquals(event, Sun.next(event - 37000L - 15 * 60000L, rise));
            Assert.assertEquals(event, Sun.next(event - 5 * 60000L, rise));
        }
    }

    @Test
    public void thePlayingAppsIconIsLookedUpOnce() throws Exception {
        start();
        Drawable first = new ColorDrawable(0xFFFF0000);
        shadowOf(c.getPackageManager()).setApplicationIcon(c.getPackageName(), first);
        MediaWatch.Playing p = new MediaWatch.Playing();
        p.title = "Episode 12";
        p.pkg = c.getPackageName();
        p.playing = true;
        ImageView art = field(cc, "nowArt");
        cc.music(p);
        Assert.assertSame(first, art.getDrawable());
        // asked again, Android would now answer with another icon: a report without a cover keeps the one found first
        shadowOf(c.getPackageManager()).setApplicationIcon(c.getPackageName(), new ColorDrawable(0xFF0000FF));
        cc.music(p);
        Assert.assertSame("the icon comes from what was looked up once, not from Android on every report", first, art.getDrawable());
    }
}

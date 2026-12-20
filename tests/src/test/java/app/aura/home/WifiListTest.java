package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiEnterpriseConfig;
import android.net.wifi.WifiManager;
import android.provider.Settings;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBluetoothAdapter;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowWifiManager;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.robolectric.Shadows.shadowOf;

/** The Wi-Fi list: full, steady, and honest about what Android keeps from it. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WifiListTest {
    private Context c;
    private ActivityController<HomeActivity> ac;
    private HomeActivity a;
    private WifiManager wm;
    private ShadowWifiManager swm;

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 16) ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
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

    private static ScanResult scan(String ssid, String caps, int freq, int level) {
        ScanResult sr = new ScanResult();
        sr.SSID = ssid;
        sr.BSSID = "00:11:22:33:44:" + Math.abs(ssid.hashCode() % 90 + 10);
        sr.capabilities = caps;
        sr.frequency = freq;
        sr.level = level;
        return sr;
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        c.getApplicationInfo().targetSdkVersion = 28;
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        ShadowBluetoothAdapter.setIsBluetoothSupported(true);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Prefs.device(c).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
        wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
        swm = shadowOf(wm);
        wm.setWifiEnabled(true);
        shadowOf((android.app.Application) c).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION);
        Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.LOCATION_MODE, 3);
        swm.setScanResults(Arrays.asList(
                scan("eduroam", "[WPA2-EAP-CCMP][ESS]", 5180, -52),
                scan("OfficeGuest", "[WPA2-EAP-CCMP][ESS]", 5200, -60),
                scan("HomeWiFi", "[WPA2-PSK-CCMP][ESS]", 5180, -48)));
    }

    @After
    public void tearDown() {
        if (ac != null) ac.pause().stop().destroy();
    }

    private WifiSheet openWifiSheet() throws Exception {
        ac = Robolectric.buildActivity(HomeActivity.class).setup();
        a = ac.get();
        a.getApplicationInfo().targetSdkVersion = 28;
        run(50);
        ac.windowFocusChanged(true);
        run(2000);
        ControlCenter cc = a.controlCenter();
        call(a, "openCc", new Class<?>[]{boolean.class}, false);
        run(800);
        call(cc, "showWifi", new Class<?>[]{});
        run(600);
        return field(cc, "wifiSheet");
    }

    private static List<String> names(WifiSheet sheet) throws Exception {
        LinearLayout list = field(sheet, "list");
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < list.getChildCount(); i++) out.add(String.valueOf(list.getChildAt(i).getTag()));
        return out;
    }

    private void scanned(ScanResult... r) {
        swm.setScanResults(Arrays.asList(r));
        c.sendBroadcast(new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
        run(400);
    }

    private void snap(String name) throws Exception {
        View root = a.getWindow().getDecorView();
        Bitmap shot = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(shot));
        File dir = new File("target/wifi");
        dir.mkdirs();
        try (FileOutputStream f = new FileOutputStream(new File(dir, name + ".png"))) {
            shot.compress(Bitmap.CompressFormat.PNG, 100, f);
        }
    }

    private static final String WPA = "[WPA2-PSK-CCMP][ESS]";

    @Test
    public void aNetworkOneScanMissesStaysAndItsRowIsntMadeAgain() throws Exception {
        WifiSheet sheet = openWifiSheet();
        List<String> first = names(sheet);
        Assert.assertEquals("the weakest comes last", "OfficeGuest", first.get(2));
        LinearLayout list = field(sheet, "list");
        View office = list.getChildAt(first.indexOf("OfficeGuest"));
        run(200);
        office.setFocusableInTouchMode(true);
        Assert.assertTrue(office.requestFocus());

        // the next scan hears others and misses one, and the signal wavers a little
        scanned(scan("eduroam", "[WPA2-EAP-CCMP][ESS]", 5180, -55), scan("HomeWiFi", WPA, 5180, -51),
                scan("JioFiber-5G", WPA, 5745, -50), scan("Airtel_Home", WPA, 2437, -72));
        List<String> then = names(sheet);
        Assert.assertTrue(then.toString(), then.containsAll(Arrays.asList("HomeWiFi", "JioFiber-5G", "Airtel_Home", "eduroam", "OfficeGuest")));
        Assert.assertSame("its row is the same one", office, list.getChildAt(then.indexOf("OfficeGuest")));
        Assert.assertTrue("and kept the focus throughout", office.isFocused());
        snap("list");
    }

    @Test
    public void itLooksThreeTimesAndThenStops() throws Exception {
        WifiSheet sheet = openWifiSheet();
        // Robolectric's Wi-Fi answers each scan by itself
        Assert.assertTrue("more to come", (Boolean) field(sheet, "scanning"));
        Assert.assertEquals(1, (int) (Integer) field(sheet, "looksLeft"));
        run(3700);
        Assert.assertTrue((Boolean) field(sheet, "scanning"));
        Assert.assertEquals(0, (int) (Integer) field(sheet, "looksLeft"));
        run(3700);
        Assert.assertFalse((Boolean) field(sheet, "scanning"));
        scanned(scan("HomeWiFi", WPA, 5180, -48));
        run(5000);
        Assert.assertFalse("the system's own scans start nothing", (Boolean) field(sheet, "scanning"));
    }

    @Test
    public void aRefusedScanSaysSoAtOnce() throws Exception {
        WifiSheet sheet = openWifiSheet();
        swm.setStartScanSucceeds(false);
        call(sheet, "scanByHand", new Class<?>[]{});
        Assert.assertFalse((Boolean) field(sheet, "scanning"));
        LinearLayout list = field(sheet, "list");
        SidePane.Row row = (SidePane.Row) list.getChildAt(names(sheet).indexOf("action:scan"));
        Assert.assertEquals(c.getString(R.string.wifi_just_scanned), row.value.getText().toString());
        run(4500);
        Assert.assertEquals("", row.value.getText().toString());
    }

    @Test
    public void withLocationOffItSaysWhyOrListsWhatTheReportKnows() throws Exception {
        swm.setScanResults(new java.util.ArrayList<>());
        Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.LOCATION_MODE, 0);
        WifiSheet sheet = openWifiSheet();
        run(9000);
        Assert.assertTrue(names(sheet).toString(), names(sheet).contains("action:location"));

        WifiNets.Report r = new WifiNets.Report();
        for (String l : REPORT.split("\n")) r.take(l);
        WifiNets heard = field(sheet, "heard");
        heard.hear(r, android.os.SystemClock.elapsedRealtime());
        Field saved = WifiSheet.class.getDeclaredField("reportSaved");
        saved.setAccessible(true);
        saved.set(sheet, r.saved);
        call(sheet, "rebuild", new Class<?>[]{});
        List<String> then = names(sheet);
        Assert.assertFalse(then.contains("action:location"));
        Assert.assertEquals("the saved one leads", "Home \"2\"", then.get(0));
        Assert.assertTrue(then.contains("JioFiber-5G"));
        run(400);
        snap("names");
    }

    private boolean scanning(WifiSheet sheet) throws Exception {
        return (Boolean) field(sheet, "scanning");
    }

    private void wifi(boolean on) {
        wm.setWifiEnabled(on);
        c.sendBroadcast(new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION).putExtra(WifiManager.EXTRA_WIFI_STATE,
                on ? WifiManager.WIFI_STATE_ENABLED : WifiManager.WIFI_STATE_DISABLED));
    }

    @Test
    public void wifiOffEndsTheLookingAndOnBeginsIt() throws Exception {
        WifiSheet sheet = openWifiSheet();
        Assert.assertTrue(scanning(sheet));
        wifi(false);
        run(300);
        Assert.assertFalse(scanning(sheet));
        wifi(true);
        run(300);
        Assert.assertTrue("it looks by itself", scanning(sheet));
        Assert.assertTrue(names(sheet).toString(), names(sheet).contains("HomeWiFi"));
    }

    @Test
    public void joiningEndsTheLookingAndTheSheetSaysSo() throws Exception {
        WifiSheet sheet = openWifiSheet();
        wm.disconnect();
        WifiConfiguration w = new WifiConfiguration();
        w.SSID = "\"HomeWiFi\"";
        int id = wm.addNetwork(w);
        call(sheet, "connect", new Class<?>[]{int.class, String.class, boolean.class}, id, "HomeWiFi", false);
        Assert.assertFalse(scanning(sheet));
        Assert.assertTrue((Long) field(sheet, "joiningUntil") > 0);
        run(4000);
        Assert.assertFalse("no look while it joins", scanning(sheet));
    }

    @Test
    public void aPressBeforeClosingIsForgotten() throws Exception {
        WifiSheet sheet = openWifiSheet();
        call(sheet, "scanByHand", new Class<?>[]{});
        sheet.close();
        run(600);
        Assert.assertFalse((Boolean) field(sheet, "byHand"));
        swm.setStartScanSucceeds(false);
        sheet.open();
        run(600);
        Assert.assertFalse("nobody asked", (Boolean) field(sheet, "justScanned"));
    }

    @Test
    public void locationComingOnIsNoticed() throws Exception {
        Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.LOCATION_MODE, 0);
        swm.setScanResults(new java.util.ArrayList<>());
        WifiSheet sheet = openWifiSheet();
        run(9000);
        Assert.assertTrue(names(sheet).contains("action:location"));
        Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.LOCATION_MODE, 3);
        swm.setScanResults(Arrays.asList(scan("HomeWiFi", WPA, 5180, -48)));
        c.sendBroadcast(new Intent(android.location.LocationManager.MODE_CHANGED_ACTION));
        run(500);
        Assert.assertFalse(names(sheet).contains("action:location"));
        Assert.assertTrue(names(sheet).toString(), names(sheet).contains("HomeWiFi"));
    }

    @Test
    public void aNetworkKnownByNameAloneCanBeJoinedWithoutAPassword() throws Exception {
        WifiSheet sheet = openWifiSheet();
        WifiNets.Net n = new WifiNets.Net();
        n.ssid = "Cafe";
        n.nameOnly = true;
        call(sheet, "choose", new Class<?>[]{WifiNets.Net.class}, n);
        View join = field(sheet, "join"), note = field(sheet, "joinNote");
        Assert.assertEquals(View.VISIBLE, join.getVisibility());
        Assert.assertEquals(View.VISIBLE, note.getVisibility());
        Assert.assertEquals(c.getString(R.string.wifi_empty_if_open), ((TextView) note).getText().toString());
        run(200);
        snap("empty");
        call(sheet, "joinWithPassword", new Class<?>[]{});
        Assert.assertEquals("Cafe", field(sheet, "pendingJoinSsid"));
        boolean open = false;
        for (WifiConfiguration w : wm.getConfiguredNetworks()) {
            if ("\"Cafe\"".equals(w.SSID)) open = w.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE);
        }
        Assert.assertTrue("added as an open network", open);
    }

    private static final String REPORT = "Dump of WifiConfigManager\n"
            + "ID: 4 SSID: \"Home \"2\"\" PROVIDER-NAME: null BSSID: null FQDN: null\n"
            + "WifiNetworkScoreCache (android/1000)\n  All score curves:\n  Network scores for latest ScanResults:\n"
            + "    \"Home \"2\"\"02:15:d2:00:01:00: -128\n    \"JioFiber-5G\"02:15:d2:00:01:01: -128\n"
            + "    \"\"02:15:d2:00:01:02: -128\n\nDump of WifiSettingsConfigStore\n    \"Not a network\"02:15:d2:00:01:09: 1\n";

    @Test
    public void theScannersTableIsRead() {
        WifiNets.Report r = new WifiNets.Report();
        for (String l : ("Latest scan results:\n"
                + "    BSSID              Frequency      RSSI           Age(sec)     SSID                                 Flags\n"
                + "  02:15:d2:00:01:00       2447        -30             22.248    AndroidWifi                       [ESS]\r\n"
                + String.format("  %17s  %9d  %18s   %7s    %-32s  %s\n", "02:15:d2:00:01:01", 5745, "-61(0:-63/1:-66)", "1.2", "Home [5G] upstairs", "[WPA2-PSK-CCMP][ESS]")
                + String.format("  %17s  %9d  %18s   %7s    %-32s  %s\n", "02:15:d2:00:01:02", 2412, "-80", "1.2", "Home [5G] upstairs", "[WPA2-PSK-CCMP][ESS]")
                + "Latest native scan results:\n"
                + "  02:15:d2:00:01:07       2447        -30             22.248    Older                             [ESS]\n").split("\n")) r.take(l);
        Assert.assertEquals(2, r.nets.size());
        Assert.assertEquals(1.2f, r.youngest, 0.01f);
        Assert.assertTrue(r.nets.get("AndroidWifi").open());
        WifiNets.Net n = r.nets.get("Home [5G] upstairs");
        Assert.assertEquals(-61, n.rssi);
        Assert.assertEquals(5745, n.freq);
        Assert.assertFalse(n.open());
    }

    @Test
    public void aNetworkGoneForTwoMinutesLeaves() {
        WifiNets w = new WifiNets();
        w.hear(Arrays.asList(scan("A", WPA, 2412, -50), scan("B", WPA, 2412, -50)), 1_000);
        w.hear(Arrays.asList(scan("A", WPA, 2412, -54)), 100_000);
        Assert.assertEquals(2, w.inReach().size());
        Assert.assertEquals("a waver isn't a change", -50, w.inReach().get("A").rssi);
        w.hear(Arrays.asList(scan("A", WPA, 2412, -70)), 130_000);
        Assert.assertEquals(1, w.inReach().size());
        Assert.assertEquals(-70, w.inReach().get("A").rssi);
    }
}

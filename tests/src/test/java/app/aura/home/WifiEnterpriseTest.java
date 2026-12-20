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

/**
 * Verifies WPA2/WPA3-Enterprise (PEAP/MSCHAPv2) join prompt in {@link WifiSheet}:
 * username + password + unchecked-identity note, clean state reset on Back/close across networks,
 * username retention on wrong-password retry, and fallback to system Wi-Fi settings when refused.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WifiEnterpriseTest {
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

    private void maybeSnap(String name) throws Exception {
        String dir = System.getProperty("wifi.shots.dir");
        if (dir == null || dir.isEmpty()) return;
        File out = new File(dir);
        if (!out.exists()) out.mkdirs();
        View root = a.getWindow().getDecorView();
        Bitmap shot = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(shot));
        try (FileOutputStream f = new FileOutputStream(new File(out, name + ".png"))) {
            shot.compress(Bitmap.CompressFormat.PNG, 100, f);
        }
    }

    private Pad rowBySsid(WifiSheet sheet, String ssid) throws Exception {
        LinearLayout list = field(sheet, "list");
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            if (ssid.equals(v.getTag()) && v instanceof Pad) return (Pad) v;
        }
        return null;
    }

    @Test
    public void enterprisePromptShowsWarningResetsOnBackAndJoinsPeap() throws Exception {
        WifiSheet sheet = openWifiSheet();
        Pad eduroam = rowBySsid(sheet, "eduroam");
        Assert.assertNotNull("eduroam row should be listed", eduroam);
        eduroam.onClick.run();
        run(300);

        LinearLayout join = field(sheet, "join");
        maybeSnap("wifi-eap-prompt");
        Assert.assertEquals("EAP network should open in-sheet sign-in prompt", View.VISIBLE, join.getVisibility());

        EditText username = field(sheet, "username");
        EditText password = field(sheet, "password");
        TextView joinNote = field(sheet, "joinNote");
        Assert.assertEquals(View.VISIBLE, username.getVisibility());
        Assert.assertEquals(View.VISIBLE, joinNote.getVisibility());
        Assert.assertFalse("identity warning must be non-empty", joinNote.getText().toString().trim().isEmpty());

        // Type username, then cancel via Back: opening another EAP or PSK network must NOT keep username or old mode
        username.setText("alice@campus.edu");
        Assert.assertTrue(sheet.back());
        run(250);
        Assert.assertEquals(View.GONE, join.getVisibility());

        // Open PSK network: username & warning hidden, mode reset
        Pad home = rowBySsid(sheet, "HomeWiFi");
        Assert.assertNotNull(home);
        home.onClick.run();
        run(250);
        maybeSnap("wifi-psk-after-back");
        Assert.assertEquals(View.VISIBLE, join.getVisibility());
        Assert.assertEquals(View.GONE, username.getVisibility());
        Assert.assertEquals(View.GONE, joinNote.getVisibility());
        Assert.assertEquals("", username.getText().toString());
        Assert.assertTrue(sheet.back());
        run(200);

        // Reopen eduroam after Back: username must start empty
        rowBySsid(sheet, "eduroam").onClick.run();
        run(200);
        Assert.assertEquals("", username.getText().toString());

        // Submit PEAP/MSCHAPv2 join
        username.setText("alice@campus.edu");
        password.setText("SecretPass1");
        Pad joinBtn = field(sheet, "joinBtn");
        joinBtn.onClick.run();
        run(300);

        List<WifiConfiguration> saved = wm.getConfiguredNetworks();
        WifiConfiguration added = null;
        for (WifiConfiguration cfg : saved) {
            if ("\"eduroam\"".equals(cfg.SSID)) { added = cfg; break; }
        }
        Assert.assertNotNull("PEAP network should be added via WifiManager", added);
        Assert.assertTrue(added.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_EAP));
        Assert.assertTrue(added.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.IEEE8021X));
        Assert.assertEquals(WifiEnterpriseConfig.Eap.PEAP, added.enterpriseConfig.getEapMethod());
        Assert.assertEquals(WifiEnterpriseConfig.Phase2.MSCHAPV2, added.enterpriseConfig.getPhase2Method());
        Assert.assertEquals("alice@campus.edu", added.enterpriseConfig.getIdentity());
        Assert.assertEquals("SecretPass1", added.enterpriseConfig.getPassword());

        // Wrong password broadcast reopens Enterprise prompt with username kept
        Intent err = new Intent(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION);
        err.putExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, WifiManager.ERROR_AUTHENTICATING);
        c.sendBroadcast(err);
        run(300);
        Assert.assertEquals(View.VISIBLE, join.getVisibility());
        Assert.assertEquals(View.VISIBLE, username.getVisibility());
        Assert.assertEquals("alice@campus.edu", username.getText().toString());
    }

    @Test
    public void refusedEnterpriseNetworkFallsBackToSystemWifiSettings() throws Exception {
        WifiSheet sheet = openWifiSheet();
        // Force WifiManager.addNetwork refusal by clearing wifi reference on sheet
        Field wf = WifiSheet.class.getDeclaredField("wifi");
        wf.setAccessible(true);
        wf.set(sheet, null);

        rowBySsid(sheet, "eduroam").onClick.run();
        run(200);
        EditText username = field(sheet, "username");
        EditText password = field(sheet, "password");
        username.setText("alice@campus.edu");
        password.setText("SecretPass1");
        Pad joinBtn = field(sheet, "joinBtn");
        joinBtn.onClick.run();
        run(200);

        Intent started = shadowOf(a).getNextStartedActivity();
        Assert.assertNotNull("refused EAP join must fall back to system Wi-Fi settings", started);
        Assert.assertEquals(Settings.ACTION_WIFI_SETTINGS, started.getAction());
    }
}

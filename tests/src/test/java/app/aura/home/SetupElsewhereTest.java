package app.aura.home;

import android.content.Context;
import android.provider.Settings;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.concurrent.CountDownLatch;

import static org.robolectric.Shadows.shadowOf;

/** A TV that shuts debugging to its own apps (Fire OS) is told apart, and a phone or computer can finish setup. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class SetupElsewhereTest {
    private Context c;
    private Drop drop;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
    }

    @After
    public void tearDown() {
        if (drop != null) drop.stop();
    }

    private void fireTv() {
        shadowOf(c.getPackageManager()).setSystemFeature("amazon.hardware.fire_tv", true);
    }

    private interface Adbd {
        void talk(Socket s) throws Exception;
    }

    private Throwable open(Adbd how) throws Exception {
        try (ServerSocket at = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            CountDownLatch done = new CountDownLatch(1);
            Thread t = new Thread(() -> {
                try (Socket s = at.accept()) {
                    how.talk(s);
                } catch (Exception ignored) {
                }
                done.countDown();
            });
            t.start();
            Throwable got = null;
            try {
                Adb.Link.open("127.0.0.1", at.getLocalPort(), Adb.key(c.getFilesDir()), "aura", true).close();
            } catch (IOException e) {
                got = e;
            }
            done.await();
            return got;
        }
    }

    @Test
    public void hangingUpBeforeAWordIsShut() throws Exception {
        Assert.assertTrue(open(Socket::close) instanceof Adb.Shut);
    }

    @Test
    public void resettingBeforeAWordIsShut() throws Exception {
        Assert.assertTrue(open(s -> {
            s.setSoLinger(true, 0);
            s.close();
        }) instanceof Adb.Shut);
    }

    @Test
    public void nobodyListeningIsNotShut() throws Exception {
        int free;
        try (ServerSocket s = new ServerSocket(0)) {
            free = s.getLocalPort();
        }
        try {
            Adb.Link.open("127.0.0.1", free, Adb.key(c.getFilesDir()), "aura", true);
            Assert.fail();
        } catch (IOException e) {
            Assert.assertFalse(e instanceof Adb.Shut);
        }
    }

    @Test
    public void fireTvIsOfferedNothingItLacks() {
        fireTv();
        Assert.assertFalse(Adb.wireless(c));
        Assert.assertNull(HomeRole.accessibilityPage(c));
        Assert.assertTrue(HomeCover.needed(c));
        Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 0);
        Assert.assertFalse(Adb.devOptionsSeen(c));
        Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 1);
        Assert.assertTrue(Adb.devOptionsSeen(c));
    }

    @Test
    public void otherNewTvsKeepWhatTheyHad() {
        Assert.assertTrue(Adb.wireless(c));
        Assert.assertFalse(HomeCover.needed(c));
    }

    /** The commands grant; they neither take Home nor restart or uninstall anything. */
    @Test
    public void commandsOnlyGrant() {
        for (boolean fire : new boolean[]{false, true}) {
            if (fire) fireTv();
            String s = SetupPage.commands(c);
            Assert.assertTrue(s, s.contains("pm grant app.aura.home android.permission.WRITE_SECURE_SETTINGS"));
            Assert.assertTrue(s, s.contains("deviceidle whitelist +app.aura.home"));
            Assert.assertTrue(s, s.endsWith("echo aura-ready"));
            for (String no : new String[]{"force-stop", "compile", "uninstall", "disable", "set-home", "ROLE_HOME", "accessibility", "\"", "'"}) {
                Assert.assertFalse(no + " in " + s, s.contains(no));
            }
        }
    }

    private String get(String url, int expect) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        Assert.assertEquals(url, expect, h.getResponseCode());
        if (expect != 200) return "";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (InputStream in = h.getInputStream()) {
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        }
        return b.toString("UTF-8");
    }

    @Test
    public void pageServesSetupAndNothingElse() throws Exception {
        Drop d = drop = new Drop(c, new Drop.Quiet()).only(SetupPage.ROUTES);
        String url = d.start();
        if (url == null) return; // no network here
        String page = get(url + "/setup", 200);
        Assert.assertTrue(page.contains(url + "/setup/aura.sh"));
        Assert.assertTrue(get(url + "/setup/aura-setup.cmd", 200).contains("aura-ready"));
        Assert.assertFalse("a lone \\n breaks a .cmd", get(url + "/setup/aura-setup.cmd", 200).replace("\r\n", "").contains("\n"));
        Assert.assertEquals("{\"ready\":false}", get(url + "/setup/state", 200));
        get(url + "/report.txt", 404);
        get(url + "/backup.json", 404);
        get(url.substring(0, url.lastIndexOf('/')) + "/nokey/setup", 404);
    }
}

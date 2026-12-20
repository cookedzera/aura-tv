package app.aura.home;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.provider.Settings;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import static org.robolectric.Shadows.shadowOf;

/** An app closed in the switcher that starts itself again is stopped again; nothing else is. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class StayClosedTest {
    private Application c;

    @Before
    public void fresh() {
        c = RuntimeEnvironment.getApplication();
        c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE).edit().clear().commit();
    }

    private void install(String pkg, int uid, int flags) {
        PackageInfo p = new PackageInfo();
        p.packageName = pkg;
        p.applicationInfo = new ApplicationInfo();
        p.applicationInfo.packageName = pkg;
        p.applicationInfo.uid = uid;
        p.applicationInfo.flags = flags;
        shadowOf(c.getPackageManager()).installPackage(p);
    }

    @Test
    public void onlyAClosedAppNotOpenedSinceCounts() {
        Habits.opened(c, "com.spotify.tv.android");
        Habits.opened(c, "com.netflix.ninja");
        Assert.assertTrue("Open apps are never touched", Habits.stillClosed(c).isEmpty());
        Habits.close(c, "com.spotify.tv.android", "com.netflix.ninja");
        Assert.assertEquals(new HashSet<>(Arrays.asList("com.spotify.tv.android", "com.netflix.ninja")), Habits.stillClosed(c));
        Habits.opened(c, "com.netflix.ninja");
        Assert.assertEquals(Collections.singleton("com.spotify.tv.android"), Habits.stillClosed(c));
    }

    @Test
    public void runningAppsAreReadFromTheTvsList() {
        String ps = "NAME\ninit\napp.aura.home\ncom.spotify.tv.android\ncom.netflix.ninja:remote \ncom.spotify.tv.android.beta\n";
        Assert.assertEquals(Arrays.asList("com.spotify.tv.android", "com.netflix.ninja"),
                StayClosed.running(ps, Arrays.asList("com.spotify.tv.android", "com.netflix.ninja", "com.spotify.tv", "in.startv.hotstar")));
        Assert.assertTrue(StayClosed.running("ps: bad option", Arrays.asList("com.netflix.ninja")).isEmpty());
    }

    @Test
    public void theTvsOwnAppsAndServicesAreLeftAlone() {
        install("com.spotify.tv.android", 10089, 0);
        install("com.google.android.youtube.tv", 10064, ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP);
        install("com.android.vending", 10058, ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP);
        install("com.mediatek.wwtv.tvcenter", 1000, ApplicationInfo.FLAG_SYSTEM);
        install("com.maker.tuner", 10020, ApplicationInfo.FLAG_SYSTEM);
        install("com.example.mapper", 10090, 0);
        Settings.Secure.putString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                "app.aura.home/.HomeKeys:com.example.mapper/.Keys");
        Assert.assertTrue(StayClosed.mayStop(c, "com.spotify.tv.android"));
        Assert.assertTrue(StayClosed.mayStop(c, "com.google.android.youtube.tv"));
        for (String pkg : new String[]{"com.android.vending", "com.mediatek.wwtv.tvcenter", "com.maker.tuner", "com.example.mapper",
                "com.not.installed", c.getPackageName()}) {
            Assert.assertFalse(pkg, StayClosed.mayStop(c, pkg));
        }
    }

    @Test
    public void aVpnIsLeftRunning() {
        install("com.example.vpn", 10091, 0);
        android.content.pm.ResolveInfo r = new android.content.pm.ResolveInfo();
        r.serviceInfo = new android.content.pm.ServiceInfo();
        r.serviceInfo.packageName = "com.example.vpn";
        r.serviceInfo.name = "com.example.vpn.Tunnel";
        shadowOf(c.getPackageManager()).addResolveInfoForIntent(new android.content.Intent("android.net.VpnService").setPackage("com.example.vpn"), r);
        Assert.assertFalse(StayClosed.mayStop(c, "com.example.vpn"));
    }

    private void memory(long mb) {
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        mi.totalMem = mb << 20;
        shadowOf((android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).setMemoryInfo(mi);
    }

    private void usageAccess(boolean on) {
        shadowOf((android.app.AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE)).setMode(
                android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), c.getPackageName(),
                on ? android.app.AppOpsManager.MODE_ALLOWED : android.app.AppOpsManager.MODE_IGNORED);
    }

    @Test
    public void streamingAppsLeftFromEarlierDontStartWithASmallTv() {
        install("com.netflix.ninja", 10046, ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP);
        install("com.spotify.tv.android", 10089, 0);
        install("com.sonyliv", 10088, ApplicationInfo.FLAG_STOPPED);
        install("moe.shizuku.privileged.api", 10082, 0);
        install("com.mxtech.videoplayer.ad", 10092, ApplicationInfo.FLAG_SYSTEM);
        memory(929);
        usageAccess(false);
        Assert.assertTrue("Not knowing what is in use, nothing is", StayClosed.leftOver(c).isEmpty());
        usageAccess(true);
        Assert.assertEquals(new HashSet<>(Arrays.asList("com.netflix.ninja", "com.spotify.tv.android")), StayClosed.leftOver(c));
        memory(2900);
        Assert.assertTrue("A TV with memory to spare keeps them", StayClosed.leftOver(c).isEmpty());
    }

    @Test
    public void theAppUsedLastAndLatelyStaysAsItIs() {
        long h = 3600_000L, now = 1000 * h;
        java.util.Map<String, Long> recent = new java.util.LinkedHashMap<>();
        recent.put("film", now - 3 * h);
        recent.put("older", now - 4 * h);
        Assert.assertEquals("The newest, however long its film", Collections.singleton("film"), StayClosed.inUse(recent, now, 50 * h));
        Assert.assertTrue("Nothing is left of an app opened before the TV started", StayClosed.inUse(recent, now, h / 20).isEmpty());
        recent.clear();
        recent.put("a", now - h / 2);
        recent.put("b", now - h);
        recent.put("c", now - 5 * h);
        Assert.assertEquals(new HashSet<>(Arrays.asList("a", "b")), StayClosed.inUse(recent, now, 50 * h));
    }

    private void session(String pkg, int state) {
        android.media.session.MediaController m = new android.media.session.MediaSession(c, pkg).getController();
        org.robolectric.shadows.ShadowMediaController sh = org.robolectric.shadow.api.Shadow.extract(m);
        sh.setPackageName(pkg);
        sh.setPlaybackState(new android.media.session.PlaybackState.Builder().setState(state, 0, 1f).build());
        shadowOf((android.media.session.MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE)).addController(m);
    }

    /** A phone casting to a closed app plays in it, or has it paused: it isn't cut off. */
    @Test
    public void onlyAnAppWithNothingOnCountsAsIdle() {
        session("com.playing", android.media.session.PlaybackState.STATE_PLAYING);
        session("com.paused", android.media.session.PlaybackState.STATE_PAUSED);
        session("com.loading", android.media.session.PlaybackState.STATE_BUFFERING);
        session("com.idle", android.media.session.PlaybackState.STATE_NONE);
        session("com.stopped", android.media.session.PlaybackState.STATE_STOPPED);
        Assert.assertEquals(new HashSet<>(Arrays.asList("com.playing", "com.paused", "com.loading")), MediaWatch.busy(c));
    }
}

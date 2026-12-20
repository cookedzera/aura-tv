package app.aura.home;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowRoleManager;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/**
 * A TV that says yes and still opens its own launcher on Home (an Nvidia Shield): Android counts
 * Aura as the home app, so asking again gets an instant yes with nothing on screen. Asking on every
 * yes went round and round, the Home button row flickering and the remote crawling. Aura asks once
 * and then hands Home to its Home button service.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class HomeChoiceTest {
    private static final String REQUEST_ROLE = "android.app.role.action.REQUEST_ROLE";
    private Activity act;

    @Before
    public void otherLauncherHasHome() {
        act = Robolectric.buildActivity(Activity.class).create().get();
        ResolveInfo other = new ResolveInfo();
        other.activityInfo = new ActivityInfo();
        other.activityInfo.packageName = "com.nvidia.shield.launcher";
        other.activityInfo.name = "com.nvidia.shield.launcher.Home";
        other.activityInfo.applicationInfo = new ApplicationInfo();
        other.activityInfo.applicationInfo.packageName = other.activityInfo.packageName;
        other.activityInfo.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM;
        shadowOf(act.getPackageManager()).addResolveInfoForIntent(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), other);
        roles().addAvailableRole(RoleManager.ROLE_HOME);
    }

    private ShadowRoleManager roles() {
        return org.robolectric.shadow.api.Shadow.extract(act.getSystemService(RoleManager.class));
    }

    private boolean asked() {
        for (Intent i; (i = shadowOf(act).getNextStartedActivity()) != null; ) {
            if (REQUEST_ROLE.equals(i.getAction())) return true;
        }
        return false;
    }

    @Test
    public void redirectNeedsRunningServiceAndOwnerConfirmation() {
        shadowOf(act.getApplication()).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        HomeKeys.live = false;
        try {
            HomeKeys.setTakeover(act, false);
            assertEquals(HomeRole.Route.APP, HomeRole.route(act));
            assertTrue(HomeRole.enableRedirect(act));
            assertEquals(HomeRole.Route.STARTING, HomeRole.route(act));
            assertFalse(HomeRole.confirm(act, HomeRole.Route.STARTING));
            HomeKeys.live = true;
            assertEquals(HomeRole.Route.REDIRECT, HomeRole.route(act));
            assertFalse(HomeRole.confirmed(act, HomeRole.route(act)));
            assertTrue(HomeRole.confirm(act, HomeRole.Route.REDIRECT));
            assertTrue(HomeRole.confirmed(act, HomeRole.route(act)));
            assertFalse(HomeRole.needsRetest(act, HomeRole.Route.REDIRECT));
            Prefs.device(act).edit().putInt(HomeRole.TEST_BOOT, HomeRole.boot(act) - 1).apply();
            assertTrue(HomeRole.needsRetest(act, HomeRole.Route.REDIRECT));
            assertTrue(HomeRole.confirm(act, HomeRole.Route.REDIRECT));
            assertTrue(Prefs.device(act).getBoolean(HomeRole.SURVIVED, false));
            assertFalse(HomeKeys.canUseNative(act));
            String backup = Backup.export(act);
            assertFalse(backup.contains(HomeRole.CONFIRMED));
            assertFalse(backup.contains("home_takeover"));
            assertFalse(HomeRole.confirmed(act, HomeRole.Route.DEFAULT));
            HomeKeys.live = false;
            assertFalse(HomeRole.confirm(act, HomeRole.Route.REDIRECT));
            HomeKeys.live = true;
            HomeKeys.setTakeover(act, false);
            assertEquals(HomeRole.Route.APP, HomeRole.route(act));
            HomeKeys.setTakeover(act, true);
            assertFalse(HomeRole.confirmed(act, HomeRole.route(act)));
        } finally {
            HomeKeys.live = false;
        }
    }

    /** Amazon's home is known by Fire OS's own category too, and only on a Fire TV. */
    @Test
    public void fireOsHomeIsKnownByItsOwnCategory() {
        ResolveInfo fire = new ResolveInfo();
        fire.activityInfo = new ActivityInfo();
        fire.activityInfo.packageName = "com.amazon.tv.launcher";
        fire.activityInfo.name = "com.amazon.tv.launcher.ui.HomeActivity_vNext";
        fire.activityInfo.applicationInfo = new ApplicationInfo();
        fire.activityInfo.applicationInfo.packageName = fire.activityInfo.packageName;
        fire.activityInfo.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM;
        shadowOf(act.getPackageManager()).addResolveInfoForIntent(
                new Intent(Intent.ACTION_MAIN).addCategory("fireos.intent.category.MAIN_HOME"), fire);
        String name = "com.amazon.tv.launcher/com.amazon.tv.launcher.ui.HomeActivity_vNext";
        assertFalse(HomeRole.others(act).contains(name));
        shadowOf(act.getPackageManager()).setSystemFeature("amazon.hardware.fire_tv", true);
        assertTrue(HomeRole.others(act).contains(name));
        assertTrue("Android's own HOME still counts", HomeRole.others(act).contains("com.nvidia.shield.launcher/com.nvidia.shield.launcher.Home"));
        assertFalse("never Aura itself", HomeRole.others(act).toString().contains("app.aura.home"));
    }

    @Test
    public void aTvThatHasntSaidYesIsAsked() {
        assertFalse(HomeRole.held(act));
        assertFalse(HomeRole.ignoresChoice(act));
        assertNull("Android is asking on screen", HomeRole.make(act));
        assertTrue(asked());
    }

    @Test
    public void aTvThatSaidYesAndStillDidntChangeIsNotAskedAgain() {
        roles().addHeldRole(RoleManager.ROLE_HOME);
        assertFalse("Home still opens the other launcher", HomeRole.held(act));
        assertTrue(HomeRole.ignoresChoice(act));
        assertTrue("the Home button service's route", HomeRole.needsSetup(act));
        assertNotNull("says what to do instead of asking", HomeRole.make(act));
        assertFalse(asked());
    }

    @Test
    public void aYesThatChangedNothingIsRemembered() {
        // the role isn't Aura's (yet) as far as this TV says, but it answered yes and Home didn't move
        HomeRole.choiceIgnored(act);
        assertTrue(HomeRole.ignoresChoice(act));
        for (int i = 0; i < 3; i++) assertNotNull(HomeRole.make(act));
        assertFalse("never round again", asked());
    }
}

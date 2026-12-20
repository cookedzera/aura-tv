package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.provider.Settings;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Android Home resolution and Aura’s optional redirect. Neither proves a physical Home press. */
final class HomeRole {
    static final int REQUEST = 41;

    static boolean external(Context c) {
        return (c.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_EXTERNAL_STORAGE) != 0;
    }
    enum Route {
        EXTERNAL, APP, DEFAULT, STARTING, REDIRECT;

        boolean testable() {
            return this == DEFAULT || this == REDIRECT;
        }
    }

    static final String CONFIRMED = "home_test_confirmed";
    static final String TEST_BOOT = "home_test_boot", BOOTS = "home_boots", SURVIVED = "home_retested";

    static int boot(Context c) {
        int n = Settings.Global.getInt(c.getContentResolver(), "boot_count", -1);
        return n >= 0 ? n : Prefs.device(c).getInt(BOOTS, 0);
    }

    static boolean needsRetest(Context c, Route route) {
        return confirmed(c, route) && !Prefs.device(c).getBoolean(SURVIVED, false)
                && Prefs.device(c).getInt(TEST_BOOT, -1) != boot(c);
    }

    static boolean setupOwnsHome(Context c) {
        ResolveInfo r = c.getPackageManager().resolveActivity(home(), PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && Safety.GOOGLE_TV_SETUP.equals(r.activityInfo.packageName);
    }

    static Route route(Context c) {
        if (external(c)) return Route.EXTERNAL;
        if (held(c)) return Route.DEFAULT;
        if (!HomeKeys.takeover(c) || !HomeKeys.on(c)) return Route.APP;
        return HomeKeys.live ? Route.REDIRECT : Route.STARTING;
    }

    // Device-specific owner report. A firmware change or a different route needs a new test.
    private static String stamp(Route route) {
        return route.name() + "/" + Build.FINGERPRINT;
    }

    static boolean confirmed(Context c, Route route) {
        return route.testable() && stamp(route).equals(Prefs.device(c).getString(CONFIRMED, ""));
    }

    static void forgetTest(Context c) {
        Prefs.device(c).edit().remove(CONFIRMED).remove(TEST_BOOT).remove(SURVIVED)
                .remove(HomeKeys.NATIVE_VOLUME).apply();
    }

    static boolean confirm(Context c, Route expected) {
        if (!expected.testable() || route(c) != expected) return false;
        android.content.SharedPreferences p = Prefs.device(c);
        boolean again = confirmed(c, expected) && (p.getBoolean(SURVIVED, false)
                || p.contains(TEST_BOOT) && p.getInt(TEST_BOOT, -1) != boot(c));
        p.edit().putString(CONFIRMED, stamp(expected)).putInt(TEST_BOOT, boot(c))
                .putBoolean(SURVIVED, again).apply();
        return true;
    }

    /** Called only after an explicit Home choice. Never replace a working system default. */
    static boolean enableRedirect(Context c) {
        if (external(c)) return false;
        if (held(c)) return true;
        if (!(HomeKeys.on(c) && HomeKeys.live) && !HomeKeys.set(c, true)) return false;
        HomeKeys.setTakeover(c, true);
        return HomeKeys.on(c);
    }

    /** Android once answered yes and Home still didn't open Aura (see ignoresChoice). */
    private static final String IGNORED = "home_choice_ignored";
    /** Launchers that keep Home whatever the role says: Google TV's, then Fire TV's. */
    private static final String[] STUBBORN = {
            "com.google.android.apps.tv.launcherx",
            "com.amazon.tv.launcher",
            "com.amazon.firehomestarter",
            "com.amazon.tv.leanbacklauncher"
    };

    /** Fire OS's own name for its home screen, beside Android's HOME. */
    static final String FIRE_HOME = "fireos.intent.category.MAIN_HOME";

    private HomeRole() { }

    private static Intent home() {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
    }

    /** The destination Android resolves for HOME. Some remotes take a different route. */
    static boolean held(Context c) {
        ResolveInfo r = c.getPackageManager().resolveActivity(home(), PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && c.getPackageName().equals(r.activityInfo.packageName);
    }

    /** A launcher that ignores the choice is installed and switched on: asking Android can't help. */
    static boolean stubborn(Context c) {
        return stubbornPackage(c) != null;
    }

    private static String stubbornPackage(Context c) {
        for (String pkg : STUBBORN) {
            try {
                if (c.getPackageManager().getApplicationInfo(pkg, 0).enabled) return pkg;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return null;
    }

    /** The same, opening a sentence ("The TV's own home ..."). */
    static String otherAtStart(Context c) {
        String s = other(c);
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.getDefault()) + s.substring(1);
    }

    /** What Home opens instead of Aura, by name: "Google TV", "Fire TV" or the TV's own. */
    static String other(Context c) {
        String s = stubbornPackage(c);
        return s == null ? c.getString(R.string.the_tvs_own_home) : s.contains("amazon") ? "Fire TV" : "Google TV";
    }

    /**
     * The other home screens' activities as "package/class" (an alias under both its names), so a
     * home screen coming up can be told from the rest of its app. Fallbacks (blank stand-ins that
     * only show when there's no home at all) are left out.
     */
    static Set<String> others(Context c) {
        Set<String> out = new HashSet<>();
        java.util.List<ResolveInfo> all = new java.util.ArrayList<>(c.getPackageManager().queryIntentActivities(home(), 0));
        if (Trouble.fireTv(c)) all.addAll(c.getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(FIRE_HOME), 0));
        for (ResolveInfo r : all) {
            if (r.activityInfo == null || r.activityInfo.name == null || r.activityInfo.applicationInfo == null
                    || c.getPackageName().equals(r.activityInfo.packageName)) continue;
            if (r.activityInfo.name.toLowerCase(Locale.ROOT).contains("fallback")) continue;
            if ((r.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) continue;
            out.add(r.activityInfo.packageName + "/" + r.activityInfo.name);
            if (r.activityInfo.targetActivity != null) out.add(r.activityInfo.packageName + "/" + r.activityInfo.targetActivity);
        }
        return out;
    }

    /**
     * Android's own question (the answer comes back to the activity's onActivityResult), or on
     * older TVs the home settings page. False when this TV offers neither.
     */
    static boolean ask(Activity a) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.app.role.RoleManager rm = a.getSystemService(android.app.role.RoleManager.class);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)) {
                    // for result: Android only answers an app it knows asked, and it knows from this
                    a.startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME), REQUEST);
                    return true;
                }
            } catch (RuntimeException ignored) {
                // Some OEM role services exist but refuse requests. Try a real settings page.
            }
        }
        Intent page = new Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!real(a, page)) return false;
        try {
            HomeKeys.letTvHomePass();
            a.startActivity(page);
            return true;
        } catch (RuntimeException e) {
            HomeKeys.cancelTvHomePass();
            return false;
        }
    }

    /**
     * Make Home open Aura, the best way this TV allows, and say what happened (null: Android is
     * asking on screen). Where Android won't hand Home over, the Home button service does it:
     * switched on by Aura itself once setup has allowed that, else on Android's Accessibility page.
     */
    static String make(Activity a) {
        if (external(a)) return a.getString(R.string.move_aura_internal);
        if (held(a)) return a.getString(R.string.home_now_opens_aura);
        if (HomeKeys.on(a) && HomeKeys.live) {
            HomeKeys.setTakeover(a, true);
            return a.getString(R.string.home_now_opens_aura);
        }
        if (keepsHome(a) || !askable(a)) {
            if (enableRedirect(a)) return a.getString(R.string.home_now_opens_aura);
            // the message first, then Android's page, where it's switched on by hand; Google TV's
            // usual Accessibility link leads nowhere, so without its own page, setup does it
            if (!byHand(a)) return restricted(a) ? a.getString(R.string.android_locks_that_switch)
                    : a.getString(R.string.setup_makes_home_open_aura);
            HomeKeys.setTakeover(a, true);
            waiting = true;
            final java.lang.ref.WeakReference<Activity> ref = new java.lang.ref.WeakReference<>(a);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                Activity cur = ref.get();
                if (!waiting || cur == null || cur.isFinishing() || cur.isDestroyed()) {
                    waiting = false;
                    return;
                }
                if (!openAccessibility(cur)) waiting = false;
            }, 2200);
            return a.getString(R.string.next_aura_switch_it_on, other(a));
        }
        return ask(a) ? null : a.getString(R.string.press_home_on_the_remote);
    }

    /** Sent to Android's Accessibility page to switch the service on: Aura says so once it's running. */
    static boolean waiting;

    /** Android 10's question exists on this TV. */
    private static boolean askable(Context c) {
        // before the question existed, the home settings page, where there is a real one (stock
        // Android TV answers it with an empty stand-in that closes at once)
        if (Build.VERSION.SDK_INT < 29) return real(c, new Intent(Settings.ACTION_HOME_SETTINGS));
        try {
            android.app.role.RoleManager rm = c.getSystemService(android.app.role.RoleManager.class);
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)) return true;
        } catch (RuntimeException ignored) {
        }
        return real(c, new Intent(Settings.ACTION_HOME_SETTINGS));
    }

    /**
     * Android already counts Aura as the home app, yet Home opens another launcher (an Nvidia Shield):
     * asking again only gets an instant yes with nothing on screen, and asking on that yes went round
     * and round, the row flickering and the remote crawling until Home was pressed a few times.
     * Remembered once seen, as a TV that said yes and still didn't change is the same TV next time.
     */
    static boolean ignoresChoice(Context c) {
        if (held(c)) return false;
        // only while a launcher that could be keeping Home is still there: with it gone (switched
        // off, uninstalled), Android is simply waiting to be asked, and asking works again
        if (others(c).isEmpty()) {
            Prefs.device(c).edit().remove(IGNORED).apply();
            return false;
        }
        if (Prefs.device(c).getBoolean(IGNORED, false)) return true;
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            android.app.role.RoleManager rm = c.getSystemService(android.app.role.RoleManager.class);
            return rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)
                    && rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Home stays with another launcher whatever is chosen: only the Home button service gets past it. */
    static boolean keepsHome(Context c) {
        return stubborn(c) || ignoresChoice(c);
    }

    /** Android answered yes and Home still doesn't open Aura: from now on the Home button service does it. */
    static void choiceIgnored(Context c) {
        Prefs.device(c).edit().putBoolean(IGNORED, true).apply();
    }

    /** Android won't hand Home over and Aura can't take it yet: the welcome walks through setting it up. */
    static boolean needsSetup(Context c) {
        return !held(c) && (keepsHome(c) || !askable(c)) && !(HomeKeys.on(c) && HomeKeys.live);
    }

    /**
     * The TV's real Accessibility page, or null. Google TV answers the usual link with a stub that
     * shows nothing (frameworkpackagestubs); its own Settings app keeps the page under a TV link.
     */
    static Intent accessibilityPage(Context c) {
        // Fire TV's page has Amazon's own switches and none for other apps
        if (Trouble.fireTv(c)) return null;
        for (String action : new String[]{"android.settings.ACCESSIBILITY_TV_OEM_LINK", Settings.ACTION_ACCESSIBILITY_SETTINGS}) {
            Intent i = new Intent(action);
            if (real(c, i)) return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return null;
    }

    /** An Android settings page that exists here, and isn't a stub standing in for one. */
    static boolean real(Context c, Intent i) {
        ResolveInfo r = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        if (r == null || r.activityInfo == null) return false;
        String pkg = r.activityInfo.packageName;
        String rawName = r.activityInfo.name;
        if (pkg == null || rawName == null) return false;
        String name = rawName.toLowerCase(Locale.ROOT);
        // a stand-in, by its app (frameworkpackagestubs) or by its own name (Android TV's
        // EmptyStubActivity, or Fire TV's CTSDummySettingsHandler — though Fire TV's
        // CTSDummyIntentHandler really opens its Accessibility page)
        boolean fireA11y = Settings.ACTION_ACCESSIBILITY_SETTINGS.equals(i.getAction())
                && name.contains("ctsdummyintenthandler");
        return !pkg.contains("stub")
                && !name.contains("stub")
                && (fireA11y || !name.contains("dummy"))
                && !"android".equals(pkg);
    }

    /**
     * Android 13+ greys out the Accessibility switch of an app installed from a file (a "restricted
     * setting"), and a TV has no menu to lift it: then only setup over debugging can switch it on.
     * "Ignored" is the same lock once Android has shown its message about it.
     */
    static boolean restricted(Context c) {
        if (Build.VERSION.SDK_INT < 33) return false;
        try {
            android.app.AppOpsManager ops = c.getSystemService(android.app.AppOpsManager.class);
            int mode = ops == null ? android.app.AppOpsManager.MODE_ALLOWED
                    : ops.unsafeCheckOpNoThrow("android:access_restricted_settings", android.os.Process.myUid(), c.getPackageName());
            return mode == android.app.AppOpsManager.MODE_ERRORED || mode == android.app.AppOpsManager.MODE_IGNORED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The Home button service can be switched on by hand here: a real page, and a switch that isn't locked. */
    static boolean byHand(Context c) {
        return accessibilityPage(c) != null && !restricted(c);
    }

    /** Android's Accessibility page, where the Home button service is switched on by hand. */
    static boolean openAccessibility(Activity a) {
        Intent i = accessibilityPage(a);
        if (i == null) return false;
        try {
            HomeKeys.letTvHomePass();
            a.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            HomeKeys.cancelTvHomePass();
            return false;
        }
    }
}

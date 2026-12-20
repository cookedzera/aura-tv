package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.wifi.WifiNetworkSuggestion;
import android.os.Build;
import android.provider.Settings;

import java.util.ArrayList;

/** Wi-Fi changes on modern targets require confirmation in system Settings. */
final class WifiApproval {
    static final int REQUEST = 705;

    private WifiApproval() { }

    static boolean required(Context c) {
        return Build.VERSION.SDK_INT >= 29 && c.getApplicationInfo().targetSdkVersion >= 29;
    }

    static String[] permissions(String permission) {
        if (Build.VERSION.SDK_INT >= 31 && android.Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)) {
            return new String[]{permission, android.Manifest.permission.ACCESS_COARSE_LOCATION};
        }
        return new String[]{permission};
    }

    // Resolve before asking for any password. Never give credentials to an implicit intent.
    static Intent destination(Context c) {
        if (Build.VERSION.SDK_INT < 30 || !(c instanceof Activity)) return null;
        try {
            Intent intent = new Intent(Settings.ACTION_WIFI_ADD_NETWORKS);
            ResolveInfo ri = c.getPackageManager().resolveActivity(intent,
                    PackageManager.MATCH_SYSTEM_ONLY | PackageManager.MATCH_DEFAULT_ONLY);
            ActivityInfo ai = ri == null ? null : ri.activityInfo;
            if (ai == null || !ai.exported || ai.applicationInfo == null
                    || (ai.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || "android".equals(ai.packageName)) return null;
            intent.setClassName(ai.packageName, ai.name);
            return Compat.resolvesAllowed(c, intent) ? intent : null;
        } catch (RuntimeException unsupported) {
            return null;
        }
    }

    static boolean start(Context c, String ssid, String pass) {
        Intent intent = destination(c);
        if (intent == null || Build.VERSION.SDK_INT < 30) return false;
        try {
            Modern.attach(intent, ssid, pass);
            ((Activity) c).startActivityForResult(intent, REQUEST);
            return true;
        } catch (RuntimeException unsupported) {
            return false;
        }
    }

    private static final class Modern {
        static void attach(Intent intent, String ssid, String pass) {
            WifiNetworkSuggestion.Builder builder = new WifiNetworkSuggestion.Builder().setSsid(ssid);
            if (pass != null) builder.setWpa2Passphrase(pass);
            ArrayList<WifiNetworkSuggestion> networks = new ArrayList<>(1);
            networks.add(builder.build());
            intent.putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, networks);
        }
    }

    static boolean saved(int result, Intent data) {
        if (result != Activity.RESULT_OK || data == null || Build.VERSION.SDK_INT < 30) return false;
        ArrayList<Integer> codes = data.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST);
        return codes != null && codes.size() == 1 && codes.get(0) != null
                && (codes.get(0) == Settings.ADD_WIFI_RESULT_SUCCESS
                || codes.get(0) == Settings.ADD_WIFI_RESULT_ALREADY_EXISTS);
    }
}

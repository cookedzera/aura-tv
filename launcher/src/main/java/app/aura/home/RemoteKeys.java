package app.aura.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.KeyEvent;

/** Names for the remote buttons Android has none for, and the Shield's own remote finder. */
final class RemoteKeys {
    private RemoteKeys() {
    }

    /**
     * Returns an intent to ring the NVIDIA Shield remote buzzer when Shield's built-in
     * Remote Locator app is installed; null on all other devices.
     */
    static Intent finder(Context c) {
        if (c == null) return null;
        PackageManager pm = c.getPackageManager();
        if (pm == null) return null;
        Intent explicit = new Intent(Intent.ACTION_MAIN)
                .setComponent(new ComponentName("com.nvidia.remotelocator",
                        "com.nvidia.remotelocator.ShieldRemoteLocatorActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (pm.resolveActivity(explicit, 0) != null) return explicit;
            Intent lb = pm.getLeanbackLaunchIntentForPackage("com.nvidia.remotelocator");
            if (lb != null) return lb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent launch = pm.getLaunchIntentForPackage("com.nvidia.remotelocator");
            if (launch != null) return launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /**
     * Human-readable labels for modern Android 12-15 remote keys (Star / MACRO_1, Profile,
     * VIDEO_APP_*, FEATURED_APP_*), HDMI-CEC menus, and MediaTek OEM hotkeys that older
     * Android {@link KeyEvent#keyCodeToString} prints as raw numbers or Japanese IME names.
     * Returns null for standard keys so {@link HomeKeys#keyName} formats them as usual.
     */
    static String label(int code) {
        switch (code) {
            case HomeKeys.KEYCODE_PROFILE_SWITCH: return "Profile";
            case HomeKeys.KEYCODE_MACRO_1: return "Star / Custom 1";
            case HomeKeys.KEYCODE_MACRO_1 + 1: return "Custom 2";
            case HomeKeys.KEYCODE_MACRO_1 + 2: return "Custom 3";
            case HomeKeys.KEYCODE_MACRO_1 + 3: return "Custom 4";
            case HomeKeys.KEYCODE_TV_CONTENTS_MENU: return "TV Menu";
            case HomeKeys.KEYCODE_TV_MEDIA_CONTEXT_MENU: return "Context Menu";
            case HomeKeys.KEYCODE_MEDIA_TOP_MENU: return "Top Menu";
            case KeyEvent.KEYCODE_LAST_CHANNEL: return "Last / Recall";
            case KeyEvent.KEYCODE_TV_INPUT: return "Input / Source";
            case KeyEvent.KEYCODE_SETTINGS: return "Settings";
            case KeyEvent.KEYCODE_NOTIFICATION: return "Quick Settings";
            case 3001:
            case 3002: return "Netflix button";
            case 3003: return "YouTube button";
            case 3004: return "Play Store button";
            case 3016: return "Prime Video button";
            case KeyEvent.KEYCODE_STEM_PRIMARY: return "App button";
            case KeyEvent.KEYCODE_STEM_1: return "App button 1";
            case KeyEvent.KEYCODE_STEM_2: return "App button 2";
            case KeyEvent.KEYCODE_STEM_3: return "App button 3";
            case KeyEvent.KEYCODE_KATAKANA_HIRAGANA: return "Hotkey 1";
            case KeyEvent.KEYCODE_YEN: return "Hotkey 2";
            case KeyEvent.KEYCODE_RO: return "Hotkey 3";
            case KeyEvent.KEYCODE_ZENKAKU_HANKAKU: return "Hotkey 4";
            case KeyEvent.KEYCODE_HENKAN: return "Hotkey 5";
            default:
                if (code >= HomeKeys.KEYCODE_VIDEO_APP_1 && code <= HomeKeys.KEYCODE_VIDEO_APP_1 + 7) {
                    return "Video app " + (code - HomeKeys.KEYCODE_VIDEO_APP_1 + 1);
                }
                if (code >= HomeKeys.KEYCODE_FEATURED_APP_1 && code <= HomeKeys.KEYCODE_FEATURED_APP_1 + 3) {
                    return "App shortcut " + (code - HomeKeys.KEYCODE_FEATURED_APP_1 + 1);
                }
                return null;
        }
    }
}

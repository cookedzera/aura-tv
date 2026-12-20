package app.aura.home;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

/**
 * MediaTek's Android 11 holds its whole system still for two seconds each time any app's timed job
 * comes due (some seventy times an hour on a Changhong-made TV: the picture plays on, the remote
 * doesn't), unless both of its "wake over the network" settings read 1. Its own Settings app writes
 * them as the word "true", which that check can't read, so the pause comes even with both switched on.
 * Written as it expects, they mean the same and the pause is gone, for every app's jobs. Nothing else
 * on that firmware acts on them (the hardware's switches are kept elsewhere). One that's off stays off.
 */
final class TvFreeze {
    private static final String[] KEYS = {"network_wol", "network_wow"};

    private TvFreeze() {
    }

    /** Both settings as the system reads them, if they're on and written as a word. Any thread. */
    static void mend(Context c) {
        if (!Compat.granted(c, Manifest.permission.WRITE_SECURE_SETTINGS)) return;
        ContentResolver cr = c.getContentResolver();
        try {
            for (String k : KEYS) {
                String v = Settings.Global.getString(cr, k);
                if (!"true".equals(v) && !"1".equals(v)) return;
            }
            for (String k : KEYS) if ("true".equals(Settings.Global.getString(cr, k))) Settings.Global.putString(cr, k, "1");
        } catch (RuntimeException ignored) {
            // a firmware that lets nobody write them
        }
    }
}

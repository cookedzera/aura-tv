package app.aura.home;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * Two of the TV's own switches, on TVs with MediaTek's settings service: it follows these global
 * settings and passes them on to the panel and to the sound chip, as the TV's own Settings do. Where
 * they aren't there (every other TV) nothing here does anything.
 */
final class MediaTek {
    /** 0: the panel's light is off and the sound goes on. 1: on. */
    static final String PICTURE = "power_picture_off";
    /** Dolby's processing, its User mode (the next two only work in it), the even volume, the clearer voices. */
    private static final String[] SOUND = {"sound_advanced_dolby_ap", "sound_advanced_sound_mode",
            "sound_advanced_volume_leveler", "sound_advanced_dialogue_enhancer"};
    private static final int[] NIGHT = {1, 10, 1, 2};
    private static final String DARK = "panel_dark", BEFORE = "night_sound_before";
    /** The black screen's own words are read first. */
    private static final long DARK_AFTER_MS = 2_700;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean dark;
    private static Runnable soon;

    private MediaTek() {
    }

    private static int read(Context c, String key) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), key, -1);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static boolean allowed(Context c) {
        return Compat.granted(c, Manifest.permission.WRITE_SECURE_SETTINGS);
    }

    /** "Screen off" came on or ended (main thread): the panel's light follows it, a moment after it came on. */
    static void dark(Context c, boolean on) {
        final Context app = c.getApplicationContext();
        if (soon != null) main.removeCallbacks(soon);
        soon = null;
        if (on) {
            if (!allowed(app) || read(app, PICTURE) < 0) return;
            main.postDelayed(soon = () -> {
                dark = true;
                new SafeThread(() -> panel(app), "panel").start();
            }, DARK_AFTER_MS);
        } else if (dark) {
            dark = false;
            new SafeThread(() -> panel(app), "panel").start();
        }
    }

    /** Aura is going down: not with the light off. */
    static void lightOn(Context c) {
        dark = false;
        panel(c);
    }

    /**
     * Once a minute while the light is off. If Aura ended without a word of its own (Android wanted the
     * memory), this starts its process again, and that puts the light on (see {@link AuraApp}).
     */
    public static class Look extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (dark) look(c);
        }
    }

    private static PendingIntent lookIntent(Context c) {
        return PendingIntent.getBroadcast(c, 0, new Intent(c, Look.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void look(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at = SystemClock.elapsedRealtime() + 60_000;
        PendingIntent pi = lookIntent(c);
        try {
            am.setExact(AlarmManager.ELAPSED_REALTIME, at, pi);
        } catch (SecurityException e) {
            am.set(AlarmManager.ELAPSED_REALTIME, at, pi);
        }
    }

    private static void unlook(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = PendingIntent.getBroadcast(c, 0, new Intent(c, Look.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_NO_CREATE);
        if (pi != null) {
            am.cancel(pi);
            pi.cancel();
        }
    }

    /** Aura's process starts: it may have ended with the light off. */
    static void recover(Context c) {
        if (Prefs.device(c).getBoolean(DARK, false)) panel(c);
    }

    /** The light as it's wanted by now, whichever of two quick changes gets here last. */
    private static synchronized void panel(Context c) {
        boolean off = dark;
        SharedPreferences p = Prefs.device(c);
        if (off == p.getBoolean(DARK, false)) return;
        // known before the light goes, so that it comes back whatever happens to Aura
        if (off) p.edit().putBoolean(DARK, true).commit();
        try {
            if (off) look(c);
            Settings.Global.putInt(c.getContentResolver(), PICTURE, off ? 0 : 1);
            if (!off) {
                p.edit().putBoolean(DARK, false).commit();
                // only once the light is really on: until then the look is what would bring it back
                unlook(c);
            }
        } catch (RuntimeException e) {
            if (off) {
                unlook(c);
                p.edit().putBoolean(DARK, false).commit();
            }
        }
    }

    // ---- night sound ---------------------------------------------------------------------------

    /** Whether this TV can even out loud and quiet itself, for any app and any sound. */
    static boolean canNightSound(Context c) {
        if (!allowed(c)) return false;
        for (String k : SOUND) if (read(c, k) < 0) return false;
        return true;
    }

    static boolean nightSound(Context c) {
        return read(c, SOUND[0]) == 1 && read(c, SOUND[1]) == NIGHT[1] && read(c, SOUND[2]) == 1;
    }

    /** Voices clearer, bangs softer; off again, each setting goes back unless it was changed in between. */
    static synchronized void nightSound(Context c, boolean on) {
        if (!canNightSound(c) || on == nightSound(c)) return;
        ContentResolver cr = c.getContentResolver();
        SharedPreferences p = Prefs.device(c);
        try {
            if (on) {
                StringBuilder b = new StringBuilder();
                for (String k : SOUND) b.append(read(c, k)).append(' ');
                p.edit().putString(BEFORE, b.toString().trim()).commit();
                for (int i = 0; i < SOUND.length; i++) Settings.Global.putInt(cr, SOUND[i], NIGHT[i]);
                return;
            }
            // switched on in the TV's own Settings: there's nothing to go back to but off
            String[] was = p.getString(BEFORE, "0 8 0 0").split(" ");
            for (int i = SOUND.length - 1; i >= 0; i--) {
                if (read(c, SOUND[i]) == NIGHT[i]) Settings.Global.putInt(cr, SOUND[i], Integer.parseInt(was[i]));
            }
            p.edit().remove(BEFORE).apply();
        } catch (RuntimeException e) {
            Trouble.caught("night sound", e);
        }
    }
}

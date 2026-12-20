package app.aura.home;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;

/**
 * Standby and the Gentle Sleep timer: in the last minute the volume eases down in small steps,
 * then the TV goes to standby and the volume is quietly put back for next time.
 * Standby uses a force-lock-only device admin granted over ADB; without it, the Home button
 * service (Android 9+) or the TV's own debugging link, if Aura has either.
 */
final class Power {
    static final String WARN_5M = "app.aura.home.action.WARN_5M", FADE = "app.aura.home.action.FADE",
            SLEEP = "app.aura.home.action.SLEEP", RESTORE = "app.aura.home.action.RESTORE";
    static final long FADE_MS = 60_000, WARN_5M_MS = 5 * 60_000L;
    static final int FADE_STEPS = 12;
    private static final int NOTE_ID = 77;
    private static final String CHANNEL_ID = "aura_sleep";

    /** Only ask at the point a person enables a timer. A denial must not cancel the timer. */
    static void offerWarnings(Context c) {
        // a build targeting Android 12 or older is asked by Android itself
        if (android.os.Build.VERSION.SDK_INT < 33 || c.getApplicationInfo().targetSdkVersion < 33
                || !(c instanceof android.app.Activity)
                || Profiles.kids(c) || Compat.granted(c, android.Manifest.permission.POST_NOTIFICATIONS)) return;
        android.app.Activity activity = (android.app.Activity) c;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        android.content.SharedPreferences device = Prefs.device(c);
        if (device.getBoolean("timer_notifications_asked", false)) return;
        try {
            activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 43);
            device.edit().putBoolean("timer_notifications_asked", true).apply();
        } catch (RuntimeException unsupported) {
            // Some TV builds omit the runtime permission activity.
        }
    }

    private static volatile long cachedSleepAt = -1;
    private static volatile long lastPendingCheckAt;

    private Power() { }

    private static SharedPreferences prefs(Context c) {
        return Prefs.device(c);
    }

    private static boolean admin(Context c) {
        try {
            DevicePolicyManager dpm = Compat.svc(c, DevicePolicyManager.class);
            return dpm != null && dpm.isAdminActive(new ComponentName(c, SleepAdmin.class));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Whether Aura can put the TV to standby at all: without a way, a sleep timer would only fade the sound. */
    static boolean canSleep(Context c) {
        return admin(c) || android.os.Build.VERSION.SDK_INT >= 28 && HomeKeys.live || Adb.on(c);
    }

    /** How often a dark "Screen off" screen checks whether the sound is still playing. */
    static final long QUIET_CHECK_MS = 30_000;

    /**
     * Screen off with the sound on: the TV is kept awake only while something plays, so once the
     * music ends (or is paused) its own sleep timer turns it off as usual.
     */
    static void holdWhilePlaying(android.app.Activity a) {
        MediaWatch.Playing p = MediaWatch.now(a);
        try {
            if (p != null && p.playing) a.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else a.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (RuntimeException ignored) {
        }
    }

    static boolean screenOff(Context c) {
        return screenOff(c, null);
    }

    /**
     * As {@link #screenOff(Context)}; {@code then} runs on the main thread once the TV has been sent
     * to standby. Over the debugging link that's known only when the command has run, and a link
     * that failed (debugging switched off since, the TV's adbd gone) never runs it.
     */
    static boolean screenOff(Context c, Runnable then) {
        if (admin(c)) {
            try {
                DevicePolicyManager dpm = Compat.svc(c, DevicePolicyManager.class);
                if (dpm != null) {
                    dpm.lockNow();
                    if (then != null) then.run();
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (HomeKeys.sleep()) {
            if (then != null) then.run();
            return true;
        }
        if (!Adb.on(c)) return false;
        // the remote's own Sleep key, through the TV's debugging link
        final Context app = c.getApplicationContext();
        new SafeThread(() -> {
            java.util.List<String> out = Adb.run(app, "input keyevent 223");
            if (then == null) return;
            boolean ok = out != null && !out.isEmpty() && !out.get(0).contains("Exception") && !out.get(0).contains("Error");
            if (ok) new android.os.Handler(android.os.Looper.getMainLooper()).post(then);
        }, "standby").start();
        return true;
    }

    static PendingIntent intent(Context c, String action, int step) {
        Intent i = new Intent(c, SleepReceiver.class).setAction(action).putExtra("step", step);
        return PendingIntent.getBroadcast(c, 7, i, (android.os.Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0) | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void schedule(Context c, String action, int step, long at) {
        AlarmManager am = Compat.svc(c, AlarmManager.class);
        if (am == null) return;
        PendingIntent pi = intent(c, action, step);
        try {
            // Doze, and the alarm that pierces it, arrived in Android 6
            if (android.os.Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (SecurityException e) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                else am.set(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (RuntimeException ignored) {
            }
        } catch (RuntimeException ignored) {
        }
    }

    /** Whether an alarm of this kind is still set: after a restart there are none, whatever was saved. */
    private static boolean pending(Context c, String action) {
        Intent i = new Intent(c, SleepReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(c, 7, i, (android.os.Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0)
                | PendingIntent.FLAG_NO_CREATE) != null;
    }

    /**
     * Sleep when what's playing ends: its end, plus a little for the credits to start. When the
     * fade begins it looks again (a pause or a skip moves the end) and waits on if it isn't near.
     */
    static boolean setSleepAtEnd(Context c) {
        long left = MediaWatch.remainingMs(c);
        if (left < 2 * 60_000L || left > 6 * 3_600_000L) return false;
        setSleep(c, 0);
        long now = System.currentTimeMillis(), at = now + left + 20_000;
        if (at - now > WARN_5M_MS + 60_000L) schedule(c, WARN_5M, 0, at - WARN_5M_MS);
        schedule(c, FADE, 0, Math.max(now + 1_000, at - FADE_MS));
        prefs(c).edit().putLong("sleepAt", at).putBoolean("sleepEnd", true).apply();
        cachedSleepAt = at;
        lastPendingCheckAt = now;
        return true;
    }

    static boolean atEnd(Context c) {
        return prefs(c).getBoolean("sleepEnd", false) && prefs(c).contains("sleepAt");
    }

    /** The longest sleep timer: a day. */
    static final int MAX_SLEEP_MIN = 1440;

    static void setSleep(Context c, int minutes) {
        minutes = Math.min(minutes, MAX_SLEEP_MIN);
        prefs(c).edit().remove("sleepEnd").apply();
        AlarmManager am = Compat.svc(c, AlarmManager.class);
        if (am != null) {
            for (String a : new String[]{WARN_5M, FADE, SLEEP, RESTORE}) {
                PendingIntent pi = intent(c, a, 0);
                am.cancel(pi);
                pi.cancel();
            }
        }
        cancelSleepNotification(c);
        restoreVolume(c);
        if (minutes <= 0) {
            prefs(c).edit().remove("sleepAt").apply();
            cachedSleepAt = 0;
            return;
        }
        long now = System.currentTimeMillis(), at = now + minutes * 60_000L;
        if (minutes >= 10) schedule(c, WARN_5M, 0, at - WARN_5M_MS);
        schedule(c, FADE, 0, Math.max(now + 1_000, at - FADE_MS));
        prefs(c).edit().putLong("sleepAt", at).apply();
        cachedSleepAt = at;
        lastPendingCheckAt = now;
    }

    /** Five minutes left on the sleep timer: a quiet heads-up notification over whatever app is open. */
    static void warnFiveMinutes(Context c) {
        long left = sleepLeftMs(c);
        if (left < 60_000L) return;
        postSleepNotification(c, c.getString(R.string.sleep_timer),
                c.getString(R.string.tv_will_fade_out_and_sleep, Words.minutes(5)), false, 0);
    }

    /** Posts a TV-extended notification (with optional 60-second system countdown during the final fade). */
    private static void postSleepNotification(Context c, String title, String text, boolean countdown, long durationMs) {
        try {
            android.app.NotificationManager nm = Compat.svc(c, android.app.NotificationManager.class);
            if (nm == null) return;
            android.app.Notification.Builder b;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        CHANNEL_ID, c.getString(R.string.sleep_timer), android.app.NotificationManager.IMPORTANCE_HIGH);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
                b = new android.app.Notification.Builder(c, CHANNEL_ID);
            } else {
                b = new android.app.Notification.Builder(c);
            }
            PendingIntent openPi = PendingIntent.getActivity(c, 78,
                    HomeActivity.intentFor(c).putExtra("aura_cc", ""),
                    (android.os.Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0) | PendingIntent.FLAG_UPDATE_CURRENT);
            b.setSmallIcon(R.drawable.ic_moon)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(openPi)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true);
            if (countdown) {
                android.os.Bundle extras = new android.os.Bundle();
                extras.putBoolean("timer_notification", true);
                extras.putLong("timer_duration", durationMs);
                b.addExtras(extras);
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                // published only from Android 15; before, a system-only class Android may keep from
                // apps, which threw past the catch below and closed Aura as the timer's heads-up came
                try {
                    b.extend(new android.app.Notification.TvExtender());
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
            nm.notify(NOTE_ID, b.build());
        } catch (RuntimeException ignored) {
        }
    }

    static void cancelSleepNotification(Context c) {
        try {
            android.app.NotificationManager nm = Compat.svc(c, android.app.NotificationManager.class);
            if (nm != null) nm.cancel(NOTE_ID);
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * The TV's screen went off while a sleep timer still had time left (someone switched the TV off
     * by hand before the timer ended): cancel the timer and put the volume back so it doesn't fire
     * later or leave the sound faded on next wake.
     */
    static void onScreenOff(Context c) {
        SharedPreferences p = prefs(c);
        long at = p.getLong("sleepAt", 0);
        if (at > 0 && at - System.currentTimeMillis() > 15_000L) {
            setSleep(c, 0);
        }
    }

    /** One step of the fade; the first step remembers the volume to come back to. */
    static void fadeStep(Context c, int step) {
        AudioManager am = Compat.svc(c, AudioManager.class);
        SharedPreferences p = prefs(c);
        // sleeping when it ends: paused or skipped back meanwhile, the end has moved, so wait for it
        if (step == 0 && p.getBoolean("sleepEnd", false)) {
            long left = MediaWatch.remainingMs(c);
            if (left > FADE_MS + 30_000) {
                long at = System.currentTimeMillis() + left + 20_000;
                p.edit().putLong("sleepAt", at).apply();
                schedule(c, FADE, 0, at - FADE_MS);
                return;
            }
        }
        if (step == 0) {
            postSleepNotification(c, c.getString(R.string.sleep_timer),
                    c.getString(R.string.tv_will_fade_out_and_sleep, Words.minutes(1)), true, FADE_MS);
        }
        if (am == null || am.isVolumeFixed()) {
            long at = p.getLong("sleepAt", 0);
            if (at > System.currentTimeMillis() + 1_000) schedule(c, SLEEP, 0, at);
            else sleepNow(c);
            return;
        }
        if (step == 0) p.edit().putInt("sleepVol", am.getStreamVolume(AudioManager.STREAM_MUSIC)).apply();
        // turned up during the fade: someone's still watching, so the timer stops and the sound stays
        int set = p.getInt("sleepSet", -1);
        if (step > 0 && set >= 0 && am.getStreamVolume(AudioManager.STREAM_MUSIC) > set) {
            p.edit().remove("sleepVol").remove("sleepSet").apply();
            setSleep(c, 0);
            return;
        }
        int start = p.getInt("sleepVol", am.getStreamVolume(AudioManager.STREAM_MUSIC));
        float left = 1f - (step + 1) / (float) FADE_STEPS;
        // ease-out: most of the drop happens early, the last steps are barely audible changes
        int to = Math.round(start * left * left);
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0);
        } catch (RuntimeException ignored) {
        }
        p.edit().putInt("sleepSet", to).apply();
        long next = System.currentTimeMillis() + FADE_MS / FADE_STEPS;
        if (step + 1 < FADE_STEPS) schedule(c, FADE, step + 1, next);
        else schedule(c, SLEEP, 0, next);
    }

    static void sleepNow(Context c) {
        sleepNow(c, null);
    }

    static void sleepNow(Context c, Runnable done) {
        cancelSleepNotification(c);
        prefs(c).edit().remove("sleepAt").remove("sleepEnd").apply();
        cachedSleepAt = 0;
        // put the volume back once the panel is off, so it's normal the next time the TV wakes. Had
        // nothing switched it off, the sound stays faded rather than coming back loud in the night:
        // it's put back when Aura is next on screen
        final Context app = c.getApplicationContext();
        if (admin(c)) {
            try {
                DevicePolicyManager dpm = Compat.svc(c, DevicePolicyManager.class);
                if (dpm != null) {
                    dpm.lockNow();
                    schedule(app, RESTORE, 0, System.currentTimeMillis() + 4_000);
                    if (done != null) done.run();
                    return;
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (HomeKeys.sleep()) {
            schedule(app, RESTORE, 0, System.currentTimeMillis() + 4_000);
            if (done != null) done.run();
            return;
        }
        if (!Adb.on(c)) {
            if (done != null) done.run();
            return;
        }
        new SafeThread(() -> {
            try {
                java.util.List<String> out = Adb.run(app, "input keyevent 223");
                if (out != null && !out.isEmpty() && !out.get(0).contains("Exception") && !out.get(0).contains("Error")) {
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .post(() -> schedule(app, RESTORE, 0, System.currentTimeMillis() + 4_000));
                }
            } finally {
                if (done != null) done.run();
            }
        }, "standby").start();
    }

    /** A fade that ended without standby left the volume low: back to normal now someone's here. */
    static void recover(Context c) {
        SharedPreferences p = prefs(c);
        if (p.contains("sleepVol") && !p.contains("sleepAt") && !pending(c, FADE) && !pending(c, SLEEP)) restoreVolume(c);
    }

    static void restoreVolume(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("sleepVol")) return;
        try {
            AudioManager am = Compat.svc(c, AudioManager.class);
            if (am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, p.getInt("sleepVol", 0), 0);
        } catch (RuntimeException ignored) {
        }
        p.edit().remove("sleepVol").remove("sleepSet").apply();
    }

    static long sleepLeftMs(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("sleepAt")) {
            cachedSleepAt = 0;
            return 0;
        }
        long now = System.currentTimeMillis();
        long at = p.getLong("sleepAt", 0);
        long left = at - now;
        if (left <= 0) {
            p.edit().remove("sleepAt").apply();
            cachedSleepAt = 0;
            return 0;
        }
        // the TV restarted since it was set: the alarms went with it (checked once, not on every tick)
        if (cachedSleepAt != at || now - lastPendingCheckAt > 60_000L) {
            lastPendingCheckAt = now;
            if (!pending(c, FADE) && !pending(c, SLEEP)) {
                p.edit().remove("sleepAt").apply();
                cachedSleepAt = 0;
                return 0;
            }
            cachedSleepAt = at;
        }
        return left;
    }
}

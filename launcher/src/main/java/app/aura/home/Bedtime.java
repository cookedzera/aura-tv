package app.aura.home;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.DateFormatSymbols;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Bedtime and Kids profile auto-schedule: warns 5 minutes ahead, then gently sleeps the TV and/or
 * switches to a Kids profile on scheduled evenings, with an optional morning restore back to the
 * previous grown-up profile.
 */
final class Bedtime {
    static final String WARN_5M = "app.aura.home.action.BEDTIME_WARN_5M",
            TRIGGER = "app.aura.home.action.BEDTIME_TRIGGER",
            WAKE = "app.aura.home.action.BEDTIME_WAKE";
    static final String ACT_SLEEP = "sleep", ACT_KIDS = "kids", ACT_BOTH = "kids_sleep";

    static final int REQ_WARN = 17, REQ_TRIGGER = 18, REQ_WAKE = 19;
    private static final int NOTE_ID = 79;
    private static final int NOTE_PI_REQ = 80;
    private static final String CHANNEL_ID = "aura_bedtime";
    private static final long WARN_5M_MS = 5 * 60_000L;

    private static final String KEY_ON = "bedtime_on";
    private static final String KEY_HOUR = "bedtime_hour";
    private static final String KEY_MIN = "bedtime_min";
    private static final String KEY_ACTION = "bedtime_action";
    private static final String KEY_PROFILE = "bedtime_profile";
    private static final String KEY_DAYS = "bedtime_days";
    private static final String KEY_WAKE_ON = "bedtime_wake_on";
    private static final String KEY_WAKE_HOUR = "bedtime_wake_hour";
    private static final String KEY_WAKE_MIN = "bedtime_wake_min";
    private static final String KEY_PREV_PROFILE = "bedtime_prev_profile";
    /** The kids' profile bedtime itself switched to: morning restore undoes only that switch. */
    private static final String KEY_SWITCHED_TO = "bedtime_switched_to";

    static final class Config {
        boolean enabled;
        int hour = 21, minute = 0;
        String action = ACT_SLEEP;
        String kidsProfileId = "";
        int daysMask = 0x7F; // bit 0 = Sun (Calendar.SUNDAY-1) .. bit 6 = Sat
        boolean wakeEnabled;
        int wakeHour = 7, wakeMinute = 0;
    }

    interface Listener {
        void onWarnFiveMinutes();

        void onSwitchedProfile(String profileId);
    }

    static volatile Listener listener;

    private Bedtime() { }

    // ---- configuration -----------------------------------------------------------------------

    static Config load(Context c) {
        SharedPreferences p = Prefs.device(c);
        Config cfg = new Config();
        cfg.enabled = p.getBoolean(KEY_ON, false);
        cfg.hour = clamp(p.getInt(KEY_HOUR, 21), 0, 23);
        cfg.minute = clamp(p.getInt(KEY_MIN, 0), 0, 59);
        cfg.action = sanitizeAction(p.getString(KEY_ACTION, ACT_SLEEP));
        String prof = p.getString(KEY_PROFILE, "");
        cfg.kidsProfileId = prof != null ? prof.trim() : "";
        cfg.daysMask = p.getInt(KEY_DAYS, 0x7F) & 0x7F;
        cfg.wakeEnabled = p.getBoolean(KEY_WAKE_ON, false);
        cfg.wakeHour = clamp(p.getInt(KEY_WAKE_HOUR, 7), 0, 23);
        cfg.wakeMinute = clamp(p.getInt(KEY_WAKE_MIN, 0), 0, 59);
        return cfg;
    }

    static void save(Context c, Config cfg) {
        if (cfg == null) return;
        int hour = clamp(cfg.hour, 0, 23);
        int minute = clamp(cfg.minute, 0, 59);
        String action = sanitizeAction(cfg.action);
        String profile = cfg.kidsProfileId != null ? cfg.kidsProfileId.trim() : "";
        int days = cfg.daysMask & 0x7F;
        int wakeHour = clamp(cfg.wakeHour, 0, 23);
        int wakeMinute = clamp(cfg.wakeMinute, 0, 59);
        Prefs.device(c).edit()
                .putBoolean(KEY_ON, cfg.enabled)
                .putInt(KEY_HOUR, hour)
                .putInt(KEY_MIN, minute)
                .putString(KEY_ACTION, action)
                .putString(KEY_PROFILE, profile)
                .putInt(KEY_DAYS, days)
                .putBoolean(KEY_WAKE_ON, cfg.wakeEnabled)
                .putInt(KEY_WAKE_HOUR, wakeHour)
                .putInt(KEY_WAKE_MIN, wakeMinute)
                .apply();
        reschedule(c);
    }

    static JSONObject toJson(Context c) {
        Config cfg = load(c);
        JSONObject obj = new JSONObject();
        try {
            obj.put("enabled", cfg.enabled)
                    .put("hour", cfg.hour)
                    .put("minute", cfg.minute)
                    .put("action", cfg.action)
                    .put("kidsProfileId", cfg.kidsProfileId)
                    .put("daysMask", cfg.daysMask)
                    .put("wakeEnabled", cfg.wakeEnabled)
                    .put("wakeHour", cfg.wakeHour)
                    .put("wakeMinute", cfg.wakeMinute);
        } catch (JSONException ignored) {
        }
        return obj;
    }

    static boolean fromJson(Context c, JSONObject obj) {
        if (obj == null) return false;
        Config cfg = load(c);
        cfg.enabled = obj.optBoolean("enabled", cfg.enabled);
        cfg.hour = clamp(obj.optInt("hour", cfg.hour), 0, 23);
        cfg.minute = clamp(obj.optInt("minute", cfg.minute), 0, 59);
        cfg.action = sanitizeAction(obj.optString("action", cfg.action));
        cfg.kidsProfileId = obj.optString("kidsProfileId", cfg.kidsProfileId).trim();
        cfg.daysMask = obj.optInt("daysMask", cfg.daysMask) & 0x7F;
        cfg.wakeEnabled = obj.optBoolean("wakeEnabled", cfg.wakeEnabled);
        cfg.wakeHour = clamp(obj.optInt("wakeHour", cfg.wakeHour), 0, 23);
        cfg.wakeMinute = clamp(obj.optInt("wakeMinute", cfg.wakeMinute), 0, 59);
        save(c, cfg);
        return true;
    }

    // ---- scheduling --------------------------------------------------------------------------

    static void reschedule(Context c) {
        AlarmManager am = Compat.svc(c, AlarmManager.class);
        if (am != null) {
            cancelAlarm(c, am, WARN_5M, REQ_WARN);
            cancelAlarm(c, am, TRIGGER, REQ_TRIGGER);
            cancelAlarm(c, am, WAKE, REQ_WAKE);
        }
        Config cfg = load(c);
        if (!cfg.enabled || am == null) return;
        Calendar now = Calendar.getInstance();
        long nowMs = now.getTimeInMillis();
        long at = nextTriggerMs(now, cfg.hour, cfg.minute, cfg.daysMask);
        if (at > 0) {
            scheduleAlarm(c, am, TRIGGER, REQ_TRIGGER, at);
            if (at - nowMs > WARN_5M_MS) {
                scheduleAlarm(c, am, WARN_5M, REQ_WARN, at - WARN_5M_MS);
            }
        }
        if (cfg.wakeEnabled) {
            int wakeMask = wakeDaysMask(cfg.daysMask, cfg.hour, cfg.minute, cfg.wakeHour, cfg.wakeMinute);
            long wakeAt = nextTriggerMs(now, cfg.wakeHour, cfg.wakeMinute, wakeMask);
            if (wakeAt > 0) {
                scheduleAlarm(c, am, WAKE, REQ_WAKE, wakeAt);
            }
        }
    }

    /**
     * Weekday mask for the morning wake alarm: when wake time is at or before bedtime (crossing
     * midnight), each active bedtime weekday bit (0 = Sun .. 6 = Sat) rotates forward by one day.
     */
    static int wakeDaysMask(int daysMask, int bedHour, int bedMinute, int wakeHour, int wakeMinute) {
        int mask = daysMask & 0x7F;
        if (mask == 0) return 0;
        int bedMinutes = clamp(bedHour, 0, 23) * 60 + clamp(bedMinute, 0, 59);
        int wakeMinutes = clamp(wakeHour, 0, 23) * 60 + clamp(wakeMinute, 0, 59);
        if (wakeMinutes <= bedMinutes) {
            return ((mask << 1) & 0x7F) | ((mask >> 6) & 1);
        }
        return mask;
    }

    /**
     * Pure calculation of the next scheduled trigger timestamp in epoch milliseconds strictly
     * after {@code now}, scanning offsets 0..7 days ahead. Returns {@code -1} if {@code daysMask}
     * has no active days.
     */
    static long nextTriggerMs(Calendar now, int hour, int minute, int daysMask) {
        if (now == null) return -1L;
        int mask = daysMask & 0x7F;
        if (mask == 0) return -1L;
        int h = clamp(hour, 0, 23);
        int m = clamp(minute, 0, 59);
        long nowMs = now.getTimeInMillis();
        for (int offset = 0; offset <= 7; offset++) {
            Calendar cand = (Calendar) now.clone();
            cand.add(Calendar.DAY_OF_YEAR, offset);
            cand.set(Calendar.HOUR_OF_DAY, h);
            cand.set(Calendar.MINUTE, m);
            cand.set(Calendar.SECOND, 0);
            cand.set(Calendar.MILLISECOND, 0);
            int bit = 1 << (cand.get(Calendar.DAY_OF_WEEK) - 1);
            if ((mask & bit) != 0 && cand.getTimeInMillis() > nowMs) {
                return cand.getTimeInMillis();
            }
        }
        return -1L;
    }

    private static PendingIntent alarmIntent(Context c, String action, int reqCode, int mode) {
        Intent i = new Intent(c, SleepReceiver.class).setAction(action);
        int flags = (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0) | mode;
        return PendingIntent.getBroadcast(c, reqCode, i, flags);
    }

    private static void cancelAlarm(Context c, AlarmManager am, String action, int reqCode) {
        PendingIntent pi = alarmIntent(c, action, reqCode, PendingIntent.FLAG_NO_CREATE);
        if (pi == null) return;
        am.cancel(pi);
        pi.cancel();
    }

    private static void scheduleAlarm(Context c, AlarmManager am, String action, int reqCode, long at) {
        PendingIntent pi = alarmIntent(c, action, reqCode, PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            if (Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (SecurityException e) {
            try {
                if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                else am.set(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (RuntimeException ignored) {
            }
        } catch (RuntimeException ignored) {
        }
    }

    // ---- formatting --------------------------------------------------------------------------

    static String formatTime(Context c, int hour, int minute) {
        int h = clamp(hour, 0, 23);
        int m = clamp(minute, 0, 59);
        if (DateFormat.is24HourFormat(c)) {
            return String.format(Locale.getDefault(), "%02d:%02d", h, m);
        }
        int h12 = h % 12;
        if (h12 == 0) h12 = 12;
        String[] ampm = new DateFormatSymbols(Locale.getDefault()).getAmPmStrings();
        String suffix = ampm[h < 12 ? Calendar.AM : Calendar.PM];
        return String.format(Locale.getDefault(), "%d:%02d %s", h12, m, suffix);
    }

    static String summary(Context c) {
        Config cfg = load(c);
        if (!cfg.enabled) return c.getString(R.string.bedtime_off);
        int actRes = ACT_KIDS.equals(cfg.action) ? R.string.bedtime_act_kids
                : ACT_BOTH.equals(cfg.action) ? R.string.bedtime_act_both
                : R.string.bedtime_act_sleep;
        return formatTime(c, cfg.hour, cfg.minute) + " · " + c.getString(actRes);
    }

    // ---- alarm handlers ----------------------------------------------------------------------

    static void onWarn5m(Context c) {
        Config cfg = load(c);
        if (!cfg.enabled) return;
        if (ACT_KIDS.equals(cfg.action) && resolveKidsProfile(c, cfg.kidsProfileId) == null) return;
        postNotification(c, c.getString(R.string.bedtime_schedule), c.getString(R.string.bedtime_warn_5m));
        notifyMain(() -> {
            Listener l = listener;
            if (l != null) l.onWarnFiveMinutes();
        });
    }

    static void onTrigger(Context c) {
        Config cfg = load(c);
        if (!cfg.enabled) return;

        if (ACT_KIDS.equals(cfg.action) || ACT_BOTH.equals(cfg.action)) {
            String targetId = resolveKidsProfile(c, cfg.kidsProfileId);
            if (targetId != null) {
                String cur = Profiles.current(c);
                SharedPreferences.Editor e = Prefs.device(c).edit();
                if (!Profiles.kids(c) && !targetId.equals(cur)) {
                    // a grown-up's profile handed to a child: remember both ends, for the morning
                    e.putString(KEY_PREV_PROFILE, cur).putString(KEY_SWITCHED_TO, targetId);
                } else {
                    // no switch tonight: an older night's record (its morning restore was off) is spent
                    e.remove(KEY_PREV_PROFILE).remove(KEY_SWITCHED_TO);
                }
                e.apply();
                Profiles.use(c, targetId);
                final String switched = targetId;
                notifyMain(() -> {
                    Listener l = listener;
                    if (l != null) l.onSwitchedProfile(switched);
                });
            }
        }

        if (ACT_SLEEP.equals(cfg.action) || ACT_BOTH.equals(cfg.action)) {
            if (Power.canSleep(c)) {
                Power.setSleep(c, 1);
            } else {
                postNotification(c, c.getString(R.string.bedtime_schedule),
                        c.getString(R.string.the_sleep_timer_needs_setup));
            }
        }

        reschedule(c);
    }

    static void onWake(Context c) {
        Config cfg = load(c);
        if (!cfg.enabled || !cfg.wakeEnabled) return;

        // Only the switch bedtime made is undone, once, and only while that kids' profile is still
        // the one in use: a kids' profile chosen by hand, or another chosen since, stays.
        SharedPreferences dev = Prefs.device(c);
        String switchedTo = dev.getString(KEY_SWITCHED_TO, null);
        String saved = dev.getString(KEY_PREV_PROFILE, null);
        dev.edit().remove(KEY_PREV_PROFILE).remove(KEY_SWITCHED_TO).apply();
        if (switchedTo != null && switchedTo.equals(Profiles.current(c)) && Profiles.kids(c)) {
            String prev = Profiles.exists(c, saved) && !Profiles.isKids(c, saved) ? saved : Profiles.MAIN;
            Profiles.use(c, prev);
            notifyMain(() -> {
                Listener l = listener;
                if (l != null) l.onSwitchedProfile(prev);
            });
        }

        reschedule(c);
    }

    // ---- helpers -----------------------------------------------------------------------------

    /**
     * The kids' profile to switch to: the chosen one while it's still a kids' profile, else any
     * kids' profile; null when there's none left, and the profile in use stays.
     */
    private static String resolveKidsProfile(Context c, String preferredId) {
        List<Profiles.Profile> all = Profiles.all(c);
        if (preferredId != null && !preferredId.isEmpty()) {
            for (Profiles.Profile p : all) {
                if (p.kids && preferredId.equals(p.id)) return p.id;
            }
        }
        for (Profiles.Profile p : all) {
            if (p.kids) return p.id;
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static void postNotification(Context c, String title, String text) {
        try {
            NotificationManager nm = Compat.svc(c, NotificationManager.class);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, c.getString(R.string.bedtime_schedule), NotificationManager.IMPORTANCE_HIGH);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
                b = new Notification.Builder(c, CHANNEL_ID);
            } else {
                b = new Notification.Builder(c);
            }
            PendingIntent openPi = PendingIntent.getActivity(c, NOTE_PI_REQ,
                    HomeActivity.intentFor(c).putExtra("aura_cc", ""),
                    (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0) | PendingIntent.FLAG_UPDATE_CURRENT);
            b.setSmallIcon(R.drawable.ic_moon)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(openPi)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true);
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    b.extend(new Notification.TvExtender());
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
            nm.notify(NOTE_ID, b.build());
        } catch (RuntimeException ignored) {
        }
    }

    private static void notifyMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else new Handler(Looper.getMainLooper()).post(r);
    }

    private static String sanitizeAction(String action) {
        if (ACT_KIDS.equals(action) || ACT_BOTH.equals(action) || ACT_SLEEP.equals(action)) return action;
        return ACT_SLEEP;
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : Math.min(v, max);
    }
}

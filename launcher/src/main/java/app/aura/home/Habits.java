package app.aura.home;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Process;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;

/**
 * Viewing habits from Android's own usage history (granted once over ADB, read on-device only):
 * which apps you open at this hour, and how long you've spent in apps today.
 */
final class Habits {
    private static final long DAY = 86_400_000L;
    /** UsageEvents.Event.SCREEN_NON_INTERACTIVE, which Android names from 9 on; older TVs simply never send it. */
    private static final int SCREEN_OFF = 16;
    private static final java.util.Set<String> SYSTEM_NOISE = new java.util.HashSet<>(java.util.Arrays.asList(
            "com.amazon.venezia", "com.amazon.vizzini", "com.amazon.tv.launcher", "com.amazon.firehomestarter",
            "com.amazon.tv.leanbacklauncher", "com.amazon.tv.settings", "com.amazon.tv.settings.v2",
            "com.amazon.tv.quicksettings.ui", "com.amazon.ssm", "com.amazon.device.settings",
            "com.amazon.ags.app", "com.amazon.cost.androidtvoobe", "com.amazon.avls.experience", "com.amazon.ftv.profilepicker",
            "com.google.android.apps.tv.launcherx",
            "com.google.android.tvlauncher", "com.google.android.tungsten.setupwraith",
            "com.google.android.katniss", "com.android.tv.settings", "com.android.settings",
            "com.android.systemui", "com.android.vending", "com.realtek.keyintercept"
    ));

    private Habits() { }

    /**
     * System launchers, voice overlays, app stores and settings pages that aren't viewing apps:
     * excluded from recent apps, For You habits, and daily screen time.
     */
    static boolean isSystemNoise(String pkg) {
        return pkg == null || SYSTEM_NOISE.contains(pkg);
    }

    static boolean granted(Context c) {
        AppOpsManager ops = Compat.svc(c, AppOpsManager.class);
        if (ops == null) return false;
        // the same check under its older name before Android 10
        @SuppressWarnings("deprecation")
        int mode = android.os.Build.VERSION.SDK_INT >= 29
                ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.getPackageName())
                : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    /**
     * How strongly each app belongs to this hour: visits in the same hour count fully, the
     * neighbouring hours by half, and older days fade (about two weeks' half-life).
     */
    static Map<String, Float> forNow(Context c) {
        return forNow(c, null);
    }

    /**
     * Lightweight lock for in-memory caches; {@link #QUERY_LOCK} serializes background
     * {@link UsageStatsManager} IPC so main-thread callers never stall on usage-stats queries. Lock order:
     * QUERY_LOCK -> CACHE_LOCK. {@link #STORE_LOCK} is for the list of opened apps kept on the TV
     * ({@link #opened}, {@link #recent}, {@link #close}): held while it's written to storage, so never
     * taken on the main thread.
     */
    private static final Object CACHE_LOCK = new Object(), QUERY_LOCK = new Object(), STORE_LOCK = new Object();

    /** The last scores worked out, for which hour and when: four weeks of history isn't read on every press of Home. */
    private static Map<String, Float> keptScore;
    private static java.util.Set<String> keptUsed;
    private static int keptHour = -1;
    private static long keptAt;

    /**
     * As {@link #forNow(Context)}; {@code used}, when given, also gets every app opened in those four
     * weeks, at any hour. Reading four weeks of Android's usage history is thousands of events on a
     * TV used every day, and every return to home asked again: the answer is kept for ten minutes
     * within the same hour, when it can hardly have changed.
     */
    static Map<String, Float> forNow(Context c, java.util.Set<String> used) {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        long at = android.os.SystemClock.elapsedRealtime();
        synchronized (CACHE_LOCK) {
            if (keptScore != null && hour == keptHour && at - keptAt < 10 * 60_000L) {
                if (used != null) used.addAll(keptUsed);
                return new HashMap<>(keptScore);
            }
        }
        synchronized (QUERY_LOCK) {
            hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            at = android.os.SystemClock.elapsedRealtime();
            synchronized (CACHE_LOCK) {
                if (keptScore != null && hour == keptHour && at - keptAt < 10 * 60_000L) {
                    if (used != null) used.addAll(keptUsed);
                    return new HashMap<>(keptScore);
                }
            }
            java.util.Set<String> seen = new java.util.HashSet<>();
            Map<String, Float> score = scores(c, seen);
            synchronized (CACHE_LOCK) {
                keptScore = score;
                keptUsed = seen;
                keptHour = hour;
                keptAt = at;
            }
            if (used != null) used.addAll(seen);
            return new HashMap<>(score);
        }
    }

    private static Map<String, Float> scores(Context c, java.util.Set<String> used) {
        Map<String, Float> score = new HashMap<>();
        if (!granted(c)) return score;
        UsageStatsManager usm = Compat.svc(c, UsageStatsManager.class);
        if (usm == null) return score;
        long now = System.currentTimeMillis();
        UsageEvents events = usm.queryEvents(now - 28 * DAY, now);
        if (events == null) return score;
        UsageEvents.Event e = new UsageEvents.Event();
        Calendar cal = Calendar.getInstance();
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int today = cal.get(Calendar.DAY_OF_WEEK);
        boolean weekend = today == Calendar.SATURDAY || today == Calendar.SUNDAY;
        String self = c.getPackageName(), lastPkg = null;
        long lastT = 0;
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            if (e.getEventType() != UsageEvents.Event.MOVE_TO_FOREGROUND) continue;
            String p = e.getPackageName();
            if (p == null || p.equals(self) || isSystemNoise(p)) continue;
            long t = e.getTimeStamp();
            // one visit, not every screen inside the app
            boolean sameVisit = p.equals(lastPkg) && t - lastT < 10 * 60_000L;
            lastPkg = p;
            lastT = t;
            if (sameVisit) continue;
            if (used != null) used.add(p);
            cal.setTimeInMillis(t);
            int dh = Math.abs(cal.get(Calendar.HOUR_OF_DAY) - hour);
            dh = Math.min(dh, 24 - dh);
            float w = dh == 0 ? 1f : dh == 1 ? 0.45f : 0f;
            if (w == 0f) continue;
            // a Saturday morning isn't a Monday morning: the same kind of day counts fully, the other less
            int dow = cal.get(Calendar.DAY_OF_WEEK);
            if ((dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) != weekend) w *= 0.35f;
            w *= (float) Math.exp(-(now - t) / (double) DAY / 14.0);
            Float old = score.get(p);
            score.put(p, old == null ? w : old + w);
        }
        return score;
    }

    /**
     * The most recently opened app among {@code allowed} in the last week, as {package, time},
     * or null. Used for "Jump back in".
     */
    static Object[] recent(Context c, java.util.Set<String> allowed) {
        if (!granted(c) || allowed == null || allowed.isEmpty()) return null;
        java.util.LinkedHashMap<String, Long> list = recentList(c, allowed, 1);
        if (list.isEmpty()) return null;
        Map.Entry<String, Long> first = list.entrySet().iterator().next();
        return new Object[]{first.getKey(), first.getValue()};
    }

    /**
     * Up to {@code max} apps among {@code allowed}, most recently used first, each with when it was
     * last on screen. For the app switcher. Off the main thread.
     */
    /** When each app last came to the front, as read from Android so far, and up to when it was read. */
    private static final Map<String, Long> seen = new HashMap<>();
    private static long seenTo;

    static java.util.LinkedHashMap<String, Long> recentList(Context c, java.util.Set<String> allowed, int max) {
        java.util.LinkedHashMap<String, Long> out = new java.util.LinkedHashMap<>();
        long now = System.currentTimeMillis();
        Map<String, Long> last = new HashMap<>();
        synchronized (QUERY_LOCK) {
            // without usage access, Aura's own list is still there
            if (granted(c)) {
                // a week of history is read once; after that only what's new (with a minute's overlap,
                // as events can land late), so the list is quick to read the moment Home is pressed twice
                long from = now - 7 * DAY;
                if (seenTo > 0 && seenTo <= now) from = Math.max(from, seenTo - 60_000);
                else seen.clear();
                UsageStatsManager usm = Compat.svc(c, UsageStatsManager.class);
                UsageEvents events = usm != null ? usm.queryEvents(from, now) : null;
                UsageEvents.Event e = new UsageEvents.Event();
                while (events != null && events.hasNextEvent()) {
                    events.getNextEvent(e);
                    if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND && e.getPackageName() != null) {
                        seen.put(e.getPackageName(), e.getTimeStamp());
                    }
                }
                seenTo = now;
                for (Map.Entry<String, Long> s : seen.entrySet()) {
                    if (allowed.contains(s.getKey()) && !isSystemNoise(s.getKey()) && s.getValue() >= now - 7 * DAY) last.put(s.getKey(), s.getValue());
                }
            }
            // Android's history on some TVs only reaches back to the last power-on: Aura's own list
            // of what it opened fills in the rest, and learns from what Android still remembers
            Map<String, Long> closed;
            synchronized (STORE_LOCK) {
                android.content.SharedPreferences p = c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE);
                Map<String, Long> kept = read(p.getString("recent", "{}"));
                for (Map.Entry<String, Long> k : kept.entrySet()) {
                    if (allowed.contains(k.getKey()) && !isSystemNoise(k.getKey()) && (!last.containsKey(k.getKey()) || last.get(k.getKey()) < k.getValue())) last.put(k.getKey(), k.getValue());
                }
                // A restricted profile or a partially loaded grid is only a view of
                // the history. Never discard other profiles' entries while reading it.
                closed = read(p.getString("closed", "{}"));
                boolean changed = false;
                for (Map.Entry<String, Long> event : last.entrySet()) {
                    Long hiddenAt = closed.get(event.getKey());
                    if (hiddenAt != null && event.getValue() <= hiddenAt) continue;
                    if (!event.getValue().equals(kept.put(event.getKey(), event.getValue()))) changed = true;
                }
                if (changed) {
                    limitHistory(kept);
                    p.edit().putString("recent", write(kept)).commit();
                }
            }
            for (Map.Entry<String, Long> k : closed.entrySet()) {
                Long t = last.get(k.getKey());
                if (t != null && t <= k.getValue()) last.remove(k.getKey());
            }
        }
        java.util.List<Map.Entry<String, Long>> sorted = new java.util.ArrayList<>(last.entrySet());
        java.util.Collections.sort(sorted, (a, b) -> Long.compare(b.getValue(), a.getValue()));
        for (Map.Entry<String, Long> x : sorted) {
            if (out.size() >= max) break;
            out.put(x.getKey(), x.getValue());
        }
        return out;
    }

    /** When each app was last opened from Aura, for a category row sorted by Recently used. */
    static Map<String, Long> lastOpened(Context c) {
        return read(c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE).getString("recent", "{}"));
    }

    /**
     * Small notes made as an app opens, written here. Android finishes every apply() still waiting on
     * the main thread as home stops, and with Aura's button service on, the remote's presses for the
     * app that just opened wait behind that write. These are committed on this thread instead.
     */
    static final java.util.concurrent.ExecutorService NOTES =
            Compat.background("notes", android.os.Process.THREAD_PRIORITY_BACKGROUND);

    /** An app was just opened: noted for the switcher, and for the rows sorted by use, off the main thread. */
    static void noteOpened(Context c, String pkg) {
        if (pkg == null) return;
        Context app = c.getApplicationContext();
        final String profile = Profiles.current(c);
        final long openedAt = System.currentTimeMillis();
        NOTES.execute(() -> {
            opened(app, pkg, openedAt);
            Categories.launched(app, pkg, profile, openedAt);
        });
    }

    /** An app was just opened from Aura: remembered for the switcher even across restarts. Writes: see {@link #noteOpened}. */
    static void opened(Context c, String pkg) {
        opened(c, pkg, System.currentTimeMillis());
    }

    private static void opened(Context c, String pkg, long openedAt) {
        if (pkg == null || isSystemNoise(pkg)) return;
        synchronized (STORE_LOCK) {
            android.content.SharedPreferences p = c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE);
            Map<String, Long> kept = read(p.getString("recent", "{}"));
            kept.put(pkg, openedAt);
            // A close followed immediately by a launch can share the same millisecond.
            Map<String, Long> closed = read(p.getString("closed", "{}"));
            android.content.SharedPreferences.Editor edit = p.edit();
            if (closed.remove(pkg) != null) edit.putString("closed", write(closed));
            limitHistory(kept);
            edit.putString("recent", write(kept)).commit();
        }
    }

    private static void limitHistory(Map<String, Long> kept) {
        while (kept.size() > 30) {
            String oldest = null;
            for (Map.Entry<String, Long> e : kept.entrySet()) {
                if (oldest == null || e.getValue() < kept.get(oldest)) oldest = e.getKey();
            }
            kept.remove(oldest);
        }
    }

    /** Preserve user action order even if a launch is still being written when Close is pressed. */
    static void noteClosed(Context c, String... packages) {
        Context app = c.getApplicationContext();
        NOTES.execute(() -> close(app, packages));
    }

    /** Closed from the switcher: out of the list until it's next opened. */
    static void close(Context c, String... packages) {
        synchronized (STORE_LOCK) {
            android.content.SharedPreferences p = c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE);
            Map<String, Long> closed = read(p.getString("closed", "{}"));
            Map<String, Long> kept = read(p.getString("recent", "{}"));
            long now = System.currentTimeMillis();
            for (String pkg : packages) {
                closed.put(pkg, now);
                kept.remove(pkg);
            }
            p.edit().putString("closed", write(closed)).putString("recent", write(kept)).commit();
        }
    }

    /** Apps closed from the switcher and not opened since, by Aura or anything else. Off the main thread. */
    static java.util.Set<String> stillClosed(Context c) {
        java.util.Set<String> out = new java.util.HashSet<>();
        synchronized (STORE_LOCK) {
            for (String pkg : read(c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE).getString("closed", "{}")).keySet()) {
                if (!isSystemNoise(pkg)) out.add(pkg);
            }
        }
        // an app opened after it was closed is back in the list of recent ones
        if (!out.isEmpty()) out.removeAll(recentList(c, new java.util.HashSet<>(out), Integer.MAX_VALUE).keySet());
        return out;
    }

    static String ago(long ms) {
        long min = Math.max(1, ms / 60_000);
        if (min < 60) return Words.get(R.string.min_ago, min);
        long h = min / 60;
        if (h < 24) return Words.count(R.plurals.hours_ago, (int) h);
        long d = h / 24;
        return d == 1 ? Words.get(R.string.yesterday) : Words.count(R.plurals.days_ago, (int) d);
    }

    /** Foreground time in apps since midnight (Aura itself and system noise excluded), or -1 without access. */
    static long todayMs(Context c) {
        if (!granted(c)) return -1;
        long total = 0;
        for (Map.Entry<String, Long> e : today(c).entrySet()) {
            if (!e.getKey().equals(c.getPackageName()) && !isSystemNoise(e.getKey())) total += e.getValue();
        }
        return total;
    }

    /** The app with the most time on screen today (at least five minutes), or null. */
    static String topToday(Context c) {
        if (!granted(c)) return null;
        String best = null;
        long most = 5 * 60_000L;
        for (Map.Entry<String, Long> e : today(c).entrySet()) {
            if (e.getKey().equals(c.getPackageName()) || isSystemNoise(e.getKey()) || e.getValue() <= most) continue;
            most = e.getValue();
            best = e.getKey();
        }
        return best;
    }

    /**
     * Today's time per app, kept by Aura itself across restarts. Android writes its usage history
     * to disk only every so often, so a TV switched off at the wall loses the last stretch and
     * its own totals drop. Aura counts each boot from the events it's sure of, carries the total
     * from earlier boots today, and never lets a restart take time away.
     */
    /** The last reading, kept a few seconds: the widget, its top app and Control Center all ask within the same moment. */
    private static Map<String, Long> memo;
    private static long memoAt;

    private static Map<String, Long> today(Context c) {
        long now = System.currentTimeMillis();
        synchronized (CACHE_LOCK) {
            if (memo != null && now - memoAt >= 0 && now - memoAt < 20_000) return new HashMap<>(memo);
        }
        synchronized (QUERY_LOCK) {
            now = System.currentTimeMillis();
            synchronized (CACHE_LOCK) {
                if (memo != null && now - memoAt >= 0 && now - memoAt < 20_000) return new HashMap<>(memo);
            }
            long uptime = android.os.SystemClock.elapsedRealtime();
            long boot = now - uptime;
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, 0);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            long midnight = cal.getTimeInMillis();
            String day = String.valueOf(midnight);
            android.content.SharedPreferences p = c.getSharedPreferences("aura_usage", Context.MODE_PRIVATE);
            Map<String, Long> thisBoot = foreground(c, Math.max(midnight, boot), now);
            Map<String, Long> carried;
            if (!day.equals(p.getString("day", ""))) {
                // first look today: whatever Android still holds from earlier boots is the starting point
                carried = new HashMap<>();
                UsageStatsManager usm = Compat.svc(c, UsageStatsManager.class);
                Map<String, UsageStats> agg = usm != null ? usm.queryAndAggregateUsageStats(midnight, now) : null;
                if (agg != null) {
                    for (UsageStats s : agg.values()) {
                        long before = s.getTotalTimeInForeground() - (thisBoot.containsKey(s.getPackageName()) ? thisBoot.get(s.getPackageName()) : 0);
                        if (before > 0) carried.put(s.getPackageName(), before);
                    }
                }
            } else {
                carried = read(p.getString("carried", "{}"));
                long savedUptime = p.getLong("uptime", -1L);
                boolean rebooted = savedUptime >= 0 ? uptime + 5_000L < savedUptime : Math.abs(p.getLong("boot", 0) - boot) > 60_000;
                if (rebooted) {
                    // the TV restarted: the last boot's time joins what's carried, taking whichever is
                    // larger of what Aura last saw and what Android managed to save of it
                    Map<String, Long> last = read(p.getString("last", "{}"));
                    Map<String, Long> saved = foreground(c, Math.max(midnight, p.getLong("boot", midnight)), boot);
                    for (String k : saved.keySet()) if (!last.containsKey(k) || saved.get(k) > last.get(k)) last.put(k, saved.get(k));
                    for (Map.Entry<String, Long> e : last.entrySet()) {
                        carried.put(e.getKey(), (carried.containsKey(e.getKey()) ? carried.get(e.getKey()) : 0) + e.getValue());
                    }
                }
            }
            p.edit().putString("day", day).putLong("boot", boot).putLong("uptime", uptime).putString("carried", write(carried))
                    .putString("last", write(thisBoot)).apply();
            Map<String, Long> total = new HashMap<>(carried);
            for (Map.Entry<String, Long> e : thisBoot.entrySet()) {
                total.put(e.getKey(), (total.containsKey(e.getKey()) ? total.get(e.getKey()) : 0) + e.getValue());
            }
            synchronized (CACHE_LOCK) {
                memo = total;
                memoAt = now;
            }
            return new HashMap<>(total);
        }
    }

    /** Time on screen per app between two moments, from the moments each came and went. */
    private static Map<String, Long> foreground(Context c, long from, long to) {
        Map<String, Long> out = new HashMap<>();
        if (to <= from) return out;
        UsageStatsManager usm = Compat.svc(c, UsageStatsManager.class);
        UsageEvents events = usm != null ? usm.queryEvents(from, to) : null;
        if (events == null) return out;
        UsageEvents.Event e = new UsageEvents.Event();
        String front = null;
        long since = from;
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            int type = e.getEventType();
            if (type == UsageEvents.Event.MOVE_TO_FOREGROUND && e.getPackageName() != null) {
                if (front != null && !front.equals(e.getPackageName())) add(out, front, e.getTimeStamp() - since);
                if (front == null || !front.equals(e.getPackageName())) since = e.getTimeStamp();
                front = e.getPackageName();
            } else if (front != null && (type == UsageEvents.Event.MOVE_TO_BACKGROUND && front.equals(e.getPackageName())
                    || type == SCREEN_OFF)) {
                // standby counts as nobody watching
                add(out, front, e.getTimeStamp() - since);
                front = null;
            }
        }
        if (front != null) add(out, front, to - since);
        return out;
    }

    private static void add(Map<String, Long> m, String k, long ms) {
        if (ms > 0) m.put(k, (m.containsKey(k) ? m.get(k) : 0) + ms);
    }

    private static Map<String, Long> read(String json) {
        Map<String, Long> m = new HashMap<>();
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                m.put(k, o.optLong(k));
            }
        } catch (org.json.JSONException ignored) {
        }
        return m;
    }

    private static String write(Map<String, Long> m) {
        return new org.json.JSONObject(m).toString();
    }

    static String duration(long ms) {
        long min = ms / 60_000;
        if (min < 60) return Words.get(R.string.duration_min, min);
        return Words.get(R.string.duration_h_min, min / 60, min % 60);
    }
}

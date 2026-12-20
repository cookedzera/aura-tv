package app.aura.home;

import android.os.SystemClock;
import android.text.TextUtils;

/**
 * Where a film was before it last jumped far, whoever made it jump: a slip on the app's own timeline
 * can be taken back from quick controls. Told from what the player reports anyway.
 */
final class JumpBack {
    /** A shorter jump is undone with the ten-second buttons. */
    static final long FAR_MS = 45_000;
    /** Nearer the beginning than this the jump was the app going on from where it was last left. */
    private static final long BEGINNING_MS = 60_000;
    /** Jumps this close together are one search for a place. */
    private static final long SEARCH_MS = 20_000;
    static final long OFFER_MS = 3 * 60_000L;

    private static String film;
    private static long last = -1, lastAt, from = -1, jumpedAt;
    private static float speed;

    private JumpBack() {
    }

    /** The player says where it is. {@code rate}: how fast it goes on from there, 0 when it doesn't. */
    static void seen(String pkg, String title, long length, long place, float rate) {
        seen(pkg, title, length, place, rate, SystemClock.elapsedRealtime());
    }

    static synchronized void seen(String pkg, String title, long length, long place, float rate, long now) {
        String key = pkg + '\n' + title + '\n' + length;
        if (!key.equals(film)) {
            film = key;
            from = last = -1;
        }
        if (place < 0 || length <= 0) return;
        if (last >= 0) {
            long due = last + (long) (Math.max(0, now - lastAt) * Math.max(0f, speed));
            // it may have stood still for a while since: only before where it last was is back
            if (place > due + FAR_MS || place < last - FAR_MS) {
                long was = place > due ? due : last;
                if (from < 0 || now - jumpedAt > SEARCH_MS) from = was >= BEGINNING_MS ? Math.min(was, length) : -1;
                jumpedAt = now;
            }
        }
        // back there already, by itself (an advert's own clock) or by hand
        if (from >= 0 && Math.abs(place - from) < FAR_MS) from = -1;
        last = place;
        lastAt = now;
        speed = rate;
    }

    /** Where to go back to, or -1. */
    static long place(Player p) {
        return p == null || !p.can(Player.SEEK) ? -1 : place(p.pkg, p.title, p.length, SystemClock.elapsedRealtime());
    }

    static synchronized long place(String pkg, String title, long length, long now) {
        return from >= 0 && now - jumpedAt < OFFER_MS && TextUtils.equals(film, pkg + '\n' + title + '\n' + length) ? from : -1;
    }

    /** Going back there now: that's no jump to take back in its turn. */
    static synchronized void taken(long now) {
        last = from;
        lastAt = now;
        from = -1;
    }
}

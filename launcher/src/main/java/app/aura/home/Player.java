package app.aura.home;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.SystemClock;

/** What's playing in another app, and what that app says may be done with it. */
final class Player {
    static final long SEEK = PlaybackState.ACTION_SEEK_TO, NEXT = PlaybackState.ACTION_SKIP_TO_NEXT,
            PREVIOUS = PlaybackState.ACTION_SKIP_TO_PREVIOUS;
    /** PlaybackState.ACTION_SET_PLAYBACK_SPEED: named by Android 12, said by players since Android 10. */
    private static final long SPEED = 1L << 22;
    /** Shorter than this with a next one after it is a song, whatever app it's in. */
    private static final long SONG_MS = 12 * 60_000L;

    private static final String STREMIO = "com.stremio.one";
    /** A report of the same place this much later: no film stands still that long by itself. */
    private static final long STILL_MS = 4_000;

    interface Order {
        void to(MediaController.TransportControls t);
    }

    final String pkg, title, by, app;
    final MediaController mc;
    final long length;
    final NextUp.Episode episode;
    final PlayerApps.Profile profile;
    private final long actions;
    private final boolean listening;
    boolean playing;

    Player(Context c, MediaWatch.Playing p) {
        pkg = p.pkg;
        title = p.title;
        by = p.by;
        mc = p.controller;
        playing = p.playing;
        app = label(c, p.pkg);
        profile = PlayerApps.of(pkg);
        PlaybackState st = MediaWatch.state(mc);
        MediaMetadata md = MediaWatch.meta(mc);
        actions = PlayerApps.effectiveActions(pkg, st);
        length = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0;
        listening = pkg != null && Watched.listening(c, pkg);
        NextUp.Episode e = song() ? null : NextUp.read(title, p.by, md, app);
        episode = e == null && STREMIO.equals(pkg) ? NextUp.named(title, p.by) : e;
    }

    private static String label(Context c, String pkg) {
        if (pkg == null) return "";
        try {
            PackageManager pm = c.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return "";
        }
    }

    boolean can(long action) {
        return mc != null && (actions & action) != 0;
    }

    boolean song() {
        return listening || !profile.isVideo() && length > 0 && length < SONG_MS && can(NEXT);
    }

    /** Ten seconds back and on: a programme's buttons. A song has the one before it and the one after. */
    boolean seeks() {
        return !song() && (can(SEEK) || can(PlaybackState.ACTION_FAST_FORWARD) && can(PlaybackState.ACTION_REWIND));
    }

    boolean speeds() {
        return Build.VERSION.SDK_INT >= 29 && !song() && can(SPEED);
    }

    /** Whether jumping near the end triggers auto-next-episode (false for single-file local players). */
    boolean canTailNext() {
        return !profile.noTailNext() && can(SEEK) && length > 60_000;
    }

    /**
     * Where an app with no Next button goes on to the next episode by itself. Hotstar starts its count
     * only when it plays through the moment the credits begin, so a jump past that waits for the end.
     */
    static long tail(String pkg, long length) {
        return Math.max(0, length - PlayerApps.tailMs(pkg));
    }

    private long stillAt, stillSince;

    /**
     * How long the film has been waiting for its next piece, in ms; 0 while it plays or is paused. Some
     * players (Stremio's, YouTube's) say "playing" all the while: they're told by a place reported
     * again and again that doesn't move.
     */
    long waiting() {
        PlaybackState st = MediaWatch.state(mc);
        if (st == null) return 0;
        long at = st.getLastPositionUpdateTime(), place = st.getPosition();
        int s = st.getState();
        if (s == PlaybackState.STATE_BUFFERING || s == PlaybackState.STATE_ERROR) {
            return at > 0 ? Math.max(1, SystemClock.elapsedRealtime() - at) : 1;
        }
        // a live channel says 0 for ever
        if (s != PlaybackState.STATE_PLAYING || place <= 0 || at <= 0) {
            stillSince = 0;
            return 0;
        }
        if (stillSince == 0 || Math.abs(place - stillAt) > 300) {
            stillAt = place;
            stillSince = at;
        }
        return at - stillSince >= STILL_MS ? at - stillSince : 0;
    }

    /** The same film, read again: what was seen of its place goes on. */
    void after(Player before) {
        stillAt = before.stillAt;
        stillSince = before.stillSince;
    }

    float rate() {
        PlaybackState st = MediaWatch.state(mc);
        return st == null ? 1f : MediaWatch.speed(st);
    }

    long position() {
        PlaybackState st = MediaWatch.state(mc);
        if (st == null) return 0;
        long at = st.getPosition();
        if (at < 0) return 0;
        if (st.getState() == PlaybackState.STATE_PLAYING && st.getLastPositionUpdateTime() > 0) {
            at += (long) (Math.max(0, SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime()) * MediaWatch.speed(st));
        }
        return length > 0 ? Math.min(at, length) : at;
    }

    /** Where it last said it was: for one that stands still, however long ago that was. */
    long standing() {
        PlaybackState st = MediaWatch.state(mc);
        return st == null ? 0 : st.getPosition();
    }

    /** The player may have gone since it was drawn: then nothing happens. */
    void send(Order order) {
        if (mc == null) return;
        try {
            order.to(mc.getTransportControls());
        } catch (RuntimeException ignored) {
        }
    }
}

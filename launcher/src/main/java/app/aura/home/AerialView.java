package app.aura.home;

import android.content.Context;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.Random;

/**
 * Apple's aerial videos, one after another, for Music scenes and the screensaver. Each streams from
 * Apple's server as it plays and is never saved; the TV's video chip draws it on a layer of its own.
 * A video loads out of sight while what's on screen stays (the photograph, or the scene before), so
 * there's never a black wait; once its first frame is drawn, a brief dim and it fills the screen.
 * Whatever lies beneath this view shows until then, and again if the network goes.
 */
final class AerialView extends FrameLayout {
    private static final long GIVE_UP_MS = 60_000;
    private static final java.util.concurrent.ExecutorService RELEASE = Compat.pool("aerial-release", 2);

    interface Listener {
        /** A video now fills the screen. */
        void shown(Aerials.Video v);

        /** None fills it any more (it couldn't load, or stopped): what lies beneath shows again. */
        void lost();
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();
    private final boolean loop;
    private final Listener listener;
    private final View veil;
    private Slot shown, coming;
    /**
     * The video dipping away to what lies beneath ({@link #leave}): it holds its decoder until the veil
     * is dark, and still counts as showing. {@code leavingNext} loads once it's gone.
     */
    private Slot leaving;
    private Aerials.Video leavingNext;
    private String kind = "mix", lastUrl;
    /** This TV wouldn't play two videos at once: the last one goes before the next one loads. */
    private boolean oneAtATime;
    /**
     * Light mode: the H.264 copy, one video at a time from the start. Many 1–1.5 GB TVs have one or
     * two hardware decoders, and a second held open beside the player makes it stutter.
     */
    private final boolean light;
    private int failures;
    private final java.util.Map<String, Integer> stalled = new java.util.HashMap<>();
    private long lastFailAt;
    private boolean veilBusy, paused;
    private float rest;
    private final Runnable retry = () -> {
        if (!paused && shown == null && coming == null && leaving == null) {
            if (failures >= 3 && SystemClock.elapsedRealtime() - lastFailAt >= 59_500) failures = 0;
            next(kind);
        }
    };
    private final Runnable retryNext = () -> {
        if (!paused) next(kind);
    };

    /** With {@code loop}, a video plays on until {@link #next}; without, the next follows when it ends. */
    AerialView(Context c, boolean loop, Listener l) {
        super(c);
        this.loop = loop;
        listener = l;
        light = Perf.light(c);
        oneAtATime = light || Perf.lowEnd(c);
        veil = new View(c) {
            // one flat colour: it fades without an offscreen layer the size of the screen
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        veil.setBackgroundColor(0xFF000000);
        veil.setAlpha(0f);
        addView(veil, match());
    }

    /** Another video of {@code kind} ("mix" for any) that suits the light outside, never the last one. */
    void next(String kind) {
        this.kind = kind;
        handler.removeCallbacks(retry);
        handler.removeCallbacks(retryNext);
        // 2–3 GB an hour: not over a phone's hotspot or a capped plan unless asked for
        if (metered() && !Prefs.on(getContext(), Prefs.AERIALS_METERED)) return;
        if (failures >= 3) {
            // three in a row gives the network a minute's rest, not the whole evening off
            if (SystemClock.elapsedRealtime() - lastFailAt < 60_000) return;
            failures = 0;
        }
        java.util.List<Aerials.Video> choices = Aerials.all(getContext());
        if (!stalled.isEmpty()) {
            java.util.List<Aerials.Video> healthy = new java.util.ArrayList<>(choices.size());
            for (Aerials.Video clip : choices) {
                Integer count = stalled.get(clip.url);
                if (count == null || count < 2) healthy.add(clip);
            }
            choices = healthy;
        }
        Aerials.Video v = Aerials.pick(choices, kind, Sun.phase(System.currentTimeMillis()), lastUrl, rnd);
        if (v == null && !stalled.isEmpty() && shown == null)
            v = Aerials.pick(choices, kind, Sun.phase(System.currentTimeMillis()), null, rnd);
        if (v == null) return;
        lastUrl = v.url;
        if (coming != null) {
            coming.release();
            coming = null;
        }
        if (leaving != null) {
            // the last one is still dipping away: whichever is chosen last loads once it's gone
            leavingNext = v;
            return;
        }
        if (oneAtATime && shown != null) {
            // the video on screen gives way to what's beneath first, then the next one loads
            leave(v, 500, 700);
            return;
        }
        startComing(v, !light, light);
    }

    /**
     * The video on screen dips to black over {@code dip} ms and goes. With nothing to follow, what
     * lies beneath is told it shows again and the veil opens over {@code open}; with {@code then}
     * (or the last video {@link #next} chose meanwhile) the screen stays black until it's ready, so
     * a photograph and its caption don't flash up between two videos.
     */
    private void leave(Aerials.Video then, long dip, long open) {
        leaving = shown;
        leavingNext = then;
        shown = null;
        handler.removeCallbacks(watchdog);
        veil(1f, dip, () -> {
            Aerials.Video v = leavingNext;
            leavingNext = null;
            if (v == null) {
                letLeavingGo();
                veil(0f, open, null);
                return;
            }
            Slot s = leaving;
            leaving = null;
            if (s != null) s.release();
            startComing(v, !light, light);
            handler.removeCallbacks(stuckOnBlack);
            handler.postDelayed(stuckOnBlack, 6_000);
        });
    }

    private final Runnable stuckOnBlack = this::stuckOnBlack;

    /** The next video didn't come in time: what lies beneath shows rather than a black screen. */
    private void stuckOnBlack() {
        if (shown != null || leaving != null) return;
        veil(0f, 400, null);
        listener.lost();
    }

    /** The video dipping away let go, and what lies beneath told it shows again. */
    private void letLeavingGo() {
        Slot s = leaving;
        leaving = null;
        if (s == null) return;
        s.release();
        listener.lost();
    }

    private boolean metered() {
        try {
            android.net.ConnectivityManager cm = Compat.svc(getContext(), android.net.ConnectivityManager.class);
            return cm != null && cm.isActiveNetworkMetered();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void startComing(Aerials.Video v, boolean allowHevc4k, boolean forceH264) {
        if (coming != null) coming.release();
        coming = new Slot(v, allowHevc4k, forceH264 || !stalled.isEmpty());
        handler.removeCallbacks(giveUp);
        if (!paused) handler.postDelayed(giveUp, GIVE_UP_MS);
    }

    /** Pauses or resumes playback safely (and stops/restarts the freeze watchdog), e.g. for Home tvOS Live Aerials. */
    void setPaused(boolean pause) {
        if (paused == pause) return;
        paused = pause;
        if (pause) {
            handler.removeCallbacks(watchdog);
            handler.removeCallbacks(giveUp);
            handler.removeCallbacks(retry);
            handler.removeCallbacks(retryNext);
            Slot s = shown;
            if (s != null && s.mp != null) {
                try {
                    if (s.mp.isPlaying()) s.mp.pause();
                } catch (RuntimeException ignored) {
                }
            }
            Slot c = coming;
            if (c != null && c.mp != null) {
                try {
                    if (c.mp.isPlaying()) c.mp.pause();
                } catch (RuntimeException ignored) {
                }
            }
        } else {
            Slot s = shown;
            if (s != null && s.mp != null && s.prepared) {
                try {
                    s.mp.start();
                    applySpeed(s.mp);
                    watchedPos = -1;
                    handler.removeCallbacks(watchdog);
                    handler.postDelayed(watchdog, watchMs());
                } catch (RuntimeException e) {
                    failed(s, e.toString(), false);
                }
            }
            Slot c = coming;
            if (c != null) {
                if (c.prepared && c.mp != null) {
                    try {
                        c.mp.start();
                        applySpeed(c.mp);
                    } catch (RuntimeException e) {
                        failed(c, e.toString(), false);
                        return;
                    }
                }
                handler.removeCallbacks(giveUp);
                handler.postDelayed(giveUp, GIVE_UP_MS);
            } else if (shown == null && leaving == null && failures >= 3) {
                handler.removeCallbacks(retry);
                handler.postDelayed(retry, 60_000);
            }
        }
    }

    private void applySpeed(MediaPlayer x) {
        if (android.os.Build.VERSION.SDK_INT >= 23 && Prefs.on(getContext(), Prefs.AERIAL_SLOW)) {
            try {
                x.setPlaybackParams(x.getPlaybackParams().setSpeed(0.75f));
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** How dim the video rests (after dark, or with room for the beat to brighten it). */
    void setRest(float dim) {
        rest = dim;
        if (shown != null && !veilBusy) veil.setAlpha(dim);
    }

    /** The bass (0 to 1): the video brightens from its resting dim on each beat. */
    void pulse(float level) {
        if (shown == null || veilBusy) return;
        veil.setAlpha(rest * (1f - 0.85f * level));
    }

    boolean showing() {
        return shown != null || leaving != null;
    }

    /** The video dims away over {@code ms}, as what's next arrives (home, or the photographs). */
    void dimOut(long ms) {
        handler.removeCallbacksAndMessages(null);
        if (coming != null) {
            coming.release();
            coming = null;
        }
        leavingNext = null;
        if (shown != null) {
            if (leaving != null) letLeavingGo();
            leaving = shown;
            shown = null;
        }
        veil(1f, ms, this::letLeavingGo);
    }

    /**
     * Smoothly hands the screen back to what lies beneath (the photograph or home): if a video is
     * on screen, dips briefly to black, removes the video surface so the photograph underneath is
     * uncovered, and fades the veil back open. If no video is showing yet, lets go immediately
     * without flashing black.
     */
    void exit(Runnable done) {
        handler.removeCallbacksAndMessages(null);
        if (coming != null) {
            coming.release();
            coming = null;
        }
        leavingNext = null;
        final Slot old = shown != null ? shown : leaving;
        if (old == null) {
            veil.animate().cancel();
            veilBusy = false;
            veil.setAlpha(0f);
            if (done != null) done.run();
            return;
        }
        // one already dipping away hadn't yet said what lies beneath shows again
        final boolean owed = old == leaving;
        shown = leaving = null;
        veil(1f, 150, () -> {
            old.release();
            if (owed) listener.lost();
            veil(0f, 240, done);
        });
    }

    void release() {
        handler.removeCallbacksAndMessages(null);
        veil.animate().cancel();
        veilBusy = false;
        paused = false;
        if (coming != null) coming.release();
        if (shown != null) shown.release();
        coming = shown = null;
        leavingNext = null;
        letLeavingGo();
    }

    @Override
    protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    // ---- one video -----------------------------------------------------------------------------

    /** One video and the surface it plays on: a single pixel, out of sight, until it's ready. */
    private final class Slot implements SurfaceHolder.Callback {
        final Aerials.Video v;
        final boolean usedHevc, usedHevc4k;
        final String streamUrl;
        final SurfaceView view;
        MediaPlayer mp;
        boolean prepared, buffering;
        int resumePos;

        Slot(Aerials.Video v, boolean allowHevc4k, boolean forceH264) {
            this.v = v;
            usedHevc4k = !forceH264 && allowHevc4k && v.usesHevc4k(getContext());
            usedHevc = !forceH264 && (usedHevc4k || v.usesHevc());
            streamUrl = usedHevc4k ? v.hevc4k : usedHevc ? v.hevc : v.url;
            view = new SurfaceView(getContext());
            view.getHolder().addCallback(this);
            // beneath the veil: the video chip draws it, everything above sits on top
            addView(view, 0, new LayoutParams(1, 1));
        }

        @Override
        public void surfaceCreated(SurfaceHolder h) {
            if (mp != null) return;
            try {
                MediaPlayer m = new MediaPlayer();
                mp = m;
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    m.setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build());
                }
                m.setSurface(h.getSurface());
                m.setDataSource(getContext(), Uri.parse(streamUrl));
                m.setLooping(loop);
                m.setVolume(0f, 0f);
                m.setOnPreparedListener(x -> {
                    prepared = true;
                    // some makers' players can't set the scaling, and say so by throwing
                    try {
                        x.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
                    } catch (RuntimeException ignored) {
                    }
                    if (resumePos > 0) {
                        try {
                            x.seekTo(resumePos);
                        } catch (RuntimeException ignored) {
                        }
                    }
                    if (paused) return;
                    try {
                        x.start();
                        applySpeed(x);
                        if (this == shown) {
                            watchedPos = -1;
                            handler.removeCallbacks(watchdog);
                            handler.postDelayed(watchdog, watchMs());
                        }
                    } catch (RuntimeException e) {
                        failed(this, e.toString(), false);
                    }
                });
                m.setOnInfoListener((x, what, extra) -> {
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) ready(this);
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) buffering = true;
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) buffering = false;
                    return false;
                });
                // played through (the screensaver): the next one, while this one holds its last frame
                m.setOnCompletionListener(x -> {
                    if (this == shown) {
                        handler.removeCallbacks(watchdog);
                        next(kind);
                    }
                });
                m.setOnErrorListener((x, what, extra) -> {
                    // the decoder saying no is one thing; a slow network is quite another
                    boolean decoder = what == MediaPlayer.MEDIA_ERROR_SERVER_DIED
                            || extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED || extra == MediaPlayer.MEDIA_ERROR_MALFORMED;
                    failed(this, "error " + what + "/" + extra, decoder);
                    return true;
                });
                m.prepareAsync();
            } catch (Exception e) {
                failed(this, e.toString(), false);
            }
        }

        @Override
        public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder h) {
            if (mp != null) {
                try {
                    int pos = mp.getCurrentPosition();
                    if (pos > 0) resumePos = pos;
                } catch (RuntimeException ignored) {
                }
            }
            prepared = false;
            releasePlayer();
        }

        void grow() {
            view.setLayoutParams(match());
        }

        /**
         * Letting go of a stream waits on its network connection and the video chip: on the main
         * thread it held up the very key press that left the scene, so it's done to one side. The
         * surface, though, is taken from the player here and now: once surfaceDestroyed returns it
         * is gone, and a video chip still drawing into it has crashed more than one maker's TV.
         */
        private void releasePlayer() {
            final MediaPlayer m = mp;
            mp = null;
            if (m == null) return;
            m.setOnPreparedListener(null);
            m.setOnInfoListener(null);
            m.setOnCompletionListener(null);
            m.setOnErrorListener(null);
            try {
                m.setSurface(null);
            } catch (RuntimeException ignored) {
            }
            RELEASE.execute(() -> {
                try {
                    m.release();
                } catch (RuntimeException ignored) {
                }
            });
        }

        void release() {
            view.getHolder().removeCallback(this);
            releasePlayer();
            removeView(view);
        }
    }

    private void ready(Slot s) {
        if (s != coming) return;
        handler.removeCallbacks(stuckOnBlack);
        handler.removeCallbacks(giveUp);
        handler.removeCallbacks(retry);
        failures = 0;
        // a brief dim, the new video fills the screen, and it fades up; already black (one video at a
        // time, between two), no dip at all, rather than most of a second more of black
        Runnable swap = () -> {
            if (s != coming) {
                // overtaken during the dip (the song changed): the veil lifts off whatever is there
                // instead of staying black until the next video is ready
                s.release();
                veil(shown != null ? rest : 0f, 300, null);
                return;
            }
            if (shown != null) shown.release();
            shown = s;
            coming = null;
            s.grow();
            listener.shown(s.v);
            veil(rest, 1400, null);
            watchedPos = -1;
            handler.removeCallbacks(watchdog);
            if (paused) {
                if (s.mp != null) {
                    try {
                        if (s.mp.isPlaying()) s.mp.pause();
                    } catch (RuntimeException ignored) {
                    }
                }
            } else {
                handler.postDelayed(watchdog, watchMs());
            }
        };
        if (veil.getAlpha() >= 0.99f && !veilBusy) swap.run();
        else veil(1f, shown == null ? 650 : 500, swap);
    }

    /** How often the picture is checked for having frozen: a stalled stream raises no error of its own. */
    private static final long WATCH_MS = 2000;
    private int stillChecks;
    private int watchedPos = -1;
    private final Runnable watchdog = this::watch;

    private long watchMs() {
        return WATCH_MS;
    }

    private void watch() {
        if (paused) return;
        Slot s = shown;
        if (s == null || s.mp == null) return;
        int pos;
        try {
            pos = s.mp.getCurrentPosition();
        } catch (RuntimeException e) {
            pos = watchedPos;
        }
        stillChecks = pos == watchedPos ? stillChecks + 1 : 0;
        if (stillChecks >= (s.buffering ? 4 : 2)) {
            Integer count = stalled.get(s.v.url);
            stalled.put(s.v.url, count == null ? 1 : count + 1);
            oneAtATime = true;
            stillChecks = 0;
            failed(s, "stalled at " + pos + "ms, " + (s.usedHevc4k ? "HEVC 4K" : s.usedHevc ? "HEVC" : "H.264")
                    + (s.buffering ? ", buffering" : ""), false);
            return;
        }
        watchedPos = pos;
        handler.postDelayed(watchdog, watchMs());
    }

    /** {@code decoder}: the player refused the stream itself, rather than the network letting it down. */
    private void failed(Slot s, String why, boolean decoder) {
        Trouble.note("AERIAL", s.v.label + ": " + why);
        if (s == coming) {
            coming = null;
            s.release();
            handler.removeCallbacks(giveUp);
            if (s.usedHevc4k) {
                if (decoder) Aerials.disableHevc4k();
                if (s.v.usesHevc() && s.v.hevc != null && !s.v.hevc.equals(s.streamUrl)) {
                    startComing(s.v, false, false);
                    return;
                }
                if (s.v.url != null && !s.v.url.equals(s.streamUrl)) {
                    startComing(s.v, false, true);
                    return;
                }
            } else if (s.usedHevc && s.v.url != null && !s.v.url.equals(s.streamUrl)) {
                // the H.264 copy right away; HEVC is given up for good only when the decoder itself
                // said no, not for a timeout that would have hit either copy
                if (decoder) Aerials.disableHevc();
                startComing(s.v, false, true);
                return;
            }
            failures++;
            lastFailAt = SystemClock.elapsedRealtime();
            if (shown != null && !oneAtATime) {
                // likely two videos at once was too much for this TV: one at a time from now on
                oneAtATime = true;
                lastUrl = null;
            }
            if (failures >= 3 && shown == null) {
                // given up: what lies beneath shows now, not after the wait for a video that won't come
                handler.removeCallbacks(stuckOnBlack);
                veil(0f, 400, null);
                listener.lost();
                handler.removeCallbacks(retry);
                if (!paused) handler.postDelayed(retry, 60_000);
            } else {
                handler.removeCallbacks(retryNext);
                if (!paused) handler.postDelayed(retryNext, 1500);
            }
        } else if (s == shown) {
            // the video on screen stopped (the network went): what's beneath comes back
            Aerials.Video then = null;
            if (coming != null) {
                // it gave out while the next was loading beside it: two decoders at once is likely what
                // this TV can't do, so the next loads again once this one is gone
                oneAtATime = true;
                then = coming.v;
                coming.release();
                coming = null;
            }
            leave(then, 400, 900);
        }
    }

    private final Runnable giveUp = () -> {
        if (coming != null) failed(coming, "no picture within " + GIVE_UP_MS / 1000 + " s", false);
    };

    private void veil(float to, long ms, Runnable then) {
        veilBusy = true;
        veil.animate().alpha(to).setDuration(ms).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(() -> {
            veilBusy = false;
            if (then != null) then.run();
        }).start();
    }

    private static LayoutParams match() {
        return new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }
}

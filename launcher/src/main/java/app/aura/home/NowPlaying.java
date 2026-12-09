package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Now Playing as a small card in the top right, the way tvOS shows what's playing: home stays in
 * view behind a soft shade, and the card holds the cover beside the song and artist, a hairline of
 * progress and quiet round buttons, all on a glass wash of the cover's own colours. After a few
 * seconds without a press the buttons dim, leaving the song; any button brings them back. A new
 * song's colours and words fade in over the last. A small cover from the app is swapped for its
 * full-size picture when there is one.
 */
final class NowPlaying extends FrameLayout {
    private static final long REST_MS = 6000;
    /** The cover's size on the card: shown at its own sharpness, not stretched from a thumbnail. */
    static final int COVER = 80;
    /** The card's width. */
    static final int CARD = 372;
    private static final int RADIUS = 24;
    /** Covers smaller than this (in pixels) are worth fetching again at full size. */
    private static final int SHARP_PX = 420;
    private static final int[] NO_ART = {0xFF1A1D2E, 0xFF2A2140, 0xFF141722};

    private final Context act;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ImageView art;
    /** The card, and the two washes on it crossfading smoothly as the cover's colours change. */
    final FrameLayout card;
    private final View washA, washB;
    private boolean onA = true;
    private final TextView app, title, by, elapsed, left;
    private final HomeActivity.Meter bar;
    private final LinearLayout controls;
    private final Pad prev, play, next, quiet;
    private final ImageView playIcon;
    private MediaController controller;
    private String shownTitle;
    private boolean open;
    Runnable onQuiet;

    private final MediaController.Callback watch = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            show();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            show();
        }

        @Override
        public void onSessionDestroyed() {
            close();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            progress();
            if (isOpen()) handler.postDelayed(this, 500);
        }
    };

    /** Nothing pressed for a while: the buttons dim and the song stays. */
    private final Runnable rest = this::rest;
    private final Runnable follow = this::follow;

    private void rest() {
        if (!isOpen()) return;
        controls.animate().alpha(0.32f).setDuration(Ui.reduceMotion ? 240 : 900)
                .setStartDelay(0).setInterpolator(Ui.SOFT).start();
        app.animate().alpha(0.45f).setDuration(Ui.reduceMotion ? 240 : 900).setStartDelay(0).start();
    }

    NowPlaying(Context a, Backdrop b) {
        super(a);
        act = a;
        setVisibility(GONE);
        // home stays in view: a shade deepest behind the card, so the card reads without hiding the rest
        GradientDrawable shade = new GradientDrawable(GradientDrawable.Orientation.TR_BL,
                new int[]{0x99000000, 0x52000000, 0x33000000});
        setBackground(shade);
        setClipChildren(false);

        LinearLayout col = new LinearLayout(a);
        // the card is as tall as what it holds; its washes fill that, not the screen
        card = new FrameLayout(a) {
            @Override
            protected void onMeasure(int w, int h) {
                col.measure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(col.getMeasuredHeight(), MeasureSpec.EXACTLY));
            }
        };
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(RADIUS));
            }
        });
        card.setElevation(Ui.dpf(24));
        washA = new View(a);
        washB = new View(a);
        washA.setBackground(wash(NO_ART));
        washB.setAlpha(0f);
        card.addView(washA, full());
        card.addView(washB, full());
        // glass: a little night over the colours and a hairline of light at the rim
        View glass = new View(a);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x0DFFFFFF, 0x38000000});
        g.setCornerRadius(Ui.dpf(RADIUS));
        g.setStroke(Math.max(1, Math.round(Ui.hair())), 0x2EFFFFFF);
        glass.setBackground(g);
        card.addView(glass, full());

        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(Ui.dp(18), Ui.dp(18), Ui.dp(18), Ui.dp(16));

        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        art = new ImageView(a) {
            private final android.graphics.Paint rim = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

            {
                rim.setStyle(android.graphics.Paint.Style.STROKE);
                rim.setStrokeWidth(Ui.hair());
                rim.setColor(0x2EFFFFFF);
            }

            @Override
            protected void onDraw(android.graphics.Canvas c) {
                super.onDraw(c);
                float ins = rim.getStrokeWidth() / 2f;
                float rad = Ui.dpf(12) - ins;
                c.drawRoundRect(ins, ins, getWidth() - ins, getHeight() - ins, rad, rad, rim);
            }
        };
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setClipToOutline(true);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(12));
            }
        });
        top.addView(art, new LinearLayout.LayoutParams(Ui.dp(COVER), Ui.dp(COVER)));

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        app = Ui.caps(a, 6.5f, 0x99FFFFFF, 0.28f);
        app.setSingleLine(true);
        app.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(app, lp(0, 0));
        title = Ui.text(a, 16, Ui.semibold != null ? Ui.semibold : Ui.medium, 0xFFFFFFFF);
        title.setIncludeFontPadding(true);
        title.setLetterSpacing(-0.01f);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(title, lp(0, 6));
        by = Ui.text(a, 12.5f, Ui.medium, 0xB3FFFFFF);
        by.setSingleLine(true);
        by.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(by, lp(0, 2));
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wl.leftMargin = Ui.dp(14);
        top.addView(words, wl);
        col.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        controls = new LinearLayout(a);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_HORIZONTAL);
        controls.setClipChildren(false);
        controls.setClipToPadding(false);
        LinearLayout line = new LinearLayout(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        elapsed = Ui.text(a, 9, Ui.medium, 0x8CFFFFFF);
        Ui.tabular(elapsed);
        left = Ui.text(a, 9, Ui.medium, 0x8CFFFFFF);
        Ui.tabular(left);
        bar = new HomeActivity.Meter(a);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, Ui.dp(3), 1f);
        bl.leftMargin = bl.rightMargin = Ui.dp(10);
        line.addView(elapsed, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        line.addView(bar, bl);
        line.addView(left, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        controls.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout buttons = new LinearLayout(a);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttons.setClipChildren(false);
        buttons.setClipToPadding(false);
        prev = button(R.drawable.ic_prev, 38);
        play = button(R.drawable.ic_pause, 46);
        next = button(R.drawable.ic_next, 38);
        quiet = button(R.drawable.ic_moon, 38);
        playIcon = (ImageView) play.getChildAt(0);
        prev.onClick = () -> transport(t -> t.skipToPrevious());
        next.onClick = () -> transport(t -> t.skipToNext());
        play.onClick = () -> {
            PlaybackState st = controller != null ? MediaWatch.state(controller) : null;
            boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
            transport(t -> {
                if (playing) t.pause();
                else t.play();
            });
        };
        quiet.onClick = () -> {
            if (controls.getAlpha() < 0.5f) {
                poke();
                return;
            }
            if (onQuiet != null) onQuiet.run();
        };
        buttons.addView(prev, buttonLp(38, 0));
        buttons.addView(play, buttonLp(46, 22));
        buttons.addView(next, buttonLp(38, 22));
        buttons.addView(quiet, buttonLp(38, 22));
        controls.addView(buttons, lp(0, 14));
        col.addView(controls, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) controls.getLayoutParams()).topMargin = Ui.dp(16);

        card.addView(col, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LayoutParams cl = new LayoutParams(Ui.dp(CARD), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        cl.topMargin = Ui.dp(40);
        cl.rightMargin = Ui.dp(48);
        addView(card, cl);
    }

    boolean isOpen() {
        return open;
    }

    /** Opens on {@code c}'s session; false if nothing is playing any more. */
    boolean open(MediaController c) {
        if (c == null) return false;
        if (controller != null) {
            try {
                controller.unregisterCallback(watch);
            } catch (RuntimeException ignored) {
            }
        }
        open = true;
        controller = c;
        try {
            controller.registerCallback(watch, handler);
        } catch (RuntimeException e) {
            open = false;
            controller = null;
            return false;
        }
        shownTitle = null;
        show();
        animate().cancel();
        setVisibility(VISIBLE);
        setAlpha(0f);
        animate().alpha(1f).setDuration(Ui.reduceMotion ? 180 : 360).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(null).start();
        card.animate().cancel();
        if (Ui.reduceMotion) {
            card.setTranslationX(0f);
            card.setScaleX(1f);
            card.setScaleY(1f);
        } else {
            // it settles in from the corner it lives in
            card.setPivotX(Ui.dp(CARD));
            card.setPivotY(0f);
            card.setTranslationX(Ui.dp(28));
            card.setScaleX(0.96f);
            card.setScaleY(0.96f);
            card.animate().translationX(0f).scaleX(1f).scaleY(1f).setDuration(560).setStartDelay(0).setInterpolator(Ui.EMPHASIZED).start();
        }
        play.requestFocus();
        poke();
        handler.removeCallbacks(tick);
        handler.post(tick);
        MediaWatch.follow(follow, true);
        return true;
    }

    /**
     * Another player started playing and the remote's Play key would now reach it: the screen moves
     * to that one in place, its words and colours fading in as for a new song.
     */
    private void follow() {
        if (!open || controller == null) return;
        MediaController to = MediaWatch.moveTo(act, controller, watch, handler);
        if (to == null) return;
        controller = to;
        show();
    }

    @Override
    protected void onDetachedFromWindow() {
        open = false;
        MediaWatch.follow(follow, false);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(rest);
        handler.removeCallbacks(follow);
        if (controller != null) {
            try {
                controller.unregisterCallback(watch);
            } catch (RuntimeException ignored) {
            }
            controller = null;
        }
        super.onDetachedFromWindow();
    }

    void close() {
        if (!open) return;
        open = false;
        MediaWatch.follow(follow, false);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(rest);
        if (controller != null) {
            try {
                controller.unregisterCallback(watch);
            } catch (RuntimeException ignored) {
            }
        }
        controller = null;
        lastArt = null;
        lastArtUri = null;
        artFor = null;
        if (!Ui.reduceMotion) card.animate().translationX(Ui.dp(16)).setDuration(260).setStartDelay(0).setInterpolator(Ui.SOFT).start();
        animate().alpha(0f).setDuration(260).setStartDelay(0).setInterpolator(Ui.SOFT)
                .withEndAction(() -> {
                    if (!open) {
                        setVisibility(GONE);
                        art.setImageDrawable(null);
                    }
                }).start();
    }

    /** A button was pressed: the controls come back, and rest again after a while. */
    void poke() {
        handler.removeCallbacks(rest);
        if (controls.getAlpha() < 1f) {
            controls.animate().alpha(1f).setDuration(300).setStartDelay(0).setInterpolator(Ui.SOFT).start();
            app.animate().alpha(1f).setDuration(300).setStartDelay(0).start();
        }
        handler.postDelayed(rest, REST_MS);
    }

    /** Dedicated media buttons on the remote (including Fire TV's Rewind and Fast-Forward) work at once. */
    boolean key(int code) {
        MediaController.TransportControls t = null;
        try {
            t = controller != null ? controller.getTransportControls() : null;
        } catch (RuntimeException ignored) {
        }
        try {
            switch (code) {
                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    if (t != null) {
                        PlaybackState st = MediaWatch.state(controller);
                        if (st != null && st.getState() == PlaybackState.STATE_PLAYING) t.pause();
                        else t.play();
                    } else {
                        // the player let go of it: the key goes where the remote's own would
                        MediaWatch.dispatchKey(act, code);
                    }
                    return true;
                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY:
                    if (t != null) t.play();
                    else MediaWatch.dispatchKey(act, code);
                    return true;
                case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:
                    if (t != null) t.pause();
                    else MediaWatch.dispatchKey(act, code);
                    return true;
                case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:
                case android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    if (t != null) t.skipToNext();
                    else MediaWatch.dispatchKey(act, code);
                    return true;
                case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                case android.view.KeyEvent.KEYCODE_MEDIA_REWIND:
                    if (t != null) t.skipToPrevious();
                    else MediaWatch.dispatchKey(act, code);
                    return true;
                default:
                    return false;
            }
        } catch (RuntimeException e) {
            MediaWatch.dispatchKey(act, code);
            return true;
        }
    }

    private Bitmap lastArt;
    private String lastArtUri, fetching;
    /** The song the cover on show belongs to. */
    private String artFor;

    private interface Action {
        void run(MediaController.TransportControls t);
    }

    private void transport(Action a) {
        // if the buttons had faded away while resting, the first press wakes them rather than acting blind
        if (controls.getAlpha() < 0.5f) {
            poke();
            return;
        }
        if (controller != null) {
            try {
                a.run(controller.getTransportControls());
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Artwork, words and the play/pause icon from the session as it is now. */
    private void show() {
        if (controller == null) return;
        MediaMetadata md = MediaWatch.meta(controller);
        if (md != null) {
            String t = md.getString(MediaMetadata.METADATA_KEY_TITLE);
            if (t == null) t = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            String s = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (s == null) s = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            if (s == null) s = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            // a new song: its words fade in rather than snapping over the last one's
            if (!Ui.reduceMotion && shownTitle != null && t != null && !t.equals(shownTitle)) {
                for (View v : new View[]{title, by}) {
                    v.setAlpha(0f);
                    v.animate().alpha(1f).setDuration(600).setStartDelay(150).setInterpolator(Ui.SOFT).start();
                }
            }
            shownTitle = t;
            title.setText(t != null ? Ui.songTitle(t) : "");
            by.setText(s != null ? s : "");
            by.setVisibility(s == null || s.isEmpty() ? GONE : VISIBLE);
            Bitmap b = MediaWatch.extractBitmap(md);
            String uri = MediaWatch.extractArtUri(md);
            Bitmap cached = MediaWatch.cachedArt(uri);
            // the app's own picture is often a thumbnail: the full-size one from its link, when there is one
            if (cached != null && (b == null || cached.getWidth() > b.getWidth())) b = cached;
            if (b != null) {
                setArt(b);
                artFor = t;
            } else if (lastArt == null || uri == null && !java.util.Objects.equals(t, artFor)) {
                // a new song with no cover at all: the last song's cover and colours don't stay behind
                lastArt = null;
                artFor = t;
                appIcon();
            }
            if (uri != null && (b == null || b.getWidth() < SHARP_PX) && !uri.equals(fetching) && !uri.equals(lastArtUri)) {
                fetching = uri;
                final String want = uri;
                new SafeThread(() -> {
                    Bitmap loaded = Continue.load(act, want, Continue.COVER_PX);
                    handler.post(() -> {
                        if (want.equals(fetching)) fetching = null;
                        boolean current = isOpen() && want.equals(MediaWatch.extractArtUri(controller != null ? MediaWatch.meta(controller) : null));
                        if (loaded == null) {
                            // its cover couldn't be had: the last song's isn't left standing in for it
                            if (current && lastArt != null && !java.util.Objects.equals(shownTitle, artFor)) {
                                lastArt = null;
                                artFor = shownTitle;
                                appIcon();
                            }
                            return;
                        }
                        lastArtUri = want;
                        MediaWatch.cacheArt(want, loaded);
                        if (current) {
                            setArt(loaded);
                            artFor = shownTitle;
                        }
                    });
                }, "np-art").start();
            }
        }
        try {
            CharSequence name = act.getPackageManager().getApplicationLabel(
                    act.getPackageManager().getApplicationInfo(controller.getPackageName(), 0));
            app.setText((act.getString(R.string.now_playing_caps) + "  ·  " + name).toUpperCase(Locale.getDefault()));
        } catch (Exception e) {
            app.setText(act.getString(R.string.now_playing_caps));
        }
        PlaybackState st = MediaWatch.state(controller);
        boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        playIcon.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        progress();
    }

    /** A new cover fades in over the old one, and its colours across the card with it. */
    private void setArt(Bitmap b) {
        if (b == lastArt || lastArt != null && b.sameAs(lastArt)) return;
        boolean first = lastArt == null;
        lastArt = b;
        art.setImageBitmap(b);
        int[] c = colours(b);
        // washA lies under washB: crossfade them when the track's palette changes
        long dur = first || Ui.reduceMotion ? 0 : 1100;
        washA.animate().cancel();
        washB.animate().cancel();
        if (onA) {
            washB.setBackground(wash(c));
            washB.animate().alpha(1f).setDuration(dur).setStartDelay(0).setInterpolator(Ui.SOFT).start();
        } else {
            washA.setBackground(wash(c));
            washB.animate().alpha(0f).setDuration(dur).setStartDelay(0).setInterpolator(Ui.SOFT).start();
        }
        onA = !onA;
        if (!first && !Ui.reduceMotion) {
            art.setAlpha(0.3f);
            art.animate().alpha(1f).setDuration(600).setStartDelay(0).setInterpolator(Ui.SOFT).start();
        }
    }

    /** No cover at all: the app's own icon, over calm night colours. */
    private void appIcon() {
        try {
            art.setImageDrawable(act.getPackageManager().getApplicationIcon(controller.getPackageName()));
        } catch (Exception ignored) {
        }
        washA.animate().cancel();
        washB.animate().cancel();
        washA.setBackground(wash(NO_ART));
        washB.setAlpha(0f);
        onA = true;
    }

    /**
     * Three colours from the cover (its top left, middle and bottom right), deepened so white type
     * always reads on them and lifted a little so a grey cover still gives some colour.
     */
    private static int[] colours(Bitmap b) {
        try {
            Bitmap s = Bitmap.createScaledBitmap(b, 3, 3, true);
            int[] out = {tone(s.getPixel(0, 0), 0.42f), tone(s.getPixel(1, 1), 0.5f), tone(s.getPixel(2, 2), 0.28f)};
            if (s != b) s.recycle();
            return out;
        } catch (RuntimeException e) {
            return NO_ART;
        }
    }

    private static int tone(int c, float value) {
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.15f + 0.08f);
        hsv[2] = Math.min(hsv[2], value) * 0.6f + value * 0.4f;
        return Color.HSVToColor(hsv);
    }

    private static GradientDrawable wash(int[] c) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, c);
        g.setCornerRadius(Ui.dpf(RADIUS));
        return g;
    }

    /** Where it is now, estimated between the app's own updates from its last position and speed. */
    private void progress() {
        if (controller == null) return;
        MediaMetadata md = MediaWatch.meta(controller);
        PlaybackState st = MediaWatch.state(controller);
        long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0;
        if (st == null || dur <= 0) {
            bar.setVisibility(INVISIBLE);
            elapsed.setText("");
            left.setText("");
            return;
        }
        long pos = st.getPosition();
        long updated = st.getLastPositionUpdateTime();
        float speed = MediaWatch.speed(st);
        if (st.getState() == PlaybackState.STATE_PLAYING && updated > 0) {
            pos += (long) (Math.max(0, SystemClock.elapsedRealtime() - updated) * speed);
        }
        pos = Math.max(0, Math.min(dur, pos));
        bar.setVisibility(VISIBLE);
        bar.set(pos / (float) dur);
        elapsed.setText(clock(pos));
        left.setText("-" + clock(dur - pos));
    }

    static String clock(long ms) {
        long s = ms / 1000, h = s / 3600, m = (s / 60) % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s % 60) : String.format(Locale.ROOT, "%d:%02d", m, s % 60);
    }

    private Pad button(int icon, int sizeDp) {
        Pad p = new Pad(act, null, sizeDp / 2f, 0f);
        p.plainColor = 0x1AFFFFFF;
        p.edgeLight = true;
        p.edgeStrength = 0.6f;
        p.focusScale = Ui.FOCUS_SCALE_CONTROL;
        ImageView iv = p.tint(new ImageView(act), 1f);
        iv.setImageResource(icon);
        int s = Math.round(sizeDp * 0.4f);
        p.addView(iv, new LayoutParams(Ui.dp(s), Ui.dp(s), Gravity.CENTER));
        return p;
    }

    private static LayoutParams full() {
        return new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private static LinearLayout.LayoutParams buttonLp(int sizeDp, int leftDp) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(sizeDp), Ui.dp(sizeDp));
        l.leftMargin = Ui.dp(leftDp);
        return l;
    }

    private static LinearLayout.LayoutParams lp(int left, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = Ui.dp(left);
        p.topMargin = Ui.dp(top);
        return p;
    }
}

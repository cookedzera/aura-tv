package app.aura.home;

import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.GradientDrawable;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/**
 * Reusable full-screen interactive screensaver stage shared by both {@link Ambient} (Android's
 * DreamService) and {@link HomeActivity}'s instant built-in screensaver preview.
 *
 * Hosts drifting photographs ({@link Backdrop}), optional Apple Aerial streams ({@link AerialView}),
 * optional quotes set as a gallery caption ({@link Sayings}), clock and caption ({@link Story}), an
 * optional live {@link MusicStrip}, and a frosted top Scene & Aerial Category HUD.
 */
final class AmbientStage extends FrameLayout implements Backdrop.Listener {
    private static final long SCENE_MS = 15 * 60_000L;
    private static final long SWITCHER_IDLE_MS = 6_000L;
    private static final long HINT_MS = 4_500L;
    private static final long TOAST_MS = 3_200L;
    private static final long MUSIC_PAUSE_GRACE_MS = 12_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable onExit;

    private final FrameLayout stage;
    private final Story story;
    private final LinearLayout switcher;
    private final LinearLayout sceneRow;
    private final LinearLayout kindRow;
    private final TextView toastPill;
    private final TextView hintPill;
    private final View veil;

    private final String[] sceneKeys;
    private final int[] sceneNames;
    private final TextView[] sceneChips;
    private final GradientDrawable[] scenePills;
    private final TextView[] kindChips;
    private final GradientDrawable[] kindPills;
    private final boolean hasAerialRow;

    private Backdrop backdrop;
    private Scene scene;
    private AerialView aerial;
    private MusicStrip music;
    private MediaController musicController;

    private String currentKind = "photos";
    private int turn;
    private int switcherRow;
    private int sceneCursor;
    private int kindCursor;
    private boolean running;
    private boolean photos;
    private boolean tickRegistered;
    private boolean switcherOpen;
    private boolean musicPauseScheduled;

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (story != null) story.tick(Calendar.getInstance());
        }
    };

    private final Runnable rotate = new Runnable() {
        @Override
        public void run() {
            if (!running || music != null) return;
            String next = choose(++turn);
            // the photographs alone by turns (the news is on): no dip to black for the scene already there
            if (!next.equals(currentKind)) show(next, true);
            main.postDelayed(this, SCENE_MS);
        }
    };

    private final Runnable autoHideSwitcher = this::hideSwitcher;
    private final Runnable autoHideHint = this::hideHint;
    private final Runnable autoHideToast = this::hideToast;
    private final Runnable mediaFollow = this::onMediaChanged;
    private final Runnable musicPauseExit = this::endMusic;

    private final MediaController.Callback musicWatch = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            if (!running || music == null) return;
            int s = state != null ? state.getState() : PlaybackState.STATE_NONE;
            if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) {
                musicPauseScheduled = false;
                main.removeCallbacks(musicPauseExit);
            } else if (s == PlaybackState.STATE_STOPPED || s == PlaybackState.STATE_NONE) {
                endMusic();
            } else if (!musicPauseScheduled) {
                musicPauseScheduled = true;
                main.postDelayed(musicPauseExit, MUSIC_PAUSE_GRACE_MS);
            }
        }

        @Override
        public void onSessionDestroyed() {
            if (!running) return;
            MediaWatch.Playing next = MediaWatch.now(getContext());
            if (next != null && next.playing && next.controller != null
                    && (musicController == null || !next.controller.getSessionToken().equals(musicController.getSessionToken()))) {
                bindMusicController(next.controller);
                musicPauseScheduled = false;
                main.removeCallbacks(musicPauseExit);
                return;
            }
            endMusic();
        }
    };

    AmbientStage(Context c, Runnable onExit) {
        super(c);
        this.onExit = onExit;
        if (Ui.heavy == null) Ui.init(c);
        setBackgroundColor(0xFF000000);

        // 1. Stage (Backdrop + optional AerialView + optional Sayings)
        stage = new FrameLayout(c);
        addView(stage, full());

        backdrop = new Backdrop(c);
        backdrop.setSaver(true);
        backdrop.setIntro(true);
        backdrop.setListener(this);
        // resting, the eye wants change sooner than on the home screen
        backdrop.setShowMs(40_000);

        // 2. Story (bottom clock/weather + caption)
        story = new Story(c, backdrop);
        story.setAlpha(0f);
        addView(story, full());

        // 4. Frosted top Scene & Aerial Category switcher HUD bar (hidden until DPAD_UP)
        hasAerialRow = Build.VERSION.SDK_INT >= 24;
        if (hasAerialRow) {
            // every scene but Off, the last: that one is chosen in Settings, not while it plays
            sceneKeys = java.util.Arrays.copyOf(Prefs.SAVERS, Prefs.SAVERS.length - 1);
            sceneNames = java.util.Arrays.copyOf(Prefs.SAVER_NAMES, sceneKeys.length);
        } else {
            sceneKeys = new String[]{"auto", "photos", "sayings"};
            sceneNames = new int[]{R.string.saver_auto, R.string.photographs, R.string.saver_sayings};
        }

        switcher = new LinearLayout(c);
        switcher.setOrientation(LinearLayout.VERTICAL);
        switcher.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(14));
        GradientDrawable hudBg = new GradientDrawable();
        hudBg.setCornerRadius(Ui.dpf(20));
        hudBg.setColor(Ui.glassSmoke(0.76f));
        hudBg.setStroke(Ui.hair(), 0x38FFFFFF);
        switcher.setBackground(hudBg);
        switcher.setAlpha(0f);
        switcher.setVisibility(GONE);

        sceneRow = new LinearLayout(c);
        sceneRow.setOrientation(LinearLayout.HORIZONTAL);
        sceneRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView sceneLabel = Ui.caps(c, 7.5f, 0xA6FFFFFF, 0.22f);
        sceneLabel.setText(c.getString(R.string.scenes_up));
        sceneLabel.setMinWidth(Ui.dp(62));
        sceneRow.addView(sceneLabel, wrapLinear(0, 0));

        sceneChips = new TextView[sceneKeys.length];
        scenePills = new GradientDrawable[sceneKeys.length];
        for (int i = 0; i < sceneKeys.length; i++) {
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius(Ui.dpf(14));
            TextView chip = Ui.text(c, 11.5f, Ui.medium, 0xCCFFFFFF);
            chip.setText(c.getString(sceneNames[i]));
            chip.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
            chip.setBackground(pill);
            sceneChips[i] = chip;
            scenePills[i] = pill;
            sceneRow.addView(chip, wrapLinear(i == 0 ? 10 : 6, 0));
        }
        switcher.addView(sceneRow, wrapLinear(0, 0));

        if (hasAerialRow) {
            kindRow = new LinearLayout(c);
            kindRow.setOrientation(LinearLayout.HORIZONTAL);
            kindRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView kindLabel = Ui.caps(c, 7.5f, 0xA6FFFFFF, 0.22f);
            kindLabel.setText(c.getString(R.string.saver_aerials));
            kindLabel.setMinWidth(Ui.dp(62));
            kindRow.addView(kindLabel, wrapLinear(0, 0));

            kindChips = new TextView[Aerials.KINDS.length];
            kindPills = new GradientDrawable[Aerials.KINDS.length];
            for (int i = 0; i < Aerials.KINDS.length; i++) {
                GradientDrawable pill = new GradientDrawable();
                pill.setCornerRadius(Ui.dpf(14));
                TextView chip = Ui.text(c, 11.5f, Ui.medium, 0xCCFFFFFF);
                chip.setText(c.getString(Aerials.KIND_NAMES[i]));
                chip.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
                chip.setBackground(pill);
                kindChips[i] = chip;
                kindPills[i] = pill;
                kindRow.addView(chip, wrapLinear(i == 0 ? 10 : 6, 0));
            }
            switcher.addView(kindRow, wrapLinear(0, 8));
        } else {
            kindRow = null;
            kindChips = new TextView[0];
            kindPills = new GradientDrawable[0];
        }

        LayoutParams sl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        sl.topMargin = Ui.dp(28);
        sl.leftMargin = Ui.dp(24);
        sl.rightMargin = Ui.dp(24);
        addView(switcher, sl);

        // 5. Brief confirmation toast pill for scene / category switches
        toastPill = Ui.text(c, 12.5f, Ui.medium, 0xF5FFFFFF);
        toastPill.setPadding(Ui.dp(18), Ui.dp(9), Ui.dp(18), Ui.dp(9));
        GradientDrawable toastBg = new GradientDrawable();
        toastBg.setCornerRadius(Ui.dpf(18));
        toastBg.setColor(0xD910131A);
        toastBg.setStroke(Ui.hair(), 0x38FFFFFF);
        toastPill.setBackground(toastBg);
        toastPill.setAlpha(0f);
        toastPill.setVisibility(GONE);
        LayoutParams tl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tl.topMargin = Ui.dp(30);
        addView(toastPill, tl);

        // 6. Quiet bottom control hint pill (shown briefly on OK / INFO)
        hintPill = Ui.text(c, 11f, Ui.medium, 0xD9FFFFFF);
        hintPill.setText(c.getString(R.string.saver_hud_controls));
        hintPill.setPadding(Ui.dp(16), Ui.dp(7), Ui.dp(16), Ui.dp(7));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setCornerRadius(Ui.dpf(16));
        hintBg.setColor(0xA6101319);
        hintBg.setStroke(Ui.hair(), 0x26FFFFFF);
        hintPill.setBackground(hintBg);
        hintPill.setAlpha(0f);
        hintPill.setVisibility(GONE);
        LayoutParams hl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hl.bottomMargin = Ui.dp(42);
        addView(hintPill, hl);

        // 7. Black transition veil (flat colour, no offscreen layer)
        veil = new View(c) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        veil.setBackgroundColor(0xFF000000);
        veil.setAlpha(0f);
        addView(veil, full());
    }

    // ---- lifecycle ------------------------------------------------------------------------------

    /** Opens on a small copy of home's photograph while the screensaver's own decodes. */
    void openFrom(Backdrop home) {
        if (backdrop != null) home.lendStandIn(backdrop);
    }

    void start() {
        if (running || backdrop == null) return;
        Context c = getContext();
        if (Ui.heavy == null) Ui.init(c);
        Ui.syncPrefs(c);
        Backdrop.calm = Perf.light(c) || Ui.reduceMotion;
        Weather.placeSun(c);
        backdrop.restoreLiveState();

        // each rest starts somewhere new in the rotation
        turn = Prefs.device(c).getInt("saver_turn", 0);
        Prefs.device(c).edit().putInt("saver_turn", turn + 1).apply();

        // inspect active music BEFORE building the initial scene so we never build+destroy Sayings/Aerial #1
        MediaWatch.Playing p = MediaWatch.now(c);
        boolean musicPlaying = p != null && p.playing && p.controller != null;
        String initialKind = choose(turn);
        if (musicPlaying && isSayings(initialKind)) {
            initialKind = initialKind.startsWith("aerial") ? "aerials" : "photos";
        }

        running = true;
        build(initialKind, false);
        if (!tickRegistered) {
            try {
                c.registerReceiver(tick, new IntentFilter(Intent.ACTION_TIME_TICK));
                tickRegistered = true;
            } catch (RuntimeException ignored) {
            }
        }
        story.setClockAllowed(Prefs.on(c, Prefs.SAVER_CLOCK));
        story.weather(Weather.now(c));
        story.tick(Calendar.getInstance());
        if (scene == null) {
            Backdrop.Wallpaper cur = backdrop.wallpaper();
            if (cur != null && photos) story.set(cur, false);
            story.reveal(1400);
        }

        if (musicPlaying) {
            attachMusic(p.controller);
        } else if (Prefs.saver(c).equals("auto")) {
            main.postDelayed(rotate, SCENE_MS);
        }
        MediaWatch.follow(mediaFollow, true);
    }

    void stop() {
        boolean wasRunning = running;
        running = false;
        MediaWatch.follow(mediaFollow, false);
        main.removeCallbacksAndMessages(null);
        musicPauseScheduled = false;
        detachMusicController();
        if (music != null) {
            MusicStrip m = music;
            music = null;
            m.stop();
            m.animate().cancel();
            if (m.getParent() == this) removeView(m);
        }
        if (tickRegistered) {
            tickRegistered = false;
            try {
                getContext().unregisterReceiver(tick);
            } catch (RuntimeException ignored) {
            }
        }
        switcherOpen = false;
        switcher.animate().cancel();
        switcher.setAlpha(0f);
        switcher.setVisibility(GONE);
        toastPill.animate().cancel();
        toastPill.setAlpha(0f);
        toastPill.setVisibility(GONE);
        hintPill.animate().cancel();
        hintPill.setAlpha(0f);
        hintPill.setVisibility(GONE);
        story.animate().cancel();
        story.stopNews();
        story.setNewsAllowed(true);
        veil.animate().cancel();
        veil.setAlpha(0f);
        if (wasRunning && backdrop != null) backdrop.saveLiveState();
        stopScene();
    }

    /** Immediately drops cached bitmaps (used by DreamService onDreamingStopped so home has memory). */
    void trim() {
        if (backdrop != null) backdrop.trim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
    }

    /** Final teardown when the host window detaches. */
    void release() {
        stop();
        if (backdrop != null) {
            backdrop.release();
            backdrop = null;
        }
        stage.removeAllViews();
        scene = null;
        aerial = null;
    }

    @Override
    protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    // ---- interactive remote keys ----------------------------------------------------------------

    boolean handleKey(KeyEvent e) {
        if (e == null) return false;
        int code = e.getKeyCode();
        // Always pass volume & hardware power/sleep keys straight through to the TV
        if (code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE
                || code == KeyEvent.KEYCODE_POWER
                || code == KeyEvent.KEYCODE_SLEEP
                || code == KeyEvent.KEYCODE_WAKEUP
                || code == KeyEvent.KEYCODE_TV_POWER) {
            return false;
        }
        int action = e.getAction();
        if (action != KeyEvent.ACTION_DOWN) {
            // Swallow matching ACTION_UP cleanly so orphaned releases never leak through
            return action == KeyEvent.ACTION_UP;
        }
        // Media keys forward to the active media controller without exiting the screensaver
        if (isMediaKey(code)) {
            if (e.getRepeatCount() == 0) forwardMediaKey(code);
            return true;
        }
        if (switcherOpen) {
            return handleSwitcherKey(code, e.getRepeatCount());
        }
        if (e.getRepeatCount() > 0) return true;
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            openSwitcher();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
            if (aerial != null && aerial.showing()) {
                aerial.next(Aerials.kind(getContext()));
            } else if (backdrop != null) {
                backdrop.step(dir);
                if (scene == null && story != null) story.revealCaption();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_INFO) {
            if (scene == null && story != null) story.revealCaption();
            flashHint();
            return true;
        }
        // OK, Back and every other button wake the TV, as a screensaver always has: only the arrows
        // above and Info are the screensaver's own
        if (onExit != null) onExit.run();
        return true;
    }

    private boolean handleSwitcherKey(int code, int repeat) {
        if (Pad.isBack(code)) {
            if (repeat == 0) hideSwitcher();
            return true;
        }
        if (code == KeyEvent.KEYCODE_HOME) {
            if (repeat == 0) {
                hideSwitcher();
                if (onExit != null) onExit.run();
            }
            return true;
        }
        resetSwitcherTimer();
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
            if (switcherRow == 0) {
                sceneCursor = Math.max(0, Math.min(sceneKeys.length - 1, sceneCursor + dir));
            } else if (hasAerialRow) {
                kindCursor = Math.max(0, Math.min(Aerials.KINDS.length - 1, kindCursor + dir));
            }
            updateSwitcherUi();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (repeat == 0 && hasAerialRow) {
                switcherRow = 1 - switcherRow;
                updateSwitcherUi();
            }
            return true;
        }
        if (Pad.isConfirm(code)) {
            if (repeat == 0) applySwitcherSelection();
            return true;
        }
        return true;
    }

    private static boolean isMediaKey(int code) {
        return code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || code == KeyEvent.KEYCODE_MEDIA_PLAY
                || code == KeyEvent.KEYCODE_MEDIA_PAUSE
                || code == KeyEvent.KEYCODE_MEDIA_NEXT
                || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || code == KeyEvent.KEYCODE_MEDIA_STOP
                || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || code == KeyEvent.KEYCODE_MEDIA_REWIND;
    }

    private void forwardMediaKey(int code) {
        MediaController mc = musicController;
        if (mc == null) {
            MediaWatch.Playing p = MediaWatch.now(getContext());
            if (p != null) mc = p.controller;
        }
        if (mc == null) return;
        try {
            MediaController.TransportControls tc = mc.getTransportControls();
            if (tc == null) return;
            switch (code) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: {
                    PlaybackState st = MediaWatch.state(mc);
                    boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
                    if (playing) tc.pause();
                    else tc.play();
                    break;
                }
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    tc.play();
                    break;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    tc.pause();
                    break;
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    tc.skipToNext();
                    break;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    tc.skipToPrevious();
                    break;
                case KeyEvent.KEYCODE_MEDIA_STOP:
                    tc.stop();
                    break;
                default:
                    break;
            }
        } catch (RuntimeException ignored) {
        }
    }

    // ---- HUD switcher, toast & hint -------------------------------------------------------------

    private void openSwitcher() {
        Context c = getContext();
        String savedScene = Prefs.saver(c);
        sceneCursor = 0;
        for (int i = 0; i < sceneKeys.length; i++) {
            if (sceneKeys[i].equals(savedScene)) {
                sceneCursor = i;
                break;
            }
        }
        if (hasAerialRow) {
            String savedKind = Aerials.kind(c);
            kindCursor = 0;
            for (int i = 0; i < Aerials.KINDS.length; i++) {
                if (Aerials.KINDS[i].equals(savedKind)) {
                    kindCursor = i;
                    break;
                }
            }
        }
        switcherRow = 0;
        switcherOpen = true;
        hideToast();
        updateSwitcherUi();
        switcher.animate().cancel();
        switcher.setVisibility(VISIBLE);
        if (Ui.reduceMotion) {
            switcher.setAlpha(1f);
            switcher.setTranslationY(0f);
        } else {
            switcher.setAlpha(0f);
            switcher.setTranslationY(-Ui.dpf(12));
            switcher.animate().alpha(1f).translationY(0f).setDuration(260).setStartDelay(0)
                    .setInterpolator(Ui.EMPHASIZED).withEndAction(null).start();
        }
        resetSwitcherTimer();
    }

    private void resetSwitcherTimer() {
        main.removeCallbacks(autoHideSwitcher);
        main.postDelayed(autoHideSwitcher, SWITCHER_IDLE_MS);
    }

    private void hideSwitcher() {
        main.removeCallbacks(autoHideSwitcher);
        if (!switcherOpen && switcher.getVisibility() != VISIBLE) return;
        switcherOpen = false;
        switcher.animate().cancel();
        if (Ui.reduceMotion) {
            switcher.setAlpha(0f);
            switcher.setTranslationY(0f);
            switcher.setVisibility(GONE);
        } else {
            switcher.animate().alpha(0f).translationY(-Ui.dpf(8)).setDuration(220).setStartDelay(0)
                    .setInterpolator(Ui.SOFT).withEndAction(() -> {
                        if (!switcherOpen) switcher.setVisibility(GONE);
                    }).start();
        }
    }

    private void updateSwitcherUi() {
        Context c = getContext();
        String savedScene = Prefs.saver(c);
        sceneRow.setAlpha(switcherRow == 0 ? 1f : 0.60f);
        for (int i = 0; i < sceneChips.length; i++) {
            boolean focused = switcherOpen && switcherRow == 0 && i == sceneCursor;
            boolean active = sceneKeys[i].equals(savedScene);
            stylePill(sceneChips[i], scenePills[i], focused, active);
        }
        if (hasAerialRow && kindRow != null) {
            String savedKind = Aerials.kind(c);
            kindRow.setAlpha(switcherRow == 1 ? 1f : 0.60f);
            for (int i = 0; i < kindChips.length; i++) {
                boolean focused = switcherOpen && switcherRow == 1 && i == kindCursor;
                boolean active = Aerials.KINDS[i].equals(savedKind);
                stylePill(kindChips[i], kindPills[i], focused, active);
            }
        }
    }

    private static void stylePill(TextView chip, GradientDrawable pill, boolean focused, boolean active) {
        if (focused) {
            pill.setColor(0xF5FFFFFF);
            pill.setStroke(0, 0);
            chip.setTextColor(0xFF0B0E16);
        } else if (active) {
            pill.setColor(0x36FFFFFF);
            pill.setStroke(Ui.hair(), 0x55FFFFFF);
            chip.setTextColor(0xFFFFFFFF);
        } else {
            pill.setColor(0x00000000);
            pill.setStroke(0, 0);
            chip.setTextColor(0xB3FFFFFF);
        }
        float sc = focused && !Ui.reduceMotion ? 1.04f : 1f;
        chip.setScaleX(sc);
        chip.setScaleY(sc);
    }

    private void applySwitcherSelection() {
        Context c = getContext();
        hideSwitcher();
        if (switcherRow == 0) {
            String mode = sceneKeys[sceneCursor];
            Prefs.of(c).edit().putString(Prefs.SAVER, mode).apply();
            showToast(c.getString(R.string.saver_scene_switched, c.getString(sceneNames[sceneCursor])));
            main.removeCallbacks(rotate);
            // while a song plays, quotes would sit on the music strip (whatever was picked): their scene without them
            String target = choose(turn);
            if (music != null && isSayings(target)) {
                target = target.startsWith("aerial") ? "aerials" : "photos";
            }
            // the scene already showing stays as it is: no dip to black, no new video to load
            if (!target.equals(currentKind)) show(target, true);
            if (mode.equals("auto") && music == null) main.postDelayed(rotate, SCENE_MS);
        } else if (hasAerialRow) {
            String kind = Aerials.KINDS[kindCursor];
            Prefs.of(c).edit().putString(Prefs.SCENE_KIND, kind).apply();
            showToast(c.getString(R.string.saver_category_switched, c.getString(Aerials.KIND_NAMES[kindCursor])));
            if (aerial != null) {
                aerial.next(kind);
            } else {
                show(scene instanceof Sayings ? "aerial_sayings" : "aerials", true);
            }
        }
    }

    private void showToast(String text) {
        main.removeCallbacks(autoHideToast);
        toastPill.animate().cancel();
        toastPill.setText(text);
        toastPill.setVisibility(VISIBLE);
        if (Ui.reduceMotion) {
            toastPill.setAlpha(1f);
        } else {
            toastPill.setAlpha(0f);
            toastPill.animate().alpha(1f).setDuration(240).setStartDelay(0)
                    .setInterpolator(Ui.EMPHASIZED).withEndAction(null).start();
        }
        main.postDelayed(autoHideToast, TOAST_MS);
    }

    private void hideToast() {
        main.removeCallbacks(autoHideToast);
        if (toastPill.getVisibility() != VISIBLE) return;
        toastPill.animate().cancel();
        if (Ui.reduceMotion) {
            toastPill.setAlpha(0f);
            toastPill.setVisibility(GONE);
        } else {
            toastPill.animate().alpha(0f).setDuration(300).setStartDelay(0)
                    .setInterpolator(Ui.SOFT).withEndAction(() -> toastPill.setVisibility(GONE)).start();
        }
    }

    private void flashHint() {
        main.removeCallbacks(autoHideHint);
        hintPill.animate().cancel();
        hintPill.setVisibility(VISIBLE);
        if (Ui.reduceMotion) {
            hintPill.setAlpha(1f);
        } else {
            hintPill.animate().alpha(1f).setDuration(260).setStartDelay(0)
                    .setInterpolator(Ui.EMPHASIZED).withEndAction(null).start();
        }
        main.postDelayed(autoHideHint, HINT_MS);
    }

    private void hideHint() {
        main.removeCallbacks(autoHideHint);
        if (hintPill.getVisibility() != VISIBLE) return;
        hintPill.animate().cancel();
        if (Ui.reduceMotion) {
            hintPill.setAlpha(0f);
            hintPill.setVisibility(GONE);
        } else {
            hintPill.animate().alpha(0f).setDuration(500).setStartDelay(0)
                    .setInterpolator(Ui.SOFT).withEndAction(() -> hintPill.setVisibility(GONE)).start();
        }
    }

    // ---- Backdrop.Listener ----------------------------------------------------------------------

    @Override
    public void onWallpaperChanged(Backdrop.Wallpaper w, float lumaTop, float lumaBottom, boolean first) {
        if (photos && scene == null && story != null) story.set(w, !first);
        if (!photos) return;
        // with the quotes, a new photograph brings a new quote
        if (!first && scene instanceof Sayings) ((Sayings) scene).turnNow();
    }

    // ---- live music integration -----------------------------------------------------------------

    private void onMediaChanged() {
        if (!running) return;
        MediaWatch.Playing p = MediaWatch.now(getContext());
        if (music == null) {
            if (p != null && p.playing && p.controller != null) {
                main.removeCallbacks(rotate);
                musicPauseScheduled = false;
                main.removeCallbacks(musicPauseExit);
                if (scene instanceof Sayings) {
                    show(aerial != null ? "aerials" : "photos", true);
                }
                attachMusic(p.controller);
            }
            return;
        }
        if (p == null || p.controller == null) {
            endMusic();
            return;
        }
        if (p.playing) {
            musicPauseScheduled = false;
            main.removeCallbacks(musicPauseExit);
            if (musicController == null
                    || !p.controller.getSessionToken().equals(musicController.getSessionToken())) {
                bindMusicController(p.controller);
            }
            return;
        }
        PlaybackState st = MediaWatch.state(p.controller);
        int state = st != null ? st.getState() : PlaybackState.STATE_NONE;
        if (state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_NONE) {
            endMusic();
        } else if (!musicPauseScheduled) {
            musicPauseScheduled = true;
            main.postDelayed(musicPauseExit, MUSIC_PAUSE_GRACE_MS);
        }
    }

    private void attachMusic(MediaController mc) {
        if (mc == null || music != null) return;
        Context c = getContext();
        musicPauseScheduled = false;
        main.removeCallbacks(musicPauseExit);
        bindMusicController(mc);

        story.setNewsAllowed(false);
        final MusicStrip mine = new MusicStrip(c);
        music = mine;
        LayoutParams ml = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        // bottom left, on the same line as the caption across from it (the clock is up top)
        ml.leftMargin = Ui.dp(64);
        ml.bottomMargin = Ui.dp(56);
        int at = indexOfChild(switcher);
        addView(mine, at >= 0 ? at : getChildCount(), ml);
        mine.start(mc, () -> {
            if (mine.getParent() == AmbientStage.this) removeView(mine);
            if (music == mine) {
                music = null;
                detachMusicController();
            }
            musicPauseScheduled = false;
            main.removeCallbacks(musicPauseExit);
            if (running && music == null) restoreAfterMusic();
        });
    }

    private void bindMusicController(MediaController mc) {
        detachMusicController();
        musicController = mc;
        if (mc == null) return;
        try {
            mc.registerCallback(musicWatch, main);
        } catch (RuntimeException ignored) {
        }
    }

    private void detachMusicController() {
        MediaController mc = musicController;
        musicController = null;
        if (mc == null) return;
        try {
            mc.unregisterCallback(musicWatch);
        } catch (RuntimeException ignored) {
        }
    }

    private void endMusic() {
        musicPauseScheduled = false;
        main.removeCallbacks(musicPauseExit);
        detachMusicController();
        MusicStrip mine = music;
        if (mine == null) return;
        music = null;
        mine.stop();
    }

    private void restoreAfterMusic() {
        if (!running || music != null) return;
        story.setNewsAllowed(true);
        String wanted = choose(turn);
        if (!wanted.equals(currentKind)) {
            show(wanted, true);
        } else if (scene == null) story.startNews();
        main.removeCallbacks(rotate);
        if (Prefs.saver(getContext()).equals("auto")) {
            main.postDelayed(rotate, SCENE_MS);
        }
    }

    // ---- choosing and switching scenes ----------------------------------------------------------

    private static boolean isSayings(String kind) {
        return "sayings".equals(kind) || "aerial_sayings".equals(kind);
    }

    /** The scene for this turn: the one chosen in Settings, or in Auto the photographs and quotes by turns. */
    private String choose(int n) {
        Context c = getContext();
        String mode = Prefs.saver(c);
        // started by hand while switched off: the photographs
        if (mode.equals("off")) return "photos";
        if (!mode.equals("auto")) return mode;
        // quotes would sit where the news is: with it on, Auto leaves them out
        boolean news = !LockNews.mode(c).isEmpty();
        if (Prefs.aerialSaver(c, mode)) {
            if (news) return Compat.mod(n, 2) == 0 ? "photos" : "aerials";
            int t = Compat.mod(n, 3);
            return t == 0 ? "photos" : t == 1 ? "aerials" : "aerial_sayings";
        }
        return news || Compat.mod(n, 2) == 0 ? "photos" : "sayings";
    }

    /** Moves to {@code kind}; with {@code fade}, through a soft dip to black. */
    private void show(String kind, boolean fade) {
        if (!fade || Ui.reduceMotion) {
            veil.animate().cancel();
            veil.setAlpha(0f);
            build(kind, true);
            return;
        }
        veil.animate().cancel();
        veil.animate().alpha(1f).setDuration(600).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(() -> {
            if (!running || stage == null || backdrop == null) return;
            build(kind, true);
            veil.animate().alpha(0f).setDuration(1000).setStartDelay(200).setInterpolator(Ui.SOFT).withEndAction(null).start();
        }).start();
    }

    private void build(String kind, boolean revealStory) {
        Context c = getContext();
        stopScene();
        stage.removeAllViews();
        scene = null;
        aerial = null;
        currentKind = kind;
        // drifting photographs lie beneath every scene: aerials load over them out of sight,
        // and photos show seamlessly if the network can't bring a video
        photos = true;
        if (backdrop != null) stage.addView(backdrop, full());
        boolean aerials = kind.startsWith("aerial") && Build.VERSION.SDK_INT >= 24;
        if (aerials) {
            aerial = new AerialView(c, false, new AerialView.Listener() {
                @Override
                public void shown(Aerials.Video v) {
                    // photographs rest beneath the video (nothing drawn for nothing)
                    photos = false;
                    story.overVideo(!photos);
                    if (backdrop != null) backdrop.stop();
                    if (scene == null && story != null) {
                        story.set(getContext().getString(R.string.aerial_by_apple), v.label, "", "", 0, true);
                    }
                    if (scene instanceof Sayings) ((Sayings) scene).turnNow();
                }

                @Override
                public void lost() {
                    photos = true;
                    story.overVideo(!photos);
                    if (running && backdrop != null) {
                        backdrop.start();
                        Backdrop.Wallpaper w = backdrop.wallpaper();
                        if (w != null && scene == null && story != null) story.set(w, true);
                    }
                }
            });
            aerial.setRest(Sun.phase(System.currentTimeMillis()) == Sun.Phase.NIGHT ? 0.26f : 0f);
            stage.addView(aerial, full());
        }
        boolean clockAllowed = Prefs.on(c, Prefs.SAVER_CLOCK);
        if (isSayings(kind)) {
            Sayings s = new Sayings(c);
            s.setClockAllowed(clockAllowed);
            scene = s;
            stage.addView(s, full());
        }
        // quotes carry their own words and clock: Story steps aside completely so captions never collide
        boolean showStory = scene == null;
        story.setVisibility(showStory ? VISIBLE : GONE);
        story.overVideo(!photos);
        story.setClockShown(showStory || !scene.ownClock());
        story.setClockAllowed(clockAllowed);
        if (!showStory) {
            story.animate().cancel();
            story.setAlpha(0f);
            story.stopNews();
        }
        if (running) {
            startScene();
            if (showStory && revealStory) {
                story.tick(Calendar.getInstance());
                Backdrop.Wallpaper w = backdrop != null ? backdrop.wallpaper() : null;
                if (w != null && photos) story.set(w, false);
                if (story.getAlpha() < 0.99f) story.reveal(300);
                else story.startNews();
            }
        }
    }

    private void startScene() {
        if (scene != null) scene.start();
        if (backdrop != null) backdrop.start();
        if (aerial != null) aerial.next(Aerials.kind(getContext()));
    }

    private void stopScene() {
        if (scene != null) scene.stop();
        if (backdrop != null) backdrop.stop();
        if (aerial != null) aerial.release();
    }

    private static LayoutParams full() {
        return new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private static LinearLayout.LayoutParams wrapLinear(int leftDp, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = Ui.dp(leftDp);
        p.topMargin = Ui.dp(topDp);
        return p;
    }
}

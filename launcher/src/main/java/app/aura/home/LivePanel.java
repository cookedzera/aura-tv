package app.aura.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/**
 * A narrow, solid panel in a translucent window. The player decides whether losing focus pauses
 * playback. No preview or compositor blur is needed to show the app underneath.
 */
public class LivePanel extends Activity implements ControlCenter.Host {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Ui.fit(base));
    }

    private static volatile LivePanel showing;

    static boolean isShowing() {
        LivePanel p = showing;
        return p != null && !p.isFinishing() && !p.closing;
    }

    /** Opens or toggles Control Center (or its Inputs sheet) over the app currently on screen. */
    static boolean show(Context c, boolean inputs, boolean toggle) {
        try {
            String over = HomeKeys.lastApp != null ? HomeKeys.lastApp : "";
            c.startActivity(new Intent(c, LivePanel.class)
                    .putExtra("inputs", inputs)
                    .putExtra("toggle", toggle)
                    .putExtra("pressed", SystemClock.uptimeMillis())
                    .putExtra("over", over)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The whole board over the app in front, asked for from the layer above it ({@link QuickLayer}). */
    static boolean full(Context c, boolean inputs) {
        try {
            c.startActivity(new Intent(c, LivePanel.class)
                    .putExtra("inputs", inputs)
                    .putExtra("full", true)
                    .putExtra("over", HomeKeys.lastApp != null ? HomeKeys.lastApp : "")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public boolean lean() {
        return true;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private ControlCenter cc;
    private Ask ask;
    private View pinFrom;
    private long unlockedUntil;
    private GlassFrame hud;
    private ImageView hudIcon;
    private TextView hudText;
    private View quietVeil;
    private boolean quietScreen;
    private boolean closing;
    private boolean awaitingPermission;
    private String overPkg = "";
    /** When the panel first came on screen; a press sooner than {@link #SEEN_MS} after it was made before it could be seen. */
    private long seenAt;
    private static final long SEEN_MS = 300;

    static void expectPermission(Activity a) {
        if (a instanceof LivePanel) ((LivePanel) a).awaitingPermission = true;
    }

    private final Runnable hideHud = () -> {
        if (hud == null) return;
        hud.animate().alpha(0f).translationY(-Ui.dp(10)).setDuration(220).setInterpolator(Ui.SOFT)
                .withEndAction(() -> hud.setVisibility(View.INVISIBLE)).start();
    };

    private final Runnable mediaChanged = () -> runOnUiThread(() -> {
        if (!isDestroyed() && !closing && !quietScreen && seenAt > 0 && showing == this)
            cc.music(MediaWatch.now(this));
    });

    private final BroadcastReceiver clockReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String act = i != null ? i.getAction() : null;
            if (Intent.ACTION_TIME_CHANGED.equals(act) || Intent.ACTION_TIMEZONE_CHANGED.equals(act)) {
                Bedtime.reschedule(c);
            }
            if (cc != null) cc.tick(Calendar.getInstance());
        }
    };
    private boolean clockRegistered;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        overridePendingTransition(0, 0);
        showing = this;
        Ui.init(this);
        Ui.light = Perf.light(this);

        root = HomeActivity.flat(this);
        root.setClipChildren(false);

        cc = new ControlCenter(this, this);
        root.addView(cc.panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        quietVeil = new View(this) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        quietVeil.setBackgroundColor(0xFF000000);
        quietVeil.setAlpha(0f);
        quietVeil.setVisibility(View.GONE);
        root.addView(quietVeil, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        NightGlass.attachWindow(root);
        setContentView(root);
        Compat.keyboardForText(getWindow(), root);
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                // posted past this frame: the moment the panel is there to be seen
                handler.post(() -> {
                    seenAt = SystemClock.uptimeMillis();
                    QuickLayer.hide();
                    // A cold media service can block on another process. The
                    // remote and first frame shouldn't have to wait for it.
                    if (MediaWatch.onChange == mediaChanged) mediaChanged.run();
                });
                return true;
            }
        });
        applyIntent(getIntent(), true);
    }

    private void buildHud() {
        hud = new GlassFrame(this, null, 21, 0.6f);
        hud.plainColor = Ui.GLASS_OVERLAY;
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(15), 0, Ui.dp(19), 0);
        hudIcon = ControlCenter.icon(this, R.drawable.ic_check);
        r.addView(hudIcon, new LinearLayout.LayoutParams(Ui.dp(17), Ui.dp(17)));
        hudText = Ui.text(this, 14, Ui.medium, 0xFFFFFFFF);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.leftMargin = Ui.dp(10);
        r.addView(hudText, tl);
        hud.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hud.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hud.setAlpha(0f);
        hud.setVisibility(View.INVISIBLE);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(42), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hl.topMargin = Ui.dp(28);
        root.addView(hud, hl);
    }

    private void applyIntent(Intent intent, boolean fresh) {
        if (intent == null) return;
        String over = intent.getStringExtra("over");
        if (over != null && !over.isEmpty()) overPkg = over;
        if (quietScreen) {
            if (intent.getBooleanExtra("quiet", false)) {
                wakeAndFinish();
                return;
            }
            quietScreen = false;
            NightGlass.setSuppressed(this, false);
            try {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                getWindow().setAttributes(lp);
            } catch (RuntimeException ignored) {
            }
            quietVeil.animate().cancel();
            quietVeil.setAlpha(0f);
            quietVeil.setVisibility(View.GONE);
        }
        if (intent.getBooleanExtra("quiet", false)) {
            quietScreen();
            return;
        }
        if (!fresh && intent.getBooleanExtra("toggle", false) && !closing) {
            // Pressed again because nothing had come up yet (a small TV can take seconds over a video):
            // that asks for the panel, it doesn't close it.
            if (seenAt == 0 || intent.getLongExtra("pressed", Long.MAX_VALUE) < seenAt + SEEN_MS) return;
            if (intent.getBooleanExtra("inputs", false) && !cc.isInputsOpen()) {
                if (cc.hasInputs()) cc.showInputs();
                else cc.open(true);
                return;
            }
            dismiss(true);
            return;
        }
        closing = false;
        cc.top(Prefs.tvos(this));
        if (intent.getBooleanExtra("full", false) && !intent.getBooleanExtra("inputs", false)) cc.openFull();
        else cc.open(intent.getBooleanExtra("inputs", false));
        if (!fresh) QuickLayer.hide();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        overridePendingTransition(0, 0);
        Ui.light = Perf.light(this);
        Ui.syncPrefs(this);
        applyIntent(intent, false);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!clockRegistered) {
            IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
            f.addAction(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            registerReceiver(clockReceiver, f);
            clockRegistered = true;
        }
        // open() already set the clock and queued the playback deadline.
        if (seenAt > 0) cc.tick(Calendar.getInstance());
    }

    @Override
    protected void onResume() {
        super.onResume();
        awaitingPermission = false;
        showing = this;
        MediaWatch.onChange = mediaChanged;
        if (seenAt > 0) mediaChanged.run();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (MediaWatch.onChange == mediaChanged) MediaWatch.onChange = null;
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (clockRegistered) {
            try {
                unregisterReceiver(clockReceiver);
            } catch (RuntimeException ignored) {
            }
            clockRegistered = false;
        }
        // Covered by Home, Settings or an HDMI input: step out of the way so no hidden panel or quiet screen lingers.
        // Stay alive while an Android runtime permission dialog is shown on top of us.
        if (!isFinishing() && !isChangingConfigurations() && !awaitingPermission) {
            if (quietScreen) {
                wakeAndFinish();
            } else {
                finish();
                overridePendingTransition(0, 0);
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (quietScreen) NightGlass.setSuppressed(this, false);
        try {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (RuntimeException ignored) {
        }
        if (showing == this) showing = null;
        NightGlass.detachWindow(root);
        handler.removeCallbacksAndMessages(null);
        if (cc != null) cc.release();
        super.onDestroy();
    }

    void dismiss(boolean animate) {
        if (closing) return;
        closing = true;
        if (ask != null && ask.isOpen()) ask.cancel();
        if (!animate) {
            cc.close(false, null);
            finish();
            overridePendingTransition(0, 0);
            return;
        }
        cc.close(true, () -> {
            finish();
            overridePendingTransition(0, 0);
        });
    }

    @Override
    public void onBackPressed() {
        if (quietScreen) {
            wakeAndFinish();
        } else if (ask != null && ask.isOpen()) {
            closePin();
        } else if (!cc.back()) {
            dismiss(true);
        }
    }

    private void restorePinFocus() {
        if (cc != null) cc.panel.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        View back = pinFrom;
        pinFrom = null;
        if (back != null && back.isShown()) back.requestFocus();
    }

    private void closePin() {
        if (ask != null && ask.isOpen()) ask.cancel();
        else restorePinFocus();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (quietScreen) {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) wakeAndFinish();
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            boolean handled = super.dispatchKeyEvent(e);
            if (e.getAction() == KeyEvent.ACTION_UP && cc != null && !quietScreen) cc.syncVolume();
            return handled;
        }
        if (quietScreen) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && isMediaKey(code)) {
                dispatchQuietMedia(code);
            } else if (e.getAction() == KeyEvent.ACTION_DOWN) {
                wakeAndFinish();
            }
            return true;
        }
        if (closing) return true;
        if (ask != null && ask.isOpen()) {
            if (Pad.isBack(code)) {
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) closePin();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (Pad.isBack(code)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                if (!cc.back()) dismiss(true);
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            boolean first = e.getRepeatCount() == 0;
            if (first && (code == KeyEvent.KEYCODE_TV_INPUT || e.getScanCode() == 0xc006b)) {
                if (cc.isInputsOpen()) dismiss(true);
                else if (cc.hasInputs()) cc.showInputs();
                else cc.open(true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_MENU && (!first || cc.expandQuickControls())) return true;
            if (first && (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS
                    || code == KeyEvent.KEYCODE_INFO || code == KeyEvent.KEYCODE_NOTIFICATION)) {
                dismiss(true);
                return true;
            }
            View before = getCurrentFocus();
            if (cc.handleKey(code, before, !first)) {
                if (getCurrentFocus() != before) navTick(code);
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private void navTick(int code) {
        if (!Pad.isArrow(code)) return;
        int way = code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : code == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                : code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
        try {
            getWindow().getDecorView().playSoundEffect(SoundEffectConstants.getContantForFocusDirection(way));
        } catch (RuntimeException ignored) {
        }
    }

    private static boolean isMediaKey(int code) {
        return code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY
                || code == KeyEvent.KEYCODE_MEDIA_PAUSE || code == KeyEvent.KEYCODE_MEDIA_NEXT
                || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || code == KeyEvent.KEYCODE_MEDIA_REWIND;
    }

    private void dispatchQuietMedia(int code) {
        MediaWatch.Playing p = MediaWatch.now(this);
        if (p != null && p.controller != null) {
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                if (p.playing) p.controller.getTransportControls().pause();
                else p.controller.getTransportControls().play();
            } else if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                p.controller.getTransportControls().skipToNext();
            } else {
                p.controller.getTransportControls().skipToPrevious();
            }
        } else {
            MediaWatch.dispatchKey(this, code);
        }
    }

    // ---- ControlCenter.Host -------------------------------------------------------------------

    @Override
    public Backdrop backdrop() {
        return null;
    }

    @Override
    public void hud(int icon, String text) {
        showHud(icon, text, 2200);
    }

    private void showHud(int icon, String text, long ms) {
        if (hud == null) buildHud();
        handler.removeCallbacks(hideHud);
        hudIcon.setImageResource(icon);
        hudText.setText(text);
        hud.animate().cancel();
        hud.setVisibility(View.VISIBLE);
        hud.setAlpha(0f);
        hud.setTranslationY(-Ui.dp(10));
        hud.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(Ui.EASE_DECEL).withEndAction(null).start();
        handler.postDelayed(hideHud, ms);
    }

    @Override
    public void closeCc(boolean animate) {
        dismiss(animate);
    }

    @Override
    public void photoMode() {
        try {
            // the screensaver itself, as the same button starts on home (not home's Photo Mode)
            startActivity(HomeActivity.intentFor(this).putExtra("aura_saver", true).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
        dismiss(false);
    }

    @Override
    public void open(Intent intent, View from) {
        String action = intent.getAction();
        if (action != null && action.startsWith("android.settings.")) {
            HomeKeys.letTvHomePass();
            intent = HomeActivity.fireSettings(this, intent);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
            dismiss(false);
        } catch (RuntimeException e) {
            if (!(e instanceof ActivityNotFoundException) && !(e instanceof SecurityException)) {
                Trouble.caught("opening " + (action != null ? action : "from live panel"), e);
            }
            hud(R.drawable.ic_info, getString(R.string.couldnt_open_that));
        }
    }

    @Override
    public void guarded(Runnable then) {
        if (!Profiles.kids(this) || !Profiles.hasPin(this) || SystemClock.uptimeMillis() < unlockedUntil) {
            then.run();
            return;
        }
        if (ask == null) {
            ask = new Ask(this, null);
            ask.onCancel = this::restorePinFocus;
            root.addView(ask, root.indexOfChild(quietVeil), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        pinFrom = getCurrentFocus();
        cc.panel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        ask.showPin(getString(R.string.for_grown_ups), typed -> {
            cc.panel.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
            View back = pinFrom;
            pinFrom = null;
            if (!Profiles.pinOk(this, typed)) {
                hud(R.drawable.ic_info, getString(R.string.thats_not_the_pin));
                if (back != null && back.isShown()) back.requestFocus();
                return;
            }
            unlockedUntil = SystemClock.uptimeMillis() + 5 * 60_000L;
            then.run();
        });
    }

    @Override
    public void recents() {
        try {
            startActivity(HomeActivity.intentFor(this)
                    .putExtra("aura_switcher", overPkg != null ? overPkg : "")
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
        dismiss(false);
    }

    @Override
    public void nowPlaying() {
        try {
            startActivity(HomeActivity.intentFor(this)
                    .putExtra("aura_now_playing", "")
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
        dismiss(false);
    }

    @Override
    public void openCompanion() {
        try {
            startActivity(HomeActivity.intentFor(this)
                    .putExtra("aura_settings", "drop")
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
        dismiss(false);
    }

    @Override
    public void gameModeChanged(boolean on) {
        Ui.light = Perf.light(this);
    }

    /** While the screen is off: awake only while the sound plays, so the TV still sleeps after it. */
    private final Runnable quietHold = new Runnable() {
        @Override
        public void run() {
            if (!quietScreen || isDestroyed()) return;
            Power.holdWhilePlaying(LivePanel.this);
            handler.postDelayed(this, Power.QUIET_CHECK_MS);
        }
    };

    @Override
    public void quietScreen() {
        if (quietScreen) return;
        quietScreen = true;
        NightGlass.setSuppressed(this, true);
        cc.close(false, null);
        handler.removeCallbacks(quietHold);
        quietHold.run();
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = 0.01f;
            getWindow().setAttributes(lp);
        } catch (RuntimeException ignored) {
        }
        quietVeil.animate().cancel();
        quietVeil.setVisibility(View.VISIBLE);
        quietVeil.animate().alpha(1f).setDuration(320).setInterpolator(Ui.SOFT).start();
        showHud(R.drawable.ic_moon, getString(R.string.screen_off_press_any_button), 2200);
    }

    private void wakeAndFinish() {
        if (!quietScreen) return;
        quietScreen = false;
        NightGlass.setSuppressed(this, false);
        try {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            getWindow().setAttributes(lp);
        } catch (RuntimeException ignored) {
        }
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == WifiApproval.REQUEST && cc != null) cc.wifiResult(result, data);
    }

    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        awaitingPermission = false;
        if ((code == 7 || code == 8) && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && cc != null) {
            cc.refresh();
            if (code == 7) cc.wifiGranted();
            else cc.btGranted();
        }
    }
}

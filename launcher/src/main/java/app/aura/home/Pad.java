package app.aura.home;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Focusable glass control. On focus it lights up white and its content turns dark, tvOS-style. */
class Pad extends GlassFrame {
    interface FillListener {
        void onFill(float f);
    }

    static final int DARK = 0xFF15171B;

    Runnable onClick, onLongClick;
    FillListener fillListener;
    float focusScale = Ui.FOCUS_SCALE_CONTROL;
    /** A row in a list: focused, it grows by its width instead, ×1.08 up to 260 dp wide and ×1.04 wider. */
    boolean row;

    private final List<View> tinted = new ArrayList<>();
    private float[] tintAlpha = new float[4];
    private int[] lastColor = new int[4];
    private final Lift lift = new Lift(this, new Lift.Host() {
        @Override
        public float lifted() {
            if (!row) return focusScale;
            return getWidth() <= Ui.dp(260) ? Ui.FOCUS_SCALE_ROW : Ui.FOCUS_SCALE_WIDE_ROW;
        }

        @Override
        public void fill(float f) {
            highlight = f;
            // HIGH lifts a lit control off the glass; LOW casts no shadow at all
            setTranslationZ(Ui.calm() ? 0f : Ui.dpf(10) * f);
            apply();
        }
    });
    private boolean pressed, longFired, hovered;

    Pad(Context c, Backdrop b, float radiusDp, float darkness) {
        super(c, b, radiusDp, darkness);
        setFocusable(true);
        setClickable(true);
        // what a pad holds stays inside it, and it draws its own rounded shape: LOW spares the clip
        if (Ui.light) setClipToOutline(false);
    }

    /** Flat menu rows can show the entire focus change in the next frame on slower TVs. */
    void quickFocus() {
        lift.immediateOnLight = true;
    }

    <T extends View> T tint(T v, float alpha) {
        int i = tinted.size();
        tinted.add(v);
        if (i >= tintAlpha.length) {
            tintAlpha = Arrays.copyOf(tintAlpha, tintAlpha.length * 2);
            lastColor = Arrays.copyOf(lastColor, lastColor.length * 2);
        }
        tintAlpha[i] = alpha;
        lastColor[i] = 0;
        applyChild(i);
        return v;
    }

    int content(float alpha) {
        return Ui.mix(Ui.alpha(0xFFFFFFFF, alpha), Ui.alpha(DARK, Math.min(1f, alpha + 0.12f)), highlight);
    }

    private void applyChild(int i) {
        View v = tinted.get(i);
        int col = content(tintAlpha[i]);
        if (col == lastColor[i]) return;
        lastColor[i] = col;
        if (v instanceof TextView) ((TextView) v).setTextColor(col);
        else if (v instanceof ImageView) ((ImageView) v).setColorFilter(col);
        else v.invalidate();
    }

    private void apply() {
        for (int i = 0; i < tinted.size(); i++) applyChild(i);
        if (fillListener != null) fillListener.onFill(highlight);
        invalidate();
    }

    @Override
    protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        if (!gained) pressed = false;
        hovered = false;
        lift.focus(gained);
    }

    @Override
    protected void onDetachedFromWindow() {
        hovered = false;
        lift.stop();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean performClick() {
        super.performClick();
        if (onClick != null) {
            onClick.run();
            return true;
        }
        return false;
    }

    @Override
    public boolean performLongClick() {
        if (onLongClick != null) {
            onLongClick.run();
            return true;
        }
        return super.performLongClick();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return super.onTouchEvent(e);
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            setLongClickable(onLongClick != null);
            lift.press(true);
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            lift.press(false);
        }
        return super.onTouchEvent(e);
    }

    @Override
    public boolean onHoverEvent(MotionEvent e) {
        if (!isEnabled()) return super.onHoverEvent(e);
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_HOVER_ENTER) {
            if (!hovered) {
                hovered = true;
                if (!isFocused() && !lift.filling()) {
                    highlight = 0.22f;
                    apply();
                }
            }
        } else if (act == MotionEvent.ACTION_HOVER_EXIT) {
            if (hovered) {
                hovered = false;
                if (!isFocused() && !lift.filling()) {
                    highlight = 0f;
                    apply();
                }
            }
        }
        return super.onHoverEvent(e);
    }

    /** What TalkBack says for a pad no one described: its words, in order. */
    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (getContentDescription() == null) info.setContentDescription(spoken(this));
    }

    /** The words on show inside {@code v}, as one phrase; null when there are none. */
    static CharSequence spoken(View v) {
        StringBuilder b = new StringBuilder();
        words(v, b);
        return b.length() > 0 ? b.toString() : null;
    }

    private static void words(View v, StringBuilder b) {
        if (v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.toString().trim().length() > 0) b.append(b.length() > 0 ? ", " : "").append(t);
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) words(g.getChildAt(i), b);
        }
    }

    static boolean isConfirm(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A
                || code == KeyEvent.KEYCODE_SPACE;
    }

    static boolean isBack(int code) {
        return code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BUTTON_B;
    }

    static boolean isArrow(int code) {
        return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (isConfirm(code)) {
            if (e.getRepeatCount() == 0) {
                e.startTracking();
                pressed = true;
                // a hold whose long press moved the focus away (Standby's quiet screen) never had its release here
                longFired = false;
                lift.press(true);
            }
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if (isConfirm(code) && onLongClick != null) {
            longFired = true;
            lift.press(false);
            onLongClick.run();
            return true;
        }
        return super.onKeyLongPress(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (isConfirm(code)) {
            // a release whose press began elsewhere (the focus arrived mid-press) presses nothing
            boolean click = pressed && !longFired && !e.isCanceled();
            if (pressed && !longFired) lift.press(false);
            pressed = false;
            longFired = false;
            if (click && onClick != null) onClick.run();
            return true;
        }
        return super.onKeyUp(code, e);
    }

    /**
     * A control's focus and press. The fill comes in {@link Ui#CTRL_HILITE_IN} ms and goes in
     * {@link Ui#CTRL_HILITE_OUT}; the scale pops through {@link Ui#CTRL_POP_CURVE} to the focused
     * size on HIGH (×1.08 by way of ×1.12) and goes straight there in {@link Ui#CTRL_SCALE_IN} on
     * LOW, back in {@link Ui#CTRL_SCALE_OUT}; a press sinks to {@link Ui#PRESS_FACTOR} of the focused
     * size. Every move starts where the last one got to. Two animators made once; no frame allocates.
     */
    static final class Lift {
        interface Host {
            /** The scale while focused. */
            float lifted();

            void fill(float f);
        }

        private static final int REST = 0, FOCUSED = 1, PRESSED = 2;
        private final View view;
        private final Host host;
        private final ValueAnimator filler = ValueAnimator.ofFloat(0f, 1f), scaler = ValueAnimator.ofFloat(0f, 1f);
        private float lit, litFrom, litTo, scaleFrom;
        private int goal = REST;
        private boolean immediateOnLight;

        Lift(View view, Host host) {
            this.view = view;
            this.host = host;
            filler.addUpdateListener(a -> {
                lit = litFrom + (litTo - litFrom) * a.getAnimatedFraction();
                host.fill(lit);
            });
            scaler.addUpdateListener(a -> {
                float s = scaleFrom + (target() - scaleFrom) * a.getAnimatedFraction();
                view.setScaleX(s);
                view.setScaleY(s);
            });
        }

        void focus(boolean gained) {
            if (!gained) {
                fillTo(0f, Ui.light ? Ui.CTRL_SCALE_OUT : Ui.CTRL_HILITE_OUT, Ui.EASE_STANDARD);
                scaleTo(REST, Ui.CTRL_SCALE_OUT, Ui.EASE_STANDARD);
                return;
            }
            fillTo(1f, Ui.CTRL_HILITE_IN, Ui.EASE_DECEL);
            if (Ui.calm()) scaleTo(FOCUSED, Ui.CTRL_SCALE_IN, Ui.EASE_DECEL);
            else scaleTo(FOCUSED, Ui.CTRL_POP, Ui.CTRL_POP_CURVE);
        }

        boolean filling() {
            return filler.isStarted();
        }

        void press(boolean down) {
            int to = down ? PRESSED : view.isFocused() ? FOCUSED : REST;
            scaleTo(to, down ? Ui.PRESS_DOWN : Ui.PRESS_UP, Ui.EASE_DECEL);
        }

        /** Off the screen: each move ends where it was going, and nothing is left running. */
        void stop() {
            if (filler.isStarted()) filler.end();
            if (scaler.isStarted()) scaler.end();
        }

        private float target() {
            return goal == REST ? 1f : goal == FOCUSED ? host.lifted() : host.lifted() * Ui.PRESS_FACTOR;
        }

        private boolean immediate() {
            return Ui.reduceMotion || immediateOnLight && Ui.light;
        }

        private void fillTo(float to, long ms, TimeInterpolator curve) {
            filler.cancel();
            if (immediate()) {
                lit = to;
                host.fill(to);
                return;
            }
            if (Ui.light && Math.abs(lit - to) < 1e-4f) {
                if (lit != to) {
                    lit = to;
                    host.fill(lit);
                }
                return;
            }
            litFrom = lit;
            litTo = to;
            filler.setDuration(ms);
            filler.setInterpolator(curve);
            filler.start();
        }

        private void scaleTo(int to, long ms, TimeInterpolator curve) {
            scaler.cancel();
            goal = to;
            if (immediate()) {
                view.setScaleX(1f);
                view.setScaleY(1f);
                return;
            }
            float dst = target();
            if (Ui.light && Math.abs(view.getScaleX() - dst) < 1e-4f) {
                if (view.getScaleX() != dst) {
                    view.setScaleX(dst);
                    view.setScaleY(dst);
                }
                return;
            }
            scaleFrom = view.getScaleX();
            scaler.setDuration(ms);
            scaler.setInterpolator(curve);
            scaler.start();
        }
    }
}

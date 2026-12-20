package app.aura.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/** A glass dashboard card. Focused, it lifts a little and gains a bright rim; OK runs its action. */
final class Widget extends GlassFrame implements Lit {
    Runnable onClick, onLongClick;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusSheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Matrix shadowMatrix = new android.graphics.Matrix();
    private final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    private android.graphics.Bitmap shadow;
    private int lastRingKey;
    private float focus, focusFrom, focusTo;
    private boolean longFired;
    private int auroraColor;
    private Paint aurora;

    /** Opaque, local to this card. The background doesn't move with the photo. */
    void aurora(int color) {
        if (auroraColor == color) return;
        auroraColor = color;
        syncAurora(getWidth(), getHeight());
        invalidate();
    }

    boolean followsWallpaper() {
        return auroraColor == 0;
    }

    private void syncAurora(int w, int h) {
        if (auroraColor == 0 || w <= 0 || h <= 0) {
            aurora = null;
            return;
        }
        if (aurora == null) aurora = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        aurora.setShader(AuroraTiles.surface(w, h, auroraColor));
    }

    Widget(Context c, Backdrop b) {
        super(c, b, 26, 0.42f);
        frost = 0.11f;
        setFocusable(true);
        setClickable(true);
        setClipContent(false);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Ui.dpf(2f));
        anim.setInterpolator(Ui.DECEL);
        anim.addUpdateListener(a -> {
            focus = focusFrom + (focusTo - focusFrom) * a.getAnimatedFraction();
            invalidate();
        });
    }

    private boolean lit;

    @Override
    public void keepLit(boolean on) {
        if (lit == on) return;
        lit = on;
        if (!on && !isFocused() && focusTo == 1f) glow(false);
    }

    @Override
    public float corner() {
        return radius;
    }

    @Override
    public float litEdge() {
        return ring.getStrokeWidth() + Ui.dpf(1f);
    }

    private void syncRing(int h) {
        if (h <= 0) return;
        int top = Ui.ringTop(), bot = Ui.ringBottom();
        boolean hc = Ui.highContrast;
        int key = 17;
        key = 31 * key + h;
        key = 31 * key + top;
        key = 31 * key + bot;
        key = 31 * key + (hc ? 1 : 0);
        if (key == 0) key = 1;
        if (key == lastRingKey) return;
        lastRingKey = key;
        ring.setStrokeWidth(Ui.dpf(hc ? 3.0f : 2.0f));
        ring.setShader(new android.graphics.LinearGradient(0, 0, 0, h, top, bot,
                android.graphics.Shader.TileMode.CLAMP));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        syncAurora(w, h);
        syncRing(h);
        if (w > 0 && h > 0) {
            focusSheen.setShader(new android.graphics.LinearGradient(0, 0, w * 0.55f, h,
                    0x24FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
        }
        shadow = w > 0 && h > 0 ? Ui.shadow(w, h, radius) : null;
    }

    @Override
    protected void onDraw(Canvas c) {
        // raised, the card casts a soft shadow onto the photograph, as the app tiles do
        if (shadow != null && focus > 0f) {
            Ui.drawShadow(c, shadow, getWidth(), getHeight(), Ui.dpf(8) * focus, Math.round(100 * focus), shadowPaint, shadowMatrix);
        }
        if (Ui.light && getChildCount() == 1 && getChildAt(0) instanceof SmartStack
                && ((SmartStack) getChildAt(0)).coversOpaque()) {
            return;
        }
        if (aurora != null) c.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, aurora);
        else super.onDraw(c);
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (focus > 0f) {
            int w = getWidth(), h = getHeight();
            if (!Ui.light && w > 0 && h > 0) {
                if (focusSheen.getShader() == null) {
                    focusSheen.setShader(new android.graphics.LinearGradient(0, 0, w * 0.55f, h,
                            0x24FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
                }
                focusSheen.setAlpha(Math.round(255 * focus));
                c.drawRoundRect(0, 0, w, h, radius, radius, focusSheen);
            }
            syncRing(h);
            // settles outward into place as it lights
            float o = ring.getStrokeWidth() / 2f + Ui.dpf(1.0f) * (0.4f + 0.6f * focus);
            ring.setAlpha(Math.round(255 * focus));
            c.drawRoundRect(-o, -o, w + o, h + o, radius + o, radius + o, ring);
        }
    }

    @Override
    protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        if (!gained) removeCallbacks(hold);
        if (gained || !lit) glow(gained);
    }

    private void glow(boolean gained) {
        boolean low = Ui.light;
        anim.cancel();
        focusFrom = focus;
        focusTo = gained ? 1f : 0f;
        anim.setDuration(low ? (gained ? Ui.LOW_FOCUS_IN : Ui.APP_FOCUS_OUT) : (gained ? 300 : 200));
        anim.start();
        // LOW: no elevation (the baked shadow above is the only one) and no overshoot
        animate().scaleX(gained ? 1.035f : 1f).scaleY(gained ? 1.035f : 1f).translationZ(gained && !low ? Ui.dpf(14) : 0f)
                .setInterpolator(!gained ? Ui.DECEL : low || Ui.reduceMotion ? Ui.EASE_DECEL : Ui.SPRING)
                .setDuration(!gained ? (low ? Ui.APP_FOCUS_OUT : 240) : low ? Ui.LOW_FOCUS_IN : 460).setStartDelay(0)
                .setUpdateListener(null).start();
    }

    @Override
    protected void onDetachedFromWindow() {
        // the rim ends where it was going: stopped halfway, it would still glow when the card came back
        if (anim.isStarted()) anim.end();
        super.onDetachedFromWindow();
    }

    /** What TalkBack says for a card no one described: its words, in order. */
    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (getContentDescription() == null) info.setContentDescription(Pad.spoken(this));
    }

    /** Holding OK, timed from the press as on app tiles: IR remotes barely repeat. */
    private final Runnable hold = () -> {
        if (onLongClick == null || !isFocused()) return;
        longFired = true;
        press(false);
        onLongClick.run();
    };

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (Pad.isConfirm(code)) {
            if (e.getRepeatCount() == 0) {
                longFired = false;
                press(true);
                removeCallbacks(hold);
                if (onLongClick != null) postDelayed(hold, android.view.ViewConfiguration.getLongPressTimeout());
            } else if (!longFired && (e.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0) {
                removeCallbacks(hold);
                hold.run();
            }
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (Pad.isConfirm(code)) {
            removeCallbacks(hold);
            if (!longFired) press(false);
            if (!longFired && !e.isCanceled() && onClick != null) onClick.run();
            longFired = false;
            return true;
        }
        return super.onKeyUp(code, e);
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
    public boolean onTouchEvent(android.view.MotionEvent e) {
        if (!isEnabled()) return super.onTouchEvent(e);
        int act = e.getActionMasked();
        if (act == android.view.MotionEvent.ACTION_DOWN) {
            setLongClickable(onLongClick != null);
            press(true);
        } else if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
            press(false);
        }
        return super.onTouchEvent(e);
    }

    private void press(boolean down) {
        boolean low = Ui.light;
        float s = down ? 0.99f : (isFocused() ? 1.035f : 1f);
        float z = low ? 0f : down ? Ui.dpf(6) : (isFocused() ? Ui.dpf(14) : 0f);
        animate().scaleX(s).scaleY(s).translationZ(z)
                .setDuration(down ? 90 : 300).setStartDelay(0)
                .setInterpolator(down || low ? Ui.DECEL : Ui.reduceMotion ? Ui.EASE_DECEL : Ui.SPRING).setUpdateListener(null).start();
    }
}

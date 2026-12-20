package app.aura.home;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

/**
 * Frosted glass: the live wallpaper blurred and saturated behind it, tinted with the photo's colour,
 * lit along the top edge. Blur and every tint layer go down in one rounded draw (the tints live in
 * the paint's colour filter), so a pane costs a single pass over its pixels.
 */
class GlassFrame extends FrameLayout {
    final Backdrop backdrop;
    final float radius;
    float darkness;
    /** White frosting laid over the blur, for clear light glass rather than smoked glass. */
    float frost;
    /** How much of the photograph's colour comes through: panes are neutral, full-screen veils keep its mood. */
    float saturation;
    int plainColor = 0x1AFFFFFF;
    /** Draws no glass at all: what it holds stands straight on the photograph. */
    boolean bare;
    boolean edgeLight = true;
    /** How bright the hairline is: 1 for a pane, less for a tile that sits among others. */
    float edgeStrength = 1f;
    /** HIGH: a soft light across the top of plain glass, as if lit from above. Never on LOW. */
    boolean sheen;
    float highlight;

    private final Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint depth = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    /** How far inside its place the pane is drawn: a row lit within the card it lies on. */
    private int inset;
    private final int[] loc = new int[2];
    private int tintKey, frostKey = -1;
    private int lastEdgeKey;
    private final float baseDarkness;
    private float baseFrost = -1f;
    private boolean lightSurface;

    GlassFrame(Context c, Backdrop backdrop, float radiusDp, float darkness) {
        super(c);
        this.backdrop = backdrop;
        this.radius = Ui.dpf(radiusDp);
        this.darkness = darkness;
        this.baseDarkness = darkness;
        saturation = radiusDp > 0 ? Ui.GLASS_SAT : 0.85f;
        setWillNotDraw(false);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, Ui.dpf(0.75f)));
        outerEdge.setStyle(Paint.Style.STROKE);
        outerEdge.setColor(0x38000000);
        outerEdge.setStrokeWidth(Ui.hair());
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(inset, inset, v.getWidth() - inset, v.getHeight() - inset, radius);
                // LOW: no pane casts a shadow, whatever lifts it (soft edges are filled every frame they draw)
                o.setAlpha(Ui.light ? 0f : 1f);
            }
        });
        setClipToOutline(radiusDp > 0);
    }

    /** Draws the pane {@code dp} inside its place; what it holds stays where it is. */
    void inset(float dp) {
        inset = Ui.dp(dp);
        setClipToOutline(false);
        box.set(inset, inset, getWidth() - inset, getHeight() - inset);
        invalidateOutline();
        invalidate();
    }

    /**
     * With false, children (a focused button that grows, its shadow) may spill past the rounded
     * edge instead of being sliced off at the corners. The glass itself is always drawn rounded.
     */
    void setClipContent(boolean clip) {
        setClipToOutline(clip);
        setClipChildren(clip);
    }

    /** Shifts home chrome smoothly between dark smoked glass and lighter frosted glass. */
    void setLightSurface(boolean light) {
        if (baseFrost < 0f) baseFrost = frost;
        if (lightSurface == light) return;
        lightSurface = light;
        if (light) {
            darkness = Math.min(baseDarkness, 0.24f);
            frost = Math.max(baseFrost, 0.22f);
        } else {
            darkness = baseDarkness;
            frost = baseFrost;
        }
        tintKey = 0;
        frostKey = -1;
        invalidate();
    }

    /**
     * Fading glass applies its alpha to each draw directly. Overlapping rendering would first paint
     * the pane into an offscreen layer every frame of the fade, which doubles its cost on this GPU.
     */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (backdrop != null) backdrop.addMirror(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (backdrop != null) backdrop.removeMirror(this);
        super.onDetachedFromWindow();
    }

    private int edgeKey(int w, int h) {
        int key = 17;
        key = 31 * key + w;
        key = 31 * key + h;
        key = 31 * key + (Ui.highContrast ? 1 : 0);
        key = 31 * key + (Ui.light ? 0 : Ui.ambientTint);
        return key == 0 ? 1 : key;
    }

    private void syncEdge(int w, int h) {
        if (w <= 0 || h <= 0) return;
        int key = edgeKey(w, h);
        if (key == lastEdgeKey) return;
        lastEdgeKey = key;
        edge.setStrokeWidth(Ui.highContrast ? Math.max(2f, Ui.dpf(1.5f)) : Math.max(1f, Ui.dpf(0.75f)));
        // a hairline all the way round, brightest where the light falls on the top edge
        edge.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                new int[]{Ui.edgeTop(), Ui.edgeMid(), Ui.edgeBot()}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        box.set(inset, inset, w - inset, h - inset);
        syncEdge(w, h);
        if (Ui.light) {
            shine.setShader(null);
            depth.setShader(null);
        } else {
            if (sheen && h > 0) shine.setShader(new LinearGradient(0, 0, 0, h * 0.5f, 0x1CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            if (radius > 0f && h > 0) {
                depth.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0x1CFFFFFF, 0x06FFFFFF, 0x00000000, 0x22000000},
                        new float[]{0f, 0.24f, 0.65f, 1f}, Shader.TileMode.CLAMP));
            }
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        if (bare) return;
        int frostC = Ui.withAlpha(Ui.IVORY, Math.round(255 * frost));
        int hi = Ui.withAlpha(0xFFFFFFFF, Math.round(245 * highlight));
        if (backdrop == null) {
            int col = Ui.over(Ui.over(plainColor, frostC), hi);
            // a clear pane at rest (a Settings row on its card) draws nothing of its own
            if ((col >>> 24) != 0) {
                fill.setColor(col);
                c.drawRoundRect(box, radius, radius, fill);
            }
            if (sheen && !Ui.light && highlight < 1f && getHeight() > 0) {
                if (shine.getShader() == null) {
                    shine.setShader(new LinearGradient(0, 0, 0, getHeight() * 0.5f, 0x1CFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                }
                shine.setAlpha(Math.round(255 * (1f - highlight)));
                c.drawRoundRect(box, radius, radius, shine);
            }
            return;
        }
        int tint = Ui.glassSmoke(darkness);
        if (!backdrop.hasImage()) {
            fill.setColor(Ui.over(Ui.over(tint, frostC), hi));
            c.drawRoundRect(box, radius, radius, fill);
            return;
        }
        if (tint != tintKey || frostC != frostKey) {
            tintKey = tint;
            frostKey = frostC;
            blurPaint.setColorFilter(Ui.glass(saturation, tint, frostC));
        }
        getLocationInWindow(loc);
        backdrop.drawBlurRound(c, box, radius, loc[0], loc[1], blurPaint);
        if (!Ui.light && radius > 0f && highlight < 1f && getHeight() > 0) {
            if (depth.getShader() == null) {
                depth.setShader(new LinearGradient(0, 0, 0, getHeight(),
                        new int[]{0x1CFFFFFF, 0x06FFFFFF, 0x00000000, 0x22000000},
                        new float[]{0f, 0.24f, 0.65f, 1f}, Shader.TileMode.CLAMP));
            }
            depth.setAlpha(Math.round(255 * (1f - highlight)));
            c.drawRoundRect(box, radius, radius, depth);
        }
        // the focus light as a pass of its own: folded into the filter, it made a new filter every frame of a focus change
        if (highlight > 0f) {
            fill.setColor(hi);
            c.drawRoundRect(box, radius, radius, fill);
        }
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (edgeLight && !bare) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            syncEdge(w, h);
            float i = edge.getStrokeWidth() / 2f;
            float r = radius;
            if (!Ui.light && radius > 0f) {
                float hair = Ui.hair();
                outerEdge.setStrokeWidth(hair);
                outerEdge.setAlpha(Math.round(0x38 * edgeStrength * (1f - highlight * 0.7f)));
                float o = hair / 2f;
                c.drawRoundRect(o, o, w - o, h - o, radius, radius, outerEdge);
                i += hair;
                r = Math.max(0f, radius - hair);
            }
            edge.setAlpha(Math.round(255 * edgeStrength * (1f - highlight * 0.7f)));
            c.drawRoundRect(i, i, w - i, h - i, r, r, edge);
        }
    }

    /**
     * A sheet on its way in holds the focus itself, unseen, until its content may take it
     * ({@link Ui#SHEET_CONTENT_AT}, LOW {@link Ui#LOW_SHEET_FOCUS_AT}): the focus never stays on what
     * fades out behind it, nor lands on content that isn't there yet. An arrow meanwhile hands the
     * focus on at once and moves on from there; OK hands it on at its release, so it presses nothing.
     * The sheet passes its own key and focus calls here, which reach it only while it holds the focus.
     */
    static final class Hold implements Runnable {
        private final ViewGroup sheet;
        private final Runnable first;
        private boolean on, ok;

        Hold(ViewGroup sheet, Runnable first) {
            this.sheet = sheet;
            this.first = first;
        }

        void start() {
            sheet.removeCallbacks(this);
            on = true;
            ok = false;
            sheet.setFocusable(true);
            sheet.requestFocus();
            sheet.postDelayed(this, Ui.light ? Ui.LOW_SHEET_FOCUS_AT : Ui.SHEET_CONTENT_AT);
        }

        @Override
        public void run() {
            if (!ok) release();
        }

        /** The content takes the focus now. */
        void release() {
            if (!on) return;
            stop();
            first.run();
        }

        /**
         * Nothing more to hand on: closing, or the sheet's own focus went. A sheet still holding the
         * focus stays focusable until it moves on (dropping it here would send it anywhere first).
         */
        void stop() {
            on = false;
            ok = false;
            sheet.removeCallbacks(this);
            if (!sheet.isFocused()) sheet.setFocusable(false);
        }

        boolean down(int code) {
            if (!on) return false;
            if (Pad.isConfirm(code)) {
                ok = true;
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) release();
            return false;
        }

        boolean up(int code) {
            if (!ok || !Pad.isConfirm(code)) return false;
            release();
            return true;
        }
    }

    /**
     * A pane's way in and out as one number, 0 (gone) to 1 (in place), which the pane turns into its
     * alpha, scale and offset. HIGH comes in on the snappy spring, LOW in the time given; a way out
     * takes {@link Ui#CLOSE} ms. The view given keeps a hardware layer, HIGH only, while it moves, so
     * its text isn't drawn again at each scale. Each move starts where the last one got to.
     */
    static final class Way {
        private final View layered;
        private final Spring.Sink sink;
        private final Spring.Mover spring;
        private final ValueAnimator timed = ValueAnimator.ofFloat(0f, 1f);
        private final Runnable arrive = this::arrived;
        private float at, from, to;
        private boolean halting;
        private Runnable end;
        private android.view.ViewTreeObserver.OnPreDrawListener pendingLayer;

        Way(View layered, Spring.Sink sink) {
            this.layered = layered;
            this.sink = sink;
            spring = new Spring.Mover(Spring.snappy(), 1f / 256, 0f, this::set);
            timed.addUpdateListener(a -> set(from + (to - from) * a.getAnimatedFraction()));
            timed.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator a) {
                    if (!halting) arrived();
                }
            });
        }

        /** In from where it is: on the spring on HIGH, in {@code lowMs} ms on LOW; {@code settled} runs once it's there. */
        void in(long lowMs, Runnable settled) {
            halt();
            end = settled;
            layer(true);
            if (Ui.calm()) {
                run(1f, lowMs, Ui.EASE_DECEL);
                return;
            }
            spring.jump(at);
            spring.to(1f);
            if (spring.moving()) spring.then(arrive);
            else arrived();
        }

        /** Out from where it is, in {@link Ui#CLOSE} ms; {@code gone} runs once it's there. */
        void out(Runnable gone) {
            out(gone, Ui.CLOSE, Ui.EASE_STANDARD);
        }

        /** Out from where it is, in {@code ms} on {@code curve}; {@code gone} runs once it's there. */
        void out(Runnable gone, long ms, TimeInterpolator curve) {
            halt();
            end = gone;
            layer(true);
            run(0f, ms, curve);
        }

        /** There at once, nothing moving and nothing left to run. */
        void jump(float v) {
            halt();
            layer(false);
            set(v);
        }

        private void run(float target, long ms, TimeInterpolator curve) {
            from = at;
            to = target;
            timed.setDuration(ms);
            timed.setInterpolator(curve);
            timed.start();
        }

        private void halt() {
            end = null;
            clearPendingLayer();
            halting = true;
            timed.cancel();
            halting = false;
            spring.stop();
        }

        private void clearPendingLayer() {
            if (pendingLayer != null && layered != null) {
                android.view.ViewTreeObserver vto = layered.getViewTreeObserver();
                if (vto.isAlive()) vto.removeOnPreDrawListener(pendingLayer);
            }
            pendingLayer = null;
        }

        private void arrived() {
            layer(false);
            Runnable r = end;
            end = null;
            if (r != null) r.run();
        }

        private void set(float v) {
            at = v;
            sink.at(v);
        }

        private void layer(boolean on) {
            if (layered == null) return;
            clearPendingLayer();
            if (on && !Ui.light && (layered.getWidth() <= 0 || layered.getHeight() <= 0)) {
                android.view.ViewTreeObserver vto = layered.getViewTreeObserver();
                if (vto.isAlive()) {
                    pendingLayer = new android.view.ViewTreeObserver.OnPreDrawListener() {
                        @Override
                        public boolean onPreDraw() {
                            clearPendingLayer();
                            if ((spring.moving() || timed.isRunning()) && Ui.canLayer(layered)
                                    && layered.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                                layered.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                            }
                            return true;
                        }
                    };
                    vto.addOnPreDrawListener(pendingLayer);
                }
                return;
            }
            int type = on && Ui.canLayer(layered) ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
            if (layered.getLayerType() != type) layered.setLayerType(type, null);
        }
    }
}

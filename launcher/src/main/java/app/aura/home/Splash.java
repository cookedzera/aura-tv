package app.aura.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Boot screen, as a maker's mark should be: Aura's sunrise mark over its name on true black, the two
 * coming up together, one slow sweep of light crossing the name, and beneath them a fine bar that
 * fills as home really loads, easing between its milestones. Nothing else: no words about loading,
 * no glow. Once home is ready the maker's credit shows for a moment and the screen dissolves into
 * the photograph. The mark is a vector and the rest is drawn, so a 4K panel shows it as sharp as a
 * 720p one; with Reduce motion there's no sweep, and frames are drawn only when something changes.
 */
final class Splash extends View {
    private static final String WORD = "Aura", CREDIT = "cookedzera";
    /** How long the credit holds once loading has landed, before the dissolve. */
    private static final long CREDIT_MS = 600;
    /** The name and mark come up over this long; the light crosses the name once, after it. */
    private static final long IN_MS = 900, SWEEP_AT = 700, SWEEP_MS = 1500;

    private final Paint word = new Paint(Paint.ANTI_ALIAS_FLAG), shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint credit = new Paint(Paint.ANTI_ALIAS_FLAG), track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bar = new RectF();
    private final Drawable mark;
    private final ValueAnimator loop;
    private final boolean still;
    private float cx, markY, wordY, barY, markS, barW, barH, wordW;
    private float target = 0.04f, shown, creditAlpha, in, sweep = -1f;
    private float drawnShown = -1f, drawnCredit = -1f, drawnIn = -1f, drawnSweep = -2f;
    private long last, landedAt, bornAt;
    private boolean finishing, exiting;
    private Runnable onExit, onGone;

    Splash(Context c) {
        super(c);
        still = Ui.reduceMotion;
        mark = c.getDrawable(R.drawable.ic_aura_fg).mutate();
        word.setTypeface(Ui.heavy);
        word.setTextSize(30 * Ui.scaled);
        word.setLetterSpacing(-0.02f);
        word.setTextAlign(Paint.Align.CENTER);
        word.setColor(0xFFE8E8EA);
        shine.setTypeface(Ui.heavy);
        shine.setTextSize(word.getTextSize());
        shine.setLetterSpacing(word.getLetterSpacing());
        shine.setTextAlign(Paint.Align.CENTER);
        credit.setTypeface(Ui.semibold);
        credit.setTextSize(8f * Ui.scaled);
        credit.setLetterSpacing(0.24f);
        credit.setTextAlign(Paint.Align.CENTER);
        credit.setColor(0xFFFFFFFF);
        track.setColor(0xFFFFFFFF);
        fill.setColor(0xFFFFFFFF);
        loop = ValueAnimator.ofFloat(0f, 1f);
        loop.setDuration(1000);
        loop.setRepeatCount(ValueAnimator.INFINITE);
        loop.setInterpolator(new LinearInterpolator());
        loop.addUpdateListener(a -> {
            step();
            if (shown != drawnShown || creditAlpha != drawnCredit || in != drawnIn || sweep != drawnSweep) {
                drawnShown = shown;
                drawnCredit = creditAlpha;
                drawnIn = in;
                drawnSweep = sweep;
                invalidate();
            }
        });
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        loop.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        loop.cancel();
        animate().cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w <= 0 || h <= 0) return;
        cx = w / 2f;
        // the lockup a touch above the middle, where the eye rests: the mark, the name, the bar
        // markY is the mark's horizon; its arc and sun rise above it, the name sits clear below
        markS = Ui.dpf(210);
        markY = h * 0.45f;
        wordY = markY + Ui.dpf(20) + word.getTextSize() * 0.74f;
        barW = Ui.dpf(112);
        barH = Math.max(2f, Ui.dpf(2.5f));
        barY = wordY + Ui.dpf(30);
        wordW = word.measureText(WORD);
    }

    /** Fill the bar to at least {@code p}; the status words are kept for the caller but not shown. */
    void setProgress(float p, String s) {
        target = Math.max(target, Math.min(1f, p));
    }

    /**
     * Back after Android closed Aura to make room (long after the TV started): no credit and a short
     * dissolve, the moment home is ready. The full screen is for a TV that has just been switched on.
     */
    boolean quick;

    /** Dissolving into home: home is on show beneath it, and the remote may move about it already. */
    boolean exiting() {
        return exiting;
    }

    /** Carry the bar home; once it lands and the credit has shown, {@code exit} runs as the dissolve begins, {@code gone} when it ends. */
    void finish(String s, Runnable exit, Runnable gone) {
        setProgress(1f, null);
        onExit = exit;
        onGone = gone;
        finishing = true;
    }

    private void step() {
        long now = SystemClock.uptimeMillis();
        if (bornAt == 0) bornAt = now;
        float dt = last == 0 ? 0.016f : Math.min(0.05f, (now - last) / 1000f);
        last = now;
        long age = now - bornAt;
        in = quick ? 1f : Math.min(1f, age / (float) IN_MS);
        if (!still && !quick) {
            float s = (age - SWEEP_AT) / (float) SWEEP_MS;
            sweep = s < 0f || s > 1f ? -1f : s;
        }
        // ease toward the target, with a slow creep so the bar never looks stalled
        float gap = target - shown;
        // once home is ready the bar hurries home: the wait was the TV's, not the animation's
        shown += Math.max(gap * Math.min(1f, dt * (finishing ? (quick ? 16f : 9f) : 4f)), Math.min(gap, dt * 0.05f));
        if (finishing && landedAt == 0 && shown > 0.996f) landedAt = now;
        if (landedAt > 0) {
            creditAlpha = quick ? 0f : Math.min(1f, (now - landedAt) / 250f);
            if (!exiting && now - landedAt >= (quick ? 0 : CREDIT_MS)) {
                exiting = true;
                dissolve();
            }
        }
    }

    private void dissolve() {
        if (onExit != null) onExit.run();
        long fade = quick ? 400 : 650;
        animate().alpha(0f).scaleX(1.02f).scaleY(1.02f).setStartDelay(0).setDuration(fade).setInterpolator(Ui.SOFT)
                .withEndAction(() -> {
                    loop.cancel();
                    if (onGone != null) onGone.run();
                }).start();
    }

    /**
     * Fading out, each layer here is faded on its own rather than through a full-screen buffer:
     * they barely overlap, and the buffer (a whole frame redrawn each frame) went just as home's
     * rows were being laid out.
     */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        c.drawColor(0xFF000000);
        float e = Ui.SOFT.getInterpolation(in);
        float rise = Ui.dpf(8) * (1f - e);

        // the sunrise mark: the icon's own vector, its drawn part (the arc, the sun, the horizon)
        // centred over the name
        int s = Math.round(markS);
        // in the icon's 108-unit square the horizon runs at 64, centred at 54
        int left = Math.round(cx - s * 0.5f), top = Math.round(markY - s * (64f / 108f) + rise);
        mark.setBounds(left, top, left + s, top + s);
        mark.setAlpha(Math.round(255 * e));
        mark.draw(c);

        float wy = wordY + rise;
        word.setAlpha(Math.round(255 * e));
        c.drawText(WORD, cx, wy, word);
        if (sweep >= 0f) {
            // one band of the sun's own warm light crossing the name, left to right, soft at both edges
            float band = wordW * 0.5f, x = cx - wordW / 2f - band + (wordW + band * 2f) * Ui.SOFT.getInterpolation(sweep);
            shine.setShader(new LinearGradient(x - band / 2f, 0, x + band / 2f, 0,
                    new int[]{0x00FFD9A8, 0xFFFFD9A8, 0x00FFD9A8}, null, Shader.TileMode.CLAMP));
            c.drawText(WORD, cx, wy, shine);
        }

        // the bar: a hairline track and its white fill, round at the ends
        bar.set(cx - barW / 2f, barY, cx + barW / 2f, barY + barH);
        track.setAlpha(Math.round(0x2E * e));
        c.drawRoundRect(bar, barH / 2f, barH / 2f, track);
        bar.right = bar.left + Math.max(barH, barW * shown);
        fill.setAlpha(Math.round(0xF0 * e));
        c.drawRoundRect(bar, barH / 2f, barH / 2f, fill);

        if (creditAlpha > 0f) {
            credit.setAlpha(Math.round(120 * creditAlpha));
            c.drawText(CREDIT, cx, h - Ui.dpf(38), credit);
        }
    }
}

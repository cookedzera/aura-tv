package app.aura.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** The day as an arc: sunrise at the left foot, sunset at the right, and the sun where it is right now. */
final class SkyArc extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), lit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sun = new Paint(Paint.ANTI_ALIAS_FLAG), sunCorona = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint horizon = new Paint(Paint.ANTI_ALIAS_FLAG), pip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint moon = new Paint(Paint.ANTI_ALIAS_FLAG), moonHalo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arc = new Path(), done = new Path(), crescent = new Path();
    private final PathMeasure measure = new PathMeasure();
    private final Matrix m = new Matrix();
    private final float[] pos = new float[2];
    private android.graphics.Bitmap cached;
    private float padX, baseY, moonCx, moonCy, moonR;
    private float progress = -1f, cachedProgress = -2f;
    private boolean hasDone;

    SkyArc(Context c) {
        super(c);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(Ui.dpf(1.4f));
        track.setColor(0x47FFFFFF);
        track.setPathEffect(new DashPathEffect(new float[]{Ui.dpf(2.5f), Ui.dpf(4f)}, 0));
        lit.setStyle(Paint.Style.STROKE);
        lit.setStrokeWidth(Ui.dpf(2.2f));
        lit.setStrokeCap(Paint.Cap.ROUND);
        sun.setColor(0xFFFFFBF2);
        sunCorona.setShader(new RadialGradient(0, 0, 1f,
                new int[]{0x99FFD599, 0x33FFA64D, 0x00FFA64D},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        pip.setColor(0x59FFFFFF);
        moon.setColor(0xE6FFFFFF);
    }

    /** Places the sun between today's sunrise and sunset; outside daylight it shows a moon instead. */
    void set(long rise, long set, long now) {
        float next = set > rise && now >= rise && now <= set ? (now - rise) / (float) (set - rise) : -1f;
        if (Ui.light && ((next < 0f && progress < 0f)
                || (next >= 0f && progress >= 0f && Math.abs(next - progress) < 0.002f))) {
            return;
        }
        progress = next;
        rebuildDone();
        invalidate();
    }

    private void rebuildDone() {
        done.reset();
        hasDone = false;
        if (progress >= 0f && getWidth() > 0 && getHeight() > 0) {
            measure.setPath(arc, false);
            float len = measure.getLength() * progress;
            if (len > 0f) measure.getSegment(0, len, done, true);
            measure.getPosTan(len, pos, null);
            hasDone = true;
            float sr = Ui.dpf(13f);
            m.setScale(sr, sr);
            m.postTranslate(pos[0], pos[1]);
            Ui.place(sunCorona, m);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        cachedProgress = -2f;
        if (w <= 0 || h <= 0) return;
        padX = Ui.dpf(7);
        baseY = Math.max(Ui.dpf(12), h - Ui.dpf(3));
        float top = Math.min(Ui.dpf(6), h * 0.16f);
        arc.reset();
        arc.arcTo(new RectF(padX, top, w - padX, baseY + (baseY - top)), 180, 180, true);
        lit.setShader(new LinearGradient(padX, 0, w - padX, 0, 0xFFFFA65C, 0xFFFFF0C8, Shader.TileMode.CLAMP));
        horizon.setShader(new LinearGradient(0, 0, w, 0,
                new int[]{0x00FFFFFF, 0x38FFFFFF, 0x38FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.12f, 0.88f, 1f}, Shader.TileMode.CLAMP));
        moonR = Math.min(Ui.dpf(5.5f), Math.max(Ui.dpf(3.5f), (baseY - top) * 0.22f));
        moonCx = padX + moonR * 0.75f;
        moonCy = Math.max(top + moonR + Ui.dpf(1), baseY - moonR * 1.8f);
        Path a = new Path(), b = new Path();
        a.addCircle(moonCx, moonCy, moonR, Path.Direction.CW);
        b.addCircle(moonCx + moonR * 0.55f, moonCy - moonR * 0.35f, moonR * 0.9f, Path.Direction.CW);
        crescent.reset();
        crescent.op(a, b, Path.Op.DIFFERENCE);
        moonHalo.setShader(new RadialGradient(moonCx, moonCy, moonR * 2.4f,
                new int[]{0x59B7C6FF, 0x1AB7C6FF, 0x00B7C6FF},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        rebuildDone();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (Ui.light && w > 0 && h > 0) {
            if (cached == null || cached.getWidth() != w || cached.getHeight() != h || cachedProgress != progress) {
                // the same picture redrawn while its size holds (Android uploads it again once it changes)
                if (cached == null || cached.getWidth() != w || cached.getHeight() != h) {
                    cached = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
                } else {
                    cached.eraseColor(0);
                }
                drawArc(new Canvas(cached), w, h);
                cachedProgress = progress;
            }
            c.drawBitmap(cached, 0f, 0f, null);
            return;
        }
        cached = null;
        drawArc(c, w, h);
    }

    private void drawArc(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return;
        c.drawRect(0, baseY, w, baseY + Ui.hair(), horizon);
        float pr = Ui.dpf(1.5f);
        c.drawCircle(padX, baseY, pr, pip);
        c.drawCircle(w - padX, baseY, pr, pip);
        track.setColor(progress >= 0f ? 0x47FFFFFF : 0x29FFFFFF);
        c.drawPath(arc, track);
        if (progress >= 0f && hasDone) {
            c.drawPath(done, lit);
            c.drawCircle(pos[0], pos[1], Ui.dpf(13f), sunCorona);
            c.drawCircle(pos[0], pos[1], Ui.dpf(4.6f), sun);
        } else {
            c.drawCircle(moonCx, moonCy, moonR * 2.4f, moonHalo);
            c.drawPath(crescent, moon);
        }
    }
}

package app.aura.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.View;

import java.util.Random;

/**
 * The editorial shade: a left-hand gradient for the headline, a floor for the app row, a soft top
 * edge and a whisper of film grain. Gradients deepen over bright photographs and relax over dark ones.
 * In Light mode the photograph beneath draws it instead (see {@link Backdrop#setShade}).
 */
final class Scrim extends View {
    private static final int BW = 160, BH = 90;

    private final Paint side = new Paint(), floor = new Paint(), top = new Paint(), vignette = new Paint(), grain = new Paint();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Bitmap baked = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
    private final Canvas bakedCanvas = new Canvas(baked);
    /** The grain's tile, shared across scrims and lazily built once: thread-safe for background bakes. */
    private static volatile Bitmap sharedNoise;
    private final Rect dst = new Rect();
    private final boolean cover;
    private float lumaTop = 0.5f, lumaBottom = 0.5f;
    private int lastSa = -1, lastFa = -1, lastTa = -1;
    private ValueAnimator anim;
    /** The photograph beneath draws this shade itself: nothing to draw here. */
    private boolean below;
    /** tvOS Ultra 4K / Live Aerials cinema scrim (clear upper 62%, refined bottom dock fade, no grain). */
    private volatile boolean cinemaMode;
    /** OLED Pure Black mode: zero grain and zero grey overlays so OLED pixels stay truly #000000. */
    private volatile boolean pureBlack;

    private static Bitmap noise() {
        Bitmap b = sharedNoise;
        if (b != null) return b;
        synchronized (Scrim.class) {
            b = sharedNoise;
            if (b != null) return b;
            Random r = new Random(7);
            int[] px = new int[64 * 64];
            for (int i = 0; i < px.length; i++) {
                int v = r.nextInt(256);
                px[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
            }
            b = Bitmap.createBitmap(px, 64, 64, Bitmap.Config.ARGB_8888);
            sharedNoise = b;
            return b;
        }
    }

    /** @param cover screensaver layout (headline bottom-left) instead of the home layout */
    Scrim(Context c, boolean cover) {
        super(c);
        this.cover = cover;
        // dither the gradients as they are rasterised into the 160x90 bitmap where banding forms
        side.setDither(true);
        floor.setDither(true);
        top.setDither(true);
        vignette.setDither(true);
        paint.setDither(true);
        grain.setAlpha(13);
        gradients(side, floor, top, vignette, cover, false);
        rebuild();
    }

    void setCinemaMode(boolean on) {
        if (cinemaMode == on) return;
        cinemaMode = on;
        gradients(side, floor, top, vignette, cover, cinemaMode);
        lastSa = lastFa = lastTa = -1;
        if (below) {
            dirty = true;
        } else {
            rebuild();
        }
        invalidate();
    }

    void setPureBlack(boolean on) {
        if (pureBlack == on) return;
        pureBlack = on;
        lastSa = lastFa = lastTa = -1;
        if (below) {
            dirty = true;
        } else {
            rebuild();
        }
        invalidate();
    }

    int modeKey() {
        return (pureBlack ? 2 : 0) | (cinemaMode ? 1 : 0);
    }

    /** The gradients, laid out on the {@link #BW}x{@link #BH} grid. */
    private static void gradients(Paint side, Paint floor, Paint top, Paint vignette, boolean cover, boolean cinema) {
        if (cinema) {
            side.setShader(null);
            vignette.setShader(null);
            // Bottom 38% refined cinema dock floor: upper 62% of the 4K photo stays completely untouched
            floor.setShader(new LinearGradient(0, BH * 0.62f, 0, BH,
                    new int[]{0x00000000, 0x45000000, 0xB8000000}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            // Whisper-light top edge (top 12%, max 0x33000000) for status pill legibility
            top.setShader(new LinearGradient(0, 0, 0, BH * 0.12f,
                    0x33000000, 0x00000000, Shader.TileMode.CLAMP));
            return;
        }
        side.setShader(new LinearGradient(0, 0, BW * 0.66f, 0,
                new int[]{0xB3000000, 0x52000000, 0x00000000}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        floor.setShader(new LinearGradient(0, BH * (cover ? 0.35f : 0.48f), 0, BH,
                new int[]{0x00000000, 0x80000000, 0xD1000000}, new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        top.setShader(new LinearGradient(0, 0, 0, BH * 0.26f, 0x70000000, 0x00000000, Shader.TileMode.CLAMP));
        vignette.setShader(new RadialGradient(BW / 2f, BH / 2f, BW * 0.8f,
                new int[]{0x00000000, 0x00000000, 0x4D000000}, new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
    }

    /** How deep the side, floor and top gradients go over a photograph this bright. */
    private int sideAlpha(float t) {
        return Math.round(255 * (cover ? 0.55f : 0.7f + 0.3f * t));
    }

    private static int floorAlpha(float b) {
        return Math.round(255 * (0.72f + 0.28f * b));
    }

    private static int topAlpha(float t) {
        return Math.round(255 * (0.6f + 0.4f * t));
    }

    /**
     * A little past the edges (the gradients clamp): baked into a photograph, the edge pixels' neighbours
     * are shaded too. Each only as far as it shades anything: at full size on a slow chip, the clear
     * parts of four gradients were most of their cost.
     */
    private static void layers(Canvas c, Paint side, Paint floor, Paint top, Paint vignette, boolean cover, boolean cinema) {
        if (!cinema) {
            // clear within 0.48 of the width from the middle: only the two ends are ever darker
            float clear = (float) Math.sqrt(BW * 0.48f * BW * 0.48f - (BH / 2f + 1) * (BH / 2f + 1)) - 1;
            c.drawRect(-1, -1, BW / 2f - clear, BH + 1, vignette);
            c.drawRect(BW / 2f + clear, -1, BW + 1, BH + 1, vignette);
            c.drawRect(-1, -1, BW * 0.66f + 1, BH + 1, side);
        }
        c.drawRect(-1, BH * (cinema ? 0.62f : cover ? 0.35f : 0.48f) - 1, BW + 1, BH + 1, floor);
        c.drawRect(-1, -1, BW + 1, BH * (cinema ? 0.12f : 0.26f) + 1, top);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        dst.set(0, 0, w, h);
    }

    private boolean rebuild() {
        if (pureBlack) {
            if (lastSa == -2) return false;
            lastSa = lastFa = lastTa = -2;
            baked.eraseColor(0);
            return true;
        }
        boolean cinema = cinemaMode;
        int sa = cinema ? 0 : sideAlpha(lumaTop), fa = floorAlpha(lumaBottom), ta = topAlpha(lumaTop);
        if (sa == lastSa && fa == lastFa && ta == lastTa) return false;
        lastSa = sa;
        lastFa = fa;
        lastTa = ta;
        if (!cinema) side.setAlpha(sa);
        floor.setAlpha(fa);
        top.setAlpha(ta);
        baked.eraseColor(0);
        layers(bakedCanvas, side, floor, top, vignette, cover, cinema);
        return true;
    }

    /**
     * The shade for a photograph of these lumas, and its grain, drawn once into {@code c} as they lie
     * over a {@code w}x{@code h} screen: the same gradients, worked out at full size rather than
     * stretched from the small copy. Safe on any thread: nothing here is changed.
     */
    void bake(Canvas c, int w, int h, float lumaTop, float lumaBottom) {
        bake(c, w, h, lumaTop, lumaBottom, null);
    }

    void bake(Canvas c, int w, int h, float lumaTop, float lumaBottom, android.graphics.ColorFilter cf) {
        if (pureBlack) return;
        boolean cinema = cinemaMode;
        Paint s = new Paint(Paint.DITHER_FLAG), f = new Paint(Paint.DITHER_FLAG), t = new Paint(Paint.DITHER_FLAG),
                v = new Paint(Paint.DITHER_FLAG);
        gradients(s, f, t, v, cover, cinema);
        if (!cinema) s.setAlpha(sideAlpha(lumaTop));
        f.setAlpha(floorAlpha(lumaBottom));
        t.setAlpha(topAlpha(lumaTop));
        c.save();
        c.scale(w / (float) BW, h / (float) BH);
        layers(c, s, f, t, v, cover, cinema);
        c.restore();
        if (!cinema) {
            Paint g = new Paint();
            g.setShader(new BitmapShader(noise(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            g.setAlpha(13);
            if (cf != null) g.setColorFilter(cf);
            c.drawRect(-8, -8, w + 8, h + 8, g);
        }
    }

    private boolean dirty;

    /** True while the photograph beneath draws this shade itself (Light mode, see {@link Backdrop#setShade}). */
    void setBelow(boolean on) {
        if (below == on) return;
        below = on;
        if (!below && dirty) {
            dirty = false;
            rebuild();
        }
        invalidate();
    }

    /** The shade as it is now, drawn into {@code c}: the photograph's canvas, the same size as this view. */
    void drawOver(Canvas c) {
        if (pureBlack || dst.isEmpty()) return;
        if (dirty) {
            dirty = false;
            rebuild();
        }
        c.drawBitmap(baked, null, dst, paint);
        if (!cinemaMode) {
            if (grain.getShader() == null) {
                grain.setShader(new BitmapShader(noise(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            }
            c.drawRect(dst, grain);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        if (!below) drawOver(c);
    }

    private void step(float t, float b) {
        lumaTop = t;
        lumaBottom = b;
        if (below) {
            dirty = true;
            return;
        }
        if (rebuild()) invalidate();
    }

    void adapt(float t, float b, long ms) {
        if (anim != null) anim.cancel();
        final float t0 = lumaTop, b0 = lumaBottom;
        if (ms <= 0 || below) {
            step(t, b);
            return;
        }
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(ms);
        anim.addUpdateListener(a -> {
            float f = a.getAnimatedFraction();
            step(t0 + (t - t0) * f, b0 + (b - b0) * f);
        });
        anim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (anim != null) anim.cancel();
        super.onDetachedFromWindow();
    }
}

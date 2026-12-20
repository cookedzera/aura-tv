package app.aura.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.io.InputStream;

/**
 * Behind the welcome: the cabin by the lake, Aura's own wallpaper. The lights come up once, the
 * northern lights with them, and settle. The shade the words need is drawn into the photograph as
 * it's read, off the main thread, so at rest it costs a TV one picture and one small veil.
 */
final class WelcomeLake extends View {
    /** How much of the evening lies over the photograph: the greeting, the choices, the long setup pages. */
    static final int GREETING = 0, CHOICES = 1, SETUP = 2;
    /** The photograph, beside Aura's other wallpapers: the same one Home opens on. */
    static final String PHOTO = "wallpapers/lake.webp";
    private static final int HUSH = 0xFF020B17;
    private static final long WAKE = 4200, DARK = 1500;

    interface Ready {
        /** The photograph with its shade, and a soft copy for glass to show. */
        void lake(Bitmap photo, Bitmap soft);
    }

    private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint glow = new Paint();
    private final Matrix m = new Matrix();
    private final RectF all = new RectF();
    private final Ready ready;
    private final boolean small;
    private Bitmap photo, veil;
    private RadialGradient lights, windows;
    private ValueAnimator wake, mood;
    private float veiled, deep, at = 1f;
    private boolean gone;

    WelcomeLake(Context c, Ready ready) {
        super(c);
        this.ready = ready;
        small = DailyJob.small(c);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        Thread t = new Thread(this::read, "welcome-lake");
        t.setPriority(Thread.NORM_PRIORITY);
        t.start();
    }

    private void read() {
        Bitmap b = null, v = null, soft = null;
        try (InputStream in = getContext().getAssets().open(PHOTO)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inMutable = true;
            o.inPreferredConfig = small ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
            b = BitmapFactory.decodeStream(in, null, o);
            if (b == null) return;
            shade(b);
            v = veil();
            Bitmap look = Bitmap.createScaledBitmap(b, 240, 135, true).copy(Bitmap.Config.ARGB_8888, true);
            Paint q = new Paint(Paint.FILTER_BITMAP_FLAG);
            q.setAlpha(Math.round(255 * .78f));
            new Canvas(look).drawBitmap(v, null, new RectF(0, 0, 240, 135), q);
            soft = Backdrop.blur(look, 3);
        } catch (java.io.IOException | RuntimeException | OutOfMemoryError e) {
            Trouble.caught("welcome photo", e);
        }
        final Bitmap photo = b, veil = v, blurred = soft;
        post(() -> {
            if (gone || photo == null || veil == null) return;
            this.photo = photo;
            this.veil = veil;
            ready.lake(photo, blurred);
            wake();
        });
    }

    /** The lights as they settle, and the dark on the left that the words stand on. */
    private static void shade(Bitmap b) {
        Canvas c = new Canvas(b);
        float w = b.getWidth(), h = b.getHeight();
        Paint q = new Paint(Paint.DITHER_FLAG);
        q.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        oval(c, q, w * .68f, h * .12f, w * .32f, h * .20f, 0x0C46F8DF);
        oval(c, q, w * .80f, h * .56f, w * .10f, h * .18f, 0x20FFAE4B);
        oval(c, q, w * .79f, h * .83f, w * .08f, h * .22f, 0x15FFAB39);
        q.setXfermode(null);
        q.setShader(new LinearGradient(0, 0, w, 0, new int[]{0x97020D1A, 0x87031121, 0x1A021225, 0x00021225},
                new float[]{0, .32f, .55f, .72f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, q);
        q.setShader(new LinearGradient(0, h, 0, h * .68f, 0x50020917, 0x00020917, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, q);
    }

    private static void oval(Canvas c, Paint q, float x, float y, float rx, float ry, int color) {
        c.save();
        c.translate(x, y);
        c.scale(rx, ry);
        q.setShader(new RadialGradient(0, 0, 1, color, color & 0xFFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(-1, -1, 1, 1, q);
        c.restore();
    }

    /** Dusk from the left and from the water, for pages with more on them. Small: it has no detail to lose. */
    private static Bitmap veil() {
        int w = 160, h = 90;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint q = new Paint(Paint.DITHER_FLAG);
        q.setShader(new LinearGradient(0, 0, w, 0, new int[]{0x91031023, 0x69031222, 0x00031222}, new float[]{0, .38f, .72f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, q);
        q.setShader(new LinearGradient(0, h * .97f, 0, h * .36f, 0x9C031121, 0x00031121, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, q);
        return b;
    }

    private void wake() {
        if (Ui.calm()) {
            at = 1f;
            invalidate();
            return;
        }
        wake = ValueAnimator.ofFloat(0f, 1f);
        // a weak TV only has the dark lifted: no glow to mix over the whole screen
        wake.setDuration(small ? DARK : WAKE);
        wake.setInterpolator(new LinearInterpolator());
        wake.addUpdateListener(a -> {
            at = (float) a.getAnimatedValue();
            invalidate();
        });
        at = 0f;
        wake.start();
    }

    void mood(int to) {
        final float v0 = veiled, d0 = deep, v1 = to == GREETING ? 0f : .78f, d1 = to == SETUP ? .5f : 0f;
        if (mood != null) mood.cancel();
        if (v0 == v1 && d0 == d1) return;
        if (Ui.calm()) {
            veiled = v1;
            deep = d1;
            invalidate();
            return;
        }
        mood = ValueAnimator.ofFloat(0f, 1f);
        mood.setDuration(690);
        mood.setInterpolator(WelcomeHome.GLIDE);
        mood.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            veiled = v0 + (v1 - v0) * f;
            deep = d0 + (d1 - d0) * f;
            invalidate();
        });
        mood.start();
    }

    /** Up to {@code peak} by {@code top}, then down to nothing: what the lights give beyond where they settle. */
    private static float flare(float t, float top) {
        if (t <= 0f || t >= 1f) return 0f;
        return t < top ? Ui.SOFT.getInterpolation(t / top) : 1f - Ui.EMPHASIZED.getInterpolation((t - top) / (1f - top));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (photo == null || w == 0) {
            c.drawColor(HUSH);
            return;
        }
        float k = Math.max(w / photo.getWidth(), h / photo.getHeight());
        m.setScale(k, k);
        m.postTranslate((w - photo.getWidth() * k) / 2, (h - photo.getHeight() * k) / 2);
        p.setAlpha(255);
        c.drawBitmap(photo, m, p);
        if (at < 1f && !small) {
            float ms = at * WAKE;
            flare(c, w * .68f, h * .12f, w * .32f, h * .30f, flare(at, .28f), true);
            flare(c, w * .80f, h * .58f, w * .13f, h * .26f, flare(ms / 2500, .35f), false);
        }
        all.set(0, 0, w, h);
        if (veiled > 0f) {
            p.setAlpha(Math.round(255 * veiled));
            c.drawBitmap(veil, null, all, p);
        }
        if (deep > 0f) c.drawColor(Math.round(255 * deep) << 24 | 0x03101F);
        if (at < 1f) {
            float t = Math.min(1f, at * (small ? DARK : WAKE) / DARK);
            int dark = Math.round(255 * (1f - Ui.SOFT.getInterpolation(t)));
            if (dark > 0) c.drawColor(dark << 24 | HUSH & 0xFFFFFF);
        }
    }

    private void flare(Canvas c, float x, float y, float rx, float ry, float a, boolean sky) {
        if (a <= 0f) return;
        if (lights == null) {
            lights = new RadialGradient(0, 0, 1, 0x3046F8DF, 0x0046F8DF, Shader.TileMode.CLAMP);
            windows = new RadialGradient(0, 0, 1, 0x3CFFAE4B, 0x00FFAE4B, Shader.TileMode.CLAMP);
        }
        glow.setShader(sky ? lights : windows);
        glow.setAlpha(Math.round(255 * a));
        c.save();
        c.translate(x, y);
        c.scale(rx, ry);
        c.drawRect(-1, -1, 1, 1, glow);
        c.restore();
    }

    @Override
    public boolean isOpaque() {
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        gone = true;
        if (wake != null) wake.cancel();
        if (mood != null) mood.cancel();
        super.onDetachedFromWindow();
    }
}

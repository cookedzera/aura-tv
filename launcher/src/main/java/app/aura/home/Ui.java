package app.aura.home;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/** Shared metrics, typography (Inter, variable weights), colour maths and motion curves. */
final class Ui {
    static float density = 1f, scaled = 1f;
    /** Light mode (the LOW tier unless Settings forces it), kept by the home screen for code that runs per frame. */
    static volatile boolean light;
    /** Text scale multiplier: 1.0 normal, 1.2 when {@link Prefs#LARGE_TEXT} is on. */
    static volatile float textScale = 1f;
    /** High-contrast glass outlines and focus rings ({@link Prefs#HIGH_CONTRAST}). */
    static volatile boolean highContrast;
    /** Reduced motion: turns off tile sway, parallax tilt, and spring bounce independently of Light mode. */
    static volatile boolean reduceMotion;
    /** Current wallpaper RGB accent when adaptive tint is active in HIGH mode, else 0. */
    static volatile int ambientTint;
    static volatile int horizonTint;
    static volatile int screenWdp = 960, screenHdp = 540, insetLeft, insetTop, insetRight, insetBottom;
    static Typeface thin, lightFace, regular, medium, semibold, bold, heavy;

    static boolean calm() {
        return light || reduceMotion;
    }

    static boolean isCompact() {
        return screenWdp > 0 && screenWdp < 680;
    }

    static int clampW(int targetDp) {
        return screenWdp > 0 ? Math.min(targetDp, Math.max(240, screenWdp - insetLeft - insetRight - 32)) : targetDp;
    }

    static int clampH(int targetDp) {
        return screenHdp > 0 ? Math.min(targetDp, Math.max(240, screenHdp - insetTop - insetBottom - 32)) : targetDp;
    }

    /** Calm hydraulic spring: quick lift with a gentle, weightless settle. */
    static final TimeInterpolator SPRING = t -> (float) (1 - Math.exp(-6.0 * t) * Math.cos(4.2 * t));
    static final TimeInterpolator EMPHASIZED = new PathInterpolator(0.2f, 0f, 0f, 1f);
    static final TimeInterpolator SOFT = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
    static final TimeInterpolator DECEL = new DecelerateInterpolator(2f);
    /** Focus coming in (ease-out) and going (ease-in-out): the same curves as EMPHASIZED and SOFT. */
    static final TimeInterpolator EASE_DECEL = EMPHASIZED, EASE_STANDARD = SOFT;
    /** Falling away: slow to leave, quickest as it goes (Material's emphasized accelerate). */
    static final TimeInterpolator EASE_ACCEL = new PathInterpolator(0.3f, 0f, 0.8f, 0.15f);
    /** A control taking focus: up to ×1.12 and back to ×1.08 over {@link #CTRL_POP} ms, as a fraction of the 0.08 rise. */
    static final TimeInterpolator CTRL_POP_CURVE = new Lut(0f, .27f, .77f, 1.27f, 1.50f, 1.47f, 1.45f, 1.33f, 1.24f, 1.12f, 1.10f, 1f);

    // Motion, in ms. Both tiers share layouts and these timings; LOW swaps the springs that
    // overshoot for short ease-outs and never moves slower.
    static final int APP_FOCUS_OUT = 140, CONTENT_FOCUS_IN = 200, CONTENT_FOCUS_OUT = 320, LOW_FOCUS_IN = 150;
    static final int CTRL_HILITE_IN = 120, CTRL_HILITE_OUT = 180, CTRL_POP = 367, CTRL_SCALE_IN = 120, CTRL_SCALE_OUT = 140;
    static final int PRESS_DOWN = 100, PRESS_UP = 250;
    /** Panels and sheets: content focusable at 230 ms and settled at 360; LOW cross-fades in 200 with focus at 180. Every close is 150. */
    static final int SHEET_CONTENT_AT = 230, DUR_PANEL = 360, LOW_SHEET_IN = 200, LOW_SHEET_FOCUS_AT = 180, CLOSE = 150;
    static final int CC_OPEN = 400, LOW_CC_OPEN = 220;

    static final float FOCUS_SCALE_APP = 1.20f, FOCUS_SCALE_CONTENT = 1.10f, FOCUS_SCALE_CONTROL = 1.08f,
            FOCUS_SCALE_ROW = 1.08f, FOCUS_SCALE_WIDE_ROW = 1.04f;
    /** A press shrinks to this share of the focused scale. */
    static final float PRESS_FACTOR = 0.95f;
    /** dp: a focused item leans this far toward the way focus travelled; an app's label rides this far down as the tile grows. */
    static final float FOCUS_NUDGE = 2f, LABEL_OFFSET = 7f;

    static final float DIM_OTHER_ROWS = 0.6f, LOW_MENU_ROWS = 0.55f;
    /** Every window over a playing app: opaque glass, nothing sampled from the video behind it. */
    static final int GLASS_OVERLAY = 0xEB161617;

    // Safe area (dp).
    static final float TEXT_SAFE_Y = 27f;

    /** The share of a focus-in duration to use when the last move was {@code dtMs} ago: fast runs shorten it. */
    static float speedIn(long dtMs) {
        return clamp((dtMs - 150) / 600f, 0.3f, 1f);
    }

    /** The same for focus going out, which shortens less. */
    static float speedOut(long dtMs) {
        return clamp((dtMs - 100) / 350f, 0.45f, 1f);
    }

    /** Time between steps of a held key: quicker the longer it's held sideways; up and down stay steady. */
    static long holdStep(long heldMs, boolean vertical) {
        if (vertical) return 160;
        return heldMs < 1000 ? 110 : heldMs < 3000 ? 80 : 60;
    }

    /**
     * The shortest a scroll over {@code px} may take, as Android TV's own rows: 25 ms per inch,
     * decelerating, and at least 30 ms per screen width.
     */
    static long scrollFloorMs(float px, int densityDpi, int screenPx) {
        double decel = Math.ceil(Math.ceil(Math.abs(px) * 25.0 / Math.max(1, densityDpi)) / 0.3356);
        return (long) Math.max(decel, 30.0 * Math.abs(px) / Math.max(1, screenPx));
    }

    /** The same for a scroll of {@code px} across {@code v}, or down it. */
    static long scrollFloorMs(View v, float px, boolean vertical) {
        int screen = vertical ? v.getHeight() : v.getWidth();
        return scrollFloorMs(px, v.getResources().getDisplayMetrics().densityDpi, screen > 0 ? screen : dp(vertical ? 540 : 960));
    }

    /** Linear interpolation through evenly spaced samples; values above 1 overshoot. */
    static final class Lut implements TimeInterpolator {
        private final float[] v;

        Lut(float... v) {
            this.v = v;
        }

        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) return v[0];
            if (t >= 1f) return v[v.length - 1];
            float x = t * (v.length - 1);
            int i = (int) x;
            return v[i] + (v[i + 1] - v[i]) * (x - i);
        }
    }

    /**
     * The glass: the photograph behind it mostly drained of colour, so every pane reads as neutral
     * frosted glass on any wallpaper, between a smoke that holds back bright skies and an ivory frost.
     */
    static final float GLASS_SAT = 0.4f;
    static final int SMOKE = 0xFF0C0E12, IVORY = 0xFFF8FAFC;
    /** The focus ring: optical white titanium, a touch brighter at the top, as if lit from above. */
    static final int RING_TOP = 0xFFFFFFFF, RING_BOTTOM = 0xFFE2E8F0;
    /** How far a raised pane's shadow ({@link #shadow}) reaches past the pane, in dp. */
    static final float SHADOW_REACH = 24f;
    /** The last sixteen sizes: panes come in few sizes, and one is never asked for again once its size has gone. */
    private static final java.util.LinkedHashMap<String, Bitmap> SHADOWS = new java.util.LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> eldest) {
            return size() > 16;
        }
    };

    private Ui() { }

    /**
     * Moves a paint's shader by {@code m}. On Android 6.0 alone the paint keeps the shader it was
     * first given and never sees a later matrix, so the shader is handed to it again there.
     */
    static void place(Paint p, android.graphics.Matrix m) {
        android.graphics.Shader s = p.getShader();
        if (s == null) return;
        s.setLocalMatrix(m);
        if (android.os.Build.VERSION.SDK_INT < 24) p.setShader(s);
    }

    static void syncPrefs(Context c) {
        if (c == null) return;
        try {
            android.content.SharedPreferences sp = Prefs.of(c);
            textScale = Prefs.on(sp, Prefs.LARGE_TEXT) ? 1.2f : 1f;
            highContrast = Prefs.on(sp, Prefs.HIGH_CONTRAST);
            reduceMotion = Prefs.on(sp, Prefs.REDUCE_MOTION);
            if (light || !Prefs.on(sp, Prefs.ADAPTIVE_TINT)) ambientTint = 0;
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * Aura is drawn for a 960 x 540 dp screen, which is what TVs have: 1080p at 320 dpi, 720p at 213.
     * Some boxes use another density (1080p at 280 or 240), and Home kept its size there and stood at
     * the left with the rest of the screen empty. This is the density at which it fills the screen, or
     * 0 where the TV's own is right, and on a phone or anything upright.
     */
    static int fitDpi(Context c) {
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int w = dm.widthPixels, h = dm.heightPixels;
        if (w <= h || dm.densityDpi <= 0) return 0;
        // a side bar or a soft keyboard's strip doesn't count: the screen must be roomier both ways
        int want = Math.round(Math.min(w / 960f, h / 540f) * 160);
        return want > dm.densityDpi * 1.02f ? want : 0;
    }

    /** {@code base}, at the density Aura fills the screen with (see {@link #fitDpi}). */
    static Context fit(Context base) {
        try {
            int dpi = fitDpi(base);
            if (dpi == 0) return base;
            android.content.res.Configuration own = new android.content.res.Configuration();
            own.fontScale = 0; // not ours to say: a new Configuration would set it to 1
            own.densityDpi = dpi;
            return base.createConfigurationContext(own);
        } catch (RuntimeException e) {
            return base;
        }
    }

    static void init(Context c) {
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        density = dm.density;
        scaled = dm.scaledDensity;
        screenWdp = Math.max(1, Math.round(dm.widthPixels / density));
        screenHdp = Math.max(1, Math.round(dm.heightPixels / density));
        syncPrefs(c);
        if (android.os.Build.VERSION.SDK_INT < 33) {
            Spring.legacyScale = android.provider.Settings.Global.getFloat(c.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        }
        if (heavy != null) return;
        lightFace = inter(c, 300, 28);
        regular = inter(c, 400, 16);
        medium = inter(c, 500, 16);
        semibold = inter(c, 600, 14);
        bold = inter(c, 700, 16);
        heavy = inter(c, 800, 32);
    }

    /** Hairline display cut, loaded only by surfaces that use it (the cover clock). */
    static Typeface thin(Context c) {
        if (thin == null && c != null) thin = inter(c, 220, 32);
        return thin;
    }

    private static Typeface inter(Context c, int weight, int opsz) {
        // variable font weights need Android 8; older TVs get the system's own sans at two weights
        if (android.os.Build.VERSION.SDK_INT < 26) {
            return Typeface.create(weight >= 700 ? "sans-serif" : weight >= 500 ? "sans-serif-medium" : "sans-serif",
                    weight >= 700 ? Typeface.BOLD : Typeface.NORMAL);
        }
        try {
            Typeface t = new Typeface.Builder(c.getAssets(), "fonts/Inter.ttf")
                    .setFontVariationSettings("'wght' " + weight + ", 'opsz' " + opsz)
                    .build();
            if (t != null) return t;
        } catch (RuntimeException ignored) {
        }
        return Typeface.create(weight >= 500 ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL);
    }

    static int dp(float v) {
        return Math.round(v * density);
    }

    static float dpf(float v) {
        return v * density;
    }

    /** One physical pixel, never less: the hairline of the editorial look. */
    static int hair() {
        return Math.max(1, Math.round(density * 0.75f));
    }

    static TextView text(Context c, float sp, Typeface tf, int color) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * textScale);
        t.setTypeface(tf);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        return t;
    }

    /** Small, widely tracked capitals used for kickers, dates and labels. */
    /** A small label over something: plain words, never spaced capitals. {@code sp} is measured as capitals were. */
    static TextView caps(Context c, float sp, int color, float tracking) {
        TextView t = text(c, sp < 7f ? 9.5f : sp < 8f ? 10.5f : sp * 1.2f, semibold, color);
        lift(t, 6);
        return t;
    }

    /** With its first letter a capital: some languages write their days and months without. */
    static String sentence(String s) {
        return s == null || s.isEmpty() ? "" : s.substring(0, 1).toUpperCase(java.util.Locale.getDefault()) + s.substring(1);
    }

    static View rule(Context c, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        return v;
    }

    /** Soft drop shadow so type stays legible over bright photographs. */
    static void lift(TextView t, float radiusDp) {
        t.setShadowLayer(dpf(radiusDp), 0, dpf(1), 0x59000000);
    }

    /** Aligns clock, date, and metric digits cleanly so ticking numbers never jitter horizontally. */
    static void tabular(TextView t) {
        if (t != null) t.setFontFeatureSettings("tnum");
    }

    private static final Paint FIT_SINGLE_PAINT = new Paint();

    /** Shrinks a single-line headline until it fits the given width. */
    static void fit(TextView t, CharSequence s, float maxWidthPx, float maxSp, float minSp) {
        float scale = textScale > 1f ? Math.min(textScale, 1.25f) : 1f;
        float hi = maxSp * scale;
        float lo = scale > 1f ? Math.min(hi, minSp * Math.min(scale, 1.15f)) : minSp;
        Paint p = FIT_SINGLE_PAINT;
        p.set(t.getPaint());
        float sp = hi;
        while (sp > lo) {
            p.setTextSize(sp * scaled);
            if (p.measureText(s, 0, s.length()) <= maxWidthPx) break;
            sp -= 2f;
        }
        if (scale > 1f) {
            if (sp < lo) sp = lo;
            while (sp > minSp) {
                p.setTextSize(sp * scaled);
                if (p.measureText(s, 0, s.length()) <= maxWidthPx) break;
                sp -= 1f;
            }
            sp = Math.max(sp, minSp);
        }
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        // the same words again would still lay the screen out and tell every accessibility service
        if (s instanceof android.text.Spanned || !android.text.TextUtils.equals(t.getText(), s)) t.setText(s);
    }

    private static final android.text.TextPaint FIT_PAINT = new android.text.TextPaint();

    @SuppressWarnings("deprecation")
    private static boolean fitsLines(CharSequence s, android.text.TextPaint p, int w, int lines,
                                     float mult, float add, boolean pad, float sp) {
        p.setTextSize(sp * scaled);
        return new android.text.StaticLayout(s, p, w, android.text.Layout.Alignment.ALIGN_NORMAL,
                mult, add, pad).getLineCount() <= lines;
    }

    /**
     * {@code s} on at most {@code lines} lines {@code widthPx} wide: as large as it can be, from
     * {@code maxSp} down to {@code minSp}, wrapping by words as it will be drawn. Only a text too
     * long even then is shortened at its end.
     */
    static void fitLines(TextView t, CharSequence s, float widthPx, int lines, float maxSp, float minSp) {
        float scale = textScale > 1f ? Math.min(textScale, 1.25f) : 1f;
        float hi = maxSp * scale;
        float floor = Math.min(hi, minSp);
        int w = Math.max(1, Math.round(widthPx));
        float mult = t.getLineSpacingMultiplier(), add = t.getLineSpacingExtra();
        boolean pad = t.getIncludeFontPadding();
        float sp;
        synchronized (FIT_PAINT) {
            FIT_PAINT.set(t.getPaint());
            if (hi <= floor || fitsLines(s, FIT_PAINT, w, lines, mult, add, pad, hi)) {
                sp = hi;
            } else if (!fitsLines(s, FIT_PAINT, w, lines, mult, add, pad, floor)) {
                sp = floor;
            } else {
                float bot = floor, top = hi;
                while (top - bot > 0.5f) {
                    float mid = (bot + top) * 0.5f;
                    if (fitsLines(s, FIT_PAINT, w, lines, mult, add, pad, mid)) bot = mid;
                    else top = mid;
                }
                sp = bot;
            }
        }
        t.setSingleLine(lines == 1);
        t.setMaxLines(lines);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(sp, minSp));
        t.setText(s);
    }

    /**
     * A single line whose width comes from its place (a row, a button): once laid out, it shrinks
     * from its size down to {@code minSp} until it fits, and only then is shortened at its end. Some
     * languages need half as many letters again as English for the same words.
     */
    static void shrinkToWidth(TextView t, float minSp) {
        final float maxSp = t.getTextSize() / scaled;
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // every layout pass calls this: the same words in the same room are worked out only once
        final Paint p = new Paint();
        final int[] lastRoom = {-1};
        final float[] lastSize = {-1f};
        final CharSequence[] lastText = {null};
        t.addOnLayoutChangeListener((v, l, top, r, b, ol, ot, or, ob) -> {
            int room = r - l - t.getCompoundPaddingLeft() - t.getCompoundPaddingRight();
            CharSequence s = t.getText();
            if (room <= 0 || s.length() == 0) return;
            float size = t.getTextSize();
            if (room == lastRoom[0] && Math.abs(size - lastSize[0]) < 0.5f && android.text.TextUtils.equals(s, lastText[0])) return;
            lastRoom[0] = room;
            lastText[0] = s instanceof String ? s : s.toString();
            p.set(t.getPaint());
            float sp = maxSp;
            while (sp > minSp) {
                p.setTextSize(sp * scaled);
                if (p.measureText(s, 0, s.length()) <= room) break;
                sp -= 0.5f;
            }
            final float want = Math.max(sp, minSp);
            lastSize[0] = want * scaled;
            if (Math.abs(size - lastSize[0]) > 0.5f) t.post(() -> t.setTextSize(TypedValue.COMPLEX_UNIT_SP, want));
        });
    }

    private static final java.util.regex.Pattern NOISE = java.util.regex.Pattern.compile(
            "\\s*(?:[-–—]\\s*(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+(?:version|\\d{4}))*"
                    + "|[(\\[](?:official|remaster|lyric|audio|visuali[sz]er|hd|4k)[^)\\]]*[)\\]])\\s*$",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /** A song's name without the release's noise ("- Remastered 2011", "(Official Video)"), which crowds a small card. */
    static String songTitle(String s) {
        if (s == null) return "";
        String out = s.trim();
        for (int i = 0; i < 3; i++) {
            String next = NOISE.matcher(out).replaceFirst("").trim();
            if (next.equals(out) || next.isEmpty()) break;
            out = next;
        }
        return out;
    }

    static int withAlpha(int color, int a) {
        return (Math.max(0, Math.min(255, a)) << 24) | (color & 0xFFFFFF);
    }

    static int alpha(int color, float a) {
        return withAlpha(color, Math.round(Color.alpha(color) * a));
    }

    static int mix(int a, int b, float t) {
        return Color.argb(
                Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t),
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    /** {@code top} composited over {@code bottom}, both translucent. */
    static int over(int bottom, int top) {
        float ta = Color.alpha(top) / 255f, ba = Color.alpha(bottom) / 255f * (1f - ta), a = ta + ba;
        if (a <= 0f) return 0;
        return Color.argb(Math.round(a * 255),
                Math.round((Color.red(top) * ta + Color.red(bottom) * ba) / a),
                Math.round((Color.green(top) * ta + Color.green(bottom) * ba) / a),
                Math.round((Color.blue(top) * ta + Color.blue(bottom) * ba) / a));
    }

    /** Smoked glass tint: deeper in high-contrast mode, subtly warmed/cooled by wallpaper accent in HIGH mode. */
    static int glassSmoke(float darkness) {
        int base = !light && !highContrast && ambientTint != 0 ? mix(SMOKE, ambientTint | 0xFF000000, 0.10f) : SMOKE;
        float d = highContrast ? Math.min(0.88f, darkness + 0.14f) : darkness;
        return withAlpha(base, Math.round(255 * clamp(d, 0f, 1f)));
    }

    static int ringTop() {
        if (highContrast) return 0xFFFFFFFF;
        if (!light && ambientTint != 0) return mix(RING_TOP, ambientTint | 0xFF000000, 0.12f);
        return RING_TOP;
    }

    static int ringBottom() {
        if (highContrast) return 0xFFF5F5F5;
        if (!light && ambientTint != 0) return mix(RING_BOTTOM, ambientTint | 0xFF000000, 0.12f);
        return RING_BOTTOM;
    }

    static int edgeTop() {
        if (highContrast) return 0xE6FFFFFF;
        if (!light && ambientTint != 0) return withAlpha(mix(0xFFFFFFFF, ambientTint | 0xFF000000, 0.14f), 0x99);
        return 0x99FFFFFF;
    }

    static int edgeMid() {
        if (highContrast) return 0xA6FFFFFF;
        if (!light && ambientTint != 0) return withAlpha(mix(0xFFFFFFFF, ambientTint | 0xFF000000, 0.14f), 0x38);
        return 0x38FFFFFF;
    }

    static int edgeBot() {
        if (highContrast) return 0x80FFFFFF;
        if (!light && ambientTint != 0) return withAlpha(mix(0xFFFFFFFF, ambientTint | 0xFF000000, 0.14f), 0x24);
        return 0x24FFFFFF;
    }

    private static final java.util.LinkedHashMap<String, ColorMatrixColorFilter> GLASS =
            new java.util.LinkedHashMap<String, ColorMatrixColorFilter>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, ColorMatrixColorFilter> eldest) {
                    return size() > 64;
                }
            };

    /**
     * A pane of glass as one colour filter: the photo's colours lifted by {@code saturation}, then
     * each tint layer (its alpha is its opacity) laid over in order. Folding the layers into the
     * filter means a pane is drawn in one pass instead of one per layer.
     */
    static ColorMatrixColorFilter glass(float saturation, int... layers) {
        String key = Float.floatToIntBits(saturation) + ":" + java.util.Arrays.toString(layers);
        synchronized (GLASS) {
            ColorMatrixColorFilter f = GLASS.get(key);
            if (f != null) return f;
        }
        float k = 1f, r = 0f, g = 0f, b = 0f;
        for (int c : layers) {
            float a = Color.alpha(c) / 255f;
            r = r * (1f - a) + Color.red(c) * a;
            g = g * (1f - a) + Color.green(c) * a;
            b = b * (1f - a) + Color.blue(c) * a;
            k *= 1f - a;
        }
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(saturation);
        m.postConcat(new ColorMatrix(new float[]{k, 0, 0, 0, r, 0, k, 0, 0, g, 0, 0, k, 0, b, 0, 0, 0, 1, 0}));
        ColorMatrixColorFilter made = new ColorMatrixColorFilter(m);
        synchronized (GLASS) {
            ColorMatrixColorFilter prev = GLASS.get(key);
            if (prev != null) return prev;
            GLASS.put(key, made);
            return made;
        }
    }

    /**
     * The soft shadow a raised pane of {@code w} x {@code h} px casts, as an alpha mask a quarter of
     * the size, drawn stretched over the pane's area plus {@link #SHADOW_REACH} on every side: a blur
     * is smooth, so the small mask can't be told apart and costs a sixteenth to make and keep. Made
     * once per size, at layout, and shared by every pane of that size.
     */
    static Bitmap shadow(int w, int h, float radius) {
        String key = w + "x" + h + "r" + Math.round(radius);
        synchronized (SHADOWS) {
            Bitmap b = SHADOWS.get(key);
            if (b != null) return b;
        }
        float reach = dpf(SHADOW_REACH) / 4f;
        Bitmap made = Bitmap.createBitmap(Math.max(1, Math.round(w / 4f + 2 * reach)), Math.max(1, Math.round(h / 4f + 2 * reach)),
                Bitmap.Config.ALPHA_8);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setMaskFilter(new BlurMaskFilter(Math.max(1f, dpf(10) / 4f), BlurMaskFilter.Blur.NORMAL));
        // a touch narrower than the pane, as beneath a card held up off a table
        float in = dpf(8) / 4f;
        new Canvas(made).drawRoundRect(reach + in, reach + in / 2f, reach + w / 4f - in, reach + h / 4f, radius / 4f, radius / 4f, p);
        synchronized (SHADOWS) {
            Bitmap prev = SHADOWS.get(key);
            if (prev != null) return prev;
            SHADOWS.put(key, made);
            return made;
        }
    }

    /** Lays {@link #shadow} under a pane {@code w} x {@code h}, dropped {@code drop} px and at {@code alpha}. */
    static void drawShadow(Canvas c, Bitmap shadow, int w, int h, float drop, int alpha, Paint p, android.graphics.Matrix m) {
        float reach = dpf(SHADOW_REACH);
        m.setScale((w + 2 * reach) / shadow.getWidth(), (h + 2 * reach) / shadow.getHeight());
        m.postTranslate(-reach, -reach + drop);
        p.setAlpha(alpha);
        c.drawBitmap(shadow, m, p);
    }

    /** Short on memory: drop cached shadow alpha masks; panes rebuild them on demand. */
    static void trim() {
        synchronized (SHADOWS) {
            SHADOWS.clear();
        }
    }

    /** A hardware layer is only safe to build once the view is attached, visible, hardware-accelerated, and has non-zero bounds. */
    static boolean canLayer(View v) {
        return !light && v != null && v.isAttachedToWindow() && v.isShown() && v.isHardwareAccelerated()
                && v.getWidth() > 0 && v.getHeight() > 0;
    }

    static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    /** A picture's average colour, nudged towards something with a little life in it (a cover, a show's art). */
    static int tone(Bitmap b, int fallback) {
        if (b == null || b.isRecycled()) return fallback;
        Bitmap src = b;
        boolean copied = false;
        if (android.os.Build.VERSION.SDK_INT >= 26 && b.getConfig() == Bitmap.Config.HARDWARE) {
            try {
                src = b.copy(Bitmap.Config.ARGB_8888, false);
                if (src == null) return fallback;
                copied = true;
            } catch (RuntimeException | OutOfMemoryError e) {
                return fallback;
            }
        }
        Bitmap one = null;
        try {
            one = Bitmap.createScaledBitmap(src, 6, 4, true);
            long r = 0, g = 0, bl = 0;
            for (int y = 0; y < 4; y++) {
                for (int x = 0; x < 6; x++) {
                    int p = one.getPixel(x, y);
                    r += Color.red(p);
                    g += Color.green(p);
                    bl += Color.blue(p);
                }
            }
            float[] hsv = new float[3];
            Color.RGBToHSV((int) (r / 24), (int) (g / 24), (int) (bl / 24), hsv);
            hsv[1] = Math.min(1f, Math.max(0.35f, hsv[1] * 1.3f));
            hsv[2] = Math.max(0.45f, hsv[2]);
            return Color.HSVToColor(hsv);
        } catch (RuntimeException | OutOfMemoryError e) {
            return fallback;
        } finally {
            if (one != null && one != src) one.recycle();
            if (copied) src.recycle();
        }
    }
}

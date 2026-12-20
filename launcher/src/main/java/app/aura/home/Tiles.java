package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/** Painters for card artwork: TV banners, generated icon cards and the Index card. */
final class Tiles {
    interface Painter {
        void paint(Canvas c, int w, int h);
    }

    /**
     * Lifted logos by package and size, the last few dozen used; null marks a banner that had
     * nothing to lift. Lifted no wider than {@link #MARK_PX} and scaled up to draw: a mark is a
     * flat shape, which scales without a trace, and at the switcher's size each one was over a
     * megabyte, kept for good.
     */
    private static final Map<String, Bitmap> LOGOS = new java.util.LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 40;
        }
    };
    private static final int MARK_PX = 320;
    /**
     * Logos being lifted, each with what waits on it; main thread only. A lift costs a weak TV tens of
     * milliseconds, a row of new tiles hundreds: a card's are lifted on {@link #LIFTER}, never as focus moves.
     */
    private static final Map<String, List<Runnable>> LIFTING = new HashMap<>();
    // just below the screen's priority: the logos are waited for, but never at a frame's expense
    private static final ExecutorService LIFTER = Compat.background("logos", android.os.Process.THREAD_PRIORITY_DEFAULT + 4);
    private static final Handler main = new Handler(Looper.getMainLooper());
    /**
     * What runs once a logo the painter at work on this thread had to leave out lands (see
     * {@link #paint}); taken by the first logo left out.
     */
    private static final ThreadLocal<Runnable> WAITING = new ThreadLocal<>();

    static void trim() {
        synchronized (LOGOS) {
            LOGOS.clear();
        }
    }

    /** Keeps the {@code n} logos used last and lets the rest go (Light mode, behind a video). */
    static void cap(int n) {
        synchronized (LOGOS) {
            java.util.Iterator<String> it = LOGOS.keySet().iterator();
            for (int drop = LOGOS.size() - n; drop > 0 && it.hasNext(); drop--) {
                it.next();
                it.remove();
            }
        }
    }

    /**
     * Paints {@code p}, on the main thread; false when a logo it needs isn't lifted yet. That logo is
     * left out and lifted behind the screen, and {@code then} runs on the main thread once it's there.
     */
    static boolean paint(Painter p, Canvas c, int w, int h, Runnable then) {
        WAITING.set(then);
        try {
            p.paint(c, w, h);
            return WAITING.get() != null;
        } finally {
            WAITING.remove();
        }
    }

    private Tiles() { }

    /** Your own picture for an app (see {@link Art}), filling the tile in every look. */
    static Painter picture(Bitmap b) {
        // made once, not on every redraw of a tile that grows and glints as focus passes
        final android.graphics.Matrix m = new android.graphics.Matrix();
        final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        return (c, w, h) -> {
            if (b == null || b.isRecycled() || b.getWidth() <= 0 || b.getHeight() <= 0) return;
            float k = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
            m.setScale(k, k);
            m.postTranslate((w - b.getWidth() * k) / 2f, (h - b.getHeight() * k) / 2f);
            c.drawBitmap(b, m, p);
        };
    }

    /** An app's tile art in a look ({@link Prefs#TILE_STYLES}); your own picture, where there is one, in any look. */
    static Painter forStyle(AppRepo.App a, String style) {
        if (a.art != null) return picture(a.art);
        if (style.equals("tvos")) return tvos(a);
        if (style.equals("aurora")) return AuroraTiles.forApp(a);
        return style.equals("glass") ? glass(a) : app(a);
    }

    static Painter forStyle(AppRepo.App a, String style, int span) {
        if (a.art != null) return picture(a.art);
        if ("aurora".equals(style)) return AuroraTiles.forApp(a, span);
        if ("glass".equals(style)) return new AppLogo(a, span, false, true);
        if ("tvos".equals(style)) return tvos(a);
        return app(a, span);
    }

    static Painter app(AppRepo.App a) {
        return app(a, HomeGrid.SMALL);
    }

    private static Painter app(AppRepo.App a, int span) {
        return (c, w, h) -> {
            Drawable b = a.banner();
            if (b != null) banner(c, b, w, h);
            else icon(c, a, span, w, h);
        };
    }

    /** An app's own colour down a card, for white words and a white mark: a pale one is brought down first. */
    static Shader brand(int color, int h) {
        int full = color | 0xFF000000;
        float light = (0.299f * (full >> 16 & 255) + 0.587f * (full >> 8 & 255) + 0.114f * (full & 255)) / 255f;
        int base = Ui.mix(full, 0xFF000000, Ui.clamp((light - 0.5f) * 1.3f, 0f, 0.55f));
        return new LinearGradient(0, 0, 0, h, base, Ui.mix(base, 0xFF000000, 0.28f), Shader.TileMode.CLAMP);
    }

    /**
     * For glass tiles: a dedicated app mark, the icon's monochrome layer, or the mark lifted off
     * its banner or icon.
     */
    static Painter glass(AppRepo.App a) {
        Painter branded = GlassAppMark.forPackage(a.pkg);
        return branded != null ? branded : (c, w, h) -> mark(c, a, w, h, Build.VERSION.SDK_INT >= 33);
    }

    /**
     * Apple TV (tvOS): each app keeps its own original banner, finished with tvOS's top-lit
     * dimensional gloss; an app with only an icon is made a banner of its own ({@link #badge}).
     */
    static Painter tvos(AppRepo.App a) {
        return (c, w, h) -> {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG | Paint.FILTER_BITMAP_FLAG);
            Drawable bn = a.banner();
            if (bn != null) {
                banner(c, bn, w, h);
                p.setShader(new RadialGradient(w * 0.30f, -h * 0.35f, w * 0.90f, 0x24FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                p.setShader(new LinearGradient(0, h * 0.65f, 0, h, 0x00000000, 0x22000000, Shader.TileMode.CLAMP));
                c.drawRect(0, h * 0.65f, w, h, p);
                return;
            }
            badge(c, a, w, h, p);
        };
    }

    /**
     * An app with no TV banner of its own, made into one as TV apps draw theirs: a deep pane in the
     * app's colour, lit from the top left, its icon crisp in a rounded square on the left and its
     * name set beside it, in up to two lines.
     */
    private static void badge(Canvas c, AppRepo.App a, int w, int h, Paint p) {
        int[] ground = ground(a.color);
        p.setShader(new LinearGradient(0, 0, w, h, ground[0], ground[1], Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.18f, -h * 0.25f, w * 0.85f, 0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        int s = Math.round(h * 0.48f);
        float x = w * 0.085f, y = (h - s) / 2f, rad = s * 0.225f;
        Drawable ic = a.icon();
        if (ic != null && s > 0) {
            Drawable.ConstantState cs = ic.getConstantState();
            Drawable d = cs != null ? cs.newDrawable().mutate() : ic;
            Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
            sh.setColor(0x40000000);
            sh.setMaskFilter(new BlurMaskFilter(Math.max(1f, h * 0.035f), BlurMaskFilter.Blur.NORMAL));
            c.drawRoundRect(new RectF(x, y + h * 0.02f, x + s, y + s + h * 0.02f), rad, rad, sh);
            Bitmap ib = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            if (cs != null) {
                d.setBounds(0, 0, s, s);
                d.draw(new Canvas(ib));
            } else {
                synchronized (d) {
                    Rect prev = d.copyBounds();
                    try {
                        d.setBounds(0, 0, s, s);
                        d.draw(new Canvas(ib));
                    } finally {
                        d.setBounds(prev);
                    }
                }
            }
            BitmapShader bs = new BitmapShader(ib, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setTranslate(x, y);
            bs.setLocalMatrix(m);
            p.setShader(bs);
            c.drawRoundRect(new RectF(x, y, x + s, y + s), rad, rad, p);
            p.setShader(null);
            ib.recycle();
        }
        // the name, beside the icon and centred on it: one line if it fits, else two, made smaller to fit
        android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        tp.setColor(0xFFFFFFFF);
        tp.setTypeface(Ui.semibold);
        tp.setShadowLayer(h * 0.03f, 0, h * 0.01f, 0x59000000);
        float tx = x + s + w * 0.06f;
        String[] lines = TopShelf.lines(a.label, tp, w - tx - w * 0.06f, h * 0.16f, h * 0.14f, h * 0.12f);
        Paint.FontMetrics fm = tp.getFontMetrics();
        float lh = tp.getFontSpacing() * 0.92f, top = (h - lh * lines.length) / 2f;
        for (int k = 0; k < lines.length; k++) c.drawText(lines[k], tx, top + k * lh + (lh - fm.descent - fm.ascent) / 2f, tp);
    }


    /**
     * A switcher card for an app whose screen can't be pictured (a protected video plays full
     * screen): what's on it instead, laid out as the paused player would show it. The episode's
     * still, edge to edge, darkening towards the bottom, its title and line, and how far in you are.
     */
    static Painter screen(Bitmap art, String title, String line, float progress) {
        return (c, w, h) -> {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            c.drawColor(0xFF0B0C0F);
            float s = Math.max(w / (float) art.getWidth(), h / (float) art.getHeight());
            Matrix m = new Matrix();
            m.setScale(s, s);
            m.postTranslate((w - art.getWidth() * s) / 2f, (h - art.getHeight() * s) / 2f);
            c.drawBitmap(art, m, p);
            p.setShader(new LinearGradient(0, h * 0.42f, 0, h, 0x00000000, 0xD9000000, Shader.TileMode.CLAMP));
            c.drawRect(0, h * 0.42f, w, h, p);
            p.setShader(null);
            float x = w * 0.055f, room = w * 0.89f;
            android.text.TextPaint t = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
            t.setTypeface(Ui.semibold);
            t.setTextSize(h * 0.068f);
            t.setColor(0xF2FFFFFF);
            if (title != null) {
                c.drawText(android.text.TextUtils.ellipsize(title, t, room, android.text.TextUtils.TruncateAt.END).toString(), x, h * 0.83f, t);
            }
            if (line != null && !line.isEmpty()) {
                t.setTypeface(Ui.regular);
                t.setTextSize(h * 0.044f);
                t.setColor(0xB3FFFFFF);
                c.drawText(android.text.TextUtils.ellipsize(line, t, room, android.text.TextUtils.TruncateAt.END).toString(), x, h * 0.895f, t);
            }
            if (progress > 0f) {
                float y = h * 0.94f, bh = Math.max(2f, h * 0.011f);
                p.setColor(0x40FFFFFF);
                c.drawRoundRect(x, y, x + room, y + bh, bh, bh, p);
                p.setColor(0xF2FFFFFF);
                c.drawRoundRect(x, y, x + room * Math.min(1f, progress), y + bh, bh, bh, p);
            }
        };
    }

    /**
     * A switcher card with no picture of the app: its launch screen, as tvOS shows one. Near-black,
     * a low glow of the app's colour rising from below, and its icon large in the middle.
     */
    static Painter launch(AppRepo.App a) {
        return (c, w, h) -> {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            p.setShader(new LinearGradient(0, 0, 0, h, 0xFF1A1C21, 0xFF0B0C0F, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            int glow = saturate(a.color, 1.15f, 0.75f);
            p.setShader(new RadialGradient(w * 0.5f, h * 1.15f, w * 0.7f, Ui.withAlpha(glow, 0x5C), Ui.withAlpha(glow, 0), Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            Drawable ic = a.icon();
            if (ic == null) return;
            int s = Math.round(h * 0.3f);
            float l = (w - s) / 2f, t = (h - s) / 2f;
            c.save();
            Path round = new Path();
            round.addRoundRect(new RectF(l, t, l + s, t + s), s * 0.22f, s * 0.22f, Path.Direction.CW);
            c.clipPath(round);
            // a copy: the icon's own bounds belong to the views already showing it
            Drawable d = ic.getConstantState() != null ? ic.getConstantState().newDrawable().mutate() : ic;
            d.setBounds(Math.round(l), Math.round(t), Math.round(l) + s, Math.round(t) + s);
            d.draw(c);
            c.restore();
        };
    }

    /**
     * A folder: up to four of its apps' icons in a 2x2 grid of small rounded squares, the way an
     * Apple TV folder shows what's inside. {@code pane} paints an opaque ground (for non-glass styles).
     */
    static Painter folder(java.util.List<AppRepo.App> apps, boolean pane) {
        return (c, w, h) -> {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            if (pane) {
                p.setShader(new LinearGradient(0, 0, w * 0.6f, h, 0xFF2A2E36, 0xFF121419, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                p.setShader(null);
            }
            int s = Math.round(h * 0.32f), gap = Math.round(h * 0.06f);
            float x0 = (w - 2 * s - gap) / 2f, y0 = (h - 2 * s - gap) / 2f;
            for (int i = 0; i < 4; i++) {
                float x = x0 + (i % 2) * (s + gap), y = y0 + (i / 2) * (s + gap);
                Drawable d = i < apps.size() ? apps.get(i).icon() : null;
                if (d == null) {
                    p.setColor(0x1FFFFFFF);
                    c.drawRoundRect(x, y, x + s, y + s, s * 0.24f, s * 0.24f, p);
                    continue;
                }
                d = d.getConstantState() != null ? d.getConstantState().newDrawable().mutate() : d;
                Bitmap ib = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
                d.setBounds(0, 0, s, s);
                d.draw(new Canvas(ib));
                BitmapShader sh = new BitmapShader(ib, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix m = new Matrix();
                m.setTranslate(x, y);
                sh.setLocalMatrix(m);
                p.setShader(sh);
                c.drawRoundRect(x, y, x + s, y + s, s * 0.24f, s * 0.24f, p);
                p.setShader(null);
                // drawn: the small copy of the icon isn't needed any more
                ib.recycle();
            }
        };
    }

    /**
     * A badge's ground from the app's colour, light at the top left to deep at the bottom right: its
     * hue in a rich, held saturation; a near-grey colour on clean graphite; and yellow-greens (where
     * darkening turns a colour to mud) calmed toward graphite.
     */
    static int[] ground(int color) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.18f) return new int[]{0xFF3C4048, 0xFF1C1E23};
        float sat = Math.max(0.42f, Math.min(0.72f, hsv[1]));
        if (hsv[0] >= 45f && hsv[0] <= 100f) sat *= 0.22f;
        return new int[]{android.graphics.Color.HSVToColor(new float[]{hsv[0], sat, 0.40f}),
                android.graphics.Color.HSVToColor(new float[]{hsv[0], Math.min(1f, sat * 1.1f), 0.17f})};
    }

    /** The colour made livelier: saturation scaled, brightness at least {@code minValue}. */
    private static int saturate(int color, float sat, float minValue) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(color, hsv);
        hsv[1] = Math.min(1f, hsv[1] * sat);
        hsv[2] = Math.max(minValue, hsv[2]);
        return android.graphics.Color.HSVToColor(hsv);
    }

    /** A lifted mark's ivory: white with the faintest warmth, like the focus ring. */
    private static final int MARK = 0xFCFBF8;

    /**
     * The app's mark in white, as the glass look shows every app: lifted off its banner, else off its
     * icon. Failing both, the icon itself, in full colour.
     */
    private static void mark(Canvas c, AppRepo.App a, int w, int h) {
        mark(c, a, w, h, false);
    }

    /** True when a mark was drawn or is queued on the existing logo worker. */
    static boolean mark(Canvas c, AppRepo.App a, int w, int h, boolean adaptive) {
        // a pane not laid out yet (or hidden, as the widgets are in the tvOS style) has nothing to draw into
        if (w <= 0 || h <= 0) return false;
        // lifted at a modest size whatever the pane's, and scaled up to fit it
        int lw = Math.min(w, MARK_PX), lh = Math.max(1, Math.round(h * lw / (float) w));
        float k = w / (float) lw;
        String key = a.pkg + "@" + lw + "x" + lh + (adaptive ? ":mono:" + a.src : "");
        Runnable then = WAITING.get();
        boolean mayReload = then != null || Looper.myLooper() != Looper.getMainLooper();
        Bitmap logo;
        boolean known;
        synchronized (LOGOS) {
            known = LOGOS.containsKey(key);
            // A direct main-thread paint can use the layers it has. Keep that result provisional
            // so a later card paint can still read the source icon if the saved PNG lost its layer.
            if (!known && adaptive && !mayReload) {
                key += ":local";
                known = LOGOS.containsKey(key);
            }
            logo = LOGOS.get(key);
        }
        if (!known) {
            if (then != null) {
                WAITING.remove();
                liftLater(key, a, lw, lh, adaptive, then);
                return true;
            }
            logo = lifted(a, lw, lh, adaptive, mayReload);
            synchronized (LOGOS) {
                LOGOS.put(key, logo);
            }
        }
        if (logo != null) {
            c.save();
            c.scale(k, k);
            if (logo.getWidth() == lw && logo.getHeight() == lh) {
                // a banner's mark: a little breathing room, so no mark touches the pane's rounded edge
                c.scale(0.8f, 0.8f, lw / 2f, lh / 2f);
                c.drawBitmap(logo, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
            } else {
                c.drawBitmap(logo, (lw - logo.getWidth()) / 2f, (lh - logo.getHeight()) / 2f, new Paint(Paint.FILTER_BITMAP_FLAG));
            }
            c.restore();
            return true;
        }
        Drawable ic = a.icon();
        if (ic != null) {
            // nothing clean to lift (a photograph, a pale badge with dark detail): the icon as it is
            Drawable icon = ic.getConstantState() != null ? ic.getConstantState().newDrawable().mutate() : ic;
            int s = Math.round(h * 0.60f);
            Bitmap ib = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            icon.setBounds(0, 0, s, s);
            icon.draw(new Canvas(ib));
            float x = (w - s) / 2f, y = (h - s) / 2f;
            BitmapShader sh = new BitmapShader(ib, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setTranslate(x, y);
            sh.setLocalMatrix(m);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setShader(sh);
            c.drawRoundRect(x, y, x + s, y + s, s * 0.24f, s * 0.24f, p);
            p.setShader(null);
            ib.recycle();
            return true;
        }
        return false;
    }

    /** Lifts {@code key}'s logo on {@link #LIFTER}, once however many wait on it. Main thread. */
    private static void liftLater(String key, AppRepo.App a, int w, int h, boolean adaptive, Runnable then) {
        List<Runnable> waiting = LIFTING.get(key);
        if (waiting == null) {
            waiting = new ArrayList<>();
            LIFTING.put(key, waiting);
            LIFTER.execute(() -> {
                Bitmap logo = null;
                try {
                    logo = lifted(a, w, h, adaptive, true);
                } catch (OutOfMemoryError e) {
                    // no room just now: the icon stands in until the logos are next let go
                } finally {
                    land(key, logo);
                }
            });
        }
        waiting.add(then);
    }

    /** {@code key}'s logo kept, on the main thread, and what waited on it run. */
    private static void land(String key, Bitmap logo) {
        main.post(() -> {
            synchronized (LOGOS) {
                LOGOS.put(key, logo);
            }
            List<Runnable> waiting = LIFTING.remove(key);
            if (waiting != null) for (Runnable r : waiting) r.run();
        });
    }

    /** The app's mark at {@code w}x{@code h} over its shadow: off its banner, else off its icon; null when neither has one. */
    private static Bitmap lifted(AppRepo.App a, int w, int h, boolean adaptive, boolean mayReload) {
        if (adaptive) {
            try {
                Bitmap mark = Api33.monochrome(a, Math.min(w, h), mayReload);
                if (mark != null) return withShadow(mark);
            } catch (RuntimeException e) {
                // A broken package drawable can still have a usable banner.
            }
        }
        // A square slot accompanies a typeset name. Prefer its icon rather than cropping a TV banner.
        if (w == h) {
            Drawable icon = a.icon();
            if (icon != null) {
                Bitmap glyph = liftIcon(icon, h);
                return glyph != null ? withShadow(glyph) : null;
            }
        }
        Drawable banner = a.banner();
        Bitmap lifted = banner != null ? lift(banner, w, w == h ? Math.round(w * 9 / 16f) : h) : null;
        if (lifted == null) {
            Drawable icon = a.icon();
            if (icon != null) lifted = liftIcon(icon, h);
        }
        return lifted != null ? withShadow(lifted) : null;
    }

    private static final class Api33 {
        private static Bitmap monochrome(AppRepo.App app, int side, boolean mayReload) {
            int size = Math.round(side * 0.86f);
            if (size < 16) return null;
            Drawable icon = app.icon();
            Drawable layer = monochromeLayer(icon);
            if (layer == null && mayReload && icon instanceof BitmapDrawable && app.iconAt >= 0) {
                layer = monochromeLayer(app.originalIcon());
            }
            if (layer == null) return null;

            Drawable.ConstantState state = layer.getConstantState();
            Drawable copy = state != null ? state.newDrawable().mutate() : layer;
            Bitmap mark = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(mark);
            synchronized (copy) {
                Rect bounds = copy.copyBounds();
                try {
                    copy.setBounds(0, 0, size, size);
                    copy.draw(canvas);
                    // some apps draw theirs tiny in a wide margin: bring it up to the size of the rest
                    Rect ink = ink(mark);
                    if (ink != null) {
                        float grow = Math.min(2.6f, size * 0.66f / Math.max(ink.width(), ink.height()));
                        if (grow > 1.08f) {
                            mark.eraseColor(0);
                            // magnified, not given larger bounds: layers with fixed insets don't grow with theirs
                            canvas.save();
                            canvas.translate(size / 2f - ink.exactCenterX() * grow, size / 2f - ink.exactCenterY() * grow);
                            canvas.scale(grow, grow);
                            copy.draw(canvas);
                            canvas.restore();
                        }
                    }
                } finally {
                    copy.setBounds(bounds);
                }
            }
            canvas.drawColor(0xFF000000 | MARK, PorterDuff.Mode.SRC_IN);
            return mark;
        }

        /** Where the mark has been drawn, or null if nowhere. */
        private static Rect ink(Bitmap mark) {
            int w = mark.getWidth(), h = mark.getHeight();
            int[] px = new int[w * h];
            mark.getPixels(px, 0, w, 0, 0, w, h);
            int l = w, t = h, r = -1, b = -1;
            for (int i = 0; i < px.length; i++) {
                if (px[i] >>> 24 < 24) continue;
                int x = i % w, y = i / w;
                l = Math.min(l, x);
                r = Math.max(r, x);
                t = Math.min(t, y);
                b = y;
            }
            return r < 0 ? null : new Rect(l, t, r + 1, b + 1);
        }

        private static Drawable monochromeLayer(Drawable icon) {
            // The package manager can wrap an icon or put a badge over its first layer.
            for (int depth = 0; icon != null && depth < 8; depth++) {
                if (icon instanceof AdaptiveIconDrawable) return ((AdaptiveIconDrawable) icon).getMonochrome();
                if (icon instanceof DrawableWrapper) icon = ((DrawableWrapper) icon).getDrawable();
                else if (icon instanceof LayerDrawable && ((LayerDrawable) icon).getNumberOfLayers() > 0) {
                    icon = ((LayerDrawable) icon).getDrawable(0);
                } else {
                    Drawable current = icon.getCurrent();
                    if (current == icon) break;
                    icon = current;
                }
            }
            return null;
        }
    }

    /**
     * The mark over a faint, soft shadow of itself, baked in once: it keeps the white legible where
     * the glass is pale (a bright sky, or a pane lit by focus) and costs nothing to draw.
     */
    private static Bitmap withShadow(Bitmap mark) {
        Paint blur = new Paint(Paint.ANTI_ALIAS_FLAG);
        blur.setMaskFilter(new BlurMaskFilter(Ui.dpf(2.5f), BlurMaskFilter.Blur.NORMAL));
        int[] off = new int[2];
        Bitmap shadow = mark.extractAlpha(blur, off);
        Bitmap out = Bitmap.createBitmap(mark.getWidth(), mark.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColor(0x30000000);
        c.drawBitmap(shadow, off[0], off[1] + Ui.dpf(1), p);
        c.drawBitmap(mark, 0, 0, null);
        shadow.recycle();
        mark.recycle();
        return out;
    }

    /**
     * A banner's mark: its ground keyed out (see {@link #key}). Null when the banner is a photograph
     * (a busy edge) or nothing on it makes a clean mark.
     */
    private static Bitmap lift(Drawable d, int w, int h) {
        if (w < 16 || h < 16) return null;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        banner(new Canvas(b), d, w, h, false);
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        // a flat or graded ground changes slowly from one border pixel to the next; a photograph doesn't
        long step = 0;
        int steps = 0;
        for (int x = 1; x < w; x++) {
            step += colorStep(px[x], px[x - 1]) + colorStep(px[(h - 1) * w + x], px[(h - 1) * w + x - 1]);
            steps += 2;
        }
        for (int y = 1; y < h; y++) {
            step += colorStep(px[y * w], px[(y - 1) * w]) + colorStep(px[y * w + w - 1], px[(y - 1) * w + w - 1]);
            steps += 2;
        }
        if (step / (double) steps > 14.0) {
            b.recycle();
            return null;
        }
        int[] out = key(px, w, 1, 1, w - 2, h - 2);
        if (out == null) {
            b.recycle();
            return null;
        }
        b.setPixels(out, 0, w, 0, 0, w, h);
        return b;
    }

    /**
     * An icon's mark, for an app whose banner gave none: a glyph standing on transparency (Kodi) as
     * its silhouette; a badge's symbol keyed off its ground, flat or graded (JioHotstar's star); a dark
     * badge with light lettering as a white badge with the lettering cut out of it (Sony LIV). Null
     * for the rest, which keep their colours. Square; the caller centres it.
     */
    private static Bitmap liftIcon(Drawable d, int h) {
        int s = Math.round(h * 0.86f);
        if (s < 16) return null;
        Drawable copy = d.getConstantState() != null ? d.getConstantState().newDrawable().mutate() : d;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        copy.setBounds(0, 0, s, s);
        copy.draw(new Canvas(b));
        int[] px = new int[s * s];
        b.getPixels(px, 0, s, 0, 0, s, s);
        // the opaque shape's bounds, and how much of them it fills: a badge (square, squircle or disc,
        // padded or not) fills most of them; a glyph standing on transparency, much less
        int l = s, t = s, rt = -1, bm = -1, opaque = 0;
        for (int y = 0; y < s; y++) {
            for (int x = 0; x < s; x++) {
                if ((px[y * s + x] >>> 24) <= 128) continue;
                opaque++;
                l = Math.min(l, x);
                rt = Math.max(rt, x);
                t = Math.min(t, y);
                bm = Math.max(bm, y);
            }
        }
        if (opaque == 0) {
            b.recycle();
            return null;
        }
        float fill = opaque / (float) ((rt - l + 1) * (bm - t + 1)), size;
        if (fill < 0.7f) {
            // a glyph: its silhouette, with any near-black detail cut out of it
            for (int i = 0; i < px.length; i++) {
                int p = px[i];
                float a = (p >>> 24) / 255f * smooth((Math.max(r(p), Math.max(g(p), bl(p))) / 255f - 0.08f) / 0.27f);
                px[i] = a <= 0f ? 0 : (Math.round(a * 248) << 24) | MARK;
            }
            size = 0.6f;
        } else {
            // a badge: its ground sampled on a frame well inside the shape, clear of rounded corners
            int ix = Math.max(2, Math.round((rt - l) * 0.16f)), iy = Math.max(2, Math.round((bm - t) * 0.16f));
            int x0 = l + ix, y0 = t + iy, x1 = rt - ix, y1 = bm - iy;
            if (x1 - x0 < 8 || y1 - y0 < 8) {
                b.recycle();
                return null;
            }
            int[] keyed = key(px, s, x0, y0, x1, y1);
            if (keyed != null) {
                px = keyed;
                size = 0.86f;
            } else {
                float ground = 0f;
                for (int x = x0; x <= x1; x++) ground += luma(px[y0 * s + x]) + luma(px[y1 * s + x]);
                if (ground / (2 * (x1 - x0 + 1)) >= 0.22f) {
                    b.recycle();
                    return null;
                }
                // a dark badge with light lettering: the badge in white, the lettering cut out of it,
                // its corners rounded (some badges are drawn square and leave that to the launcher)
                float rr = Math.min(rt - l, bm - t) * 0.22f;
                for (int i = 0; i < px.length; i++) {
                    int p = px[i], x = i % s, y = i / s;
                    float dx = Math.max(0f, Math.max(l + rr - x, x - (rt - rr))), dy = Math.max(0f, Math.max(t + rr - y, y - (bm - rr)));
                    float corner = Ui.clamp(rr - (float) Math.sqrt(dx * dx + dy * dy) + 0.5f, 0f, 1f);
                    float a = corner * (p >>> 24) / 255f * (1f - smooth((luma(p) - 0.32f) / 0.4f));
                    px[i] = a <= 0f ? 0 : (Math.round(a * 248) << 24) | MARK;
                }
                size = 0.62f;
            }
        }
        b.setPixels(px, 0, s, 0, 0, s, s);
        int out = Math.round(h * size);
        if (out == s) return b;
        Bitmap scaled = Bitmap.createScaledBitmap(b, out, out, true);
        if (scaled != b) b.recycle();
        return scaled;
    }

    /**
     * Keys the ground out of the frame (x0, y0)-(x1, y1) of {@code px}, {@code w} wide: one flat colour
     * or a smooth gradient, carried in from the frame's edges (a Coons patch). What differs from it
     * becomes the ivory mark, its opacity following how much it differs, so lettering keeps its soft
     * edges; outside the frame, nothing. Null when what's left is no logo: too little or too much of
     * it, running off the edge, or a soft wash (a swoosh keyed off a gradient) instead of a clean shape.
     */
    private static int[] key(int[] px, int w, int x0, int y0, int x1, int y1) {
        int c00 = px[y0 * w + x0], c10 = px[y0 * w + x1], c01 = px[y1 * w + x0], c11 = px[y1 * w + x1];
        int[] out = new int[px.length];
        int kept = 0, soft = 0, edge = 0;
        for (int y = y0; y <= y1; y++) {
            float v = (y - y0) / (float) Math.max(1, y1 - y0);
            int left = px[y * w + x0], right = px[y * w + x1];
            for (int x = x0; x <= x1; x++) {
                float u = (x - x0) / (float) Math.max(1, x1 - x0);
                float k00 = (1 - u) * (1 - v), k10 = u * (1 - v), k01 = (1 - u) * v, k11 = u * v;
                int top = px[y0 * w + x], bot = px[y1 * w + x], p = px[y * w + x];
                int dr = r(p) - clampByte((1 - u) * r(left) + u * r(right) + (1 - v) * r(top) + v * r(bot)
                        - (k00 * r(c00) + k10 * r(c10) + k01 * r(c01) + k11 * r(c11)));
                int dg = g(p) - clampByte((1 - u) * g(left) + u * g(right) + (1 - v) * g(top) + v * g(bot)
                        - (k00 * g(c00) + k10 * g(c10) + k01 * g(c01) + k11 * g(c11)));
                int db = bl(p) - clampByte((1 - u) * bl(left) + u * bl(right) + (1 - v) * bl(top) + v * bl(bot)
                        - (k00 * bl(c00) + k10 * bl(c10) + k01 * bl(c01) + k11 * bl(c11)));
                float a = smooth((float) (Math.sqrt(dr * dr + dg * dg + db * db) - 36) / 58f) * (p >>> 24) / 255f;
                if (a <= 0f) continue;
                if (a > 0.5f) {
                    kept++;
                    if (x < x0 + 3 || x > x1 - 3 || y < y0 + 3 || y > y1 - 3) edge++;
                }
                if (a > 0.3f && a < 0.7f) soft++;
                out[y * w + x] = (Math.round(a * 248) << 24) | MARK;
            }
        }
        float cover = kept / (float) ((x1 - x0 + 1) * (y1 - y0 + 1));
        if (cover < 0.008f || cover > 0.55f || edge > (x1 - x0 + y1 - y0) * 0.45f || soft > kept * 0.14f) return null;
        // a busy picture keys into specks, lone pixels with hardly a neighbour: no logo, so no mark
        int specks = 0;
        for (int y = y0 + 1; y < y1; y++) {
            for (int x = x0 + 1; x < x1; x++) {
                if ((out[y * w + x] >>> 24) <= 124) continue;
                int near = ((out[y * w + x - 1] >>> 24) > 124 ? 1 : 0) + ((out[y * w + x + 1] >>> 24) > 124 ? 1 : 0)
                        + ((out[(y - 1) * w + x] >>> 24) > 124 ? 1 : 0) + ((out[(y + 1) * w + x] >>> 24) > 124 ? 1 : 0);
                if (near <= 1) specks++;
            }
        }
        return specks > kept * 0.06f ? null : out;
    }

    private static float smooth(float x) {
        if (x <= 0f) return 0f;
        if (x >= 1f) return 1f;
        return x * x * (3 - 2 * x);
    }

    private static float luma(int c) {
        return (0.2126f * r(c) + 0.7152f * g(c) + 0.0722f * bl(c)) / 255f;
    }

    private static int r(int c) { return (c >> 16) & 255; }
    private static int g(int c) { return (c >> 8) & 255; }
    private static int bl(int c) { return c & 255; }
    private static int clampByte(float v) { return Math.max(0, Math.min(255, Math.round(v))); }
    private static int colorStep(int a, int b) {
        return (Math.abs(r(a) - r(b)) + Math.abs(g(a) - g(b)) + Math.abs(bl(a) - bl(b))) / 3;
    }

    /** Watch's colour: the light its tile casts, and the one its Top Shelf's cards are tinted in. */
    static final int WATCH = 0xFFFF7A45;

    /**
     * Watch's tile, Aura's own: an ember's light out of the dark at one corner, a play mark in a
     * ring, its name, and {@code tag} (BETA) at the top right. Opaque, so it costs a frame no more than an app's banner does.
     */
    static Painter watch(String label, String tag) {
        return (c, w, h) -> {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            p.setShader(new LinearGradient(0, 0, w, h, 0xFF2B1410, 0xFF0B0A0E, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(new android.graphics.RadialGradient(w * 0.92f, h * 0.05f, w * 0.85f,
                    new int[]{Ui.withAlpha(WATCH, 0xC8), Ui.withAlpha(0xFFE0453A, 0x50), 0x00000000}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            // the play mark in its ring, top left where an input's glyph sits
            float r = h * 0.155f;
            playMark(c, p, w * 0.09f + r, h * 0.22f + r, r, Math.max(1.5f, h * 0.022f));
            android.text.TextPaint t = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
            t.setTypeface(Ui.heavy);
            t.setTextSize(h * 0.2f);
            t.setColor(0xFFFFFFFF);
            t.setLetterSpacing(-0.02f);
            CharSequence text = android.text.TextUtils.ellipsize(label != null ? label : "", t, w * 0.82f,
                    android.text.TextUtils.TruncateAt.END);
            c.drawText(text, 0, text.length(), w * 0.09f, h * 0.80f, t);
            // what it still is (BETA), top right where a live input says LIVE: clear glass, not a colour
            tag(c, tag, w, h, 0x33FFFFFF);
        };
    }

    /** A tile's tag at its top right (LIVE, BETA): white capitals on a capsule of {@code fill}. */
    private static void tag(Canvas c, String word, int w, int h, int fill) {
        if (word == null) word = "";
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setTypeface(Ui.bold);
        t.setTextSize(h * 0.085f);
        t.setLetterSpacing(0.18f);
        float trail = word.length() > 0 ? t.getLetterSpacing() * t.getTextSize() : 0f;
        float visW = Math.max(0f, t.measureText(word) - trail);
        float ph = h * 0.15f, pw = visW + h * 0.16f, px = w - pw - w * 0.06f, py = h * 0.1f;
        t.setColor(fill);
        c.drawRoundRect(px, py, px + pw, py + ph, ph / 2f, ph / 2f, t);
        t.setColor(0xFFFFFFFF);
        Paint.FontMetrics fm = t.getFontMetrics();
        c.drawText(word, px + (pw - visW) / 2f, py + (ph - fm.ascent - fm.descent) / 2f, t);
    }

    /** Watch's mark: a white play triangle in a ring {@code r} across its radius, centred on ({@code cx}, {@code cy}). Leaves {@code p} filling. */
    static void playMark(Canvas c, Paint p, float cx, float cy, float r, float stroke) {
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        p.setColor(0xE6FFFFFF);
        c.drawCircle(cx, cy, r, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        android.graphics.Path tri = new android.graphics.Path();
        tri.moveTo(cx - r * 0.30f, cy - r * 0.46f);
        tri.lineTo(cx + r * 0.50f, cy);
        tri.lineTo(cx - r * 0.30f, cy + r * 0.46f);
        tri.close();
        c.drawPath(tri, p);
    }

    /** The quiet light of each kind of source: a console's blue, a box's teal, a computer's violet. */
    static int inputTone(int glyph) {
        if (glyph == R.drawable.ic_console) return 0xFF4F7BFF;
        if (glyph == R.drawable.ic_box) return 0xFF3FC9BA;
        if (glyph == R.drawable.ic_laptop) return 0xFF9384FF;
        if (glyph == R.drawable.ic_soundbar) return 0xFFFF9A6A;
        if (glyph == R.drawable.ic_antenna) return 0xFF5AB8F0;
        if (glyph == R.drawable.ic_av) return 0xFFF2B95A;
        return 0xFF6E9CF0;
    }

    /**
     * A live source (HDMI 1, a PS5, a set-top box) as a tile of its own, as solid as the apps beside it:
     * a deep wash of its kind's colour with a soft light at the top right and its glyph set large and
     * faint in the corner, the glyph again in a small disc, its name, and a red dot that says it's live.
     */
    static Painter input(Context ctx, String label, int glyph) {
        int tone = inputTone(glyph);
        return (c, w, h) -> {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            p.setShader(new LinearGradient(0, 0, w, h, Ui.mix(0xFF12141A, tone, 0.34f), 0xFF0A0B0F, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(new android.graphics.RadialGradient(w * 0.9f, h * 0.02f, w * 0.8f,
                    new int[]{Ui.withAlpha(tone, 0x8C), Ui.withAlpha(tone, 0x26), 0x00000000}, new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            // the glyph again, large and faint, half off the bottom right: depth, not a second picture
            Drawable big = ctx.getDrawable(glyph).mutate();
            big.setTint(0xFFFFFFFF);
            big.setAlpha(0x0F);
            int bs = Math.round(h * 0.95f), bx = Math.round(w - bs * 0.78f), by = Math.round(h - bs * 0.72f);
            big.setBounds(bx, by, bx + bs, by + bs);
            big.draw(c);
            // the glyph in a disc of its own light, top left
            float r = h * 0.155f, cx = w * 0.09f + r, cy = h * 0.22f + r;
            p.setColor(Ui.withAlpha(tone, 0x40));
            c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, h * 0.008f));
            p.setColor(Ui.withAlpha(Ui.mix(tone, 0xFFFFFFFF, 0.5f), 0x66));
            c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.FILL);
            Drawable d = ctx.getDrawable(glyph).mutate();
            d.setTint(0xFFFFFFFF);
            int s = Math.round(r * 1.15f);
            d.setBounds(Math.round(cx - s / 2f), Math.round(cy - s / 2f), Math.round(cx + s / 2f), Math.round(cy + s / 2f));
            d.draw(c);
            android.text.TextPaint t = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
            t.setTypeface(Ui.heavy);
            t.setTextSize(h * 0.19f);
            t.setColor(0xFFFFFFFF);
            t.setLetterSpacing(-0.02f);
            CharSequence text = android.text.TextUtils.ellipsize(label != null ? label : "", t, w * 0.82f,
                    android.text.TextUtils.TruncateAt.END);
            c.drawText(text, 0, text.length(), w * 0.09f, h * 0.80f, t);
            // LIVE, top right: a red dot with a soft halo and the word, no loud capsule
            android.text.TextPaint k = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
            k.setTypeface(Ui.bold);
            k.setTextSize(h * 0.075f);
            k.setLetterSpacing(0.16f);
            k.setColor(0xD9FFFFFF);
            String word = Words.get(R.string.live);
            if (word == null) word = "";
            float trail = word.length() > 0 ? k.getLetterSpacing() * k.getTextSize() : 0f;
            float ww = Math.max(0f, k.measureText(word) - trail), dot = h * 0.032f;
            float right = w - w * 0.07f, base = h * 0.215f, mid = base - k.getTextSize() * 0.36f;
            c.drawText(word, right - ww, base, k);
            float dx = right - ww - h * 0.05f - dot;
            p.setColor(0x40FF3B4E);
            c.drawCircle(dx, mid, dot * 2.1f, p);
            p.setColor(0xFFFF3B4E);
            c.drawCircle(dx, mid, dot, p);
        };
    }

    private static void banner(Canvas c, Drawable d, int w, int h) {
        banner(c, d, w, h, true);
    }

    private static void banner(Canvas c, Drawable d, int w, int h, boolean preserve) {
        c.drawColor(0xFF1E1C1A);
        Drawable copy = d.getConstantState() != null ? d.getConstantState().newDrawable().mutate() : d;
        int iw = copy.getIntrinsicWidth(), ih = copy.getIntrinsicHeight();
        if (iw > 0 && ih > 0) {
            // Preserve the entire native TV banner on non-standard grid spans. Extend just
            // its edge colours into the side gutters rather than zooming through the lettering.
            float sx = w / (float) iw, sy = h / (float) ih;
            boolean fit = preserve && Math.max(sx, sy) > Math.min(sx, sy) * 1.13f;
            if (fit && copy instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) copy).getBitmap();
                if (b != null && !b.isRecycled()) {
                    float scale = Math.min(w / (float) b.getWidth(), h / (float) b.getHeight());
                    BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    Matrix m = new Matrix();
                    m.setScale(scale, scale);
                    m.postTranslate((w - b.getWidth() * scale) / 2f, (h - b.getHeight() * scale) / 2f);
                    shader.setLocalMatrix(m);
                    Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
                    paint.setShader(shader);
                    c.drawRect(0, 0, w, h, paint);
                    return;
                }
            }
            float s = fit ? Math.min(sx, sy) : Math.max(sx, sy);
            int dw = Math.round(iw * s), dh = Math.round(ih * s);
            copy.setBounds((w - dw) / 2, (h - dh) / 2, (w - dw) / 2 + dw, (h - dh) / 2 + dh);
        } else {
            copy.setBounds(0, 0, w, h);
        }
        copy.draw(c);
    }

    private static void icon(Canvas c, AppRepo.App app, int span, int w, int h) {
        int color = app.color;
        Drawable icon = app.icon();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, w * 0.6f, h, Ui.mix(color, 0xFF000000, 0.35f), Ui.mix(color, 0xFF000000, 0.8f),
                Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        if (span != HomeGrid.SMALL || icon == null) {
            new AppLogo(app, span, icon).paint(c, w, h);
        } else {
            AppLogo.drawIcon(c, icon, w, h);
        }
    }
}

package app.aura.home;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;

/** The identity layer only. The card supplies its surface and paints this once on the tile worker. */
final class AppLogo implements Tiles.Painter {
    private final AppRepo.App app;
    private final Tiles.Painter logo;
    private final int span, color;
    private final boolean adaptive;
    private final boolean nativeIcon;

    AppLogo(AppRepo.App app, int span, Drawable icon) {
        this.app = app;
        this.span = span;
        this.logo = icon == null ? null : (c, w, h) -> drawIcon(c, icon, w, h);
        this.color = 0;
        this.adaptive = false;
        this.nativeIcon = true;
    }

    static void drawIcon(Canvas c, Drawable icon, int w, int h) {
        Drawable copy = icon.getConstantState() != null ? icon.getConstantState().newDrawable().mutate() : icon;
        int size = Math.round(Math.min(w, h) * .58f);
        copy.setBounds((w - size) / 2, (h - size) / 2, (w + size) / 2, (h + size) / 2);
        copy.draw(c);
    }

    AppLogo(AppRepo.App app, int span, boolean aurora, boolean adaptive) {
        this.app = app;
        this.span = span;
        nativeIcon = false;
        logo = GlassAppMark.forPackage(app.pkg);
        color = aurora ? AuroraTiles.accent(app) : 0;
        this.adaptive = adaptive && Build.VERSION.SDK_INT >= 33;
    }

    @Override public void paint(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return;
        String name = TextUtils.isEmpty(app.label) ? app.pkg : app.label;
        // a mark lifted from the app's own TV banner has its name in it already
        boolean lettering = logo instanceof GlassAppMark.Lettering || !nativeIcon && logo == null && app.hasBanner();
        // A live tile can reuse a large card's painter in a short header. Keep that a mark alone.
        boolean stack = span == HomeGrid.LARGE && w < h * 2.15f;
        boolean row = span == HomeGrid.WIDE && w > h * 2.15f;
        if (lettering || (!stack && !row) || TextUtils.isEmpty(name)) {
            if (!symbol(c, w, h) && !TextUtils.isEmpty(name)) {
                TextPaint p = type(name, h * .24f);
                caption(c, name, p, w * .5f, h * .5f, w * .82f);
            }
            return;
        }

        TextPaint p = type(name, h * (row ? .36f : .16f));
        float side = h * (row ? .91f : .65f);
        float gap = h * .07f;
        float max = row ? w * .86f - side - gap : w * .8f;
        String label = fit(name, p, max);
        float width = p.measureText(label);
        // Centre the group as a whole. A narrow N needs less room than the play button.
        float slot = side * (netflix() ? .58f : youtube() ? .94f : .82f);
        float x = row ? (w - width - gap - slot) / 2f : w * .5f;
        int save = c.save();
        boolean drawn;
        try {
            c.translate(row ? x + (slot - side) / 2 : x - side / 2, row ? (h - side) / 2 : h * .045f);
            drawn = symbol(c, Math.round(side), Math.round(side));
        } finally {
            c.restoreToCount(save);
        }
        if (!drawn) {
            caption(c, name, p, w * .5f, h * .5f, w * .82f);
        } else {
            float cx = row ? x + slot + gap + width * .5f : x;
            text(c, label, p, cx, row ? h * .5f : h * .755f);
        }
    }

    boolean youtube() {
        return "com.google.android.youtube.tv".equals(app.pkg) || "com.amazon.firetv.youtube".equals(app.pkg)
                || "com.google.android.youtube".equals(app.pkg);
    }

    boolean vlc() {
        return "org.videolan.vlc".equals(app.pkg);
    }

    boolean prime() {
        return "com.amazon.amazonvideo.livingroom".equals(app.pkg)
                || "com.amazon.avod".equals(app.pkg) || "com.amazon.avod.thirdpartyclient".equals(app.pkg);
    }

    boolean hotstar() {
        return "in.startv.hotstar".equals(app.pkg) || "in.startv.hotstartvonly".equals(app.pkg);
    }

    boolean netflix() {
        return "com.netflix.ninja".equals(app.pkg) || "com.netflix.mediaclient".equals(app.pkg);
    }

    private TextPaint type(String name, float size) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFCFBF8);
        p.setTextAlign(Paint.Align.CENTER);
        if (youtube() && "YouTube".equals(name)) {
            p.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            p.setLetterSpacing(-.045f);
            size *= 1.2f;
        } else {
            p.setTypeface(Ui.bold);
            if ("Spotify".equals(name)) p.setLetterSpacing(-.045f);
        }
        p.setTextSize(size);
        return p;
    }

    private static String fit(String name, TextPaint p, float max) {
        float width = p.measureText(name);
        if (width <= max) return name;
        p.setTextSize(p.getTextSize() * Math.max(.72f, max / width));
        return TextUtils.ellipsize(name, p, max, TextUtils.TruncateAt.END).toString();
    }

    private static void caption(Canvas c, String name, TextPaint p, float x, float y, float max) {
        text(c, fit(name, p, max), p, x, y);
    }

    private static void text(Canvas c, String label, TextPaint p, float x, float y) {
        c.drawText(label, x, y - (p.ascent() + p.descent()) * .5f, p);
    }

    private boolean symbol(Canvas c, int w, int h) {
        if (nativeIcon && logo == null) return false;
        if (logo == null) {
            // TV banners are 16:9. Lifting one directly into a square clips both ends of the name.
            int mh = w == h ? h : Math.min(h, Math.round(w * 9 / 16f));
            int mw = Math.min(w, Math.round(mh * 16 / 9f));
            int save = c.save();
            try {
                c.translate((w - mw) / 2f, (h - mh) / 2f);
                return mh >= 2 && Tiles.mark(c, app, mw, mh, adaptive);
            } finally {
                c.restoreToCount(save);
            }
        }
        int side = Math.min(w, h);
        if (logo instanceof GlassAppMark.Lettering) {
            // A virtual square lets wide lettering use the available width without stretching it.
            float limit = hotstar() ? 1.89f : prime() ? 1.65f : 1.18f;
            side = Math.round(Math.min(w * .82f, h * limit));
        } else if (youtube()) {
            side = Math.round(Math.min(w * 1.07f, h * 1.14f));
        } else if (logo instanceof GlassAppMark.Symbol) {
            side = Math.round(side * 1.04f);
        }
        int save = c.save();
        try {
            c.translate((w - side) / 2f, (h - side) / 2f);
            if (color != 0 && logo instanceof GlassAppMark.Symbol) {
                AuroraTiles.drawSymbol(c, (GlassAppMark.Symbol) logo, side, side, color, this);
            } else {
                logo.paint(c, side, side);
            }
        } finally {
            c.restoreToCount(save);
        }
        return true;
    }
}

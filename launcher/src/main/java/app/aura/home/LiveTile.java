package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;

/**
 * Living Bento tile artwork (2x2 Large apps, 2x1 Wide smart apps, and inline Continue / Stack /
 * Today widgets). Immutable snapshot painted on the same background queue as plain app tiles.
 */
final class LiveTile implements Tiles.Painter {
    final Tiles.Painter base;
    private final Tiles.Painter floatingMark;
    private final String kicker, title, sub;
    private final int accent, percent;
    private final Bitmap art;

    LiveTile(Tiles.Painter base, String kicker, String title, String sub, int accent, float progress) {
        this(base, null, kicker, title, sub, accent, progress, null);
    }

    LiveTile(Tiles.Painter base, String kicker, String title, String sub, int accent, float progress, Bitmap art) {
        this(base, null, kicker, title, sub, accent, progress, art);
    }

    LiveTile(Tiles.Painter base, Tiles.Painter floatingMark, String kicker, String title, String sub,
             int accent, float progress, Bitmap art) {
        this.base = base;
        this.floatingMark = floatingMark;
        this.art = art;
        this.kicker = clean(kicker);
        this.title = clean(title);
        this.sub = clean(sub);
        this.accent = accent;
        percent = Math.round(Ui.clamp(progress, 0f, 1f) * 100);
    }

    private static String clean(String text) {
        return text == null ? "" : text.replace('\n', ' ').trim();
    }

    boolean sameAs(Tiles.Painter old) {
        if (!(old instanceof LiveTile)) return false;
        LiveTile t = (LiveTile) old;
        // An app card owns a fixed base. An inline stack can switch sources with identical text.
        if (base == null && t.floatingMark != floatingMark) return false;
        return t.base == base && (t.floatingMark == null) == (floatingMark == null) && t.art == art
                && t.accent == accent && t.percent == percent
                && kicker.equals(t.kicker) && title.equals(t.title) && sub.equals(t.sub);
    }

    String spoken() {
        return kicker + "  " + title + "  " + sub;
    }

    /**
     * Its card in the widgets' page, half the width it's drawn for: the picture or the app's mark, and
     * one line. Shrunk as it is, its smaller lines ran into each other.
     */
    Tiles.Painter small() {
        return (c, w, h) -> {
            TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setShader(Tiles.brand(accent | 0xFF000000, h));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            boolean pictured = hasArt();
            if (pictured) NewsTile.cover(art, c, 0, 0, w, h, p);
            else if (floatingMark != null) {
                int mw = Math.round(w * 0.62f), mh = Math.round(h * 0.52f), save = c.save();
                c.translate((w - mw) / 2f, h * 0.10f);
                c.clipRect(0, 0, mw, mh);
                floatingMark.paint(c, mw, mh);
                c.restoreToCount(save);
            }
            p.setShader(new LinearGradient(0, h * 0.40f, 0, h, 0x00000000, pictured ? 0xCC0B0E16 : 0x660B0E16, Shader.TileMode.CLAMP));
            c.drawRect(0, h * 0.40f, w, h, p);
            p.setShader(null);
            float pad = h * 0.13f;
            p.setTypeface(Ui.semibold);
            p.setColor(0xFFFFFFFF);
            line(c, p, title.isEmpty() ? kicker : title, pad, h - pad, h * 0.145f, w - pad * 2);
        };
    }

    private boolean hasArt() {
        return art != null && !art.isRecycled() && art.getWidth() > 0 && art.getHeight() > 0
                && (android.os.Build.VERSION.SDK_INT < 26 || art.getConfig() != Bitmap.Config.HARDWARE);
    }

    @Override
    public void paint(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return;
        boolean tall = h > w * .46f;
        boolean pictured = hasArt();
        int tone = accent | 0xFF000000;

        if (base == null && floatingMark != null) {
            paintMarkedWidget(c, w, h, tone, tall);
        } else if (base != null && tall) {
            paintLargeApp(c, w, h, tone, pictured);
        } else if (base != null) {
            paintWideSmartApp(c, w, h, tone);
        } else if (pictured && !tall) {
            paintCompactContinue2x1(c, w, h, tone);
        } else if (pictured) {
            paintHeroContinue2x2(c, w, h);
        } else {
            paintTextWidget(c, w, h, tone, tall);
        }
    }

    /** 2x2 Large Living App Tile: dimmed show still (when present), floating brand mark, RESUME pill, progress bar. */
    private void paintLargeApp(Canvas c, int w, int h, int tone, boolean pictured) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        if (pictured) {
            drawCoverBitmap(c, art, 0f, 0f, w, h, p);
            p.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{Ui.withAlpha(Ui.mix(0xFF1A1622, tone, 0.14f), 0x86),
                              Ui.withAlpha(Ui.mix(0xFF15131E, tone, 0.10f), 0xB8),
                              0xEE101119},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
        } else {
            p.setShader(AuroraTiles.surface(w, h, tone));
            c.drawRect(0, 0, w, h, p);
            p.setShader(new LinearGradient(0, 0, 0, h * 0.40f, 0x10FFF8F0, 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.40f, p);
            p.setShader(null);
        }

        // Brand mark occupying the upper atmospheric canvas
        int markTop = Math.round(h * 0.20f);
        int markH = Math.round(h * 0.49f);
        if (floatingMark != null) {
            int save = c.save();
            c.translate(0f, markTop);
            floatingMark.paint(c, w, markH);
            c.restoreToCount(save);
        } else {
            int top = Math.round(h * 0.56f);
            int save = c.save();
            c.clipRect(0, 0, w, top);
            base.paint(c, w, top);
            c.restoreToCount(save);
            p.setShader(new LinearGradient(0, top * 0.62f, 0, top, 0x00000000, 0xAA101119, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, top, p);
            p.setShader(null);
        }

        // Top-left frosted RESUME / kicker pill
        float pad = w * 0.052f;
        if (!kicker.isEmpty()) {
            drawPillBadge(c, kicker, pad, h * 0.060f, w * 0.034f, 0x3AFFFFFF);
        }

        // Subtle hairline divider separating logo canvas from resume shelf
        float divY = h * 0.728f;
        p.setColor(0x22FFFFFF);
        p.setStrokeWidth(Math.max(1f, h * 0.0025f));
        c.drawLine(pad, divY, w - pad, divY, p);

        // Frosted Play circle + crisp title + episode subtitle
        float playR = h * 0.058f;
        float playCx = pad + playR;
        float playCy = h * 0.838f;
        drawPlayCircle(c, playCx, playCy, playR, 0x26FFFFFF, 0x64FFFFFF, 0xFFFFFAF5);

        float textX = playCx + playR + w * 0.028f;
        float room = w - textX - pad;
        p.setTypeface(Ui.semibold);
        p.setColor(0xFFFFFAF5);
        line(c, p, title, textX, h * 0.822f, w * 0.054f, room);
        if (!sub.isEmpty()) {
            p.setTypeface(Ui.medium);
            p.setColor(0xB8E5DDD6);
            line(c, p, sub, textX, h * 0.904f, w * 0.044f, room);
        }

        // Sleek brand-accented progress rail
        if (percent > 0) {
            drawProgressBar(c, pad, h * 0.946f, w - 2f * pad, Math.max(3f, h * 0.014f), 0x30FFFFFF, tone, percent / 100f);
        }
    }

    /** A slot for the app, and a separate reading area, including when the title changes. */
    private void paintMarkedWidget(Canvas c, int w, int h, int tone, boolean tall) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        // a widget's card has the app's colour, as the cards above the apps do
        p.setShader(base == null ? Tiles.brand(tone, h) : AuroraTiles.surface(w, h, tone));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        int mw = Math.round(w * (tall ? .8f : .35f));
        int mh = Math.round(h * (tall ? .43f : .84f));
        int save = c.save();
        try {
            c.translate(tall ? .1f * w : .02f * w, tall ? .06f * h : (h - mh) * .5f);
            c.clipRect(0, 0, mw, mh);
            floatingMark.paint(c, mw, mh);
        } finally {
            c.restoreToCount(save);
        }
        float x = w * (tall ? .07f : .39f);
        float room = w - x - w * .06f;
        boolean showKicker = !kicker.isEmpty() && (base == null || sub.isEmpty());
        if (showKicker) {
            p.setTypeface(Ui.medium);
            p.setColor(0xFFD1D5DF);
            line(c, p, kicker, x, h * (tall ? .57f : .28f), h * (tall ? .065f : .133f), room);
        }
        p.setTypeface(Ui.bold);
        p.setColor(0xFFFCFBF8);
        float baseline = tall ? .735f : showKicker ? .56f : sub.isEmpty() ? .55f : .445f;
        line(c, p, title, x, h * baseline, h * (tall ? .115f : .225f), room);
        if (!sub.isEmpty()) {
            p.setTypeface(Ui.medium);
            p.setColor(0xFFDDDFE6);
            line(c, p, sub, x, h * (tall ? .855f : showKicker ? .77f : .68f),
                    h * (tall ? .078f : .153f), room);
        }
        if (percent > 0) {
            drawProgressBar(c, x, h * (tall ? .925f : .868f), room, Math.max(2f, h * .024f),
                    0x40FFFFFF, Ui.mix(tone, 0xFFFFFFFF, .23f), percent / 100f);
        }
    }

    private void paintWideSmartApp(Canvas c, int w, int h, int tone) {
        if (floatingMark != null) {
            paintMarkedWidget(c, w, h, tone, false);
            return;
        }
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        base.paint(c, w, h);
        p.setShader(new LinearGradient(0, h * 0.62f, 0, h, 0x000D0F18, 0xD80D0F18, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.62f, w, h, p);
        p.setShader(null);

        String cue = buildWideCue();
        if (!cue.isEmpty()) {
            p.setTypeface(Ui.medium);
            p.setColor(0xD0EBE4DC);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(Math.min(h * 0.145f, w * 0.043f));
            float maxW = w * 0.86f;
            c.drawText(TextUtils.ellipsize(cue, p, maxW, TextUtils.TruncateAt.END).toString(),
                    w * 0.5f, h * 0.885f, p);
        }
    }

    private String buildWideCue() {
        if (!title.isEmpty() && !sub.isEmpty()) return title + " · " + sub;
        if (!title.isEmpty()) return kicker.isEmpty() ? title : kicker + " · " + title;
        return sub;
    }

    /** 2x1 Compact Inline Continue Watching: rounded thumbnail on left + crisp metadata & warm rail on right. */
    private void paintCompactContinue2x1(Canvas c, int w, int h, int tone) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(AuroraTiles.surface(w, h, tone));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, 0, 0, h * 0.40f, 0x10FFF8F0, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.40f, p);
        p.setShader(null);

        // Clean rounded thumbnail framed on the left
        float inset = h * 0.09f;
        float thumbW = w * 0.345f;
        float thumbH = h - inset * 2f;
        float rx = Math.max(8f, h * 0.09f);
        Path clip = new Path();
        clip.addRoundRect(new RectF(inset, inset, inset + thumbW, inset + thumbH), rx, rx, Path.Direction.CW);
        int save = c.save();
        c.clipPath(clip);
        drawCoverBitmap(c, art, inset, inset, thumbW, thumbH, p);
        c.restoreToCount(save);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Math.max(1f, h * 0.005f));
        border.setColor(0x34FFFFFF);
        c.drawRoundRect(new RectF(inset, inset, inset + thumbW, inset + thumbH), rx, rx, border);

        // Right text column
        float ix = inset + thumbW + w * 0.042f;
        float room = w - ix - inset * 1.4f;
        p.setTypeface(Ui.semibold);
        p.setColor(0xB8FFE2BC);
        line(c, p, kicker, ix, h * 0.27f, h * 0.10f, room);
        p.setColor(0xFFFFFAF5);
        line(c, p, title, ix, h * 0.49f, h * 0.155f, room);
        if (!sub.isEmpty()) {
            p.setTypeface(Ui.medium);
            p.setColor(0xB8E2DCD6);
            line(c, p, sub, ix, h * 0.66f, h * 0.12f, room);
        }
        if (percent > 0) {
            drawProgressBar(c, ix, h * 0.83f, room, Math.max(3f, h * 0.028f), 0x34FFFFFF, 0xFFFFD49E, percent / 100f);
        }
    }

    /** 2x2 Hero Inline Continue Watching: full-bleed still (top-right clear), frosted pill, warm play circle. */
    private void paintHeroContinue2x2(Canvas c, int w, int h) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        drawCoverBitmap(c, art, 0f, 0f, w, h, p);

        // Smooth bottom cinema scrim only — upper photo remains vivid and clear
        p.setShader(new LinearGradient(0, h * 0.35f, 0, h,
                new int[]{0x000A0C14, 0x700B0E18, 0xE60B0E18},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.35f, w, h, p);
        p.setShader(null);

        float pad = w * 0.052f;
        if (!kicker.isEmpty()) {
            drawPillBadge(c, kicker, pad, h * 0.056f, w * 0.034f, 0x580D121E);
        }

        float playR = h * 0.068f;
        float playCx = pad + playR;
        float playCy = h * 0.805f;
        drawPlayCircle(c, playCx, playCy, playR, 0xF0FFFAF5, 0x00000000, 0xFF141622);

        float textX = playCx + playR + w * 0.032f;
        float room = w - textX - pad;
        p.setTypeface(Ui.semibold);
        p.setColor(0xFFFFFAF5);
        line(c, p, title, textX, h * 0.798f, w * 0.062f, room);
        if (!sub.isEmpty()) {
            p.setTypeface(Ui.medium);
            p.setColor(0xCCE8E2DC);
            line(c, p, sub, textX, h * 0.874f, w * 0.046f, room);
        }
        if (percent > 0) {
            drawProgressBar(c, pad, h * 0.938f, w - 2f * pad, Math.max(3f, h * 0.014f), 0x36FFFFFF, 0xFFFFE0B8, percent / 100f);
        }
    }

    /** Plain inline text tile (Today / Quick Hub / Empty Stack) in Aura's unified smoked-obsidian aesthetic. */
    private void paintTextWidget(Canvas c, int w, int h, int tone, boolean tall) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(AuroraTiles.surface(w, h, tone));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, 0, 0, h * 0.42f, 0x10FFF8F0, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.42f, p);
        p.setShader(null);

        float x = w * 0.064f, room = w - 2f * x;
        p.setTypeface(Ui.semibold);
        // a line under the title, when it doesn't fit after it, needs the two above to move up
        p.setTextSize(w * 0.064f);
        float titled = p.measureText(title);
        p.setTypeface(Ui.medium);
        p.setTextSize(w * 0.040f);
        boolean under = !tall && !sub.isEmpty() && titled + w * 0.03f + p.measureText(sub) > room;
        p.setTypeface(Ui.semibold);
        p.setColor(Ui.mix(0xFFFFFAF5, tone, 0.36f));
        line(c, p, kicker, x, h * (tall ? 0.19f : under ? 0.27f : 0.34f), w * 0.042f, room);
        p.setColor(0xFFFFFAF5);
        line(c, p, title, x, h * (tall ? 0.56f : under ? 0.57f : 0.68f), w * (tall ? 0.082f : 0.064f), room);
        if (!sub.isEmpty()) {
            float after = x + Math.min(room, p.measureText(title)) + w * 0.03f;
            p.setTypeface(Ui.medium);
            p.setColor(0xC8E6E0DC);
            if (tall) line(c, p, sub, x, h * 0.72f, w * 0.046f, room);
            else {
                p.setTextSize(w * 0.040f);
                if (!under) c.drawText(sub, after, h * 0.68f, p);
                else line(c, p, sub, x, h * 0.80f, w * 0.038f, room);
            }
        }
        if (percent > 0) {
            drawProgressBar(c, x, h * 0.90f, room, Math.max(3f, h * 0.016f), 0x34FFFFFF, 0xFFFFD8A8, percent / 100f);
        }
    }

    private static void drawCoverBitmap(Canvas c, Bitmap src, float x, float y, float w, float h, Paint p) {
        int save = c.save();
        c.clipRect(x, y, x + w, y + h);
        float scale = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
        c.translate(x + (w - src.getWidth() * scale) * 0.5f, y + (h - src.getHeight() * scale) * 0.5f);
        c.scale(scale, scale);
        p.setShader(null);
        p.setFilterBitmap(true);
        c.drawBitmap(src, 0f, 0f, p);
        c.restoreToCount(save);
    }

    private static void drawPillBadge(Canvas c, String label, float x, float y, float textSize, int fillColor) {
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Ui.semibold);
        tp.setTextSize(textSize);
        tp.setColor(0xFFFFFAF5);
        float padH = textSize * 0.9f, h = textSize * 2.0f;
        float w = tp.measureText(label) + padH * 2f;
        RectF box = new RectF(x, y, x + w, y + h);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(fillColor);
        c.drawRoundRect(box, h * 0.5f, h * 0.5f, bg);
        bg.setStyle(Paint.Style.STROKE);
        bg.setStrokeWidth(Math.max(1f, textSize * 0.065f));
        bg.setColor(0x46FFFFFF);
        c.drawRoundRect(box, h * 0.5f, h * 0.5f, bg);
        c.drawText(label, x + padH, y + (h - tp.ascent() - tp.descent()) * 0.5f, tp);
    }

    private static void drawPlayCircle(Canvas c, float cx, float cy, float r, int fillCol, int strokeCol, int iconCol) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(fillCol);
        c.drawCircle(cx, cy, r, p);
        if ((strokeCol >>> 24) != 0) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, r * 0.05f));
            p.setColor(strokeCol);
            c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.FILL);
        }
        // Crisp geometric play triangle centered optically (+0.07r right)
        Path tri = new Path();
        float s = r * 0.42f;
        float ox = cx + r * 0.07f;
        tri.moveTo(ox - s * 0.65f, cy - s * 0.85f);
        tri.lineTo(ox + s * 0.95f, cy);
        tri.lineTo(ox - s * 0.65f, cy + s * 0.85f);
        tri.close();
        p.setColor(iconCol);
        c.drawPath(tri, p);
    }

    private static void drawProgressBar(Canvas c, float x, float y, float w, float h, int trackCol, int fillCol, float frac) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float r = h * 0.5f;
        p.setColor(trackCol);
        c.drawRoundRect(new RectF(x, y - r, x + w, y + r), r, r, p);
        p.setColor(fillCol);
        float fw = Math.max(h, w * Ui.clamp(frac, 0f, 1f));
        c.drawRoundRect(new RectF(x, y - r, x + fw, y + r), r, r, p);
    }

    private static void line(Canvas c, TextPaint p, String s, float x, float y, float size, float room) {
        p.setTextSize(size);
        if (p.measureText(s) > room) p.setTextSize(size * .85f);
        c.drawText(TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString(), x, y, p);
    }
}

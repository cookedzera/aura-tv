package app.aura.home;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * Inline Daylight tile matching Aura's velvety twilight-obsidian aesthetic and signature
 * tapered golden sunrise arc with pearl sun and fading twilight dots.
 */
final class SkyTile implements Tiles.Painter {
    final String phase, title, rise, set, temperature;
    final int tint, progress;

    SkyTile(String phase, String title, String rise, String set, String temperature, int tint, int progress) {
        this.phase = phase;
        this.title = title;
        this.rise = rise;
        this.set = set;
        this.temperature = temperature;
        this.tint = tint;
        this.progress = progress;
    }

    boolean sameAs(SkyTile other) {
        return progress == other.progress && tint == other.tint && phase.equals(other.phase)
                && title.equals(other.title) && rise.equals(other.rise) && set.equals(other.set)
                && temperature.equals(other.temperature);
    }

    @Override
    public void paint(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return;
        boolean tall = h > w * .46f;
        boolean night = progress < 0;
        int warm = night ? 0xFFB7C6FF : (tint | 0xFF000000);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

        // Unified twilight-obsidian surface matching Daylight widget & AuroraTiles
        p.setShader(AuroraTiles.surface(w, h, warm));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, 0, 0, h * 0.42f, 0x10FFF8F0, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.42f, p);

        float pad = w * .064f;
        float left = pad, right = w - pad;
        float bottom = h * (tall ? .75f : .68f);
        float arcH = h * (tall ? .25f : .28f);
        double angle = Math.PI * (night ? .72 : Ui.clamp(progress / 100f, 0f, 1f));
        float sx = (left + right) * .5f - (right - left) * .5f * (float) Math.cos(angle);
        float sy = bottom - arcH * (float) Math.sin(angle);

        // Soft warm atmospheric halo localized around the sun/moon orb
        p.setShader(new RadialGradient(sx, sy, w * .26f,
                Ui.withAlpha(warm, night ? 0x3A : 0x46), warm & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // Subtle luminous horizon baseline fading at edges
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(Math.max(1f, w * .003f));
        p.setShader(new LinearGradient(left, bottom, right, bottom,
                new int[]{0x00FFFFFF, 0x38FFFFFF, 0x38FFFFFF, 0x00FFFFFF},
                new float[]{0f, .12f, .88f, 1f}, Shader.TileMode.CLAMP));
        c.drawLine(left, bottom, right, bottom, p);
        p.setShader(null);

        // Delicate fading pearl dots along the unlit remainder of the arc
        RectF oval = new RectF(left, bottom - arcH, right, bottom + arcH);
        p.setStyle(Paint.Style.FILL);
        int startPct = night ? 0 : Math.max(0, Math.min(100, progress));
        for (int step = startPct + 8; step <= 96; step += 9) {
            double a = Math.PI * (step / 100.0);
            float dx = (left + right) * .5f - (right - left) * .5f * (float) Math.cos(a);
            float dy = bottom - arcH * (float) Math.sin(a);
            float fade = 1f - (step - startPct) / 115f;
            p.setColor(Ui.withAlpha(0xFFEAE4DC, Math.round(135 * Math.max(0.22f, fade))));
            c.drawCircle(dx, dy, Math.max(1f, w * .0045f * Math.max(0.6f, fade)), p);
        }

        // Lit golden sunrise arc up to current sun position
        if (!night && progress > 0) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.8f, w * .0075f));
            p.setShader(new LinearGradient(left, 0, right, 0, 0xFFEE9A52, 0xFFFFF0CE, Shader.TileMode.CLAMP));
            c.drawArc(oval, 180f, Ui.clamp(progress, 0, 100) * 1.8f, false, p);
            p.setShader(null);
        }

        // Sculpted pearl sun (or calm moon crescent at night)
        p.setStyle(Paint.Style.FILL);
        float orbR = Math.max(3.5f, w * (tall ? .020f : .016f));
        p.setShader(new RadialGradient(sx, sy, orbR * 2.8f,
                Ui.withAlpha(warm, 0x88), warm & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(sx, sy, orbR * 2.8f, p);
        p.setShader(null);
        p.setColor(night ? 0xFFE8EEFF : 0xFFFFF8E8);
        if (night) {
            Path moon = new Path(), bite = new Path();
            moon.addCircle(sx, sy, orbR * 1.25f, Path.Direction.CW);
            bite.addCircle(sx + orbR * .62f, sy - orbR * .42f, orbR * 1.05f, Path.Direction.CW);
            moon.op(bite, Path.Op.DIFFERENCE);
            c.drawPath(moon, p);
        } else c.drawCircle(sx, sy, orbR, p);

        // Header: temperature on left, warm phase/title cleanly balanced
        p.setTypeface(Ui.semibold);
        if (!temperature.isEmpty()) {
            p.setColor(0xFFFFFAF5);
            line(c, p, temperature, pad, h * (tall ? .22f : .31f), w * (tall ? .092f : .076f), w * .38f);
            p.setColor(warm);
            p.setTextAlign(Paint.Align.RIGHT);
            // the short tile has room for one: when the sun sets says more than the hour's name
            line(c, p, tall && !phase.isEmpty() || title.isEmpty() ? phase : title, right, h * (tall ? .20f : .29f), w * .047f, w * .56f);
            p.setTextAlign(Paint.Align.LEFT);
            if (tall && !title.isEmpty() && !title.equals(phase)) {
                p.setTypeface(Ui.medium);
                p.setColor(0xDCE8E2DC);
                line(c, p, title, pad, h * .34f, w * .048f, w - 2f * pad);
            }
        } else if (tall) {
            p.setColor(warm);
            line(c, p, phase, pad, h * .18f, w * .047f, w - 2f * pad);
            p.setColor(0xFFFFFAF5);
            line(c, p, title, pad, h * .34f, w * .078f, w - 2f * pad);
        } else {
            // side by side, clear of the arc
            p.setColor(0xFFFFFAF5);
            line(c, p, title, pad, h * .30f, w * .058f, w * .57f);
            p.setColor(warm);
            p.setTextAlign(Paint.Align.RIGHT);
            line(c, p, phase, right, h * .29f, w * .044f, w * .28f);
            p.setTextAlign(Paint.Align.LEFT);
        }

        // Clean sunrise & sunset time anchors along the floor
        p.setTypeface(Ui.medium);
        p.setColor(0xB8E2D8D2);
        line(c, p, rise, left, h * .89f, w * .044f, w * .44f);
        p.setTextAlign(Paint.Align.RIGHT);
        line(c, p, set, right, h * .89f, w * .044f, w * .44f);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private static void line(Canvas c, Paint p, String text, float x, float y, float size, float room) {
        if (text == null || text.isEmpty()) return;
        p.setTextSize(size);
        float width = p.measureText(text);
        if (width > room && width > 0f) p.setTextSize(size * room / width);
        c.drawText(text, x, y, p);
    }
}

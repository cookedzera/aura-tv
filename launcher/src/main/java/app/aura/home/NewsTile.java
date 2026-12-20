package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

/**
 * One story on the News widget. Small: the photograph, the headline over its foot. Wide: the words
 * beside the photograph, which melts into a tone taken from itself. Large: the photograph edge to
 * edge, like a front page. A story without one is set as type alone.
 */
final class NewsTile implements Tiles.Painter {
    final String place, title, by;
    final int at, count, span;
    final Bitmap photo;
    /** The photograph's own colour, dark enough for white words; what the words stand on. */
    private final int tone;

    NewsTile(String place, String title, String by, int at, int count, int span, Bitmap photo) {
        this.place = place == null ? "" : place.trim();
        this.title = title == null ? "" : title.trim();
        this.by = by == null ? "" : by.trim();
        this.at = at;
        this.count = count;
        this.span = span;
        this.photo = photo;
        tone = photo != null ? tone(photo) : 0xFF17203A;
    }

    boolean sameAs(Tiles.Painter other) {
        if (!(other instanceof NewsTile)) return false;
        NewsTile o = (NewsTile) other;
        return at == o.at && count == o.count && span == o.span && photo == o.photo
                && place.equals(o.place) && title.equals(o.title) && by.equals(o.by);
    }

    /** Another story's, not the same one a minute older. */
    boolean sameStory(Tiles.Painter other) {
        return other instanceof NewsTile && title.equals(((NewsTile) other).title);
    }

    String spoken() {
        return Words.get(R.string.widget_news) + ", " + place + ". " + title + ". " + by;
    }

    @Override
    public void paint(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        if (span == HomeGrid.LARGE) large(c, w, h, p, t);
        else if (span == HomeGrid.WIDE) wide(c, w, h, p, t);
        else small(c, w, h, p, t);
    }

    private void small(Canvas c, int w, int h, Paint p, TextPaint t) {
        float pad = h * 0.115f, room = w - pad * 2;
        if (photo != null) {
            cover(photo, c, 0, 0, w, h, p);
            foot(c, w, h, h * 0.02f, p);
        } else paper(c, w, h, p);
        Lines head = fit(t, title, room, h * 0.138f, h * 0.120f, 3);
        float byline = h * 0.092f, y = h - pad;
        line(c, t, by, pad, y, byline, room, 0xC7FFFFFF, Ui.medium);
        y -= byline * 1.45f;
        head.draw(c, t, pad, y, 0xFFFFFFFF);
        if (photo == null) line(c, t, place, pad, pad + byline, byline, room, 0xFFFFB38A, Ui.semibold);
    }

    private void wide(Canvas c, int w, int h, Paint p, TextPaint t) {
        float pad = h * 0.135f, room = w - pad * 2;
        if (photo != null) {
            float left = w - Math.max(h * 1.6f, w * 0.43f);
            p.setColor(tone);
            c.drawRect(0, 0, w, h, p);
            cover(photo, c, left, 0, w, h, p);
            // eased, so the photograph has no edge to see
            p.setShader(new LinearGradient(left - 1, 0, left + (w - left) * 0.62f, 0,
                    new int[]{tone, alpha(tone, 0.86f), alpha(tone, 0.42f), alpha(tone, 0.12f), alpha(tone, 0f)},
                    new float[]{0f, 0.22f, 0.55f, 0.80f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(left - 1, 0, w, h, p);
            // and a shade under the dots, whatever the photograph is like there
            p.setShader(new RadialGradient(w - pad, h, h * 1.05f, new int[]{0x99000000, 0x59000000, 0x00000000}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(left, 0, w, h, p);
            p.setShader(null);
            room = left + (w - left) * 0.16f - pad;
        } else paper(c, w, h, p);
        float small = h * 0.098f;
        line(c, t, place, pad, pad + small * 0.86f, small, room, 0xFFFFB38A, Ui.semibold);
        // large in two lines, else smaller in three: as tall as the room between the other two either way
        Lines head = fit(t, title, room, h * 0.160f, h * 0.146f, 2);
        if (!head.whole) head = fit(t, title, room, h * 0.125f, h * 0.122f, 3);
        float foot = h - pad, top = pad + small * 1.5f, bottom = foot - small * 1.35f;
        // the headline sits in the middle of what's left between the place and who wrote it
        head.draw(c, t, pad, bottom - Math.max(0, (bottom - top - head.height()) / 2f), 0xFFFFFFFF);
        line(c, t, by, pad, foot, small, room, 0xB8FFFFFF, Ui.medium);
        dots(c, w - pad, foot - small * 0.34f, h * 0.045f, p);
    }

    private void large(Canvas c, int w, int h, Paint p, TextPaint t) {
        float pad = h * 0.078f, room = w - pad * 2, small = h * 0.047f;
        if (photo != null) {
            cover(photo, c, 0, 0, w, h, p);
            foot(c, w, h, h * 0.26f, p);
            p.setShader(new LinearGradient(0, 0, 0, h * 0.34f, new int[]{0xA6000000, 0x66000000, 0x00000000}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.34f, p);
            p.setShader(null);
        } else paper(c, w, h, p);
        if (photo != null) t.setShadowLayer(h * 0.014f, 0, h * 0.004f, 0x80000000);
        line(c, t, place, pad, pad + small * 0.95f, small * 1.12f, room, 0xFFFFFFFF, Ui.semibold);
        t.clearShadowLayer();
        float y = h - pad;
        dots(c, w - pad, y - small * 0.36f, small * 0.42f, p);
        line(c, t, by, pad, y, small, room - count * small * 1.2f, 0xC7FFFFFF, Ui.medium);
        y -= small * 1.75f;
        fit(t, title, room, h * 0.086f, h * 0.070f, photo != null ? 3 : 5).draw(c, t, pad, y, 0xFFFFFFFF);
    }

    // ---- drawing ------------------------------------------------------------------------------

    /** The photograph filling this box, what's cut off taken mostly from below: faces are near the top. */
    static void cover(Bitmap photo, Canvas c, float l, float t, float r, float b, Paint p) {
        if (photo.isRecycled()) return;
        float s = Math.max((r - l) / photo.getWidth(), (b - t) / photo.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate(l + (r - l - photo.getWidth() * s) / 2f, t + (b - t - photo.getHeight() * s) * 0.28f);
        int save = c.save();
        c.clipRect(l, t, r, b);
        p.setColor(0xFFFFFFFF);
        c.drawBitmap(photo, m, p);
        c.restoreToCount(save);
    }

    /** The photograph darkening into its own tone toward the foot, from {@code from}. */
    private void foot(Canvas c, int w, int h, float from, Paint p) {
        p.setShader(new LinearGradient(0, from, 0, h,
                new int[]{alpha(tone, 0f), alpha(tone, 0.20f), alpha(tone, 0.64f), alpha(tone, 0.90f), alpha(tone, 0.96f)},
                new float[]{0f, 0.26f, 0.52f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, from, w, h, p);
        p.setShader(null);
    }

    /** Without a photograph: deep ink, with an ember of light off one corner. */
    static void paper(Canvas c, int w, int h, Paint p) {
        p.setShader(new LinearGradient(0, 0, w * 0.5f, h, 0xFF222B49, 0xFF0E1222, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w, 0, Math.max(w * 0.7f, h), 0x5CFF8A5C, 0x00FF8A5C, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    /** Which story of how many, ending at {@code right}. */
    private void dots(Canvas c, float right, float y, float d, Paint p) {
        if (count < 2) return;
        float step = d * 2.3f, x = right - d * 2.6f - (count - 1) * step;
        for (int i = 0; i < count; i++) {
            float wide = i == at ? d * 2.6f : d;
            p.setColor(i == at ? 0xFFFFFFFF : 0x66FFFFFF);
            c.drawRoundRect(new RectF(x, y - d / 2, x + wide, y + d / 2), d / 2, d / 2, p);
            x += wide + step - d;
        }
    }

    private static void line(Canvas c, TextPaint t, String s, float x, float base, float size, float room, int color, android.graphics.Typeface face) {
        if (s.isEmpty() || room <= 0) return;
        t.setTypeface(face);
        t.setTextSize(size);
        t.setColor(color);
        c.drawText(TextUtils.ellipsize(s, t, room, TextUtils.TruncateAt.END).toString(), x, base, t);
    }

    /** A headline broken into lines at one size. */
    private static final class Lines {
        final String[] text;
        final float size, step;
        final boolean whole;

        Lines(String[] text, float size, boolean whole) {
            this.text = text;
            this.whole = whole;
            this.size = size;
            step = size * 1.2f;
        }

        float height() {
            return text.length * step;
        }

        /** Its last line standing on {@code base}. */
        void draw(Canvas c, TextPaint t, float x, float base, int color) {
            t.setTypeface(Ui.semibold);
            t.setTextSize(size);
            t.setColor(color);
            for (int i = 0; i < text.length; i++) c.drawText(text[i], x, base - size * 0.18f - (text.length - 1 - i) * step, t);
        }
    }

    /** The largest size between {@code big} and {@code least} at which it's whole in {@code most} lines; cut short at the least. */
    private static Lines fit(TextPaint t, String s, float room, float big, float least, int most) {
        t.setTypeface(Ui.semibold);
        int width = Math.max(1, (int) room);
        for (float size = big; ; size -= (big - least) / 3f) {
            boolean last = size <= least * 1.01f || big <= least;
            t.setTextSize(last ? least : size);
            StaticLayout l = new StaticLayout(s, t, width, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
            int n = l.getLineCount();
            if (n > most && !last) continue;
            String[] out = new String[Math.min(n, most)];
            for (int i = 0; i < out.length; i++) {
                out[i] = i == most - 1 && n > most
                        ? TextUtils.ellipsize(s.substring(l.getLineStart(i)), t, room, TextUtils.TruncateAt.END).toString()
                        : s.substring(l.getLineStart(i), l.getLineEnd(i)).trim();
            }
            return new Lines(out, t.getTextSize(), n <= most);
        }
    }

    private static int alpha(int color, float a) {
        return (Math.round(255 * a) << 24) | color & 0xFFFFFF;
    }

    /** The colour the photograph has overall, as a deep shade of it. */
    static int tone(Bitmap b) {
        long r = 0, g = 0, bl = 0;
        int n = 0, stepX = Math.max(1, b.getWidth() / 12), stepY = Math.max(1, b.getHeight() / 8);
        for (int y = stepY / 2; y < b.getHeight(); y += stepY) {
            for (int x = stepX / 2; x < b.getWidth(); x += stepX) {
                int c = b.getPixel(x, y);
                r += c >> 16 & 255;
                g += c >> 8 & 255;
                bl += c & 255;
                n++;
            }
        }
        if (n == 0) return 0xFF10131D;
        float[] hsv = new float[3];
        android.graphics.Color.RGBToHSV((int) (r / n), (int) (g / n), (int) (bl / n), hsv);
        hsv[1] = Math.min(0.62f, hsv[1] * 1.35f);
        hsv[2] = Math.min(0.17f, 0.09f + hsv[2] * 0.12f);
        // a grey photograph still gives the night blue the rest of Home has
        return Ui.mix(0xFF131A2E, android.graphics.Color.HSVToColor(hsv), 0.35f + 0.45f * Math.min(1f, hsv[1] / 0.4f));
    }
}

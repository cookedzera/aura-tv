package app.aura.home;

import android.graphics.*;
import android.text.*;
import android.view.*;

import java.util.List;

/**
 * A single display list for the selection and its neighbours. Coordinates are on a 960 x 540 TV.
 */
final class ShowStage extends View {
    private static final int WHITE = 0xfff6f8ff, MUTED = 0xffb6c2d0, MINT = 0xff9de7d3;
    private final TextPaint ink = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();
    private final Path path = new Path();
    private final MyShows host;
    private static final int[] TINTS = {0xff365572, 0xff503b55, 0xff28544f, 0xff653d38};
    private final float[] stops = new float[6];
    private float scale, dx, dy;
    private final RectF manage = new RectF();
    private final RectF action = new RectF();
    private float startX, startY;
    final String[] labels = new String[5];

    ShowStage(MyShows activity) {
        super(activity);
        host = activity;
        setFocusable(true);
        setClickable(true);
        setOnClickListener(v -> host.select());
        setOnLongClickListener(
                v -> {
                    host.options();
                    return true;
                });
        // A three-stop gradient on a fresh window can compile a new GPU program
        // synchronously. Rasterise just the colour field (9 KiB) and let the
        // existing bitmap pipeline scale it. Text and posters stay full resolution.
        Bitmap field = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
        android.graphics.drawable.GradientDrawable wash =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                        new int[] {0xff203348, 0xff101b29, 0xff090e16});
        wash.setBounds(0, 0, field.getWidth(), field.getHeight());
        wash.draw(new Canvas(field));
        android.graphics.drawable.BitmapDrawable background =
                new android.graphics.drawable.BitmapDrawable(getResources(), field);
        background.setFilterBitmap(true);
        setBackground(background);
        for (int i = 0; i < 5; i++) labels[i] = activity.getString(MyShows.NAMES[i]);
    }

    private void font(float size, Typeface face, int color) {
        ink.setTypeface(face);
        ink.setColor(color);
        ink.setTextSize(size);
    }

    private void text(Canvas c, String value, float x, float y, float width) {
        if (TextUtils.isEmpty(value)) return;
        CharSequence s = TextUtils.ellipsize(value, ink, width, TextUtils.TruncateAt.END);
        c.drawText(s, 0, s.length(), x, y, ink);
    }

    private void round(Canvas c, float x, float y, float w, float h, float r, int color) {
        ink.setColor(color);
        c.drawRoundRect(x, y, x + w, y + h, r, r, ink);
    }

    private void line(Canvas c, float x, float y, float w, float progress) {
        if (progress <= 0f) return;
        round(c, x, y, w, 4, 2, 0x42ffffff);
        round(c, x, y, w * progress, 4, 2, MINT);
    }

    /** Only used for text that wraps. Layout is in the same logical units as the artwork. */
    @SuppressWarnings("deprecation")
    private void paragraph(
            Canvas c,
            String value,
            float x,
            float y,
            int width,
            int height,
            int size,
            int min,
            Typeface face,
            int color) {
        StaticLayout lines;
        int limit;
        do {
            font(size, face, color);
            lines =
                    new StaticLayout(
                            value, ink, width, Layout.Alignment.ALIGN_NORMAL, 1.04f, 0f, false);
            limit = Math.max(1, height / (int) Math.ceil(ink.getFontSpacing()));
        } while (lines.getHeight() > height && --size >= min);
        if (lines.getHeight() > height) {
            int count = Math.min(limit, lines.getLineCount());
            for (int i = 0; i < count; i++) {
                int end = i == count - 1 ? value.length() : lines.getLineEnd(i);
                text(
                        c,
                        value.substring(lines.getLineStart(i), end).trim(),
                        x,
                        y + lines.getLineBaseline(i),
                        width);
            }
        } else {
            c.save();
            c.translate(x, y);
            lines.draw(c);
            c.restore();
        }
    }

    private void poster(Canvas c, Shows.Entry e, float x, float y, float w, float h) {
        Bitmap b = host.pictures.get(e);
        boolean big = w > 150;
        float r = big ? 15 : 8;
        boolean missing = b == null || b.isRecycled();
        boolean landscape = !missing && b.getWidth() > b.getHeight();
        if (missing || landscape) {
            int tint = TINTS[e.key.hashCode() & 3];
            ink.setShader(
                    new LinearGradient(
                            x, y, x + w, y + h, tint, 0xff161f2b, Shader.TileMode.CLAMP));
            round(c, x, y, w, h, r, WHITE);
            ink.setShader(null);
            int margin = big ? 19 : 8;
            if (missing) {
                font(big ? 13 : 9, Ui.semibold, 0xbaffffff);
                text(
                        c,
                        host.getString(R.string.shows_name),
                        x + margin,
                        y + margin + (big ? 12 : 7),
                        w - 2 * margin);
            }
            float start = landscape ? h * .58f : h * .38f;
            paragraph(
                    c,
                    e.title,
                    x + margin,
                    y + start,
                    (int) w - margin * 2,
                    (int) (h - start) - margin,
                    big ? 31 : 14,
                    big ? 17 : 11,
                    Ui.bold,
                    WHITE);
            if (missing) return;
            h *= .52f;
        }
        box.set(x, y, x + w, y + h);
        c.save();
        path.reset();
        path.addRoundRect(box, r, r, Path.Direction.CW);
        c.clipPath(path);
        float fit = Math.max(w / b.getWidth(), h / b.getHeight());
        float bw = b.getWidth() * fit, bh = b.getHeight() * fit;
        ink.setColor(WHITE);
        box.set(x + (w - bw) / 2, y + (h - bh) / 2, x + (w + bw) / 2, y + (h + bh) / 2);
        c.drawBitmap(b, null, box, ink);
        c.restore();
    }

    private void header(Canvas c, int n) {
        font(25, Ui.bold, WHITE);
        text(c, host.getString(R.string.shows_name), 86, 55, 600);
        if (n > 0) {
            font(16, Ui.medium, MUTED);
            String count = n > 1 ? "‹    " + (host.at + 1) + "  /  " + n + "    ›" : "1  /  1";
            text(c, count, 906 - ink.measureText(count), 53, 130);
        }
        float size = 16;
        font(size, Ui.semibold, WHITE);
        float total = 0;
        for (String label : labels) total += ink.measureText(label);
        if (total > 760) size *= 760 / total;
        float x = 52;
        round(c, x, 110, 856, 1, 0, 0x22ffffff);
        for (int i = 0; i < labels.length; i++) {
            boolean active = i == host.page;
            boolean focus = active && host.tabs;
            font(size, Ui.semibold, focus ? 0xff0d202b : active ? MINT : MUTED);
            float w = ink.measureText(labels[i]);
            stops[i] = x - 11;
            if (focus) round(c, x - 10, 71, w + 20, 32, 16, WHITE);
            font(size, Ui.semibold, focus ? 0xff0d202b : active ? MINT : MUTED);
            text(c, labels[i], x, 93, w + 2);
            if (active && !focus) round(c, x, 108, w, 3, 1.5f, MINT);
            x += w + Math.min(34, (856 - Math.min(total, 760)) / 4);
        }
        stops[5] = x - 10;
    }

    private void caption(Canvas c, Shows.Entry e, float x, float y, float w) {
        font(16, Ui.semibold, MINT);
        text(c, e.subtitle, x, y, w);
        font(44, Ui.bold, WHITE);
        while (ink.measureText(e.title) > w && ink.getTextSize() > 27)
            ink.setTextSize(ink.getTextSize() - 1);
        boolean longName = ink.measureText(e.title) > w;
        if (longName) paragraph(c, e.title, x, y + 9, (int) w, 84, 32, 18, Ui.bold, WHITE);
        else text(c, e.title, x, y + 54, w);
        if (!longName && !TextUtils.isEmpty(e.episode)) {
            font(19, Ui.medium, MUTED);
            text(c, e.episode, x, y + 84, w);
        }
        line(c, x, y + 104, Math.min(355, w), e.progress);
        String call = host.verb();
        font(17, Ui.semibold, WHITE);
        String more = "↓  " + host.getString(R.string.settings_manage);
        boolean playable = host.canOpen();
        float icon = playable ? 42 : 20;
        float bw = Math.min(w - (playable ? 155 : 0), ink.measureText(call) + icon + 22);
        action.set(x, y + 132, x + bw, y + 178);
        manage.set(x + bw, y + 132, x + w, y + 178);
        boolean focused = !host.tabs && !host.details;
        round(c, x, y + 132, bw, 46, 23, focused ? WHITE : 0x25ffffff);
        font(17, Ui.semibold, focused ? 0xff122032 : WHITE);
        if (playable)
            text(
                    c,
                    e.open.getAction() != null && e.open.getAction().contains("SEARCH") ? "⌕" : "▶",
                    x + 19,
                    y + 161,
                    22);
        while (ink.measureText(call) > bw - icon - 14 && ink.getTextSize() > 14)
            ink.setTextSize(ink.getTextSize() - 1);
        text(c, call, x + icon, y + 161, bw - icon - 10);
        if (playable) {
            font(15, Ui.medium, MUTED);
            text(c, more, x + bw + 19, y + 161, w - bw - 18);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        scale = Math.min(getWidth() / 960f, getHeight() / 540f);
        if (scale <= 0f) return;
        dx = (getWidth() - 960 * scale) / 2;
        dy = (getHeight() - 540 * scale) / 2;
        c.save();
        c.translate(dx, dy);
        c.scale(scale, scale);
        List<Shows.Entry> rows = host.rows();
        int n = rows.size();
        header(c, n);
        if (n == 0) {
            if (host.ready()) {
                font(34, Ui.bold, WHITE);
                text(c, labels[host.page], 54, 218, 842);
                paragraph(c, host.emptyText(), 55, 244, 612, 91, 20, 16, Ui.regular, MUTED);
                font(17, Ui.semibold, WHITE);
                String label = host.emptyAction();
                float w = Math.min(740, ink.measureText(label) + 48);
                action.set(54, 351, 54 + w, 398);
                round(c, 54, 351, w, 47, 23, host.tabs ? 0x22ffffff : WHITE);
                font(17, Ui.semibold, host.tabs ? WHITE : 0xff142336);
                text(c, label, 78, 381, w - 40);
            }
        } else {
            Shows.Entry e = rows.get(host.at);
            poster(c, e, 52, 139, 238, 352);
            caption(c, e, 329, n == 1 ? 211 : 166, 571);
            int slots = Math.min(n, 7);
            for (int i = 1; i < slots; i++) {
                Shows.Entry next = rows.get((host.at + i) % n);
                float x = 329 + (i - 1) * 98;
                poster(c, next, x, 373, 82, 116);
                line(c, x, 496, 82, next.progress);
            }
        }
        if (host.ready() && (host.page == Shows.NEXT || host.page == Shows.TOGETHER)) {
            font(12, Ui.regular, 0xffaab6c7);
            text(
                    c,
                    host.getString(
                            host.page == Shows.NEXT
                                    ? R.string.shows_device
                                    : R.string.shows_shared_hint),
                    52,
                    523,
                    856);
        }
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (scale <= 0f) return false;
        float x = (event.getX() - dx) / scale, y = (event.getY() - dy) / scale;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            startX = x;
            startY = y;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            int n = host.rows().size();
            if (Math.abs(x - startX) > 48 && n > 1) host.move(x < startX ? 1 : -1);
            else if (y < 116 && startY < 116) {
                for (int i = 0; i < 5; i++) if (x >= stops[i] && x < stops[i + 1]) host.section(i);
            } else if (n > 1 && y > 360 && y < 505 && x >= 329) {
                int step = (int) ((x - 329) / 98) + 1;
                if (step < Math.min(7, n)) host.move(step);
            } else if (n > 0 && manage.contains(x, y)) host.options();
            else if (action.contains(x, y) || n > 0 && x < 295) {
                host.tabs = false;
                performClick();
            }
        }
        return true;
    }
}

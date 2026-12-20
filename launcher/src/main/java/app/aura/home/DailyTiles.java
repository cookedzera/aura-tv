package app.aura.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;

import java.util.Arrays;
import java.util.Calendar;

/**
 * Daily Bento grid widgets painted on Aura's background tile queue ({@link Tiles.Painter}):
 * <ul>
 *   <li>{@link AppsTile}: Apple App Library–style 2×2 mosaic + count; opens All Apps &amp; categories.</li>
 *   <li>{@link DateTile}: Tactile calendar day card (1×1) or day + live mini month grid (2×1).</li>
 *   <li>{@link AudioTile}: Interactive vinyl / Now Playing deck, falling back to Bluetooth audio &amp; battery when idle.</li>
 * </ul>
 */
final class DailyTiles {
    private DailyTiles() { }

    // ---- 1. All Apps & Categories (1x1 Small, 2x1 Wide) ----------------------------------------

    static final class AppsTile implements Tiles.Painter {
        final String kicker, title, sub;
        final int count, span;
        final int[] colors;
        final String[] letters;
        final Tiles.Painter[] marks;

        AppsTile(String kicker, String title, String sub, int count, int[] colors, String[] letters) {
            this(kicker, title, sub, count, -1, colors, letters);
        }

        AppsTile(String kicker, String title, String sub, int count, int span, int[] colors, String[] letters) {
            this(kicker, title, sub, count, span, colors, letters, null);
        }

        AppsTile(String kicker, String title, String sub, int count, int span, int[] colors, String[] letters,
                 Tiles.Painter[] marks) {
            this.marks = marks;
            this.kicker = clean(kicker);
            this.title = clean(title);
            this.sub = clean(sub);
            this.count = count;
            this.span = span;
            this.colors = colors != null ? colors : new int[0];
            this.letters = letters != null ? letters : new String[0];
        }

        boolean sameAs(Tiles.Painter other) {
            if (!(other instanceof AppsTile)) return false;
            AppsTile o = (AppsTile) other;
            return count == o.count && span == o.span && kicker.equals(o.kicker) && title.equals(o.title) && sub.equals(o.sub)
                    && Arrays.equals(colors, o.colors) && Arrays.equals(letters, o.letters)
                    && Arrays.equals(marks, o.marks);
        }

        String spoken() {
            return title + "  " + sub;
        }

        @Override
        public void paint(Canvas c, int w, int h) {
            if (w <= 0 || h <= 0) return;
            boolean wide = span >= 0 ? (span == HomeGrid.WIDE) : (w > h * 2.2f);
            int accent = colors.length > 0 ? (colors[0] | 0xFF000000) : 0xFF5C86D6;
            TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            drawSurface(c, w, h, accent, p);

            if (wide) {
                float pad = h * 0.13f;
                float cluster = h - pad * 2f;
                drawCluster(c, pad, pad, cluster, cluster, p);

                float tx = pad + cluster + w * 0.055f;
                float room = w - tx - pad * 1.15f;
                p.setTypeface(Ui.semibold);
                p.setColor(0xB8FFE2BC);
                drawFit(c, p, kicker, tx, h * 0.30f, h * 0.105f, room);
                p.setColor(0xFFFFFAF5);
                drawFit(c, p, title, tx, h * 0.56f, h * 0.21f, room);
                p.setTypeface(Ui.medium);
                p.setColor(0xB8E2DCD6);
                drawFit(c, p, sub, tx, h * 0.78f, h * 0.135f, room);
            } else {
                // 1x1 Small bento: crisp 2x2 App Library cluster on left + count/title on right
                float pad = h * 0.125f;
                float cluster = h - pad * 2f;
                drawCluster(c, pad, pad, cluster, cluster, p);

                float tx = pad + cluster + w * 0.065f;
                float room = w - tx - pad * 0.85f;
                p.setTypeface(Ui.bold);
                p.setColor(0xFFFFFAF5);
                drawFit(c, p, String.valueOf(count), tx, h * 0.48f, h * 0.30f, room);
                p.setTypeface(Ui.semibold);
                p.setColor(0xD8E8E2DC);
                drawFit(c, p, title, tx, h * 0.74f, h * 0.135f, room);
            }
        }

        private void drawCluster(Canvas c, float l, float t, float cw, float ch, TextPaint p) {
            float rad = Math.max(8f, cw * 0.18f);
            p.setShader(null);
            p.setColor(0x1EFFFFFF);
            c.drawRoundRect(new RectF(l, t, l + cw, t + ch), rad, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, cw * 0.015f));
            p.setColor(0x2EFFFFFF);
            c.drawRoundRect(new RectF(l, t, l + cw, t + ch), rad, rad, p);
            p.setStyle(Paint.Style.FILL);

            float in = cw * 0.10f;
            float gap = cw * 0.08f;
            float cell = (cw - in * 2f - gap) * 0.5f;
            float cRad = Math.max(4f, cell * 0.28f);
            int[] fallback = {0xFFE50914, 0xFF1E88E5, 0xFF2EB872, 0xFFF2A63B};
            for (int idx = 0; idx < 4; idx++) {
                float x = l + in + (idx % 2) * (cell + gap);
                float y = t + in + (idx / 2) * (cell + gap);
                // Apple App Library signature: bottom-right cell renders as a 2x2 micro-grid when > 4 apps exist
                if (idx == 3 && count > 4) {
                    float mg = cell * 0.14f;
                    float ms = (cell - mg) * 0.5f;
                    float mr = Math.max(2f, ms * 0.34f);
                    for (int m = 0; m < 4; m++) {
                        float mx = x + (m % 2) * (ms + mg);
                        float my = y + (m / 2) * (ms + mg);
                        int mt = m < colors.length ? (colors[(m + 3) % colors.length] | 0xFF000000) : fallback[m];
                        p.setColor(Ui.mix(mt, 0xFFFFFFFF, 0.18f));
                        c.drawRoundRect(new RectF(mx, my, mx + ms, my + ms), mr, mr, p);
                    }
                    continue;
                }
                int tone = idx < colors.length ? (colors[idx] | 0xFF000000) : fallback[idx];
                Tiles.Painter mark = marks != null && idx < marks.length ? marks[idx] : null;
                if (mark != null) tone = Ui.mix(tone, 0xFF0D0F18, .38f);
                p.setShader(new LinearGradient(x, y, x + cell, y + cell,
                        Ui.mix(tone, 0xFFFFFFFF, 0.16f), Ui.mix(tone, 0xFF0D0F18, 0.22f), Shader.TileMode.CLAMP));
                c.drawRoundRect(new RectF(x, y, x + cell, y + cell), cRad, cRad, p);
                p.setShader(null);
                String ch1 = idx < letters.length ? letters[idx] : "";
                if (mark != null) {
                    int save = c.save();
                    c.translate(x, y);
                    mark.paint(c, Math.round(cell), Math.round(cell));
                    c.restoreToCount(save);
                } else if (!ch1.isEmpty()) {
                    p.setTypeface(Ui.bold);
                    p.setColor(0xF2FFFFFF);
                    p.setTextAlign(Paint.Align.CENTER);
                    p.setTextSize(cell * 0.50f);
                    Paint.FontMetrics fm = p.getFontMetrics();
                    c.drawText(ch1, x + cell * 0.5f, y + cell * 0.5f - (fm.ascent + fm.descent) * 0.5f, p);
                    p.setTextAlign(Paint.Align.LEFT);
                }
            }
        }
    }

    // ---- 2. Date & Mini Monthly Calendar (1x1 Small, 2x1 Wide) ---------------------------------

    static final class DateTile implements Tiles.Painter {
        final String weekdayShort, weekdayFull, monthName, weekLabel, sleepPill;
        final int dayOfMonth, daysInMonth, firstWeekdayCol, year, span;
        /** The day a week starts on where you live (a {@link Calendar} constant). */
        final int weekStart;
        final String[] dayHeaders;

        DateTile(String weekdayShort, String weekdayFull, String monthName, String weekLabel, String sleepPill,
                 int dayOfMonth, int daysInMonth, int firstWeekdayCol, int year, String[] dayHeaders) {
            this(weekdayShort, weekdayFull, monthName, weekLabel, sleepPill,
                    dayOfMonth, daysInMonth, firstWeekdayCol, year, -1, dayHeaders);
        }

        DateTile(String weekdayShort, String weekdayFull, String monthName, String weekLabel, String sleepPill,
                 int dayOfMonth, int daysInMonth, int firstWeekdayCol, int year, int span, String[] dayHeaders) {
            this(weekdayShort, weekdayFull, monthName, weekLabel, sleepPill,
                    dayOfMonth, daysInMonth, firstWeekdayCol, year, span, dayHeaders, Calendar.MONDAY);
        }

        private DateTile(String weekdayShort, String weekdayFull, String monthName, String weekLabel, String sleepPill,
                 int dayOfMonth, int daysInMonth, int firstWeekdayCol, int year, int span, String[] dayHeaders, int weekStart) {
            this.weekdayShort = clean(weekdayShort);
            this.weekdayFull = clean(weekdayFull);
            this.monthName = clean(monthName);
            this.weekLabel = clean(weekLabel);
            this.sleepPill = clean(sleepPill);
            this.dayOfMonth = dayOfMonth;
            this.daysInMonth = daysInMonth;
            this.firstWeekdayCol = firstWeekdayCol;
            this.year = year;
            this.span = span;
            this.dayHeaders = dayHeaders;
            this.weekStart = weekStart;
        }

        static DateTile now(android.content.Context c) {
            return now(c, -1);
        }

        static DateTile now(android.content.Context c, int span) {
            Calendar cal = Calendar.getInstance();
            int day = cal.get(Calendar.DAY_OF_MONTH);
            int days = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
            int year = cal.get(Calendar.YEAR);
            int week = cal.get(Calendar.WEEK_OF_YEAR);
            Calendar first = (Calendar) cal.clone();
            first.set(Calendar.DAY_OF_MONTH, 1);
            int start = cal.getFirstDayOfWeek();
            int col = (first.get(Calendar.DAY_OF_WEEK) - start + 7) % 7;
            String wdShort = Words.date("EEE", cal.getTimeInMillis());
            String wdFull = Words.date("EEEE", cal.getTimeInMillis());
            String month = Words.date("MMMM", cal.getTimeInMillis());
            // the days' own letters in your language, from the day your week starts on
            String[] hdr = new String[7];
            java.text.SimpleDateFormat letter = new java.text.SimpleDateFormat("EEEEE", java.util.Locale.getDefault());
            Calendar d = (Calendar) first.clone();
            d.add(Calendar.DAY_OF_MONTH, -col);
            for (int i = 0; i < 7; i++) {
                String name = letter.format(d.getTime());
                hdr[i] = name.length() > 3 ? name.substring(0, 1) : name;
                d.add(Calendar.DAY_OF_MONTH, 1);
            }
            long left = Power.sleepLeftMs(c);
            String sleep = left > 0 ? c.getString(R.string.sleep_in_value, Words.minutes((int) Math.ceil(left / 60_000.0))) : "";
            return new DateTile(wdShort, wdFull, month, c.getString(R.string.widget_date_week, week), sleep,
                    day, days, col, year, span, hdr, start);
        }

        private boolean weekend(int col) {
            int day = (weekStart - 1 + col) % 7 + 1;
            return day == Calendar.SATURDAY || day == Calendar.SUNDAY;
        }

        boolean sameAs(Tiles.Painter other) {
            if (!(other instanceof DateTile)) return false;
            DateTile o = (DateTile) other;
            return dayOfMonth == o.dayOfMonth && daysInMonth == o.daysInMonth
                    && firstWeekdayCol == o.firstWeekdayCol && weekStart == o.weekStart && year == o.year && span == o.span
                    && weekdayShort.equals(o.weekdayShort) && monthName.equals(o.monthName)
                    && sleepPill.equals(o.sleepPill);
        }

        String spoken() {
            return weekdayFull + " " + dayOfMonth + " " + monthName + (sleepPill.isEmpty() ? "" : "  " + sleepPill);
        }

        @Override
        public void paint(Canvas c, int w, int h) {
            if (w <= 0 || h <= 0) return;
            boolean wide = span >= 0 ? (span == HomeGrid.WIDE) : (w > h * 2.2f);
            int coral = 0xFFFF6B57;
            TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            drawSurface(c, w, h, coral, p);

            if (!wide) {
                // 1x1 Small bento: Apple StandBy crisp calendar tile + quiet right-hand week pill
                float pad = w * 0.095f;
                float room = w - pad * 2f;
                float wdRoom = room;
                String pillText = sleepPill.isEmpty() ? weekLabel : sleepPill;
                if (!pillText.isEmpty()) {
                    p.setTypeface(Ui.semibold);
                    p.setTextSize(h * 0.11f);
                    float pw = Math.min(room * 0.44f, p.measureText(pillText) + h * 0.16f);
                    float ph = h * 0.21f;
                    float pl = w - pad - pw;
                    float pt = h * 0.12f;
                    wdRoom = Math.max(room * 0.35f, pl - pad - h * 0.08f);
                    p.setColor(sleepPill.isEmpty() ? 0x20FFFFFF : 0x38FF6B57);
                    c.drawRoundRect(new RectF(pl, pt, pl + pw, pt + ph), ph * 0.5f, ph * 0.5f, p);
                    p.setColor(sleepPill.isEmpty() ? 0xCCE8E2DC : 0xFFFFB2A6);
                    p.setTextAlign(Paint.Align.CENTER);
                    Paint.FontMetrics fm = p.getFontMetrics();
                    c.drawText(TextUtils.ellipsize(pillText, p, pw - h * 0.08f, TextUtils.TruncateAt.END).toString(),
                            pl + pw * 0.5f, pt + ph * 0.5f - (fm.ascent + fm.descent) * 0.5f, p);
                    p.setTextAlign(Paint.Align.LEFT);
                }

                p.setTypeface(Ui.bold);
                p.setColor(coral);
                p.setTextSize(h * 0.125f);
                String wdFull = Ui.sentence(weekdayFull);
                String wdShort = Ui.sentence(weekdayShort);
                String wdLabel = p.measureText(wdFull) <= wdRoom || wdShort.isEmpty() ? wdFull : wdShort;
                drawFit(c, p, wdLabel, pad, h * 0.26f, h * 0.125f, wdRoom);

                p.setTypeface(Ui.heavy);
                p.setColor(0xFFFFFAF5);
                drawFit(c, p, String.valueOf(dayOfMonth), pad, h * 0.69f, h * 0.47f, room * 0.72f);

                p.setTypeface(Ui.medium);
                p.setColor(0xC2E6DFD9);
                drawFit(c, p, monthName + " " + year, pad, h * 0.88f, h * 0.125f, room);
                return;
            }

            // 2x1 Wide bento: left hero date + right live mini monthly calendar grid
            float padX = w * 0.048f;
            float leftW = w * 0.36f;
            p.setTypeface(Ui.bold);
            p.setColor(coral);
            drawFit(c, p, Ui.sentence(weekdayFull), padX, h * 0.25f, h * 0.115f, leftW);

            p.setTypeface(Ui.heavy);
            p.setColor(0xFFFFFAF5);
            drawFit(c, p, String.valueOf(dayOfMonth), padX, h * 0.67f, h * 0.44f, leftW * 0.85f);

            p.setTypeface(Ui.medium);
            p.setColor(0xC2E6DFD9);
            String foot = sleepPill.isEmpty() ? monthName + " · " + weekLabel : sleepPill;
            drawFit(c, p, foot, padX, h * 0.87f, h * 0.115f, leftW);

            // Hairline vertical divider
            float divX = w * 0.44f;
            p.setColor(0x24FFFFFF);
            p.setStrokeWidth(Math.max(1f, w * 0.0025f));
            c.drawLine(divX, h * 0.13f, divX, h * 0.87f, p);

            // Mini calendar on the right
            float gridL = divX + w * 0.036f;
            float gridR = w - padX * 0.9f;
            float gridT = h * 0.11f;
            float gridB = h * 0.91f;
            float colW = (gridR - gridL) / 7f;
            int totalCells = firstWeekdayCol + daysInMonth;
            int weeks = Math.max(5, (totalCells + 6) / 7);
            float rowH = (gridB - gridT) / (weeks + 1f);

            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Ui.bold);
            p.setTextSize(Math.min(colW * 0.42f, rowH * 0.62f));
            Paint.FontMetrics hfm = p.getFontMetrics();
            float hOff = -(hfm.ascent + hfm.descent) * 0.5f;
            for (int col = 0; col < 7; col++) {
                p.setColor(weekend(col) ? 0xA8FF8C7A : 0x8CE8E2DC);
                c.drawText(dayHeaders[col], gridL + (col + 0.5f) * colW, gridT + rowH * 0.5f + hOff, p);
            }

            p.setTextSize(Math.min(colW * 0.44f, rowH * 0.64f));
            Paint.FontMetrics fm = p.getFontMetrics();
            float textOff = -(fm.ascent + fm.descent) * 0.5f;
            for (int d = 1; d <= daysInMonth; d++) {
                int idx = firstWeekdayCol + d - 1;
                int col = idx % 7;
                int row = idx / 7;
                float cx = gridL + (col + 0.5f) * colW;
                float cy = gridT + (row + 1.5f) * rowH;
                if (d == dayOfMonth) {
                    float r = Math.min(colW * 0.36f, rowH * 0.48f);
                    p.setColor(coral);
                    c.drawCircle(cx, cy, r, p);
                    p.setTypeface(Ui.bold);
                    p.setColor(0xFFFFFFFF);
                } else {
                    p.setTypeface(Ui.medium);
                    p.setColor(d < dayOfMonth ? 0x70D8D2CC : weekend(col) ? 0xCCFFD2C8 : 0xE2F5F0EA);
                }
                c.drawText(String.valueOf(d), cx, cy + textOff, p);
            }
            p.setTextAlign(Paint.Align.LEFT);
        }
    }

    // ---- 3. Interactive Vinyl / Audio & Bluetooth Deck (1x1, 2x1, 2x2) -------------------------

    static final class AudioTile implements Tiles.Painter {
        final String kicker, title, sub;
        final boolean hasMedia, playing;
        final int accent, percent, battery, span;
        final Bitmap art;

        AudioTile(String kicker, String title, String sub, boolean hasMedia, boolean playing,
                  int accent, float progress, int battery, Bitmap art) {
            this(kicker, title, sub, hasMedia, playing, accent, progress, battery, -1, art);
        }

        AudioTile(String kicker, String title, String sub, boolean hasMedia, boolean playing,
                  int accent, float progress, int battery, int span, Bitmap art) {
            this.kicker = clean(kicker);
            this.title = clean(title);
            this.sub = clean(sub);
            this.hasMedia = hasMedia;
            this.playing = playing;
            this.accent = accent;
            this.percent = Math.round(Ui.clamp(progress, 0f, 1f) * 100);
            this.battery = battery;
            this.span = span;
            this.art = art;
        }

        boolean sameAs(Tiles.Painter other) {
            if (!(other instanceof AudioTile)) return false;
            AudioTile o = (AudioTile) other;
            return hasMedia == o.hasMedia && playing == o.playing && accent == o.accent
                    && percent == o.percent && battery == o.battery && span == o.span && art == o.art
                    && kicker.equals(o.kicker) && title.equals(o.title) && sub.equals(o.sub);
        }

        String spoken() {
            return kicker + "  " + title + "  " + sub;
        }

        private boolean hasArt() {
            return art != null && !art.isRecycled() && art.getWidth() > 0 && art.getHeight() > 0
                    && (android.os.Build.VERSION.SDK_INT < 26 || art.getConfig() != Bitmap.Config.HARDWARE);
        }

        @Override
        public void paint(Canvas c, int w, int h) {
            if (w <= 0 || h <= 0) return;
            boolean tall = span >= 0 ? (span == HomeGrid.LARGE) : (h > w * 0.46f && h >= 180);
            boolean small = span >= 0 ? (span == HomeGrid.SMALL) : (!tall && w <= h * 2.2f);
            int tone = accent | 0xFF000000;
            TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            drawSurface(c, w, h, tone, p);

            if (hasMedia) {
                if (tall) paintLargeVinyl(c, w, h, tone, p);
                else if (small) paintSmallVinyl(c, w, h, tone, p);
                else paintWideVinyl(c, w, h, tone, p);
            } else {
                paintBluetoothIdle(c, w, h, tone, small, tall, p);
            }
        }

        private void paintSmallVinyl(Canvas c, int w, int h, int tone, TextPaint p) {
            float size = h * 0.68f;
            float pad = h * 0.12f;
            float sy = (h - size) * 0.5f;
            drawVinylSleeve(c, pad, sy, size, tone, p);
            float tx = pad + size * 1.24f + w * 0.03f;
            float room = Math.max(w * 0.30f, w - tx - pad * 0.8f);
            p.setTypeface(Ui.bold);
            p.setColor(playing ? 0xFF8FE3A6 : 0xFFFFD49E);
            drawFit(c, p, playing ? "▶" : "❚❚", tx, h * 0.33f, h * 0.17f, room);
            p.setTypeface(Ui.semibold);
            p.setColor(0xFFFFFAF5);
            drawFit(c, p, title, tx, h * 0.60f, h * 0.155f, room);
            if (!sub.isEmpty()) {
                p.setTypeface(Ui.medium);
                p.setColor(0xB8E2DCD6);
                drawFit(c, p, sub, tx, h * 0.80f, h * 0.12f, room);
            }
        }

        private void paintWideVinyl(Canvas c, int w, int h, int tone, TextPaint p) {
            float pad = h * 0.12f;
            float sleeve = h - pad * 2f;
            drawVinylSleeve(c, pad, pad, sleeve, tone, p);

            float tx = pad + sleeve * 1.32f + w * 0.042f;
            float room = w - tx - pad * 1.2f;
            p.setTypeface(Ui.semibold);
            p.setColor(playing ? 0xFF8FE3A6 : 0xFFFFD49E);
            drawFit(c, p, (playing ? "● " : "❚❚ ") + kicker,
                    tx, h * 0.27f, h * 0.10f, room);
            p.setColor(0xFFFFFAF5);
            drawFit(c, p, title, tx, h * 0.51f, h * 0.175f, room);
            if (!sub.isEmpty()) {
                p.setTypeface(Ui.medium);
                p.setColor(0xB8E2DCD6);
                drawFit(c, p, sub, tx, h * 0.69f, h * 0.125f, room);
            }
            if (percent > 0) {
                drawRail(c, tx, h * 0.83f, room, Math.max(3f, h * 0.032f), 0x30FFFFFF, playing ? 0xFF8FE3A6 : 0xFFFFD49E, percent / 100f, p);
            }
        }

        private void paintLargeVinyl(Canvas c, int w, int h, int tone, TextPaint p) {
            float pad = w * 0.06f;
            float sleeve = h * 0.48f;
            float slX = pad;
            float slY = h * 0.12f;
            drawVinylSleeve(c, slX, slY, sleeve, tone, p);

            p.setTypeface(Ui.semibold);
            p.setColor(playing ? 0xFF8FE3A6 : 0xFFFFD49E);
            drawFit(c, p, (playing ? "● " : "❚❚ ") + kicker,
                    pad, h * 0.72f, w * 0.036f, w - pad * 2f);
            p.setColor(0xFFFFFAF5);
            drawFit(c, p, title, pad, h * 0.82f, w * 0.062f, w - pad * 2f);
            if (!sub.isEmpty()) {
                p.setTypeface(Ui.medium);
                p.setColor(0xB8E2DCD6);
                drawFit(c, p, sub, pad, h * 0.90f, w * 0.044f, w - pad * 2f);
            }
            if (percent > 0) {
                drawRail(c, pad, h * 0.945f, w - pad * 2f, Math.max(3f, h * 0.015f), 0x30FFFFFF, playing ? 0xFF8FE3A6 : 0xFFFFD49E, percent / 100f, p);
            }
        }

        private void paintBluetoothIdle(Canvas c, int w, int h, int tone, boolean small, boolean tall, TextPaint p) {
            float pad = Math.min(w, h) * 0.12f;
            if (small) {
                float r = h * 0.30f;
                float cx = pad + r;
                float cy = h * 0.5f;
                drawBatteryRing(c, cx, cy, r, battery, tone, p);
                float tx = cx + r + w * 0.06f;
                float room = w - tx - pad * 0.8f;
                p.setTypeface(Ui.semibold);
                p.setColor(0xB89CC4FF);
                drawFit(c, p, kicker, tx, h * 0.34f, h * 0.11f, room);
                p.setColor(0xFFFFFAF5);
                p.setTextSize(h * 0.16f);
                // a name too long for one line takes the second line too, rather than being cut off
                int cut = p.measureText(title) > room ? title.lastIndexOf(' ', p.breakText(title, true, room, null)) : -1;
                drawFit(c, p, cut > 0 ? title.substring(0, cut) : title, tx, h * 0.59f, h * 0.16f, room);
                if (cut > 0) drawFit(c, p, title.substring(cut + 1), tx, h * 0.79f, h * 0.16f, room);
                else if (!sub.isEmpty()) {
                    p.setTypeface(Ui.medium);
                    p.setColor(0xB8E2DCD6);
                    drawFit(c, p, sub, tx, h * 0.80f, h * 0.12f, room);
                }
            } else {
                float r = Math.min(h * (tall ? 0.22f : 0.32f), w * 0.13f);
                float cx = pad + r + w * 0.02f;
                float cy = tall ? h * 0.36f : h * 0.50f;
                drawBatteryRing(c, cx, cy, r, battery, tone, p);
                float tx = tall ? pad : (cx + r + w * 0.055f);
                float room = w - tx - pad;
                float ky = tall ? h * 0.68f : h * 0.30f;
                float ty = tall ? h * 0.79f : h * 0.55f;
                float sy = tall ? h * 0.89f : h * 0.77f;
                p.setTypeface(Ui.semibold);
                p.setColor(battery >= 0 ? 0xFF8FE3A6 : 0xB89CC4FF);
                drawFit(c, p, kicker, tx, ky, h * (tall ? 0.06f : 0.105f), room);
                p.setColor(0xFFFFFAF5);
                drawFit(c, p, title, tx, ty, h * (tall ? 0.11f : 0.195f), room);
                if (!sub.isEmpty()) {
                    p.setTypeface(Ui.medium);
                    p.setColor(0xB8E2DCD6);
                    drawFit(c, p, sub, tx, sy, h * (tall ? 0.075f : 0.13f), room);
                }
            }
        }

        private void drawVinylSleeve(Canvas c, float l, float t, float size, int tone, TextPaint p) {
            // Grooved dark vinyl disc peeking out on the right side of the cover
            float discR = size * 0.45f;
            float discCx = l + size * 0.84f;
            float discCy = t + size * 0.50f;
            p.setShader(new RadialGradient(discCx, discCy, discR,
                    new int[]{0xFF1F222E, 0xFF11131B, 0xFF1E222E, 0xFF0C0E14},
                    new float[]{0f, 0.45f, 0.76f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(discCx, discCy, discR, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, size * 0.014f));
            p.setColor(0x28FFFFFF);
            c.drawCircle(discCx, discCy, discR * 0.72f, p);
            c.drawCircle(discCx, discCy, discR * 0.96f, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(tone);
            c.drawCircle(discCx, discCy, discR * 0.30f, p);
            p.setColor(0xFF0E1018);
            c.drawCircle(discCx, discCy, discR * 0.09f, p);

            // Rounded album sleeve in front
            float rad = Math.max(6f, size * 0.14f);
            RectF sleeveRect = new RectF(l, t, l + size, t + size);
            if (hasArt()) {
                Path clip = new Path();
                clip.addRoundRect(sleeveRect, rad, rad, Path.Direction.CW);
                int save = c.save();
                c.clipPath(clip);
                float sx = size / (float) art.getWidth(), sy = size / (float) art.getHeight();
                float sc = Math.max(sx, sy);
                float dw = art.getWidth() * sc, dh = art.getHeight() * sc;
                c.drawBitmap(art, null, new RectF(l + (size - dw) * 0.5f, t + (size - dh) * 0.5f,
                        l + (size + dw) * 0.5f, t + (size + dh) * 0.5f), p);
                c.restoreToCount(save);
            } else {
                p.setShader(new LinearGradient(l, t, l + size, t + size,
                        Ui.mix(tone, 0xFFFFFFFF, 0.22f), Ui.mix(tone, 0xFF0C0E18, 0.35f), Shader.TileMode.CLAMP));
                c.drawRoundRect(sleeveRect, rad, rad, p);
                p.setShader(null);
                p.setColor(0xCCFFFFFF);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Ui.bold);
                p.setTextSize(size * 0.42f);
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText("♪", l + size * 0.5f, t + size * 0.5f - (fm.ascent + fm.descent) * 0.5f, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, size * 0.018f));
            p.setColor(0x3DFFFFFF);
            c.drawRoundRect(sleeveRect, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }

        private void drawBatteryRing(Canvas c, float cx, float cy, float r, int pct, int tone, TextPaint p) {
            float stroke = Math.max(2.5f, r * 0.18f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(stroke);
            p.setColor(0x28FFFFFF);
            c.drawCircle(cx, cy, r, p);
            if (pct >= 0) {
                int ringColor = pct <= 20 ? 0xFFFF6B57 : 0xFF7BE0A8;
                p.setColor(ringColor);
                RectF oval = new RectF(cx - r, cy - r, cx + r, cy + r);
                c.drawArc(oval, -90f, Math.max(12f, 3.6f * Ui.clamp(pct, 0, 100)), false, p);
                p.setStyle(Paint.Style.FILL);
                p.setTypeface(Ui.bold);
                p.setColor(0xFFFFFAF5);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(r * 0.64f);
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText(pct + "%", cx, cy - (fm.ascent + fm.descent) * 0.5f, p);
                p.setTextAlign(Paint.Align.LEFT);
            } else {
                p.setColor(Ui.mix(tone, 0xFFFFFFFF, 0.35f));
                RectF oval = new RectF(cx - r, cy - r, cx + r, cy + r);
                c.drawArc(oval, -135f, 270f, false, p);
                p.setStyle(Paint.Style.FILL);
                p.setTypeface(Ui.bold);
                p.setColor(0xE6FFFFFF);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(r * 0.78f);
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText("♪", cx, cy - (fm.ascent + fm.descent) * 0.5f, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
        }
    }

    // ---- Shared surface & text helpers ---------------------------------------------------------

    private static void drawSurface(Canvas c, int w, int h, int accent, Paint p) {
        p.setShader(AuroraTiles.surface(w, h, accent));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, 0, 0, h * 0.44f, 0x14FFF8F0, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.44f, p);
        p.setShader(null);
    }

    private static void drawFit(Canvas c, TextPaint p, String text, float x, float y, float size, float maxW) {
        if (text == null || text.isEmpty() || maxW <= 0f) return;
        p.setTextSize(size);
        c.drawText(TextUtils.ellipsize(text, p, maxW, TextUtils.TruncateAt.END).toString(), x, y, p);
    }

    private static void drawRail(Canvas c, float x, float y, float w, float h, int bg, int fg, float frac, Paint p) {
        float r = h * 0.5f;
        p.setShader(null);
        p.setColor(bg);
        c.drawRoundRect(new RectF(x, y, x + w, y + h), r, r, p);
        float fill = Math.max(h, w * Ui.clamp(frac, 0f, 1f));
        p.setColor(fg);
        c.drawRoundRect(new RectF(x, y, x + fill, y + h), r, r, p);
    }

    private static String clean(String text) {
        return text == null ? "" : text.replace('\n', ' ').trim();
    }
}

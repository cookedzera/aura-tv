package app.aura.home;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The home screen being chosen, at its real size in the lower half of the welcome: this TV's own
 * apps in each look, under Aura's widgets or on the tvOS dock. Every part is painted once, off the
 * main thread, and after that only moves and fades. On the welcome's 960 x 540.
 */
final class WelcomeHome extends FrameLayout {
    static final TimeInterpolator GLIDE = new PathInterpolator(.22f, .76f, .19f, 1f);
    private static final float LEFT = 69, RIGHT = 891, GAP = 11.3f, TILE_W = (RIGHT - LEFT - 4 * GAP) / 5, TILE_H = 85.6f, TILE_Y = 408.5f;
    private static final float WIDGET_Y = 293, WIDGET_H = 102;
    private static final float DOCK_L = LEFT - 13.4f, DOCK_R = RIGHT + 13.4f, DOCK_Y = 394.5f, DOCK_H = 113.3f;

    private static final float NEWS_Y = 284, NEWS_H = 206, NEWS_GAP = 12, NEWS_W = (RIGHT - LEFT - 2 * NEWS_GAP) / 3;

    private final ImageView widgets, dock, news;
    private final FrameLayout rows;
    private final Map<String, ImageView> looks = new HashMap<>();
    private boolean on, tvos;
    /** Read by the painting thread too. */
    private volatile boolean gone;
    private String style = "";

    WelcomeHome(Context c) {
        super(c);
        setClipChildren(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        dock = part(this, DOCK_L, DOCK_Y, DOCK_R, DOCK_Y + DOCK_H);
        widgets = part(this, LEFT, WIDGET_Y, RIGHT, WIDGET_Y + WIDGET_H);
        news = part(this, LEFT, NEWS_Y, RIGHT, NEWS_Y + NEWS_H);
        rows = new FrameLayout(c);
        rows.setClipChildren(false);
        addView(rows, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        for (View v : new View[]{dock, widgets, news, rows}) v.setAlpha(0f);
        dock.setTranslationY(Ui.dpf(48));
        widgets.setTranslationY(Ui.dpf(48));
        news.setTranslationY(Ui.dpf(48));
        rows.setTranslationY(Ui.dpf(96));
    }

    private static ImageView part(FrameLayout in, float l, float t, float r, float b) {
        ImageView v = new ImageView(in.getContext());
        v.setScaleType(ImageView.ScaleType.FIT_XY);
        LayoutParams p = new LayoutParams(Ui.dp(r - l + 2), Ui.dp(b - t + 2));
        p.leftMargin = Ui.dp(l - 1);
        p.topMargin = Ui.dp(t - 1);
        in.addView(v, p);
        return v;
    }

    /** Paints everything, {@code first} look before the others; what's ready shows as soon as it's wanted. */
    void paint(Bitmap photo, Bitmap soft, List<AppRepo.App> apps, List<String> styles, boolean updated) {
        final Context c = getContext();
        final float k = Math.min(2f, c.getResources().getDisplayMetrics().widthPixels / 960f);
        new Thread(() -> {
            try {
                if (updated) {
                    final Bitmap n = new Painter(c, photo, soft, k, LEFT, NEWS_Y, RIGHT, NEWS_Y + NEWS_H).news(apps);
                    post(() -> news.setImageBitmap(n));
                }
                for (int i = 0; i < styles.size() && !gone; i++) {
                    final String s = styles.get(i);
                    final Bitmap b = new Painter(c, photo, soft, k, LEFT, TILE_Y, RIGHT, TILE_Y + TILE_H).tiles(apps, s);
                    post(() -> {
                        if (gone) return;
                        ImageView v = part(rows, LEFT, TILE_Y, RIGHT, TILE_Y + TILE_H);
                        v.setImageBitmap(b);
                        v.setAlpha(s.equals(style) ? 1f : 0f);
                        looks.put(s, v);
                    });
                    if (i > 0) continue;
                    final Bitmap w = new Painter(c, photo, soft, k, LEFT, WIDGET_Y, RIGHT, WIDGET_Y + WIDGET_H).widgets();
                    final Bitmap d = new Painter(c, photo, soft, k, DOCK_L, DOCK_Y, DOCK_R, DOCK_Y + DOCK_H).dock();
                    post(() -> {
                        widgets.setImageBitmap(w);
                        dock.setImageBitmap(d);
                    });
                }
            } catch (RuntimeException | OutOfMemoryError e) {
                // the choices work without their picture
                Trouble.caught("welcome preview", e);
            }
        }, "welcome-home").start();
    }

    void show(boolean on, boolean tvos, String style) {
        if (!style.equals(this.style)) {
            this.style = style;
            for (Map.Entry<String, ImageView> e : looks.entrySet()) {
                e.getValue().animate().alpha(e.getKey().equals(style) ? 1f : 0f).setDuration(Ui.calm() ? 0 : 350).setInterpolator(Ui.SOFT).start();
            }
        }
        if (on == this.on && tvos == this.tvos) return;
        this.on = on;
        this.tvos = tvos;
        move(rows, on, 96, 1f);
        move(widgets, on && !tvos, 48, .97f);
        move(dock, on && tvos, 48, .97f);
    }

    /** What's new, for someone who has just updated. */
    void news(boolean on) {
        if (on != news.getAlpha() > 0f || on) move(news, on, 48, .97f);
    }

    private static void move(View v, boolean in, float away, float small) {
        float s = in ? 1f : small;
        v.animate().alpha(in ? 1f : 0f).translationY(in ? 0f : Ui.dpf(away)).scaleX(s).scaleY(s)
                .setDuration(Ui.calm() ? 0 : in ? 690 : 360).setInterpolator(GLIDE).start();
    }

    @Override
    protected void onDetachedFromWindow() {
        gone = true;
        super.onDetachedFromWindow();
    }

    /** Draws one part of the screen, at the places everything has on the whole of it. */
    private static final class Painter {
        private final Context ctx;
        private final Bitmap photo, soft, out;
        private final Canvas c;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final TextPaint words = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Painter(Context ctx, Bitmap photo, Bitmap soft, float k, float l, float t, float rt, float b) {
            this.ctx = ctx;
            this.photo = photo;
            this.soft = soft;
            out = Bitmap.createBitmap(Math.round((rt - l + 2) * k), Math.round((b - t + 2) * k), Bitmap.Config.ARGB_8888);
            c = new Canvas(out);
            c.scale(k, k);
            c.translate(1 - l, 1 - t);
        }

        Bitmap tiles(List<AppRepo.App> apps, String style) {
            for (int i = 0; i < 5 && i < apps.size(); i++) {
                float l = LEFT + i * (TILE_W + GAP);
                if (style.equals("glass")) glass(l, TILE_Y, l + TILE_W, TILE_Y + TILE_H, 12.8f, 0x34B7D1EB, 0x1EFAFCFF);
                int save = round(l, TILE_Y, l + TILE_W, TILE_Y + TILE_H, 12.8f);
                c.translate(l, TILE_Y);
                // twice the size, then halved: a banner is drawn in whole pixels
                c.scale(.5f, .5f);
                Tiles.forStyle(apps.get(i), style).paint(c, Math.round(TILE_W * 2), Math.round(TILE_H * 2));
                c.restoreToCount(save);
            }
            return out;
        }

        Bitmap dock() {
            glass(DOCK_L, DOCK_Y, DOCK_R, DOCK_Y + DOCK_H, 22.5f, 0x31F1F1FF, 0x08FFFFFF);
            return out;
        }

        /** Today's sun, what you were watching and the weather: the widgets Home starts with, with a day's worth in them. */
        Bitmap widgets() {
            float room = RIGHT - LEFT - 2 * 11.5f, t = WIDGET_Y, b = t + WIDGET_H;
            float l = LEFT, rt = l + room / 3.18f;
            glass(l, t, rt, b, 14.7f, 0x66A4C5E2, 0x305C829F);
            icon(R.drawable.ic_w_sun, l + 22, t + 20, 13, 0xFFFFE6B2);
            text(ctx.getString(R.string.sky_day), l + 33, t + 24, 11.1f, rt - l - 48, Ui.medium, 0xFFFFE6B2);
            Calendar day = Calendar.getInstance();
            day.set(Calendar.HOUR_OF_DAY, 20);
            day.set(Calendar.MINUTE, 14);
            text(ctx.getString(R.string.sunset_at, DateFormat.getTimeFormat(ctx).format(day.getTime())), l + 16, t + 48, 18.8f, rt - l - 32, Ui.medium, 0xFFFBFDFF);
            arc(l + 16, b - 42, rt - l - 32);

            l = rt + 11.5f;
            rt = l + room * 1.28f / 3.18f;
            int save = round(l, t, rt, b, 14.7f);
            // the sky of the wallpaper, close
            float w = (rt - l) * 1.68f, h = w * photo.getHeight() / photo.getWidth();
            r.set(rt - w * .96f, t - h * .02f, rt + w * .04f, t + h * .98f);
            p.setShader(null);
            p.setColor(0xFFFFFFFF);
            c.drawBitmap(photo, null, r, p);
            p.setShader(new LinearGradient(l, 0, rt, 0, 0xEE061525, 0x1A071429, Shader.TileMode.CLAMP));
            c.drawRect(l, t, rt, b, p);
            c.restoreToCount(save);
            rim(l, t, rt, b, 14.7f);
            icon(R.drawable.ic_play, l + 22, t + 20, 11, 0xFFEAF5FF);
            text(ctx.getString(R.string.continue_watching), l + 33, t + 24, 11.1f, rt - l - 48, Ui.medium, 0xFFEAF5FF);
            text("Northern Lights", l + 16, t + 48, 18.8f, rt - l - 32, Ui.medium, 0xFFFBFDFF);
            text(ctx.getString(R.string.min_left, 12), l + 16, t + 67, 12.3f, rt - l - 32, Ui.regular, 0xFFE3EDF6);
            bar(l + 16, b - 18, rt - 16, 0x45EAFAFF);
            bar(l + 16, b - 18, l + 16 + (rt - l - 32) * .74f, 0xFFF4FBFF);

            l = rt + 11.5f;
            rt = RIGHT;
            glass(l, t, rt, b, 14.7f, 0x8A40566A, 0x4024364A);
            icon(R.drawable.ic_w_cloud, l + 22, t + 20, 13, 0xFFEAF5FF);
            text(ctx.getString(R.string.weather), l + 33, t + 24, 11.1f, rt - l - 48, Ui.medium, 0xFFEAF5FF);
            text("12°", l + 16, t + 63, 34, 90, Ui.medium, 0xFFFBFDFF);
            text(ctx.getString(R.string.wx_partly_cloudy), l + 16, t + 84, 12.3f, rt - l - 32 - 70, Ui.regular, 0xFFE3EDF6);
            cloud(rt - 89, t + 14);
            return out;
        }

        /** Three things that are new, each shown as it is on Home. */
        Bitmap news(List<AppRepo.App> apps) {
            float t = NEWS_Y, b = t + NEWS_H, pic = t + 112;
            int[] names = {R.string.news_local, R.string.news_gallery, R.string.news_styles};
            int[] lines = {R.string.news_local_line, R.string.news_gallery_line, R.string.news_styles_line};
            for (int i = 0; i < 3; i++) {
                float l = LEFT + i * (NEWS_W + NEWS_GAP), rt = l + NEWS_W;
                glass(l, t, rt, b, 16, 0x8A14304A, 0x2E8FB6D6);
                if (i == 0) headline(l, t, rt, pic);
                else if (i == 1) gallery(l + 16, t + 16, rt - 16, pic - 2);
                else styles(apps, l + 16, t + 16, rt - 16, pic - 2);
                rim(l, t, rt, b, 16);
                text(ctx.getString(names[i]), l + 16, pic + 27, 16, NEWS_W - 32, Ui.semibold, 0xFFFBFDFF);
                wrapped(ctx.getString(lines[i]), l + 16, pic + 37, 12.4f, NEWS_W - 32, Ui.regular, 0xD9E3EDF9);
            }
            return out;
        }

        /** A story as the News widget tells it: its picture to the edges, the words on its dark foot. */
        private void headline(float l, float t, float rt, float b) {
            int save = c.save();
            Path shape = new Path();
            r.set(l, t, rt, b);
            shape.addRoundRect(r, new float[]{16, 16, 16, 16, 0, 0, 0, 0}, Path.Direction.CW);
            c.clipPath(shape);
            float w = (rt - l) * 1.75f, h = w * photo.getHeight() / photo.getWidth();
            r.set(rt - w * .98f, t - h * .16f, rt + w * .02f, t + h * .84f);
            p.setShader(null);
            p.setColor(0xFFFFFFFF);
            c.drawBitmap(photo, null, r, p);
            p.setShader(new LinearGradient(0, t + 30, 0, b, 0x00061525, 0xE6061525, Shader.TileMode.CLAMP));
            c.drawRect(l, t, rt, b, p);
            p.setShader(null);
            c.restoreToCount(save);
            text(ctx.getString(R.string.news_story), l + 16, b - 14, 14.2f, rt - l - 32, Ui.semibold, 0xFFFBFDFF);
        }

        /** Widgets of three sizes, as they sit together on Home. */
        private void gallery(float l, float t, float rt, float b) {
            float half = (rt - l - 8) / 2, low = t + (b - t - 8) / 2;
            glass(l, t, l + half, b, 10, 0x8A40566A, 0x4024364A);
            c.save();
            c.translate(l + half - 62, t + 4);
            c.scale(.62f, .62f);
            cloud(0, 0);
            c.restore();
            text("12°", l + 11, b - 12, 25, half - 20, Ui.medium, 0xFFFBFDFF);
            float x = l + half + 8;
            glass(x, t, rt, low, 10, 0x66A4C5E2, 0x305C829F);
            c.save();
            r.set(x, t, rt, low);
            c.clipRect(r);
            arc(x + 10, t + 8, rt - x - 20);
            c.restore();
            glass(x, low + 8, rt, b, 10, 0x8A40566A, 0x4024364A);
            icon(R.drawable.ic_play, x + 16, (low + 8 + b) / 2, 12, 0xFFEAF5FF);
            bar(x + 30, (low + 8 + b) / 2 - 1.2f, rt - 12, 0x45EAFAFF);
            bar(x + 30, (low + 8 + b) / 2 - 1.2f, x + 30 + (rt - x - 42) * .7f, 0xFFF4FBFF);
        }

        /** Two of this TV's own apps, in Glass, in Aurora and as they come. */
        private void styles(List<AppRepo.App> apps, float l, float t, float rt, float b) {
            String[] looks = {"glass", "aurora", "original"};
            float w = (rt - l - 16) / 3, h = (b - t - 8) / 2;
            for (int i = 0; i < 2 && i < apps.size(); i++) {
                for (int j = 0; j < 3; j++) {
                    float x = l + j * (w + 8), y = t + i * (h + 8);
                    if (j == 0) glass(x, y, x + w, y + h, 7, 0x34B7D1EB, 0x1EFAFCFF);
                    int save = round(x, y, x + w, y + h, 7);
                    c.translate(x, y);
                    // painted at the size of a tile on Home, then made small: its logo keeps its place
                    float s = w / 310;
                    c.scale(s, s);
                    Tiles.forStyle(apps.get(i), looks[j]).paint(c, 310, Math.round(h / s));
                    c.restoreToCount(save);
                }
            }
        }

        /** Two lines at most, the second cut with an ellipsis: StaticLayout knows where Thai and Hindi may break. */
        private void wrapped(String s, float x, float top, float size, float room, android.graphics.Typeface face, int color) {
            words.setTypeface(face);
            words.setColor(color);
            words.setTextSize(size);
            words.setLetterSpacing(-.005f);
            CharSequence all = s;
            android.text.StaticLayout fit = laid(all, room);
            if (fit.getLineCount() > 2) {
                int second = fit.getLineStart(1);
                all = s.substring(0, second) + TextUtils.ellipsize(s.substring(second), words, room - 4, TextUtils.TruncateAt.END);
                fit = laid(all, room);
            }
            c.save();
            c.translate(x, top);
            fit.draw(c);
            c.restore();
        }

        private android.text.StaticLayout laid(CharSequence s, float room) {
            return new android.text.StaticLayout(s, words, (int) room, android.text.Layout.Alignment.ALIGN_NORMAL, 1.06f, 0, false);
        }

        private void arc(float l, float t, float w) {
            c.save();
            c.translate(l, t);
            c.scale(w / 360, 33f / 72);
            Path up = new Path(), down = new Path();
            up.moveTo(2, 70);
            up.cubicTo(72, -8, 198, -16, 289, 19);
            down.moveTo(302, 25);
            down.quadTo(330, 38, 358, 70);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(3.3f);
            p.setShader(new LinearGradient(0, 0, 360, 0, 0x8CFFAB62, 0xFFFFE5B6, Shader.TileMode.CLAMP));
            c.drawPath(up, p);
            p.setShader(null);
            p.setColor(0x70FFFFFF);
            p.setPathEffect(new android.graphics.DashPathEffect(new float[]{4, 10}, 0));
            c.drawPath(down, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            c.restore();
            float x = l + 289 * w / 360, y = t + 19 * 33f / 72;
            p.setColor(0x33FFD491);
            c.drawCircle(x, y, 7, p);
            p.setColor(0xFFFFF3CF);
            c.drawCircle(x, y, 3.2f, p);
        }

        private void cloud(float l, float t) {
            c.save();
            c.translate(l, t);
            c.scale(.75f, .75f);
            p.setShader(null);
            p.setColor(0xFFFFC574);
            c.drawCircle(64, 34, 22, p);
            p.setShader(new LinearGradient(0, 24, 0, 78, 0xFFFFFFFF, 0xFFC1D8EB, Shader.TileMode.CLAMP));
            Path s = new Path();
            s.addCircle(25, 61, 17, Path.Direction.CW);
            s.addCircle(48, 48, 24, Path.Direction.CW);
            s.addCircle(72, 63, 15, Path.Direction.CW);
            s.addRect(25, 55, 72, 78, Path.Direction.CW);
            c.drawPath(s, p);
            p.setShader(null);
            c.restore();
        }

        private int round(float l, float t, float rt, float b, float rad) {
            int save = c.save();
            Path shape = new Path();
            r.set(l, t, rt, b);
            shape.addRoundRect(r, rad, rad, Path.Direction.CW);
            c.clipPath(shape);
            return save;
        }

        /** The lake, soft, behind a wash of light that falls from the upper left. */
        private void glass(float l, float t, float rt, float b, float rad, int wash, int light) {
            int save = round(l, t, rt, b, rad);
            p.setShader(null);
            p.setColor(0xFFFFFFFF);
            r.set(0, 0, 960, 540);
            if (soft != null) c.drawBitmap(soft, null, r, p);
            c.drawColor(wash);
            p.setShader(new LinearGradient(l, t, rt, b, light, light & 0xFFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(l, t, rt, b, p);
            p.setShader(null);
            c.restoreToCount(save);
            rim(l, t, rt, b, rad);
        }

        private void rim(float l, float t, float rt, float b, float rad) {
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(.8f);
            p.setColor(0x42F0F8FF);
            r.set(l + .4f, t + .4f, rt - .4f, b - .4f);
            c.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }

        private void bar(float l, float t, float rt, int color) {
            p.setShader(null);
            p.setColor(color);
            r.set(l, t, rt, t + 2.4f);
            c.drawRoundRect(r, 1.2f, 1.2f, p);
        }

        private void icon(int id, float cx, float cy, float size, int color) {
            Drawable d = ctx.getDrawable(id).mutate();
            d.setTint(color);
            c.save();
            c.translate(cx - size / 2, cy - size / 2);
            c.scale(size / 96, size / 96);
            d.setBounds(0, 0, 96, 96);
            d.draw(c);
            c.restore();
        }

        private void text(String s, float x, float y, float size, float room, android.graphics.Typeface face, int color) {
            words.setTypeface(face);
            words.setColor(color);
            words.setTextSize(size);
            words.setLetterSpacing(-.01f);
            c.drawText(TextUtils.ellipsize(s, words, room, TextUtils.TruncateAt.END).toString(), x, y, words);
        }
    }
}

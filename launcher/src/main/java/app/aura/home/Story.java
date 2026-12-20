package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;

/**
 * What sits over photo mode and the screensaver, and as little of it as possible. Top right, a
 * small light clock with the date and weather beneath, as tvOS sets it. Bottom right, a small
 * caption (what you're looking at, where, and a faint credit) that rises in when the scene
 * changes, stays a while, and goes, leaving the picture alone. No capitals, no bold, no bars:
 * a soft fade in each of those two corners keeps the type legible over bright skies.
 */
final class Story extends FrameLayout {
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    /** How long a caption stays before it leaves the picture to itself. */
    private static final long CAPTION_MS = 30_000;

    private static final java.util.concurrent.ExecutorService LOGO_IO =
            Compat.background("story-logo", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final LinearLayout clock, caption;
    private final LockNews news;
    /** Music's bar has the news' corner while it plays. */
    private boolean newsAllowed = true;
    private final TextView time, date, title, about, credit;
    /** A film's own title logo, standing where its name would be. */
    private final ImageView logo;
    private final Random rnd = new Random();
    private Backdrop.Wallpaper shown;
    private String weatherLine = "";
    private Locale fmtLocale;
    private SimpleDateFormat fmt24, fmt12, fmtDate;
    private float driftY;
    private boolean clockAllowed = true, clockShown = true;
    private final Runnable quiet = this::quiet;
    private String pendingT = "", pendingA = "", pendingC = "", pendingLogo = "";
    private boolean hasPending, logoDeferred;
    private int logoGen;
    private Bitmap logoBmp;

    Story(Context c, Backdrop b) {
        super(c);
        // a soft fade in the two corners that carry type, the GPU's to paint, instead of shadows on
        // every glyph or a band across the whole picture
        addView(corner(c, 1f, 0f), new LayoutParams(Ui.dp(620), Ui.dp(240), Gravity.TOP | Gravity.END));
        addView(corner(c, 1f, 1f), new LayoutParams(Ui.dp(720), Ui.dp(260), Gravity.BOTTOM | Gravity.END));

        news = new LockNews(c, b);
        addView(news, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        clock = new LinearLayout(c);
        clock.setOrientation(LinearLayout.VERTICAL);
        clock.setGravity(Gravity.END);
        time = Ui.text(c, 44, Ui.lightFace, 0xF7FFFFFF);
        time.setLetterSpacing(-0.02f);
        Ui.tabular(time);
        clock.addView(time, lp(0, Gravity.END));
        date = Ui.text(c, 14, Ui.regular, 0xCCFFFFFF);
        Ui.tabular(date);
        clock.addView(date, lp(-4, Gravity.END));
        addView(clock, frame(Gravity.TOP | Gravity.END, 0, Ui.dp(44), Ui.dp(64), 0));

        caption = new LinearLayout(c);
        caption.setOrientation(LinearLayout.VERTICAL);
        caption.setGravity(Gravity.END);
        logo = new ImageView(c);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_END);
        logo.setMaxWidth(Ui.dp(300));
        logo.setMaxHeight(Ui.dp(96));
        logo.setVisibility(GONE);
        caption.addView(logo, lp(0, Gravity.END));
        title = Ui.text(c, 17, Ui.medium, 0xF2FFFFFF);
        title.setGravity(Gravity.END);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setMaxWidth(Ui.dp(420));
        caption.addView(title, lp(0, Gravity.END));
        about = Ui.text(c, 13.5f, Ui.regular, 0xADFFFFFF);
        about.setSingleLine(false);
        // room for a few sentences about the place: something to read, not just a name
        about.setMaxLines(3);
        about.setEllipsize(TextUtils.TruncateAt.END);
        about.setGravity(Gravity.END);
        about.setMaxWidth(Ui.dp(460));
        about.setLineSpacing(Ui.dpf(2), 1f);
        caption.addView(about, lp(5, Gravity.END));
        credit = Ui.text(c, 11, Ui.regular, 0x6BFFFFFF);
        credit.setGravity(Gravity.END);
        credit.setEllipsize(TextUtils.TruncateAt.END);
        credit.setMaxWidth(Ui.dp(400));
        caption.addView(credit, lp(9, Gravity.END));
        caption.setAlpha(0f);
        addView(caption, frame(Gravity.BOTTOM | Gravity.END, 0, 0, Ui.dp(64), Ui.dp(58)));
    }

    /**
     * A shade that is darkest at ({@code cx}, {@code cy}) of its box and gone by its far edges. An
     * ellipse the box's own size: a circle wider than the box was cut off at its foot, and on a
     * 720p screen the band between the two corners' boxes showed as a bright stripe with hard edges.
     */
    static View corner(Context c, float cx, float cy) {
        return new View(c) {
            private final android.graphics.Paint p = new android.graphics.Paint();

            @Override
            protected void onSizeChanged(int w, int h, int ow, int oh) {
                android.graphics.RadialGradient g = new android.graphics.RadialGradient(0f, 0f, 1f,
                        new int[]{0x66000000, 0x26000000, 0x00000000}, new float[]{0f, 0.5f, 1f},
                        android.graphics.Shader.TileMode.CLAMP);
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(Math.max(1, w), Math.max(1, h));
                m.postTranslate(cx * w, cy * h);
                g.setLocalMatrix(m);
                p.setShader(g);
            }

            @Override
            protected void onDraw(android.graphics.Canvas canvas) {
                canvas.drawRect(0, 0, getWidth(), getHeight(), p);
            }
        };
    }

    private static LinearLayout.LayoutParams lp(int top, int gravity) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(WRAP, WRAP);
        p.topMargin = Ui.dp(top);
        p.gravity = gravity;
        return p;
    }

    private static FrameLayout.LayoutParams frame(int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(WRAP, WRAP, gravity);
        p.setMargins(l, t, r, b);
        return p;
    }

    /** Fading with the story applies straight to the text: no offscreen layer over the picture. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    private void syncClockVisibility() {
        clock.setVisibility(clockShown && clockAllowed ? VISIBLE : GONE);
    }

    /** A scene that draws its own clock (the gradient clock) hides this one. */
    void setClockShown(boolean on) {
        clockShown = on;
        syncClockVisibility();
    }

    /** Whether the user allows the clock, date and weather overlay on screensaver / photo mode. */
    void setClockAllowed(boolean on) {
        clockAllowed = on;
        syncClockVisibility();
    }

    /** The latest news, bottom left, where it's switched on ({@link LockNews}); the caption then keeps to its own side. */
    void startNews() {
        boolean on = newsAllowed && news.start();
        if (!newsAllowed) news.stop();
        // news or a song's bar in the left corner: the caption keeps to the right
        boolean tight = on || !newsAllowed;
        title.setMaxWidth(Ui.dp(tight ? 330 : 420));
        about.setMaxWidth(Ui.dp(tight ? 330 : 460));
        about.setMaxLines(tight ? 1 : 3);
        credit.setMaxWidth(Ui.dp(tight ? 330 : 400));
    }

    /** A film plays where the photographs were. */
    void overVideo(boolean on) {
        news.overVideo(on);
    }

    void stopNews() {
        news.stop();
    }

    void setNewsAllowed(boolean on) {
        if (newsAllowed == on) return;
        newsAllowed = on;
        if (!on) startNews();
    }

    private void syncFormats(Locale loc, TimeZone tz) {
        if (!loc.equals(fmtLocale)) {
            fmtLocale = loc;
            fmt24 = new SimpleDateFormat("H:mm", loc);
            fmt12 = new SimpleDateFormat("h:mm", loc);
            fmtDate = new SimpleDateFormat("EEEE d MMMM", loc);
        }
        fmt24.setTimeZone(tz);
        fmt12.setTimeZone(tz);
        fmtDate.setTimeZone(tz);
    }

    /** The clock, light and small; AM/PM smaller and quiet beside it. */
    void tick(Calendar now) {
        syncFormats(Locale.getDefault(), now.getTimeZone());
        boolean h24 = DateFormat.is24HourFormat(getContext());
        String t = (h24 ? fmt24 : fmt12).format(now.getTime());
        if (h24) {
            time.setText(t);
        } else {
            String ampm = now.get(Calendar.AM_PM) == Calendar.AM ? "am" : "pm";
            SpannableString s = new SpannableString(t + " " + ampm);
            s.setSpan(new RelativeSizeSpan(0.4f), t.length(), s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new ForegroundColorSpan(0x99FFFFFF), t.length(), s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            time.setText(s);
        }
        String d = fmtDate.format(now.getTime());
        if (weatherLine.isEmpty()) {
            date.setText(d);
        } else {
            SpannableString s = new SpannableString(d + weatherLine);
            s.setSpan(new ForegroundColorSpan(0x99FFFFFF), d.length(), s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            date.setText(s);
        }
        // on show, the clock glides to its new place; out of sight, it's simply put there
        if (SystemClock.uptimeMillis() - driftedAt >= REST_MS) drift(isShown() && getAlpha() > 0f);
    }

    /**
     * The type moves with each new photograph ({@link #drift}); with one photograph on the wall (Pure
     * Black always) none comes, and the clock sat on the same pixels for as long as the screen stayed
     * on. Left this long, it moves by itself.
     */
    private static final long REST_MS = 3 * 60_000L;
    private long driftedAt = SystemClock.uptimeMillis();

    /** "  ·  24°  Partly cloudy" after the date. */
    void weather(Weather.Now w) {
        weatherLine = w == null ? "" : "   ·   " + w.temp + "°  " + w.condition();
    }

    /** A new photograph: its caption rises in, and later leaves. */
    void set(Backdrop.Wallpaper w, boolean animate) {
        if (w == shown) return;
        shown = w;
        String about = !w.line.isEmpty() ? w.line : w.region.replace(" · ", ", ");
        // who took it, its licence, and where it came from (Windows Spotlight, Bing, Unsplash…)
        StringBuilder by = new StringBuilder(w.author.isEmpty() ? "" : Words.get(R.string.photo_by, w.author));
        for (String part : new String[]{w.license, w.line.isEmpty() ? "" : w.region}) {
            if (part.isEmpty()) continue;
            if (by.length() > 0) by.append("  ·  ");
            by.append(part);
        }
        change(w.place, about, by.toString(), w.logo, animate);
    }

    /** Any other scene's caption: {@code context} (where, or what kind of scene) joins the credit line. */
    void set(String context, String place, String text, String by, long ms, boolean animate) {
        shown = null;
        String small = context.isEmpty() ? by : by.isEmpty() ? context : context + "   ·   " + by;
        change(place, text, small, "", animate);
    }

    private void change(String t, String a, String c, String logoPath, boolean animate) {
        removeCallbacks(quiet);
        caption.animate().cancel();
        pendingT = t != null ? t : "";
        pendingA = a != null ? a : "";
        pendingC = c != null ? c : "";
        pendingLogo = logoPath != null ? logoPath : "";
        if (!animate && (getAlpha() == 0f || getVisibility() != VISIBLE)) {
            hasPending = false;
            fill(pendingT, pendingA, pendingC, pendingLogo, false);
            drift(false);
            caption.setAlpha(1f);
            caption.setTranslationY(0f);
            return;
        }
        if (!animate || caption.getAlpha() < 0.05f) {
            hasPending = false;
            fill(pendingT, pendingA, pendingC, pendingLogo, true);
            rise();
            return;
        }
        hasPending = true;
        caption.animate().alpha(0f).translationY(-Ui.dp(6)).setDuration(500).setStartDelay(0).setInterpolator(Ui.SOFT)
                .withEndAction(() -> {
                    if (!hasPending) return;
                    hasPending = false;
                    fill(pendingT, pendingA, pendingC, pendingLogo, true);
                    rise();
                }).start();
    }

    private void applyPendingIfNeeded() {
        if (hasPending) {
            hasPending = false;
            fill(pendingT, pendingA, pendingC, pendingLogo, true);
        } else if (logoDeferred && !pendingLogo.isEmpty()) {
            logoDeferred = false;
            loadLogo(pendingLogo);
        }
    }

    private void fill(String t, String a, String c, String logoPath, boolean visible) {
        title.setText(t);
        about.setText(a);
        about.setVisibility(a.isEmpty() ? GONE : VISIBLE);
        credit.setText(c);
        credit.setVisibility(c.isEmpty() ? GONE : VISIBLE);
        logoGen++;
        if (logoPath.isEmpty()) {
            logoDeferred = false;
            setLogoBitmap(null);
            logo.setVisibility(GONE);
            title.setVisibility(VISIBLE);
            return;
        }
        // Hidden on Home: never decode multi-MB logo PNGs or keep duplicate bitmaps off-screen.
        if (!visible) {
            logoDeferred = true;
            setLogoBitmap(null);
            logo.setVisibility(GONE);
            title.setVisibility(VISIBLE);
            return;
        }
        logoDeferred = false;
        loadLogo(logoPath);
    }

    private void loadLogo(final String logoPath) {
        final int gen = ++logoGen;
        final int maxW = Ui.dp(300), maxH = Ui.dp(96);
        if (!isAttachedToWindow()) {
            Bitmap art = readLogo(logoPath, maxW, maxH);
            applyLogo(gen, art);
            return;
        }
        setLogoBitmap(null);
        logo.setVisibility(GONE);
        title.setVisibility(VISIBLE);
        LOGO_IO.execute(() -> {
            Bitmap art = readLogo(logoPath, maxW, maxH);
            post(() -> {
                if (gen != logoGen || !isAttachedToWindow()) {
                    if (art != null && !art.isRecycled()) art.recycle();
                    return;
                }
                applyLogo(gen, art);
            });
        });
    }

    private void applyLogo(int gen, Bitmap art) {
        if (gen != logoGen) {
            if (art != null && !art.isRecycled()) art.recycle();
            return;
        }
        setLogoBitmap(art);
        logo.setVisibility(art != null ? VISIBLE : GONE);
        // the name stays as the text a caption is known by, but the logo says it
        title.setVisibility(art != null ? GONE : VISIBLE);
    }

    private void setLogoBitmap(Bitmap next) {
        Bitmap prev = logoBmp;
        logoBmp = next;
        if (next != null) logo.setImageBitmap(next);
        else logo.setImageDrawable(null);
        if (prev != null && prev != next && !prev.isRecycled()) {
            if (isAttachedToWindow()) {
                postOnAnimation(() -> postOnAnimation(() -> {
                    if (!prev.isRecycled()) prev.recycle();
                }));
            } else {
                prev.recycle();
            }
        }
    }

    /**
     * A title logo made exactly the size it's drawn, to fit {@code maxW} x {@code maxH}: halved in
     * filtered steps and then fitted, so its edges stay clean (drawn down from five times its size
     * in one go, a logo's lettering went soft); never enlarged. Null if it won't read.
     */
    static Bitmap readLogo(String path, int maxW, int maxH) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        float fit = Math.min(1f, Math.min(maxW / (float) o.outWidth, maxH / (float) o.outHeight));
        int tw = Math.max(1, Math.round(o.outWidth * fit)), th = Math.max(1, Math.round(o.outHeight * fit));
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        // the decoder's own halving stays at twice the final size or more, for the filtered steps to finish
        while (o.outWidth / (o.inSampleSize * 2) >= tw * 2) o.inSampleSize *= 2;
        try {
            Bitmap b = BitmapFactory.decodeFile(path, o);
            if (b == null) return null;
            while (b.getWidth() >= tw * 2) {
                Bitmap h = Bitmap.createScaledBitmap(b, b.getWidth() / 2, Math.max(1, b.getHeight() / 2), true);
                if (h != b) b.recycle();
                b = h;
            }
            if (b.getWidth() != tw || b.getHeight() != th) {
                Bitmap f = Bitmap.createScaledBitmap(b, tw, th, true);
                if (f != b) b.recycle();
                b = f;
            }
            return b;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    private boolean quick() {
        return Ui.light || Ui.reduceMotion || Perf.lowEnd(getContext());
    }

    /** The caption rises a few dp as it appears; a little later, it goes. */
    private void rise() {
        drift(false);
        caption.setTranslationY(Ui.dp(10));
        caption.animate().alpha(1f).translationY(0f).setDuration(quick() ? 160 : 1400).setStartDelay(quick() ? 0 : 200).setInterpolator(Ui.EMPHASIZED)
                .withEndAction(null).start();
        postDelayed(quiet, CAPTION_MS);
    }

    private void quiet() {
        if (caption.getAlpha() == 0f) return;
        caption.animate().alpha(0f).translationY(0f).setDuration(quick() ? 160 : 2200).setStartDelay(0).setInterpolator(Ui.SOFT).start();
    }

    /** Moves both blocks a few dp so no edge of the type sits on the same pixels for long. */
    private void drift(boolean glide) {
        driftedAt = SystemClock.uptimeMillis();
        float x = -rnd.nextInt(Ui.dp(24)), y = rnd.nextInt(Ui.dp(14));
        driftY = y;
        // (the caption comes in with a new photograph and has gone again long before a glide: it's just put there)
        caption.setTranslationX(-rnd.nextInt(Ui.dp(24)));
        if (glide && !quick()) {
            clock.animate().translationX(x).translationY(y).setStartDelay(0).setDuration(2400).setInterpolator(Ui.SOFT).start();
        } else {
            clock.animate().cancel();
            clock.setTranslationX(x);
            clock.setTranslationY(y);
        }
    }

    /** Immediately fades/rises the current caption back in and schedules {@link #quiet} after {@link #CAPTION_MS}. */
    void revealCaption() {
        applyPendingIfNeeded();
        if (title.getText().length() == 0) return;
        removeCallbacks(quiet);
        caption.animate().cancel();
        if (Ui.reduceMotion) {
            caption.setAlpha(1f);
            caption.setTranslationY(0f);
        } else {
            if (caption.getAlpha() < 0.95f) caption.setTranslationY(Ui.dp(10));
            caption.animate().alpha(1f).translationY(0f).setDuration(500).setStartDelay(0)
                    .setInterpolator(Ui.EMPHASIZED).withEndAction(null).start();
        }
        postDelayed(quiet, CAPTION_MS);
    }

    /** Rises in: the clock first, then the caption. */
    void reveal(long delay) {
        animate().cancel();
        clock.animate().cancel();
        caption.animate().cancel();
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        setAlpha(1f);
        startNews();
        applyPendingIfNeeded();
        removeCallbacks(quiet);
        postDelayed(quiet, CAPTION_MS);
        // One short crossfade with Home on weak TVs. Avoid two more independent animations
        // at full refresh rate, while retaining caption timing and OLED clock repositioning.
        if (quick()) {
            clock.setAlpha(1f);
            clock.setTranslationY(driftY);
            caption.setTranslationY(0f);
            if (title.getText().length() > 0) caption.setAlpha(1f);
            setAlpha(0f);
            animate().alpha(1f).setStartDelay(0).setDuration(Ui.reduceMotion ? 0 : 160).start();
            return;
        }
        if (clock.getVisibility() == VISIBLE) {
            float rise = Ui.reduceMotion ? 0f : Ui.dp(12);
            clock.setAlpha(0f);
            clock.setTranslationY(driftY + rise);
            clock.animate().alpha(1f).translationY(driftY).setStartDelay(delay).setDuration(1800)
                    .setInterpolator(Ui.EMPHASIZED).start();
        } else {
            clock.setAlpha(1f);
            clock.setTranslationY(driftY);
        }
        if (title.getText().length() > 0 && caption.getAlpha() < 0.99f) {
            caption.setTranslationY(Ui.reduceMotion ? 0f : Ui.dp(10));
            caption.animate().alpha(1f).translationY(0f).setStartDelay(delay + 200).setDuration(1400)
                    .setInterpolator(Ui.EMPHASIZED).withEndAction(null).start();
        }
    }

    void hide(long ms) {
        removeCallbacks(quiet);
        animate().alpha(0f).setStartDelay(0).setDuration(ms).setInterpolator(Ui.SOFT)
                .withEndAction(() -> {
                    if (getAlpha() == 0f) {
                        news.stop();
                        if (Ui.light) setVisibility(INVISIBLE);
                        if (!pendingLogo.isEmpty()) logoDeferred = true;
                        logoGen++;
                        setLogoBitmap(null);
                    }
                }).start();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(quiet);
        animate().cancel();
        clock.animate().cancel();
        caption.animate().cancel();
        logoGen++;
        setLogoBitmap(null);
        super.onDetachedFromWindow();
    }
}

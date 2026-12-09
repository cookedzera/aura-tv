package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Quotes over the photographs, one at a time, from {@link Quotes}: lines from literature, philosophy,
 * poetry and science chosen by hand and kept in the app, each signed with its author and work, so
 * they read the same offline. None comes twice until every one has been shown, here or on any day
 * before. Set as a gallery sets a caption, low on the left. A new photograph brings a new quote.
 */
final class Sayings extends Scene {
    // each new photograph brings a new quote (see turnNow); this is only for a wall that stays still
    private static final long EVERY_MS = 2 * 60_000L, FADE_MS = 1_400;
    private static final int IVORY = 0xFFFFFBF4;
    private static final Object PICK_LOCK = new Object();
    private static final Random RANDOM = new Random();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Compat.background("sayings", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final TextPaint line = new TextPaint(Paint.ANTI_ALIAS_FLAG), small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint();
    private Page page, before;
    private boolean running, picking, clockAllowed = true;
    private long fadeAt = -1;

    /** One quote, broken into lines, and when it arrived: its lines light from then. */
    private static final class Page {
        StaticLayout layout;
        TextPaint paint;
        String author, work;
        long at;
    }

    Sayings(Context c) {
        super(c);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        // the photograph stays sharp; a soft darkness rises only from the bottom left, where the words are
        android.graphics.RadialGradient g = new android.graphics.RadialGradient(0f, 0f, 1f,
                new int[]{0xA6060608, 0x59060608, 0x1A060608, 0x00060608}, new float[]{0f, 0.45f, 0.75f, 1f},
                Shader.TileMode.CLAMP);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(Math.max(1, w) * 0.78f, Math.max(1, h) * 0.95f);
        m.postTranslate(0f, h);
        g.setLocalMatrix(m);
        shade.setShader(g);
        if (running && page == null && !picking && w > 0 && h > 0) {
            main.removeCallbacks(turn);
            main.post(turn);
        }
    }

    void setClockAllowed(boolean on) {
        if (clockAllowed == on) return;
        clockAllowed = on;
        invalidate();
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    @Override
    boolean ownClock() {
        return true;
    }

    @Override
    void start() {
        running = true;
        next();
        tick.run();
    }

    @Override
    void stop() {
        running = false;
        picking = false;
        main.removeCallbacksAndMessages(null);
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        worker.shutdown();
        super.onDetachedFromWindow();
    }

    private final Runnable turn = this::next;

    /** A new photograph arrived: a new quote with it, and the timer starts again. */
    void turnNow() {
        main.removeCallbacks(turn);
        next();
    }

    /** The clock moves on the minute: one redraw, and nothing in between. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            invalidate();
            Calendar now = Calendar.getInstance();
            main.postDelayed(this, (60 - now.get(Calendar.SECOND)) * 1000L + 50);
        }
    };

    private void next() {
        if (!running || worker.isShutdown()) return;
        if (getWidth() <= 0 || getHeight() <= 0) {
            main.removeCallbacks(turn);
            main.postDelayed(turn, 250);
            return;
        }
        picking = true;
        final Context app = getContext().getApplicationContext();
        try {
            worker.execute(() -> {
                final String[] q = pick(app);
                main.post(() -> {
                    picking = false;
                    if (!running || getWidth() <= 0 || getHeight() <= 0) {
                        if (running) {
                            main.removeCallbacks(turn);
                            main.postDelayed(turn, 250);
                        }
                        return;
                    }
                    show(q);
                    main.removeCallbacks(turn);
                    main.postDelayed(turn, EVERY_MS);
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            picking = false;
        }
    }

    // ---- choosing: never twice until all have been shown ---------------------------------------

    /** The next quote no one has seen here yet: {words, author, work}. Off the main thread. */
    static String[] pick(Context c) {
        synchronized (PICK_LOCK) {
            SharedPreferences p = c.getSharedPreferences("sayings", Context.MODE_PRIVATE);
            Set<String> shown = new HashSet<>(p.getStringSet("shown", new HashSet<>()));
            List<String> recent = new ArrayList<>();
            for (String k : p.getString("recent", "").split(",")) if (!k.isEmpty()) recent.add(k);
            String[] q = Quotes.ALL[Quotes.next(shown, recent, RANDOM)];
            SharedPreferences.Editor e = p.edit().putStringSet("shown", shown).putString("recent", android.text.TextUtils.join(",", recent));
            // the quotes once fetched from ZenQuotes and DummyJSON, and what was shown of them, let go
            if (p.contains("seen")) {
                e.remove("seen");
                File old = new File(c.getFilesDir(), "sayings");
                File[] in = old.listFiles();
                if (in != null) for (File f : in) f.delete();
                old.delete();
            }
            e.apply();
            return q;
        }
    }

    // ---- showing ---------------------------------------------------------------------------------

    /** Where the quote sits, as a share of the height: a little higher while a song plays beneath it. */
    private float centre = 0.46f;

    void setCentre(float c) {
        if (c == centre) return;
        centre = c;
        invalidate();
    }

    /** How long a new quote takes to come up: slow, like a breath. */
    private static final long RISE_MS = 1_600;
    /** The quote's face: a book serif, set as a gallery sets a caption, not a headline. */
    private static final android.graphics.Typeface SERIF =
            android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.NORMAL);

    private static final android.graphics.Typeface SERIF_ITALIC =
            android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.ITALIC);

    private static boolean hasWork(Page p) {
        return p.work != null && !p.work.isEmpty();
    }

    private void show(String[] q) {
        int w = getWidth(), h = getHeight();
        float s = h / 1080f;
        Page p = new Page();
        p.author = q[1];
        p.work = q[2];
        // its own paint: the quote fading out keeps its size while the new one is laid out
        p.paint = new TextPaint(line);
        p.paint.setTypeface(SERIF);
        p.paint.setLetterSpacing(0f);
        // a soft shadow, so the words hold on a bright sky or a white aerial without a heavy shade
        p.paint.setShadowLayer(10 * s, 0f, 2 * s, 0x66000000);
        p.layout = fit(q[0], p.paint, w, h);
        p.at = SystemClock.uptimeMillis();
        before = page;
        page = p;
        fadeAt = before != null ? p.at : -1;
        invalidate();
    }

    /** The words set as large as they'll go in four lines at most, down to a size still read from the sofa. */
    static StaticLayout fit(String text, TextPaint paint, int w, int h) {
        float s = h / 1080f, size = 46 * s;
        StaticLayout l;
        do {
            paint.setTextSize(size);
            l = balanced(text, paint, w * 0.46f);
            size -= 2 * s;
        } while (l.getLineCount() > 4 && size > 32 * s);
        return l;
    }

    /**
     * The quote broken as a typesetter would: the measure narrowed a little at a time until the last
     * line holds more than one word, so nothing ends on a lone "them.", and never more lines for it.
     */
    static StaticLayout balanced(String text, TextPaint paint, float widest) {
        StaticLayout first = new StaticLayout(text, paint, Math.round(widest), Layout.Alignment.ALIGN_NORMAL, 1.22f, 0f, false);
        int n = first.getLineCount();
        if (n < 2 || lastWords(first) > 1) return first;
        for (float k = 0.96f; k >= 0.7f; k -= 0.04f) {
            StaticLayout l = new StaticLayout(text, paint, Math.round(widest * k), Layout.Alignment.ALIGN_NORMAL, 1.22f, 0f, false);
            if (l.getLineCount() > n) break;
            if (lastWords(l) > 1) return l;
        }
        return first;
    }

    static int lastWords(StaticLayout l) {
        int i = l.getLineCount() - 1;
        String last = l.getText().subSequence(l.getLineStart(i), l.getLineEnd(i)).toString().trim();
        return last.isEmpty() ? 0 : last.split("\\s+").length;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (page == null) return;
        c.drawRect(0, 0, w, h, shade);
        boolean calm = Ui.reduceMotion || Ui.light;
        long now = SystemClock.uptimeMillis();
        float f = calm || fadeAt < 0 ? 1f : Math.min(1f, (now - fadeAt) / (float) FADE_MS);
        float e = f * f * (3 - 2 * f);
        boolean moving = f < 1f;
        if (before != null && f < 1f) words(c, before, h, 1f - e, now, true);
        moving |= words(c, page, h, before != null && f < 1f ? e : 1f, now, calm);
        if (clockAllowed) clock(c, w, h);
        if (f >= 1f) before = null;
        if (moving && running) postInvalidateOnAnimation();
    }

    /**
     * A quote as a gallery caption, low on the left: a fine rule, the words in a book serif, the
     * author in small spaced capitals beneath and the work they're from under that, in italic. It comes up whole, slowly, rising a few pixels as it
     * clears; nothing lights line by line. True while still moving.
     */
    private boolean words(Canvas c, Page p, int h, float a, long now, boolean calm) {
        float s = h / 1080f;
        StaticLayout layout = p.layout;
        int n = layout.getLineCount();
        float r = calm ? 1f : Ui.clamp((now - p.at) / (float) RISE_MS, 0f, 1f);
        float er = 1f - (1f - r) * (1f - r) * (1f - r);
        float rise = 14 * s * (1f - er);
        a *= er;
        float x = 150 * s;
        // the block's foot sits low (a little higher while a song plays beneath it)
        float authorH = 22 * s, credit = hasWork(p) ? 30 * s : 0f;
        float bottom = h * (centre + 0.34f) - credit;
        float top = bottom - authorH - 34 * s - layout.getHeight() + rise;
        // the rule above the words
        Paint rule = small;
        rule.setColor(Ui.withAlpha(0xFFFFFFFF, Math.round(110 * a)));
        c.drawRect(x + 2 * s, top - 34 * s, x + 2 * s + 44 * s, top - 34 * s + Math.max(1f, 2 * s), rule);
        p.paint.setColor(Ui.withAlpha(IVORY, Math.round(242 * a)));
        for (int i = 0; i < n; i++) {
            c.drawText(layout.getText(), layout.getLineStart(i), layout.getLineEnd(i), x, top + layout.getLineBaseline(i), p.paint);
        }
        float y = top + layout.getHeight() + 30 * s;
        small.setTextAlign(Paint.Align.LEFT);
        small.setShadowLayer(8 * s, 0f, 1.5f * s, 0x59000000);
        small.setTypeface(Ui.semibold);
        small.setLetterSpacing(0.2f);
        small.setTextSize(19 * s);
        small.setColor(Ui.withAlpha(0xFFFFFFFF, Math.round(178 * a)));
        String who = p.author != null ? p.author.toUpperCase(Locale.ROOT) : "";
        c.drawText(who, x + 2 * s, y - small.ascent(), small);
        if (hasWork(p)) {
            // where the words are from, quieter: the play, the book, the letter
            float below = y - small.ascent() + small.descent() + 10 * s;
            small.setTypeface(SERIF_ITALIC);
            small.setLetterSpacing(0f);
            small.setTextSize(19 * s);
            small.setColor(Ui.withAlpha(0xFFFFFFFF, Math.round(128 * a)));
            c.drawText(p.work, x + 2 * s, below - small.ascent(), small);
        }
        small.clearShadowLayer();
        return !calm && r < 1f;
    }

    /** The time, small and quiet in the corner, as on Apple TV. */
    private void clock(Canvas c, int w, int h) {
        float s = h / 1080f;
        CharSequence time = android.text.format.DateFormat.format(android.text.format.DateFormat.is24HourFormat(getContext()) ? "H:mm" : "h:mm",
                Calendar.getInstance());
        small.setTextAlign(Paint.Align.RIGHT);
        small.setLetterSpacing(0f);
        small.setTypeface(Ui.semibold);
        small.setTextSize(40 * s);
        small.setColor(0xE0FFFFFF);
        c.drawText(time, 0, time.length(), w - 150 * s, 80 * s - small.ascent(), small);
    }
}

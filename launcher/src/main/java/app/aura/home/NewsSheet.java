package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * The News widget, opened: the story in focus fills the screen, its photograph melting into its own
 * colours, its headline on them, and the others stand along the foot as pictures. OK shows a code
 * that opens the whole story on a phone; Back puts it away, then closes.
 */
final class NewsSheet extends FrameLayout {
    private static final int SIDE = 56, CARD_W = 176, CARD_H = 99, GAP = 18, NAMES = 36, FOOT = 34, CODE = 216;

    private final Activity act;
    private final Stage stage;
    private final FrameLayout body, code;
    private final LinearLayout words, row, phone;
    private final TextView headline, by, summary, place;
    private final Rail rail;
    private final FrameLayout codeAt;
    private final TextView codeFor;
    private Qr qr;
    private final GlassFrame.Way way;
    private final ExecutorService files = Compat.background("news-page", android.os.Process.THREAD_PRIORITY_DEFAULT),
            thumbs = Compat.background("news-cards", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final Runnable close;
    private List<News.Story> stories = Collections.emptyList();
    private final List<Card> cards = new ArrayList<>();
    private final List<TextView> names = new ArrayList<>();
    private int shown = -1;
    /** Grows with each story shown: a picture composed for one already passed is dropped. */
    private volatile int turn;
    private boolean closing, coding;
    private final Runnable gone = this::empty;

    NewsSheet(Activity a, Runnable close) {
        super(a);
        act = a;
        this.close = close;
        setVisibility(GONE);
        setClipChildren(false);
        stage = new Stage(a);
        stage.setOnClickListener(v -> back());
        stage.setFocusable(false);
        addView(stage, all());

        body = new FrameLayout(a);
        body.setClipChildren(false);
        addView(body, all());

        LinearLayout where = new LinearLayout(a);
        where.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(a);
        mark.setImageResource(R.drawable.ic_news);
        mark.setColorFilter(0xFFFFB38A);
        where.addView(mark, new LinearLayout.LayoutParams(Ui.dp(17), Ui.dp(17)));
        place = Ui.text(a, 15, Ui.semibold, 0xFFFFFFFF);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.leftMargin = Ui.dp(8);
        where.addView(place, pl);
        LayoutParams wl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wl.leftMargin = Ui.dp(SIDE);
        wl.topMargin = Ui.dp(38);
        body.addView(where, wl);

        // ---- the story in focus
        words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        by = Ui.text(a, 12, Ui.medium, 0xC7FFFFFF);
        words.addView(by);
        headline = Ui.text(a, 30, Ui.semibold, 0xFFFFFFFF);
        headline.setLetterSpacing(-0.015f);
        // for a photograph that's white behind the last words
        headline.setShadowLayer(Ui.dpf(9), 0, Ui.dpf(1), 0x66000000);
        headline.setLineSpacing(0, 1.06f);
        lines(headline, 3);
        // no last word alone on a line
        if (android.os.Build.VERSION.SDK_INT >= 23) headline.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED);
        words.addView(headline, top(8));
        summary = Ui.text(a, 13, Ui.regular, 0xD1FFFFFF);
        summary.setLineSpacing(0, 1.22f);
        lines(summary, 3);
        words.addView(summary, top(10));
        phone = new LinearLayout(a);
        phone.setGravity(Gravity.CENTER_VERTICAL);
        TextView ok = Ui.text(a, 9.5f, Ui.semibold, 0xFFFFFFFF);
        ok.setText("OK");
        ok.setGravity(Gravity.CENTER);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(Ui.dpf(13));
        ring.setColor(0x24FFFFFF);
        ok.setBackground(ring);
        phone.addView(ok, new LinearLayout.LayoutParams(Ui.dp(30), Ui.dp(20)));
        TextView read = Ui.text(a, 12, Ui.medium, 0xC7FFFFFF);
        read.setText(R.string.news_read_phone);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.leftMargin = Ui.dp(9);
        phone.addView(read, rl);
        words.addView(phone, top(16));
        LayoutParams tl = new LayoutParams(Ui.dp(Ui.clampW(468)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.LEFT);
        tl.leftMargin = Ui.dp(SIDE);
        tl.bottomMargin = Ui.dp(FOOT + NAMES + CARD_H + 34);
        body.addView(words, tl);

        // ---- all of them
        row = new LinearLayout(a);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(Ui.dp(SIDE), 0, Ui.dp(SIDE), 0);
        rail = new Rail(a, row, CARD_W, GAP, SIDE);
        body.addView(rail, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(CARD_H + NAMES + FOOT), Gravity.BOTTOM));

        // ---- the code, over everything once asked for
        code = new FrameLayout(a);
        code.setBackgroundColor(0x8C070A12);
        code.setVisibility(GONE);
        code.setOnClickListener(v -> back());
        code.setFocusable(false);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        codeAt = new FrameLayout(a);
        card.addView(codeAt, new LinearLayout.LayoutParams(Ui.dp(CODE), Ui.dp(CODE)));
        TextView say = Ui.text(a, 21, Ui.semibold, 0xFFFFFFFF);
        say.setText(R.string.news_read_phone);
        say.setGravity(Gravity.CENTER_HORIZONTAL);
        card.addView(say, top(22));
        codeFor = Ui.text(a, 13, Ui.regular, 0xB8FFFFFF);
        lines(codeFor, 2);
        codeFor.setGravity(Gravity.CENTER_HORIZONTAL);
        codeFor.setLineSpacing(0, 1.15f);
        card.addView(codeFor, top(8));
        code.addView(card, new LayoutParams(Ui.dp(Ui.clampW(430)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        addView(code, all());

        way = new GlassFrame.Way(body, p -> {
            setAlpha(Ui.clamp(p, 0f, 1f));
            body.setTranslationY(Ui.calm() ? 0f : Ui.dpf(22) * (1f - p));
        });
    }

    private static LayoutParams all() {
        return new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private void empty() {
        closing = false;
        turn++;
        setVisibility(GONE);
        stage.put(null, false);
        for (Card c : cards) c.release();
        row.removeAllViews();
        cards.clear();
        names.clear();
        qr = null;
        shown = -1;
    }

    private static void lines(TextView t, int most) {
        t.setSingleLine(false);
        t.setMaxLines(most);
        t.setEllipsize(TextUtils.TruncateAt.END);
    }

    private static LinearLayout.LayoutParams top(int dp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(dp);
        return p;
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE && !closing;
    }

    void open(String name, List<News.Story> all, int at) {
        closing = false;
        stories = all;
        place.setText(name);
        setContentDescription(act.getString(R.string.widget_news) + ", " + name);
        for (Card c : cards) c.release();
        row.removeAllViews();
        cards.clear();
        names.clear();
        hideCode(false);
        shown = -1;
        turn++;
        stage.put(null, false);
        for (int i = 0; i < all.size(); i++) row.addView(cell(all.get(i), i), cellAt(i));
        setVisibility(VISIBLE);
        way.in(Ui.LOW_SHEET_IN, null);
        int first = Math.max(0, Math.min(at, all.size() - 1));
        rail.to(first, false);
        if (first < cards.size()) {
            // the story is up even where the focus is slow to come
            show(first);
            cards.get(first).requestFocus();
            postDelayed(() -> {
                if (isOpen() && shown >= 0 && shown < cards.size() && findFocus() == null) cards.get(shown).requestFocus();
            }, 60);
        }
    }

    private static LinearLayout.LayoutParams cellAt(int i) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(CARD_W), ViewGroup.LayoutParams.MATCH_PARENT);
        if (i > 0) p.leftMargin = Ui.dp(GAP);
        return p;
    }

    private View cell(final News.Story s, final int i) {
        LinearLayout cell = new LinearLayout(act);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setClipChildren(false);
        final Card card = new Card(act, null, 0xFF1B2338, 14).asContent();
        card.setGrowRoom(GAP / 2f);
        card.deferred = true;
        card.opaque = true;
        card.setContentDescription(s.title + ". " + s.byline());
        card.focusListener = (c, gained) -> {
            if (gained) show(i);
        };
        card.onClick = this::toggleCode;
        cell.addView(card, new LinearLayout.LayoutParams(Ui.dp(CARD_W), Ui.dp(CARD_H)));
        TextView t = Ui.text(act, 11, Ui.medium, 0x8FFFFFFF);
        lines(t, 2);
        t.setLineSpacing(0, 1.08f);
        t.setText(s.title);
        LinearLayout.LayoutParams l = top(11);
        l.leftMargin = l.rightMargin = Ui.dp(2);
        cell.addView(t, l);
        cards.add(card);
        names.add(t);
        final int w = Ui.dp(CARD_W), h = Ui.dp(CARD_H);
        run(thumbs, () -> {
            final Bitmap b = Card.paintBehind(new Face(s.source, NewsDesk.decode(s.picture, w)), w, h, 1f, true);
            post(() -> {
                if (card.getParent() != null) card.take(b);
                else if (b != null) b.recycle();
            });
        });
        return cell;
    }

    private static void run(ExecutorService on, Runnable r) {
        try {
            on.execute(r);
        } catch (RejectedExecutionException closed) {
            // the page has gone
        }
    }

    private void show(int i) {
        if (i == shown || i >= stories.size()) return;
        boolean first = shown < 0;
        if (!first) names.get(shown).setTextColor(0x8FFFFFFF);
        names.get(i).setTextColor(0xFFFFFFFF);
        shown = i;
        rail.to(i, !first);
        final News.Story s = stories.get(i);
        by.setText(s.byline());
        headline.setText(s.title);
        int room = Ui.dp(Ui.clampW(468));
        // large for a few words, smaller for many: whole either way if it can be
        for (float sp : new float[]{32, 28, 24}) {
            headline.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp * Ui.textScale);
            headline.setMaxLines(9);
            headline.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            if (headline.getLineCount() <= 3) break;
        }
        headline.setMaxLines(4);
        summary.setText(s.summary);
        summary.setVisibility(s.summary.isEmpty() ? GONE : VISIBLE);
        qr = null;
        phone.setVisibility(INVISIBLE);
        words.animate().cancel();
        words.setAlpha(1f);
        words.setTranslationX(0f);
        if (!first && !Ui.calm()) {
            words.setAlpha(0f);
            words.setTranslationX(Ui.dpf(14));
            words.animate().alpha(1f).translationX(0f).setDuration(340).setInterpolator(Ui.EASE_DECEL).start();
        }
        final int mine = ++turn;
        final int w = Ui.light ? 960 : 1280, h = w * 9 / 16;
        run(files, () -> {
            if (mine != turn) return;
            final Qr encoded = code(s);
            if (mine != turn) return;
            if (encoded != null) post(() -> {
                if (mine == turn) {
                    qr = encoded;
                    phone.setVisibility(VISIBLE);
                }
            });
            final Bitmap b = compose(NewsDesk.decode(s.picture, w * 3 / 4), w, h);
            if (b != null && mine != turn) {
                b.recycle();
                return;
            }
            post(() -> {
                if (mine == turn && b != null) stage.put(b, !Ui.calm());
                else if (b != null) b.recycle();
            });
        });
    }

    /**
     * The story's whole background: its photograph at the top right, and out of its edges the same
     * colours, soft and deep, over the rest. Painted once behind the screen, so showing it is one picture.
     */
    static Bitmap compose(Bitmap photo, int w, int h) {
        try {
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setHasAlpha(false);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            if (photo == null) {
                p.setShader(new LinearGradient(0, 0, w * 0.5f, h, 0xFF1C2542, 0xFF0A0D18, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                p.setShader(new RadialGradient(w * 0.88f, 0, w * 0.62f, new int[]{0x75FF8A5C, 0x2EFF8A5C, 0x00FF8A5C}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                return out;
            }
            int tone = NewsTile.tone(photo);
            // the photograph melted down to a few colours, spread over the screen
            Bitmap few = Bitmap.createScaledBitmap(photo, 8, 5, true), soft = Bitmap.createScaledBitmap(few, 64, 36, true);
            c.drawBitmap(soft, null, new Rect(0, 0, w, h), p);
            c.drawColor(tone & 0xFFFFFF | 0xB8000000);

            // whole pixels, or the edge shows as a hairline
            float left = Math.round(w * 0.27f), pw = w - left, ph = Math.round(pw * 9 / 16f);
            RectF box = new RectF(left, 0, w, ph);
            int layer = c.saveLayer(box, null);
            float s = Math.max(pw / photo.getWidth(), ph / photo.getHeight());
            Matrix m = new Matrix();
            m.setScale(s, s);
            m.postTranslate(left + (pw - photo.getWidth() * s) / 2f, (ph - photo.getHeight() * s) * 0.28f);
            c.drawBitmap(photo, m, p);
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            p.setShader(new LinearGradient(left, 0, left + pw * 0.62f, 0,
                    new int[]{0x00000000, 0x1F000000, 0x66000000, 0xC2000000, 0xFF000000}, new float[]{0f, 0.20f, 0.48f, 0.74f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(box, p);
            p.setShader(new LinearGradient(0, ph * 0.42f, 0, ph,
                    new int[]{0xFF000000, 0xB8000000, 0x52000000, 0x14000000, 0x00000000}, new float[]{0f, 0.34f, 0.64f, 0.85f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(box, p);
            p.setXfermode(null);
            c.restoreToCount(layer);

            // the words' side, and the foot, deep enough for white whatever the photograph is
            p.setShader(new LinearGradient(0, 0, w * 0.66f, 0, new int[]{0x8F000000, 0x61000000, 0x00000000}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(new LinearGradient(0, h * 0.55f, 0, h, 0x00000000, 0x6B000000, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            return out;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    /** A code for the whole story; for an address too long for one (Google News), a search for its headline. */
    static Qr code(News.Story s) {
        Qr direct = s.url.startsWith("https://") ? Qr.tryEncode(s.url) : null;
        if (direct != null) return direct;
        StringBuilder q = new StringBuilder("https://www.google.com/search?q=");
        int words = 0;
        for (String word : (s.title + " " + s.source).split("\\s+")) {
            String next = android.net.Uri.encode(word);
            if (q.length() + next.length() > 190) break;
            q.append(words++ > 0 ? "+" : "").append(next);
        }
        return words >= 3 ? Qr.tryEncode(q.toString()) : null;
    }

    private void toggleCode() {
        if (coding) {
            hideCode(true);
            return;
        }
        if (qr == null || shown < 0) return;
        coding = true;
        codeAt.removeAllViews();
        codeAt.addView(new SettingsPanel.Code(act, qr), all());
        codeFor.setText(stories.get(shown).title);
        body.animate().cancel();
        body.animate().alpha(0f).setDuration(180).setInterpolator(Ui.SOFT).start();
        View card = code.getChildAt(0);
        code.animate().cancel();
        card.animate().cancel();
        code.setVisibility(VISIBLE);
        code.setAlpha(0f);
        code.animate().alpha(1f).setDuration(200).setInterpolator(Ui.EASE_DECEL).withEndAction(null).start();
        float from = Ui.calm() ? 1f : 0.92f;
        card.setScaleX(from);
        card.setScaleY(from);
        if (from < 1f) card.animate().scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(Ui.EASE_DECEL).start();
        announceForAccessibility(act.getString(R.string.news_read_phone));
    }

    private void hideCode(boolean softly) {
        coding = false;
        code.animate().cancel();
        body.animate().cancel();
        if (!softly) {
            body.setAlpha(1f);
            code.setVisibility(GONE);
            return;
        }
        body.animate().alpha(1f).setDuration(240).setInterpolator(Ui.EASE_DECEL).start();
        code.animate().alpha(0f).setDuration(160).setInterpolator(Ui.EASE_ACCEL).withEndAction(() -> {
            if (!coding) code.setVisibility(GONE);
        }).start();
    }

    /** Back: the code first, then the page. */
    void back() {
        if (coding) hideCode(true);
        else close.run();
    }

    /** Left and Right along the stories; they stop at the ends. With the code up, they wait. */
    void arrow(int key) {
        if (coding) return;
        int to = shown + (key == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : key == android.view.KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0);
        if (to != shown && to >= 0 && to < cards.size()) cards.get(to).requestFocus();
    }

    int shown() {
        return Math.max(0, shown);
    }

    void close() {
        if (!isOpen()) return;
        closing = true;
        way.out(gone);
    }

    @Override
    protected void onDetachedFromWindow() {
        way.jump(0f);
        rail.stop();
        stage.put(null, false);
        files.shutdown();
        thumbs.shutdown();
        super.onDetachedFromWindow();
    }

    /** The row of stories, sliding on one spring that keeps its speed when the next press comes. */
    static final class Rail extends FrameLayout {
        private final View row;
        private final int card, gap, side;
        private final Spring.Mover glide;

        /** Its cards' width, the gaps between them and the margin at each end, in dp. */
        Rail(Context c, View row, int card, int gap, int side) {
            super(c);
            this.card = Ui.dp(card);
            this.gap = Ui.dp(gap);
            this.side = Ui.dp(side);
            this.row = row;
            setClipChildren(false);
            addView(row, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            glide = new Spring.Mover(new Spring(0.42, 0), 0.5f, 0f, v -> row.setTranslationX(-v));
        }

        /** As wide as its stories, not cut at the screen's edge. */
        @Override
        protected void measureChildWithMargins(View child, int wide, int usedW, int tall, int usedH) {
            super.measureChildWithMargins(child, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), 0, tall, usedH);
        }

        void to(int i, boolean glides) {
            int n = ((ViewGroup) row).getChildCount(), step = card + gap;
            int screen = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
            int most = Math.max(0, n * step - gap + 2 * side - screen);
            // the one before stays in sight, so it's plain there's a way back
            int at = Math.max(0, Math.min(most, (i - 1) * step));
            if (glides && !Ui.reduceMotion) glide.to(at);
            else glide.jump(at);
        }

        void stop() {
            glide.stop();
        }
    }

    /** The background: one picture, the next one fading in over it. */
    private static final class Stage extends View {
        private Bitmap now, was;
        private float in = 1f;
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect at = new Rect();
        private android.animation.ValueAnimator fade;

        Stage(Context c) {
            super(c);
        }

        void put(Bitmap b, boolean softly) {
            if (fade != null) fade.cancel();
            was = b != null && softly ? now : null;
            now = b;
            in = 1f;
            if (b != null && android.os.Build.VERSION.SDK_INT >= 24) b.prepareToDraw();
            if (b != null && softly) {
                in = 0f;
                fade = android.animation.ValueAnimator.ofFloat(0f, 1f);
                fade.setDuration(420);
                fade.setInterpolator(Ui.SOFT);
                fade.addUpdateListener(a -> {
                    in = (float) a.getAnimatedValue();
                    if (in >= 1f) was = null;
                    invalidate();
                });
                fade.start();
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            at.set(0, 0, getWidth(), getHeight());
            if (was != null || now == null || in < 1f) c.drawColor(0xFF0D111D);
            if (was != null) {
                p.setAlpha(255);
                c.drawBitmap(was, null, at, p);
            }
            if (now != null) {
                p.setAlpha(Math.round(255 * in));
                c.drawBitmap(now, null, at, p);
            }
        }
    }

    /** A story's card: its photograph, or its publisher's name where it has none. */
    private static final class Face implements Tiles.Painter {
        private final String source;
        private final Bitmap photo;

        Face(String source, Bitmap photo) {
            this.source = source;
            this.photo = photo;
        }

        @Override
        public void paint(Canvas c, int w, int h) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            if (photo != null) {
                NewsTile.cover(photo, c, 0, 0, w, h, p);
                return;
            }
            NewsTile.paper(c, w, h, p);
            android.text.TextPaint t = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
            t.setTypeface(Ui.semibold);
            t.setTextSize(h * 0.15f);
            t.setColor(0xE6FFFFFF);
            t.setTextAlign(Paint.Align.CENTER);
            c.drawText(TextUtils.ellipsize(source, t, w * 0.84f, TextUtils.TruncateAt.END).toString(), w / 2f, h * 0.55f, t);
        }
    }
}

package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * Every widget on one page, shown as it would look on Home with what it says now. Left and Right go
 * along them, Up and Down change the size, OK puts it on Home or takes it off.
 */
final class WidgetGallery extends FrameLayout {
    /** Among the widgets above the apps, in place of a size. */
    static final int TOP = 0;
    /** The order they stand in: what's looked at every day first. */
    static final int[] ORDER = {HomeArrangement.DAILY_NEWS, 1, HomeArrangement.DAILY_DATE, HomeArrangement.DAILY_AUDIO,
            3, 0, 2, HomeArrangement.DAILY_APPS};
    private static final int[] ABOUT = {R.string.gallery_sky, R.string.gallery_stack, R.string.gallery_today, R.string.gallery_recent,
            R.string.gallery_apps, R.string.gallery_date, R.string.gallery_audio, R.string.gallery_news};
    private static final int SIDE = 56, CARD_W = 148, CARD_H = 84, GAP = 18, NAMES = 42, FOOT = 30, WORDS_W = 400, SHOWN_W = 404;

    interface Host {
        /** It's on Home now, wherever on it. */
        boolean onHome(int id);

        /** Its face with what it says now; made on the main thread, painted off it. */
        Tiles.Painter face(int id, int span);

        void add(int id, int span);

        void remove(int id);

        void close();
    }

    private final Activity act;
    private final Host host;
    private final FrameLayout body;
    private final LinearLayout words, row, sizes, sizeHint;
    private final TextView name, about, doing, here;
    private final Face face;
    private final NewsSheet.Rail rail;
    private final GlassFrame.Way way;
    private final ExecutorService painters = Compat.background("gallery", android.os.Process.THREAD_PRIORITY_DEFAULT);
    private final List<Card> cards = new ArrayList<>();
    private final List<TextView> names = new ArrayList<>(), states = new ArrayList<>();
    /** The size picked for each widget while the page is open. */
    private final int[] picked = new int[HomeArrangement.TOTAL_WIDGETS];
    private int shown = -1;
    private volatile int turn;
    /** Which opening the cards belong to: their pictures outlive a change of preview ({@link #turn}), not the page. */
    private volatile int visit;
    private boolean closing;

    WidgetGallery(Activity a, Backdrop b, Host host) {
        super(a);
        act = a;
        this.host = host;
        setVisibility(GONE);
        setClipChildren(false);
        GlassFrame veil = new GlassFrame(a, b, 0, 0.74f);
        veil.edgeLight = false;
        veil.setFocusable(false);
        veil.setOnClickListener(v -> host.close());
        addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body = new FrameLayout(a);
        body.setClipChildren(false);
        addView(body, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(a);
        mark.setImageResource(R.drawable.ic_widgets);
        mark.setColorFilter(0xFFFFB38A);
        head.addView(mark, new LinearLayout.LayoutParams(Ui.dp(17), Ui.dp(17)));
        TextView title = Ui.text(a, 15, Ui.semibold, 0xFFFFFFFF);
        title.setText(R.string.widgets);
        head.addView(title, left(8));
        LayoutParams hl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hl.leftMargin = Ui.dp(SIDE);
        hl.topMargin = Ui.dp(38);
        body.addView(head, hl);

        // ---- the widget in focus: what it's for, how large, and what OK does
        words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        name = Ui.text(a, 32, Ui.semibold, 0xFFFFFFFF);
        name.setLetterSpacing(-0.015f);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name, top(0));
        about = Ui.text(a, 14, Ui.regular, 0xD1FFFFFF);
        about.setSingleLine(false);
        about.setMaxLines(3);
        about.setEllipsize(TextUtils.TruncateAt.END);
        about.setLineSpacing(0, 1.2f);
        words.addView(about, top(9));
        sizes = new LinearLayout(a);
        GradientDrawable trough = new GradientDrawable();
        trough.setCornerRadius(Ui.dpf(18));
        trough.setColor(0x17FFFFFF);
        sizes.setBackground(trough);
        sizes.setPadding(Ui.dp(4), Ui.dp(4), Ui.dp(4), Ui.dp(4));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.topMargin = Ui.dp(20);
        words.addView(sizes, sl);
        here = Ui.text(a, 12, Ui.semibold, 0xFF9DE7D3);
        here.setText(R.string.gallery_on_home);
        here.setGravity(Gravity.CENTER_VERTICAL);
        here.setVisibility(GONE);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(36));
        el.topMargin = Ui.dp(14);
        words.addView(here, el);
        LinearLayout keys = new LinearLayout(a);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        keys.addView(key("OK"));
        doing = Ui.text(a, 12, Ui.medium, 0xE6FFFFFF);
        keys.addView(doing, left(9));
        sizeHint = new LinearLayout(a);
        sizeHint.setGravity(Gravity.CENTER_VERTICAL);
        sizeHint.addView(key("↑ ↓"));
        TextView size = Ui.text(a, 12, Ui.medium, 0xC7FFFFFF);
        size.setText(R.string.tile_size);
        sizeHint.addView(size, left(9));
        keys.addView(sizeHint, left(24));
        words.addView(keys, top(20));
        LayoutParams wl = new LayoutParams(Ui.dp(Ui.clampW(WORDS_W)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.LEFT);
        wl.leftMargin = Ui.dp(SIDE);
        wl.bottomMargin = Ui.dp(FOOT + NAMES + CARD_H + 44);
        body.addView(words, wl);

        face = new Face(a);
        LayoutParams fl = new LayoutParams(Ui.dp(SHOWN_W), Ui.dp(272), Gravity.TOP | Gravity.RIGHT);
        fl.rightMargin = Ui.dp(SIDE);
        fl.topMargin = Ui.dp(62);
        body.addView(face, fl);

        row = new LinearLayout(a);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(Ui.dp(SIDE), 0, Ui.dp(SIDE), 0);
        rail = new NewsSheet.Rail(a, row, CARD_W, GAP, SIDE);
        body.addView(rail, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(CARD_H + NAMES + FOOT), Gravity.BOTTOM));
        way = new GlassFrame.Way(body, p -> {
            setAlpha(Ui.clamp(p, 0f, 1f));
            body.setTranslationY(Ui.calm() ? 0f : Ui.dpf(22) * (1f - p));
        });
    }

    private TextView key(String k) {
        TextView t = Ui.text(act, 9.5f, Ui.semibold, 0xFFFFFFFF);
        t.setText(k);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Ui.dpf(10));
        g.setColor(0x24FFFFFF);
        t.setBackground(g);
        t.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(20)));
        return t;
    }

    private static LinearLayout.LayoutParams left(int dp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = Ui.dp(dp);
        return p;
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

    /** The sizes it comes in, smallest first; those that can stand above the apps have that place too. */
    static int[] spans(int id) {
        if (!HomeArrangement.isDaily(id)) return new int[]{TOP, HomeGrid.WIDE, HomeGrid.LARGE};
        return HomeArrangement.allowsLarge(id) ? new int[]{HomeGrid.SMALL, HomeGrid.WIDE, HomeGrid.LARGE} : new int[]{HomeGrid.SMALL, HomeGrid.WIDE};
    }

    static int spanName(int span) {
        return span == TOP ? R.string.gallery_top : span == HomeGrid.SMALL ? R.string.tile_small : span == HomeGrid.WIDE ? R.string.tile_wide : R.string.tile_large;
    }

    private static int nameOf(int id) {
        return HomeArrangement.isDaily(id) ? HomeArrangement.DAILY_NAMES[id - HomeArrangement.HEADER_COUNT] : HomeActivity.WIDGET_NAMES[id];
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE && !closing;
    }

    void open() {
        closing = false;
        turn++;
        visit++;
        shown = -1;
        for (Card c : cards) c.release();
        row.removeAllViews();
        cards.clear();
        names.clear();
        states.clear();
        face.clear();
        int first = -1;
        for (int i = 0; i < ORDER.length; i++) {
            int id = ORDER[i];
            picked[id] = HomeArrangement.defaultSpan(id);
            row.addView(cell(id, i));
            if (first < 0 && !host.onHome(id)) first = i;
        }
        if (first < 0) first = 0;
        setContentDescription(act.getString(R.string.widgets));
        setVisibility(VISIBLE);
        way.in(Ui.LOW_SHEET_IN, null);
        rail.to(first, false);
        show(first);
        // now, or once it has a size: a view never laid out takes no focus, and the menu this came from hands its own back
        cards.get(first).requestFocus();
        postDelayed(() -> {
            if (isOpen() && shown >= 0 && !cards.get(shown).isFocused()) cards.get(shown).requestFocus();
        }, 60);
    }

    private View cell(final int id, final int i) {
        LinearLayout cell = new LinearLayout(act);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setClipChildren(false);
        final Card card = new Card(act, null, 0xFF1B2338, 15).asContent();
        card.setGrowRoom(GAP / 2f);
        card.deferred = true;
        card.opaque = true;
        card.focusListener = (c, gained) -> {
            if (gained) show(i);
        };
        card.onClick = this::act;
        cell.addView(card, new LinearLayout.LayoutParams(Ui.dp(CARD_W), Ui.dp(CARD_H)));
        TextView t = Ui.text(act, 12, Ui.medium, 0x9EFFFFFF);
        t.setText(nameOf(id));
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams l = top(11);
        l.leftMargin = Ui.dp(2);
        cell.addView(t, l);
        TextView s = Ui.text(act, 10, Ui.medium, 0xFF9DE7D3);
        LinearLayout.LayoutParams sl = top(3);
        sl.leftMargin = Ui.dp(2);
        cell.addView(s, sl);
        cards.add(card);
        names.add(t);
        states.add(s);
        state(i);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(CARD_W), ViewGroup.LayoutParams.MATCH_PARENT);
        if (i > 0) p.leftMargin = Ui.dp(GAP);
        cell.setLayoutParams(p);
        paintCard(i);
        return cell;
    }

    private void paintCard(int i) {
        final Card card = cards.get(i);
        Tiles.Painter f = host.face(ORDER[i], HomeGrid.SMALL);
        final Tiles.Painter p = f instanceof LiveTile ? ((LiveTile) f).small() : f;
        final int w = Ui.dp(CARD_W), h = Ui.dp(CARD_H);
        final int mine = visit;
        run(() -> {
            if (mine != visit) return;
            final Bitmap b = Card.paintBehind(p, w, h, 1f, true);
            if (b != null && mine != visit) {
                b.recycle();
                return;
            }
            post(() -> {
                if (mine == visit && card.getParent() != null) card.take(b);
                else if (b != null) b.recycle();
            });
        });
    }

    private void state(int i) {
        boolean on = host.onHome(ORDER[i]);
        states.get(i).setText(on ? act.getString(R.string.gallery_on_home) : "");
        cards.get(i).setContentDescription(act.getString(nameOf(ORDER[i])) + (on ? ". " + act.getString(R.string.gallery_on_home) : "") + ". " + act.getString(ABOUT[ORDER[i]]));
    }

    private void run(Runnable r) {
        try {
            painters.execute(r);
        } catch (RejectedExecutionException closed) {
            // the page has gone
        }
    }

    private void show(int i) {
        if (i == shown) return;
        boolean first = shown < 0;
        if (!first) names.get(shown).setTextColor(0x9EFFFFFF);
        names.get(i).setTextColor(0xFFFFFFFF);
        shown = i;
        rail.to(i, !first);
        int id = ORDER[i];
        name.setText(nameOf(id));
        about.setText(ABOUT[id]);
        sizes.removeAllViews();
        for (final int span : spans(id)) {
            TextView t = Ui.text(act, 12, Ui.medium, 0xFFFFFFFF);
            t.setText(spanName(span));
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(15), 0, Ui.dp(15), 0);
            t.setOnClickListener(v -> size(span));
            t.setFocusable(false);
            sizes.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(28)));
        }
        words.animate().cancel();
        words.setAlpha(1f);
        words.setTranslationX(0f);
        if (!first && !Ui.calm()) {
            words.setAlpha(0f);
            words.setTranslationX(Ui.dpf(14));
            words.animate().alpha(1f).translationX(0f).setDuration(320).setInterpolator(Ui.EASE_DECEL).start();
        }
        sync();
        preview(!first);
    }

    /** What OK does now, and the size chosen for it; one that's on Home already only comes off. */
    private void sync() {
        int id = ORDER[shown];
        boolean on = host.onHome(id);
        doing.setText(on ? R.string.remove_widget : R.string.gallery_add);
        sizes.setVisibility(on ? GONE : VISIBLE);
        here.setVisibility(on ? VISIBLE : GONE);
        sizeHint.setVisibility(on ? INVISIBLE : VISIBLE);
        int[] spans = spans(id);
        for (int k = 0; k < sizes.getChildCount(); k++) {
            TextView t = (TextView) sizes.getChildAt(k);
            boolean mine = spans[k] == picked[id];
            t.setTextColor(mine ? 0xFF0B0E16 : 0xB8FFFFFF);
            if (mine) {
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(Ui.dpf(14));
                g.setColor(0xF5FFFFFF);
                t.setBackground(g);
            } else t.setBackground(null);
        }
    }

    private void size(int span) {
        if (shown < 0 || host.onHome(ORDER[shown]) || picked[ORDER[shown]] == span) return;
        picked[ORDER[shown]] = span;
        sync();
        preview(true);
        announceForAccessibility(act.getString(spanName(span)));
    }

    /** The widget as large as it stands among the others: a wide one is the large one's width, a small one under half of it. */
    private void preview(final boolean softly) {
        int span = picked[ORDER[shown]];
        if (span == TOP) span = HomeGrid.WIDE;
        final Tiles.Painter p = host.face(ORDER[shown], span);
        final int w = Ui.dp(span == HomeGrid.SMALL ? 190 : SHOWN_W), h = Ui.dp(span == HomeGrid.LARGE ? 272 : 108);
        final int mine = ++turn;
        run(() -> {
            if (mine != turn) return;
            final Bitmap b = Card.paintBehind(p, w, h, 1f, true);
            if (b != null && mine != turn) {
                b.recycle();
                return;
            }
            post(() -> {
                if (mine == turn && b != null) face.put(b, softly && !Ui.calm());
                else if (b != null) b.recycle();
            });
        });
    }

    /** What a widget says changed while the page is open (the news came in, a new story). */
    void refresh(int id) {
        if (!isOpen() || shown < 0) return;
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == id) paintCard(i);
        if (ORDER[shown] == id) preview(true);
    }

    private void act() {
        // a second OK as the page fades doesn't add it twice
        if (!isOpen() || shown < 0) return;
        int id = ORDER[shown];
        if (!host.onHome(id)) {
            host.add(id, picked[id]);
            return;
        }
        host.remove(id);
        state(shown);
        sync();
    }

    void arrow(int code) {
        if (shown < 0) return;
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int to = shown + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            if (to >= 0 && to < cards.size()) cards.get(to).requestFocus();
            return;
        }
        int[] spans = spans(ORDER[shown]);
        int at = 0;
        for (int k = 0; k < spans.length; k++) if (spans[k] == picked[ORDER[shown]]) at = k;
        at += code == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1;
        if (at >= 0 && at < spans.length) size(spans[at]);
    }

    void close() {
        if (!isOpen()) return;
        closing = true;
        way.out(() -> {
            closing = false;
            turn++;
            visit++;
            setVisibility(GONE);
            for (Card c : cards) c.release();
            row.removeAllViews();
            cards.clear();
            names.clear();
            states.clear();
            face.clear();
            shown = -1;
        });
    }

    @Override
    protected void onDetachedFromWindow() {
        way.jump(0f);
        rail.stop();
        face.clear();
        painters.shutdownNow();
        super.onDetachedFromWindow();
    }

    /** The widget itself, in the middle of its room; growing into its next size as that fades in. */
    private static final class Face extends View {
        private final Paint now = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), was = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG),
                rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Bitmap next, last;
        private final RectF box = new RectF();
        private final Matrix fit = new Matrix();
        private float fromW, fromH, wide, tall, in = 1f;
        private final Spring.Mover grow = new Spring.Mover(new Spring(0.40, 0.12), 1f / 256, 1f, v -> {
            in = v;
            invalidate();
        });

        Face(Context c) {
            super(c);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, Ui.dpf(0.75f)));
            rim.setColor(0x33FFFFFF);
        }

        void put(Bitmap b, boolean softly) {
            boolean had = next != null && softly;
            float w = had ? at(fromW, wide) : b.getWidth(), h = had ? at(fromH, tall) : b.getHeight();
            last = had ? next : null;
            if (had) was.setShader(now.getShader());
            else was.setShader(null);
            next = b;
            now.setShader(new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            fromW = w;
            fromH = h;
            wide = b.getWidth();
            tall = b.getHeight();
            grow.jump(had ? 0f : 1f);
            if (had) grow.to(1f);
            invalidate();
        }

        private float at(float from, float to) {
            return from + (to - from) * in;
        }

        void clear() {
            grow.stop();
            in = 1f;
            next = last = null;
            now.setShader(null);
            was.setShader(null);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (next == null) return;
            float w = at(fromW, wide), h = at(fromH, tall), x = (getWidth() - w) / 2f, y = (getHeight() - h) / 2f, r = Ui.dpf(22);
            box.set(x, y, x + w, y + h);
            float a = Ui.clamp(in, 0f, 1f);
            if (last != null && a < 1f) draw(c, last, was, 1f, r);
            draw(c, next, now, last == null ? 1f : a, r);
            c.drawRoundRect(box, r, r, rim);
        }

        private void draw(Canvas c, Bitmap b, Paint p, float alpha, float r) {
            float s = Math.max(box.width() / b.getWidth(), box.height() / b.getHeight());
            fit.setScale(s, s);
            fit.postTranslate(box.centerX() - b.getWidth() * s / 2f, box.centerY() - b.getHeight() * s / 2f);
            p.getShader().setLocalMatrix(fit);
            p.setAlpha(Math.round(255 * alpha));
            c.drawRoundRect(box, r, r, p);
        }
    }
}

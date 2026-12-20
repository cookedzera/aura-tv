package app.aura.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Random;

/**
 * The latest news over photo mode and the screensaver, when it's asked for: bottom left, a card of
 * glass with the story's photograph and headline, one story rolling through it after another. Off until switched on in Settings.
 */
final class LockNews extends FrameLayout {
    /** Per profile: "" off, {@link #PLACE} the News widget's own place, {@link #COUNTRY} all of its country. */
    static final String MODE = "lock_news", PLACE = "place", COUNTRY = "country";
    private static final long TURN_MS = 14_000, CHECK_MS = 5 * 60_000L;
    private static final int CARD_W = 468, CARD_H = 126, RIM = 8, PHOTO_W = 160;

    private final Backdrop backdrop;
    private GlassFrame card;
    /** The story on show and the one that takes its place, by turns. */
    private Face[] faces;
    private int on;
    private boolean overVideo;
    private final Random rnd = new Random();
    private NewsDesk desk;
    private boolean whole, running;
    private String told = "";
    private final Runnable turn = new Runnable() {
        @Override
        public void run() {
            if (!running || desk == null) return;
            desk.move(1);
            postDelayed(this, TURN_MS);
        }
    }, check = new Runnable() {
        @Override
        public void run() {
            if (!running || desk == null) return;
            desk.check();
            postDelayed(this, CHECK_MS);
        }
    };

    LockNews(Context c, Backdrop backdrop) {
        super(c);
        this.backdrop = backdrop;
        setVisibility(GONE);
    }

    /** The card, the first time it's wanted: most never switch it on. */
    private void build() {
        if (card != null) return;
        Context c = getContext();
        card = new GlassFrame(c, backdrop, 30, 0.44f) {
            private final Paint plain = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas canvas) {
                // a film has no blurred copy of itself: dark glass over that
                if (!overVideo) super.onDraw(canvas);
                else {
                    plain.setColor(0xB814161C);
                    canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, plain);
                }
            }
        };
        if (!Ui.light) card.setElevation(Ui.dpf(14));
        faces = new Face[]{new Face(c), new Face(c)};
        for (Face f : faces) {
            f.setAlpha(0f);
            card.addView(f, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LayoutParams l = new LayoutParams(Ui.dp(CARD_W), Ui.dp(CARD_H), Gravity.BOTTOM | Gravity.LEFT);
        l.leftMargin = Ui.dp(52);
        l.bottomMargin = Ui.dp(46);
        addView(card, l);
    }

    /** One story as the card shows it: its photograph, set into the glass, and its words. */
    private static final class Face extends LinearLayout {
        final ImageView photo;
        final LinearLayout words;
        final TextView place, title, by;

        Face(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            photo = new ImageView(c);
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            photo.setClipToOutline(true);
            photo.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    // the glass's own corner, less the glass around it
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(30 - RIM));
                }
            });
            LayoutParams pl = new LayoutParams(Ui.dp(PHOTO_W), ViewGroup.LayoutParams.MATCH_PARENT);
            pl.leftMargin = pl.topMargin = pl.bottomMargin = Ui.dp(RIM);
            addView(photo, pl);
            words = new LinearLayout(c);
            words.setOrientation(VERTICAL);
            words.setPadding(Ui.dp(18), 0, Ui.dp(22), 0);
            place = Ui.text(c, 12, Ui.semibold, 0xFFFFC9A8);
            place.setSingleLine(true);
            place.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(place);
            title = Ui.text(c, 17, Ui.semibold, 0xFFFFFFFF);
            title.setSingleLine(false);
            title.setMaxLines(3);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setLetterSpacing(-0.012f);
            title.setLineSpacing(0, 1.04f);
            words.addView(title, below(3));
            by = Ui.text(c, 12, Ui.medium, 0xB3FFFFFF);
            by.setSingleLine(true);
            by.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(by, below(5));
            addView(words, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        private static LayoutParams below(int top) {
            LayoutParams l = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            l.topMargin = Ui.dp(top);
            return l;
        }

        void fill(NewsTile s) {
            photo.setImageBitmap(s.photo);
            photo.setVisibility(s.photo != null ? VISIBLE : GONE);
            place.setText(s.place);
            title.setText(s.title);
            // a long headline in smaller letters rather than cut short
            int room = Ui.dp(CARD_W - 40 - (s.photo != null ? PHOTO_W + RIM : 0));
            for (float size : new float[]{17f, 16f, 15f}) {
                title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size * Ui.textScale);
                if (new android.text.StaticLayout(s.title, title.getPaint(), room, android.text.Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false).getLineCount() <= 3) break;
            }
            by.setText(s.by);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }
    }

    /** It stands over a moving film now, not over a photograph. */
    void overVideo(boolean on) {
        if (overVideo == on) return;
        overVideo = on;
        if (card != null) card.invalidate();
    }

    static String mode(Context c) {
        return Profiles.kids(c) ? "" : Prefs.of(c).getString(MODE, "");
    }

    /** The settings it steps through here: where the whole country is already read, that is its one place. */
    static String[] modes(Context c) {
        return News.region(c).isEmpty() && !News.follows(c) ? new String[]{"", COUNTRY} : new String[]{"", PLACE, COUNTRY};
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    boolean running() {
        return running;
    }

    /** Shown if it's switched on; it comes in once a story is ready. True if it will. */
    boolean start() {
        String mode = mode(getContext());
        if (mode.isEmpty()) {
            stop();
            return false;
        }
        boolean all = mode.equals(COUNTRY);
        if (running && whole == all) return true;
        stop();
        build();
        running = true;
        whole = all;
        told = "";
        setAlpha(0f);
        setVisibility(VISIBLE);
        desk = new NewsDesk(getContext(), all, Ui.dp(PHOTO_W), this::changed);
        check.run();
        postDelayed(turn, TURN_MS);
        return true;
    }

    void stop() {
        running = false;
        removeCallbacks(turn);
        removeCallbacks(check);
        animate().cancel();
        if (card != null) {
            card.animate().cancel();
            card.setTranslationX(0f);
            card.setTranslationY(0f);
        }
        for (Face f : card != null ? faces : new Face[0]) {
            f.animate().cancel();
            f.words.animate().cancel();
            f.photo.setImageDrawable(null);
            f.setAlpha(0f);
        }
        if (desk != null) desk.close();
        desk = null;
        setVisibility(GONE);
    }

    private void changed() {
        if (!running || desk == null || desk.stories().isEmpty()) return;
        final NewsTile next = desk.face(HomeGrid.WIDE);
        // the same story a minute older: only its age
        if (next.title.equals(told)) {
            // its picture may have come since
            if ((next.photo != null) != (faces[on].photo.getVisibility() == VISIBLE)) faces[on].fill(next);
            else faces[on].by.setText(next.by);
            return;
        }
        boolean first = told.isEmpty(), calm = Ui.calm();
        told = next.title;
        Face was = faces[on], now = faces[on = 1 - on];
        for (Face f : faces) f.words.animate().cancel();
        now.animate().cancel();
        was.animate().cancel();
        now.fill(next);
        now.bringToFront();
        if (first) {
            was.setAlpha(0f);
            now.setAlpha(1f);
            now.words.setTranslationY(0f);
            card.setTranslationY(calm ? 0f : Ui.dpf(18));
            card.animate().translationY(0f).setDuration(calm ? 0 : 1200).setInterpolator(Ui.EMPHASIZED).start();
            animate().alpha(1f).setDuration(calm ? 200 : 900).setInterpolator(Ui.SOFT).start();
            return;
        }
        // the glass stays and the stories roll through it, words a little ahead of the picture behind them
        now.setAlpha(0f);
        now.words.setTranslationY(calm ? 0f : Ui.dpf(26));
        now.animate().alpha(1f).setStartDelay(calm ? 0 : 200).setDuration(calm ? 200 : 620).setInterpolator(Ui.SOFT).start();
        now.words.animate().translationY(0f).setStartDelay(calm ? 0 : 200).setDuration(calm ? 0 : 900).setInterpolator(Ui.EMPHASIZED).start();
        was.animate().alpha(0f).setStartDelay(0).setDuration(calm ? 200 : 300).setInterpolator(Ui.SOFT).withEndAction(() -> was.photo.setImageDrawable(null)).start();
        was.words.animate().translationY(calm ? 0f : -Ui.dpf(22)).setStartDelay(0).setDuration(calm ? 0 : 340).setInterpolator(Ui.SOFT).start();
        // never on the very same pixels for long
        card.animate().translationX(rnd.nextInt(Ui.dp(12))).translationY(-rnd.nextInt(Ui.dp(10))).setDuration(calm ? 0 : 1400)
                .setInterpolator(Ui.SOFT).withEndAction(card::invalidate).start();
    }

    /** Behind an app or a dark screen no story turns and nothing is read. */
    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (!running) return;
        removeCallbacks(turn);
        removeCallbacks(check);
        if (visibility != VISIBLE) return;
        check.run();
        postDelayed(turn, TURN_MS);
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }
}

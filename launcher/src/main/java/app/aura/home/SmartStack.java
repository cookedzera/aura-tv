package app.aura.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ComposeShader;
import android.graphics.LightingColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * A smart stack, like Apple's: one card at a time, each full-bleed (a show's artwork, or an app's
 * own colour with its white mark), turning to the next on its own. Cards flip vertically: the old
 * one lifts away as the new one rises in, its picture moving a little further than its words for
 * depth, while a pill slides down the indicator on the right. Up on the remote flips by hand. It
 * holds still while focused, so OK always opens the card you're looking at, and between flips it
 * costs nothing: no animation runs while a card is simply on show.
 */
final class SmartStack extends FrameLayout {
    /** The cards' size in pixels once laid out (0 before): their pictures are read no larger than drawn. */
    static volatile int artW, artH;
    /** How wide a small card is beside the stack's own width. */
    static final float SIDE = 0.52f;

    /**
     * A picture saved on this TV, for a card. A portrait one (a film's poster) stands full height on
     * the card's right, or fills one of the smaller cards beside it, so it's read as wide as those;
     * a wide one covers the card. Read at
     * {@code minWidth} as before, a poster held some sixteen times the pixels it was drawn with, and
     * a few of them at once were among the largest things home kept. Before the stack has a size,
     * {@code minWidth} wide as before.
     */
    static Bitmap picture(String path, int minWidth) {
        int w = artW, h = artH;
        if (path == null || path.isEmpty() || w <= 0 || h <= 0) return Continue.picture(path, minWidth);
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        // a little over the card's own size, for the card growing as it takes focus
        int gw = Math.round(w * 1.1f), gh = Math.round(h * 1.1f);
        return wide(o.outWidth, o.outHeight, w, h) ? Continue.picture(path, gw, gh)
                : Continue.picture(path, Math.round(w * SIDE), gh);
    }

    /** A picture {@code bw} x {@code bh} wide enough to fill a {@code w} x {@code h} card; narrower ones stand on its right. */
    static boolean wide(float bw, float bh, int w, int h) {
        return bw / bh >= w / (float) h * 0.6f;
    }

    static final class Slide {
        String kicker, title, sub;
        Bitmap art;          // a show's artwork, drawn edge to edge
        Tiles.Painter mark;  // or an app's mark, on its colour
        Drawable icon;       // the app's own icon, in the chip beside the kicker
        int color = 0xFF8AA0C0;
        float progress;
        Intent intent;
        String label;
        /** Something new (an episode out today): a small badge says so. */
        boolean fresh;
        /** Its kicker tells something the title and line don't ("New episode out"): it's shown, not only read out. */
        boolean lead;
        /** How long it stays before the stack turns; things you're watching stay longer. */
        long dwellMs = 7_000;
        /** The shade's colour, taken from the artwork once and kept. */
        int tone;
        /** A tiny blurred copy of the artwork, for the fill beside a picture narrower than the card. */
        Bitmap blur;
        /** What the stack learns this card as (see {@link Taste}): a title's key, or an app's. */
        String key;
        String programmePackage;
        /** Holding OK offers to leave it out with these words ("Not interested"), or null. */
        String decline;
        /** A few lines about the episode or film (and how much is left), shown on hold-OK. */
        String note;
        /** What OK does when it isn't opening something (a sheet in Control Center), or null. */
        Runnable action;
        /** {@code art} was painted before the app's logo was lifted: it's painted again once it is, and never carried over. */
        boolean partial;
    }

    interface Listener {
        void onSlide(Slide s);
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Page[] pages = new Page[2];
    private final Dots dots;
    private final List<Slide> slides = new ArrayList<>();
    private final Path clipPath = new Path();
    private final GradientDrawable bg;
    /** The colour {@link #bg} was last given: setColor asks for a frame even when it's the same one. */
    private int bgColor = 0x3810131A;
    private final float cornerRadius;
    private int at, front;
    private boolean held, running, flipping, wasOpaque;
    Listener listener;
    interface Inline { boolean visible(); }
    Inline inlineVisible;

    boolean canFlip() { return pages[1] != null && slides.size() > 1; }

    private final Runnable advance = new Runnable() {
        @Override
        public void run() {
            if (!held && canFlip()) {
                if (isShown()) show(at + 1, 1);
                else if (inlineVisible != null && inlineVisible.visible()) showUnseen(at + 1);
            }
            schedule();
        }
    };

    SmartStack(Context c, float radiusDp) {
        this(c, radiusDp, false);
    }

    /** {@code small}: one of the two cards beside the stack, which hold a single card and never turn. */
    SmartStack(Context c, float radiusDp, boolean small) {
        super(c);
        cornerRadius = Ui.dpf(radiusDp);
        final float r = cornerRadius;
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
        setClipToOutline(true);
        // Rounded translucent smoked glass lets Widget's live wallpaper blur harmonise across all corners.
        bg = new GradientDrawable();
        bg.setCornerRadius(r);
        bg.setColor(0x3810131A);
        setBackground(bg);
        pages[0] = new Page(c, this::syncOpaque, small);
        addView(pages[0], new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (small) {
            dots = null;
            flipHint = null;
        } else {
            pages[1] = new Page(c, this::syncOpaque, false);
            addView(pages[1], new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            pages[1].setAlpha(0f);
            pages[1].setVisibility(View.INVISIBLE);
            dots = new Dots(c);
            LayoutParams dl = new LayoutParams(Ui.dp(14), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
            dl.rightMargin = Ui.dp(9);
            addView(dots, dl);
            flipHint = Ui.text(c, 8.5f, Ui.semibold, 0xE6FFFFFF);
            flipHint.setText(R.string.next_card_hint);
            flipHint.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius(Ui.dpf(10));
            pill.setColor(0x52000000);
            pill.setStroke(Ui.hair(), 0x47FFFFFF);
            flipHint.setBackground(pill);
            flipHint.setAlpha(0f);
            flipHint.setVisibility(GONE);
            LayoutParams fl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            fl.topMargin = Ui.dp(11);
            fl.rightMargin = Ui.dp(24);
            addView(flipHint, fl);
        }
    }

    private final TextView flipHint;
    private boolean focused;
    private List<Slide> pendingSlides;

    boolean hasMultiple() {
        return pages[1] != null && slides.size() > 1;
    }

    /** Shows the subtle "↑ Next" micro-pill only while the stack has remote focus and multiple cards. */
    void setFocused(boolean on) {
        if (focused == on) return;
        focused = on;
        if (!on && pendingSlides != null) {
            List<Slide> next = pendingSlides;
            pendingSlides = null;
            setSlides(next);
        }
        syncHint();
    }

    private void syncHint() {
        if (flipHint == null) return;
        boolean show = focused && slides.size() > 1;
        flipHint.animate().cancel();
        if (show) {
            flipHint.setVisibility(VISIBLE);
            if (Ui.light || Ui.reduceMotion) flipHint.setAlpha(1f);
            else flipHint.animate().alpha(1f).setDuration(220).setStartDelay(0).setInterpolator(Ui.EASE_DECEL).start();
        } else if (flipHint.getVisibility() == VISIBLE) {
            if (Ui.light || Ui.reduceMotion) {
                flipHint.setAlpha(0f);
                flipHint.setVisibility(GONE);
            } else {
                flipHint.animate().alpha(0f).setDuration(150).setStartDelay(0).setInterpolator(Ui.EASE_STANDARD)
                        .withEndAction(() -> {
                            if (!focused || slides.size() <= 1) flipHint.setVisibility(GONE);
                        }).start();
            }
        }
    }

    boolean coversOpaque() {
        return Ui.light && !flipping && pages[front].getVisibility() == View.VISIBLE
                && pages[front].getAlpha() == 1f && pages[front].art.hasOpaqueBaked();
    }

    private void syncOpaque() {
        boolean now = coversOpaque();
        tintBg(now);
        if (now != wasOpaque) {
            wasOpaque = now;
            invalidate();
            if (getParent() instanceof View) ((View) getParent()).invalidate();
        }
    }

    @Override
    public void draw(Canvas c) {
        tintBg(coversOpaque());
        super.draw(c);
    }

    /**
     * The smoked glass behind the cards, gone while an opaque card covers it (Light mode). Only
     * when it changes: a drawable given a colour asks for another frame, and asked on every draw
     * the stack, and with it the whole screen on a TV that redraws all of it, never stopped drawing.
     */
    private void tintBg(boolean opaque) {
        int want = opaque ? 0 : 0x3810131A;
        if (want == bgColor) return;
        bgColor = want;
        bg.setColor(want);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        clipPath.reset();
        clipPath.addRoundRect(0, 0, w, h, cornerRadius, cornerRadius, Path.Direction.CW);
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        if (!c.isHardwareAccelerated() && !clipPath.isEmpty()) {
            int sc = c.save();
            c.clipPath(clipPath);
            super.dispatchDraw(c);
            c.restoreToCount(sc);
            return;
        }
        super.dispatchDraw(c);
    }

    /** Fades between pages without an offscreen layer, like the other glass. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    /**
     * New cards. The same cards in the same order (a routine refresh) keep the one on show
     * exactly as it is: no flicker, no restart, only a progress bar that moved is redrawn.
     */
    void setSlides(List<Slide> next) {
        pendingSlides = null;
        // Freeze the whole action, including its intent, until focus leaves. A pinned first
        // card can safely acquire more pages under it without moving the destination.
        if (focused && current() != null && !next.isEmpty()
                && !(pinned && at == 0 && sameCard(current(), next.get(0)))) {
            pendingSlides = new ArrayList<>(next);
            return;
        }
        if (next.isEmpty()) {
            handler.removeCallbacks(advance);
            slides.clear();
            at = 0;
            settle();
            for (Page pg : pages) {
                if (pg == null) continue;
                pg.bound = null;
                pg.art.set(null);
                pg.icon.setImageDrawable(null);
                pg.setVisibility(INVISIBLE);
            }
            if (dots != null) dots.setCount(0);
            setContentDescription(null);
            syncOpaque();
            return;
        }
        Slide keep = current();
        boolean same = next.size() == slides.size();
        for (int i = 0; same && i < next.size(); i++) same = sameCard(next.get(i), slides.get(i));
        if (same && !slides.isEmpty()) {
            int curW = getWidth();
            for (int i = 0; i < next.size(); i++) {
                Slide old = slides.get(i), n = next.get(i);
                // an app card's picture and every card's tone are worked out once; keep them while size matches
                boolean sizeOk = old.art != null && (curW <= 0 || Math.abs(old.art.getWidth() - curW) <= curW * 0.15f);
                if (n.art == null && n.mark != null && old.mark != null && !old.partial && sizeOk) n.art = old.art;
                if (n.tone == 0) n.tone = old.tone;
                if (n.blur == null && n.art == old.art) n.blur = old.blur;
            }
            slides.clear();
            slides.addAll(next);
            // the card kept from before a restart had no icon yet
            Slide now = slides.get(at);
            if ((keep.icon == null) != (now.icon == null) || (keep.mark == null) != (now.mark == null)) pages[front].bind(now, true);
            else pages[front].refresh(now);
            return;
        }
        slides.clear();
        slides.addAll(next);
        int to = 0;
        for (int i = 0; keep != null && i < slides.size(); i++) if (sameCard(slides.get(i), keep)) to = i;
        if (dots != null) dots.setCount(slides.size());
        syncHint();
        if (slides.isEmpty()) {
            at = 0;
            settle();
            pages[front].clear();
            return;
        }
        // fresh cards arriving while one is on show (a new episode, something just watched) fade in
        // over it rather than cutting; the first cards, or an unseen stack, just appear
        show(to, keep != null && isShown() && !sameCard(slides.get(to), keep) ? 2 : 0);
        if (running) schedule();
    }

    /** What TalkBack says for a card: its kind, title and line, without the marks drawn around them. */
    private static String spoken(Slide s) {
        StringBuilder b = new StringBuilder();
        for (String part : new String[]{s.kicker, s.title, s.sub}) {
            if (part == null) continue;
            String said = part.replaceAll("\\s*\u00B7\\s*", ", ").replaceAll("^[^\\p{L}\\p{N}]+", "").trim();
            if (said.isEmpty()) continue;
            if (b.length() > 0) b.append(", ");
            b.append(said);
        }
        return b.toString();
    }

    private static boolean sameCard(Slide a, Slide b) {
        return TextUtils.equals(a.title, b.title) && TextUtils.equals(a.kicker, b.kicker) && TextUtils.equals(a.sub, b.sub);
    }

    Slide current() {
        return slides.isEmpty() ? null : slides.get(Compat.mod(at, slides.size()));
    }

    /**
     * While focused, covered or resting (home racked in Light mode) the stack holds still: no turn,
     * no clock left waking it, and a flip under way goes straight to its end.
     */
    void hold(boolean h) {
        boolean was = held;
        held = h;
        if (dots != null) dots.setLit(h);
        if (h == was) return;
        if (h) {
            handler.removeCallbacks(advance);
            settle();
        } else if (running) {
            schedule();
        }
    }

    /** Both pages at rest, the one on show in front, and the pill on its dot. */
    private void settle() {
        flipping = false;
        for (int i = 0; i < pages.length; i++) {
            Page pg = pages[i];
            if (pg == null) continue;
            pg.animate().cancel();
            pg.art.animate().cancel();
            pg.settle();
            pg.setAlpha(i == front ? 1f : 0f);
            pg.setVisibility(i == front ? View.VISIBLE : View.INVISIBLE);
        }
        if (dots != null) dots.settle();
        syncOpaque();
    }

    /** Up on the remote: the next card now, and the clock starts again from it. */
    boolean pinned;
    void first() {
        if (!slides.isEmpty() && at != 0) {
            settle();
            show(0, 0);
        }
    }

    void flip() {
        if (slides.size() < 2) return;
        if (isShown()) show(at + 1, 1);
        else showUnseen(at + 1);
        if (running) schedule();
    }

    void start() {
        running = true;
        schedule();
    }

    void stop() {
        running = false;
        handler.removeCallbacks(advance);
        settle();
    }

    private void schedule() {
        handler.removeCallbacks(advance);
        // held, the clock starts again when the hold ends (see hold)
        if (pinned || held || slides.size() < 2) return;
        handler.postDelayed(advance, current().dwellMs);
    }

    /** The card on this hidden stack isn't the one it's at: painted when the stack is next seen. */
    private boolean owed;
    /** A turn made by {@link #showUnseen} is under way. */
    private boolean unseen;

    /**
     * Turns to card {@code i} while only the stack's tile among the apps shows it: the tile hears of it,
     * but this card, hidden, isn't painted every few seconds for nobody to see.
     */
    private void showUnseen(int i) {
        unseen = true;
        show(i, 0);
        unseen = false;
    }

    @Override
    protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (owed && visibility == View.VISIBLE && isShown() && !slides.isEmpty()) {
            owed = false;
            pages[front].bind(slides.get(at), getWidth() > 0);
        }
    }

    /** Shows card {@code i}; {@code dir} 1 flips up to it, 2 fades to it in place, 0 shows it in place. */
    private void show(int i, int dir) {
        if (slides.isEmpty()) return;
        if (pages[1] == null) dir = 0;
        at = Compat.mod(i, slides.size());
        Slide s = slides.get(at);
        setContentDescription(spoken(s));
        if (dots != null) dots.moveTo(at, dir != 0);
        if (dir == 0) {
            // straight to it, even if a flip was under way: both pages back to rest first
            flipping = false;
            for (Page pg : pages) {
                if (pg == null) continue;
                pg.animate().cancel();
                pg.art.animate().cancel();
                pg.settle();
            }
            pages[front].setVisibility(View.VISIBLE);
            owed = unseen;
            if (!unseen) pages[front].bind(s, false);
            pages[front].setAlpha(1f);
            if (pages[1 - front] != null) {
                pages[1 - front].setAlpha(0f);
                pages[1 - front].setVisibility(View.INVISIBLE);
            }
            syncOpaque();
        } else {
            Page in = pages[1 - front], out = pages[front];
            in.animate().cancel();
            out.animate().cancel();
            flipping = true;
            in.setVisibility(View.VISIBLE);
            out.setVisibility(View.VISIBLE);
            // its picture drawn before the flip starts, not a frame into it
            owed = false;
            in.bind(s, true);
            in.bringToFront();
            if (dots != null) dots.bringToFront();
            float lift = dir == 2 || Ui.reduceMotion ? 0f : Ui.dpf(26);
            Runnable endOut = () -> {
                out.settle();
                out.setVisibility(View.INVISIBLE);
                flipping = false;
                syncOpaque();
            };
            if (Ui.light) {
                out.animate().translationY(-lift).alpha(0f).setStartDelay(0)
                        .setDuration(Ui.CLOSE).setInterpolator(Ui.EASE_STANDARD).withEndAction(endOut).start();
                in.setTranslationY(lift);
                in.setAlpha(0f);
                in.animate().translationY(0f).alpha(1f).setStartDelay(0)
                        .setDuration(200).setInterpolator(Ui.EASE_DECEL).start();
                in.art.animate().cancel();
                in.art.setTranslationY(0f);
            } else {
                // the old card lifts away as the new one rises from just below. Only position and
                // fade move: no scaling and no offscreen layers, which cost this TV's GPU a frame each
                out.animate().translationY(-lift).alpha(0f).setStartDelay(0)
                        .setDuration(520).setInterpolator(Ui.EMPHASIZED).withEndAction(endOut).start();
                in.setTranslationY(lift);
                in.setAlpha(0f);
                in.animate().translationY(0f).alpha(1f).setStartDelay(60)
                        .setDuration(640).setInterpolator(Ui.EMPHASIZED).start();
                // the picture travels further than the words: depth without any extra drawing later
                if (Ui.reduceMotion) {
                    in.art.animate().cancel();
                    in.art.setTranslationY(0f);
                } else {
                    in.art.setTranslationY(lift * 0.6f);
                    in.art.animate().translationY(0f).setStartDelay(60).setDuration(760).setInterpolator(Ui.EMPHASIZED).start();
                }
            }
            front = 1 - front;
            syncOpaque();
        }
        if (listener != null) listener.onSlide(s);
    }

    /** One card: the picture, a shade in its own colour, a header chip, the words, and how far along. */
    private static final class Page extends FrameLayout {
        final ArtView art;
        final ImageView icon;
        final View tint, floor;
        final TextView kicker, badge, title, sub;
        final HomeActivity.Meter bar;

        private final boolean small;

        Page(Context c, Runnable onStateChange, boolean small) {
            super(c);
            this.small = small;
            // the stack says what's on its card (see show): its words aren't read out a second time
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            art = new ArtView(c, small);
            addView(art, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            // two soft shades: the card's own colour from the left, and a darker floor for the words
            tint = new View(c);
            addView(tint, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            floor = new View(c);
            floor.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xD9000000, 0x66000000, 0x00000000}));
            addView(floor, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            art.bindOverlays(tint, floor, onStateChange);

            LinearLayout content = new LinearLayout(c);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(Ui.dp(15), Ui.dp(14), Ui.dp(small ? 12 : 30), Ui.dp(15));

            LinearLayout head = new LinearLayout(c);
            head.setGravity(Gravity.CENTER_VERTICAL);
            icon = new ImageView(c);
            icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            icon.setClipToOutline(true);
            icon.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(5.5f));
                }
            });
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dp(20), Ui.dp(20));
            il.rightMargin = Ui.dp(8);
            head.addView(icon, il);
            kicker = Ui.text(c, small ? 10.5f : 11.5f, Ui.medium, 0xD9FFFFFF);
            Ui.lift(kicker, 5);
            Ui.shrinkToWidth(kicker, 9f);
            head.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
            badge = Ui.text(c, 9, Ui.semibold, 0xFF15171B);
            badge.setText(R.string.new_badge);
            badge.setPadding(Ui.dp(6), Ui.dp(2), Ui.dp(6), Ui.dp(2));
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(0xF2FFFFFF);
            pill.setCornerRadius(Ui.dpf(8));
            badge.setBackground(pill);
            badge.setVisibility(View.GONE);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bl.leftMargin = Ui.dp(8);
            head.addView(badge, bl);
            content.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            content.addView(new View(c), new LinearLayout.LayoutParams(1, 0, 1f));
            // with the other words, over the card's dark floor: up in the picture it met skies and faces
            content.addView(kicker, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            title = Ui.text(c, small ? 15 : 19, Ui.semibold, 0xFFFFFFFF);
            title.setIncludeFontPadding(true);
            title.setLetterSpacing(-0.02f);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setMaxWidth(Ui.dp(250));
            content.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            sub = Ui.text(c, 11, Ui.medium, 0xD9FFFFFF);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setMaxWidth(Ui.dp(250));
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sl.topMargin = Ui.dp(2);
            content.addView(sub, sl);
            bar = new HomeActivity.Meter(c);
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(Ui.dp(150), Ui.dp(3));
            pl.topMargin = Ui.dp(8);
            content.addView(bar, pl);
            addView(content, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        /** Back to rest after a flip, ready to be used again. */
        void settle() {
            setTranslationY(0f);
            setScaleX(1f);
            setScaleY(1f);
            art.setTranslationY(0f);
        }

        /** The slide on this page now: a picture finished for one dealt away since is not put up. */
        private Slide bound;
        private OnLayoutChangeListener pendingArt;
        private GradientDrawable tintBg;
        private final int[] tintColors = new int[3];

        void clear() {
            bound = null;
            if (pendingArt != null) {
                removeOnLayoutChangeListener(pendingArt);
                pendingArt = null;
            }
            kicker.setText("");
            title.setText("");
            sub.setText("");
            badge.setVisibility(View.GONE);
            icon.setVisibility(View.GONE);
            bar.setVisibility(View.GONE);
            art.set(null);
        }

        private int textRoom() {
            int w = getWidth();
            if (small) return w > 0 ? w - Ui.dp(27) : Ui.dp(160);
            return w > 0 ? Math.min(Ui.dp(440), Math.max(Ui.dp(240), w - Ui.dp(45))) : Ui.dp(250);
        }

        private void syncMetrics() {
            int room = textRoom();
            title.setMaxWidth(room);
            sub.setMaxWidth(room);
            ViewGroup.LayoutParams lp = bar.getLayoutParams();
            int bw = room;
            if (lp != null && lp.width != bw) {
                lp.width = bw;
                bar.setLayoutParams(lp);
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (w > 0 && w != ow) {
                syncMetrics();
                // asked for in the middle of a layout, a new width is dropped by Android: the words kept
                // the room of the card's old size. Once more when this layout is over
                post(this::refit);
                if (bound != null) {
                    fitTitle(bound);
                    refresh(bound);
                    if (bound.mark != null && bound.art != null && Math.abs(bound.art.getWidth() - w) > w * 0.15f) {
                        bound.art = null;
                        final Slide cur = bound;
                        post(() -> drawArt(cur));
                    }
                }
            }
        }

        private void refit() {
            syncMetrics();
            bar.requestLayout();
            if (bound == null) return;
            fitTitle(bound);
            refresh(bound);
        }

        private void fitTitle(Slide s) {
            int room = textRoom();
            String name = s.title == null ? "" : s.title;
            android.graphics.Paint m = new android.graphics.Paint(title.getPaint());
            float big = small ? 15 : 19, least = small ? 13 : 17;
            m.setTextSize(Ui.scaled * least);
            if (m.measureText(name) <= room) Ui.fit(title, name, room, big, least);
            else Ui.fitLines(title, name, room, 2, least, small ? 11 : 13);
        }

        void bind(Slide s, boolean drawNow) {
            bound = s;
            syncMetrics();
            kicker.setText(s.lead ? s.kicker : "");
            kicker.setVisibility(s.lead ? VISIBLE : GONE);
            badge.setVisibility(s.fresh ? View.VISIBLE : View.GONE);
            // its own copy: a drawable shared with the app's tile would fight over bounds and redraws
            Drawable.ConstantState cs = s.icon != null ? s.icon.getConstantState() : null;
            icon.setImageDrawable(cs != null ? cs.newDrawable(getResources()).mutate() : s.icon);
            icon.setVisibility(s.icon != null ? View.VISIBLE : View.GONE);
            // a long name (a film's full title) takes a second line rather than being cut short
            fitTitle(s);
            refresh(s);
            if (s.art != null) {
                shade(s);
                art.set(s);
            } else if (drawNow && getWidth() > 0 && getHeight() > 0) {
                drawArt(s);
            } else {
                art.set(null);
                // an app card's picture is drawn once, then kept on the slide and reused
                post(() -> drawArt(s));
            }
        }

        /**
         * Draws an app card's picture at the page's size. A page with no size yet (the widgets are
         * hidden in the tvOS style) draws it the moment it's laid out, never at a pixel's width.
         */
        private void drawArt(Slide s) {
            if (s != bound) return;
            if (pendingArt != null) {
                removeOnLayoutChangeListener(pendingArt);
                pendingArt = null;
            }
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) {
                pendingArt = new OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                        if (r - l <= 0 || b - t <= 0) return;
                        removeOnLayoutChangeListener(this);
                        if (pendingArt == this) pendingArt = null;
                        drawArt(s);
                    }
                };
                addOnLayoutChangeListener(pendingArt);
                return;
            }
            if (s.art == null || (s.mark != null && Math.abs(s.art.getWidth() - w) > w * 0.15f)) {
                s.art = markArt(s, w, h);
            }
            shade(s);
            art.set(s);
        }

        /** What can change on a card while it's on show: its line and how far along. */
        void refresh(Slide s) {
            Ui.fit(sub, s.sub == null ? "" : s.sub, textRoom(), small ? 10.5f : 11.5f, 9);
            sub.setVisibility(s.sub == null || s.sub.isEmpty() ? View.GONE : View.VISIBLE);
            bar.set(s.progress);
            bar.setVisibility(s.progress > 0f ? View.VISIBLE : View.GONE);
        }

        /** The left shade takes the artwork's own colour, deepened, so each card has its mood. */
        private void shade(Slide s) {
            // an app card is already its own colour; a show's artwork gives up its average
            if (s.tone == 0) s.tone = s.mark != null ? s.color : Ui.tone(s.art, s.color);
            int deep = Ui.mix(s.tone, 0xFF000000, 0.62f);
            // the picture is the card: a breath of its own colour at the words' side, the floor does the rest
            tintColors[0] = Ui.withAlpha(deep, s.mark != null ? 0 : 0x66);
            tintColors[1] = Ui.withAlpha(deep, s.mark != null ? 0 : 0x1A);
            tintColors[2] = Ui.withAlpha(deep, 0);
            if (tintBg == null) {
                tintBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, tintColors);
                tint.setBackground(tintBg);
            } else {
                tintBg.setColors(tintColors);
            }
        }

        /** An app's card: its own colour, its white mark on the right where there's room for it; null when memory is short. */
        private Bitmap markArt(Slide s, int w, int h) {
            Bitmap b = null;
            try {
                b = Bitmap.createBitmap(w, h, Ui.light ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(b);
                Paint p = new Paint();
                p.setShader(Tiles.brand(s.color, h));
                c.drawRect(0, 0, w, h, p);
                int mw = Math.round(w * 0.42f), mh = Math.round(mw * 9 / 16f);
                s.partial = false;
                if (small && s.mark != null) {
                    // its icon stands at the top and its name below: the mark would say it a third time
                    return b;
                }
                if (s.mark != null && mw > 0 && mh > 0) {
                    c.save();
                    c.translate(w - mw - w * 0.09f, (h - mh) / 2f);
                    // a logo not lifted yet is lifted behind the screen and left out for now; once it
                    // lands the card is painted again, whole, into a bitmap of its own (this one may
                    // be on screen until then)
                    s.partial = !Tiles.paint(s.mark, c, mw, mh, () -> {
                        s.art = null;
                        if (bound == s) drawArt(s);
                    });
                    c.restore();
                } else if (s.mark == null) {
                    // Ambient focal glow and subtle glass halo when a status/alert slide has no logo mark.
                    Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
                    glow.setShader(new android.graphics.RadialGradient(
                            w * 0.82f, h * 0.34f, Math.max(1f, w * 0.56f),
                            Ui.withAlpha(s.color, 0x6E), 0x00000000, Shader.TileMode.CLAMP));
                    c.drawRect(0, 0, w, h, glow);
                    Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
                    ring.setStyle(Paint.Style.STROKE);
                    ring.setStrokeWidth(Math.max(1f, Ui.dpf(1f)));
                    ring.setColor(0x16FFFFFF);
                    c.drawCircle(w * 0.84f, h * 0.36f, Math.min(w, h) * 0.30f, ring);
                    ring.setColor(0x0DFFFFFF);
                    c.drawCircle(w * 0.84f, h * 0.36f, Math.min(w, h) * 0.48f, ring);
                }
                return b;
            } catch (OutOfMemoryError e) {
                // a 1 GB TV short of room: the card stands on its shade alone, and its next showing tries again
                if (b != null) b.recycle();
                return null;
            }
        }
    }

    /**
     * A card's picture. One about as wide as the card fills it. A narrower one (a poster, or any
     * picture on a stack widened to the whole row) is never stretched or cropped to a strip: it
     * stands at full height on the right, its left edge fading into a dimmed, blurred copy of itself
     * that fills the rest, as a streaming app's billboard does. All of it is worked out when the
     * picture or the size changes; a frame is at most two bitmap draws.
     */
    private static final class ArtView extends View {
        private final Paint fill = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint pic = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Matrix fillMatrix = new Matrix(), picMatrix = new Matrix();
        private final RectF picRect = new RectF();
        private View tintView, floorView;
        private Runnable onStateChange;
        private Slide slide;
        private Bitmap fillArt, baked;
        private Canvas bakedCanvas;
        private boolean bakedOpaque;

        private final boolean small;

        ArtView(Context c, boolean small) {
            super(c);
            this.small = small;
            // the fill is backdrop: dimmed, so the picture and the words stand in front of it
            fill.setColorFilter(new LightingColorFilter(0xFF7A7A7A, 0));
        }

        void bindOverlays(View tint, View floor, Runnable onChange) {
            tintView = tint;
            floorView = floor;
            onStateChange = onChange;
        }

        boolean hasOpaqueBaked() {
            return Ui.light && baked != null && bakedOpaque;
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        void set(Slide s) {
            slide = s;
            arrange();
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            // the stack widens and narrows as other widgets are hidden or brought back
            if (w > 0 && h > 0 && !small) {
                artW = w;
                artH = h;
            }
            arrange();
        }

        private void arrange() {
            Bitmap b = slide != null ? slide.art : null;
            int w = getWidth(), h = getHeight();
            pic.setShader(null);
            fillArt = null;
            bakedOpaque = false;
            if (b == null || w == 0 || h == 0) {
                syncBaked(false);
                return;
            }
            float bw = b.getWidth(), bh = b.getHeight();
            BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            // a small card with a widget gone from its row is as wide as two: a poster filling it is all grain
            if (small && w < h * 2 || slide.mark != null || wide(bw, bh, w, h)) {
                // wide enough: it fills the card, centred
                float k = Math.max(w / bw, h / bh);
                picMatrix.setScale(k, k);
                // faces sit in the upper part of a film's picture, its title at a poster's foot: more of the foot is let go
                picMatrix.postTranslate((w - bw * k) / 2f, (h - bh * k) * (bh > bw ? 0.14f : 0.36f));
                shader.setLocalMatrix(picMatrix);
                pic.setShader(shader);
                picRect.set(0, 0, w, h);
            } else {
                if (slide.blur == null) slide.blur = soften(b);
                fillArt = slide.blur;
                float f = Math.max(w / (float) fillArt.getWidth(), h / (float) fillArt.getHeight());
                fillMatrix.setScale(f, f);
                fillMatrix.postTranslate((w - fillArt.getWidth() * f) / 2f, (h - fillArt.getHeight() * f) / 2f);
                // full height on the right, its left side fading into the fill
                float k = h / bh, pw = bw * k, x = w - pw;
                picMatrix.setScale(k, k);
                picMatrix.postTranslate(x, 0);
                shader.setLocalMatrix(picMatrix);
                LinearGradient fade = new LinearGradient(x, 0, x + pw * 0.45f, 0, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP);
                pic.setShader(new ComposeShader(shader, fade, PorterDuff.Mode.DST_IN));
                picRect.set(x, 0, w, h);
            }
            if (Ui.light) {
                try {
                    // reused while its size holds (as in 7.8): a new card-size picture on every flip, every
                    // 7 s, was a megabyte of garbage each time; Android uploads it again once it changes
                    if (baked == null || baked.getWidth() != w || baked.getHeight() != h) {
                        baked = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    } else {
                        baked.eraseColor(0);
                    }
                    if (bakedCanvas == null) bakedCanvas = new Canvas(baked);
                    else bakedCanvas.setBitmap(baked);
                    Canvas bc = bakedCanvas;
                    if (fillArt != null) bc.drawBitmap(fillArt, fillMatrix, fill);
                    bc.drawRect(picRect, pic);
                    if (tintView != null && tintView.getBackground() != null) {
                        Drawable td = tintView.getBackground();
                        td.setBounds(0, 0, w, h);
                        td.draw(bc);
                    }
                    if (floorView != null && floorView.getBackground() != null) {
                        Drawable fd = floorView.getBackground();
                        fd.setBounds(0, 0, w, h);
                        fd.draw(bc);
                    }
                    bakedOpaque = fillArt != null || !b.hasAlpha()
                            || ((baked.getPixel(0, 0) >>> 24) == 255
                            && (baked.getPixel(w / 2, h / 2) >>> 24) == 255
                            && (baked.getPixel(w - 1, h - 1) >>> 24) == 255);
                    syncBaked(true);
                    invalidate();
                    return;
                } catch (OutOfMemoryError e) {
                    baked = null;
                }
            }
            syncBaked(false);
        }

        private void syncBaked(boolean active) {
            if (!active && baked != null) {
                baked = null;
            }
            if (tintView != null) tintView.setVisibility(active ? View.INVISIBLE : View.VISIBLE);
            if (floorView != null) floorView.setVisibility(active ? View.INVISIBLE : View.VISIBLE);
            if (onStateChange != null) onStateChange.run();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!Ui.light && baked != null) {
                baked = null;
                post(() -> syncBaked(false));
            }
            if (baked != null) {
                c.drawBitmap(baked, 0f, 0f, null);
                return;
            }
            if (pic.getShader() == null) return;
            if (fillArt != null) c.drawBitmap(fillArt, fillMatrix, fill);
            c.drawRect(picRect, pic);
        }

        /** A tiny, blurred copy: stretched across the card it is only colour and light. */
        private static Bitmap soften(Bitmap b) {
            int w = 64, h = Math.max(2, Math.round(64f * b.getHeight() / b.getWidth()));
            Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
            int[] px = new int[w * h], tmp = new int[w * h];
            small.getPixels(px, 0, w, 0, 0, w, h);
            if (small != b) small.recycle();
            for (int pass = 0; pass < 2; pass++) {
                blur(px, tmp, w, h, true);
                blur(tmp, px, w, h, false);
            }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        }

        /** One box-blur pass (radius 3) along rows or columns, edges held. */
        private static void blur(int[] in, int[] out, int w, int h, boolean rows) {
            int len = rows ? w : h, lines = rows ? h : w, r = 3;
            for (int line = 0; line < lines; line++) {
                for (int i = 0; i < len; i++) {
                    int sr = 0, sg = 0, sb = 0;
                    for (int k = -r; k <= r; k++) {
                        int j = Math.max(0, Math.min(len - 1, i + k));
                        int p = in[rows ? line * w + j : j * w + line];
                        sr += (p >> 16) & 255;
                        sg += (p >> 8) & 255;
                        sb += p & 255;
                    }
                    int n = 2 * r + 1;
                    out[rows ? line * w + i : i * w + line] = 0xFF000000 | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
                }
            }
        }
    }

    /**
     * The page indicator on the right edge, as on iOS: small dots in a column, the current card a
     * longer pill that glides to its place. It brightens while the stack is focused.
     */
    private static final class Dots extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint backing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private int count;
        private float pos, litFrac, litFrom, litTo;
        private boolean lit;
        private ValueAnimator glide, litAnim;

        Dots(Context c) {
            super(c);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, Ui.dpf(0.75f)));
            rim.setColor(0x26FFFFFF);
        }

        void setCount(int n) {
            count = n;
            setVisibility(n > 1 ? VISIBLE : GONE);
            invalidate();
        }

        void setLit(boolean on) {
            if (lit == on) return;
            lit = on;
            if (Ui.light || Ui.reduceMotion) {
                if (litAnim != null) litAnim.cancel();
                litFrac = on ? 1f : 0f;
                invalidate();
                return;
            }
            if (litAnim == null) {
                litAnim = ValueAnimator.ofFloat(0f, 1f);
                litAnim.addUpdateListener(a -> {
                    litFrac = litFrom + (litTo - litFrom) * a.getAnimatedFraction();
                    invalidate();
                });
            }
            litAnim.cancel();
            litFrom = litFrac;
            litTo = on ? 1f : 0f;
            litAnim.setDuration(on ? Ui.CTRL_HILITE_IN : Ui.CTRL_HILITE_OUT);
            litAnim.setInterpolator(on ? Ui.EASE_DECEL : Ui.EASE_STANDARD);
            litAnim.start();
        }

        void moveTo(int i, boolean animate) {
            if (glide != null) glide.cancel();
            if (!animate || Ui.reduceMotion || count < 2) {
                pos = i;
                invalidate();
                return;
            }
            // the pill always glides forward, wrapping from the last card to the first
            float from = pos, to = i;
            if (to < from) from = -1;
            if (glide == null) {
                glide = new ValueAnimator();
                glide.addUpdateListener(a -> {
                    pos = (float) a.getAnimatedValue();
                    invalidate();
                });
            }
            glide.setFloatValues(from, to);
            glide.setDuration(Ui.light ? 200 : 560);
            glide.setInterpolator(Ui.light ? Ui.EASE_DECEL : Ui.EMPHASIZED);
            glide.start();
        }

        /** A glide under way ends at once with the pill on its dot: never left between two, nor running on unseen. */
        void settle() {
            if (glide != null && glide.isRunning()) glide.end();
            if (litAnim != null && litAnim.isRunning()) litAnim.end();
        }

        @Override
        protected void onDetachedFromWindow() {
            settle();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (count < 2) return;
            float w = getWidth(), dot = Ui.dpf(4.5f), gap = Ui.dpf(6), pill = Ui.dpf(14);
            float total = (count - 1) * (dot + gap) + pill;
            float y = (getHeight() - total) / 2f, cx = w / 2f;
            float padX = Ui.dpf(3.5f), padY = Ui.dpf(5f);
            float bw = Math.min(w - rim.getStrokeWidth(), dot + padX * 2f);
            float brad = bw / 2f;
            r.set(cx - bw / 2f, y - padY, cx + bw / 2f, y + total + padY);
            backing.setColor(Ui.mix(0x520B0D12, 0x7A0B0D12, litFrac));
            c.drawRoundRect(r, brad, brad, backing);
            float ins = rim.getStrokeWidth() / 2f;
            r.inset(ins, ins);
            c.drawRoundRect(r, brad, brad, rim);
            float baseA = 80f + 30f * litFrac;
            float spanA = 150f - 5f * litFrac;
            for (int i = 0; i < count; i++) {
                // how much of the pill sits on this dot right now, 0 to 1
                float k = Math.max(0f, 1f - Math.abs(pos - i));
                float h = dot + (pill - dot) * k;
                p.setColor(Ui.withAlpha(0xFFFFFFFF, Math.round(baseA + spanA * k)));
                r.set(cx - dot / 2f, y, cx + dot / 2f, y + h);
                c.drawRoundRect(r, dot / 2f, dot / 2f, p);
                y += h + gap;
            }
        }
    }
}

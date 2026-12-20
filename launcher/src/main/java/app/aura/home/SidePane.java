package app.aura.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * What Control Center and the sheets it opens are made of: one slim pane at the right of the screen,
 * as tall as what it holds, with Home still in sight beside it. The same place, width and parts for
 * every one of them, so going into Wi-Fi and back reads as one pane changing.
 */
final class SidePane {
    private SidePane() { }

    /** dp: the pane's width, its distance from the screen's edges, its corner and the room inside it. */
    static final int WIDTH = 310, EDGE = 24, RADIUS = 26, PAD = 18;
    /** How dark the glass is: legible over a bright wallpaper, the picture's colours still there. */
    static final float DARK = 0.80f;
    /** A control's own fill on the pane, and a list's. */
    static final int TILE = 0x1AFFFFFF, LIST = 0x12FFFFFF;

    /** Docked at the top right, as tall as it needs to be and never past the screen. */
    static FrameLayout.LayoutParams docked() {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Ui.dp(WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.TOP);
        p.rightMargin = p.topMargin = p.bottomMargin = Ui.dp(EDGE);
        return p;
    }

    /** In from the right, a little; LOW and reduced motion only fade. */
    static Spring.Sink slideAt(View v) {
        return p -> {
            v.setAlpha(Ui.clamp(p, 0f, 1f));
            v.setTranslationX(Ui.calm() ? 0f : Ui.dpf(26) * (1f - p));
        };
    }

    /** A sheet's title line: a quiet arrow for Back, the name with what's going on under it, and a switch if it has one. */
    static LinearLayout head(Context c, String name, TextView status, View end, int endW, int endH, Runnable back) {
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setClipChildren(false);
        ImageView arrow = ControlCenter.icon(c, R.drawable.ic_chevron);
        arrow.setScaleX(-1f);
        arrow.setAlpha(.6f);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrow.setPadding(0, Ui.dp(4), Ui.dp(4), Ui.dp(4));
        if (back != null) arrow.setOnClickListener(v -> back.run());
        arrow.setFocusable(false);
        head.addView(arrow, new LinearLayout.LayoutParams(Ui.dp(22), Ui.dp(26)));
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(c, 19, Ui.semibold, 0xFFFFFFFF);
        title.setIncludeFontPadding(true);
        title.setLetterSpacing(-.02f);
        title.setText(name);
        title.setSingleLine(true);
        Ui.shrinkToWidth(title, 14);
        titles.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (status != null) {
            status.setSingleLine(true);
            status.setEllipsize(TextUtils.TruncateAt.END);
            titles.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dp(4);
        tl.rightMargin = Ui.dp(10);
        head.addView(titles, tl);
        if (end != null) head.addView(end, new LinearLayout.LayoutParams(Ui.dp(endW), Ui.dp(endH)));
        return head;
    }

    /** The title line in its sheet, with room at the right for the focus ring of what ends it. */
    static void addHead(LinearLayout in, LinearLayout head) {
        head.setPadding(0, Ui.dp(5), Ui.dp(7), Ui.dp(5));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.rightMargin = -Ui.dp(7);
        in.addView(head, p);
    }

    /** The line under a sheet's name. */
    static TextView status(Context c) {
        return Ui.text(c, 11, Ui.regular, 0xA6FFFFFF);
    }

    /** On or off for a whole sheet: green when on, the focus a ring around it. */
    static final class Switch extends Pad {
        static final int W = 46, H = 28;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean on;

        Switch(Context c) {
            super(c, null, 14, 0f);
            setId(View.generateViewId());
            edgeLight = false;
            setClipToOutline(false);
            focusScale = 1.06f;
            setNextFocusLeftId(getId());
            setNextFocusRightId(getId());
            setNextFocusUpId(getId());
        }

        void set(boolean on) {
            this.on = on;
            setContentDescription(getContext().getString(on ? R.string.on : R.string.off));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = h / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? 0xFF30D158 : 0x3DFFFFFF);
            c.drawRoundRect(0, 0, w, h, r, r, p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(on ? w - r : r, r, r - Ui.dpf(2.5f), p);
            if (highlight > 0f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dpf(2f));
                p.setAlpha(Math.round(255 * highlight));
                float o = Ui.dpf(3.5f);
                c.drawRoundRect(-o, -o, w + o, h + o, r + o, r + o, p);
            }
        }
    }

    /** Rows on one quiet ground, a hairline between them that steps aside for the one in focus. */
    static final class Group extends LinearLayout {
        private final Paint ground = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint();

        Group(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setWillNotDraw(false);
            setClipChildren(false);
            ground.setColor(Ui.highContrast ? 0x24FFFFFF : LIST);
            line.setColor(0x14FFFFFF);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        /** Rows with a gap above them start a ground of their own. */
        @Override
        protected void onDraw(Canvas c) {
            float r = Ui.dpf(20);
            int h = Math.max(1, Ui.hair()), top = -1, n = getChildCount();
            View above = null;
            for (int i = 0; i < n; i++) {
                View v = getChildAt(i);
                if (v.getVisibility() != VISIBLE || !v.isFocusable()) continue;
                boolean apart = ((LayoutParams) v.getLayoutParams()).topMargin > 0;
                if (above != null && apart) {
                    c.drawRoundRect(0, top, getWidth(), above.getBottom(), r, r, ground);
                    top = -1;
                }
                if (top < 0) top = v.getTop();
                above = v;
            }
            if (above != null) c.drawRoundRect(0, top, getWidth(), above.getBottom(), r, r, ground);
            above = null;
            for (int i = 0; i < n; i++) {
                View v = getChildAt(i);
                if (v.getVisibility() != VISIBLE || !v.isFocusable()) continue;
                if (above != null && ((LayoutParams) v.getLayoutParams()).topMargin == 0 && !v.isFocused() && !above.isFocused()) {
                    c.drawRect(Ui.dpf(14), v.getTop(), getWidth() - Ui.dpf(14), v.getTop() + h, line);
                }
                above = v;
            }
        }

        @Override
        public void requestChildFocus(View child, View focused) {
            super.requestChildFocus(child, focused);
            invalidate();
        }

        @Override
        public void clearChildFocus(View child) {
            super.clearChildFocus(child);
            invalidate();
        }
    }

    /** A row of a {@link Group}: a name, what it's at on the right, and an arrow when it leads somewhere. */
    static class Row extends Pad {
        final TextView label, value;
        /** A quieter second line; null without one. */
        final TextView sub;

        Row(Context c, String name, boolean leads) {
            this(c, null, name, null, "", leads);
        }

        Row(Context c, View glyph, String name, String under, String now, boolean leads) {
            super(c, null, 16, 0f);
            plainColor = 0;
            edgeLight = false;
            // lit, a pill inside the card, its corners running with the card's (20 less the 4 it stands in)
            inset(4);
            focusScale = 1f;
            LinearLayout r = new LinearLayout(c);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.dp(14), 0, Ui.dp(leads ? 10 : 14), 0);
            if (glyph != null) {
                LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18));
                gl.rightMargin = Ui.dp(12);
                r.addView(tint(glyph, 1f), gl);
            }
            label = tint(Ui.text(c, 13.5f, Ui.medium, 0xFFFFFFFF), 1f);
            label.setText(name);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setMaxWidth(Ui.dp(glyph != null ? 176 : 200));
            if (under == null) {
                sub = null;
                r.addView(label);
            } else {
                LinearLayout words = new LinearLayout(c);
                words.setOrientation(LinearLayout.VERTICAL);
                words.addView(label);
                sub = tint(Ui.text(c, 11, Ui.regular, 0xFFFFFFFF), .62f);
                sub.setText(under);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                sub.setMaxWidth(Ui.dp(176));
                words.addView(sub);
                r.addView(words);
            }
            value = tint(Ui.text(c, 12.5f, Ui.regular, 0xFFFFFFFF), .66f);
            value.setSingleLine(true);
            value.setEllipsize(TextUtils.TruncateAt.END);
            value.setGravity(Gravity.END);
            value.setText(now);
            LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            vl.leftMargin = Ui.dp(14);
            r.addView(value, vl);
            if (leads) {
                LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15));
                al.leftMargin = Ui.dp(6);
                r.addView(tint(ControlCenter.icon(c, R.drawable.ic_chevron), .5f), al);
            }
            addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void value(CharSequence s) {
            if (!TextUtils.equals(value.getText(), s)) value.setText(s);
        }

        static LinearLayout.LayoutParams size() {
            return size(false, false);
        }

        /** {@code apart}: the first of a new part of the list. */
        static LinearLayout.LayoutParams size(boolean twoLines, boolean apart) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(twoLines ? 50 : 40));
            if (apart) p.topMargin = Ui.dp(10);
            return p;
        }
    }

    /** A wide switch: its glyph, its name and what it's on now. Off, the glyph sits back. */
    static final class Toggle extends Pad {
        private final ImageView glyph;
        private final TextView name, state;
        private int res;

        Toggle(Context c, int icon, String title) {
            super(c, null, 20, 0f);
            plainColor = TILE;
            edgeLight = false;
            focusScale = 1.05f;
            LinearLayout r = new LinearLayout(c);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.dp(13), 0, Ui.dp(8), 0);
            glyph = tint(ControlCenter.icon(c, icon), 1f);
            res = icon;
            r.addView(glyph, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));
            LinearLayout words = new LinearLayout(c);
            words.setOrientation(LinearLayout.VERTICAL);
            name = tint(Ui.text(c, 13, Ui.semibold, 0xFFFFFFFF), 1f);
            name.setText(title);
            name.setSingleLine(true);
            Ui.shrinkToWidth(name, 10f);
            words.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            state = tint(Ui.text(c, 11, Ui.regular, 0xFFFFFFFF), .66f);
            state.setSingleLine(true);
            state.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sl.topMargin = Ui.dp(1);
            words.addView(state, sl);
            LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            wl.leftMargin = Ui.dp(10);
            r.addView(words, wl);
            addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void show(int icon, CharSequence title, CharSequence now, boolean on) {
            if (icon != res) {
                res = icon;
                glyph.setImageResource(icon);
            }
            glyph.setAlpha(on ? 1f : .5f);
            if (!TextUtils.equals(name.getText(), title)) name.setText(title);
            if (!TextUtils.equals(state.getText(), now)) state.setText(now);
            setContentDescription(title + ", " + now);
        }

        CharSequence state() {
            return state.getText();
        }
    }

    /**
     * A thick level: the fill runs under the glyph and the words, which turn dark where it reaches
     * them. Left and right change it, OK presses it, holding OK does what {@link #held} says.
     */
    abstract static class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint words = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int ink;
        private Drawable glyph;
        private int res;
        private String label = "";
        private float shown = -1f, focus;
        private boolean pressed, longFired, dragging;
        private float downX;
        private ValueAnimator anim;
        /** Where {@link #anim} is headed. */
        private float animTo;
        private final Pad.Lift lift = new Pad.Lift(this, new Pad.Lift.Host() {
            @Override
            public float lifted() {
                return 1.03f;
            }

            @Override
            public void fill(float f) {
                focus = f;
                invalidate();
            }
        });

        Bar(Context c, int ink) {
            super(c);
            this.ink = ink;
            setFocusable(true);
            setClickable(true);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Ui.dpf(2f));
            rim.setColor(0xFFFFFFFF);
            words.setTypeface(Ui.medium);
            words.setTextSize(13 * Ui.scaled);
            words.setTextAlign(Paint.Align.RIGHT);
        }

        abstract void step(int by, boolean repeat);

        abstract void press();

        void held() { }

        /** Dragged on a touchscreen to this much of its width. */
        void drag(float level) { }

        void dragEnd() { }

        final void show(int icon, String text) {
            boolean change = false;
            if (icon != res) {
                res = icon;
                glyph = getContext().getDrawable(icon).mutate();
                change = true;
            }
            if (!text.equals(label)) {
                label = text;
                change = true;
            }
            if (change) invalidate();
        }

        final void level(float to) {
            to = Ui.clamp(to, 0f, 1f);
            if (shown < 0f || Ui.reduceMotion || !isShown()) {
                if (anim != null) anim.cancel();
                shown = to;
                invalidate();
                return;
            }
            // the level it shows or is on its way to (each opening and its refresh ask again): left be
            boolean moving = anim != null && anim.isRunning();
            if (Math.abs((moving ? animTo : shown) - to) < 0.002f) return;
            if (anim != null) anim.cancel();
            animTo = to;
            anim = ValueAnimator.ofFloat(shown, to);
            anim.setDuration(Ui.calm() ? Ui.CTRL_SCALE_IN : 180);
            anim.setInterpolator(Ui.DECEL);
            anim.addUpdateListener(a -> {
                shown = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        /** Its entrance fade applies straight to its draws: no offscreen layer. */
        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float r = Ui.dpf(20), edge = w * Ui.clamp(shown, 0f, 1f);
            p.setColor(Ui.mix(TILE, 0x2EFFFFFF, focus));
            c.drawRoundRect(0, 0, w, h, r, r, p);
            if (edge > 0.5f) {
                c.save();
                c.clipRect(0, 0, edge, h);
                p.setColor(ink);
                c.drawRoundRect(0, 0, w, h, r, r, p);
                content(c, w, h, Pad.DARK);
                c.restore();
            }
            if (edge < w) {
                c.save();
                c.clipRect(edge, 0, w, h);
                content(c, w, h, 0xF2FFFFFF);
                c.restore();
            }
            if (focus > 0f) {
                rim.setAlpha(Math.round(240 * focus));
                float o = Ui.dpf(3f);
                c.drawRoundRect(-o, -o, w + o, h + o, r + o, r + o, rim);
            }
        }

        private static final android.graphics.ColorFilter DARK_FILTER =
                new android.graphics.PorterDuffColorFilter(Pad.DARK, android.graphics.PorterDuff.Mode.SRC_IN);
        private static final android.graphics.ColorFilter LIGHT_FILTER =
                new android.graphics.PorterDuffColorFilter(0xF2FFFFFF, android.graphics.PorterDuff.Mode.SRC_IN);

        private void content(Canvas c, int w, int h, int color) {
            if (glyph != null) {
                int s = Ui.dp(17), x = Ui.dp(14), y = (h - s) / 2;
                glyph.setBounds(x, y, x + s, y + s);
                glyph.setColorFilter(color == Pad.DARK ? DARK_FILTER : LIGHT_FILTER);
                glyph.draw(c);
            }
            words.setColor(color);
            c.drawText(label, w - Ui.dpf(14), h / 2f - (words.ascent() + words.descent()) / 2f, words);
        }

        @Override
        public boolean performClick() {
            super.performClick();
            press();
            return true;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return super.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    dragging = false;
                    lift.press(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && Math.abs(e.getX() - downX) > Ui.dpf(8)) {
                        dragging = true;
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (dragging) drag(Ui.clamp(e.getX() / Math.max(1f, getWidth()), 0f, 1f));
                    return true;
                case MotionEvent.ACTION_UP:
                    lift.press(false);
                    if (!dragging) performClick();
                    dragEnd();
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    lift.press(false);
                    dragEnd();
                    dragging = false;
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        @Override
        protected void onFocusChanged(boolean gained, int direction, Rect previous) {
            super.onFocusChanged(gained, direction, previous);
            if (!gained) pressed = false;
            lift.focus(gained);
        }

        @Override
        protected void onDetachedFromWindow() {
            pressed = dragging = false;
            if (anim != null) anim.cancel();
            lift.stop();
            super.onDetachedFromWindow();
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                step(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1, e.getRepeatCount() != 0);
                return true;
            }
            if (Pad.isConfirm(code)) {
                if (e.getRepeatCount() == 0) {
                    e.startTracking();
                    pressed = true;
                    longFired = false;
                    lift.press(true);
                }
                return true;
            }
            return super.onKeyDown(code, e);
        }

        @Override
        public boolean onKeyLongPress(int code, KeyEvent e) {
            if (!Pad.isConfirm(code)) return super.onKeyLongPress(code, e);
            longFired = true;
            lift.press(false);
            held();
            return true;
        }

        @Override
        public boolean onKeyUp(int code, KeyEvent e) {
            if (Pad.isConfirm(code)) {
                boolean click = pressed && !longFired && !e.isCanceled();
                if (pressed && !longFired) lift.press(false);
                pressed = longFired = false;
                if (click) press();
                return true;
            }
            return super.onKeyUp(code, e);
        }
    }

    /** The pane's own scroller: what takes the focus glides into view, with a little of what follows it. */
    static final class Scroller extends ScrollView {
        private final Rect at = new Rect();
        private boolean arriving, gliding;
        private final Spring.Mover glide = new Spring.Mover(new Spring(0.34, 0), 1f, 0f, v -> {
            gliding = true;
            scrollTo(0, Math.round(v));
            gliding = false;
        });

        Scroller(Context c) {
            super(c);
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setFocusable(false);
            // the list melts away at its ends while there is more that way
            setVerticalFadingEdgeEnabled(true);
            setFadingEdgeLength(Ui.dp(30));
        }

        /** The fade runs to the list's own edge, over the room its padding keeps there. */
        @Override
        protected boolean isPaddingOffsetRequired() {
            return true;
        }

        @Override
        protected int getTopPaddingOffset() {
            return -getPaddingTop();
        }

        @Override
        protected int getBottomPaddingOffset() {
            return getPaddingBottom();
        }

        @Override
        public void requestChildFocus(View child, View focused) {
            arriving = true;
            super.requestChildFocus(child, focused);
            arriving = false;
            if (focused == null || isLayoutRequested() || getHeight() <= 0) return;
            focused.getDrawingRect(at);
            offsetDescendantRectToMyCoords(focused, at);
            // where the list is heading, not where it is: a second press carries the glide on
            int h = getHeight(), from = glide.moving() ? Math.round(glide.target()) : getScrollY(), to = from;
            int end = getChildAt(0).getHeight(), most = Math.max(0, end - (h - getPaddingTop() - getPaddingBottom()));
            int room = Ui.dp(18) + getVerticalFadingEdgeLength();
            // at either end, all the way: what's left there is only words, which never take the focus
            if (at.bottom + Ui.dp(58) > end) to = most;
            else if (at.top < Ui.dp(58)) to = 0;
            else if (at.top - room < from) to = at.top - room;
            else if (at.bottom + room > from + h) to = at.bottom + room - h;
            glideTo(Math.max(0, Math.min(most, to)));
        }

        /**
         * On one spring that only changes its target and keeps its speed. Android's own smooth scroll
         * jumps when a second press comes within a quarter second, so going down a list stuttered.
         */
        private void glideTo(int to) {
            if (Ui.reduceMotion) {
                glide.stop();
                scrollTo(0, to);
                return;
            }
            if (!glide.moving()) {
                if (to == getScrollY()) return;
                if (Math.round(glide.value()) != getScrollY()) glide.jump(getScrollY());
            }
            glide.to(to);
        }

        /** Put somewhere else by hand (opened again at its top, a finger): the glide lets go. */
        @Override
        public void scrollTo(int x, int y) {
            if (!gliding && glide != null && y != getScrollY()) glide.stop();
            super.scrollTo(x, y);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) glide.stop();
            return super.onInterceptTouchEvent(e);
        }

        @Override
        protected void onDetachedFromWindow() {
            glide.stop();
            super.onDetachedFromWindow();
        }

        @Override
        protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect) {
            return arriving ? 0 : super.computeScrollDeltaToGetChildRectOnScreen(rect);
        }
    }
}

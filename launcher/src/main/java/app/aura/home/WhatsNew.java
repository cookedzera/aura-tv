package app.aura.home;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What's new, for someone who has just updated: one screen, once. The version at the left with two
 * buttons; at the right the screensaver as a wide card (the photograph on the wall, under a clock
 * set as the screensaver sets it) and four small cards, each a miniature of the thing it names. OK
 * on "Start screensaver" puts this away and starts it; "Continue" or Back puts it away, and it never
 * comes again.
 *
 * A fresh install never sees it: the welcome is its introduction. Everything on it is drawn once
 * and then only moved; on LOW it's there whole on its first frame, HIGH brings it in piece by piece.
 */
final class WhatsNew extends FrameLayout {
    interface Host {
        Backdrop backdrop();

        /** "Start screensaver" was chosen: put this away and start it. */
        void startSaver();

        /** "Continue" was chosen. */
        void done();
    }

    /** The news on show: raised when a release has a screen like this of its own to show. */
    static final int EDITION = 80;
    /** The last edition this TV was shown (or was installed with), kept with the TV's own settings. */
    static final String SEEN = "news_seen";

    private static final int EMBER = Tiles.WATCH, SOFT = 0xBDFFFFFF;
    private static final int[] CHIP_HUES = {0xFF34D399, 0xFF3B82F6, 0xFFF59E0B};

    /**
     * Whether this TV has news it hasn't been shown: Aura was updated (not just installed) since the
     * last edition it saw. A TV that has just been installed with this edition is marked as having
     * seen it. Not in a kids' profile, which waits for the grown-ups' own.
     */
    static boolean due(Context c) {
        SharedPreferences p = Prefs.device(c);
        if (p.getInt(SEEN, 0) >= EDITION) return false;
        if (Updater.justInstalled(c)) {
            seen(c);
            return false;
        }
        return !Profiles.kids(c);
    }

    static void seen(Context c) {
        Prefs.device(c).edit().putInt(SEEN, EDITION).apply();
    }

    private final Activity act;
    private final Pad open, go;
    private final SaverCard saver;
    /** Everything that arrives, in order, with how long after the screen each waits (ms). */
    private final List<View> parts = new ArrayList<>();
    private final List<Integer> waits = new ArrayList<>();
    private ValueAnimator settle;
    private boolean shown;

    WhatsNew(Activity a, Host h) {
        super(a);
        act = a;
        setVisibility(GONE);
        // one sheet of frosted glass over the whole screen: the photograph behind, deep enough for white type
        GlassFrame veil = new GlassFrame(a, h.backdrop(), 0, 0.66f);
        veil.edgeLight = false;
        veil.setClickable(true);
        veil.setFocusable(false);
        addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setClipChildren(false);
        TextView kicker = Ui.caps(a, 9, 0x94FFFFFF, 0.34f);
        kicker.setText(a.getString(R.string.whats_new).toUpperCase(Locale.getDefault()));
        words.addView(part(kicker, 80));
        words.addView(part(title(a), 140), below(10));
        TextView line = Ui.text(a, 16, Ui.medium, SOFT);
        line.setText(a.getString(R.string.news_line));
        words.addView(part(line, 220), below(12));

        LinearLayout buttons = new LinearLayout(a);
        buttons.setClipChildren(false);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        open = button(h.backdrop(), a.getString(R.string.news_start_saver), true);
        go = button(h.backdrop(), a.getString(R.string.continue_word), false);
        open.onClick = h::startSaver;
        go.onClick = h::done;
        open.setId(View.generateViewId());
        go.setId(View.generateViewId());
        // the remote moves between the two and nowhere else
        for (Pad p : new Pad[]{open, go}) {
            p.setNextFocusUpId(p.getId());
            p.setNextFocusDownId(p.getId());
            p.setNextFocusLeftId(open.getId());
            p.setNextFocusRightId(go.getId());
        }
        buttons.addView(open, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(36)));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(36));
        gl.leftMargin = Ui.dp(12);
        buttons.addView(go, gl);
        words.addView(part(buttons, 320), below(30));
        addView(words, at(310, ViewGroup.LayoutParams.WRAP_CONTENT, 66, 150));

        TextView once = Ui.text(a, 9.5f, Ui.medium, 0x66FFFFFF);
        once.setText(a.getString(R.string.news_once));
        LayoutParams ol = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        ol.leftMargin = Ui.dp(66);
        ol.bottomMargin = Ui.dp(40);
        addView(part(once, 700), ol);

        saver = new SaverCard(a, a.getString(R.string.new_badge), a.getString(R.string.screensaver), a.getString(R.string.news_saver_line),
                h.backdrop().picture(Ui.dp(510)));
        addView(part(saver, 160), at(510, 230, 390, 58));
        LinearLayout four = new LinearLayout(a);
        four.setClipChildren(false);
        String[][] said = {
                {a.getString(R.string.news_photos_title), a.getString(R.string.news_photos_line)},
                {a.getString(R.string.news_hub_title), a.getString(R.string.news_hub_line)},
                {a.getString(R.string.news_black_title), a.getString(R.string.news_black_line)},
                {a.getString(R.string.news_smoother), a.getString(R.string.news_smoother_line)}};
        for (int i = 0; i < said.length; i++) {
            LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) ml.leftMargin = Ui.dp(12);
            four.addView(part(new MiniCard(a, i, said[i][0], said[i][1]), 420 + 80 * i), ml);
        }
        addView(four, at(510, 168, 390, 58 + 230 + 13));
        setClipChildren(false);
    }

    private View part(View v, int wait) {
        parts.add(v);
        waits.add(wait);
        return v;
    }

    private static LayoutParams at(int wDp, int hDp, float leftDp, float topDp) {
        LayoutParams l = new LayoutParams(wDp > 0 ? Ui.dp(wDp) : wDp, hDp > 0 ? Ui.dp(hDp) : hDp, Gravity.TOP | Gravity.START);
        l.leftMargin = Ui.dp(leftDp);
        l.topMargin = Ui.dp(topDp);
        return l;
    }

    private static LinearLayout.LayoutParams below(int topDp) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        l.topMargin = Ui.dp(topDp);
        return l;
    }

    /** "Aura 8.0": the name in white, the version in a light that warms to Watch's ember; shrunk until both fit their column. */
    private static View title(Context c) {
        String name = c.getString(R.string.app_name), version = Updater.installed(c);
        LinearLayout row = new LinearLayout(c);
        row.setClipChildren(false);
        row.setBaselineAligned(true);
        TextView n = Ui.text(c, 66, Ui.heavy, 0xFFFFFFFF), v = Ui.text(c, 66, Ui.heavy, 0xFFFFFFFF);
        float sp = 66, room = Ui.dpf(300);
        float gap = Ui.dpf(14), spare = Ui.dpf(10);
        for (; sp > 34; sp -= 2) {
            n.setTextSize(sp);
            v.setTextSize(sp);
            if (n.getPaint().measureText(name) + gap + v.getPaint().measureText(version) + spare <= room) break;
        }
        for (TextView t : new TextView[]{n, v}) t.setLetterSpacing(-0.04f);
        n.setText(name);
        v.setText(version);
        float w = v.getPaint().measureText(version);
        v.getPaint().setShader(new LinearGradient(0, 0, w, 0, new int[]{0xFFFFFFFF, 0xFFFFD9C6, EMBER}, new float[]{0.1f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        // room past the last figure: tight heavy type reaches beyond its own advance, and a view cuts what does
        v.setPadding(0, 0, Math.round(spare), 0);
        row.addView(n);
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vl.leftMargin = Math.round(gap);
        row.addView(v, vl);
        return row;
    }

    private Pad button(Backdrop b, String label, boolean play) {
        Pad p = new Pad(act, b, 18, 0.26f) {
            private boolean clicked;

            @Override
            public boolean performClick() {
                clicked = true;
                return super.performClick();
            }

            @Override
            public boolean onTouchEvent(MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) clicked = false;
                boolean wasFocused = isFocused();
                boolean handled = super.onTouchEvent(e);
                if (action == MotionEvent.ACTION_UP && !clicked && !wasFocused && isFocused()
                        && e.getX() >= 0 && e.getX() < getWidth() && e.getY() >= 0 && e.getY() < getHeight()) {
                    performClick();
                }
                return handled;
            }
        };
        p.frost = 0.06f;
        // a pointer (an air mouse, a touch) leaves the window in touch mode: the screen's only two controls still take the focus
        p.setFocusableInTouchMode(true);
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(20), 0, Ui.dp(20), 0);
        if (play) {
            ImageView g = p.tint(ControlCenter.icon(act, R.drawable.ic_play), 1f);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dp(11), Ui.dp(11));
            il.rightMargin = Ui.dp(8);
            r.addView(g, il);
        }
        TextView t = p.tint(Ui.text(act, 12.5f, Ui.semibold, 0xFFFFFFFF), 1f);
        t.setText(label);
        r.addView(t);
        p.addView(r, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return p;
    }

    boolean isOpen() {
        return shown;
    }

    /** Its fade goes onto the glass and each piece directly: no screen-sized offscreen pass. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    /** Comes up with the focus on its first button. */
    void open() {
        if (shown) return;
        shown = true;
        setVisibility(VISIBLE);
        animate().cancel();
        if (Ui.calm()) {
            // LOW or Reduce Motion: whole on its first frame, the photograph already settled
            setAlpha(1f);
            for (View v : parts) {
                v.animate().cancel();
                v.setAlpha(1f);
                v.setTranslationY(0f);
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
            saver.settle(1f);
        } else {
            setAlpha(0f);
            animate().alpha(1f).setStartDelay(0).setDuration(220).setInterpolator(Ui.EASE_DECEL).start();
            for (int i = 0; i < parts.size(); i++) {
                View v = parts.get(i);
                v.setAlpha(0f);
                v.setTranslationY(Ui.dpf(20));
                if (v == saver) {
                    v.setScaleX(0.965f);
                    v.setScaleY(0.965f);
                }
                v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setStartDelay(waits.get(i)).setDuration(760)
                        .setInterpolator(Ui.EASE_DECEL).start();
            }
            saver.settle(0f);
            settle = ValueAnimator.ofFloat(0f, 1f);
            settle.setStartDelay(420);
            settle.setDuration(1000);
            settle.setInterpolator(new DecelerateInterpolator(2f));
            settle.addUpdateListener(an -> saver.settle((Float) an.getAnimatedValue()));
            settle.start();
        }
        (open.getParent() != null ? open : go).requestFocus();
        String title = act.getString(R.string.whats_new);
        setContentDescription(title);
        announceForAccessibility(title);
    }

    /** Goes, and {@code then} runs once it has (at once on LOW): home takes it out of the window there. */
    void close(Runnable then) {
        if (!shown) return;
        shown = false;
        if (settle != null) settle.cancel();
        for (View v : parts) v.animate().cancel();
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        animate().cancel();
        if (Ui.calm()) {
            setVisibility(GONE);
            then.run();
        } else {
            animate().alpha(0f).setStartDelay(0).setDuration(Ui.CLOSE).setInterpolator(Ui.EASE_STANDARD).withEndAction(() -> {
                setVisibility(GONE);
                then.run();
            }).start();
        }
    }

    /** A card's rounded shape, cut by the GPU with a soft edge. */
    private static void round(View v, float radiusDp) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dpf(radiusDp));
                o.setAlpha(Ui.light ? 0f : 1f);
            }
        });
        v.setClipToOutline(true);
    }

    /** The hairline round a card, brightest along its top. */
    private static void rim(Canvas c, Paint p, RectF box, float radius) {
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, Ui.dpf(0.75f)));
        p.setColor(0x33FFFFFF);
        float i = p.getStrokeWidth() / 2f;
        c.drawRoundRect(box.left + i, box.top + i, box.right - i, box.bottom - i, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
    }

    /**
     * The screensaver's card: the photograph on the wall settling as it would on the screen, a
     * light clock and the date at its top right as the screensaver sets them, and "NEW", its name
     * and a line at the foot, over a shade that keeps them legible.
     */
    private static final class SaverCard extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final TextPaint type = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Matrix m = new Matrix();
        private final String tag, name, line, time, date;
        private final Bitmap photo;
        private StaticLayout lineLayout;
        private Shader ground, glow, shadeAcross, shadeUp, shadeCorner;
        private float nameSize;
        private float settle = 1f;

        SaverCard(Context c, String tag, String name, String line, Bitmap photo) {
            super(c);
            this.tag = tag;
            this.name = name;
            this.line = line;
            this.photo = photo;
            java.util.Date now = new java.util.Date();
            time = new java.text.SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(c) ? "H:mm" : "h:mm", Locale.getDefault()).format(now);
            date = new java.text.SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(now);
            round(this, 21);
            setElevation(Ui.light ? 0f : Ui.dpf(14));
        }

        /** How far the photograph has settled and the clock come in: 0 at the start, 1 at rest. */
        void settle(float f) {
            settle = f;
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            box.set(0, 0, w, h);
            ground = new LinearGradient(0, 0, w, h, 0xFF1C2238, 0xFF0B0A0E, Shader.TileMode.CLAMP);
            glow = new RadialGradient(w * 0.85f, h * 0.15f, w * 0.6f, new int[]{0x598FA8FF, 0x00000000}, null, Shader.TileMode.CLAMP);
            shadeAcross = new LinearGradient(0, 0, w * 0.74f, 0, new int[]{0xD90A0C12, 0x8C0A0C12, 0x0A0A0C12, 0x000A0C12},
                    new float[]{0f, 0.46f, 0.94f, 1f}, Shader.TileMode.CLAMP);
            shadeUp = new LinearGradient(0, h, 0, h * 0.4f, 0xB3060709, 0x00060709, Shader.TileMode.CLAMP);
            shadeCorner = new RadialGradient(w, 0, w * 0.5f, new int[]{0x59000000, 0x00000000}, null, Shader.TileMode.CLAMP);
            float left = Ui.dpf(25.5f);
            type.setTypeface(Ui.heavy);
            type.setLetterSpacing(-0.04f);
            // the longest names (Bildschirmschoner) come down a size or two rather than run off the card
            for (nameSize = 40f; nameSize > 24f; nameSize -= 2f) {
                type.setTextSize(Ui.dpf(nameSize));
                if (type.measureText(name) <= w - 2 * left) break;
            }
            type.setTypeface(Ui.medium);
            type.setTextSize(Ui.dpf(14.5f));
            type.setLetterSpacing(0f);
            type.setColor(0xCCFFFFFF);
            lineLayout = lineLayout(line, type, Math.max(1, Math.round(w * 0.72f)), 2);
        }

        @SuppressWarnings("deprecation")
        private static StaticLayout lineLayout(String text, TextPaint paint, int maxW, int maxLines) {
            String s = text == null ? "" : text;
            StaticLayout full = new StaticLayout(s, paint, maxW, Layout.Alignment.ALIGN_NORMAL, 1.15f, 0f, false);
            if (full.getLineCount() <= maxLines) return full;
            int cut = full.getLineStart(maxLines - 1);
            CharSequence tail = TextUtils.ellipsize(s.substring(cut), paint, maxW, TextUtils.TruncateAt.END);
            return new StaticLayout(s.substring(0, cut) + tail, paint, maxW, Layout.Alignment.ALIGN_NORMAL, 1.15f, 0f, false);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setAlpha(255);
            p.setShader(ground);
            c.drawRect(box, p);
            if (photo != null && !photo.isRecycled()) {
                // the photograph fills the card and eases in, as the screensaver's own does
                float s = Math.max(w / (float) photo.getWidth(), h / (float) photo.getHeight()) * (1f + 0.07f * (1f - settle));
                m.setScale(s, s);
                m.postTranslate((w - photo.getWidth() * s) / 2f, (h - photo.getHeight() * s) / 2f);
                p.setShader(null);
                c.drawBitmap(photo, m, p);
                p.setShader(shadeAcross);
                c.drawRect(box, p);
                p.setShader(shadeCorner);
                c.drawRect(box, p);
            } else {
                p.setShader(glow);
                c.drawRect(box, p);
            }
            p.setShader(shadeUp);
            c.drawRect(box, p);
            p.setShader(null);

            // top right: the clock, light, and the date beneath, as the screensaver now shows them
            int a = Math.round(255 * Math.min(1f, settle * 1.4f));
            float right = w - Ui.dpf(24), rise = Ui.dpf(6) * (1f - settle);
            type.setShader(null);
            type.setTextAlign(Paint.Align.RIGHT);
            type.setTypeface(Ui.lightFace);
            type.setTextSize(Ui.dpf(30));
            type.setLetterSpacing(-0.02f);
            type.setColor(Ui.withAlpha(0xFFFFFFFF, Math.round(a * 0.97f)));
            c.drawText(time, right, Ui.dpf(48) + rise, type);
            type.setTypeface(Ui.regular);
            type.setTextSize(Ui.dpf(10));
            type.setLetterSpacing(0f);
            type.setColor(Ui.withAlpha(0xFFFFFFFF, Math.round(a * 0.8f)));
            c.drawText(date, right, Ui.dpf(64) + rise, type);
            type.setTextAlign(Paint.Align.LEFT);

            // the words, from the foot up: the line, the name, and NEW on its pill
            float left = Ui.dpf(25.5f), lineBase = h - Ui.dpf(28);
            type.setTypeface(Ui.medium);
            type.setTextSize(Ui.dpf(14.5f));
            type.setColor(0xCCFFFFFF);
            if (lineLayout != null && lineLayout.getLineCount() > 0) {
                int last = lineLayout.getLineCount() - 1;
                float lineTop = h - Ui.dpf(last > 0 ? 24 : 28) - lineLayout.getLineBaseline(last);
                lineBase = lineTop + lineLayout.getLineBaseline(0);
                c.save();
                c.translate(left, lineTop);
                lineLayout.draw(c);
                c.restore();
            }
            type.setTypeface(Ui.heavy);
            type.setTextSize(Ui.dpf(nameSize));
            type.setLetterSpacing(-0.04f);
            type.setColor(0xFFFFFFFF);
            float nameBase = lineBase - Ui.dpf(24);
            c.drawText(name, left, nameBase, type);
            type.setTextSize(Ui.dpf(8.5f));
            type.setLetterSpacing(0.2f);
            float tw = type.measureText(tag), th = Ui.dpf(16), tagTop = nameBase - Ui.dpf(nameSize) - th;
            p.setColor(EMBER);
            c.drawRoundRect(left, tagTop, left + tw + Ui.dpf(15), tagTop + th, th / 2f, th / 2f, p);
            type.setColor(0xFF2A0F08);
            c.drawText(tag, left + Ui.dpf(8.5f), tagTop + th * 0.69f, type);
            rim(c, p, box, Ui.dpf(21));
        }
    }

    /** One of the four small cards: a miniature of what it names over its name and a few words. */
    private static final class MiniCard extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint type = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF(), r = new RectF();
        private final Path path = new Path();
        private final int kind;
        private final String name, line;
        private StaticLayout said;
        private Shader ease, sky;
        private float nameSize;

        MiniCard(Context c, int kind, String name, String line) {
            super(c);
            this.kind = kind;
            this.name = name;
            this.line = line;
            round(this, 18);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            box.set(0, 0, w, h);
            // a long name (Reines Schwarz) comes down a little rather than meet the card's edge
            type.setTypeface(Ui.bold);
            type.setLetterSpacing(-0.02f);
            for (nameSize = 13.5f; nameSize > 10.5f; nameSize -= 0.5f) {
                type.setTextSize(Ui.dpf(nameSize));
                if (type.measureText(name) <= w - Ui.dp(13.5f) - Ui.dp(8)) break;
            }
            type.setTypeface(Ui.medium);
            type.setTextSize(Ui.dpf(10.5f));
            type.setLetterSpacing(0f);
            type.setColor(0xA8FFFFFF);
            int room = Math.max(1, w - Ui.dp(13.5f) - Ui.dp(9));
            said = new StaticLayout(line, type, room, Layout.Alignment.ALIGN_NORMAL, 1.12f, 0f, false);
            ease = new LinearGradient(0, 0, w, 0, 0x5934D399, 0xFF34D399, Shader.TileMode.CLAMP);
            sky = new LinearGradient(0, Ui.dpf(16), 0, Ui.dpf(78), new int[]{0xFF2C3E6B, 0xFF8C6A9E, 0xFFF2A97A},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        }

        private void box(Canvas c, float l, float t, float w, float h, float rad, int color) {
            p.setColor(color);
            r.set(l, t, l + w, t + h);
            c.drawRoundRect(r, rad, rad, p);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), d = Ui.dpf(1);
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            // clear glass over the frosted screen: a wash of white is all it needs
            p.setColor(0x17FFFFFF);
            c.drawRect(box, p);
            float pad = 13.5f * d, inner = w - 2 * pad;
            if (kind == 0) {
                // 4K photos: a sharp little landscape, dusk over two ridges, and its 4K mark
                box(c, pad, 16 * d, inner, 62 * d, 9 * d, 0xFF000000);
                c.save();
                path.reset();
                path.addRoundRect(r, 9 * d, 9 * d, Path.Direction.CW);
                c.clipPath(path);
                p.setShader(sky);
                c.drawRect(r, p);
                p.setShader(null);
                p.setColor(0xFFFFE7C2);
                c.drawCircle(pad + inner * 0.68f, 50 * d, 7.5f * d, p);
                p.setColor(0xFF33476B);
                path.reset();
                path.moveTo(pad, 62 * d);
                path.lineTo(pad + inner * 0.30f, 40 * d);
                path.lineTo(pad + inner * 0.55f, 60 * d);
                path.lineTo(pad + inner * 0.80f, 46 * d);
                path.lineTo(pad + inner, 58 * d);
                path.lineTo(pad + inner, 78 * d);
                path.lineTo(pad, 78 * d);
                path.close();
                c.drawPath(path, p);
                p.setColor(0xFF1A2438);
                path.reset();
                path.moveTo(pad, 70 * d);
                path.lineTo(pad + inner * 0.42f, 56 * d);
                path.lineTo(pad + inner, 72 * d);
                path.lineTo(pad + inner, 78 * d);
                path.lineTo(pad, 78 * d);
                path.close();
                c.drawPath(path, p);
                c.restore();
                type.setTypeface(Ui.heavy);
                type.setTextSize(Ui.dpf(7.5f));
                type.setLetterSpacing(0.06f);
                float kw = type.measureText("4K") + 9 * d;
                box(c, pad + 6 * d, 22 * d, kw, 12 * d, 6 * d, 0xEBFFFFFF);
                type.setColor(0xFF1A2438);
                c.drawText("4K", pad + 10.5f * d, 30.6f * d, type);
            } else if (kind == 1) {
                // Quick Hub: one glass card, what's on now in large type over three small chips
                box(c, pad, 16 * d, inner, 62 * d, 10 * d, 0x24FFFFFF);
                box(c, pad + 8 * d, 24 * d, inner * 0.32f, 3.5f * d, 1.75f * d, 0xCCFFC98A);
                box(c, pad + 8 * d, 32 * d, inner * 0.66f, 7 * d, 3.5f * d, 0xF2FFFFFF);
                box(c, pad + 8 * d, 44 * d, inner * 0.46f, 3.5f * d, 1.75f * d, 0x66FFFFFF);
                float cw = (inner - 16 * d - 8 * d) / 3f;
                for (int i = 0; i < 3; i++) {
                    float cl = pad + 8 * d + i * (cw + 4 * d);
                    box(c, cl, 58 * d, cw, 12 * d, 6 * d, 0x1FFFFFFF);
                    p.setColor(CHIP_HUES[i]);
                    c.drawCircle(cl + 6.5f * d, 64 * d, 2.5f * d, p);
                    box(c, cl + 11 * d, 62.75f * d, cw - 16 * d, 2.5f * d, 1.25f * d, 0x80FFFFFF);
                }
            } else if (kind == 2) {
                // Pure Black: a screen gone truly black on its stand, only a small clock awake on it
                float sh = 52 * d;
                box(c, pad, 16 * d, inner, sh, 7 * d, 0xFF000000);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, 0.9f * d));
                p.setColor(0x47FFFFFF);
                c.drawRoundRect(r, 7 * d, 7 * d, p);
                p.setStyle(Paint.Style.FILL);
                box(c, pad + inner - 26 * d, 24 * d, 18 * d, 5 * d, 2.5f * d, 0xE6FFFFFF);
                box(c, pad + inner - 22 * d, 32 * d, 14 * d, 2.5f * d, 1.25f * d, 0x66FFFFFF);
                box(c, pad + inner / 2f - 3 * d, 16 * d + sh, 6 * d, 6 * d, 0, 0x33FFFFFF);
                box(c, pad + inner / 2f - 16 * d, 22 * d + sh, 32 * d, 3 * d, 1.5f * d, 0x4DFFFFFF);
            } else {
                // Smoother: one easy line, and where it is now
                path.reset();
                float sx = w / (118.5f * d);
                path.moveTo(-3 * d * sx, 73.5f * d);
                path.cubicTo(22.5f * d * sx, 73.5f * d, 33 * d * sx, 33 * d, 58.5f * d * sx, 45 * d);
                path.cubicTo(84 * d * sx, 57 * d, 91.5f * d * sx, 69 * d, 121.5f * d * sx, 30 * d);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(3 * d);
                // a shader is drawn at its paint's own strength: full, or the line all but vanished
                p.setColor(0xFFFFFFFF);
                p.setShader(ease);
                c.drawPath(path, p);
                p.setShader(null);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x4034D399);
                c.drawCircle(99 * d * sx, 48 * d, 9.75f * d, p);
                p.setColor(0xFFFFFFFF);
                c.drawCircle(99 * d * sx, 48 * d, 4.5f * d, p);
            }
            type.setTypeface(Ui.bold);
            type.setTextSize(Ui.dpf(nameSize));
            type.setLetterSpacing(-0.02f);
            type.setColor(0xFFFFFFFF);
            c.drawText(name, 13.5f * d, 122.5f * d, type);
            if (said != null) {
                type.setTypeface(Ui.medium);
                type.setTextSize(Ui.dpf(10.5f));
                type.setLetterSpacing(0f);
                type.setColor(0xA8FFFFFF);
                c.save();
                c.translate(13.5f * d, 129.5f * d);
                said.draw(c);
                c.restore();
            }
            rim(c, p, box, Ui.dpf(18));
        }
    }
}

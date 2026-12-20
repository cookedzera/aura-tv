package app.aura.home;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Who's watching: everyone's profile as a softly lit circle in their own colour, on frosted glass
 * over the wall, the one in use ringed in ivory. The remote's profile button opens it, and so does
 * Settings, Profiles. Left and right move, OK switches (a kids' profile asks the parents' PIN to
 * leave), Back puts it away with nothing changed. Nothing moves while you look, beyond the circles
 * rising in as it opens and the one in focus lifting toward you.
 */
final class ProfilePicker extends FrameLayout {
    interface Host {
        /** Runs {@code then} once a grown-up has said so: at once unless a kids' profile is in use. */
        void guarded(Runnable then);

        /** {@code id} is now the profile in use: everything rebuilt for them. */
        void switched(Profiles.Profile p);

        /** Profiles' own page in Settings, to add, remove or set a PIN. */
        void manage();

        void close();
    }

    private static final int SIZE = 128;

    private final Activity act;
    private final Host host;
    private final LinearLayout body, row;
    private final TextView hint;
    private final List<View> faces = new ArrayList<>();
    private final List<Runnable> picks = new ArrayList<>();
    private int at;
    private boolean shown;

    ProfilePicker(Activity a, Backdrop b, Host h) {
        super(a);
        act = a;
        host = h;
        setVisibility(GONE);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setClipChildren(false);
        GlassFrame veil = new GlassFrame(a, b, 0, 0.62f);
        veil.edgeLight = false;
        veil.setOnClickListener(v -> {
            if (shown) host.close();
        });
        veil.setFocusable(false);
        addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setClipChildren(false);
        body.setClickable(true);
        body.setFocusable(false);
        TextView kicker = Ui.caps(a, 8, 0x99FFFFFF, 0.4f);
        kicker.setText("AURA");
        body.addView(kicker);
        TextView title = Ui.text(a, 40, Ui.lightFace, 0xFFFFFFFF);
        title.setLetterSpacing(-0.03f);
        title.setText(act.getString(R.string.whos_watching));
        body.addView(title, lp(0, 6));
        row = new LinearLayout(a);
        row.setGravity(Gravity.TOP);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        body.addView(row, lp(0, 44));
        hint = Ui.text(a, 13, Ui.medium, 0x80FFFFFF);
        body.addView(hint, lp(0, 40));
        addView(body, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    boolean isOpen() {
        return shown;
    }

    void open() {
        shown = true;
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        build();
        setVisibility(VISIBLE);
        boolean calm = Ui.calm();
        animate().cancel();
        setAlpha(0f);
        animate().alpha(1f).setDuration(calm ? Ui.LOW_SHEET_IN : 320).setStartDelay(0)
                .setInterpolator(calm ? Ui.EASE_DECEL : Ui.SOFT).withEndAction(null).start();
        if (calm) {
            for (int i = 0; i < faces.size(); i++) {
                View f = faces.get(i);
                f.animate().cancel();
                f.setAlpha(1f);
                f.setTranslationY(0f);
            }
            hint.animate().cancel();
            hint.setAlpha(1f);
        } else {
            // each circle rises in a beat after the one before: calm, not a cascade
            for (int i = 0; i < faces.size(); i++) {
                View f = faces.get(i);
                f.setAlpha(0f);
                f.setTranslationY(Ui.dp(22));
                f.animate().alpha(1f).translationY(0f).setStartDelay(90 + i * 55L).setDuration(640).setInterpolator(Ui.EMPHASIZED).start();
            }
            hint.setAlpha(0f);
            hint.animate().alpha(1f).setStartDelay(420).setDuration(500).setInterpolator(Ui.SOFT).start();
        }
        String cur = Profiles.current(act);
        List<Profiles.Profile> all = Profiles.all(act);
        int start = 0;
        for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(cur)) start = i;
        focus(start);
    }

    void close() {
        if (!shown) return;
        shown = false;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        animate().cancel();
        animate().alpha(0f).setDuration(Ui.calm() ? Ui.CLOSE : 220).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(() -> {
            if (!shown) {
                setVisibility(GONE);
                row.removeAllViews();
                faces.clear();
                picks.clear();
            }
        }).start();
    }

    /** Every key while it's open. */
    boolean key(int code) {
        if (code == KeyEvent.KEYCODE_DPAD_LEFT && !faces.isEmpty()) focus((at - 1 + faces.size()) % faces.size());
        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT && !faces.isEmpty()) focus((at + 1) % faces.size());
        else if (Pad.isConfirm(code)) {
            if (at < picks.size()) picks.get(at).run();
        } else if (Pad.isBack(code) || code == KeyEvent.KEYCODE_MENU || code == HomeKeys.KEYCODE_PROFILE_SWITCH) {
            host.close();
        }
        return true;
    }

    private void build() {
        row.removeAllViews();
        faces.clear();
        picks.clear();
        String cur = Profiles.current(act);
        List<Profiles.Profile> all = Profiles.all(act);
        int sizeDp = (all.size() + 1) >= 5 ? 112 : SIZE;
        for (Profiles.Profile p : all) {
            boolean now = p.id.equals(cur);
            add(face(initial(p.name), p.color, now, p.kids), sizeDp, p.name,
                    now ? act.getString(R.string.watching) : p.kids ? act.getString(R.string.kids) : "",
                    p.kids && !now, () -> {
                        if (p.id.equals(Profiles.current(act))) {
                            host.close();
                            return;
                        }
                        // leaving a kids' profile is a grown-up thing; arriving in one never is
                        Runnable go = () -> host.switched(p);
                        if (p.kids) go.run();
                        else host.guarded(go);
                    });
        }
        // a quiet way to the rest, kept to the end of the row
        add(face("+", 0xFF8C93A6, false, false), sizeDp,
                all.size() < Profiles.MAX ? act.getString(R.string.add_or_edit) : act.getString(R.string.edit),
                "", false, host::manage);
        hint.setText(act.getString(R.string.ok_to_switch_back_to));
    }

    private void add(Face f, int sizeDp, String name, String tag, boolean kidsTag, Runnable run) {
        final int idx = faces.size();
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);
        col.addView(f, new LinearLayout.LayoutParams(Ui.dp(sizeDp), Ui.dp(sizeDp)));
        TextView n = Ui.text(act, 16, Ui.semibold, 0xFFFFFFFF);
        n.setText(name);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setMaxWidth(Ui.dp(sizeDp + 10));
        col.addView(n, lp(0, 4));
        TextView t = Ui.caps(act, 7, kidsTag ? 0xCCFFD166 : 0x8CFFFFFF, 0.3f);
        t.setText(tag);
        col.addView(t, lp(0, 5));
        col.setTag(f);
        col.setFocusable(true);
        col.setClickable(true);
        col.setOnClickListener(v -> {
            if (!shown) return;
            at = idx;
            run.run();
        });
        col.setOnFocusChangeListener((v, has) -> {
            if (has) at = idx;
            lift(col, f, n, has);
        });
        n.setAlpha(0.6f);
        f.setAlpha(0.72f);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(sizeDp + 10), ViewGroup.LayoutParams.WRAP_CONTENT);
        l.leftMargin = l.rightMargin = Ui.dp(6);
        row.addView(col, l);
        faces.add(col);
        picks.add(run);
    }

    /** The circle in focus comes toward you and brightens; the rest settle back, a little dimmer. */
    private static void lift(View col, Face f, TextView name, boolean has) {
        boolean calm = Ui.calm();
        long dur = calm ? Ui.LOW_FOCUS_IN : 380;
        float sc = has ? (calm ? 1.06f : 1.12f) : 1f;
        f.animate().scaleX(sc).scaleY(sc).alpha(has ? 1f : 0.72f)
                .setDuration(dur).setStartDelay(0).setInterpolator(calm ? Ui.EASE_DECEL : Ui.EMPHASIZED).start();
        name.animate().alpha(has ? 1f : 0.6f).translationY(has && !calm ? Ui.dp(6) : 0f).setDuration(dur).setStartDelay(0)
                .setInterpolator(calm ? Ui.EASE_DECEL : Ui.EMPHASIZED).start();
        f.lit(has);
    }

    private void focus(int i) {
        if (faces.isEmpty()) return;
        at = i;
        faces.get(i).requestFocus();
    }

    private static String initial(String name) {
        String s = name == null ? "" : name.trim();
        return s.isEmpty() ? "?" : s.substring(0, s.offsetByCodePoints(0, 1)).toUpperCase(Locale.getDefault());
    }

    private Face face(String letter, int color, boolean current, boolean kids) {
        return new Face(act, letter, color, current, kids);
    }

    private static LinearLayout.LayoutParams lp(int left, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = Ui.dp(left);
        p.topMargin = Ui.dp(top);
        return p;
    }

    /**
     * One person: their colour lit from the upper left like a pearl, their initial in light type,
     * a subtle ivory active indicator when it's the profile in use, a warm star badge for kids,
     * and a crisp white focus ring with a soft halo while in focus.
     */
    private static final class Face extends View {
        private final String letter;
        private final int color;
        private final boolean current, kids;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG),
                focusRing = new Paint(Paint.ANTI_ALIAS_FLAG), active = new Paint(Paint.ANTI_ALIAS_FLAG),
                badgeFill = new Paint(Paint.ANTI_ALIAS_FLAG), badgeCut = new Paint(Paint.ANTI_ALIAS_FLAG),
                badgeStar = new Paint(Paint.ANTI_ALIAS_FLAG),
                halo = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private final RectF activePill = new RectF();
        private final Path star = new Path();
        private float badgeCx, badgeCy, badgeR, pillRad;
        private float glow;
        private android.animation.ValueAnimator anim;
        private static final float HALO = 1.3f;

        Face(Activity a, String letter, int color, boolean current, boolean kids) {
            super(a);
            this.letter = letter;
            this.color = color;
            this.current = current;
            this.kids = kids;
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Ui.dpf(1.5f));
            ring.setColor(0x80F4EFE6);
            focusRing.setStyle(Paint.Style.STROKE);
            focusRing.setStrokeWidth(Ui.dpf(2.5f));
            focusRing.setColor(Ui.ringTop());
            active.setColor(0xE6F4EFE6);
            badgeFill.setColor(0xFFFFC44D);
            badgeCut.setStyle(Paint.Style.STROKE);
            badgeCut.setStrokeWidth(Ui.dpf(2f));
            badgeCut.setColor(0xCC0C0E12);
            badgeStar.setColor(0xFF2A1606);
            text.setColor(0xFFFFFFFF);
            text.setTypeface(Ui.lightFace);
            text.setTextAlign(Paint.Align.CENTER);
        }

        void lit(boolean on) {
            if (anim != null) anim.cancel();
            float target = on ? 1f : 0f;
            if (Ui.calm()) {
                glow = target;
                invalidate();
                return;
            }
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(glow, target);
            anim = va;
            va.setDuration(380);
            va.setInterpolator(Ui.SOFT);
            va.addUpdateListener(v -> {
                glow = (float) v.getAnimatedValue();
                invalidate();
            });
            va.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (anim != null) anim.cancel();
            animate().cancel();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            // the halo needs room around the circle: the circle keeps to the middle of the view
            float cx = w / 2f, cy = h / 2f, r = Math.min(cx, cy) / HALO;
            fill.setShader(new RadialGradient(cx - r * 0.32f, cy - r * 0.44f, r * 1.5f,
                    new int[]{mix(color, 0xFFFFFFFF, 0.28f), color, mix(color, 0xFF000000, 0.45f)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            halo.setShader(new RadialGradient(cx, cy, r * HALO,
                    new int[]{(color & 0x00FFFFFF) | 0x66000000, color & 0x00FFFFFF}, new float[]{0.72f, 1f}, Shader.TileMode.CLAMP));
            text.setTextSize(r * 0.86f);
            float pw = Ui.dpf(14f), ph = Ui.dpf(3.5f), py = cy + r + Ui.dpf(9.5f);
            pillRad = ph / 2f;
            activePill.set(cx - pw / 2f, py - pillRad, cx + pw / 2f, py + pillRad);
            if (kids) {
                badgeCx = cx + r * 0.70f;
                badgeCy = cy + r * 0.70f;
                badgeR = Ui.dpf(9.5f);
                float sr = badgeR * 0.58f, ir = sr * 0.44f;
                star.reset();
                for (int i = 0; i < 10; i++) {
                    double ang = -Math.PI / 2.0 + i * Math.PI / 5.0;
                    float rad = (i & 1) == 0 ? sr : ir;
                    float px = badgeCx + (float) (Math.cos(ang) * rad);
                    float pyStar = badgeCy + (float) (Math.sin(ang) * rad);
                    if (i == 0) star.moveTo(px, pyStar);
                    else star.lineTo(px, pyStar);
                }
                star.close();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy) / HALO;
            if (glow > 0f && !Ui.light) {
                halo.setAlpha(Math.round(255 * glow));
                c.drawCircle(cx, cy, r * HALO, halo);
            }
            c.drawCircle(cx, cy, r, fill);
            if (current && glow < 1f) {
                ring.setAlpha(Math.round(0x80 * (1f - glow)));
                c.drawCircle(cx, cy, r + Ui.dpf(5), ring);
            }
            if (glow > 0f) {
                focusRing.setColor(Ui.ringTop());
                focusRing.setStrokeWidth(Ui.dpf(Ui.highContrast ? 3.5f : 2.5f));
                focusRing.setAlpha(Math.round(255 * glow));
                c.drawCircle(cx, cy, r + Ui.dpf(5), focusRing);
            }
            if (current) {
                c.drawRoundRect(activePill, pillRad, pillRad, active);
            }
            text.getFontMetrics(fm);
            c.drawText(letter, cx, cy - (fm.ascent + fm.descent) / 2f, text);
            if (kids) {
                c.drawCircle(badgeCx, badgeCy, badgeR, badgeFill);
                c.drawCircle(badgeCx, badgeCy, badgeR, badgeCut);
                c.drawPath(star, badgeStar);
            }
        }

        private static int mix(int a, int b, float t) {
            return Color.rgb((int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                    (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                    (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
        }
    }
}

package app.aura.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Grid entry: the card, with its name surfacing beneath according to the chosen name mode. On HIGH
 * the name rides the tile's growth. Light mode places it at its final position in one frame.
 */
final class Cell extends LinearLayout {
    final Card card;
    final TextView label;
    final String tag;
    int span = HomeGrid.SMALL;
    /** What the tile was painted from: one painted from the same can be kept as the grid changes. */
    String sig;
    /** The category row it's in ({@link Categories}), or null on the grid: an app can be in two rows. */
    String row;

    /** The name fades in over this once its tile is 80 % up, and out over this; in a quick run it waits for the run to stop. */
    private static final int NAME_IN = 120, NAME_OUT = 100, RUN_REST = 180;
    /**
     * White at 33 strengths, made once. On HIGH the name keeps its soft shadow and fades by its colour:
     * a fading view with a shadow layer would go offscreen every frame.
     */
    private static final ColorStateList[] INK = new ColorStateList[33];

    private String nameMode = "focus";
    private boolean inDock;
    /** How strongly the name shows, 0 to 1, and how: 1 by its colour with a shadow (HIGH), 0 by the view's alpha (LOW). */
    private float named;
    private int styled = -1;
    /** Focus has arrived; the name waits for the tile to be 80 % up. */
    private boolean rising;
    private ValueAnimator fade;
    private float fadeFrom, fadeTo;
    private final Runnable reveal = () -> fadeName(targetAlpha(true), NAME_IN);
    private boolean selectedBadge;
    private Paint badgeFill, badgeRing, badgeCheck;
    private Path badgePath;

    /** Its key among home's tiles: the app (or folder, or input), and on category rows its row too. */
    String key() {
        return row == null ? tag : row + "|" + tag;
    }

    Cell(Context c, Tiles.Painter painter, int color, String name, String tag, int wDp, int hDp) {
        super(c);
        this.tag = tag;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setClipChildren(false);
        setClipToPadding(false);

        card = new Card(c, painter, color, wDp >= 140 ? 15 : 10);
        // TalkBack says the app's name as its tile takes focus
        card.setContentDescription(name);
        addView(card, new LayoutParams(Ui.dp(wDp), Ui.dp(hDp)));

        label = Ui.text(c, 12, Ui.medium, 0xFFFFFFFF);
        label.setText(name);
        label.setGravity(Gravity.CENTER);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // the card says it already
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams ll = new LayoutParams(Ui.dp(wDp), ViewGroup.LayoutParams.WRAP_CONTENT);
        ll.topMargin = Ui.dp(12);
        addView(label, ll);
        showName(0f);

        card.focusListener = (cd, gained) -> focused(gained);
        card.moved = this::ride;
    }

    private float targetAlpha(boolean focused) {
        if ("hidden".equals(nameMode)) return 0f;
        if ("always".equals(nameMode)) return focused ? 1f : 0.75f;
        if ("tvos".equals(nameMode) && inDock) return 0f;
        return focused ? 1f : 0f;
    }

    /** Show the name under every tile, on focus, hidden on the Apple TV dock tray, or hidden everywhere. */
    void setNameMode(String mode, boolean dockRow) {
        nameMode = mode;
        inDock = dockRow;
        removeCallbacks(reveal);
        rising = false;
        if (fade != null) fade.cancel();
        showName(targetAlpha(card.isFocused()));
        place();
    }

    /** Focus came (the name waits for the tile to be 80 % up, see {@link #ride}) or went (it fades now). */
    private void focused(boolean gained) {
        removeCallbacks(reveal);
        rising = gained;
        if (gained) {
            place();
            // back before a frame of its fall, a tile already up has no rise left to bring the name
            ride();
        } else {
            fadeName(targetAlpha(false), Math.round(NAME_OUT * card.pace));
        }
    }

    /** Toggles the multi-select checkmark badge over the card's top-right corner; zero overhead when off. */
    void setSelectedBadge(boolean on) {
        if (selectedBadge == on) return;
        selectedBadge = on;
        card.setSelected(on);
        invalidate();
    }

    boolean isSelectedBadge() {
        return selectedBadge;
    }

    /** Each frame the tile moves: on HIGH the name rides its growth; once the tile is 80 % up, the name comes. */
    private void ride() {
        if (selectedBadge) invalidate();
        if (!Ui.light) label.setTranslationY(rideFor(card.getScaleY()));
        if (rising && card.risen() >= 0.8f) {
            rising = false;
            // a quick run (a held key): no names until it stops
            if (card.pace < 1f) postDelayed(reveal, RUN_REST);
            else reveal.run();
        }
    }

    /**
     * Where the name sits: on HIGH riding the tile; on LOW where it will show, put there at once, or
     * left still when it stays on show at rest.
     */
    private void place() {
        if (!Ui.light) label.setTranslationY(rideFor(card.getScaleY()));
        else label.setTranslationY(targetAlpha(false) > 0f ? 0f : rideFor(card.focusedScale()));
    }

    /** How far the name moves down as its tile grows to {@code scale}: LABEL_OFFSET at the app scale. */
    private static float rideFor(float scale) {
        return Math.max(0f, Ui.dpf(Ui.LABEL_OFFSET) * (scale - 1f) / (Ui.FOCUS_SCALE_APP - 1f));
    }

    private void fadeName(float to, long ms) {
        // Avoid running an outgoing and incoming label animator for every remote step.
        if (Ui.calm()) {
            if (fade != null) fade.cancel();
            showName(to);
            return;
        }
        if (fade == null) {
            fade = ValueAnimator.ofFloat(0f, 1f);
            fade.setInterpolator(Ui.EASE_DECEL);
            fade.addUpdateListener(a -> showName(fadeFrom + (fadeTo - fadeFrom) * a.getAnimatedFraction()));
        }
        fade.cancel();
        if (to == named) {
            showName(to);
            return;
        }
        fadeFrom = named;
        fadeTo = to;
        fade.setDuration(ms);
        fade.start();
    }

    /**
     * The name at strength {@code a}. HIGH keeps its soft shadow and fades it with the colour; LOW draws
     * no text shadow and uses view alpha.
     */
    private void showName(float a) {
        named = a;
        int style = Ui.light ? 0 : 1;
        if (style != styled) {
            styled = style;
            if (style == 0) {
                label.setShadowLayer(0f, 0f, 0f, 0);
                label.setTextColor(0xFFFFFFFF);
            } else {
                label.setAlpha(1f);
            }
        }
        if (a <= 0.004f) {
            if (style == 0) label.setAlpha(0f);
            else {
                label.setTextColor(ink(0f));
                label.setShadowLayer(0f, 0f, 0f, 0);
            }
            if (label.getVisibility() != INVISIBLE) label.setVisibility(INVISIBLE);
            return;
        }
        if (label.getVisibility() != VISIBLE) label.setVisibility(VISIBLE);
        if (style == 0) {
            label.setAlpha(a);
        } else {
            label.setTextColor(ink(a));
            label.setShadowLayer(Ui.dpf(8), 0f, Ui.dpf(1), Ui.withAlpha(0, Math.round(0x59 * a)));
        }
    }

    private static ColorStateList ink(float a) {
        int i = Math.round(Ui.clamp(a, 0f, 1f) * 32f);
        if (INK[i] == null) INK[i] = ColorStateList.valueOf(Ui.withAlpha(0xFFFFFFFF, Math.round(255f * i / 32f)));
        return INK[i];
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(reveal);
        rising = false;
        if (fade != null && fade.isStarted()) fade.end();
        super.onDetachedFromWindow();
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (!selectedBadge) return;
        int w = card.getWidth(), h = card.getHeight();
        if (w <= 0 || h <= 0) return;
        if (badgeFill == null) {
            badgeFill = new Paint(Paint.ANTI_ALIAS_FLAG);
            badgeFill.setColor(0xFF34C77B);
            badgeRing = new Paint(Paint.ANTI_ALIAS_FLAG);
            badgeRing.setStyle(Paint.Style.STROKE);
            badgeRing.setColor(0xFFFFFFFF);
            badgeCheck = new Paint(Paint.ANTI_ALIAS_FLAG);
            badgeCheck.setStyle(Paint.Style.STROKE);
            badgeCheck.setColor(0xFFFFFFFF);
            badgeCheck.setStrokeCap(Paint.Cap.ROUND);
            badgeCheck.setStrokeJoin(Paint.Join.ROUND);
            badgePath = new Path();
        }
        badgeRing.setStrokeWidth(Ui.dpf(1.5f));
        badgeCheck.setStrokeWidth(Ui.dpf(2.2f));
        float cx = (card.getLeft() + card.getRight()) / 2f + card.getTranslationX();
        float cy = (card.getTop() + card.getBottom()) / 2f + card.getTranslationY();
        float hw = (w / 2f) * card.getScaleX();
        float hh = (h / 2f) * card.getScaleY();
        float r = Ui.dpf(11f);
        float pad = Ui.dpf(13f);
        float bx = cx + hw - pad;
        float by = cy - hh + pad;
        c.drawCircle(bx, by, r, badgeFill);
        c.drawCircle(bx, by, r - badgeRing.getStrokeWidth() / 2f, badgeRing);
        badgePath.rewind();
        badgePath.moveTo(bx - r * 0.40f, by + r * 0.02f);
        badgePath.lineTo(bx - r * 0.08f, by + r * 0.34f);
        badgePath.lineTo(bx + r * 0.44f, by - r * 0.28f);
        c.drawPath(badgePath, badgeCheck);
    }

    /** Fades (the intro cascade) apply straight to the card and label: no offscreen layer per tile. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }
}

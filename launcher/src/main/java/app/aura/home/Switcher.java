package app.aura.home;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Recent apps, newest first. Left goes back in time, Right goes forward, Up dismisses
 * one app and Down selects Clear all. Back belongs to the host, which knows the prior app.
 * Large previews only slide and scale: fading one would require an offscreen layer.
 */
final class Switcher extends FrameLayout {
    interface Host {
        AppRepo.App find(String pkg);

        /** A card for {@code a} in the home screen's tile style. */
        Card card(AppRepo.App a);

        void launch(AppRepo.App a, View from);

        /** Forget it in recents and ask Android to free it. */
        void close(AppRepo.App a);

        /** Remove every app in the deck from recents. */
        void closeAll(List<AppRepo.App> all);

        /** No apps remain in the deck after removing {@code count} entries. */
        void cleared(int count);

        /** The screen as {@code pkg} was just left, if it's in memory; else null. */
        Bitmap shot(String pkg);
    }

    private static final int MATCH = LayoutParams.MATCH_PARENT, WRAP = LayoutParams.WRAP_CONTENT;
    private static final float SIDE_SCALE = 0.84f;
    private static final int MAX_CARD_DP = 700;

    private final Activity act;
    private final Host host;
    private final View veil;
    private final GradientDrawable room = new GradientDrawable();
    private final View overview;
    private int lastTone;
    private final FrameLayout deck, track;
    private final LinearLayout mast, meter, closeAll;
    private final TextView title, empty, hint, closeLabel, memText;
    private final View memFill;
    private final ImageView closeIcon;
    private final GradientDrawable closeIdle, closeLit;
    private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix shadowMatrix = new Matrix();
    private Bitmap shadowBmp;
    private final Paint activeRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF activeRimRect = new RectF();
    private final int touchSlop;
    private final List<AppRepo.App> apps = new ArrayList<>();
    private final List<Item> items = new ArrayList<>();
    private int at;
    private boolean onButton, busy, opening, closing, launching;
    private int safeLeft, safeTop, safeW, safeH, cardLeft, cardTop, cardW, cardH;
    private int headerH, headerGap, sideHeaderW;
    private float sideOffset;
    private String appHint;

    Switcher(Activity a, Backdrop b, Host h) {
        super(a);
        act = a;
        host = h;
        touchSlop = android.view.ViewConfiguration.get(a).getScaledTouchSlop();
        activeRim.setStyle(Paint.Style.STROKE);
        setVisibility(GONE);
        setClipChildren(false);
        // Opaque even over protected video. No screenshot or wallpaper is sampled for the room.
        veil = new View(a);
        room.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        room.setGradientCenter(0.5f, 0.32f);
        room.setGradientRadius(Ui.dp(900));
        room.setColors(new int[]{0xFF302E37, 0xFF191920, 0xFF0E0F15});
        veil.setBackground(room);
        addView(veil);

        deck = new FrameLayout(a) {
            { setChildrenDrawingOrderEnabled(true); }

            // Each side paints outside-in, leaving the target on top even during rapid reversals.
            @Override protected int getChildDrawingOrder(int count, int i) {
                return i < at ? i : count - 1 - (i - at);
            }

            @Override public boolean hasOverlappingRendering() { return false; }
        };
        deck.setClipChildren(false);
        addView(deck);

        mast = new LinearLayout(a);
        mast.setGravity(Gravity.CENTER_VERTICAL);
        mast.addView(new Horizon.Mark(a), new LinearLayout.LayoutParams(Ui.dp(26), Ui.dp(26)));
        title = Ui.text(a, 17, Ui.semibold, Horizon.accent());
        title.setText(R.string.key_action_switcher);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(9), 0, 0, 0);
        mast.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1f));
        meter = new LinearLayout(a);
        meter.setGravity(Gravity.CENTER_VERTICAL);
        memText = Ui.text(a, 13, Ui.medium, 0xDCEBEAF1);
        Ui.tabular(memText);
        meter.addView(memText);
        track = new FrameLayout(a);
        track.setBackground(surface(0x32FFFFFF, 2));
        memFill = new View(a);
        memFill.setBackground(surface(Horizon.accent(), 2));
        memFill.setPivotX(0f);
        track.addView(memFill);
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(Ui.dp(68), Ui.dp(4));
        bar.leftMargin = Ui.dp(12);
        meter.addView(track, bar);
        mast.addView(meter, new LinearLayout.LayoutParams(WRAP, MATCH));
        addView(mast);
        // Non-interactive map, oldest on the left to match the direction of the deck.
        // The header icons already exist. Never touch storage or create smaller bitmaps here.
        overview = new View(a) {
            final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                int size = items.size();
                if (size < 2 || !isOpen() || launching || mast.getVisibility() != VISIBLE) return;
                float step = Ui.dpf(33), half = step * size / 2, mid = getWidth() * .5f;
                float reserved = Math.max(meter.getWidth(), title.getPaint().measureText(title.getText().toString())
                        + title.getLeft() + title.getPaddingLeft());
                if (half + reserved + Ui.dp(12) > mid) return;
                float y = getHeight() * .5f;
                for (int i=0; i<size; i++) {
                    boolean focus = at == i;
                    float x = mid + half - (i+.5f)*step, radius = Ui.dpf(focus ? 13 : 10), corner = radius*.5f;
                    ink.setColor(focus ? Ui.IVORY : 0x36ffffff);
                    c.drawRoundRect(x-radius, y-radius, x+radius, y+radius, corner, corner, ink);
                    android.graphics.drawable.Drawable icon = items.get(i).badge.getDrawable();
                    if (icon == null || icon.getBounds().isEmpty()) {
                        ink.setColor(focus ? Pad.DARK : Ui.IVORY);
                        c.drawCircle(x,y,Ui.dpf(3),ink);
                        continue;
                    }
                    android.graphics.Rect box = icon.getBounds();
                    float scale = radius*1.45f / Math.max(box.width(),box.height());
                    c.save();
                    c.translate(x,y);
                    c.scale(scale,scale);
                    c.translate(-box.exactCenterX(),-box.exactCenterY());
                    icon.draw(c);
                    c.restore();
                }
            }
        };
        overview.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(overview);

        closeAll = new LinearLayout(a);
        closeAll.setGravity(Gravity.CENTER);
        closeIdle = surface(0xFF32323C, 24);
        closeIdle.setStroke(Ui.hair(), 0x38FFFFFF);
        closeLit = surface(0xFFFFFFFF, 24);
        closeAll.setContentDescription(a.getString(R.string.recents_clear_all));
        closeAll.setOnClickListener(v -> clearAll());
        closeIcon = new ImageView(a);
        closeIcon.setImageResource(R.drawable.ic_trash);
        closeAll.addView(closeIcon, new LinearLayout.LayoutParams(Ui.dp(19), Ui.dp(19)));
        closeLabel = Ui.text(a, 15, Ui.semibold, Ui.IVORY);
        closeLabel.setText(R.string.recents_clear_all);
        closeLabel.setPadding(Ui.dp(9), 0, 0, 0);
        closeAll.addView(closeLabel);
        addView(closeAll);

        hint = Ui.text(a, 14.5f, Ui.medium, 0xDCEBEAF1);
        hint.setSingleLine(false);
        hint.setMaxLines(2);
        hint.setGravity(Gravity.CENTER);
        addView(hint);

        empty = Ui.text(a, 17, Ui.medium, 0xCCFFFFFF);
        empty.setText(R.string.apps_you_open_will_line);
        empty.setSingleLine(false);
        empty.setGravity(Gravity.CENTER);
        empty.setFocusable(true);
        addView(empty);

        // the app between card and full screen: its colour, its icon and name in the middle
        zoom = new FrameLayout(a);
        zoomBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF222833, 0xFF0B0D12});
        zoom.setBackground(zoomBg);
        zoom.setClipToOutline(true);
        zoom.setPivotX(0f);
        zoom.setPivotY(0f);
        zoom.setVisibility(GONE);
        zoomMid = new LinearLayout(a);
        zoomMid.setOrientation(LinearLayout.VERTICAL);
        zoomMid.setGravity(Gravity.CENTER_HORIZONTAL);
        zoomIcon = new ImageView(a);
        GradientDrawable clip = new GradientDrawable();
        clip.setCornerRadius(Ui.dpf(22));
        zoomIcon.setBackground(clip);
        zoomIcon.setClipToOutline(true);
        zoomMid.addView(zoomIcon, new LinearLayout.LayoutParams(Ui.dp(96), Ui.dp(96)));
        zoomName = Ui.text(a, 19, Ui.semibold, 0xF2FFFFFF);
        zoomName.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams zl = new LinearLayout.LayoutParams(WRAP, WRAP);
        zl.topMargin = Ui.dp(18);
        zoomMid.addView(zoomName, zl);
        zoomShot = new ImageView(a);
        zoomShot.setScaleType(ImageView.ScaleType.CENTER_CROP);
        zoom.addView(zoomShot);
        zoom.addView(zoomMid, new LayoutParams(WRAP, WRAP, Gravity.CENTER));
        addView(zoom);
    }

    private static GradientDrawable surface(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(Ui.dpf(radius));
        return d;
    }

    // Set before measuring children. Use the same geometry when warming a detached card.
    private static void place(View v, int x, int y, int w, int h) {
        LayoutParams p = (LayoutParams) v.getLayoutParams();
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.leftMargin = x;
        p.topMargin = y;
        p.width = w;
        p.height = h;
    }

    private void fitParent() {
        View parent = getParent() instanceof View ? (View) getParent() : this;
        ViewGroup.LayoutParams p = getLayoutParams();
        int w = p != null && p.width > 0 ? p.width : parent.getWidth();
        int h = p != null && p.height > 0 ? p.height : parent.getHeight();
        fit(w > 0 ? w : Ui.dp(Ui.screenWdp), h > 0 ? h : Ui.dp(Ui.screenHdp));
    }

    @Override protected void onMeasure(int w, int h) {
        fit(MeasureSpec.getSize(w), MeasureSpec.getSize(h));
        super.onMeasure(w, h);
    }

    /** Reserve the taller of the two rails on both sides, keeping the preview itself centered. */
    private void fit(int width, int height) {
        int left = Ui.dp(Ui.insetLeft), top = Ui.dp(Ui.insetTop);
        int w = Math.max(1, width - left - Ui.dp(Ui.insetRight));
        int h = Math.max(1, height - top - Ui.dp(Ui.insetBottom));
        if (safeW == w && safeH == h && safeLeft == left && safeTop == top) return;
        safeW = w;
        safeH = h;
        safeLeft = left;
        safeTop = top;
        boolean compact = w < Ui.dp(700) || h < Ui.dp(440);
        int edgeX = Math.min(Ui.dp(48), Math.round(w * 0.05f));
        int edgeY = Math.min(Ui.dp(27), Math.round(h * 0.05f));
        int inner = Math.max(1, w - 2 * edgeX);
        int mastH = h < Ui.dp(320) ? 0 : Ui.dp(28);
        place(mast, left + edgeX, top + edgeY, inner, mastH);
        place(overview, left + edgeX, top + edgeY, inner, mastH);
        if (!launching) mast.setVisibility(mastH == 0 ? GONE : VISIBLE);
        track.setVisibility(inner < Ui.dp(420) ? GONE : VISIBLE);
        place(empty, left + edgeX, top + (h - Ui.dp(72)) / 2, inner, Ui.dp(72));

        // Wrap between commands, never between a direction and its action. The footer
        // keeps the same height when Clear all takes focus, so the preview doesn't jump.
        String browse = act.getString(R.string.recents_browse);
        String actions = act.getString(Build.VERSION.SDK_INT >= 34 ? R.string.recents_remove : R.string.recents_close);
        String line = browse + "  ·  " + actions;
        hint.setTextSize(14.5f * Ui.textScale);
        boolean wrap = hint.getPaint().measureText(line) > inner;
        appHint = wrap ? browse + "\n" + actions : line;
        if (wrap) Ui.fitLines(hint, appHint, inner, 2, 14.5f, 12f);
        hint.setText(onButton ? act.getString(R.string.recents_clear_hint) : appHint);
        int hintH = hint.getLineHeight() * (wrap ? 2 : 1) + Ui.dp(2);
        int hintTop = top + h - edgeY - hintH;
        place(hint, left + edgeX, hintTop, inner, hintH);
        int buttonW = Math.min(inner, Math.max(Ui.dp(140),
                Ui.dp(68) + (int) Math.ceil(closeLabel.getPaint().measureText(closeLabel.getText().toString()))));
        int buttonH = Ui.dp(compact ? 38 : 44);
        int buttonTop = hintTop - Ui.dp(compact ? 6 : 10) - buttonH;
        place(closeAll, left + (w - buttonW) / 2, buttonTop, buttonW, buttonH);

        headerH = Ui.dp(42 * Ui.textScale);
        headerGap = Ui.dp(compact ? 8 : 12);
        int above = edgeY + mastH + Ui.dp(compact ? 4 : 8) + headerH + headerGap;
        int below = top + h - buttonTop + Ui.dp(compact ? 12 : 18);
        int roomH = h - 2 * Math.max(above, below);
        int gap = Ui.dp(compact ? 14 : 22);
        int peek = Math.min(Ui.dp(140), Math.round(inner * 0.22f));
        int roomW = inner - 2 * (peek + gap);
        cardW = Math.max(1, Math.min(Ui.dp(MAX_CARD_DP), Math.min(roomW, roomH * 16 / 9)));
        cardH = Math.max(1, Math.round(cardW * 9f / 16f));
        cardLeft = left + (w - cardW) / 2;
        cardTop = top + (h - cardH) / 2;
        sideOffset = cardW * (1f + SIDE_SCALE) / 2 + gap;
        sideHeaderW = Math.min(cardW, Math.max(1, (int) (((inner - cardW) / 2 - gap) / SIDE_SCALE)));
        if (!items.isEmpty()) layoutDeck(false);
    }

    // ---- zoom: an app grows out of its card, or folds back into it -----------------------------

    private final FrameLayout zoom;
    private final LinearLayout zoomMid;
    private final ImageView zoomIcon, zoomShot;
    private final TextView zoomName;
    private final GradientDrawable zoomBg;
    private final RectF zoomFrom = new RectF();
    private ValueAnimator zoomAnim;

    /** The host alone supplies screenshots. Otherwise use the app's launch colors and icon. */
    private void dress(AppRepo.App a, Bitmap shot) {
        zoomBg.setColors(new int[]{Ui.mix(a.color, 0xFF000000, 0.35f), Ui.mix(a.color, 0xFF000000, 0.78f)});
        zoomIcon.setImageDrawable(a.icon());
        zoomName.setText(a.label);
        zoomShot.setImageBitmap(shot);
        zoomShot.setVisibility(shot != null ? VISIBLE : GONE);
        zoomMid.setVisibility(shot != null ? INVISIBLE : VISIBLE);
        zoom.setVisibility(VISIBLE);
    }

    /**
     * The zoom between {@link #zoomFrom} (f = 0) and the whole screen (f = 1). It is scaled, never
     * laid out again, and its corners are kept at a card's radius as it grows, easing to square.
     */
    private void frame(float f) {
        float w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
        float l = zoomFrom.left * (1 - f), t = zoomFrom.top * (1 - f);
        float zw = zoomFrom.width() + (w - zoomFrom.width()) * f, zh = zoomFrom.height() + (h - zoomFrom.height()) * f;
        float sx = zw / w, sy = zh / h;
        zoom.setTranslationX(l);
        zoom.setTranslationY(t);
        zoom.setScaleX(sx);
        zoom.setScaleY(sy);
        zoomBg.setCornerRadius(Ui.dpf(22) * (1 - f) / Math.max(0.05f, Math.min(sx, sy)));
        // the name comes in only as it nears full size; on a card it would be a smudge
        zoomName.setAlpha(Math.max(0f, f * 1.6f - 0.6f));
        // the icon grows evenly however the pane stretches, and never smaller than a third
        float k = Math.max(0.3f, Math.min(sx, sy));
        zoomMid.setScaleX(k / sx);
        zoomMid.setScaleY(k / sy);
    }

    private void runZoom(float from, float to, long ms, Runnable end) {
        if (Ui.reduceMotion || getWidth() == 0 || getHeight() == 0) {
            frame(to);
            end.run();
            return;
        }
        zoomAnim = ValueAnimator.ofFloat(from, to);
        zoomAnim.setDuration(ms);
        zoomAnim.setInterpolator(Ui.EMPHASIZED);
        zoomAnim.addUpdateListener(v -> frame((float) v.getAnimatedValue()));
        zoomAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator x) {
                zoomAnim = null;
                end.run();
            }
        });
        frame(from);
        zoomAnim.start();
    }

    /** A fold is just a cover. The cached card stays visible and focusable underneath. */
    private void hideZoom() {
        if (zoom.getVisibility() == GONE) return;
        if (zoomAnim != null) {
            zoomAnim.removeAllListeners();
            zoomAnim.cancel();
            zoomAnim = null;
        }
        zoom.setVisibility(GONE);
        zoomShot.setImageBitmap(null);
        zoomIcon.setImageDrawable(null);
    }

    boolean isLaunching() {
        return launching;
    }

    /**
     * Opening {@code a}: its card grows to fill the screen and becomes a launch screen, held
     * still, while the other cards fall away. {@code start} opens the app at once, so however long
     * it takes to appear is spent behind the launch screen rather than on a frozen switcher.
     */
    void launchInto(AppRepo.App a, Runnable start) {
        if (!isOpen() || launching) return;
        Item source = null;
        for (int k = 0; k < apps.size(); k++) if (apps.get(k).pkg.equals(a.pkg)) source = items.get(k);
        Bitmap from = host.shot(a.pkg);
        if (from == null && source != null) from = source.card.art();
        // Back may target a card outside the visible trio. In that case start at the center.
        zoomFrom.set(cardLeft, cardTop, cardLeft + cardW, cardTop + cardH);
        if (!opening && source != null && source.getVisibility() == VISIBLE && source.card.isLaidOut()) {
            int[] p = new int[2], base = new int[2];
            source.card.getLocationInWindow(p);
            getLocationInWindow(base);
            float x = p[0] - base[0], y = p[1] - base[1];
            float right = x + source.card.getWidth() * source.getScaleX();
            float bottom = y + source.card.getHeight() * source.getScaleY();
            if (x < getWidth() && y < getHeight() && right > 0 && bottom > 0) zoomFrom.set(x, y, right, bottom);
        }
        stopMotion();
        removeCallbacks(clearedLater);
        clearedLater = null;
        busy = launching = true;
        deck.setVisibility(INVISIBLE);
        mast.setVisibility(INVISIBLE);
        closeAll.setVisibility(INVISIBLE);
        hint.setVisibility(INVISIBLE);
        overview.setVisibility(INVISIBLE);
        empty.setVisibility(INVISIBLE);
        dress(a, from);
        runZoom(0f, 1f, Ui.light ? Ui.CLOSE : 300, () -> veil.setVisibility(INVISIBLE));
        // the first frame of the zoom goes out before the app's own start takes the CPU
        launchStart = () -> {
            launchStart = null;
            if (start != null) start.run();
        };
        postDelayed(launchStart, 48);
    }

    private void stopMotion() {
        opening = false;
        removeCallbacks(launchStart);
        removeCallbacks(removalDone);
        launchStart = removalDone = null;
        cancelMemory();
        hideZoom();
        deck.animate().cancel();
        closeAll.animate().cancel();
        closeAll.cancelPendingInputEvents();
        for (Item item : items) item.stop();
    }

    private void putAway() {
        setVisibility(GONE);
        deck.animate().cancel();
        deck.setTranslationY(0f);
        deck.setScaleX(1f);
        deck.setScaleY(1f);
        closeAll.setScaleX(1f);
        closeAll.setScaleY(1f);
        deck.removeAllViews();
        items.clear();
        apps.clear();
        at = 0;
        launching = closing = busy = onButton = false;
    }

    /** A new opening owns all callbacks, including a clear that outlived its closing animation. */
    void reset() {
        removeCallbacks(closeDone);
        removeCallbacks(clearedLater);
        closeDone = clearedLater = null;
        removeCallbacks(paintNext);
        toPaint.clear();
        stopMotion();
        putAway();
    }

    /** Fading applies to each child's draws, never to an offscreen copy of the whole screen. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE && !closing;
    }

    /** Still on screen, dropping away: keys wait. */
    boolean isClosing() {
        return closing;
    }

    /** The host has already filtered this list for the active profile. */
    void open(Map<String, Long> recent, String current) {
        reset();
        fitParent();
        long now = System.currentTimeMillis();
        MediaWatch.Playing np = MediaWatch.now(act);
        String playing = np != null && np.playing ? np.pkg : null;
        for (Map.Entry<String, Long> e : recent.entrySet()) {
            AppRepo.App a = host.find(e.getKey());
            if (a == null) continue;
            if (a.pkg.equals(current)) at = apps.size();
            boolean live = a.pkg.equals(playing);
            String when = live ? "●  " + act.getString(R.string.playing_now)
                    : a.pkg.equals(current) ? act.getString(R.string.just_now) : Habits.ago(now - e.getValue());
            Item item = item(a);
            item.bind(a, when, live);
            apps.add(a);
            items.add(item);
            deck.addView(item);
        }
        boolean none = apps.isEmpty();
        title.setTextColor(Horizon.accent());
        ((GradientDrawable) memFill.getBackground()).setColor(Horizon.accent());
        activeRim.setStrokeWidth(Math.max(2f, Ui.dpf(Ui.highContrast ? 4f : 2.75f)));
        activeRim.setColor(Ui.highContrast ? 0xFFFFFFFF : Ui.IVORY);
        overview.setVisibility(VISIBLE);
        mast.setVisibility(mast.getLayoutParams().height > 0 ? VISIBLE : GONE);
        meter.setVisibility(INVISIBLE);
        empty.setVisibility(none ? VISIBLE : GONE);
        closeAll.setVisibility(none ? GONE : VISIBLE);
        hint.setVisibility(none ? GONE : VISIBLE);
        veil.setVisibility(VISIBLE);
        deck.setVisibility(VISIBLE);
        opening = true;
        setVisibility(VISIBLE);
        if (none) { refreshMap(); return; }
        layoutDeck(false);
        paintButton();
        if (Ui.reduceMotion) return;
        if (apps.get(at).pkg.equals(current)) {
            dress(apps.get(at), host.shot(current));
            frame(1f);
        } else {
            deck.setTranslationY(Ui.dpf(Ui.light ? 6 : 10));
            deck.animate().translationY(0f).setDuration(Ui.light ? 160 : 240).setInterpolator(Ui.EMPHASIZED).start();
        }
    }

    /** No posted focus/fold can race a key, a launch or the next opening. */
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (!opening) return;
        opening = false;
        if (apps.isEmpty()) {
            empty.requestFocus();
            return;
        }
        if (onButton) closeAll.requestFocus();
        else items.get(at).card.requestFocus();
        if (zoom.getVisibility() == VISIBLE) {
            zoomFrom.set(cardLeft, cardTop, cardLeft + cardW, cardTop + cardH);
            runZoom(1f, 0f, Ui.light ? Ui.LOW_SHEET_IN : 300, this::hideZoom);
        }
        scheduleMemory(220);
    }

    private void layoutDeck(boolean animate) {
        if (!animate) {
            try {
                shadowBmp = Ui.light ? null : Ui.shadow(cardW, cardH, Ui.dpf(22));
            } catch (OutOfMemoryError e) {
                shadowBmp = null;
            }
            for (Item item : items) item.resize();
        }
        for (int k = 0; k < items.size(); k++) items.get(k).position(k - at, animate && !Ui.reduceMotion);
        deck.invalidate();
        refreshMap();
    }

    private void refreshMap() {
        overview.invalidate();
        int tone = apps.isEmpty() ? 0 : apps.get(at).color;
        if (tone == lastTone) return;
        lastTone = tone;
        int light = tone == 0 || Ui.highContrast ? 0xff302e37 : Ui.mix(0xff232632, tone | 0xff000000, .28f);
        room.setColors(new int[]{light, 0xff161a25, 0xff090c13});
    }

    private int memoryRequest;
    private final Runnable readMemory = this::queryMemory;

    private void cancelMemory() {
        memoryRequest++;
        removeCallbacks(readMemory);
        memFill.animate().cancel();
    }

    private void scheduleMemory(long delay) {
        cancelMemory();
        if (mast.getVisibility() == VISIBLE) postDelayed(readMemory, delay);
    }

    /** This optional binder call never holds up the first frame, or a move across the deck. */
    private void queryMemory() {
        if (!isOpen() || busy || apps.isEmpty()) return;
        int request = memoryRequest;
        Context app = act.getApplicationContext();
        new SafeThread(() -> {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            try {
                ActivityManager am = Compat.svc(app, ActivityManager.class);
                if (am == null) return;
                am.getMemoryInfo(mi);
            } catch (RuntimeException unavailable) {
                return;
            }
            if (mi.totalMem <= 0) return;
            act.runOnUiThread(() -> {
                if (request != memoryRequest || !isOpen() || busy) return;
                float gb = 1024f * 1024f * 1024f;
                float used = (mi.totalMem - mi.availMem) / gb, total = mi.totalMem / gb;
                String value = act.getString(R.string.gb_of_gb, used, total);
                memText.setText(safeW < Ui.dp(520) ? value : act.getString(R.string.memory) + "  ·  " + value);
                float f = Ui.clamp(used / total, 0f, 1f);
                if (meter.getVisibility() == VISIBLE && !Ui.reduceMotion) {
                    memFill.animate().scaleX(f).setDuration(260).setInterpolator(Ui.EMPHASIZED).start();
                } else memFill.setScaleX(f);
                meter.setVisibility(VISIBLE);
                overview.invalidate();
            });
        }, "recent-memory").start();
    }

    /** Keep the room opaque until home is restored in the same frame. */
    void close(Runnable after) {
        if (!isOpen()) {
            if (after != null) after.run();
            return;
        }
        closing = true;
        stopMotion();
        closeDone = () -> {
            closeDone = null;
            putAway();
            if (after != null) after.run();
        };
        if (Ui.reduceMotion || busy || apps.isEmpty()) {
            closeDone.run();
            return;
        }
        int dur = Ui.light ? Ui.CLOSE : 180;
        deck.animate().translationY(Ui.dpf(12)).scaleX(0.96f).scaleY(0.96f)
                .setDuration(dur).setInterpolator(Ui.EASE_ACCEL).start();
        postDelayed(closeDone, dur);
    }

    /** Closing early still reports a completed clear. Resetting or reopening cancels that report. */
    private Runnable closeDone, clearedLater, launchStart, removalDone;

    @Override
    protected void onDetachedFromWindow() {
        reset();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        if (isOpen() && !busy && !apps.isEmpty()
                && (ev.getSource() & android.view.InputDevice.SOURCE_CLASS_POINTER) != 0
                && ev.getAction() == MotionEvent.ACTION_SCROLL) {
            float v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float h = ev.getAxisValue(MotionEvent.AXIS_HSCROLL);
            float d = h != 0f ? h : v;
            if (d != 0f) {
                key(d > 0f ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
                return true;
            }
        }
        return super.onGenericMotionEvent(ev);
    }

    /** Horizontal repeats stay on the row. Only an explicit Down selects the bulk action. */
    boolean key(int code) {
        if (Pad.isBack(code) || code == KeyEvent.KEYCODE_HOME) return false;
        if (!isOpen() || busy || apps.isEmpty()) return true;
        hideZoom();
        if (onButton) {
            if (Pad.isConfirm(code)) clearAll();
            else if (Pad.isArrow(code) && code != KeyEvent.KEYCODE_DPAD_DOWN) {
                onButton = false;
                paintButton();
            }
        } else if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (at < apps.size() - 1) move(at + 1);
        } else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (at > 0) move(at - 1);
        } else if (code == KeyEvent.KEYCODE_DPAD_UP) {
            dismissCurrent();
        } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            onButton = true;
            paintButton();
        } else if (Pad.isConfirm(code)) {
            host.launch(apps.get(at), items.get(at).card);
        }
        return true;
    }

    private void move(int to) {
        at = to;
        layoutDeck(true);
        items.get(at).card.requestFocus();
    }

    private void paintButton() {
        Item current = items.get(at);
        current.light(true);
        closeAll.setFocusable(onButton);
        closeAll.setSelected(onButton);
        closeAll.setBackground(onButton ? closeLit : closeIdle);
        closeIcon.setColorFilter(onButton ? Pad.DARK : Horizon.accent());
        closeLabel.setTextColor(onButton ? Pad.DARK : Ui.IVORY);
        hint.setText(onButton ? act.getString(R.string.recents_clear_hint) : appHint);
        closeAll.animate().cancel();
        if (Ui.calm()) {
            closeAll.setScaleX(1f);
            closeAll.setScaleY(1f);
        } else {
            float s = onButton ? 1.05f : 1f;
            if (closeAll.getScaleX() != s) closeAll.animate().scaleX(s).scaleY(s)
                    .setDuration(Ui.CTRL_SCALE_IN).setInterpolator(Ui.EMPHASIZED).start();
        }
        if (onButton) closeAll.requestFocus();
        else current.card.requestFocus();
    }

    /** The host forgets the screenshot. Its cached view must not bring it back later. */
    private void discard(String pkg) {
        made.remove(pkg);
        madeStamp.remove(pkg);
        stamps.remove(pkg);
    }

    private void dismissCurrent() {
        if (!isOpen() || busy || onButton || apps.isEmpty()) return;
        busy = true;
        int i = at;
        AppRepo.App a = apps.get(i);
        Item v = items.get(i);
        v.stop();
        discard(a.pkg);
        host.close(a);
        removalDone = () -> {
            if (!isOpen() || launching || i >= items.size() || items.get(i) != v) return;
            removalDone = null;
            v.stop();
            deck.removeView(v);
            items.remove(i);
            apps.remove(i);
            busy = false;
            if (apps.isEmpty()) {
                host.cleared(1);
                return;
            }
            at = Math.min(i, apps.size() - 1);
            layoutDeck(true);
            items.get(at).card.requestFocus();
            scheduleMemory(750);
        };
        if (Ui.reduceMotion) {
            removalDone.run();
            return;
        }
        int dur = Ui.light ? Ui.CLOSE : 190;
        v.animate().translationY(-cardTop - cardH - Ui.dp(8)).setDuration(dur).setInterpolator(Ui.EASE_ACCEL).start();
        postDelayed(removalDone, dur);
    }

    private void clearAll() {
        if (!isOpen() || busy || apps.isEmpty()) return;
        busy = true;
        hideZoom();
        cancelMemory();
        int n = apps.size();
        for (AppRepo.App app : apps) discard(app.pkg);
        host.closeAll(new ArrayList<>(apps));
        if (Ui.reduceMotion) {
            host.cleared(n);
            return;
        }
        // A single move, independent of how many offscreen cards are cached.
        int dur = Ui.light ? Ui.CLOSE : 210;
        deck.animate().translationY(-cardTop - cardH - Ui.dp(8)).setDuration(dur).setInterpolator(Ui.EASE_ACCEL).start();
        clearedLater = () -> {
            clearedLater = null;
            host.cleared(n);
        };
        postDelayed(clearedLater, dur);
    }

    /** Which screenshot or media artwork each card was painted from. */
    private final Map<String, Long> stamps = new java.util.HashMap<>(), madeStamp = new java.util.HashMap<>();

    /** Warm up to eight cards, never blanking an attached card on eviction. */
    private final Map<String, Item> made = new java.util.LinkedHashMap<String, Item>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Item> eldest) {
            if (size() <= 8) return false;
            Item item = eldest.getValue();
            if (item.getParent() == null) item.card.release();
            madeStamp.remove(eldest.getKey());
            return true;
        }
    };
    private final java.util.ArrayDeque<AppRepo.App> toPaint = new java.util.ArrayDeque<>();
    private final Runnable paintNext = new Runnable() {
        @Override
        public void run() {
            AppRepo.App a = toPaint.poll();
            if (a == null || isOpen() || closing) return;
            Card c = item(a).card;
            if (c.getWidth() != cardW || c.getHeight() != cardH) {
                // a layout of its own, detached: this is what paints its artwork
                c.measure(MeasureSpec.makeMeasureSpec(cardW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(cardH, MeasureSpec.EXACTLY));
                c.layout(0, 0, cardW, cardH);
            }
            // one card a frame, so the home screen never feels it
            if (!toPaint.isEmpty()) postDelayed(this, 32);
        }
    };

    /** A new face for {@code pkg} (its picture changed): its card is made again next time. */
    void face(String pkg, long stamp) {
        stamps.put(pkg, stamp);
    }

    /**
     * The screen {@code pkg} was left on arrived after the deck opened (it's shrunk and checked
     * off the main thread, which can take longer than Home twice): its card shows it now.
     */
    void repaint(String pkg, Tiles.Painter face) {
        for (int i = 0; i < apps.size(); i++) {
            if (!apps.get(i).pkg.equals(pkg)) continue;
            items.get(i).card.repaint(face);
            // painted from this picture: the next opening needn't make the card again
            madeStamp.put(pkg, stamps.get(pkg));
        }
    }

    /** While the home screen idles: the cards for {@code recent} made and painted, ready for Home twice. */
    void prepare(Map<String, Long> recent, Map<String, Long> faces) {
        if (isOpen()) return;
        stamps.clear();
        stamps.putAll(faces);
        if (closing) return;
        fitParent();
        toPaint.clear();
        for (String pkg : recent.keySet()) {
            AppRepo.App a = host.find(pkg);
            if (a == null) continue;
            Item it = made.get(a.pkg);
            if (it == null || stale(a.pkg) || it.card.getWidth() != cardW || it.card.getHeight() != cardH) toPaint.add(a);
        }
        removeCallbacks(paintNext);
        if (!toPaint.isEmpty()) postDelayed(paintNext, 32);
    }

    /** The tile look changed: cards are made again in the new one. */
    void forget() {
        removeCallbacks(paintNext);
        for (Item item : made.values()) if (item.getParent() == null) item.card.release();
        made.clear();
        madeStamp.clear();
        toPaint.clear();
    }

    /** Releases detached switcher cards, bitmaps, and the lazy shadow when Aura is in the background. */
    void trim() {
        if (isOpen() || closing) return;
        forget();
        if (!launching) zoomShot.setImageDrawable(null);
        shadowBmp = null;
    }

    private boolean stale(String pkg) {
        Long want = stamps.get(pkg), have = madeStamp.get(pkg);
        return want == null ? have != null : !want.equals(have);
    }

    private Item item(AppRepo.App a) {
        Item kept = made.get(a.pkg);
        if (kept != null && !stale(a.pkg)) return kept;
        if (kept != null) kept.card.release();
        Item item = new Item(a);
        made.put(a.pkg, item);
        madeStamp.put(a.pkg, stamps.get(a.pkg));
        return item;
    }

    /** The same card and artwork throughout a move; only its header fits the visible strip. */
    private final class Item extends LinearLayout implements View.OnTouchListener {
        final Card card;
        final LinearLayout head;
        final TextView name, ago;
        final ImageView badge;
        private float downX, downY;
        private boolean swiping;

        Item(AppRepo.App app) {
            super(Switcher.this.act);
            setOrientation(VERTICAL);
            setClipChildren(false);
            setClipToPadding(false);
            int pad = Ui.dp(6);
            setPadding(pad, 0, pad, pad);
            head = new LinearLayout(act);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            ImageView icon = new ImageView(act) {
                @Override public boolean hasOverlappingRendering() {
                    return !Ui.light && super.hasOverlappingRendering();
                }
            };
            GradientDrawable chip = surface(0xFF35343E, 11);
            chip.setStroke(Ui.hair(), 0x30FFFFFF);
            icon.setBackground(chip);
            icon.setPadding(pad, pad, pad, pad);
            badge = icon;
            icon.setImageDrawable(app.icon());
            icon.setClipToOutline(true);
            head.addView(icon, new LinearLayout.LayoutParams(Ui.dp(38), Ui.dp(38)));
            LinearLayout names = new LinearLayout(act) {
                @Override public boolean hasOverlappingRendering() {
                    return !Ui.light && super.hasOverlappingRendering();
                }
            };
            names.setOrientation(VERTICAL);
            names.setGravity(Gravity.CENTER_VERTICAL);
            name = Ui.text(act, 18, Ui.semibold, Ui.IVORY);
            ago = Ui.text(act, 12.5f, Ui.medium, 0xBFFFFFFF);
            Ui.tabular(ago);
            name.setEllipsize(TextUtils.TruncateAt.END);
            ago.setEllipsize(TextUtils.TruncateAt.END);
            names.addView(name, new LinearLayout.LayoutParams(MATCH, WRAP));
            names.addView(ago, new LinearLayout.LayoutParams(MATCH, WRAP));
            LinearLayout.LayoutParams words = new LinearLayout.LayoutParams(0, MATCH, 1f);
            words.leftMargin = Ui.dp(10);
            head.addView(names, words);
            addView(head, new LinearLayout.LayoutParams(cardW, headerH));

            card = host.card(app);
            card.lift = false;
            card.bezel = false;
            card.opaque = true;
            card.res = 0.6f;
            card.onClick = this::tap;
            card.setOnTouchListener(this);
            addView(card, new LinearLayout.LayoutParams(MATCH, cardH));
        }

        void bind(AppRepo.App app, String when, boolean live) {
            name.setText(app.label);
            ago.setText(when);
            ago.setTextColor(live ? Horizon.accent() : Ui.highContrast ? Ui.IVORY : 0xBFFFFFFF);
            card.setContentDescription(app.label + ", " + when);
        }

        void resize() {
            int pad = getPaddingLeft();
            int above = headerH + headerGap;
            place(this, cardLeft - pad, cardTop - above, cardW + 2 * pad, above + cardH + pad);
            LinearLayout.LayoutParams h = (LinearLayout.LayoutParams) head.getLayoutParams();
            h.height = headerH;
            h.bottomMargin = headerGap;
            card.getLayoutParams().height = cardH;
            setPivotX(pad + cardW / 2f);
            setPivotY(above + cardH / 2f);
        }

        void stop() {
            animate().cancel();
            head.animate().cancel();
            swiping = false;
        }

        void position(int d, boolean glide) {
            boolean center = d == 0, show = Math.abs(d) <= 1;
            float s = center ? 1f : SIDE_SCALE;
            float x = center ? 0f : d > 0 ? -sideOffset : sideOffset;
            if (!show) x *= 2;
            if (glide && !show && getVisibility() == INVISIBLE && getTranslationX() == x) return;
            stop();
            setTranslationY(0f);
            // The left neighbor exposes its right edge. Move its entire label into that edge.
            int width = center ? cardW : sideHeaderW;
            float labelX = d > 0 ? cardW - width : 0;
            if (head.getLayoutParams().width != width) {
                head.getLayoutParams().width = width;
                head.requestLayout();
            }
            light(center);
            if (show) setVisibility(VISIBLE);
            if (glide && getVisibility() == VISIBLE) {
                int ms = Ui.light ? 130 : 210;
                animate().translationX(x).scaleX(s).scaleY(s)
                        .setDuration(ms).setInterpolator(Ui.EMPHASIZED)
                        .withEndAction(show ? null : () -> {
                            if (Math.abs(items.indexOf(this) - at) > 1) setVisibility(INVISIBLE);
                        }).start();
                if (head.getTranslationX() != labelX) head.animate().translationX(labelX)
                        .setDuration(ms).setInterpolator(Ui.EMPHASIZED).start();
            } else {
                setTranslationX(x);
                setScaleX(s);
                setScaleY(s);
                head.setTranslationX(labelX);
                setVisibility(show ? VISIBLE : INVISIBLE);
            }
        }

        void light(boolean center) {
            boolean selected = center && !onButton;
            setSelected(selected);
            card.setFocusable(center);
            card.setDim(selected ? 0f : center ? 0.12f : 0.36f);
            name.setTextColor(selected || Ui.highContrast ? Ui.IVORY : 0xDDECEBF4);
            invalidate();
        }

        @Override public boolean hasOverlappingRendering() {
            return !Ui.light && super.hasOverlappingRendering();
        }

        @Override protected void dispatchDraw(Canvas c) {
            if (isSelected() && shadowBmp != null) {
                int save = c.save();
                c.translate(card.getLeft(), card.getTop());
                Ui.drawShadow(c, shadowBmp, cardW, cardH, Ui.dpf(9), 160, shadowPaint, shadowMatrix);
                c.restoreToCount(save);
            }
            super.dispatchDraw(c);
            if (!isSelected()) return;
            // A sliver of charcoal separates the white ring even from an all-white preview.
            float out = Ui.dpf(1.5f) + activeRim.getStrokeWidth() / 2f;
            activeRimRect.set(card.getLeft() - out, card.getTop() - out, card.getRight() + out, card.getBottom() + out);
            float radius = Ui.dpf(22) + out;
            c.drawRoundRect(activeRimRect, radius, radius, activeRim);
        }

        private void tap() {
            int i = items.indexOf(this);
            if (i < 0 || busy || !isOpen()) return;
            hideZoom();
            if (onButton) {
                onButton = false;
                paintButton();
            }
            if (i == at) host.launch(apps.get(i), card);
            else move(i);
        }

        @Override public boolean onTouch(View v, MotionEvent e) {
            if (busy || !isOpen()) return true;
            float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    hideZoom();
                    downX = e.getRawX();
                    downY = e.getRawY();
                    swiping = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (isSelected() && dy < -touchSlop && -dy > Math.abs(dx)) swiping = true;
                    if (swiping && !Ui.reduceMotion) setTranslationY(Math.min(0f, dy));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                    if (swiping) {
                        swiping = false;
                        if (up && isSelected() && dy < -Ui.dp(72)) dismissCurrent();
                        else if (Ui.reduceMotion) setTranslationY(0f);
                        else animate().translationY(0f).setDuration(150).setInterpolator(Ui.EASE_DECEL).start();
                    } else if (up && Math.abs(dx) < touchSlop && Math.abs(dy) < touchSlop) v.performClick();
                    return true;
                default:
                    return false;
            }
        }
    }
}
